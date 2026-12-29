package com.digilog.sidelauncher;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import java.util.Map;

/**
 * Root 640x720 (or 560x720) overlay container combining the 4-page SidePagerView
 * (1P Gauge, 2P Hybrid/Fuel, 3P Shortcuts, 4P Media) and interactive bottom page indicator dots.
 */
final class SideWidgetOverlayView extends FrameLayout {
    private static final int PAGE_COUNT = WidgetPrefs.PAGE_COUNT;

    private final WidgetPrefs prefs;
    private final SidePagerView pager;
    private final SpeedPageView speedPage;
    private final HybridPageView hybridPage;
    private final ShortcutsPageView shortcutsPage;
    private final MediaPageView mediaPage;
    private final View[] dotPills = new View[PAGE_COUNT];
    private final LinearLayout dotsContainer;

    private int currentAccentColor;
    private String lastDriveMode = "";
    private boolean lastParked = true;
    private float lastSpeedKmh = 0f;
    private long fastSpeedMs;
    private long fastRpmMs;

    SideWidgetOverlayView(Context context, final WidgetPrefs prefs,
                          ShortcutsPageView.OnShortcutClickListener shortcutListener,
                          MediaPageView.OnMediaActionListener mediaListener) {
        super(context);
        this.prefs = prefs;
        setBackgroundColor(0xFF0A0D11);

        boolean ko = AppLang.isKorean(prefs);

        pager = new SidePagerView(context);
        speedPage = new SpeedPageView(context);
        speedPage.setKorean(ko);
        speedPage.setStyle(prefs.getSpeedStyle(), false);
        speedPage.setMode(prefs.getSpeedMode(), false);
        speedPage.setAccentSelectionState(prefs.getAccentIndex(), prefs.isSyncDriveAccent());
        speedPage.setOnStyleChangeListener(new SpeedPageView.OnStyleChangeListener() {
            @Override
            public void onStyleChanged(int style) {
                prefs.setSpeedStyle(style);
            }
        });
        speedPage.setOnModeChangeListener(new SpeedPageView.OnModeChangeListener() {
            @Override
            public void onModeChanged(int mode) {
                prefs.setSpeedMode(mode);
            }
        });
        speedPage.setOnAccentChangeListener(new SpeedPageView.OnAccentChangeListener() {
            @Override
            public void onAccentSelected(int accentIndex) {
                prefs.setAccentIndex(accentIndex);
                prefs.setSyncDriveAccent(false);
                refreshConfig();
            }

            @Override
            public void onDriveAccentToggled(boolean syncEnabled) {
                prefs.setSyncDriveAccent(syncEnabled);
                refreshConfig();
            }
        });

        hybridPage = new HybridPageView(context);
        hybridPage.setKorean(ko);
        hybridPage.setFuelMode(prefs.isHybridFuelMode(), false);
        hybridPage.setOnFuelModeChangeListener(new HybridPageView.OnFuelModeChangeListener() {
            @Override
            public void onFuelModeChanged(boolean fuelMode) {
                prefs.setHybridFuelMode(fuelMode);
            }
        });

        shortcutsPage = new ShortcutsPageView(context);
        shortcutsPage.setKorean(ko);
        shortcutsPage.setSlots(prefs.getShortcutSlots());
        shortcutsPage.setOnShortcutClickListener(shortcutListener);
        shortcutsPage.setOnSlotsChangeListener(new ShortcutsPageView.OnSlotsChangeListener() {
            @Override
            public void onSlotsChanged(String[] newSlots) {
                prefs.setShortcutSlots(newSlots);
            }
        });

        mediaPage = new MediaPageView(context);
        mediaPage.setKorean(ko);
        mediaPage.setFullscreenArt(prefs.isMediaFullscreenArt());
        mediaPage.setOnMediaActionListener(mediaListener);
        mediaPage.setOnFullscreenChangeListener(new MediaPageView.OnFullscreenChangeListener() {
            @Override
            public void onFullscreenChanged(boolean fullscreen) {
                prefs.setMediaFullscreenArt(fullscreen);
            }
        });
        mediaPage.updateSnapshot(MediaInfoStore.snapshot());

        pager.setSwipeBlocker(new SidePagerView.SwipeBlocker() {
            @Override
            public boolean isSwipeBlocked() {
                return speedPage.isPaletteOpen() || shortcutsPage.isEditorOpen() || mediaPage.isPickerOpen();
            }
        });

        pager.addPage(speedPage);
        pager.addPage(hybridPage);
        pager.addPage(shortcutsPage);
        pager.addPage(mediaPage);
        addView(pager, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // Bottom interactive page indicator dots (bottom 14px, 42x44 touch targets x 4)
        dotsContainer = new LinearLayout(context);
        dotsContainer.setOrientation(LinearLayout.HORIZONTAL);
        dotsContainer.setGravity(Gravity.CENTER);

        for (int i = 0; i < PAGE_COUNT; i++) {
            final int pageIndex = i;
            FrameLayout hitBox = new FrameLayout(context);
            hitBox.setClickable(true);
            hitBox.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (speedPage.isPaletteOpen() || shortcutsPage.isEditorOpen()) return;
                    pager.setCurrentPage(pageIndex, true);
                }
            });

