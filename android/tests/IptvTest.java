package io.github.jackotom.hongguo.android;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;

public final class IptvTest {
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError("FAILED: " + label);
        checks++;
    }

    public static void main(String[] args) throws Exception {
        testM3uParsingAndAggregation();
        testTxtParsing();
        testUrlSecurityPolicy();
        testMediaProxyPlaylistRewrite();
        testCastProxyLiveHlsAesAndMaster();
        testCastProxyContinuousTs();
        testDlnaControlTsProtocolInfo();
        testIptvStorePersistence();
        testDefaultsAndGitHubMirrorRouting();
        testFakeIpDnsFallbackAndLanPreservation();
        testStarterSeedAndAutoConfigPersistence();
        testAutoEngineProbingRetryRankingAndCache();
        System.out.println("PASS IptvTest checks=" + checks);
    }

    private static void testM3uParsingAndAggregation() {
        String m3u = "\uFEFF#EXTM3U\n"
            + "#EXTINF:-1 tvg-id=\"cctv1\" tvg-logo=\"https://img.example.com/c1.png\" group-title=\"央视\",CCTV-1 综合\n"
            + "#EXTVLCOPT:http-user-agent=CustomTV/1.0\n"
            + "#EXTVLCOPT:http-referrer=https://tv.example.com/\n"
            + "http://192.168.1.1:4022/rtp/239.1.1.1:5000$电信组播\n"
            + "#EXTINF:-1 group-title=\"央视\",CCTV-1 综合\n"
            + "http://[2409:8087:1a01:df::7005]:80/ottrrs.hl.chinamobile.com/PLTV/88888888/224/3221226016/index.m3u8|User-Agent=PipeUA&Referer=https://pipe.ref/\n"
            + "#EXTINF:-1 group-title=\"央视\",CCTV-1 综合\n"
            + "http://192.168.1.1:4022/rtp/239.1.1.1:5000$电信组播\n" // duplicate with same headers? wait: different UA so dedup keeps unique (url,ua,ref)
            + "#EXTINF:-1 tvg-logo=\"http://insecure.example.com/logo.png\" group-title=\"卫视\",湖南卫视\n"
            + "https://live.example.com/hunan/index.m3u8\n"
            + "#EXTINF:-1 group-title=\"安全\",本地拦截台\n"
            + "http://127.0.0.1:8080/secret.m3u8\n";

        IptvParser.Playlist pl = IptvParser.parse(m3u);
        check(pl.groups.size() == 2, "only 2 valid groups (loopback channel dropped)");
        check("央视".equals(pl.groups.get(0)) && "卫视".equals(pl.groups.get(1)), "group order preserved");
        check(pl.channels.size() == 2, "2 aggregated channels");

        IptvParser.Channel c1 = pl.channels.get(0);
        check("CCTV-1 综合".equals(c1.name), "channel 1 name");
        check("https://img.example.com/c1.png".equals(c1.logo), "https logo preserved");
        check(c1.lines.size() == 3, "multi-line aggregated");
        check("http://192.168.1.1:4022/rtp/239.1.1.1:5000".equals(c1.lines.get(0).url), "udpxy LAN URL allowed & $label stripped");
        check("电信组播".equals(c1.lines.get(0).label), "$label extracted");
        check("CustomTV/1.0".equals(c1.lines.get(0).userAgent), "EXTVLCOPT user-agent parsed");
        check("https://tv.example.com/".equals(c1.lines.get(0).referer), "EXTVLCOPT referer parsed");
        check(c1.lines.get(1).url.startsWith("http://[2409:8087:1a01:df::7005]:80/"), "IPv6 literal allowed");
        check("PipeUA".equals(c1.lines.get(1).userAgent), "pipe User-Agent parsed");
        check("https://pipe.ref/".equals(c1.lines.get(1).referer), "pipe Referer parsed");

        IptvParser.Channel hunan = pl.channels.get(1);
        check("湖南卫视".equals(hunan.name), "channel 2 name");
        check("".equals(hunan.logo), "insecure http:// logo stripped");
        check(hunan.lines.size() == 1, "channel 2 single line");
    }

    private static void testTxtParsing() {
        String txt = "央视频道,#genre#\n"
            + "CCTV-5,http://live.example.com/c5_a.m3u8#http://live.example.com/c5_b.m3u8\n"
            + "CCTV-5,http://live.example.com/c5_a.m3u8\n"
            + "地方台,#genre#\n"
            + "广东珠江,http://192.168.50.1:4022/udp/239.77.0.1:5146\n";
        IptvParser.Playlist pl = IptvParser.parse(txt);
        check(pl.groups.size() == 2, "txt 2 groups");
        check(pl.channels.size() == 2, "txt 2 channels");
        check(pl.channels.get(0).lines.size() == 2, "txt # split + exact duplicate dedup");
        check("广东珠江".equals(pl.channels.get(1).name), "txt second group channel");
    }

    private static void testUrlSecurityPolicy() throws Exception {
        check(IptvParser.isAllowedStreamUrl("http://192.168.1.1:4022/rtp/239.0.0.1:1234"), "LAN udpxy allowed");
        check(IptvParser.isAllowedStreamUrl("http://[2409:8087::1]:8080/live.m3u8"), "IPv6 allowed");
        check(!IptvParser.isAllowedStreamUrl("http://127.0.0.1:8080/live.m3u8"), "127.0.0.1 blocked");
        check(!IptvParser.isAllowedStreamUrl("http://localhost/live.m3u8"), "localhost blocked");
        check(!IptvParser.isAllowedStreamUrl("http://[::1]:8080/live.m3u8"), "::1 blocked");
        check(!IptvParser.isAllowedStreamUrl("http://0.0.0.0/live.m3u8"), "0.0.0.0 blocked");
        check(!IptvParser.isAllowedStreamUrl("file:///etc/passwd"), "file:// blocked");
        check(!IptvParser.isAllowedStreamUrl("javascript:alert(1)"), "javascript: blocked");
        check(IptvParser.isBlockedLoopbackAddress(InetAddress.getByName("127.0.0.1")), "loopback Inet4 blocked");
        check(!IptvParser.isBlockedLoopbackAddress(InetAddress.getByName("192.168.1.1")), "LAN Inet4 allowed");
    }

    private static void testMediaProxyPlaylistRewrite() throws Exception {
        URI base = new URI("http://cdn.example.com/live/master.m3u8");
        String master = "#EXTM3U\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=2500000\n"
            + "hd/stream_no_ext\n"
            + "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n"
            + "seg0.ts\n";
        String rewritten = IptvMediaProxy.rewritePlaylist(master, base, "sess123");
        check(rewritten.contains("/live/sess123/r/") && rewritten.contains(".m3u8\n"), "variant gets .m3u8 suffix");
        check(rewritten.contains("URI=\"/live/sess123/r/"), "EXT-X-KEY URI rewritten");
        check(!rewritten.contains("cdn.example.com"), "upstream host not exposed directly in playlist");
        byte[] bom = "\uFEFF#EXTM3U\n".getBytes(StandardCharsets.UTF_8);
        check(IptvMediaProxy.startsWithExtM3u(bom, bom.length), "BOM #EXTM3U detected");
    }

    private static void testCastProxyLiveHlsAesAndMaster() throws Exception {
        byte[] aesKey = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        byte[] iv = new byte[16];
        iv[15] = 10;
        // Fake 12-byte header + two valid 188-byte TS packets starting with 0x47
        byte[] plainWithFake = new byte[12 + 376];
        plainWithFake[0] = (byte) 0x89; plainWithFake[1] = 'P'; plainWithFake[2] = 'N'; plainWithFake[3] = 'G';
        plainWithFake[12] = 0x47; plainWithFake[12 + 188] = 0x47;
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new IvParameterSpec(iv));
        byte[] encryptedSeg = cipher.doFinal(plainWithFake);

        AtomicInteger mediaPlaylistHits = new AtomicInteger();
        String masterBody = "#EXTM3U\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=800000\n"
            + "sd.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=4200000\n"
            + "hd/live.m3u8\n";

        IptvCastProxy.Upstream mock = (uri, ua, ref, head, alive) -> {
            String p = uri.getPath();
            if ("/master.m3u8".equals(p)) {
                byte[] b = masterBody.getBytes(StandardCharsets.UTF_8);
                return new IptvCastProxy.UpstreamReply(200, uri, "application/vnd.apple.mpegurl", b.length, new ByteArrayInputStream(b), () -> {});
            }
            if ("/hd/live.m3u8".equals(p)) {
                int hit = mediaPlaylistHits.incrementAndGet();
                long seq = 9 + hit; // hit=1 -> seq 10, hit=2 -> seq 11 (sliding window!)
                String media = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:" + seq + "\n"
                    + "#EXT-X-KEY:METHOD=AES-128,URI=\"k.key\"\n"
                    + "#EXTINF:4.0,\nseg_" + seq + ".ts\n";
                byte[] b = media.getBytes(StandardCharsets.UTF_8);
                return new IptvCastProxy.UpstreamReply(200, uri, "application/vnd.apple.mpegurl", b.length, new ByteArrayInputStream(b), () -> {});
            }
            if ("/hd/k.key".equals(p)) {
                return new IptvCastProxy.UpstreamReply(200, uri, "application/octet-stream", aesKey.length, new ByteArrayInputStream(aesKey), () -> {});
            }
            if ("/hd/seg_10.ts".equals(p)) {
                return new IptvCastProxy.UpstreamReply(200, uri, "image/png", encryptedSeg.length, new ByteArrayInputStream(encryptedSeg), () -> {});
            }
            return new IptvCastProxy.UpstreamReply(404, uri, "text/plain", 0, new ByteArrayInputStream(new byte[0]), () -> {});
        };

        IptvParser.Line line = new IptvParser.Line("http://live.example.com/master.m3u8", "UA", "", "");
        IptvCastProxy.Entry entry = IptvCastProxy.open(line, () -> true, mock);
        check(entry.hls, "master detected as HLS");
        check("index.m3u8".equals(entry.entryName()), "HLS entryName is index.m3u8");
        check("/hd/live.m3u8".equals(entry.streamUri.getPath()), "unwrapped highest-bandwidth variant");

        ByteArrayOutputStream out1 = new ByteArrayOutputStream();
        entry.serve("index.m3u8", "GET", null, "http://192.168.1.5:9000", "/ext/" + "a".repeat(64), "", out1, () -> true, null, null);
        String resp1 = out1.toString(StandardCharsets.UTF_8.name());
        check(resp1.contains("HTTP/1.1 200 OK"), "live playlist 200 OK");
        check(!resp1.contains("#EXT-X-KEY"), "AES #EXT-X-KEY stripped for DLNA/browser compatibility");
        check(resp1.contains("#EXT-X-MEDIA-SEQUENCE:10"), "first live window seq 10");

        // Extract rewritten segment path and fetch decrypted segment
        String segLine = null;
        for (String l : resp1.split("\n")) {
            if (l.contains("/seg/s_")) { segLine = l.trim(); break; }
        }
        check(segLine != null, "rewritten segment URL present");
        String segSubPath = segLine.substring(segLine.indexOf("/seg/") + 1);
        ByteArrayOutputStream segOut = new ByteArrayOutputStream();
        entry.serve(segSubPath, "GET", null, "http://192.168.1.5:9000", "/ext/" + "a".repeat(64), "", segOut, () -> true, null, null);
        byte[] segRaw = segOut.toByteArray();
        int bodyIdx = indexOfHeaderEnd(segRaw);
        check(bodyIdx > 0, "segment HTTP header present");
        byte[] segBody = Arrays.copyOfRange(segRaw, bodyIdx, segRaw.length);
        check(segBody.length == 376, "fake 12-byte PNG header stripped after AES decryption (got " + segBody.length + ")");
        check((segBody[0] & 255) == 0x47 && (segBody[188] & 255) == 0x47, "decrypted TS starts on 0x47 sync byte");

        // Second playlist fetch MUST advance live sliding window to seq 11 (never frozen!)
        ByteArrayOutputStream out2 = new ByteArrayOutputStream();
        entry.serve("index.m3u8", "GET", null, "http://192.168.1.5:9000", "/ext/" + "a".repeat(64), "", out2, () -> true, null, null);
        check(out2.toString(StandardCharsets.UTF_8.name()).contains("#EXT-X-MEDIA-SEQUENCE:11"), "second live playlist fetch refreshed to seq 11");
        entry.revoke();
    }

    private static void testCastProxyContinuousTs() throws Exception {
        byte[] tsPayload = new byte[188 * 4];
        for (int i = 0; i < 4; i++) tsPayload[i * 188] = 0x47;
        IptvCastProxy.Upstream mock = (uri, ua, ref, head, alive) ->
            new IptvCastProxy.UpstreamReply(200, uri, "video/mp2t", -1, new ByteArrayInputStream(tsPayload), () -> {});
        IptvParser.Line line = new IptvParser.Line("http://192.168.1.1:4022/rtp/239.1.1.1:5000", "", "", "");
        IptvCastProxy.Entry entry = IptvCastProxy.open(line, () -> true, mock);
        check(!entry.hls, "udpxy stream classified as continuous TS");
        check("stream.ts".equals(entry.entryName()), "continuous TS entryName is stream.ts");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AtomicInteger streamedBytes = new AtomicInteger();
        entry.serve("stream.ts", "GET", null, "http://192.168.1.5:9000", "/ext/" + "b".repeat(64), "transferMode.dlna.org: Streaming\r\n", out, () -> true, streamedBytes::addAndGet, null);
        String headerText = out.toString(StandardCharsets.ISO_8859_1.name());
        check(headerText.contains("Content-Type: video/mp2t"), "stream.ts Content-Type video/mp2t");
        check(headerText.contains("DLNA.ORG_OP=00"), "stream.ts DLNA non-seekable live flags");
        check(streamedBytes.get() == tsPayload.length, "stream.ts forwarded all TS bytes");
        entry.revoke();
    }

    private static void testDlnaControlTsProtocolInfo() throws Exception {
        final StringBuilder captured = new StringBuilder();
        DlnaNetwork.Transport fakeTransport = (uri, method, headers, body, timeoutMs) -> {
            captured.append(new String(body, StandardCharsets.UTF_8));
            String resp = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:SetAVTransportURIResponse xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"/></s:Body></s:Envelope>";
            return new DlnaNetwork.Response(200, java.util.Collections.emptyMap(), resp.getBytes(StandardCharsets.UTF_8));
        };
        DlnaDevice dev = new DlnaDevice("uuid:tv", "TV", "192.168.1.9", new URI("http://192.168.1.9:8200/ctl"), "urn:schemas-upnp-org:service:AVTransport:1");
        DlnaControl ctrl = new DlnaControl(dev, fakeTransport);
        ctrl.setMedia("http://192.168.1.5:9000/ext/" + "c".repeat(64) + "/stream.ts", "CCTV-1");
        check(captured.toString().contains("http-get:*:video/mp2t:DLNA.ORG_OP=00"), "DlnaControl emits video/mp2t protocolInfo for stream.ts");
    }

    private static void testIptvStorePersistence() throws Exception {
        File dir = Files.createTempDirectory("iptv-store-test").toFile();
        try {
            IptvStore store = new IptvStore(dir);
            String m3u = "#EXTM3U\n"
                + "#EXTINF:-1 group-title=\"央视\",CCTV-1\nhttp://live.example.com/c1a.m3u8\n"
                + "#EXTINF:-1 group-title=\"央视\",CCTV-1\nhttp://live.example.com/c1b.m3u8\n"
                + "#EXTINF:-1 group-title=\"卫视\",东方卫视\nhttp://live.example.com/df.m3u8\n";
            JSONObject st = store.addText("家庭直播", m3u, "text");
            String subId = st.getString("activeSourceId");
            check(!subId.isEmpty(), "subscription created with id");
            check(st.getJSONArray("channels").length() == 2, "store persisted 2 aggregated channels");
            check(store.toggleFavorite("CCTV-1"), "favorite added");
            check(store.isFavorite("cctv-1"), "favorite case-insensitive match");

            IptvStore.ChannelRecord ch = store.findChannel(subId, st.getJSONArray("channels").getJSONObject(0).getString("id"));
            check(ch != null && ch.lines.size() == 2, "channel lookup has 2 lines");
            store.recordWatch(subId, ch, 1);

            // Re-open fresh IptvStore instance from disk to verify persistence.
            IptvStore reopened = new IptvStore(dir);
            JSONObject st2 = reopened.getState();
            check(st2.getJSONObject("lastWatched").getString("name").equals("CCTV-1"), "lastWatched persisted");
            check(st2.getJSONObject("lastWatched").getInt("lineIndex") == 1, "lastWatched lineIndex persisted");
            check(st2.getJSONArray("favorites").length() == 1, "favorites persisted");

            reopened.rename(subId, "客厅电视");
            check("客厅电视".equals(reopened.subscriptionName(subId)), "subscription renamed");

            JSONObject afterRemove = reopened.remove(subId);
            check(afterRemove.getJSONArray("subscriptions").length() == 0, "subscription removed");
        } finally {
            deleteTree(dir);
        }
    }

    private static void testDefaultsAndGitHubMirrorRouting() throws Exception {
        check(IptvDefaults.PUBLIC_SOURCES.size() == 4, "4 built-in public IPTV sources");
        check(IptvDefaults.provinces().size() == 6, "6 provinces in built-in ISP registry");
        for (IptvDefaults.SourceSpec spec : IptvDefaults.PUBLIC_SOURCES) {
            check(IptvParser.validateStreamUri(spec.url) != null, "public source valid URI: " + spec.name);
        }
        for (Map<String, List<IptvDefaults.SourceSpec>> isps : IptvDefaults.PROVINCE_SOURCES.values()) {
            for (List<IptvDefaults.SourceSpec> list : isps.values()) {
                for (IptvDefaults.SourceSpec spec : list) {
                    check(IptvParser.validateStreamUri(spec.url) != null, "province source valid URI: " + spec.name);
                }
            }
        }
        check("江苏".equals(IptvDefaults.normalizeProvince("江苏省")), "normalizeProvince strips 省");
        check("北京".equals(IptvDefaults.normalizeProvince("Beijing")), "normalizeProvince matches English alias");
        check("新疆".equals(IptvDefaults.normalizeProvince("新疆维吾尔自治区")), "normalizeProvince strips 自治区");
        check("".equals(IptvDefaults.normalizeProvince("火星")), "unknown province returns empty");
        check("telecom".equals(IptvDefaults.normalizeIsp("Chinanet")), "normalizeIsp Chinanet->telecom");
        check("unicom".equals(IptvDefaults.normalizeIsp("China Unicom")), "normalizeIsp Unicom->unicom");
        check("mobile".equals(IptvDefaults.normalizeIsp("CMCC")), "normalizeIsp CMCC->mobile");
        check(IptvDefaults.provinceSourcesFor("江苏", "unicom").size() == 2, "Jiangsu unicom returns 2 sources");
        check(IptvDefaults.provinceSourcesFor("江苏", "other").size() == 6, "Jiangsu other falls back to all 6");

        URI gh = new URI("https://raw.githubusercontent.com/vbskycn/iptv/master/tv/iptv4.m3u");
        List<IptvDefaults.FetchCandidate> cands = IptvDefaults.fetchCandidates(gh, "jsdelivr");
        check(cands.size() == UpdatePolicy.PROXY_HOSTS.length + 2, "github raw expands to proxies + jsdelivr + direct");
        check("jsdelivr".equals(cands.get(0).routeKey), "preferred route prioritized first");
        check("https://cdn.jsdelivr.net/gh/vbskycn/iptv@master/tv/iptv4.m3u".equals(cands.get(0).uri.toASCIIString()), "jsDelivr rewrite exact");
        check("direct".equals(cands.get(cands.size() - 1).routeKey), "direct remains final fallback");

        URI nonGh = new URI("http://192.168.1.1:4022/live.m3u");
        List<IptvDefaults.FetchCandidate> directOnly = IptvDefaults.fetchCandidates(nonGh, "gh-proxy.com");
        check(directOnly.size() == 1 && "direct".equals(directOnly.get(0).routeKey), "non-GitHub URL stays direct");
    }

    private static void testFakeIpDnsFallbackAndLanPreservation() throws Exception {
        check(IptvParser.isFakeIpAddress(InetAddress.getByName("198.18.3.43")), "198.18.3.43 is Fake-IP");
        check(IptvParser.isFakeIpAddress(InetAddress.getByName("198.19.255.1")), "198.19.255.1 is Fake-IP");
        check(!IptvParser.isFakeIpAddress(InetAddress.getByName("192.168.1.1")), "192.168.1.1 LAN is not Fake-IP");
        check(!IptvParser.isFakeIpAddress(InetAddress.getByName("10.0.0.2")), "10.0.0.2 LAN is not Fake-IP");
        check(!IptvParser.isFakeIpAddress(InetAddress.getByName("117.21.231.93")), "public IP is not Fake-IP");

        AtomicInteger dohCalls = new AtomicInteger(0);
        try {
            IptvStore.systemDnsOverride = host -> {
                try {
                    if ("fake.example.com".equals(host)) return Collections.singletonList(InetAddress.getByName("198.18.0.55"));
                    if ("udpxy.lan".equals(host)) return Collections.singletonList(InetAddress.getByName("192.168.2.1"));
                    return Collections.singletonList(InetAddress.getByName("127.0.0.1"));
                } catch (Exception e) { throw new RuntimeException(e); }
            };
            IptvStore.dohFallbackOverride = host -> {
                dohCalls.incrementAndGet();
                try { return Collections.singletonList(InetAddress.getByName("117.21.231.93")); }
                catch (Exception e) { return Collections.emptyList(); }
            };

            List<InetAddress> fakeResolved = IptvStore.safeIptvDns().lookup("fake.example.com");
            check(dohCalls.get() == 1 && "117.21.231.93".equals(fakeResolved.get(0).getHostAddress()), "Fake-IP triggers DoH fallback to real IP");

            List<InetAddress> lanResolved = IptvStore.safeIptvDns().lookup("udpxy.lan");
            check(dohCalls.get() == 1 && "192.168.2.1".equals(lanResolved.get(0).getHostAddress()), "LAN udpxy skips DoH and preserves private IP");

            boolean blockedLoopback = false;
            try { IptvStore.safeIptvDns().lookup("evil.example.com"); }
            catch (IOException expected) { blockedLoopback = true; }
            check(blockedLoopback, "loopback DNS answer still blocked");
        } finally {
            IptvStore.systemDnsOverride = null;
            IptvStore.dohFallbackOverride = null;
        }
    }

    private static void testStarterSeedAndAutoConfigPersistence() throws Exception {
        File dir = Files.createTempDirectory("iptv-seed-test").toFile();
        try {
            IptvStore store = new IptvStore(dir);
            String starterM3u = "#EXTM3U\n#EXTINF:-1 group-title=\"央视频道\",CCTV-1\nhttp://203.0.113.1/c1.m3u8\n";
            AtomicInteger fetchCalls = new AtomicInteger(0);
            IptvAutoEngine.Fetcher fakeFetch = (uri, c, r, alive) -> {
                fetchCalls.incrementAndGet();
                return starterM3u;
            };

            JSONObject initial = store.getState();
            check(!initial.getBoolean("bootstrapped"), "fresh store not bootstrapped");
            check(initial.getJSONObject("autoConfig").getJSONArray("sources").length() == 4, "default autoConfig exposes 4 public sources");
            check(initial.getJSONObject("autoConfig").getJSONArray("provinces").length() == 6, "default autoConfig exposes 6 provinces");

            JSONObject seeded = store.seedStarterDefault(false, fakeFetch);
            check(fetchCalls.get() == 1, "first seed fetches starter list");
            check(seeded.getBoolean("bootstrapped"), "bootstrapped set after seed");
            check(IptvDefaults.STARTER_SOURCE_ID.equals(seeded.getString("activeSourceId")), "starter source active");
            check(seeded.getJSONArray("channels").length() == 1, "starter channel loaded");

            // Deleting starter source must NOT resurrect when force=false
            store.remove(IptvDefaults.STARTER_SOURCE_ID);
            JSONObject noResurrect = store.seedStarterDefault(false, fakeFetch);
            check(fetchCalls.get() == 1 && noResurrect.getJSONArray("subscriptions").length() == 0, "deleted starter does not auto-resurrect");

            // Explicit restore (force=true) succeeds
            JSONObject restored = store.seedStarterDefault(true, fakeFetch);
            check(fetchCalls.get() == 2 && restored.getJSONArray("subscriptions").length() == 1, "force=true restores starter source");

            // Geo override & custom auto sources persistence across reopen
            store.saveGeoOverride("江苏省", "联通");
            JSONArray custom = new JSONArray().put(new JSONObject().put("name", "自建源").put("url", "http://203.0.113.9/my.m3u"));
            store.saveAutoSources(custom);

            IptvStore reopened = new IptvStore(dir);
            String[] geo = reopened.getGeoOverride();
            check(geo != null && "江苏".equals(geo[0]) && "unicom".equals(geo[1]), "geoOverride normalized & persisted");
            check(reopened.getAutoSources().size() == 1 && "自建源".equals(reopened.getAutoSources().get(0).name), "custom auto sources persisted");

            reopened.saveGeoOverride("", "unicom");
            check(reopened.getGeoOverride() == null, "partial auto clears geo lock");
            reopened.resetAutoSources();
            check(reopened.getAutoSources().size() == 4, "resetAutoSources restores default 4");
        } finally {
            deleteTree(dir);
        }
    }

    private static void testAutoEngineProbingRetryRankingAndCache() throws Exception {
        File dir = Files.createTempDirectory("iptv-auto-test").toFile();
        try {
            IptvStore store = new IptvStore(dir);
            store.saveGeoOverride("江苏", "unicom");
            JSONArray pool = new JSONArray()
                .put(new JSONObject().put("name", "PublicA").put("url", "http://203.0.113.10/a.m3u"))
                .put(new JSONObject().put("name", "BrokenSrc").put("url", "http://203.0.113.10/broken.m3u"));
            store.saveAutoSources(pool);

            String m3uPublic = "#EXTM3U\n"
                + "#EXTINF:-1 group-title=\"地方台\",南京台\nhttp://203.0.113.20/nj_ok.m3u8\n"
                + "#EXTINF:-1 group-title=\"未分组\" tvg-logo=\"https://logo.example.com/c1.png\",CCTV-1\nhttp://203.0.113.20/c1_slow.m3u8\n"
                + "#EXTINF:-1 group-title=\"央视频道\",CCTV-1\nhttp://203.0.113.20/c1_fast.m3u8\n"
                + "#EXTINF:-1 group-title=\"央视频道\",CCTV-1\nhttp://203.0.113.20/c1_mid1.m3u8\n"
                + "#EXTINF:-1 group-title=\"央视频道\",CCTV-1\nhttp://203.0.113.20/c1_mid2.m3u8\n"
                + "#EXTINF:-1 group-title=\"央视频道\",CCTV-1\nhttp://203.0.113.20/c1_mid3.m3u8\n"
                + "#EXTINF:-1 group-title=\"央视频道\",CCTV-1\nhttp://203.0.113.20/c1_dead.m3u8\n"
                + "#EXTINF:-1 group-title=\"央视频道\",CCTV-1\nhttp://203.0.113.20/c1_timeout_stay.m3u8\n"
                + "#EXTINF:-1 group-title=\"卫视频道\",湖南卫视\nhttp://203.0.113.20/hn_dead.m3u8\n";
            String m3uProv = "#EXTM3U\n"
                + "#EXTINF:-1 group-title=\"央视频道\",CCTV-1\nhttp://112.86.202.37:8112/jsbc_retry_ok.m3u8\n"
                + "#EXTINF:-1 group-title=\"卫视频道\",江苏卫视\nhttp://112.86.202.37:8112/jsws_ok.m3u8\n";

            IptvAutoEngine.Fetcher fakeFetcher = (uri, c, r, alive) -> {
                String u = uri.toASCIIString();
                if (u.contains("/a.m3u")) return m3uPublic;
                if (u.contains("/broken.m3u")) throw new IOException("simulated 502");
                if (u.contains("JSLT.m3u8")) return m3uProv;
                throw new IOException("other province source unavailable");
            };

            AtomicInteger probeCount = new AtomicInteger(0);
            AtomicInteger retryPassHits = new AtomicInteger(0);
            IptvAutoEngine.Prober fakeProber = (line, timeoutMs, alive) -> {
                probeCount.incrementAndGet();
                long now = System.currentTimeMillis();
                String u = line.url;
                if (u.contains("dead")) return new IptvAutoEngine.ProbeResult(false, 400, false, false, now);
                if (u.contains("jsbc_retry_ok")) {
                    if (timeoutMs == IptvAutoEngine.PROBE_TIMEOUT_MS) {
                        return new IptvAutoEngine.ProbeResult(false, 5000, false, true, now);
                    }
                    retryPassHits.incrementAndGet();
                    return new IptvAutoEngine.ProbeResult(true, 60, false, false, now);
                }
                if (u.contains("timeout_stay")) {
                    return new IptvAutoEngine.ProbeResult(false, timeoutMs, false, true, now);
                }
                if (u.contains("c1_fast")) return new IptvAutoEngine.ProbeResult(true, 90, false, false, now);
                if (u.contains("c1_mid1")) return new IptvAutoEngine.ProbeResult(true, 180, false, false, now);
                if (u.contains("c1_mid2")) return new IptvAutoEngine.ProbeResult(true, 260, false, false, now);
                if (u.contains("c1_mid3")) return new IptvAutoEngine.ProbeResult(true, 340, false, false, now);
                if (u.contains("c1_slow")) return new IptvAutoEngine.ProbeResult(true, 900, false, false, now);
                return new IptvAutoEngine.ProbeResult(true, 150, false, false, now);
            };

            IptvAutoEngine engine = new IptvAutoEngine(store, fakeFetcher, fakeProber);
            IptvAutoEngine.RunResult r1 = engine.runSync(new AtomicBoolean(true), false);
            check(r1.succeeded && !r1.cancelled, "auto engine run 1 succeeds despite 1 broken source");
            check(retryPassHits.get() == 1, "Pass 2 low-concurrency retry rescued JSBC stream");
            check(r1.channelCount == 3, "3 surviving channels (CCTV-1, 江苏卫视, 南京台; dead 湖南卫视 dropped)");

            IptvStore.Catalog cat = store.loadCatalog(IptvDefaults.AUTO_SOURCE_ID);
            check("央视频道".equals(cat.groups.get(0)) && "卫视频道".equals(cat.groups.get(1)), "priority group order 央视频道 -> 卫视频道");
            IptvStore.ChannelRecord cctv1 = cat.channels.get(0);
            check("CCTV-1".equals(cctv1.name), "CCTV-1 ranked first");
            check("https://logo.example.com/c1.png".equals(cctv1.logo), "non-empty logo merged across entries");
            check(cctv1.lines.size() == IptvAutoEngine.MAX_LINES_PER_CHANNEL, "CCTV-1 capped at top 5 fastest lines");
            check(cctv1.lines.get(0).url.contains("jsbc_retry_ok") && "60ms".equals(cctv1.lines.get(0).label), "fastest rescued JSBC line ranked #1 with latency label");
            check(cctv1.lines.get(1).url.contains("c1_fast"), "90ms line ranked #2");
            check(!cctv1.lines.get(4).url.contains("timeout_stay"), "slow/unknown lines dropped beyond top 5");

            // Run 2 hits 24h probe_cache.json -> zero fresh probes!
            int beforeCacheRun = probeCount.get();
            IptvAutoEngine.RunResult r2 = engine.runSync(new AtomicBoolean(true), false);
            check(r2.succeeded && probeCount.get() == beforeCacheRun, "24h probe cache skips re-probing");

            // All-fail run must NOT wipe existing auto_smart subscription!
            IptvAutoEngine failingEngine = new IptvAutoEngine(store, fakeFetcher,
                (line, t, alive) -> new IptvAutoEngine.ProbeResult(false, 100, false, false, System.currentTimeMillis()));
            IptvAutoEngine.RunResult rFail = failingEngine.runSync(new AtomicBoolean(true), true);
            check(!rFail.succeeded, "all-dead probe fails cleanly");
            check(store.loadCatalog(IptvDefaults.AUTO_SOURCE_ID).channels.size() == 3, "all-dead run preserves previous auto channels");

            // Cancelled run preserves existing channels
            IptvAutoEngine.RunResult rCancel = engine.runSync(new AtomicBoolean(false), true);
            check(rCancel.cancelled && !rCancel.succeeded, "pre-cancelled run returns cancelled");
            check(store.loadCatalog(IptvDefaults.AUTO_SOURCE_ID).channels.size() == 3, "cancelled run preserves existing channels");
        } finally {
            deleteTree(dir);
        }
    }

    private static void deleteTree(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) deleteTree(f);
        dir.delete();
    }

    private static int indexOfHeaderEnd(byte[] raw) {
        for (int i = 0; i <= raw.length - 4; i++) {
            if (raw[i] == '\r' && raw[i + 1] == '\n' && raw[i + 2] == '\r' && raw[i + 3] == '\n') return i + 4;
        }
        return -1;
    }
}
