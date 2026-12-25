package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.net.Uri;
import org.json.JSONObject;

/** Bridge to fallback / compatibility decoder layers (VlcSoftLayer for libVLC CPU HEVC
 *  software decode on tvNative; Media3VodLayer for ExoPlayer compatibility decode across
 *  phone, TV WebView, and tvNative). Loaded reflectively so flavors stay decoupled. */
final class SoftDecoder {
    /** PlayerActivity-side callbacks for the decoder layer's lifecycle. */
    interface Host {
        JSONObject series();
        JSONObject episode();
        void onSoftEnded();                                  // one episode finished; player queues the next
        void onSoftClosed();                                 // user dismissed the overlay
        void onSoftProgress(long positionMs, long durationMs);
        void onSoftFailed(String message);                   // fallback decode could not play either
        default boolean hasAdjacentEpisode(int delta) { return false; }
        default void onSoftMoveEpisode(int delta) {}
        default void onSoftEnterPip() {}
        default void onSoftAutoAdvanced(String vid) {}
        default void onSoftOverload() {}
    }
    private SoftDecoder() {}

    static boolean isMedia3Mode(String mode) {
        return "media3".equals(mode) || "media3_gl".equals(mode);
    }

    static boolean isTextureMode(String mode) {
        return "media3_gl".equals(mode);
    }

    static boolean isMedia3Layer(Object layer) {
        return layer != null && layer.getClass().getSimpleName().startsWith("Media3");
    }

    static boolean isVlcLayer(Object layer) {
        return layer != null && layer.getClass().getSimpleName().startsWith("Vlc");
    }

    static Class<?> resolveLayerClass() {
        return resolveLayerClass("auto");
    }

    /** Resolves which playback layer handles a decoder mode:
     *  - "sw": explicitly prefers VlcSoftLayer (libVLC CPU soft decode on tvNative);
     *  - "media3" / "media3_gl" / "auto": always prefers Media3VodLayer (hardware-first ExoPlayer
     *    with HEVC Main@L6.2 relaxation and per-episode software fallback), falling back to
     *    VlcSoftLayer only when Media3 is unavailable or explicitly requested as last resort. */
    static Class<?> resolveLayerClass(String mode) {
        if ("sw".equals(mode)) {
            if (LegacyTlsCompat.hasArmNeon()) {
                try { return Class.forName("io.github.jackotom.hongguo.android.VlcSoftLayer"); }
                catch (Throwable ignored) {}
            }
            try { return Class.forName("io.github.jackotom.hongguo.android.Media3VodLayer"); }
            catch (Throwable ignored) {}
            return null;
        }
        try { return Class.forName("io.github.jackotom.hongguo.android.Media3VodLayer"); }
        catch (Throwable ignored) {}
        if (LegacyTlsCompat.hasArmNeon()) {
            try { return Class.forName("io.github.jackotom.hongguo.android.VlcSoftLayer"); }
            catch (Throwable ignored) {}
        }
        return null;
    }

    static boolean hasVlc() {
        if (!LegacyTlsCompat.hasArmNeon()) return false;
        try { Class.forName("io.github.jackotom.hongguo.android.VlcSoftLayer"); return true; }
        catch (Throwable ignored) { return false; }
    }

    static boolean hasMedia3() {
        try { Class.forName("io.github.jackotom.hongguo.android.Media3VodLayer"); return true; }
        catch (Throwable ignored) { return false; }
    }

    static boolean available() {
        return resolveLayerClass("auto") != null;
    }

    static boolean available(String mode) {
        return resolveLayerClass(mode) != null;
    }

    static String label() {
        return labelForClass(resolveLayerClass("auto"));
    }

    static String label(String mode) {
        if ("sw".equals(mode) && hasVlc()) return "内置软解 (libVLC)";
        if (isTextureMode(mode) && hasMedia3()) return "Media3 防花屏解码";
        return labelForClass(resolveLayerClass(mode));
    }

    static String labelForLayer(Object layer) {
        if (layer == null) return label();
        try {
            if (Boolean.TRUE.equals(layer.getClass().getMethod("isTextureMode").invoke(layer))) {
                return "Media3 防花屏解码";
            }
        } catch (Throwable ignored) { }
        return labelForClass(layer.getClass());
    }

    private static String labelForClass(Class<?> cls) {
        if (cls != null && cls.getSimpleName().startsWith("Media3")) return "Media3 兼容解码";
        return "内置软解";
    }

    /** Builds and shows the overlay. Returns the layer handle, or null when the layer failed to start. */
    static Object start(Host host, Activity activity, Uri uri, String userAgent, String referer, long startAtMs, String title) {
        return start(host, activity, uri, userAgent, referer, startAtMs, title, "auto");
    }

    static Object start(Host host, Activity activity, Uri uri, String userAgent, String referer, long startAtMs, String title, String mode) {
        return start(host, activity, uri, userAgent, referer, startAtMs, title, mode, false);
    }

