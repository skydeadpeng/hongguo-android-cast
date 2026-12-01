package io.github.jackotom.hongguo.android;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;

/** Offline JVM verification suite for TVBox config unwrapping, m3u8 ad filtering,
 *  rule/pdfh/sniffer engines, 9978 local proxy (including 206 Range), and isolated store. */
public final class TvBoxCoreTest {
    private static int passed = 0;

    private static void check(String name, boolean cond) {
        if (!cond) throw new AssertionError("FAIL: " + name);
        passed++;
        System.out.println("PASS " + name);
    }

    public static void main(String[] args) throws Exception {
        testConfigCommentsAndRelativeUrls();
        testConfigStegoAndCbcDecrypt();
        testMultiRepoAndStoreHouse();
        testM3u8AdFilter();
        testM3u8AdFilterKeyPreservationAndIvShift();
        testRuleAndPdfhAndPlayLines();
        testSnifferMatcher();
        testStoreIsolationAndPanFiles();
        testPresetsAndHtmlGuardAndPanLoginHelpers();
        testLocalProxyCkAnd206Range();
        testPlayerHttpClientAndCastRelaySsrf();
        System.out.println("TVBOX_CORE_TESTS_OK passed=" + passed);
    }

    private static void testConfigCommentsAndRelativeUrls() throws Exception {
        String json = "// header comment\n"
            + "{\n"
            + "  /* block comment */\n"
            + "  \"spider\": \"./spider.jar;md5;deadbeef\",\n"
            + "  \"sites\": [\n"
            + "    {\"key\": \"c1\", \"name\": \"采集1\", \"type\": 1, \"api\": \"https://cj.example.com/api.php/provide/vod/\",},\n"
            + "    {\"key\": \"r1\", \"name\": \"规则1\", \"type\": 3, \"api\": \"csp_XBPQ\", \"ext\": \"./rules/demo.json\"},\n"
            + "    {\"key\": \"j1\", \"name\": \"JS1\", \"type\": 3, \"api\": \"./drpy_libs/drpy2.min.js\", \"ext\": \"./js/demo.js\"},\n"
            + "    {\"key\": \"p1\", \"name\": \"网盘1\", \"type\": 3, \"api\": \"csp_Quark\", \"searchable\": 1},\n"
            + "  ],\n"
            + "  \"lives\": [{\"name\": \"综合直播\", \"url\": \"./live.txt\"}]\n"
            + "}";
        TvBoxConfigLoader.LoadedConfig cfg = TvBoxConfigLoader.parseBytes(
            json.getBytes(StandardCharsets.UTF_8), "https://cdn.example.com/tvbox/config.json", "okhttp/3.15");
        check("single-repo detected", !cfg.isMulti);
        check("spider relative URL resolved with md5",
            "https://cdn.example.com/tvbox/spider.jar;md5;deadbeef".equals(cfg.normalized.getString("spider")));
        JSONArray sites = cfg.normalized.getJSONArray("sites");
        check("4 sites parsed with trailing commas stripped", sites.length() == 4);
        check("site 0 classified maccms_json and https intact",
            "maccms_json".equals(sites.getJSONObject(0).getString("engineKind"))
                && "https://cj.example.com/api.php/provide/vod/".equals(sites.getJSONObject(0).getString("api")));
        check("site 1 classified rule with resolved ext",
            "rule".equals(sites.getJSONObject(1).getString("engineKind"))
                && "https://cdn.example.com/tvbox/rules/demo.json".equals(sites.getJSONObject(1).getString("ext")));
        check("site 2 classified js with resolved api",
            "js".equals(sites.getJSONObject(2).getString("engineKind"))
                && "https://cdn.example.com/tvbox/drpy_libs/drpy2.min.js".equals(sites.getJSONObject(2).getString("api")));
        check("site 3 classified jar",
            "jar".equals(sites.getJSONObject(3).getString("engineKind")));
        check("lives relative URL resolved",
            "https://cdn.example.com/tvbox/live.txt".equals(cfg.normalized.getJSONArray("lives").getJSONObject(0).getString("url")));
        check("Chinese IDN domain normalized to Punycode",
            TvBoxHttp.validateUri("http://www.饭太硬.net/tv", false) != null
                && "www.xn--sss604efuw.net".equals(TvBoxHttp.validateUri("http://www.饭太硬.net/tv", false).getHost()));
    }

