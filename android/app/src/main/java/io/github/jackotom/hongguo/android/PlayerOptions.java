package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Build;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import org.json.JSONException;
import org.json.JSONObject;

/** A single native preference source shared by the settings bridge and every player. */
final class PlayerOptions {
    private static final String FILE = "player_options";
    static final float[] SPEEDS = { .75f, 1f, 1.25f, 1.5f, 2f };
    /** Thrown when the device's system MediaPlayer lacks PlaybackParams speed support altogether. */
    static final class SpeedUnsupportedException extends IllegalStateException {
        SpeedUnsupportedException(String message) { super(message); }
        SpeedUnsupportedException(String message, Throwable cause) { super(message, cause); }
    }
    private static final Map<MediaPlayer, Float> confirmedSpeeds = Collections.synchronizedMap(new WeakHashMap<>());
    private PlayerOptions() { }
    private static SharedPreferences preferences(Context context) {
        Context app = context.getApplicationContext();
        return (app == null ? context : app).getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }
    /** auto: system player first, fall back to Media3 / libVLC on decode errors;
     *  hw: never engage fallback decoder; sw: direct software decode (tvNative);
     *  media3: prefer Media3 ExoPlayer (SurfaceView);
     *  media3_gl: prefer Media3 ExoPlayer with TextureView (OpenGL ES) to avoid HWC tearing. */
    static String decoder(String input) {
        if ("hw".equals(input) || "sw".equals(input) || "media3".equals(input) || "media3_gl".equals(input)) return input;
        return "auto";
    }
    static String quality(String input) {
        if (!"auto".equals(input) && !"720p".equals(input) && !"1080p".equals(input)) throw new IllegalArgumentException("清晰度仅支持自动、720p 或 1080p");
        return input;
    }
    static float speed(double input) {
        for (float value : SPEEDS) if (Double.isFinite(input) && Math.abs(input - value) < .00001) return value;
        throw new IllegalArgumentException("倍速仅支持 0.75、1、1.25、1.5 或 2");
    }
    static void validateSpeed(double input) { speed(input); }
    static float observedSpeed(MediaPlayer player) {
        if (player == null) return Float.NaN;
        if (Build.VERSION.SDK_INT < 23) return 1f;
        try {
            float result = player.getPlaybackParams().getSpeed();
            if (Float.isFinite(result) && result > 0) { confirmedSpeeds.put(player, result); return result; }
            // NuPlayer reports the transport rate 0 while paused. It does not mean that
            // the selected speed disappeared. Only reuse this same instance's readback,
            // never the user's unverified preference or a different decoder's value.
            if (result == 0 && !player.isPlaying()) {
                Float confirmed = confirmedSpeeds.get(player);
                return confirmed == null ? Float.NaN : confirmed;
            }
            confirmedSpeeds.remove(player); return Float.NaN;
        } catch (RuntimeException error) { confirmedSpeeds.remove(player); return Float.NaN; }
    }
    /** setPlaybackParams may start a paused player; always restore the transport state safely
     *  without calling pause() in MEDIA_PLAYER_PREPARED (state 8, which triggers -38 on MiPlayer). */
    static float setVerifiedSpeed(MediaPlayer player, float requested, boolean playing) throws Exception {
        requested = speed(requested);
        if (Build.VERSION.SDK_INT < 23) {
            if (Math.abs(requested - 1f) <= .001f) {
                if (playing) { if (!player.isPlaying()) player.start(); }
                else if (player.isPlaying()) player.pause();
                return 1f;
            }
            throw new SpeedUnsupportedException("当前系统不支持硬件倍速（需 Android 6.0 及以上）");
        }
        float previous = observedSpeed(player);
        float raw;
        try {
            raw = player.getPlaybackParams().getSpeed();
        } catch (RuntimeException error) {
            throw new SpeedUnsupportedException("本机系统播放器不支持倍速（可切换 Media3 解码使用倍速）", error);
        }
        if (!Float.isFinite(previous)) {
            // A fresh prepared/paused decoder may also report 0 before its first rate
            // setting. Try the requested rate, but accept it only after positive readback.
            if (raw != 0 || player.isPlaying()) throw new IllegalStateException("设备未返回实际倍速");
        }
        // When already paused/prepared and the decoder's live positive speed already matches
        // requested (e.g. default 1.0x in onPrepared), skip redundant setPlaybackParams & pause()
        // so strict OEM players (Xiaomi MiPlayer on Android 6.0) never hit state-8 error -38.
        if (!playing && Float.isFinite(raw) && raw > 0 && Math.abs(raw - requested) <= .001f) {
            confirmedSpeeds.put(player, raw);
            if (player.isPlaying()) player.pause();
            return raw;
        }
        boolean speedMismatch = false;
        try {
            player.setPlaybackParams(new PlaybackParams().allowDefaults().setSpeed(requested));
            // This verification must be a fresh positive read, not the paused-zero cache.
            float actual = player.getPlaybackParams().getSpeed();
            if (!Float.isFinite(actual) || actual <= 0 || Math.abs(actual - requested) > .001f) {
                speedMismatch = true;
                throw new IllegalStateException("设备未接受此倍速");
            }
            confirmedSpeeds.put(player, actual);
            if (playing) { if (!player.isPlaying()) player.start(); } else if (player.isPlaying()) player.pause();
            return actual;
        } catch (RuntimeException error) {
            if (Float.isFinite(previous)) try { player.setPlaybackParams(new PlaybackParams().allowDefaults().setSpeed(previous)); observedSpeed(player); } catch (RuntimeException ignored) { }
            try { if (playing) { if (!player.isPlaying()) player.start(); } else if (player.isPlaying()) player.pause(); } catch (RuntimeException ignored) { }
            // OEM custom MediaPlayers (e.g. TCL MStar tcl_m7642) throw IllegalStateException or
            // UnsupportedOperationException directly from setPlaybackParams when playback speed
            // is unimplemented in their hardware pipeline.
            if (!speedMismatch && (error instanceof IllegalStateException || error instanceof UnsupportedOperationException)) {
                throw new SpeedUnsupportedException("本机系统播放器不支持倍速（可切换 Media3 解码使用倍速）", error);
            }
            throw new IllegalStateException("设备未接受此倍速", error);
        }
    }
    static synchronized JSONObject read(Context context) throws JSONException {
        SharedPreferences prefs = preferences(context);
        String selected = "auto"; float rate = 1f; boolean danmaku = false; String decoder = "auto"; boolean autoBackgroundAudio = false; boolean tvPortrait = false;
        try { selected = quality(prefs.getString("quality", "auto")); } catch (RuntimeException ignored) { }
        try { rate = speed(Double.parseDouble(prefs.getString("speed", "1.0"))); } catch (RuntimeException ignored) { }
        try { danmaku = "true".equals(prefs.getString("danmaku", "false")); } catch (RuntimeException ignored) { }
        try { decoder = decoder(prefs.getString("decoder", "auto")); } catch (RuntimeException ignored) { }
        try { autoBackgroundAudio = "true".equals(prefs.getString("autoBackgroundAudio", "false")); } catch (RuntimeException ignored) { }
        try { tvPortrait = "true".equals(prefs.getString("tvPortrait", "false")); } catch (RuntimeException ignored) { }
        return new JSONObject()
            .put("quality", selected)
            .put("speed", (double) rate)
            .put("danmaku", danmaku)
            .put("decoder", decoder)
            .put("autoBackgroundAudio", autoBackgroundAudio)
            .put("tvPortrait", tvPortrait);
    }
    /** Validate the whole update before committing either field. A failed commit is not success. */
    static synchronized JSONObject update(Context context, JSONObject changes) throws Exception {
        if (changes == null) throw new IllegalArgumentException("播放设置无效");
        JSONObject prior = read(context);
        String selected = prior.getString("quality");
        float rate = (float) prior.getDouble("speed");
        boolean danmaku = prior.getBoolean("danmaku");
        String decoder = prior.getString("decoder");
        boolean autoBackgroundAudio = prior.optBoolean("autoBackgroundAudio", false);
        boolean tvPortrait = prior.optBoolean("tvPortrait", false);
        if (changes.has("quality")) {
            Object value = changes.get("quality");
            if (!(value instanceof String)) throw new IllegalArgumentException("清晰度设置无效");
            selected = quality((String) value);
        }
        if (changes.has("decoder")) {
            Object value = changes.get("decoder");
            if (!(value instanceof String)) throw new IllegalArgumentException("解码方式设置无效");
            decoder = decoder((String) value);
        }
        if (changes.has("speed")) {
            Object value = changes.get("speed");
            if (!(value instanceof Number)) throw new IllegalArgumentException("倍速设置无效");
            rate = speed(((Number) value).doubleValue());
        }
        if (changes.has("danmaku")) {
            if (!(changes.opt("danmaku") instanceof Boolean)) throw new IllegalArgumentException("弹幕开关无效");
            danmaku = changes.getBoolean("danmaku");
        }
        if (changes.has("autoBackgroundAudio")) {
            if (!(changes.opt("autoBackgroundAudio") instanceof Boolean)) throw new IllegalArgumentException("后台自动听剧开关无效");
            autoBackgroundAudio = changes.getBoolean("autoBackgroundAudio");
        }
        if (changes.has("tvPortrait")) {
            if (!(changes.opt("tvPortrait") instanceof Boolean)) throw new IllegalArgumentException("画面方向开关无效");
            tvPortrait = changes.getBoolean("tvPortrait");
        }
        SharedPreferences prefs = preferences(context);
        boolean committed = false;
        try {
            committed = prefs.edit()
                .putString("quality", selected)
                .putString("speed", Float.toString(rate))
                .putString("danmaku", Boolean.toString(danmaku))
                .putString("decoder", decoder)
                .putString("autoBackgroundAudio", Boolean.toString(autoBackgroundAudio))
                .putString("tvPortrait", Boolean.toString(tvPortrait))
                .commit();
        } finally {
            // Android updates memory before reporting a disk-write failure. Restore that memory
            // too, so another Activity never observes a change which this call rejected.
            if (!committed) try {
                prefs.edit()
                    .putString("quality", prior.getString("quality"))
                    .putString("speed", Float.toString((float) prior.getDouble("speed")))
                    .putString("danmaku", prior.getBoolean("danmaku") ? "true" : "false")
                    .putString("decoder", prior.getString("decoder"))
                    .putString("autoBackgroundAudio", prior.optBoolean("autoBackgroundAudio", false) ? "true" : "false")
                    .putString("tvPortrait", prior.optBoolean("tvPortrait", false) ? "true" : "false")
                    .commit();
            } catch (RuntimeException ignored) { }
        }
        if (!committed) throw new IllegalStateException("播放设置保存未成功");
        return new JSONObject()
            .put("quality", selected)
            .put("speed", (double) rate)
            .put("danmaku", danmaku)
            .put("decoder", decoder)
            .put("autoBackgroundAudio", autoBackgroundAudio)
            .put("tvPortrait", tvPortrait);
    }
}
