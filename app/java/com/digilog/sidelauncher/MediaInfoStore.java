package com.digilog.sidelauncher;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Standalone Gen5W media metadata & album art store (zero HMG-API dependency).
 * Listens directly to stock Gen5W widget broadcasts:
 *   - Android Auto (GPM): com.hkmc.gpmaudio.widgetupdate
 *   - Apple CarPlay (DiPO): com.hkmc.dipoaudio.widgetupdate
 *   - Bluetooth Audio: com.hkmc.audio.btaudio.widgetupdate (+ AVRCP BIP bt.art from daemon)
 *   - USB Music: com.hkmc.audio.usb.widgetupdate
 *   - FM/AM/DAB Radio: com.hkmc.radio.widgetupdate / com.hkmc.radio.dab.widgetupdate
 *
 * Extracts album art across ALL phone projection and media formats:
 *   1) byte[] extras (artwork_raw_image or any image byte[] >= 64 bytes)
 *   2) Bitmap extras (any Bitmap parcelable)
 *   3) Uri / file path extras (content://, file://, /mnt/..., /data/... with root COPY_ART fallback)
 *   4) Daemon-mirrored Bluetooth AVRCP BIP cover art (bt.art)
 */
final class MediaInfoStore {
    private static final String TAG = "SideLauncherMedia";

    static final String ACTION_BT = "com.hkmc.audio.btaudio.widgetupdate";
    static final String ACTION_USB = "com.hkmc.audio.usb.widgetupdate";
    static final String ACTION_RADIO = "com.hkmc.radio.widgetupdate";
    static final String ACTION_DAB = "com.hkmc.radio.dab.widgetupdate";
    static final String ACTION_AA = "com.hkmc.gpmaudio.widgetupdate";
    static final String ACTION_CARPLAY = "com.hkmc.dipoaudio.widgetupdate";
    static final String ACTION_REQUEST_WIDGET = "com.hkmc.request.widgetupdate";

    // CarPlay (DiPO) play/pause toggle binder (sendCommand(3, 0) ONLY — safe stock split widget toggle)
    private static final String DIPO_REMOTE_ACTION = "android.intent.action.REMOTE_CARPLAY_SERVICE";
    private static final String DIPO_PKG = "com.daudio.app.dipo";
    private static final int DIPO_CMD_PLAY_PAUSE = 3;

    private static final long SOURCE_STALE_MS = 4500L;
    private static final long TRACK_ART_GRACE_MS = 2800L;
    private static final long REFRESH_THROTTLE_MS = 6000L;
    private static final int MAX_ART_PX = 720;

    static final String CHOICE_PROJECTION = "projection";
    static final String CHOICE_BT = "bt";
    static final String CHOICE_RADIO = "radio";
    static final String CHOICE_USB = "usb";

    interface Listener {
        void onMediaUpdated(Snapshot snapshot);
    }

    static final class Snapshot {
        final String source;     // "aa" | "carplay" | "bt" | "usb" | "radio" | ""
        final String title;
        final String artist;
        final String album;
        final String station;
        final String freq;
        final boolean playing;
        final boolean muted;
        final long posSec;
        final long durSec;
        final long posUpdatedAtMs;
        final int progressPermille; // 0..1000
        final Bitmap artwork;
        final int artVersion;
        final String artSourceTag;
        final String diagSummary;

        Snapshot(String source, String title, String artist, String album, String station, String freq,
                 boolean playing, boolean muted, long posSec, long durSec, long posUpdatedAtMs, int progressPermille,
                 Bitmap artwork, int artVersion, String artSourceTag, String diagSummary) {
            this.source = source == null ? "" : source;
            this.title = title == null ? "" : title;
            this.artist = artist == null ? "" : artist;
            this.album = album == null ? "" : album;
            this.station = station == null ? "" : station;
            this.freq = freq == null ? "" : freq;
            this.playing = playing;
            this.muted = muted;
            this.posSec = posSec;
            this.durSec = durSec;
            this.posUpdatedAtMs = posUpdatedAtMs;
            this.progressPermille = progressPermille;
            this.artwork = artwork;
            this.artVersion = artVersion;
            this.artSourceTag = artSourceTag == null ? "" : artSourceTag;
            this.diagSummary = diagSummary == null ? "" : diagSummary;
        }

        boolean isRadio() {
            return "radio".equals(source);
        }

        boolean isProjection() {
            return "aa".equals(source) || "carplay".equals(source);
        }

