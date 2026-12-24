package io.github.jackotom.hongguo.android;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.json.*;

/** Selection, variants and error codes over fixture video_models; no network or device registration. */
public final class AppMediaSourceTest {
    static int checks;
    static void check(boolean value, String message) { checks++; if (!value) throw new AssertionError(message); }
    static String url(String path) { return "https://v.douyinvod.com/" + path + ".mp4?sig=1"; }
    static String encoded(String path) { return Base64.getEncoder().encodeToString(url(path).getBytes(StandardCharsets.UTF_8)); }
    static final String KEY_A = "lbAT91q-EfJfvxDvaZYS6myWK95hlC3ZYpcyxki8NMFLvVyqRL1cEUs7KioFLGs";
    static final String KEY_B = "r7Apy1KyK8p6hDTJeYIyyHiOBfJ5iAPxUb4e8FC8HPdXsUCmWLFAEUs7KioFLGs";
    static JSONObject row(String mainUrl, String codec, String quality, int w, int h, String spade) throws Exception {
        JSONObject row = new JSONObject().put("main_url", mainUrl).put("codec_type", codec).put("quality_desc", quality)
            .put("vwidth", w).put("vheight", h);
        if (spade != null) row.put("spade_a", spade);
        else row.put("encrypt_info", new JSONObject().put("encrypt", false));
        return row;
    }
    static JSONObject model(JSONObject... rows) throws Exception {
        JSONArray list = new JSONArray();
        for (JSONObject row : rows) list.put(row);
        return new JSONObject().put("vid", "880006").put("video_model", new JSONObject().put("video_list", list));
    }
    static JSONObject resolve(JSONObject model, String quality, Integer ceiling) throws Exception {
        return new AppMediaSource(vid -> model).resolve("880006", quality, ceiling);
    }
    static void rejected(JSONObject model, String quality, Integer ceiling, String code) throws Exception {
        try { resolve(model, quality, ceiling); throw new AssertionError("accepted " + code); }
        catch (AppMediaSource.AppSourceException expected) { check(code.equals(expected.code), "code " + code + " got " + expected.code); }
    }
    public static void main(String[] unused) throws Exception {
        // auto: pixels desc then codecRank asc → 1080p h264 first, 720p hevc second, 480p third; unsupported codec dropped.
        JSONObject auto = resolve(model(
            row(encoded("hevc720"), "bytevc1", "720p", 1280, 720, KEY_B),
            row(encoded("h264-480"), "h264", "480p", 854, 480, null),
            row(encoded("h264-1080"), "h264", "1080p", 1920, 1080, KEY_A),
            row(encoded("av1"), "av01", "1080p", 1920, 1080, null)), "auto", null);
        check(auto.getString("url").equals(url("h264-1080")), "auto primary is h264 1080p");
        check(auto.getString("contentKey").equals("0123456789abcdef0123456789abcdef"), "primary key");
        check(auto.getString("userAgent").equals(DanmakuSigner.USER_AGENT) && auto.getString("referer").isEmpty(), "registered headers");
        JSONArray autoVariants = auto.getJSONArray("variants");
        check(autoVariants.length() == 2, "variants exclude rejected codec");
        check(autoVariants.getJSONObject(0).getString("url").equals(url("hevc720")) && !autoVariants.getJSONObject(0).isNull("contentKey"), "higher rung outranks lower h264");
        check(autoVariants.getJSONObject(1).getString("url").equals(url("h264-480")) && autoVariants.getJSONObject(1).isNull("contentKey"), "no spade → null key");
        check(auto.getString("quality").equals("1080p") && auto.getString("requestedQuality").equals("auto"), "quality labels");
        // The reported 360p regression: video_tab lists one codec per rung, so a
        // codec-major order pinned the pick to a lone low H.264 rung. Resolution leads now.
        JSONObject singleCodecLow = resolve(model(
            row(encoded("h264-360"), "h264", "360p", 640, 360, null),
            row(encoded("hevc-1080"), "bytevc1", "1080p", 1080, 1920, KEY_B)), "auto", null);
        check(singleCodecLow.getString("url").equals(url("hevc-1080")), "auto never trades resolution for codec");
        // bounded: ceiling 719 filters confirmed sizes, then keeps the highest survivor
        JSONObject bounded = resolve(model(
            row(encoded("h264-1080"), "h264", "1080p", 1920, 1080, KEY_A),
            row(encoded("h264-480"), "h264", "480p", 854, 480, null),
            row(encoded("hevc-720"), "hevc", "720p", 1280, 720, KEY_B)), "auto", 719);
        check(bounded.getString("url").equals(url("h264-480")), "bounded keeps highest surviving rung within ceiling");
        check(bounded.getInt("playbackCeiling") == 719, "ceiling echoed");
        JSONObject inCeiling = resolve(model(
            row(encoded("h264-480"), "h264", "480p", 854, 480, null),
            row(encoded("hevc-720"), "hevc", "720p", 1280, 720, KEY_B)), "auto", 1080);
        check(inCeiling.getString("url").equals(url("hevc-720")), "bounded prefers the largest rung within a wide ceiling");
        // bounded explicit stage (1080p -> 720p/1079 -> 480p/719 -> 360p/479): must enforce BOTH floor and ceiling
        // so lower rungs never leak into variants and fail PlaybackSources.preparePlan().
        JSONObject max720Model = model(
            row(encoded("hevc-270"), "bytevc1", "270p", 480, 270, KEY_B),
            row(encoded("hevc-360"), "bytevc1", "360p", 640, 360, KEY_B),
            row(encoded("hevc-480"), "bytevc1", "480p", 854, 480, KEY_B),
            row(encoded("hevc-540"), "bytevc1", "540p", 960, 540, KEY_B),
            row(encoded("hevc-720"), "bytevc1", "720p", 1280, 720, KEY_B),
            row(encoded("hevc-fake1080"), "bytevc1", "1080p", 1280, 720, KEY_A));
        rejected(max720Model, "1080p", null, "QUALITY_UNAVAILABLE");
        JSONObject bounded720 = resolve(max720Model, "720p", 1079);
        check(bounded720.getInt("width") == 1280 && bounded720.getInt("height") == 720 && bounded720.getInt("playbackCeiling") == 1079,
            "bounded 720p selects 1280x720");
        JSONArray b720Vars = bounded720.optJSONArray("variants");
        check(b720Vars != null && b720Vars.length() == 1 && b720Vars.getJSONObject(0).getInt("height") == 720,
            "bounded 720p excludes <720p rungs from variants");
        JSONObject bounded480 = resolve(max720Model, "480p", 719);
        check(bounded480.getInt("width") == 960 && bounded480.getInt("height") == 540 && bounded480.getInt("playbackCeiling") == 719,
            "bounded 480p prefers 540p within 480..719");
        JSONArray b480Vars = bounded480.optJSONArray("variants");
        check(b480Vars != null && b480Vars.length() == 1 && b480Vars.getJSONObject(0).getInt("height") == 480,
            "bounded 480p excludes 360p and 270p from variants");
        JSONObject bounded360 = resolve(max720Model, "360p", 479);
        check(bounded360.getInt("width") == 640 && bounded360.getInt("height") == 360 && !bounded360.has("variants"),
            "bounded 360p keeps only 360p and excludes 270p");
        rejected(model(row(encoded("hevc-540"), "bytevc1", "540p", 960, 540, KEY_B)), "720p", 1079, "QUALITY_UNAVAILABLE");
        // fixed 720p: only confirmed ≥720 rows, min size ascending
        JSONObject fixed = resolve(model(
            row(encoded("h264-1080"), "h264", "1080p", 1920, 1080, KEY_A),
            row(encoded("h264-720"), "h264", "720p", 1280, 720, KEY_B)), "720p", null);
        check(fixed.getString("url").equals(url("h264-720")), "fixed 720p picks exact size");
        rejected(model(row(encoded("h264-480"), "h264", "480p", 854, 480, null)), "720p", null, "QUALITY_UNAVAILABLE");
        // dedupe by url:contentKey; backup_url_list participates
        JSONObject multi = row(encoded("dup"), "h264", "1080p", 1920, 1080, KEY_A);
        multi.put("backup_url", encoded("dup")).put("backup_url_list", new JSONArray().put(encoded("backup1")).put(encoded("backup1")));
        JSONObject variants = resolve(model(multi), "auto", null);
        check(variants.getJSONArray("variants").length() == 1 && variants.getJSONArray("variants").getJSONObject(0).getString("url").equals(url("backup1")), "dedupe url:contentKey");
        // unsupported media domain is skipped; nothing left → INVALID_RESPONSE
        JSONObject foreign = new JSONObject().put("main_url", Base64.getEncoder().encodeToString("https://evil.example.com/x.mp4".getBytes(StandardCharsets.UTF_8)))
            .put("codec_type", "h264").put("quality_desc", "1080p").put("vwidth", 1920).put("vheight", 1080);
        rejected(model(foreign), "auto", null, "INVALID_RESPONSE");
        // Missing metadata is not proof that media is clear. Keep native and JS semantics aligned.
        for (Object flag : new Object[]{false, 0, "0", "false"}) {
            JSONObject clear = row(encoded("clear"), "h264", "720p", 1280, 720, null);
            clear.put("encrypt_info", new JSONObject().put("encrypt", flag));
            check(resolve(model(clear), "auto", null).isNull("contentKey"), "explicit clear flag accepted: " + flag);
        }
        for (Object flag : new Object[]{JSONObject.NULL, true, 1, "true", "", "False", new JSONArray(), new JSONObject()}) {
            JSONObject unknown = row(encoded("unknown"), "h264", "720p", 1280, 720, null);
            unknown.put("encrypt_info", new JSONObject().put("encrypt", flag));
            rejected(model(unknown), "auto", null, "INVALID_RESPONSE");
        }
        JSONObject missing = row(encoded("missing"), "h264", "720p", 1280, 720, null);
        missing.remove("encrypt_info");
        rejected(model(missing), "auto", null, "INVALID_RESPONSE");
        missing.put("encrypt_info", new JSONObject());
        rejected(model(missing), "auto", null, "INVALID_RESPONSE");
        // nested video_meta.codec_type (preload/v1 shape) maps bytevc1 -> hevc
        JSONObject nested = new JSONObject().put("main_url", encoded("nested-hevc"))
            .put("video_meta", new JSONObject().put("codec_type", "bytevc1").put("definition", "1080p").put("vwidth", 1080).put("vheight", 1920))
            .put("encrypt_info", new JSONObject().put("encrypt", true).put("spade_a", KEY_A));
        JSONObject nestedResolved = resolve(model(nested), "auto", null);
        check("hevc".equals(nestedResolved.getString("codec")) && nestedResolved.getInt("width") == 1080 && nestedResolved.getInt("height") == 1920,
            "nested video_meta.codec_type bytevc1 normalizes to hevc");
        // provider failure mapping (plain transport IOException → APP_INVALID_RESPONSE)
        try { new AppMediaSource(vid -> { throw new IOException("x"); }).resolve("880006", "auto", null); throw new AssertionError("no error"); }
        catch (AppMediaSource.AppSourceException expected) { check("APP_INVALID_RESPONSE".equals(expected.code), "provider failure mapped, got " + expected.code); }
        // Issue #38: device hardware codec constraint on auto quality avoids oversized 1924x1080 HEVC
        // (coded_width=1928 > 1920) on 1080p-capped Android 6.0 TVs while keeping standard 1920x1080 / 1080x1920.
        JSONObject oversizedS11 = model(
            row(encoded("s11-360"), "bytevc1", "360p", 642, 360, KEY_B),
            row(encoded("s11-480"), "bytevc1", "480p", 854, 480, KEY_B),
            row(encoded("s11-540"), "bytevc1", "540p", 962, 540, KEY_B),
            row(encoded("s11-720"), "bytevc1", "720p", 1282, 720, KEY_B),
            row(encoded("s11-1080"), "bytevc1", "1080p", 1924, 1080, KEY_A));
        AppMediaSource.CodecConstraint tv1080Cap = (codec, w, h) -> {
            int longEdge = Math.max(w, h), shortEdge = Math.min(w, h);
            int codedLong = "hevc".equals(codec) ? ((longEdge + 7) & ~7) : longEdge;
            return codedLong <= 1920 && shortEdge <= 1080;
        };
        JSONObject s11Auto = new AppMediaSource(vid -> oversizedS11, tv1080Cap).resolve("880006", "auto", null);
        check(s11Auto.getString("url").equals(url("s11-720")) && s11Auto.getInt("width") == 1282 && s11Auto.getInt("height") == 720,
            "1080p-capped TV auto selects 1282x720 instead of oversized 1924x1080 HEVC");
        JSONObject s11Explicit1080 = new AppMediaSource(vid -> oversizedS11, tv1080Cap).resolve("880006", "1080p", null);
        check(s11Explicit1080.getString("url").equals(url("s11-1080")),
            "explicit 1080p user preference is never silently overridden by auto hardware cap");
        JSONObject normalS8 = model(
            row(encoded("s8-720"), "bytevc1", "720p", 1280, 720, KEY_B),
            row(encoded("s8-1080"), "bytevc1", "1080p", 1920, 1080, KEY_A));
        check(new AppMediaSource(vid -> normalS8, tv1080Cap).resolve("880006", "auto", null).getString("url").equals(url("s8-1080")),
            "standard 1920x1080 stays 1080p on 1080p-capped TV");
        JSONObject normalPortrait = model(
            row(encoded("p-720"), "bytevc1", "720p", 720, 1280, KEY_B),
            row(encoded("p-1080"), "bytevc1", "1080p", 1080, 1920, KEY_A));
        check(new AppMediaSource(vid -> normalPortrait, tv1080Cap).resolve("880006", "auto", null).getString("url").equals(url("p-1080")),
            "standard portrait 1080x1920 stays 1080p on 1080p-capped TV");
        AppMediaSource.CodecConstraint tv4kCap = (codec, w, h) -> Math.max(w, h) <= 3840 && Math.min(w, h) <= 2160;
        check(new AppMediaSource(vid -> oversizedS11, tv4kCap).resolve("880006", "auto", null).getString("url").equals(url("s11-1080")),
            "4K TV keeps 1924x1080 as primary");
        AppMediaSource.CodecConstraint noHwHevcApi23 = new AppMediaSource.CodecConstraint() {
            @Override public boolean hardwareSupported(String codec, int w, int h) { return "h264".equals(codec); }
            @Override public int softwareShortEdgeCap() { return 720; }
        };
        check(new AppMediaSource(vid -> oversizedS11, noHwHevcApi23).resolve("880006", "auto", null).getString("url").equals(url("s11-720")),
            "legacy TV without HW HEVC caps auto HEVC-only selection at 720p");
        // invalid input
        try { new AppMediaSource(vid -> new JSONObject()).resolve("abc", "auto", null); throw new AssertionError("no error"); }
        catch (AppMediaSource.AppSourceException expected) { check("INVALID_INPUT".equals(expected.code), "invalid vid code"); }
        System.out.println("APP_MEDIA_SOURCE_OK checks=" + checks + " networkRequests=0");
    }
}
