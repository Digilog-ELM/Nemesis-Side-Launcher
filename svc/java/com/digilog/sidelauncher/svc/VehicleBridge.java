package com.digilog.sidelauncher.svc;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

import com.digilog.sidelauncher.ipc.SideWidgetProtocol;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Standalone direct OEM Binder vehicle bridge for Gen5W SideLauncher (no HMG-API dependency).
 * Reads speed, RPM, gear, HEV battery & fuel gauge, drive mode, climate, heaters, seats, audio mute,
 * and sends shortcut & media transport commands directly via runtime-resolved Gen5W Binder / InputManager.
 */
final class VehicleBridge {
    private static final String SVC_HSCAN = "tm_hscan_service";
    private static final String IFACE_HSCAN = "com.hkmc.telematics.hscan.tm_interface.ITM_HSCANService";
    private static final String JAR_HSCAN = "/system/framework/com.hkmc.ext.hcan.jar";

    private static final String SVC_SYSTEM = "com.hkmc.micom.system";
    private static final String IFACE_SYSTEM = "com.hkmc.micom.ISystemService";

    private static final String SVC_DATC = "com.hkmc.micom.datc";
    private static final String IFACE_DATC = "com.hkmc.datc.IDATCService";

    private static final String SVC_HEV = "com.hkmc.micom.hev";
    private static final String IFACE_HEV = "com.hkmc.hev.IHEVService";

    private static final String SVC_BCM = "com.hkmc.micom.bcm";
    private static final String IFACE_BCM = "com.hkmc.bcm.IBCMService";
    private static final String IFACE_BCM_LISTENER = "com.hkmc.bcm.IBCMListener";

    private static final String SVC_USM = "com.hkmc.micom.usm";
    private static final String IFACE_USM = "com.hkmc.usm.IUSMService";

    private static final String SVC_VR = "com.hkmc.vr";
    private static final String IFACE_VR = "com.hkmc.vr.IVRService";

    private static final String SVC_MODE = "com.hkmc.micom.mode";
    private static final String IFACE_MODE = "com.hkmc.mode.IModeManager";

    private static final String SVC_PGS = "com.hkmc.micom.pgs";
    private static final String IFACE_PGS = "com.hkmc.pgs.IPgsService";

    private static final String SVC_AUDIO = "com.hkmc.micom.audiosetup";
    private static final String IFACE_AUDIO = "com.hkmc.media.IMicomAudioService";

    // Verified HKMC Gen5W front-panel SEEK keys (music: next/prev track, radio: next/prev channel)
    private static final int KEYCODE_HKMC_SEEK_UP = 225;
    private static final int KEYCODE_HKMC_SEEK_DOWN = 226;
    // Verified HKMC Gen5W steering-wheel & dial keys for Android Auto (AAProjection GalReceiverService)
    private static final int KEYCODE_HKMC_STEERING_PREV = KeyEvent.KEYCODE_CHANNEL_UP;   // 166 -> AA sendKeyEvent(88)
    private static final int KEYCODE_HKMC_STEERING_NEXT = KeyEvent.KEYCODE_CHANNEL_DOWN; // 167 -> AA sendKeyEvent(87)
    private static final int KEYCODE_HKMC_STEERING_MUTE = KeyEvent.KEYCODE_MUTE;         // 91  -> ModeManager Toggle Mute -> AA onMute(127/126)
    private static final int KEYCODE_HKMC_POWER_AVN = 232;                               // 232 -> ModeManager AV ON/OFF -> AA onAVOn(126)

    static final class DisplayState {
        final String fgPackage;
        final boolean aaForeground;
        final boolean cameraActive;
        final boolean screenOff;
        final String cameraSource;

        DisplayState(String fgPackage, boolean aaForeground, boolean cameraActive, boolean screenOff, String cameraSource) {
            this.fgPackage = fgPackage == null ? "" : fgPackage;
            this.aaForeground = aaForeground;
            this.cameraActive = cameraActive;
            this.screenOff = screenOff;
            this.cameraSource = cameraSource == null ? "" : cameraSource;
        }
    }

