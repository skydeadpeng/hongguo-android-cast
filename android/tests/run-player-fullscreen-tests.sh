#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
TMP="$(mktemp -d -t hongguo-player-fullscreen.XXXXXX)"
trap 'rm -rf "$TMP"' EXIT

mkdir -p "$TMP/android/app" "$TMP/android/graphics/drawable" "$TMP/android/os" "$TMP/android/view" "$TMP/classes"

cat > "$TMP/android/os/Build.java" <<'STUB'
package android.os;
public final class Build { public static final class VERSION { public static int SDK_INT = 29; } }
STUB

cat > "$TMP/android/graphics/Color.java" <<'STUB'
package android.graphics;
public final class Color {
    public static final int BLACK = 0xFF000000;
    public static final int TRANSPARENT = 0x00000000;
}
STUB

cat > "$TMP/android/graphics/Insets.java" <<'STUB'
package android.graphics;
public final class Insets {
    public static final Insets NONE = new Insets(0, 0, 0, 0);
    public final int left, top, right, bottom;
    private Insets(int l, int t, int r, int b) { left = l; top = t; right = r; bottom = b; }
    public static Insets of(int l, int t, int r, int b) { return new Insets(l, t, r, b); }
}
STUB

cat > "$TMP/android/graphics/drawable/Drawable.java" <<'STUB'
package android.graphics.drawable;
public abstract class Drawable {}
STUB

cat > "$TMP/android/graphics/drawable/ColorDrawable.java" <<'STUB'
package android.graphics.drawable;
public class ColorDrawable extends Drawable {
    private final int color;
    public ColorDrawable(int color) { this.color = color; }
    public int getColor() { return color; }
}
STUB

cat > "$TMP/android/view/DisplayCutout.java" <<'STUB'
package android.view;
public final class DisplayCutout {
    private final int l, t, r, b;
    public DisplayCutout(int l, int t, int r, int b) { this.l = l; this.t = t; this.r = r; this.b = b; }
    public int getSafeInsetLeft() { return l; }
    public int getSafeInsetTop() { return t; }
    public int getSafeInsetRight() { return r; }
    public int getSafeInsetBottom() { return b; }
}
STUB

cat > "$TMP/android/view/WindowInsets.java" <<'STUB'
package android.view;
import android.graphics.Insets;
public final class WindowInsets {
    public static final WindowInsets CONSUMED = new WindowInsets(null, Insets.NONE);
    private final DisplayCutout cutout;
    private final Insets bars;
    private WindowInsets(DisplayCutout cutout, Insets bars) { this.cutout = cutout; this.bars = bars; }
    public static WindowInsets withCutout(DisplayCutout c) { return new WindowInsets(c, Insets.NONE); }
    public static WindowInsets withBars(Insets b) { return new WindowInsets(null, b); }
    public DisplayCutout getDisplayCutout() { return cutout; }
    public Insets getInsets(int typeMask) { return bars == null ? Insets.NONE : bars; }
    public static final class Type {
        public static int statusBars() { return 1; }
        public static int navigationBars() { return 2; }
        public static int systemBars() { return 3; }
        public static int displayCutout() { return 128; }
    }
}
STUB

cat > "$TMP/android/view/WindowInsetsController.java" <<'STUB'
package android.view;
public final class WindowInsetsController {
    public static final int BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE = 2;
    public int hiddenTypes;
    public int behavior;
    public void hide(int types) { hiddenTypes |= types; }
    public void setSystemBarsBehavior(int b) { behavior = b; }
}
STUB

cat > "$TMP/android/view/WindowManager.java" <<'STUB'
package android.view;
public interface WindowManager {
    final class LayoutParams {
        public static final int FLAG_KEEP_SCREEN_ON = 0x00000080;
        public static final int FLAG_FULLSCREEN = 0x00000400;
        public static final int FLAG_TRANSLUCENT_STATUS = 0x04000000;
        public static final int FLAG_TRANSLUCENT_NAVIGATION = 0x08000000;
        public static final int FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS = 0x80000000;
        public static final int LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT = 0;
        public static final int LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES = 1;
        public int layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
    }
}
STUB

