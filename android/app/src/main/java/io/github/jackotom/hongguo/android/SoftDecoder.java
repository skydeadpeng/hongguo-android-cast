package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.net.Uri;
import org.json.JSONObject;

/** Bridge to the tvNative-only software decoder layer (libVLC, which ships an HEVC software
 *  decoder). Loaded reflectively so the phone/TV flavors, which do not ship the decoder,
 *  compile and run unchanged. */
final class SoftDecoder {
    /** PlayerActivity-side callbacks for the decoder layer's lifecycle. */
    interface Host {
        JSONObject series();
        JSONObject episode();
        void onSoftEnded();                                  // one episode finished; player queues the next
        void onSoftClosed();                                 // user dismissed the overlay
        void onSoftProgress(long positionMs, long durationMs);
        void onSoftFailed(String message);                   // software decode could not play either
    }
    private SoftDecoder() {}
    private static Class<?> resolveLayerClass() {
        if (LegacyTlsCompat.hasArmNeon()) {
            try { return Class.forName("io.github.jackotom.hongguo.android.VlcSoftLayer"); }
            catch (Throwable ignored) {}
        }
        try { return Class.forName("io.github.jackotom.hongguo.android.Media3VodLayer"); }
        catch (Throwable ignored) {}
        return null;
    }
    static boolean available() {
        return resolveLayerClass() != null;
    }
    static String label() {
        Class<?> cls = resolveLayerClass();
        if (cls != null && cls.getSimpleName().startsWith("Media3")) return "Media3 兼容解码";
        return "内置软解";
    }
    /** Builds and shows the overlay. Returns the layer handle, or null when the layer failed to start. */
    static Object start(Host host, Activity activity, Uri uri, String userAgent, String referer, long startAtMs, String title) {
        try {
            Class<?> type = resolveLayerClass();
            if (type == null) return null;
            Object layer = type.getDeclaredConstructor().newInstance();
            boolean shown = (Boolean) type.getMethod("start", SoftDecoder.Host.class, Activity.class, Uri.class, String.class, String.class, long.class, String.class)
                .invoke(layer, host, activity, uri, userAgent, referer, startAtMs, title);
            return shown ? layer : null;
        } catch (Throwable error) { return null; }
    }
    static void flushProgress(Object layer) {
        if (layer == null) return;
        try { layer.getClass().getMethod("flushProgress").invoke(layer); } catch (Throwable ignored) { }
    }
    static void stop(Object layer) {
        if (layer == null) return;
        try { layer.getClass().getMethod("stop").invoke(layer); } catch (Throwable ignored) { }
    }
    static boolean isPlaying(Object layer) {
        if (layer == null) return false;
        try { return Boolean.TRUE.equals(layer.getClass().getMethod("isPlaying").invoke(layer)); }
        catch (Throwable ignored) { return false; }
    }
    static void setPlaying(Object layer, boolean play) {
        if (layer == null) return;
        try { layer.getClass().getMethod("setPlaying", boolean.class).invoke(layer, play); }
        catch (Throwable ignored) { }
    }
    static void seekTo(Object layer, long positionMs) {
        if (layer == null) return;
        try { layer.getClass().getMethod("seekTo", long.class).invoke(layer, positionMs); }
        catch (Throwable ignored) { }
    }
    static long currentPositionMs(Object layer) {
        if (layer == null) return 0L;
        try { Object v = layer.getClass().getMethod("currentPositionMs").invoke(layer); return v instanceof Number ? ((Number) v).longValue() : 0L; }
        catch (Throwable ignored) { return 0L; }
    }
    static long durationMs(Object layer) {
        if (layer == null) return 0L;
        try { Object v = layer.getClass().getMethod("durationMs").invoke(layer); return v instanceof Number ? ((Number) v).longValue() : 0L; }
        catch (Throwable ignored) { return 0L; }
    }
    static void setVideoDisabled(Object layer, boolean disabled) {
        if (layer == null) return;
        try { layer.getClass().getMethod("setVideoDisabled", boolean.class).invoke(layer, disabled); }
        catch (Throwable ignored) { }
    }
    static void setVolume(Object layer, float volume) {
        if (layer == null) return;
        try { layer.getClass().getMethod("setVolume", float.class).invoke(layer, volume); }
        catch (Throwable ignored) { }
    }
    static float playbackSpeed(Object layer) {
        if (layer == null) return 1f;
        try {
            Object v = layer.getClass().getMethod("playbackSpeed").invoke(layer);
            if (v instanceof Number) {
                float f = ((Number) v).floatValue();
                if (Float.isFinite(f) && f > 0f) return f;
            }
        } catch (Throwable ignored) { }
        return 1f;
    }
    /** Android 5.0–5.1 AOSP NuPlayer can deadlock inside mediaserver's NuPlayerDriver::reset()
     *  after an OMX decoder flush error (1/-38). Detaching VideoView's mMediaPlayer and releasing
     *  it on a daemon thread keeps fallback, stopPlayback(), and surfaceDestroyed() ANR-free. */
    static void detachBrokenNuPlayer(android.widget.VideoView view, android.media.MediaPlayer errored) {
        if (android.os.Build.VERSION.SDK_INT < 21 || android.os.Build.VERSION.SDK_INT > 22 || view == null) return;
        android.media.MediaPlayer target = errored;
        try {
            java.lang.reflect.Field mpField = android.widget.VideoView.class.getDeclaredField("mMediaPlayer");
            mpField.setAccessible(true);
            Object held = mpField.get(view);
            if (held instanceof android.media.MediaPlayer) target = (android.media.MediaPlayer) held;
            mpField.set(view, null);
            try {
                java.lang.reflect.Field cur = android.widget.VideoView.class.getDeclaredField("mCurrentState");
                cur.setAccessible(true); cur.setInt(view, 0);
                java.lang.reflect.Field tgt = android.widget.VideoView.class.getDeclaredField("mTargetState");
                tgt.setAccessible(true); tgt.setInt(view, 0);
            } catch (Throwable ignored) { }
        } catch (Throwable ignored) { return; }
        if (target != null) {
            final android.media.MediaPlayer doomed = target;
            Thread releaser = new Thread(() -> {
                try { doomed.release(); } catch (Throwable ignored) { }
            }, "nuplayer-release");
            releaser.setDaemon(true);
            releaser.start();
        }
    }
}
