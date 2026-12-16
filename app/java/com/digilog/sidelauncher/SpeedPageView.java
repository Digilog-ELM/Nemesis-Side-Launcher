package com.digilog.sidelauncher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

/**
 * Page 1: Multi-style Speedometer / RPM / Speed+RPM cluster with KO/EN localization
 * and unified 2P HEV status text when engine is stopped (RPM < 50).
 *  - Short tap: cycles 3 modes (Speed -> RPM -> Speed + RPM) across all 4 designs.
 *  - Vertical swipe UP/DOWN: switches between 4 distinct designs.
 *  - Long-press (450ms): opens 5-color palette + drive-mode auto accent sync popup.
 */
final class SpeedPageView extends View {
    interface OnStyleChangeListener {
        void onStyleChanged(int style);
    }

    interface OnModeChangeListener {
        void onModeChanged(int mode);
    }

    interface OnAccentChangeListener {
        void onAccentSelected(int accentIndex);
        void onDriveAccentToggled(boolean syncEnabled);
    }

    static final int STYLE_SPORTY_RING = 0;
    static final int STYLE_DUAL_HUD = 1;
    static final int STYLE_CLASSIC_NEEDLE = 2;
    static final int STYLE_BIG_DIGITAL = 3;
    static final int STYLE_COUNT = 4;

    static final int MODE_SPEED = 0;
    static final int MODE_RPM = 1;
    static final int MODE_COMBO = 2;
    static final int MODE_COUNT = 3;

    private static final float MAX_SPEED = 220f;
    private static final float REDZONE_START_SPEED = 180f;
    private static final float MAX_RPM = 8000f;
    private static final float REDZONE_START_RPM = 6500f;
    private static final float START_DEG = 135f;
    private static final float SWEEP_DEG = 270f;
    private static final float VERTICAL_SWIPE_THRESHOLD = 75f;
    private static final float LONG_PRESS_SLOP = 26f;
    private static final long LONG_PRESS_MS = 450L;
    private static final long PALETTE_AUTO_DISMISS_MS = 6500L;
    private static final long BADGE_SHOW_MS = 1600L;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint redPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint minorTickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint majorTickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint speedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint unitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint statusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcBounds = new RectF();
    private final RectF tmpRect = new RectF();
    private final RectF paletteCardRect = new RectF();
    private final RectF paletteSyncRect = new RectF();
    private final RectF[] paletteSwatchRects = new RectF[WidgetPrefs.ACCENT_COLORS.length];
    private final Path needlePath = new Path();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private final Typeface condensedBold;
    private final Typeface condensedNormal;

    private boolean korean = true;
    private int accentColor = 0xFF2FD3C4;
    private int selectedAccentIndex = 0;
    private boolean syncDriveAccent = false;
    private int style = STYLE_SPORTY_RING;
    private int mode = MODE_SPEED;

    private float targetSpeed = 0f;
    private float displaySpeed = 0f;
    private boolean hasReading = false;

    private float targetRpm = 0f;
    private float displayRpm = 0f;
    private boolean hasRpmReading = false;

    private String hevModeCode = "idle";
    private String hevRawTextKo = "";

    private long badgeUntilMs = 0L;
    private String badgeText = "";
    private OnStyleChangeListener styleListener;
    private OnModeChangeListener modeListener;
    private OnAccentChangeListener accentListener;

    private boolean paletteOpen = false;
    private boolean ignoreUpAfterLongPress = false;
    private float touchDownX;
    private float touchDownY;
    private boolean trackingVertical = false;
    private boolean movedBeyondTap = false;

    private final Runnable longPressRunnable = new Runnable() {
        @Override
        public void run() {
            if (!trackingVertical || paletteOpen) return;
            trackingVertical = false;
            paletteOpen = true;
            ignoreUpAfterLongPress = true;
            try {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            } catch (Throwable ignored) {
            }
            schedulePaletteAutoDismiss();
            invalidate();
        }
    };

    private final Runnable paletteDismissRunnable = new Runnable() {
        @Override
        public void run() {
            if (paletteOpen) {
                paletteOpen = false;
                invalidate();
            }
        }
    };

    SpeedPageView(Context context) {
        super(context);
        for (int i = 0; i < paletteSwatchRects.length; i++) {
            paletteSwatchRects[i] = new RectF();
        }
        condensedBold = Typeface.create("sans-serif-condensed", Typeface.BOLD);
        condensedNormal = Typeface.create("sans-serif-condensed", Typeface.NORMAL);
        Typeface sansBold = Typeface.create("sans-serif", Typeface.BOLD);

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeWidth(16f);
        trackPaint.setColor(0xFF1A2129);

        redPaint.setStyle(Paint.Style.STROKE);
        redPaint.setStrokeWidth(16f);
        redPaint.setColor(0xFF6B2A30);

        activePaint.setStyle(Paint.Style.STROKE);
        activePaint.setStrokeWidth(16f);
        activePaint.setColor(accentColor);

        minorTickPaint.setStyle(Paint.Style.STROKE);
        minorTickPaint.setStrokeWidth(2f);
        minorTickPaint.setColor(0xFF3A4450);

        majorTickPaint.setStyle(Paint.Style.STROKE);
        majorTickPaint.setStrokeWidth(3f);
        majorTickPaint.setColor(0xFF8A96A3);

        dotFillPaint.setStyle(Paint.Style.FILL);
        dotFillPaint.setColor(0xFFF2F5F8);

        dotStrokePaint.setStyle(Paint.Style.STROKE);
        dotStrokePaint.setStrokeWidth(4f);
        dotStrokePaint.setColor(0xFF0A0D11);

        labelPaint.setTypeface(condensedBold);
        labelPaint.setTextSize(19f);
        labelPaint.setTextAlign(Paint.Align.CENTER);

        speedPaint.setTypeface(condensedBold);
        speedPaint.setTextSize(166f);
        speedPaint.setTextAlign(Paint.Align.CENTER);
        speedPaint.setColor(0xFFF2F5F8);

        unitPaint.setTypeface(condensedNormal);
        unitPaint.setTextSize(26f);
        unitPaint.setTextAlign(Paint.Align.CENTER);
        unitPaint.setColor(0xFF8A96A3);

        statusPaint.setTypeface(sansBold);
        statusPaint.setTextAlign(Paint.Align.LEFT);

        fillPaint.setStyle(Paint.Style.FILL);
        badgeBgPaint.setStyle(Paint.Style.FILL);
        badgeTextPaint.setTypeface(sansBold);
        badgeTextPaint.setTextSize(20f);
        badgeTextPaint.setTextAlign(Paint.Align.CENTER);
    }

    void setKorean(boolean ko) {
        if (this.korean != ko) {
            this.korean = ko;
            invalidate();
        }
    }