    static Object start(Host host, Activity activity, Uri uri, String userAgent, String referer, long startAtMs, String title, String mode, boolean startHidden) {
        try {
            Class<?> type = resolveLayerClass(mode);
            if (type == null) return null;
            Object layer = type.getDeclaredConstructor().newInstance();
            boolean useTexture = isTextureMode(mode);
            boolean shown;
            if (useTexture) {
                try {
                    shown = (Boolean) type.getMethod("start", SoftDecoder.Host.class, Activity.class, Uri.class, String.class, String.class, long.class, String.class, boolean.class, boolean.class)
                        .invoke(layer, host, activity, uri, userAgent, referer, startAtMs, title, startHidden, true);
                    return shown ? layer : null;
                } catch (NoSuchMethodException ignored) { }
            }
            try {
                shown = (Boolean) type.getMethod("start", SoftDecoder.Host.class, Activity.class, Uri.class, String.class, String.class, long.class, String.class, boolean.class)
                    .invoke(layer, host, activity, uri, userAgent, referer, startAtMs, title, startHidden);
            } catch (NoSuchMethodException fallback) {
                shown = (Boolean) type.getMethod("start", SoftDecoder.Host.class, Activity.class, Uri.class, String.class, String.class, long.class, String.class)
                    .invoke(layer, host, activity, uri, userAgent, referer, startAtMs, title);
            }
            return shown ? layer : null;
        } catch (Throwable error) { return null; }
    }
    static boolean supportsReuse(Object layer) {
        if (layer == null) return false;
        try {
            layer.getClass().getMethod("switchMedia", Uri.class, String.class, String.class, long.class, String.class, boolean.class);
            return true;
        } catch (Throwable ignored) { return false; }
    }
    static boolean switchMedia(Object layer, Uri uri, String userAgent, String referer, long startAtMs, String title, boolean startHidden) {
        if (layer == null || uri == null) return false;
        try {
            return Boolean.TRUE.equals(
                layer.getClass()
                    .getMethod("switchMedia", Uri.class, String.class, String.class, long.class, String.class, boolean.class)
                    .invoke(layer, uri, userAgent, referer, startAtMs, title, startHidden)
            );
        } catch (Throwable ignored) { return false; }
    }
    static boolean queueNext(Object layer, Uri uri, String title, String vid) {
        if (layer == null || uri == null || vid == null || vid.isEmpty()) return false;
        try {
            return Boolean.TRUE.equals(
                layer.getClass()
                    .getMethod("queueNext", Uri.class, String.class, String.class)
                    .invoke(layer, uri, title, vid)
            );
        } catch (Throwable ignored) { return false; }
    }
    static void clearQueuedNext(Object layer) {
        if (layer == null) return;
        try { layer.getClass().getMethod("clearQueuedNext").invoke(layer); } catch (Throwable ignored) { }
    }
    static boolean advanceQueuedNext(Object layer) {
        if (layer == null) return false;
        try {
            return Boolean.TRUE.equals(layer.getClass().getMethod("advanceQueuedNext").invoke(layer));
        } catch (Throwable ignored) { return false; }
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
    static boolean hideHudIfVisible(Object layer) {
        if (layer == null) return false;
        try {
            return Boolean.TRUE.equals(layer.getClass().getMethod("hideHudIfVisible").invoke(layer));
        } catch (Throwable ignored) {
            return false;
        }
    }
    static int videoShortEdge(Object layer) {
        if (layer == null) return 0;
        try {
            Object v = layer.getClass().getMethod("videoShortEdge").invoke(layer);
            return v instanceof Number ? Math.max(0, ((Number) v).intValue()) : 0;
        } catch (Throwable ignored) { return 0; }
    }
    static void onPipModeChanged(Object layer, boolean inPip) {
        if (layer == null) return;
        try {
            layer.getClass().getMethod("onPipModeChanged", boolean.class).invoke(layer, inPip);
        } catch (Throwable ignored) { }
    }
    /** Android 5.0–6.0 (API 21–23) share the monolithic mediaserver process where AOSP NuPlayer can
     *  deadlock inside NuPlayerDriver::reset() after an OMX stall or flush error (e.g. 1/-38,
     *  MEDIA_ERROR_SERVER_DIED, or oversized HEVC prepare hang). Detaching VideoView's mMediaPlayer
     *  and releasing it on a daemon thread keeps fallback, stopPlayback(), and surfaceDestroyed() ANR-free. */
    static void detachBrokenNuPlayer(android.widget.VideoView view, android.media.MediaPlayer errored) {
        if (android.os.Build.VERSION.SDK_INT < 21 || android.os.Build.VERSION.SDK_INT > 23 || view == null) return;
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
        } catch (Throwable ignored) { }
        if (target == null) return;
        final android.media.MediaPlayer doomed = target;
        Thread cleanup = new Thread(() -> {
            try { doomed.release(); } catch (Throwable ignored) { }
        }, "hongguo-nuplayer-release");
        cleanup.setDaemon(true);
        cleanup.start();
    }
}
