package com.digilog.sidelauncher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import com.digilog.sidelauncher.ipc.SideWidgetProtocol;

/**
 * Page 4: Standalone Gen5W Media Playback Info, Real-Time FFT Equalizer & Transport Controls.
 *  - Exact 640x720 / 560x720 safe-area layout:
 *      * Top bar (y=22..62)
 *      * Album art card 206x206 (y=74..280)
 *      * Live 24-band FFT Equalizer Spectrum (y=292..330) — always visible alongside progress bar
 *      * Track title / artist / album (y=344..432)
 *      * Progress bar + elapsed / total time with 1s interpolation (y=452..492)
 *      * Transport buttons Prev / Play-Pause(Mute) / Next (y=516..610)
 *      * 52px clean gap above bottom 4 page dots (y=662..706)
 *  - Unified accent color follows 1P speedometer & Drive Mode color automatically.
 */
final class MediaPageView extends View {
    interface OnMediaActionListener {
        void onMediaAction(String command);
        void onMediaSourceSelected(String choice);
        void onMediaRefreshRequested();
    }

    interface OnFullscreenChangeListener {
        void onFullscreenChanged(boolean fullscreen);
    }

    private static final String[] PICKER_CHOICES = {
            MediaInfoStore.CHOICE_PROJECTION,
            MediaInfoStore.CHOICE_BT,
            MediaInfoStore.CHOICE_RADIO,
            MediaInfoStore.CHOICE_USB
    };

    private static final int HIT_NONE = -1;
    private static final int HIT_PREV = 0;
    private static final int HIT_CENTER = 1;
    private static final int HIT_NEXT = 2;
    private static final int HIT_ART = 3;
    private static final int HIT_PILL = 4;
    private static final int HIT_STATUS = 5;
    private static final int HIT_PICKER_OUTSIDE = 99;
    private static final int HIT_PICKER_BASE = 100;

    private static final long BADGE_SHOW_MS = 1400L;
    private static final long MARQUEE_HOLD_MS = 1300L;
    private static final float MARQUEE_GAP_PX = 76f;
    private static final float MARQUEE_SPEED_PX_SEC = 52f;
    private static final float MARQUEE_FADE_PX = 24f;
    private static final long MARQUEE_TICK_MS = 33L;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint artPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint statusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint artistPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint albumPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint timePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint btnSubPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint artCapPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pickerTitlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pickerSubPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF pillRect = new RectF();
    private final RectF statusRect = new RectF();
    private final RectF artRect = new RectF();
    private final RectF prevRect = new RectF();
    private final RectF centerRect = new RectF();
    private final RectF nextRect = new RectF();
    private final RectF pickerBoxRect = new RectF();
    private final RectF[] pickerItemRects = new RectF[PICKER_CHOICES.length];
    private final RectF tmpRect = new RectF();
    private final Path tmpPath = new Path();
    private final Matrix shaderMatrix = new Matrix();

    private final float[] eqLevels = new float[LiveAudioAnalyzer.BANDS];
    private boolean eqLive = false;

    private Bitmap cachedArtBmp;
    private int cachedArtVer = -1;
    private BitmapShader cachedArtShader;

    private OnMediaActionListener listener;
    private OnFullscreenChangeListener fullscreenListener;
    private MediaInfoStore.Snapshot snap = MediaInfoStore.snapshot();
    private boolean korean = true;
    private int accentColor = 0xFF2FD3C4;
    private boolean fullscreenArt = false;
    private boolean pickerOpen = false;
    private int pressedBtn = HIT_NONE;

    private String badgeText = "";
    private long badgeUntilMs = 0L;

    private String lastMarqueeTitle = "";
    private long marqueeStartMs = 0L;
    private final Runnable marqueeTicker = new Runnable() {
        @Override
        public void run() {
            if (isShown()) {
                invalidate();
            }
        }
    };