    void setHevStatus(String modeCode, String rawTextKo) {
        String nextCode = (modeCode == null || modeCode.isEmpty()) ? "idle" : modeCode;
        String nextRaw = rawTextKo == null ? "" : rawTextKo;
        if (!nextCode.equals(this.hevModeCode) || !nextRaw.equals(this.hevRawTextKo)) {
            this.hevModeCode = nextCode;
            this.hevRawTextKo = nextRaw;
            invalidate();
        }
    }

    void setOnStyleChangeListener(OnStyleChangeListener listener) {
        this.styleListener = listener;
    }

    void setOnModeChangeListener(OnModeChangeListener listener) {
        this.modeListener = listener;
    }

    void setOnAccentChangeListener(OnAccentChangeListener listener) {
        this.accentListener = listener;
    }

    void setAccentSelectionState(int accentIndex, boolean syncDrive) {
        this.selectedAccentIndex = Math.max(0, Math.min(WidgetPrefs.ACCENT_COLORS.length - 1, accentIndex));
        this.syncDriveAccent = syncDrive;
        if (paletteOpen) invalidate();
    }

    boolean isPaletteOpen() {
        return paletteOpen;
    }

    void closePalette() {
        uiHandler.removeCallbacks(paletteDismissRunnable);
        if (paletteOpen) {
            paletteOpen = false;
            invalidate();
        }
    }

    private void schedulePaletteAutoDismiss() {
        uiHandler.removeCallbacks(paletteDismissRunnable);
        uiHandler.postDelayed(paletteDismissRunnable, PALETTE_AUTO_DISMISS_MS);
    }

    void showTransientBadge(String text) {
        this.badgeText = text == null ? "" : text;
        this.badgeUntilMs = SystemClock.elapsedRealtime() + BADGE_SHOW_MS;
        postInvalidateOnAnimation();
    }

    void setStyle(int newStyle, boolean showBadge) {
        int norm = normalizeStyle(newStyle);
        boolean changed = (norm != this.style);
        this.style = norm;
        if (showBadge) {
            showTransientBadge(AppLang.styleName(norm, korean));
        } else if (changed) {
            postInvalidateOnAnimation();
        }
    }

    int getStyle() {
        return style;
    }

    void setMode(int newMode, boolean showBadge) {
        int norm = normalizeMode(newMode);
        boolean changed = (norm != this.mode);
        this.mode = norm;
        if (showBadge) {
            String prefix = korean ? "표시 모드: " : "Mode: ";
            showTransientBadge(prefix + AppLang.modeName(norm, korean));
        } else if (changed) {
            postInvalidateOnAnimation();
        }
    }

    int getMode() {
        return mode;
    }

    boolean needsRpm() {
        return mode != MODE_SPEED;
    }

    static int normalizeStyle(int s) {
        return ((s % STYLE_COUNT) + STYLE_COUNT) % STYLE_COUNT;
    }

    static int normalizeMode(int m) {
        return ((m % MODE_COUNT) + MODE_COUNT) % MODE_COUNT;
    }

    static int nextMode(int currentMode) {
        return normalizeMode(currentMode + 1);
    }

    static int nextStyleForVerticalDelta(int currentStyle, float deltaY) {
        if (deltaY <= -VERTICAL_SWIPE_THRESHOLD) {
            return normalizeStyle(currentStyle + 1);
        }
        if (deltaY >= VERTICAL_SWIPE_THRESHOLD) {
            return normalizeStyle(currentStyle - 1);
        }
        return normalizeStyle(currentStyle);
    }

    void setAccentColor(int color) {
        if (this.accentColor != color) {
            this.accentColor = color;
            activePaint.setColor(color);
            invalidate();
        }
    }

    void setSpeed(float speedKmh, boolean valid) {
        float clamped = Math.max(0f, Math.min(MAX_SPEED, speedKmh));
        boolean changed = (this.hasReading != valid) || Math.abs(this.targetSpeed - clamped) > 0.05f;
        this.hasReading = valid;
        this.targetSpeed = clamped;
        if (changed) {
            if (!valid) displaySpeed = 0f;
            postInvalidateOnAnimation();
        }
    }

    void setRpm(float rpm, boolean valid) {
        float clamped = Math.max(0f, Math.min(MAX_RPM, rpm));
        boolean changed = (this.hasRpmReading != valid) || Math.abs(this.targetRpm - clamped) > 2f;
        this.hasRpmReading = valid;
        this.targetRpm = clamped;
        if (changed) {
            if (!valid) displayRpm = 0f;
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        uiHandler.removeCallbacks(longPressRunnable);
        uiHandler.removeCallbacks(paletteDismissRunnable);
        super.onDetachedFromWindow();
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (paletteOpen) {
            if (action == MotionEvent.ACTION_UP) {
                if (ignoreUpAfterLongPress) {
                    ignoreUpAfterLongPress = false;
                    return true;
                }
                handlePaletteTap(ev.getX(), ev.getY());
            } else if (action == MotionEvent.ACTION_DOWN) {
                ignoreUpAfterLongPress = false;
                schedulePaletteAutoDismiss();
            }
            return true;
        }

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                touchDownX = ev.getX();
                touchDownY = ev.getY();
                trackingVertical = true;
                movedBeyondTap = false;
                ignoreUpAfterLongPress = false;
                uiHandler.removeCallbacks(longPressRunnable);
                uiHandler.postDelayed(longPressRunnable, LONG_PRESS_MS);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (trackingVertical) {
                    float dx = Math.abs(ev.getX() - touchDownX);
                    float dy = Math.abs(ev.getY() - touchDownY);
                    if (dx > LONG_PRESS_SLOP || dy > LONG_PRESS_SLOP) {
                        movedBeyondTap = true;
                        uiHandler.removeCallbacks(longPressRunnable);
                    }
                    if (dx > dy * 1.15f && dx > 24f) {
                        trackingVertical = false;
                    }
                }
                return trackingVertical;
            case MotionEvent.ACTION_UP:
                uiHandler.removeCallbacks(longPressRunnable);
                if (trackingVertical) {
                    trackingVertical = false;
                    float dx = Math.abs(ev.getX() - touchDownX);
                    float dy = ev.getY() - touchDownY;
                    if (Math.abs(dy) >= VERTICAL_SWIPE_THRESHOLD && Math.abs(dy) > dx * 1.25f) {
                        int next = nextStyleForVerticalDelta(style, dy);
                        if (next != style) {
                            setStyle(next, true);
                            if (styleListener != null) {
                                styleListener.onStyleChanged(next);
                            }
                        }
                        return true;
                    }
                    if (!movedBeyondTap && dx <= LONG_PRESS_SLOP && Math.abs(dy) <= LONG_PRESS_SLOP) {
                        int nextM = nextMode(mode);
                        setMode(nextM, true);
                        if (modeListener != null) {
                            modeListener.onModeChanged(nextM);
                        }
                        return true;
                    }
                }
                return false;
            case MotionEvent.ACTION_CANCEL:
                uiHandler.removeCallbacks(longPressRunnable);
                trackingVertical = false;
                movedBeyondTap = false;
                ignoreUpAfterLongPress = false;
                return false;
            default:
                return super.onTouchEvent(ev);
        }
    }

