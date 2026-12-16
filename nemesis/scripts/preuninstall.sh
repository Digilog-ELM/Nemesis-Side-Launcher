#!/system/bin/sh
# Standalone NEMESIS preuninstall hook for SideLauncher (digilog.side-launcher).
umask 077

PKG="com.digilog.sidelauncher"

toast() {
    [ "$(getprop sys.boot_completed)" = 1 ] || return 0
    am broadcast -a com.hkmc.intent.action.TOAST \
        -e com.hkmc.intent.extra.TOAST_MESSAGE "$1" \
        --ez com.hkmc.intent.extra.TOAST_POPUPSHOWING true >/dev/null 2>&1 || true
}

am force-stop "$PKG" >/dev/null 2>&1 || true

# Stop any running side-launcher-svc daemon process (pure toolbox ps)
ps 2>/dev/null | while read u pid ppid vsize rss wchan pc st name; do
    case "$name" in
        *side-launcher-svc*|*SideWidgetDaemon*)
            kill "$pid" >/dev/null 2>&1 || true
            ;;
    esac
done

case "$(pm path "$PKG" 2>/dev/null)" in
    package:*)
        pm uninstall "$PKG" >/dev/null 2>&1 || true
        ;;
esac

rm -f /data/local/tmp/side-launcher-install.apk /data/local/tmp/side-launcher-update.apk 2>/dev/null || true
echo "side-launcher-svc 중지 및 SideLauncher 정리 완료"
toast "SideLauncher 제거 완료"
exit 0
