package io.github.jackotom.hongguo.android;

/** Pure Java sleep timer state machine shared across PlayerActivity, IptvPlayerActivity,
 *  and TvBoxPlayerActivity. Supports countdown minutes (15/30/60) and optional end-of-episode stop. */
final class PlayerSleepTimer {
    static final int MODE_OFF = 0;
    static final int MODE_COUNTDOWN = 1;
    static final int MODE_END_OF_EPISODE = 2;

    static final int[] PRESET_MINUTES = {15, 30, 60};

    private int mode = MODE_OFF;
    private long deadlineMs = 0L;

    synchronized void cancel() {
        mode = MODE_OFF;
        deadlineMs = 0L;
    }

    synchronized void setMinutes(int minutes, long nowMs) {
        if (minutes <= 0) {
            cancel();
            return;
        }
        mode = MODE_COUNTDOWN;
        deadlineMs = nowMs + minutes * 60_000L;
    }

    synchronized void setEndOfEpisode() {
        mode = MODE_END_OF_EPISODE;
        deadlineMs = 0L;
    }

    synchronized int mode() { return mode; }

    synchronized boolean isActive() { return mode != MODE_OFF; }

    synchronized boolean isEndOfEpisode() { return mode == MODE_END_OF_EPISODE; }

    synchronized long remainingMs(long nowMs) {
        if (mode != MODE_COUNTDOWN) return 0L;
        return Math.max(0L, deadlineMs - nowMs);
    }

    synchronized boolean isExpired(long nowMs) {
        return mode == MODE_COUNTDOWN && nowMs >= deadlineMs;
    }

    /** Atomically consume an expired countdown so the trigger fires at most once. */
    synchronized boolean consumeIfExpired(long nowMs) {
        if (!isExpired(nowMs)) return false;
        cancel();
        return true;
    }

    /** Atomically consume an end-of-episode stop when an episode completes. */
    synchronized boolean consumeEndOfEpisode() {
        if (mode != MODE_END_OF_EPISODE) return false;
        cancel();
        return true;
    }

    synchronized String buttonLabel(long nowMs) {
        if (mode == MODE_END_OF_EPISODE) return "定时:本集";
        if (mode == MODE_COUNTDOWN) {
            long rem = remainingMs(nowMs);
            long mins = (rem + 59_999L) / 60_000L;
            return mins <= 1 ? "定时:<1分" : ("定时:" + mins + "分");
        }
        return "定时";
    }

    synchronized String[] menuLabels(boolean supportEndOfEpisode) {
        int count = 1 + PRESET_MINUTES.length + (supportEndOfEpisode ? 1 : 0);
        String[] labels = new String[count];
        labels[0] = (mode == MODE_OFF ? "✓ " : "") + "关闭定时";
        for (int i = 0; i < PRESET_MINUTES.length; i++) {
            labels[i + 1] = PRESET_MINUTES[i] + " 分钟后暂停";
        }
        if (supportEndOfEpisode) {
            labels[count - 1] = (mode == MODE_END_OF_EPISODE ? "✓ " : "") + "播完当前集暂停";
        }
        return labels;
    }

    synchronized String applyMenuSelection(int index, boolean supportEndOfEpisode, long nowMs) {
        if (index <= 0) {
            cancel();
            return "已关闭定时暂停";
        }
        if (index <= PRESET_MINUTES.length) {
            int mins = PRESET_MINUTES[index - 1];
            setMinutes(mins, nowMs);
            return "已设 " + mins + " 分钟后自动暂停";
        }
        if (supportEndOfEpisode && index == PRESET_MINUTES.length + 1) {
            setEndOfEpisode();
            return "将在播完当前集后自动暂停";
        }
        cancel();
        return "已关闭定时暂停";
    }
}
