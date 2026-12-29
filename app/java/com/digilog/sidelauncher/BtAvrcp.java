package com.digilog.sidelauncher;

import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.util.Log;

import java.lang.reflect.Method;

/**
 * Reflective Broadcom AVRCP controller bridge for Gen5W Bluetooth audio play/pause.
 * Stock Gen5W BTAudio ignores KEYCODE_MEDIA_PLAY_PAUSE; it responds to
 * BluetoothAvrcpController.sendBTAudioCommand(4 = PLAY, 5 = PAUSE).
 */
final class BtAvrcp {
    private static final String TAG = "SideLauncherBT";
    private static final String CLS = "com.broadcom.bt.avrcp.BluetoothAvrcpController";
    private static final int CMD_PLAY = 4;
    private static final int CMD_PAUSE = 5;

    private static volatile Object controller;
    private static Object listener;

    private BtAvrcp() {
    }

    static synchronized void init(Context context) {
        if (controller != null || listener != null || context == null) return;
        try {
            final Class<?> cls = Class.forName(CLS);
            listener = new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (proxy != null && cls.isInstance(proxy)) {
                        controller = proxy;
                        Log.i(TAG, "AVRCP controller connected");
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {
                    controller = null;
                }
            };
            Method getProxy = cls.getMethod("getProxy", Context.class, BluetoothProfile.ServiceListener.class);
            getProxy.invoke(null, context.getApplicationContext(), listener);
        } catch (Throwable t) {
            listener = null;
            Log.w(TAG, "AVRCP unavailable: " + t);
        }
    }

    static boolean togglePlayPause(boolean currentlyPlaying) {
        Object ctl = controller;
        if (ctl == null) return false;
        try {
            Method send = ctl.getClass().getMethod("sendBTAudioCommand", int.class, int.class);
            int cmd = currentlyPlaying ? CMD_PAUSE : CMD_PLAY;
            send.invoke(ctl, Integer.valueOf(cmd), Integer.valueOf(0));
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "AVRCP send failed: " + t);
            return false;
        }
    }

    static synchronized void release() {
        Object ctl = controller;
        controller = null;
        listener = null;
        if (ctl != null) {
            try {
                ctl.getClass().getMethod("closeProxy").invoke(ctl);
            } catch (Throwable ignored) {
            }
        }
    }
}
