package com.digilog.sidelauncher;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.WindowManager;

/**
 * Persistent preferences for SideLauncher (last viewed page, accent color, window tuning).
 */
final class WidgetPrefs {
    private static final String PREFS = "side_launcher_prefs";
    private static final String KEY_LAST_PAGE = "last_page";
    private static final String KEY_ACCENT_INDEX = "accent_index";
    private static final String KEY_SYNC_DRIVE_ACCENT = "sync_drive_accent";
    private static final String KEY_AUTO_SHOW = "auto_show";
    private static final String KEY_DISPLAY_MODE_V2 = "display_mode_v2"; // 0=AA mark only (default), 1=AA+Split, 2=Split only
    private static final String KEY_WINDOW_TYPE_V3 = "window_type_v3";   // 2003(L17) default: above AA(L2), below Camera(L20) & Stock Split(L21)
    private static final String KEY_WINDOW_WIDTH = "window_width";       // 640 or 560
    private static final String KEY_SPEED_STYLE = "speed_gauge_style";   // 0..3 (vertical swipe on 1p)
    private static final String KEY_SPEED_MODE = "speed_gauge_mode";     // 0=speed, 1=rpm, 2=speed+rpm (tap on 1p)
    private static final String KEY_SHORTCUT_SLOTS = "shortcut_slots_v1";// 6 comma-separated shortcut IDs
    private static final String KEY_LAST_DRIVE_MODE = "last_drive_mode"; // persisted drive mode so 2p is populated at boot
    private static final String KEY_LANGUAGE = "ui_language";            // 0=auto(OS), 1=ko, 2=en
    private static final String KEY_HYBRID_FUEL_MODE = "hybrid_fuel_mode"; // false=battery, true=fuel gauge
    private static final String KEY_MEDIA_FULLSCREEN_ART = "media_fullscreen_art"; // false=standard, true=fullscreen cover

    static final int DISPLAY_MODE_AA_MARK_ONLY = 0;
    static final int DISPLAY_MODE_AA_AND_SPLIT = 1;
    static final int DISPLAY_MODE_SPLIT_ONLY = 2;

    static final int SPEED_STYLE_COUNT = 4;
    static final int SPEED_MODE_COUNT = 3;

    static final int LANG_AUTO = 0;
    static final int LANG_KO = 1;
    static final int LANG_EN = 2;

    static final int[] WINDOW_TYPES = {
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT,   // 2003 -> Layer 17 (권장: AA 마크 위, 카메라 L20·순정 패널 L21 아래)
            WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY, // 2006 -> Layer 19 (AA 위, 카메라 L20·순정 패널 L21 아래)
            WindowManager.LayoutParams.TYPE_SYSTEM_ERROR,   // 2010 -> Layer 22 (순정 패널 L21 위)
            WindowManager.LayoutParams.TYPE_PHONE           // 2002 -> Layer 3
    };

    static final int[] ACCENT_COLORS = {
            0xFF2FD3C4, // 청록
            0xFFE8EDF2, // 화이트
            0xFF5B8CFF, // 남색
            0xFFFF5A4E, // 레드
            0xFFA57BFF  // 퍼플
    };

    static final String[] ACCENT_NAMES = {
            "청록", "화이트", "남색", "레드", "퍼플"
    };

    private final SharedPreferences sp;

    WidgetPrefs(Context ctx) {
        this.sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static final int PAGE_COUNT = 4;

    int getLastPage() {
        int p = sp.getInt(KEY_LAST_PAGE, 0);
        return Math.max(0, Math.min(PAGE_COUNT - 1, p));
    }

    void setLastPage(int page) {
        sp.edit().putInt(KEY_LAST_PAGE, Math.max(0, Math.min(PAGE_COUNT - 1, page))).apply();
    }

    int getAccentIndex() {
        int idx = sp.getInt(KEY_ACCENT_INDEX, 0);
        return Math.max(0, Math.min(ACCENT_COLORS.length - 1, idx));
    }

    void setAccentIndex(int idx) {
        sp.edit().putInt(KEY_ACCENT_INDEX, Math.max(0, Math.min(ACCENT_COLORS.length - 1, idx))).apply();
    }

    int getAccentColor(String driveMode) {
        if (isSyncDriveAccent() && driveMode != null) {
            if ("ECO".equalsIgnoreCase(driveMode)) return 0xFF2FD3C4;
            if ("SPORT".equalsIgnoreCase(driveMode)) return 0xFFFF5A4E;
            if ("SMART".equalsIgnoreCase(driveMode)) return 0xFF5B8CFF;
        }
        return ACCENT_COLORS[getAccentIndex()];
    }

    boolean isSyncDriveAccent() {
        return sp.getBoolean(KEY_SYNC_DRIVE_ACCENT, false);
    }

    void setSyncDriveAccent(boolean sync) {
        sp.edit().putBoolean(KEY_SYNC_DRIVE_ACCENT, sync).apply();
    }

    boolean isAutoShow() {
        return sp.getBoolean(KEY_AUTO_SHOW, true);
    }

    void setAutoShow(boolean enabled) {
        sp.edit().putBoolean(KEY_AUTO_SHOW, enabled).apply();
    }

    int getDisplayMode() {
        int m = sp.getInt(KEY_DISPLAY_MODE_V2, DISPLAY_MODE_AA_MARK_ONLY);
        if (m < 0 || m > DISPLAY_MODE_SPLIT_ONLY) return DISPLAY_MODE_AA_MARK_ONLY;
        return m;
    }

    void setDisplayMode(int mode) {
        int clamped = Math.max(0, Math.min(DISPLAY_MODE_SPLIT_ONLY, mode));
        sp.edit().putInt(KEY_DISPLAY_MODE_V2, clamped).apply();
    }

    int getSpeedStyle() {
        int s = sp.getInt(KEY_SPEED_STYLE, 0);
        return ((s % SPEED_STYLE_COUNT) + SPEED_STYLE_COUNT) % SPEED_STYLE_COUNT;
    }

    void setSpeedStyle(int style) {
        int norm = ((style % SPEED_STYLE_COUNT) + SPEED_STYLE_COUNT) % SPEED_STYLE_COUNT;
        sp.edit().putInt(KEY_SPEED_STYLE, norm).apply();
    }

    int getSpeedMode() {
        int m = sp.getInt(KEY_SPEED_MODE, 0);
        return ((m % SPEED_MODE_COUNT) + SPEED_MODE_COUNT) % SPEED_MODE_COUNT;
    }

    void setSpeedMode(int mode) {
        int norm = ((mode % SPEED_MODE_COUNT) + SPEED_MODE_COUNT) % SPEED_MODE_COUNT;
        sp.edit().putInt(KEY_SPEED_MODE, norm).apply();
    }

    String[] getShortcutSlots() {
        String raw = sp.getString(KEY_SHORTCUT_SLOTS, "");
        if (raw == null || raw.isEmpty()) {
            return ShortcutsPageView.defaultSlotsCopy();
        }
        String[] parts = raw.split(",");
        return ShortcutsPageView.normalizeSlots(parts);
    }

    void setShortcutSlots(String[] slots) {
        String[] norm = ShortcutsPageView.normalizeSlots(slots);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < norm.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(norm[i]);
        }
        sp.edit().putString(KEY_SHORTCUT_SLOTS, sb.toString()).apply();
    }

