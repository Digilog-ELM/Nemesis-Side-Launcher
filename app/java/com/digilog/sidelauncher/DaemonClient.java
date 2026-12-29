package com.digilog.sidelauncher;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import com.digilog.sidelauncher.ipc.SideWidgetProtocol;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Local abstract UNIX socket client talking to the root SideWidgetDaemon service.
 */
final class DaemonClient {
    static final class Reply {
        final boolean ok;
        final boolean splitVisible;
        final boolean aaForeground;
        final boolean cameraActive;
        final boolean screenOff;
        final String fgPackage;
        final String message;
        final String lastSplitLog;
        final Map<String, String> values;

        Reply(boolean ok, boolean splitVisible, boolean aaForeground, boolean cameraActive,
              boolean screenOff, String fgPackage, String message, String lastSplitLog,
              Map<String, String> values) {
            this.ok = ok;
            this.splitVisible = splitVisible;
            this.aaForeground = aaForeground;
            this.cameraActive = cameraActive;
            this.screenOff = screenOff;
            this.fgPackage = fgPackage == null ? "" : fgPackage;
            this.message = message == null ? "" : message;
            this.lastSplitLog = lastSplitLog == null ? "" : lastSplitLog;
            this.values = values != null ? values : new LinkedHashMap<String, String>();
        }
    }

    static Reply fetchStatus() {
        return request("STATUS");
    }

    static Reply fetchGauge(boolean needRpm) {
        return request(needRpm ? "GAUGE_RPM" : "GAUGE");
    }

    static Reply fetchDiagRpm() {
        return request("DIAG_RPM");
    }

    static Reply sendCommand(String cmd) {
        return request("CMD|" + cmd);
    }

    static String copyArt(String srcPath) {
        if (srcPath == null || srcPath.isEmpty()) return null;
        Reply r = request(SideWidgetProtocol.REQ_COPY_ART_PREFIX + srcPath);
        return (r.ok && r.message != null && r.message.startsWith("/")) ? r.message : null;
    }

    private static Reply request(String line) {
        LocalSocket sock = null;
        try {
            sock = new LocalSocket();
            sock.connect(new LocalSocketAddress(SideWidgetProtocol.SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT));
            sock.setSoTimeout(1800);
            OutputStream os = sock.getOutputStream();
            os.write((line + "\n").getBytes("UTF-8"));
            os.flush();
            BufferedReader r = new BufferedReader(new InputStreamReader(sock.getInputStream(), "UTF-8"));
            String raw = r.readLine();
            if (raw == null || raw.isEmpty()) {
                return new Reply(false, false, false, false, false, "", "empty reply", "", null);
            }
            JSONObject obj = new JSONObject(raw);
            Map<String, String> map = new LinkedHashMap<String, String>();
            JSONObject vals = obj.optJSONObject("values");
            if (vals != null) {
                Iterator<?> it = vals.keys();
                while (it.hasNext()) {
                    String k = String.valueOf(it.next());
                    String v = vals.optString(k, "");
                    if (!v.isEmpty()) map.put(k, v);
                }
            }
            return new Reply(
                    obj.optBoolean("ok", false),
                    obj.optBoolean("splitVisible", false),
                    obj.optBoolean("aaForeground", false),
                    obj.optBoolean("cameraActive", false),
                    obj.optBoolean("screenOff", false),
                    obj.optString("fgPackage", ""),
                    obj.optString("message", ""),
                    obj.optString("lastSplitLog", ""),
                    map
            );
        } catch (Throwable t) {
            return new Reply(false, false, false, false, false, "", String.valueOf(t.getMessage()), "", null);
        } finally {
            if (sock != null) {
                try {
                    sock.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
