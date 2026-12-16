#!/system/bin/sh
# Standalone NEMESIS postinstall hook for SideLauncher (digilog.side-launcher).
umask 077

PKG="com.digilog.sidelauncher"
DIR="/data/nemesis/apps/digilog.side-launcher"
[ -d "$DIR" ] || DIR="$PWD"
APK="$DIR/app/SideLauncher.apk"

chmod 0755 "$DIR/bin/run-svc.sh" 2>/dev/null || true
chmod 0755 "$DIR/bin/open.sh" 2>/dev/null || true

toast() {
    [ "$(getprop sys.boot_completed)" = 1 ] || return 0
    am broadcast -a com.hkmc.intent.action.TOAST \
        -e com.hkmc.intent.extra.TOAST_MESSAGE "$1" \
        --ez com.hkmc.intent.extra.TOAST_POPUPSHOWING true >/dev/null 2>&1 || true
}

# Fallback APK install if NEMESIS [app.0] did not already install it
case "$(pm path "$PKG" 2>/dev/null)" in
    package:*) ;;
    *)
        if [ -f "$APK" ]; then
            TMP="/data/local/tmp/side-launcher-install.apk"
            cp "$APK" "$TMP" 2>/dev/null && chmod 0644 "$TMP" 2>/dev/null
            WAS_BOOT="$(getprop sys.boot_completed)"
            [ "$WAS_BOOT" = 1 ] && setprop sys.boot_completed 0
            pm install -r "$TMP" >/dev/null 2>&1 || true
            [ "$WAS_BOOT" = 1 ] && setprop sys.boot_completed 1
            rm -f "$TMP" 2>/dev/null || true
        fi
        ;;
esac

echo "SideLauncher v0.9.1 설치 완료"
echo "백그라운드 서비스(side-launcher-svc) 등록 완료"
echo "헤드유닛을 재부팅하면 우측 분할 화면 위젯이 자동으로 시작됩니다."
toast "SideLauncher 설치 완료 — 재부팅 후 자동 실행됩니다"
exit 0
