package io.github.jackotom.hongguo.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.List;

/** Foreground mediaPlayback service for screen-off Hongguo audio listening ("息屏听剧").
 *  Provides lockscreen / notification / Bluetooth headset play-pause and episode controls
 *  while PlayerActivity keeps playback running in background audio mode. */
public final class BackgroundAudioService extends Service {
    interface Controller {
        void onAudioPlay();
        void onAudioPause();
        void onAudioPrev();
        void onAudioNext();
        void onAudioSeek(long posMs);
        void onAudioStop();
    }

    private static final int NOTIFICATION_ID = 4209;
    private static final String CHANNEL_ID = "hongguo_listen_audio";
    private static final String CHANNEL_NAME = "息屏听剧";
    private static final String ACTION_START = "io.github.jackotom.hongguo.LISTEN_START";
    private static final String ACTION_UPDATE = "io.github.jackotom.hongguo.LISTEN_UPDATE";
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
    private static volatile boolean statePlaying;
    private static volatile long statePositionMs;
    private static volatile long stateDurationMs;
    private static volatile boolean stateCanPrev;
    private static volatile boolean stateCanNext;
    private static volatile BackgroundAudioService liveInstance;

    private boolean foregroundPromoted;
    private boolean channelCreated;
    private MediaSession session;
    private PowerManager.WakeLock wakeLock;
    private String lastNotifKey = "";
    private String lastMetaKey = "";
    private String lastPbKey = "";
    private long lastPbPos = -1L;
    private long lastPbAt;

