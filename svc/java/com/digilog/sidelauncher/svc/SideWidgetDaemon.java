package com.digilog.sidelauncher.svc;

import android.content.pm.PackageInfo;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.SystemClock;

import com.digilog.sidelauncher.ipc.SideWidgetProtocol;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Root Dalvik service started by NEMESIS [service.0] for digilog.side-launcher (standalone).
 *  - Watches stock split-screen visibility via SplitScreenLogTail
 *    ("setSplitSeenShow with floating window isShow = true / false")
 *  - Polls Gen5W telemetry (speed, battery, HEV mode, drive mode, climate/heaters) directly via OEM Binder
 *  - Executes shortcut vehicle commands on request from SideWidgetService
 *  - Signals SideWidgetService to show/hide the right-hand overlay
 */
public final class SideWidgetDaemon implements SplitScreenLogTail.Listener, VehicleBridge.CallbackWakeListener {
    static final int EXPECTED_APP_VERSION_CODE = 20;
    private static final String DEFAULT_PKG_DIR = "/data/nemesis/apps/digilog.side-launcher";
    private static final long FAST_POLL_MS = 150L;
    private static final long EXT_POLL_MS = 300L;
    private static final long STATE_WATCH_MS = 200L;
    private static final long DEMAND_WINDOW_MS = 5000L;
    private static final long IDLE_SLEEP_MS = 1500L;
    private static final long REAR_CLEAR_GRACE_MS = 5000L;

    private static final String[] USB_ROOTS = {
            "/storage/usb0", "/storage/usb1", "/storage/usb2", "/mnt/usb0", "/mnt/usb1"
    };

    private final File modDir;
    private final ApkSyncHelper apkHelper = new ApkSyncHelper();
    private final VehicleBridge bridge = new VehicleBridge();
    private final SplitScreenLogTail logTail = new SplitScreenLogTail(this);
    private final ExecutorService clientPool = Executors.newCachedThreadPool();

    private final Object vehicleLock = new Object();
    private final Object pollWakeLock = new Object();
    private final Object dispatchLock = new Object();
    private final List<OutputStream> watchClients = new ArrayList<OutputStream>();
    private final Map<String, String> fastValues = new LinkedHashMap<String, String>();
    private final Map<String, String> extValues = new LinkedHashMap<String, String>();
    private final Map<String, String> mergedValues = new LinkedHashMap<String, String>();
    private volatile JSONObject cachedStatusJson;
    private volatile long lastDemandMs = 0L;
    private volatile boolean forceExtPoll = false;
    // Shortcut taps: show the commanded state at once; the car's own report lags 0.3-1s behind.
    private static final long PIN_MS = 3000L;
    private final Map<String, String> pinValues = new LinkedHashMap<String, String>();
    private final Map<String, Long> pinUntil = new LinkedHashMap<String, Long>();
    private volatile boolean splitVisible = false;
    private volatile boolean aaForeground = false;
    private volatile boolean carPlayFull = false;
    private volatile boolean binderCameraActive = false;
    private volatile String binderCameraSource = "";
    private volatile boolean logRearViewOn = false;
    private volatile long lastLogRearTrueMs = 0L;
    private volatile long lastLogRearFalseMs = 0L;
    private volatile boolean screenOff = false;
    // Ignition-cycle detection: the car always starts in ECO, but every cache here kept last trip's mode
    private static final long IGNITION_GAP_MS = 30000L;
    private static final long IGNITION_SCREEN_OFF_MS = 60000L;
    private volatile String fgPackage = "";
    private volatile boolean running = true;
    // Poller watchdog: a binder call that never returns used to freeze all vehicle data.
    private static final long POLLER_STALL_MS = 8000L;
    private static final int MAX_POLLER_RESTARTS = 3;
    private static final String STALL_LOG = "/data/local/tmp/side-launcher-stall.txt";
    private volatile int pollerGen = 0;
    private volatile long pollerBeatMs = 0L;
    private int pollerRestarts = 0;
    private volatile LocalServerSocket serverSocket;
    private volatile long lastApkSyncAttemptMtime = -1L;

