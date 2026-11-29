package io.github.jackotom.hongguo.android;

/** Pure gesture classification and aspect-ratio math for PlayerActivity (JVM-testable). */
final class PlayerGestures {
    static final int MODE_NONE = 0;
    static final int MODE_SEEK = 1;
    static final int MODE_BRIGHTNESS = 2;
    static final int MODE_VOLUME = 3;
    static final int MODE_EPISODE = 4;
    static final int MODE_BOOST = 5;

    static final int UP_NONE = 0;
    static final int UP_SINGLE_TAP = 1;
    static final int UP_DOUBLE_TAP = 2;
    static final int UP_EPISODE_NEXT = 3;
    static final int UP_EPISODE_PREV = 4;
    static final int UP_SEEK_COMMIT = 5;
    static final int UP_BOOST_END = 6;
    static final int UP_LEVEL_END = 7;

    static final long LONG_PRESS_MS = 450L;
    static final long DOUBLE_TAP_MS = 260L;
    static final float EDGE_ZONE_RATIO = 0.26f;

    private float downX, downY, lastTapX, lastTapY;
    private long lastTapAt;
    private int mode = MODE_NONE;
    private boolean active;

    int mode() { return mode; }
    boolean active() { return active; }

    void onDown(float x, float y) {
        downX = x; downY = y;
        mode = MODE_NONE;
        active = true;
    }

    /** Activates temporary 2x boost if finger stayed still until the long-press timer fired. */
    boolean tryStartBoost() {
        if (!active || mode != MODE_NONE) return false;
        mode = MODE_BOOST;
        return true;
    }

    /** Classifies continuous drag motion; returns current mode (MODE_NONE while still within slop). */
    int onMove(float x, float y, float width, float density) {
        if (!active) return MODE_NONE;
        if (mode == MODE_BOOST) return MODE_BOOST;
        float dx = x - downX, dy = y - downY;
        float dragSlop = Math.max(12f, 20f * density);
        if (mode == MODE_NONE) {
            if (Math.abs(dx) < dragSlop && Math.abs(dy) < dragSlop) return MODE_NONE;
            if (Math.abs(dx) >= Math.abs(dy) * 1.4f) {
                mode = MODE_SEEK;
            } else if (Math.abs(dy) >= Math.abs(dx) * 1.4f) {
                if (width > 0f && downX < width * EDGE_ZONE_RATIO) mode = MODE_BRIGHTNESS;
                else if (width > 0f && downX > width * (1f - EDGE_ZONE_RATIO)) mode = MODE_VOLUME;
                else mode = MODE_EPISODE;
            }
        }
        return mode;
    }

    int onUp(float x, float y, float density, long nowMs) {
        if (!active) return UP_NONE;
        active = false;
        int currentMode = mode;
        mode = MODE_NONE;
        if (currentMode == MODE_BOOST) return UP_BOOST_END;
        if (currentMode == MODE_SEEK) return UP_SEEK_COMMIT;
        if (currentMode == MODE_BRIGHTNESS || currentMode == MODE_VOLUME) return UP_LEVEL_END;
        float dx = x - downX, dy = y - downY;
        float episodeSlop = 72f * density;
        if (Math.abs(dy) >= episodeSlop && Math.abs(dy) >= Math.abs(dx) * 2f) {
            lastTapAt = 0;
            return dy < 0f ? UP_EPISODE_NEXT : UP_EPISODE_PREV;
        }
        float tapSlop = 18f * density;
        if (Math.abs(dx) <= tapSlop && Math.abs(dy) <= tapSlop) {
            float doubleTapSlop = 40f * density;
            if (lastTapAt > 0 && nowMs >= lastTapAt && nowMs - lastTapAt <= DOUBLE_TAP_MS
                && Math.abs(x - lastTapX) <= doubleTapSlop && Math.abs(y - lastTapY) <= doubleTapSlop) {
                lastTapAt = 0;
                return UP_DOUBLE_TAP;
            }
            lastTapAt = nowMs; lastTapX = x; lastTapY = y;
            return UP_SINGLE_TAP;
        }
        return UP_NONE;
    }

    int onCancel() {
        int previous = mode;
        active = false;
        mode = MODE_NONE;
        return previous == MODE_BOOST ? UP_BOOST_END : UP_NONE;
    }

    float deltaX(float x) { return x - downX; }
    float deltaY(float y) { return y - downY; }

    /** Computes target seek position for horizontal scrub drag. */
    static int seekTarget(int startPosMs, int durationMs, float dx, float width) {
        if (durationMs <= 500) return Math.max(0, startPosMs);
        float span = Math.max(30_000f, Math.min(90_000f, durationMs * 0.5f));
        float ratio = dx / Math.max(320f, width);
        int target = startPosMs + Math.round(ratio * span);
        return Math.max(0, Math.min(Math.max(0, durationMs - 250), target));
    }

    /** Computes adjusted 0..1 level for vertical edge drag (drag up increases level). */
    static float levelTarget(float startLevel, float dy, float height, float minLevel) {
        float span = Math.max(180f, height * 0.55f);
        float next = startLevel + (-dy / span);
        return Math.max(minLevel, Math.min(1f, next));
    }

    /** Center-crop uniform scale factor to fill container without distorting aspect ratio. */
    static float fillScale(int containerW, int containerH, int videoW, int videoH) {
        if (containerW <= 0 || containerH <= 0 || videoW <= 0 || videoH <= 0) return 1f;
        float containerAspect = (float) containerW / (float) containerH;
        float videoAspect = (float) videoW / (float) videoH;
        float ratio = containerAspect > videoAspect ? containerAspect / videoAspect : videoAspect / containerAspect;
        if (!Float.isFinite(ratio) || ratio <= 1.01f) return 1f;
        return Math.min(2.2f, ratio);
    }
}
