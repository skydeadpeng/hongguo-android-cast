package io.github.jackotom.hongguo.android;

public final class PlayerGesturesTest {
    private static int checks;
    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAIL [" + checks + "] " + label);
    }

    public static void main(String[] args) {
        PlayerGestures g = new PlayerGestures();
        float d = 2.0f, w = 1080f, h = 2340f;

        // 1. Single tap -> double tap within 260ms -> third tap resets to single tap
        g.onDown(500, 900);
        check(g.onUp(504, 902, d, 1000) == PlayerGestures.UP_SINGLE_TAP, "first tap is single");
        g.onDown(508, 905);
        check(g.onUp(510, 906, d, 1200) == PlayerGestures.UP_DOUBLE_TAP, "second quick tap is double tap");
        g.onDown(508, 905);
        check(g.onUp(508, 905, d, 1300) == PlayerGestures.UP_SINGLE_TAP, "tap after double-tap starts fresh");
        // Tap too far away or too late is single tap
        g.onDown(800, 905);
        check(g.onUp(800, 905, d, 1400) == PlayerGestures.UP_SINGLE_TAP, "far tap is single");
        g.onDown(800, 905);
        check(g.onUp(800, 905, d, 1750) == PlayerGestures.UP_SINGLE_TAP, "late tap (>260ms) is single");

        // 2. Long press boost before movement
        g.onDown(540, 1000);
        check(g.tryStartBoost(), "long press activates boost while still");
        check(g.mode() == PlayerGestures.MODE_BOOST, "boost mode active");
        check(g.onMove(700, 1000, w, d) == PlayerGestures.MODE_BOOST, "move during boost keeps boost");
        check(g.onUp(700, 1000, d, 2500) == PlayerGestures.UP_BOOST_END, "release ends boost");

        // 3. Cancel during boost reports UP_BOOST_END
        g.onDown(540, 1000);
        check(g.tryStartBoost(), "boost starts before cancel");
        check(g.onCancel() == PlayerGestures.UP_BOOST_END, "cancel restores boost");
        check(!g.active() && g.mode() == PlayerGestures.MODE_NONE, "cancel resets state");

        // 4. Horizontal seek drag locks out long press and commits seek
        g.onDown(540, 1000);
        check(g.onMove(620, 1005, w, d) == PlayerGestures.MODE_SEEK, "horizontal drag enters SEEK");
        check(!g.tryStartBoost(), "boost blocked once seeking");
        check(g.onUp(700, 1010, d, 3000) == PlayerGestures.UP_SEEK_COMMIT, "release commits seek");
        check(PlayerGestures.seekTarget(30_000, 120_000, 540f, 1080f) == 60_000, "half-screen seek adds 30s on 2m video");
        check(PlayerGestures.seekTarget(10_000, 120_000, -1080f, 1080f) == 0, "seek clamps at 0");
        check(PlayerGestures.seekTarget(110_000, 120_000, 540f, 1080f) == 119_750, "seek clamps 250ms before end");
        check(PlayerGestures.seekTarget(100_000, 3_600_000, 1080f, 1080f) == 190_000, "long video caps span at 90s");

        // 5. Left 26% vertical drag = brightness; Right 26% vertical drag = volume
        g.onDown(120, 1200);
        check(g.onMove(124, 1100, w, d) == PlayerGestures.MODE_BRIGHTNESS, "left edge drag adjusts brightness");
        check(g.onUp(124, 1000, d, 3500) == PlayerGestures.UP_LEVEL_END, "brightness release ends level");
        check(Math.abs(PlayerGestures.levelTarget(0.5f, -500f, 2000f, 0.05f) - 0.9545f) < 0.01f, "drag up increases brightness");
        check(PlayerGestures.levelTarget(0.1f, 800f, 2000f, 0.05f) == 0.05f, "brightness floor is 0.05");

        g.onDown(960, 1200);
        check(g.onMove(955, 1300, w, d) == PlayerGestures.MODE_VOLUME, "right edge drag adjusts volume");
        check(g.onUp(955, 1400, d, 4000) == PlayerGestures.UP_LEVEL_END, "volume release ends level");
        check(PlayerGestures.levelTarget(0.2f, 800f, 2000f, 0f) == 0f, "volume floor is 0");
        check(PlayerGestures.levelTarget(0.9f, -800f, 2000f, 0f) == 1f, "volume ceiling is 1");

        // 6. Center 48% vertical drag = episode switch
        g.onDown(540, 1200);
        check(g.onMove(542, 1050, w, d) == PlayerGestures.MODE_EPISODE, "center vertical drag is episode swipe");
        check(g.onUp(542, 950, d, 4500) == PlayerGestures.UP_EPISODE_NEXT, "swipe up advances episode");
        g.onDown(540, 900);
        check(g.onMove(540, 1060, w, d) == PlayerGestures.MODE_EPISODE, "center downward drag is episode swipe");
        check(g.onUp(540, 1200, d, 5000) == PlayerGestures.UP_EPISODE_PREV, "swipe down returns episode");

        // 7. Aspect-ratio fillScale math
        check(PlayerGestures.fillScale(1920, 1080, 1920, 1080) == 1f, "matching 16:9 needs no scale");
        float cinema = PlayerGestures.fillScale(1920, 1080, 2560, 1080);
        check(cinema > 1.32f && cinema < 1.35f, "21:9 cinema on 16:9 scales ~1.33x");
        float portraitOnTv = PlayerGestures.fillScale(1920, 1080, 1080, 1920);
        check(portraitOnTv == 2.2f, "extreme mismatch caps cleanly at 2.2x");
        check(PlayerGestures.fillScale(0, 1080, 1920, 1080) == 1f, "zero dimension returns 1x");

        // 8. SDK child recovery policy guardrails
        check(!SdkDigestBridge.Host.canRecover(true, 0, null), "timeout never recovers");
        check(!SdkDigestBridge.Host.canRecover(false, SdkDigestBridge.Host.MAX_RESTARTS, null), "cap enforced");
        check(!SdkDigestBridge.Host.canRecover(false, 0, new java.io.File("/nonexistent/libmetasec_ml.so")), "missing file never recovers");

        System.out.println("PLAYER_GESTURES_OK checks=" + checks);
    }
}
