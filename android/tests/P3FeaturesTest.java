package io.github.jackotom.hongguo.android;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/** Offline unit tests for P3 features:
 *  1. TvBoxWebDavSite URL security boundaries (HTTPS WAN enforcement, private LAN HTTP allowance, loopback/traversal block)
 *  2. TvBoxStore virtual site (__webdav__) auto-mounting & unmount toggle
 *  3. WebDAV 207 Multi-Status PROPFIND UTF-8 browsing, natural episode sorting (S01E01..S01E10), multi-season folder tabs
 *  4. Automatic sibling subtitle (.srt/.ass) matching & Basic Auth header injection
 *  5. Cross-origin 302 redirect Authorization stripping (Alist -> OSS/S3 presigned URL compatibility) */
public final class P3FeaturesTest {
    private static int passed = 0;

    private static void assertTrue(String label, boolean cond) {
        if (!cond) throw new AssertionError("Assertion failed: " + label);
        passed++;
    }

    private static void assertEquals(String label, Object expected, Object actual) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("Assertion failed [" + label + "]: expected <" + expected + "> but got <" + actual + ">");
        }
        passed++;
    }

    public static void main(String[] args) throws Exception {
        testWebDavSecurityBoundaries();
        testWebDavVirtualSiteMountBrowseEpisodesSubtitlesAndSearch();
        testCrossOriginRedirectStripsAuthorizationHeader();
        System.out.println("P3_FEATURES_TESTS_OK passed=" + passed);
    }

    private static void testWebDavSecurityBoundaries() throws Exception {
        // 1. Public WAN cleartext HTTP must be rejected so Basic Auth never leaks over public internet
        boolean rejectedPublicHttp = false;
        try {
            TvBoxWebDavSite.resolveRootCollectionUri("http://8.8.8.8:5244/dav/", false);
        } catch (IOException expected) {
            rejectedPublicHttp = expected.getMessage() != null && expected.getMessage().contains("HTTPS");
        }
        assertTrue("Public WAN cleartext HTTP rejected", rejectedPublicHttp);

        boolean rejectedPublicDomainHttp = false;
        try {
            TvBoxWebDavSite.resolveRootCollectionUri("http://alist.example.com/dav/", false);
        } catch (IOException expected) {
            rejectedPublicDomainHttp = true;
        }
        assertTrue("Public domain cleartext HTTP rejected", rejectedPublicDomainHttp);

        // 2. Loopback rejected in production
        boolean rejectedLoopback = false;
        try {
            TvBoxWebDavSite.resolveRootCollectionUri("https://127.0.0.1:5244/dav/", false);
        } catch (IOException expected) {
            rejectedLoopback = true;
        }
        assertTrue("Loopback rejected when allowLoopbackForTest=false", rejectedLoopback);

        // 3. Private LAN HTTP (home NAS / Alist) and public HTTPS are allowed
        URI lan1 = TvBoxWebDavSite.resolveRootCollectionUri("http://192.168.1.10:5244/dav", false);
        assertEquals("Private LAN 192.168.x.x normalized with trailing slash", "/dav/", lan1.getRawPath());
        URI lan2 = TvBoxWebDavSite.resolveRootCollectionUri("http://alist.local:5244/dav/Movies", false);
        assertEquals("mDNS .local LAN host allowed", "/dav/Movies/", lan2.getRawPath());
        URI httpsBackupReuse = TvBoxWebDavSite.resolveRootCollectionUri("https://dav.jianguoyun.com/dav/hongguo/hongguo-backup.json", false);
        assertEquals("Backup .json file URL normalized to parent collection directory", "/dav/hongguo/", httpsBackupReuse.getRawPath());

        // 4. Natural sort verification
        assertTrue("S01E02 < S01E10", TvBoxWebDavSite.compareNatural("庆余年.S01E02.4K.mkv", "庆余年.S01E10.4K.mkv") < 0);
        assertTrue("EP1 < EP2 < EP12", TvBoxWebDavSite.compareNatural("EP2.mp4", "EP12.mp4") < 0);
    }

    private static void testWebDavVirtualSiteMountBrowseEpisodesSubtitlesAndSearch() throws Exception {
        String expectedAuth = WebDavSyncClient.basicAuthHeader("nasuser", "nas-secret-99");
        Map<String, String> propfindResponses = new LinkedHashMap<>();

        // Root /dav/ listing: 2 folders (电影, 剧集), 1 HDR10+ video file, 1 hidden dotfile, and hongguo-backup.json
        propfindResponses.put("/dav/", "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
            + "<D:multistatus xmlns:D=\"DAV:\">"
            + davDirResp("/dav/", "dav")
            + davDirResp("/dav/%E7%94%B5%E5%BD%B1/", "电影")
            + davDirResp("/dav/%E5%89%A7%E9%9B%86/", "剧集")
            + davFileResp("/dav/%E9%98%BF%E5%87%A1%E8%BE%BE+HDR10+.mkv", "阿凡达+HDR10+.mkv", 4831838208L, "video/x-matroska")
            + davFileResp("/dav/%E9%98%BF%E5%87%A1%E8%BE%BE+HDR10+.zh.srt", "阿凡达+HDR10+.zh.srt", 42000L, "application/x-subrip")
            + davFileResp("/dav/.DS_Store", ".DS_Store", 4096L, "application/octet-stream")
            + davFileResp("/dav/hongguo-backup.json", "hongguo-backup.json", 2048L, "application/json")
            + "</D:multistatus>");

        // /dav/剧集/ listing: 1 show folder (庆余年)
        propfindResponses.put("/dav/剧集/", "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
            + "<D:multistatus xmlns:D=\"DAV:\">"
            + davDirResp("/dav/%E5%89%A7%E9%9B%86/", "剧集")
            + davDirResp("/dav/%E5%89%A7%E9%9B%86/%E5%BA%86%E4%BD%99%E5%B9%B4/", "庆余年")
            + "</D:multistatus>");

        // /dav/剧集/庆余年/ listing: deliberately out-of-order episodes S01E10, S01E02, S01E01 + sibling subtitles
        propfindResponses.put("/dav/剧集/庆余年/", "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
            + "<D:multistatus xmlns:D=\"DAV:\">"
            + davDirResp("/dav/%E5%89%A7%E9%9B%86/%E5%BA%86%E4%BD%99%E5%B9%B4/", "庆余年")
            + davFileResp("/dav/%E5%89%A7%E9%9B%86/%E5%BA%86%E4%BD%99%E5%B9%B4/S01E10.mkv", "S01E10.mkv", 900_000_000L, "video/x-matroska")
            + davFileResp("/dav/%E5%89%A7%E9%9B%86/%E5%BA%86%E4%BD%99%E5%B9%B4/S01E02.mkv", "S01E02.mkv", 850_000_000L, "video/x-matroska")
            + davFileResp("/dav/%E5%89%A7%E9%9B%86/%E5%BA%86%E4%BD%99%E5%B9%B4/S01E01.mkv", "S01E01.mkv", 820_000_000L, "video/x-matroska")
            + davFileResp("/dav/%E5%89%A7%E9%9B%86/%E5%BA%86%E4%BD%99%E5%B9%B4/S01E01.chs.srt", "S01E01.chs.srt", 35_000L, "text/plain")
            + davFileResp("/dav/%E5%89%A7%E9%9B%86/%E5%BA%86%E4%BD%99%E5%B9%B4/S01E01.cht.ass", "S01E01.cht.ass", 58_000L, "text/plain")
            + davFileResp("/dav/%E5%89%A7%E9%9B%86/%E5%BA%86%E4%BD%99%E5%B9%B4/S01E02.chs.srt", "S01E02.chs.srt", 34_000L, "text/plain")
            + "</D:multistatus>");

        // /dav/电影/ listing: multi-subfolder test
        propfindResponses.put("/dav/电影/", "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
            + "<D:multistatus xmlns:D=\"DAV:\">"
            + davDirResp("/dav/%E7%94%B5%E5%BD%B1/", "电影")
            + davFileResp("/dav/%E7%94%B5%E5%BD%B1/%E6%B5%81%E6%B5%AA%E5%9C%B0%E7%90%832.4K.mp4", "流浪地球2.4K.mp4", 6_200_000_000L, "video/mp4")
            + "</D:multistatus>");

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/dav", (HttpExchange ex) -> {
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            if (!expectedAuth.equals(auth)) {
                ex.sendResponseHeaders(401, -1);
                ex.close();
                return;
            }
            if ("PROPFIND".equalsIgnoreCase(ex.getRequestMethod())) {
                String decoded = TvBoxWebDavSite.decodeUriPathPercent(ex.getRequestURI().getRawPath());
                if (!decoded.endsWith("/")) decoded += "/";
                String xml = propfindResponses.get(decoded);
                if (xml == null) {
                    ex.sendResponseHeaders(404, -1);
                    ex.close();
                    return;
                }
                byte[] body = xml.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/xml; charset=utf-8");
                ex.sendResponseHeaders(207, body.length);
                try (OutputStream os = ex.getResponseBody()) { os.write(body); }
                return;
            }
            ex.sendResponseHeaders(405, -1);
            ex.close();
        });
        server.start();

        File tmpDir = Files.createTempDirectory("p3-webdav-site-test").toFile();
        try {
            int port = server.getAddress().getPort();
            String baseUrl = "http://127.0.0.1:" + port + "/dav/";
            TvBoxStore store = new TvBoxStore(tmpDir);

            // Mount virtual site even with zero third-party repos
            JSONObject state = store.saveWebDavConfig(baseUrl, "nasuser", "nas-secret-99", false, Boolean.FALSE, "", Boolean.TRUE, true);
            assertEquals("Active site defaults to __webdav__ when no other repo imported",
                TvBoxWebDavSite.SITE_KEY, state.optString("activeSiteKey"));
            assertTrue("webdav summary reports mounted=true", state.getJSONObject("webdav").getBoolean("mounted"));
            JSONArray sites = state.getJSONArray("sites");
            assertEquals("Virtual site injected into state.sites", 1, sites.length());
            assertEquals("Virtual site engineKind=webdav", "webdav", sites.getJSONObject(0).getString("engineKind"));

            // 1. home() lists root classes + root video while hiding .DS_Store and hongguo-backup.json
            JSONObject home = TvBoxWebDavSite.home(store, true);
            JSONArray classes = home.getJSONArray("class");
            assertEquals("2 root folder tabs (剧集, 电影)", 2, classes.length());
            JSONArray homeList = home.getJSONArray("list");
            assertEquals("2 folders + 1 HDR10+ video = 3 items (dotfiles & backup hidden)", 3, homeList.length());
            boolean foundHdrPlus = false;
            String hdrVodId = "";
            for (int i = 0; i < homeList.length(); i++) {
                JSONObject item = homeList.getJSONObject(i);
                if ("阿凡达+HDR10+".equals(item.getString("vod_name"))) {
                    foundHdrPlus = true;
                    hdrVodId = item.getString("vod_id");
                    assertTrue("File size formatted in GB", item.getString("vod_remarks").contains("4.5 GB"));
                }
            }
            assertTrue("Preserved literal '+' in HDR10+ video filename", foundHdrPlus);

            // Single-file detail() matches sibling .srt subtitle
            JSONObject fileDetail = TvBoxWebDavSite.detail(store, hdrVodId, true);
            JSONObject fileVod = fileDetail.getJSONArray("list").getJSONObject(0);
            assertTrue("Single-file detail notes matched subtitle", fileVod.getString("vod_remarks").contains("外挂字幕×1"));

            // 2. Navigate into 剧集 category -> open 庆余年 folder detail
            String dramaTid = "";
            for (int i = 0; i < classes.length(); i++) {
                if (classes.getJSONObject(i).getString("type_name").contains("剧集")) {
                    dramaTid = classes.getJSONObject(i).getString("type_id");
                }
            }
            JSONObject cat = TvBoxWebDavSite.category(store, dramaTid, "1", true);
            JSONArray catList = cat.getJSONArray("list");
            assertEquals("剧集 contains 庆余年 folder", 1, catList.length());
            String qynVodId = catList.getJSONObject(0).getString("vod_id");

            JSONObject showDetail = TvBoxWebDavSite.detail(store, qynVodId, true);
            JSONObject showVod = showDetail.getJSONArray("list").getJSONObject(0);
            assertEquals("Folder title is 庆余年", "庆余年", showVod.getString("vod_name"));
            JSONArray lines = TvBoxEngine.parsePlayLines(showVod.getString("vod_play_from"), showVod.getString("vod_play_url"));
            assertEquals("1 direct play line", 1, lines.length());
            JSONArray eps = lines.getJSONObject(0).getJSONArray("episodes");
            assertEquals("3 sorted episodes", 3, eps.length());
            assertEquals("Episode 1 naturally sorted first", "S01E01", eps.getJSONObject(0).getString("name"));
            assertEquals("Episode 2 naturally sorted second", "S01E02", eps.getJSONObject(1).getString("name"));
            assertEquals("Episode 10 naturally sorted third (after E02!)", "S01E10", eps.getJSONObject(2).getString("name"));

            // 3. play() on S01E01 attaches ONLY S01E01's 2 subtitles (.chs.srt & .cht.ass) and Basic Auth header
            String ep1Token = eps.getJSONObject(0).getString("url");
            JSONObject playObj = TvBoxWebDavSite.play(store, "云盘直连", ep1Token, true);
            assertEquals("parse=0 direct playback", 0, playObj.getInt("parse"));
            assertEquals("Basic Auth header injected into play response",
                expectedAuth, playObj.getJSONObject("header").getString("Authorization"));
            JSONArray subs = playObj.getJSONArray("subs");
            assertEquals("Only S01E01's 2 sibling subtitles attached (S01E02.srt excluded)", 2, subs.length());
            assertEquals("First subtitle is chs srt (lang=zh)", "zh", subs.getJSONObject(0).getString("lang"));
            assertEquals("Second subtitle is cht ass (lang=zh-Hant)", "zh-Hant", subs.getJSONObject(1).getString("lang"));

            // 4. 2-level search() finds nested items
            JSONObject searchRes = TvBoxWebDavSite.search(store, "流浪地球", true);
            assertEquals("2-level PROPFIND search finds 流浪地球2 inside /电影/", 1, searchRes.getJSONArray("list").length());
            JSONObject searchPlus = TvBoxWebDavSite.search(store, "hdr10+", true);
            assertEquals("Case-insensitive search finds 阿凡达+HDR10+", 1, searchPlus.getJSONArray("list").length());

            // 5. Toggling mountMedia=false unmounts __webdav__ cleanly
            JSONObject unmounted = store.saveWebDavConfig(baseUrl, "nasuser", "nas-secret-99", false, Boolean.FALSE, "", Boolean.FALSE, true);
            assertEquals("Unmounting removes virtual site", 0, unmounted.getJSONArray("sites").length());
        } finally {
            server.stop(0);
            deleteRecursive(tmpDir);
        }
    }

    private static void testCrossOriginRedirectStripsAuthorizationHeader() throws Exception {
        AtomicBoolean storageSawLeakedAuth = new AtomicBoolean(false);
        byte[] videoSlice = "4K_MKV_RANGE_BYTES_OK".getBytes(StandardCharsets.UTF_8);

        // Server B simulates external cloud storage (e.g. AliyunDrive / OSS / S3 presigned URL)
        // which rejects requests with 400 Bad Request if Authorization header is leaked onto it!
        HttpServer storageServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        storageServer.createContext("/oss/movie.mkv", (HttpExchange ex) -> {
            if (ex.getRequestHeaders().getFirst("Authorization") != null) {
                storageSawLeakedAuth.set(true);
                ex.sendResponseHeaders(400, -1);
                ex.close();
                return;
            }
            String range = ex.getRequestHeaders().getFirst("Range");
            ex.getResponseHeaders().set("Content-Type", "video/x-matroska");
            if (range != null && range.startsWith("bytes=0-")) {
                ex.getResponseHeaders().set("Content-Range", "bytes 0-" + (videoSlice.length - 1) + "/1000000");
                ex.sendResponseHeaders(206, videoSlice.length);
            } else {
                ex.sendResponseHeaders(200, videoSlice.length);
            }
            try (OutputStream os = ex.getResponseBody()) { os.write(videoSlice); }
        });
        storageServer.start();

        // Server A simulates Alist WebDAV server requiring Basic Auth, then returning 302 to Server B
        int storagePort = storageServer.getAddress().getPort();
        String expectedAuth = "Basic dXNlcjpwYXNz";
        HttpServer alistServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        alistServer.createContext("/dav/movie.mkv", (HttpExchange ex) -> {
            if (!expectedAuth.equals(ex.getRequestHeaders().getFirst("Authorization"))) {
                ex.sendResponseHeaders(401, -1);
                ex.close();
                return;
            }
            ex.getResponseHeaders().set("Location", "http://127.0.0.1:" + storagePort + "/oss/movie.mkv?sig=presigned");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        alistServer.start();

        try {
            int alistPort = alistServer.getAddress().getPort();
            URI initial = URI.create("http://127.0.0.1:" + alistPort + "/dav/movie.mkv");
            TvBoxHttp.Options opt = new TvBoxHttp.Options();
            opt.allowLoopback = true;
            opt.headers.put("Authorization", expectedAuth);
            opt.headers.put("Range", "bytes=0-20");
            try (TvBoxHttp.StreamReply reply = TvBoxHttp.openStream(initial, opt, () -> true)) {
                assertEquals("Alist -> OSS 302 Range request succeeds with 206", 206, reply.code);
                assertTrue("Authorization header was stripped across different origin port", !storageSawLeakedAuth.get());
                byte[] data = TvBoxHttp.readBounded(reply.stream, 1024, () -> true);
                assertEquals("Streamed exact 206 bytes from redirected storage",
                    "4K_MKV_RANGE_BYTES_OK", new String(data, StandardCharsets.UTF_8));
            }
        } finally {
            alistServer.stop(0);
            storageServer.stop(0);
        }
    }

    private static String davDirResp(String href, String displayName) {
        return "<D:response><D:href>" + href + "</D:href><D:propstat><D:prop>"
            + "<D:displayname>" + displayName + "</D:displayname>"
            + "<D:resourcetype><D:collection/></D:resourcetype>"
            + "</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>";
    }

    private static String davFileResp(String href, String displayName, long length, String mime) {
        return "<D:response><D:href>" + href + "</D:href>"
            + "<D:propstat><D:prop>"
            + "<D:displayname>" + displayName + "</D:displayname>"
            + "<D:resourcetype/>"
            + "<D:getcontentlength>" + length + "</D:getcontentlength>"
            + "<D:getcontenttype>" + mime + "</D:getcontenttype>"
            + "</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat>"
            + "<D:propstat><D:prop><D:quota-used-bytes/></D:prop><D:status>HTTP/1.1 404 Not Found</D:status></D:propstat>"
            + "</D:response>";
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }
}
