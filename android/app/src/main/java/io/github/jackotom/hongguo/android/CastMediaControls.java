package io.github.jackotom.hongguo.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

/** Shared lockscreen/shade MediaSession + MediaStyle notification controller for background casting. */
final class CastMediaControls {
    interface Actions {
        void play();
        void pause();
        void select(int position);
        void seek(long positionMs);
        void stop();
    }

    private final Service service;
    private final Class<? extends Service> serviceClass;
    private final String channelId;
    private final String channelName;
    private final String defaultTitle;
    private final String sessionTag;
    private final String actionPrev;
    private final String actionToggle;
    private final String actionNext;
    private final String actionStop;
    private final Actions actions;

    private boolean channelCreated;
    private MediaSession session;
    private String lastMetadataKey = "";
    private String lastNotificationKey = "";
    private String lastStateKey = "";
    private long lastStatePosition = -1;
    private long lastStateUpdatedAt;
    private volatile int lastCurrent;
    private volatile int lastCount;

    CastMediaControls(
        Service service,
        Class<? extends Service> serviceClass,
        String channelId,
        String channelName,
        String defaultTitle,
        String sessionTag,
        String actionPrev,
        String actionToggle,
        String actionNext,
        String actionStop,
        Actions actions
    ) {
        this.service = service;
        this.serviceClass = serviceClass;
        this.channelId = channelId;
        this.channelName = channelName;
        this.defaultTitle = defaultTitle;
        this.sessionTag = sessionTag;
        this.actionPrev = actionPrev;
        this.actionToggle = actionToggle;
        this.actionNext = actionNext;
        this.actionStop = actionStop;
        this.actions = actions;
    }

    /** Updates MediaSession metadata/state and returns a fresh Notification when visible content changed or forced. */
    Notification update(DlnaSession.Snapshot snapshot, int episodeCount, boolean forceNotification) {
        ensureChannel();
        ensureSession();
        int count = Math.max(episodeCount, snapshot.current + 1);
        int current = Math.max(0, snapshot.current);
        lastCurrent = current;
        lastCount = count;

        String title = snapshot.title == null || snapshot.title.isEmpty() ? defaultTitle : snapshot.title;
        String subtitle = buildSubtitle(snapshot, current, count);
        long duration = Math.max(0L, snapshot.durationMs);
        long position = Math.max(0L, snapshot.positionMs);
        boolean canPrev = current > 0;
        boolean canNext = current + 1 < count;

        updateMetadata(title, subtitle, duration);
        updatePlaybackState(snapshot, position, duration, canPrev, canNext);

        String notificationKey = title + "|" + subtitle + "|" + snapshot.playing + "|" + canPrev + "|" + canNext;
        if (!forceNotification && notificationKey.equals(lastNotificationKey)) {
            return null;
        }
        lastNotificationKey = notificationKey;
        return buildNotification(title, subtitle, snapshot.playing, canPrev, canNext);
    }

    void release() {
        lastMetadataKey = "";
        lastNotificationKey = "";
        lastStateKey = "";
        lastStatePosition = -1;
        lastStateUpdatedAt = 0;
        MediaSession existing = session;
        session = null;
        if (existing != null) {
            try { existing.setActive(false); } catch (RuntimeException ignored) { }
            try { existing.release(); } catch (RuntimeException ignored) { }
        }
    }