        boolean isIdle() {
            return source.isEmpty();
        }
    }

    private static final class SourceCache {
        String title = "";
        String artist = "";
        String album = "";
        String station = "";
        String freq = "";
        boolean playing = false;
        boolean radioSoundOff = false;
        long posSec = -1L;
        long durSec = -1L;
        long posUpdatedAtMs = 0L;
        int progressPermille = 0;
        Bitmap artwork = null;
        String artSourceTag = "none";
    }

    private static final Object LOCK = new Object();
    private static final Map<String, Long> LAST_SEEN_MS = new LinkedHashMap<String, Long>();
    private static final Map<String, SourceCache> SOURCE_CACHE = new LinkedHashMap<String, SourceCache>();
    private static final ExecutorService ART_POOL = Executors.newSingleThreadExecutor();

    // Default to Phone Projection ("aa", switching to "carplay" when CarPlay is foreground)
    private static String curSource = "aa";
    private static boolean manualPinned = false;
    private static String curTitle = "";
    private static String curArtist = "";
    private static String curAlbum = "";
    private static String curStation = "";
    private static String curFreq = "";
    private static boolean curPlaying = false;
    private static boolean curAudioMuted = false;
    private static boolean curRadioSoundOff = false;
    private static long curPosSec = -1L;
    private static long curDurSec = -1L;
    private static long curPosUpdatedAtMs = 0L;
    private static int curProgressPermille = 0;

    private static Bitmap curArtwork = null;
    private static int curArtVersion = 0;
    private static String curArtSourceTag = "none";
    private static long lastArtSetMs = 0L;
    private static long lastTrackChangeMs = 0L;
    private static String lastBtArtPath = "";
    private static String lastRequestedRootArtPath = "";
    private static String lastDiagSummary = "default:aa";
    private static long lastRefreshMs = 0L;

    private static volatile Listener activeListener;
    private static volatile Context appCtx;
    private static volatile BroadcastReceiver registeredReceiver;

    // CarPlay IRemoteCarPlayService state
    private static volatile Object dipoRemote;
    private static volatile boolean dipoBinding;
    private static volatile boolean dipoPendingToggle;

