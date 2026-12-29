package com.digilog.sidelauncher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import com.digilog.sidelauncher.ipc.SideWidgetProtocol;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Page 3: 2x3 vertical analog-style physical vehicle shortcut buttons with 11-item catalog,
 * parked-only long-press inline slot editor, and full KO/EN localization with auto-fit labels.
 */
final class ShortcutsPageView extends View {
    interface OnShortcutClickListener {
        void onShortcutClick(String command);
    }

    interface OnSlotsChangeListener {
        void onSlotsChanged(String[] newSlots);
    }

    static final int SLOT_COUNT = 6;

    static final String[] DEFAULT_SLOTS = {
            "climate", "ac",
            "wheel_heat", "rear_defrost",
            "seat_heat_driver", "seat_heat_passenger"
    };

    static final int LED_AMBER = 0;
    static final int LED_RED = 1;
    static final int LED_BLUE = 2;

    private static final class ShortcutSpec {
        final String id;
        final String command;
        final boolean level3;
        final int ledMode;

        ShortcutSpec(String id, String command, boolean level3, int ledMode) {
            this.id = id;
            this.command = command;
            this.level3 = level3;
            this.ledMode = ledMode;
        }
    }

    private static final ShortcutSpec[] CATALOG = {
            new ShortcutSpec("climate", SideWidgetProtocol.CMD_CLIMATE_TOGGLE, false, LED_AMBER),
            new ShortcutSpec("ac", SideWidgetProtocol.CMD_AC_TOGGLE, false, LED_AMBER),
            new ShortcutSpec("wheel_heat", SideWidgetProtocol.CMD_WHEEL_HEAT_TOGGLE, false, LED_RED),
            new ShortcutSpec("rear_defrost", SideWidgetProtocol.CMD_REAR_DEFROST_TOGGLE, false, LED_AMBER),
            new ShortcutSpec("seat_heat_driver", SideWidgetProtocol.CMD_SEAT_HEAT_DRV_CYCLE, true, LED_RED),
            new ShortcutSpec("seat_heat_passenger", SideWidgetProtocol.CMD_SEAT_HEAT_PASS_CYCLE, true, LED_RED),
            new ShortcutSpec("seat_vent_driver", SideWidgetProtocol.CMD_SEAT_VENT_DRV_CYCLE, true, LED_BLUE),
            new ShortcutSpec("seat_vent_passenger", SideWidgetProtocol.CMD_SEAT_VENT_PASS_CYCLE, true, LED_BLUE),
            new ShortcutSpec("seat_heat_rear_left", SideWidgetProtocol.CMD_SEAT_HEAT_RL_CYCLE, true, LED_RED),
            new ShortcutSpec("seat_heat_rear_right", SideWidgetProtocol.CMD_SEAT_HEAT_RR_CYCLE, true, LED_RED),
            new ShortcutSpec("front_defrost", SideWidgetProtocol.CMD_FRONT_DEFROST_TOGGLE, false, LED_AMBER),
            new ShortcutSpec("recirc", SideWidgetProtocol.CMD_RECIRC_TOGGLE, false, LED_AMBER),
            new ShortcutSpec("door_lock", SideWidgetProtocol.CMD_DOOR_LOCK_TOGGLE, false, LED_AMBER)
    };

    private static final Map<String, ShortcutSpec> CATALOG_MAP = new HashMap<String, ShortcutSpec>();
    static {
        for (ShortcutSpec s : CATALOG) {
            CATALOG_MAP.put(s.id, s);
        }
    }

    static int ledModeForShortcut(String id) {
        ShortcutSpec s = CATALOG_MAP.get(id);
        return s != null ? s.ledMode : LED_AMBER;
    }

    private static final int LED_AMBER_ON = 0xFFFFA126;
    private static final int LED_AMBER_OFF = 0xFF2E2419;
    private static final int LED_RED_ON = 0xFFFF3B3B;
    private static final int LED_RED_OFF = 0xFF34181A;
    private static final int LED_BLUE_ON = 0xFF2E9BFF;
    private static final int LED_BLUE_OFF = 0xFF132436;
    private static final int ICON_OEM_WHITE = 0xFFE8EDF2;
    private static final int BORDER_ON = 0xFFE8EDF2;
    private static final int BORDER_OFF = 0xFF232A32;

    private static final float LONG_PRESS_SLOP = 26f;
    private static final long LONG_PRESS_MS = 450L;
    private static final long EDITOR_AUTO_DISMISS_MS = 15000L;
    private static final long BADGE_SHOW_MS = 1900L;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint acTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editorTitlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editorSubPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editorOptPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editorTagPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF[] tileRects = new RectF[SLOT_COUNT];
    private final RectF[] editorOptionRects = new RectF[CATALOG.length];
    private final RectF editorCardRect = new RectF();
    private final RectF editorResetRect = new RectF();
    private final RectF editorCloseRect = new RectF();
    private final RectF tmpRect = new RectF();
    private final Path tmpPath = new Path();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private OnShortcutClickListener clickListener;
    private OnSlotsChangeListener slotsListener;

    private final String[] slots = defaultSlotsCopy();
    private final Map<String, Integer> shortcutValues = new HashMap<String, Integer>();

    private boolean korean = true;
    private int accentColor = 0xFF2FD3C4;
    private boolean parked = true;
    private float lastSpeedKmh = 0f;

    private int pressedIndex = -1;
    private float touchDownX;
    private float touchDownY;
    private boolean ignoreUpAfterLongPress = false;
    private int editorSlot = -1;

    private String badgeText = "";
    private long badgeUntilMs = 0L;

