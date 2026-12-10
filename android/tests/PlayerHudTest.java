package io.github.jackotom.hongguo.android;

import java.util.*;

/** Executes the production idle policy with a deterministic main-loop clock. */
public final class PlayerHudTest {
    static int checks;
    static void check(boolean value, String label) { checks++; if (!value) throw new AssertionError(label); }
    static final class Clock implements PlayerHud.Scheduler {
        long now; int hidden, shown; boolean visible = true; Runnable last;
        final Map<Runnable, Long> jobs = new HashMap<>();
        public void cancel(Runnable action) { jobs.remove(action); }
        public void later(Runnable action, long delay) { jobs.put(action, now + delay); last = action; }
        void advance(long millis) {
            long target = now + millis;
            while (!jobs.isEmpty()) {
                Map.Entry<Runnable, Long> first = Collections.min(jobs.entrySet(), Map.Entry.comparingByValue());
                if (first.getValue() > target) break;
                now = first.getValue(); Runnable work = first.getKey(); jobs.remove(work); work.run();
            }
            now = target;
        }
        PlayerHud hud() { return new PlayerHud(this, value -> { visible = value; if (value) shown++; else hidden++; }); }
    }
    public static void main(String[] args) {
        Clock c = new Clock(); PlayerHud h = c.hud();
        check(h.isVisible(), "initially visible");
        c.advance(20000); check(c.visible && c.jobs.isEmpty(), "no timer before real playback");
        h.playback(true); check(c.jobs.size() == 1, "playing schedules one timer");
        for (int i = 0; i < 7; i++) { c.advance(500); h.playback(true); }
        check(c.visible && c.jobs.size() == 1, "progress ticks do not replace the deadline");
        c.advance(499); check(c.visible, "visible until full four seconds");
        c.advance(1); check(!h.isVisible() && !c.visible && c.hidden == 1, "idle playback hides at exactly four seconds");
        c.advance(40000); check(c.hidden == 1 && c.jobs.isEmpty(), "hidden HUD does not schedule a busy loop");
        h.interact(); check(h.isVisible() && c.visible && c.jobs.size() == 1, "tap reveals and starts one new deadline");
        c.advance(3500); h.interact(); c.advance(3999); check(c.visible, "interaction resets the complete countdown");
        c.advance(1); check(!c.visible, "reset deadline eventually hides");
        check(!h.hideNow(), "hideNow on already hidden HUD is a no-op");
        h.interact(); check(h.isVisible() && c.jobs.size() == 1, "re-reveal arms timer before immediate hide");
        check(h.hideNow() && !h.isVisible() && !c.visible && c.jobs.isEmpty(), "hideNow immediately hides playing HUD and clears timer");
        h.interact(); check(h.isVisible() && c.visible && c.jobs.size() == 1, "tap after immediate hide reveals with fresh timer");
        h.playback(false); check(c.visible && c.jobs.isEmpty(), "pause/loading/dialog reveals and cancels");
        check(!h.hideNow() && h.isVisible() && c.visible, "hideNow never hides ineligible HUD");
        Runnable stale = c.last; stale.run(); check(c.visible, "late cancelled callback cannot hide a blocked HUD");
        c.advance(20000); check(c.visible, "blocked controls remain visible indefinitely");
        h.playback(true); h.suspend(); c.advance(20000);
        check(c.visible && c.jobs.isEmpty(), "activity pause cancels the timer and clears eligibility");
        check(!h.hideNow() && h.isVisible(), "suspended HUD refuses immediate hide");
        h.interact(); check(c.jobs.isEmpty(), "paused interaction cannot re-arm timer");
        h.playback(true); check(c.jobs.size() == 1, "resume gets a fresh deadline");
        h.destroy(); stale = c.last; c.advance(20000); stale.run();
        check(c.visible && c.jobs.isEmpty(), "destroy cancels and rejects late callbacks");
        int shown = c.shown; h.interact(); h.playback(true); h.suspend(); check(!h.hideNow(), "destroyed HUD ignores hideNow");
        check(c.shown == shown && c.jobs.isEmpty(), "destroyed HUD never mutates another surface");
        for (int i = 0; i < 20; i++) {
            Clock separate = new Clock(); PlayerHud player = separate.hud(); player.playback(true); separate.advance(PlayerHud.HIDE_DELAY_MS);
            check(!separate.visible, "each player owns its own timer " + i);
            player.playback(false); check(separate.visible, "completion/loading reveals after idle " + i);
        }
        // Issue #19 regression: slow software-decode startup (>4s) and unpausing ("关闭暂停") must auto-hide 4s after playback resumes.
        Clock softClock = new Clock(); PlayerHud softHud = softClock.hud();
        softHud.interact(); softHud.playback(false);
        softClock.advance(12000); check(softClock.visible && softClock.jobs.isEmpty(), "slow soft-decode buffering >4s keeps HUD visible without expiring timer");
        softHud.playback(true); softClock.advance(3999); check(softClock.visible, "HUD remains visible during 4s grace after soft-decode first frame");
        softClock.advance(1); check(!softClock.visible && !softHud.isVisible(), "HUD hides 4s after slow soft-decode buffering completes");
        softHud.playback(false); softClock.advance(15000); check(softClock.visible && softHud.isVisible(), "pausing soft decoder reveals and pins HUD");
        softHud.playback(true); softClock.advance(3999); check(softClock.visible, "unpausing soft decoder grants full 4s countdown");
        softClock.advance(1); check(!softClock.visible && !softHud.isVisible(), "unpausing soft decoder hides progress bar cleanly after 4s");
        Clock quietClock = new Clock(); PlayerHud quiet = quietClock.hud();
        quiet.playback(true); quietClock.advance(4000);
        quiet.beginQuietTransition(); quiet.playback(false); quiet.progress(); quietClock.advance(12000);
        check(!quiet.isVisible() && !quietClock.visible && quietClock.jobs.isEmpty(), "automatic episode loading stays hidden");
        quiet.playback(true); quietClock.advance(4000);
        check(!quiet.isVisible(), "automatic next episode starts without controls");
        quiet.interact(); check(quiet.isVisible(), "remote interaction restores controls");
        quiet.beginQuietTransition(); quiet.playback(false); quiet.interact();
        check(quiet.isVisible(), "user or error can reveal during automatic loading");
        quiet.playback(true); quietClock.advance(4000);
        check(!quiet.isVisible(), "normal idle policy resumes after interaction");
        System.out.println("PASS PlayerHudTest checks=" + checks + " actualProductionPolicy=true delayMs=4000 noNetwork=true deviceUntouched=true");
    }
}
