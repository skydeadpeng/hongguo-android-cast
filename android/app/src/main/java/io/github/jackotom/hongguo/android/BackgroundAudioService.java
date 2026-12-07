package io.github.jackotom.hongguo.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.List;

/** Foreground mediaPlayback service for phone screen-off / background audio listening ("息屏听剧").
 *  Provides lockscreen / notification / Bluetooth headset controls, audio focus (calls & ducking),
 *  headset-unplug auto-pause (ACTION_AUDIO_BECOMING_NOISY), CPU WakeLock, and low-latency Wi-Fi lock. */
public final class BackgroundAudioService extends Service {
    interface Controller {
        void onAudioPlay();
        void onAudioPause();
        void onAudioPrev();
        void onAudioNext();
        void onAudioSeek(long posMs);
        void onAudioStop();
        default void onAudioVolumeScale(float scale) { }
    }

    private static final int NOTIFICATION_ID = 4209;
    private static final String CHANNEL_ID = "hongguo_listen_audio";
    private static final String CHANNEL_NAME = "息屏听剧";
    private static final String ACTION_START = "io.github.jackotom.hongguo.LISTEN_START";
    private static final String ACTION_PREV = "io.github.jackotom.hongguo.LISTEN_PREV";
    private static final String ACTION_TOGGLE = "io.github.jackotom.hongguo.LISTEN_TOGGLE";
    private static final String ACTION_NEXT = "io.github.jackotom.hongguo.LISTEN_NEXT";
    private static final String ACTION_STOP = "io.github.jackotom.hongguo.LISTEN_STOP";
    private static final String CUSTOM_STOP = "io.github.jackotom.hongguo.LISTEN_CUSTOM_STOP";

