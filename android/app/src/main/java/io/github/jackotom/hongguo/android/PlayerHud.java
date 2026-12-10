package io.github.jackotom.hongguo.android;

/** Main-thread-only idle policy. Media and Activity state decide when hiding is allowed. */
final class PlayerHud {
    static final long HIDE_DELAY_MS = 4000;
    interface Scheduler { void cancel(Runnable action); void later(Runnable action, long delay); }
    interface Surface { void visible(boolean visible); }
    private final Scheduler scheduler;
    private final Surface surface;
    private boolean eligible, visible = true, destroyed, quietTransition;
    void beginQuietTransition() {
        if (destroyed) return;
        quietTransition = true; eligible = false; scheduler.cancel(hide);
        visible = false; surface.visible(false);
    }
    void endQuietTransition() { quietTransition = false; }
    void progress() { if (!quietTransition) interact(); }
    private final Runnable hide;
    PlayerHud(Scheduler scheduler, Surface surface) {
        this.scheduler = scheduler; this.surface = surface;
        hide = () -> { if (!destroyed && eligible && visible) { visible = false; surface.visible(false); } };
    }
    boolean isVisible() { return visible; }
    boolean hideNow() {
        if (destroyed || !eligible || !visible) return false;
        scheduler.cancel(hide);
        visible = false;
        surface.visible(false);
        return true;
    }
    void playback(boolean canHide) {
        if (destroyed) return;
        if (quietTransition) {
            if (canHide) { quietTransition = false; eligible = true; }
            return;
        }
        if (eligible == canHide) return;
        eligible = canHide;
        if (!canHide) reveal();
        else if (visible) schedule();
    }
    void interact() { if (!destroyed) { quietTransition = false; reveal(); if (eligible) schedule(); } }
    void suspend() { if (!destroyed) { quietTransition = false; eligible = false; reveal(); } }
    void destroy() { destroyed = true; eligible = false; scheduler.cancel(hide); }
    private void reveal() { scheduler.cancel(hide); visible = true; surface.visible(true); }
    private void schedule() { scheduler.cancel(hide); scheduler.later(hide, HIDE_DELAY_MS); }
}