    private void handlePaletteTap(float x, float y) {
        for (int i = 0; i < paletteSwatchRects.length; i++) {
            if (paletteSwatchRects[i].contains(x, y)) {
                selectedAccentIndex = i;
                syncDriveAccent = false;
                closePalette();
                showTransientBadge((korean ? "색상: " : "Color: ") + AppLang.accentName(i, korean));
                if (accentListener != null) {
                    accentListener.onAccentSelected(i);
                }
                return;
            }
        }
        if (paletteSyncRect.contains(x, y)) {
            syncDriveAccent = !syncDriveAccent;
            closePalette();
            showTransientBadge((korean ? "주행모드 색상 연동: " : "Drive Mode Sync: ") + (syncDriveAccent ? "ON" : "OFF"));
            if (accentListener != null) {
                accentListener.onDriveAccentToggled(syncDriveAccent);
            }
            return;
        }
        if (!paletteCardRect.contains(x, y)) {
            closePalette();
        }
    }

    private static float centerBaseline(Paint p, float cy) {
        Paint.FontMetrics fm = p.getFontMetrics();
        return cy - (fm.ascent + fm.descent) * 0.5f;
    }

    private static String formatRpmComma(float rpm) {
        return String.format(Locale.US, "%,d", Math.round(rpm));
    }

    /** Centered colored status dot + auto-fitted HEV status text matching Page 2 identically. */
    private void drawHevStatusInline(Canvas canvas, float cx, float cy, float maxW, float baseFontPx, float dotDia) {
        String text = AppLang.hevStatusText(hevModeCode, hevRawTextKo, korean);
        int color = AppLang.hevStatusColor(hevModeCode);
        float fontPx = baseFontPx;
        statusPaint.setTextSize(fontPx);
        float gap = Math.max(6f, dotDia * 0.7f);
        float tw = statusPaint.measureText(text);
        if (dotDia + gap + tw > maxW && tw > 0f) {
            fontPx = Math.max(13f, fontPx * ((maxW - dotDia - gap) / tw));
            statusPaint.setTextSize(fontPx);
            tw = statusPaint.measureText(text);
        }
        float totalW = dotDia + gap + tw;
        float sx = cx - totalW * 0.5f;
        fillPaint.setColor(color);
        canvas.drawCircle(sx + dotDia * 0.5f, cy, dotDia * 0.5f, fillPaint);
        statusPaint.setColor(color);
        canvas.drawText(text, sx + dotDia + gap, centerBaseline(statusPaint, cy), statusPaint);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        boolean animating = false;
        if (hasReading && Math.abs(targetSpeed - displaySpeed) > 0.15f) {
            displaySpeed += (targetSpeed - displaySpeed) * 0.6f;
            animating = true;
        } else {
            displaySpeed = targetSpeed;
        }
        if (hasRpmReading && Math.abs(targetRpm - displayRpm) > 5f) {
            displayRpm += (targetRpm - displayRpm) * 0.35f;
            animating = true;
        } else {
            displayRpm = targetRpm;
        }
        if (animating) {
            postInvalidateOnAnimation();
        }

        float rightSafe = w >= 600 ? 80f : 0f;
        float contentW = w - rightSafe;
        float cx = contentW * 0.5f + (rightSafe > 0 ? 12f : 0f);
        float gh = h - 48f;
        float cy = gh * 0.51f;
        float r = Math.min(234f, Math.min(contentW * 0.44f, gh * 0.385f));

        switch (style) {
            case STYLE_DUAL_HUD:
                drawDualHud(canvas, cx, cy, r, contentW);
                break;
            case STYLE_CLASSIC_NEEDLE:
                drawClassicNeedle(canvas, cx, cy, r);
                break;
            case STYLE_BIG_DIGITAL:
                drawBigDigital(canvas, cx, cy, contentW);
                break;
            case STYLE_SPORTY_RING:
            default:
                drawSportyRing(canvas, cx, cy, r);
                break;
        }

        if (paletteOpen) {
            drawColorPalettePopup(canvas, cx, cy, contentW, w, h);
        } else {
            drawTransientStyleBadge(canvas, cx);
        }
    }

