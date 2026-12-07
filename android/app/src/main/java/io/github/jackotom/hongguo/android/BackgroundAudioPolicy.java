package io.github.jackotom.hongguo.android;

/** Pure Java state machine and decision rules for phone background / screen-off audio listening.
 *  Zero Android framework dependencies so every transition is deterministically unit-tested. */
final class BackgroundAudioPolicy {
    static final float VOLUME_FULL = 1.0f;
    static final float VOLUME_DUCKED = 0.25f;

    enum Trigger {
        USER_LEAVE,
        SCREEN_OFF
    }

    enum FocusEvent {
        GAIN,
        LOSS,
        LOSS_TRANSIENT,
        LOSS_TRANSIENT_CAN_DUCK,
        BECOMING_NOISY
    }

    static final class FocusDecision {
        final boolean shouldPause;
        final boolean shouldResume;
        final float volumeScale;

        FocusDecision(boolean shouldPause, boolean shouldResume, float volumeScale) {
            this.shouldPause = shouldPause;
            this.shouldResume = shouldResume;
            this.volumeScale = volumeScale;
        }
    }

    /** Tracks transient audio focus loss and ducking across calls, navigation prompts, and headset disconnects. */
    static final class AudioFocusTracker {
        private boolean ducked;
        private boolean resumeOnGain;

        synchronized FocusDecision onEvent(FocusEvent event, boolean currentlyPlaying) {
            if (event == null) return new FocusDecision(false, false, ducked ? VOLUME_DUCKED : VOLUME_FULL);
            switch (event) {
                case GAIN: {
                    boolean resume = resumeOnGain && !currentlyPlaying;
                    resumeOnGain = false;
                    ducked = false;
                    return new FocusDecision(false, resume, VOLUME_FULL);
                }
                case LOSS:
                case BECOMING_NOISY: {
                    resumeOnGain = false;
                    ducked = false;
                    return new FocusDecision(currentlyPlaying, false, VOLUME_FULL);
                }
                case LOSS_TRANSIENT: {
                    if (currentlyPlaying) resumeOnGain = true;
                    ducked = false;
                    return new FocusDecision(currentlyPlaying, false, VOLUME_FULL);
                }
                case LOSS_TRANSIENT_CAN_DUCK: {
                    ducked = true;
                    return new FocusDecision(false, false, VOLUME_DUCKED);
                }
                default:
                    return new FocusDecision(false, false, ducked ? VOLUME_DUCKED : VOLUME_FULL);
            }
        }

        /** Explicit user play/pause supersedes any pending transient auto-resume. */
        synchronized void onExplicitUserTransport() {
            resumeOnGain = false;
        }

        synchronized void reset() {
            ducked = false;
            resumeOnGain = false;
        }

        synchronized float currentVolumeScale() {
            return ducked ? VOLUME_DUCKED : VOLUME_FULL;
        }

        synchronized boolean pendingResumeOnGain() {
            return resumeOnGain;
        }
    }

    private BackgroundAudioPolicy() { }

    /** Whether leaving the app (Home / recents) or turning off the screen should automatically
     *  activate background audio listening. Never triggers on TV, during PiP, casting, pause,
     *  completion, buffering/unprepared state, or configuration/exit teardown. */
    static boolean shouldAutoEnterListen(
            boolean isTv,
            boolean autoSettingEnabled,
            boolean alreadyListenMode,
            boolean destroyed,
            boolean finishing,
            boolean changingConfig,
            boolean casting,
            boolean inPip,
            boolean enteringPip,
            boolean userPaused,
            boolean completed,
            boolean mediaReady,
            boolean hasActivePlayableUri) {
        if (isTv || !autoSettingEnabled || alreadyListenMode) return false;
        if (destroyed || finishing || changingConfig) return false;
        if (casting || inPip || enteringPip) return false;
        if (userPaused || completed) return false;
        return mediaReady && hasActivePlayableUri;
    }

    /** Whether an active VideoView playback in background listening mode must hand off to a
     *  Surface-free MediaPlayer so VideoView.surfaceDestroyed() does not stop audio playback. */
    static boolean shouldHandoffVideoToAudioOnly(
            boolean isTv,
            boolean listenMode,
            boolean destroyed,
            boolean finishing,
            boolean casting,
            boolean inPip,
            boolean enteringPip,
            boolean softActive,
            boolean audioOnlyActive,
            boolean videoPrepared,
            boolean completed,
            boolean userPaused,
            boolean hasPlayableUri) {
        if (isTv || !listenMode) return false;
        if (destroyed || finishing) return false;
        if (casting || inPip || enteringPip) return false;
        if (softActive || audioOnlyActive) return false;
        if (!videoPrepared || completed || userPaused) return false;
        return hasPlayableUri;
    }

    /** Whether a newly resolved episode should launch directly on the Surface-free audio player
     *  instead of VideoView (e.g. auto-advance or headset Next/Prev while Activity is stopped). */
    static boolean shouldLaunchResolvedEpisodeAudioOnly(
            boolean isTv,
            boolean activityActive,
            boolean listenMode,
            boolean casting,
            boolean inPip,
            boolean softActive) {
        if (isTv || activityActive || !listenMode) return false;
        if (casting || inPip || softActive) return false;
        return true;
    }

    /** When returning to the foreground, auto-activated listening cleans up its foreground service
     *  automatically, whereas an explicit manual "听剧" toggle stays armed until the user turns it off. */
    static boolean shouldStopListenOnResume(boolean listenMode, boolean autoListenActivated) {
        return listenMode && autoListenActivated;
    }

    /** Normalized PlaybackState speed: always 0f when paused/stopped so lockscreen scrubbers never drift. */
    static float sessionPlaybackSpeed(boolean playing, float requestedSpeed) {
        if (!playing) return 0f;
        if (!Float.isFinite(requestedSpeed) || requestedSpeed <= 0f) return 1f;
        return Math.max(0.25f, Math.min(4.0f, requestedSpeed));
    }

    /** Never overwrite a previously known positive duration with 0 during periodic ticks. */
    static long effectiveDurationMs(long incomingDurationMs, long previousKnownDurationMs) {
        if (incomingDurationMs > 0L) return incomingDurationMs;
        return Math.max(0L, previousKnownDurationMs);
    }

    /** Clamp resume position cleanly away from EOF when restoring video from audio or vice versa. */
    static int clampedResumePositionMs(int positionMs, long durationMs) {
        int safePos = Math.max(0, positionMs);
        if (durationMs > 1500L && safePos >= durationMs - 1500L) {
            return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, durationMs - 1500L));
        }
        return safePos;
    }
}
