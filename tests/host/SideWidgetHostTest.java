import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Host JVM unit tests verifying Gen5W split-screen log parsing, drive mode parsing,
 * HEV system mode mapping, Kia 40~60% battery color thresholds, 1P 4-style x 3-mode
 * transitions, seat heat/vent 3->2->1->0 cycling and decoding, and 3P 11-shortcut slot swapping.
 */
public final class SideWidgetHostTest {
    private static int assertions = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAILED: " + msg);
        }
        assertions++;
    }

    public static void main(String[] args) throws Exception {
        // 1. SplitScreenLogTail.parseIsShow (real probe18 log formats)
        Class<?> tailCls = Class.forName("com.digilog.sidelauncher.svc.SplitScreenLogTail");
        Method mParseShow = tailCls.getDeclaredMethod("parseIsShow", String.class);
        mParseShow.setAccessible(true);
        check(Boolean.TRUE.equals(mParseShow.invoke(null, "D/SplitScreen( 1205): setSplitSeenShow with floating window isShow = true")),
                "parseIsShow true");
        check(Boolean.FALSE.equals(mParseShow.invoke(null, "D/SplitScreen( 1205): setSplitSeenShow with floating window isShow = false")),
                "parseIsShow false");
        check(Boolean.TRUE.equals(mParseShow.invoke(null, "setSplitSeenShow isShow=true")),
                "parseIsShow compact true");
        check(mParseShow.invoke(null, "unrelated log line") == null,
                "parseIsShow unrelated null");

        // 2. DriveMode parsing (02=ECO, 03=SPORT, 05=SMART)
        Method mHex = tailCls.getDeclaredMethod("parseThirdHexByte", String.class);
        mHex.setAccessible(true);
        Method mDmName = tailCls.getDeclaredMethod("driveModeName", int.class);
        mDmName.setAccessible(true);
        check(Integer.valueOf(2).equals(mHex.invoke(null, "0x0f 0x01 0x02 0x00")), "hex 02");
        check(Integer.valueOf(3).equals(mHex.invoke(null, "0x0f 0x01 0x03 0x00")), "hex 03");
        check(Integer.valueOf(5).equals(mHex.invoke(null, "0x0f 0x01 0x05 0x00")), "hex 05");
        check("ECO".equals(mDmName.invoke(null, 2)), "mode 2 = ECO");
        check("SPORT".equals(mDmName.invoke(null, 3)), "mode 3 = SPORT");
        check("SMART".equals(mDmName.invoke(null, 5)), "mode 5 = SMART");

        // 3. VehicleBridge HEV systemMode mapping (HKMC_TAppHEV array_energy_flow_mode)
        Class<?> bridgeCls = Class.forName("com.digilog.sidelauncher.svc.VehicleBridge");
        Method mHevLabel = bridgeCls.getDeclaredMethod("hevModeLabelKo", int.class);
        mHevLabel.setAccessible(true);
        Method mHevCode = bridgeCls.getDeclaredMethod("hevModeCodeName", int.class);
        mHevCode.setAccessible(true);
        check("idle".equals(mHevCode.invoke(null, 0)), "hev 0 = idle");
        check("idle".equals(mHevCode.invoke(null, 1)), "hev 1 = idle");
        check("ev".equals(mHevCode.invoke(null, 2)), "hev 2 = ev");
        check("hybrid".equals(mHevCode.invoke(null, 3)), "hev 3 = hybrid");
        check("engine".equals(mHevCode.invoke(null, 4)), "hev 4 = engine");
        check("engine_charge".equals(mHevCode.invoke(null, 5)), "hev 5 = engine_charge");
        check("regen".equals(mHevCode.invoke(null, 6)), "hev 6 = regen");
        check("engine_brake".equals(mHevCode.invoke(null, 7)), "hev 7 = engine_brake");
        check("EV 주행 중".equals(mHevLabel.invoke(null, 2)), "hev 2 label");
        check("충전 중 (회생 제동)".equals(mHevLabel.invoke(null, 6)), "hev 6 label");
        check("엔진 충전 중".equals(mHevLabel.invoke(null, 5)), "hev 5 label");

        // 4. HybridPageView Kia 40~60% battery color thresholds
        Class<?> hybCls = Class.forName("com.digilog.sidelauncher.HybridPageView");
        Method mBatColor = hybCls.getDeclaredMethod("batteryColorForPercent", int.class);
        mBatColor.setAccessible(true);
        check(Integer.valueOf(0xFFFF4D4D).equals(mBatColor.invoke(null, 0)), "0% red");
        check(Integer.valueOf(0xFFFF4D4D).equals(mBatColor.invoke(null, 20)), "20% red");
        check(Integer.valueOf(0xFFFFC53D).equals(mBatColor.invoke(null, 21)), "21% yellow");
        check(Integer.valueOf(0xFFFFC53D).equals(mBatColor.invoke(null, 39)), "39% yellow");
        check(Integer.valueOf(0xFF3DDC84).equals(mBatColor.invoke(null, 40)), "40% green");
        check(Integer.valueOf(0xFF3DDC84).equals(mBatColor.invoke(null, 60)), "60% green");
        check(Integer.valueOf(0xFF4DA3FF).equals(mBatColor.invoke(null, 61)), "61% blue");
        check(Integer.valueOf(0xFF4DA3FF).equals(mBatColor.invoke(null, 100)), "100% blue");

        // 5. Rear-camera log parsing (RightScreenHome.odex exact log strings)
        Method mRearOn = tailCls.getDeclaredMethod("parseRearViewOn", String.class);
        mRearOn.setAccessible(true);
        check(Boolean.TRUE.equals(mRearOn.invoke(null, "I/SplitScreen( 1205): [ SplitScreenBase ] onRearViewStatusChanged on = true")),
                "parseRearViewOn true");
        check(Boolean.FALSE.equals(mRearOn.invoke(null, "I/SplitScreen( 1205): [ SplitScreenBase ] onRearViewStatusChanged on = false")),
                "parseRearViewOn false");
        check(Boolean.TRUE.equals(mRearOn.invoke(null, "I/SplitScreen( 1205): onRearViewStatusChanged Driving View has changed = true")),
                "parseRearViewOn DRVM true");
        check(mRearOn.invoke(null, "unrelated line") == null, "parseRearViewOn unrelated null");

        // 6. Android Auto & Camera package classifiers
        Method mAaPkg = bridgeCls.getDeclaredMethod("isAndroidAutoPackage", String.class);
        mAaPkg.setAccessible(true);
        Method mCamPkg = bridgeCls.getDeclaredMethod("isCameraPackage", String.class);
        mCamPkg.setAccessible(true);
        check(Boolean.TRUE.equals(mAaPkg.invoke(null, "com.google.android.projection.sink")), "AA sink pkg");
        check(Boolean.FALSE.equals(mAaPkg.invoke(null, "com.android.launcher3")), "Launcher not AA");
        check(Boolean.TRUE.equals(mCamPkg.invoke(null, "com.hkmc.system.app.rearcamera")), "HKMC rear camera pkg");
        check(Boolean.TRUE.equals(mCamPkg.invoke(null, "com.telechips.CameraPreview")), "Telechips camera pkg");
        check(Boolean.FALSE.equals(mCamPkg.invoke(null, "com.google.android.projection.sink")), "AA not camera");

        // 7. SideWidgetService.shouldShowOverlay policy
        Class<?> svcCls = Class.forName("com.digilog.sidelauncher.SideWidgetService");
        Method mShouldShow = svcCls.getDeclaredMethod("shouldShowOverlay",
                boolean.class, boolean.class, int.class, int.class,
                boolean.class, boolean.class, boolean.class, boolean.class);
        mShouldShow.setAccessible(true);
        int TYPE_ALERT = 2003;
        int TYPE_ERROR = 2010;
        check(Boolean.TRUE.equals(mShouldShow.invoke(null, false, true, 0, TYPE_ALERT, false, true, false, false)),
                "Mode 0 L17: AA fg + split closed -> show");
        check(Boolean.FALSE.equals(mShouldShow.invoke(null, false, true, 0, TYPE_ERROR, true, true, false, false)),
                "Mode 0 L22: split open hides overlay");
        check(Boolean.FALSE.equals(mShouldShow.invoke(null, false, true, 0, TYPE_ALERT, true, false, false, false)),
                "Mode 0: Home hides overlay even if splitVisible stale");
        check(Boolean.TRUE.equals(mShouldShow.invoke(null, false, true, 0, TYPE_ALERT, false, true, true, false)),
                "Mode 0 L17: stays attached under L20 hardware camera (no AA flash / instant exit)");
        check(Boolean.FALSE.equals(mShouldShow.invoke(null, false, true, 0, TYPE_ERROR, false, true, true, false)),
                "Mode 0 L22: camera hides overlay above L20");
        check(Boolean.FALSE.equals(mShouldShow.invoke(null, true, true, 0, TYPE_ALERT, false, true, true, false)),
                "Preview: camera overrides preview");
        check(Boolean.TRUE.equals(mShouldShow.invoke(null, false, true, 1, TYPE_ERROR, true, false, false, false)),
                "Mode 1: split open -> show");
        check(Boolean.FALSE.equals(mShouldShow.invoke(null, false, true, 2, TYPE_ERROR, false, true, false, false)),
                "Mode 2: requires split open");
        check(Boolean.FALSE.equals(mShouldShow.invoke(null, true, true, 0, TYPE_ALERT, false, true, false, true)),
                "Screen off hides overlay");

        // 7b. CarPlay (com.daudio.app.dipo): show over its mark, hide when CarPlay is full screen (1920)
        Method mCpPkg = svcCls.getDeclaredMethod("isCarPlayPkg", String.class);
        mCpPkg.setAccessible(true);
        Method mSvcAa = svcCls.getDeclaredMethod("isAndroidAutoPkg", String.class);
        mSvcAa.setAccessible(true);
        Method mProj = bridgeCls.getDeclaredMethod("projectionForeground", String.class, boolean.class);
        mProj.setAccessible(true);
        Method mCpW = tailCls.getDeclaredMethod("parseCarPlayWidth", String.class);
        mCpW.setAccessible(true);
        String DIPO = "com.daudio.app.dipo";
        String AA = "com.google.android.projection.sink";
        check(Boolean.TRUE.equals(mCpPkg.invoke(null, DIPO)), "dipo is CarPlay");
        check(Boolean.FALSE.equals(mSvcAa.invoke(null, DIPO)), "dipo not AA");
        check(Boolean.FALSE.equals(mCpPkg.invoke(null, AA)), "AA sink not CarPlay");
        check(Boolean.TRUE.equals(mProj.invoke(null, DIPO, false)), "CarPlay split -> projection fg");
        check(Boolean.FALSE.equals(mProj.invoke(null, DIPO, true)), "CarPlay full -> hide");
        check(Boolean.TRUE.equals(mProj.invoke(null, AA, true)), "AA unaffected by carPlayFull");
        check(Boolean.FALSE.equals(mProj.invoke(null, "com.android.launcher3", false)), "launcher not projection");
        int w1920 = (Integer) mCpW.invoke(null, "D CarPlay_: [ DipoService ] isCPResolutionFullScreenMode() width : 1920");
        int w1240 = (Integer) mCpW.invoke(null, "D CarPlay_: [ DipoService ] isCPResolutionFullScreenMode() width : 1240");
        check(w1920 == 1920 && w1920 >= 1900, "width 1920 -> full");
        check(w1240 == 1240 && w1240 < 1900, "width 1240 -> not full");
        check(Integer.valueOf(-1).equals(mCpW.invoke(null, "unrelated line")), "width unrelated -> -1");

        // 8. VehicleBridge seat heat & vent decoding + Kia 3->2->1->0 cycle order
        Method mSeatCb = bridgeCls.getDeclaredMethod("decodeSeatCallbackValue", int.class, boolean.class);
        mSeatCb.setAccessible(true);
        check(Integer.valueOf(0).equals(mSeatCb.invoke(null, 2, false)), "seat 2 -> off");
        check(Integer.valueOf(1).equals(mSeatCb.invoke(null, 6, false)), "seat 6 -> lvl 1");
        check(Integer.valueOf(2).equals(mSeatCb.invoke(null, 7, false)), "seat 7 -> lvl 2");
        check(Integer.valueOf(3).equals(mSeatCb.invoke(null, 8, false)), "seat 8 -> lvl 3");
        check(Integer.valueOf(2).equals(mSeatCb.invoke(null, 8, true)), "2-step seat 8 -> lvl 2");
        check(Integer.valueOf(0).equals(mSeatCb.invoke(null, 0, false)), "legacy seat 0 -> off");

        Method mCycleSeat = bridgeCls.getDeclaredMethod("cycleSeatStep", int.class, boolean.class);
        mCycleSeat.setAccessible(true);
        check(Integer.valueOf(3).equals(mCycleSeat.invoke(null, 0, false)), "3-step cycle 0->3");
        check(Integer.valueOf(2).equals(mCycleSeat.invoke(null, 3, false)), "3-step cycle 3->2");
        check(Integer.valueOf(1).equals(mCycleSeat.invoke(null, 2, false)), "3-step cycle 2->1");
        check(Integer.valueOf(0).equals(mCycleSeat.invoke(null, 1, false)), "3-step cycle 1->0");
        check(Integer.valueOf(2).equals(mCycleSeat.invoke(null, 0, true)), "2-step cycle 0->2");
        check(Integer.valueOf(1).equals(mCycleSeat.invoke(null, 2, true)), "2-step cycle 2->1");
        check(Integer.valueOf(0).equals(mCycleSeat.invoke(null, 1, true)), "2-step cycle 1->0");

        Method mDecodeSeat = bridgeCls.getDeclaredMethod("decodeSeatState",
                Map.class, String.class, Integer.class, boolean.class, boolean.class);
        mDecodeSeat.setAccessible(true);
        Map<String, String> seatMap = new LinkedHashMap<String, String>();
        mDecodeSeat.invoke(null, seatMap, "driver", Integer.valueOf(5), true, false);
        check("0".equals(seatMap.get("seat_heat.driver")) && "3".equals(seatMap.get("seat_vent.driver")), "seat state 5 -> vent 3");
        seatMap.clear();
        mDecodeSeat.invoke(null, seatMap, "driver", Integer.valueOf(7), true, false);
        check("2".equals(seatMap.get("seat_heat.driver")) && "0".equals(seatMap.get("seat_vent.driver")), "seat state 7 -> heat 2");
        seatMap.clear();
        mDecodeSeat.invoke(null, seatMap, "passenger", Integer.valueOf(2), true, false);
        check("0".equals(seatMap.get("seat_heat.passenger")) && "0".equals(seatMap.get("seat_vent.passenger")), "seat state 2 -> both off");

        Method mNormVent = bridgeCls.getDeclaredMethod("normalizeVentValue", int.class);
        mNormVent.setAccessible(true);
        check(Integer.valueOf(0).equals(mNormVent.invoke(null, 0)), "vent raw 0 -> 0");
        check(Integer.valueOf(1).equals(mNormVent.invoke(null, 2)), "vent raw 2 -> 1");
        check(Integer.valueOf(3).equals(mNormVent.invoke(null, 4)), "vent raw 4 -> 3");

        // 9. SpeedPageView 4 styles (vertical swipe) & 3 modes (tap)
        Class<?> spdCls = Class.forName("com.digilog.sidelauncher.SpeedPageView");
        Method mNextStyle = spdCls.getDeclaredMethod("nextStyleForVerticalDelta", int.class, float.class);
        mNextStyle.setAccessible(true);
        check(Integer.valueOf(1).equals(mNextStyle.invoke(null, 0, -100f)), "swipe up 0->1");
        check(Integer.valueOf(0).equals(mNextStyle.invoke(null, 3, -100f)), "swipe up 3->0 wrap");
        check(Integer.valueOf(3).equals(mNextStyle.invoke(null, 0, 100f)), "swipe down 0->3 wrap");
        check(Integer.valueOf(2).equals(mNextStyle.invoke(null, 2, -20f)), "small jitter stays on 2");

        Method mNextMode = spdCls.getDeclaredMethod("nextMode", int.class);
        mNextMode.setAccessible(true);
        check(Integer.valueOf(1).equals(mNextMode.invoke(null, 0)), "tap mode 0(speed)->1(rpm)");
        check(Integer.valueOf(2).equals(mNextMode.invoke(null, 1)), "tap mode 1(rpm)->2(combo)");
        check(Integer.valueOf(0).equals(mNextMode.invoke(null, 2)), "tap mode 2(combo)->0(speed)");

        // 10. ShortcutsPageView 13-item catalog (incl. rear seat heaters) & slot auto-swap
        Class<?> scCls = Class.forName("com.digilog.sidelauncher.ShortcutsPageView");
        Method mCatSize = scCls.getDeclaredMethod("catalogSize");
        mCatSize.setAccessible(true);
        check(Integer.valueOf(13).equals(mCatSize.invoke(null)), "13 shortcuts in catalog");

        Method mAssignSlot = scCls.getDeclaredMethod("assignSlot", String[].class, int.class, String.class);
        mAssignSlot.setAccessible(true);
        String[] baseSlots = { "climate", "ac", "wheel_heat", "rear_defrost", "seat_heat_driver", "seat_heat_passenger" };
        String[] swapped = (String[]) mAssignSlot.invoke(null, baseSlots, 0, "ac");
        check("ac".equals(swapped[0]) && "climate".equals(swapped[1]), "assignSlot auto-swaps existing shortcut");
        String[] replaced = (String[]) mAssignSlot.invoke(null, baseSlots, 4, "seat_vent_driver");
        check("seat_vent_driver".equals(replaced[4]) && "seat_heat_passenger".equals(replaced[5]), "assignSlot places new shortcut");

        Method mNormSlots = scCls.getDeclaredMethod("normalizeSlots", String[].class);
        mNormSlots.setAccessible(true);
        String[] bad = { "climate", "climate", "unknown_id" };
        String[] norm = (String[]) mNormSlots.invoke(null, (Object) bad);
        check(norm.length == 6 && "climate".equals(norm[0]) && !"climate".equals(norm[1]), "normalizeSlots deduplicates & pads to 6");

        // 11. Protocol command constants for all 11 shortcuts
        Class<?> protoCls = Class.forName("com.digilog.sidelauncher.ipc.SideWidgetProtocol");
        check("climate_set:".equals(protoCls.getField("CMD_CLIMATE_SET_PREFIX").get(null)), "climate_set prefix");
        check("ac_set:".equals(protoCls.getField("CMD_AC_SET_PREFIX").get(null)), "ac_set prefix");
        check("wheel_heat_set:".equals(protoCls.getField("CMD_WHEEL_HEAT_SET_PREFIX").get(null)), "wheel_heat_set prefix");
        check("rear_defrost_set:".equals(protoCls.getField("CMD_REAR_DEFROST_SET_PREFIX").get(null)), "rear_defrost_set prefix");
        check("seat_heat_driver_set:".equals(protoCls.getField("CMD_SEAT_HEAT_DRV_SET_PREFIX").get(null)), "seat_heat_driver_set prefix");
        check("seat_heat_passenger_set:".equals(protoCls.getField("CMD_SEAT_HEAT_PASS_SET_PREFIX").get(null)), "seat_heat_passenger_set prefix");
        check("seat_vent_driver_cycle".equals(protoCls.getField("CMD_SEAT_VENT_DRV_CYCLE").get(null)), "seat_vent_driver_cycle");
        check("seat_vent_passenger_cycle".equals(protoCls.getField("CMD_SEAT_VENT_PASS_CYCLE").get(null)), "seat_vent_passenger_cycle");
        check("climate_front_defrost_toggle".equals(protoCls.getField("CMD_FRONT_DEFROST_TOGGLE").get(null)), "front_defrost_toggle");
        check("climate_recirc_toggle".equals(protoCls.getField("CMD_RECIRC_TOGGLE").get(null)), "recirc_toggle");
        check("door_lock_toggle".equals(protoCls.getField("CMD_DOOR_LOCK_TOGGLE").get(null)), "door_lock_toggle");

        // 12. Standalone dual seat backend: OEM seat code encoding & USM vs B-CAN(BCM+VR) selection
        Method mEncodeSeat = bridgeCls.getDeclaredMethod("encodeSeatCode", boolean.class, int.class, boolean.class);
        mEncodeSeat.setAccessible(true);
        check(Integer.valueOf(2).equals(mEncodeSeat.invoke(null, true, 0, false)), "heat 0 -> 2 (off)");
        check(Integer.valueOf(6).equals(mEncodeSeat.invoke(null, true, 1, false)), "heat 1 -> 6");
        check(Integer.valueOf(7).equals(mEncodeSeat.invoke(null, true, 2, false)), "heat 2 (3-step) -> 7");
        check(Integer.valueOf(8).equals(mEncodeSeat.invoke(null, true, 3, false)), "heat 3 -> 8");
        check(Integer.valueOf(8).equals(mEncodeSeat.invoke(null, true, 2, true)), "heat 2 (2-step) -> 8");
        check(Integer.valueOf(2).equals(mEncodeSeat.invoke(null, false, 0, false)), "vent 0 -> 2 (off)");
        check(Integer.valueOf(3).equals(mEncodeSeat.invoke(null, false, 1, false)), "vent 1 -> 3");
        check(Integer.valueOf(4).equals(mEncodeSeat.invoke(null, false, 2, false)), "vent 2 -> 4");
        check(Integer.valueOf(5).equals(mEncodeSeat.invoke(null, false, 3, false)), "vent 3 -> 5");

        Method mUseUsm = bridgeCls.getDeclaredMethod("shouldUseUsmSeatBackend", Integer.class, Integer.class);
        mUseUsm.setAccessible(true);
        check(Boolean.TRUE.equals(mUseUsm.invoke(null, Integer.valueOf(6), Integer.valueOf(6))), "USM option 6 -> USM backend");
        check(Boolean.TRUE.equals(mUseUsm.invoke(null, Integer.valueOf(1), Integer.valueOf(0))), "USM drv option 1 -> USM backend");
        check(Boolean.FALSE.equals(mUseUsm.invoke(null, Integer.valueOf(0), Integer.valueOf(0))), "USM options 0/0 -> B-CAN BCM+VR backend");
        check(Boolean.FALSE.equals(mUseUsm.invoke(null, Integer.valueOf(-1), null)), "USM options -1/null -> B-CAN BCM+VR backend");

        // 13. fd counter used for the on-car leak log reads this process's /proc/self/fd
        Method mFds = Class.forName("com.digilog.sidelauncher.svc.SideWidgetDaemon").getDeclaredMethod("openFdCount");
        mFds.setAccessible(true);
        if (new java.io.File("/proc/self/fd").isDirectory()) { // absent on Windows hosts
            check(((Integer) mFds.invoke(null)) > 2, "openFdCount sees stdin/out/err");
        }

        // 14. v0.9 Localization (AppLang auto OS detection & user-confirmed KO/EN HEV wording)
        Class<?> langCls = Class.forName("com.digilog.sidelauncher.AppLang");
        Method mResolveKo = langCls.getDeclaredMethod("resolveIsKorean", int.class, String.class);
        mResolveKo.setAccessible(true);
        check(Boolean.TRUE.equals(mResolveKo.invoke(null, 0, "ko")), "auto ko -> Korean");
        check(Boolean.TRUE.equals(mResolveKo.invoke(null, 0, "ko_KR")), "auto ko_KR -> Korean");
        check(Boolean.FALSE.equals(mResolveKo.invoke(null, 0, "en")), "auto en -> English");
        check(Boolean.FALSE.equals(mResolveKo.invoke(null, 0, "de")), "auto de -> English default");
        check(Boolean.TRUE.equals(mResolveKo.invoke(null, 1, "en")), "manual KO overrides en");
        check(Boolean.FALSE.equals(mResolveKo.invoke(null, 2, "ko")), "manual EN overrides ko");

        Method mHevText = langCls.getDeclaredMethod("hevStatusText", String.class, String.class, boolean.class);
        mHevText.setAccessible(true);
        check("대기 (READY)".equals(mHevText.invoke(null, "idle", "", true)), "idle KO");
        check("Ready".equals(mHevText.invoke(null, "idle", "", false)), "idle EN = Ready");
        check("EV 주행 중".equals(mHevText.invoke(null, "ev", "", true)), "ev KO");
        check("EV Mode".equals(mHevText.invoke(null, "ev", "", false)), "ev EN = EV Mode");
        check("하이브리드 주행 중".equals(mHevText.invoke(null, "hybrid", "", true)), "hybrid KO");
        check("Hybrid Mode".equals(mHevText.invoke(null, "hybrid", "", false)), "hybrid EN = Hybrid Mode");
        check("엔진 주행 중".equals(mHevText.invoke(null, "engine", "", true)), "engine KO");
        check("Engine Mode".equals(mHevText.invoke(null, "engine", "", false)), "engine EN = Engine Mode");
        check("충전 중 (회생 제동)".equals(mHevText.invoke(null, "regen", "", true)), "regen KO");
        check("Charging".equals(mHevText.invoke(null, "regen", "", false)), "regen EN = Charging");
        check("Engine Charging".equals(mHevText.invoke(null, "engine_charge", "", false)), "engine_charge EN");
        check("Engine Brake".equals(mHevText.invoke(null, "engine_brake", "", false)), "engine_brake EN");

        // 15. v0.9 HybridPageView drive mode order (SMART / SPORT / ECO) & safe low-fuel detection
        java.lang.reflect.Field fModeOrder = hybCls.getDeclaredField("MODE_NAMES");
        fModeOrder.setAccessible(true);
        String[] modeOrder = (String[]) fModeOrder.get(null);
        check(modeOrder.length == 3
                && "SMART".equals(modeOrder[0])
                && "SPORT".equals(modeOrder[1])
                && "ECO".equals(modeOrder[2]), "2P drive mode order is SMART, SPORT, ECO");

        Method mLowFuel = hybCls.getDeclaredMethod("isLowFuel", int.class, int.class);
        mLowFuel.setAccessible(true);
        check(Boolean.FALSE.equals(mLowFuel.invoke(null, -1, -1)), "unknown fuel (-1, -1) must not trigger low warning");
        check(Boolean.FALSE.equals(mLowFuel.invoke(null, -1, 0)), "unknown level with flag 0 not low");
        check(Boolean.TRUE.equals(mLowFuel.invoke(null, 15, 0)), "fuel 15% is low");
        check(Boolean.FALSE.equals(mLowFuel.invoke(null, 16, 0)), "fuel 16% is normal");
        check(Boolean.TRUE.equals(mLowFuel.invoke(null, 50, 1)), "lowFuelWarn flag=1 forces low warning");

        // 16. v0.9 VehicleBridge read-only fuel telemetry range validators
        Method mValidFuelLvl = bridgeCls.getDeclaredMethod("validFuelLevel", int.class);
        mValidFuelLvl.setAccessible(true);
        Method mValidDte = bridgeCls.getDeclaredMethod("validDistanceToEmpty", int.class);
        mValidDte.setAccessible(true);
        Method mValidLow = bridgeCls.getDeclaredMethod("validLowFuelFlag", int.class);
        mValidLow.setAccessible(true);
        Method mValidAvg = bridgeCls.getDeclaredMethod("validAvgFuel", float.class);
        mValidAvg.setAccessible(true);
        check(Boolean.TRUE.equals(mValidFuelLvl.invoke(null, 0)) && Boolean.TRUE.equals(mValidFuelLvl.invoke(null, 100)), "fuel level 0..100 valid");
        check(Boolean.FALSE.equals(mValidFuelLvl.invoke(null, -1)) && Boolean.FALSE.equals(mValidFuelLvl.invoke(null, 101)), "fuel level out of range invalid");
        check(Boolean.TRUE.equals(mValidDte.invoke(null, 420)) && Boolean.FALSE.equals(mValidDte.invoke(null, 0)) && Boolean.FALSE.equals(mValidDte.invoke(null, 2000)), "fuel DTE 1..1999");
        check(Boolean.TRUE.equals(mValidLow.invoke(null, 0)) && Boolean.TRUE.equals(mValidLow.invoke(null, 1)) && Boolean.FALSE.equals(mValidLow.invoke(null, 2)), "low fuel flag 0/1");
        check(Boolean.TRUE.equals(mValidAvg.invoke(null, 16.4f)) && Boolean.FALSE.equals(mValidAvg.invoke(null, 0.0f)) && Boolean.FALSE.equals(mValidAvg.invoke(null, 120.0f)), "avg fuel 0.1..99.9");

        // 17. v0.9.2 VehicleBridge camera source resolver (ignores sticky reverse when isRearViewOn==false)
        Method mCamSrc = bridgeCls.getDeclaredMethod("resolveCameraSource",
                Boolean.class, Boolean.class, Boolean.class, String.class, boolean.class);
        mCamSrc.setAccessible(true);
        check("rv".equals(mCamSrc.invoke(null, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, AA, false)), "rearView true -> rv");
        check("drvm".equals(mCamSrc.invoke(null, Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, AA, false)), "drvm true -> drvm");
        check("pkg".equals(mCamSrc.invoke(null, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, "com.hkmc.system.app.rearcamera", false)), "camera pkg -> pkg");
        check("".equals(mCamSrc.invoke(null, Boolean.FALSE, Boolean.TRUE, Boolean.FALSE, AA, false)), "sticky reverse ignored when rearView==false");
        check("rev".equals(mCamSrc.invoke(null, null, Boolean.TRUE, Boolean.FALSE, AA, false)), "reverse fallback used when rearView null");
        check("".equals(mCamSrc.invoke(null, null, Boolean.TRUE, Boolean.FALSE, AA, true)), "reverse ignored during rearViewJustCleared grace");

        // 18. v0.9.2 3P 3-color OEM LED scheme (Red: seat/wheel heat, Blue: seat vent, Amber: climate/defrost/lock)
        Method mLedMode = scCls.getDeclaredMethod("ledModeForShortcut", String.class);
        mLedMode.setAccessible(true);
        java.lang.reflect.Field fAmber = scCls.getDeclaredField("LED_AMBER");
        java.lang.reflect.Field fRed = scCls.getDeclaredField("LED_RED");
        java.lang.reflect.Field fBlue = scCls.getDeclaredField("LED_BLUE");
        fAmber.setAccessible(true);
        fRed.setAccessible(true);
        fBlue.setAccessible(true);
        int LED_AMBER = fAmber.getInt(null);
        int LED_RED = fRed.getInt(null);
        int LED_BLUE = fBlue.getInt(null);
        check(Integer.valueOf(LED_RED).equals(mLedMode.invoke(null, "seat_heat_driver")), "driver seat heat -> RED LED");
        check(Integer.valueOf(LED_RED).equals(mLedMode.invoke(null, "seat_heat_passenger")), "passenger seat heat -> RED LED");
        check(Integer.valueOf(LED_RED).equals(mLedMode.invoke(null, "wheel_heat")), "wheel heat -> RED LED");
        check(Integer.valueOf(LED_BLUE).equals(mLedMode.invoke(null, "seat_vent_driver")), "driver seat vent -> BLUE LED");
        check(Integer.valueOf(LED_BLUE).equals(mLedMode.invoke(null, "seat_vent_passenger")), "passenger seat vent -> BLUE LED");
        check(Integer.valueOf(LED_AMBER).equals(mLedMode.invoke(null, "climate")), "climate -> AMBER LED");
        check(Integer.valueOf(LED_AMBER).equals(mLedMode.invoke(null, "front_defrost")), "front defrost -> AMBER LED");
        check(Integer.valueOf(LED_AMBER).equals(mLedMode.invoke(null, "rear_defrost")), "rear defrost -> AMBER LED");

        // 19. v0.9.2 4P MediaInfoStore & BT cover art log parser + WidgetPrefs 4-page count
        Class<?> prefsCls = Class.forName("com.digilog.sidelauncher.WidgetPrefs");
        java.lang.reflect.Field fPageCount = prefsCls.getDeclaredField("PAGE_COUNT");
        fPageCount.setAccessible(true);
        check(fPageCount.getInt(null) == 4, "WidgetPrefs PAGE_COUNT == 4");

        Class<?> mediaCls = Class.forName("com.digilog.sidelauncher.MediaInfoStore");
        Method mSrcOf = mediaCls.getDeclaredMethod("sourceOfAction", String.class);
        mSrcOf.setAccessible(true);
        check("aa".equals(mSrcOf.invoke(null, "com.hkmc.gpmaudio.widgetupdate")), "gpmaudio -> aa");
        check("carplay".equals(mSrcOf.invoke(null, "com.hkmc.dipoaudio.widgetupdate")), "dipoaudio -> carplay");
        check("bt".equals(mSrcOf.invoke(null, "com.hkmc.audio.btaudio.widgetupdate")), "btaudio -> bt");
        check("usb".equals(mSrcOf.invoke(null, "com.hkmc.audio.usb.widgetupdate")), "usb -> usb");
        check("radio".equals(mSrcOf.invoke(null, "com.hkmc.radio.widgetupdate")), "radio -> radio");
        check("radio".equals(mSrcOf.invoke(null, "com.hkmc.radio.dab.widgetupdate")), "dab -> radio");

        Method mFmtClock = mediaCls.getDeclaredMethod("formatClock", long.class);
        mFmtClock.setAccessible(true);
        check("1:05".equals(mFmtClock.invoke(null, 65L)), "clock 65s -> 1:05");
        check("1:02:03".equals(mFmtClock.invoke(null, 3723L)), "clock 3723s -> 1:02:03");

        Method mProg = mediaCls.getDeclaredMethod("computeProgressPermille", long.class, long.class);
        mProg.setAccessible(true);
        check(Integer.valueOf(500).equals(mProg.invoke(null, 100L, 200L)), "progress 100/200 -> 500");
        check(Integer.valueOf(0).equals(mProg.invoke(null, 10L, 0L)), "progress dur 0 -> 0");

        Method mImgPath = mediaCls.getDeclaredMethod("looksLikeImagePath", String.class, String.class);
        mImgPath.setAccessible(true);
        check(Boolean.TRUE.equals(mImgPath.invoke(null, "cover_path", "/mnt/bt_cover_art/0/1.jpg")), "jpg path detected");
        check(Boolean.TRUE.equals(mImgPath.invoke(null, "artwork_uri", "content://com.daudio.gpm/art/1")), "content uri detected");
        check(Boolean.FALSE.equals(mImgPath.invoke(null, "artist_name", "BIBI")), "plain artist not image path");

        Method mBtArt = tailCls.getDeclaredMethod("parseBtArtFilePath", String.class);
        mBtArt.setAccessible(true);
        check("/mnt/bt_cover_art/0/7.jpg".equals(mBtArt.invoke(null,
                "D/BluetoothAvrcpCT( 1234): onGetImageRsp(target:0, filePath=/mnt/bt_cover_art/0/7.jpg, Status=4)")),
                "parseBtArtFilePath extracts /mnt/bt_cover_art path");

        // 20. v0.9.2 Media IPC protocol constants
        check("media_prev".equals(protoCls.getField("CMD_MEDIA_PREV").get(null)), "CMD_MEDIA_PREV");
        check("media_next".equals(protoCls.getField("CMD_MEDIA_NEXT").get(null)), "CMD_MEDIA_NEXT");
        check("media_play_pause".equals(protoCls.getField("CMD_MEDIA_PLAY_PAUSE").get(null)), "CMD_MEDIA_PLAY_PAUSE");
        check("volume_mute_toggle".equals(protoCls.getField("CMD_AUDIO_MUTE_TOGGLE").get(null)), "CMD_AUDIO_MUTE_TOGGLE");
        check("COPY_ART|".equals(protoCls.getField("REQ_COPY_ART_PREFIX").get(null)), "REQ_COPY_ART_PREFIX");

        // 21. v0.9.3 Rear seat heat (LED + IPC), parseTimeToSeconds, LiveAudioAnalyzer band edges, media routing
        check(Integer.valueOf(LED_RED).equals(mLedMode.invoke(null, "seat_heat_rear_left")), "rear left seat heat -> RED LED");
        check(Integer.valueOf(LED_RED).equals(mLedMode.invoke(null, "seat_heat_rear_right")), "rear right seat heat -> RED LED");
        check("seat_heat_rear_left_cycle".equals(protoCls.getField("CMD_SEAT_HEAT_RL_CYCLE").get(null)), "CMD_SEAT_HEAT_RL_CYCLE");
        check("seat_heat_rear_right_cycle".equals(protoCls.getField("CMD_SEAT_HEAT_RR_CYCLE").get(null)), "CMD_SEAT_HEAT_RR_CYCLE");
        check("seat_heat_rear_left_set:".equals(protoCls.getField("CMD_SEAT_HEAT_RL_SET_PREFIX").get(null)), "CMD_SEAT_HEAT_RL_SET_PREFIX");
        check("seat_heat_rear_right_set:".equals(protoCls.getField("CMD_SEAT_HEAT_RR_SET_PREFIX").get(null)), "CMD_SEAT_HEAT_RR_SET_PREFIX");
        check("media_aa_prev".equals(protoCls.getField("CMD_MEDIA_AA_PREV").get(null)), "CMD_MEDIA_AA_PREV");
        check("media_aa_next".equals(protoCls.getField("CMD_MEDIA_AA_NEXT").get(null)), "CMD_MEDIA_AA_NEXT");

        Method mParseTime = mediaCls.getDeclaredMethod("parseTimeToSeconds", String.class, long.class);
        mParseTime.setAccessible(true);
        check(Long.valueOf(205L).equals(mParseTime.invoke(null, "3:25", -1L)), "parseTime 3:25 -> 205");
        check(Long.valueOf(3723L).equals(mParseTime.invoke(null, "01:02:03", -1L)), "parseTime 01:02:03 -> 3723");
        check(Long.valueOf(120L).equals(mParseTime.invoke(null, "120000", -1L)), "parseTime 120000ms -> 120");
        check(Long.valueOf(95L).equals(mParseTime.invoke(null, "95", 200L)), "parseTime 95s -> 95");
        check(Long.valueOf(-1L).equals(mParseTime.invoke(null, "--:--", -1L)), "parseTime --:-- -> -1");

        Class<?> eqCls = Class.forName("com.digilog.sidelauncher.LiveAudioAnalyzer");
        Method mBandEdges = eqCls.getDeclaredMethod("computeBandEdges", int.class, float.class);
        mBandEdges.setAccessible(true);
        int[] edges = (int[]) mBandEdges.invoke(null, 512, 43.066f);
        check(edges != null && edges.length == 25, "LiveAudioAnalyzer computeBandEdges length == 25");
        boolean monotonic = edges != null && edges[0] >= 1;
        if (edges != null) {
            for (int i = 1; i < edges.length; i++) {
                if (edges[i] <= edges[i - 1]) {
                    monotonic = false;
                    break;
                }
            }
        }
        check(monotonic, "LiveAudioAnalyzer band edges strictly increasing");

        Method mMediaRoute = svcCls.getDeclaredMethod("resolveMediaDaemonCommand", String.class, String.class, boolean.class);
        mMediaRoute.setAccessible(true);
        check("media_aa_prev".equals(mMediaRoute.invoke(null, "media_prev", "aa", true)), "AA prev -> media_aa_prev");
        check("media_aa_next".equals(mMediaRoute.invoke(null, "media_next", "aa", true)), "AA next -> media_aa_next");
        check("media_aa_play_pause".equals(mMediaRoute.invoke(null, "media_play_pause", "aa", true)), "AA play/pause -> media_aa_play_pause");
        check("media_aa_play_pause".equals(mMediaRoute.invoke(null, "media_play_pause", "", true)), "AA fg empty source play/pause -> media_aa_play_pause");
        check("media_prev".equals(mMediaRoute.invoke(null, "media_prev", "bt", false)), "BT prev -> media_prev");
        check("volume_mute_toggle".equals(mMediaRoute.invoke(null, "media_play_pause", "radio", false)), "Radio play/pause -> mute toggle");

        Class<?> vbCls = Class.forName("com.digilog.sidelauncher.svc.VehicleBridge");
        Method mAaKey = vbCls.getDeclaredMethod("selectAaPlayPauseKeyCode", Boolean.class);
        mAaKey.setAccessible(true);
        check(Integer.valueOf(232).equals(mAaKey.invoke(null, Boolean.TRUE)), "AA AV-OFF -> KEYCODE_POWER_AVN (232)");
        check(Integer.valueOf(91).equals(mAaKey.invoke(null, Boolean.FALSE)), "AA AV-ON -> KEYCODE_MUTE (91)");
        check(Integer.valueOf(91).equals(mAaKey.invoke(null, new Object[] { null })), "AA unknown -> KEYCODE_MUTE (91)");

        // 22. v0.9.5.1 3-state AA play/pause routing & Phone Projection takeover protection
        check("media_aa_play".equals(protoCls.getField("CMD_MEDIA_AA_PLAY").get(null)), "CMD_MEDIA_AA_PLAY");
        check("media_aa_pause".equals(protoCls.getField("CMD_MEDIA_AA_PAUSE").get(null)), "CMD_MEDIA_AA_PAUSE");

        Method mMediaRoute4 = svcCls.getDeclaredMethod("resolveMediaDaemonCommand",
                String.class, String.class, boolean.class, boolean.class);
        mMediaRoute4.setAccessible(true);
        check("media_aa_play".equals(mMediaRoute4.invoke(null, "media_play_pause", "aa", true, false)),
                "AA stopped play/pause -> media_aa_play");
        check("media_aa_pause".equals(mMediaRoute4.invoke(null, "media_play_pause", "aa", true, true)),
                "AA playing play/pause -> media_aa_pause");

        Method mAaKey3 = vbCls.getDeclaredMethod("selectAaPlayPauseKeyCode", Boolean.class, Boolean.class, boolean.class);
        mAaKey3.setAccessible(true);
        check(Integer.valueOf(91).equals(mAaKey3.invoke(null, Boolean.FALSE, Boolean.FALSE, false)),
                "AA playing -> pause uses KEYCODE_MUTE (91)");
        check(Integer.valueOf(91).equals(mAaKey3.invoke(null, Boolean.FALSE, Boolean.TRUE, true)),
                "AA muted-paused -> play uses KEYCODE_MUTE (91) to unmute & resume");
        check(Integer.valueOf(232).equals(mAaKey3.invoke(null, Boolean.FALSE, Boolean.FALSE, true)),
                "AA unmuted standby -> play uses KEYCODE_POWER_AVN (232) to start playback");
        check(Integer.valueOf(232).equals(mAaKey3.invoke(null, Boolean.TRUE, Boolean.TRUE, true)),
                "AA AV-OFF -> play uses KEYCODE_POWER_AVN (232)");

        Method mTakeOver = mediaCls.getDeclaredMethod("shouldTakeOverSource",
                String.class, String.class, boolean.class, boolean.class, boolean.class, boolean.class);
        mTakeOver.setAccessible(true);
        check(Boolean.FALSE.equals(mTakeOver.invoke(null, "aa", "bt", false, false, true, false)),
                "idle BT must not hijack default Phone Projection");
        check(Boolean.FALSE.equals(mTakeOver.invoke(null, "aa", "radio", false, false, true, false)),
                "idle Radio must not hijack default Phone Projection");
        check(Boolean.TRUE.equals(mTakeOver.invoke(null, "aa", "bt", true, false, false, true)),
                "actively playing BT takes over even from pinned source");
        check(Boolean.FALSE.equals(mTakeOver.invoke(null, "bt", "usb", false, false, true, true)),
                "idle USB must not hijack manually selected BT");
        check(Boolean.TRUE.equals(mTakeOver.invoke(null, "aa", "carplay", false, false, false, false)),
                "idle CarPlay can align with idle AA projection");

        System.out.println("ok  SideWidgetHostTest: all " + assertions + " assertions passed");
    }
}