    // ---- Style 0: Sporty Ring (Speed / RPM / Speed+RPM) ----
    private void drawSportyRing(Canvas canvas, float cx, float cy, float r) {
        float k = r / 234f;
        float ringCy = cy + r * 0.08f;
        boolean ev = hasRpmReading && targetRpm < 50f;
        int hevCol = AppLang.hevStatusColor(hevModeCode);

        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        redPaint.setStrokeCap(Paint.Cap.ROUND);
        activePaint.setStrokeCap(Paint.Cap.ROUND);

        if (mode == MODE_COMBO) {
            float maxRpmK = 8f;
            float redFromK = 6.5f;
            float rpmK = hasRpmReading ? Math.max(0f, Math.min(maxRpmK, displayRpm / 1000f)) : 0f;
            float rpmSweep = SWEEP_DEG * (rpmK / maxRpmK);

            arcBounds.set(cx - r, ringCy - r, cx + r, ringCy + r);
            trackPaint.setStrokeWidth(16f * k);
            trackPaint.setColor(0xFF1A2129);
            canvas.drawArc(arcBounds, START_DEG, SWEEP_DEG, false, trackPaint);

            redPaint.setStrokeWidth(16f * k);
            redPaint.setColor(0xFF6B2A30);
            float redStart = START_DEG + SWEEP_DEG * (redFromK / maxRpmK);
            float redSweep = SWEEP_DEG * ((maxRpmK - redFromK) / maxRpmK);
            canvas.drawArc(arcBounds, redStart, redSweep, false, redPaint);

            if (rpmSweep > 0.2f) {
                activePaint.setStrokeWidth(16f * k);
                activePaint.setColor(rpmK >= redFromK ? 0xFFFF5A4E : accentColor);
                canvas.drawArc(arcBounds, START_DEG, rpmSweep, false, activePaint);
            }

            float ri = r - 22f * k;
            float iw = 12f * Math.max(0.85f, k);
            tmpRect.set(cx - ri, ringCy - ri, cx + ri, ringCy + ri);
            trackPaint.setStrokeWidth(iw);
            trackPaint.setColor(0xFF1A2129);
            canvas.drawArc(tmpRect, START_DEG, SWEEP_DEG, false, trackPaint);

            float spdSweep = hasReading ? SWEEP_DEG * (displaySpeed / MAX_SPEED) : 0f;
            if (spdSweep > 0.2f) {
                activePaint.setStrokeWidth(iw);
                activePaint.setColor(0xFFE5483F);
                canvas.drawArc(tmpRect, START_DEG, spdSweep, false, activePaint);
            }

            labelPaint.setTextSize(24f * k);
            Paint.FontMetrics fm = labelPaint.getFontMetrics();
            float labelOff = -(fm.ascent + fm.descent) * 0.5f;
            majorTickPaint.setStrokeWidth(3f * k);
            minorTickPaint.setStrokeWidth(2f * k);
            majorTickPaint.setColor(0xFF8A96A3);
            minorTickPaint.setColor(0xFF3A4450);
            for (int i = 0; i <= 16; i++) {
                float val = i * 0.5f;
                double rad = Math.toRadians(START_DEG + SWEEP_DEG * (val / maxRpmK));
                float cos = (float) Math.cos(rad);
                float sin = (float) Math.sin(rad);
                boolean major = (i % 2 == 0);
                float r1 = r - 40f * k;
                float r2 = r - (major ? 52f : 47f) * k;
                canvas.drawLine(cx + r1 * cos, ringCy + r1 * sin, cx + r2 * cos, ringCy + r2 * sin,
                        major ? majorTickPaint : minorTickPaint);
                if (major) {
                    float lr = r - 68f * k;
                    labelPaint.setColor(val >= redFromK ? 0xFFFF7A70 : 0xFF8A96A3);
                    canvas.drawText(String.valueOf(i / 2), cx + lr * cos, ringCy + lr * sin + labelOff, labelPaint);
                }
            }

            double tipRad = Math.toRadians(START_DEG + rpmSweep);
            float dotX = cx + r * (float) Math.cos(tipRad);
            float dotY = ringCy + r * (float) Math.sin(tipRad);
            dotStrokePaint.setStrokeWidth(4f * k);
            canvas.drawCircle(dotX, dotY, 10.5f * k, dotFillPaint);
            canvas.drawCircle(dotX, dotY, 10.5f * k, dotStrokePaint);

            String spStr = hasReading ? String.valueOf(Math.round(displaySpeed)) : "--";
            speedPaint.setTextSize((spStr.length() >= 3 ? 136f : 160f) * k);
            speedPaint.setColor(0xFFF2F5F8);
            canvas.drawText(spStr, cx, centerBaseline(speedPaint, ringCy - 24f * k), speedPaint);

            unitPaint.setTextSize(22f * k);
            unitPaint.setColor(0xFF8A96A3);
            canvas.drawText("km/h", cx, centerBaseline(unitPaint, ringCy + 56f * k), unitPaint);

            trackPaint.setStrokeCap(Paint.Cap.BUTT);
            trackPaint.setStrokeWidth(2f * k);
            trackPaint.setColor(withAlpha(accentColor, 0x99));
            canvas.drawLine(cx - 72f * k, ringCy + 82f * k, cx + 72f * k, ringCy + 82f * k, trackPaint);

            if (ev) {
                drawHevStatusInline(canvas, cx, ringCy + 156f * k, 240f * k, 28f * k, 12f * k);
            } else {
                String rpmStr = !hasRpmReading ? "-- rpm" : formatRpmComma(targetRpm);
                speedPaint.setTextSize(46f * k);
                speedPaint.setColor(!hasRpmReading ? 0xFF8A96A3 : (rpmK >= redFromK ? 0xFFFF7A70 : 0xFFF2F5F8));
                canvas.drawText(rpmStr, cx, centerBaseline(speedPaint, ringCy + 164f * k), speedPaint);
            }
            return;
        }

        boolean isRpm = (mode == MODE_RPM);
        float maxVal = isRpm ? 8f : MAX_SPEED;
        float redFrom = isRpm ? 6.5f : REDZONE_START_SPEED;
        float step = isRpm ? 0.5f : 10f;
        int labelEvery = isRpm ? 1 : 20;
        float curVal = isRpm
                ? (hasRpmReading ? Math.max(0f, Math.min(maxVal, displayRpm / 1000f)) : 0f)
                : (hasReading ? Math.max(0f, Math.min(maxVal, displaySpeed)) : 0f);
        float sweep = SWEEP_DEG * (curVal / maxVal);

        arcBounds.set(cx - r, ringCy - r, cx + r, ringCy + r);
        trackPaint.setStrokeWidth(16f * k);
        trackPaint.setColor(0xFF1A2129);
        canvas.drawArc(arcBounds, START_DEG, SWEEP_DEG, false, trackPaint);

        redPaint.setStrokeWidth(16f * k);
        redPaint.setColor(0xFF6B2A30);
        float redStart = START_DEG + SWEEP_DEG * (redFrom / maxVal);
        float redSweep = SWEEP_DEG * ((maxVal - redFrom) / maxVal);
        canvas.drawArc(arcBounds, redStart, redSweep, false, redPaint);

        if (sweep > 0.2f) {
            activePaint.setStrokeWidth(16f * k);
            activePaint.setColor((isRpm && curVal >= redFrom) ? 0xFFFF5A4E : accentColor);
            canvas.drawArc(arcBounds, START_DEG, sweep, false, activePaint);
        }

        labelPaint.setTextSize(19f * Math.max(0.85f, k));
        Paint.FontMetrics fm = labelPaint.getFontMetrics();
        float labelOff = -(fm.ascent + fm.descent) * 0.5f;
        majorTickPaint.setStrokeWidth(3f * k);
        minorTickPaint.setStrokeWidth(2f * k);
        majorTickPaint.setColor(0xFF8A96A3);
        minorTickPaint.setColor(0xFF3A4450);

        int n = Math.round(maxVal / step);
        for (int i = 0; i <= n; i++) {
            float tv = i * step;
            double rad = Math.toRadians(START_DEG + SWEEP_DEG * (tv / maxVal));
            float cos = (float) Math.cos(rad);
            float sin = (float) Math.sin(rad);
            boolean major = Math.abs(tv / labelEvery - Math.round(tv / labelEvery)) < 0.001f;
            float rOuter = r - 18f * k;
            float rInner = r - (major ? 36f : 26f) * k;
            canvas.drawLine(cx + rOuter * cos, ringCy + rOuter * sin, cx + rInner * cos, ringCy + rInner * sin,
                    major ? majorTickPaint : minorTickPaint);
            if (major) {
                float rLabel = r - 58f * k;
                labelPaint.setColor(tv >= redFrom ? 0xFFFF7A70 : 0xFF8A96A3);
                canvas.drawText(String.valueOf(Math.round(tv)), cx + rLabel * cos, ringCy + rLabel * sin + labelOff, labelPaint);
            }
        }

        double tipRad = Math.toRadians(START_DEG + sweep);
        float dotX = cx + r * (float) Math.cos(tipRad);
        float dotY = ringCy + r * (float) Math.sin(tipRad);
        dotStrokePaint.setStrokeWidth(4f * k);
        canvas.drawCircle(dotX, dotY, 11f * k, dotFillPaint);
        canvas.drawCircle(dotX, dotY, 11f * k, dotStrokePaint);

        String bigText;
        if (isRpm) {
            bigText = !hasRpmReading ? "--" : (ev ? "EV" : String.valueOf(Math.round(targetRpm)));
        } else {
            bigText = hasReading ? String.valueOf(Math.round(displaySpeed)) : "--";
        }
        speedPaint.setTextSize((bigText.length() >= 4 ? 124f : 166f) * k);
        speedPaint.setColor((isRpm && ev) ? hevCol : 0xFFF2F5F8);
        canvas.drawText(bigText, cx, centerBaseline(speedPaint, ringCy - 4f * k), speedPaint);

        if (isRpm && ev) {
            drawHevStatusInline(canvas, cx, ringCy + 102f * k, 240f * k, 24f * Math.max(0.85f, k), 11f * k);
        } else {
            unitPaint.setTextSize(26f * Math.max(0.85f, k));
            unitPaint.setColor(0xFF8A96A3);
            canvas.drawText(isRpm ? "rpm" : "km/h", cx, centerBaseline(unitPaint, ringCy + 102f * k), unitPaint);
        }
    }

