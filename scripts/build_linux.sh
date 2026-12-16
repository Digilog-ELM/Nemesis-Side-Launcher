#!/bin/bash
# Standalone NEMESIS Linux build for SideLauncher (zero HMG-API dependency).
# Uses Windows-identical FAT ZIP headers (create_system=0, external_attr=0) + strict verification gates.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-/opt/android-sdk}"
BT="${BT:-$SDK/build-tools/35.0.0}"
export PATH="$BT:$PATH"
ANDROID_JAR="${ANDROID_JAR:-$SDK/platforms/android-34/android.jar}"
D8="$BT/lib/d8.jar"
APKSIGNER="$BT/lib/apksigner.jar"

VERSION="0.9.1"
PKG_ID="digilog.side-launcher"
APP_PKG="com.digilog.sidelauncher"

APPKS="${APPKS:-$ROOT/keys/digilog-elm-app.p12}"
if [ -z "${APPKS_PASS:-}" ] && [ -f "$ROOT/keys/keystore.pass" ]; then
  APPKS_PASS="$(tr -d '\r\n' < "$ROOT/keys/keystore.pass")"
fi

cd "$ROOT"
step(){ echo "[$1]"; }

step "Check version & clean naming"
grep -q "android:versionName=\"$VERSION\"" app/AndroidManifest.xml || { echo "versionName mismatch"; exit 1; }
vc="$(sed -n 's/.*android:versionCode="\([0-9]*\)".*/\1/p' app/AndroidManifest.xml)"
ev="$(sed -n 's/.*EXPECTED_APP_VERSION_CODE\s*=\s*\([0-9]*\)\s*;.*/\1/p' svc/java/com/digilog/sidelauncher/svc/SideWidgetDaemon.java)"
[ "$vc" = "$ev" ] || { echo "versionCode $vc != EXPECTED $ev"; exit 1; }
echo "ok  version=$VERSION versionCode=$vc"

# Enforce zero vehicle-specific legacy strings in source
LEFT="$(grep -rIin 'm''q4' --exclude-dir=build --exclude-dir=dist --exclude-dir=keys --exclude-dir=.git . \
  | grep -v "scripts/build_linux.sh" | grep -v "scripts/build.ps1" | grep -vF '!hmgapi.mq4-side-widget' || true)"
[ -z "$LEFT" ] || { echo "Forbidden legacy string found:"; echo "$LEFT"; exit 1; }
echo "ok  clean naming check passed (0 hits)"

[ -f "$APPKS" ] || { echo "APK signing keystore missing: $APPKS (never generate a new key)"; exit 1; }
[ -n "${APPKS_PASS:-}" ] || { echo "APPKS_PASS env var or keys/keystore.pass required"; exit 1; }

B="$ROOT/build"
DIST="$ROOT/dist"
rm -rf "$B"
mkdir -p "$B" "$DIST"

JC=(javac --release 8 -encoding UTF-8 -Xlint:-options -nowarn)

# Exact Windows (.NET ZipFile) FAT entry format: create_system=0, external_attr=0.
# Prevents NEMESIS on-car "Operation failed" caused by Unix 0644/0600 mode bits.
fzip(){ python3 - "$1" "$2" <<'EOF'
import os, sys, time, zipfile
src, out = sys.argv[1], sys.argv[2]
if os.path.exists(out):
    os.remove(out)
fs = [os.path.join(d, f) for d, _, ff in os.walk(src) for f in ff]
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
    for p in sorted(fs, key=lambda q: os.path.relpath(q, src).lower()):
        rel = os.path.relpath(p, src).replace(os.sep, "/")
        dt = time.localtime(os.path.getmtime(p))[:6]
        if dt[0] < 1980:
            dt = (2026, 12, 16, 0, 0, 0)
        zi = zipfile.ZipInfo(rel, date_time=dt)
        zi.create_system = 0
        zi.external_attr = 0
        zi.compress_type = zipfile.ZIP_DEFLATED
        with open(p, "rb") as fh:
            z.writestr(zi, fh.read())
    # writestr() injects 0o600<<16; clear external_attr across all entries before closing central directory
    for zi in z.filelist:
        zi.create_system = 0
        zi.external_attr = 0
EOF
}

lfcopy(){
  mkdir -p "$(dirname "$2")"
  python3 -c "import sys; t=open(sys.argv[1],encoding='utf-8').read().replace('\r\n','\n').replace('\r','\n'); open(sys.argv[2],'w',encoding='utf-8',newline='').write(t)" "$1" "$2"
}

SHC="$B/shared-classes"
SC="$B/svc-classes"
mkdir -p "$SHC" "$SC"

