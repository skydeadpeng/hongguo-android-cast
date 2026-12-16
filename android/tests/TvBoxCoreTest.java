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
        testChineseUrlsGithubUnwrapAndXyqRuleAndDefaultPicker();
        testPanQrAuthAndVirtualFileServing();
        testStage3VaultSubtitleAndWebDav();
        testLegacyApi21VaultAndTvPosterNormalization();
        testWebDavLwwHistoryMergeAndSpeedMeter();
        testApi21MultiDexSpiderErrorGuardAndResetConfigs();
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
            File panJson = new File(tmpDir, "pan.json");
            String rawPanOnDisk = Files.readString(panJson.toPath());
            check("pan.json seals cookie with v1:gcm: ciphertext and writes no plaintext pan/*.txt",
                !quarkFile.exists()
                    && rawPanOnDisk.contains(TvBoxPanVault.PREFIX)
                    && !rawPanOnDisk.contains("1234567890abcdef")
                    && "kps=1234567890abcdef; sign=xyz".equals(store.getPanCredential("quark"))
                    && "kps=1234567890abcdef; sign=xyz".equals(TvBoxProxyServer.resolvePanVirtualFile("/file/quark_cookie.txt", store.getPanCredentials())));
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
            JSONArray presetsArr = favState.getJSONArray("presets");
            check("getState includes curated popular presets",
                presetsArr.length() >= 6 && "builtin_maccms".equals(presetsArr.getJSONObject(0).getString("id")));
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
            check("builtin_maccms preset imports 20 verified HTTPS MacCMS sites",
                st.getJSONArray("sites").length() == 20 && "hnzy".equals(st.getString("activeSiteKey")));
            check("curated presets exclude dead/bloated repos",
                TvBoxPresets.find("wangxiaoer") == null && TvBoxPresets.find("tvyuan_full") == null
                    && TvBoxPresets.find("fantaiying") != null && TvBoxPresets.find("xiaosa") != null);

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
        TvBoxCastSource.RelayStream relay = TvBoxCastSource.RelayStream.prepare(
            entryUrl, null, null, TvBoxCastSource.TVBOX_UPSTREAM, () -> true);
        check("RelayStream auto-detects HLS even when URL has no .m3u8 suffix",
            relay.hls && "index.m3u8".equals(relay.entryName()));

        // Attempt SSRF with arbitrary base64 URL
        String token64 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String forgedB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(
            ("http://127.0.0.1:" + port + "/proxy?do=ck").getBytes(StandardCharsets.UTF_8));
        java.io.ByteArrayOutputStream forgedOut = new java.io.ByteArrayOutputStream();
        int[] forgedStatus = new int[1];
        relay.serve("seg/" + forgedB64 + ".ts", "GET", "", "http://192.168.1.2:8888", "/ext/" + token64, "", forgedOut, () -> true, null, s -> forgedStatus[0] = s);
        check("RelayStream blocks forged Base64 LAN SSRF segment with 404", forgedStatus[0] == 404);

        // Fetch entry playlist using real DlnaMediaServer/BrowserCastServer prefix (NO trailing slash!)
        java.io.ByteArrayOutputStream plOut = new java.io.ByteArrayOutputStream();
        int[] plStatus = new int[1];
        relay.serve("index.m3u8", "GET", "", "http://192.168.1.2:8888", "/ext/" + token64, "", plOut, () -> true, null, s -> plStatus[0] = s);
        String plResp = plOut.toString(StandardCharsets.UTF_8);
        String expectedSegUrl = "http://192.168.1.2:8888/ext/" + token64 + "/seg/s0.ts";
        check("RelayStream rewrites HLS entry with leading slash (/ext/<token>/seg/s0.ts) matching LAN servers",
            plStatus[0] == 200 && plResp.contains(expectedSegUrl) && !plResp.contains("127.0.0.1"));

        // Verify HEAD on index.m3u8 succeeds with 200 and exact Content-Length without hitting upstream
        java.io.ByteArrayOutputStream headOut = new java.io.ByteArrayOutputStream();
        int[] headStatus = new int[1];
        relay.serve("index.m3u8", "HEAD", "", "http://192.168.1.2:8888", "/ext/" + token64, "", headOut, () -> true, null, s -> headStatus[0] = s);
        String headResp = headOut.toString(StandardCharsets.US_ASCII);
        check("RelayStream serves HEAD index.m3u8 from memory with 200 and mpegurl MIME",
            headStatus[0] == 200 && headResp.contains("application/vnd.apple.mpegurl") && headResp.contains("Content-Length:"));

        // Fetch opaque registered segment s0.ts
        java.io.ByteArrayOutputStream segOut = new java.io.ByteArrayOutputStream();
        int[] segStatus = new int[1];
        relay.serve("seg/s0.ts", "GET", "", "http://192.168.1.2:8888", "/ext/" + token64, "", segOut, () -> true, null, s -> segStatus[0] = s);
        check("RelayStream serves registered opaque segment s0.ts",
            segStatus[0] == 200 && segOut.toString(StandardCharsets.UTF_8).endsWith("TS_BYTES_OK"));

        // 4. Verify master playlist unwrapping + AES-128 transparent decryption + fake PNG header stripping
        byte[] aesKey = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
        byte[] fakePngPlusTs = new byte[12 + 188 * 3];
        fakePngPlusTs[0] = (byte) 0x89; fakePngPlusTs[1] = 'P'; fakePngPlusTs[2] = 'N'; fakePngPlusTs[3] = 'G';
        fakePngPlusTs[12] = 0x47; fakePngPlusTs[12 + 188] = 0x47; fakePngPlusTs[12 + 376] = 0x47;
        fakePngPlusTs[13] = 0x55;
        javax.crypto.Cipher enc = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding");
        enc.init(javax.crypto.Cipher.ENCRYPT_MODE, new javax.crypto.spec.SecretKeySpec(aesKey, "AES"),
            new javax.crypto.spec.IvParameterSpec(SourceCastProxy.sequenceIv(1L)));
        byte[] encryptedSeg1 = enc.doFinal(fakePngPlusTs);

        String masterM3u8 = "#EXTM3U\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\nlow/media.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=1920x1080\nhd/media.m3u8\n";
        String hdMediaM3u8 = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-MEDIA-SEQUENCE:0\n"
            + "#EXT-X-KEY:METHOD=AES-128,URI=\"enc.key\"\n"
            + "#EXTINF:5.0,\nad_drop.ts\n"
            + "#EXTINF:5.0,\nreal_seg1.ts\n"
            + "#EXT-X-ENDLIST\n";
        int[] upstreamHeadCalls = new int[1];
        TvBoxCastSource.Upstream mockHlsUpstream = (target, method, hdrs, range, deadline, alive) -> {
            if ("HEAD".equalsIgnoreCase(method)) upstreamHeadCalls[0]++;
            String u = target.toASCIIString();
            if (u.endsWith("/master.m3u8")) {
                byte[] b = masterM3u8.getBytes(StandardCharsets.UTF_8);
                return new TvBoxCastSource.UpstreamReply(200, target, "application/vnd.apple.mpegurl", b.length, null, new ByteArrayInputStream(b), null);
            }
            if (u.endsWith("/hd/media.m3u8")) {
                byte[] b = hdMediaM3u8.getBytes(StandardCharsets.UTF_8);
                return new TvBoxCastSource.UpstreamReply(200, target, "application/vnd.apple.mpegurl", b.length, null, new ByteArrayInputStream(b), null);
            }
            if (u.endsWith("/hd/enc.key")) {
                return new TvBoxCastSource.UpstreamReply(200, target, "application/octet-stream", aesKey.length, null, new ByteArrayInputStream(aesKey), null);
            }
            if (u.endsWith("/hd/real_seg1.ts")) {
                return new TvBoxCastSource.UpstreamReply(200, target, "image/png", encryptedSeg1.length, null, new ByteArrayInputStream(encryptedSeg1), null);
            }
            return new TvBoxCastSource.UpstreamReply(404, target, "text/plain", 0, null, new ByteArrayInputStream(new byte[0]), null);
        };
        List<Pattern> adPats = Collections.singletonList(Pattern.compile("ad_drop\\.ts"));
        TvBoxCastSource.RelayStream aesRelay = TvBoxCastSource.RelayStream.prepare(
            "https://cdn.example.com/vod/master.m3u8", null, adPats, mockHlsUpstream, () -> true);
        check("RelayStream unwraps master playlist to 1080P variant",
            aesRelay.hls && aesRelay.selectedVariant != null && aesRelay.selectedVariant.height == 1080);

        java.io.ByteArrayOutputStream aesPlOut = new java.io.ByteArrayOutputStream();
        aesRelay.serve("index.m3u8", "GET", "", "http://192.168.1.9:7777", "/ext/" + token64, "", aesPlOut, () -> true, null, null);
        String aesPlText = aesPlOut.toString(StandardCharsets.UTF_8);
        check("RelayStream strips #EXT-X-KEY & ad segments and emits flat VOD playlist",
            !aesPlText.contains("#EXT-X-KEY") && aesPlText.contains("#EXT-X-PLAYLIST-TYPE:VOD")
                && aesPlText.contains("http://192.168.1.9:7777/ext/" + token64 + "/seg/s0.ts")
                && !aesPlText.contains("/seg/s1.ts"));

        java.io.ByteArrayOutputStream decOut = new java.io.ByteArrayOutputStream();
        int[] decStatus = new int[1];
        aesRelay.serve("seg/s0.ts", "GET", "", "http://192.168.1.9:7777", "/ext/" + token64, "", decOut, () -> true, null, s -> decStatus[0] = s);
        byte[] decRaw = decOut.toByteArray();
        int bodyStart = indexOfHeaderEnd(decRaw);
        check("RelayStream transparently decrypts shifted-IV AES-128 & strips fake PNG prefix to 0x47 TS",
            decStatus[0] == 200 && bodyStart > 0 && (decRaw.length - bodyStart) == 188 * 3
                && decRaw[bodyStart] == 0x47 && decRaw[bodyStart + 1] == 0x55 && decRaw[bodyStart + 188] == 0x47);
        check("RelayStream never invokes upstream HEAD during HLS playlist prepare/serve", upstreamHeadCalls[0] == 0);

        // 5. Verify progressive MP4 stream probe, HEAD synthesis on 405, and 206 Range forwarding
        byte[] mp4Data = new byte[1024];
        mp4Data[4] = 'f'; mp4Data[5] = 't'; mp4Data[6] = 'y'; mp4Data[7] = 'p';
        for (int i = 8; i < mp4Data.length; i++) mp4Data[i] = (byte) (i & 0xFF);
        TvBoxCastSource.Upstream mockMp4Upstream = (target, method, hdrs, range, deadline, alive) -> {
            if ("HEAD".equalsIgnoreCase(method)) {
                return new TvBoxCastSource.UpstreamReply(405, target, "text/plain", 0, null, new ByteArrayInputStream(new byte[0]), null);
            }
            if (range != null && range.startsWith("bytes=0-")) {
                int end = Math.min(mp4Data.length - 1, Integer.parseInt(range.substring(8)));
                byte[] slice = java.util.Arrays.copyOfRange(mp4Data, 0, end + 1);
                return new TvBoxCastSource.UpstreamReply(206, target, "video/mp4", slice.length,
                    "bytes 0-" + end + "/" + mp4Data.length, new ByteArrayInputStream(slice), null);
            }
            return new TvBoxCastSource.UpstreamReply(200, target, "video/mp4", mp4Data.length, null, new ByteArrayInputStream(mp4Data), null);
        };
        TvBoxCastSource.RelayStream mp4Relay = TvBoxCastSource.RelayStream.prepare(
            "https://pan.example.com/file?id=4k", null, null, mockMp4Upstream, () -> true);
        check("RelayStream detects progressive MP4 and learns total length from 206 Content-Range",
            !mp4Relay.hls && "video.mp4".equals(mp4Relay.entryName()) && mp4Relay.knownProgressiveLength == 1024L);
        java.io.ByteArrayOutputStream mp4HeadOut = new java.io.ByteArrayOutputStream();
        int[] mp4HeadSt = new int[1];
        mp4Relay.serve("video.mp4", "HEAD", "", "http://192.168.1.9:7777", "/ext/" + token64, "transferMode.dlna.org: Streaming\r\n", mp4HeadOut, () -> true, null, s -> mp4HeadSt[0] = s);
        String mp4HeadText = mp4HeadOut.toString(StandardCharsets.US_ASCII);
        check("RelayStream synthesizes 200 HEAD with DLNA features and known Content-Length when CDN rejects HEAD",
            mp4HeadSt[0] == 200 && mp4HeadText.contains("Content-Length: 1024") && mp4HeadText.contains("DLNA.ORG_OP=01"));
    }

    private static int indexOfHeaderEnd(byte[] raw) {
        for (int i = 0; i <= raw.length - 4; i++) {
            if (raw[i] == '\r' && raw[i + 1] == '\n' && raw[i + 2] == '\r' && raw[i + 3] == '\n') return i + 4;
        }
        return -1;
    }

    private static void testChineseUrlsGithubUnwrapAndXyqRuleAndDefaultPicker() throws Exception {
        // 1. Relative URL resolution with Chinese characters and [V2] brackets
        String base = "https://raw.githubusercontent.com/gaotianliuyun/gao/master/js.json";
        String resolvedBracket = TvBoxConfigLoader.resolveRelative(base, "./js/影视之家[V2].js");
        check("resolveRelative encodes Chinese and brackets cleanly",
            resolvedBracket.startsWith("https://raw.githubusercontent.com/gaotianliuyun/gao/master/js/")
                && resolvedBracket.contains("%5BV2%5D.js"));
        String resolvedJs = TvBoxJsEngine.joinRelativeUrl("https://raw.githubusercontent.com/a/b/main/libs/drpy2.min.js", "./模板.js");
        check("TvBoxJsEngine.joinRelativeUrl encodes Chinese module import",
            resolvedJs.equals("https://raw.githubusercontent.com/a/b/main/libs/%E6%A8%A1%E6%9D%BF.js"));

        // 2. Unwrap stale third-party GitHub proxies back to canonical raw.githubusercontent.com
        URI unwrapped1 = TvBoxHttp.unwrapKnownGithubProxy(URI.create("https://ghproxy.net/https://raw.githubusercontent.com/hjdhnx/dr_py/main/libs/drpy2.min.js"));
        check("unwrapKnownGithubProxy unwraps ghproxy.net",
            "https://raw.githubusercontent.com/hjdhnx/dr_py/main/libs/drpy2.min.js".equals(unwrapped1.toASCIIString()));
        URI unwrapped2 = TvBoxHttp.unwrapKnownGithubProxy(URI.create("https://gh-proxy.com/raw.githubusercontent.com//gaotianliuyun/gao/master/0827.json"));
        check("unwrapKnownGithubProxy unwraps double-slash gh-proxy.com",
            "https://raw.githubusercontent.com/gaotianliuyun/gao/master/0827.json".equals(unwrapped2.toASCIIString()));

        // 3. TvBoxStandardSite.appendParams deduplicates existing query parameters (e.g. ?ac=list + ac=detail)
        Map<String, String> p = new LinkedHashMap<>();
        p.put("ac", "detail");
        p.put("pg", "1");
        String deduped = TvBoxStandardSite.appendParams("https://suoniapi.com/api.php/provide/vod/?ac=list&foo=bar", p);
        check("appendParams replaces existing ac=list instead of duplicating ac=",
            deduped.contains("foo=bar") && deduped.contains("ac=detail") && !deduped.contains("ac=list"));

        // 4. Default site picker skips announcement/config/local utility sites
        File tmpDir = Files.createTempDirectory("tvbox-default-site-test").toFile();
        try {
            TvBoxStore store = new TvBoxStore(tmpDir);
            store.setAllowJar(true);
            String cfgJson = "{\"spider\":\"https://a.test/s.jar\",\"sites\":["
                + "{\"key\":\"notice\",\"name\":\"🐮【免费分享】🐮\",\"type\":3,\"api\":\"csp_NewDouBanGuard\"},"
                + "{\"key\":\"cfg\",\"name\":\"配置中心\",\"type\":3,\"api\":\"csp_Config\"},"
                + "{\"key\":\"vod1\",\"name\":\"真实影视\",\"type\":3,\"api\":\"csp_RealVod\"}"
                + "]}";
            JSONObject st = store.addConfigText("测试仓", cfgJson, "text");
            check("pickDefaultSiteKey skips banner and config sites to pick real VOD site",
                "vod1".equals(st.getString("activeSiteKey")));
        } finally {
            deleteRec(tmpDir);
        }

        // 5. XYQHiker home extracts categories from 分类名称 + 分类名称替换词 (previously returned empty!)
        JSONObject xyqRule = new JSONObject()
            .put("规则名", "测试XYQ")
            .put("是否开启获取首页数据", "0")
            .put("分类名称", "电影&电视剧&动漫")
            .put("分类名称替换词", "1&2&4")
            .put("链接是否直接播放", "1");
        JSONObject xyqSite = new JSONObject()
            .put("key", "xyq1").put("name", "测试XYQ").put("type", 3)
            .put("api", "csp_XYQHiker").put("ext", xyqRule);
        JSONObject xyqHome = TvBoxRuleEngine.home(xyqSite);
        JSONArray xyqCls = xyqHome.getJSONArray("class");
        check("XYQHiker home extracts all 3 categories",
            xyqCls.length() == 3
                && "电影".equals(xyqCls.getJSONObject(0).getString("type_name"))
                && "4".equals(xyqCls.getJSONObject(2).getString("type_id")));
        JSONObject xyqDetail = TvBoxRuleEngine.detail(xyqSite, "https://cdn.test/video.m3u8");
        check("XYQHiker direct-play detail returns playable episode",
            xyqDetail.getJSONArray("list").getJSONObject(0).getString("vod_play_url").contains("https://cdn.test/video.m3u8"));
    }

    private static void testPanQrAuthAndVirtualFileServing() throws Exception {
        // 1. Official QR session & poll parsing for all 5 cloud drives
        check("TvBoxPanQrAuth supports all 5 providers",
            TvBoxPanQrAuth.supportsQr("quark") && TvBoxPanQrAuth.supportsQr("uc")
                && TvBoxPanQrAuth.supportsQr("ali") && TvBoxPanQrAuth.supportsQr("pan115")
                && TvBoxPanQrAuth.supportsQr("baidu") && !TvBoxPanQrAuth.supportsQr("pikpak"));

        TvBoxPanQrAuth.Session qSess = TvBoxPanQrAuth.parseQuarkSession(
            new JSONObject("{\"status\":2000000,\"data\":{\"members\":{\"token\":\"tok_quark_123\"}}}"), "req-1");
        check("Quark QR session builds official su.quark.cn URL",
            qSess.qrContent.startsWith("https://su.quark.cn/4_eMHBJ?token=tok_quark_123"));

        TvBoxPanQrAuth.Session uSess = TvBoxPanQrAuth.parseUcSession(
            new JSONObject("{\"status\":2000000,\"data\":{\"members\":{\"token\":\"tok_uc_456\"}}}"), "req-2");
        check("UC QR session builds official su.uc.cn URL",
            uSess.qrContent.startsWith("https://su.uc.cn/1_n0ZCv?") && uSess.qrContent.contains("token=tok_uc_456"));

        TvBoxPanQrAuth.Session aSess = TvBoxPanQrAuth.parseAliSession(
            new JSONObject("{\"content\":{\"success\":true,\"data\":{\"t\":1700000000,\"ck\":\"ck999\",\"codeContent\":\"https://passport.aliyundrive.com/qrcodeCheck.htm?lgToken=abc\"}}}"));
        check("Aliyun Drive QR session extracts t, ck, and codeContent",
            "ck999".equals(aSess.ck) && "1700000000".equals(aSess.t) && aSess.qrContent.contains("lgToken=abc"));

        String bizExtJson = "{\"pds_login_result\":{\"refreshToken\":\"ali_refresh_token_0123456789abcdef\"}}";
        String bizExtB64 = java.util.Base64.getEncoder().encodeToString(bizExtJson.getBytes(StandardCharsets.UTF_8));
        TvBoxPanQrAuth.PollResult aliConfirmed = TvBoxPanQrAuth.parseAliPollResponse(
            new JSONObject().put("content", new JSONObject().put("data",
                new JSONObject().put("qrCodeStatus", "CONFIRMED").put("bizExt", bizExtB64))));
        check("Aliyun Drive CONFIRMED decodes bizExt refreshToken",
            aliConfirmed.state == TvBoxPanQrAuth.PollState.CONFIRMED
                && "ali_refresh_token_0123456789abcdef".equals(aliConfirmed.credential));
        TvBoxPanQrAuth.PollResult aliScanned = TvBoxPanQrAuth.parseAliPollResponse(
            new JSONObject("{\"content\":{\"data\":{\"qrCodeStatus\":\"SCANED\"}}}"));
        check("Aliyun Drive SCANED reports SCANNED state",
            aliScanned.state == TvBoxPanQrAuth.PollState.SCANNED);

        TvBoxPanQrAuth.Session s115 = TvBoxPanQrAuth.parse115Session(
            new JSONObject("{\"state\":1,\"data\":{\"uid\":\"u115\",\"time\":12345,\"sign\":\"sig115\",\"qrcode\":\"https://115.com/scan/dg-u115\"}}"));
        check("115 QR session extracts uid/sign/qrcode",
            "u115".equals(s115.token) && "sig115".equals(s115.sign) && s115.qrContent.contains("dg-u115"));
        String ck115 = TvBoxPanQrAuth.parse115LoginCookie(
            new JSONObject("{\"state\":1,\"data\":{\"cookie\":{\"UID\":\"1_A\",\"CID\":\"2_B\",\"SEID\":\"3_C\",\"KID\":\"4_D\"}}}"), null);
        check("115 login parser emits complete UID/CID/SEID/KID cookie",
            ck115.contains("UID=1_A") && ck115.contains("CID=2_B") && ck115.contains("SEID=3_C") && ck115.contains("KID=4_D"));

        TvBoxPanQrAuth.PollResult bdWait = TvBoxPanQrAuth.parseBaiduUnicast("{\"errno\":1}");
        TvBoxPanQrAuth.PollResult bdScan = TvBoxPanQrAuth.parseBaiduUnicast("{\"errno\":0,\"channel_v\":\"{\\\"status\\\":1}\"}");
        TvBoxPanQrAuth.PollResult bdOk = TvBoxPanQrAuth.parseBaiduUnicast("{\"errno\":0,\"channel_v\":\"{\\\"status\\\":0,\\\"v\\\":\\\"bduss_ticket_xyz\\\"}\"}");
        check("Baidu unicast parses WAITING, SCANNED, and CONFIRMED ticket",
            bdWait.state == TvBoxPanQrAuth.PollState.WAITING
                && bdScan.state == TvBoxPanQrAuth.PollState.SCANNED
                && bdOk.state == TvBoxPanQrAuth.PollState.CONFIRMED
                && "bduss_ticket_xyz".equals(bdOk.credential));

        Map<String, List<String>> scHeaders = new LinkedHashMap<>();
        scHeaders.put("Set-Cookie", java.util.Arrays.asList(
            "__pus=pus_val; Path=/; HttpOnly",
            "__puus=deleted; Max-Age=0; Path=/",
            "__puus=puus_real; Path=/; Secure"));
        Map<String, String> collected = new LinkedHashMap<>();
        TvBoxPanQrAuth.collectSetCookies(scHeaders, collected);
        check("collectSetCookies ignores deleted/Max-Age=0 and merges __pus + __puus",
            "pus_val".equals(collected.get("__pus")) && "puus_real".equals(collected.get("__puus")));

        // 2. Virtual /file/... pan credential serving + traversal block + Jar ext rewriting
        Map<String, String> panMap = new LinkedHashMap<>();
        panMap.put("quark", "__pus=q1; __puus=q2");
        panMap.put("uc", "__pus=u1; __puus=u2");
        panMap.put("ali", "ali_tok_1234567890abcdef");
        panMap.put("pan115", "UID=1; CID=2; SEID=3");
        panMap.put("baidu", "BDUSS=bd1; STOKEN=st1");
        check("Proxy /file/TVBox/quark_cookie.txt serves saved Quark cookie case-insensitively",
            "__pus=q1; __puus=q2".equals(TvBoxProxyServer.resolvePanVirtualFile("/file/TVBox/quark_cookie.txt", panMap)));
        check("Proxy /file/tvbox/token.txt serves saved Ali token",
            "ali_tok_1234567890abcdef".equals(TvBoxProxyServer.resolvePanVirtualFile("/file/tvbox/token.txt", panMap)));
        String tokenm = TvBoxProxyServer.resolvePanVirtualFile("/file/TVBox/tokenm.json", panMap);
        JSONObject tokenmObj = new JSONObject(tokenm);
        check("Proxy /file/TVBox/tokenm.json synthesizes complete multi-pan JSON",
            "ali_tok_1234567890abcdef".equals(tokenmObj.getString("token"))
                && "__pus=q1; __puus=q2".equals(tokenmObj.getString("quark_cookie"))
                && "UID=1; CID=2; SEID=3".equals(tokenmObj.getString("pan115_cookie")));
        check("Proxy /file/ blocks path traversal and unknown arbitrary files",
            TvBoxProxyServer.resolvePanVirtualFile("/file/../../etc/passwd", panMap) == null
                && TvBoxProxyServer.resolvePanVirtualFile("/file/tvbox/%2e%2e/secret.txt", panMap) == null
                && TvBoxProxyServer.resolvePanVirtualFile("/file/tvbox/unknown.db", panMap) == null);

        String rewrittenClan = TvBoxJarLoader.resolveSpiderExtText("clan://localhost/TVBox/quark_cookie.txt", panMap, 9981);
        check("JarLoader rewrites clan://localhost/ to active loopback /file/ port",
            "http://127.0.0.1:9981/file/TVBox/quark_cookie.txt".equals(rewrittenClan));
        String filledJson = TvBoxJarLoader.resolveSpiderExtText(
            "{\"quark_cookie\":\"\",\"uc_cookie\":\"keep_me\",\"aliToken\":\"\",\"cookie115\":\"\"}", panMap, 9978);
        JSONObject filledObj = new JSONObject(filledJson);
        check("JarLoader fills blank pan JSON keys without overwriting explicit values",
            "__pus=q1; __puus=q2".equals(filledObj.getString("quark_cookie"))
                && "keep_me".equals(filledObj.getString("uc_cookie"))
                && "ali_tok_1234567890abcdef".equals(filledObj.getString("aliToken"))
                && "UID=1; CID=2; SEID=3".equals(filledObj.getString("cookie115")));

        // 3. Direct .m3u8 line auto-promotion ahead of HTML share wrappers on MacCMS sites
        JSONArray promoted = TvBoxEngine.parsePlayLines(
            "feifan$$$ffm3u8",
            "第1集$https://share.ffzy.test/play/123$$$第1集$https://cdn.ffzy.test/123/index.m3u8",
            true);
        check("parsePlayLines promotes direct .m3u8 line ahead of HTML wrapper for MacCMS",
            promoted.length() == 2 && "ffm3u8".equals(promoted.getJSONObject(0).getString("flag")));

        // 4. cleanCategories filters adult categories on built-in pack while preserving normal categories
        JSONArray rawCls = new JSONArray()
            .put(new JSONObject().put("type_id", "1").put("type_name", "电影"))
            .put(new JSONObject().put("type_id", "2").put("type_name", "伦理片"))
            .put(new JSONObject().put("type_id", "3").put("type_name", "福利视频"))
            .put(new JSONObject().put("type_id", "4").put("type_name", "连续剧"));
        JSONArray cleanCls = TvBoxStandardSite.filterCategoriesArray(rawCls, new JSONObject().put("cleanCategories", true));
        check("cleanCategories filters adult categories cleanly",
            cleanCls.length() == 2
                && "电影".equals(cleanCls.getJSONObject(0).getString("type_name"))
                && "连续剧".equals(cleanCls.getJSONObject(1).getString("type_name")));

        // 5. Site health probe persistence, fastest-first sorting, and auto-switch away from dead active site
        File healthTmp = Files.createTempDirectory("tvbox-health-test-").toFile();
        try {
            TvBoxStore hStore = new TvBoxStore(healthTmp);
            String cfg = "{\"sites\":["
                + "{\"key\":\"s_dead\",\"name\":\"失效站\",\"type\":1,\"api\":\"https://dead.test/api\"},"
                + "{\"key\":\"s_slow\",\"name\":\"慢速站\",\"type\":1,\"api\":\"https://slow.test/api\"},"
                + "{\"key\":\"s_fast\",\"name\":\"极速站\",\"type\":1,\"api\":\"https://fast.test/api\"},"
                + "{\"key\":\"s_jar\",\"name\":\"Jar站\",\"type\":3,\"api\":\"csp_Quark\"}"
                + "]}";
            JSONObject stInit = hStore.addConfigText("测速仓", cfg, "text");
            String cfgId = stInit.getString("activeConfigId");
            check("initial activeSiteKey is s_dead before health probe", "s_dead".equals(stInit.getString("activeSiteKey")));
            JSONObject hMap = new JSONObject()
                .put("s_dead", new JSONObject().put("status", "dead").put("latencyMs", 6000).put("reason", "超时"))
                .put("s_slow", new JSONObject().put("status", "ok").put("latencyMs", 1400).put("reason", ""))
                .put("s_fast", new JSONObject().put("status", "ok").put("latencyMs", 180).put("reason", ""))
                .put("s_jar", new JSONObject().put("status", "need_jar").put("latencyMs", -1).put("reason", "需开Jar"));
            JSONObject stProbed = hStore.saveSiteHealth(cfgId, hMap, true);
            JSONArray sortedSites = stProbed.getJSONArray("sites");
            JSONObject summary = stProbed.getJSONObject("siteHealthSummary");
            check("saveSiteHealth sorts fastest ok first and dead last",
                "s_fast".equals(sortedSites.getJSONObject(0).getString("key"))
                    && "s_slow".equals(sortedSites.getJSONObject(1).getString("key"))
                    && "s_jar".equals(sortedSites.getJSONObject(2).getString("key"))
                    && "s_dead".equals(sortedSites.getJSONObject(3).getString("key")));
            check("saveSiteHealth auto-switches dead activeSiteKey to fastest ok site",
                "s_fast".equals(stProbed.getString("activeSiteKey"))
                    && summary.getBoolean("probed") && summary.getInt("ok") == 2 && summary.getInt("dead") == 1);
            check("looksUtilityOrBannerSite detects 饭太硬 点我切源 banner site",
                TvBoxStore.looksUtilityOrBannerSite("点我切源", "片单┃ <修复夸父扫码>", "csp_Douban")
                    && !TvBoxStore.looksUtilityOrBannerSite("玩偶", "👽玩偶哥哥┃4K弹幕", "csp_WoGG"));
            check("proxy URL playlist & DASH extension detection handles query-encoded m3u8 and mpd",
                TvBoxProxyServer.looksLikePlaylist("http://127.0.0.1:9978/proxy?do=m3u8&url=https%3A%2F%2Fa.test%2Findex.m3u8&seg=1")
                    && ".mpd".equals(TvBoxProxyServer.guessExtension("http://127.0.0.1:9978/proxy?do=bili&aid=1&cid=2&qn=32&type=mpd")));
            String rawMpd = "<MPD><Period>"
                + "<AdaptationSet><Representation id=\"1\" codecs=\"avc1.64001F\"><BaseURL>https://upos.bilivideo.com/v.m4s?a=1&amp;b=2</BaseURL></Representation></AdaptationSet>"
                + "<AdaptationSet><Representation id=\"2\" codecs=\"hvc1.1.6.L120.90\"><BaseURL>https://upos.bilivideo.com/h.m4s</BaseURL></Representation></AdaptationSet>"
                + "</Period></MPD>";
            String rewrittenMpd = TvBoxProxyServer.rewriteDashManifest(rawMpd, java.net.URI.create("http://127.0.0.1:9978/proxy?do=bili"), 9978, "abc12345");
            check("rewriteDashManifest proxies BaseURL through loopback /media/<sid>/ and drops redundant hvc1 alongside avc1",
                rewrittenMpd.contains("<BaseURL>http://127.0.0.1:9978/media/abc12345/")
                    && !rewrittenMpd.contains("https://upos.bilivideo.com/")
                    && !rewrittenMpd.contains("hvc1.1.6"));

            // 6. PlayerGestures surface layout sizing across landscape, ultrawide fill, portrait vertical, and anamorphic SAR
            int[] landFit = PlayerGestures.computeSurfaceSize(2340, 1080, 1920, 1080, 1.0f, 0);
            int[] landFill = PlayerGestures.computeSurfaceSize(2340, 1080, 1920, 1080, 1.0f, 1);
            int[] portVert = PlayerGestures.computeSurfaceSize(1080, 2340, 720, 1280, 1.0f, 0);
            int[] sarWide = PlayerGestures.computeSurfaceSize(2340, 1080, 720, 576, 1.4222f, 0);
            check("computeSurfaceSize fills full landscape height in fit mode and full width in fill mode",
                landFit[0] == 1920 && landFit[1] == 1080 && landFill[0] == 2340 && landFill[1] >= 1315);
            check("computeSurfaceSize handles portrait vertical video and anamorphic pixel ratio cleanly",
                portVert[0] == 1080 && portVert[1] == 1920 && Math.abs(sarWide[0] - 1920) <= 3 && sarWide[1] == 1080);

            // 7. PlayerPipHelper aspect ratio clamping & TvBoxStore non-secret backup/restore
            int[] pipDefault = PlayerPipHelper.clampedAspectRatio(0, 0);
            int[] pipWide = PlayerPipHelper.clampedAspectRatio(4000, 1000);
            int[] pipTall = PlayerPipHelper.clampedAspectRatio(300, 1600);
            int[] pipShortDrama = PlayerPipHelper.clampedAspectRatio(720, 1280);
            check("PlayerPipHelper clamps extreme ratios inside Android PiP bounds [1/2.35, 2.35]",
                pipDefault[0] == 16 && pipDefault[1] == 9
                    && pipWide[0] == 235 && pipWide[1] == 100
                    && pipTall[0] == 100 && pipTall[1] == 235
                    && pipShortDrama[0] == 563 && pipShortDrama[1] == 1000);
            check("PlayerPipHelper.isVideoPlaybackForeground keeps PiP (PAUSED + STARTED) foreground for next-episode start",
                PlayerPipHelper.isVideoPlaybackForeground(true, true, false, false)
                    && PlayerPipHelper.isVideoPlaybackForeground(false, true, true, false)
                    && PlayerPipHelper.isVideoPlaybackForeground(false, true, false, true)
                    && !PlayerPipHelper.isVideoPlaybackForeground(false, false, true, false)
                    && !PlayerPipHelper.isVideoPlaybackForeground(false, false, false, false));
            check("PlayerPipHelper.shouldPauseOnActivityPause skips pause during PiP / enteringPip / casting / listenMode",
                PlayerPipHelper.shouldPauseOnActivityPause(false, false, false, false)
                    && !PlayerPipHelper.shouldPauseOnActivityPause(false, true, false, false)
                    && !PlayerPipHelper.shouldPauseOnActivityPause(false, false, true, false)
                    && !PlayerPipHelper.shouldPauseOnActivityPause(true, false, false, false)
                    && !PlayerPipHelper.shouldPauseOnActivityPause(false, false, false, true));
            check("PlayerPipHelper.shouldResumeOnActivityStartInPip resumes unlocked PiP window unless userPaused/completed",
                PlayerPipHelper.shouldResumeOnActivityStartInPip(true, false, false, false, false)
                    && !PlayerPipHelper.shouldResumeOnActivityStartInPip(false, false, false, false, false)
                    && !PlayerPipHelper.shouldResumeOnActivityStartInPip(true, false, false, false, true)
                    && !PlayerPipHelper.shouldResumeOnActivityStartInPip(true, false, false, true, false));

            hStore.savePanCredentials(new JSONObject().put("quark", "SUPER_SECRET_COOKIE=xyz").put("ali", "SECRET_REFRESH_TOKEN"));
            hStore.toggleFavorite(new JSONObject().put("siteKey", "s_fast").put("siteName", "Fast").put("vodId", "v1").put("vodName", "测试电影"));
            hStore.recordHistory(new JSONObject().put("siteKey", "s_fast").put("siteName", "Fast").put("vodId", "v1").put("vodName", "测试电影").put("epName", "第1集").put("positionMs", 42000L));
            JSONObject tvbBackup = hStore.exportBackup();
            String dumped = tvbBackup.toString();
            check("TvBoxStore.exportBackup never leaks pan cookies or tokens",
                !dumped.contains("SUPER_SECRET_COOKIE") && !dumped.contains("SECRET_REFRESH_TOKEN")
                    && tvbBackup.getJSONArray("favorites").length() == 1
                    && tvbBackup.getJSONArray("history").length() == 1);
            File restoreTmp = Files.createTempDirectory("tvbox-backup-restore").toFile();
            try {
                TvBoxStore restoredStore = new TvBoxStore(restoreTmp);
                String sum = restoredStore.importBackup(tvbBackup);
                JSONObject rState = restoredStore.getState();
                check("TvBoxStore.importBackup restores favorites & history without auto-enabling allowJar",
                    sum.contains("+1收藏") && sum.contains("+1历史")
                        && rState.getJSONArray("favorites").length() == 1
                        && rState.getJSONArray("history").length() == 1
                        && !rState.getBoolean("allowJar"));
            } finally {
                deleteRec(restoreTmp);
            }

            // 8. TvBoxDanmakuClient XML/JSON parsing, template builder, parser URL extraction & store persistence
            String xmlDm = "<i>"
                + "<d p=\"12.5,1,25,16711680,0,0,0,0\">前方高能 &amp; 精彩</d>"
                + "<d p=\"3.2,1,25,16777215,0,0,0,0\">片头打卡</d>"
                + "<d p=\"3.25,1,25,16777215,0,0,0,0\">片头打卡</d>"
                + "</i>";
            List<DanmakuClient.Item> parsedXml = TvBoxDanmakuClient.parseAny(xmlDm);
            check("TvBoxDanmakuClient parses Bilibili XML sorted, deduped, with color & XML unescape",
                parsedXml.size() == 2
                    && parsedXml.get(0).timeMs == 3200L && "片头打卡".equals(parsedXml.get(0).text)
                    && parsedXml.get(1).timeMs == 12500L && "前方高能 & 精彩".equals(parsedXml.get(1).text)
                    && parsedXml.get(1).color == 0xFFFF0000);

            String dplayerJson = "{\"code\":0,\"danmuku\":[[20.5,\"right\",\"#00ff00\",\"u1\",\"绿色弹幕\"],[5.0,\"right\",\"white\",\"u2\",\"开场\"]]}";
            List<DanmakuClient.Item> parsedDp = TvBoxDanmakuClient.parseAny(dplayerJson);
            check("TvBoxDanmakuClient parses DPlayer JSON tuples sorted with color",
                parsedDp.size() == 2
                    && parsedDp.get(0).timeMs == 5000L && "开场".equals(parsedDp.get(0).text)
                    && parsedDp.get(1).timeMs == 20500L && parsedDp.get(1).color == 0xFF00FF00);

            String dandanJson = "{\"comments\":[{\"cid\":1,\"p\":\"8.75,1,255\",\"m\":\"蓝字弹幕\"}]}";
            List<DanmakuClient.Item> parsedDd = TvBoxDanmakuClient.parseAny(dandanJson);
            check("TvBoxDanmakuClient parses DanDanPlay comments JSON",
                parsedDd.size() == 1 && parsedDd.get(0).timeMs == 8750L
                    && "蓝字弹幕".equals(parsedDd.get(0).text) && parsedDd.get(0).color == 0xFF0000FF);

            String builtTpl = TvBoxDanmakuClient.buildApiUrl("https://dm.example.com/api?t={title}&e={ep}", "三体", "第1集", "");
            check("TvBoxDanmakuClient.buildApiUrl substitutes encoded placeholders",
                builtTpl.startsWith("https://dm.example.com/api?t=") && builtTpl.contains("&e="));
            String builtDefault = TvBoxDanmakuClient.buildApiUrl("https://dm.example.com/api", "三体", "第1集", "");
            check("TvBoxDanmakuClient.buildApiUrl appends title/ep query when template has no placeholders",
                builtDefault.startsWith("https://dm.example.com/api?title=") && builtDefault.contains("&ep="));

            check("TvBoxParserResolver.extractDanmakuUrl supports danmaku/danmu and scheme-relative //",
                "https://dm.example.com/1.xml".equals(TvBoxParserResolver.extractDanmakuUrl(new JSONObject().put("danmaku", "//dm.example.com/1.xml")))
                    && "https://dm.example.com/2.xml".equals(TvBoxParserResolver.extractDanmakuUrl(new JSONObject().put("danmu", "https://dm.example.com/2.xml")))
                    && "".equals(TvBoxParserResolver.extractDanmakuUrl(new JSONObject().put("danmaku", "file:///etc/passwd"))));

            boolean dmBlocked = false;
            try { hStore.setDanmakuApi("http://127.0.0.1:8080/dm"); }
            catch (Exception expected) { dmBlocked = true; }
            check("TvBoxStore.setDanmakuApi rejects loopback URL", dmBlocked);
            hStore.setDanmakuApi("https://dm.example.com/api?title={title}&ep={ep}");
            check("TvBoxStore persists danmakuApi in state & backup",
                hStore.getDanmakuApi().contains("{title}")
                    && hStore.getState().getString("danmakuApi").contains("{title}")
                    && hStore.exportBackup().getString("danmakuApi").contains("{title}"));
            File dmRestoreTmp = Files.createTempDirectory("tvbox-dm-restore").toFile();
            try {
                TvBoxStore dmRestored = new TvBoxStore(dmRestoreTmp);
                dmRestored.importBackup(hStore.exportBackup());
                check("TvBoxStore.importBackup restores danmakuApi",
                    dmRestored.getDanmakuApi().contains("{title}"));
            } finally {
                deleteRec(dmRestoreTmp);
            }
        } finally {
            deleteRec(healthTmp);
        }
    }

    private static void testStage3VaultSubtitleAndWebDav() throws Exception {
        // 1. TvBoxPanVault AES-GCM seal/open, AAD scope binding, tamper rejection, and legacy plaintext migration
        byte[] keyBytes = new byte[32];
        for (int i = 0; i < 32; i++) keyBytes[i] = (byte) (i * 7 + 13);
        TvBoxPanVault.testKeyOverride = new SecretKeySpec(keyBytes, "AES");
        try {
            String sealed = TvBoxPanVault.seal("secret-cookie-value", "pan:quark");
            check("TvBoxPanVault produces v1:gcm: ciphertext distinct from plaintext",
                TvBoxPanVault.isSealed(sealed) && !sealed.contains("secret-cookie-value"));
            check("TvBoxPanVault round-trips with matching AAD scope",
                "secret-cookie-value".equals(TvBoxPanVault.open(sealed, "pan:quark")));
            boolean aadRejected = false;
            try { TvBoxPanVault.open(sealed, "pan:uc"); }
            catch (Exception expected) { aadRejected = true; }
            check("TvBoxPanVault rejects mismatched AAD scope", aadRejected);

            boolean tamperRejected = false;
            try {
                char last = sealed.charAt(sealed.length() - 1);
                String tampered = sealed.substring(0, sealed.length() - 1) + (last == 'A' ? 'B' : 'A');
                TvBoxPanVault.open(tampered, "pan:quark");
            } catch (Exception expected) { tamperRejected = true; }
            check("TvBoxPanVault rejects tampered GCM ciphertext", tamperRejected);
            check("TvBoxPanVault transparently reads legacy plaintext",
                "old_plain_token".equals(TvBoxPanVault.open("old_plain_token", "pan:ali")));

            // Legacy plaintext pan.json + pan/quark_cookie.txt auto-migrates on read
            File migTmp = Files.createTempDirectory("tvbox-pan-mig-").toFile();
            try {
                File panDir = new File(migTmp, "pan");
                panDir.mkdirs();
                File legacyTxt = new File(panDir, "quark_cookie.txt");
                Files.writeString(legacyTxt.toPath(), "legacy_cookie_999");
                File legacyJson = new File(migTmp, "pan.json");
                Files.writeString(legacyJson.toPath(), "{\"quark\":\"legacy_cookie_999\"}");
                TvBoxStore migStore = new TvBoxStore(migTmp);
                String readVal = migStore.getPanCredential("quark");
                String afterOnDisk = Files.readString(legacyJson.toPath());
                check("TvBoxStore auto-migrates legacy plaintext pan.json to AES-GCM and wipes pan/*.txt",
                    "legacy_cookie_999".equals(readVal)
                        && afterOnDisk.contains(TvBoxPanVault.PREFIX)
                        && !afterOnDisk.contains("legacy_cookie_999")
                        && !legacyTxt.exists());

                // WebDAV config & encrypted password persistence (never leaked in exportBackup)
                migStore.saveWebDavConfig("https://dav.jianguoyun.com/dav/hongguo/", "demo@user.com", "APP_PASS_7788", false);
                String panRawAfterWd = Files.readString(legacyJson.toPath());
                JSONObject stWd = migStore.getState();
                String backupDump = migStore.exportBackup().toString();
                String[] wdCreds = migStore.getWebDavCredentials();
                check("TvBoxStore encrypts WebDAV password in vault and never leaks it in state or backup",
                    !panRawAfterWd.contains("APP_PASS_7788")
                        && !stWd.toString().contains("APP_PASS_7788")
                        && !backupDump.contains("APP_PASS_7788")
                        && stWd.getJSONObject("webdav").getBoolean("hasPassword")
                        && "APP_PASS_7788".equals(wdCreds[2]));
                migStore.saveWebDavConfig("https://dav.jianguoyun.com/dav/hongguo/", "demo@user.com", "", true, Boolean.TRUE);
                check("TvBoxStore clears WebDAV password when requested and persists autoSync=true",
                    migStore.getWebDavCredentials()[2].isEmpty()
                        && !migStore.getState().getJSONObject("webdav").getBoolean("hasPassword")
                        && migStore.getState().getJSONObject("webdav").getBoolean("autoSync"));
            } finally {
                deleteRec(migTmp);
            }
        } finally {
            TvBoxPanVault.testKeyOverride = null;
        }

        // 2. TvBoxSubtitleHelper SRT / WebVTT / ASS timestamp shifting
        String srt = "1\n00:00:01,000 --> 00:00:03,500\n第一行字幕\n\n2\n00:00:04,000 --> 00:00:06,000\n第二行\n";
        String srtPlus = TvBoxSubtitleHelper.shiftSubtitleTimestamps(srt, "srt", 1500L);
        check("TvBoxSubtitleHelper shifts SRT forward by +1.5s",
            srtPlus.contains("00:00:02,500 --> 00:00:05,000") && srtPlus.contains("00:00:05,500 --> 00:00:07,500"));
        String srtMinus = TvBoxSubtitleHelper.shiftSubtitleTimestamps(srt, "srt", -2000L);
        check("TvBoxSubtitleHelper shifts SRT backward and clamps negative timestamps to 00:00:00,000",
            srtMinus.contains("00:00:00,000 --> 00:00:01,500") && srtMinus.contains("00:00:02,000 --> 00:00:04,000"));

        String vtt = "WEBVTT\n\n00:05.200 --> 00:08.400 align:center\nHello VTT\n";
        String vttShifted = TvBoxSubtitleHelper.shiftSubtitleTimestamps(vtt, "vtt", 500L);
        check("TvBoxSubtitleHelper shifts short WebVTT cues while keeping cue settings",
            vttShifted.contains("00:00:05.700 --> 00:00:08.900 align:center"));

        String ass = "[Events]\nDialogue: 0,0:00:05.50,0:00:08.00,Default,,0,0,0,,测试ASS字幕\n";
        String assShifted = TvBoxSubtitleHelper.shiftSubtitleTimestamps(ass, "ass", -500L);
        check("TvBoxSubtitleHelper shifts ASS dialogue timestamps accurately",
            assShifted.contains("Dialogue: 0,0:00:05.00,0:00:07.50,Default,,0,0,0,,测试ASS字幕"));

        // 3. WebDavSyncClient URL policy, auth header, and mock WebDAV PROPFIND/MKCOL/PUT/GET round-trip
        URI u1 = WebDavSyncClient.resolveBackupUri("https://dav.jianguoyun.com/dav/hongguo");
        URI u2 = WebDavSyncClient.resolveBackupUri("https://dav.jianguoyun.com/dav/custom.json");
        check("WebDavSyncClient resolves default hongguo-backup.json and preserves explicit .json",
            "https://dav.jianguoyun.com/dav/hongguo/hongguo-backup.json".equals(u1.toASCIIString())
                && "https://dav.jianguoyun.com/dav/custom.json".equals(u2.toASCIIString()));
        boolean httpRejected = false;
        try { WebDavSyncClient.resolveBackupUri("http://dav.example.com/dav/"); }
        catch (Exception expected) { httpRejected = true; }
        boolean loopRejected = false;
        try { WebDavSyncClient.resolveBackupUri("https://127.0.0.1:8443/dav/"); }
        catch (Exception expected) { loopRejected = true; }
        check("WebDavSyncClient enforces HTTPS and blocks loopback SSRF", httpRejected && loopRejected);
        check("WebDavSyncClient encodes Basic Auth header properly",
            "Basic dXNlcjpwYXNz".equals(WebDavSyncClient.basicAuthHeader("user", "pass")));

        // Live mock WebDAV ServerSocket on loopback (using allowLoopbackForTest=true)
        final String expectedAuth = WebDavSyncClient.basicAuthHeader("alice", "pw123");
        final java.util.concurrent.atomic.AtomicBoolean dirCreated = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicReference<String> storedJson = new java.util.concurrent.atomic.AtomicReference<>("");
        try (ServerSocket ss = new ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Thread srv = new Thread(() -> {
                while (!ss.isClosed()) {
                    try (java.net.Socket s = ss.accept()) {
                        s.setSoTimeout(3000);
                        java.io.BufferedInputStream in = new java.io.BufferedInputStream(s.getInputStream());
                        StringBuilder hdr = new StringBuilder();
                        int prev = 0, b;
                        while ((b = in.read()) != -1) {
                            hdr.append((char) b);
                            int len = hdr.length();
                            if (len >= 4 && hdr.charAt(len - 4) == '\r' && hdr.charAt(len - 3) == '\n'
                                && hdr.charAt(len - 2) == '\r' && hdr.charAt(len - 1) == '\n') break;
                        }
                        String headerText = hdr.toString();
                        String[] lines = headerText.split("\r\n");
                        if (lines.length == 0) continue;
                        String[] reqParts = lines[0].split(" ");
                        String method = reqParts[0];
                        String authHdr = "";
                        int contentLen = 0;
                        for (int i = 1; i < lines.length; i++) {
                            int c = lines[i].indexOf(':');
                            if (c <= 0) continue;
                            String k = lines[i].substring(0, c).trim().toLowerCase(java.util.Locale.ROOT);
                            String v = lines[i].substring(c + 1).trim();
                            if ("authorization".equals(k)) authHdr = v;
                            else if ("content-length".equals(k)) contentLen = Integer.parseInt(v);
                        }
                        byte[] bodyBytes = new byte[Math.max(0, contentLen)];
                        int off = 0;
                        while (off < bodyBytes.length) {
                            int n = in.read(bodyBytes, off, bodyBytes.length - off);
                            if (n < 0) break;
                            off += n;
                        }
                        java.io.OutputStream out = s.getOutputStream();
                        if (!expectedAuth.equals(authHdr)) {
                            out.write("HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                        } else if ("PROPFIND".equals(method)) {
                            out.write("HTTP/1.1 207 Multi-Status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                        } else if ("MKCOL".equals(method)) {
                            dirCreated.set(true);
                            out.write("HTTP/1.1 201 Created\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                        } else if ("PUT".equals(method)) {
                            if (!dirCreated.get()) {
                                out.write("HTTP/1.1 409 Conflict\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                            } else {
                                storedJson.set(new String(bodyBytes, StandardCharsets.UTF_8));
                                out.write("HTTP/1.1 201 Created\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                            }
                        } else if ("HEAD".equals(method)) {
                            if (storedJson.get().isEmpty()) {
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                            } else {
                                byte[] resp = storedJson.get().getBytes(StandardCharsets.UTF_8);
                                String rh = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nLast-Modified: Fri, 04 Dec 2026 08:30:00 GMT\r\nETag: \"v2-abc\"\r\nContent-Length: " + resp.length + "\r\nConnection: close\r\n\r\n";
                                out.write(rh.getBytes(StandardCharsets.ISO_8859_1));
                            }
                        } else if ("GET".equals(method)) {
                            byte[] resp = storedJson.get().getBytes(StandardCharsets.UTF_8);
                            String rh = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + resp.length + "\r\nConnection: close\r\n\r\n";
                            out.write(rh.getBytes(StandardCharsets.ISO_8859_1));
                            out.write(resp);
                        }
                        out.flush();
                    } catch (Exception ignored) {}
                }
            }, "mock-webdav");
            srv.setDaemon(true);
            srv.start();

            String base = "http://127.0.0.1:" + port + "/dav/hongguo/";
            JSONObject testOk = WebDavSyncClient.testConnection(base, "alice", "pw123", true);
            check("WebDavSyncClient.testConnection succeeds on PROPFIND 207", testOk.getBoolean("ok"));

            JSONObject missingProbe = WebDavSyncClient.probeRemoteInfo(base, "alice", "pw123", true);
            check("WebDavSyncClient.probeRemoteInfo reports exists=false before first upload",
                missingProbe.getBoolean("ok") && !missingProbe.getBoolean("exists"));

            boolean authFailed = false;
            try { WebDavSyncClient.testConnection(base, "alice", "wrong", true); }
            catch (Exception expected) { authFailed = expected.getMessage().contains("401"); }
            check("WebDavSyncClient rejects 401 bad credentials", authFailed);

            String sampleBackup = "{\"schemaVersion\":2,\"tvbox\":{\"favorites\":[]}}";
            JSONObject upOk = WebDavSyncClient.uploadBackup(base, "alice", "pw123", sampleBackup, true);
            check("WebDavSyncClient.uploadBackup auto-runs MKCOL after 409 and succeeds on retry PUT",
                upOk.getBoolean("ok") && dirCreated.get() && storedJson.get().contains("\"schemaVersion\":2"));

            JSONObject foundProbe = WebDavSyncClient.probeRemoteInfo(base, "alice", "pw123", true);
            check("WebDavSyncClient.probeRemoteInfo parses Last-Modified, ETag, and Content-Length",
                foundProbe.getBoolean("ok") && foundProbe.getBoolean("exists")
                    && foundProbe.getLong("remoteModifiedMs") > 0L
                    && foundProbe.getLong("bytes") == sampleBackup.getBytes(StandardCharsets.UTF_8).length
                    && "\"v2-abc\"".equals(foundProbe.getString("etag")));

            JSONObject dlObj = WebDavSyncClient.downloadBackup(base, "alice", "pw123", true);
            check("WebDavSyncClient.downloadBackup round-trips uploaded backup JSON",
                dlObj.getInt("schemaVersion") == 2 && dlObj.has("tvbox"));
        }
    }

    private static void testLegacyApi21VaultAndTvPosterNormalization() throws Exception {
        File keyDir = Files.createTempDirectory("tvbox-legacy-vault-").toFile();
        try {
            TvBoxPanVault.initKeyDirectory(keyDir);
            String secret = "cookie_quark_token=abc123; __puus=xyz789";
            String sealed = TvBoxPanVault.sealLegacy(secret, "quark");
            check("TvBoxPanVault.sealLegacy produces v0:cbc: ciphertext",
                TvBoxPanVault.isSealed(sealed) && sealed.startsWith(TvBoxPanVault.LEGACY_PREFIX) && !sealed.contains("abc123"));
            check("TvBoxPanVault.open transparently decrypts v0:cbc: payload",
                secret.equals(TvBoxPanVault.open(sealed, "quark")));

            boolean wrongScopeRejected = false;
            try { TvBoxPanVault.open(sealed, "ali"); } catch (Exception expected) { wrongScopeRejected = true; }
            check("TvBoxPanVault.openLegacy rejects mismatched AAD scope", wrongScopeRejected);

            String tampered = sealed.substring(0, sealed.length() - 2) + (sealed.endsWith("AA") ? "BB" : "AA");
            boolean tamperedRejected = false;
            try { TvBoxPanVault.open(tampered, "quark"); } catch (Exception expected) { tamperedRejected = true; }
            check("TvBoxPanVault.openLegacy rejects tampered MAC/ciphertext", tamperedRejected);

            String proxyPoster = "https://appassets.androidplatform.net/tvbox-img?u=http%3A%2F%2Fimg.example.com%2Fa.jpg";
            check("TvPosterLoader preserves /tvbox-img proxy URLs",
                proxyPoster.equals(TvPosterLoader.normalizeArtworkUrl(proxyPoster)));
            check("TvPosterLoader preserves HTTP poster URLs for TvBoxHttp fetch",
                "http://img.example.com/a.jpg".equals(TvPosterLoader.normalizeArtworkUrl("http://img.example.com/a.jpg")));
        } finally {
            deleteRec(keyDir);
        }
    }

    private static void testWebDavLwwHistoryMergeAndSpeedMeter() throws Exception {
        File tvDir = Files.createTempDirectory("tvbox-lww-tv-").toFile();
        File phoneDir = Files.createTempDirectory("tvbox-lww-phone-").toFile();
        try {
            TvBoxStore tvStore = new TvBoxStore(tvDir);
            TvBoxStore phoneStore = new TvBoxStore(phoneDir);

            // Simulate TV watched Episode 1 at t=1000, Phone watched Episode 10 at t=5000,
            // while TV watched another show B at t=9000 (newer than Phone's t=2000 for show B).
            JSONObject tvInit = new JSONObject()
                .put("history", new JSONArray()
                    .put(new JSONObject().put("id", "modu::100").put("siteKey", "modu").put("vodId", "100")
                        .put("vodName", "剧集A").put("epName", "第1集").put("epIndex", 0).put("positionMs", 12000L).put("updatedAt", 1000L))
                    .put(new JSONObject().put("id", "modu::200").put("siteKey", "modu").put("vodId", "200")
                        .put("vodName", "剧集B").put("epName", "第8集").put("epIndex", 7).put("positionMs", 45000L).put("updatedAt", 9000L)))
                .put("favorites", new JSONArray()
                    .put(new JSONObject().put("id", "modu::100").put("siteKey", "modu").put("vodId", "100")
                        .put("vodName", "剧集A").put("vodRemarks", "更新至1集").put("addedAt", 1000L)));
            tvStore.importBackup(tvInit);

            JSONObject phoneBackup = new JSONObject()
                .put("history", new JSONArray()
                    .put(new JSONObject().put("id", "modu::100").put("siteKey", "modu").put("vodId", "100")
                        .put("vodName", "剧集A").put("epName", "第10集").put("epIndex", 9).put("positionMs", 88000L).put("updatedAt", 5000L))
                    .put(new JSONObject().put("id", "modu::200").put("siteKey", "modu").put("vodId", "200")
                        .put("vodName", "剧集B").put("epName", "第2集").put("epIndex", 1).put("positionMs", 10000L).put("updatedAt", 2000L)))
                .put("favorites", new JSONArray()
                    .put(new JSONObject().put("id", "modu::100").put("siteKey", "modu").put("vodId", "100")
                        .put("vodName", "剧集A").put("vodRemarks", "更新至10集").put("addedAt", 5000L)));
            phoneStore.importBackup(phoneBackup);

            // Now TV pulls Phone's backup from WebDAV:
            tvStore.importBackup(phoneStore.exportBackup());
            JSONArray mergedHist = tvStore.exportBackup().getJSONArray("history");
            check("LWW merge keeps 2 distinct series", mergedHist.length() == 2);
            check("LWW merge orders most recently watched show B (t=9000) first and preserves local newer Ep 8",
                "modu::200".equals(mergedHist.getJSONObject(0).getString("id"))
                    && mergedHist.getJSONObject(0).getInt("epIndex") == 7);
            check("LWW merge upgrades local stale Ep 1 (t=1000) to Phone's newer Ep 10 (t=5000)",
                "modu::100".equals(mergedHist.getJSONObject(1).getString("id"))
                    && mergedHist.getJSONObject(1).getInt("epIndex") == 9
                    && mergedHist.getJSONObject(1).getLong("positionMs") == 88000L);

            JSONArray mergedFavs = tvStore.exportBackup().getJSONArray("favorites");
            check("LWW favorite merge updates remarks from newer addedAt",
                mergedFavs.length() == 1 && "更新至10集".equals(mergedFavs.getJSONObject(0).getString("vodRemarks")));
        } finally {
            deleteRec(tvDir);
            deleteRec(phoneDir);
        }

        // NetworkSpeedMeter deterministic math checks
        check("NetworkSpeedMeter computes exact 2 MB/s over 500ms",
            NetworkSpeedMeter.computeBytesPerSec(1024L * 1024L, 2L * 1024L * 1024L, 500L) == 2L * 1024L * 1024L);
        check("NetworkSpeedMeter formats KB/s and MB/s cleanly",
            "512 KB/s".equals(NetworkSpeedMeter.formatBytesPerSec(512L * 1024L))
                && "2.50 MB/s".equals(NetworkSpeedMeter.formatBytesPerSec((long) (2.5 * 1024 * 1024)))
                && "0 KB/s".equals(NetworkSpeedMeter.formatBytesPerSec(0L)));
    }

    private static void testApi21MultiDexSpiderErrorGuardAndResetConfigs() throws Exception {
        // 1. Regression guard: TvBoxStandardSite must NEVER reference API 24 CompletableFuture in its bytecode
        try (InputStream clsIn = TvBoxStandardSite.class.getResourceAsStream("TvBoxStandardSite.class")) {
            check("TvBoxStandardSite.class resource readable", clsIn != null);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = clsIn.read(buf)) != -1) bos.write(buf, 0, n);
            String latin1 = new String(bos.toByteArray(), StandardCharsets.ISO_8859_1);
            check("TvBoxStandardSite bytecode is 100% free of API 24 CompletableFuture",
                !latin1.contains("CompletableFuture"));
        }

        // 2. Multi-dex spider .jar unpacker for Android 5.0-7.1 (API < 26)
        File jarWork = Files.createTempDirectory("tvbox-api21-multidex-").toFile();
        try {
            File multiDexJar = new File(jarWork, "spider_multi.jar");
            try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(multiDexJar))) {
                for (String[] pair : new String[][]{
                    {"classes.dex", "DEX_PRIMARY_V1"},
                    {"classes2.dex", "DEX_SECONDARY_V2"},
                    {"classes3.dex", "DEX_TERTIARY_V3"},
                    {"META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n"}
                }) {
                    zos.putNextEntry(new java.util.zip.ZipEntry(pair[0]));
                    zos.write(pair[1].getBytes(StandardCharsets.UTF_8));
                    zos.closeEntry();
                }
            }
            multiDexJar.setReadOnly();

            String pathApi26 = TvBoxJarLoader.buildCompatDexPath(multiDexJar, jarWork, "abc123", 26);
            check("API 26+ keeps multi-dex jar as single DexClassLoader path",
                multiDexJar.getAbsolutePath().equals(pathApi26));

            String pathApi21 = TvBoxJarLoader.buildCompatDexPath(multiDexJar, jarWork, "abc123", 21);
            String[] parts = pathApi21.split(Pattern.quote(File.pathSeparator));
            check("API 21 unpacks classes2.dex and classes3.dex into 3-entry DexClassLoader path",
                parts.length == 3 && multiDexJar.getAbsolutePath().equals(parts[0]));
            File dex2Zip = new File(parts[1]);
            File dex3Zip = new File(parts[2]);
            check("API 21 unpacked dex2/dex3 archives exist and are marked read-only",
                dex2Zip.isFile() && !dex2Zip.canWrite() && dex3Zip.isFile() && !dex3Zip.canWrite());
            try (java.util.zip.ZipFile zf2 = new java.util.zip.ZipFile(dex2Zip);
                 java.util.zip.ZipFile zf3 = new java.util.zip.ZipFile(dex3Zip)) {
                java.util.zip.ZipEntry e2 = zf2.getEntry("classes.dex");
                java.util.zip.ZipEntry e3 = zf3.getEntry("classes.dex");
                check("API 21 unpacked archives expose single-dex classes.dex entry", e2 != null && e3 != null);
                byte[] b2 = new byte[16];
                int len2 = zf2.getInputStream(e2).read(b2);
                check("API 21 dex2 classes.dex payload matches original classes2.dex",
                    "DEX_SECONDARY_V2".equals(new String(b2, 0, len2, StandardCharsets.UTF_8)));
            }
        } finally {
            deleteRec(jarWork);
        }

        // 3. LinkageError / NoClassDefFoundError / VerifyError isolation (never crashes process)
        Exception wrappedNcdf = TvBoxEngine.wrapSpiderError("测试Jar站",
            new NoClassDefFoundError("Failed resolution of: Ljava/util/concurrent/CompletableFuture;"));
        check("TvBoxEngine.wrapSpiderError converts NoClassDefFoundError to IOException with compat message",
            wrappedNcdf instanceof java.io.IOException
                && wrappedNcdf.getMessage().contains("不兼容")
                && wrappedNcdf.getMessage().contains("测试Jar站"));
        String uiLinkageMsg = TvUi.message(new VerifyError("Rejecting class com.github.catvod.spider.Demo"));
        check("TvUi.message formats raw LinkageError/VerifyError cleanly",
            uiLinkageMsg.contains("与当前 Android 版本不兼容") && uiLinkageMsg.contains("VerifyError"));
        boolean oomRethrown = false;
        try {
            TvBoxEngine.wrapSpiderError("OOM站", new OutOfMemoryError("sim"));
        } catch (OutOfMemoryError expected) {
            oomRethrown = true;
        }
        check("TvBoxEngine.wrapSpiderError still rethrows fatal OutOfMemoryError", oomRethrown);

        // 4. TvBoxStore.resetConfigs clears all source interfaces & Jar/JS caches while preserving isolated favorites/history
        File resetDir = Files.createTempDirectory("tvbox-reset-configs-").toFile();
        try {
            TvBoxStore store = new TvBoxStore(resetDir);
            store.addPreset("builtin_maccms");
            store.setAllowJar(true);
            store.toggleFavorite(new JSONObject().put("siteKey", "hnzy").put("siteName", "红牛").put("vodId", "88").put("vodName", "保留收藏"));
            store.recordHistory(new JSONObject().put("siteKey", "hnzy").put("siteName", "红牛").put("vodId", "88").put("vodName", "保留历史").put("epName", "第1集").put("epIndex", 0).put("positionMs", 5000L));
            Files.write(new File(store.jarDir(), "dummy.jar").toPath(), "jar".getBytes(StandardCharsets.UTF_8));
            Files.write(new File(store.jsCacheDir(), "dummy.js").toPath(), "js".getBytes(StandardCharsets.UTF_8));
            check("pre-reset has 1 config and allowJar=true",
                store.getState().getJSONArray("configs").length() == 1 && store.isAllowJar());

            JSONObject afterReset = store.resetConfigs();
            check("resetConfigs clears configs, activeConfigId, activeSiteKey, and resets allowJar=false",
                afterReset.getJSONArray("configs").length() == 0
                    && afterReset.getString("activeConfigId").isEmpty()
                    && afterReset.getString("activeSiteKey").isEmpty()
                    && !afterReset.getBoolean("allowJar"));
            File[] leftJars = store.jarDir().listFiles();
            File[] leftJs = store.jsCacheDir().listFiles();
            check("resetConfigs purges jar and js cache directories",
                (leftJars == null || leftJars.length == 0) && (leftJs == null || leftJs.length == 0));
            check("resetConfigs preserves user TVBox favorites and watch history",
                afterReset.getJSONArray("favorites").length() == 1
                    && afterReset.getJSONArray("history").length() == 1);
        } finally {
            deleteRec(resetDir);
        }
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
