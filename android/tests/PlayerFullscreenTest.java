package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.DisplayCutout;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

/** Offline unit tests for PlayerFullscreen (Issue #36: HarmonyOS 2.0 / API 28–29 light-mode notch white bar). */
public final class PlayerFullscreenTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) {
        int phoneWindowLayoutFlags = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;

        // 1. Legacy systemUiVisibility flags across API levels
        int api18 = PlayerFullscreen.legacyImmersiveSystemUiFlags(18);
        check((api18 & phoneWindowLayoutFlags) == phoneWindowLayoutFlags, "API 18 disables PhoneWindow mContentRoot fitsSystemWindows");
        check((api18 & View.SYSTEM_UI_FLAG_LAYOUT_STABLE) != 0, "API 18 includes LAYOUT_STABLE");
        check((api18 & View.SYSTEM_UI_FLAG_FULLSCREEN) != 0, "API 18 includes FULLSCREEN");
        check((api18 & View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) != 0, "API 18 includes HIDE_NAVIGATION");
        check((api18 & View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY) == 0, "API 18 omits API 19 IMMERSIVE_STICKY");

        for (int sdk : new int[]{19, 21, 26, 28, 29, 30, 35}) {
            int flags = PlayerFullscreen.legacyImmersiveSystemUiFlags(sdk);
            check((flags & phoneWindowLayoutFlags) == phoneWindowLayoutFlags, "API " + sdk + " includes LAYOUT_FULLSCREEN | LAYOUT_HIDE_NAVIGATION");
            check((flags & View.SYSTEM_UI_FLAG_LAYOUT_STABLE) != 0, "API " + sdk + " includes LAYOUT_STABLE");
            check((flags & View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY) != 0, "API " + sdk + " includes IMMERSIVE_STICKY");
        }

        // 2. API 29 (HarmonyOS 2.0 / Huawei Mate 30 5G light mode) window preparation & focus recovery
        Build.VERSION.SDK_INT = 29;
        Activity api29Act = new Activity();
        Window w29 = api29Act.getWindow();
        w29.statusBarColor = 0xFFF5F5F7;
        w29.navigationBarColor = 0xFFFFFFFF;
        PlayerFullscreen.prepareWindow(api29Act);