step "Compile shared IPC"
"${JC[@]}" -cp "$ANDROID_JAR" -d "$SHC" $(find shared/java -name '*.java')

step "Compile root daemon (SideWidgetDaemon + VehicleBridge)"
"${JC[@]}" -cp "$ANDROID_JAR:$SHC" -d "$SC" $(find svc/java -name '*.java')
jar cf "$B/svc-input.jar" -C "$SC" . -C "$SHC" .

NS="$B/nemesis-pkg"
mkdir -p "$NS/app" "$NS/svc" "$NS/bin" "$NS/scripts"

step "Dex daemon -> svc/side-launcher-svc.jar"
mkdir -p "$B/svc-dex"
java -Xmx1024M -cp "$D8" com.android.tools.r8.D8 --release --min-api 19 --lib "$ANDROID_JAR" --output "$B/svc-dex" "$B/svc-input.jar"
python3 - "$NS/svc/side-launcher-svc.jar" "$B/svc-dex/classes.dex" <<'EOF'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "w", zipfile.ZIP_DEFLATED) as z:
    zi = zipfile.ZipInfo("classes.dex", (2026, 12, 16, 0, 0, 0))
    zi.create_system = 0
    zi.external_attr = 0
    zi.compress_type = zipfile.ZIP_DEFLATED
    with open(sys.argv[2], "rb") as f:
        z.writestr(zi, f.read())
    for e in z.filelist:
        e.create_system = 0
        e.external_attr = 0
EOF

AW="$B/app"
mkdir -p "$AW/gen" "$AW/classes" "$AW/dex" app/assets
step "Package APK resources & manifest with aapt"
aapt package -f -m -J "$AW/gen" -S app/res -A app/assets -M app/AndroidManifest.xml -I "$ANDROID_JAR" -F "$AW/base.apk"

step "Compile APK Java"
"${JC[@]}" -cp "$ANDROID_JAR:$SHC" -d "$AW/classes" $(find app/java "$AW/gen" -name '*.java')
jar cf "$AW/app-input.jar" -C "$AW/classes" . -C "$SHC" .

step "Dex APK -> classes.dex"
java -Xmx1024M -cp "$D8" com.android.tools.r8.D8 --release --min-api 19 --lib "$ANDROID_JAR" --output "$AW/dex" "$AW/app-input.jar"
cp "$AW/base.apk" "$AW/unsigned.apk"
python3 -c "import zipfile,sys; z=zipfile.ZipFile(sys.argv[1],'a',zipfile.ZIP_DEFLATED); z.write(sys.argv[2],'classes.dex'); z.close()" "$AW/unsigned.apk" "$AW/dex/classes.dex"
zipalign -f 4 "$AW/unsigned.apk" "$AW/aligned.apk"

OUTAPK="$NS/app/SideLauncher.apk"
step "Sign APK (v1 JAR scheme only for Android 4.4.2 KitKat)"
java -Xmx1024M -jar "$APKSIGNER" sign \
  --ks "$APPKS" --ks-pass "pass:$APPKS_PASS" \
  --min-sdk-version 19 \
  --v1-signing-enabled true --v2-signing-enabled false --v3-signing-enabled false --v4-signing-enabled false \
  --out "$OUTAPK" "$AW/aligned.apk"

step "Stage standalone NEMESIS package"
python3 - "$ROOT/nemesis/NEMESIS.data.in" "$NS/NEMESIS.data" "$VERSION" <<'EOF'
import sys
t = open(sys.argv[1], encoding="utf-8").read().replace("@VERSION@", sys.argv[3])
t = t.replace("\r\n", "\n").replace("\r", "\n")
open(sys.argv[2], "w", encoding="utf-8", newline="").write(t)
EOF
lfcopy nemesis/settings.json "$NS/settings.json"
lfcopy nemesis/bin/run-svc.sh "$NS/bin/run-svc.sh"
lfcopy nemesis/bin/open.sh "$NS/bin/open.sh"
for s in preinstall.sh postinstall.sh preuninstall.sh; do
  lfcopy "nemesis/scripts/$s" "$NS/scripts/$s"
done

NPKG="$DIST/SideLauncher-$VERSION-nemesis-package.zip"
fzip "$NS" "$NPKG"

ST="$B/nemesis-usb"
mkdir -p "$ST/packages"
cp "$NPKG" "$ST/packages/$PKG_ID.zip"
printf '[nemesis]\nversion=1.0\ntype=install\npath=packages/%s.zip\n' "$PKG_ID" > "$ST/NEMESIS.data"
lfcopy README_KO.txt "$ST/README_KO.txt"
lfcopy README.txt "$ST/README.txt"
NZIP="$DIST/SideLauncher-$VERSION-nemesis-usb.zip"
fzip "$ST" "$NZIP"