            View pill = new View(context);
            LayoutParams pillLp = new LayoutParams(8, 8);
            pillLp.gravity = Gravity.CENTER;
            hitBox.addView(pill, pillLp);
            dotPills[i] = pill;

            LinearLayout.LayoutParams hitLp = new LinearLayout.LayoutParams(42, 44);
            dotsContainer.addView(hitBox, hitLp);
        }

        LayoutParams dotsLp = new LayoutParams(LayoutParams.MATCH_PARENT, 44);
        dotsLp.gravity = Gravity.BOTTOM;
        dotsLp.bottomMargin = 14;
        addView(dotsContainer, dotsLp);

        pager.setOnPageChangeListener(new SidePagerView.OnPageChangeListener() {
            @Override
            public void onPageSelected(int index) {
                if (index != 0) speedPage.closePalette();
                if (index != 2) shortcutsPage.closeEditor();
                prefs.setLastPage(index);
                updateDots(index);
                if (index == 3) {
                    MediaInfoStore.requestRefresh(getContext(), false);
                }
                MediaInfoStore.Snapshot s = MediaInfoStore.snapshot();
                LiveAudioAnalyzer.update(index == 3, s.source, s.playing);
            }
        });

        // The car always starts in ECO; live telemetry replaces it once received.
        lastDriveMode = "ECO";
        hybridPage.updateData(50, -1, false, null, null, lastDriveMode);

        currentAccentColor = prefs.getAccentColor(lastDriveMode);
        speedPage.setAccentColor(currentAccentColor);
        hybridPage.setAccentColor(currentAccentColor);
        shortcutsPage.setAccentColor(currentAccentColor);
        mediaPage.setAccentColor(currentAccentColor);

        // Restore last viewed page immediately (no auto-return to page 1)
        int savedPage = prefs.getLastPage();
        pager.setCurrentPage(savedPage, false);
        updateDots(savedPage);
        updateDotsPadding(prefs.getWindowWidthPx());
    }

    void refreshConfig() {
        boolean ko = AppLang.isKorean(prefs);
        int color = prefs.getAccentColor(lastDriveMode);
        currentAccentColor = color;
        speedPage.setKorean(ko);
        hybridPage.setKorean(ko);
        shortcutsPage.setKorean(ko);
        mediaPage.setKorean(ko);
        speedPage.setAccentColor(color);
        hybridPage.setAccentColor(color);
        shortcutsPage.setAccentColor(color);
        mediaPage.setAccentColor(color);
        speedPage.setAccentSelectionState(prefs.getAccentIndex(), prefs.isSyncDriveAccent());
        speedPage.setStyle(prefs.getSpeedStyle(), false);
        speedPage.setMode(prefs.getSpeedMode(), false);
        hybridPage.setFuelMode(prefs.isHybridFuelMode(), false);
        shortcutsPage.setSlots(prefs.getShortcutSlots());
        updateDotsPadding(prefs.getWindowWidthPx());
        updateDots(pager.getCurrentPage());
    }

    void updateMedia(MediaInfoStore.Snapshot snapshot) {
        mediaPage.updateSnapshot(snapshot);
    }

    void updateEqLevels(float[] levels, boolean live) {
        mediaPage.updateEqLevels(levels, live);
    }

    private void updateDotsPadding(int widthPx) {
        // Center dots within the safe content area (avoiding 80px handle tab on 640px mode)
        int padRight = widthPx >= 600 ? 56 : 0;
        dotsContainer.setPadding(0, 0, padRight, 0);
    }

    private void updateDots(int activeIdx) {
        for (int i = 0; i < PAGE_COUNT; i++) {
            boolean active = (i == activeIdx);
            View pill = dotPills[i];
            LayoutParams lp = (LayoutParams) pill.getLayoutParams();
            int targetW = active ? 26 : 8;
            if (lp.width != targetW) {
                lp.width = targetW;
                pill.setLayoutParams(lp);
            }
            GradientDrawable gd = new GradientDrawable();
            gd.setShape(GradientDrawable.RECTANGLE);
            gd.setCornerRadius(4f);
            gd.setColor(active ? currentAccentColor : 0xFF3A4450);
            pill.setBackground(gd);
        }
    }

    boolean isGaugePage() {
        return pager.getCurrentPage() == 0;
    }

    boolean isMediaPage() {
        return pager.getCurrentPage() == 3;
    }

    boolean needsRpm() {
        return speedPage.needsRpm();
    }

    /** Fresh speed (and optional RPM) from the 50ms fast path while Page 1 is visible. */
    void applyFastGauge(float kmh, boolean hasSpeed, boolean hasRpm, float rpm) {
        long now = SystemClock.uptimeMillis();
        if (hasSpeed) {
            fastSpeedMs = now;
            lastSpeedKmh = kmh;
            speedPage.setSpeed(kmh, true);
            shortcutsPage.setParkedState(lastParked, lastSpeedKmh);
        }
        if (hasRpm) {
            fastRpmMs = now;
            speedPage.setRpm(rpm, true);
        }
    }

    void applyTelemetry(Map<String, String> values) {
        if (values == null) return;
        long now = SystemClock.uptimeMillis();

        // 1. Speed & RPM (slower STATUS must not drag the gauge back while the 50ms fast path is live)
        String rawSpd = values.get("speed");
        boolean fastLive = (now - fastSpeedMs) < 500L;
        if (!fastLive && rawSpd != null && !rawSpd.isEmpty()) {
            try {
                float spd = Float.parseFloat(rawSpd);
                lastSpeedKmh = spd;
                speedPage.setSpeed(spd, true);
            } catch (NumberFormatException ignored) {
            }
        }
        String rawRpm = values.get("engine.rpm");
        boolean fastRpmLive = (now - fastRpmMs) < 500L;
        if (!fastRpmLive && rawRpm != null && !rawRpm.isEmpty()) {
            try {
                speedPage.setRpm(Float.parseFloat(rawRpm), true);
            } catch (NumberFormatException ignored) {
            }
        }

        // Parked state for 3P shortcut editor guard (VehicleBridge emits "gear.park")
        String rawParked = values.get("gear.park");
        if (rawParked != null && !rawParked.isEmpty()) {
            lastParked = "1".equals(rawParked);
        } else {
            lastParked = (lastSpeedKmh < 1f);
        }
        shortcutsPage.setParkedState(lastParked, lastSpeedKmh);

        // 2. Hybrid battery: prioritize OEM cluster 0~8 bars (hev.battery_level = IHEVService CHARGE_STATE)
        //    so display matches the physical cluster exactly; fall back to hv.soc only when absent.
        int batPct = 50;
        int batBars = -1;
        boolean batValid = false;
        String rawBars = values.get("hev.battery_level");
        if (rawBars != null && !rawBars.isEmpty()) {
            try {
                int bars = Math.max(0, Math.min(8, Integer.parseInt(rawBars)));
                batBars = bars;
                batPct = Math.round(bars * 100f / 8f);
                batValid = true;
            } catch (NumberFormatException ignored) {
            }
        }
        if (!batValid) {
            String rawSoc = values.get("hv.soc");
            if (rawSoc != null && !rawSoc.isEmpty()) {
                try {
                    float s = Float.parseFloat(rawSoc);
                    if (s > 0f && s <= 100f) {
                        batPct = Math.round(s);
                        batValid = true;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }

        String hevModeName = values.get("hev.mode_name");
        String hevModeText = values.get("hev.mode_text");
        speedPage.setHevStatus(hevModeName, hevModeText);

        String dm = values.get("drive.mode");
        if (dm != null && !dm.isEmpty()) {
            lastDriveMode = dm;
            prefs.setLastDriveMode(dm);
        }

        int accent = prefs.getAccentColor(lastDriveMode);
        if (accent != currentAccentColor) {
            currentAccentColor = accent;
            speedPage.setAccentColor(accent);
            hybridPage.setAccentColor(accent);
            shortcutsPage.setAccentColor(accent);
            mediaPage.setAccentColor(accent);
            updateDots(pager.getCurrentPage());
        }

        hybridPage.updateData(batPct, batBars, batValid, hevModeName, hevModeText, lastDriveMode);

        // 2b. Fuel telemetry (read-only 1 Hz from VehicleBridge: tm_hscan_service + IHEVService AVG_FCI)
        int fuelLevel = parseIntOrDefault(values.get("fuel.level"), -1);
        int fuelDte = parseIntOrDefault(values.get("fuel.dte"), -1);
        int fuelLow = parseIntOrDefault(values.get("fuel.low"), -1);
        String rawAvg = values.get("hev.avg_fuel");
        if (rawAvg == null || rawAvg.isEmpty()) {
            rawAvg = values.get("fuel.avg");
        }
        float fuelAvg = parseFloatOrNaN(rawAvg);
        hybridPage.updateFuel(fuelLevel, fuelDte, fuelLow, fuelAvg);

        // 3. Shortcuts state (all 11 vehicle shortcuts)
        shortcutsPage.updateStates(values);
    }

    private static int parseIntOrDefault(String raw, int fallback) {
        if (raw == null || raw.isEmpty()) return fallback;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static float parseFloatOrNaN(String raw) {
        if (raw == null || raw.isEmpty()) return Float.NaN;
        try {
            return Float.parseFloat(raw.trim());
        } catch (NumberFormatException ignored) {
            return Float.NaN;
        }
    }
}
