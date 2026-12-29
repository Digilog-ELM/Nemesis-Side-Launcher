package com.digilog.sidelauncher.svc;

import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.Locale;

/**
 * Tails KitKat logcat for signals verified on Gen5W:
 *  1. Split-screen floating window visibility:
 *       "setSplitSeenShow with floating window isShow = true / false"
 *  2. Rear view status changes from RightScreenHome:
 *       "onRearViewStatusChanged on = true / false"
 *  3. Drive mode frames from SystemService:
 *       "SYS_DRIVE_MODE_DATA_M_RESP: 0x0f 0x01 0xNN ..." (02=ECO, 03=SPORT, 05=SMART)
 *  4. SplitScreenViewHev supplemental mode/battery updates:
 *       "systemMode = N" and "batteryLevel = N"
 *  5. Bluetooth AVRCP BIP cover art paths:
 *       "BluetoothAvrcpCT: onGetImageRsp(..., filePath=/mnt/bt_cover_art/0/N.jpg, Status=4)"
 */
final class SplitScreenLogTail {
    interface Listener {
        void onSplitVisibilityChanged(boolean visible);
        void onRearViewChanged(boolean active);
        void onDriveModeChanged(int code, String name);
        void onCarPlayWidth(int width);
    }

    private static final String MARK_SPLIT = "setSplitSeenShow";
    private static final String MARK_REAR_VIEW = "onRearViewStatusChanged";
    private static final String MARK_DRIVE = "SYS_DRIVE_MODE_DATA_M_RESP:";
    private static final String MARK_HEV_MODE = "systemMode = ";
    private static final String MARK_HEV_BAT = "batteryLevel = ";
    // e.g. "D CarPlay_: [ DipoService ] isCPResolutionFullScreenMode() width : 1920"
    private static final String MARK_CP_WIDTH = "isCPResolutionFullScreenMode() width :";
    private static final String ART_TMP_DIR = "/data/local/tmp";
    private static final long BT_NO_ART_CLEAR_MS = 6000L;

    private final Listener listener;
    private volatile boolean running = true;
    private volatile Boolean lastSplitVisible = null;
    private volatile Boolean lastRearViewOn = null;
    private volatile long lastSplitEventMs = 0L;
    private volatile int lastDriveModeCode = -1;
    private volatile int lastLogHevMode = -1;
    private volatile int lastLogHevBattery = -1;
    private volatile String lastSplitLogLine = "";

    private static volatile long artCopySeq = 0L;
    private static volatile String lastCopiedAnyArtPath = null;
    private volatile String btArtPath = null;
    private volatile long btArtAtMs = 0L;
    private volatile long btTrackChangedAtMs = 0L;
    private volatile String btLastTitle = "";

    private Thread thread;

    SplitScreenLogTail(Listener listener) {
        this.listener = listener;
    }