    private final Runnable longPressRunnable = new Runnable() {
        @Override
        public void run() {
            int slot = pressedIndex;
            if (slot < 0 || slot >= SLOT_COUNT || editorSlot >= 0) return;
            pressedIndex = -1;
            ignoreUpAfterLongPress = true;
            try {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            } catch (Throwable ignored) {
            }
            if (!canEditNow()) {
                showTransientBadge(korean ? "정차 중에만 숏컷을 편집할 수 있어요" : "Available only while parked");
                invalidate();
                return;
            }
            editorSlot = slot;
            scheduleEditorAutoDismiss();
            invalidate();
        }
    };

    private final Runnable editorDismissRunnable = new Runnable() {
        @Override
        public void run() {
            closeEditor();
        }
    };

    ShortcutsPageView(Context context) {
        super(context);
        for (int i = 0; i < SLOT_COUNT; i++) tileRects[i] = new RectF();
        for (int i = 0; i < CATALOG.length; i++) editorOptionRects[i] = new RectF();

        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        glowPaint.setStyle(Paint.Style.FILL);
        badgeBgPaint.setStyle(Paint.Style.FILL);

        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setColor(0xFFE8EDF2);
        iconPaint.setStrokeCap(Paint.Cap.ROUND);
        iconPaint.setStrokeJoin(Paint.Join.ROUND);

        iconFillPaint.setStyle(Paint.Style.FILL);
        iconFillPaint.setColor(0xFFE8EDF2);

        acTextPaint.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        acTextPaint.setTextAlign(Paint.Align.CENTER);
        acTextPaint.setColor(0xFFE8EDF2);

        Typeface sansNormal = Typeface.create("sans-serif", Typeface.NORMAL);
        Typeface sansBold = Typeface.create("sans-serif", Typeface.BOLD);

        labelPaint.setTypeface(sansNormal);
        labelPaint.setTextSize(21f);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setColor(0xFFE8EDF2);

        editorTitlePaint.setTypeface(sansBold);
        editorTitlePaint.setTextSize(23f);
        editorTitlePaint.setTextAlign(Paint.Align.CENTER);
        editorTitlePaint.setColor(0xFFF2F5F8);

        editorSubPaint.setTypeface(sansNormal);
        editorSubPaint.setTextSize(15f);
        editorSubPaint.setTextAlign(Paint.Align.CENTER);
        editorSubPaint.setColor(0xFF8A96A3);

        editorOptPaint.setTypeface(sansBold);
        editorOptPaint.setTextSize(18f);
        editorOptPaint.setTextAlign(Paint.Align.LEFT);

        editorTagPaint.setTypeface(sansBold);
        editorTagPaint.setTextSize(14f);
        editorTagPaint.setTextAlign(Paint.Align.RIGHT);

        badgeTextPaint.setTypeface(sansBold);
        badgeTextPaint.setTextSize(20f);
        badgeTextPaint.setTextAlign(Paint.Align.CENTER);
    }

    static int catalogSize() {
        return CATALOG.length;
    }

    static boolean isValidId(String id) {
        return id != null && CATALOG_MAP.containsKey(id);
    }

    static String[] defaultSlotsCopy() {
        String[] copy = new String[SLOT_COUNT];
        System.arraycopy(DEFAULT_SLOTS, 0, copy, 0, SLOT_COUNT);
        return copy;
    }

    static String[] normalizeSlots(String[] raw) {
        String[] out = new String[SLOT_COUNT];
        Set<String> used = new HashSet<String>();
        for (int i = 0; i < SLOT_COUNT; i++) {
            String cand = (raw != null && i < raw.length && raw[i] != null) ? raw[i].trim() : null;
            if (isValidId(cand) && !used.contains(cand)) {
                out[i] = cand;
                used.add(cand);
            }
        }
        int defIdx = 0;
        for (int i = 0; i < SLOT_COUNT; i++) {
            if (out[i] != null) continue;
            while (defIdx < DEFAULT_SLOTS.length && used.contains(DEFAULT_SLOTS[defIdx])) {
                defIdx++;
            }
            if (defIdx < DEFAULT_SLOTS.length) {
                out[i] = DEFAULT_SLOTS[defIdx];
                used.add(out[i]);
            } else {
                for (ShortcutSpec s : CATALOG) {
                    if (!used.contains(s.id)) {
                        out[i] = s.id;
                        used.add(s.id);
                        break;
                    }
                }
            }
        }
        return out;
    }

    /** Assigns newId to slotIndex; if already in another slot, swaps the two slots automatically. */
    static String[] assignSlot(String[] current, int slotIndex, String newId) {
        String[] out = normalizeSlots(current);
        if (slotIndex < 0 || slotIndex >= SLOT_COUNT || !isValidId(newId)) return out;
        String prev = out[slotIndex];
        if (newId.equals(prev)) return out;
        int other = -1;
        for (int i = 0; i < SLOT_COUNT; i++) {
            if (newId.equals(out[i])) {
                other = i;
                break;
            }
        }
        out[slotIndex] = newId;
        if (other >= 0) {
            out[other] = prev;
        }
        return out;
    }

    void setKorean(boolean ko) {
        if (this.korean != ko) {
            this.korean = ko;
            invalidate();
        }
    }

    void setOnShortcutClickListener(OnShortcutClickListener l) {
        this.clickListener = l;
    }

    void setOnSlotsChangeListener(OnSlotsChangeListener l) {
        this.slotsListener = l;
    }

    void setAccentColor(int color) {
        if (this.accentColor != color) {
            this.accentColor = color;
            invalidate();
        }
    }

    void setSlots(String[] newSlots) {
        String[] norm = normalizeSlots(newSlots);
        boolean changed = false;
        for (int i = 0; i < SLOT_COUNT; i++) {
            if (!norm[i].equals(slots[i])) {
                slots[i] = norm[i];
                changed = true;
            }
        }
        if (changed) invalidate();
    }