    // ---- Style 1: Dual Arc HUD (segmented cockpit blocks) ----
    private void drawDualHud(Canvas canvas, float cx, float cy, float r, float contentW) {
        float k = r / 234f;
        final float hudStart = 150f;
        final float hudSweep = 240f;
        final float gapDeg = 2.6f;
        boolean ev = hasRpmReading && targetRpm < 50f;
        boolean isRpmOuter = (mode != MODE_SPEED);
        int hevCol = AppLang.hevStatusColor(hevModeCode);

        int segs = isRpmOuter ? 16 : 22;
        int redIdx = isRpmOuter ? 13 : 18;
        float outerFrac = isRpmOuter
                ? (hasRpmReading ? Math.max(0f, Math.min(1f, displayRpm / MAX_RPM)) : 0f)
                : (hasReading ? Math.max(0f, Math.min(1f, displaySpeed / MAX_SPEED)) : 0f);
        int activeCount = Math.round(outerFrac * segs);
        float segSpan = hudSweep / segs;

        arcBounds.set(cx - r, cy - r, cx + r, cy + r);
        activePaint.setStrokeCap(Paint.Cap.BUTT);
        activePaint.setStrokeWidth(26f * k);
        for (int i = 0; i < segs; i++) {
            float a0 = hudStart + i * segSpan + gapDeg * 0.5f;
            float sw = segSpan - gapDeg;
            boolean redZone = (i >= redIdx);
            boolean lit = (i < activeCount);
            if (lit) {
                activePaint.setColor(redZone ? 0xFFFF5A4E : accentColor);
            } else {
                activePaint.setColor(redZone ? 0xFF3A1D22 : 0xFF1A222B);
            }
            canvas.drawArc(arcBounds, a0, sw, false, activePaint);
        }

        float innerR = r - 30f * k;
        tmpRect.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR);
        if (mode == MODE_COMBO) {
            trackPaint.setStrokeCap(Paint.Cap.ROUND);
            trackPaint.setStrokeWidth(10f * k);
            trackPaint.setColor(0xFF1E2732);
            canvas.drawArc(tmpRect, hudStart, hudSweep, false, trackPaint);

            float spdFrac = hasReading ? Math.max(0f, Math.min(1f, displaySpeed / MAX_SPEED)) : 0f;
            if (spdFrac > 0.005f) {
                activePaint.setStrokeCap(Paint.Cap.ROUND);
                activePaint.setStrokeWidth(10f * k);
                activePaint.setColor(0xFFE5483F);
                canvas.drawArc(tmpRect, hudStart, hudSweep * spdFrac, false, activePaint);
            }
        } else {
            trackPaint.setStrokeCap(Paint.Cap.BUTT);
            trackPaint.setStrokeWidth(3f * k);
            trackPaint.setColor(0xFF24303D);
            canvas.drawArc(tmpRect, hudStart, hudSweep, false, trackPaint);
            if (outerFrac > 0.005f) {
                trackPaint.setColor(withAlpha(accentColor, 0xCC));
                canvas.drawArc(tmpRect, hudStart, hudSweep * outerFrac, false, trackPaint);
            }
        }

        labelPaint.setTextSize(19f * k);
        Paint.FontMetrics fm = labelPaint.getFontMetrics();
        float labelOff = -(fm.ascent + fm.descent) * 0.5f;
        int[] marks = isRpmOuter ? new int[] { 0, 2, 4, 6, 8 } : new int[] { 0, 60, 110, 180, 220 };
        float maxVal = isRpmOuter ? 8f : MAX_SPEED;
        float redMark = isRpmOuter ? 6.5f : REDZONE_START_SPEED;
        float lr = r - (mode == MODE_COMBO ? 58f : 52f) * k;
        for (int v : marks) {
            double rad = Math.toRadians(hudStart + hudSweep * (v / maxVal));
            labelPaint.setColor(v >= redMark ? 0xFFFF7A70 : 0xFF7D8A97);
            canvas.drawText(String.valueOf(v), cx + lr * (float) Math.cos(rad), cy + lr * (float) Math.sin(rad) + labelOff, labelPaint);
        }

