package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.DisplayCutout;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

/** Unified fullscreen, display-cutout, and system-bar controller for all video player Activities.
 *  Fixes Issue #36: on Android 9 / Android 10 / HarmonyOS 2.0 (API 28–29) devices with a display
 *  cutout in system light mode, Window.setDecorFitsSystemWindows(false) (API 30+) does not exist;
 *  without SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
 *  SYSTEM_UI_FLAG_LAYOUT_STABLE on DecorView, PhoneWindow's mContentRoot (screen_simple.xml
 *  fitsSystemWindows=true) insets the player root by the cutout depth and exposes AppTheme's
 *  #F5F5F7 light windowBackground while the player HUD applies cutout safe insets a second time. */
final class PlayerFullscreen {
    interface SafeInsetsConsumer {
        void onSafeInsets(int left, int top, int right, int bottom);
    }

    private PlayerFullscreen() { }

    /** Pure JVM-testable systemUiVisibility bitmask for API < 30 edge-to-edge immersive video.
     *  Includes LAYOUT_STABLE | LAYOUT_FULLSCREEN | LAYOUT_HIDE_NAVIGATION so PhoneWindow's
     *  optional fitsSystemWindows on mContentRoot applies Insets.NONE on API 21–29. */
    static int legacyImmersiveSystemUiFlags(int sdkInt) {
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
        if (sdkInt >= 19) {
            flags |= View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        }
        return flags;
    }

    /** Configures pure-black background, transparent bars, short-edge cutout extension, and
     *  edge-to-edge fullscreen flags before setContentView(). */
    static void prepareWindow(Activity activity) {
        if (activity == null) return;
        Window window = activity.getWindow();
        if (window == null) return;
        window.setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        if (Build.VERSION.SDK_INT >= 21) {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
        }
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = window.getAttributes();
            if (lp.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES) {
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                window.setAttributes(lp);
            }
        }
        window.setFlags(
            WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
        }
        applyImmersive(activity);
    }

    /** Applies or restores edge-to-edge immersive fullscreen across onCreate, onResume,
     *  onConfigurationChanged, and onWindowFocusChanged(true) (after dialogs or shade pull-down). */
    static void applyImmersive(Activity activity) {
        if (activity == null) return;
        Window window = activity.getWindow();
        if (window == null) return;
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = window.getAttributes();
            if (lp.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES) {
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                window.setAttributes(lp);
            }
        }
        View decor = window.getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController ctrl = window.getInsetsController();
            if (ctrl != null) {
                ctrl.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                ctrl.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            } else if (decor != null) {
                decor.setSystemUiVisibility(legacyImmersiveSystemUiFlags(Build.VERSION.SDK_INT));
            }
        } else if (decor != null) {
            decor.setSystemUiVisibility(legacyImmersiveSystemUiFlags(Build.VERSION.SDK_INT));
        }
    }

    /** Installs a cutout & system-bar safe-area listener on a fullscreen player root or overlay
     *  across both API 30+ and API 28–29 (including dynamically attached overlays via rootWindowInsets). */
    static void installCutoutSafeInsets(View target, SafeInsetsConsumer consumer) {
        if (target == null || consumer == null) return;
        if (Build.VERSION.SDK_INT >= 30) {
            target.setOnApplyWindowInsetsListener((view, insets) -> {
                dispatchSafeInsets30(view, insets, consumer);
                return WindowInsets.CONSUMED;
            });
            target.post(() -> {
                WindowInsets root = target.getRootWindowInsets();
                if (root != null) dispatchSafeInsets30(target, root, consumer);
            });
        } else if (Build.VERSION.SDK_INT >= 28) {
            target.setOnApplyWindowInsetsListener((view, insets) -> {
                dispatchSafeInsets28(view, insets, consumer);
                return insets;
            });
            target.post(() -> {
                WindowInsets root = target.getRootWindowInsets();
                if (root != null) dispatchSafeInsets28(target, root, consumer);
            });
        }
        if (Build.VERSION.SDK_INT >= 20) {
            target.requestApplyInsets();
        }
    }

    private static void dispatchSafeInsets30(View view, WindowInsets insets, SafeInsetsConsumer consumer) {
        if (Build.VERSION.SDK_INT < 30 || insets == null) return;
        int mask = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout();
        android.graphics.Insets safe = insets.getInsets(mask);
        if (safe.left == 0 && safe.top == 0 && safe.right == 0 && safe.bottom == 0 && view != null) {
            WindowInsets root = view.getRootWindowInsets();
            if (root != null && root != insets) safe = root.getInsets(mask);
        }
        consumer.onSafeInsets(
            Math.max(0, safe.left), Math.max(0, safe.top),
            Math.max(0, safe.right), Math.max(0, safe.bottom));
    }

    private static void dispatchSafeInsets28(View view, WindowInsets insets, SafeInsetsConsumer consumer) {
        if (Build.VERSION.SDK_INT < 28 || insets == null) return;
        DisplayCutout cutout = insets.getDisplayCutout();
        if (cutout == null && view != null) {
            WindowInsets root = view.getRootWindowInsets();
            if (root != null && root != insets) cutout = root.getDisplayCutout();
        }
        consumer.onSafeInsets(
            cutout == null ? 0 : Math.max(0, cutout.getSafeInsetLeft()),
            cutout == null ? 0 : Math.max(0, cutout.getSafeInsetTop()),
            cutout == null ? 0 : Math.max(0, cutout.getSafeInsetRight()),
            cutout == null ? 0 : Math.max(0, cutout.getSafeInsetBottom()));
    }
}