    private static final Object LOCK = new Object();
    private static volatile Controller activeController;
    private static volatile boolean running;
    private static volatile String stateTitle = "红果短剧";
    private static volatile String stateSubtitle = "息屏听剧中";
    private static volatile String stateTrackKey = "";
    private static volatile boolean statePlaying;
    private static volatile long statePositionMs;
    private static volatile long stateDurationMs;
    private static volatile float stateSpeed = 1f;
    private static volatile boolean stateCanPrev;
    private static volatile boolean stateCanNext;
    private static volatile BackgroundAudioService liveInstance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final BackgroundAudioPolicy.AudioFocusTracker focusTracker = new BackgroundAudioPolicy.AudioFocusTracker();
    private boolean foregroundPromoted;
    private boolean channelCreated;
    private MediaSession session;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private boolean focusHeld;
    private boolean noisyReceiverRegistered;
    private String lastNotifKey = "";
    private String lastMetaKey = "";
    private String lastPbKey = "";
    private long lastPbPos = -1L;
    private long lastPbAt;

    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent != null && AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                dispatchFocusEvent(BackgroundAudioPolicy.FocusEvent.BECOMING_NOISY);
            }
        }
    };

    private final AudioManager.OnAudioFocusChangeListener focusChangeListener = change -> {
        BackgroundAudioPolicy.FocusEvent event = mapFocusChange(change);
        if (event != null) dispatchFocusEvent(event);
    };

    static boolean startListening(Context context, String title, String subtitle, boolean playing,
                                  long positionMs, long durationMs, boolean canPrev, boolean canNext,
                                  Controller controller) {
        return startListening(context, title, subtitle, "", playing, positionMs, durationMs, 1f, canPrev, canNext, controller);
    }

    static boolean startListening(Context context, String title, String subtitle, String trackKey, boolean playing,
                                  long positionMs, long durationMs, float speed, boolean canPrev, boolean canNext,
                                  Controller controller) {
        if (context == null || controller == null) return false;
        synchronized (LOCK) {
            String nextTrack = trackKey == null ? "" : trackKey;
            boolean trackChanged = !nextTrack.isEmpty() && !nextTrack.equals(stateTrackKey);
            activeController = controller;
            running = true;
            stateTitle = safe(title, "红果短剧");
            stateSubtitle = safe(subtitle, "息屏听剧中");
            stateTrackKey = nextTrack;
            statePlaying = playing;
            statePositionMs = Math.max(0L, positionMs);
            stateDurationMs = trackChanged
                ? Math.max(0L, durationMs)
                : BackgroundAudioPolicy.effectiveDurationMs(durationMs, stateDurationMs);
            stateSpeed = Float.isFinite(speed) && speed > 0f ? speed : 1f;
            stateCanPrev = canPrev;
            stateCanNext = canNext;
        }
        Context app = context.getApplicationContext();
        BackgroundAudioService inst = liveInstance;
        if (inst != null) {
            if (playing) inst.ensureAudioFocus();
            inst.refreshNow(false);
            return true;
        }
        Intent intent = new Intent(app, BackgroundAudioService.class).setAction(ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent);
            else app.startService(intent);
            return true;
        } catch (RuntimeException error) {
            synchronized (LOCK) {
                running = false;
                activeController = null;
            }
            return false;
        }
    }

    static void updateState(String title, String subtitle, boolean playing,
                            long positionMs, long durationMs, boolean canPrev, boolean canNext) {
        updateState(title, subtitle, "", playing, positionMs, durationMs, 1f, canPrev, canNext);
    }

    static void updateState(String title, String subtitle, String trackKey, boolean playing,
                            long positionMs, long durationMs, float speed, boolean canPrev, boolean canNext) {
        if (!running) return;
        boolean becamePlaying;
        synchronized (LOCK) {
            String nextTrack = trackKey == null ? "" : trackKey;
            boolean trackChanged = !nextTrack.isEmpty() && !nextTrack.equals(stateTrackKey);
            becamePlaying = !statePlaying && playing;
            stateTitle = safe(title, "红果短剧");
            stateSubtitle = safe(subtitle, "息屏听剧中");
            if (!nextTrack.isEmpty()) stateTrackKey = nextTrack;
            statePlaying = playing;
            statePositionMs = Math.max(0L, positionMs);
            stateDurationMs = trackChanged
                ? Math.max(0L, durationMs)
                : BackgroundAudioPolicy.effectiveDurationMs(durationMs, stateDurationMs);
            if (Float.isFinite(speed) && speed > 0f) stateSpeed = speed;
            stateCanPrev = canPrev;
            stateCanNext = canNext;
        }
        BackgroundAudioService inst = liveInstance;
        if (inst != null) {
            if (becamePlaying) inst.ensureAudioFocus();
            inst.refreshNow(false);
        }
    }

    static void onUserTransportChanged() {
        BackgroundAudioService inst = liveInstance;
        if (inst != null) inst.focusTracker.onExplicitUserTransport();
    }

    static float currentVolumeScale() {
        BackgroundAudioService inst = liveInstance;
        return inst == null ? BackgroundAudioPolicy.VOLUME_FULL : inst.focusTracker.currentVolumeScale();
    }

    static void stopListening(Context context) {
        synchronized (LOCK) {
            running = false;
            activeController = null;
            stateTrackKey = "";
            stateDurationMs = 0L;
        }
        BackgroundAudioService inst = liveInstance;
        if (inst != null) {
            inst.shutdownSelf();
            return;
        }
        if (context != null) {
            try { context.getApplicationContext().stopService(new Intent(context.getApplicationContext(), BackgroundAudioService.class)); }
            catch (RuntimeException ignored) { }
        }
    }

    static boolean isListening() { return running; }

    private static String safe(String v, String fallback) {
        return v == null || v.trim().isEmpty() ? fallback : v.trim();
    }

    private static BackgroundAudioPolicy.FocusEvent mapFocusChange(int change) {
        switch (change) {
            case AudioManager.AUDIOFOCUS_GAIN:
                return BackgroundAudioPolicy.FocusEvent.GAIN;
            case AudioManager.AUDIOFOCUS_LOSS:
                return BackgroundAudioPolicy.FocusEvent.LOSS;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                return BackgroundAudioPolicy.FocusEvent.LOSS_TRANSIENT;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                return BackgroundAudioPolicy.FocusEvent.LOSS_TRANSIENT_CAN_DUCK;
            default:
                return null;
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        liveInstance = this;
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        acquireWakeLocks();
        registerNoisyReceiver();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            Controller c = activeController;
            shutdownSelf();
            if (c != null) try { c.onAudioStop(); } catch (RuntimeException ignored) { }
            return START_NOT_STICKY;
        }
        if (!running || activeController == null) {
            shutdownSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_PREV.equals(action)) {
            focusTracker.onExplicitUserTransport();
            Controller c = activeController;
            if (c != null) try { c.onAudioPrev(); } catch (RuntimeException ignored) { }
            return START_NOT_STICKY;
        }
        if (ACTION_NEXT.equals(action)) {
            focusTracker.onExplicitUserTransport();
            Controller c = activeController;
            if (c != null) try { c.onAudioNext(); } catch (RuntimeException ignored) { }
            return START_NOT_STICKY;
        }
        if (ACTION_TOGGLE.equals(action)) {
            focusTracker.onExplicitUserTransport();
            Controller c = activeController;
            if (c != null) {
                try {
                    if (statePlaying) c.onAudioPause();
                    else { ensureAudioFocus(); c.onAudioPlay(); }
                } catch (RuntimeException ignored) { }
            }
            return START_NOT_STICKY;
        }
        if (statePlaying) ensureAudioFocus();
        refreshNow(!foregroundPromoted);
        return START_NOT_STICKY;
    }

    private void dispatchFocusEvent(BackgroundAudioPolicy.FocusEvent event) {
        main.post(() -> {
            if (!running) return;
            BackgroundAudioPolicy.FocusDecision decision = focusTracker.onEvent(event, statePlaying);
            if (event == BackgroundAudioPolicy.FocusEvent.LOSS) {
                focusHeld = false;
            }
            Controller c = activeController;
            if (c == null) return;
            try { c.onAudioVolumeScale(decision.volumeScale); } catch (RuntimeException ignored) { }
            if (decision.shouldPause) {
                try { c.onAudioPause(); } catch (RuntimeException ignored) { }
            } else if (decision.shouldResume) {
                try { c.onAudioPlay(); } catch (RuntimeException ignored) { }
            }
        });
    }

    private void ensureAudioFocus() {
        if (audioManager == null || focusHeld) return;
        try {
            int result;
            if (Build.VERSION.SDK_INT >= 26) {
                if (focusRequest == null) {
                    AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build();
                    focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(attrs)
                        .setWillPauseWhenDucked(false)
                        .setOnAudioFocusChangeListener(focusChangeListener, main)
                        .build();
                }
                result = audioManager.requestAudioFocus(focusRequest);
            } else {
                result = requestAudioFocusLegacy();
            }
            focusHeld = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        } catch (RuntimeException ignored) { }
    }

    @SuppressWarnings("deprecation")
    private int requestAudioFocusLegacy() {
        return audioManager.requestAudioFocus(focusChangeListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
    }

    @SuppressWarnings("deprecation")
    private void abandonAudioFocus() {
        focusTracker.reset();
        Controller c = activeController;
        if (c != null) {
            try { c.onAudioVolumeScale(BackgroundAudioPolicy.VOLUME_FULL); } catch (RuntimeException ignored) { }
        }
        if (!focusHeld || audioManager == null) {
            focusHeld = false;
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest);
            } else {
                audioManager.abandonAudioFocus(focusChangeListener);
            }
        } catch (RuntimeException ignored) { }
        focusHeld = false;
    }

    private void registerNoisyReceiver() {
        if (noisyReceiverRegistered) return;
        try {
            IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(noisyReceiver, filter);
            }
            noisyReceiverRegistered = true;
        } catch (RuntimeException ignored) { }
    }

    private void unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return;
        noisyReceiverRegistered = false;
        try { unregisterReceiver(noisyReceiver); } catch (RuntimeException ignored) { }
    }

    private void refreshNow(boolean forceForeground) {
        if (!running) return;
        String title;
        String subtitle;
        boolean playing;
        long pos;
        long dur;
        float speed;
        boolean canPrev;
        boolean canNext;
        synchronized (LOCK) {
            title = stateTitle;
            subtitle = stateSubtitle;
            playing = statePlaying;
            pos = statePositionMs;
            dur = stateDurationMs;
            speed = stateSpeed;
            canPrev = stateCanPrev;
            canNext = stateCanNext;
        }
        ensureChannel();
        ensureSession();
        updateMetadata(title, subtitle, dur);
        updatePlaybackState(playing, pos, dur, speed, canPrev, canNext);

        String key = title + "|" + subtitle + "|" + playing + "|" + canPrev + "|" + canNext;
        boolean needNotify = forceForeground || !foregroundPromoted || !key.equals(lastNotifKey);
        if (!needNotify) return;
        lastNotifKey = key;
        Notification notif = buildNotification(title, subtitle, playing, canPrev, canNext);
        if (!foregroundPromoted) {
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                } else {
                    startForeground(NOTIFICATION_ID, notif);
                }
                foregroundPromoted = true;
            } catch (RuntimeException ignored) { }
        } else {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                try { nm.notify(NOTIFICATION_ID, notif); } catch (RuntimeException ignored) { }
            }
        }
    }

    private void shutdownSelf() {
        synchronized (LOCK) {
            running = false;
            stateTrackKey = "";
            stateDurationMs = 0L;
        }
        unregisterNoisyReceiver();
        abandonAudioFocus();
        releaseWakeLocks();
        releaseSession();
        try {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
            else stopForeground(true);
        } catch (RuntimeException ignored) { }
        foregroundPromoted = false;
        stopSelf();
    }

    @Override public void onDestroy() {
        if (liveInstance == this) liveInstance = null;
        unregisterNoisyReceiver();
        abandonAudioFocus();
        releaseWakeLocks();
        releaseSession();
        foregroundPromoted = false;
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private void acquireWakeLocks() {
        if (wakeLock == null) {
            try {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hongguo:listen-audio");
                    wakeLock.setReferenceCounted(false);
                    wakeLock.acquire(4 * 60 * 60 * 1000L);
                }
            } catch (RuntimeException ignored) { }
        }
        if (wifiLock == null) {
            try {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                if (wm != null) {
                    int mode = Build.VERSION.SDK_INT >= 29
                        ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                        : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    wifiLock = wm.createWifiLock(mode, "hongguo:listen-audio");
                    wifiLock.setReferenceCounted(false);
                    wifiLock.acquire();
                }
            } catch (RuntimeException ignored) { }
        }
    }

    private void releaseWakeLocks() {
        WifiManager.WifiLock wf = wifiLock;
        wifiLock = null;
        if (wf != null) {
            try { if (wf.isHeld()) wf.release(); } catch (RuntimeException ignored) { }
        }
        PowerManager.WakeLock wl = wakeLock;
        wakeLock = null;
        if (wl != null) {
            try { if (wl.isHeld()) wl.release(); } catch (RuntimeException ignored) { }
        }
    }

    private void ensureChannel() {
        if (channelCreated) return;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW);
                ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
                nm.createNotificationChannel(ch);
            }
        }
        channelCreated = true;
    }

    private void ensureSession() {
        if (session != null || Build.VERSION.SDK_INT < 21) return;
        MediaSession s = new MediaSession(this, "hongguo-listen-audio");
        s.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() {
                focusTracker.onExplicitUserTransport();
                ensureAudioFocus();
                Controller c = activeController;
                if (c != null) c.onAudioPlay();
            }
            @Override public void onPause() {
                focusTracker.onExplicitUserTransport();
                Controller c = activeController;
                if (c != null) c.onAudioPause();
            }
            @Override public void onSkipToPrevious() {
                focusTracker.onExplicitUserTransport();
                Controller c = activeController;
                if (c != null && stateCanPrev) c.onAudioPrev();
            }
            @Override public void onSkipToNext() {
                focusTracker.onExplicitUserTransport();
                Controller c = activeController;
                if (c != null && stateCanNext) c.onAudioNext();
            }
            @Override public void onSeekTo(long pos) {
                Controller c = activeController;
                if (c != null) c.onAudioSeek(Math.max(0L, pos));
            }
            @Override public void onStop() {
                Controller c = activeController;
                shutdownSelf();
                if (c != null) c.onAudioStop();
            }
            @Override public void onCustomAction(String action, android.os.Bundle extras) {
                if (CUSTOM_STOP.equals(action)) onStop();
            }
        });
        s.setActive(true);
        session = s;
    }

    private void releaseSession() {
        MediaSession s = session;
        session = null;
        lastMetaKey = "";
        lastNotifKey = "";
        lastPbKey = "";
        lastPbPos = -1L;
        lastPbAt = 0L;
        if (s != null && Build.VERSION.SDK_INT >= 21) {
            try { s.setActive(false); } catch (RuntimeException ignored) { }
            try { s.release(); } catch (RuntimeException ignored) { }
        }
    }

    private void updateMetadata(String title, String subtitle, long duration) {
        if (session == null || Build.VERSION.SDK_INT < 21) return;
        String key = title + "|" + subtitle + "|" + duration;
        if (key.equals(lastMetaKey)) return;
        lastMetaKey = key;
        MediaMetadata.Builder meta = new MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle);
        if (duration > 0L) meta.putLong(MediaMetadata.METADATA_KEY_DURATION, duration);
        session.setMetadata(meta.build());
    }

    private void updatePlaybackState(boolean playing, long pos, long dur, float speed, boolean canPrev, boolean canNext) {
        if (session == null || Build.VERSION.SDK_INT < 21) return;
        int st = playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        float rate = BackgroundAudioPolicy.sessionPlaybackSpeed(playing, speed);
        long allowed = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP;
        if (canPrev) allowed |= PlaybackState.ACTION_SKIP_TO_PREVIOUS;
        if (canNext) allowed |= PlaybackState.ACTION_SKIP_TO_NEXT;
        if (dur > 0L) allowed |= PlaybackState.ACTION_SEEK_TO;
        long now = SystemClock.elapsedRealtime();
        String key = st + "|" + allowed + "|" + rate;
        if (key.equals(lastPbKey) && lastPbPos >= 0L && now - lastPbAt < 4000L && Math.abs(pos - lastPbPos) < 3000L) {
            return;
        }
        lastPbKey = key;
        lastPbPos = pos;
        lastPbAt = now;
        PlaybackState.Builder pb = new PlaybackState.Builder()
            .setActions(allowed)
            .setState(st, pos, rate)
            .addCustomAction(new PlaybackState.CustomAction.Builder(
                CUSTOM_STOP, "关闭听剧", android.R.drawable.ic_menu_close_clear_cancel).build());
        session.setPlaybackState(pb.build());
    }

    private Notification buildNotification(String title, String subtitle, boolean playing, boolean canPrev, boolean canNext) {
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Intent openIntent = new Intent(this, PlayerActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent contentPi = PendingIntent.getActivity(this, 20, openIntent, piFlags);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, CHANNEL_ID)
            : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(contentPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true);
        if (Build.VERSION.SDK_INT >= 21) {
            b.setCategory(Notification.CATEGORY_TRANSPORT)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        }

        if (Build.VERSION.SDK_INT >= 20) {
            List<Integer> compact = new ArrayList<>(3);
            int idx = 0;
            if (canPrev) {
                b.addAction(action(android.R.drawable.ic_media_previous, "上一集", ACTION_PREV, 21, piFlags));
                compact.add(idx++);
            }
            b.addAction(action(
                playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                playing ? "暂停" : "播放",
                ACTION_TOGGLE,
                22,
                piFlags
            ));
            compact.add(idx++);
            if (canNext) {
                b.addAction(action(android.R.drawable.ic_media_next, "下一集", ACTION_NEXT, 23, piFlags));
                compact.add(idx++);
            }
            b.addAction(action(android.R.drawable.ic_menu_close_clear_cancel, "关闭听剧", ACTION_STOP, 24, piFlags));
            if (compact.size() < 3) compact.add(idx);

            if (Build.VERSION.SDK_INT >= 21) {
                Notification.MediaStyle style = new Notification.MediaStyle();
                if (session != null) style.setMediaSession(session.getSessionToken());
                int[] indices = new int[compact.size()];
                for (int i = 0; i < compact.size(); i++) indices[i] = compact.get(i);
                style.setShowActionsInCompactView(indices);
                b.setStyle(style);
            }
        }
        return b.build();
    }

    @android.annotation.TargetApi(20)
    private Notification.Action action(int icon, String label, String act, int reqCode, int piFlags) {
        Intent intent = new Intent(this, BackgroundAudioService.class).setAction(act);
        PendingIntent pi = PendingIntent.getService(this, reqCode, intent, piFlags);
        return new Notification.Action.Builder(icon, label, pi).build();
    }
}