    void setParkedState(boolean isParked, float speedKmh) {
        this.parked = isParked;
        this.lastSpeedKmh = Math.max(0f, speedKmh);
        if (!canEditNow() && editorSlot >= 0) {
            closeEditor();
            showTransientBadge(korean ? "주행이 시작되어 숏컷 편집을 닫았어요" : "Editor closed while driving");
        }
    }

    private boolean canEditNow() {
        return parked || lastSpeedKmh < 1f;
    }

    boolean isEditorOpen() {
        return editorSlot >= 0;
    }

    void closeEditor() {
        uiHandler.removeCallbacks(editorDismissRunnable);
        if (editorSlot >= 0) {
            editorSlot = -1;
            invalidate();
        }
    }

    private void scheduleEditorAutoDismiss() {
        uiHandler.removeCallbacks(editorDismissRunnable);
        uiHandler.postDelayed(editorDismissRunnable, EDITOR_AUTO_DISMISS_MS);
    }

    void showTransientBadge(String text) {
        this.badgeText = text == null ? "" : text;
        this.badgeUntilMs = SystemClock.elapsedRealtime() + BADGE_SHOW_MS;
        postInvalidateOnAnimation();
    }

    void updateStates(Map<String, String> values) {
        if (values == null) return;
        boolean changed = false;
        changed |= putState("climate", "1".equals(values.get("climate.on")) ? 1 : 0);
        changed |= putState("ac", "1".equals(values.get("climate.ac")) ? 1 : 0);
        changed |= putState("wheel_heat", "1".equals(values.get("wheel_heat")) ? 1 : 0);
        changed |= putState("rear_defrost", "1".equals(values.get("defogger")) ? 1 : 0);
        changed |= putState("seat_heat_driver", clamp(parseInt(values.get("seat_heat.driver"), 0), 0, 3));
        changed |= putState("seat_heat_passenger", clamp(parseInt(values.get("seat_heat.passenger"), 0), 0, 3));
        changed |= putState("seat_vent_driver", clamp(parseInt(values.get("seat_vent.driver"), 0), 0, 3));
        changed |= putState("seat_vent_passenger", clamp(parseInt(values.get("seat_vent.passenger"), 0), 0, 3));
        changed |= putState("seat_heat_rear_left", clamp(parseInt(values.get("seat_heat.rear_left"), 0), 0, 3));
        changed |= putState("seat_heat_rear_right", clamp(parseInt(values.get("seat_heat.rear_right"), 0), 0, 3));
        changed |= putState("front_defrost", "1".equals(values.get("climate.front_defrost")) ? 1 : 0);
        changed |= putState("recirc", "1".equals(values.get("climate.recirc")) ? 1 : 0);
        changed |= putState("door_lock", "1".equals(values.get("door.lock_state")) ? 1 : 0);
        if (changed) invalidate();
    }

    private boolean putState(String id, int val) {
        Integer prev = shortcutValues.get(id);
        if (prev != null && prev.intValue() == val) return false;
        shortcutValues.put(id, Integer.valueOf(val));
        return true;
    }

