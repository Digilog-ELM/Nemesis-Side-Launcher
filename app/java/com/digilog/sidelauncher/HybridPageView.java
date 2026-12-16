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
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

/**
 * Page 2: Hybrid battery (8-segment OEM sync, Kia 4-color scale) <-> Fuel Level Gauge
 * (tap header/gauge area to toggle; persisted in WidgetPrefs), plus unified HEV status /
 * fuel range & average economy card, and drive mode cards in SMART / SPORT / ECO order.
 */
final class HybridPageView extends View {
    interface OnFuelModeChangeListener {
        void onFuelModeChanged(boolean fuelMode);
    }

    static final String[] MODE_NAMES = { "SMART", "SPORT", "ECO" };
    private static final int[] MODE_COLORS = { 0xFF5B8CFF, 0xFFFF5A4E, 0xFF34D399 };
    private static final float TAP_SLOP = 26f;
    private static final long BADGE_SHOW_MS = 1600L;

    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pctNumPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pctSymPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint statusTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint modeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scaleTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF gaugeHitRect = new RectF();
    private final Path tmpPath = new Path();

    private final Typeface sansNormal;
    private final Typeface sansBold;

    private boolean korean = true;
    private boolean fuelMode = false;
    private int accentColor = 0xFF2FD3C4;

    private int batteryPct = 50;
    private int batteryBars = -1;
    private boolean hasBattery = false;
    private String hevModeCode = "idle";
    private String hevRawTextKo = "";
    private String driveMode = "";

    private int fuelLevel = -1;     // 0..100 or -1 unknown
    private int fuelDte = -1;       // 1..1999 km or -1 unknown
    private int fuelLowFlag = -1;   // 0/1 or -1 unknown
    private float fuelAvg = Float.NaN;

    private OnFuelModeChangeListener fuelModeListener;
    private boolean trackingGaugeTap = false;
    private float touchDownX;
    private float touchDownY;
    private String badgeText = "";
    private long badgeUntilMs = 0L;

    HybridPageView(Context context) {
        super(context);
        sansNormal = Typeface.create("sans-serif", Typeface.NORMAL);
        sansBold = Typeface.create("sans-serif", Typeface.BOLD);
        Typeface condBold = Typeface.create("sans-serif-condensed", Typeface.BOLD);

        labelPaint.setTypeface(sansNormal);
        labelPaint.setTextSize(24f);
        labelPaint.setColor(0xFFC4CDD6);

        pctNumPaint.setTypeface(condBold);
        pctNumPaint.setTextSize(96f);
        pctNumPaint.setTextAlign(Paint.Align.RIGHT);

        pctSymPaint.setTypeface(condBold);
        pctSymPaint.setTextSize(40f);
        pctSymPaint.setColor(0xFF8A96A3);

        strokePaint.setStyle(Paint.Style.STROKE);
        fillPaint.setStyle(Paint.Style.FILL);

        statusTextPaint.setTypeface(sansBold);
        statusTextPaint.setTextSize(32f);
        statusTextPaint.setColor(0xFFF2F5F8);

        modeTextPaint.setTypeface(condBold);
        modeTextPaint.setTextSize(34f);
        modeTextPaint.setTextAlign(Paint.Align.CENTER);

        scaleTextPaint.setTypeface(condBold);
        scaleTextPaint.setTextSize(20f);

        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setStrokeCap(Paint.Cap.ROUND);
        iconPaint.setStrokeJoin(Paint.Join.ROUND);

        badgeBgPaint.setStyle(Paint.Style.FILL);
        badgeTextPaint.setTypeface(sansBold);
        badgeTextPaint.setTextSize(20f);
        badgeTextPaint.setTextAlign(Paint.Align.CENTER);
    }

    void setOnFuelModeChangeListener(OnFuelModeChangeListener l) {
        this.fuelModeListener = l;
    }

    void setKorean(boolean ko) {
        if (this.korean != ko) {
            this.korean = ko;
            invalidate();
        }
    }

    void setAccentColor(int color) {
        if (this.accentColor != color) {
            this.accentColor = color;
            invalidate();
        }
    }

