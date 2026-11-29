package io.github.jackotom.hongguo.android;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

/** Checks and opens system background/battery settings that keep casting alive in other apps. */
final class CastBackgroundGuard {
    private CastBackgroundGuard() { }

    static boolean isIgnoringBatteryOptimizations(Context context) {
        if (context == null || Build.VERSION.SDK_INT < 23) return true;
        try {
            PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            return power == null || power.isIgnoringBatteryOptimizations(context.getPackageName());
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    static boolean notificationsEnabled(Context context) {
        if (context == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
            if (Build.VERSION.SDK_INT >= 24) {
                NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
                if (manager != null) return manager.areNotificationsEnabled();
            }
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    static String summary(Context context) {
        boolean batteryFree = isIgnoringBatteryOptimizations(context);
        boolean notify = notificationsEnabled(context);
        return "后台保活：电池省电=" + (batteryFree ? "已放行（无限制）" : "受限（切其他应用可能冻结下一集）")
            + "；通知权限=" + (notify ? "已开启" : "未开启");
    }

    static String buttonLabel(Context context) {
        return isIgnoringBatteryOptimizations(context) ? "后台保活：已放行" : "后台保活：关闭省电限制";
    }

    static boolean openBatterySettings(Activity activity) {
        if (activity == null) return false;
        if (Build.VERSION.SDK_INT >= 23 && !isIgnoringBatteryOptimizations(activity)) {
            if (tryStart(activity, new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + activity.getPackageName())))) {
                return true;
            }
        }
        if (Build.VERSION.SDK_INT >= 23
            && tryStart(activity, new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) {
            return true;
        }
        return tryStart(activity, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:" + activity.getPackageName())));
    }

    private static boolean tryStart(Activity activity, Intent intent) {
        try {
            activity.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException ignored) {
            return false;
        }
    }
}
