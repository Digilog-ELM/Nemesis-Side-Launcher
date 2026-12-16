#!/system/bin/sh
# Opens SideLauncher settings activity (runs as root).
[ "$(getprop sys.boot_completed)" = 1 ] || { echo "안드로이드 부팅이 완료된 뒤 다시 시도해 주세요."; exit 1; }
PKG="com.digilog.sidelauncher"
case "$(pm path "$PKG" 2>/dev/null)" in
    package:*) ;;
    *)
        echo "SideLauncher 앱이 아직 설치되지 않았습니다."
        exit 1 ;;
esac
out="$(am start -a android.intent.action.MAIN -n "$PKG/.SettingsActivity" 2>&1)" || {
    echo "SideLauncher 설정 화면 열기 실패: $out"
    exit 1
}
case "$out" in
    *Error:*|*Exception*)
        echo "SideLauncher 설정 화면 열기 실패: $out"
        exit 1 ;;
esac
echo "SideLauncher 설정 화면을 열었습니다."
exit 0
