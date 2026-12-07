#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
SRC="$ROOT/android/app/src/main/java/io/github/jackotom/hongguo/android"
ACTIVITY="$SRC/IptvPlayerActivity.java"
TMP="$(mktemp -d -t hongguo-iptv-hud-tests.XXXXXX)"
trap 'rm -rf "$TMP"' EXIT

python3 - "$ACTIVITY" "$TMP/IptvHudHarness.java" <<'PY'
from pathlib import Path
import re, sys

source = Path(sys.argv[1]).read_text()

def method(name):
    m = re.search(r'(?m)^    (?:@Override )?(?:(?:private|public|protected|static) )+[^\n{]*\b' + re.escape(name) + r'\([^;\n]*\)\s*\{', source)
    if not m:
        raise SystemExit('Missing actual IptvPlayerActivity method: ' + name)
    start = m.start()
    brace = source.index('{', m.start())
    depth = 0
    quote = None
    escaped = False
    comment = None
    i = brace
    while i < len(source):
        ch = source[i]
        pair = source[i:i+2]
        if comment == 'line':
            if ch == '\n':
                comment = None
        elif comment == 'block':
            if pair == '*/':
                comment = None
                i += 1
        elif quote:
            if escaped:
                escaped = False
            elif ch == '\\':
                escaped = True
            elif ch == quote:
                quote = None
        elif pair == '//':
            comment = 'line'
            i += 1
        elif pair == '/*':
            comment = 'block'
            i += 1
        elif ch in ('"', "'"):
            quote = ch
        elif ch == '{':
            depth += 1
        elif ch == '}':
            depth -= 1
            if depth == 0:
                return source[start:i+1].replace('private ', '', 1)
        i += 1
    raise SystemExit('Unclosed real method: ' + name)

hud_start = source.index('        hud = new PlayerHud(')
hud_end = source.index('        applySafeInsets();', hud_start)
hud_setup = source[hud_start:hud_end]

extracted = '\n'.join(method(n) for n in [
    'shouldRestoreTvHudFocus',
    'hasHudFocus',
    'isDescendantOf',
    'updateHudEligibility',
    'closeChannelDrawer',
    'keyCodeToDigit',
    'dispatchKeyEvent',
])