    private static void testConfigStegoAndCbcDecrypt() throws Exception {
        String plain = "{\"sites\":[{\"key\":\"s1\",\"name\":\"图藏源\",\"type\":1,\"api\":\"https://a.test/api\"}]}";
        String b64 = Base64.getEncoder().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
        byte[] fakeJpgHeader = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 'J', 'F', 'I', 'F'};
        byte[] suffix = ("**" + b64).getBytes(StandardCharsets.UTF_8);
        byte[] stego = new byte[fakeJpgHeader.length + suffix.length];
        System.arraycopy(fakeJpgHeader, 0, stego, 0, fakeJpgHeader.length);
        System.arraycopy(suffix, 0, stego, fakeJpgHeader.length, suffix.length);

        TvBoxConfigLoader.LoadedConfig cfg1 = TvBoxConfigLoader.parseBytes(stego, "https://a.test/pic.jpg", "okhttp/3.15");
        check("image-stego **Base64 config unwrapped",
            "图藏源".equals(cfg1.normalized.getJSONArray("sites").getJSONObject(0).getString("name")));

        // Build standard TVBox AES-128-CBC hex config: hex("$#") + hex(key) + hex("#$") + hex(cipher) + hex(iv13)
        String keyRaw = "hongguokey";
        String ivRaw = "1234567890123"; // 13 chars -> 26 hex chars, padded with '0' to 16 bytes
        byte[] key16 = pad16(keyRaw.getBytes(StandardCharsets.UTF_8));
        byte[] iv16 = pad16(ivRaw.getBytes(StandardCharsets.UTF_8));
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key16, "AES"), new IvParameterSpec(iv16));
        byte[] enc = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        String cbcHex = "2423" + toHex(keyRaw.getBytes(StandardCharsets.UTF_8)) + "2324" + toHex(enc) + toHex(ivRaw.getBytes(StandardCharsets.UTF_8));
        TvBoxConfigLoader.LoadedConfig cfg2 = TvBoxConfigLoader.parseBytes(cbcHex.getBytes(StandardCharsets.UTF_8), "https://a.test/enc", "okhttp/3.15");
        check("TVBox AES-128-CBC hex config decrypted",
            "s1".equals(cfg2.normalized.getJSONArray("sites").getJSONObject(0).getString("key")));
    }

    private static void testMultiRepoAndStoreHouse() throws Exception {
        String multi = "{\"urls\":[{\"name\":\"主仓\",\"url\":\"./main.json\"},{\"name\":\"备仓\",\"url\":\"https://b.test/sub.json\"}]}";
        TvBoxConfigLoader.LoadedConfig m = TvBoxConfigLoader.parseBytes(multi.getBytes(StandardCharsets.UTF_8), "https://a.test/dc.json", "okhttp/3.15");
        check("multi-repo urls detected", m.isMulti && m.repos.length() == 2);
        check("multi-repo relative child resolved", "https://a.test/main.json".equals(m.repos.getJSONObject(0).getString("url")));

        String warehouse = "{\"storeHouse\":[{\"sourceName\":\"多仓1\",\"sourceUrl\":\"https://c.test/dc1.json\"}]}";
        TvBoxConfigLoader.LoadedConfig w = TvBoxConfigLoader.parseBytes(warehouse.getBytes(StandardCharsets.UTF_8), "https://c.test/wh.json", "okhttp/3.15");
        check("storeHouse warehouse detected", w.isMulti && w.repos.length() == 1 && "多仓1".equals(w.repos.getJSONObject(0).getString("name")));
    }

    private static void testM3u8AdFilter() {
        StringBuilder sb = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-KEY:METHOD=AES-128,URI=\"enc.key\"\n");
        for (int i = 0; i < 10; i++) {
            sb.append("#EXTINF:5.0,\nseg_").append(i).append(".ts\n");
        }
        // Ad discontinuity block from foreign host + regex ad segment
        sb.append("#EXT-X-DISCONTINUITY\n#EXTINF:8.0,\nhttps://ad.evil.test/promo/ad1.ts\n#EXTINF:7.0,\nhttps://ad.evil.test/promo/ad2.ts\n#EXT-X-DISCONTINUITY\n");
        sb.append("#EXTINF:5.0,\nseg_10.ts\n#EXT-X-ENDLIST\n");

        List<Pattern> pats = Collections.singletonList(Pattern.compile("promo/ad"));
        String out = TvBoxM3u8AdFilter.filterAndRewrite(sb.toString(), URI.create("https://cdn.movie.test/v1/index.m3u8"), pats,
            (absUrl, pl) -> "http://127.0.0.1:9978/media/s1/" + absUrl);
        check("m3u8 ad segments stripped", !out.contains("ad1.ts") && !out.contains("ad2.ts"));
        check("m3u8 valid segments preserved and rewritten", out.contains("http://127.0.0.1:9978/media/s1/https://cdn.movie.test/v1/seg_0.ts")
            && out.contains("seg_10.ts"));
        check("m3u8 AES key URI rewritten", out.contains("URI=\"http://127.0.0.1:9978/media/s1/https://cdn.movie.test/v1/enc.key\""));
    }

    private static void testM3u8AdFilterKeyPreservationAndIvShift() {
        // Test 1: Implicit-IV AES-128 with MEDIA-SEQUENCE=10 and mid-roll dropped ads -> post-ad segments get explicit IV=0x...origSeq
        StringBuilder sb = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-MEDIA-SEQUENCE:10\n#EXT-X-TARGETDURATION:6\n#EXT-X-KEY:METHOD=AES-128,URI=\"k1.key\"\n");
        sb.append("#EXTINF:5.0,\nseg0.ts\n");           // origSeq 10, emitted 10 (no IV needed)
        sb.append("#EXTINF:5.0,\nad_drop.ts\n");        // origSeq 11, dropped
        sb.append("#EXT-X-KEY:METHOD=AES-128,URI=\"k2.key\"\n");
        sb.append("#EXT-X-MAP:URI=\"init2.mp4\"\n");
        sb.append("#EXTINF:5.0,\nad_drop2.ts\n");       // origSeq 12, dropped — MUST NOT drop k2.key or init2.mp4!
        sb.append("#EXTINF:5.0,\nseg3.ts\n");           // origSeq 13, emitted 11 -> needs k2.key + IV=0x...0d & init2.mp4
        sb.append("#EXTINF:5.0,\nseg4.ts\n");           // origSeq 14, emitted 12 -> needs k2.key + IV=0x...0e
        sb.append("#EXT-X-ENDLIST\n");

        List<Pattern> pats = Collections.singletonList(Pattern.compile("ad_drop"));
        String out = TvBoxM3u8AdFilter.filterAndRewrite(sb.toString(), URI.create("https://cdn.movie.test/v2/index.m3u8"), pats,
            (absUrl, pl) -> "https://proxy.local/" + absUrl.substring(absUrl.lastIndexOf('/') + 1));
        check("dropped ad segments omitted in AES-128 test", !out.contains("ad_drop"));
        check("key & map on dropped segment preserved for next kept segment",
            out.contains("URI=\"https://proxy.local/k2.key\"") && out.contains("#EXT-X-MAP:URI=\"https://proxy.local/init2.mp4\""));
        check("shifted implicit-IV AES-128 segments receive explicit RFC8216 sequence IVs",
            out.contains("IV=0x0000000000000000000000000000000d") && out.contains("IV=0x0000000000000000000000000000000e"));
        check("unshifted pre-ad segment keeps original key without redundant IV",
            out.contains("#EXT-X-KEY:METHOD=AES-128,URI=\"https://proxy.local/k1.key\"\n#EXTINF:5.0,\nhttps://proxy.local/seg0.ts"));

        // Test 2: Explicit-IV AES-128 key on dropped segment preserved without duplicating IV=
        String explicitPl = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-KEY:METHOD=AES-128,URI=\"kx.key\",IV=0x11223344556677889900aabbccddeeff\n"
            + "#EXTINF:5.0,\nad_drop.ts\n#EXTINF:5.0,\nseg_ok.ts\n#EXT-X-ENDLIST\n";
        String outExp = TvBoxM3u8AdFilter.filterAndRewrite(explicitPl, URI.create("https://cdn.movie.test/v3/index.m3u8"), pats, null);
        check("explicit-IV AES-128 preserved without duplicate IV attribute",
            outExp.contains("IV=0x11223344556677889900aabbccddeeff") && outExp.indexOf("IV=") == outExp.lastIndexOf("IV="));
    }

    private static void testRuleAndPdfhAndPlayLines() throws Exception {
        String html = "<div class='card'><a href='/vod/101.html' title='三体'><img data-original='/p/1.jpg'/><span>更新至30集</span></a></div>"
            + "<div class='card'><a href='/vod/102.html' title='流浪地球'><img data-original='/p/2.jpg'/><span>4K原画</span></a></div>";
        List<String> blocks = TvBoxRuleEngine.splitBetweenAll(html, "<div class='card'>&&</div>");
        check("XBPQ splitBetweenAll extracts 2 blocks", blocks.size() == 2);
        check("XBPQ matchBetween extracts title", "三体".equals(TvBoxRuleEngine.matchBetween(blocks.get(0), "title='&&'")));
        check("XBPQ matchBetween supports chained multi-anchor a&&b&&c",
            "/vod/101.html".equals(TvBoxRuleEngine.matchBetween(blocks.get(0), "<a &&href='&&'")));
        check("wrapPosterUrl strips chained @Referer and @User-Agent and proxies http",
            TvBoxEngine.wrapPosterUrl("http://img.test/p.jpg@Referer=https://ref.test@User-Agent=UA")
                .contains("/tvbox-img?u=http%3A%2F%2Fimg.test%2Fp.jpg&r=https%3A%2F%2Fref.test"));
        check("QuickJS pdfh extracts text & relative url",
            "三体".equals(TvBoxJsEngine.evalPdfh(html, "div.card:eq(0) a&&title", ""))
                && "https://site.test/vod/102.html".equals(TvBoxJsEngine.evalPdfh(html, "div.card:eq(1) a&&href", "https://site.test/")));
        JSONArray pdfa = new JSONArray(TvBoxJsEngine.evalPdfaJson(html, "div.card"));
        check("QuickJS pdfa extracts 2 elements", pdfa.length() == 2);

        JSONArray lines = TvBoxEngine.parsePlayLines("夸克4K$$$直连线路", "第1集$https://p/1#第2集$https://p/2$$$HD$https://d/1.m3u8");
        check("parsePlayLines splits flags and episodes",
            lines.length() == 2
                && "夸克4K".equals(lines.getJSONObject(0).getString("flag"))
                && lines.getJSONObject(0).getJSONArray("episodes").length() == 2
                && "HD".equals(lines.getJSONObject(1).getJSONArray("episodes").getJSONObject(0).getString("name")));
    }

    private static void testSnifferMatcher() {
        check("sniffer accepts m3u8/mp4/flv",
            TvBoxSniffer.isVideoCandidate("https://cdn.test/live/index.m3u8?k=1", null, null)
                && TvBoxSniffer.isVideoCandidate("https://cdn.test/movie.mp4", null, null));
        check("sniffer rejects parser wrapper url=http",
            !TvBoxSniffer.isVideoCandidate("https://jx.test/?url=https://iqiyi.com/v.html", null, null));
        check("sniffer respects custom exclude regex",
            !TvBoxSniffer.isVideoCandidate("https://cdn.test/ad_preview.m3u8", null, Pattern.compile("ad_preview")));
    }

    private static void testStoreIsolationAndPanFiles() throws Exception {
        File tmpDir = Files.createTempDirectory("tvbox-store-test-").toFile();
        try {
            TvBoxStore store = new TvBoxStore(tmpDir);
            check("allowJar defaults to false for safety", !store.isAllowJar());
            store.setAllowJar(true);
            check("allowJar persists", store.isAllowJar());

            store.savePanCredentials(new JSONObject().put("quark", "kps=1234567890abcdef; sign=xyz"));
            File quarkFile = new File(store.panDir(), "quark_cookie.txt");
            check("quark cookie mirrored to isolated pan/quark_cookie.txt", quarkFile.isFile() && Files.readString(quarkFile.toPath()).contains("kps=1234567890abcdef"));
            JSONObject state = store.getState();
            check("pan state masks cookie preview", state.getJSONObject("pan").getJSONObject("quark").getBoolean("configured")
                && !state.getJSONObject("pan").getJSONObject("quark").getString("preview").contains("1234567890abcdef"));

            store.recordHistory(new JSONObject().put("siteKey", "s1").put("siteName", "测试站").put("vodId", "v1")
                .put("vodName", "测试剧").put("vodPic", "http://img.test/h.jpg").put("flag", "夸克4K").put("epName", "第1集").put("epIndex", 0)
                .put("positionMs", 45000L).put("durationMs", 3600000L).put("introSkipMs", 90000L));
            JSONObject hist = store.getHistoryItem("s1", "v1");
            check("TVBox history & introSkip persisted in isolated store", hist != null && hist.getLong("introSkipMs") == 90000L);
            store.toggleFavorite(new JSONObject().put("siteKey", "s1").put("siteName", "测试站").put("vodId", "v1")
                .put("vodName", "测试剧").put("vodPic", "https://img1.doubanio.com/view/1.jpg"));
            JSONObject favState = store.getState();
            JSONObject fav0 = favState.getJSONArray("favorites").getJSONObject(0);
            check("favorites wrap hotlink/http poster via /tvbox-img while preserving vodPicRaw",
                fav0.getString("vodPic").contains("/tvbox-img?u=") && fav0.getString("vodPicRaw").contains("doubanio.com"));
            check("getState includes curated popular presets", favState.getJSONArray("presets").length() >= 10);
        } finally {
            deleteRec(tmpDir);
        }
    }

    private static void testPresetsAndHtmlGuardAndPanLoginHelpers() throws Exception {
        // 1. Built-in preset imports offline and picks playable non-Jar site by default
        File tmpDir = Files.createTempDirectory("tvbox-preset-test-").toFile();
        try {
            TvBoxStore store = new TvBoxStore(tmpDir);
            JSONObject st = store.addPreset("builtin_maccms");
            check("builtin_maccms preset imports 7 MacCMS sites",
                st.getJSONArray("sites").length() == 7 && "ffzy".equals(st.getString("activeSiteKey")));

            // Mixed jar + rule config should select non-Jar rule site when allowJar=false
            String mixed = "{\"sites\":[{\"key\":\"j1\",\"name\":\"Jar站\",\"type\":3,\"api\":\"csp_Quark\"},{\"key\":\"r1\",\"name\":\"规则站\",\"type\":3,\"api\":\"csp_XBPQ\",\"ext\":\"{}\"}]}";
            JSONObject st2 = store.addConfigText("混合仓", mixed, "text");
            check("pickDefaultSiteKey skips Jar site when allowJar is false",
                "r1".equals(st2.getString("activeSiteKey")));
        } finally {
            deleteRec(tmpDir);
        }

        // 2. HTML page guard returns concise Chinese message instead of CSS parse error
        boolean htmlRejected = false;
        try {
            TvBoxConfigLoader.parseBytes("<!DOCTYPE html><html><head><style>body{color:#fff}</style></head></html>".getBytes(StandardCharsets.UTF_8), "https://dead.test/", "okhttp/3.15");
        } catch (Exception e) {
            htmlRejected = e.getMessage() != null && e.getMessage().contains("网页 HTML");
        }
        check("HTML response cleanly rejected by TvBoxConfigLoader", htmlRejected);

        // 3. Phone quick Pan login cookie/token extraction helpers
        String merged = TvBoxPanLoginActivity.mergeCookies("a=1; __pus=tok123", "__pus=tok456; b=2");
        check("mergeCookies deduplicates preserving latest value",
            merged.contains("a=1") && merged.contains("__pus=tok456") && merged.contains("b=2") && !merged.contains("tok123"));
        check("quark requires __pus or __puus",
            !TvBoxPanLoginActivity.extractValidCredential("quark", "a=1; __pus=abc123", "").isEmpty()
                && TvBoxPanLoginActivity.extractValidCredential("quark", "a=1; foo=bar", "").isEmpty());
        check("ali extracts refresh_token >= 16 chars and unquotes JS string",
            "0123456789abcdef0123".equals(TvBoxPanLoginActivity.extractValidCredential("ali", "",
                TvBoxPanLoginActivity.unquoteJsString("\"0123456789abcdef0123\"")))
                && TvBoxPanLoginActivity.extractValidCredential("ali", "", "short").isEmpty());
        check("pan115 requires UID + CID + SEID",
            !TvBoxPanLoginActivity.extractValidCredential("pan115", "UID=1; CID=2; SEID=3", "").isEmpty()
                && TvBoxPanLoginActivity.extractValidCredential("pan115", "UID=1; CID=2", "").isEmpty());
        check("baidu requires BDUSS",
            !TvBoxPanLoginActivity.extractValidCredential("baidu", "BDUSS=xyz123; STOKEN=abc", "").isEmpty()
                && TvBoxPanLoginActivity.extractValidCredential("baidu", "STOKEN=abc", "").isEmpty());
        check("specFor resolves 5 supported providers and rejects unknown",
            TvBoxPanLoginActivity.specFor("quark") != null
                && TvBoxPanLoginActivity.specFor("uc") != null
                && TvBoxPanLoginActivity.specFor("ali") != null
                && TvBoxPanLoginActivity.specFor("pan115") != null
                && TvBoxPanLoginActivity.specFor("baidu") != null
                && TvBoxPanLoginActivity.specFor("unknown") == null);
    }

    private static void testLocalProxyCkAnd206Range() throws Exception {
        TvBoxProxyServer proxy = TvBoxProxyServer.shared();
        int port = proxy.ensureStarted();
        check("proxy server bound on valid loopback port", port >= 9978 || port > 0);

        // 1. Test /proxy?do=ck port discovery
        HttpURLConnection ck = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/proxy?do=ck").openConnection();
        check("GET /proxy?do=ck returns 200 ok", ck.getResponseCode() == 200
            && "ok".equals(new String(ck.getInputStream().readAllBytes(), StandardCharsets.UTF_8)));

        // 2. Test 206 Partial Content Object[4] response (cloud-drive 4K seek protocol)
        byte[] samplePayload = "0123456789ABCDEF".getBytes(StandardCharsets.UTF_8);
        proxy.setDispatcher(params -> {
            if ("quark".equals(params.get("do"))) {
                String range = params.getOrDefault("range", "");
                Map<String, String> hdrs = new LinkedHashMap<>();
                hdrs.put("Content-Range", "bytes 4-7/16");
                hdrs.put("Content-Length", "4");
                hdrs.put("Accept-Ranges", "bytes");
                hdrs.put("X-Saw-Range", range);
                return new Object[]{206, "video/mp4", new ByteArrayInputStream(samplePayload, 4, 4), hdrs};
            }
            return null;
        });

        HttpURLConnection rangeReq = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/proxy?do=quark&fid=test").openConnection();
        rangeReq.setRequestProperty("Range", "bytes=4-7");
        int code = rangeReq.getResponseCode();
        String body = new String(rangeReq.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        check("GET /proxy?do=quark returns 206 with Content-Range & exact bytes",
            code == 206 && "4567".equals(body)
                && "bytes 4-7/16".equals(rangeReq.getHeaderField("Content-Range"))
                && "bytes=4-7".equals(rangeReq.getHeaderField("X-Saw-Range")));
    }

    private static void testPlayerHttpClientAndCastRelaySsrf() throws Exception {
        TvBoxProxyServer proxy = TvBoxProxyServer.shared();
        int port = proxy.ensureStarted();

        // 1. Verify TvBoxProxyServer loopback boundary helpers
        check("isOwnProxyEndpoint allows active port /proxy",
            proxy.isOwnProxyEndpoint("http://127.0.0.1:" + port + "/proxy?do=ck"));
        check("isOwnProxyEndpoint rejects other loopback port",
            !proxy.isOwnProxyEndpoint("http://127.0.0.1:" + (port + 1) + "/proxy?do=ck"));

        // 2. Verify TvBoxHttp.playerHttpClient() can fetch local proxy port and rejects unrelated loopback port
        okhttp3.OkHttpClient playerClient = TvBoxHttp.playerHttpClient();
        try (okhttp3.Response resp = playerClient.newCall(
            new okhttp3.Request.Builder().url("http://127.0.0.1:" + port + "/proxy?do=ck").build()).execute()) {
            check("playerHttpClient reaches own local TvBoxProxyServer loopback",
                resp.code() == 200 && "ok".equals(resp.body().string()));
        }
        try (ServerSocket other = new ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"))) {
            boolean blocked = false;
            try (okhttp3.Response ignored = playerClient.newCall(
                new okhttp3.Request.Builder().url("http://127.0.0.1:" + other.getLocalPort() + "/").build()).execute()) {
                blocked = false;
            } catch (java.io.IOException expected) {
                blocked = true;
            }
            check("playerHttpClient blocks unrelated loopback port", blocked);
        }

        // 3. Verify TvBoxCastSource.RelayStream rejects arbitrary LAN-supplied Base64 URLs (SSRF)
        //    and relays opaque registered HLS segments cleanly.
        proxy.setDispatcher(params -> {
            if ("casttest".equals(params.get("do"))) {
                String seg = params.getOrDefault("seg", "");
                if ("0".equals(seg)) {
                    return new Object[]{200, "video/mp2t", "TS_BYTES_OK".getBytes(StandardCharsets.UTF_8)};
                }
                String m3u8 = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXTINF:5.0,\n"
                    + "http://127.0.0.1:" + port + "/proxy?do=casttest&seg=0\n#EXT-X-ENDLIST\n";
                return new Object[]{200, "application/vnd.apple.mpegurl", m3u8.getBytes(StandardCharsets.UTF_8)};
            }
            return null;
        });
        String entryUrl = "http://127.0.0.1:" + port + "/proxy?do=casttest";
        TvBoxCastSource.RelayStream relay = new TvBoxCastSource.RelayStream(entryUrl, true);

        // Attempt SSRF with arbitrary base64 URL before/after playlist fetch
        String forgedB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(
            ("http://127.0.0.1:" + port + "/proxy?do=ck").getBytes(StandardCharsets.UTF_8));
        java.io.ByteArrayOutputStream forgedOut = new java.io.ByteArrayOutputStream();
        int[] forgedStatus = new int[1];
        relay.serve("seg/" + forgedB64 + ".ts", "GET", "", "http://192.168.1.2:8888", "/cast/", "", forgedOut, () -> true, null, s -> forgedStatus[0] = s);
        check("RelayStream blocks forged Base64 LAN SSRF segment with 404", forgedStatus[0] == 404);

        // Fetch entry playlist and extract opaque segment path
        java.io.ByteArrayOutputStream plOut = new java.io.ByteArrayOutputStream();
        int[] plStatus = new int[1];
        relay.serve("index.m3u8", "GET", "", "http://192.168.1.2:8888", "/cast/", "", plOut, () -> true, null, s -> plStatus[0] = s);
        String plResp = plOut.toString(StandardCharsets.UTF_8);
        check("RelayStream rewrites HLS entry to opaque seg/s0.ts without leaking local URL",
            plStatus[0] == 200 && plResp.contains("http://192.168.1.2:8888/cast/seg/s0.ts") && !plResp.contains("127.0.0.1"));

        // Fetch opaque registered segment s0.ts
        java.io.ByteArrayOutputStream segOut = new java.io.ByteArrayOutputStream();
        int[] segStatus = new int[1];
        relay.serve("seg/s0.ts", "GET", "", "http://192.168.1.2:8888", "/cast/", "", segOut, () -> true, null, s -> segStatus[0] = s);
        check("RelayStream serves registered opaque segment s0.ts",
            segStatus[0] == 200 && segOut.toString(StandardCharsets.UTF_8).endsWith("TS_BYTES_OK"));
    }

    private static byte[] pad16(byte[] src) {
        byte[] out = new byte[16];
        for (int i = 0; i < 16; i++) out[i] = i < src.length ? src[i] : (byte) '0';
        return out;
    }

    private static String toHex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }

    private static void deleteRec(File f) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteRec(c);
        }
        f.delete();
    }
}
