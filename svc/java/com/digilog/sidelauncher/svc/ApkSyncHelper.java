package com.digilog.sidelauncher.svc;

import android.content.pm.PackageInfo;
import android.os.IBinder;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;

/**
 * Minimal root PackageManager / shell helper for syncing the mod's APK on KitKat Gen5W.
 */
final class ApkSyncHelper {
    private static final int USER_OWNER = 0;
    private Object pm;
    private Method mGetPackageInfo;

    private synchronized Object ensurePm() throws Exception {
        if (pm != null) return pm;
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder binder = (IBinder) sm.getMethod("getService", String.class).invoke(null, "package");
        if (binder == null) throw new IllegalStateException("package service unavailable");
        Class<?> stub = Class.forName("android.content.pm.IPackageManager$Stub");
        pm = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
        Class<?> ipm = Class.forName("android.content.pm.IPackageManager");
        mGetPackageInfo = ipm.getMethod("getPackageInfo", String.class, int.class, int.class);
        return pm;
    }

    PackageInfo getPackageInfo(String pkg) {
        try {
            Object obj = mGetPackageInfo != null
                    ? mGetPackageInfo.invoke(pm, pkg, 0, USER_OWNER)
                    : ensurePmAndGet(pkg);
            return obj instanceof PackageInfo ? (PackageInfo) obj : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Object ensurePmAndGet(String pkg) throws Exception {
        Object svc = ensurePm();
        return mGetPackageInfo.invoke(svc, pkg, 0, USER_OWNER);
    }

    boolean installApkReplace(File apkFile) {
        if (apkFile == null || !apkFile.isFile()) return false;
        File tmp = new File("/data/local/tmp/side-launcher-update.apk");
        String path = apkFile.getAbsolutePath();
        if (copyFile(apkFile, tmp)) {
            tmp.setReadable(true, false);
            path = tmp.getAbsolutePath();
        }
        boolean wasBootCompleted = "1".equals(getProp("sys.boot_completed"));
        try {
            // Gen5W KitKat pm install allows non-OEM signers only while sys.boot_completed=0.
            if (wasBootCompleted) {
                runQuiet(new String[] { "/system/bin/setprop", "sys.boot_completed", "0" });
            }
            String out = runCapture(new String[] { "/system/bin/pm", "install", "-r", path });
            boolean ok = out.contains("Success");
            System.out.println("[SideWidgetDaemon] pm install -r: " + out.trim());
            return ok;
        } finally {
            if (wasBootCompleted) {
                runQuiet(new String[] { "/system/bin/setprop", "sys.boot_completed", "1" });
            }
            tmp.delete();
        }
    }

    static String getProp(String key) {
        return runCapture(new String[] { "/system/bin/getprop", key }).trim();
    }

    static void runQuiet(String[] cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(cmd);
            p.waitFor();
        } catch (Throwable ignored) {
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static String runCapture(String[] cmd) {
        Process p = null;
        StringBuilder sb = new StringBuilder();
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
            }
            p.waitFor();
        } catch (Throwable t) {
            sb.append("ERR:").append(t.getMessage());
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
        return sb.toString();
    }

    private static boolean copyFile(File from, File to) {
        FileInputStream in = null;
        FileOutputStream out = null;
        try {
            in = new FileInputStream(from);
            out = new FileOutputStream(to);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
            try {
                if (out != null) out.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