    void setFuelMode(boolean enabled, boolean showBadge) {
        boolean changed = (this.fuelMode != enabled);
        this.fuelMode = enabled;
        if (showBadge) {
            String msg = enabled
                    ? (korean ? "연료 잔량 게이지" : "Fuel Gauge")
                    : (korean ? "하이브리드 배터리" : "Hybrid Battery");
            this.badgeText = msg;
            this.badgeUntilMs = SystemClock.elapsedRealtime() + BADGE_SHOW_MS;
            postInvalidateOnAnimation();
        } else if (changed) {
            invalidate();
        }
    }

    boolean isFuelMode() {
        return fuelMode;
    }

    /** True only when low-fuel warning flag is 1 OR a valid fuel reading (0..15%) is low. */
    static boolean isLowFuel(int level, int lowFlag) {
        return lowFlag == 1 || (level >= 0 && level <= 15);
    }

    void updateData(int batteryPercent, int bars0to8, boolean batteryValid,
                    String hevModeCode, String hevStatusTextKo, String driveMode) {
        int clamped = Math.max(0, Math.min(100, batteryPercent));
        int clampedBars = bars0to8 >= 0 ? Math.max(0, Math.min(8, bars0to8)) : -1;
        String nextCode = (hevModeCode == null || hevModeCode.isEmpty()) ? "idle" : hevModeCode;
        String nextRaw = hevStatusTextKo == null ? "" : hevStatusTextKo;
        String nextDrive = driveMode == null ? "" : driveMode.trim().toUpperCase(Locale.US);

        boolean changed = (this.batteryPct != clamped)
                || (this.batteryBars != clampedBars)
                || (this.hasBattery != batteryValid)
                || !nextCode.equals(this.hevModeCode)
                || !nextRaw.equals(this.hevRawTextKo)
                || !nextDrive.equals(this.driveMode);
        if (changed) {
            this.batteryPct = clamped;
            this.batteryBars = clampedBars;
            this.hasBattery = batteryValid;
            this.hevModeCode = nextCode;
            this.hevRawTextKo = nextRaw;
            this.driveMode = nextDrive;
            invalidate();
        }
    }

    void updateFuel(int levelPct, int dteKm, int lowFlag, float avgKmPerL) {
        int nextLvl = (levelPct >= 0 && levelPct <= 100) ? levelPct : -1;
        int nextDte = (dteKm >= 1 && dteKm <= 1999) ? dteKm : -1;
        int nextLow = (lowFlag == 0 || lowFlag == 1) ? lowFlag : -1;
        float nextAvg = (!Float.isNaN(avgKmPerL) && avgKmPerL >= 0.1f && avgKmPerL <= 99.9f) ? avgKmPerL : Float.NaN;
        boolean avgChanged = (Float.isNaN(this.fuelAvg) != Float.isNaN(nextAvg))
                || (!Float.isNaN(nextAvg) && Math.abs(this.fuelAvg - nextAvg) > 0.05f);
        if (nextLvl != this.fuelLevel || nextDte != this.fuelDte || nextLow != this.fuelLowFlag || avgChanged) {
            this.fuelLevel = nextLvl;
            this.fuelDte = nextDte;
            this.fuelLowFlag = nextLow;
            this.fuelAvg = nextAvg;
            if (fuelMode) invalidate();
        }
    }