RS="$B/recovery-usb"
mkdir -p "$RS"
for f in NEMESIS.data NEMESIS.sh README_KO.txt; do
  lfcopy "recovery/$f" "$RS/$f"
done
RZIP="$DIST/SideLauncher-$VERSION-recovery-usb.zip"
fzip "$RS" "$RZIP"

step "Verify Artifacts (Strict Gates)"
# 1. APK v1 signature & manifest
java -Xmx512M -jar "$APKSIGNER" verify --verbose --min-sdk-version 19 "$OUTAPK" | head -n 5
aapt dump badging "$OUTAPK" | grep -q "package: name='$APP_PKG'" || { echo "bad package name"; exit 1; }
unzip -l "$NS/svc/side-launcher-svc.jar" | grep -q classes.dex || { echo "daemon jar missing classes.dex"; exit 1; }
echo "ok  APK v1 signed + daemon jar classes.dex verified"

# 2. Shell syntax & KitKat toolbox safety
for shf in $(find "$NS" "$RS" -name '*.sh'); do
  sh -n "$shf"
  if grep -Eq '(^|[[:space:]|;])(awk|sed|perl|python|stat|tr)[[:space:]]' "$shf"; then
    echo "Non-KitKat command in $shf"
    exit 1
  fi
done
echo "ok  all device shell scripts pass sh -n & KitKat toolbox safety"

# 3. LF-only check
if grep -lU $'\r' $(find "$NS" "$RS" -name '*.sh' -o -name NEMESIS.data -o -name '*.json') "$ST/NEMESIS.data" "$ST/README.txt" "$ST/README_KO.txt"; then
  echo "CRLF found!"
  exit 1
fi
echo "ok  all scripts, NEMESIS.data, JSON, README files are LF-only"

# 4. NEMESIS.data spec validation
python3 - "$NS/NEMESIS.data" "$ST/NEMESIS.data" <<'EOF'
import sys
for p in sys.argv[1:]:
    raw = open(p, "rb").read()
    assert b"\r" not in raw and not raw.startswith(b"\xef\xbb\xbf"), f"CR or BOM in {p}"
    assert len(raw) < 8192, f"NEMESIS.data too large: {len(raw)}"
    txt = raw.decode("utf-8")
    assert "|" not in txt, f"Pipe char forbidden in {p}"
    for line in txt.splitlines():
        if line.startswith("name="):
            v = line.split("=", 1)[1].strip('"')
            assert "(" not in v and ")" not in v and len(v.encode()) <= 127, f"Bad name: {v}"
        if line.startswith("short-desc="):
            v = line.split("=", 1)[1].strip('"')
            assert len(v) <= 64 and len(v.encode()) <= 256, f"short-desc too long: {len(v)} chars / {len(v.encode())}B"
        if line.startswith("detailed-desc="):
            v = line.split("=", 1)[1].strip('"')
            assert len(v) <= 256 and len(v.encode()) <= 1024, f"detailed-desc too long: {len(v)} chars / {len(v.encode())}B"
print("ok  NEMESIS.data metadata limits & format verified")
EOF

# 5. FAT ZIP gate (Windows .NET ZipFile parity — prevents NEMESIS "Operation failed")
python3 - "$NPKG" "$NZIP" "$RZIP" <<'EOF'
import sys, zipfile
for f in sys.argv[1:]:
    with zipfile.ZipFile(f, "r") as z:
        infos = z.infolist()
        assert infos, f"empty zip: {f}"
        bad_attr = [i.filename for i in infos if i.create_system != 0 or i.external_attr != 0]
        bad_sep = [i.filename for i in infos if "\\" in i.filename]
        assert not bad_attr, f"Non-FAT ZIP attributes in {f}: {bad_attr}"
        assert not bad_sep, f"Backslash path in {f}: {bad_sep}"
        print(f"ok  FAT ZIP verified: {f} ({len(infos)} entries, create_system=0, external_attr=0)")
EOF

step "Run Host Unit Tests"
HT="$B/host-test-classes"
mkdir -p "$HT"
"${JC[@]}" -cp "$SC:$AW/classes:$SHC:$ANDROID_JAR" -d "$HT" tests/host/SideWidgetHostTest.java
java -cp "$HT:$SC:$AW/classes:$SHC:$ANDROID_JAR" SideWidgetHostTest

echo
echo "BUILD SUCCEEDED (v$VERSION standalone)"
echo "  Package:  $NPKG"
echo "  USB ZIP:  $NZIP"
echo "  Recovery: $RZIP"