    private static final ServiceConnection DIPO_CONN = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            try {
                Class<?> stub = Class.forName("com.hkmc.remote.media.IRemoteCarPlayService$Stub");
                dipoRemote = stub.getMethod("asInterface", IBinder.class).invoke(null, service);
            } catch (Throwable t) {
                dipoRemote = null;
            }
            dipoBinding = false;
            if (dipoPendingToggle) {
                dipoPendingToggle = false;
                sendCarPlayPlayPause();
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            dipoRemote = null;
            dipoBinding = false;
        }
    };

    private MediaInfoStore() {
    }

    static synchronized void register(Context context) {
        if (context == null) return;
        appCtx = context.getApplicationContext();
        if (registeredReceiver != null) return;
        IntentFilter f = new IntentFilter();
        f.addAction(ACTION_BT);
        f.addAction(ACTION_USB);
        f.addAction(ACTION_RADIO);
        f.addAction(ACTION_DAB);
        f.addAction(ACTION_AA);
        f.addAction(ACTION_CARPLAY);
        registeredReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                try {
                    handleBroadcast(ctx, intent);
                } catch (Throwable t) {
                    Log.w(TAG, "media broadcast error: " + t);
                }
            }
        };
        try {
            appCtx.registerReceiver(registeredReceiver, f);
        } catch (Throwable t) {
            registeredReceiver = null;
            Log.w(TAG, "registerReceiver failed: " + t);
        }
    }

    static synchronized void unregister() {
        if (appCtx != null && registeredReceiver != null) {
            try {
                appCtx.unregisterReceiver(registeredReceiver);
            } catch (Throwable ignored) {
            }
        }
        registeredReceiver = null;
    }

    static void setListener(Listener listener) {
        activeListener = listener;
        if (listener != null) {
            listener.onMediaUpdated(snapshot());
        }
    }

    static void requestRefresh(Context context, boolean force) {
        Context c = context != null ? context.getApplicationContext() : appCtx;
        if (c == null) return;
        long now = SystemClock.elapsedRealtime();
        if (!force && lastRefreshMs != 0L && (now - lastRefreshMs) < REFRESH_THROTTLE_MS) {
            return;
        }
        lastRefreshMs = now;
        try {
            c.sendBroadcast(new Intent(ACTION_REQUEST_WIDGET));
        } catch (Throwable ignored) {
        }
    }

    /** Called by SideWidgetService on daemon telemetry updates for bt.art and audio.muted. */
    static void updateFromDaemonTelemetry(Map<String, String> values) {
        if (values == null) return;
        boolean changed = false;
        String muteVal = values.get("audio.muted");
        boolean muted = "1".equals(muteVal);
        String btArt = values.get("bt.art");
        if (btArt == null) btArt = "";

        synchronized (LOCK) {
            if (muteVal != null && muted != curAudioMuted) {
                curAudioMuted = muted;
                changed = true;
            }
            if ("bt".equals(curSource)) {
                if (btArt.isEmpty() && !lastBtArtPath.isEmpty()) {
                    lastBtArtPath = "";
                    if ("bt.art".equals(curArtSourceTag)) {
                        curArtwork = null;
                        curArtVersion++;
                        curArtSourceTag = "none";
                        changed = true;
                    }
                } else if (!btArt.isEmpty() && !btArt.equals(lastBtArtPath)) {
                    lastBtArtPath = btArt;
                    final String pathCopy = btArt;
                    ART_POOL.execute(new Runnable() {
                        @Override
                        public void run() {
                            Bitmap bmp = decodeFileBounded(pathCopy);
                            if (bmp != null) {
                                applyDecodedArt("bt", bmp, "bt.art");
                            }
                        }
                    });
                }
            }
            // Drop stale art if track changed and no replacement art arrived within grace window
            if (curArtwork != null && lastTrackChangeMs > lastArtSetMs
                    && (SystemClock.elapsedRealtime() - lastTrackChangeMs) > TRACK_ART_GRACE_MS) {
                curArtwork = null;
                curArtVersion++;
                curArtSourceTag = "none";
                changed = true;
            }
        }
        if (changed) {
            notifyListener();
        }
    }

    /** CarPlay play/pause via DiPO IRemoteCarPlayService.sendCommand(3, 0); returns true if handled. */
    static boolean tryHandleCarPlayPlayPause() {
        synchronized (LOCK) {
            if (!"carplay".equals(curSource)) return false;
        }
        if (dipoRemote != null) {
            sendCarPlayPlayPause();
            return true;
        }
        dipoPendingToggle = true;
        ensureCarPlayBound();
        if (!dipoBinding) {
            dipoPendingToggle = false;
            return false;
        }
        return true;
    }

    private static void ensureCarPlayBound() {
        if (dipoRemote != null || dipoBinding) return;
        Context c = appCtx;
        if (c == null) return;
        try {
            Intent i = new Intent(DIPO_REMOTE_ACTION).setPackage(DIPO_PKG);
            dipoBinding = c.bindService(i, DIPO_CONN, Context.BIND_AUTO_CREATE);
        } catch (Throwable t) {
            dipoBinding = false;
        }
    }

    private static void sendCarPlayPlayPause() {
        final Object r = dipoRemote;
        if (r == null) return;
        ART_POOL.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    r.getClass().getMethod("sendCommand", int.class, int.class)
                            .invoke(r, Integer.valueOf(DIPO_CMD_PLAY_PAUSE), Integer.valueOf(0));
                    synchronized (LOCK) {
                        if ("carplay".equals(curSource)) {
                            curPlaying = !curPlaying;
                        }
                    }
                    notifyListener();
                } catch (Throwable t) {
                    dipoRemote = null;
                }
            }
        });
    }

    static Snapshot snapshot() {
        synchronized (LOCK) {
            boolean muted = curAudioMuted || ("radio".equals(curSource) && curRadioSoundOff);
            boolean playing = "radio".equals(curSource) ? !muted : (curPlaying && !curAudioMuted);
            return new Snapshot(
                    curSource, curTitle, curArtist, curAlbum, curStation, curFreq,
                    playing, muted, curPosSec, curDurSec, curPosUpdatedAtMs, curProgressPermille,
                    curArtwork, curArtVersion, curArtSourceTag, lastDiagSummary
            );
        }
    }

    static String getDiagSummary() {
        synchronized (LOCK) {
            return lastDiagSummary;
        }
    }

    private static void notifyListener() {
        Listener l = activeListener;
        if (l != null) {
            l.onMediaUpdated(snapshot());
        }
    }

    /** Pure source-takeover policy (host unit-tested): idle BT/USB/Radio must never hijack Phone Projection or manual choice. */
    static boolean shouldTakeOverSource(String curSrc, String incomingSrc, boolean incomingPlaying,
                                        boolean curPlay, boolean curStale, boolean pinned) {
        if (incomingSrc == null || incomingSrc.isEmpty()) return false;
        if (incomingSrc.equals(curSrc)) return true;
        if (curSrc == null || curSrc.isEmpty()) return true;
        if (incomingPlaying) return true;
        boolean curProj = "aa".equals(curSrc) || "carplay".equals(curSrc);
        boolean incProj = "aa".equals(incomingSrc) || "carplay".equals(incomingSrc);
        // Never allow non-playing BT/USB/Radio to overwrite default/active Phone Projection or a manual selection
        if (pinned || curProj) {
            return curProj && incProj && !curPlay;
        }
        return !curPlay && curStale && incProj;
    }

    /** Manually switches 4P media source from the top source picker ("projection" | "bt" | "radio" | "usb"). */
    static void selectSource(String choice, boolean carPlayFg) {
        String target;
        if (CHOICE_PROJECTION.equals(choice)) {
            target = carPlayFg ? "carplay" : "aa";
        } else if ("aa".equals(choice) || "carplay".equals(choice)
                || CHOICE_BT.equals(choice) || CHOICE_RADIO.equals(choice) || CHOICE_USB.equals(choice)) {
            target = choice;
        } else {
            return;
        }
        if ("carplay".equals(target)) {
            ensureCarPlayBound();
        }
        synchronized (LOCK) {
            saveCurrentToCacheLocked();
            manualPinned = true;
            if (!target.equals(curSource)) {
                curSource = target;
                loadFromCacheLocked(target);
                lastBtArtPath = "";
                lastRequestedRootArtPath = "";
                lastDiagSummary = "manual:" + target;
            }
        }
        notifyListener();
    }

    /** Keeps default/idle Phone Projection aligned with whether CarPlay or Android Auto is foreground. */
    static void syncProjectionForeground(boolean carPlayFg) {
        String want = carPlayFg ? "carplay" : "aa";
        boolean changed = false;
        synchronized (LOCK) {
            if (("aa".equals(curSource) || "carplay".equals(curSource))
                    && !want.equals(curSource) && !curPlaying) {
                saveCurrentToCacheLocked();
                curSource = want;
                loadFromCacheLocked(want);
                changed = true;
            }
        }
        if (changed) {
            if ("carplay".equals(want)) {
                ensureCarPlayBound();
            }
            notifyListener();
        }
    }

    private static void saveCurrentToCacheLocked() {
        if (curSource == null || curSource.isEmpty()) return;
        SourceCache c = SOURCE_CACHE.get(curSource);
        if (c == null) {
            c = new SourceCache();
            SOURCE_CACHE.put(curSource, c);
        }
        c.title = curTitle;
        c.artist = curArtist;
        c.album = curAlbum;
        c.station = curStation;
        c.freq = curFreq;
        c.playing = curPlaying;
        c.radioSoundOff = curRadioSoundOff;
        c.posSec = curPosSec;
        c.durSec = curDurSec;
        c.posUpdatedAtMs = curPosUpdatedAtMs;
        c.progressPermille = curProgressPermille;
        c.artwork = curArtwork;
        c.artSourceTag = curArtSourceTag;
    }

    private static void loadFromCacheLocked(String source) {
        SourceCache c = SOURCE_CACHE.get(source);
        if (c != null) {
            curTitle = c.title;
            curArtist = c.artist;
            curAlbum = c.album;
            curStation = c.station;
            curFreq = c.freq;
            curPlaying = c.playing;
            curRadioSoundOff = c.radioSoundOff;
            curPosSec = c.posSec;
            curDurSec = c.durSec;
            curPosUpdatedAtMs = c.posUpdatedAtMs;
            curProgressPermille = c.progressPermille;
            curArtwork = (c.artwork != null && !c.artwork.isRecycled()) ? c.artwork : null;
            curArtSourceTag = curArtwork != null ? c.artSourceTag : "none";
        } else {
            curTitle = "";
            curArtist = "";
            curAlbum = "";
            curStation = "";
            curFreq = "";
            curPlaying = false;
            curRadioSoundOff = false;
            curPosSec = -1L;
            curDurSec = -1L;
            curPosUpdatedAtMs = 0L;
            curProgressPermille = 0;
            curArtwork = null;
            curArtSourceTag = "none";
        }
        curArtVersion++;
    }

    private static void applyDecodedArt(String expectedSource, Bitmap bmp, String tag) {
        if (bmp == null) return;
        boolean updated = false;
        synchronized (LOCK) {
            SourceCache c = SOURCE_CACHE.get(expectedSource);
            if (c == null) {
                c = new SourceCache();
                SOURCE_CACHE.put(expectedSource, c);
            }
            c.artwork = bmp;
            c.artSourceTag = tag;
            if (expectedSource.equals(curSource)) {
                curArtwork = bmp;
                curArtVersion++;
                curArtSourceTag = tag;
                lastArtSetMs = SystemClock.elapsedRealtime();
                updated = true;
            }
        }
        if (updated) {
            notifyListener();
        }
    }

    private static void handleBroadcast(final Context ctx, Intent intent) {
        if (intent == null) return;
        final String action = intent.getAction();
        final String source = sourceOfAction(action);
        if (source == null) return;
        Bundle extras = intent.getExtras();
        if (extras == null) return;

        if ("carplay".equals(source)) {
            ensureCarPlayBound();
        }

        // 1. Inspect ALL extras: simple values + image payloads (byte[] / Bitmap / Uri / file path)
        Map<String, String> simple = new LinkedHashMap<String, String>();
        byte[] artBytes = null;
        String artBytesKey = null;
        Bitmap artBitmap = null;
        String artBitmapKey = null;
        String artPathOrUri = null;
        String artPathKey = null;
        boolean explicitEmptyArt = false;

        StringBuilder keyDiag = new StringBuilder();
        int keyCount = 0;
        for (String key : extras.keySet()) {
            Object val = extras.get(key);
            if (keyCount < 14) {
                if (keyCount > 0) keyDiag.append(',');
                keyDiag.append(key).append(':').append(describeValueType(val));
            }
            keyCount++;

            if (val instanceof byte[]) {
                byte[] b = (byte[]) val;
                if (b.length >= 64) {
                    if (artBytes == null || "artwork_raw_image".equals(key)) {
                        artBytes = b;
                        artBytesKey = key;
                    }
                } else if ("artwork_raw_image".equals(key)) {
                    explicitEmptyArt = true;
                }
            } else if (val instanceof Bitmap) {
                Bitmap bm = (Bitmap) val;
                if (!bm.isRecycled() && bm.getWidth() > 0 && bm.getHeight() > 0) {
                    artBitmap = bm;
                    artBitmapKey = key;
                }
            } else if (val instanceof Uri) {
                String u = val.toString();
                if (!u.isEmpty() && artPathOrUri == null) {
                    artPathOrUri = u;
                    artPathKey = key;
                }
            } else if (val instanceof CharSequence || val instanceof Number || val instanceof Boolean || val instanceof Character) {
                String s = String.valueOf(val).trim();
                if (s.length() > 180) s = s.substring(0, 180);
                simple.put(key, s);
                if (artPathOrUri == null && looksLikeImagePath(key, s)) {
                    artPathOrUri = s;
                    artPathKey = key;
                }
            }
        }

        // 2. Decide source takeover & update metadata (preserving partial updates on AA & CarPlay!)
        long now = SystemClock.elapsedRealtime();
        boolean isProjection = "aa".equals(source) || "carplay".equals(source);
        String rawPlay = firstNonEmpty(simple, "playstate", "play_state", "play", "status");
        int playInt = parseIntSafe(rawPlay, Integer.MIN_VALUE);
        boolean validMediaFalse = "false".equalsIgnoreCase(simple.get("valid_media"))
                || "0".equals(simple.get("valid_media"));

        boolean trackChanged = false;
        boolean sourceChanged = false;

        synchronized (LOCK) {
            LAST_SEEN_MS.put(source, Long.valueOf(now));
            if (!curSource.isEmpty() && !source.equals(curSource)) {
                boolean incomingPlaying = isTruthyPlayState(rawPlay);
                boolean curKeepFresh = ("carplay".equals(curSource) || "aa".equals(curSource)) && curPlaying;
                Long lastCur = LAST_SEEN_MS.get(curSource);
                boolean curStale = !curKeepFresh && (lastCur == null || (now - lastCur.longValue()) > SOURCE_STALE_MS);
                boolean takeOver = shouldTakeOverSource(curSource, source, incomingPlaying, curPlaying, curStale, manualPinned);
                if (!takeOver) {
                    return;
                }
                saveCurrentToCacheLocked();
                if (incomingPlaying) {
                    manualPinned = false;
                }
                sourceChanged = true;
                curSource = source;
                loadFromCacheLocked(source);
                lastBtArtPath = "";
                lastRequestedRootArtPath = "";
            } else if (curSource.isEmpty()) {
                sourceChanged = true;
                curSource = source;
            }

            if (validMediaFalse && isProjection) {
                curPlaying = false;
                curArtwork = null;
                curArtVersion++;
                curArtSourceTag = "none";
            } else {
                // Play state: ignore negative sentinel (-1 = unchanged in DiPO/GPM partial updates)
                if (rawPlay != null) {
                    if (playInt == Integer.MIN_VALUE || playInt >= 0) {
                        curPlaying = isTruthyPlayState(rawPlay);
                    }
                }
            }

            if ("radio".equals(source)) {
                String st = firstNonEmpty(simple, "broad_name", "channel_name", "station_name", "ps_name", "dab_ps_name", "mb_channel_name");
                String fr = firstNonEmpty(simple, "frq_total", "frequency", "freq", "frq", "channel_no");
                String preset = firstNonEmpty(simple, "preset_num", "preset");
                if (st != null) curStation = st;
                if (fr != null) curFreq = fr;
                curTitle = !curStation.isEmpty() ? curStation : curFreq;
                curArtist = !curFreq.isEmpty() ? curFreq : "";
                curAlbum = (preset != null && !preset.isEmpty() && !"0".equals(preset)) ? ("Preset " + preset) : "";
                curRadioSoundOff = isTruthyPlayState(simple.get("radio_sound_off"));
                curPosSec = -1L;
                curDurSec = -1L;
                curProgressPermille = 0;
            } else {
                String newTitle = firstNonEmpty(simple, "filename", "title_name", "title", "song_title", "song_name", "track_name");
                String newArtist = firstNonEmpty(simple, "artist_name", "artist");
                String newAlbum = firstNonEmpty(simple, "album_name", "album");
                if (newTitle != null) {
                    if (!curTitle.isEmpty() && !newTitle.equals(curTitle)) {
                        trackChanged = true;
                        lastTrackChangeMs = now;
                    }
                    curTitle = newTitle;
                }
                if (newArtist != null) {
                    curArtist = newArtist;
                } else if (trackChanged) {
                    curArtist = "";
                }
                if (newAlbum != null) {
                    curAlbum = newAlbum;
                } else if (trackChanged) {
                    curAlbum = "";
                }

                if (trackChanged || sourceChanged) {
                    curPosSec = -1L;
                    curDurSec = -1L;
                    curPosUpdatedAtMs = now;
                    curProgressPermille = 0;
                }

                String rawPosStr = firstNonEmpty(simple,
                        "audio_current_time", "current_time", "cur_time", "curr_time",
                        "play_time", "elapsed_time", "position", "progress", "playing_time");
                String rawDurStr = firstNonEmpty(simple,
                        "audio_total_time", "total_time", "total_play_time", "max_time",
                        "duration", "track_duration", "end_time", "total_duration");

                long parsedDur = parseTimeToSeconds(rawDurStr, -1L);
                if (parsedDur > 0L) {
                    curDurSec = parsedDur;
                }
                long parsedPos = parseTimeToSeconds(rawPosStr, curDurSec);
                if (parsedPos >= 0L) {
                    curPosSec = (curDurSec > 0L && parsedPos > curDurSec) ? curDurSec : parsedPos;
                    curPosUpdatedAtMs = now;
                } else if (parsedDur > 0L && curPosSec < 0L) {
                    curPosSec = 0L;
                    curPosUpdatedAtMs = now;
                }
                if (curDurSec > 0L && curPosSec >= 0L) {
                    curProgressPermille = computeProgressPermille(curPosSec, curDurSec);
                } else {
                    curProgressPermille = 0;
                }
            }

            if (explicitEmptyArt && artBytes == null && artBitmap == null && artPathOrUri == null) {
                curArtwork = null;
                curArtVersion++;
                curArtSourceTag = "none";
            }

            String artDesc = artBytes != null ? ("byte[" + artBytes.length + "]@" + artBytesKey)
                    : (artBitmap != null ? ("bmp@" + artBitmapKey)
                    : (artPathOrUri != null ? ("path@" + artPathKey) : curArtSourceTag));
            lastDiagSummary = source + " play=" + (curPlaying ? 1 : 0)
                    + " t=" + curPosSec + "/" + curDurSec
                    + " art=" + artDesc
                    + " [" + keyDiag.toString() + "]";
            saveCurrentToCacheLocked();
        }

        // 3. Decode artwork off the main/receiver thread when heavy (or copy Bitmap synchronously)
        if (artBitmap != null) {
            final Bitmap scaled = scaleDownCopy(artBitmap);
            if (scaled != null) {
                applyDecodedArt(source, scaled, "bmp:" + artBitmapKey);
            }
        } else if (artBytes != null) {
            final byte[] copy = artBytes;
            final String tag = "bytes:" + artBytesKey;
            ART_POOL.execute(new Runnable() {
                @Override
                public void run() {
                    Bitmap bmp = decodeBytesBounded(copy);
                    if (bmp != null) {
                        applyDecodedArt(source, bmp, tag);
                    }
                }
            });
        } else if (artPathOrUri != null) {
            final String pathUri = artPathOrUri;
            final String tag = "path:" + artPathKey;
            final Context c = ctx != null ? ctx.getApplicationContext() : appCtx;
            ART_POOL.execute(new Runnable() {
                @Override
                public void run() {
                    Bitmap bmp = loadFromPathOrUri(c, pathUri);
                    if (bmp != null) {
                        applyDecodedArt(source, bmp, tag);
                    }
                }
            });
        }

        notifyListener();
    }

    private static Bitmap loadFromPathOrUri(Context ctx, String pathOrUri) {
        if (pathOrUri == null || pathOrUri.isEmpty()) return null;
        if (pathOrUri.startsWith("content://") && ctx != null) {
            InputStream is = null;
            try {
                is = ctx.getContentResolver().openInputStream(Uri.parse(pathOrUri));
                if (is != null) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    int total = 0;
                    while ((n = is.read(buf)) > 0 && total < 4_000_000) {
                        bos.write(buf, 0, n);
                        total += n;
                    }
                    return decodeBytesBounded(bos.toByteArray());
                }
            } catch (Throwable ignored) {
            } finally {
                try {
                    if (is != null) is.close();
                } catch (Throwable ignored) {
                }
            }
            return null;
        }
        String clean = pathOrUri.startsWith("file://") ? pathOrUri.substring(7) : pathOrUri;
        Bitmap direct = decodeFileBounded(clean);
        if (direct != null) return direct;

        // File may belong to root/system UID (e.g. /data/data/com.daudio.app.gpm/...): ask root daemon to mirror it!
        if (clean.startsWith("/") && !clean.equals(lastRequestedRootArtPath)) {
            lastRequestedRootArtPath = clean;
            String copied = DaemonClient.copyArt(clean);
            if (copied != null) {
                return decodeFileBounded(copied);
            }
        }
        return null;
    }

    private static Bitmap decodeBytesBounded(byte[] data) {
        if (data == null || data.length < 16) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, MAX_ART_PX);
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap decodeFileBounded(String path) {
        if (path == null || path.isEmpty()) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, MAX_ART_PX);
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(path, opts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap scaleDownCopy(Bitmap src) {
        if (src == null || src.isRecycled()) return null;
        try {
            int w = src.getWidth();
            int h = src.getHeight();
            if (w <= 0 || h <= 0) return null;
            if (w <= MAX_ART_PX && h <= MAX_ART_PX) {
                return src.copy(Bitmap.Config.ARGB_8888, false);
            }
            float ratio = Math.min((float) MAX_ART_PX / w, (float) MAX_ART_PX / h);
            int nw = Math.max(1, Math.round(w * ratio));
            int nh = Math.max(1, Math.round(h * ratio));
            return Bitmap.createScaledBitmap(src, nw, nh, true);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static int computeSampleSize(int w, int h, int maxDim) {
        int s = 1;
        while ((w / s) > maxDim * 2 || (h / s) > maxDim * 2) {
            s *= 2;
        }
        return s;
    }

    static String sourceOfAction(String action) {
        if (ACTION_BT.equals(action)) return "bt";
        if (ACTION_USB.equals(action)) return "usb";
        if (ACTION_RADIO.equals(action) || ACTION_DAB.equals(action)) return "radio";
        if (ACTION_AA.equals(action)) return "aa";
        if (ACTION_CARPLAY.equals(action)) return "carplay";
        return null;
    }

    static boolean isTruthyPlayState(String v) {
        if (v == null) return false;
        String t = v.trim();
        return "1".equals(t) || "true".equalsIgnoreCase(t)
                || "play".equalsIgnoreCase(t) || "playing".equalsIgnoreCase(t);
    }

    static boolean looksLikeImagePath(String key, String value) {
        if (value == null || value.isEmpty()) return false;
        String lowVal = value.toLowerCase(Locale.US);
        boolean isUriOrPath = lowVal.startsWith("content://")
                || lowVal.startsWith("file://")
                || lowVal.startsWith("/mnt/")
                || lowVal.startsWith("/data/")
                || lowVal.startsWith("/cache/")
                || lowVal.startsWith("/tmp/")
                || lowVal.startsWith("/storage/");
        if (!isUriOrPath) return false;
        if (lowVal.endsWith(".jpg") || lowVal.endsWith(".jpeg") || lowVal.endsWith(".png")
                || lowVal.endsWith(".webp") || lowVal.endsWith(".bmp")) {
            return true;
        }
        String lowKey = key == null ? "" : key.toLowerCase(Locale.US);
        return lowKey.contains("art") || lowKey.contains("img") || lowKey.contains("image")
                || lowKey.contains("cover") || lowKey.contains("thumb") || lowKey.contains("icon");
    }

    static int computeProgressPermille(long posSec, long durSec) {
        if (durSec <= 0L || posSec < 0L) return 0;
        long clamped = Math.min(posSec, durSec);
        return (int) Math.max(0L, Math.min(1000L, (clamped * 1000L) / durSec));
    }

    static String formatClock(long sec) {
        if (sec < 0L) return "--:--";
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        return h > 0L
                ? String.format(Locale.US, "%d:%02d:%02d", h, m, s)
                : String.format(Locale.US, "%d:%02d", m, s);
    }

    /**
     * Parses a media time field into seconds. Handles "mm:ss", "hh:mm:ss", raw seconds,
     * and raw milliseconds (> 36000 or clearly > knownDurSec * 10).
     */
    static long parseTimeToSeconds(String raw, long knownDurSec) {
        if (raw == null) return -1L;
        String t = raw.trim();
        if (t.isEmpty() || "--:--".equals(t)) return -1L;
        if (t.indexOf(':') >= 0) {
            String[] parts = t.split(":");
            try {
                if (parts.length == 2) {
                    long m = Long.parseLong(parts[0].trim());
                    long s = Long.parseLong(parts[1].trim());
                    if (m >= 0L && s >= 0L && s < 60L) return m * 60L + s;
                } else if (parts.length == 3) {
                    long h = Long.parseLong(parts[0].trim());
                    long m = Long.parseLong(parts[1].trim());
                    long s = Long.parseLong(parts[2].trim());
                    if (h >= 0L && m >= 0L && m < 60L && s >= 0L && s < 60L) {
                        return h * 3600L + m * 60L + s;
                    }
                }
            } catch (NumberFormatException ignored) {
            }
            return -1L;
        }
        long v = parseLongSafe(t);
        if (v < 0L) return -1L;
        if (v > 36000L || (knownDurSec > 0L && v > knownDurSec * 10L)) {
            return v / 1000L;
        }
        return v;
    }

    private static String describeValueType(Object val) {
        if (val == null) return "null";
        if (val instanceof byte[]) return "B[" + ((byte[]) val).length + "]";
        if (val instanceof Bitmap) {
            Bitmap b = (Bitmap) val;
            return "Bmp(" + b.getWidth() + "x" + b.getHeight() + ")";
        }
        if (val instanceof String) return "Str";
        if (val instanceof Integer) return "Int";
        if (val instanceof Long) return "Long";
        if (val instanceof Boolean) return "Bool";
        return val.getClass().getSimpleName();
    }

    private static String firstNonEmpty(Map<String, String> map, String... keys) {
        for (String k : keys) {
            String v = map.get(k);
            if (v != null && !v.isEmpty() && !"null".equalsIgnoreCase(v)) {
                return v;
            }
        }
        return null;
    }

    private static int parseIntSafe(String raw, int fallback) {
        if (raw == null || raw.isEmpty()) return fallback;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static long parseLongSafe(String raw) {
        if (raw == null || raw.isEmpty()) return -1L;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            try {
                return (long) Double.parseDouble(raw.trim());
            } catch (NumberFormatException e2) {
                return -1L;
            }
        }
    }
}