        if (mode == MODE_COMBO) {
            String spStr = hasReading ? String.valueOf(Math.round(displaySpeed)) : "--";
            speedPaint.setTextSize((spStr.length() >= 3 ? 140f : 164f) * k);
            speedPaint.setColor(displaySpeed >= REDZONE_START_SPEED ? 0xFFFF7A70 : 0xFFF2F5F8);
            canvas.drawText(spStr, cx, centerBaseline(speedPaint, cy - 18f * k), speedPaint);

            unitPaint.setTextSize(22f * k);
            unitPaint.setColor(0xFF8A96A3);
            canvas.drawText("KM/H", cx, centerBaseline(unitPaint, cy + 62f * k), unitPaint);

            float barW = Math.min(200f, contentW * 0.38f);
            fillPaint.setColor(withAlpha(accentColor, 0x73));
            tmpRect.set(cx - barW * 0.5f, cy + 84f * k, cx + barW * 0.5f, cy + 87.5f * k);
            canvas.drawRoundRect(tmpRect, 2f, 2f, fillPaint);

            if (ev) {
                drawHevStatusInline(canvas, cx, cy + 132f * k, 250f * k, 26f * k, 12f * k);
            } else {
                String rpmStr = !hasRpmReading ? "-- rpm" : (formatRpmComma(targetRpm) + " rpm");
                speedPaint.setTextSize(38f * k);
                speedPaint.setColor(!hasRpmReading ? 0xFF8A96A3 : (targetRpm >= REDZONE_START_RPM ? 0xFFFF7A70 : 0xFFF2F5F8));
                canvas.drawText(rpmStr, cx, centerBaseline(speedPaint, cy + 132f * k), speedPaint);
            }
        } else {
            boolean isRpm = (mode == MODE_RPM);
            String mainStr = isRpm
                    ? (!hasRpmReading ? "--" : (ev ? "EV" : String.valueOf(Math.round(targetRpm))))
                    : (hasReading ? String.valueOf(Math.round(displaySpeed)) : "--");
            speedPaint.setTextSize((mainStr.length() >= 4 ? 128f : 176f) * k);
            speedPaint.setColor(isRpm
                    ? (ev ? hevCol : (targetRpm >= REDZONE_START_RPM ? 0xFFFF7A70 : 0xFFF2F5F8))
                    : (displaySpeed >= REDZONE_START_SPEED ? 0xFFFF7A70 : 0xFFF2F5F8));
            canvas.drawText(mainStr, cx, centerBaseline(speedPaint, cy + 6f * k), speedPaint);

            float barW = Math.min(220f, contentW * 0.42f);
            fillPaint.setColor(withAlpha(accentColor, 0x60));
            tmpRect.set(cx - barW * 0.5f, cy + 92f * k, cx + barW * 0.5f, cy + 96f * k);
            canvas.drawRoundRect(tmpRect, 2f, 2f, fillPaint);

            if (isRpm && ev) {
                drawHevStatusInline(canvas, cx, cy + 132f * k, 250f * k, 24f * k, 11f * k);
            } else {
                unitPaint.setTextSize(25f * k);
                unitPaint.setColor(0xFF8A96A3);
                canvas.drawText(isRpm ? "RPM" : "KM/H", cx, centerBaseline(unitPaint, cy + 132f * k), unitPaint);
            }
        }
    }

    // ---- Style 2: Classic Needle ----
    private void drawClassicNeedle(Canvas canvas, float cx, float cy, float r) {
        float k = r / 234f;
        boolean ev = hasRpmReading && targetRpm < 50f;
        boolean isRpmDial = (mode != MODE_SPEED);
        int hevCol = AppLang.hevStatusColor(hevModeCode);

        fillPaint.setColor(0xFF10151C);
        canvas.drawCircle(cx, cy, r + 6f * k, fillPaint);
        trackPaint.setStrokeCap(Paint.Cap.BUTT);
        trackPaint.setStrokeWidth(4f * k);
        trackPaint.setColor(0xFF2B3540);
        canvas.drawCircle(cx, cy, r + 6f * k, trackPaint);

        float maxVal = isRpmDial ? 8f : MAX_SPEED;
        float redFrom = isRpmDial ? 6.5f : REDZONE_START_SPEED;
        arcBounds.set(cx - (r - 8f * k), cy - (r - 8f * k), cx + (r - 8f * k), cy + (r - 8f * k));
        redPaint.setStrokeCap(Paint.Cap.BUTT);
        redPaint.setStrokeWidth(8f * k);
        redPaint.setColor(0xFF9E2B34);
        float redStart = START_DEG + SWEEP_DEG * (redFrom / maxVal);
        float redSweep = SWEEP_DEG * ((maxVal - redFrom) / maxVal);
        canvas.drawArc(arcBounds, redStart, redSweep, false, redPaint);

        labelPaint.setTextSize(19f * k);
        Paint.FontMetrics fm = labelPaint.getFontMetrics();
        float labelOffset = -(fm.ascent + fm.descent) * 0.5f;
        float step = isRpmDial ? 0.25f : 5f;
        float majorStep = isRpmDial ? 1f : 20f;
        float midStep = isRpmDial ? 0.5f : 10f;
        int count = Math.round(maxVal / step);
        majorTickPaint.setStrokeWidth(3f * k);
        minorTickPaint.setStrokeWidth(2f * k);

        for (int i = 0; i <= count; i++) {
            float v = i * step;
            double rad = Math.toRadians(START_DEG + SWEEP_DEG * (v / maxVal));
            float cos = (float) Math.cos(rad);
            float sin = (float) Math.sin(rad);
            boolean major = Math.abs(v / majorStep - Math.round(v / majorStep)) < 0.001f;
            boolean mid = Math.abs(v / midStep - Math.round(v / midStep)) < 0.001f;
            float rOuter = r - 4f * k;
            float rInner = major ? (r - 28f * k) : (mid ? (r - 19f * k) : (r - 13f * k));
            Paint p = major ? majorTickPaint : minorTickPaint;
            p.setColor(v >= redFrom ? (major ? 0xFFFF6B63 : 0xFF8C363B) : (major ? 0xFFD8E0E8 : 0xFF47525F));
            canvas.drawLine(cx + rOuter * cos, cy + rOuter * sin, cx + rInner * cos, cy + rInner * sin, p);
            if (major) {
                float rLabel = r - 52f * k;
                labelPaint.setColor(v >= redFrom ? 0xFFFF7A70 : 0xFFD0D8E0);
                canvas.drawText(String.valueOf(Math.round(v)), cx + rLabel * cos, cy + rLabel * sin + labelOffset, labelPaint);
            }
        }
        majorTickPaint.setColor(0xFF8A96A3);
        minorTickPaint.setColor(0xFF3A4450);

        if (isRpmDial) {
            labelPaint.setTextSize(15f * k);
            labelPaint.setColor(0xFF6E7A87);
            canvas.drawText("×1000 rpm", cx, centerBaseline(labelPaint, cy - 66f * k), labelPaint);
        }

        float pillW = (mode == MODE_COMBO ? 204f : 180f) * k;
        float pillH = (mode == MODE_COMBO ? 96f : 76f) * k;
        float pillY = cy + (mode == MODE_COMBO ? 64f : 74f) * k;
        tmpRect.set(cx - pillW * 0.5f, pillY, cx + pillW * 0.5f, pillY + pillH);
        fillPaint.setColor(0xFF0A0E13);
        canvas.drawRoundRect(tmpRect, 14f * k, 14f * k, fillPaint);
        trackPaint.setStrokeWidth(2f * k);
        trackPaint.setColor(0xFF28323D);
        canvas.drawRoundRect(tmpRect, 14f * k, 14f * k, trackPaint);

        if (mode == MODE_COMBO) {
            String spStr = hasReading ? String.valueOf(Math.round(displaySpeed)) : "--";
            speedPaint.setTextSize(52f * k);
            speedPaint.setColor(0xFFF2F5F8);
            canvas.drawText(spStr, cx - 18f * k, centerBaseline(speedPaint, pillY + 36f * k), speedPaint);

            unitPaint.setTextSize(16f * k);
            unitPaint.setColor(0xFF8A96A3);
            canvas.drawText("km/h", cx + 44f * k, centerBaseline(unitPaint, pillY + 42f * k), unitPaint);

            if (ev) {
                drawHevStatusInline(canvas, cx, pillY + 74f * k, pillW - 18f * k, 18f * k, 9f * k);
            } else {
                String rpmStr = !hasRpmReading ? "-- rpm" : (formatRpmComma(targetRpm) + " rpm");
                speedPaint.setTextSize(20f * k);
                speedPaint.setColor(!hasRpmReading ? 0xFF8A96A3 : (targetRpm >= REDZONE_START_RPM ? 0xFFFF7A70 : 0xFFA9B4C0));
                canvas.drawText(rpmStr, cx, centerBaseline(speedPaint, pillY + 74f * k), speedPaint);
            }
        } else {
            boolean isRpm = (mode == MODE_RPM);
            String txt = isRpm
                    ? (!hasRpmReading ? "--" : (ev ? "EV" : String.valueOf(Math.round(targetRpm))))
                    : (hasReading ? String.valueOf(Math.round(displaySpeed)) : "--");
            speedPaint.setTextSize((txt.length() >= 4 ? 44f : 52f) * k);
            speedPaint.setColor((isRpm && ev) ? hevCol : 0xFFF2F5F8);
            canvas.drawText(txt, cx, centerBaseline(speedPaint, pillY + 31f * k), speedPaint);

            if (isRpm && ev) {
                drawHevStatusInline(canvas, cx, pillY + 60f * k, pillW - 18f * k, 16f * k, 8f * k);
            } else {
                unitPaint.setTextSize(18f * k);
                unitPaint.setColor(0xFF8A96A3);
                canvas.drawText(isRpm ? "rpm" : "km/h", cx, centerBaseline(unitPaint, pillY + 60f * k), unitPaint);
            }
        }

        float needleVal = isRpmDial
                ? (hasRpmReading ? displayRpm / 1000f : 0f)
                : (hasReading ? displaySpeed : 0f);
        float angleDeg = START_DEG + SWEEP_DEG * Math.max(0f, Math.min(1f, needleVal / maxVal));
        canvas.save();
        canvas.rotate(angleDeg, cx, cy);

        fillPaint.setColor(0x44FF4038);
        needlePath.reset();
        needlePath.moveTo(cx - 28f * k, cy - 8f * k);
        needlePath.lineTo(cx + r - 18f * k, cy);
        needlePath.lineTo(cx - 28f * k, cy + 8f * k);
        needlePath.close();
        canvas.drawPath(needlePath, fillPaint);

        fillPaint.setColor(0xFFFF463A);
        needlePath.reset();
        needlePath.moveTo(cx - 24f * k, cy - 5.5f * k);
        needlePath.lineTo(cx + r - 14f * k, cy);
        needlePath.lineTo(cx - 24f * k, cy + 5.5f * k);
        needlePath.close();
        canvas.drawPath(needlePath, fillPaint);
        canvas.restore();

        fillPaint.setColor(0xFF2B3540);
        canvas.drawCircle(cx, cy, 22f * k, fillPaint);
        fillPaint.setColor(0xFF131920);
        canvas.drawCircle(cx, cy, 13f * k, fillPaint);
        fillPaint.setColor(accentColor);
        canvas.drawCircle(cx, cy, 5f * k, fillPaint);
    }

    // ---- Style 3: Minimal Big Digital ----
    private void drawBigDigital(Canvas canvas, float cx, float cy, float contentW) {
        boolean ev = hasRpmReading && targetRpm < 50f;
        boolean isRpmBar = (mode != MODE_SPEED);
        float numCy = (mode == MODE_COMBO) ? (cy - 64f) : (cy - 42f);
        int hevCol = AppLang.hevStatusColor(hevModeCode);

        if (mode == MODE_RPM) {
            String txt = !hasRpmReading ? "--" : (ev ? "EV" : String.valueOf(Math.round(targetRpm)));
            speedPaint.setTextSize(txt.length() >= 4 ? 168f : 220f);
            speedPaint.setColor(ev ? hevCol : (targetRpm >= REDZONE_START_RPM ? 0xFFFF6B63 : 0xFFF2F5F8));
            canvas.drawText(txt, cx, centerBaseline(speedPaint, numCy), speedPaint);

            if (ev) {
                drawHevStatusInline(canvas, cx, numCy + 126f, contentW - 64f, 30f, 14f);
            } else {
                unitPaint.setTextSize(30f);
                unitPaint.setColor(0xFF8A96A3);
                canvas.drawText("rpm", cx, centerBaseline(unitPaint, numCy + 126f), unitPaint);
            }
        } else {
            String txt = hasReading ? String.valueOf(Math.round(displaySpeed)) : "--";
            speedPaint.setTextSize(mode == MODE_COMBO ? 204f : 228f);
            speedPaint.setColor(displaySpeed >= REDZONE_START_SPEED ? 0xFFFF6B63 : 0xFFF2F5F8);
            canvas.drawText(txt, cx, centerBaseline(speedPaint, numCy), speedPaint);

            unitPaint.setTextSize(28f);
            unitPaint.setColor(0xFF8A96A3);
            canvas.drawText("km/h", cx, centerBaseline(unitPaint, numCy + (mode == MODE_COMBO ? 112f : 128f)), unitPaint);
        }

        float barW = Math.min(460f, contentW - 56f);
        float barLeft = cx - barW * 0.5f;
        float barTop = numCy + (mode == MODE_COMBO ? 154f : 174f);
        float barH = 26f;
        int segs = isRpmBar ? 16 : 22;
        int redIdx = isRpmBar ? 13 : 18;
        float gap = 5f;
        float segW = (barW - gap * (segs - 1)) / segs;
        float frac = isRpmBar
                ? (hasRpmReading ? Math.max(0f, Math.min(1f, displayRpm / MAX_RPM)) : 0f)
                : (hasReading ? Math.max(0f, Math.min(1f, displaySpeed / MAX_SPEED)) : 0f);
        int litCount = Math.round(frac * segs);

        for (int i = 0; i < segs; i++) {
            float x0 = barLeft + i * (segW + gap);
            boolean redZone = (i >= redIdx);
            boolean lit = (i < litCount);
            if (lit) {
                fillPaint.setColor(redZone ? 0xFFFF5A4E : accentColor);
            } else {
                fillPaint.setColor(redZone ? 0xFF3A1D22 : 0xFF1A222B);
            }
            tmpRect.set(x0, barTop, x0 + segW, barTop + barH);
            canvas.drawRoundRect(tmpRect, 5f, 5f, fillPaint);
        }

        int[] ticks = isRpmBar ? new int[] { 0, 2, 4, 6, 8 } : new int[] { 0, 60, 120, 180, 220 };
        float maxVal = isRpmBar ? 8f : MAX_SPEED;
        float redTick = isRpmBar ? 6.5f : REDZONE_START_SPEED;
        float tickY = barTop + barH + 24f;
        labelPaint.setTextSize(18f);
        float tickBase = centerBaseline(labelPaint, tickY);
        for (int v : ticks) {
            float tx = barLeft + barW * (v / maxVal);
            labelPaint.setColor(v >= redTick ? 0xFFFF7A70 : 0xFF6E7A87);
            canvas.drawText(String.valueOf(v), tx, tickBase, labelPaint);
        }

        if (mode == MODE_COMBO) {
            if (ev) {
                drawHevStatusInline(canvas, cx, tickY + 56f, barW, 30f, 14f);
            } else {
                String rpmStr = !hasRpmReading ? "-- rpm" : (formatRpmComma(targetRpm) + " rpm");
                speedPaint.setTextSize(44f);
                speedPaint.setColor(!hasRpmReading ? 0xFF8A96A3 : (targetRpm >= REDZONE_START_RPM ? 0xFFFF7A70 : 0xFFF2F5F8));
                canvas.drawText(rpmStr, cx, centerBaseline(speedPaint, tickY + 56f), speedPaint);
            }
        }
    }

    private void drawColorPalettePopup(Canvas canvas, float cx, float cy, float contentW, int fullW, int fullH) {
        fillPaint.setColor(0xBA05070A);
        canvas.drawRect(0f, 0f, fullW, fullH, fillPaint);

        float cardW = Math.min(476f, contentW - 36f);
        float cardH = 276f;
        float left = cx - cardW * 0.5f;
        float top = cy - cardH * 0.5f;
        paletteCardRect.set(left, top, left + cardW, top + cardH);

        fillPaint.setColor(0xFF141A22);
        canvas.drawRoundRect(paletteCardRect, 24f, 24f, fillPaint);
        trackPaint.setStrokeCap(Paint.Cap.BUTT);
        trackPaint.setStrokeWidth(2f);
        trackPaint.setColor(0xFF2E3A47);
        canvas.drawRoundRect(paletteCardRect, 24f, 24f, trackPaint);

        badgeTextPaint.setTextSize(24f);
        badgeTextPaint.setColor(0xFFF2F5F8);
        canvas.drawText(korean ? "게이지 색상 선택" : "Gauge Accent Color", cx, top + 44f, badgeTextPaint);

        int n = WidgetPrefs.ACCENT_COLORS.length;
        float padX = 22f;
        float slotW = (cardW - padX * 2f) / n;
        float swCy = top + 114f;
        float swR = 27f;

        for (int i = 0; i < n; i++) {
            float sx = left + padX + slotW * (i + 0.5f);
            paletteSwatchRects[i].set(sx - slotW * 0.5f, swCy - 44f, sx + slotW * 0.5f, swCy + 56f);

            boolean active = (!syncDriveAccent && i == selectedAccentIndex);
            if (active) {
                trackPaint.setStrokeWidth(3.5f);
                trackPaint.setColor(0xFFF2F5F8);
                canvas.drawCircle(sx, swCy, swR + 7f, trackPaint);
            }
            fillPaint.setColor(WidgetPrefs.ACCENT_COLORS[i]);
            canvas.drawCircle(sx, swCy, swR, fillPaint);

            labelPaint.setTextSize(18f);
            labelPaint.setColor(active ? 0xFFF2F5F8 : 0xFF8A96A3);
            canvas.drawText(AppLang.accentName(i, korean), sx, swCy + 50f, labelPaint);
        }
        labelPaint.setTextSize(19f);

        paletteSyncRect.set(left + 24f, top + cardH - 76f, left + cardW - 24f, top + cardH - 22f);
        fillPaint.setColor(syncDriveAccent ? 0xFF19302C : 0xFF1A212A);
        canvas.drawRoundRect(paletteSyncRect, 14f, 14f, fillPaint);
        trackPaint.setStrokeWidth(2f);
        trackPaint.setColor(syncDriveAccent ? 0xFF34D399 : 0xFF2B3540);
        canvas.drawRoundRect(paletteSyncRect, 14f, 14f, trackPaint);

        badgeTextPaint.setTextSize(19f);
        badgeTextPaint.setColor(syncDriveAccent ? 0xFF34D399 : 0xFFC4CDD6);
        String syncLabel = (korean ? "주행모드 색상 자동 연동: " : "Sync Drive Mode Color: ") + (syncDriveAccent ? "ON" : "OFF");
        canvas.drawText(syncLabel, cx, centerBaseline(badgeTextPaint, paletteSyncRect.centerY()), badgeTextPaint);
        badgeTextPaint.setTextSize(20f);
    }

    private void drawTransientStyleBadge(Canvas canvas, float cx) {
        long now = SystemClock.elapsedRealtime();
        long rem = badgeUntilMs - now;
        if (rem <= 0L) return;
        float alphaFrac = rem < 400L ? (rem / 400f) : 1f;
        int bgAlpha = Math.round(215f * alphaFrac);
        int txtAlpha = Math.round(255f * alphaFrac);

        String label = (badgeText != null && !badgeText.isEmpty()) ? badgeText : AppLang.styleName(style, korean);
        float tw = badgeTextPaint.measureText(label);
        float padX = 22f;
        float bw = tw + padX * 2f;
        float bh = 40f;
        float top = 26f;

        badgeBgPaint.setColor(Color.argb(bgAlpha, 22, 29, 38));
        tmpRect.set(cx - bw * 0.5f, top, cx + bw * 0.5f, top + bh);
        canvas.drawRoundRect(tmpRect, 20f, 20f, badgeBgPaint);

        trackPaint.setStrokeCap(Paint.Cap.BUTT);
        trackPaint.setStrokeWidth(1.5f);
        trackPaint.setColor(withAlpha(accentColor, Math.round(190f * alphaFrac)));
        canvas.drawRoundRect(tmpRect, 20f, 20f, trackPaint);

        badgeTextPaint.setColor(Color.argb(txtAlpha, 232, 237, 242));
        canvas.drawText(label, cx, centerBaseline(badgeTextPaint, tmpRect.centerY()), badgeTextPaint);

        postInvalidateOnAnimation();
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }
}
