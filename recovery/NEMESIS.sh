#!/system/bin/sh
# Emergency one-click recovery script for SideLauncher (digilog.side-launcher).
# Removes ONLY SideLauncher and its APK; never modifies /system or other packages.
umask 077

PKG="com.digilog.sidelauncher"
NPKG="digilog.side-launcher"

LOG=""
for d in /storage/usb0 /storage/usb1 /storage/usb2 /mnt/usb0 /mnt/usb1; do
    if [ -f "$d/NEMESIS.sh" ] && [ -f "$d/NEMESIS.data" ]; then
        LOG="$d/side-launcher-recovery.log"
        break
    fi
done

say() {
    echo "[side-launcher-recovery] $1"
    if [ -n "$LOG" ]; then
        echo "[$(date 2>/dev/null)] $1" >> "$LOG" 2>/dev/null || true
    fi
}

toast() {
    [ "$(getprop sys.boot_completed)" = 1 ] || return 0
    am broadcast -a com.hkmc.intent.action.TOAST \
        -e com.hkmc.intent.extra.TOAST_MESSAGE "$1" \
        --ez com.hkmc.intent.extra.TOAST_POPUPSHOWING true >/dev/null 2>&1 || true
}

say "Starting SideLauncher recovery"

am force-stop "$PKG" >/dev/null 2>&1 || true
say "Stopped $PKG"

ps 2>/dev/null | while read u pid ppid vsize rss wchan pc st name; do
    case "$name" in
        *side-launcher-svc*|*SideWidgetDaemon*)
            kill "$pid" >/dev/null 2>&1 || true
            say "Stopped daemon pid=$pid"
            ;;
    esac
done

case "$(pm path "$PKG" 2>/dev/null)" in
    package:*)
        pm uninstall "$PKG" >/dev/null 2>&1 || true
        say "Uninstalled APK $PKG"
        ;;
    *)
        say "APK $PKG already absent"
        ;;
esac

if [ -d "/data/nemesis/apps/$NPKG" ]; then
    rm -rf "/data/nemesis/apps/$NPKG"
    say "Removed /data/nemesis/apps/$NPKG"
fi

rm -f /data/local/tmp/side-launcher-install.apk /data/local/tmp/side-launcher-update.apk 2>/dev/null || true
sync
say "Recovery finished"
toast "SideLauncher 제거 완료"
exit 0
