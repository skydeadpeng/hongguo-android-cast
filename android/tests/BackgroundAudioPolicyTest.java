package io.github.jackotom.hongguo.android;

/** Pure Java unit tests for BackgroundAudioPolicy: auto-listen guards, VideoView->audio-only
 *  handoff rules, background next-episode routing, resume cleanup, lockscreen speed/duration
 *  semantics, and the audio-focus / becoming-noisy state machine. */
public final class BackgroundAudioPolicyTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) {
        testAutoEnterListenGuards();
        testVideoToAudioOnlyHandoff();
        testResolvedEpisodeAudioOnlyRouting();
        testResumeCleanupSemantics();
        testPlaybackSpeedAndDurationHelpers();
        testAudioFocusAndBecomingNoisyStateMachine();
        System.out.println("PASS BackgroundAudioPolicyTest checks=" + checks + " networkRequests=0");
    }

    private static void testAutoEnterListenGuards() {
        // Happy path: phone, opt-in enabled, active playback ready with URI.
        check(BackgroundAudioPolicy.shouldAutoEnterListen(
            false, true, false, false, false, false, false, false, false, false, false, true, true),
            "happy path allows auto-enter background listen");

        // Each blocking condition must independently prevent auto-enter.
        check(!BackgroundAudioPolicy.shouldAutoEnterListen(
            true, true, false, false, false, false, false, false, false, false, false, true, true),
            "TV never auto-enters background audio");
        check(!BackgroundAudioPolicy.shouldAutoEnterListen(
            false, false, false, false, false, false, false, false, false, false, false, true, true),
            "disabled opt-in switch never auto-enters");
        check(!BackgroundAudioPolicy.shouldAutoEnterListen(
            false, true, true, false, false, false, false, false, false, false, false, true, true),
            "already in listenMode does not re-enter as auto");
        check(!BackgroundAudioPolicy.shouldAutoEnterListen(
            false, true, false, true, false, false, false, false, false, false, false, true, true),
            "destroyed activity never auto-enters");
        check(!BackgroundAudioPolicy.shouldAutoEnterListen(
            false, true, false, false, true, false, false, false, false, false, false, true, true),
            "finishing activity never auto-enters");
        check(!BackgroundAudioPolicy.shouldAutoEnterListen(
            false, true, false, false, false, true, false, false, false, false, false, true, true),
            "configuration change never auto-enters");
        check(!BackgroundAudioPolicy.shouldAutoEnterListen(
            false, true, false, false, false, false, true, false, false, false, false, true, true),
            "casting never auto-enters");
        check(!BackgroundAudioPolicy.shouldAutoEnterListen(
            false, true, false, false, false, false, false, true, false, false, false, true, true),
            "in PiP never auto-enters");
        check(!BackgroundAudioPolicy.shouldAutoEnterListen(
            false, true, false, false, false, false, false, false, true, false, false, true, true),
            "entering PiP never auto-enters (prevents onUserLeaveHint race)");
        check(!BackgroundAudioPolicy.shouldAutoEnterListen(
            false, true, false, false, false, false, false, false, false, true, false, true, true),
            "user-paused playback never auto-enters");
        check(!BackgroundAudioPolicy.shouldAutoEnterListen(
            false, true, false, false, false, false, false, false, false, false, true, true, true),
            "completed episode never auto-enters");
        check(!BackgroundAudioPolicy.shouldAutoEnterListen(
            false, true, false, false, false, false, false, false, false, false, false, false, true),
            "unprepared/buffering playback never auto-enters");
        check(!BackgroundAudioPolicy.shouldAutoEnterListen(
            false, true, false, false, false, false, false, false, false, false, false, true, false),
            "missing playable URI never auto-enters");
    }

    private static void testVideoToAudioOnlyHandoff() {
        check(BackgroundAudioPolicy.shouldHandoffVideoToAudioOnly(
            false, true, false, false, false, false, false, false, false, true, false, false, true),
            "VideoView in listenMode hands off to Surface-free audio player");

        // Media3 (softActive) disables video track in-place and does not create duplicate MediaPlayer.
        check(!BackgroundAudioPolicy.shouldHandoffVideoToAudioOnly(
            false, true, false, false, false, false, false, true, false, true, false, false, true),
            "Media3 softActive keeps its own ExoPlayer without MediaPlayer handoff");
        check(!BackgroundAudioPolicy.shouldHandoffVideoToAudioOnly(
            false, true, false, false, false, false, false, false, true, true, false, false, true),
            "already audioOnlyActive does not double handoff");
        check(!BackgroundAudioPolicy.shouldHandoffVideoToAudioOnly(
            false, false, false, false, false, false, false, false, false, true, false, false, true),
            "listenMode off never hands off");
        check(!BackgroundAudioPolicy.shouldHandoffVideoToAudioOnly(
            false, true, false, false, false, true, false, false, false, true, false, false, true),
            "PiP never hands off to audio-only");
        check(!BackgroundAudioPolicy.shouldHandoffVideoToAudioOnly(
            false, true, false, false, false, false, true, false, false, true, false, false, true),
            "entering PiP never hands off to audio-only");
        check(!BackgroundAudioPolicy.shouldHandoffVideoToAudioOnly(
            false, true, false, false, true, false, false, false, false, true, false, false, true),
            "casting never hands off to audio-only");
        check(!BackgroundAudioPolicy.shouldHandoffVideoToAudioOnly(
            false, true, false, false, false, false, false, false, false, true, false, true, true),
            "paused video never hands off to audio-only");
        check(!BackgroundAudioPolicy.shouldHandoffVideoToAudioOnly(
            false, true, false, false, false, false, false, false, false, false, false, false, true),
            "unprepared video never hands off");
    }

    private static void testResolvedEpisodeAudioOnlyRouting() {
        check(BackgroundAudioPolicy.shouldLaunchResolvedEpisodeAudioOnly(
            false, false, true, false, false, false),
            "background next-episode resolution routes straight to Surface-free audio player");
        check(!BackgroundAudioPolicy.shouldLaunchResolvedEpisodeAudioOnly(
            false, true, true, false, false, false),
            "foreground active player routes to VideoView even when manual listenMode is armed");
        check(!BackgroundAudioPolicy.shouldLaunchResolvedEpisodeAudioOnly(
            true, false, true, false, false, false),
            "TV never routes to audio-only");
        check(!BackgroundAudioPolicy.shouldLaunchResolvedEpisodeAudioOnly(
            false, false, false, false, false, false),
            "listenMode off never routes to audio-only");
        check(!BackgroundAudioPolicy.shouldLaunchResolvedEpisodeAudioOnly(
            false, false, true, false, true, false),
            "PiP never routes to audio-only");
        check(!BackgroundAudioPolicy.shouldLaunchResolvedEpisodeAudioOnly(
            false, false, true, true, false, false),
            "casting never routes to audio-only");
    }

    private static void testResumeCleanupSemantics() {
        check(BackgroundAudioPolicy.shouldStopListenOnResume(true, true),
            "auto-activated background audio stops foreground service upon returning to app");
        check(!BackgroundAudioPolicy.shouldStopListenOnResume(true, false),
            "manual listen toggle stays armed across foreground return");
        check(!BackgroundAudioPolicy.shouldStopListenOnResume(false, true),
            "inactive listenMode returns false");
        check(!BackgroundAudioPolicy.shouldStopListenOnResume(false, false),
            "both false returns false");
    }

    private static void testPlaybackSpeedAndDurationHelpers() {
        check(BackgroundAudioPolicy.sessionPlaybackSpeed(false, 1.5f) == 0f,
            "paused PlaybackState speed must be 0f so lockscreen scrubber does not drift");
        check(BackgroundAudioPolicy.sessionPlaybackSpeed(false, 2.0f) == 0f,
            "paused 2x speed still reports 0f");
        check(BackgroundAudioPolicy.sessionPlaybackSpeed(true, 1.5f) == 1.5f,
            "playing speed preserves 1.5x");
        check(BackgroundAudioPolicy.sessionPlaybackSpeed(true, Float.NaN) == 1f,
            "NaN playing speed falls back to 1f");
        check(BackgroundAudioPolicy.sessionPlaybackSpeed(true, 0f) == 1f,
            "zero playing speed falls back to 1f");
        check(BackgroundAudioPolicy.sessionPlaybackSpeed(true, 9f) == 4f,
            "excessive speed clamps to 4f");

        check(BackgroundAudioPolicy.effectiveDurationMs(0L, 120_000L) == 120_000L,
            "periodic tick with 0 duration never wipes known metadata duration");
        check(BackgroundAudioPolicy.effectiveDurationMs(-1L, 95_000L) == 95_000L,
            "negative duration preserves previous known duration");
        check(BackgroundAudioPolicy.effectiveDurationMs(180_000L, 120_000L) == 180_000L,
            "positive duration updates metadata");
        check(BackgroundAudioPolicy.effectiveDurationMs(0L, -5L) == 0L,
            "non-positive durations clamp to 0");

        check(BackgroundAudioPolicy.clampedResumePositionMs(30_000, 120_000L) == 30_000,
            "mid-episode position preserved");
        check(BackgroundAudioPolicy.clampedResumePositionMs(119_500, 120_000L) == 118_500,
            "near-EOF position clamped back 1.5s to avoid instant completion loop");
        check(BackgroundAudioPolicy.clampedResumePositionMs(-50, 120_000L) == 0,
            "negative position clamped to 0");
    }

    private static void testAudioFocusAndBecomingNoisyStateMachine() {
        BackgroundAudioPolicy.AudioFocusTracker tracker = new BackgroundAudioPolicy.AudioFocusTracker();

        // Incoming phone call (LOSS_TRANSIENT) while playing -> pauses, then resumes on GAIN.
        BackgroundAudioPolicy.FocusDecision d1 = tracker.onEvent(BackgroundAudioPolicy.FocusEvent.LOSS_TRANSIENT, true);
        check(d1.shouldPause && !d1.shouldResume && d1.volumeScale == 1f, "transient loss pauses playing audio");
        check(tracker.pendingResumeOnGain(), "transient loss remembers to auto-resume");
        BackgroundAudioPolicy.FocusDecision d2 = tracker.onEvent(BackgroundAudioPolicy.FocusEvent.GAIN, false);
        check(!d2.shouldPause && d2.shouldResume && d2.volumeScale == 1f, "focus gain resumes after transient call");
        check(!tracker.pendingResumeOnGain(), "auto-resume flag consumed after gain");

        // Incoming phone call while ALREADY paused -> does not pause or auto-resume after call.
        BackgroundAudioPolicy.FocusDecision d3 = tracker.onEvent(BackgroundAudioPolicy.FocusEvent.LOSS_TRANSIENT, false);
        check(!d3.shouldPause && !d3.shouldResume, "transient loss while paused is no-op");
        BackgroundAudioPolicy.FocusDecision d4 = tracker.onEvent(BackgroundAudioPolicy.FocusEvent.GAIN, false);
        check(!d4.shouldResume, "focus gain does not auto-play if user was paused before call");

        // Navigation prompt (CAN_DUCK) -> lowers volume to 0.25, then restores to 1.0 without pausing.
        BackgroundAudioPolicy.FocusDecision d5 = tracker.onEvent(BackgroundAudioPolicy.FocusEvent.LOSS_TRANSIENT_CAN_DUCK, true);
        check(!d5.shouldPause && !d5.shouldResume && d5.volumeScale == BackgroundAudioPolicy.VOLUME_DUCKED, "duck lowers volume to 0.25");
        check(tracker.currentVolumeScale() == BackgroundAudioPolicy.VOLUME_DUCKED, "tracker exposes ducked volume");
        BackgroundAudioPolicy.FocusDecision d6 = tracker.onEvent(BackgroundAudioPolicy.FocusEvent.GAIN, true);
        check(!d6.shouldPause && !d6.shouldResume && d6.volumeScale == BackgroundAudioPolicy.VOLUME_FULL, "gain restores full volume");

        // Permanent loss (another music/video app) -> pauses and does NOT auto-resume on later GAIN.
        BackgroundAudioPolicy.FocusDecision d7 = tracker.onEvent(BackgroundAudioPolicy.FocusEvent.LOSS, true);
        check(d7.shouldPause && !d7.shouldResume, "permanent focus loss pauses");
        BackgroundAudioPolicy.FocusDecision d8 = tracker.onEvent(BackgroundAudioPolicy.FocusEvent.GAIN, false);
        check(!d8.shouldResume, "permanent focus loss never auto-resumes");

        // Unplugging headset / Bluetooth disconnect -> pauses immediately and clears pending resume.
        tracker.onEvent(BackgroundAudioPolicy.FocusEvent.LOSS_TRANSIENT, true);
        BackgroundAudioPolicy.FocusDecision d9 = tracker.onEvent(BackgroundAudioPolicy.FocusEvent.BECOMING_NOISY, true);
        check(d9.shouldPause && !d9.shouldResume, "becoming noisy pauses playing audio");
        check(!tracker.pendingResumeOnGain(), "becoming noisy cancels pending auto-resume");

        // Explicit user transport during transient loss cancels pending auto-resume.
        tracker.onEvent(BackgroundAudioPolicy.FocusEvent.LOSS_TRANSIENT, true);
        check(tracker.pendingResumeOnGain(), "transient loss armed");
        tracker.onExplicitUserTransport();
        check(!tracker.pendingResumeOnGain(), "explicit user pause/play clears transient auto-resume");
        BackgroundAudioPolicy.FocusDecision d10 = tracker.onEvent(BackgroundAudioPolicy.FocusEvent.GAIN, false);
        check(!d10.shouldResume, "later gain respects explicit user transport");
    }
}
