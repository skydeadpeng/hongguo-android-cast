package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.view.View;
import org.json.JSONObject;

/** Screen orientation controller shared across TV & phone video players and soft-decoder layers.
 *  Fixes Issue #25: older Android 5.0–7.1 phones installing tvNative (or TV builds) can rotate
 *  players between landscape and portrait to watch vertical short dramas full-screen upright,
 *  while keeping real TVs in landscape by default unless explicitly switched. */
final class TvPlayerOrientation {
    static final int COMPACT_PORTRAIT_MAX_DP = 560;

    private TvPlayerOrientation() { }

    static boolean isPortraitPreference(Context context) {
        if (context == null) return false;
        try {
            return PlayerOptions.read(context).optBoolean("tvPortrait", false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void savePortraitPreference(Context context, boolean portrait) {
        if (context == null) return;
        try {
            PlayerOptions.update(context, new JSONObject().put("tvPortrait", portrait));
        } catch (Throwable ignored) { }
    }

    /** Pure geometry + configuration decision (JVM-testable). */
    static boolean computeIsLandscape(int rootWidth, int rootHeight, int configOrientation) {
        if (rootWidth > 0 && rootHeight > 0) {
            return rootWidth >= rootHeight;
        }
        return configOrientation != Configuration.ORIENTATION_PORTRAIT;
    }

    /** Decides whether the next toggle should request portrait (true) or sensor-landscape (false).
     *  Handles fixed-HDMI TVs that ignore PORTRAIT so a second press cleanly restores landscape. */
    static boolean shouldToggleToPortrait(boolean currentlyLandscape, int requestedOrientation) {
        boolean alreadyRequestedPortrait = requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            || requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            || requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT;
        boolean currentlyPortrait = !currentlyLandscape || alreadyRequestedPortrait;
        return !currentlyPortrait;
    }

    static int targetActivityOrientation(boolean portrait) {
        return portrait
            ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
    }

    static String buttonLabel(boolean currentlyLandscape) {
        return currentlyLandscape ? "竖屏" : "横屏";
    }

    static String buttonDescription(boolean currentlyLandscape) {
        return currentlyLandscape ? "切换竖屏播放" : "切换横屏播放";
    }

    /** True when a TV-flavor HUD is running in narrow portrait geometry (e.g. phone screen) and
     *  needs two-row compact option buttons so labels never wrap vertically or clip. */
    static boolean needsCompactTvPortraitHud(int widthPx, int heightPx, float density) {
        if (widthPx <= 0 || heightPx <= 0 || widthPx >= heightPx) return false;
        float d = density > 0f && Float.isFinite(density) ? density : 1f;
        return (widthPx / d) < COMPACT_PORTRAIT_MAX_DP;
    }

    static boolean isActivityLandscape(Activity activity, View root) {
        if (activity == null) return true;
        int w = root != null ? root.getWidth() : 0;
        int h = root != null ? root.getHeight() : 0;
        int cfg = activity.getResources().getConfiguration().orientation;
        return computeIsLandscape(w, h, cfg);
    }

    /** Applies saved portrait preference when PlayerActivity launches on TV builds. */
    static void applySavedOnStartup(Activity activity) {
        if (activity == null || !BuildConfig.IS_TV) return;
        if (isPortraitPreference(activity)) {
            activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        }
    }

    /** Toggles the Activity between portrait and sensor-landscape. Returns true if target is portrait. */
    static boolean toggle(Activity activity, View root, boolean persistOnTv) {
        if (activity == null) return false;
        boolean currentlyLandscape = isActivityLandscape(activity, root);
        boolean toPortrait = shouldToggleToPortrait(currentlyLandscape, activity.getRequestedOrientation());
        activity.setRequestedOrientation(targetActivityOrientation(toPortrait));
        if (persistOnTv && BuildConfig.IS_TV) {
            savePortraitPreference(activity, toPortrait);
        }
        return toPortrait;
    }
}
