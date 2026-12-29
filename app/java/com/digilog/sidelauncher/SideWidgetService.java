package com.digilog.sidelauncher;

import android.app.ActivityManager;
import android.app.Service;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Toast;

import com.digilog.sidelauncher.ipc.SideWidgetProtocol;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Floating WindowManager overlay service for 사이드런처 (right-hand 640x720 slot at x=1280).
 *  - Default window type: TYPE_SYSTEM_ALERT (2003, Layer 17) -> sits ABOVE Android Auto (Layer 2)
 *    and BELOW Rear Camera (Layer 20) and Stock Split Screen (Layer 21).
 *  - Maintains a persistent WATCH socket stream to SideWidgetDaemon (<1ms push, zero dropped intents)
 *    paired with a local 250ms ActivityManager.getRunningTasks(1) foreground guard so Home / other apps
 *    are NEVER obstructed and camera exit ALWAYS recovers cleanly.
 */
public final class SideWidgetService extends Service
        implements ShortcutsPageView.OnShortcutClickListener, MediaPageView.OnMediaActionListener {
    private static final int SPLIT_X = 1280;
    private static final int SPLIT_Y = 0;
    private static final int SPLIT_HEIGHT = 720;
    private static final long POLL_INTERVAL_MS = 180L;
    private static final long TASK_GUARD_MS = 250L;

    private static volatile boolean overlayShowing = false;

    private WindowManager wm;
    private ActivityManager am;
    private WidgetPrefs prefs;
    private SideWidgetOverlayView overlayView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();
    private final ExecutorService cmdPool = Executors.newSingleThreadExecutor();

    private volatile boolean serviceRunning = false;
    private Thread watchThread;
    private volatile LocalSocket activeWatchSocket;

    private boolean splitVisible = false;
    private boolean daemonAaForeground = false;
    private boolean localAaForeground = false;
    private boolean localCarPlayForeground = false;
    private boolean localTaskKnown = false;
    private boolean daemonCameraActive = false;
    private boolean localCameraActive = false;
    private boolean screenOff = false;
    private boolean previewMode = false;
    private int attachedWindowType = -1;
    private int attachedWidthPx = -1;
    private int taskGuardTicks = 0;
    private boolean detachedSyncInFlight = false;

    // One status request at a time; re-posting while one is in flight used to start extra poll loops.
    private boolean pollInFlight = false;

    private final MediaInfoStore.Listener mediaListener = new MediaInfoStore.Listener() {
        @Override
        public void onMediaUpdated(final MediaInfoStore.Snapshot snapshot) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (overlayView != null) {
                        overlayView.updateMedia(snapshot);
                        LiveAudioAnalyzer.update(overlayShowing && overlayView.isMediaPage(),
                                snapshot.source, snapshot.playing);
                    }
                }
            });
        }
    };

    private final LiveAudioAnalyzer.Listener eqListener = new LiveAudioAnalyzer.Listener() {
        @Override
        public void onEqLevels(float[] levels, boolean live) {
            if (overlayView != null) {
                overlayView.updateEqLevels(levels, live);
            }
        }
    };

    // Page 1 gauge: fresh speed (and RPM ONLY when in RPM or Speed+RPM mode) every 50ms.
    private static final long SPEED_MS = 50L;
    private final ExecutorService speedPool = Executors.newSingleThreadExecutor();
    private volatile boolean speedInFlight;
    private final Runnable speedRunnable = new Runnable() {
        @Override
        public void run() {
            if (!overlayShowing || overlayView == null) return;
            mainHandler.postDelayed(this, SPEED_MS);
            if (!overlayView.isGaugePage()) return;
            if (speedInFlight) return;
            final boolean wantRpm = overlayView.needsRpm();
            speedInFlight = true;
            speedPool.execute(new Runnable() {
                @Override
                public void run() {
                    final DaemonClient.Reply r = DaemonClient.fetchGauge(wantRpm);
                    speedInFlight = false;
                    if (!r.ok) return;
                    final String spStr = r.values.get("speed");
                    final String rpmStr = wantRpm ? r.values.get("engine.rpm") : null;
                    if (spStr == null && rpmStr == null) return;
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (overlayView == null) return;
                            boolean hasSpd = false;
                            float spd = 0f;
                            if (spStr != null) {
                                try {
                                    spd = Float.parseFloat(spStr);
                                    hasSpd = true;
                                } catch (NumberFormatException ignored) {
                                }
                            }
                            boolean hasRpm = false;
                            float rpm = 0f;
                            if (rpmStr != null) {
                                try {
                                    rpm = Float.parseFloat(rpmStr);
                                    hasRpm = true;
                                } catch (NumberFormatException ignored) {
                                }
                            }
                            if (hasSpd || hasRpm) {
                                overlayView.applyFastGauge(spd, hasSpd, hasRpm, rpm);
                            }
                        }
                    });
                }
            });
        }
    };

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!overlayShowing || pollInFlight) return;
            pollInFlight = true;
            ioPool.execute(new Runnable() {
                @Override
                public void run() {
                    final DaemonClient.Reply reply = DaemonClient.fetchStatus();
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            pollInFlight = false;
                            if (reply.ok) {
                                splitVisible = reply.splitVisible;
                                daemonAaForeground = reply.aaForeground;
                                daemonCameraActive = reply.cameraActive;
                                screenOff = reply.screenOff;
                                syncOverlayVisibility();
                                if (!reply.values.isEmpty()) {
                                    MediaInfoStore.updateFromDaemonTelemetry(reply.values);
                                    if (overlayView != null) {
                                        overlayView.applyTelemetry(reply.values);
                                    }
                                }
                            }
                            if (overlayShowing) {
                                mainHandler.removeCallbacks(pollRunnable);
                                mainHandler.postDelayed(pollRunnable, POLL_INTERVAL_MS);
                            }
                        }
                    });
                }
            });
        }
    };

    /**
     * Local KitKat ActivityManager foreground guard (250ms).
     *  - Hides SideLauncher immediately when returning to Home / non-projection apps.
     *  - Self-recovers every 1s if detached while Android Auto / CarPlay is foreground (e.g. after camera exit).
     */
    private final Runnable taskGuardRunnable = new Runnable() {
        @Override
        public void run() {
            if (!serviceRunning) return;
            checkLocalTopTask();
            syncOverlayVisibility();
            taskGuardTicks++;
            if (!overlayShowing && (taskGuardTicks % 4 == 0) && effectiveAaForeground() && !detachedSyncInFlight) {
                detachedSyncInFlight = true;
                ioPool.execute(new Runnable() {
                    @Override
                    public void run() {
                        final DaemonClient.Reply reply = DaemonClient.fetchStatus();
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                detachedSyncInFlight = false;
                                if (!serviceRunning || !reply.ok) return;
                                splitVisible = reply.splitVisible;
                                daemonAaForeground = reply.aaForeground;
                                daemonCameraActive = reply.cameraActive;
                                screenOff = reply.screenOff;
                                checkLocalTopTask();
                                syncOverlayVisibility();
                            }
                        });
                    }
                });
            }
            mainHandler.postDelayed(taskGuardRunnable, TASK_GUARD_MS);
        }
    };

    static boolean isOverlayShowing() {
        return overlayShowing;
    }

    static boolean isAndroidAutoPkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String low = pkg.toLowerCase(Locale.US);
        return "com.google.android.projection.sink".equals(low)
                || low.startsWith("com.google.android.projection.sink");
    }

    static boolean isCarPlayPkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        return pkg.toLowerCase(Locale.US).startsWith("com.daudio.app.dipo");
    }

    static boolean isCameraPkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String low = pkg.toLowerCase(Locale.US);
        return low.contains("rearcamera")
                || low.contains("camerapreview")
                || low.contains("svm")
                || low.contains("drvm")
                || low.endsWith(".camera");
    }

    /**
     * Pure overlay visibility policy (host unit-tested):
     *  - Screen-Off ALWAYS hides the overlay.
     *  - Hardware Rear Camera runs at Layer 20 (TYPE_REAR_CAMERA) on Gen5W:
     *      * At Layer 17 (ALERT), Layer 19 (OVERLAY), or Layer 3 (PHONE): keep overlay attached below L20
     *        so the AA mark NEVER flashes when camera opens and SideLauncher is instant when camera closes!
     *      * At Layer 22 (TYPE_SYSTEM_ERROR > L20) or Settings previewMode: hide while cameraActive is true.
     *  - Mode 0 (default, AA mark only):
     *      * Below Stock Split L21: show whenever AA/CarPlay projection is foreground.
     *      * Above Stock Split (L22 ERROR): show only when AA/CarPlay is foreground AND stock split is closed.
     *  - Mode 1 (AA + Split): show when AA/CarPlay is foreground OR stock split is open.
     *  - Mode 2 (Split only): show only when stock split is open.
     */
    static boolean shouldShowOverlay(boolean previewMode, boolean autoShow, int displayMode, int windowType,
                                     boolean splitVisible, boolean aaForeground,
                                     boolean cameraActive, boolean screenOff) {
        if (screenOff) return false;
        if (previewMode) return !cameraActive;
        if (!autoShow) return false;
        boolean aboveCameraAndSplit = (windowType == WindowManager.LayoutParams.TYPE_SYSTEM_ERROR);
        if (cameraActive && aboveCameraAndSplit) return false;
        if (displayMode == WidgetPrefs.DISPLAY_MODE_SPLIT_ONLY) {
            return splitVisible;
        }
        if (displayMode == WidgetPrefs.DISPLAY_MODE_AA_AND_SPLIT) {
            return aaForeground || splitVisible;
        }
        // Default: DISPLAY_MODE_AA_MARK_ONLY
        return aboveCameraAndSplit ? (aaForeground && !splitVisible) : aaForeground;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        prefs = new WidgetPrefs(this);
        serviceRunning = true;
        BtAvrcp.init(this);
        MediaInfoStore.register(this);
        MediaInfoStore.setListener(mediaListener);
        LiveAudioAnalyzer.setListener(eqListener);
        MediaInfoStore.requestRefresh(this, true);
        startWatchThread();
        mainHandler.post(taskGuardRunnable);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (SideWidgetProtocol.ACTION_SPLIT_VISIBILITY.equals(action)) {
            if (intent.hasExtra(SideWidgetProtocol.EXTRA_SPLIT_VISIBLE)) {
                splitVisible = intent.getBooleanExtra(SideWidgetProtocol.EXTRA_SPLIT_VISIBLE, false);
                daemonAaForeground = intent.getBooleanExtra(SideWidgetProtocol.EXTRA_AA_FOREGROUND, false);
                daemonCameraActive = intent.getBooleanExtra(SideWidgetProtocol.EXTRA_CAMERA_ACTIVE, false);
                screenOff = intent.getBooleanExtra(SideWidgetProtocol.EXTRA_SCREEN_OFF, false);
            } else {
                splitVisible = intent.getBooleanExtra(SideWidgetProtocol.EXTRA_VISIBLE, false);
            }
            checkLocalTopTask();
            syncOverlayVisibility();
        } else if (SideWidgetProtocol.ACTION_PREVIEW_SHOW.equals(action)) {
            previewMode = true;
            syncOverlayVisibility();
        } else if (SideWidgetProtocol.ACTION_PREVIEW_HIDE.equals(action)) {
            previewMode = false;
            syncOverlayVisibility();
        } else if (SideWidgetProtocol.ACTION_APPLY_CONFIG.equals(action)) {
            applyConfigLive();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        serviceRunning = false;
        mainHandler.removeCallbacks(taskGuardRunnable);
        LiveAudioAnalyzer.setListener(null);
        MediaInfoStore.setListener(null);
        MediaInfoStore.unregister();
        BtAvrcp.release();
        stopWatchThread();
        detachOverlay();
        ioPool.shutdownNow();
        cmdPool.shutdownNow();
        speedPool.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onShortcutClick(final String command) {
        cmdPool.execute(new Runnable() {
            @Override
            public void run() {
                final DaemonClient.Reply reply = DaemonClient.sendCommand(command);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        // same as the launcher: refresh right away, show a message only on failure
                        mainHandler.removeCallbacks(pollRunnable);
                        mainHandler.post(pollRunnable);
                        if (!reply.ok && !reply.message.isEmpty()) {
                            String msg = AppLang.localizeToastMessage(reply.message, AppLang.isKorean(prefs));
                            Toast.makeText(SideWidgetService.this, msg, Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        });
    }

    /** Resolves the right daemon command for the active media source (legacy 3-arg, host unit-tested). */
    static String resolveMediaDaemonCommand(String rawCmd, String source, boolean aaForeground) {
        boolean isAa = "aa".equals(source) || ((source == null || source.isEmpty()) && aaForeground);
        if (SideWidgetProtocol.CMD_MEDIA_PLAY_PAUSE.equals(rawCmd)) {
            if ("radio".equals(source)) {
                return SideWidgetProtocol.CMD_AUDIO_MUTE_TOGGLE;
            }
            if (isAa) {
                return SideWidgetProtocol.CMD_MEDIA_AA_PLAY_PAUSE;
            }
            return rawCmd;
        }
        if (SideWidgetProtocol.CMD_MEDIA_PREV.equals(rawCmd) && isAa) {
            return SideWidgetProtocol.CMD_MEDIA_AA_PREV;
        }
        if (SideWidgetProtocol.CMD_MEDIA_NEXT.equals(rawCmd) && isAa) {
            return SideWidgetProtocol.CMD_MEDIA_AA_NEXT;
        }
        return rawCmd;
    }

    /** Resolves the right daemon command with live playing state for 3-state AA play/pause (host unit-tested). */
    static String resolveMediaDaemonCommand(String rawCmd, String source, boolean aaForeground, boolean currentlyPlaying) {
        boolean isAa = "aa".equals(source) || ((source == null || source.isEmpty()) && aaForeground);
        if (SideWidgetProtocol.CMD_MEDIA_PLAY_PAUSE.equals(rawCmd)) {
            if ("radio".equals(source)) {
                return SideWidgetProtocol.CMD_AUDIO_MUTE_TOGGLE;
            }
            if (isAa) {
                return currentlyPlaying
                        ? SideWidgetProtocol.CMD_MEDIA_AA_PAUSE
                        : SideWidgetProtocol.CMD_MEDIA_AA_PLAY;
            }
            return rawCmd;
        }
        return resolveMediaDaemonCommand(rawCmd, source, aaForeground);
    }

    @Override
    public void onMediaAction(final String command) {
        final MediaInfoStore.Snapshot snap = MediaInfoStore.snapshot();
        String effectiveCmd = command;

        if (SideWidgetProtocol.CMD_MEDIA_PLAY_PAUSE.equals(command)) {
            if ("bt".equals(snap.source)) {
                if (BtAvrcp.togglePlayPause(snap.playing)) {
                    mainHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            MediaInfoStore.requestRefresh(SideWidgetService.this, false);
                        }
                    }, 250L);
                    return;
                }
                effectiveCmd = SideWidgetProtocol.CMD_AUDIO_MUTE_TOGGLE;
            } else if ("carplay".equals(snap.source)) {
                if (MediaInfoStore.tryHandleCarPlayPlayPause()) {
                    return;
                }
                effectiveCmd = SideWidgetProtocol.CMD_AUDIO_MUTE_TOGGLE;
            } else {
                effectiveCmd = resolveMediaDaemonCommand(command, snap.source, effectiveAaForeground(), snap.playing);
            }
        } else {
            effectiveCmd = resolveMediaDaemonCommand(command, snap.source, effectiveAaForeground(), snap.playing);
        }

        final String dispatchCmd = effectiveCmd;
        cmdPool.execute(new Runnable() {
            @Override
            public void run() {
                final DaemonClient.Reply reply = DaemonClient.sendCommand(dispatchCmd);
                mainHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        MediaInfoStore.requestRefresh(SideWidgetService.this, false);
                        if (overlayShowing) {
                            mainHandler.removeCallbacks(pollRunnable);
                            mainHandler.post(pollRunnable);
                        }
                        if (!reply.ok && !reply.message.isEmpty()) {
                            String msg = AppLang.localizeToastMessage(reply.message, AppLang.isKorean(prefs));
                            Toast.makeText(SideWidgetService.this, msg, Toast.LENGTH_SHORT).show();
                        }
                    }
                }, 250L);
            }
        });
    }

    @Override
    public void onMediaSourceSelected(String choice) {
        MediaInfoStore.selectSource(choice, localCarPlayForeground);
        MediaInfoStore.requestRefresh(this, true);
    }

    @Override
    public void onMediaRefreshRequested() {
        MediaInfoStore.requestRefresh(this, true);
    }

    @SuppressWarnings("deprecation")
    private void checkLocalTopTask() {
        if (am == null) return;
        try {
            List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(1);
            if (tasks != null && !tasks.isEmpty() && tasks.get(0).topActivity != null) {
                String topPkg = tasks.get(0).topActivity.getPackageName();
                localTaskKnown = true;
                localCameraActive = isCameraPkg(topPkg);
                boolean cpPkg = isCarPlayPkg(topPkg);
                localCarPlayForeground = !localCameraActive && cpPkg;
                // CarPlay full screen (split off, 1920 wide) covers the right slot, so follow the daemon's log-based verdict.
                localAaForeground = !localCameraActive && (isAndroidAutoPkg(topPkg)
                        || (cpPkg && daemonAaForeground));
                if (!localCameraActive && (isAndroidAutoPkg(topPkg) || cpPkg)) {
                    MediaInfoStore.syncProjectionForeground(cpPkg);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean effectiveAaForeground() {
        return localTaskKnown ? localAaForeground : daemonAaForeground;
    }

    private boolean effectiveCameraActive() {
        return daemonCameraActive || localCameraActive;
    }

    private void syncOverlayVisibility() {
        boolean shouldShow = shouldShowOverlay(
                previewMode, prefs.isAutoShow(), prefs.getDisplayMode(), prefs.getWindowType(),
                splitVisible, effectiveAaForeground(), effectiveCameraActive(), screenOff);
        if (shouldShow) {
            attachOverlay();
        } else {
            detachOverlay();
        }
    }

    private void applyConfigLive() {
        boolean shouldShow = shouldShowOverlay(
                previewMode, prefs.isAutoShow(), prefs.getDisplayMode(), prefs.getWindowType(),
                splitVisible, effectiveAaForeground(), effectiveCameraActive(), screenOff);
        if (!shouldShow) {
            detachOverlay();
            return;
        }
        int wantType = prefs.getWindowType();
        int wantWidth = prefs.getWindowWidthPx();
        if (overlayView != null && (wantType != attachedWindowType || wantWidth != attachedWidthPx)) {
            detachOverlay();
            attachOverlay();
        } else if (overlayView != null) {
            overlayView.refreshConfig();
        } else {
            attachOverlay();
        }
    }

    private void attachOverlay() {
        if (overlayView != null) {
            overlayView.refreshConfig();
            return;
        }
        int winType = prefs.getWindowType();
        int winWidth = prefs.getWindowWidthPx();
        if (!tryAttachOverlay(winType, winWidth) && winType != WindowManager.LayoutParams.TYPE_SYSTEM_ALERT) {
            tryAttachOverlay(WindowManager.LayoutParams.TYPE_SYSTEM_ALERT, winWidth);
        }
    }

    private boolean tryAttachOverlay(int winType, int winWidth) {
        try {
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    winWidth,
                    SPLIT_HEIGHT,
                    SPLIT_X,
                    SPLIT_Y,
                    winType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.OPAQUE
            );
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.setTitle("SideLauncher");

            overlayView = new SideWidgetOverlayView(this, prefs, this, this);
            wm.addView(overlayView, lp);
            attachedWindowType = winType;
            attachedWidthPx = winWidth;
            overlayShowing = true;

            MediaInfoStore.requestRefresh(this, false);
            MediaInfoStore.Snapshot s = MediaInfoStore.snapshot();
            LiveAudioAnalyzer.update(overlayView.isMediaPage(), s.source, s.playing);
            mainHandler.removeCallbacks(pollRunnable);
            mainHandler.post(pollRunnable);
            mainHandler.removeCallbacks(speedRunnable);
            mainHandler.post(speedRunnable);
            return true;
        } catch (Throwable t) {
            overlayView = null;
            overlayShowing = false;
            return false;
        }
    }

    private void detachOverlay() {
        overlayShowing = false;
        LiveAudioAnalyzer.stop();
        mainHandler.removeCallbacks(pollRunnable);
        mainHandler.removeCallbacks(speedRunnable);
        if (overlayView != null) {
            try {
                wm.removeViewImmediate(overlayView);
            } catch (Throwable ignored) {
                try {
                    wm.removeView(overlayView);
                } catch (Throwable ignored2) {
                }
            }
            overlayView = null;
            attachedWindowType = -1;
            attachedWidthPx = -1;
        }
    }

    private void startWatchThread() {
        watchThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (serviceRunning) {
                    LocalSocket sock = null;
                    try {
                        sock = new LocalSocket();
                        activeWatchSocket = sock;
                        sock.connect(new LocalSocketAddress(SideWidgetProtocol.SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT));
                        sock.setSoTimeout(0);
                        OutputStream os = sock.getOutputStream();
                        os.write("WATCH\n".getBytes("UTF-8"));
                        os.flush();
                        BufferedReader r = new BufferedReader(new InputStreamReader(sock.getInputStream(), "UTF-8"));
                        String line;
                        while (serviceRunning && (line = r.readLine()) != null) {
                            if (line.trim().isEmpty()) continue;
                            final JSONObject obj = new JSONObject(line);
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (!serviceRunning) return;
                                    splitVisible = obj.optBoolean("splitVisible", splitVisible);
                                    daemonAaForeground = obj.optBoolean("aaForeground", daemonAaForeground);
                                    daemonCameraActive = obj.optBoolean("cameraActive", daemonCameraActive);
                                    screenOff = obj.optBoolean("screenOff", screenOff);
                                    checkLocalTopTask();
                                    syncOverlayVisibility();
                                }
                            });
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        activeWatchSocket = null;
                        if (sock != null) {
                            try {
                                sock.close();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    if (!serviceRunning) break;
                    try {
                        Thread.sleep(1000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "side-launcher-watch");
        watchThread.setDaemon(true);
        watchThread.start();
    }

    private void stopWatchThread() {
        LocalSocket s = activeWatchSocket;
        if (s != null) {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
        Thread t = watchThread;
        if (t != null) {
            t.interrupt();
        }
    }
}