    private int stateValue(String id) {
        Integer v = shortcutValues.get(id);
        return v == null ? 0 : v.intValue();
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int parseInt(String s, int fallback) {
        if (s == null || s.isEmpty()) return fallback;
        try {
            return Math.round(Float.parseFloat(s));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static float centerBaseline(Paint p, float cy) {
        Paint.FontMetrics fm = p.getFontMetrics();
        return cy - (fm.ascent + fm.descent) * 0.5f;
    }

    private void computeRects(int w, int h) {
        float padL = 28f;
        float padR = w >= 600 ? 84f : 28f;
        float padT = 36f;
        float gap = 14f;
        float usableW = Math.max(100f, w - padL - padR);
        float tileW = (usableW - gap) * 0.5f;
        float tileH = Math.min(182f, (h - padT - 76f - gap * 2f) / 3f);

        for (int i = 0; i < SLOT_COUNT; i++) {
            int col = i % 2;
            int row = i / 2;
            float x0 = padL + col * (tileW + gap);
            float y0 = padT + row * (tileH + gap);
            tileRects[i].set(x0, y0, x0 + tileW, y0 + tileH);
        }
    }

    private int hitTest(float x, float y) {
        for (int i = 0; i < SLOT_COUNT; i++) {
            if (tileRects[i].contains(x, y)) return i;
        }
        return -1;
    }

    @Override
    protected void onDetachedFromWindow() {
        uiHandler.removeCallbacks(longPressRunnable);
        uiHandler.removeCallbacks(editorDismissRunnable);
        super.onDetachedFromWindow();
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (editorSlot >= 0) {
            if (action == MotionEvent.ACTION_UP) {
                if (ignoreUpAfterLongPress) {
                    ignoreUpAfterLongPress = false;
                    return true;
                }
                handleEditorTap(ev.getX(), ev.getY());
            } else if (action == MotionEvent.ACTION_DOWN) {
                ignoreUpAfterLongPress = false;
                scheduleEditorAutoDismiss();
            }
            return true;
        }

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                touchDownX = ev.getX();
                touchDownY = ev.getY();
                ignoreUpAfterLongPress = false;
                pressedIndex = hitTest(touchDownX, touchDownY);
                if (pressedIndex >= 0) {
                    uiHandler.removeCallbacks(longPressRunnable);
                    uiHandler.postDelayed(longPressRunnable, LONG_PRESS_MS);
                    invalidate();
                    return true;
                }
                return false;
            case MotionEvent.ACTION_MOVE:
                if (pressedIndex >= 0) {
                    float dx = Math.abs(ev.getX() - touchDownX);
                    float dy = Math.abs(ev.getY() - touchDownY);
                    if (dx > LONG_PRESS_SLOP || dy > LONG_PRESS_SLOP) {
                        uiHandler.removeCallbacks(longPressRunnable);
                    }
                    if (!tileRects[pressedIndex].contains(ev.getX(), ev.getY())) {
                        uiHandler.removeCallbacks(longPressRunnable);
                        pressedIndex = -1;
                        invalidate();
                    }
                }
                return pressedIndex >= 0;
            case MotionEvent.ACTION_CANCEL:
                uiHandler.removeCallbacks(longPressRunnable);
                ignoreUpAfterLongPress = false;
                if (pressedIndex >= 0) {
                    pressedIndex = -1;
                    invalidate();
                }
                return false;
            case MotionEvent.ACTION_UP:
                uiHandler.removeCallbacks(longPressRunnable);
                if (ignoreUpAfterLongPress) {
                    ignoreUpAfterLongPress = false;
                    pressedIndex = -1;
                    invalidate();
                    return true;
                }
                int fired = pressedIndex;
                pressedIndex = -1;
                invalidate();
                if (fired >= 0 && tileRects[fired].contains(ev.getX(), ev.getY()) && clickListener != null) {
                    ShortcutSpec spec = CATALOG_MAP.get(slots[fired]);
                    if (spec != null) {
                        clickListener.onShortcutClick(spec.command);
                    }
                }
                return true;
            default:
                return super.onTouchEvent(ev);
        }
    }

    private void handleEditorTap(float x, float y) {
        int slot = editorSlot;
        if (slot < 0 || slot >= SLOT_COUNT) {
            closeEditor();
            return;
        }
        for (int i = 0; i < CATALOG.length; i++) {
            if (editorOptionRects[i].contains(x, y)) {
                String chosenId = CATALOG[i].id;
                int prevOther = indexOfSlot(chosenId);
                String[] updated = assignSlot(slots, slot, chosenId);
                System.arraycopy(updated, 0, slots, 0, SLOT_COUNT);
                closeEditor();
                if (prevOther >= 0 && prevOther != slot) {
                    showTransientBadge(korean
                            ? ((slot + 1) + "번 ↔ " + (prevOther + 1) + "번 자리 교체")
                            : ("Swapped #" + (slot + 1) + " ↔ #" + (prevOther + 1)));
                } else {
                    String title = AppLang.shortcutTitle(chosenId, korean);
                    showTransientBadge(korean
                            ? ((slot + 1) + "번: " + title)
                            : ("#" + (slot + 1) + ": " + title));
                }
                if (slotsListener != null) {
                    String[] copy = new String[SLOT_COUNT];
                    System.arraycopy(slots, 0, copy, 0, SLOT_COUNT);
                    slotsListener.onSlotsChanged(copy);
                }
                invalidate();
                return;
            }
        }
        if (editorResetRect.contains(x, y)) {
            System.arraycopy(DEFAULT_SLOTS, 0, slots, 0, SLOT_COUNT);
            closeEditor();
            showTransientBadge(korean ? "숏컷을 기본 배치로 초기화했어요" : "Shortcuts reset to default");
            if (slotsListener != null) {
                slotsListener.onSlotsChanged(defaultSlotsCopy());
            }
            invalidate();
            return;
        }
        if (editorCloseRect.contains(x, y) || !editorCardRect.contains(x, y)) {
            closeEditor();
        }
    }

    private int indexOfSlot(String id) {
        for (int i = 0; i < SLOT_COUNT; i++) {
            if (id.equals(slots[i])) return i;
        }
        return -1;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        computeRects(w, h);
        for (int i = 0; i < SLOT_COUNT; i++) {
            drawTile(canvas, i, tileRects[i]);
        }

        float rightSafe = w >= 600 ? 80f : 0f;
        float contentW = w - rightSafe;
        float cx = contentW * 0.5f + (rightSafe > 0 ? 12f : 0f);

        if (editorSlot >= 0) {
            drawEditorPopup(canvas, cx, contentW, w, h);
        } else {
            drawTransientBadge(canvas, cx);
        }
    }

    private void drawTile(Canvas canvas, int slotIdx, RectF r) {
        String id = slots[slotIdx];
        ShortcutSpec spec = CATALOG_MAP.get(id);
        if (spec == null) return;
        int val = stateValue(id);
        boolean active = val > 0;
        boolean pressed = (slotIdx == pressedIndex);

        canvas.save();
        if (pressed) {
            canvas.scale(0.96f, 0.96f, r.centerX(), r.centerY());
        }

        fillPaint.setShader(null);
        fillPaint.setColor(0xFF05070A);
        tmpRect.set(r.left, r.top + 3f, r.right, r.bottom + 3f);
        canvas.drawRoundRect(tmpRect, 20f, 20f, fillPaint);

        fillPaint.setShader(new LinearGradient(
                0f, r.top, 0f, r.bottom,
                pressed ? 0xFF232B34 : 0xFF1B2128,
                0xFF11151A,
                Shader.TileMode.CLAMP));
        canvas.drawRoundRect(r, 20f, 20f, fillPaint);
        fillPaint.setShader(null);

        strokePaint.setStrokeWidth(1f);
        strokePaint.setColor(0x14FFFFFF);
        canvas.drawLine(r.left + 18f, r.top + 2f, r.right - 18f, r.top + 2f, strokePaint);

        strokePaint.setStrokeWidth(2f);
        strokePaint.setColor(active ? BORDER_ON : BORDER_OFF);
        canvas.drawRoundRect(r, 20f, 20f, strokePaint);

        float ledY = r.top + 22f;
        if (spec.level3) {
            float segW = 16f;
            float segH = 6f;
            float gap = 5f;
            float totalW = segW * 3f + gap * 2f;
            float x0 = r.centerX() - totalW * 0.5f;
            for (int k = 0; k < 3; k++) {
                drawLed(canvas, x0 + k * (segW + gap), ledY, segW, segH, val >= (k + 1), spec.ledMode);
            }
        } else {
            drawLed(canvas, r.centerX() - 19f, ledY, 38f, 6f, active, spec.ledMode);
        }

        float iconCenterY = r.top + r.height() * 0.50f;
        drawIcon(canvas, id, r.centerX(), iconCenterY, 74f, active, true);

        String title = AppLang.shortcutTitle(id, korean);
        float lblSize = 21f;
        labelPaint.setTextSize(lblSize);
        float maxW = r.width() - 20f;
        float tw = labelPaint.measureText(title);
        if (tw > maxW && tw > 0f) {
            labelPaint.setTextSize(Math.max(15f, lblSize * (maxW / tw)));
        }
        Paint.FontMetrics fm = labelPaint.getFontMetrics();
        float labelY = r.bottom - 20f - fm.descent * 0.3f;
        canvas.drawText(title, r.centerX(), labelY, labelPaint);

        canvas.restore();
    }

    private void drawLed(Canvas canvas, float x, float y, float w, float h, boolean on, int ledMode) {
        int onColor;
        int offColor;
        int outerGlow;
        int innerGlow;
        if (ledMode == LED_RED) {
            onColor = LED_RED_ON;
            offColor = LED_RED_OFF;
            outerGlow = 0x36FF2B3A;
            innerGlow = 0x68FF4048;
        } else if (ledMode == LED_BLUE) {
            onColor = LED_BLUE_ON;
            offColor = LED_BLUE_OFF;
            outerGlow = 0x362E9BFF;
            innerGlow = 0x683CA8FF;
        } else {
            onColor = LED_AMBER_ON;
            offColor = LED_AMBER_OFF;
            outerGlow = 0x28FF8C14;
            innerGlow = 0x55FF961E;
        }
        if (on) {
            glowPaint.setColor(outerGlow);
            tmpRect.set(x - 8f, y - 6f, x + w + 8f, y + h + 6f);
            canvas.drawRoundRect(tmpRect, 9f, 9f, glowPaint);

            glowPaint.setColor(innerGlow);
            tmpRect.set(x - 4f, y - 3f, x + w + 4f, y + h + 3f);
            canvas.drawRoundRect(tmpRect, 6f, 6f, glowPaint);
        }
        fillPaint.setShader(null);
        fillPaint.setColor(on ? onColor : offColor);
        tmpRect.set(x, y, x + w, y + h);
        canvas.drawRoundRect(tmpRect, 3f, 3f, fillPaint);
    }

    private void drawIcon(Canvas canvas, String id, float cx, float cy, float sizePx, boolean activeState, boolean tintActive) {
        if ("ac".equals(id)) {
            acTextPaint.setColor(ICON_OEM_WHITE);
            acTextPaint.setTextSize(sizePx * 0.62f);
            canvas.drawText("A/C", cx, centerBaseline(acTextPaint, cy + 1f), acTextPaint);
            return;
        }

        // Keep ALL icon strokes crisp OEM white; only the top LED bars show red (heat) / blue (vent) / amber.
        float scale = sizePx / 48f;
        canvas.save();
        canvas.translate(cx - sizePx * 0.5f, cy - sizePx * 0.5f);
        canvas.scale(scale, scale);
        iconPaint.setColor(ICON_OEM_WHITE);
        iconFillPaint.setColor(ICON_OEM_WHITE);
        iconPaint.setStrokeWidth(2.35f);

        if ("climate".equals(id)) {
            // OEM 4-blade rounded teardrop pinwheel fan
            drawOemFourBladeFan(canvas, 24f, 24f, 16.5f);
        } else if ("wheel_heat".equals(id)) {
            // OEM steering wheel + 3 upward wavy heat arrows
            canvas.drawCircle(24f, 30.5f, 11.5f, iconPaint);
            canvas.drawCircle(24f, 30.5f, 3.2f, iconPaint);
            canvas.drawLine(12.8f, 30.5f, 20.8f, 30.5f, iconPaint);
            canvas.drawLine(27.2f, 30.5f, 35.2f, 30.5f, iconPaint);
            canvas.drawLine(24f, 33.7f, 24f, 41.8f, iconPaint);
            for (float wx : new float[] { 17.5f, 24f, 30.5f }) {
                drawOemWaveArrow(canvas, wx, 17f, 6.5f, 1.3f);
            }
        } else if ("rear_defrost".equals(id)) {
            // OEM rounded rectangular rear glass + 3 wavy upward arrows rising through bottom edge
            tmpRect.set(6.5f, 11.5f, 41.5f, 31.5f);
            canvas.drawRoundRect(tmpRect, 3.8f, 3.8f, iconPaint);
            for (float wx : new float[] { 16.5f, 24f, 31.5f }) {
                drawOemWaveArrow(canvas, wx, 39.5f, 17.5f, 1.45f);
            }
        } else if ("seat_heat_driver".equals(id) || "seat_heat_passenger".equals(id)) {
            drawSeatHeaterIcon(canvas, "seat_heat_passenger".equals(id), false);
        } else if ("seat_heat_rear_left".equals(id) || "seat_heat_rear_right".equals(id)) {
            drawSeatHeaterIcon(canvas, "seat_heat_rear_right".equals(id), true);
        } else if ("seat_vent_driver".equals(id) || "seat_vent_passenger".equals(id)) {
            drawSeatVentIcon(canvas, "seat_vent_passenger".equals(id));
        } else if ("front_defrost".equals(id)) {
            // OEM fan-shaped curved windshield + 3 wavy upward arrows rising through bottom edge
            tmpPath.reset();
            tmpPath.moveTo(9.5f, 29.5f);
            tmpPath.lineTo(4.8f, 14.5f);
            tmpPath.quadTo(24f, 6.2f, 43.2f, 14.5f);
            tmpPath.lineTo(38.5f, 29.5f);
            tmpPath.quadTo(24f, 23.8f, 9.5f, 29.5f);
            tmpPath.close();
            canvas.drawPath(tmpPath, iconPaint);
            for (float wx : new float[] { 16.5f, 24f, 31.5f }) {
                drawOemWaveArrow(canvas, wx, 39.5f, 17.5f, 1.45f);
            }
        } else if ("recirc".equals(id)) {
            // OEM side-profile car silhouette + interior U-turn recirculation arrow
            drawOemRecircCarIcon(canvas);
        } else if ("door_lock".equals(id)) {
            tmpPath.reset();
            if (activeState) {
                tmpPath.moveTo(16.5f, 22f);
                tmpPath.lineTo(16.5f, 17f);
                tmpRect.set(16.5f, 9.5f, 31.5f, 24.5f);
                tmpPath.arcTo(tmpRect, 180f, 180f, false);
                tmpPath.lineTo(31.5f, 22f);
            } else {
                tmpPath.moveTo(16.5f, 22f);
                tmpPath.lineTo(16.5f, 14.5f);
                tmpRect.set(16.5f, 7f, 31.5f, 22f);
                tmpPath.arcTo(tmpRect, 180f, 155f, false);
            }
            canvas.drawPath(tmpPath, iconPaint);

            tmpRect.set(12f, 22f, 36f, 40f);
            canvas.drawRoundRect(tmpRect, 4f, 4f, iconPaint);
            canvas.drawCircle(24f, 29.5f, 2.2f, iconFillPaint);
            canvas.drawLine(24f, 31.5f, 24f, 35.5f, iconPaint);
        }

        canvas.restore();
    }

    /** OEM 4-blade curved teardrop pinwheel fan matching the factory climate & seat ventilation icons. */
    private void drawOemFourBladeFan(Canvas canvas, float cx, float cy, float radius) {
        float s = radius / 16.5f;
        canvas.save();
        canvas.translate(cx, cy);
        canvas.scale(s, s);
        canvas.drawCircle(0f, 0f, 2.6f, iconPaint);
        for (int deg = 0; deg < 360; deg += 90) {
            canvas.save();
            canvas.rotate(deg);
            tmpPath.reset();
            tmpPath.moveTo(0f, -2.8f);
            tmpPath.cubicTo(-4.8f, -6.5f, -5.2f, -14.8f, 1.2f, -15.8f);
            tmpPath.cubicTo(6.6f, -16.4f, 7.6f, -9.8f, 4.0f, -5.2f);
            tmpPath.cubicTo(2.6f, -3.5f, 1.4f, -2.6f, 0f, -2.8f);
            tmpPath.close();
            canvas.drawPath(tmpPath, iconPaint);
            canvas.restore();
        }
        canvas.restore();
    }

    /** OEM upward wavy arrow used on seat heat, front/rear defrost, and steering heat icons. */
    private void drawOemWaveArrow(Canvas canvas, float x, float yBottom, float yTop, float amp) {
        float span = yBottom - yTop;
        float stemTop = yTop + 2.4f;
        float sSpan = yBottom - stemTop;
        tmpPath.reset();
        tmpPath.moveTo(x, yBottom);
        tmpPath.cubicTo(
                x - amp, yBottom - sSpan * 0.25f,
                x - amp, yBottom - sSpan * 0.42f,
                x, yBottom - sSpan * 0.54f);
        tmpPath.cubicTo(
                x + amp, yBottom - sSpan * 0.68f,
                x + amp, yBottom - sSpan * 0.85f,
                x, stemTop);
        canvas.drawPath(tmpPath, iconPaint);

        // Crisp OEM chevron arrowhead
        float hw = span > 15f ? 2.15f : 1.75f;
        float hh = span > 15f ? 2.85f : 2.3f;
        tmpPath.reset();
        tmpPath.moveTo(x - hw, yTop + hh);
        tmpPath.lineTo(x, yTop);
        tmpPath.lineTo(x + hw, yTop + hh);
        canvas.drawPath(tmpPath, iconPaint);
    }

    /** OEM closed hollow angled bucket seat outline (driver facing right; passenger mirrored left). */
    private void drawOemSeatOutline(Canvas canvas, boolean mirrored) {
        if (mirrored) {
            canvas.translate(48f, 0f);
            canvas.scale(-1f, 1f);
        }
        tmpPath.reset();
        // Start at top-left of reclined backrest, trace clockwise around hollow L-seat profile
        tmpPath.moveTo(10.5f, 10.5f);
        tmpPath.lineTo(15.2f, 10.5f);
        tmpPath.lineTo(19.8f, 29.8f);
        tmpPath.lineTo(38.5f, 29.8f);
        tmpPath.lineTo(35.8f, 36.2f);
        tmpPath.lineTo(15.6f, 36.2f);
        tmpPath.close();
        canvas.drawPath(tmpPath, iconPaint);
    }

    private void drawSeatHeaterIcon(Canvas canvas, boolean mirrored, boolean rearRow) {
        canvas.save();
        drawOemSeatOutline(canvas, mirrored);
        iconPaint.setStrokeWidth(2.05f);
        for (float wx : new float[] { 23.0f, 28.5f, 34.0f }) {
            drawOemWaveArrow(canvas, wx, 40.5f, 15.0f, 1.15f);
        }
        canvas.restore();
        if (rearRow) {
            // Subtle "2" row badge in upper corner (unmirrored so numeral always reads cleanly)
            float bx = mirrored ? 10.5f : 37.5f;
            acTextPaint.setColor(ICON_OEM_WHITE);
            acTextPaint.setTextSize(11.5f);
            canvas.drawText("2", bx, 12.5f, acTextPaint);
        }
    }

    private void drawSeatVentIcon(Canvas canvas, boolean mirrored) {
        canvas.save();
        drawOemSeatOutline(canvas, mirrored);
        iconPaint.setStrokeWidth(2.05f);
        // 4-blade OEM pinwheel nestled above cushion inside the bucket seat
        drawOemFourBladeFan(canvas, 29.5f, 19.5f, 8.6f);
        canvas.restore();
    }

    /** OEM side-profile SUV/car silhouette with interior U-turn cabin recirculation arrow. */
    private void drawOemRecircCarIcon(Canvas canvas) {
        iconPaint.setStrokeWidth(2.25f);
        // Car outer silhouette facing left
        tmpPath.reset();
        tmpPath.moveTo(14.8f, 33.5f);
        tmpPath.lineTo(31.2f, 33.5f);
        // Rear wheel arch cutout
        tmpRect.set(31.2f, 29.9f, 38.4f, 37.1f);
        tmpPath.arcTo(tmpRect, 180f, 180f, false);
        tmpPath.lineTo(41.4f, 33.5f);
        tmpPath.quadTo(43.2f, 33.2f, 43.0f, 29.2f);
        tmpPath.lineTo(41.8f, 21.8f);
        tmpPath.quadTo(41.0f, 16.0f, 35.8f, 15.6f);
        tmpPath.lineTo(22.5f, 15.6f);
        tmpPath.quadTo(19.2f, 15.6f, 16.2f, 19.2f);
        tmpPath.lineTo(13.2f, 22.8f);
        tmpPath.lineTo(7.4f, 24.4f);
        tmpPath.quadTo(5.0f, 25.4f, 5.0f, 29.6f);
        tmpPath.quadTo(5.0f, 33.5f, 7.6f, 33.5f);
        // Front wheel arch cutout
        tmpRect.set(7.6f, 29.9f, 14.8f, 37.1f);
        tmpPath.arcTo(tmpRect, 180f, 180f, false);
        canvas.drawPath(tmpPath, iconPaint);

        // Front & rear wheel circles
        canvas.drawCircle(11.2f, 33.5f, 2.3f, iconPaint);
        canvas.drawCircle(34.8f, 33.5f, 2.3f, iconPaint);

        // Interior U-turn recirculation arrow
        iconPaint.setStrokeWidth(2.1f);
        tmpPath.reset();
        tmpPath.moveTo(20.0f, 22.2f);
        tmpPath.lineTo(31.0f, 22.2f);
        tmpRect.set(27.8f, 22.2f, 34.4f, 28.4f);
        tmpPath.arcTo(tmpRect, -90f, 180f, false);
        tmpPath.lineTo(20.4f, 28.4f);
        canvas.drawPath(tmpPath, iconPaint);

        tmpPath.reset();
        tmpPath.moveTo(23.2f, 25.8f);
        tmpPath.lineTo(19.6f, 28.4f);
        tmpPath.lineTo(23.2f, 31.0f);
        canvas.drawPath(tmpPath, iconPaint);
    }

    private void drawEditorPopup(Canvas canvas, float cx, float contentW, int fullW, int fullH) {
        fillPaint.setShader(null);
        fillPaint.setColor(0xD205070A);
        canvas.drawRect(0f, 0f, fullW, fullH, fillPaint);

        float cardW = Math.min(508f, contentW - 24f);
        float cardH = Math.min(642f, fullH - 26f);
        float left = cx - cardW * 0.5f;
        float top = (fullH - cardH) * 0.5f;
        editorCardRect.set(left, top, left + cardW, top + cardH);

        fillPaint.setColor(0xFF131921);
        canvas.drawRoundRect(editorCardRect, 24f, 24f, fillPaint);
        strokePaint.setStrokeWidth(2f);
        strokePaint.setColor(0xFF2E3A47);
        canvas.drawRoundRect(editorCardRect, 24f, 24f, strokePaint);

        String curId = slots[editorSlot];
        String curTitle = AppLang.shortcutTitle(curId, korean);
        String title = korean
                ? ((editorSlot + 1) + "번 숏컷 편집 (" + curTitle + ")")
                : ("Edit Slot #" + (editorSlot + 1) + " (" + curTitle + ")");
        canvas.drawText(title, cx, centerBaseline(editorTitlePaint, top + 32f), editorTitlePaint);

        String subText = korean
                ? (CATALOG.length + "개 기능 중 선택 · 배치된 항목을 누르면 자동으로 자리가 바뀝니다")
                : ("Pick from " + CATALOG.length + " controls · Tapping an active one swaps slots");
        editorSubPaint.setTextSize(14.5f);
        float subW = editorSubPaint.measureText(subText);
        if (subW > cardW - 32f && subW > 0f) {
            editorSubPaint.setTextSize(Math.max(12f, 14.5f * ((cardW - 32f) / subW)));
        }
        canvas.drawText(subText, cx, centerBaseline(editorSubPaint, top + 58f), editorSubPaint);

        float padX = 18f;
        float gapX = 10f;
        float gapY = 8f;
        float gridTop = top + 78f;
        int rows = (CATALOG.length + 1) / 2;
        float btnW = (cardW - padX * 2f - gapX) * 0.5f;
        float btnH = Math.min(60f, (cardH - 78f - 76f - gapY * (rows - 1)) / rows);

        for (int i = 0; i < CATALOG.length; i++) {
            ShortcutSpec opt = CATALOG[i];
            int col = i % 2;
            int row = i / 2;
            float bx = left + padX + col * (btnW + gapX);
            float by = gridTop + row * (btnH + gapY);
            editorOptionRects[i].set(bx, by, bx + btnW, by + btnH);

            int assignedSlot = indexOfSlot(opt.id);
            boolean isCurrent = (assignedSlot == editorSlot);
            boolean isOtherSlot = (assignedSlot >= 0 && !isCurrent);

            fillPaint.setColor(isCurrent ? withAlpha(accentColor, 0x33) : (isOtherSlot ? 0xFF1A232E : 0xFF161C24));
            canvas.drawRoundRect(editorOptionRects[i], 14f, 14f, fillPaint);
            strokePaint.setStrokeWidth(isCurrent ? 2f : 1.5f);
            strokePaint.setColor(isCurrent ? accentColor : (isOtherSlot ? 0xFF3B4A5B : 0xFF252F3B));
            canvas.drawRoundRect(editorOptionRects[i], 14f, 14f, strokePaint);

            drawIcon(canvas, opt.id, bx + 28f, by + btnH * 0.5f, 30f, true, false);

            String tag = null;
            float tagReserve = 12f;
            if (assignedSlot >= 0) {
                tag = isCurrent
                        ? (korean ? "현재" : "Current")
                        : (korean ? ((assignedSlot + 1) + "번⇄") : ("#" + (assignedSlot + 1) + "⇄"));
                editorTagPaint.setColor(isCurrent ? accentColor : 0xFF94A3B8);
                canvas.drawText(tag, bx + btnW - 10f, centerBaseline(editorTagPaint, by + btnH * 0.5f), editorTagPaint);
                tagReserve = editorTagPaint.measureText(tag) + 18f;
            }

            String optTitle = AppLang.shortcutTitle(opt.id, korean);
            float optMaxW = Math.max(48f, btnW - 50f - tagReserve);
            float optSize = 18f;
            editorOptPaint.setTextSize(optSize);
            float optTw = editorOptPaint.measureText(optTitle);
            if (optTw > optMaxW && optTw > 0f) {
                editorOptPaint.setTextSize(Math.max(12.5f, optSize * (optMaxW / optTw)));
            }
            editorOptPaint.setColor(isCurrent ? 0xFFFFFFFF : 0xFFE2E8F0);
            canvas.drawText(optTitle, bx + 50f, centerBaseline(editorOptPaint, by + btnH * 0.5f), editorOptPaint);
        }

        float footH = 48f;
        float footY = top + cardH - footH - 18f;
        float halfW = (cardW - padX * 2f - 12f) * 0.5f;
        editorResetRect.set(left + padX, footY, left + padX + halfW, footY + footH);
        editorCloseRect.set(left + padX + halfW + 12f, footY, left + padX + halfW + 12f + halfW, footY + footH);

        fillPaint.setColor(0xFF1D2530);
        canvas.drawRoundRect(editorResetRect, 14f, 14f, fillPaint);
        strokePaint.setStrokeWidth(1.5f);
        strokePaint.setColor(0xFF334155);
        canvas.drawRoundRect(editorResetRect, 14f, 14f, strokePaint);
        badgeTextPaint.setTextSize(17f);
        badgeTextPaint.setColor(0xFFCBD5E1);
        canvas.drawText(korean ? "기본 배치로" : "Reset Default",
                editorResetRect.centerX(), centerBaseline(badgeTextPaint, editorResetRect.centerY()), badgeTextPaint);

        fillPaint.setColor(0xFF242F3D);
        canvas.drawRoundRect(editorCloseRect, 14f, 14f, fillPaint);
        strokePaint.setColor(0xFF475569);
        canvas.drawRoundRect(editorCloseRect, 14f, 14f, strokePaint);
        badgeTextPaint.setColor(0xFFF2F5F8);
        canvas.drawText(korean ? "닫기" : "Close",
                editorCloseRect.centerX(), centerBaseline(badgeTextPaint, editorCloseRect.centerY()), badgeTextPaint);
        badgeTextPaint.setTextSize(20f);
    }

    private void drawTransientBadge(Canvas canvas, float cx) {
        long now = SystemClock.elapsedRealtime();
        long rem = badgeUntilMs - now;
        if (rem <= 0L || badgeText == null || badgeText.isEmpty()) return;
        float alphaFrac = rem < 400L ? (rem / 400f) : 1f;
        int bgAlpha = Math.round(220f * alphaFrac);
        int txtAlpha = Math.round(255f * alphaFrac);

        badgeTextPaint.setTextSize(20f);
        float tw = badgeTextPaint.measureText(badgeText);
        float bw = tw + 44f;
        float bh = 40f;
        float top = 22f;

        badgeBgPaint.setColor(Color.argb(bgAlpha, 22, 29, 38));
        tmpRect.set(cx - bw * 0.5f, top, cx + bw * 0.5f, top + bh);
        canvas.drawRoundRect(tmpRect, 20f, 20f, badgeBgPaint);

        strokePaint.setStrokeWidth(1.5f);
        strokePaint.setColor(withAlpha(accentColor, Math.round(200f * alphaFrac)));
        canvas.drawRoundRect(tmpRect, 20f, 20f, strokePaint);

        badgeTextPaint.setColor(Color.argb(txtAlpha, 232, 237, 242));
        canvas.drawText(badgeText, cx, centerBaseline(badgeTextPaint, tmpRect.centerY()), badgeTextPaint);

        postInvalidateOnAnimation();
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }
}