    synchronized void start() {
        if (thread != null) return;
        running = true;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    Process p = null;
                    try {
                        // Filter only the relevant tags (matches proven KitKat logcat -s usage)
                        p = Runtime.getRuntime().exec(new String[] {
                                "logcat", "-v", "brief", "-s",
                                "SplitScreen:V",
                                "SplitScreenBase:V",
                                "SplitScreenHome:V",
                                "SplitScreenManager:V",
                                "SplitScreenService:V",
                                "SplitScreenLayout:V",
                                "SplitScreenController:V",
                                "RightScreenHome:V",
                                "RightScreen:V",
                                "SplitScreenViewHev:D",
                                "SplitHevManager:D",
                                "SystemService:D",
                                "CarPlay_:D",
                                "BluetoothAvrcpCT:D",
                                "BTA_BT_PLAYER_MANAGER:D"
                        });
                        BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
                        String line;
                        while (running && (line = r.readLine()) != null) {
                            handleLine(line);
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (p != null) {
                            try {
                                p.destroy();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    if (!running) break;
                    try {
                        Thread.sleep(3000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "side-launcher-logtail");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        running = false;
        Thread t = thread;
        if (t != null) {
            t.interrupt();
        }
    }

    void handleLine(String line) {
        if (line == null || line.isEmpty()) return;

        // 1. Split-screen visibility signal
        if (line.contains(MARK_SPLIT)) {
            Boolean show = parseIsShow(line);
            if (show != null) {
                lastSplitLogLine = line.length() > 140 ? line.substring(0, 140) : line;
                lastSplitEventMs = System.currentTimeMillis();
                Boolean prev = lastSplitVisible;
                lastSplitVisible = show;
                if (prev == null || prev.booleanValue() != show.booleanValue()) {
                    if (listener != null) {
                        listener.onSplitVisibilityChanged(show.booleanValue());
                    }
                }
            }
            return;
        }

        // 1a. CarPlay resolution (1920 = full screen, split off)
        int cpW = parseCarPlayWidth(line);
        if (cpW >= 0) {
            if (listener != null) listener.onCarPlayWidth(cpW);
            return;
        }

        // 1b. Rear camera status change from RightScreenHome (instant push before next Binder poll)
        if (line.contains(MARK_REAR_VIEW)) {
            Boolean rearOn = parseRearViewOn(line);
            if (rearOn != null) {
                Boolean prev = lastRearViewOn;
                lastRearViewOn = rearOn;
                if (prev == null || prev.booleanValue() != rearOn.booleanValue()) {
                    if (listener != null) {
                        listener.onRearViewChanged(rearOn.booleanValue());
                    }
                }
            }
            return;
        }

        // 2. Drive mode knob frame
        int dmIdx = line.indexOf(MARK_DRIVE);
        if (dmIdx >= 0) {
            int code = parseThirdHexByte(line.substring(dmIdx + MARK_DRIVE.length()));
            if (code > 0) {
                lastDriveModeCode = code;
                String name = driveModeName(code);
                if (name != null && listener != null) {
                    listener.onDriveModeChanged(code, name);
                }
            }
            return;
        }

        // 3. Supplemental HEV log lines from SplitScreenViewHev
        if (line.contains("SplitScreenViewHev")) {
            int mIdx = line.indexOf(MARK_HEV_MODE);
            if (mIdx >= 0) {
                int val = parseLeadingInt(line.substring(mIdx + MARK_HEV_MODE.length()));
                if (val >= 0 && val <= 15) {
                    lastLogHevMode = val;
                }
            }
            int bIdx = line.indexOf(MARK_HEV_BAT);
            if (bIdx >= 0) {
                int val = parseLeadingInt(line.substring(bIdx + MARK_HEV_BAT.length()));
                if (val >= 0 && val <= 16) {
                    lastLogHevBattery = val;
                }
            }
            return;
        }

        // 4. Bluetooth AVRCP BIP cover art ("onGetImageRsp(... filePath=/mnt/bt_cover_art/0/N.jpg, Status=4)")
        if (line.contains("onGetImageRsp(") && line.contains("filePath=")) {
            String src = parseBtArtFilePath(line);
            if (src != null) {
                String copied = copyArtFileToTmp(src, "side-launcher-btart", btArtPath);
                if (copied != null) {
                    btArtPath = copied;
                    btArtAtMs = SystemClock.elapsedRealtime();
                }
            }
            return;
        }
        int osdIdx = line.indexOf("entered OSD change");
        if (osdIdx >= 0) {
            int ti = line.indexOf(" title ", osdIdx);
            String title = ti >= 0 ? line.substring(ti + 7).trim() : "";
            if (!title.equals(btLastTitle)) {
                btLastTitle = title;
                btTrackChangedAtMs = SystemClock.elapsedRealtime();
            }
        }
    }

    static Boolean parseIsShow(String line) {
        String low = line.toLowerCase(Locale.US);
        int idx = low.indexOf("isshow");
        if (idx < 0) return null;
        String tail = low.substring(idx + 6).trim();
        if (tail.startsWith("=")) {
            tail = tail.substring(1).trim();
        }
        if (tail.startsWith("true") || tail.startsWith("1")) return Boolean.TRUE;
        if (tail.startsWith("false") || tail.startsWith("0")) return Boolean.FALSE;
        return null;
    }

    static Boolean parseRearViewOn(String line) {
        if (line == null) return null;
        String low = line.toLowerCase(Locale.US);
        int idx = low.indexOf("onrearviewstatuschanged");
        if (idx < 0) return null;
        String rest = low.substring(idx + "onrearviewstatuschanged".length());
        int onIdx = rest.indexOf("on =");
        if (onIdx < 0) onIdx = rest.indexOf("on=");
        if (onIdx >= 0) {
            int eq = rest.indexOf('=', onIdx);
            if (eq >= 0) {
                String tail = rest.substring(eq + 1).trim();
                if (tail.startsWith("true") || tail.startsWith("1")) return Boolean.TRUE;
                if (tail.startsWith("false") || tail.startsWith("0")) return Boolean.FALSE;
            }
        }
        int drvIdx = rest.indexOf("driving view has changed");
        if (drvIdx >= 0) {
            int eq = rest.indexOf('=', drvIdx);
            if (eq >= 0) {
                String tail = rest.substring(eq + 1).trim();
                if (tail.startsWith("true") || tail.startsWith("1")) return Boolean.TRUE;
                if (tail.startsWith("false") || tail.startsWith("0")) return Boolean.FALSE;
            }
        }
        return null;
    }

    static int parseCarPlayWidth(String line) {
        if (line == null) return -1;
        int idx = line.indexOf(MARK_CP_WIDTH);
        if (idx < 0) return -1;
        return parseLeadingInt(line.substring(idx + MARK_CP_WIDTH.length()));
    }

    static int parseThirdHexByte(String bytes) {
        String[] parts = bytes.trim().split("\\s+");
        if (parts.length < 3) return -1;
        try {
            String b = parts[2];
            if (b.startsWith("0x") || b.startsWith("0X")) b = b.substring(2);
            return Integer.parseInt(b, 16);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static int parseLeadingInt(String s) {
        if (s == null) return -1;
        int i = 0;
        int len = s.length();
        while (i < len && s.charAt(i) == ' ') i++;
        int start = i;
        while (i < len && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
        if (i == start) return -1;
        try {
            return Integer.parseInt(s.substring(start, i));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static String driveModeName(int code) {
        switch (code) {
            case 1: return "NORMAL";
            case 2: return "ECO";
            case 3: return "SPORT";
            case 5: return "SMART";
            default: return null;
        }
    }

    Boolean lastSplitVisible() {
        return lastSplitVisible;
    }

    Boolean lastRearViewOn() {
        return lastRearViewOn;
    }

    long lastSplitEventMs() {
        return lastSplitEventMs;
    }

    void resetDriveMode() {
        lastDriveModeCode = -1;
    }

    int lastDriveModeCode() {
        return lastDriveModeCode;
    }

    int lastLogHevMode() {
        return lastLogHevMode;
    }

    int lastLogHevBattery() {
        return lastLogHevBattery;
    }

    String lastSplitLogLine() {
        return lastSplitLogLine;
    }

    String currentBtArtPath() {
        String p = btArtPath;
        if (p == null) return null;
        long now = SystemClock.elapsedRealtime();
        if (btTrackChangedAtMs > btArtAtMs && (now - btTrackChangedAtMs) > BT_NO_ART_CLEAR_MS) {
            return null;
        }
        return p;
    }

    static String parseBtArtFilePath(String line) {
        if (line == null) return null;
        int a = line.indexOf("filePath=");
        if (a < 0) return null;
        a += "filePath=".length();
        int b = line.indexOf(',', a);
        if (b < 0) b = line.indexOf(')', a);
        if (b < 0) b = line.length();
        String path = line.substring(a, b).trim();
        return path.startsWith("/") ? path : null;
    }

    /** Copies a root-readable cover art image to world-readable /data/local/tmp (0644) for the overlay app. */
    static synchronized String copyArtFileToTmp(String srcPath, String prefix, String prevPath) {
        if (srcPath == null) return null;
        String clean = srcPath.trim();
        if (clean.startsWith("file://")) clean = clean.substring(7);
        if (!clean.startsWith("/") || clean.contains("..")) return null;
        boolean allowedRoot = clean.startsWith("/mnt/")
                || clean.startsWith("/data/")
                || clean.startsWith("/cache/")
                || clean.startsWith("/tmp/")
                || clean.startsWith("/storage/");
        if (!allowedRoot) return null;
        File in = new File(clean);
        if (!in.isFile() || in.length() <= 0L || in.length() > 4_000_000L) return null;
        long seq = ++artCopySeq;
        String safePrefix = (prefix == null || prefix.isEmpty()) ? "side-launcher-art" : prefix;
        File out = new File(ART_TMP_DIR, safePrefix + "-" + seq + ".jpg");
        FileInputStream fi = null;
        FileOutputStream fo = null;
        try {
            fi = new FileInputStream(in);
            fo = new FileOutputStream(out);
            byte[] buf = new byte[16384];
            int n;
            while ((n = fi.read(buf)) > 0) {
                fo.write(buf, 0, n);
            }
            fo.close();
            fo = null;
            out.setReadable(true, false);
            String res = out.getAbsolutePath();
            String oldToDelete = prevPath != null ? prevPath : lastCopiedAnyArtPath;
            if (prevPath == null) lastCopiedAnyArtPath = res;
            if (oldToDelete != null && !oldToDelete.equals(res) && oldToDelete.startsWith(ART_TMP_DIR + "/")) {
                try {
                    new File(oldToDelete).delete();
                } catch (Throwable ignored) {
                }
            }
            return res;
        } catch (Throwable t) {
            try {
                out.delete();
            } catch (Throwable ignored) {
            }
            return null;
        } finally {
            try {
                if (fi != null) fi.close();
            } catch (Throwable ignored) {
            }
            try {
                if (fo != null) fo.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
