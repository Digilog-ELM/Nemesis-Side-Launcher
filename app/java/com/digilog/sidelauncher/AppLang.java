package com.digilog.sidelauncher;

import android.content.res.Configuration;
import android.content.res.Resources;
import android.view.WindowManager;

import java.lang.reflect.Method;
import java.util.Locale;

/**
 * Korean / English localization helper for SideLauncher.
 *  - Auto mode (default): Korean when OS language is "ko", English for all other languages.
 *  - Manual override: Korean or English selectable live in SettingsActivity.
 *  - Provides unified HEV status labels/colors shared identically between 1P and 2P.
 */
final class AppLang {
    private AppLang() {
    }

    static boolean isKorean(WidgetPrefs prefs) {
        int mode = prefs != null ? prefs.getLanguageMode() : WidgetPrefs.LANG_AUTO;
        return resolveIsKorean(mode, detectOsLanguage());
    }

    /** Pure language resolver (host unit-tested). */
    static boolean resolveIsKorean(int prefMode, String osLang) {
        if (prefMode == WidgetPrefs.LANG_KO) return true;
        if (prefMode == WidgetPrefs.LANG_EN) return false;
        return osLang != null && osLang.trim().toLowerCase(Locale.US).startsWith("ko");
    }

    static String detectOsLanguage() {
        try {
            Configuration cfg = Resources.getSystem().getConfiguration();
            if (cfg != null && cfg.locale != null) {
                String lang = cfg.locale.getLanguage();
                if (lang != null && !lang.isEmpty()) return lang;
            }
        } catch (Throwable ignored) {
        }
        try {
            Locale loc = Locale.getDefault();
            if (loc != null && loc.getLanguage() != null && !loc.getLanguage().isEmpty()) {
                return loc.getLanguage();
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            String sysLang = String.valueOf(get.invoke(null, "persist.sys.language", ""));
            if (!sysLang.isEmpty()) return sysLang;
        } catch (Throwable ignored) {
        }
        return "en";
    }

    /** Unified 1P & 2P HEV status text matching user-confirmed KO/EN wording. */
    static String hevStatusText(String modeCode, String fallbackRawKo, boolean ko) {
        if ("ev".equals(modeCode)) return ko ? "EV 주행 중" : "EV Mode";
        if ("hybrid".equals(modeCode)) return ko ? "하이브리드 주행 중" : "Hybrid Mode";
        if ("engine".equals(modeCode)) return ko ? "엔진 주행 중" : "Engine Mode";
        if ("engine_charge".equals(modeCode)) return ko ? "엔진 충전 중" : "Engine Charging";
        if ("regen".equals(modeCode)) return ko ? "충전 중 (회생 제동)" : "Charging";
        if ("engine_brake".equals(modeCode)) return ko ? "엔진 브레이크" : "Engine Brake";
        if ("idle".equals(modeCode)) return ko ? "대기 (READY)" : "Ready";
        if (ko && fallbackRawKo != null && !fallbackRawKo.isEmpty()) return fallbackRawKo;
        return ko ? "대기 (READY)" : "Ready";
    }

    /** Unified 1P & 2P HEV status dot/text color. */
    static int hevStatusColor(String modeCode) {
        if ("regen".equals(modeCode)) return 0xFF4DA3FF;
        if ("engine_charge".equals(modeCode)) return 0xFFFFC53D;
        if ("ev".equals(modeCode)) return 0xFF3DDC84;
        if ("hybrid".equals(modeCode)) return 0xFF2FD3C4;
        if ("engine".equals(modeCode) || "engine_brake".equals(modeCode)) return 0xFFFF9A3D;
        return 0xFF8A96A3;
    }

    static String styleName(int style, boolean ko) {
        switch (SpeedPageView.normalizeStyle(style)) {
            case SpeedPageView.STYLE_DUAL_HUD:
                return ko ? "2/4 듀얼 아크 HUD" : "2/4 Dual Arc HUD";
            case SpeedPageView.STYLE_CLASSIC_NEEDLE:
                return ko ? "3/4 클래식 니들" : "3/4 Classic Needle";
            case SpeedPageView.STYLE_BIG_DIGITAL:
                return ko ? "4/4 빅 디지털" : "4/4 Big Digital";
            case SpeedPageView.STYLE_SPORTY_RING:
            default:
                return ko ? "1/4 스포티 링" : "1/4 Sporty Ring";
        }
    }

    static String modeName(int mode, boolean ko) {
        switch (SpeedPageView.normalizeMode(mode)) {
            case SpeedPageView.MODE_RPM:
                return "RPM";
            case SpeedPageView.MODE_COMBO:
                return ko ? "속도 + RPM" : "Speed + RPM";
            case SpeedPageView.MODE_SPEED:
            default:
                return ko ? "속도" : "Speed";
        }
    }

    static String accentName(int idx, boolean ko) {
        int clamped = Math.max(0, Math.min(WidgetPrefs.ACCENT_COLORS.length - 1, idx));
        if (ko) return WidgetPrefs.ACCENT_NAMES[clamped];
        switch (clamped) {
            case 0: return "Teal";
            case 1: return "White";
            case 2: return "Blue";
            case 3: return "Red";
            case 4: return "Purple";
            default: return "Teal";
        }
    }

    static String shortcutTitle(String id, boolean ko) {
        if ("climate".equals(id)) return ko ? "공조" : "Climate";
        if ("ac".equals(id)) return ko ? "에어컨" : "A/C";
        if ("wheel_heat".equals(id)) return ko ? "핸들 열선" : "Wheel Heat";
        if ("rear_defrost".equals(id)) return ko ? "뒷유리 열선" : "Rear Defrost";
        if ("seat_heat_driver".equals(id)) return ko ? "운전석 열선" : "Drv. Heat";
        if ("seat_heat_passenger".equals(id)) return ko ? "조수석 열선" : "Pass. Heat";
        if ("seat_vent_driver".equals(id)) return ko ? "운전석 통풍" : "Drv. Vent";
        if ("seat_vent_passenger".equals(id)) return ko ? "조수석 통풍" : "Pass. Vent";
        if ("seat_heat_rear_left".equals(id)) return ko ? "뒷좌석 좌 열선" : "Rear L Heat";
        if ("seat_heat_rear_right".equals(id)) return ko ? "뒷좌석 우 열선" : "Rear R Heat";
        if ("front_defrost".equals(id)) return ko ? "앞유리 성에" : "Front Defrost";
        if ("recirc".equals(id)) return ko ? "내기 순환" : "Recirc";
        if ("door_lock".equals(id)) return ko ? "도어 잠금" : "Door Lock";
        return id == null ? "" : id;
    }

    static String windowTypeLabel(int type, boolean ko) {
        switch (type) {
            case WindowManager.LayoutParams.TYPE_SYSTEM_ALERT:
                return ko ? "ALERT (2003 · L17 권장)" : "ALERT (2003 · L17 Recommended)";
            case WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY:
                return ko ? "OVERLAY (2006 · L19)" : "OVERLAY (2006 · L19)";
            case WindowManager.LayoutParams.TYPE_SYSTEM_ERROR:
                return ko ? "ERROR (2010 · L22 순정위)" : "ERROR (2010 · L22 Above Split)";
            case WindowManager.LayoutParams.TYPE_PHONE:
                return ko ? "PHONE (2002 · L3)" : "PHONE (2002 · L3)";
            default:
                return "TYPE " + type;
        }
    }

    static String displayModeLabel(int mode, boolean ko) {
        switch (mode) {
            case WidgetPrefs.DISPLAY_MODE_AA_MARK_ONLY:
                return ko ? "AA 마크 위 전용 (순정패널 닫힘 시 · 권장)" : "Over AA Mark Only (Split Closed · Recommended)";
            case WidgetPrefs.DISPLAY_MODE_AA_AND_SPLIT:
                return ko ? "안드로이드 오토 전체 (순정패널 위 포함)" : "Always in Android Auto (Including Split)";
            case WidgetPrefs.DISPLAY_MODE_SPLIT_ONLY:
                return ko ? "순정 분할화면 열림 전용" : "Stock Split-Screen Open Only";
            default:
                return ko ? "AA 마크 위 전용" : "Over AA Mark Only";
        }
    }

    static String mediaSourceLabel(String source, boolean ko) {
        if ("aa".equals(source)) return ko ? "안드로이드 오토" : "Android Auto";
        if ("carplay".equals(source)) return ko ? "애플 카플레이" : "Apple CarPlay";
        if ("projection".equals(source)) return ko ? "폰 프로젝션" : "Phone Projection";
        if ("bt".equals(source)) return ko ? "블루투스 오디오" : "Bluetooth Audio";
        if ("usb".equals(source)) return ko ? "USB 음악" : "USB Music";
        if ("radio".equals(source)) return ko ? "FM / AM 라디오" : "FM / AM Radio";
        return ko ? "폰 프로젝션" : "Phone Projection";
    }

    static String mediaPickerLabel(String choice, boolean ko) {
        if ("projection".equals(choice)) return ko ? "폰 프로젝션" : "Phone Projection";
        if ("bt".equals(choice)) return ko ? "블루투스 오디오" : "Bluetooth Audio";
        if ("radio".equals(choice)) return ko ? "FM / AM 라디오" : "FM / AM Radio";
        if ("usb".equals(choice)) return ko ? "USB 음악" : "USB Music";
        return mediaSourceLabel(choice, ko);
    }

    static String mediaPickerSubtitle(String choice, boolean ko) {
        if ("projection".equals(choice)) return ko ? "AA / CarPlay 자동" : "AA / CarPlay Auto";
        if ("bt".equals(choice)) return ko ? "블루투스 스트리밍" : "BT Streaming";
        if ("radio".equals(choice)) return ko ? "순정 튜너" : "Stock Tuner";
        if ("usb".equals(choice)) return ko ? "USB 메모리" : "USB Storage";
        return "";
    }

    static String localizeToastMessage(String msg, boolean ko) {
        if (msg == null || msg.isEmpty() || ko) return msg == null ? "" : msg;
        if (msg.contains("DATC")) return "DATC command failed";
        if (msg.contains("VRService")) return "VRService command failed";
        if (msg.contains("BCM")) return "BCM command failed";
        if (msg.contains("핸들 열선")) return "Steering wheel heat command failed";
        if (msg.contains("시트 열선")) return "Seat heater command failed";
        if (msg.contains("시트 통풍")) return "Seat ventilation command failed";
        if (msg.contains("오디오")) return "Audio control failed";
        return msg;
    }
}