    /** Kia HEV normal operating range 40~60%: 0~20 red, 21~39 yellow, 40~60 green, 61~100 blue. */
    static int batteryColorForPercent(int pct) {
        if (pct <= 20) return 0xFFFF4D4D;
        if (pct < 40) return 0xFFFFC53D;
        if (pct <= 60) return 0xFF3DDC84;
        return 0xFF4DA3FF;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touchDownX = ev.getX();
                touchDownY = ev.getY();
                trackingGaugeTap = gaugeHitRect.contains(touchDownX, touchDownY);
                return trackingGaugeTap;
            case MotionEvent.ACTION_MOVE:
                if (trackingGaugeTap) {
                    float dx = Math.abs(ev.getX() - touchDownX);
                    float dy = Math.abs(ev.getY() - touchDownY);
                    if (dx > TAP_SLOP || dy > TAP_SLOP || !gaugeHitRect.contains(ev.getX(), ev.getY())) {
                        trackingGaugeTap = false;
                    }
                }
                return trackingGaugeTap;
            case MotionEvent.ACTION_CANCEL:
                trackingGaugeTap = false;
                return false;
            case MotionEvent.ACTION_UP:
                if (trackingGaugeTap) {
                    trackingGaugeTap = false;
                    float dx = Math.abs(ev.getX() - touchDownX);
                    float dy = Math.abs(ev.getY() - touchDownY);
                    if (dx <= TAP_SLOP && dy <= TAP_SLOP && gaugeHitRect.contains(ev.getX(), ev.getY())) {
                        boolean next = !fuelMode;
                        setFuelMode(next, true);
                        if (fuelModeListener != null) {
                            fuelModeListener.onFuelModeChanged(next);
                        }
                        return true;
                    }
                }
                return false;
            default:
                return super.onTouchEvent(ev);
        }
    }

    private static float centerBaseline(Paint p, float cy) {
        Paint.FontMetrics fm = p.getFontMetrics();
        return cy - (fm.ascent + fm.descent) * 0.5f;
    }

    private void drawFuelPumpIcon(Canvas canvas, float x, float y, float sizePx, int color) {
        float s = sizePx / 24f;
        canvas.save();
        canvas.translate(x, y);
        canvas.scale(s, s);
        iconPaint.setColor(color);
        iconPaint.setStrokeWidth(2.0f);

        rect.set(3f, 3f, 14f, 21f);
        canvas.drawRoundRect(rect, 2f, 2f, iconPaint);

        rect.set(5.5f, 6f, 11.5f, 10.5f);
        canvas.drawRoundRect(rect, 1f, 1f, iconPaint);

        canvas.drawLine(1.5f, 21f, 15.5f, 21f, iconPaint);

        tmpPath.reset();
        tmpPath.moveTo(14f, 9.5f);
        tmpPath.lineTo(16.5f, 9.5f);
        tmpPath.quadTo(18.5f, 9.5f, 18.5f, 11.5f);
        tmpPath.lineTo(18.5f, 16.5f);
        tmpPath.quadTo(18.5f, 18.5f, 20.3f, 18.5f);
        tmpPath.quadTo(22f, 18.5f, 22f, 16.5f);
        tmpPath.lineTo(22f, 8.5f);
        tmpPath.lineTo(19f, 5.5f);
        canvas.drawPath(tmpPath, iconPaint);
        canvas.restore();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float padL = 32f;
        float padR = w >= 600 ? 84f : 32f; // Reserve 84px on right for stock handle tab
        float contentW = w - padL - padR;

        float headerBaseline = 128f;
        float barTop = 152f;
        float barH = 114f;
        float stTop = barTop + barH + 20f;
        float stH = 76f;

        // Interactive tap zone: header + battery/fuel gauge bar
        gaugeHitRect.set(padL - 8f, 64f, padL + contentW + 8f, barTop + barH + 10f);

        if (!fuelMode) {
            drawBatterySection(canvas, padL, contentW, headerBaseline, barTop, barH, stTop, stH);
        } else {
            drawFuelSection(canvas, padL, contentW, headerBaseline, barTop, barH, stTop, stH);
        }

        // 4. Drive mode label + 3 cards (SMART / SPORT / ECO order)
        float dmLabelY = stTop + stH + 62f;
        labelPaint.setTypeface(sansNormal);
        labelPaint.setColor(0xFFC4CDD6);
        canvas.drawText(korean ? "주행 모드" : "Drive Mode", padL, dmLabelY, labelPaint);

        float dmTop = dmLabelY + 20f;
        float dmH = 124f;
        float dmGap = 12f;
        float cardW = (contentW - dmGap * 2f) / 3f;
        Paint.FontMetrics mfm = modeTextPaint.getFontMetrics();
        float mOff = -(mfm.ascent + mfm.descent) * 0.5f;

        for (int i = 0; i < 3; i++) {
            float cx0 = padL + i * (cardW + dmGap);
            boolean active = MODE_NAMES[i].equals(driveMode);
            int mColor = MODE_COLORS[i];

            rect.set(cx0, dmTop, cx0 + cardW, dmTop + dmH);
            fillPaint.setShader(null);
            fillPaint.setColor(0xFF12171D);
            canvas.drawRoundRect(rect, 18f, 18f, fillPaint);

            strokePaint.setStrokeWidth(2f);
            strokePaint.setColor(active ? mColor : 0xFF1E252D);
            canvas.drawRoundRect(rect, 18f, 18f, strokePaint);

            float ledW = 40f;
            float ledH = 5f;
            float ledX = cx0 + (cardW - ledW) * 0.5f;
            float ledY = dmTop + 34f;
            fillPaint.setColor(active ? mColor : 0xFF2A333D);
            rect.set(ledX, ledY, ledX + ledW, ledY + ledH);
            canvas.drawRoundRect(rect, 3f, 3f, fillPaint);

            modeTextPaint.setColor(active ? 0xFFF2F5F8 : 0xFF6E7A87);
            canvas.drawText(MODE_NAMES[i], cx0 + cardW * 0.5f, dmTop + 82f + mOff, modeTextPaint);
        }

        float rightSafe = w >= 600 ? 80f : 0f;
        float cx = (w - rightSafe) * 0.5f + (rightSafe > 0 ? 12f : 0f);
        drawTransientBadge(canvas, cx);
    }

    private void drawBatterySection(Canvas canvas, float padL, float contentW,
                                    float headerBaseline, float barTop, float barH,
                                    float stTop, float stH) {
        int batColor = hasBattery ? batteryColorForPercent(batteryPct) : 0xFF8A96A3;

        labelPaint.setTypeface(sansNormal);
        labelPaint.setColor(0xFFC4CDD6);
        canvas.drawText(korean ? "하이브리드 배터리" : "Hybrid Battery", padL, headerBaseline - 14f, labelPaint);

        String pctStr = hasBattery ? String.valueOf(batteryPct) : "--";
        float symW = pctSymPaint.measureText("%");
        pctNumPaint.setColor(batColor);
        canvas.drawText(pctStr, padL + contentW - symW - 4f, headerBaseline, pctNumPaint);
        canvas.drawText("%", padL + contentW - symW, headerBaseline, pctSymPaint);

        // 8-segment battery bar (OEM cluster 0~8 bars 1:1) + positive terminal nub
        float nubW = 12f;
        float bodyW = contentW - nubW;
        rect.set(padL, barTop, padL + bodyW, barTop + barH);
        strokePaint.setStrokeWidth(3f);
        strokePaint.setColor(0xFF2A333D);
        canvas.drawRoundRect(rect, 16f, 16f, strokePaint);

        fillPaint.setShader(null);
        fillPaint.setColor(0xFF2A333D);
        float nubTop = barTop + (barH - 44f) * 0.5f;
        rect.set(padL + bodyW, nubTop, padL + bodyW + nubW, nubTop + 44f);
        canvas.drawRoundRect(rect, 6f, 6f, fillPaint);

        float innerPad = 11f;
        float segGap = 8f;
        float segW = (bodyW - innerPad * 2f - segGap * 7f) / 8f;
        float segTop = barTop + innerPad;
        float segBottom = barTop + barH - innerPad;
        int lit = !hasBattery ? 0
                : (batteryBars >= 0 ? batteryBars : Math.round(batteryPct * 8f / 100f));
        for (int i = 0; i < 8; i++) {
            float sx = padL + innerPad + i * (segW + segGap);
            fillPaint.setColor(i < lit ? batColor : 0xFF1A2027);
            rect.set(sx, segTop, sx + segW, segBottom);
            canvas.drawRoundRect(rect, 5f, 5f, fillPaint);
        }

        // System status pill (unified with 1P)
        rect.set(padL, stTop, padL + contentW, stTop + stH);
        fillPaint.setColor(0xFF12171D);
        canvas.drawRoundRect(rect, 16f, 16f, fillPaint);
        strokePaint.setStrokeWidth(1.5f);
        strokePaint.setColor(0xFF1E252D);
        canvas.drawRoundRect(rect, 16f, 16f, strokePaint);

        String statusText = AppLang.hevStatusText(hevModeCode, hevRawTextKo, korean);
        int statusColor = AppLang.hevStatusColor(hevModeCode);
        float stFontSize = 32f;
        statusTextPaint.setTextSize(stFontSize);
        statusTextPaint.setTextAlign(Paint.Align.LEFT);
        statusTextPaint.setColor(0xFFF2F5F8);
        float maxTextW = contentW - 56f;
        float tw = statusTextPaint.measureText(statusText);
        if (tw > maxTextW && tw > 0f) {
            stFontSize = Math.max(20f, stFontSize * (maxTextW / tw));
            statusTextPaint.setTextSize(stFontSize);
            tw = statusTextPaint.measureText(statusText);
        }
        float dotDia = 16f;
        float dotGap = 14f;
        float totalW = dotDia + dotGap + tw;
        float startX = padL + (contentW - totalW) * 0.5f;
        float stCy = stTop + stH * 0.5f;

        fillPaint.setColor(statusColor);
        canvas.drawCircle(startX + dotDia * 0.5f, stCy, dotDia * 0.5f, fillPaint);
        canvas.drawText(statusText, startX + dotDia + dotGap, centerBaseline(statusTextPaint, stCy), statusTextPaint);
    }

    private void drawFuelSection(Canvas canvas, float padL, float contentW,
                                 float headerBaseline, float barTop, float barH,
                                 float stTop, float stH) {
        boolean hasFuel = (fuelLevel >= 0);
        boolean low = isLowFuel(fuelLevel, fuelLowFlag);
        int fuelColor = low ? 0xFFFF4D4D : (hasFuel ? accentColor : 0xFF8A96A3);

        drawFuelPumpIcon(canvas, padL, headerBaseline - 43f, 28f, low ? 0xFFFF4D4D : 0xFFC4CDD6);
        labelPaint.setTypeface(low ? sansBold : sansNormal);
        labelPaint.setColor(low ? 0xFFFF4D4D : 0xFFC4CDD6);
        String headerTitle = low
                ? (korean ? "연료 잔량 · 부족" : "Low Fuel")
                : (korean ? "연료 잔량" : "Fuel Level");
        canvas.drawText(headerTitle, padL + 36f, headerBaseline - 14f, labelPaint);

        String pctStr = hasFuel ? String.valueOf(fuelLevel) : "--";
        float symW = pctSymPaint.measureText("%");
        pctNumPaint.setColor(fuelColor);
        canvas.drawText(pctStr, padL + contentW - symW - 4f, headerBaseline, pctNumPaint);
        canvas.drawText("%", padL + contentW - symW, headerBaseline, pctSymPaint);

        // Fuel gauge card (same footprint as battery bar: continuous bar + E / 1/2 / F ticks)
        rect.set(padL, barTop, padL + contentW, barTop + barH);
        fillPaint.setShader(null);
        fillPaint.setColor(0xFF12171D);
        canvas.drawRoundRect(rect, 16f, 16f, fillPaint);
        strokePaint.setStrokeWidth(3f);
        strokePaint.setColor(low ? 0xFF7A272D : 0xFF2A333D);
        canvas.drawRoundRect(rect, 16f, 16f, strokePaint);

        float trackPadX = 22f;
        float trackW = contentW - trackPadX * 2f;
        float trackX = padL + trackPadX;
        float trackY = barTop + 26f;
        float trackH = 34f;

        rect.set(trackX, trackY, trackX + trackW, trackY + trackH);
        fillPaint.setColor(0xFF1A2027);
        canvas.drawRoundRect(rect, 10f, 10f, fillPaint);

        if (hasFuel && fuelLevel > 0) {
            float fillW = Math.max(14f, trackW * (fuelLevel / 100f));
            int c0 = low ? 0xFFD9363E : withAlpha(fuelColor, 0xB8);
            int c1 = low ? 0xFFFF5A4E : fuelColor;
            fillPaint.setShader(new LinearGradient(trackX, 0f, trackX + fillW, 0f, c0, c1, Shader.TileMode.CLAMP));
            rect.set(trackX, trackY, trackX + fillW, trackY + trackH);
            canvas.drawRoundRect(rect, 10f, 10f, fillPaint);
            fillPaint.setShader(null);
        }

        // Quarter divider ticks (1/4, 1/2, 3/4)
        strokePaint.setStrokeWidth(2f);
        strokePaint.setColor(0x8C0A0D11);
        for (float frac : new float[] { 0.25f, 0.5f, 0.75f }) {
            float tx = trackX + trackW * frac;
            canvas.drawLine(tx, trackY + 2f, tx, trackY + trackH - 2f, strokePaint);
        }

        // E / 1/2 / F scale labels
        float scaleY = trackY + trackH + 28f;
        float scaleBase = centerBaseline(scaleTextPaint, scaleY);
        scaleTextPaint.setTextAlign(Paint.Align.LEFT);
        scaleTextPaint.setColor(low ? 0xFFFF6B63 : 0xFF8A96A3);
        canvas.drawText("E", trackX, scaleBase, scaleTextPaint);
        scaleTextPaint.setTextAlign(Paint.Align.CENTER);
        scaleTextPaint.setColor(0xFF6E7A87);
        canvas.drawText("1/2", trackX + trackW * 0.5f, scaleBase, scaleTextPaint);
        scaleTextPaint.setTextAlign(Paint.Align.RIGHT);
        scaleTextPaint.setColor(0xFFC4CDD6);
        canvas.drawText("F", trackX + trackW, scaleBase, scaleTextPaint);

        // Info pill: Range + Avg fuel economy (matches Home Launcher HevFuelCardController)
        rect.set(padL, stTop, padL + contentW, stTop + stH);
        fillPaint.setColor(0xFF12171D);
        canvas.drawRoundRect(rect, 16f, 16f, fillPaint);
        strokePaint.setStrokeWidth(1.5f);
        strokePaint.setColor(low ? 0xFF5E2429 : 0xFF1E252D);
        canvas.drawRoundRect(rect, 16f, 16f, strokePaint);

        String dtePart = fuelDte > 0 ? (fuelDte + " km") : "-- km";
        String avgPart = !Float.isNaN(fuelAvg) ? (String.format(Locale.US, "%.1f", fuelAvg) + " km/L") : "-- km/L";
        String infoStr = korean
                ? ("주행가능 " + dtePart + " · 평균 연비 " + avgPart)
                : ("Range " + dtePart + " · Avg " + avgPart);

        float infoSize = 27f;
        statusTextPaint.setTextSize(infoSize);
        statusTextPaint.setTextAlign(Paint.Align.CENTER);
        statusTextPaint.setColor(low ? 0xFFFF8B84 : 0xFFF2F5F8);
        float maxW = contentW - 32f;
        float iw = statusTextPaint.measureText(infoStr);
        if (iw > maxW && iw > 0f) {
            infoSize = Math.max(18f, infoSize * (maxW / iw));
            statusTextPaint.setTextSize(infoSize);
        }
        canvas.drawText(infoStr, padL + contentW * 0.5f, centerBaseline(statusTextPaint, stTop + stH * 0.5f), statusTextPaint);
    }

    private void drawTransientBadge(Canvas canvas, float cx) {
        long now = SystemClock.elapsedRealtime();
        long rem = badgeUntilMs - now;
        if (rem <= 0L || badgeText == null || badgeText.isEmpty()) return;
        float alphaFrac = rem < 400L ? (rem / 400f) : 1f;
        int bgAlpha = Math.round(215f * alphaFrac);
        int txtAlpha = Math.round(255f * alphaFrac);

        float tw = badgeTextPaint.measureText(badgeText);
        float bw = tw + 44f;
        float bh = 40f;
        float top = 22f;

        badgeBgPaint.setColor(Color.argb(bgAlpha, 22, 29, 38));
        rect.set(cx - bw * 0.5f, top, cx + bw * 0.5f, top + bh);
        canvas.drawRoundRect(rect, 20f, 20f, badgeBgPaint);

        strokePaint.setStrokeWidth(1.5f);
        strokePaint.setColor(withAlpha(accentColor, Math.round(190f * alphaFrac)));
        canvas.drawRoundRect(rect, 20f, 20f, strokePaint);

        badgeTextPaint.setColor(Color.argb(txtAlpha, 232, 237, 242));
        canvas.drawText(badgeText, cx, centerBaseline(badgeTextPaint, rect.centerY()), badgeTextPaint);
        postInvalidateOnAnimation();
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }
}