    private void ensureChannel() {
        if (channelCreated) return;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = (NotificationManager) service.getSystemService(Service.NOTIFICATION_SERVICE);
            if (manager != null) {
                NotificationChannel channel = new NotificationChannel(channelId, channelName, NotificationManager.IMPORTANCE_LOW);
                channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
                manager.createNotificationChannel(channel);
            }
        }
        channelCreated = true;
    }

    private static final String CUSTOM_STOP = "io.github.jackotom.hongguo.CUSTOM_STOP";

    private void ensureSession() {
        if (session != null) return;
        MediaSession created = new MediaSession(service, sessionTag);
        created.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { actions.play(); }
            @Override public void onPause() { actions.pause(); }
            @Override public void onSkipToPrevious() { if (lastCurrent > 0) actions.select(lastCurrent - 1); }
            @Override public void onSkipToNext() { if (lastCurrent + 1 < lastCount) actions.select(lastCurrent + 1); }
            @Override public void onSeekTo(long pos) { actions.seek(Math.max(0L, pos)); }
            @Override public void onStop() { actions.stop(); }
            @Override public void onCustomAction(String action, android.os.Bundle extras) {
                if (CUSTOM_STOP.equals(action)) actions.stop();
            }
        });
        created.setActive(true);
        session = created;
    }

    private void updateMetadata(String title, String subtitle, long duration) {
        if (session == null) return;
        String key = title + "|" + subtitle + "|" + duration;
        if (key.equals(lastMetadataKey)) return;
        lastMetadataKey = key;
        MediaMetadata.Builder meta = new MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle);
        if (duration > 0) meta.putLong(MediaMetadata.METADATA_KEY_DURATION, duration);
        session.setMetadata(meta.build());
    }

    private void updatePlaybackState(DlnaSession.Snapshot snapshot, long position, long duration, boolean canPrev, boolean canNext) {
        if (session == null) return;
        int state = toPlaybackState(snapshot);
        float speed = state == PlaybackState.STATE_PLAYING ? 1.0f : 0.0f;
        long allowed = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP;
        if (canPrev) allowed |= PlaybackState.ACTION_SKIP_TO_PREVIOUS;
        if (canNext) allowed |= PlaybackState.ACTION_SKIP_TO_NEXT;
        if (duration > 0 && !snapshot.preparing) allowed |= PlaybackState.ACTION_SEEK_TO;

        long now = android.os.SystemClock.elapsedRealtime();
        String key = state + "|" + allowed;
        boolean sameState = key.equals(lastStateKey);
        if (sameState && lastStatePosition >= 0 && now - lastStateUpdatedAt < 5000 && Math.abs(position - lastStatePosition) < 3000) {
            return;
        }
        lastStateKey = key;
        lastStatePosition = position;
        lastStateUpdatedAt = now;
        PlaybackState.Builder pb = new PlaybackState.Builder()
            .setActions(allowed)
            .setState(state, position, speed)
            .addCustomAction(new PlaybackState.CustomAction.Builder(
                CUSTOM_STOP, "停止投屏", android.R.drawable.ic_menu_close_clear_cancel).build());
        session.setPlaybackState(pb.build());
    }

    private static int toPlaybackState(DlnaSession.Snapshot snapshot) {
        if (snapshot.preparing || "CONNECTING".equals(snapshot.state) || "PREPARING".equals(snapshot.state)
            || "WAITING_TV".equals(snapshot.state) || "WAITING_RECEIVER_PLAY".equals(snapshot.state)
            || "BUFFERING".equals(snapshot.state) || "TRANSITIONING".equals(snapshot.state)) {
            return PlaybackState.STATE_BUFFERING;
        }
        if (snapshot.playing || "PLAYING".equals(snapshot.state)) return PlaybackState.STATE_PLAYING;
        if ("DISCONNECTED".equals(snapshot.state) || "ERROR".equals(snapshot.state)) return PlaybackState.STATE_ERROR;
        return PlaybackState.STATE_PAUSED;
    }

    private static String buildSubtitle(DlnaSession.Snapshot snapshot, int current, int count) {
        String device = snapshot.deviceName == null || snapshot.deviceName.isEmpty() ? "投屏设备" : snapshot.deviceName;
        StringBuilder sb = new StringBuilder(device);
        if (count > 1) sb.append(" · ").append(current + 1).append('/').append(count).append(" 集");
        sb.append(snapshot.autoplay ? " · 连播开" : " · 连播关");
        if ("DISCONNECTED".equals(snapshot.state)) sb.append(" · 后台重连中");
        else if (snapshot.preparing || "PREPARING".equals(snapshot.state) || "WAITING_TV".equals(snapshot.state)) sb.append(" · 准备中");
        else if (snapshot.playing) sb.append(" · 播放中");
        else if ("ENDED".equals(snapshot.state)) sb.append(" · 已播完");
        else sb.append(" · 已暂停");
        return sb.toString();
    }

    private Notification buildNotification(String title, String subtitle, boolean playing, boolean canPrev, boolean canNext) {
        Intent resume = new Intent(service, MainActivity.class);
        resume.setAction(Intent.ACTION_MAIN);
        resume.addCategory(Intent.CATEGORY_LAUNCHER);
        resume.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        PendingIntent open = PendingIntent.getActivity(service, 10, resume, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(service, channelId)
            : new Notification.Builder(service);
        builder.setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC);

        List<Integer> compact = new ArrayList<>(3);
        int idx = 0;
        if (canPrev) {
            builder.addAction(action(android.R.drawable.ic_media_previous, "上一集", actionPrev, 11));
            compact.add(idx++);
        }
        builder.addAction(action(
            playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
            playing ? "暂停" : "播放",
            actionToggle,
            12
        ));
        compact.add(idx++);
        if (canNext) {
            builder.addAction(action(android.R.drawable.ic_media_next, "下一集", actionNext, 13));
            compact.add(idx++);
        }
        builder.addAction(action(android.R.drawable.ic_menu_close_clear_cancel, "停止投屏", actionStop, 14));
        if (compact.size() < 3) compact.add(idx);

        Notification.MediaStyle style = new Notification.MediaStyle();
        if (session != null) style.setMediaSession(session.getSessionToken());
        int[] compactIdx = new int[compact.size()];
        for (int i = 0; i < compact.size(); i++) compactIdx[i] = compact.get(i);
        style.setShowActionsInCompactView(compactIdx);
        builder.setStyle(style);
        return builder.build();
    }

    private Notification.Action action(int icon, String label, String intentAction, int requestCode) {
        PendingIntent pi = PendingIntent.getService(
            service,
            requestCode,
            new Intent(service, serviceClass).setAction(intentAction),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        return new Notification.Action.Builder(icon, label, pi).build();
    }
}