    static boolean isAndroidAutoPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String low = pkg.toLowerCase(Locale.US);
        return "com.google.android.projection.sink".equals(low)
                || low.startsWith("com.google.android.projection.sink");
    }

    static boolean isCarPlayPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String low = pkg.toLowerCase(Locale.US);
        return low.startsWith("com.daudio.app.dipo");
    }

    // CarPlay full screen (split off, 1920 wide) covers the right slot itself, so hide there.
    static boolean projectionForeground(String pkg, boolean carPlayFull) {
        return isAndroidAutoPackage(pkg) || (isCarPlayPackage(pkg) && !carPlayFull);
    }

    static boolean isCameraPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String low = pkg.toLowerCase(Locale.US);
        return low.contains("rearcamera")
                || low.contains("camerapreview")
                || low.contains("svm")
                || low.contains("drvm")
                || low.endsWith(".camera");
    }

    private static final int MISSING_TX = -2;
    private static final int MAX_OUT_ARRAY_BYTES = 64 * 1024;
    private static final int FB_BCM_ON_DOOR_ALL = 2;
    private static final int FB_BCM_ON_DOOR_LOCK = 3;
    private static final int FB_BCM_ON_SEAT_HEAT = 8;
    private static final int FB_BCM_ON_SEAT_VENT = 9;
    private static final int FB_BCM_ON_DRV_SEAT_HEAT = 25;
    private static final int FB_BCM_ON_AST_SEAT_HEAT = 26;
    private static final int FB_BCM_ON_DRIVE_MODE = 15;
    private static final int FB_BCM_ON_REMOTE_HEAT = 20;
    private static final int FB_BCM_ON_DIGITAL_KEY = 37;
    private static final int FB_BCM_ON_MODEM_INFO = 39;

    // HEV_SYSTEM_MODE (flag 6) verified against HKMC_TAppHEV array_energy_flow_mode (Gen5W KOR)
    // and probe2 live samples:
    //   0,1: idle (대기 READY)
    //   2: EV driving (EV 주행 중)
    //   3: hybrid driving (하이브리드 주행 중)
    //   4: engine driving (엔진 주행 중)
    //   6: regen braking charging (충전 중 (회생 제동))
    //   5,8,9,10,11: engine charging (엔진 충전 중)
    //   7: engine braking (엔진 브레이크)
    static String hevModeCodeName(int mode) {
        switch (mode) {
            case 0:
            case 1: return "idle";
            case 2: return "ev";
            case 3: return "hybrid";
            case 4: return "engine";
            case 6: return "regen";
            case 7: return "engine_brake";
            case 5:
            case 8:
            case 9:
            case 10:
            case 11: return "engine_charge";
            default: return "idle";
        }
    }

    static String hevModeLabelKo(int mode) {
        switch (mode) {
            case 0:
            case 1: return "\ub300\uae30 (READY)";
            case 2: return "EV \uc8fc\ud589 \uc911";
            case 3: return "\ud558\uc774\ube0c\ub9ac\ub4dc \uc8fc\ud589 \uc911";
            case 4: return "\uc5d4\uc9c4 \uc8fc\ud589 \uc911";
            case 6: return "\ucda9\uc804 \uc911 (\ud68c\uc0dd \uc81c\ub3d9)";
            case 7: return "\uc5d4\uc9c4 \ube0c\ub808\uc774\ud06c";
            case 5:
            case 8:
            case 9:
            case 10:
            case 11: return "\uc5d4\uc9c4 \ucda9\uc804 \uc911";
            default: return "\ub300\uae30 (READY)";
        }
    }

    static final class CommandReply {
        final boolean ok;
        final String message;
        // state the car should now be in; the daemon shows it until the car reports it (or 3s pass)
        final String key;
        final String value;

        CommandReply(boolean ok, String message) {
            this(ok, message, null, null);
        }

        CommandReply(boolean ok, String message, String key, String value) {
            this.ok = ok;
            this.message = message == null ? "" : message;
            this.key = ok ? key : null;
            this.value = value;
        }
    }

    private static final class TxEntry {
        final int code;
        final Class<?> returnType;

        TxEntry(int code, Class<?> returnType) {
            this.code = code;
            this.returnType = returnType;
        }
    }

    private final Map<String, IBinder> binderCache = new HashMap<String, IBinder>();
    private final Map<String, TxEntry> txCache = new HashMap<String, TxEntry>();
    private final Map<String, Integer> cachedHevFlags = new HashMap<String, Integer>();
    private Method mGetService;
    private ClassLoader hscanLoader;

    // Verified RPM getter (tm_hscan_service setCanSignalValue(CAN_GET_RPM == 3, 0))
    private Object rpmService;
    private Method rpmGetter;
    private int rpmSignalType = -1;
    private long rpmRetryAtMs = 0L;

    private volatile int lastKnownFanStep = 3;
    private static final long HEV_STATUS_POLL_MS = 1000L;
    private long lastHevStatusPollMs = 0L;
    private final Map<String, String> lastHevStatus = new LinkedHashMap<String, String>();

    interface CallbackWakeListener {
        void onVehicleCallbackUpdated();
    }

    private CallbackWakeListener wakeListener;

    void setCallbackWakeListener(CallbackWakeListener l) {
        this.wakeListener = l;
    }

    private void notifyWake() {
        CallbackWakeListener l = wakeListener;
        if (l != null) l.onVehicleCallbackUpdated();
    }

    private Boolean cachedDrvTwoStep = null;
    private Boolean cachedAstTwoStep = null;
    private Boolean cachedRlTwoStep = null;
    private Boolean cachedRrTwoStep = null;
    private Boolean cachedUsmSeatBackend = null;
    private volatile String lastSeatBackendTag = "auto";
    private volatile String lastMediaCmdDiag = "";

    private IBinder registeredBcmService;
    private IBinder bcmListenerToken;
    private IBinder bcmListenerBinder;
    private volatile int txBcmDoorAll = -1;
    private volatile int txBcmDoorLock = -1;
    private volatile int txBcmSeatHeat = -1;
    private volatile int txBcmSeatVent = -1;
    private volatile int txBcmDrvSeatHeat = -1;
    private volatile int txBcmAstSeatHeat = -1;
    private volatile int txBcmDriveMode = -1;
    private volatile int txBcmRemoteHeat = -1;
    private volatile int txBcmDigitalKey = -1;
    private volatile int txBcmModemInfo = -1;

    private volatile int bcmWheelHeat = -1;
    private volatile int bcmDefogger = -1;
    private volatile boolean bcmRemoteHeatSeen = false;
    private volatile int bcmSeatHeatDrv = -1;
    private volatile int bcmSeatHeatAst = -1;
    private volatile int bcmSeatHeatRl = -1;
    private volatile int bcmSeatHeatRr = -1;
    private volatile int bcmSeatVentDrv = -1;
    private volatile int bcmSeatVentAst = -1;
    private volatile int bcmLockState = -1;
    private volatile int bcmUnlockFl = -1;
    private volatile int bcmUnlockFr = -1;
    private volatile int bcmUnlockRl = -1;
    private volatile int bcmUnlockRr = -1;
    private volatile int bcmDriveModeCode = -1;

    private Object amService;
    private Method mAmGetTasks;

    @SuppressWarnings("unchecked")
    private String getTopTaskPackageViaActivityManager() {
        try {
            if (amService == null) {
                Class<?> amn = Class.forName("android.app.ActivityManagerNative");
                amService = amn.getMethod("getDefault").invoke(null);
                if (amService != null) {
                    Class<?> iam = Class.forName("android.app.IActivityManager");
                    for (Method m : iam.getMethods()) {
                        if ("getTasks".equals(m.getName()) && m.getParameterTypes().length >= 2) {
                            mAmGetTasks = m;
                            break;
                        }
                    }
                }
            }
            if (amService != null && mAmGetTasks != null) {
                int pc = mAmGetTasks.getParameterTypes().length;
                Object listObj;
                if (pc == 3) {
                    listObj = mAmGetTasks.invoke(amService, Integer.valueOf(1), Integer.valueOf(0), null);
                } else {
                    listObj = mAmGetTasks.invoke(amService, Integer.valueOf(1), Integer.valueOf(0));
                }
                if (listObj instanceof java.util.List) {
                    java.util.List<?> list = (java.util.List<?>) listObj;
                    if (!list.isEmpty()) {
                        Object first = list.get(0);
                        if (first instanceof android.app.ActivityManager.RunningTaskInfo) {
                            android.app.ActivityManager.RunningTaskInfo ti =
                                    (android.app.ActivityManager.RunningTaskInfo) first;
                            if (ti.topActivity != null && ti.topActivity.getPackageName() != null) {
                                return ti.topActivity.getPackageName();
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            amService = null;
            mAmGetTasks = null;
        }
        return null;
    }

    /**
     * Resolves which source reports camera active ("" if inactive).
     * IModeManager.isRearViewOn() is authoritative for the hardware rear-view layer:
     * when it explicitly reports FALSE (and DRVM is not on), a lagging/sticky IPgsService.isReverseStatus()
     * must not keep cameraActive stuck true after camera exit.
     */
    static String resolveCameraSource(Boolean rearView, Boolean reverse, Boolean drvm,
                                      String fgPkg, boolean rearViewJustCleared) {
        if (Boolean.TRUE.equals(rearView)) return "rv";
        if (Boolean.TRUE.equals(drvm)) return "drvm";
        if (isCameraPackage(fgPkg)) return "pkg";
        if (Boolean.TRUE.equals(reverse) && !Boolean.FALSE.equals(rearView) && !rearViewJustCleared) {
            return "rev";
        }
        return "";
    }

    DisplayState readDisplayState(boolean carPlayFull, boolean rearViewJustCleared) {
        // Real Android top task first (IModeManager does NOT update when returning to custom/stock Home!)
        String fg = getTopTaskPackageViaActivityManager();
        if (fg == null || fg.isEmpty()) {
            fg = callStringNoArg(SVC_MODE, IFACE_MODE, "getForegroundPackageName", false);
        }
        if (fg == null) fg = "";
        Boolean rearView = callBooleanNoArg(SVC_MODE, IFACE_MODE, "isRearViewOn", false);
        Boolean screenOn = callBooleanNoArg(SVC_MODE, IFACE_MODE, "isScreenOn", false);
        Boolean reverse = callBooleanNoArg(SVC_PGS, IFACE_PGS, "isReverseStatus", false);
        Boolean drvm = callBooleanNoArg(SVC_PGS, IFACE_PGS, "isDrivingRearViewOn", false);

        String camSrc = resolveCameraSource(rearView, reverse, drvm, fg, rearViewJustCleared);
        boolean cameraActive = !camSrc.isEmpty();
        // Keep aaForeground true whenever AA/CarPlay is the top Android task; SideWidgetService decides
        // whether to hide during hardware camera based on window layer (L17/L19/L3 stay safely under L20).
        boolean aaFg = projectionForeground(fg, carPlayFull);
        boolean screenOff = Boolean.FALSE.equals(screenOn);
        return new DisplayState(fg, aaFg, cameraActive, screenOff, camSrc);
    }

    void pollFast(Map<String, String> out) {
        Float spd = callFloatArgByte(SVC_HSCAN, IFACE_HSCAN, "getCarSpeed", (byte) 0, true);
        if (spd != null && !Float.isNaN(spd) && spd >= 0f && spd < 400f) {
            out.put("speed", formatCompactFloat(spd));
        }
        Integer gearP = callIntNoArg(SVC_SYSTEM, IFACE_SYSTEM, "getGearPStatus", false);
        if (gearP != null && (gearP == 0 || gearP == 1)) {
            out.put("gear.park", gearP == 1 ? "1" : "0");
        }
        Boolean reverse = callBooleanNoArg(SVC_PGS, IFACE_PGS, "isReverseStatus", false);
        if (reverse != null) {
            out.put("gear.reverse", reverse ? "1" : "0");
        }
    }

    /** Direct HSCAN speed read for Page 1 fast gauge path (50ms). */
    Float readSpeed() {
        Float spd = callFloatArgByte(SVC_HSCAN, IFACE_HSCAN, "getCarSpeed", (byte) 0, true);
        return (spd != null && !Float.isNaN(spd) && spd >= 0f && spd < 400f) ? spd : null;
    }

    /**
     * Reads engine RPM from tm_hscan_service via setCanSignalValue(CAN_GET_RPM == 3, 0).
     * Safety invariants: verifies descriptor, CAN_GET_RPM == 3 constant, and float return type
     * before calling, and never calls any other set/request method or signal type.
     */
    synchronized Float readRpm() {
        try {
            if (rpmGetter == null) {
                if (SystemClock.elapsedRealtime() < rpmRetryAtMs) return null;
                connectRpm();
            }
            float v = ((Number) rpmGetter.invoke(rpmService, Integer.valueOf(rpmSignalType), Integer.valueOf(0))).floatValue();
            if (Float.isNaN(v) || v < 0f || v > 12000f) return null;
            return Float.valueOf(v);
        } catch (Throwable t) {
            rpmGetter = null;
            rpmService = null;
            rpmSignalType = -1;
            rpmRetryAtMs = SystemClock.elapsedRealtime() + 3000L;
            return null;
        }
    }

    private void connectRpm() throws Exception {
        IBinder b = getBinder(SVC_HSCAN);
        if (b == null) throw new IllegalStateException("no tm_hscan_service");
        if (!IFACE_HSCAN.equals(b.getInterfaceDescriptor())) {
            throw new IllegalStateException("hscan descriptor mismatch");
        }
        ClassLoader cl = getInterfaceLoader(true);
        Class<?> typeCls = Class.forName("com.hkmc.telematics.hscan.tm_interface.TM_HSCANAdapter$CAN_SIGNAL_TYPE", true, cl);
        int t = typeCls.getField("CAN_GET_RPM").getByte(null);
        if (t != 3) throw new IllegalStateException("CAN_GET_RPM != 3");
        Object svc = Class.forName(IFACE_HSCAN + "$Stub", true, cl)
                .getMethod("asInterface", IBinder.class).invoke(null, b);
        Method m = Class.forName(IFACE_HSCAN, true, cl)
                .getMethod("setCanSignalValue", int.class, int.class);
        if (m.getReturnType() != float.class) throw new IllegalStateException("unexpected return type");
        rpmSignalType = t;
        rpmService = svc;
        rpmGetter = m;
    }

    void pollExtended(Map<String, String> out) {
        ensureBcmListenerRegistered();

        // Direct HSCAN SOC if vehicle supports it (kept as fallback; 2P prefers hev.battery_level 0..8)
        Float soc = callNumericNoArgAsFloat(SVC_HSCAN, IFACE_HSCAN, "remainBatteryPercentage", true);
        if (soc != null && !Float.isNaN(soc) && soc > 0f && soc <= 100f) {
            out.put("hv.soc", formatCompactFloat(soc));
        }

        // Gen5W IHEVService (throttled to 1 Hz to keep stock HEVService log clean)
        pollHevStatus(out);

        // DATC Climate ON/OFF, A/C, front defrost, recirc, and fan speed memory
        Float fOn = callDatcStatus(12);
        if (fOn != null && !Float.isNaN(fOn) && fOn >= 0f) {
            out.put("climate.on", Math.round(fOn) == 1 ? "1" : "0");
        }
        Float fAc = callDatcStatus(9);
        if (fAc != null && !Float.isNaN(fAc) && fAc >= 0f) {
            out.put("climate.ac", Math.round(fAc) == 1 ? "1" : "0");
        }
        Float fFrontDef = callDatcStatus(10);
        if (fFrontDef != null && !Float.isNaN(fFrontDef) && fFrontDef >= 0f) {
            out.put("climate.front_defrost", Math.round(fFrontDef) == 1 ? "1" : "0");
        }
        Float fRecirc = callDatcStatus(11);
        if (fRecirc != null && !Float.isNaN(fRecirc) && fRecirc >= 0f) {
            out.put("climate.recirc", Math.round(fRecirc) == 1 ? "1" : "0");
        }
        Float fFan = callDatcStatus(5);
        if (fFan != null && !Float.isNaN(fFan) && fFan >= 0f) {
            int raw = Math.round(fFan);
            if (raw >= 2 && raw <= 9) {
                lastKnownFanStep = raw - 1;
            }
        }

        // Steering wheel heat & rear defogger: ONLY write from live BCM callback when actually received
        // (Do NOT read USM getSWRC_SteeringwheelHeatIndStep1/2 on Gen5W: it returns 0 and overwrites HMG-API!)
        if (bcmRemoteHeatSeen && bcmWheelHeat >= 0) {
            out.put("wheel_heat", bcmWheelHeat > 0 ? "1" : "0");
        }
        if (bcmRemoteHeatSeen && bcmDefogger >= 0) {
            out.put("defogger", bcmDefogger > 0 ? "1" : "0");
        }

        // Front seat heaters & ventilations (driver & passenger): BCM -> USM -> live BCM listener callbacks
        boolean drvTwoStep = isSeatTwoStep("driver");
        Integer drvSeatBcm = callIntNoArg(SVC_BCM, IFACE_BCM, "getDrvSeatHeatState", false);
        Integer drvSeat = drvSeatBcm;
        if (!isValidSeatState(drvSeat)) {
            drvSeat = callIntNoArg(SVC_USM, IFACE_USM, "getFrontSeatHeat_DrvState", false);
        }
        if (isValidSeatState(drvSeat)) {
            decodeSeatState(out, "driver", drvSeat, true, drvTwoStep);
        } else if (bcmSeatHeatDrv >= 0) {
            out.put("seat_heat.driver", String.valueOf(decodeSeatCallbackValue(bcmSeatHeatDrv, drvTwoStep)));
        }
        if (bcmSeatVentDrv >= 0 && (drvSeat == null || drvSeat == 2)) {
            out.put("seat_vent.driver", String.valueOf(normalizeVentValue(bcmSeatVentDrv)));
        }

        boolean astTwoStep = isSeatTwoStep("passenger");
        Integer astSeatBcm = callIntNoArg(SVC_BCM, IFACE_BCM, "getAstSeatHeatState", false);
        Integer astSeat = astSeatBcm;
        if (!isValidSeatState(astSeat)) {
            astSeat = callIntNoArg(SVC_USM, IFACE_USM, "getFrontSeatHeat_AstState", false);
        }
        if (isValidSeatState(astSeat)) {
            decodeSeatState(out, "passenger", astSeat, true, astTwoStep);
        } else if (bcmSeatHeatAst >= 0) {
            out.put("seat_heat.passenger", String.valueOf(decodeSeatCallbackValue(bcmSeatHeatAst, astTwoStep)));
        }
        if (bcmSeatVentAst >= 0 && (astSeat == null || astSeat == 2)) {
            out.put("seat_vent.passenger", String.valueOf(normalizeVentValue(bcmSeatVentAst)));
        }

        // Rear seat heaters (2nd row left/right): BCM -> USM -> live BCM callback
        boolean rlTwoStep = isSeatTwoStep("rear_left");
        Integer rlSeatBcm = callIntNoArg(SVC_BCM, IFACE_BCM, "getRLSeatHeatState", false);
        Integer rlSeat = rlSeatBcm;
        if (!isValidSeatState(rlSeat)) {
            rlSeat = callIntNoArg(SVC_USM, IFACE_USM, "getRearSeatHeat_LeftState", false);
        }
        if (isValidSeatState(rlSeat)) {
            decodeSeatState(out, "rear_left", rlSeat, false, rlTwoStep);
        } else if (bcmSeatHeatRl >= 0) {
            out.put("seat_heat.rear_left", String.valueOf(decodeSeatCallbackValue(bcmSeatHeatRl, rlTwoStep)));
        }

        boolean rrTwoStep = isSeatTwoStep("rear_right");
        Integer rrSeatBcm = callIntNoArg(SVC_BCM, IFACE_BCM, "getRRSeatHeatState", false);
        Integer rrSeat = rrSeatBcm;
        if (!isValidSeatState(rrSeat)) {
            rrSeat = callIntNoArg(SVC_USM, IFACE_USM, "getRearSeatHeat_RightState", false);
        }
        if (isValidSeatState(rrSeat)) {
            decodeSeatState(out, "rear_right", rrSeat, false, rrTwoStep);
        } else if (bcmSeatHeatRr >= 0) {
            out.put("seat_heat.rear_right", String.valueOf(decodeSeatCallbackValue(bcmSeatHeatRr, rrTwoStep)));
        }

        // Door lock state from IBCMListener (0 = locked -> "1", 1 = unlocked -> "0")
        if (bcmLockState == 0 || bcmLockState == 1) {
            out.put("door.lock_state", bcmLockState == 0 ? "1" : "0");
        } else if (bcmUnlockFl == 0 || bcmUnlockFl == 1) {
            boolean anyUnlocked = (bcmUnlockFl == 1) || (bcmUnlockFr == 1)
                    || (bcmUnlockRl == 1) || (bcmUnlockRr == 1);
            out.put("door.lock_state", anyUnlocked ? "0" : "1");
        }

        // Compact diagnostic raw snapshot for SettingsActivity
        out.put("diag.raw", "bcmReg=" + (registeredBcmService != null ? 1 : 0)
                + " seat=" + lastSeatBackendTag
                + " drv=" + (drvSeatBcm != null ? drvSeatBcm : -1) + "/" + bcmSeatHeatDrv + "v" + bcmSeatVentDrv
                + " ast=" + (astSeatBcm != null ? astSeatBcm : -1) + "/" + bcmSeatHeatAst + "v" + bcmSeatVentAst
                + " rl=" + (rlSeatBcm != null ? rlSeatBcm : -1) + "/" + bcmSeatHeatRl
                + " rr=" + (rrSeatBcm != null ? rrSeatBcm : -1) + "/" + bcmSeatHeatRr
                + " whl=" + bcmWheelHeat + " dfg=" + bcmDefogger + " lck=" + bcmLockState);
        if (!lastMediaCmdDiag.isEmpty()) {
            out.put("diag.media_cmd", lastMediaCmdDiag);
        }

        // Audio mute state for Page 4 Radio/AA mute indicator
        Integer mutedState = callIntNoArg(SVC_AUDIO, IFACE_AUDIO, "getUserMuteState", false);
        if (mutedState != null && (mutedState == 0 || mutedState == 1)) {
            out.put("audio.muted", mutedState != 0 ? "1" : "0");
        }

        // Initial/live drive mode from BCM callback (answers getDriveMode() on startup!)
        if (bcmDriveModeCode > 0) {
            String dmName = SplitScreenLogTail.driveModeName(bcmDriveModeCode);
            if (dmName != null) {
                out.put("drive.mode_code", String.valueOf(bcmDriveModeCode));
                out.put("drive.mode", dmName);
            }
        }
    }

    /** New ignition cycle: forget last trip's mode (car starts in ECO) and ask BCM for the real one. */
    void resetDriveMode() {
        bcmDriveModeCode = 2;
        try {
            callVoidNoArg(SVC_BCM, IFACE_BCM, "getDriveMode");
        } catch (Throwable ignored) {
        }
    }

    CommandReply executeCommand(String rawCmd, Map<String, String> snap) {
        String cmd = rawCmd == null ? "" : rawCmd.trim().toLowerCase(Locale.US);
        Map<String, String> cur = snap != null ? snap : new HashMap<String, String>();
        try {
            // Explicit target-state commands first (zero stale-snapshot double-toggle!)
            if (cmd.startsWith(SideWidgetProtocol.CMD_CLIMATE_SET_PREFIX)) {
                boolean wantOn = "1".equals(cmd.substring(SideWidgetProtocol.CMD_CLIMATE_SET_PREFIX.length()).trim());
                return applyClimatePower(wantOn);
            }
            if (cmd.startsWith(SideWidgetProtocol.CMD_AC_SET_PREFIX)) {
                boolean wantOn = "1".equals(cmd.substring(SideWidgetProtocol.CMD_AC_SET_PREFIX.length()).trim());
                boolean ok = callDatcSetVr(9, wantOn ? 1 : 0, 0) || callDatcSetFront(9, wantOn ? 1 : 0);
                return new CommandReply(ok, ok ? ("에어컨 " + (wantOn ? "ON" : "OFF")) : "DATC 오류", "climate.ac", wantOn ? "1" : "0");
            }
            if (cmd.startsWith(SideWidgetProtocol.CMD_FRONT_DEFROST_SET_PREFIX)) {
                boolean wantOn = "1".equals(cmd.substring(SideWidgetProtocol.CMD_FRONT_DEFROST_SET_PREFIX.length()).trim());
                boolean ok = callDatcSetVr(10, wantOn ? 1 : 0, 0);
                return new CommandReply(ok, ok ? ("앞유리 성에 " + (wantOn ? "ON" : "OFF")) : "DATC 오류", "climate.front_defrost", wantOn ? "1" : "0");
            }
            if (cmd.startsWith(SideWidgetProtocol.CMD_RECIRC_SET_PREFIX)) {
                boolean wantOn = "1".equals(cmd.substring(SideWidgetProtocol.CMD_RECIRC_SET_PREFIX.length()).trim());
                boolean ok = callDatcSetVr(11, wantOn ? 1 : 2, 0);
                return new CommandReply(ok, ok ? (wantOn ? "내기 순환" : "외기 유입") : "DATC 오류", "climate.recirc", wantOn ? "1" : "0");
            }
            if (cmd.startsWith(SideWidgetProtocol.CMD_DOOR_LOCK_SET_PREFIX)) {
                boolean wantLock = "1".equals(cmd.substring(SideWidgetProtocol.CMD_DOOR_LOCK_SET_PREFIX.length()).trim());
                return applyDoorLock(wantLock);
            }
            if (cmd.startsWith(SideWidgetProtocol.CMD_WHEEL_HEAT_SET_PREFIX)) {
                int want = "1".equals(cmd.substring(SideWidgetProtocol.CMD_WHEEL_HEAT_SET_PREFIX.length()).trim()) ? 1 : 0;
                return applyWheelHeat(want);
            }
            if (cmd.startsWith(SideWidgetProtocol.CMD_REAR_DEFROST_SET_PREFIX)) {
                int want = "1".equals(cmd.substring(SideWidgetProtocol.CMD_REAR_DEFROST_SET_PREFIX.length()).trim()) ? 1 : 0;
                return applyRearDefrost(want);
            }
            if (cmd.startsWith(SideWidgetProtocol.CMD_SEAT_HEAT_DRV_SET_PREFIX)) {
                int lvl = parseIntSafe(cmd.substring(SideWidgetProtocol.CMD_SEAT_HEAT_DRV_SET_PREFIX.length()), 0);
                return setSeatClimate("driver", true, lvl, isSeatTwoStep("driver"));
            }
            if (cmd.startsWith(SideWidgetProtocol.CMD_SEAT_HEAT_PASS_SET_PREFIX)) {
                int lvl = parseIntSafe(cmd.substring(SideWidgetProtocol.CMD_SEAT_HEAT_PASS_SET_PREFIX.length()), 0);
                return setSeatClimate("passenger", true, lvl, isSeatTwoStep("passenger"));
            }
            if (cmd.startsWith(SideWidgetProtocol.CMD_SEAT_HEAT_RL_SET_PREFIX)) {
                int lvl = parseIntSafe(cmd.substring(SideWidgetProtocol.CMD_SEAT_HEAT_RL_SET_PREFIX.length()), 0);
                return setSeatClimate("rear_left", true, lvl, isSeatTwoStep("rear_left"));
            }
            if (cmd.startsWith(SideWidgetProtocol.CMD_SEAT_HEAT_RR_SET_PREFIX)) {
                int lvl = parseIntSafe(cmd.substring(SideWidgetProtocol.CMD_SEAT_HEAT_RR_SET_PREFIX.length()), 0);
                return setSeatClimate("rear_right", true, lvl, isSeatTwoStep("rear_right"));
            }
            if (cmd.startsWith(SideWidgetProtocol.CMD_SEAT_VENT_DRV_SET_PREFIX)) {
                int lvl = parseIntSafe(cmd.substring(SideWidgetProtocol.CMD_SEAT_VENT_DRV_SET_PREFIX.length()), 0);
                return setSeatClimate("driver", false, lvl, false);
            }
            if (cmd.startsWith(SideWidgetProtocol.CMD_SEAT_VENT_PASS_SET_PREFIX)) {
                int lvl = parseIntSafe(cmd.substring(SideWidgetProtocol.CMD_SEAT_VENT_PASS_SET_PREFIX.length()), 0);
                return setSeatClimate("passenger", false, lvl, false);
            }

            if (SideWidgetProtocol.CMD_CLIMATE_TOGGLE.equals(cmd) || "climate_toggle".equals(cmd)) {
                return applyClimatePower(!"1".equals(cur.get("climate.on")));
            }
            if (SideWidgetProtocol.CMD_AC_TOGGLE.equals(cmd)) {
                boolean next = !"1".equals(cur.get("climate.ac"));
                boolean ok = callDatcSetVr(9, next ? 1 : 0, 0) || callDatcSetFront(9, next ? 1 : 0);
                return new CommandReply(ok, ok ? ("에어컨 " + (next ? "ON" : "OFF")) : "DATC 오류", "climate.ac", next ? "1" : "0");
            }
            if (SideWidgetProtocol.CMD_FRONT_DEFROST_TOGGLE.equals(cmd)) {
                boolean next = !"1".equals(cur.get("climate.front_defrost"));
                boolean ok = callDatcSetVr(10, next ? 1 : 0, 0);
                return new CommandReply(ok, ok ? ("앞유리 성에 " + (next ? "ON" : "OFF")) : "DATC 오류", "climate.front_defrost", next ? "1" : "0");
            }
            if (SideWidgetProtocol.CMD_RECIRC_TOGGLE.equals(cmd)) {
                boolean next = !"1".equals(cur.get("climate.recirc"));
                boolean ok = callDatcSetVr(11, next ? 1 : 2, 0);
                return new CommandReply(ok, ok ? (next ? "내기 순환" : "외기 유입") : "DATC 오류", "climate.recirc", next ? "1" : "0");
            }
            if (SideWidgetProtocol.CMD_DOOR_LOCK_TOGGLE.equals(cmd)) {
                boolean wantLock = !"1".equals(cur.get("door.lock_state"));
                return applyDoorLock(wantLock);
            }
            if (SideWidgetProtocol.CMD_WHEEL_HEAT_TOGGLE.equals(cmd)) {
                int want = "1".equals(cur.get("wheel_heat")) ? 0 : 1;
                return applyWheelHeat(want);
            }
            if (SideWidgetProtocol.CMD_REAR_DEFROST_TOGGLE.equals(cmd)) {
                int want = "1".equals(cur.get("defogger")) ? 0 : 1;
                return applyRearDefrost(want);
            }
            if (SideWidgetProtocol.CMD_SEAT_HEAT_DRV_CYCLE.equals(cmd)
                    || SideWidgetProtocol.CMD_SEAT_HEAT_PASS_CYCLE.equals(cmd)
                    || SideWidgetProtocol.CMD_SEAT_HEAT_RL_CYCLE.equals(cmd)
                    || SideWidgetProtocol.CMD_SEAT_HEAT_RR_CYCLE.equals(cmd)) {
                String seat = SideWidgetProtocol.CMD_SEAT_HEAT_DRV_CYCLE.equals(cmd) ? "driver"
                        : (SideWidgetProtocol.CMD_SEAT_HEAT_PASS_CYCLE.equals(cmd) ? "passenger"
                        : (SideWidgetProtocol.CMD_SEAT_HEAT_RL_CYCLE.equals(cmd) ? "rear_left" : "rear_right"));
                boolean twoStep = isSeatTwoStep(seat);
                int level = parseIntSafe(cur.get("seat_heat." + seat), 0);
                int next = cycleSeatStep(level, twoStep);
                return setSeatClimate(seat, true, next, twoStep);
            }
            if (SideWidgetProtocol.CMD_SEAT_VENT_DRV_CYCLE.equals(cmd)
                    || SideWidgetProtocol.CMD_SEAT_VENT_PASS_CYCLE.equals(cmd)) {
                boolean driver = SideWidgetProtocol.CMD_SEAT_VENT_DRV_CYCLE.equals(cmd);
                String seat = driver ? "driver" : "passenger";
                int level = parseIntSafe(cur.get("seat_vent." + seat), 0);
                int next = cycleSeatStep(level, false);
                return setSeatClimate(seat, false, next, false);
            }
            if (SideWidgetProtocol.CMD_MEDIA_AA_NEXT.equals(cmd)
                    || SideWidgetProtocol.CMD_MEDIA_AA_PREV.equals(cmd)) {
                int code = SideWidgetProtocol.CMD_MEDIA_AA_NEXT.equals(cmd)
                        ? KEYCODE_HKMC_STEERING_NEXT : KEYCODE_HKMC_STEERING_PREV;
                boolean ok = injectKeyTap(code);
                return new CommandReply(ok, ok ? ("AA media key " + code) : ("AA media key " + code + " failed"));
            }
            if (SideWidgetProtocol.CMD_MEDIA_AA_PLAY.equals(cmd)
                    || SideWidgetProtocol.CMD_MEDIA_AA_PAUSE.equals(cmd)) {
                boolean wantPlay = SideWidgetProtocol.CMD_MEDIA_AA_PLAY.equals(cmd);
                Boolean avOff = callBooleanNoArg(SVC_MODE, IFACE_MODE, "isAvOff", false);
                Integer m = callIntNoArg(SVC_AUDIO, IFACE_AUDIO, "getUserMuteState", false);
                Boolean muted = (m != null && (m == 0 || m == 1))
                        ? Boolean.valueOf(m != 0)
                        : ("1".equals(cur.get("audio.muted")) ? Boolean.TRUE : Boolean.FALSE);
                int code = selectAaPlayPauseKeyCode(avOff, muted, wantPlay);
                boolean ok = injectKeyTap(code);
                lastMediaCmdDiag = "aa_" + (wantPlay ? "play" : "pause")
                        + "(avOff=" + avOff + ",muted=" + muted + ",key=" + code + ") ok=" + ok;
                return new CommandReply(ok, ok ? ("AA " + (wantPlay ? "play" : "pause") + " key " + code)
                        : ("AA " + (wantPlay ? "play" : "pause") + " key " + code + " failed"));
            }
            if (SideWidgetProtocol.CMD_MEDIA_AA_PLAY_PAUSE.equals(cmd)) {
                Boolean avOff = callBooleanNoArg(SVC_MODE, IFACE_MODE, "isAvOff", false);
                int code = selectAaPlayPauseKeyCode(avOff);
                boolean ok = injectKeyTap(code);
                lastMediaCmdDiag = "aa_play_pause(avOff=" + avOff + ",key=" + code + ") ok=" + ok;
                return new CommandReply(ok, ok ? ("AA play/pause key " + code) : ("AA play/pause key " + code + " failed"));
            }
            if (SideWidgetProtocol.CMD_MEDIA_NEXT.equals(cmd)
                    || SideWidgetProtocol.CMD_MEDIA_PREV.equals(cmd)
                    || SideWidgetProtocol.CMD_MEDIA_PLAY_PAUSE.equals(cmd)) {
                int code = SideWidgetProtocol.CMD_MEDIA_NEXT.equals(cmd) ? KEYCODE_HKMC_SEEK_UP
                        : (SideWidgetProtocol.CMD_MEDIA_PREV.equals(cmd) ? KEYCODE_HKMC_SEEK_DOWN : KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
                boolean ok = injectKeyTap(code);
                return new CommandReply(ok, ok ? ("Media key " + code) : ("Media key " + code + " failed"));
            }
            if (SideWidgetProtocol.CMD_AUDIO_MUTE_TOGGLE.equals(cmd)) {
                Integer m = callIntNoArg(SVC_AUDIO, IFACE_AUDIO, "getUserMuteState", false);
                boolean muted = (m != null) ? (m != 0) : "1".equals(cur.get("audio.muted"));
                boolean ok = callVoidNoArg(SVC_AUDIO, IFACE_AUDIO, muted ? "unMuteAV" : "muteAV");
                lastMediaCmdDiag = "mute(" + (muted ? "unMuteAV" : "muteAV") + ") ok=" + ok;
                return new CommandReply(ok, ok ? (muted ? "음소거 해제" : "음소거") : "오디오 제어 오류",
                        "audio.muted", muted ? "0" : "1");
            }
            return new CommandReply(false, "Unknown command: " + cmd);
        } catch (Throwable t) {
            return new CommandReply(false, "Exception: " + t.getMessage());
        }
    }

    /** Legacy 2-state AA play/pause key selector (host unit-tested). */
    static int selectAaPlayPauseKeyCode(Boolean avOff) {
        return Boolean.TRUE.equals(avOff) ? KEYCODE_HKMC_POWER_AVN : KEYCODE_HKMC_STEERING_MUTE;
    }

    /**
     * 3-state AA play/pause key selector (host unit-tested):
     *  - Want pause (currently playing): KEYCODE_HKMC_STEERING_MUTE (91)
     *  - Want play:
     *      * AV OFF -> KEYCODE_HKMC_POWER_AVN (232)
     *      * Muted (paused via mute) -> KEYCODE_HKMC_STEERING_MUTE (91) to unmute & resume
     *      * Unmuted standby / initial start -> KEYCODE_HKMC_POWER_AVN (232) to start playback
     */
    static int selectAaPlayPauseKeyCode(Boolean avOff, Boolean muted, boolean wantPlay) {
        if (!wantPlay) {
            return KEYCODE_HKMC_STEERING_MUTE;
        }
        if (Boolean.TRUE.equals(avOff)) {
            return KEYCODE_HKMC_POWER_AVN;
        }
        if (Boolean.TRUE.equals(muted)) {
            return KEYCODE_HKMC_STEERING_MUTE;
        }
        return KEYCODE_HKMC_POWER_AVN;
    }

    /**
     * Injects a real key tap (ACTION_DOWN -> 35ms -> ACTION_UP) using synchronous
     * INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH (2), falling back to /system/bin/input keyevent.
     */
    private boolean injectKeyTap(int keyCode) {
        String via = "none";
        try {
            Class<?> imCls = Class.forName("android.hardware.input.InputManager");
            Object im = imCls.getMethod("getInstance").invoke(null);
            Method inject = imCls.getMethod("injectInputEvent", InputEvent.class, int.class);
            long downMs = SystemClock.uptimeMillis();
            KeyEvent down = new KeyEvent(downMs, downMs, KeyEvent.ACTION_DOWN, keyCode, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
            Object a = inject.invoke(im, down, Integer.valueOf(2));
            SystemClock.sleep(35L);
            long upMs = SystemClock.uptimeMillis();
            KeyEvent up = new KeyEvent(downMs, upMs, KeyEvent.ACTION_UP, keyCode, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
            Object b = inject.invoke(im, up, Integer.valueOf(2));
            if (Boolean.TRUE.equals(a) && Boolean.TRUE.equals(b)) {
                via = "IM-sync";
                lastMediaCmdDiag = "key=" + keyCode + " via=" + via + " ok=true";
                System.out.println("[SideWidgetDaemon] " + lastMediaCmdDiag);
                return true;
            }
            via = "IM-ret(" + a + "/" + b + ")";
        } catch (Throwable t) {
            via = "IM-err(" + t.getClass().getSimpleName() + ")";
        }
        try {
            Process p = Runtime.getRuntime().exec(new String[] { "/system/bin/input", "keyevent", String.valueOf(keyCode) });
            boolean ok = p.waitFor() == 0;
            lastMediaCmdDiag = "key=" + keyCode + " via=" + via + "+input ok=" + ok;
            System.out.println("[SideWidgetDaemon] " + lastMediaCmdDiag);
            return ok;
        } catch (Throwable t) {
            lastMediaCmdDiag = "key=" + keyCode + " via=" + via + "+err(" + t.getClass().getSimpleName() + ")";
            System.out.println("[SideWidgetDaemon] " + lastMediaCmdDiag);
            return false;
        }
    }

    /** Kia/Hyundai physical button order: OFF -> 3 -> 2 -> 1 -> OFF (or OFF -> 2 -> 1 -> OFF for 2-step). */
    static int cycleSeatStep(int cur, boolean twoStep) {
        if (twoStep) {
            return cur <= 0 ? 2 : (cur == 2 ? 1 : 0);
        }
        return cur <= 0 ? 3 : (cur - 1);
    }

    private CommandReply applyDoorLock(boolean wantLock) {
        boolean ok = callBoolWrite1(SVC_BCM, IFACE_BCM, "lockDoor", wantLock);
        if (!ok) return new CommandReply(false, "BCM 도어 잠금 오류");
        bcmLockState = wantLock ? 0 : 1;
        callVoidNoArg(SVC_BCM, IFACE_BCM, "getDoorLockStatus");
        return new CommandReply(true, wantLock ? "도어 잠금" : "도어 열림", "door.lock_state", wantLock ? "1" : "0");
    }

    private CommandReply applyClimatePower(boolean wantOn) {
        if (!wantOn) {
            boolean ok = callDatcSetFront(51, 0) || callDatcSetVr(5, 0, 0);
            return new CommandReply(ok, ok ? "공조 OFF" : "DATC 오류", "climate.on", "0");
        }
        boolean ok = callDatcSetVr(8, 1, 0) || callDatcSetFront(8, 1);
        if (!ok) {
            int fanRaw = Math.max(1, Math.min(8, lastKnownFanStep)) + 1;
            ok = callDatcSetVr(5, fanRaw, 0);
        }
        return new CommandReply(ok, ok ? "공조 ON" : "DATC 오류", "climate.on", "1");
    }

    // Once the car accepts the command, show the new state right away instead of waiting
    // for the next BCM callback (that wait made the toggle read stale and flip back).
    private CommandReply applyWheelHeat(int want) {
        boolean ok = callIntWrite1(SVC_VR, IFACE_VR, "set_StrgWhlHeated_Cmd_AVN", want);
        System.out.println("[SideWidgetDaemon] wheel_heat -> " + want + " ok=" + ok);
        if (!ok) return new CommandReply(false, "핸들 열선 명령 실패");
        bcmWheelHeat = want;
        bcmRemoteHeatSeen = true;
        return new CommandReply(true, "핸들 열선 " + (want == 1 ? "ON" : "OFF"), "wheel_heat", String.valueOf(want));
    }

    private CommandReply applyRearDefrost(int want) {
        boolean ok = callIntWrite1(SVC_VR, IFACE_VR, "set_RrDefogger_Cmd_AVN", want);
        if (!ok) return new CommandReply(false, "VRService 오류");
        bcmDefogger = want;
        bcmRemoteHeatSeen = true;
        return new CommandReply(true, "뒷유리 열선 " + (want == 1 ? "ON" : "OFF"), "defogger", String.valueOf(want));
    }

    static boolean validFuelLevel(int v) {
        return v >= 0 && v <= 100;
    }

    static boolean validDistanceToEmpty(int v) {
        return v >= 1 && v <= 1999;
    }

    static boolean validLowFuelFlag(int v) {
        return v == 0 || v == 1;
    }

    static boolean validAvgFuel(float v) {
        return !Float.isNaN(v) && v >= 0.1f && v <= 99.9f;
    }

    private void pollHevStatus(Map<String, String> out) {
        long now = SystemClock.elapsedRealtime();
        if (lastHevStatusPollMs != 0L && (now - lastHevStatusPollMs) < HEV_STATUS_POLL_MS) {
            out.putAll(lastHevStatus);
            return;
        }
        lastHevStatusPollMs = now;
        Map<String, String> fresh = new LinkedHashMap<String, String>();
        Integer mode = readHevFlag("HEV_SYSTEM_MODE", 6);
        if (mode != null && mode >= 0 && mode < 0xFF) {
            fresh.put("hev.mode", String.valueOf(mode));
            fresh.put("hev.mode_name", hevModeCodeName(mode));
            fresh.put("hev.mode_text", hevModeLabelKo(mode));
        }
        Integer bars = readHevFlag("CHARGE_STATE", 7);
        if (bars != null && bars >= 0 && bars < 0xFF) {
            fresh.put("hev.battery_level", String.valueOf(bars));
        }
        Integer ready = readHevFlag("EV_RDY", 55);
        if (ready != null && ready >= 0 && ready != 0xFFFF) {
            fresh.put("hv.ready", String.valueOf(ready));
        }
        Integer avgFci = readHevFlag("AVG_FCI", 2);
        if (avgFci != null && avgFci > 0 && avgFci < 1000) {
            float avgVal = avgFci.intValue() / 10f;
            if (validAvgFuel(avgVal)) {
                fresh.put("hev.avg_fuel", String.format(Locale.US, "%.1f", avgVal));
            }
        }

        // Fuel (read-only, 1 Hz throttled; never calls getFuelDispLvl which is inaccurate on some Gen5W builds)
        Integer fuelPct = callIntNoArg(SVC_HSCAN, IFACE_HSCAN, "getFuelLevel", true);
        if (fuelPct != null && validFuelLevel(fuelPct.intValue())) {
            fresh.put("fuel.level", String.valueOf(fuelPct));
        }
        Integer dte = callIntNoArg(SVC_HSCAN, IFACE_HSCAN, "getDistanceEmptyInfo", true);
        if (dte != null && validDistanceToEmpty(dte.intValue())) {
            fresh.put("fuel.dte", String.valueOf(dte));
        }
        Integer lowFuel = callIntNoArg(SVC_HSCAN, IFACE_HSCAN, "getLowFuelWarn", true);
        if (lowFuel != null && validLowFuelFlag(lowFuel.intValue())) {
            fresh.put("fuel.low", String.valueOf(lowFuel));
        }
        Float avgFuel = callNumericNoArgAsFloat(SVC_HSCAN, IFACE_HSCAN, "getAvgFuel", true);
        if (avgFuel != null && validAvgFuel(avgFuel.floatValue())) {
            fresh.put("fuel.avg", String.format(Locale.US, "%.1f", avgFuel.floatValue()));
        }

        lastHevStatus.clear();
        lastHevStatus.putAll(fresh);
        out.putAll(fresh);
    }

    private Integer readHevFlag(String flagName, int fallbackCode) {
        try {
            Integer code;
            synchronized (cachedHevFlags) {
                code = cachedHevFlags.get(flagName);
                if (code == null) {
                    int resolved = fallbackCode;
                    try {
                        Class<?> flagCls = Class.forName("com.hkmc.hev.HEVManager$HEVFlag", false, getInterfaceLoader(false));
                        resolved = flagCls.getField(flagName).getInt(null);
                    } catch (Throwable ignored) {
                    }
                    code = Integer.valueOf(resolved);
                    cachedHevFlags.put(flagName, code);
                }
            }
            return callIntArgInt(SVC_HEV, IFACE_HEV, "getHEVStatus", code.intValue(), false);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private boolean isSeatTwoStep(String seat) {
        Boolean cached = "driver".equals(seat) ? cachedDrvTwoStep
                : ("passenger".equals(seat) ? cachedAstTwoStep
                : ("rear_left".equals(seat) ? cachedRlTwoStep : cachedRrTwoStep));
        if (cached != null) return cached.booleanValue();
        String optMethod = "driver".equals(seat) ? "getDrvSeatHeatOption"
                : ("passenger".equals(seat) ? "getAstSeatHeatOption"
                : ("rear_left".equals(seat) ? "getRLSeatHeatOption" : "getRRSeatHeatOption"));
        Integer opt = callIntNoArg(SVC_BCM, IFACE_BCM, optMethod, false);
        if (opt != null && opt >= 0) {
            boolean two = (opt.intValue() == 1);
            if ("driver".equals(seat)) cachedDrvTwoStep = Boolean.valueOf(two);
            else if ("passenger".equals(seat)) cachedAstTwoStep = Boolean.valueOf(two);
            else if ("rear_left".equals(seat)) cachedRlTwoStep = Boolean.valueOf(two);
            else cachedRrTwoStep = Boolean.valueOf(two);
            return two;
        }
        return false;
    }

    /** Encodes desired seat heat/vent level into the standard Gen5W OEM state code (2=off, 3..5=vent, 6..8=heat). */
    static int encodeSeatCode(boolean heat, int level, boolean twoStep) {
        int clamped = Math.max(0, Math.min(twoStep && heat ? 2 : 3, level));
        if (clamped == 0) return 2;
        if (heat) return (twoStep && clamped == 2) ? 8 : (clamped + 5);
        return clamped + 2;
    }

    /** Returns true when IUSMService reports a valid front seat option (1..6); otherwise use B-CAN (VR + BCM). */
    static boolean shouldUseUsmSeatBackend(Integer drvOpt, Integer astOpt) {
        return (drvOpt != null && drvOpt.intValue() >= 1 && drvOpt.intValue() <= 6)
                || (astOpt != null && astOpt.intValue() >= 1 && astOpt.intValue() <= 6);
    }

    private boolean detectUsmSeatBackend() {
        if (cachedUsmSeatBackend != null) {
            return cachedUsmSeatBackend.booleanValue();
        }
        Integer drvOpt = callIntNoArg(SVC_USM, IFACE_USM, "getFrontSeatHeat_DrvOption", false);
        Integer astOpt = callIntNoArg(SVC_USM, IFACE_USM, "getFrontSeatHeat_AstOption", false);
        boolean useUsm = shouldUseUsmSeatBackend(drvOpt, astOpt);
        // Cache once either service answers (avoid locking in false before cold-boot services come up)
        if (drvOpt != null || astOpt != null) {
            cachedUsmSeatBackend = Boolean.valueOf(useUsm);
            lastSeatBackendTag = useUsm ? "USM" : "BCM+VR";
            System.out.println("[SideWidgetDaemon] seat backend=" + lastSeatBackendTag
                    + " usmOpt=" + drvOpt + "/" + astOpt);
        }
        return useUsm;
    }

    private CommandReply setSeatClimate(String seatName, boolean heat, int level, boolean twoStep) {
        boolean drv = "driver".equals(seatName);
        boolean pass = "passenger".equals(seatName);
        boolean rl = "rear_left".equals(seatName);
        int clamped = Math.max(0, Math.min(twoStep && heat ? 2 : 3, level));
        String role = (drv ? "운전석 " : (pass ? "조수석 " : (rl ? "뒷좌석 좌 " : "뒷좌석 우 ")))
                + (heat ? "열선 " : "통풍 ");
        String label = role + (clamped == 0 ? "OFF" : (clamped + "단"));
        String key = (heat ? "seat_heat." : "seat_vent.") + seatName;
        int oemCode = encodeSeatCode(heat, clamped, twoStep);

        String usmMethod = drv ? "setFrontSeatHeatDrvStep"
                : (pass ? "setFrontSeatHeatAstStep"
                : (rl ? "setRearSeatHeatLeftStep" : "setRearSeatHeatRightStep"));
        String vrMethod = drv ? "set_FLSeatHeatVRcmd_Cmd_AVN"
                : (pass ? "set_FRSeatHeatVRcmd_Cmd_AVN"
                : (rl ? "set_RLSeatHeatVRcmd_Cmd_AVN" : "set_RRSeatHeatVRcmd_Cmd_AVN"));
        String stateMethod = drv ? "getDrvSeatHeatState"
                : (pass ? "getAstSeatHeatState"
                : (rl ? "getRLSeatHeatState" : "getRRSeatHeatState"));

        boolean ok;
        String usedBackend;
        if (detectUsmSeatBackend()) {
            ok = callIntWrite1(SVC_USM, IFACE_USM, usmMethod, oemCode);
            usedBackend = "USM";
        } else {
            // B-CAN seat control: try IVRService command first, then verify / fallback to IBCMService 4-seat write
            boolean vrOk = callIntWrite1(SVC_VR, IFACE_VR, vrMethod, oemCode);
            boolean needBcmFallback = !vrOk;
            if (vrOk) {
                SystemClock.sleep(110L);
                Integer rb = callIntNoArg(SVC_BCM, IFACE_BCM, stateMethod, false);
                if (isValidSeatState(rb) && rb.intValue() != oemCode) {
                    needBcmFallback = true;
                }
            }
            if (needBcmFallback) {
                boolean bcmOk = callIntWrite4(SVC_BCM, IFACE_BCM, "requestSeatHeaterVentInfo",
                        drv ? oemCode : -1,
                        pass ? oemCode : -1,
                        rl ? oemCode : -1,
                        (!drv && !pass && !rl) ? oemCode : -1);
                ok = vrOk || bcmOk;
                usedBackend = vrOk ? (bcmOk ? "VR+BCM" : "VR") : (bcmOk ? "BCM" : "BCM-fail");
            } else {
                ok = true;
                usedBackend = "VR";
            }
            if (!ok) {
                // Last-resort fallback to USM if neither VR nor BCM accepted the command
                ok = callIntWrite1(SVC_USM, IFACE_USM, usmMethod, oemCode);
                if (ok) usedBackend = "USM-fb";
            }
        }
        lastSeatBackendTag = usedBackend;
        System.out.println("[SideWidgetDaemon] seat " + seatName + " " + (heat ? "heat" : "vent")
                + " lvl=" + clamped + " code=" + oemCode + " via=" + usedBackend + " ok=" + ok);
        return new CommandReply(ok, ok ? label : (heat ? "시트 열선 명령 실패" : "시트 통풍 명령 실패"), key, String.valueOf(clamped));
    }

    private synchronized void ensureBcmListenerRegistered() {
        IBinder b = getBinder(SVC_BCM);
        if (b == null || !b.isBinderAlive()) {
            registeredBcmService = null;
            return;
        }
        if (registeredBcmService == b && bcmListenerBinder != null) {
            return;
        }
        try {
            txBcmDoorAll = resolveListenerTx(IFACE_BCM_LISTENER, "onDoorAllStateChanged", FB_BCM_ON_DOOR_ALL);
            txBcmDoorLock = resolveListenerTx(IFACE_BCM_LISTENER, "onDoorLockStateChanged", FB_BCM_ON_DOOR_LOCK);
            txBcmSeatHeat = resolveListenerTx(IFACE_BCM_LISTENER, "onSeatHeaterStatusChanged", FB_BCM_ON_SEAT_HEAT);
            txBcmSeatVent = resolveListenerTx(IFACE_BCM_LISTENER, "onSeatVentilationStatusChanged", FB_BCM_ON_SEAT_VENT);
            txBcmDrvSeatHeat = resolveListenerTx(IFACE_BCM_LISTENER, "onDrvSeatHeaterStatusChanged", FB_BCM_ON_DRV_SEAT_HEAT);
            txBcmAstSeatHeat = resolveListenerTx(IFACE_BCM_LISTENER, "onAstSeatHeaterStatusChanged", FB_BCM_ON_AST_SEAT_HEAT);
            txBcmDriveMode = resolveListenerTx(IFACE_BCM_LISTENER, "onDriveModeChanged", FB_BCM_ON_DRIVE_MODE);
            txBcmRemoteHeat = resolveListenerTx(IFACE_BCM_LISTENER, "onRemoteTeleHeatingStatusChanged", FB_BCM_ON_REMOTE_HEAT);
            txBcmDigitalKey = resolveListenerTx(IFACE_BCM_LISTENER, "onDigitalKeyDataChanged", FB_BCM_ON_DIGITAL_KEY);
            txBcmModemInfo = resolveListenerTx(IFACE_BCM_LISTENER, "onModemInfoChanged", FB_BCM_ON_MODEM_INFO);

            if (bcmListenerToken == null) bcmListenerToken = new Binder();
            if (bcmListenerBinder == null) {
                bcmListenerBinder = new Binder() {
                    {
                        attachInterface(null, IFACE_BCM_LISTENER);
                    }

                    @Override
                    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                        if (code == INTERFACE_TRANSACTION) {
                            if (reply != null) reply.writeString(IFACE_BCM_LISTENER);
                            return true;
                        }
                        try {
                            if (code == txBcmDigitalKey || code == txBcmModemInfo) {
                                data.enforceInterface(IFACE_BCM_LISTENER);
                                int len = data.readInt();
                                if ((flags & FLAG_ONEWAY) == 0 && reply != null) {
                                    reply.writeNoException();
                                    reply.writeByteArray(len >= 0 && len <= MAX_OUT_ARRAY_BYTES ? new byte[len] : null);
                                }
                                return true;
                            }
                            if (code == txBcmDoorAll) {
                                data.enforceInterface(IFACE_BCM_LISTENER);
                                bcmUnlockFl = data.readInt();
                                bcmUnlockFr = data.readInt();
                                bcmUnlockRl = data.readInt();
                                bcmUnlockRr = data.readInt();
                                notifyWake();
                            } else if (code == txBcmDoorLock) {
                                data.enforceInterface(IFACE_BCM_LISTENER);
                                bcmLockState = data.readInt();
                                notifyWake();
                            } else if (code == txBcmSeatHeat) {
                                data.enforceInterface(IFACE_BCM_LISTENER);
                                bcmSeatHeatDrv = data.readInt();
                                bcmSeatHeatAst = data.readInt();
                                if (data.dataAvail() >= 8) {
                                    bcmSeatHeatRl = data.readInt();
                                    bcmSeatHeatRr = data.readInt();
                                }
                                notifyWake();
                            } else if (code == txBcmSeatVent) {
                                data.enforceInterface(IFACE_BCM_LISTENER);
                                bcmSeatVentDrv = data.readInt();
                                bcmSeatVentAst = data.readInt();
                                notifyWake();
                            } else if (code == txBcmDrvSeatHeat) {
                                data.enforceInterface(IFACE_BCM_LISTENER);
                                bcmSeatHeatDrv = data.readInt();
                                notifyWake();
                            } else if (code == txBcmAstSeatHeat) {
                                data.enforceInterface(IFACE_BCM_LISTENER);
                                bcmSeatHeatAst = data.readInt();
                                notifyWake();
                            } else if (code == txBcmDriveMode) {
                                data.enforceInterface(IFACE_BCM_LISTENER);
                                int dm = data.readInt();
                                if (SplitScreenLogTail.driveModeName(dm) != null) {
                                    bcmDriveModeCode = dm;
                                    notifyWake();
                                }
                            } else if (code == txBcmRemoteHeat) {
                                data.enforceInterface(IFACE_BCM_LISTENER);
                                bcmWheelHeat = data.readInt();
                                bcmDefogger = data.readInt();
                                bcmRemoteHeatSeen = true;
                                notifyWake();
                            }
                        } catch (Throwable ignored) {
                        }
                        if ((flags & FLAG_ONEWAY) == 0 && reply != null) {
                            answerSafeReply(data, reply);
                        }
                        return true;
                    }
                };
            }
            TxEntry regTx = resolveTxByName(IFACE_BCM, "registerBCMListener");
            int regCode = regTx != null ? regTx.code : 1;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(IFACE_BCM);
                data.writeStrongBinder(bcmListenerBinder);
                data.writeStrongBinder(bcmListenerToken);
                b.transact(regCode, data, reply, 0);
                reply.readException();
                registeredBcmService = b;
            } finally {
                data.recycle();
                reply.recycle();
            }
            // Ask BCM for the current drive mode and door lock state right on registration
            callVoidNoArg(SVC_BCM, IFACE_BCM, "getDriveMode");
            callVoidNoArg(SVC_BCM, IFACE_BCM, "getDoorLockStatus");
        } catch (Throwable ignored) {
        }
    }

    private static void answerSafeReply(Parcel data, Parcel reply) {
        reply.writeNoException();
        int end = data.dataSize();
        if (end < 4) return;
        data.setDataPosition(end - 4);
        int n = data.readInt();
        if (n >= 0 && n <= MAX_OUT_ARRAY_BYTES) {
            reply.writeByteArray(new byte[n]);
        }
    }

    private int resolveListenerTx(String ifaceName, String methodName, int fallback) {
        try {
            Class<?> stubCls = Class.forName(ifaceName + "$Stub", false, getInterfaceLoader(false));
            Field f = stubCls.getDeclaredField("TRANSACTION_" + methodName);
            f.setAccessible(true);
            return f.getInt(null);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private synchronized IBinder getBinder(String svcName) {
        IBinder b = binderCache.get(svcName);
        if (b != null && b.isBinderAlive()) return b;
        try {
            if (mGetService == null) {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                mGetService = sm.getMethod("getService", String.class);
            }
            Object raw = mGetService.invoke(null, svcName);
            if (raw instanceof IBinder) {
                IBinder fresh = (IBinder) raw;
                binderCache.put(svcName, fresh);
                return fresh;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private synchronized ClassLoader getInterfaceLoader(boolean useHcanJar) {
        if (!useHcanJar) return VehicleBridge.class.getClassLoader();
        if (hscanLoader != null) return hscanLoader;
        ClassLoader base = VehicleBridge.class.getClassLoader();
        try {
            Class.forName(IFACE_HSCAN, false, base);
            hscanLoader = base;
            return hscanLoader;
        } catch (Throwable ignored) {
        }
        try {
            StringBuilder dexPath = new StringBuilder();
            String[] jars = { JAR_HSCAN, "/system/framework/automotive.jar" };
            for (String p : jars) {
                if (new File(p).isFile()) {
                    if (dexPath.length() > 0) dexPath.append(':');
                    dexPath.append(p);
                }
            }
            if (dexPath.length() > 0) {
                hscanLoader = new dalvik.system.PathClassLoader(dexPath.toString(), base);
                return hscanLoader;
            }
        } catch (Throwable ignored) {
        }
        return base;
    }

    private synchronized TxEntry resolveTxByName(String iface, String method) {
        String key = iface + "#ANY#" + method;
        TxEntry cached = txCache.get(key);
        if (cached != null) return cached.code == MISSING_TX ? null : cached;
        try {
            Class<?> stubCls = Class.forName(iface + "$Stub", false, getInterfaceLoader(false));
            Field txField = stubCls.getDeclaredField("TRANSACTION_" + method);
            txField.setAccessible(true);
            TxEntry entry = new TxEntry(txField.getInt(null), void.class);
            txCache.put(key, entry);
            return entry;
        } catch (Throwable t) {
            txCache.put(key, new TxEntry(MISSING_TX, void.class));
            return null;
        }
    }

    private synchronized TxEntry resolveTx(String iface, String method, boolean useHcanJar, Class<?>... expectedParams) {
        StringBuilder sb = new StringBuilder(iface).append('#').append(method).append('#');
        for (int i = 0; i < expectedParams.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(expectedParams[i].getName());
        }
        String key = sb.toString();
        TxEntry cached = txCache.get(key);
        if (cached != null) return cached.code == MISSING_TX ? null : cached;
        try {
            ClassLoader cl = getInterfaceLoader(useHcanJar);
            Class<?> ifaceCls = Class.forName(iface, false, cl);
            Method match = null;
            for (Method m : ifaceCls.getMethods()) {
                if (!m.getName().equals(method)) continue;
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length != expectedParams.length) continue;
                boolean same = true;
                for (int i = 0; i < pts.length; i++) {
                    if (pts[i] != expectedParams[i]) {
                        same = false;
                        break;
                    }
                }
                if (same) {
                    match = m;
                    break;
                }
            }
            if (match == null) {
                txCache.put(key, new TxEntry(MISSING_TX, void.class));
                return null;
            }
            Class<?> stubCls = Class.forName(iface + "$Stub", false, cl);
            Field txField = stubCls.getDeclaredField("TRANSACTION_" + method);
            txField.setAccessible(true);
            TxEntry entry = new TxEntry(txField.getInt(null), match.getReturnType());
            txCache.put(key, entry);
            return entry;
        } catch (Throwable t) {
            txCache.put(key, new TxEntry(MISSING_TX, void.class));
            return null;
        }
    }

    private Boolean callBooleanNoArg(String svc, String iface, String method, boolean useHcan) {
        IBinder b = getBinder(svc);
        TxEntry tx = resolveTx(iface, method, useHcan);
        if (b == null || tx == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(iface);
            b.transact(tx.code, data, reply, 0);
            reply.readException();
            return Boolean.valueOf(reply.readInt() != 0);
        } catch (Throwable t) {
            invalidateBinderIfDead(svc, b);
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private String callStringNoArg(String svc, String iface, String method, boolean useHcan) {
        IBinder b = getBinder(svc);
        TxEntry tx = resolveTx(iface, method, useHcan);
        if (b == null || tx == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(iface);
            b.transact(tx.code, data, reply, 0);
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            invalidateBinderIfDead(svc, b);
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private Integer callIntNoArg(String svc, String iface, String method, boolean useHcan) {
        IBinder b = getBinder(svc);
        TxEntry tx = resolveTx(iface, method, useHcan);
        if (b == null || tx == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(iface);
            b.transact(tx.code, data, reply, 0);
            reply.readException();
            return Integer.valueOf(reply.readInt());
        } catch (Throwable t) {
            invalidateBinderIfDead(svc, b);
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private Integer callIntArgInt(String svc, String iface, String method, int arg, boolean useHcan) {
        IBinder b = getBinder(svc);
        TxEntry tx = resolveTx(iface, method, useHcan, int.class);
        if (b == null || tx == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(iface);
            data.writeInt(arg);
            b.transact(tx.code, data, reply, 0);
            reply.readException();
            return Integer.valueOf(reply.readInt());
        } catch (Throwable t) {
            invalidateBinderIfDead(svc, b);
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private Float callNumericNoArgAsFloat(String svc, String iface, String method, boolean useHcan) {
        IBinder b = getBinder(svc);
        TxEntry tx = resolveTx(iface, method, useHcan);
        if (b == null || tx == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(iface);
            b.transact(tx.code, data, reply, 0);
            reply.readException();
            if (tx.returnType == float.class) return Float.valueOf(reply.readFloat());
            if (tx.returnType == double.class) return Float.valueOf((float) reply.readDouble());
            return Float.valueOf((float) reply.readInt());
        } catch (Throwable t) {
            invalidateBinderIfDead(svc, b);
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private Float callFloatArgByte(String svc, String iface, String method, byte arg, boolean useHcan) {
        IBinder b = getBinder(svc);
        TxEntry tx = resolveTx(iface, method, useHcan, byte.class);
        if (b == null || tx == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(iface);
            data.writeByte(arg);
            b.transact(tx.code, data, reply, 0);
            reply.readException();
            if (tx.returnType == float.class) return Float.valueOf(reply.readFloat());
            return Float.valueOf((float) reply.readInt());
        } catch (Throwable t) {
            invalidateBinderIfDead(svc, b);
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private Float callDatcStatus(int flag) {
        IBinder b = getBinder(SVC_DATC);
        TxEntry tx = resolveTx(IFACE_DATC, "getVRClimateStatus", false, int.class);
        if (b == null || tx == null) return null;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(IFACE_DATC);
            data.writeInt(flag);
            b.transact(tx.code, data, reply, 0);
            reply.readException();
            return Float.valueOf(reply.readFloat());
        } catch (Throwable t) {
            invalidateBinderIfDead(SVC_DATC, b);
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private boolean callDatcSetVr(int a, int bArg, int c) {
        IBinder b = getBinder(SVC_DATC);
        TxEntry tx = resolveTx(IFACE_DATC, "setVRClimateStatus", false, int.class, int.class, int.class);
        if (b == null || tx == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(IFACE_DATC);
            data.writeInt(a);
            data.writeInt(bArg);
            data.writeInt(c);
            b.transact(tx.code, data, reply, 0);
            reply.readException();
            return true;
        } catch (Throwable t) {
            invalidateBinderIfDead(SVC_DATC, b);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private boolean callDatcSetFront(int a, int bArg) {
        IBinder b = getBinder(SVC_DATC);
        TxEntry tx = resolveTx(IFACE_DATC, "setFrontClimateControl", false, int.class, int.class);
        if (b == null || tx == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(IFACE_DATC);
            data.writeInt(a);
            data.writeInt(bArg);
            b.transact(tx.code, data, reply, 0);
            reply.readException();
            return true;
        } catch (Throwable t) {
            invalidateBinderIfDead(SVC_DATC, b);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private boolean callVoidNoArg(String svc, String iface, String method) {
        IBinder b = getBinder(svc);
        TxEntry tx = resolveTx(iface, method, false);
        if (b == null || tx == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(iface);
            b.transact(tx.code, data, reply, 0);
            reply.readException();
            return true;
        } catch (Throwable t) {
            invalidateBinderIfDead(svc, b);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private boolean callIntWrite1(String svc, String iface, String method, int val) {
        IBinder b = getBinder(svc);
        TxEntry tx = resolveTx(iface, method, false, int.class);
        if (b == null || tx == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(iface);
            data.writeInt(val);
            b.transact(tx.code, data, reply, 0);
            reply.readException();
            return true;
        } catch (Throwable t) {
            invalidateBinderIfDead(svc, b);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private boolean callIntWrite4(String svc, String iface, String method, int a, int bArg, int c, int d) {
        IBinder b = getBinder(svc);
        TxEntry tx = resolveTx(iface, method, false, int.class, int.class, int.class, int.class);
        if (b == null || tx == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(iface);
            data.writeInt(a);
            data.writeInt(bArg);
            data.writeInt(c);
            data.writeInt(d);
            b.transact(tx.code, data, reply, 0);
            reply.readException();
            return true;
        } catch (Throwable t) {
            invalidateBinderIfDead(svc, b);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private boolean callBoolWrite1(String svc, String iface, String method, boolean val) {
        IBinder b = getBinder(svc);
        TxEntry tx = resolveTx(iface, method, false, boolean.class);
        if (b == null || tx == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(iface);
            data.writeInt(val ? 1 : 0);
            b.transact(tx.code, data, reply, 0);
            reply.readException();
            return true;
        } catch (Throwable t) {
            invalidateBinderIfDead(svc, b);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private synchronized void invalidateBinderIfDead(String svcName, IBinder b) {
        if (b == null || !b.isBinderAlive()) {
            binderCache.remove(svcName);
            if (SVC_BCM.equals(svcName)) {
                registeredBcmService = null;
            }
        }
    }

    private static boolean isValidSeatState(Integer state) {
        return state != null && state >= 2 && state <= 8;
    }

    static int decodeSeatCallbackValue(int raw, boolean twoStep) {
        if (raw >= 2 && raw <= 8) {
            if (raw < 6) return 0;
            return twoStep ? (raw == 6 ? 1 : 2) : (raw - 5);
        }
        return normalizeLegacyHeaterCallback(raw);
    }

    private static int normalizeLegacyHeaterCallback(int raw) {
        if (raw == 0) return 0;
        if (raw >= 2 && raw <= 4) return raw - 1;
        if (raw == 1) return 1;
        return 0;
    }

    static int normalizeVentValue(int raw) {
        if (raw == 0) return 0;
        if (raw >= 2 && raw <= 4) return raw - 1;
        if (raw == 1) return 1;
        return 0;
    }

    static void decodeSeatState(Map<String, String> out, String seat, Integer state, boolean hasVent, boolean twoStep) {
        if (state == null || state <= 0 || state == 0xF) return;
        int heat = -1;
        int vent = -1;
        if (state == 2) {
            heat = 0;
            if (hasVent) vent = 0;
        } else if (state >= 3 && state <= 5) {
            heat = 0;
            if (hasVent) vent = state - 2;
        } else if (state >= 6 && state <= 8) {
            heat = twoStep ? (state == 6 ? 1 : 2) : (state - 5);
            if (hasVent) vent = 0;
        }
        if (heat >= 0) {
            out.put("seat_heat." + seat, String.valueOf(heat));
        }
        if (vent >= 0) {
            out.put("seat_vent." + seat, String.valueOf(vent));
        }
    }

    private static String formatCompactFloat(float v) {
        if (Math.abs(v - Math.round(v)) < 0.05f) {
            return String.valueOf(Math.round(v));
        }
        String s = String.format(Locale.US, "%.1f", v);
        return s.endsWith(".0") ? s.substring(0, s.length() - 2) : s;
    }

    private static int parseIntSafe(String raw, int fallback) {
        try {
            if (raw == null || raw.isEmpty() || "--".equals(raw)) return fallback;
            return Math.round(Float.parseFloat(raw));
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