harness = '''package io.github.jackotom.hongguo.android;

import java.util.*;

final class BuildConfig { static final boolean IS_TV = true; }

final class KeyEvent {
    static final int ACTION_DOWN = 0, ACTION_UP = 1;
    static final int KEYCODE_0 = 7, KEYCODE_9 = 16, KEYCODE_NUMPAD_0 = 144, KEYCODE_NUMPAD_9 = 153;
    static final int KEYCODE_BACK = 4, KEYCODE_DPAD_UP = 19, KEYCODE_DPAD_DOWN = 20, KEYCODE_DPAD_LEFT = 21, KEYCODE_DPAD_RIGHT = 22, KEYCODE_DPAD_CENTER = 23, KEYCODE_ENTER = 66, KEYCODE_NUMPAD_ENTER = 160, KEYCODE_MENU = 82, KEYCODE_INFO = 165, KEYCODE_SETTINGS = 176, KEYCODE_CHANNEL_UP = 166, KEYCODE_CHANNEL_DOWN = 167;
    final int action, code;
    KeyEvent(int action, int code) { this.action = action; this.code = code; }
    int getAction() { return action; }
    int getKeyCode() { return code; }
}

final class MainLoop {
    long now;
    final Map<Runnable, Long> jobs = new HashMap<>();
    final Deque<Runnable> posted = new ArrayDeque<>();
    void removeCallbacks(Runnable r) { jobs.remove(r); }
    void postDelayed(Runnable r, long delay) { jobs.put(r, now + delay); }
    void post(Runnable r) { posted.addLast(r); }
    void flushPosted() {
        int guard = 0;
        while (!posted.isEmpty() && guard++ < 64) {
            posted.removeFirst().run();
        }
    }
    void advance(long delta) {
        long target = now + delta;
        while (!jobs.isEmpty()) {
            Map.Entry<Runnable, Long> item = Collections.min(jobs.entrySet(), Map.Entry.comparingByValue());
            if (item.getValue() > target) break;
            now = item.getValue();
            Runnable r = item.getKey();
            jobs.remove(r);
            r.run();
            flushPosted();
        }
        now = target;
        flushPosted();
    }
}

class View implements android.view.ViewParent {
    static final int VISIBLE = 0, GONE = 8;
    static View focused;
    static MainLoop loop;
    final String name;
    View parent;
    final List<View> children = new ArrayList<>();
    int visibility = VISIBLE;
    boolean focusable = true;
    boolean enabled = true;

    View(String name) { this.name = name; }
    void addChild(View child) { child.parent = this; children.add(child); }
    android.view.ViewParent getParent() { return parent; }
    void setVisibility(int vis) {
        int prev = visibility;
        visibility = vis;
        if (vis != VISIBLE && focused != null && isAncestorOf(focused)) {
            focused = null;
        } else if (prev != VISIBLE && vis == VISIBLE && focused == null && "topBar".equals(name) && !children.isEmpty()) {
            // Simulate Android ViewRootImpl auto-focusing the first focusable child when topBar becomes visible.
            children.get(0).requestFocus();
        }
    }
    int getVisibility() { return visibility; }
    boolean isShown() {
        for (View c = this; c != null; c = c.parent) {
            if (c.visibility != VISIBLE) return false;
        }
        return true;
    }
    boolean isFocusable() { return focusable; }
    boolean isEnabled() { return enabled; }
    boolean requestFocus() {
        if (!focusable || !enabled || !isShown()) return false;
        focused = this;
        return true;
    }
    boolean hasFocus() { return focused == this; }
    View findFocus() {
        if (focused != null && isAncestorOf(focused)) return focused;
        return null;
    }
    private boolean isAncestorOf(View candidate) {
        for (View c = candidate; c != null; c = c.parent) {
            if (c == this) return true;
        }
        return false;
    }
    void post(Runnable r) { loop.post(r); }
}

class IptvActivityBase {
    final MainLoop main = new MainLoop();
    final View root = new View("root");
    final View topBar = new View("topBar");
    final View bottomBar = new View("bottomBar");
    final View bottomScroll = new View("bottomScroll");
    final View bottomRow = new View("bottomRow");
    final View drawerOverlay = new View("drawerOverlay");
    final View drawerGroupList = new View("drawerGroupList");
    final View drawerChannelList = new View("drawerChannelList");
    final View backBtn = new View("backBtn");
    final View lineBtn = new View("lineBtn");
    final View ratioBtn = new View("ratioBtn");
    final View prevBtn = new View("prevBtn");
    final View reloadBtn = new View("reloadBtn");
    final View nextBtn = new View("nextBtn");
    final View drawerBtn = new View("drawerBtn");
    final View epgBtn = new View("epgBtn");
    final View favBtn = new View("favBtn");
    final View sleepBtn = new View("sleepBtn");
    final View deleteLineBtn = new View("deleteLineBtn");
    final View deleteBtn = new View("deleteBtn");

    final List<View> topButtons = Arrays.asList(backBtn, lineBtn, ratioBtn);
    final List<View> bottomButtons = Arrays.asList(prevBtn, reloadBtn, nextBtn, drawerBtn, epgBtn, favBtn, sleepBtn, deleteLineBtn, deleteBtn);

    IptvActivityBase() {
        View.loop = main;
        View.focused = null;
        root.focusable = false;
        topBar.focusable = false;
        bottomBar.focusable = false;
        bottomScroll.focusable = false;
        bottomRow.focusable = false;
        drawerOverlay.focusable = false;
        drawerOverlay.visibility = View.GONE;
        root.addChild(topBar);
        root.addChild(bottomBar);
        root.addChild(drawerOverlay);
        for (View b : topButtons) topBar.addChild(b);
        bottomBar.addChild(bottomScroll);
        bottomScroll.addChild(bottomRow);
        for (View b : bottomButtons) bottomRow.addChild(b);
        drawerOverlay.addChild(drawerGroupList);
        drawerOverlay.addChild(drawerChannelList);
    }

    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        View cur = root.findFocus();
        int code = event.getKeyCode();
        int ti = topButtons.indexOf(cur);
        int bi = bottomButtons.indexOf(cur);
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (bi >= 0 && bi + 1 < bottomButtons.size()) return bottomButtons.get(bi + 1).requestFocus();
            if (ti >= 0 && ti + 1 < topButtons.size()) return topButtons.get(ti + 1).requestFocus();
        } else if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (bi > 0) return bottomButtons.get(bi - 1).requestFocus();
            if (ti > 0) return topButtons.get(ti - 1).requestFocus();
        } else if (code == KeyEvent.KEYCODE_DPAD_UP) {
            if (bi >= 0) {
                int target = bi <= 2 ? 0 : (bi <= 6 ? 1 : 2);
                return topButtons.get(target).requestFocus();
            }
        } else if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (ti >= 0) {
                int target = ti == 0 ? 0 : (ti == 1 ? 3 : bottomButtons.size() - 1);
                return bottomButtons.get(target).requestFocus();
            }
        }
        return false;
    }
}

final class IptvHudHarness extends IptvActivityBase {
    PlayerHud hud;
    boolean active, prepared, destroyed, drawerOpen, screenLocked, playingCatchup;
    int hudDialogs, finishes, lastZap, lineSwitches, aspectCycles, drawerOpens;
    final StringBuilder digitBuffer = new StringBuilder();
    final List<String> drawerChannels = new ArrayList<>();

    IptvHudHarness() {
        HUD_SETUP
        main.flushPosted();
    }

    boolean casting() { return false; }
    void setScreenLocked(boolean locked) { screenLocked = locked; }
    void cancelDigitInput() { digitBuffer.setLength(0); }
    void appendChannelDigit(int digit) { digitBuffer.append(digit); }
    void commitDigitChannel() { digitBuffer.setLength(0); }
    void finish() { finishes++; }
    void zap(int delta) { lastZap = delta; }
    void seekCatchupRelative(long delta) {}
    void toggleCatchupPlayPause() {}
    void openChannelDrawer() { drawerOpens++; drawerOpen = true; drawerOverlay.setVisibility(View.VISIBLE); hud.suspend(); }
    void switchNextLine() { lineSwitches++; }
    void cycleAspectRatio() { aspectCycles++; }

    EXTRACTED_METHODS
}
'''

harness = harness.replace('HUD_SETUP', hud_setup).replace('EXTRACTED_METHODS', extracted)
Path(sys.argv[2]).write_text(harness)
PY

mkdir -p "$TMP/android/view" "$TMP/classes"
cat > "$TMP/android/view/ViewParent.java" <<'EOF'
package android.view;
public interface ViewParent {}
EOF

"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 17 -target 17 -d "$TMP/classes" \
  "$TMP/android/view/ViewParent.java" \
  "$SRC/PlayerHud.java" \
  "$TMP/IptvHudHarness.java" \
  "$ROOT/android/tests/IptvPlayerHudFocusTest.java"

"$JAVA_HOME/bin/java" -cp "$TMP/classes" io.github.jackotom.hongguo.android.IptvPlayerHudFocusTest