        check(w29.background instanceof ColorDrawable && ((ColorDrawable) w29.background).getColor() == Color.BLACK,
            "API 29 replaces light #F5F5F7 windowBackground with pure #000000 black");
        check(w29.statusBarColor == Color.TRANSPARENT, "API 29 forces transparent statusBarColor");
        check(w29.navigationBarColor == Color.TRANSPARENT, "API 29 forces transparent navigationBarColor");
        check((w29.flags & WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS) != 0, "API 29 sets FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS");
        check((w29.flags & WindowManager.LayoutParams.FLAG_FULLSCREEN) != 0, "API 29 sets FLAG_FULLSCREEN");
        check((w29.flags & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0, "API 29 sets FLAG_KEEP_SCREEN_ON");
        check(w29.getAttributes().layoutInDisplayCutoutMode == WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES,
            "API 29 sets LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES before setContentView");
        check(w29.decorFitsSystemWindows, "API 29 never invokes API 30 setDecorFitsSystemWindows");
        int expected29 = PlayerFullscreen.legacyImmersiveSystemUiFlags(29);
        check(w29.getDecorView().getSystemUiVisibility() == expected29,
            "API 29 sets full 6-flag edge-to-edge immersive systemUiVisibility");

        // Simulate dialog dismissal / notification shade resetting systemUiVisibility on API 29
        w29.getDecorView().setSystemUiVisibility(0);
        w29.getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
        PlayerFullscreen.applyImmersive(api29Act);
        check(w29.getDecorView().getSystemUiVisibility() == expected29, "API 29 applyImmersive restores full layout+immersive flags");
        check(w29.getAttributes().layoutInDisplayCutoutMode == WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES,
            "API 29 applyImmersive restores SHORT_EDGES cutout mode");

        // 3. API 29 cutout safe-area listener (direct dispatch + dynamic overlay rootWindowInsets fallback)
        int[] box29 = new int[4];
        View root29 = new View();
        PlayerFullscreen.installCutoutSafeInsets(root29, (l, t, r, b) -> {
            box29[0] = l; box29[1] = t; box29[2] = r; box29[3] = b;
        });
        check(root29.insetRequests == 1, "API 29 requests initial window insets");
        // Portrait Mate 30 notch: 81px top
        root29.dispatchInsets(WindowInsets.withCutout(new DisplayCutout(0, 81, 0, 0)));
        check(box29[0] == 0 && box29[1] == 81 && box29[2] == 0 && box29[3] == 0, "API 29 portrait 81px top cutout");
        // Landscape Mate 30 notch: 81px left
        root29.dispatchInsets(WindowInsets.withCutout(new DisplayCutout(81, 0, 0, 0)));
        check(box29[0] == 81 && box29[1] == 0 && box29[2] == 0 && box29[3] == 0, "API 29 landscape 81px left cutout");
        // Dynamic sibling overlay (e.g. Media3VodLayer) reading rootWindowInsets when dispatched insets lost cutout
        int[] overlayBox = new int[4];
        View overlay29 = new View();
        overlay29.rootWindowInsets = WindowInsets.withCutout(new DisplayCutout(81, 0, 0, 0));
        PlayerFullscreen.installCutoutSafeInsets(overlay29, (l, t, r, b) -> {
            overlayBox[0] = l; overlayBox[1] = t; overlayBox[2] = r; overlayBox[3] = b;
        });
        overlay29.flushPosted();
        check(overlayBox[0] == 81 && overlayBox[1] == 0, "API 29 dynamic overlay picks up rootWindowInsets cutout on frame 0");

        // 4. API 30+ WindowInsetsController path + null-controller fallback
        Build.VERSION.SDK_INT = 34;
        Activity api34Act = new Activity();
        Window w34 = api34Act.getWindow();
        w34.controller = new WindowInsetsController();
        PlayerFullscreen.prepareWindow(api34Act);
        check(!w34.decorFitsSystemWindows, "API 34 sets setDecorFitsSystemWindows(false)");
        int expectedTypes = WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars();
        check((w34.controller.hiddenTypes & expectedTypes) == expectedTypes, "API 34 hides status & navigation bars via WindowInsetsController");
        check(w34.controller.behavior == WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
            "API 34 sets BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE");

        // Fallback when getInsetsController() returns null before DecorView attach
        Activity api34Early = new Activity();
        api34Early.getWindow().controller = null;
        PlayerFullscreen.applyImmersive(api34Early);
        check(api34Early.getWindow().getDecorView().getSystemUiVisibility() == PlayerFullscreen.legacyImmersiveSystemUiFlags(34),
            "API 34 falls back to legacy immersive flags when WindowInsetsController is null");

        int[] box34 = new int[4];
        View root34 = new View();
        PlayerFullscreen.installCutoutSafeInsets(root34, (l, t, r, b) -> {
            box34[0] = l; box34[1] = t; box34[2] = r; box34[3] = b;
        });
        WindowInsets ret34 = root34.dispatchInsets(WindowInsets.withBars(Insets.of(81, 0, 42, 0)));
        check(ret34 == WindowInsets.CONSUMED, "API 34 returns WindowInsets.CONSUMED");
        check(box34[0] == 81 && box34[1] == 0 && box34[2] == 42 && box34[3] == 0, "API 34 merges systemBars | displayCutout");

        // Null safety
        PlayerFullscreen.prepareWindow(null);
        PlayerFullscreen.applyImmersive(null);
        PlayerFullscreen.installCutoutSafeInsets(null, null);

        System.out.println("PLAYER_FULLSCREEN_OK checks=" + checks);
    }
}
