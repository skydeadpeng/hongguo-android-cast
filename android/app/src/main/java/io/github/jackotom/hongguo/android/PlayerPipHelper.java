package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Rational;

/** Phone Picture-in-Picture (API 26+) helper shared across all three players.
 *  Clamps aspect ratio strictly to Android's valid PiP envelope [1/2.39, 2.39] to avoid
 *  IllegalArgumentException on ultra-tall portrait short dramas or ultra-wide cinema clips. */
final class PlayerPipHelper {
    private static final double MIN_RATIO = 1.0 / 2.35;
    private static final double MAX_RATIO = 2.35;

    private PlayerPipHelper() {}

    /** Pure Java ratio calculation clamped to Android's accepted PiP envelope. */
    static int[] clampedAspectRatio(int videoWidth, int videoHeight) {
        if (videoWidth <= 0 || videoHeight <= 0) {
            return new int[]{16, 9};
        }
        double ratio = (double) videoWidth / (double) videoHeight;
        if (!Double.isFinite(ratio) || ratio <= 0d) return new int[]{16, 9};
        if (ratio < MIN_RATIO) return new int[]{100, 235};
        if (ratio > MAX_RATIO) return new int[]{235, 100};
        int num = Math.max(1, (int) Math.round(ratio * 1000.0));
        return new int[]{num, 1000};
    }

    static boolean isSupported(Activity activity) {
        if (activity == null || BuildConfig.IS_TV || Build.VERSION.SDK_INT < 26) return false;
        PackageManager pm = activity.getPackageManager();
        return pm != null && pm.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }

    static boolean isInPip(Activity activity) {
        return activity != null && Build.VERSION.SDK_INT >= 26 && activity.isInPictureInPictureMode();
    }

    static boolean enter(Activity activity, int videoWidth, int videoHeight) {
        if (!isSupported(activity) || activity.isFinishing() || activity.isDestroyed()) return false;
        if (Build.VERSION.SDK_INT < 26) return false;
        try {
            int[] ratio = clampedAspectRatio(videoWidth, videoHeight);
            PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder()
                .setAspectRatio(new Rational(ratio[0], ratio[1]));
            return activity.enterPictureInPictureMode(builder.build());
        } catch (RuntimeException ignored) {
            return false;
        }
    }
}