cat > "$TMP/android/view/View.java" <<'STUB'
package android.view;
import java.util.ArrayList;
import java.util.List;
public class View {
    public static final int SYSTEM_UI_FLAG_HIDE_NAVIGATION = 0x00000002;
    public static final int SYSTEM_UI_FLAG_FULLSCREEN = 0x00000004;
    public static final int SYSTEM_UI_FLAG_LAYOUT_STABLE = 0x00000100;
    public static final int SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION = 0x00000200;
    public static final int SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN = 0x00000400;
    public static final int SYSTEM_UI_FLAG_IMMERSIVE_STICKY = 0x00001000;
    public interface OnApplyWindowInsetsListener {
        WindowInsets onApplyWindowInsets(View v, WindowInsets insets);
    }
    private int systemUiVisibility;
    private OnApplyWindowInsetsListener listener;
    private final List<Runnable> posted = new ArrayList<>();
    public WindowInsets rootWindowInsets;
    public int insetRequests;
    public void setSystemUiVisibility(int visibility) { this.systemUiVisibility = visibility; }
    public int getSystemUiVisibility() { return systemUiVisibility; }
    public void setOnApplyWindowInsetsListener(OnApplyWindowInsetsListener l) { this.listener = l; }
    public WindowInsets dispatchInsets(WindowInsets insets) {
        return listener != null ? listener.onApplyWindowInsets(this, insets) : insets;
    }
    public WindowInsets getRootWindowInsets() { return rootWindowInsets; }
    public void requestApplyInsets() { insetRequests++; }
    public boolean post(Runnable r) { if (r != null) posted.add(r); return true; }
    public void flushPosted() { List<Runnable> copy = new ArrayList<>(posted); posted.clear(); for (Runnable r : copy) r.run(); }
}
STUB

cat > "$TMP/android/view/Window.java" <<'STUB'
package android.view;
import android.graphics.drawable.Drawable;
public class Window {
    public Drawable background;
    public int flags;
    public int statusBarColor;
    public int navigationBarColor;
    public boolean decorFitsSystemWindows = true;
    public WindowInsetsController controller;
    private final WindowManager.LayoutParams attrs = new WindowManager.LayoutParams();
    private final View decor = new View();
    public void setBackgroundDrawable(Drawable d) { background = d; }
    public void addFlags(int f) { flags |= f; }
    public void clearFlags(int f) { flags &= ~f; }
    public void setFlags(int f, int mask) { flags = (flags & ~mask) | (f & mask); }
    public void setStatusBarColor(int c) { statusBarColor = c; }
    public void setNavigationBarColor(int c) { navigationBarColor = c; }
    public WindowManager.LayoutParams getAttributes() { return attrs; }
    public void setAttributes(WindowManager.LayoutParams a) { attrs.layoutInDisplayCutoutMode = a.layoutInDisplayCutoutMode; }
    public View getDecorView() { return decor; }
    public void setDecorFitsSystemWindows(boolean fit) { decorFitsSystemWindows = fit; }
    public WindowInsetsController getInsetsController() { return controller; }
}
STUB

cat > "$TMP/android/app/Activity.java" <<'STUB'
package android.app;
import android.view.Window;
public class Activity {
    private final Window window = new Window();
    public Window getWindow() { return window; }
}
STUB

SRC="$ROOT/app/src/main/java/io/github/jackotom/hongguo/android"
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 17 -target 17 -d "$TMP/classes" \
    "$TMP/android/os/Build.java" \
    "$TMP/android/graphics/Color.java" \
    "$TMP/android/graphics/Insets.java" \
    "$TMP/android/graphics/drawable/Drawable.java" \
    "$TMP/android/graphics/drawable/ColorDrawable.java" \
    "$TMP/android/view/DisplayCutout.java" \
    "$TMP/android/view/WindowInsets.java" \
    "$TMP/android/view/WindowInsetsController.java" \
    "$TMP/android/view/WindowManager.java" \
    "$TMP/android/view/View.java" \
    "$TMP/android/view/Window.java" \
    "$TMP/android/app/Activity.java" \
    "$SRC/PlayerFullscreen.java" \
    "$ROOT/tests/PlayerFullscreenTest.java"

"$JAVA_HOME/bin/java" -cp "$TMP/classes" io.github.jackotom.hongguo.android.PlayerFullscreenTest