    // Last dispatched state tuple to avoid redundant `am startservice` calls
    private boolean hasDispatchedOnce = false;
    private boolean lastDispSplit = false;
    private boolean lastDispAa = false;
    private boolean lastDispCam = false;
    private boolean lastDispScreenOff = false;

    public static void main(String[] args) {
        String pkgDirPath = (args != null && args.length > 0 && args[0] != null && !args[0].trim().isEmpty())
                ? args[0].trim()
                : System.getenv("SIDELAUNCHER_DIR");
        if (pkgDirPath == null || pkgDirPath.trim().isEmpty()) {
            pkgDirPath = DEFAULT_PKG_DIR;
        }
        File pkgDir = new File(pkgDirPath);
        SideWidgetDaemon daemon = new SideWidgetDaemon(pkgDir);
        daemon.run();
    }

    private SideWidgetDaemon(File modDir) {
        this.modDir = modDir;
    }

    private void run() {
        System.out.println("[SideWidgetDaemon] started");
        // An exception in any thread used to end the daemon; record it and keep the other threads going.
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread th, Throwable e) {
                System.err.println("[SideWidgetDaemon] uncaught in " + th.getName() + ": " + e);
                logStall("uncaught exception in " + th.getName(), e);
            }
        });
        Runtime.getRuntime().addShutdownHook(new Thread("side-launcher-shutdown") {
            @Override
            public void run() {
                running = false;
                logTail.stop();
                closeServerQuietly();
                dispatchOverlayState(false, false, false, true, "");
            }
        });

        startIpcServer();
        bridge.setCallbackWakeListener(this);
        logTail.start();
        // Prime BCM listener + initial drive mode request immediately on boot
        try {
            Map<String, String> initExt = new LinkedHashMap<String, String>();
            bridge.pollExtended(initExt);
            synchronized (vehicleLock) {
                extValues.putAll(initExt);
                rebuildSnapshotLocked();
            }
        } catch (Throwable ignored) {
        }
        startDisplayStateWatcher();
        startPollerThread();
        startPollerWatchdog();
        syncApkIfNeededAsync();

        long lastApkCheckMs = SystemClock.elapsedRealtime();
        try {
            while (running) {
                // one failed pass used to leave this loop, which set running=false and closed the
                // socket for good: the app then got "connection refused" until a reboot
                try {
                    evaluateAndDispatchState(false);
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastApkCheckMs > 60_000L) {
                        lastApkCheckMs = now;
                        syncApkIfNeededAsync();
                        int fds = openFdCount();
                        System.out.println("[SideWidgetDaemon] open fds: " + fds);
                        if (fds > 400) logStall("open fds " + fds + " (leak?)", null);
                    }
                } catch (Throwable err) {
                    System.err.println("[SideWidgetDaemon] main loop error: " + err);
                    logStall("main loop error", err);
                }
                Thread.sleep(2000L);
            }
        } catch (InterruptedException ignored) {
        } finally {
            running = false;
            logTail.stop();
            closeServerQuietly();
        }
    }

    @Override
    public void onSplitVisibilityChanged(boolean visible) {
        splitVisible = visible;
        System.out.println("[SideWidgetDaemon] split visibility -> " + visible);
        if (visible && !isEffectiveCameraActive()) {
            wakePoller();
        }
        evaluateAndDispatchState(false);
    }

    @Override
    public void onRearViewChanged(boolean active) {
        long now = SystemClock.elapsedRealtime();
        logRearViewOn = active;
        if (active) {
            lastLogRearTrueMs = now;
        } else {
            lastLogRearFalseMs = now;
            if ("rev".equals(binderCameraSource)) {
                binderCameraActive = false;
                binderCameraSource = "";
            }
            // Schedule a 500ms post-camera-exit resync to guarantee recovery after reverse/camera closes
            clientPool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(500L);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                    if (!running) return;
                    wakePoller();
                    evaluateAndDispatchState(true);
                }
            });
        }
        System.out.println("[SideWidgetDaemon] rear view (log) -> " + active);
        evaluateAndDispatchState(true);
    }

    @Override
    public void onCarPlayWidth(int width) {
        boolean full = width >= 1900;
        if (full != carPlayFull) System.out.println("[SideWidgetDaemon] carplay width " + width + " -> full=" + full);
        carPlayFull = full;
    }

    @Override
    public void onVehicleCallbackUpdated() {
        forceExtPoll = true;
        wakePoller();
    }

    @Override
    public void onDriveModeChanged(int code, String name) {
        synchronized (vehicleLock) {
            extValues.put("drive.mode_code", String.valueOf(code));
            extValues.put("drive.mode", name);
            rebuildSnapshotLocked();
        }
    }

    private void resetDriveModeForIgnition() {
        System.out.println("[SideWidgetDaemon] ignition cycle -> drive mode ECO, asking BCM");
        logTail.resetDriveMode();
        bridge.resetDriveMode(); // ECO until BCM answers getDriveMode
        synchronized (vehicleLock) {
            extValues.put("drive.mode_code", "2");
            extValues.put("drive.mode", "ECO");
            rebuildSnapshotLocked();
        }
        forceExtPoll = true;
        wakePoller();
    }

    private boolean isEffectiveCameraActive() {
        return binderCameraActive || logRearViewOn;
    }

    private String effectiveCameraSource() {
        if (binderCameraActive && binderCameraSource != null && !binderCameraSource.isEmpty()) {
            return logRearViewOn ? (binderCameraSource + "+log") : binderCameraSource;
        }
        return logRearViewOn ? "log" : "none";
    }

    private void startDisplayStateWatcher() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                long lastTick = SystemClock.elapsedRealtime();
                long offSince = 0L;
                while (running) {
                    try {
                        long now = SystemClock.elapsedRealtime();
                        boolean resumed = now - lastTick > IGNITION_GAP_MS; // head unit slept (STR)
                        lastTick = now;
                        boolean rearJustCleared = lastLogRearFalseMs > lastLogRearTrueMs
                                && (now - lastLogRearFalseMs) < REAR_CLEAR_GRACE_MS;
                        VehicleBridge.DisplayState st = bridge.readDisplayState(carPlayFull, rearJustCleared);
                        fgPackage = st.fgPackage;
                        aaForeground = st.aaForeground;
                        binderCameraActive = st.cameraActive;
                        binderCameraSource = st.cameraSource;
                        if (st.screenOff && offSince == 0L) offSince = now;
                        if (!st.screenOff && offSince != 0L) {
                            if (now - offSince >= IGNITION_SCREEN_OFF_MS) resumed = true;
                            offSince = 0L;
                        }
                        screenOff = st.screenOff;
                        if (resumed) resetDriveModeForIgnition();
                        if (!binderCameraActive && logRearViewOn
                                && (SystemClock.elapsedRealtime() - lastLogRearTrueMs) > 1500L) {
                            logRearViewOn = false;
                        }
                        if (!isEffectiveCameraActive() && !screenOff && aaForeground) {
                            wakePoller();
                        }
                        evaluateAndDispatchState(false);
                    } catch (Throwable ignored) {
                    }
                    try {
                        Thread.sleep(STATE_WATCH_MS);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "side-launcher-state");
        t.setDaemon(true);
        t.start();
    }

    private void evaluateAndDispatchState(boolean force) {
        boolean suppressed = isUsbKillSwitchPresent() || isModDisabled() || !isAutoShowEnabled();
        boolean effSplit = !suppressed && splitVisible;
        boolean effAa = !suppressed && aaForeground;
        boolean effCam = isEffectiveCameraActive();
        boolean effScreenOff = screenOff;
        String pkg = fgPackage;

        boolean shouldDispatch;
        synchronized (dispatchLock) {
            shouldDispatch = force
                    || !hasDispatchedOnce
                    || effSplit != lastDispSplit
                    || effAa != lastDispAa
                    || effCam != lastDispCam
                    || effScreenOff != lastDispScreenOff;
            if (shouldDispatch) {
                hasDispatchedOnce = true;
                lastDispSplit = effSplit;
                lastDispAa = effAa;
                lastDispCam = effCam;
                lastDispScreenOff = effScreenOff;
            }
        }
        synchronized (vehicleLock) {
            rebuildSnapshotLocked();
        }
        if (shouldDispatch) {
            int watchers = pushStateToWatchers(effSplit, effAa, effCam, effScreenOff, pkg);
            // Only fork `am startservice` when no persistent WATCH client is attached (bootstrap / process restart)
            if (watchers == 0 || force) {
                dispatchOverlayState(effSplit, effAa, effCam, effScreenOff, pkg);
            }
        }
    }

    private String buildWatchLine(boolean effSplit, boolean effAa, boolean effCam, boolean effScreenOff, String pkg) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("splitVisible", effSplit);
            o.put("aaForeground", effAa);
            o.put("cameraActive", effCam);
            o.put("screenOff", effScreenOff);
            o.put("fgPackage", pkg == null ? "" : pkg);
            o.put("ts", System.currentTimeMillis());
            return o.toString() + "\n";
        } catch (Throwable t) {
            return "{\"ok\":true}\n";
        }
    }

    private int pushStateToWatchers(boolean effSplit, boolean effAa, boolean effCam, boolean effScreenOff, String pkg) {
        byte[] payload;
        try {
            payload = buildWatchLine(effSplit, effAa, effCam, effScreenOff, pkg).getBytes("UTF-8");
        } catch (Throwable t) {
            return 0;
        }
        List<OutputStream> snapshot;
        synchronized (watchClients) {
            if (watchClients.isEmpty()) return 0;
            snapshot = new ArrayList<OutputStream>(watchClients);
        }
        int delivered = 0;
        for (OutputStream os : snapshot) {
            try {
                synchronized (os) {
                    os.write(payload);
                    os.flush();
                }
                delivered++;
            } catch (Throwable dead) {
                synchronized (watchClients) {
                    watchClients.remove(os);
                }
            }
        }
        return delivered;
    }

    private void dispatchOverlayState(final boolean effSplit, final boolean effAa,
                                      final boolean effCam, final boolean effScreenOff,
                                      final String pkg) {
        final boolean legacyVisible = !effCam && !effScreenOff && (effSplit || effAa);
        clientPool.execute(new Runnable() {
            @Override
            public void run() {
                ApkSyncHelper.runQuiet(new String[] {
                        "/system/bin/am", "startservice",
                        "-a", SideWidgetProtocol.ACTION_SPLIT_VISIBILITY,
                        "-n", SideWidgetProtocol.OVERLAY_SERVICE_COMPONENT,
                        "--ez", SideWidgetProtocol.EXTRA_VISIBLE, legacyVisible ? "true" : "false",
                        "--ez", SideWidgetProtocol.EXTRA_SPLIT_VISIBLE, effSplit ? "true" : "false",
                        "--ez", SideWidgetProtocol.EXTRA_AA_FOREGROUND, effAa ? "true" : "false",
                        "--ez", SideWidgetProtocol.EXTRA_CAMERA_ACTIVE, effCam ? "true" : "false",
                        "--ez", SideWidgetProtocol.EXTRA_SCREEN_OFF, effScreenOff ? "true" : "false",
                        "--es", SideWidgetProtocol.EXTRA_FG_PACKAGE, pkg == null ? "" : pkg
                });
            }
        });
    }

    private void startPollerThread() {
        final int gen = ++pollerGen;
        pollerBeatMs = SystemClock.elapsedRealtime();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                long lastExtMs = 0L;
                while (running && gen == pollerGen) {
                  pollerBeatMs = SystemClock.elapsedRealtime();
                  try {
                    long now = SystemClock.elapsedRealtime();
                    boolean overlayCandidate = !isEffectiveCameraActive() && !screenOff && (splitVisible || aaForeground);
                    boolean active = overlayCandidate || (lastDemandMs > 0L && (now - lastDemandMs) <= DEMAND_WINDOW_MS);
                    if (!active) {
                        synchronized (pollWakeLock) {
                            if (!running) break;
                            try {
                                pollWakeLock.wait(IDLE_SLEEP_MS);
                            } catch (InterruptedException e) {
                                break;
                            }
                        }
                        continue;
                    }

                    long tickStart = SystemClock.elapsedRealtime();
                    Map<String, String> fast = new LinkedHashMap<String, String>();
                    bridge.pollFast(fast);

                    boolean doExt = forceExtPoll || (tickStart - lastExtMs) >= EXT_POLL_MS;
                    Map<String, String> ext = null;
                    if (doExt) {
                        forceExtPoll = false;
                        lastExtMs = tickStart;
                        ext = new LinkedHashMap<String, String>();
                        bridge.pollExtended(ext);
                    }

                    synchronized (vehicleLock) {
                        if (!fast.isEmpty()) fastValues.putAll(fast);
                        if (ext != null) {
                            String prevDm = extValues.get("drive.mode");
                            String prevDmCode = extValues.get("drive.mode_code");
                            extValues.clear();
                            if (prevDm != null) extValues.put("drive.mode", prevDm);
                            if (prevDmCode != null) extValues.put("drive.mode_code", prevDmCode);
                            extValues.putAll(ext);
                        }
                        mergeLogTailFallbacksLocked();
                        rebuildSnapshotLocked();
                    }

                    long elapsed = Math.max(0L, SystemClock.elapsedRealtime() - tickStart);
                    long sleep = Math.max(30L, FAST_POLL_MS - elapsed);
                    synchronized (pollWakeLock) {
                        if (!running) break;
                        try {
                            pollWakeLock.wait(sleep);
                        } catch (InterruptedException e) {
                            break;
                        }
                    }
                  } catch (Throwable err) {
                    // one bad tick must not stop the data for good
                    logStall("poller tick failed", err);
                    try {
                        Thread.sleep(500L);
                    } catch (InterruptedException e) {
                        break;
                    }
                  }
                }
            }
        }, "side-launcher-poller-" + gen);
        t.setDaemon(true);
        t.start();
    }

    private void startPollerWatchdog() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    try {
                        Thread.sleep(2000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                    long age = SystemClock.elapsedRealtime() - pollerBeatMs;
                    if (age > POLLER_STALL_MS && pollerRestarts < MAX_POLLER_RESTARTS) {
                        pollerRestarts++;
                        logStall("poller stuck " + age + "ms, restart #" + pollerRestarts, null);
                        startPollerThread();
                    }
                }
            }
        }, "side-launcher-watchdog");
        t.setDaemon(true);
        t.start();
    }

    /** Appends the reason and every thread's stack to STALL_LOG (kept under 64 KB). */
    private static synchronized void logStall(String reason, Throwable err) {
        java.io.PrintWriter w = null;
        try {
            File f = new File(STALL_LOG);
            boolean append = f.length() < 64 * 1024;
            w = new java.io.PrintWriter(new java.io.FileWriter(f, append));
            w.println("=== " + new java.util.Date() + " " + reason);
            if (err != null) err.printStackTrace(w);
            for (Map.Entry<Thread, StackTraceElement[]> e : Thread.getAllStackTraces().entrySet()) {
                w.println("-- " + e.getKey().getName() + " " + e.getKey().getState());
                for (StackTraceElement el : e.getValue()) w.println("   at " + el);
            }
        } catch (Throwable ignored) {
        } finally {
            if (w != null) w.close();
        }
    }

    private void mergeLogTailFallbacksLocked() {
        int dm = logTail.lastDriveModeCode();
        if (dm > 0) {
            extValues.put("drive.mode_code", String.valueOf(dm));
            String name = SplitScreenLogTail.driveModeName(dm);
            if (name != null) extValues.put("drive.mode", name);
        }
        int logMode = logTail.lastLogHevMode();
        if (logMode >= 0 && !extValues.containsKey("hev.mode")) {
            extValues.put("hev.mode", String.valueOf(logMode));
            extValues.put("hev.mode_name", VehicleBridge.hevModeCodeName(logMode));
            extValues.put("hev.mode_text", VehicleBridge.hevModeLabelKo(logMode));
        }
        int logBat = logTail.lastLogHevBattery();
        if (logBat >= 0 && !extValues.containsKey("hev.battery_level")) {
            extValues.put("hev.battery_level", String.valueOf(logBat));
        }
    }

    private void rebuildSnapshotLocked() {
        mergedValues.clear();
        mergedValues.putAll(extValues);
        mergedValues.putAll(fastValues);
        String btArt = logTail.currentBtArtPath();
        if (btArt != null && !btArt.isEmpty()) {
            mergedValues.put("bt.art", btArt);
        } else {
            mergedValues.remove("bt.art");
        }
        mergedValues.put("diag.camera_src", effectiveCameraSource());
        long nowPin = SystemClock.elapsedRealtime();
        for (java.util.Iterator<Map.Entry<String, String>> it = pinValues.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, String> e = it.next();
            Long until = pinUntil.get(e.getKey());
            // drop once the car agrees or time is up; until then the old reading must not flip the tile back
            if (until == null || nowPin > until || e.getValue().equals(mergedValues.get(e.getKey()))) {
                pinUntil.remove(e.getKey());
                it.remove();
            } else {
                mergedValues.put(e.getKey(), e.getValue());
            }
        }
        try {
            JSONObject vals = new JSONObject();
            for (Map.Entry<String, String> e : mergedValues.entrySet()) {
                vals.put(e.getKey(), e.getValue());
            }
            JSONObject root = new JSONObject();
            root.put("ok", true);
            root.put("splitVisible", splitVisible);
            root.put("aaForeground", aaForeground);
            root.put("cameraActive", isEffectiveCameraActive());
            root.put("screenOff", screenOff);
            root.put("fgPackage", fgPackage);
            root.put("autoShow", isAutoShowEnabled());
            root.put("lastSplitEventMs", logTail.lastSplitEventMs());
            root.put("lastSplitLog", logTail.lastSplitLogLine());
            root.put("updatedMs", System.currentTimeMillis());
            root.put("values", vals);
            cachedStatusJson = root;
        } catch (Throwable ignored) {
        }
    }

    private void wakePoller() {
        lastDemandMs = SystemClock.elapsedRealtime();
        synchronized (pollWakeLock) {
            pollWakeLock.notifyAll();
        }
    }

    private void startIpcServer() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                // used to exit on the first error, after which the app could never reach the daemon again
                while (running) {
                    try {
                        serverSocket = new LocalServerSocket(SideWidgetProtocol.SOCKET_NAME);
                        System.out.println("[SideWidgetDaemon] IPC listening on @" + SideWidgetProtocol.SOCKET_NAME);
                        while (running) {
                            final LocalSocket sock = serverSocket.accept();
                            clientPool.execute(new Runnable() {
                                @Override
                                public void run() {
                                    handleClient(sock);
                                }
                            });
                        }
                    } catch (Throwable t) {
                        if (!running) return;
                        System.err.println("[SideWidgetDaemon] IPC error: " + t);
                        logStall("IPC error, reopening socket", t);
                        closeServerQuietly();
                        try {
                            Thread.sleep(1000L);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }
            }
        }, "side-launcher-ipc");
        t.setDaemon(true);
        t.start();
    }

    private void handleClient(LocalSocket sock) {
        OutputStream watchStream = null;
        try {
            sock.setSoTimeout(3000);
            BufferedReader r = new BufferedReader(new InputStreamReader(sock.getInputStream(), "UTF-8"));
            String line = r.readLine();
            String trimmed = line == null ? "" : line.trim();
            if ("WATCH".equals(trimmed)) {
                sock.setSoTimeout(0);
                OutputStream os = sock.getOutputStream();
                watchStream = os;
                synchronized (watchClients) {
                    watchClients.add(os);
                }
                boolean suppressed = isUsbKillSwitchPresent() || isModDisabled() || !isAutoShowEnabled();
                byte[] initPayload = buildWatchLine(
                        !suppressed && splitVisible,
                        !suppressed && aaForeground,
                        isEffectiveCameraActive(),
                        screenOff,
                        fgPackage).getBytes("UTF-8");
                synchronized (os) {
                    os.write(initPayload);
                    os.flush();
                }
                // Keep socket open until peer closes or daemon stops
                while (running && r.readLine() != null) {
                    // ignore keepalive pings
                }
                return;
            }
            JSONObject resp = processRequest(trimmed);
            byte[] out = (resp.toString() + "\n").getBytes("UTF-8");
            OutputStream os = sock.getOutputStream();
            os.write(out);
            os.flush();
        } catch (Throwable ignored) {
        } finally {
            if (watchStream != null) {
                synchronized (watchClients) {
                    watchClients.remove(watchStream);
                }
            }
            closeAccepted(sock);
        }
    }

    /**
     * KitKat bug: LocalSocket.close() on a socket from LocalServerSocket.accept() only forgets the fd
     * (LocalSocketImpl.mFdCreatedInternally is false), so every request leaked one fd. After ~1000
     * requests (a few minutes at 180 ms) accept()/socket() failed with EMFILE and the app got
     * "connection refused" (probe19, 2026-12-03: 974 leaked @side_launcher_ctl sockets).
     */
    static void closeAccepted(LocalSocket sock) {
        FileDescriptor fd = null;
        try {
            fd = sock.getFileDescriptor();
        } catch (Throwable ignored) {
        }
        try {
            sock.close();
        } catch (Throwable ignored) {
        }
        if (fd != null && fd.valid()) {
            try {
                Object os = Class.forName("libcore.io.Libcore").getField("os").get(null);
                os.getClass().getMethod("close", FileDescriptor.class).invoke(os, fd);
            } catch (Throwable ignored) {
            }
        }
    }

    /** Open fd count of this process (-1 if unknown); logged so a new leak shows up early. */
    static int openFdCount() {
        String[] fds = new File("/proc/self/fd").list();
        return fds == null ? -1 : fds.length;
    }

    private JSONObject processRequest(String line) {
        JSONObject resp = new JSONObject();
        try {
            if ("STATUS".equals(line) || "VEHICLE".equals(line) || line.isEmpty()) {
                wakePoller();
                JSONObject snap = cachedStatusJson;
                if (snap != null) return snap;
                synchronized (vehicleLock) {
                    rebuildSnapshotLocked();
                    return cachedStatusJson != null ? cachedStatusJson : resp.put("ok", true);
                }
            }
            if ("GAUGE".equals(line) || "GAUGE_RPM".equals(line)) {
                // Page 1 fast gauge path: fresh speed always; fresh RPM only when 1P needs RPM (mode 1 or 2)
                boolean wantRpm = "GAUGE_RPM".equals(line);
                wakePoller();
                JSONObject vals = new JSONObject();
                synchronized (vehicleLock) {
                    for (String k : new String[]{"speed", "gear.park", "gear.reverse", "hv.ready"}) {
                        String v = mergedValues.get(k);
                        if (v != null) vals.put(k, v);
                    }
                }
                Float spd = bridge.readSpeed();
                if (spd != null) vals.put("speed", String.valueOf(spd));
                if (wantRpm) {
                    Float rpm = bridge.readRpm();
                    if (rpm != null) {
                        String rpmStr = String.valueOf(Math.round(rpm.floatValue()));
                        vals.put("engine.rpm", rpmStr);
                        synchronized (vehicleLock) {
                            fastValues.put("engine.rpm", rpmStr);
                        }
                    }
                }
                resp.put("ok", true);
                resp.put("values", vals);
                return resp;
            }
            if ("DIAG_RPM".equals(line)) {
                Float rpm = bridge.readRpm();
                JSONObject vals = new JSONObject();
                if (rpm != null) {
                    String rpmStr = String.valueOf(Math.round(rpm.floatValue()));
                    vals.put("engine.rpm", rpmStr);
                    synchronized (vehicleLock) {
                        fastValues.put("engine.rpm", rpmStr);
                        rebuildSnapshotLocked();
                    }
                }
                resp.put("ok", true);
                resp.put("values", vals);
                return resp;
            }
            if (line.startsWith(SideWidgetProtocol.REQ_COPY_ART_PREFIX)) {
                String srcPath = line.substring(SideWidgetProtocol.REQ_COPY_ART_PREFIX.length()).trim();
                String copied = SplitScreenLogTail.copyArtFileToTmp(srcPath, "side-launcher-art", null);
                resp.put("ok", copied != null);
                resp.put("message", copied != null ? copied : "copy failed");
                return resp;
            }
            if (line.startsWith("CMD|")) {
                String cmd = line.substring(4).trim();
                Map<String, String> snap;
                synchronized (vehicleLock) {
                    snap = new LinkedHashMap<String, String>(mergedValues);
                }
                VehicleBridge.CommandReply reply = bridge.executeCommand(cmd, snap);
                if (reply.key != null) {
                    synchronized (vehicleLock) {
                        pinValues.put(reply.key, reply.value);
                        pinUntil.put(reply.key, SystemClock.elapsedRealtime() + PIN_MS);
                        rebuildSnapshotLocked();
                    }
                }
                // Wake poller asynchronously so command reply returns in <10ms; re-read climate/heaters now
                forceExtPoll = true;
                wakePoller();
                resp.put("ok", reply.ok);
                resp.put("message", reply.message);
                return resp;
            }
            resp.put("ok", false);
            resp.put("message", "Unknown request: " + line);
        } catch (Throwable t) {
            try {
                resp.put("ok", false);
                resp.put("message", String.valueOf(t.getMessage()));
            } catch (Throwable ignored) {
            }
        }
        return resp;
    }

    private boolean isUsbKillSwitchPresent() {
        for (String root : USB_ROOTS) {
            if (new File(root, "DISABLE_SIDE_WIDGET.txt").isFile()
                    || new File(root, "SAFE_MODE.txt").isFile()) {
                return true;
            }
        }
        return false;
    }

    private boolean isModDisabled() {
        return modDir != null && new File(modDir, ".disabled").isFile();
    }

    private boolean isAutoShowEnabled() {
        File dir = (modDir != null) ? modDir : new File(DEFAULT_PKG_DIR);
        File f = new File(dir, "settings.json");
        if (!f.isFile() || f.length() > 65536L) return true;
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
            JSONObject j = new JSONObject(new String(bos.toByteArray(), "UTF-8"));
            return j.optBoolean("auto_show_split", true);
        } catch (Throwable ignored) {
            return true;
        } finally {
            try {
                if (fis != null) fis.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void syncApkIfNeededAsync() {
        if (modDir == null) return;
        final File apk = new File(modDir, "app/SideLauncher.apk");
        if (!apk.isFile()) return;
        PackageInfo pi = apkHelper.getPackageInfo(SideWidgetProtocol.APP_PACKAGE);
        long mtime = apk.lastModified();
        boolean needs = (pi == null || pi.versionCode < EXPECTED_APP_VERSION_CODE)
                || (mtime > pi.lastUpdateTime + 5000L && mtime != lastApkSyncAttemptMtime);
        if (!needs) return;
        lastApkSyncAttemptMtime = mtime;
        clientPool.execute(new Runnable() {
            @Override
            public void run() {
                apkHelper.installApkReplace(apk);
            }
        });
    }

    private void closeServerQuietly() {
        LocalServerSocket s = serverSocket;
        serverSocket = null;
        if (s != null) {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