    void resetShortcutSlots() {
        sp.edit().remove(KEY_SHORTCUT_SLOTS).apply();
    }

    String getLastDriveMode() {
        String s = sp.getString(KEY_LAST_DRIVE_MODE, "ECO");
        return (s == null || s.isEmpty()) ? "ECO" : s;
    }

    void setLastDriveMode(String mode) {
        if (mode != null && !mode.isEmpty()) {
            sp.edit().putString(KEY_LAST_DRIVE_MODE, mode).apply();
        }
    }

    int getLanguageMode() {
        int m = sp.getInt(KEY_LANGUAGE, LANG_AUTO);
        if (m < LANG_AUTO || m > LANG_EN) return LANG_AUTO;
        return m;
    }

    void setLanguageMode(int mode) {
        int clamped = (mode >= LANG_AUTO && mode <= LANG_EN) ? mode : LANG_AUTO;
        sp.edit().putInt(KEY_LANGUAGE, clamped).apply();
    }

    boolean isHybridFuelMode() {
        return sp.getBoolean(KEY_HYBRID_FUEL_MODE, false);
    }

    void setHybridFuelMode(boolean fuelMode) {
        sp.edit().putBoolean(KEY_HYBRID_FUEL_MODE, fuelMode).apply();
    }

    boolean isMediaFullscreenArt() {
        return sp.getBoolean(KEY_MEDIA_FULLSCREEN_ART, false);
    }

    void setMediaFullscreenArt(boolean fullscreen) {
        sp.edit().putBoolean(KEY_MEDIA_FULLSCREEN_ART, fullscreen).apply();
    }

    int getWindowType() {
        int t = sp.getInt(KEY_WINDOW_TYPE_V3, WindowManager.LayoutParams.TYPE_SYSTEM_ALERT);
        for (int allowed : WINDOW_TYPES) {
            if (allowed == t) return t;
        }
        return WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;
    }

    void cycleWindowType() {
        int cur = getWindowType();
        int next = WINDOW_TYPES[0];
        for (int i = 0; i < WINDOW_TYPES.length; i++) {
            if (WINDOW_TYPES[i] == cur) {
                next = WINDOW_TYPES[(i + 1) % WINDOW_TYPES.length];
                break;
            }
        }
        sp.edit().putInt(KEY_WINDOW_TYPE_V3, next).apply();
    }

    static String windowTypeLabel(int type) {
        switch (type) {
            case WindowManager.LayoutParams.TYPE_SYSTEM_ALERT:
                return "ALERT (2003 · L17 권장)";
            case WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY:
                return "OVERLAY (2006 · L19)";
            case WindowManager.LayoutParams.TYPE_SYSTEM_ERROR:
                return "ERROR (2010 · L22 순정위)";
            case WindowManager.LayoutParams.TYPE_PHONE:
                return "PHONE (2002 · L3)";
            default:
                return "TYPE " + type;
        }
    }

    static String displayModeLabel(int mode) {
        switch (mode) {
            case DISPLAY_MODE_AA_MARK_ONLY:
                return "AA 마크 위 전용 (순정패널 닫힘 시 · 권장)";
            case DISPLAY_MODE_AA_AND_SPLIT:
                return "안드로이드 오토 전체 (순정패널 위 포함)";
            case DISPLAY_MODE_SPLIT_ONLY:
                return "순정 분할화면 열림 전용";
            default:
                return "AA 마크 위 전용";
        }
    }

    int getWindowWidthPx() {
        int w = sp.getInt(KEY_WINDOW_WIDTH, 640);
        return w == 560 ? 560 : 640;
    }

    void setWindowWidthPx(int w) {
        sp.edit().putInt(KEY_WINDOW_WIDTH, w == 560 ? 560 : 640).apply();
    }
}
