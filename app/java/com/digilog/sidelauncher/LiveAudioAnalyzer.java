package com.digilog.sidelauncher;

import android.media.audiofx.Visualizer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.Arrays;

/**
 * Real-time FFT audio spectrum analyzer for SideLauncher Page 4.
 * Uses Android Visualizer(0) on audio output mix (requires RECORD_AUDIO + MODIFY_AUDIO_SETTINGS)
 * ONLY while Page 4 is visible and music is playing, releasing immediately when hidden or on other pages.
 * Read-only: never alters system audio routing or volume.
 */
final class LiveAudioAnalyzer {
    interface Listener {
        void onEqLevels(float[] levels, boolean live);
    }

    static final int BANDS = 24;
    private static final String TAG = "SideLauncherEQ";
    private static final float MIN_HZ = 50f;
    private static final float MAX_HZ = 14000f;
    private static final long SILENCE_MS = 1500L;
    private static final long RETRY_AFTER_FAIL_MS = 10000L;

    private static Handler mainHandler;
    private static final float[] LEVELS = new float[BANDS];
    private static final float[] BAND_PEAK = new float[BANDS];
    private static final float[] BAND_AVG = new float[BANDS];

    private static Visualizer visualizer;
    private static boolean failed = false;
    private static long failedAtMs = 0L;
    private static boolean liveNow = false;
    private static long lastSoundAtMs = 0L;
    private static float globalGain = 60f;
    private static int[] cachedEdges;
    private static float cachedHzPerBin;
    private static int cachedBins;
    private static volatile Listener activeListener;
    private static volatile String lastStatus = "idle";

    private LiveAudioAnalyzer() {
    }

    static void setListener(Listener l) {
        activeListener = l;
        if (l == null) {
            stop();
        }
    }

    static String getStatusDiag() {
        return lastStatus;
    }

    static boolean isLive() {
        return liveNow && visualizer != null;
    }

    /** Enables or releases Visualizer based on whether 4P is currently visible and non-radio media is playing. */
    static void update(boolean page4Visible, String mediaSource, boolean playing) {
        if (failed && (SystemClock.elapsedRealtime() - failedAtMs) > RETRY_AFTER_FAIL_MS) {
            failed = false;
        }
        boolean tuner = "radio".equals(mediaSource);
        boolean wantCapture = page4Visible && !tuner && activeListener != null;
        if (wantCapture) {
            start();
        } else {
            stop();
        }
    }

    private static void start() {
        if (visualizer != null || failed) return;
        try {
            Visualizer v = new Visualizer(0);
            int[] range = Visualizer.getCaptureSizeRange();
            int capSize = Math.max(range[0], Math.min(1024, range[1]));
            v.setCaptureSize(capSize);
            int rate = Math.min(Visualizer.getMaxCaptureRate(), 20000);
            v.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override
                public void onWaveFormDataCapture(Visualizer vis, byte[] waveform, int samplingRate) {
                }

                @Override
                public void onFftDataCapture(Visualizer vis, byte[] fft, int samplingRate) {
                    processFft(fft, samplingRate);
                }
            }, rate, false, true);
            v.setEnabled(true);
            visualizer = v;
            lastStatus = "active(" + capSize + "@" + rate + ")";
            Log.i(TAG, "live eq started: " + lastStatus);
        } catch (Throwable t) {
            failed = true;
            failedAtMs = SystemClock.elapsedRealtime();
            lastStatus = "err:" + t.getClass().getSimpleName();
            Log.w(TAG, "live eq unavailable: " + t);
        }
    }

    static void stop() {
        Visualizer v = visualizer;
        visualizer = null;
        if (v != null) {
            try {
                v.setEnabled(false);
            } catch (Throwable ignored) {
            }
            try {
                v.release();
            } catch (Throwable ignored) {
            }
        }
        if (liveNow || v != null) {
            liveNow = false;
            Arrays.fill(LEVELS, 0f);
            lastStatus = "idle";
            dispatch();
        }
    }

    /** Processes KitKat Visualizer FFT output: [re0, reN/2, re1, im1, re2, im2, ...]. */
    static void processFft(byte[] fft, int samplingRateMilliHz) {
        if (fft == null || fft.length < 8) return;
        int bins = fft.length / 2;
        float hzPerBin = (samplingRateMilliHz / 1000f) / fft.length;
        if (hzPerBin <= 0f) return;
        int[] e = bandEdges(bins, hzPerBin);
        float frameMax = 0f;
        float[] raw = new float[BANDS];
        for (int b = 0; b < BANDS; b++) {
            float peak = 0f;
            for (int k = e[b]; k < e[b + 1]; k++) {
                float re = fft[2 * k];
                float im = fft[2 * k + 1];
                float mag = (float) Math.sqrt(re * re + im * im);
                if (mag > peak) peak = mag;
            }
            raw[b] = peak;
            if (peak > frameMax) frameMax = peak;
        }
        long now = SystemClock.elapsedRealtime();
        if (frameMax >= 2f) {
            lastSoundAtMs = now;
        }
        boolean soundLive = (now - lastSoundAtMs) < SILENCE_MS;
        globalGain = Math.max(8f, Math.max(frameMax, globalGain * 0.995f));
        float hiss = Math.max(1.5f, globalGain * 0.025f);
        for (int b = 0; b < BANDS; b++) {
            BAND_PEAK[b] = Math.max(raw[b], BAND_PEAK[b] * 0.992f);
            float ref = Math.max(BAND_PEAK[b], hiss);
            float lvl = raw[b] <= 0f ? 0f : (float) ((20.0 * Math.log10(raw[b] / ref) + 30.0) / 30.0);
            lvl = Math.max(0f, Math.min(1f, lvl));
            BAND_AVG[b] += (lvl - BAND_AVG[b]) * 0.08f;
            float target = soundLive ? Math.max(0f, Math.min(1f, lvl + (lvl - BAND_AVG[b]) * 0.8f)) : 0f;
            float cur = LEVELS[b];
            LEVELS[b] = target > cur ? (cur + (target - cur) * 0.7f) : (cur - (cur - target) * 0.3f);
        }
        liveNow = soundLive;
        dispatch();
    }

    private static Handler getMainHandler() {
        Handler h = mainHandler;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            mainHandler = h;
        }
        return h;
    }

    private static void dispatch() {
        final Listener l = activeListener;
        if (l == null) return;
        final float[] copy = LEVELS.clone();
        final boolean isLive = liveNow;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            l.onEqLevels(copy, isLive);
        } else {
            getMainHandler().post(new Runnable() {
                @Override
                public void run() {
                    Listener cur = activeListener;
                    if (cur != null) cur.onEqLevels(copy, isLive);
                }
            });
        }
    }

    static int[] computeBandEdges(int bins, float hzPerBin) {
        int[] e = new int[BANDS + 1];
        int last = Math.max(1, bins - 1);
        e[0] = Math.max(1, Math.round(MIN_HZ / hzPerBin));
        for (int i = 1; i <= BANDS; i++) {
            int k = Math.round((float) (MIN_HZ * Math.pow(MAX_HZ / MIN_HZ, i / (double) BANDS)) / hzPerBin);
            e[i] = Math.max(e[i - 1] + 1, Math.min(last, k));
        }
        return e;
    }

    private static int[] bandEdges(int bins, float hzPerBin) {
        if (cachedEdges != null && cachedBins == bins && cachedHzPerBin == hzPerBin) {
            return cachedEdges;
        }
        cachedEdges = computeBandEdges(bins, hzPerBin);
        cachedBins = bins;
        cachedHzPerBin = hzPerBin;
        return cachedEdges;
    }
}
