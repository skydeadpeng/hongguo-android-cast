package io.github.jackotom.hongguo.android;

/** Verifies real IptvPlayerActivity TV HUD focus & D-pad navigation against deterministic doubles. */
public final class IptvPlayerHudFocusTest {
    private static int checks;

    private static void check(boolean cond, String label) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + label);
    }

    private static void down(IptvHudHarness h, int keyCode) {
        h.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
        h.main.flushPosted();
    }

    private static void press(IptvHudHarness h, int keyCode) {
        h.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
        h.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
        h.main.flushPosted();
    }

    public static void main(String[] args) {
        // 1. Static policy truth table
        check(IptvHudHarness.shouldRestoreTvHudFocus(false, false), "hidden -> visible restores focus");
        check(IptvHudHarness.shouldRestoreTvHudFocus(false, true), "hidden -> visible restores focus defensively");
        check(IptvHudHarness.shouldRestoreTvHudFocus(true, false), "visible without focus recovers focus");
        check(!IptvHudHarness.shouldRestoreTvHudFocus(true, true), "visible with existing HUD focus never steals focus");

        // 2. TV HUD reveal focuses drawerBtn, then DPAD_RIGHT/LEFT/UP/DOWN move freely without snapping back
        IptvHudHarness h = new IptvHudHarness();
        h.active = true;
        h.prepared = true;
        h.updateHudEligibility();
        check(h.topBar.visibility == View.GONE && h.bottomBar.visibility == View.GONE, "TV starts clean hidden before MENU");

        down(h, KeyEvent.KEYCODE_MENU);
        check(h.topBar.visibility == View.VISIBLE && h.bottomBar.visibility == View.VISIBLE, "MENU reveals HUD");
        check(h.drawerBtn.hasFocus(), "initial HUD reveal focuses drawerBtn");

        down(h, KeyEvent.KEYCODE_DPAD_RIGHT);
        check(h.epgBtn.hasFocus(), "DPAD_RIGHT moves focus from drawerBtn to epgBtn (does not snap back)");
        down(h, KeyEvent.KEYCODE_DPAD_RIGHT);
        check(h.favBtn.hasFocus(), "DPAD_RIGHT moves focus to favBtn");
        down(h, KeyEvent.KEYCODE_DPAD_RIGHT);
        check(h.sleepBtn.hasFocus(), "DPAD_RIGHT moves focus to sleepBtn");
        down(h, KeyEvent.KEYCODE_DPAD_RIGHT);
        check(h.deleteLineBtn.hasFocus(), "DPAD_RIGHT moves focus to deleteLineBtn");
        down(h, KeyEvent.KEYCODE_DPAD_RIGHT);
        check(h.deleteBtn.hasFocus(), "DPAD_RIGHT moves focus to deleteBtn");

        down(h, KeyEvent.KEYCODE_DPAD_LEFT);
        check(h.deleteLineBtn.hasFocus(), "DPAD_LEFT returns to deleteLineBtn");
        h.drawerBtn.requestFocus();
        down(h, KeyEvent.KEYCODE_DPAD_LEFT);
        check(h.nextBtn.hasFocus(), "DPAD_LEFT from drawerBtn moves to nextBtn");
        down(h, KeyEvent.KEYCODE_DPAD_LEFT);
        check(h.reloadBtn.hasFocus(), "DPAD_LEFT moves to reloadBtn");
        down(h, KeyEvent.KEYCODE_DPAD_LEFT);
        check(h.prevBtn.hasFocus(), "DPAD_LEFT moves to prevBtn");

        // 3. DPAD_UP jumps to topBar, DPAD_LEFT/RIGHT navigate topBar, DPAD_DOWN returns to bottomBar
        down(h, KeyEvent.KEYCODE_DPAD_UP);
        check(h.backBtn.hasFocus(), "DPAD_UP from left bottom button moves to topBar backBtn");
        down(h, KeyEvent.KEYCODE_DPAD_RIGHT);
        check(h.lineBtn.hasFocus(), "DPAD_RIGHT in topBar moves to lineBtn");
        down(h, KeyEvent.KEYCODE_DPAD_RIGHT);
        check(h.ratioBtn.hasFocus(), "DPAD_RIGHT in topBar moves to ratioBtn");
        down(h, KeyEvent.KEYCODE_DPAD_DOWN);
        check(h.deleteBtn.hasFocus(), "DPAD_DOWN from topBar returns to bottomBar");

        // 4. Button interaction / MENU aspect cycle keeps focus on current HUD button and resets idle timer
        h.favBtn.requestFocus();
        h.main.advance(3500);
        check(h.topBar.visibility == View.VISIBLE && h.favBtn.hasFocus(), "still visible before 4s");
        h.hud.interact();
        h.main.flushPosted();
        check(h.favBtn.hasFocus(), "button click hud.interact() does not steal focus back to drawerBtn");
        h.main.advance(3500);
        check(h.topBar.visibility == View.VISIBLE && h.favBtn.hasFocus(), "interaction reset the 4s auto-hide timer");
        down(h, KeyEvent.KEYCODE_MENU);
        check(h.aspectCycles == 1 && h.favBtn.hasFocus(), "MENU while visible cycles aspect ratio without stealing focus");

        // 5. Focused button becomes GONE/disabled -> next HUD interaction recovers focus to drawerBtn
        h.lineBtn.requestFocus();
        h.lineBtn.enabled = false;
        h.hud.interact();
        h.main.flushPosted();
        check(h.drawerBtn.hasFocus(), "disabled focused button recovers focus cleanly to drawerBtn");
        h.lineBtn.enabled = true;

        // 6. Opening channel drawer hides topBar/bottomBar behind scrim and traps LEFT/RIGHT inside drawer
        h.drawerOpen = true;
        h.drawerOverlay.setVisibility(View.VISIBLE);
        h.hud.suspend();
        h.main.flushPosted();
        check(h.topBar.visibility == View.GONE && h.bottomBar.visibility == View.GONE, "open drawer hides HUD behind overlay so focus cannot escape");

        h.drawerChannelList.requestFocus();
        down(h, KeyEvent.KEYCODE_DPAD_RIGHT);
        check(h.drawerChannelList.hasFocus(), "DPAD_RIGHT in channel list clamps inside drawer");
        down(h, KeyEvent.KEYCODE_DPAD_LEFT);
        check(h.drawerGroupList.hasFocus(), "DPAD_LEFT in channel list moves to group list");
        down(h, KeyEvent.KEYCODE_DPAD_LEFT);
        check(h.drawerGroupList.hasFocus(), "DPAD_LEFT in group list clamps inside drawer");
        h.drawerChannels.clear();
        down(h, KeyEvent.KEYCODE_DPAD_RIGHT);
        check(h.drawerGroupList.hasFocus(), "DPAD_RIGHT in group list stays when channel list is empty");
        h.drawerChannels.add("CCTV-1");
        down(h, KeyEvent.KEYCODE_DPAD_RIGHT);
        check(h.drawerChannelList.hasFocus(), "DPAD_RIGHT in group list moves to non-empty channel list");

        // 7. Closing drawer restores HUD and puts focus on drawerBtn, then BACK hides HUD without finishing
        h.closeChannelDrawer();
        h.main.flushPosted();
        check(!h.drawerOpen && h.topBar.visibility == View.VISIBLE && h.drawerBtn.hasFocus(), "closing drawer reveals HUD and focuses drawerBtn");
        press(h, KeyEvent.KEYCODE_BACK);
        check(h.finishes == 0 && h.topBar.visibility == View.GONE && h.bottomBar.visibility == View.GONE, "first BACK hides TV HUD");

        // 8. Hidden HUD shortcuts: UP/DOWN zap, RIGHT switches line, INFO opens HUD with drawerBtn focused
        down(h, KeyEvent.KEYCODE_DPAD_UP);
        check(h.lastZap == -1 && h.topBar.visibility == View.GONE, "hidden DPAD_UP zaps previous channel");
        down(h, KeyEvent.KEYCODE_DPAD_DOWN);
        check(h.lastZap == 1 && h.topBar.visibility == View.GONE, "hidden DPAD_DOWN zaps next channel");
        down(h, KeyEvent.KEYCODE_DPAD_RIGHT);
        check(h.lineSwitches == 1 && h.topBar.visibility == View.GONE, "hidden DPAD_RIGHT switches line");
        down(h, KeyEvent.KEYCODE_INFO);
        check(h.topBar.visibility == View.VISIBLE && h.drawerBtn.hasFocus(), "INFO reveals HUD and focuses drawerBtn");
        h.main.advance(PlayerHud.HIDE_DELAY_MS);
        check(h.topBar.visibility == View.GONE, "idle HUD auto-hides after 4s");
        press(h, KeyEvent.KEYCODE_BACK);
        check(h.finishes == 1, "BACK when HUD hidden exits player");

        System.out.println("PASS IptvPlayerHudFocusTest checks=" + checks + " actualActivityMethods=true tvFocusRetention=true drawerTrap=true");
    }
}