    MediaPageView(Context context) {
        super(context);
        for (int i = 0; i < pickerItemRects.length; i++) {
            pickerItemRects[i] = new RectF();
        }

        strokePaint.setStyle(Paint.Style.STROKE);
        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setStrokeCap(Paint.Cap.ROUND);
        iconPaint.setStrokeJoin(Paint.Join.ROUND);
        iconFillPaint.setStyle(Paint.Style.FILL);

        pillTextPaint.setColor(0xFFEEF4FA);
        pillTextPaint.setTextSize(17.5f);
        pillTextPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        statusPaint.setTextAlign(Paint.Align.RIGHT);
        statusPaint.setTextSize(15.5f);
        statusPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        titlePaint.setColor(0xFFF4F7FB);
        titlePaint.setTextAlign(Paint.Align.CENTER);
        titlePaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        artistPaint.setColor(0xFF97A8BD);
        artistPaint.setTextAlign(Paint.Align.CENTER);
        artistPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));

        albumPaint.setColor(0xFF64758B);
        albumPaint.setTextAlign(Paint.Align.CENTER);
        albumPaint.setTextSize(15f);

        timePaint.setColor(0xFF7C8DA3);
        timePaint.setTextSize(15.5f);
        timePaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        btnSubPaint.setTextAlign(Paint.Align.CENTER);
        btnSubPaint.setTextSize(14f);
        btnSubPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        artCapPaint.setColor(0xFF8EA0B5);
        artCapPaint.setTextAlign(Paint.Align.CENTER);
        artCapPaint.setTextSize(12.5f);
        artCapPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        badgeTextPaint.setTextAlign(Paint.Align.CENTER);
        badgeTextPaint.setTextSize(18f);
        badgeTextPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        pickerTitlePaint.setTextAlign(Paint.Align.LEFT);
        pickerTitlePaint.setTextSize(17f);
        pickerTitlePaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        pickerSubPaint.setTextAlign(Paint.Align.LEFT);
        pickerSubPaint.setTextSize(12.5f);
        pickerSubPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));

        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setTextSize(12.5f);
        hintPaint.setColor(0x78FFFFFF);
        hintPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
    }

    void setOnMediaActionListener(OnMediaActionListener l) {
        this.listener = l;
    }

    void setOnFullscreenChangeListener(OnFullscreenChangeListener l) {
        this.fullscreenListener = l;
    }

    void setFullscreenArt(boolean fullscreen) {
        if (this.fullscreenArt != fullscreen) {
            this.fullscreenArt = fullscreen;
            invalidate();
        }
    }

    boolean isPickerOpen() {
        return pickerOpen;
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

    void updateEqLevels(float[] levels, boolean live) {
        if (levels != null) {
            int n = Math.min(levels.length, eqLevels.length);
            System.arraycopy(levels, 0, eqLevels, 0, n);
        }
        this.eqLive = live;
        invalidate();
    }

    void updateSnapshot(MediaInfoStore.Snapshot snapshot) {
        if (snapshot == null) return;
        this.snap = snapshot;
        if (snapshot.artwork == null) {
            cachedArtBmp = null;
            cachedArtShader = null;
            cachedArtVer = snapshot.artVersion;
        } else if (snapshot.artVersion != cachedArtVer || snapshot.artwork != cachedArtBmp) {
            cachedArtBmp = snapshot.artwork;
            cachedArtVer = snapshot.artVersion;
            try {
                cachedArtShader = new BitmapShader(cachedArtBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            } catch (Throwable t) {
                cachedArtShader = null;
            }
        }
        invalidate();
    }

    private void showToastBadge(String msg) {
        badgeText = msg == null ? "" : msg;
        badgeUntilMs = SystemClock.elapsedRealtime() + BADGE_SHOW_MS;
        invalidate();
    }

    private void computeLayout(int w, int h) {
        float padLeft = w >= 600 ? 32f : 28f;
        float padRight = w >= 600 ? 72f : 28f;
        float contentW = Math.max(240f, w - padLeft - padRight);
        float cx = padLeft + contentW * 0.5f;
        float right = padLeft + contentW;

        // Top source pill (clickable, includes dropdown chevron) + right status refresh zone
        String srcText = AppLang.mediaSourceLabel(snap.source, korean);
        float textW = pillTextPaint.measureText(srcText);
        float pillW = Math.min(contentW - 124f, textW + 66f);
        pillRect.set(padLeft, 22f, padLeft + pillW, 64f);
        statusRect.set(right - 120f, 18f, right + 4f, 66f);

        // Source picker menu box directly below top pill
        float boxW = Math.min(contentW, 304f);
        float itemH = 62f;
        float pad = 10f;
        float boxH = pad * 2f + itemH * PICKER_CHOICES.length;
        pickerBoxRect.set(padLeft, 72f, padLeft + boxW, 72f + boxH);
        for (int i = 0; i < PICKER_CHOICES.length; i++) {
            float iy = pickerBoxRect.top + pad + i * itemH;
            pickerItemRects[i].set(pickerBoxRect.left + pad, iy + 2f, pickerBoxRect.right - pad, iy + itemH - 2f);
        }

        if (fullscreenArt) {
            artRect.set(0f, 70f, w, Math.min(430f, h - 280f));
        } else {
            float artSize = Math.min(206f, contentW - 110f);
            float artTop = 74f;
            artRect.set(cx - artSize * 0.5f, artTop, cx + artSize * 0.5f, artTop + artSize);
        }

        float sideBtnW = Math.min(104f, (contentW - 148f) * 0.5f);
        float sideBtnH = 84f;
        float centerBtnW = Math.min(124f, contentW * 0.28f);
        float centerBtnH = 92f;
        float gap = Math.min(24f, Math.max(12f, (contentW - sideBtnW * 2f - centerBtnW) * 0.5f));
        float rowCy = fullscreenArt ? Math.min(574f, h - 146f) : Math.min(564f, h - 154f);

        centerRect.set(cx - centerBtnW * 0.5f, rowCy - centerBtnH * 0.5f,
                cx + centerBtnW * 0.5f, rowCy + centerBtnH * 0.5f);
        prevRect.set(centerRect.left - gap - sideBtnW, rowCy - sideBtnH * 0.5f,
                centerRect.left - gap, rowCy + sideBtnH * 0.5f);
        nextRect.set(centerRect.right + gap, rowCy - sideBtnH * 0.5f,
                centerRect.right + gap + sideBtnW, rowCy + sideBtnH * 0.5f);
    }

    private int hitTest(float x, float y) {
        if (pickerOpen) {
            for (int i = 0; i < pickerItemRects.length; i++) {
                if (pickerItemRects[i].contains(x, y)) return HIT_PICKER_BASE + i;
            }
            if (pillRect.contains(x, y)) return HIT_PILL;
            return HIT_PICKER_OUTSIDE;
        }
        if (pillRect.contains(x, y)) return HIT_PILL;
        if (statusRect.contains(x, y)) return HIT_STATUS;
        if (prevRect.contains(x, y)) return HIT_PREV;
        if (centerRect.contains(x, y)) return HIT_CENTER;
        if (nextRect.contains(x, y)) return HIT_NEXT;
        if (artRect.contains(x, y)) return HIT_ART;
        return HIT_NONE;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (getWidth() <= 0 || getHeight() <= 0) return false;
        computeLayout(getWidth(), getHeight());
        float x = event.getX();
        float y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressedBtn = hitTest(x, y);
                if (pressedBtn >= 0) {
                    invalidate();
                    return true;
                }
                return false;
            case MotionEvent.ACTION_MOVE:
                if (pressedBtn >= 0 && hitTest(x, y) != pressedBtn) {
                    pressedBtn = HIT_NONE;
                    invalidate();
                }
                return pressedBtn >= 0 || pickerOpen;
            case MotionEvent.ACTION_CANCEL:
                pressedBtn = HIT_NONE;
                invalidate();
                return false;
            case MotionEvent.ACTION_UP: {
                int hit = hitTest(x, y);
                int prev = pressedBtn;
                pressedBtn = HIT_NONE;
                invalidate();
                if (hit >= 0 && hit == prev) {
                    try {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    } catch (Throwable ignored) {
                    }
                    handleButtonAction(hit);
                    return true;
                }
                return pickerOpen;
            }
            default:
                return false;
        }
    }

    private void handleButtonAction(int btn) {
        if (btn == HIT_PICKER_OUTSIDE) {
            pickerOpen = false;
            invalidate();
            return;
        }
        if (btn == HIT_PILL) {
            pickerOpen = !pickerOpen;
            invalidate();
            return;
        }
        if (btn >= HIT_PICKER_BASE && btn < HIT_PICKER_BASE + PICKER_CHOICES.length) {
            String choice = PICKER_CHOICES[btn - HIT_PICKER_BASE];
            pickerOpen = false;
            showToastBadge(AppLang.mediaPickerLabel(choice, korean));
            if (listener != null) listener.onMediaSourceSelected(choice);
            invalidate();
            return;
        }
        if (btn == HIT_STATUS) {
            if (listener != null) listener.onMediaRefreshRequested();
            showToastBadge(korean ? "미디어 정보 새로고침" : "Refreshing Media Info");
            return;
        }
        if (btn == HIT_ART) {
            fullscreenArt = !fullscreenArt;
            if (fullscreenListener != null) fullscreenListener.onFullscreenChanged(fullscreenArt);
            showToastBadge(fullscreenArt
                    ? (korean ? "풀스크린 앨범아트" : "Fullscreen Cover")
                    : (korean ? "기본 화면" : "Standard View"));
            invalidate();
            return;
        }
        boolean radio = snap.isRadio();
        if (btn == HIT_PREV) {
            showToastBadge(radio ? (korean ? "이전 채널" : "Prev Channel") : (korean ? "이전곡" : "Previous Track"));
            if (listener != null) listener.onMediaAction(SideWidgetProtocol.CMD_MEDIA_PREV);
        } else if (btn == HIT_NEXT) {
            showToastBadge(radio ? (korean ? "다음 채널" : "Next Channel") : (korean ? "다음곡" : "Next Track"));
            if (listener != null) listener.onMediaAction(SideWidgetProtocol.CMD_MEDIA_NEXT);
        } else if (btn == HIT_CENTER) {
            if (radio) {
                showToastBadge(snap.muted ? (korean ? "음소거 해제" : "Unmute") : (korean ? "라디오 음소거" : "Mute Radio"));
                if (listener != null) listener.onMediaAction(SideWidgetProtocol.CMD_AUDIO_MUTE_TOGGLE);
            } else {
                showToastBadge(snap.playing ? (korean ? "일시정지" : "Pause") : (korean ? "재생" : "Play"));
                if (listener != null) listener.onMediaAction(SideWidgetProtocol.CMD_MEDIA_PLAY_PAUSE);
            }
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(marqueeTicker);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        computeLayout(w, h);
        float padLeft = w >= 600 ? 32f : 28f;
        float padRight = w >= 600 ? 72f : 28f;
        float contentW = Math.max(240f, w - padLeft - padRight);
        float cx = padLeft + contentW * 0.5f;

        boolean active = !snap.isIdle() && snap.playing;
        boolean needsMarquee;
        boolean needsClockTick;

        if (fullscreenArt) {
            // Fullscreen Cover Mode (Option 1): full-bleed art + top glass bar + bottom compact title/artist/progress + 3 buttons
            drawFullscreenBackground(canvas, w, h, cx);
            drawTopBar(canvas, padLeft, padLeft + contentW, active, true);
            needsMarquee = drawFullscreenMetadata(canvas, cx, contentW - 12f);
            needsClockTick = drawFullscreenProgress(canvas, padLeft + 10f, padLeft + contentW - 10f);
            drawTransportButtons(canvas, true);
        } else {
            // Standard Mode
            glowPaint.setShader(new RadialGradient(
                    cx, 10f, 280f,
                    new int[] { withAlpha(accentColor, 0x2B), withAlpha(accentColor, 0x0A), 0x000A0D11 },
                    new float[] { 0f, 0.5f, 1f },
                    Shader.TileMode.CLAMP));
            canvas.drawRect(0f, 0f, w, 300f, glowPaint);
            glowPaint.setShader(null);

            drawTopBar(canvas, padLeft, padLeft + contentW, active, false);
            drawArtworkCard(canvas, active);
            needsMarquee = drawMetadata(canvas, cx, contentW - 12f);
            drawLiveEqualizer(canvas, padLeft + 18f, padLeft + contentW - 18f, 390f, 434f);
            needsClockTick = drawProgress(canvas, padLeft + 6f, padLeft + contentW - 6f);
            drawTransportButtons(canvas, false);
        }

        // Source picker overlay (renders cleanly on top of both Standard & Fullscreen modes)
        if (pickerOpen) {
            drawSourcePicker(canvas, w, h);
        }

        // Transient feedback toast badge
        drawTransientBadge(canvas, cx);

        // Coalesced animation / clock ticker (stops automatically when hidden or detached)
        removeCallbacks(marqueeTicker);
        if (needsMarquee && isShown()) {
            postDelayed(marqueeTicker, MARQUEE_TICK_MS);
        } else if (needsClockTick && isShown()) {
            postDelayed(marqueeTicker, 500L);
        }
    }

    private void drawTopBar(Canvas canvas, float left, float right, boolean active, boolean glassMode) {
        float cy = pillRect.centerY();
        String srcText = AppLang.mediaSourceLabel(snap.source, korean);

        canvas.save();
        if (pressedBtn == HIT_PILL) {
            canvas.scale(0.96f, 0.96f, pillRect.centerX(), cy);
        }

        fillPaint.setShader(null);
        fillPaint.setColor(glassMode ? 0xA80A0E14 : 0xFF141B24);
        canvas.drawRoundRect(pillRect, 21f, 21f, fillPaint);

        strokePaint.setStrokeWidth(pickerOpen ? 2.0f : 1.6f);
        strokePaint.setColor(pickerOpen ? accentColor : withAlpha(accentColor, active ? 0x8C : 0x58));
        canvas.drawRoundRect(pillRect, 21f, 21f, strokePaint);

        fillPaint.setColor(withAlpha(accentColor, active ? 0xFF : 0x80));
        canvas.drawCircle(pillRect.left + 19f, cy, 4.8f, fillPaint);

        float maxTextW = Math.max(40f, pillRect.width() - 62f);
        String fitSrc = ellipsize(srcText, pillTextPaint, maxTextW);
        canvas.drawText(fitSrc, pillRect.left + 33f, centerBaseline(pillTextPaint, cy), pillTextPaint);

        // Dropdown chevron indicator (▾ when closed, ▴ when open)
        float chX = pillRect.right - 19f;
        iconPaint.setColor(pickerOpen ? accentColor : 0xFF9FB1C5);
        iconPaint.setStrokeWidth(2.2f);
        tmpPath.reset();
        if (pickerOpen) {
            tmpPath.moveTo(chX - 5f, cy + 2.5f);
            tmpPath.lineTo(chX, cy - 2.5f);
            tmpPath.lineTo(chX + 5f, cy + 2.5f);
        } else {
            tmpPath.moveTo(chX - 5f, cy - 2.5f);
            tmpPath.lineTo(chX, cy + 2.5f);
            tmpPath.lineTo(chX + 5f, cy - 2.5f);
        }
        canvas.drawPath(tmpPath, iconPaint);
        canvas.restore();

        // Right status label + 4 mini bars driven by real FFT levels when live
        String statusStr;
        if (snap.isIdle()) {
            statusStr = korean ? "대기" : "IDLE";
        } else if (snap.isRadio()) {
            statusStr = snap.muted ? (korean ? "음소거" : "MUTED") : (korean ? "수신 중" : "ON AIR");
        } else {
            statusStr = snap.playing ? (korean ? "재생 중" : "PLAYING") : (korean ? "일시정지" : "PAUSED");
        }
        statusPaint.setColor(active ? accentColor : (glassMode ? 0xFFB8C6D6 : 0xFF8292A6));
        canvas.drawText(statusStr, right, centerBaseline(statusPaint, cy), statusPaint);

        float stW = statusPaint.measureText(statusStr);
        float eqRight = right - stW - 10f;
        float eqBottom = cy + 7.5f;
        int[] sampleBands = { 2, 7, 13, 19 };
        for (int i = 0; i < 4; i++) {
            float barH = (eqLive && !snap.isRadio())
                    ? (4f + eqLevels[sampleBands[i]] * 13f)
                    : 4f;
            float bx = eqRight - (3 - i) * 6.5f - 3.8f;
            fillPaint.setColor((eqLive || active) ? accentColor : (glassMode ? 0xFF64748B : 0xFF475569));
            tmpRect.set(bx, eqBottom - barH, bx + 3.8f, eqBottom);
            canvas.drawRoundRect(tmpRect, 1.9f, 1.9f, fillPaint);
        }
    }

    private void drawFullscreenBackground(Canvas canvas, int w, int h, float cx) {
        if (cachedArtShader != null && cachedArtBmp != null && !cachedArtBmp.isRecycled()) {
            float bw = cachedArtBmp.getWidth();
            float bh = cachedArtBmp.getHeight();
            float scale = Math.max((float) w / bw, (float) h / bh);
            float dx = (w - bw * scale) * 0.5f;
            float dy = (h - bh * scale) * 0.5f;
            shaderMatrix.reset();
            shaderMatrix.setScale(scale, scale);
            shaderMatrix.postTranslate(dx, dy);
            cachedArtShader.setLocalMatrix(shaderMatrix);
            artPaint.setShader(cachedArtShader);
            canvas.drawRect(0f, 0f, w, h, artPaint);
            artPaint.setShader(null);
        } else {
            fillPaint.setShader(new LinearGradient(
                    0f, 0f, w, h,
                    new int[] { 0xFF16212E, 0xFF0F1620, 0xFF090C11 },
                    new float[] { 0f, 0.5f, 1f },
                    Shader.TileMode.CLAMP));
            canvas.drawRect(0f, 0f, w, h, fillPaint);
            fillPaint.setShader(null);

            glowPaint.setShader(new RadialGradient(
                    cx, 265f, 250f,
                    new int[] { withAlpha(accentColor, 0x36), 0x00090C11 },
                    new float[] { 0f, 1f },
                    Shader.TileMode.CLAMP));
            canvas.drawRect(0f, 0f, w, h, glowPaint);
            glowPaint.setShader(null);

            tmpRect.set(cx - 130f, 130f, cx + 130f, 390f);
            drawFallbackSourceArt(canvas, tmpRect);
        }

        // Top dark scrim for top bar legibility
        fillPaint.setShader(new LinearGradient(
                0f, 0f, 0f, 145f,
                new int[] { 0xD606090D, 0x5906090D, 0x0006090D },
                new float[] { 0f, 0.65f, 1f },
                Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, w, 145f, fillPaint);

        // Bottom dark scrim for title/artist + progress + 3 glass buttons
        fillPaint.setShader(new LinearGradient(
                0f, 385f, 0f, h,
                new int[] { 0x0006090D, 0x8F06090D, 0xE006090D, 0xF506090D },
                new float[] { 0f, 0.28f, 0.62f, 1f },
                Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 385f, w, h, fillPaint);
        fillPaint.setShader(null);
    }

    private boolean drawFullscreenMetadata(Canvas canvas, float cx, float maxW) {
        String hint = korean ? "이미지를 터치하면 기본 화면으로 돌아갑니다" : "Tap artwork to return to standard view";
        canvas.drawText(hint, cx, 424f, hintPaint);

        String title;
        String artist;
        if (!snap.title.isEmpty()) {
            title = snap.title;
            artist = !snap.artist.isEmpty() ? snap.artist : (snap.isRadio() ? snap.freq : "");
        } else {
            title = AppLang.mediaSourceLabel(snap.source, korean);
            artist = korean ? "재생 버튼을 눌러 미디어를 시작하세요" : "Tap Play to start media";
        }

        if (!title.equals(lastMarqueeTitle)) {
            lastMarqueeTitle = title;
            marqueeStartMs = SystemClock.elapsedRealtime();
        }

        titlePaint.setColor(0xFFFFFFFF);
        titlePaint.setTextSize(26f);
        float tw = titlePaint.measureText(title);
        boolean needsMarquee = (tw > maxW && maxW > 40f);
        float titleBaseline = centerBaseline(titlePaint, 456f);

        if (!needsMarquee) {
            titlePaint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(title, cx, titleBaseline, titlePaint);
        } else {
            float clipLeft = cx - maxW * 0.5f;
            float clipRight = cx + maxW * 0.5f;
            float cyclePx = tw + MARQUEE_GAP_PX;
            long elapsedMs = Math.max(0L, SystemClock.elapsedRealtime() - marqueeStartMs);
            float offset = 0f;
            if (elapsedMs > MARQUEE_HOLD_MS && cyclePx > 0f) {
                offset = ((elapsedMs - MARQUEE_HOLD_MS) / 1000f * MARQUEE_SPEED_PX_SEC) % cyclePx;
            }
            canvas.save();
            canvas.clipRect(clipLeft, 434f, clipRight, 478f);
            titlePaint.setTextAlign(Paint.Align.LEFT);
            float x1 = clipLeft - offset;
            canvas.drawText(title, x1, titleBaseline, titlePaint);
            canvas.drawText(title, x1 + cyclePx, titleBaseline, titlePaint);
            titlePaint.setTextAlign(Paint.Align.CENTER);
            canvas.restore();
        }

        artistPaint.setColor(0xD6E2EAF4);
        artistPaint.setTextSize(18.5f);
        String fitArtist = ellipsize(artist, artistPaint, maxW);
        if (!fitArtist.isEmpty()) {
            canvas.drawText(fitArtist, cx, centerBaseline(artistPaint, 487f), artistPaint);
        }
        return needsMarquee;
    }

    private boolean drawFullscreenProgress(Canvas canvas, float left, float right) {
        float barY = 507f;
        float barH = 5f;
        boolean hasDur = !snap.isIdle() && !snap.isRadio() && snap.durSec > 0L;
        long livePos = snap.posSec;
        boolean interpolating = false;
        if (hasDur && livePos >= 0L && snap.playing && snap.posUpdatedAtMs > 0L) {
            long deltaSec = Math.max(0L, (SystemClock.elapsedRealtime() - snap.posUpdatedAtMs) / 1000L);
            livePos = Math.min(snap.durSec, livePos + deltaSec);
            interpolating = (livePos < snap.durSec);
        }

        fillPaint.setShader(null);
        fillPaint.setColor(0x38FFFFFF);
        tmpRect.set(left, barY, right, barY + barH);
        canvas.drawRoundRect(tmpRect, 2.5f, 2.5f, fillPaint);

        float frac = hasDur
                ? (MediaInfoStore.computeProgressPermille(livePos, snap.durSec) / 1000f)
                : ((snap.isRadio() && !snap.muted) ? 1f : 0f);
        if (frac > 0.005f) {
            float fillR = left + (right - left) * Math.min(1f, frac);
            fillPaint.setColor(accentColor);
            tmpRect.set(left, barY, fillR, barY + barH);
            canvas.drawRoundRect(tmpRect, 2.5f, 2.5f, fillPaint);
        }
        return interpolating;
    }

    private void drawSourcePicker(Canvas canvas, int w, int h) {
        fillPaint.setShader(null);
        fillPaint.setColor(0x8F04070B);
        canvas.drawRect(0f, 0f, w, h, fillPaint);

        // Panel shadow & body
        fillPaint.setColor(0x99000000);
        tmpRect.set(pickerBoxRect.left, pickerBoxRect.top + 8f, pickerBoxRect.right, pickerBoxRect.bottom + 10f);
        canvas.drawRoundRect(tmpRect, 20f, 20f, fillPaint);

        fillPaint.setColor(0xF5111822);
        canvas.drawRoundRect(pickerBoxRect, 20f, 20f, fillPaint);

        strokePaint.setStrokeWidth(1.6f);
        strokePaint.setColor(withAlpha(accentColor, 0x8C));
        canvas.drawRoundRect(pickerBoxRect, 20f, 20f, strokePaint);

        for (int i = 0; i < PICKER_CHOICES.length; i++) {
            String choice = PICKER_CHOICES[i];
            RectF ir = pickerItemRects[i];
            boolean selected = MediaInfoStore.CHOICE_PROJECTION.equals(choice)
                    ? snap.isProjection()
                    : choice.equals(snap.source);
            boolean pressed = (pressedBtn == HIT_PICKER_BASE + i);

            if (selected || pressed) {
                fillPaint.setColor(withAlpha(accentColor, pressed ? 0x36 : 0x26));
                canvas.drawRoundRect(ir, 14f, 14f, fillPaint);
                strokePaint.setStrokeWidth(1.4f);
                strokePaint.setColor(withAlpha(accentColor, selected ? 0xA6 : 0x60));
                canvas.drawRoundRect(ir, 14f, 14f, strokePaint);
            }

            fillPaint.setColor(selected ? accentColor : 0xFF475569);
            canvas.drawCircle(ir.left + 20f, ir.centerY(), 5f, fillPaint);

            pickerTitlePaint.setColor(selected ? 0xFFFFFFFF : 0xFFDCE5F0);
            canvas.drawText(AppLang.mediaPickerLabel(choice, korean),
                    ir.left + 36f, centerBaseline(pickerTitlePaint, ir.top + 21f), pickerTitlePaint);

            pickerSubPaint.setColor(selected ? withAlpha(accentColor, 0xF0) : 0xFF7C8DA3);
            canvas.drawText(AppLang.mediaPickerSubtitle(choice, korean),
                    ir.left + 36f, centerBaseline(pickerSubPaint, ir.top + 42f), pickerSubPaint);

            if (selected) {
                iconPaint.setColor(accentColor);
                iconPaint.setStrokeWidth(2.6f);
                float cx = ir.right - 22f;
                float cy = ir.centerY();
                tmpPath.reset();
                tmpPath.moveTo(cx - 6f, cy);
                tmpPath.lineTo(cx - 1.5f, cy + 5f);
                tmpPath.lineTo(cx + 7f, cy - 5f);
                canvas.drawPath(tmpPath, iconPaint);
            }
        }
    }

    private void drawArtworkCard(Canvas canvas, boolean active) {
        canvas.save();
        if (pressedBtn == HIT_ART) {
            canvas.scale(0.97f, 0.97f, artRect.centerX(), artRect.centerY());
        }

        if (active) {
            glowPaint.setShader(null);
            glowPaint.setColor(withAlpha(accentColor, 0x22));
            tmpRect.set(artRect.left - 8f, artRect.top - 6f, artRect.right + 8f, artRect.bottom + 8f);
            canvas.drawRoundRect(tmpRect, 30f, 30f, glowPaint);
        }

        fillPaint.setShader(null);
        fillPaint.setColor(0xFF05070A);
        tmpRect.set(artRect.left, artRect.top + 5f, artRect.right, artRect.bottom + 5f);
        canvas.drawRoundRect(tmpRect, 24f, 24f, fillPaint);

        fillPaint.setShader(new LinearGradient(
                artRect.left, artRect.top, artRect.right, artRect.bottom,
                0xFF17212E, 0xFF0E141C, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(artRect, 24f, 24f, fillPaint);
        fillPaint.setShader(null);

        if (cachedArtShader != null && cachedArtBmp != null && !cachedArtBmp.isRecycled()) {
            float bw = cachedArtBmp.getWidth();
            float bh = cachedArtBmp.getHeight();
            float scale = Math.max(artRect.width() / bw, artRect.height() / bh);
            float dx = artRect.left + (artRect.width() - bw * scale) * 0.5f;
            float dy = artRect.top + (artRect.height() - bh * scale) * 0.5f;
            shaderMatrix.reset();
            shaderMatrix.setScale(scale, scale);
            shaderMatrix.postTranslate(dx, dy);
            cachedArtShader.setLocalMatrix(shaderMatrix);
            artPaint.setShader(cachedArtShader);
            canvas.drawRoundRect(artRect, 24f, 24f, artPaint);
            artPaint.setShader(null);
        } else {
            drawFallbackSourceArt(canvas, artRect);
        }

        // Subtle fullscreen-expand icon badge in bottom-right corner
        tmpRect.set(artRect.right - 34f, artRect.bottom - 34f, artRect.right - 10f, artRect.bottom - 10f);
        fillPaint.setShader(null);
        fillPaint.setColor(0xA60A0E14);
        canvas.drawRoundRect(tmpRect, 8f, 8f, fillPaint);
        iconPaint.setColor(0xC0FFFFFF);
        iconPaint.setStrokeWidth(1.6f);
        tmpPath.reset();
        tmpPath.moveTo(tmpRect.left + 7f, tmpRect.top + 11f);
        tmpPath.lineTo(tmpRect.left + 7f, tmpRect.top + 7f);
        tmpPath.lineTo(tmpRect.left + 11f, tmpRect.top + 7f);
        tmpPath.moveTo(tmpRect.right - 7f, tmpRect.bottom - 11f);
        tmpPath.lineTo(tmpRect.right - 7f, tmpRect.bottom - 7f);
        tmpPath.lineTo(tmpRect.right - 11f, tmpRect.bottom - 7f);
        canvas.drawPath(tmpPath, iconPaint);

        strokePaint.setStrokeWidth(2f);
        strokePaint.setColor(active ? withAlpha(accentColor, 0x88) : 0xFF283546);
        canvas.drawRoundRect(artRect, 24f, 24f, strokePaint);
        canvas.restore();
    }

    /** Real-time 24-band FFT spectrum bar row (sits cleanly between album art and track title). */
    private void drawLiveEqualizer(Canvas canvas, float left, float right, float top, float bottom) {
        int bands = eqLevels.length;
        float availW = Math.max(120f, right - left);
        float maxH = Math.max(16f, bottom - top);
        float gap = 5f;
        float barW = Math.max(4f, (availW - gap * (bands - 1)) / bands);
        float totalW = barW * bands + gap * (bands - 1);
        float x0 = left + (availW - totalW) * 0.5f;

        for (int i = 0; i < bands; i++) {
            float lvl = eqLive ? Math.max(0f, Math.min(1f, eqLevels[i])) : 0f;
            float h = 4f + lvl * (maxH - 4f);
            float bx = x0 + i * (barW + gap);
            float by = bottom - h;

            if (eqLive && lvl > 0.08f) {
                fillPaint.setShader(new LinearGradient(
                        0f, by, 0f, bottom,
                        accentColor, withAlpha(accentColor, 0x55), Shader.TileMode.CLAMP));
            } else {
                fillPaint.setShader(null);
                fillPaint.setColor(0xFF1E2733);
            }
            tmpRect.set(bx, by, bx + barW, bottom);
            canvas.drawRoundRect(tmpRect, barW * 0.45f, barW * 0.45f, fillPaint);
        }
        fillPaint.setShader(null);
    }

    private void drawFallbackSourceArt(Canvas canvas, RectF r) {
        float cx = r.centerX();
        float cy = r.centerY() - 8f;
        String src = snap.source;

        iconPaint.setColor(snap.isIdle() ? 0xFF475569 : accentColor);
        iconFillPaint.setColor(snap.isIdle() ? 0xFF475569 : accentColor);
        iconPaint.setStrokeWidth(4.2f);

        String cap;
        if ("aa".equals(src)) {
            strokePaint.setStrokeWidth(2f);
            strokePaint.setColor(0x28E8EDF2);
            canvas.drawCircle(cx, cy, 50f, strokePaint);
            tmpPath.reset();
            tmpPath.moveTo(cx, cy - 36f);
            tmpPath.lineTo(cx + 33f, cy + 28f);
            tmpPath.lineTo(cx, cy + 14f);
            tmpPath.lineTo(cx - 33f, cy + 28f);
            tmpPath.close();
            canvas.drawPath(tmpPath, iconPaint);
            cap = "ANDROID AUTO";
        } else if ("carplay".equals(src)) {
            strokePaint.setStrokeWidth(2f);
            strokePaint.setColor(0x28E8EDF2);
            canvas.drawCircle(cx, cy, 50f, strokePaint);
            tmpPath.reset();
            tmpPath.moveTo(cx - 14f, cy - 24f);
            tmpPath.lineTo(cx + 26f, cy);
            tmpPath.lineTo(cx - 14f, cy + 24f);
            tmpPath.close();
            canvas.drawPath(tmpPath, iconPaint);
            cap = "CARPLAY";
        } else if ("radio".equals(src)) {
            iconPaint.setStrokeWidth(3.5f);
            tmpRect.set(cx - 46f, cy - 46f, cx + 46f, cy + 46f);
            canvas.drawArc(tmpRect, 145f, 70f, false, iconPaint);
            canvas.drawArc(tmpRect, -35f, 70f, false, iconPaint);
            tmpRect.set(cx - 28f, cy - 28f, cx + 28f, cy + 28f);
            canvas.drawArc(tmpRect, 145f, 70f, false, iconPaint);
            canvas.drawArc(tmpRect, -35f, 70f, false, iconPaint);
            canvas.drawCircle(cx, cy, 9f, iconFillPaint);
            strokePaint.setStrokeWidth(2.2f);
            strokePaint.setColor(0xFF2C3A4C);
            canvas.drawLine(r.left + 32f, cy + 42f, r.right - 32f, cy + 42f, strokePaint);
            canvas.drawLine(cx, cy + 34f, cx, cy + 50f, iconPaint);
            cap = "FM / AM TUNER";
        } else if ("bt".equals(src)) {
            iconPaint.setStrokeWidth(4.2f);
            tmpPath.reset();
            tmpPath.moveTo(cx - 16f, cy - 18f);
            tmpPath.lineTo(cx + 18f, cy + 16f);
            tmpPath.lineTo(cx, cy + 34f);
            tmpPath.lineTo(cx, cy - 34f);
            tmpPath.lineTo(cx + 18f, cy - 16f);
            tmpPath.lineTo(cx - 16f, cy + 18f);
            canvas.drawPath(tmpPath, iconPaint);
            cap = "BLUETOOTH AUDIO";
        } else {
            strokePaint.setStrokeWidth(2.4f);
            strokePaint.setColor(0xFF253242);
            canvas.drawCircle(cx, cy, 48f, strokePaint);
            tmpPath.reset();
            tmpPath.moveTo(cx - 12f, cy + 24f);
            tmpPath.lineTo(cx - 12f, cy - 22f);
            tmpPath.lineTo(cx + 24f, cy - 30f);
            tmpPath.lineTo(cx + 24f, cy + 16f);
            canvas.drawPath(tmpPath, iconPaint);
            canvas.drawCircle(cx - 19f, cy + 24f, 8f, iconFillPaint);
            canvas.drawCircle(cx + 17f, cy + 16f, 8f, iconFillPaint);
            cap = "usb".equals(src) ? "USB AUDIO" : "STANDBY";
        }
        canvas.drawText(cap, cx, r.bottom - 16f, artCapPaint);
    }

    private boolean drawMetadata(Canvas canvas, float cx, float maxW) {
        String title;
        String artist;
        String album;
        if (snap.isIdle()) {
            title = korean ? "재생 중인 미디어 없음" : "No Media Playing";
            artist = korean ? "폰 프로젝션 · 블루투스 · 라디오 · USB" : "Phone Projection · BT · Radio · USB";
            album = "";
        } else {
            title = !snap.title.isEmpty() ? snap.title : AppLang.mediaSourceLabel(snap.source, korean);
            if (!snap.artist.isEmpty()) {
                artist = snap.artist;
            } else if (snap.isRadio()) {
                artist = snap.freq;
            } else if (snap.title.isEmpty()) {
                artist = korean ? "재생 버튼을 눌러 미디어를 시작하세요" : "Tap Play to start media";
            } else {
                artist = "";
            }
            album = snap.album;
        }

        if (!title.equals(lastMarqueeTitle)) {
            lastMarqueeTitle = title;
            marqueeStartMs = SystemClock.elapsedRealtime();
        }

        titlePaint.setColor(0xFFF4F7FB);
        titlePaint.setTextSize(27f);
        float tw = titlePaint.measureText(title);
        boolean needsMarquee = (tw > maxW && maxW > 40f);
        float titleBaseline = centerBaseline(titlePaint, 312f);

        if (!needsMarquee) {
            titlePaint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(title, cx, titleBaseline, titlePaint);
        } else {
            float clipLeft = cx - maxW * 0.5f;
            float clipRight = cx + maxW * 0.5f;
            float cyclePx = tw + MARQUEE_GAP_PX;
            long elapsedMs = Math.max(0L, SystemClock.elapsedRealtime() - marqueeStartMs);
            float offset = 0f;
            if (elapsedMs > MARQUEE_HOLD_MS && cyclePx > 0f) {
                offset = ((elapsedMs - MARQUEE_HOLD_MS) / 1000f * MARQUEE_SPEED_PX_SEC) % cyclePx;
            }

            canvas.save();
            canvas.clipRect(clipLeft, 290f, clipRight, 336f);
            titlePaint.setTextAlign(Paint.Align.LEFT);
            float x1 = clipLeft - offset;
            canvas.drawText(title, x1, titleBaseline, titlePaint);
            canvas.drawText(title, x1 + cyclePx, titleBaseline, titlePaint);
            titlePaint.setTextAlign(Paint.Align.CENTER);

            // Subtle edge fade masks matching #0A0D11 background
            fadePaint.setShader(new LinearGradient(
                    clipLeft, 0f, clipLeft + MARQUEE_FADE_PX, 0f,
                    0xFF0A0D11, 0x000A0D11, Shader.TileMode.CLAMP));
            canvas.drawRect(clipLeft, 290f, clipLeft + MARQUEE_FADE_PX, 336f, fadePaint);

            fadePaint.setShader(new LinearGradient(
                    clipRight - MARQUEE_FADE_PX, 0f, clipRight, 0f,
                    0x000A0D11, 0xFF0A0D11, Shader.TileMode.CLAMP));
            canvas.drawRect(clipRight - MARQUEE_FADE_PX, 290f, clipRight, 336f, fadePaint);
            fadePaint.setShader(null);
            canvas.restore();
        }

        artistPaint.setColor(0xFF97A8BD);
        artistPaint.setTextSize(19.5f);
        String fitArtist = ellipsize(artist, artistPaint, maxW);
        if (!fitArtist.isEmpty()) {
            canvas.drawText(fitArtist, cx, centerBaseline(artistPaint, 348f), artistPaint);
        }

        if (!album.isEmpty()) {
            albumPaint.setTextSize(14.5f);
            String fitAlbum = ellipsize(album, albumPaint, maxW);
            canvas.drawText(fitAlbum, cx, centerBaseline(albumPaint, 374f), albumPaint);
        }
        return needsMarquee;
    }

    /** Draws progress bar & clock times (with smooth 1s local interpolation when playing). */
    private boolean drawProgress(Canvas canvas, float left, float right) {
        float barY = 454f;
        float barH = 8f;
        boolean hasDur = !snap.isIdle() && !snap.isRadio() && snap.durSec > 0L;
        long livePos = snap.posSec;
        boolean interpolating = false;
        if (hasDur && livePos >= 0L && snap.playing && snap.posUpdatedAtMs > 0L) {
            long deltaSec = Math.max(0L, (SystemClock.elapsedRealtime() - snap.posUpdatedAtMs) / 1000L);
            livePos = Math.min(snap.durSec, livePos + deltaSec);
            interpolating = (livePos < snap.durSec);
        }

        fillPaint.setShader(null);
        fillPaint.setColor(0xFF1B232E);
        tmpRect.set(left, barY, right, barY + barH);
        canvas.drawRoundRect(tmpRect, 4f, 4f, fillPaint);

        float frac = hasDur
                ? (MediaInfoStore.computeProgressPermille(livePos, snap.durSec) / 1000f)
                : ((snap.isRadio() && !snap.muted) ? 1f : 0f);
        if (frac > 0.005f) {
            float fillR = left + (right - left) * Math.min(1f, frac);
            fillPaint.setShader(new LinearGradient(
                    left, barY, fillR, barY,
                    withAlpha(accentColor, 0xBF), accentColor, Shader.TileMode.CLAMP));
            tmpRect.set(left, barY, fillR, barY + barH);
            canvas.drawRoundRect(tmpRect, 4f, 4f, fillPaint);
            fillPaint.setShader(null);
        }

        String leftTime = hasDur ? MediaInfoStore.formatClock(livePos)
                : (snap.isRadio() ? "LIVE" : "--:--");
        String rightTime = hasDur ? MediaInfoStore.formatClock(snap.durSec)
                : (snap.isRadio() ? (!snap.freq.isEmpty() ? snap.freq : "FM") : "--:--");

        timePaint.setColor(hasDur || snap.isRadio() ? 0xFF7C8DA3 : 0xFF475569);
        timePaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(leftTime, left, 486f, timePaint);
        timePaint.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(rightTime, right, 486f, timePaint);
        return interpolating;
    }

    private void drawTransportButtons(Canvas canvas, boolean glassMode) {
        boolean radio = snap.isRadio();
        String prevLbl = radio ? (korean ? "이전 채널" : "Prev Ch") : (korean ? "이전곡" : "Prev");
        String nextLbl = radio ? (korean ? "다음 채널" : "Next Ch") : (korean ? "다음곡" : "Next");
        String centerLbl;
        if (radio) {
            centerLbl = snap.muted ? (korean ? "음소거 해제" : "Unmute") : (korean ? "음소거" : "Mute");
        } else {
            centerLbl = (snap.playing && !snap.isIdle()) ? (korean ? "일시정지" : "Pause") : (korean ? "재생" : "Play");
        }

        drawTransportButton(canvas, prevRect, HIT_PREV, false, prevLbl, glassMode);
        drawTransportButton(canvas, centerRect, HIT_CENTER, true, centerLbl, glassMode);
        drawTransportButton(canvas, nextRect, HIT_NEXT, false, nextLbl, glassMode);
    }

    private void drawTransportButton(Canvas canvas, RectF r, int idx, boolean primary, String subLabel, boolean glassMode) {
        boolean pressed = (pressedBtn == idx);
        canvas.save();
        if (pressed) {
            canvas.scale(0.95f, 0.95f, r.centerX(), r.centerY());
        }

        float rad = primary ? 26f : 22f;

        if (primary) {
            glowPaint.setShader(null);
            glowPaint.setColor(withAlpha(accentColor, glassMode ? 0x38 : 0x26));
            tmpRect.set(r.left - 5f, r.top - 4f, r.right + 5f, r.bottom + 6f);
            canvas.drawRoundRect(tmpRect, rad + 4f, rad + 4f, glowPaint);

            fillPaint.setShader(new LinearGradient(
                    0f, r.top, 0f, r.bottom,
                    withAlpha(accentColor, pressed ? 0x8C : (glassMode ? 0x7A : 0x3C)),
                    withAlpha(accentColor, glassMode ? 0x38 : 0x1A),
                    Shader.TileMode.CLAMP));
            canvas.drawRoundRect(r, rad, rad, fillPaint);
            fillPaint.setShader(null);

            strokePaint.setStrokeWidth(2.2f);
            strokePaint.setColor(accentColor);
            canvas.drawRoundRect(r, rad, rad, strokePaint);
        } else {
            if (glassMode) {
                fillPaint.setShader(null);
                fillPaint.setColor(pressed ? 0xD1232E3C : 0xA30E141C);
            } else {
                fillPaint.setShader(new LinearGradient(
                        0f, r.top, 0f, r.bottom,
                        pressed ? 0xFF232C38 : 0xFF171E27,
                        0xFF10151D,
                        Shader.TileMode.CLAMP));
            }
            canvas.drawRoundRect(r, rad, rad, fillPaint);
            fillPaint.setShader(null);

            strokePaint.setStrokeWidth(1.8f);
            strokePaint.setColor(pressed ? accentColor : (glassMode ? 0x33FFFFFF : 0xFF263140));
            canvas.drawRoundRect(r, rad, rad, strokePaint);
        }

        float iconCy = r.centerY() - 11f;
        int fg = primary ? 0xFFFFFFFF : 0xFFE8EDF2;
        iconFillPaint.setColor(fg);
        iconPaint.setColor(fg);
        iconPaint.setStrokeWidth(2.8f);

        if (idx == 0) {
            tmpRect.set(r.centerX() - 14f, iconCy - 11f, r.centerX() - 10f, iconCy + 11f);
            canvas.drawRoundRect(tmpRect, 1.5f, 1.5f, iconFillPaint);
            tmpPath.reset();
            tmpPath.moveTo(r.centerX() + 13f, iconCy - 11f);
            tmpPath.lineTo(r.centerX() - 6f, iconCy);
            tmpPath.lineTo(r.centerX() + 13f, iconCy + 11f);
            tmpPath.close();
            canvas.drawPath(tmpPath, iconFillPaint);
        } else if (idx == 2) {
            tmpPath.reset();
            tmpPath.moveTo(r.centerX() - 13f, iconCy - 11f);
            tmpPath.lineTo(r.centerX() + 6f, iconCy);
            tmpPath.lineTo(r.centerX() - 13f, iconCy + 11f);
            tmpPath.close();
            canvas.drawPath(tmpPath, iconFillPaint);
            tmpRect.set(r.centerX() + 10f, iconCy - 11f, r.centerX() + 14f, iconCy + 11f);
            canvas.drawRoundRect(tmpRect, 1.5f, 1.5f, iconFillPaint);
        } else {
            if (snap.isRadio()) {
                drawSpeakerIcon(canvas, r.centerX(), iconCy, snap.muted);
            } else if (snap.playing && !snap.isIdle()) {
                tmpRect.set(r.centerX() - 11f, iconCy - 12f, r.centerX() - 3.5f, iconCy + 12f);
                canvas.drawRoundRect(tmpRect, 2.2f, 2.2f, iconFillPaint);
                tmpRect.set(r.centerX() + 3.5f, iconCy - 12f, r.centerX() + 11f, iconCy + 12f);
                canvas.drawRoundRect(tmpRect, 2.2f, 2.2f, iconFillPaint);
            } else {
                tmpPath.reset();
                tmpPath.moveTo(r.centerX() - 8f, iconCy - 13f);
                tmpPath.lineTo(r.centerX() + 14f, iconCy);
                tmpPath.lineTo(r.centerX() - 8f, iconCy + 13f);
                tmpPath.close();
                canvas.drawPath(tmpPath, iconFillPaint);
            }
        }

        btnSubPaint.setColor(primary ? 0xFFE2F9F6 : (glassMode ? 0xFFCBD5E1 : 0xFF8EA0B5));
        canvas.drawText(subLabel, r.centerX(), r.bottom - 13f, btnSubPaint);
        canvas.restore();
    }

    private void drawSpeakerIcon(Canvas canvas, float cx, float cy, boolean muted) {
        tmpPath.reset();
        tmpPath.moveTo(cx - 14f, cy - 5f);
        tmpPath.lineTo(cx - 8f, cy - 5f);
        tmpPath.lineTo(cx - 1f, cy - 12f);
        tmpPath.lineTo(cx - 1f, cy + 12f);
        tmpPath.lineTo(cx - 8f, cy + 5f);
        tmpPath.lineTo(cx - 14f, cy + 5f);
        tmpPath.close();
        canvas.drawPath(tmpPath, iconFillPaint);

        if (muted) {
            canvas.drawLine(cx + 5f, cy - 6f, cx + 15f, cy + 6f, iconPaint);
            canvas.drawLine(cx + 15f, cy - 6f, cx + 5f, cy + 6f, iconPaint);
        } else {
            tmpRect.set(cx - 2f, cy - 7f, cx + 10f, cy + 7f);
            canvas.drawArc(tmpRect, -45f, 90f, false, iconPaint);
            tmpRect.set(cx - 4f, cy - 12f, cx + 16f, cy + 12f);
            canvas.drawArc(tmpRect, -45f, 90f, false, iconPaint);
        }
    }

    private void drawTransientBadge(Canvas canvas, float cx) {
        long now = SystemClock.elapsedRealtime();
        long rem = badgeUntilMs - now;
        if (rem <= 0L || badgeText == null || badgeText.isEmpty()) return;
        float alphaFrac = rem < 350L ? (rem / 350f) : 1f;
        int bgAlpha = Math.round(230f * alphaFrac);
        int txtAlpha = Math.round(255f * alphaFrac);

        float tw = badgeTextPaint.measureText(badgeText);
        float bw = tw + 40f;
        float bh = 38f;
        float top = 76f;

        badgeBgPaint.setColor(Color.argb(bgAlpha, 18, 25, 34));
        tmpRect.set(cx - bw * 0.5f, top, cx + bw * 0.5f, top + bh);
        canvas.drawRoundRect(tmpRect, 19f, 19f, badgeBgPaint);

        strokePaint.setStrokeWidth(1.8f);
        strokePaint.setColor(withAlpha(accentColor, Math.round(215f * alphaFrac)));
        canvas.drawRoundRect(tmpRect, 19f, 19f, strokePaint);

        badgeTextPaint.setColor(Color.argb(txtAlpha, 238, 244, 250));
        canvas.drawText(badgeText, cx, centerBaseline(badgeTextPaint, tmpRect.centerY()), badgeTextPaint);
        postInvalidateOnAnimation();
    }

    private static String ellipsize(String text, Paint paint, float maxW) {
        if (text == null || text.isEmpty()) return "";
        if (paint.measureText(text) <= maxW) return text;
        int n = text.length();
        while (n > 1 && paint.measureText(text, 0, n) + paint.measureText("...") > maxW) {
            n--;
        }
        return text.substring(0, Math.max(1, n)) + "...";
    }

    private static float centerBaseline(Paint p, float cy) {
        Paint.FontMetrics fm = p.getFontMetrics();
        return cy - (fm.ascent + fm.descent) * 0.5f;
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }
}
