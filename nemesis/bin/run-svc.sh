#!/system/bin/sh
# Root daemon launcher for NEMESIS [service.0] (side-launcher-svc, mode=restart).
umask 077

DIR="/data/nemesis/apps/digilog.side-launcher"
[ -d "$DIR" ] || DIR="$PWD"
JAR="$DIR/svc/side-launcher-svc.jar"
LOG="/data/local/tmp/side-launcher.log"

[ -f "$JAR" ] || { echo "[side-launcher-svc] missing $JAR" >> "$LOG" 2>&1; sleep 5; exit 1; }

# Wait for Android boot completion before accessing OEM Binder services
TRIES=0
while [ "$(getprop sys.boot_completed)" != "1" ]; do
    sleep 1
    TRIES=$((TRIES + 1))
    [ "$TRIES" -ge 180 ] && break
done

# Rotate log if larger than ~256 KB (pure mksh + toolbox ls, no awk/stat required)
if [ -f "$LOG" ]; then
    set -- $(ls -l "$LOG" 2>/dev/null)
    SZ="$4"
    case "$SZ" in
        *[!0-9]*|"") ;;
        *)
            if [ "$SZ" -gt 262144 ]; then
                rm -f "$LOG.1" 2>/dev/null || true
                mv "$LOG" "$LOG.1" 2>/dev/null || rm -f "$LOG" 2>/dev/null || true
            fi
            ;;
    esac
fi

export SIDELAUNCHER_DIR="$DIR"
export CLASSPATH="$JAR"
exec /system/bin/app_process -Djava.class.path="$JAR" /system/bin --nice-name=side-launcher-svc \
    com.digilog.sidelauncher.svc.SideWidgetDaemon "$DIR" >> "$LOG" 2>&1