    static void startListening(Context context, String title, String subtitle, boolean playing,
                               long positionMs, long durationMs, boolean canPrev, boolean canNext,
                               Controller controller) {
        if (context == null || controller == null) return;
        synchronized (LOCK) {
            activeController = controller;
            running = true;
            stateTitle = safe(title, "红果短剧");
            stateSubtitle = safe(subtitle, "息屏听剧中");
            statePlaying = playing;
            statePositionMs = Math.max(0L, positionMs);
            stateDurationMs = Math.max(0L, durationMs);
            stateCanPrev = canPrev;
            stateCanNext = canNext;
        }
        Context app = context.getApplicationContext();
        BackgroundAudioService inst = liveInstance;
        if (inst != null) {
            inst.refreshNow(false);
            return;
        }
        Intent intent = new Intent(app, BackgroundAudioService.class).setAction(ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent);
            else app.startService(intent);
        } catch (RuntimeException ignored) { }
    }

    static void updateState(String title, String subtitle, boolean playing,
                            long positionMs, long durationMs, boolean canPrev, boolean canNext) {
        if (!running) return;
        synchronized (LOCK) {
            stateTitle = safe(title, "红果短剧");
            stateSubtitle = safe(subtitle, "息屏听剧中");
            statePlaying = playing;
            statePositionMs = Math.max(0L, positionMs);
            stateDurationMs = Math.max(0L, durationMs);
            stateCanPrev = canPrev;
            stateCanNext = canNext;
        }
        BackgroundAudioService inst = liveInstance;
        if (inst != null) inst.refreshNow(false);
    }

    static void stopListening(Context context) {
        synchronized (LOCK) {
            running = false;
            activeController = null;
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

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        liveInstance = this;
        acquireWakeLock();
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
            Controller c = activeController;
            if (c != null) try { c.onAudioPrev(); } catch (RuntimeException ignored) { }
            return START_NOT_STICKY;
        }
        if (ACTION_NEXT.equals(action)) {
            Controller c = activeController;
            if (c != null) try { c.onAudioNext(); } catch (RuntimeException ignored) { }
            return START_NOT_STICKY;
        }
        if (ACTION_TOGGLE.equals(action)) {
            Controller c = activeController;
            if (c != null) {
                try {
                    if (statePlaying) c.onAudioPause();
                    else c.onAudioPlay();
                } catch (RuntimeException ignored) { }
            }
            return START_NOT_STICKY;
        }
        refreshNow(!foregroundPromoted);
        return START_NOT_STICKY;
    }

    private void refreshNow(boolean forceForeground) {
        if (!running) return;
        String title;
        String subtitle;
        boolean playing;
        long pos;
        long dur;
        boolean canPrev;
        boolean canNext;
        synchronized (LOCK) {
            title = stateTitle;
            subtitle = stateSubtitle;
            playing = statePlaying;
            pos = statePositionMs;
            dur = stateDurationMs;
            canPrev = stateCanPrev;
            canNext = stateCanNext;
        }
        ensureChannel();
        ensureSession();
        updateMetadata(title, subtitle, dur);
        updatePlaybackState(playing, pos, dur, canPrev, canNext);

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
        }
        releaseWakeLock();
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
        releaseWakeLock();
        releaseSession();
        foregroundPromoted = false;
        super.onDestroy();
    }

    private void acquireWakeLock() {
        if (wakeLock != null) return;
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hongguo:listen-audio");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(4 * 60 * 60 * 1000L);
            }
        } catch (RuntimeException ignored) { }
    }

    private void releaseWakeLock() {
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
        if (session != null) return;
        MediaSession s = new MediaSession(this, "hongguo-listen-audio");
        s.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { Controller c = activeController; if (c != null) c.onAudioPlay(); }
            @Override public void onPause() { Controller c = activeController; if (c != null) c.onAudioPause(); }
            @Override public void onSkipToPrevious() { Controller c = activeController; if (c != null && stateCanPrev) c.onAudioPrev(); }
            @Override public void onSkipToNext() { Controller c = activeController; if (c != null && stateCanNext) c.onAudioNext(); }
            @Override public void onSeekTo(long pos) { Controller c = activeController; if (c != null) c.onAudioSeek(Math.max(0L, pos)); }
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
        if (s != null) {
            try { s.setActive(false); } catch (RuntimeException ignored) { }
            try { s.release(); } catch (RuntimeException ignored) { }
        }
    }

    private void updateMetadata(String title, String subtitle, long duration) {
        if (session == null) return;
        String key = title + "|" + subtitle + "|" + duration;
        if (key.equals(lastMetaKey)) return;
        lastMetaKey = key;
        MediaMetadata.Builder meta = new MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle);
        if (duration > 0L) meta.putLong(MediaMetadata.METADATA_KEY_DURATION, duration);
        session.setMetadata(meta.build());
    }

    private void updatePlaybackState(boolean playing, long pos, long dur, boolean canPrev, boolean canNext) {
        if (session == null) return;
        int st = playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        long allowed = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP;
        if (canPrev) allowed |= PlaybackState.ACTION_SKIP_TO_PREVIOUS;
        if (canNext) allowed |= PlaybackState.ACTION_SKIP_TO_NEXT;
        if (dur > 0L) allowed |= PlaybackState.ACTION_SEEK_TO;
        long now = SystemClock.elapsedRealtime();
        String key = st + "|" + allowed;
        if (key.equals(lastPbKey) && lastPbPos >= 0L && now - lastPbAt < 4000L && Math.abs(pos - lastPbPos) < 3000L) {
            return;
        }
        lastPbKey = key;
        lastPbPos = pos;
        lastPbAt = now;
        PlaybackState.Builder pb = new PlaybackState.Builder()
            .setActions(allowed)
            .setState(st, pos, playing ? 1f : 0f)
            .addCustomAction(new PlaybackState.CustomAction.Builder(
                CUSTOM_STOP, "关闭听剧", android.R.drawable.ic_menu_close_clear_cancel).build());
        session.setPlaybackState(pb.build());
    }

    private Notification buildNotification(String title, String subtitle, boolean playing, boolean canPrev, boolean canNext) {
        Intent openIntent = new Intent(this, PlayerActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent contentPi = PendingIntent.getActivity(this, 20, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, CHANNEL_ID)
            : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(contentPi)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC);

        List<Integer> compact = new ArrayList<>(3);
        int idx = 0;
        if (canPrev) {
            b.addAction(action(android.R.drawable.ic_media_previous, "上一集", ACTION_PREV, 21));
            compact.add(idx++);
        }
        b.addAction(action(
            playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
            playing ? "暂停" : "播放",
            ACTION_TOGGLE,
            22
        ));
        compact.add(idx++);
        if (canNext) {
            b.addAction(action(android.R.drawable.ic_media_next, "下一集", ACTION_NEXT, 23));
            compact.add(idx++);
        }
        b.addAction(action(android.R.drawable.ic_menu_close_clear_cancel, "关闭听剧", ACTION_STOP, 24));
        if (compact.size() < 3) compact.add(idx);

        Notification.MediaStyle style = new Notification.MediaStyle();
        if (session != null) style.setMediaSession(session.getSessionToken());
        int[] indices = new int[compact.size()];
        for (int i = 0; i < compact.size(); i++) indices[i] = compact.get(i);
        style.setShowActionsInCompactView(indices);
        b.setStyle(style);
        return b.build();
    }

    private Notification.Action action(int icon, String label, String act, int reqCode) {
        Intent intent = new Intent(this, BackgroundAudioService.class).setAction(act);
        PendingIntent pi = PendingIntent.getService(this, reqCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(icon, label, pi).build();
    }
}
