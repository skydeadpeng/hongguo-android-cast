package io.github.jackotom.hongguo.android;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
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
        testMediaProxySniffUnwrapAndRawTs();
        testCastProxyLiveHlsAesAndMaster();
        testCastProxyMasterVariantEdgeCasesAndFallback();
        testCastProxyContinuousTs();
        testMpegTsVideoProbeH264AndHevc();
        testCastSourceLiveLineSwitch();
        testDlnaControlTsProtocolInfo();
        testIptvStorePersistence();
        testDefaultsAndGitHubMirrorRouting();
        testParallelMirrorRacingAndHtmlGuard();
        testFakeIpDnsFallbackAndLanPreservation();
        testStarterSeedAndAutoConfigPersistence();
        testAutoEngineProbingRetryRankingAndCache();
        testAutoEngineQualityRanking();
        testAutoEngineDetectionHardening();
        testRemoteIspRegistryAndMulticastFilter();
        testManualChannelHideRestoreAndRefreshPersistence();
        testPreferredLineMemoryBackupAndSleepTimer();
        testEpgEngineAndPersistence();
        testCatchupAndAutoPlayPrefs();
        testBlockAndRestorePollutedLines();
        testLogoResolverProvinceGroupCleaningAndBootPrefs();
        testDrmKodipropExthttpAndDashProxy();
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

    private static void testMediaProxySniffUnwrapAndRawTs() throws Exception {
        // 1. Extensionless 2-level HLS (like Jiangsu Unicom JSBC_iptv) -> returns /index.m3u8, unwraps master,
        //    serves first GET from prefetched buffer without double-fetching, and recovers on sticky token 403.
        String entryUrl = "http://112.86.202.37:8112/JSBC_iptv/C10000037@JSBC";
        String variantV1 = "http://112.86.202.54:8114/JSBC_iptv/C10000037@JSBC?FvSeid=v1";
        String variantV2 = "http://112.86.202.55:8114/JSBC_iptv/C10000037@JSBC?FvSeid=v2";
        AtomicInteger entryHits = new AtomicInteger(0);
        AtomicInteger v1Hits = new AtomicInteger(0);
        AtomicBoolean expireV1 = new AtomicBoolean(false);
        try {
            IptvMediaProxy.upstreamOverride = (uri, ua, ref, range, head, c, r, alive) -> {
                String u = uri.toASCIIString();
                if (u.equals(entryUrl)) {
                    int n = entryHits.incrementAndGet();
                    String target = n == 1 ? variantV1 : variantV2;
                    String master = "#EXTM3U\n#EXT-X-STREAM-INF:PROGRAM-ID=6551,BANDWIDTH=8863936\n" + target + "\n";
                    byte[] b = master.getBytes(StandardCharsets.UTF_8);
                    return new IptvHttp.Reply(200, uri, "application/x-mpegURL", b.length, null, new ByteArrayInputStream(b), () -> {});
                }
                if (u.equals(variantV1)) {
                    v1Hits.incrementAndGet();
                    if (expireV1.get()) {
                        return new IptvHttp.Reply(403, uri, "text/plain", 0, null, new ByteArrayInputStream(new byte[0]), () -> {});
                    }
                    String media = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nhttp://112.86.202.54:8114/LIVE/seg1.ts\n";
                    byte[] b = media.getBytes(StandardCharsets.UTF_8);
                    return new IptvHttp.Reply(200, uri, "application/vnd.apple.mpegurl", b.length, null, new ByteArrayInputStream(b), () -> {});
                }
                if (u.equals(variantV2)) {
                    String media = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nhttp://112.86.202.55:8114/LIVE/seg2.ts\n";
                    byte[] b = media.getBytes(StandardCharsets.UTF_8);
                    return new IptvHttp.Reply(200, uri, "application/vnd.apple.mpegurl", b.length, null, new ByteArrayInputStream(b), () -> {});
                }
                return new IptvHttp.Reply(500, uri, "text/plain", 0, null, new ByteArrayInputStream(new byte[0]), () -> {});
            };

            IptvMediaProxy.Opened opened = IptvMediaProxy.open(new IptvParser.Line(entryUrl, "", "", ""));
            try {
                check(opened.playbackUrl.endsWith("/index.m3u8"), "extensionless HLS gets explicit /index.m3u8 URL: " + opened.playbackUrl);
                check(entryHits.get() == 1 && v1Hits.get() == 1, "open() unwraps master playlist in 1 pass");

                // First GET hits prefetched buffer with 0 extra upstream requests
                String firstResp = httpGetLocal(opened.playbackUrl);
                check(firstResp.contains("application/vnd.apple.mpegurl") && firstResp.contains("#EXT-X-TARGETDURATION:10")
                    && firstResp.contains("/live/" + opened.sessionId + "/r/"), "first GET serves unwrapped rewritten media playlist");
                check(entryHits.get() == 1 && v1Hits.get() == 1, "first GET served from prefetched buffer with zero duplicate fetch");

                // Second GET polls sticky variant directly without re-hitting entryUrl
                String secondResp = httpGetLocal(opened.playbackUrl);
                check(secondResp.contains("#EXT-X-TARGETDURATION:10") && entryHits.get() == 1 && v1Hits.get() == 2,
                    "live refresh polls sticky media URI directly");

                // Token expiry (403 on v1) transparently re-resolves via entryUrl to v2!
                expireV1.set(true);
                String recoveredResp = httpGetLocal(opened.playbackUrl);
                check(recoveredResp.contains("#EXT-X-TARGETDURATION:10") && entryHits.get() == 2,
                    "expired sticky token transparently re-resolves from entryUrl");
            } finally {
                IptvMediaProxy.closeSession(opened.sessionId);
            }

            // 2. Raw MPEG-TS continuous stream (udpxy) gets /stream.ts and streams without double-connect
            AtomicInteger tsHits = new AtomicInteger(0);
            byte[] tsBytes = new byte[376];
            tsBytes[0] = 0x47; tsBytes[1] = 0x40; tsBytes[188] = 0x47; tsBytes[189] = 0x55;
            IptvMediaProxy.upstreamOverride = (uri, ua, ref, range, head, c, r, alive) -> {
                tsHits.incrementAndGet();
                return new IptvHttp.Reply(200, uri, "video/mp2t", -1L, null, new ByteArrayInputStream(tsBytes), () -> {});
            };
            IptvMediaProxy.Opened tsOpened = IptvMediaProxy.open(new IptvParser.Line("http://192.168.1.1:4022/rtp/239.1.1.1:5000", "", "", ""));
            try {
                check(tsOpened.playbackUrl.endsWith("/stream.ts"), "raw MPEG-TS keeps /stream.ts suffix");
                String headResp = httpLocalRaw("HEAD", tsOpened.playbackUrl);
                check(headResp.startsWith("HTTP/1.1 200") && tsHits.get() == 1, "HEAD does not consume prefetched TS stream");
                byte[] getBytes = httpGetLocalBytes(tsOpened.playbackUrl);
                int hdrEnd = indexOfHeaderEnd(getBytes);
                check(hdrEnd > 0 && getBytes.length - hdrEnd == 376 && getBytes[hdrEnd] == 0x47 && getBytes[hdrEnd + 189] == 0x55,
                    "GET delivers full peek + remainder TS bytes seamlessly");
                check(tsHits.get() == 1, "raw TS opened with single upstream connection");
            } finally {
                IptvMediaProxy.closeSession(tsOpened.sessionId);
            }

            // 3. HTTP 500 & HTTP 200 HTML error page fail fast inside open()
            IptvMediaProxy.upstreamOverride = (uri, ua, ref, range, head, c, r, alive) ->
                new IptvHttp.Reply(500, uri, "text/plain", 0, null, new ByteArrayInputStream(new byte[0]), () -> {});
            boolean failed500 = false;
            try { IptvMediaProxy.open(new IptvParser.Line("http://112.86.202.37:8112/JSBC_iptv/dead", "", "", "")); }
            catch (IOException expected) { failed500 = expected.getMessage() != null && expected.getMessage().contains("500"); }
            check(failed500, "HTTP 500 upstream fails fast in open()");

            byte[] htmlErr = "<!DOCTYPE html><html><body>Forbidden</body></html>".getBytes(StandardCharsets.UTF_8);
            IptvMediaProxy.upstreamOverride = (uri, ua, ref, range, head, c, r, alive) ->
                new IptvHttp.Reply(200, uri, "text/html", htmlErr.length, null, new ByteArrayInputStream(htmlErr), () -> {});
            boolean failedHtml = false;
            try { IptvMediaProxy.open(new IptvParser.Line("http://203.0.113.5/live", "", "", "")); }
            catch (IOException expected) { failedHtml = true; }
            check(failedHtml, "HTTP 200 HTML error page rejected fast in open()");
        } finally {
            IptvMediaProxy.upstreamOverride = null;
            IptvMediaProxy.shutdownIfIdle();
        }
    }

    private static String httpGetLocal(String url) throws Exception {
        return new String(httpGetLocalBytes(url), StandardCharsets.UTF_8);
    }

    private static String httpLocalRaw(String method, String url) throws Exception {
        URI u = URI.create(url);
        try (java.net.Socket s = new java.net.Socket("127.0.0.1", u.getPort())) {
            s.setSoTimeout(3000);
            String req = method + " " + u.getRawPath() + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n";
            s.getOutputStream().write(req.getBytes(StandardCharsets.US_ASCII));
            s.getOutputStream().flush();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = s.getInputStream().read(buf)) != -1) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static byte[] httpGetLocalBytes(String url) throws Exception {
        URI u = URI.create(url);
        try (java.net.Socket s = new java.net.Socket("127.0.0.1", u.getPort())) {
            s.setSoTimeout(3000);
            String req = "GET " + u.getRawPath() + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n";
            s.getOutputStream().write(req.getBytes(StandardCharsets.US_ASCII));
            s.getOutputStream().flush();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = s.getInputStream().read(buf)) != -1) out.write(buf, 0, n);
            return out.toByteArray();
        }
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
            + "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\n"
            + "sd.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=4200000,RESOLUTION=1920x1080\n"
            + "hd/live.m3u8\n";

        IptvCastProxy.Upstream mock = (uri, ua, ref, head, alive) -> {
            String p = uri.getPath();
            if ("/master.m3u8".equals(p)) {
                byte[] b = masterBody.getBytes(StandardCharsets.UTF_8);
                return new IptvCastProxy.UpstreamReply(200, uri, "application/vnd.apple.mpegurl", b.length, new ByteArrayInputStream(b), () -> {});
            }
            if ("/hd/live.m3u8".equals(p)) {
                int hit = mediaPlaylistHits.incrementAndGet();
                long seq = 8 + hit; // hit=1 during open() -> seq 9; hit=2 first serve -> seq 10; hit=3 second serve -> seq 11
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
        check("/hd/live.m3u8".equals(entry.streamUri.getPath()), "unwrapped highest-resolution/bandwidth variant");
        check("1920×1080".equals(entry.resolutionLabel()), "master variant resolution exposed on entry");
        check(entry.diagnostics().contains("1920×1080") && entry.diagnostics().contains("共2档"), "diagnostics reports picked master variant");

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

    private static void testCastProxyMasterVariantEdgeCasesAndFallback() throws Exception {
        URI base = new URI("http://live.example.com/root/master.m3u8");

        // 1. Missing or equal/dummy BANDWIDTH=1 -> RESOLUTION pixel area MUST pick 1080p over 360p!
        String equalBwMaster = "#EXTM3U\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=640x360\n"
            + "360p.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=1920x1080\n"
            + "1080p.m3u8\n";
        IptvCastProxy.VariantInfo v1 = IptvCastProxy.pickBestVariantInfo(equalBwMaster, base);
        check(v1 != null && "/root/1080p.m3u8".equals(v1.uri.getPath()) && v1.width == 1920 && v1.height == 1080,
            "RESOLUTION wins over tied/dummy BANDWIDTH=1");

        // 2. Lowercase attributes, whitespace around '=' and trailing spaces, AVERAGE-BANDWIDTH only
        String messyMaster = "#EXTM3U\n"
            + "#ext-x-stream-inf: average-bandwidth = 800000 , resolution = 854x480 \n"
            + "sd.m3u8\n"
            + "#ext-x-stream-inf: average-bandwidth = 6500000 , resolution = 3840X2160 , frame-rate = 50.000 \n"
            + "uhd.m3u8\n";
        IptvCastProxy.VariantInfo v2 = IptvCastProxy.pickBestVariantInfo(messyMaster, base);
        check(v2 != null && "/root/uhd.m3u8".equals(v2.uri.getPath()) && v2.width == 3840 && v2.height == 2160 && v2.totalVariants == 2,
            "lowercase + whitespace + AVERAGE-BANDWIDTH picks 4K variant");

        // 3. Audio-only variant MUST NOT beat a video variant even if listed first or higher bandwidth
        String audioOnlyMaster = "#EXTM3U\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=5000000,CODECS=\"mp4a.40.2\"\n"
            + "audio_only.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=1500000,RESOLUTION=1280x720,CODECS=\"avc1.64001f,mp4a.40.2\"\n"
            + "video_720p.m3u8\n";
        IptvCastProxy.VariantInfo v3 = IptvCastProxy.pickBestVariantInfo(audioOnlyMaster, base);
        check(v3 != null && "/root/video_720p.m3u8".equals(v3.uri.getPath()) && !v3.audioOnly,
            "video variant beats audio-only variant");

        // 4. Same resolution -> higher bandwidth or frame-rate wins
        String sameResMaster = "#EXTM3U\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1920x1080,FRAME-RATE=25.0\n"
            + "1080p25.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080,FRAME-RATE=50.0\n"
            + "1080p50.m3u8\n";
        IptvCastProxy.VariantInfo v4 = IptvCastProxy.pickBestVariantInfo(sameResMaster, base);
        check(v4 != null && "/root/1080p50.m3u8".equals(v4.uri.getPath()),
            "same RESOLUTION prefers higher bandwidth/frame-rate");

        // 5. Nested master playlist + dynamic session token expiry re-resolve from entryUri
        AtomicInteger entryHits = new AtomicInteger();
        AtomicInteger oldTokenHits = new AtomicInteger();
        IptvCastProxy.Upstream nestedMock = (uri, ua, ref, head, alive) -> {
            String p = uri.getPath();
            String q = uri.getQuery() == null ? "" : uri.getQuery();
            if ("/entry.m3u8".equals(p)) {
                int hit = entryHits.incrementAndGet();
                String sub = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=1920x1080\nsub.m3u8?tok=" + hit + "\n";
                byte[] b = sub.getBytes(StandardCharsets.UTF_8);
                return new IptvCastProxy.UpstreamReply(200, uri, "application/vnd.apple.mpegurl", b.length, new ByteArrayInputStream(b), () -> {});
            }
            if ("/sub.m3u8".equals(p) && "tok=1".equals(q)) {
                if (oldTokenHits.incrementAndGet() >= 2) {
                    return new IptvCastProxy.UpstreamReply(403, uri, "text/plain", 0, new ByteArrayInputStream(new byte[0]), () -> {});
                }
                String m = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:1\n#EXTINF:4.0,\nseg1.ts\n";
                byte[] b = m.getBytes(StandardCharsets.UTF_8);
                return new IptvCastProxy.UpstreamReply(200, uri, "application/vnd.apple.mpegurl", b.length, new ByteArrayInputStream(b), () -> {});
            }
            if ("/sub.m3u8".equals(p) && "tok=2".equals(q)) {
                String m = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:2\n#EXTINF:4.0,\nseg2.ts\n";
                byte[] b = m.getBytes(StandardCharsets.UTF_8);
                return new IptvCastProxy.UpstreamReply(200, uri, "application/vnd.apple.mpegurl", b.length, new ByteArrayInputStream(b), () -> {});
            }
            return new IptvCastProxy.UpstreamReply(404, uri, "text/plain", 0, new ByteArrayInputStream(new byte[0]), () -> {});
        };
        IptvCastProxy.Entry entry = IptvCastProxy.open(new IptvParser.Line("http://live.example.com/entry.m3u8", "", "", ""), () -> true, nestedMock);
        check(IptvStore.SUB_UA.equals(entry.userAgent), "IptvCastProxy defaults to browser UA to avoid okhttp 403 blacklists");
        check("tok=1".equals(entry.streamUri.getQuery()), "initial open resolved tok=1");
        ByteArrayOutputStream refreshed = new ByteArrayOutputStream();
        entry.serve("index.m3u8", "GET", null, "http://192.168.1.5:9000", "/ext/" + "d".repeat(64), "", refreshed, () -> true, null, null);
        String body = refreshed.toString(StandardCharsets.UTF_8.name());
        check(body.contains("HTTP/1.1 200 OK") && body.contains("#EXT-X-MEDIA-SEQUENCE:2"), "expired variant token auto-re-resolved from entryUri");
        check("tok=2".equals(entry.streamUri.getQuery()), "streamUri updated to refreshed tok=2");
        entry.revoke();
    }

    private static void testMpegTsVideoProbeH264AndHevc() throws Exception {
        byte[] sps1080 = hexToBytes("67640032acc8701e0089f97012dc000003000400000300c83c60c29e");
        byte[] sps576Anamorphic = hexToBytes("6764001eacd940b4126ffc010000b440000003004000000c83c58b6580");
        byte[] spsHevc4k = hexToBytes("420101016000000300900000030000030096a001e020021c596566924caf016808000003000800000300c840");

        byte[] ts1080 = buildMinimalTs(0x1B, sps1080);
        MpegTsVideoProbe.VideoInfo info1080 = MpegTsVideoProbe.probe(ts1080, ts1080.length);
        check(info1080 != null && info1080.width == 1920 && info1080.height == 1080 && "H.264".equals(info1080.codec),
            "MpegTsVideoProbe detects H.264 1920x1080 (got " + (info1080 == null ? "null" : info1080.displayLabel()) + ")");
        check("1920×1080 H.264".equals(info1080.displayLabel()), "1080p H.264 displayLabel");

        byte[] ts576 = buildMinimalTs(0x1B, sps576Anamorphic);
        MpegTsVideoProbe.VideoInfo info576 = MpegTsVideoProbe.probe(ts576, ts576.length);
        check(info576 != null && info576.width == 720 && info576.height == 576,
            "MpegTsVideoProbe detects H.264 720x576 anamorphic (got " + (info576 == null ? "null" : info576.displayLabel()) + ")");
        check("720×576(16:9) H.264".equals(info576.displayLabel()), "anamorphic 576p reports (16:9) DAR");

        byte[] ts4k = buildMinimalTs(0x24, spsHevc4k);
        MpegTsVideoProbe.VideoInfo info4k = MpegTsVideoProbe.probe(ts4k, ts4k.length);
        check(info4k != null && info4k.width == 3840 && info4k.height == 2160 && "HEVC".equals(info4k.codec),
            "MpegTsVideoProbe detects HEVC 3840x2160 (got " + (info4k == null ? "null" : info4k.displayLabel()) + ")");
        check("3840×2160 HEVC".equals(info4k.displayLabel()), "4K HEVC displayLabel");

        // Verify passive zero-copy probing through IptvCastProxy.serve("stream.ts") does not alter bytes
        IptvCastProxy.Upstream tsMock = (uri, ua, ref, head, alive) ->
            new IptvCastProxy.UpstreamReply(200, uri, "video/mp2t", -1, new ByteArrayInputStream(ts4k), () -> {});
        IptvCastProxy.Entry entry = IptvCastProxy.open(new IptvParser.Line("http://192.168.1.1:4022/rtp/239.0.0.1:5000", "", "", ""), () -> true, tsMock);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        entry.serve("stream.ts", "GET", null, "http://192.168.1.5:9000", "/ext/" + "e".repeat(64), "", out, () -> true, null, null);
        byte[] raw = out.toByteArray();
        int bodyIdx = indexOfHeaderEnd(raw);
        check(Arrays.equals(ts4k, Arrays.copyOfRange(raw, bodyIdx, raw.length)), "passive TS probe preserves exact stream bytes");
        check("3840×2160 HEVC".equals(entry.resolutionLabel()), "Entry exposes passively probed 4K HEVC resolution");
        check(entry.diagnostics().contains("3840×2160 HEVC"), "Entry diagnostics reports probed resolution");
        entry.revoke();
    }

    private static void testCastSourceLiveLineSwitch() throws Exception {
        File dir = Files.createTempDirectory("iptv-castsrc-test").toFile();
        try {
            IptvStore store = new IptvStore(dir);
            String m3u = "#EXTM3U\n"
                + "#EXTINF:-1 group-title=\"央视\",CCTV-1\nhttp://203.0.113.1/c1_720.m3u8\n"
                + "#EXTINF:-1 group-title=\"央视\",CCTV-1\nhttp://203.0.113.1/c1_dead.m3u8\n"
                + "#EXTINF:-1 group-title=\"央视\",CCTV-1\nhttp://203.0.113.1/c1_4k.m3u8\n";
            JSONObject st = store.addText("测试", m3u, "text");
            String subId = st.getString("activeSourceId");
            String chId = st.getJSONArray("channels").getJSONObject(0).getString("id");
            JSONObject series = new JSONObject().put("seriesId", "iptv:" + subId).put("title", "测试").put("seasonIndex", 0);
            List<JSONObject> queue = Collections.singletonList(new JSONObject().put("vid", chId).put("index", 1));

            IptvCastProxy.Upstream mock = (uri, ua, ref, head, alive) -> {
                String p = uri.getPath();
                if (p.contains("dead")) {
                    return new IptvCastProxy.UpstreamReply(503, uri, "text/plain", 0, new ByteArrayInputStream(new byte[0]), () -> {});
                }
                if (p.contains("c1_4k")) {
                    String m = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=8000000,RESOLUTION=3840x2160\n4k_media.m3u8\n";
                    byte[] b = m.getBytes(StandardCharsets.UTF_8);
                    return new IptvCastProxy.UpstreamReply(200, uri, "application/vnd.apple.mpegurl", b.length, new ByteArrayInputStream(b), () -> {});
                }
                String m = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:1\n#EXTINF:4.0,\nseg.ts\n";
                byte[] b = m.getBytes(StandardCharsets.UTF_8);
                return new IptvCastProxy.UpstreamReply(200, uri, "application/vnd.apple.mpegurl", b.length, new ByteArrayInputStream(b), () -> {});
            };

            IptvCastSource src = new IptvCastSource(store, mock, series, queue);
            DlnaSession.Prepared p1 = src.prepare(0, "auto", () -> true);
            check(src.activeLineIndex() == 0 && src.activeLineCount() == 3, "starts on preferred line 0");
            p1.releaseOwner();

            // Live switch to dead line 1 -> automatically fails over to line 2 (4K) and updates activeLineIndex + resolution!
            src.setPreferredLine(0, 1);
            DlnaSession.Prepared p2 = src.prepare(0, "auto", () -> true);
            check(src.activeLineIndex() == 2, "failover from dead line 1 lands on line 2 and reports activeLineIndex=2");
            check("3840×2160".equals(src.activeResolution()), "activeResolution reflects switched 4K line");
            p2.releaseOwner();
        } finally {
            deleteTree(dir);
        }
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
        check(IptvDefaults.provinces().size() == 31, "31 mainland provinces supported in geo registry");
        check(IptvDefaults.PROVINCE_SOURCES.size() == 29, "29 provinces in built-in repo-direct ISP registry");
        check(IptvDefaults.builtInProvincePlaylistCount() == 55, "55 playlists in built-in repo-direct ISP registry");
        for (IptvDefaults.SourceSpec spec : IptvDefaults.PUBLIC_SOURCES) {
            check(IptvParser.validateStreamUri(spec.url) != null, "public source valid URI: " + spec.name);
        }
        for (Map<String, List<IptvDefaults.SourceSpec>> isps : IptvDefaults.PROVINCE_SOURCES.values()) {
            for (List<IptvDefaults.SourceSpec> list : isps.values()) {
                for (IptvDefaults.SourceSpec spec : list) {
                    check(IptvParser.validateStreamUri(spec.url) != null, "province source valid URI: " + spec.name);
                    check(spec.url.startsWith(IptvDefaults.REPO_ISP_BASE_URL), "province source points directly to project GitHub repo: " + spec.url);
                }
            }
        }
        check("江苏".equals(IptvDefaults.normalizeProvince("江苏省")), "normalizeProvince strips 省");
        check("北京".equals(IptvDefaults.normalizeProvince("Beijing")), "normalizeProvince matches English alias");
        check("新疆".equals(IptvDefaults.normalizeProvince("新疆维吾尔自治区")), "normalizeProvince strips 自治区");
        check("广东".equals(IptvDefaults.normalizeProvince("广东省")), "normalizeProvince supports Guangdong");
        check("浙江".equals(IptvDefaults.normalizeProvince("Zhejiang Province")), "normalizeProvince strips English Province");
        check("内蒙古".equals(IptvDefaults.normalizeProvince("Inner Mongolia")), "normalizeProvince matches Inner Mongolia");
        check("西藏".equals(IptvDefaults.normalizeProvince("Tibet")), "normalizeProvince matches Tibet");
        check("陕西".equals(IptvDefaults.normalizeProvince("Shaanxi")), "normalizeProvince matches Shaanxi");
        check("".equals(IptvDefaults.normalizeProvince("火星")), "unknown province returns empty");
        check("telecom".equals(IptvDefaults.normalizeIsp("Chinanet")), "normalizeIsp Chinanet->telecom");
        check("unicom".equals(IptvDefaults.normalizeIsp("China Unicom")), "normalizeIsp Unicom->unicom");
        check("mobile".equals(IptvDefaults.normalizeIsp("CMCC")), "normalizeIsp CMCC->mobile");
        check("broadcast".equals(IptvDefaults.normalizeIsp("广东广电网络")), "normalizeIsp 广电->broadcast");
        check("broadcast".equals(IptvDefaults.normalizeIsp("华数有线")), "normalizeIsp 华数->broadcast");
        check("广电".equals(IptvDefaults.ispLabel("broadcast")), "ispLabel broadcast->广电");
        check(IptvDefaults.provinceSourcesFor("江苏", "unicom").size() == 1
            && IptvDefaults.provinceSourcesFor("江苏", "unicom").get(0).url.endsWith("/jiangsu-unicom.m3u"),
            "Jiangsu unicom resolves directly to repo jiangsu-unicom.m3u");
        check(IptvDefaults.provinceSourcesFor("江苏", "other").size() == 3, "Jiangsu other falls back to all 3 repo ISPs");
        check(IptvDefaults.provinceSourcesFor("广东", "mobile").size() == 1
            && IptvDefaults.provinceSourcesFor("广东", "mobile").get(0).url.endsWith("/guangdong-mobile.m3u"),
            "Guangdong mobile resolves directly to repo guangdong-mobile.m3u even without remote registry");

        JSONObject provIsps = IptvDefaults.provinceIspsJson(null);
        check(provIsps.getJSONArray("广东").length() == 3
            && "unicom".equals(provIsps.getJSONArray("广东").getString(0)), "provinceIspsJson exposes Guangdong ISPs");
        check(provIsps.getJSONArray("湖北").length() == 1
            && "mobile".equals(provIsps.getJSONArray("湖北").getString(0)), "provinceIspsJson exposes Hubei mobile");
        check(provIsps.getJSONArray("天津").length() == 0, "provinceIspsJson marks unlisted province empty");

        URI gh = new URI("https://raw.githubusercontent.com/vbskycn/iptv/master/tv/iptv4.m3u");
        List<IptvDefaults.FetchCandidate> cands = IptvDefaults.fetchCandidates(gh, "jsdelivr");
        check(cands.size() == UpdatePolicy.PROXY_HOSTS.length + 4, "github raw expands to fastly + gcore + jsdelivr + proxies + direct");
        check("jsdelivr".equals(cands.get(0).routeKey), "preferred route prioritized first");
        check("https://cdn.jsdelivr.net/gh/vbskycn/iptv@master/tv/iptv4.m3u".equals(cands.get(0).uri.toASCIIString()), "jsDelivr rewrite exact");
        check("direct".equals(cands.get(cands.size() - 1).routeKey), "direct remains final fallback");
        boolean hasFastly = false, hasGcore = false;
        for (IptvDefaults.FetchCandidate c : cands) {
            if ("fastly".equals(c.routeKey) && c.uri.toASCIIString().startsWith("https://fastly.jsdelivr.net/gh/")) hasFastly = true;
            if ("gcore".equals(c.routeKey) && c.uri.toASCIIString().startsWith("https://gcore.jsdelivr.net/gh/")) hasGcore = true;
        }
        check(hasFastly && hasGcore, "fastly and gcore jsDelivr mirrors included");

        URI nonGh = new URI("http://192.168.1.1:4022/live.m3u");
        List<IptvDefaults.FetchCandidate> directOnly = IptvDefaults.fetchCandidates(nonGh, "gh-proxy.com");
        check(directOnly.size() == 1 && "direct".equals(directOnly.get(0).routeKey), "non-GitHub URL stays direct");
    }

    private static void testParallelMirrorRacingAndHtmlGuard() throws Exception {
        // 1. HTML/non-JSON guard catches proxy WAF/parking pages while allowing valid JSON, M3U, and TXT
        boolean rejectedHtmlM3u = false;
        try {
            IptvStore.validateFetchedText(new URI("https://raw.githubusercontent.com/a/b/main/x.m3u"),
                "<!DOCTYPE html><html><body>Just a moment...</body></html>", "text/html");
        } catch (IOException expected) { rejectedHtmlM3u = true; }
        check(rejectedHtmlM3u, "HTML challenge rejected for .m3u mirror response");

        boolean rejectedBadJson = false;
        try {
            IptvStore.validateFetchedText(new URI("https://raw.githubusercontent.com/a/b/main/isp-registry.json"),
                "404: Not Found", "text/plain");
        } catch (IOException expected) { rejectedBadJson = true; }
        check(rejectedBadJson, "non-JSON body rejected for .json mirror response");

        IptvStore.validateFetchedText(new URI("https://raw.githubusercontent.com/a/b/main/x.m3u"),
            "\uFEFF#EXTM3U\n#EXTINF:-1,CCTV-1\nhttp://203.0.113.1/c1.m3u8\n", "text/plain");
        IptvStore.validateFetchedText(new URI("https://raw.githubusercontent.com/a/b/main/x.txt"),
            "CCTV-1,http://203.0.113.1/c1.m3u8\n", "text/html");
        IptvStore.validateFetchedText(new URI("https://raw.githubusercontent.com/a/b/main/isp-registry.json"),
            "{\"schemaVersion\":1}", "application/json");
        check(true, "valid M3U, TXT, and JSON accepted by validateFetchedText");

        // 2. Cold parallel race wins immediately via fast mirror even while first mirror hangs
        URI gh = new URI(IptvDefaults.REPO_ISP_BASE_URL + "guangdong-mobile.m3u");
        try {
            IptvStore.resetPreferredGithubRouteForTest();
            long t0 = System.nanoTime();
            String body = IptvStore.fetchTextWithMirrors(gh, 4_000, 6_000, () -> true, (uri, c, r, deadline, alive) -> {
                String host = uri.getHost();
                if ("fastly.jsdelivr.net".equals(host)) {
                    try { Thread.sleep(3_000L); } catch (InterruptedException ie) { throw new IOException("interrupted"); }
                    return "#EXTM3U\nslow";
                }
                if ("gcore.jsdelivr.net".equals(host)) {
                    throw new IOException("502 bad gateway");
                }
                if ("cdn.jsdelivr.net".equals(host)) {
                    try { Thread.sleep(60L); } catch (InterruptedException ie) { throw new IOException("interrupted"); }
                    return "#EXTM3U\n#EXTINF:-1,CCTV-1\nhttp://203.0.113.1/ok.m3u8\n";
                }
                throw new IOException("down");
            });
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            check(body.contains("CCTV-1"), "parallel mirror race returns winning body");
            check(elapsedMs < 1_200L, "parallel race finishes fast without waiting for hung mirror (" + elapsedMs + "ms)");
            check("jsdelivr".equals(IptvStore.preferredGithubRouteForTest()), "winning route cached as preferredGithubRoute");

            // 3. Warm preferred route completes solo without hitting other mirrors
            AtomicInteger warmCalls = new AtomicInteger(0);
            String warmBody = IptvStore.fetchTextWithMirrors(gh, 4_000, 6_000, () -> true, (uri, c, r, deadline, alive) -> {
                warmCalls.incrementAndGet();
                if ("cdn.jsdelivr.net".equals(uri.getHost())) return "#EXTM3U\nwarm-hit";
                throw new IOException("unexpected mirror: " + uri.getHost());
            });
            check(warmBody.contains("warm-hit") && warmCalls.get() == 1, "warm preferred route wins solo in 1 call");

            // 4. Warm preferred route failing immediately fails over to wave peers and updates preference
            String failoverBody = IptvStore.fetchTextWithMirrors(gh, 4_000, 6_000, () -> true, (uri, c, r, deadline, alive) -> {
                if ("cdn.jsdelivr.net".equals(uri.getHost())) throw new IOException("cdn blip");
                if ("gcore.jsdelivr.net".equals(uri.getHost())) return "#EXTM3U\ngcore-win";
                throw new IOException("down");
            });
            check(failoverBody.contains("gcore-win") && "gcore".equals(IptvStore.preferredGithubRouteForTest()),
                "failed preferred route fails over to wave peer and updates preferredGithubRoute");
        } finally {
            IptvStore.resetPreferredGithubRouteForTest();
        }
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
            check(initial.getJSONObject("autoConfig").getJSONArray("provinces").length() == 31, "default autoConfig exposes 31 provinces");
            check(!initial.getJSONObject("autoConfig").getJSONObject("registryMeta").getBoolean("isRemote"), "fresh store reports non-remote registryMeta");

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
            store.saveGeoOverride("江苏", "unicom", false);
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
                if (u.contains("jiangsu-unicom.m3u")) return m3uProv;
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

    private static void testAutoEngineQualityRanking() {
        long now = System.currentTimeMillis();
        check(IptvAutoEngine.inferHeightHint("http://cdn.example.com/shandong/live.m3u8", null, null, null) == 0,
            "shandong province path is NOT misclassified as SD");
        check(IptvAutoEngine.inferHeightHint("http://cdn.example.com/live/cctv1md.m3u8", "http://gslb/cctv1hd.m3u8", null, null) == 540,
            "final redirected cctv1md URL overrides original cctv1hd hint");
        check(IptvAutoEngine.inferHeightHint("http://cdn.example.com/live/master.m3u8", null, null,
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\nsd.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080\nhd.m3u8\n") == 1080,
            "master playlist RESOLUTION overrides URL text");

        List<IptvAutoEngine.RawCandidate> cands = Arrays.asList(
            new IptvAutoEngine.RawCandidate("CCTV-1", "央视频道", "", "", new IptvParser.Line("http://203.0.113.1/cctv1md.m3u8", "", "", "")),
            new IptvAutoEngine.RawCandidate("CCTV-1", "央视频道", "", "", new IptvParser.Line("http://203.0.113.1/cctv1_plain.m3u8", "", "", "")),
            new IptvAutoEngine.RawCandidate("CCTV-1", "央视频道", "", "", new IptvParser.Line("http://203.0.113.1/cctv1_1080p.m3u8", "", "", "")),
            new IptvAutoEngine.RawCandidate("CCTV-1", "央视频道", "", "", new IptvParser.Line("http://203.0.113.1/cctv1_4k_fast.m3u8", "", "", "")),
            new IptvAutoEngine.RawCandidate("CCTV-1", "央视频道", "", "", new IptvParser.Line("http://203.0.113.1/cctv1_4k_laggy.m3u8", "", "", ""))
        );
        Map<String, IptvAutoEngine.ProbeResult> map = new LinkedHashMap<>();
        map.put("http://203.0.113.1/cctv1md.m3u8", new IptvAutoEngine.ProbeResult(true, 60, false, false, now, 540));
        map.put("http://203.0.113.1/cctv1_plain.m3u8", new IptvAutoEngine.ProbeResult(true, 150, false, false, now, 0));
        map.put("http://203.0.113.1/cctv1_1080p.m3u8", new IptvAutoEngine.ProbeResult(true, 220, false, false, now, 1080));
        map.put("http://203.0.113.1/cctv1_4k_fast.m3u8", new IptvAutoEngine.ProbeResult(true, 300, false, false, now, 2160));
        map.put("http://203.0.113.1/cctv1_4k_laggy.m3u8", new IptvAutoEngine.ProbeResult(true, 3500, false, false, now, 2160));

        IptvParser.Playlist pl = IptvAutoEngine.assembleRankedPlaylist(cands, map, 5);
        List<IptvParser.Line> lines = pl.channels.get(0).lines;
        check(lines.get(0).url.contains("4k_fast") && "4K · 300ms".equals(lines.get(0).label), "healthy 4K ranks #1 with 4K label");
        check(lines.get(1).url.contains("1080p") && "1080P · 220ms".equals(lines.get(1).label), "healthy 1080p ranks #2 with 1080P label");
        check(lines.get(2).url.contains("plain") && "150ms".equals(lines.get(2).label), "unmarked standard stream ranks #3 ahead of SD");
        check(lines.get(3).url.contains("cctv1md") && "标清 · 60ms".equals(lines.get(3).label), "fast SD demoted below HD/unmarked with 标清 label");
        check(lines.get(4).url.contains("4k_laggy"), "laggy >2.5s 4K stream ranks last");
    }

    private static void testAutoEngineDetectionHardening() throws Exception {
        // 1. Non-HLS media payload validation rejects HTML/JSON/XML/0-byte and accepts real TS/FLV/MP4
        byte[] html = "<!doctype html><html><body>Channel Offline</body></html>".getBytes(StandardCharsets.UTF_8);
        check(!IptvAutoEngine.isValidNonHlsMediaPayload(html, html.length, "text/html"), "rejects HTML 200 error page");
        byte[] jsonErr = "{\"code\":403,\"msg\":\"expired\"}".getBytes(StandardCharsets.UTF_8);
        check(!IptvAutoEngine.isValidNonHlsMediaPayload(jsonErr, jsonErr.length, "application/json"), "rejects JSON 200 error");
        check(!IptvAutoEngine.isValidNonHlsMediaPayload(new byte[0], 0, "video/mp2t"), "rejects 0-byte body");

        byte[] ts = new byte[376];
        ts[0] = 0x47; ts[188] = 0x47;
        check(IptvAutoEngine.isValidNonHlsMediaPayload(ts, ts.length, "application/octet-stream"), "accepts MPEG-TS 0x47 sync");
        byte[] flv = new byte[]{'F', 'L', 'V', 0x01, 0x05, 0x00, 0x00, 0x00, 0x09};
        check(IptvAutoEngine.isValidNonHlsMediaPayload(flv, flv.length, "video/x-flv"), "accepts FLV stream header");
        byte[] mp4 = new byte[]{0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'};
        check(IptvAutoEngine.isValidNonHlsMediaPayload(mp4, mp4.length, "video/mp4"), "accepts MP4 ftyp header");

        // 2. Placeholder spam URL detection (>= 5 distinct channels mapped to same placeholder URL)
        String spamM3u = "#EXTM3U\n"
            + "#EXTINF:-1,Ch1\nhttps://cdn.example.com/placeholder.mp4\n"
            + "#EXTINF:-1,Ch2\nhttps://cdn.example.com/placeholder.mp4\n"
            + "#EXTINF:-1,Ch3\nhttps://cdn.example.com/placeholder.mp4\n"
            + "#EXTINF:-1,Ch4\nhttps://cdn.example.com/placeholder.mp4\n"
            + "#EXTINF:-1,Ch5\nhttps://cdn.example.com/placeholder.mp4\n"
            + "#EXTINF:-1,CCTV-1\nhttp://203.0.113.1/cctv1.m3u8\n";
        java.util.Set<String> spam = IptvAutoEngine.detectPlaceholderUrls(IptvParser.parse(spamM3u));
        check(spam.contains("https://cdn.example.com/placeholder.mp4") && !spam.contains("http://203.0.113.1/cctv1.m3u8"),
            "detectPlaceholderUrls flags repeated placeholder URL without touching real streams");

        // 3. Round-robin host interleaving & dead-host circuit breaker
        List<IptvAutoEngine.RawCandidate> clustered = Arrays.asList(
            new IptvAutoEngine.RawCandidate("A1", "G", "", "", new IptvParser.Line("http://dead.test/1", "", "", "")),
            new IptvAutoEngine.RawCandidate("A2", "G", "", "", new IptvParser.Line("http://dead.test/2", "", "", "")),
            new IptvAutoEngine.RawCandidate("B1", "G", "", "", new IptvParser.Line("http://good.test/1", "", "", ""))
        );
        List<IptvAutoEngine.RawCandidate> interleaved = IptvAutoEngine.interleaveByHost(clustered);
        check("dead.test".equals(IptvAutoEngine.hostPortKey(interleaved.get(0).line.url))
            && "good.test".equals(IptvAutoEngine.hostPortKey(interleaved.get(1).line.url)),
            "interleaveByHost spreads hosts round-robin");

        IptvAutoEngine.HostBreaker breaker = new IptvAutoEngine.HostBreaker(3);
        breaker.record("dead.test", false);
        breaker.record("dead.test", false);
        check(!breaker.isTripped("dead.test"), "breaker does not trip before threshold");
        breaker.record("dead.test", false);
        check(breaker.isTripped("dead.test"), "breaker trips after 3 consecutive failures with 0 successes");
        breaker.record("mixed.test", true);
        breaker.record("mixed.test", false);
        breaker.record("mixed.test", false);
        breaker.record("mixed.test", false);
        check(!breaker.isTripped("mixed.test"), "breaker never trips on host with at least 1 success");

        // 4. Domestic geo detection succeeds even when ip-api.com returns overseas location,
        //    and GBK response decoding preserves Chinese province/ISP text from pconline.
        byte[] gbkBytes = "{\"pro\":\"江苏省\",\"addr\":\"江苏省苏州市 电信ADSL\"}".getBytes(java.nio.charset.Charset.forName("GB18030"));
        String decodedGbk = IptvStore.decodeTextBytes(gbkBytes, "text/html; charset=GBK");
        check(decodedGbk.contains("江苏省") && decodedGbk.contains("电信"),
            "decodeTextBytes decodes GBK response bodies cleanly");
        IptvAutoEngine.Fetcher geoFetcherPconline = (uri, c, r, alive) -> {
            String u = uri.toASCIIString();
            if (u.contains("pconline")) return decodedGbk;
            return "{\"status\":\"success\",\"regionName\":\"California\",\"isp\":\"US\"}";
        };
        IptvAutoEngine.GeoInfo geoPc = IptvAutoEngine.detectGeo(geoFetcherPconline, () -> true);
        check(geoPc != null && "江苏".equals(geoPc.province) && "telecom".equals(geoPc.isp),
            "pconline domestic geo API detects real Chinese province/ISP first");
        IptvAutoEngine.Fetcher geoFetcherIpip = (uri, c, r, alive) -> {
            String u = uri.toASCIIString();
            if (u.contains("pconline")) throw new IOException("down");
            if (u.contains("myip.ipip.net")) return "{\"ret\":\"ok\",\"data\":{\"location\":[\"中国\",\"江苏\",\"苏州\",\"\",\"电信\"]}}";
            return "{\"status\":\"success\",\"regionName\":\"California\",\"isp\":\"US\"}";
        };
        IptvAutoEngine.GeoInfo geo = IptvAutoEngine.detectGeo(geoFetcherIpip, () -> true);
        check(geo != null && "江苏".equals(geo.province) && "telecom".equals(geo.isp),
            "fallback ipip domestic geo API detects real Chinese province/ISP behind proxy");

        // 5. Probe cache v2 ignores stale v1 cache files
        File tmpCache = Files.createTempFile("iptv-cache-v1", ".json").toFile();
        try {
            long now = System.currentTimeMillis();
            String v1Json = "{\"updatedAt\":" + now + ",\"entries\":{\"http://203.0.113.1/old.m3u8\":{\"ok\":true,\"ms\":50,\"u\":false,\"at\":" + now + "}}}";
            Files.write(tmpCache.toPath(), v1Json.getBytes(StandardCharsets.UTF_8));
            check(IptvAutoEngine.loadProbeCache(tmpCache, now).isEmpty(), "old v1 probe cache invalidated on v2 upgrade");
            Map<String, IptvAutoEngine.ProbeResult> fresh = new LinkedHashMap<>();
            fresh.put("http://203.0.113.1/new.m3u8", new IptvAutoEngine.ProbeResult(true, 80, false, false, now, 1080));
            IptvAutoEngine.saveProbeCache(tmpCache, fresh, now);
            Map<String, IptvAutoEngine.ProbeResult> reloaded = IptvAutoEngine.loadProbeCache(tmpCache, now);
            check(reloaded.size() == 1 && reloaded.get("http://203.0.113.1/new.m3u8").ok, "v2 probe cache persists and reloads");
        } finally {
            tmpCache.delete();
        }

        // 6. Dead timed-out ProbeResult is NOT marked usable
        check(!new IptvAutoEngine.ProbeResult(false, 4000, true, false, System.currentTimeMillis()).isUsable(),
            "unknown/unverified line is not treated as usable");

        // 7. Equivalent channel variants unify into multi-line auto-failover while keeping 4K/+ distinct
        check(IptvAutoEngine.normalizeChannelNameKey("CCTV1").equals(IptvAutoEngine.normalizeChannelNameKey("CCTV-1高清")),
            "CCTV1 merges with CCTV-1高清");
        check(IptvAutoEngine.normalizeChannelNameKey("CCTV5+HD").equals(IptvAutoEngine.normalizeChannelNameKey("CCTV5+高清")),
            "CCTV5+HD merges with CCTV5+高清");
        check(!IptvAutoEngine.normalizeChannelNameKey("CCTV5+").equals(IptvAutoEngine.normalizeChannelNameKey("CCTV5")),
            "CCTV5+ stays distinct from CCTV5");
        check(IptvAutoEngine.normalizeChannelNameKey("湖南卫视").equals(IptvAutoEngine.normalizeChannelNameKey("湖南卫视高清")),
            "湖南卫视 merges with 湖南卫视高清");
        check(!IptvAutoEngine.normalizeChannelNameKey("江苏卫视4K").equals(IptvAutoEngine.normalizeChannelNameKey("江苏卫视")),
            "4K channel stays distinct from HD channel");
        check(!IptvAutoEngine.normalizeChannelNameKey("CCTV4K").equals(IptvAutoEngine.normalizeChannelNameKey("CCTV4")),
            "CCTV4K stays distinct from CCTV4");
    }

    private static void testRemoteIspRegistryAndMulticastFilter() throws Exception {
        // 1. Multicast & LAN udpxy filter for auto-scraped online sources
        check(IptvAutoEngine.isUnsupportedAutoRelayOrMulticastUrl("http://110.252.211.133:4022/rtp/239.253.92.83:8012"),
            "public udpxy /rtp/239.x blocked in auto-scrape");
        check(IptvAutoEngine.isUnsupportedAutoRelayOrMulticastUrl("http://192.168.1.1:4022/udp/239.0.0.1:5000"),
            "LAN udpxy /udp/239.x blocked in auto-scrape");
        check(IptvAutoEngine.isUnsupportedAutoRelayOrMulticastUrl("http://10.255.128.136/PLTV/88888888/224/3221226293/index.m3u8"),
            "VLAN 10.x private IP blocked in auto-scrape");
        check(!IptvAutoEngine.isUnsupportedAutoRelayOrMulticastUrl("http://111.26.225.22/PLTV/2/224/3221225724/index.m3u8"),
            "public PLTV /224/ unicast allowed");
        check(!IptvAutoEngine.isUnsupportedAutoRelayOrMulticastUrl("http://[2409:8087:1e03:21::2]:6060/cms001/index.m3u8"),
            "public IPv6 HLS unicast allowed");

        // 2. Parse actual generated iptv/isp-registry.json if present on disk
        File repoRegistry = new File("iptv/isp-registry.json");
        if (repoRegistry.isFile()) {
            String realJson = new String(Files.readAllBytes(repoRegistry.toPath()), StandardCharsets.UTF_8);
            IptvDefaults.RemoteRegistry realReg = IptvDefaults.parseRemoteRegistry(realJson);
            check(realReg != null && realReg.provinceCount >= 25, "repo iptv/isp-registry.json parses >=25 provinces");
            List<IptvDefaults.SourceSpec> gdMob = IptvDefaults.provinceSourcesFor("广东省", "中国移动", realReg);
            check(gdMob.size() == 1 && gdMob.get(0).url.endsWith("/iptv/isp/guangdong-mobile.m3u"),
                "remote registry resolves Guangdong mobile exact playlist");
            List<IptvDefaults.SourceSpec> gdTelFallback = IptvDefaults.provinceSourcesFor("广东", "电信", realReg);
            check(gdTelFallback.size() >= 2, "remote registry falls back to same-province other ISPs when exact ISP absent");
        }

        // 3. End-to-end IptvAutoEngine with dynamic remote registry + 12h cache + multicast stripping + provincial-only isolation
        File dir = Files.createTempDirectory("iptv-remote-reg-test").toFile();
        try {
            IptvStore store = new IptvStore(dir);
            // Seed built-in starter public subscription AND one user custom subscription to verify
            // provincial IPTV prunes built-in public clutter while preserving user custom imports.
            store.seedStarterDefault(true, (uri, c, r, alive) ->
                "#EXTM3U\n#EXTINF:-1 group-title=\"公开源\",公开台\nhttp://203.0.113.40/starter.m3u8\n");
            store.addText("我的自建源", "#EXTM3U\n#EXTINF:-1 group-title=\"自建\",自建台\nhttp://203.0.113.41/custom.m3u8\n", "text");
            check(store.getState().getJSONArray("subscriptions").length() == 2, "starter + custom subscriptions present before province mode");

            store.saveGeoOverride("广东省", "广电");
            String[] geoSaved = store.getGeoOverride();
            check(geoSaved != null && "广东".equals(geoSaved[0]) && "broadcast".equals(geoSaved[1]),
                "broadcast ISP override persists cleanly");
            check(store.isProvinceOnly(), "manual provincial IPTV defaults to provinceOnly=true");

            store.saveAutoSources(new JSONArray()
                .put(new JSONObject().put("name", "Pub").put("url", "http://203.0.113.50/pub.m3u")));

            String mockRegistryJson = "{"
                + "\"schemaVersion\":1,"
                + "\"updatedAt\":\"2026-12-01T12:00:00Z\","
                + "\"stats\":{\"provinceCount\":1,\"playlistCount\":2,\"totalStreams\":200},"
                + "\"provinces\":[{\"code\":\"guangdong\",\"name\":\"广东\",\"isps\":{"
                + "\"broadcast\":[{\"name\":\"广东广电单播\",\"url\":\"https://raw.githubusercontent.com/skydeadpeng/hongguo-android-cast/main/iptv/isp/guangdong-broadcast.m3u\",\"streamCount\":100}],"
                + "\"mobile\":[{\"name\":\"广东移动单播\",\"url\":\"http://127.0.0.1/evil.m3u\",\"streamCount\":100}]"
                + "}}]}";

            String gdBroadcastM3u = "#EXTM3U\n"
                + "#EXTINF:-1 group-title=\"老白TV赞助：免费！请勿相信各类广告\",广告提示\nhttp://203.0.113.60/ad.m3u8\n"
                + "#EXTINF:-1 group-title=\"广东频道\",广东珠江\nhttp://203.0.113.60/gd_zj_sd_480p.m3u8\n"
                + "#EXTINF:-1 group-title=\"广东频道\",广东珠江\nhttp://203.0.113.60/gd_zj_1080p.m3u8\n"
                + "#EXTINF:-1 group-title=\"组播过滤\",伪装单播组播台\nhttp://110.252.211.133:4022/rtp/239.253.92.83:8012\n";
            String pubM3u = "#EXTM3U\n#EXTINF:-1 group-title=\"央视频道\",CCTV-1\nhttp://203.0.113.60/c1.m3u8\n";

            AtomicInteger regFetches = new AtomicInteger(0);
            AtomicInteger pubFetches = new AtomicInteger(0);
            IptvAutoEngine.Fetcher fetcher = (uri, c, r, alive) -> {
                String u = uri.toASCIIString();
                if (u.contains("isp-registry.json")) {
                    regFetches.incrementAndGet();
                    return mockRegistryJson;
                }
                if (u.contains("guangdong-broadcast.m3u")) return gdBroadcastM3u;
                if (u.contains("/pub.m3u")) { pubFetches.incrementAndGet(); return pubM3u; }
                throw new IOException("unexpected url: " + u);
            };
            IptvAutoEngine.Prober prober = (line, t, alive) ->
                new IptvAutoEngine.ProbeResult(true, 80, false, false, System.currentTimeMillis(), 1080);

            // 3a. Instant direct provincial load: skips probing, skips public sources, drops ad/multicast,
            //     ranks 1080P before 480P, prunes built-in starter public source, preserves user custom sub.
            JSONObject directState = store.loadProvinceDirect("广东省", "广电", fetcher, false);
            check(pubFetches.get() == 0, "loadProvinceDirect never fetches public sources");
            check(directState.getJSONArray("channels").length() == 1, "direct provincial load strips ad notice and multicast");
            check(IptvDefaults.AUTO_SOURCE_ID.equals(directState.getString("activeSourceId")), "direct provincial load activates fixed slot");
            JSONArray subsAfterDirect = directState.getJSONArray("subscriptions");
            check(subsAfterDirect.length() == 2, "built-in starter pruned while user custom subscription preserved");
            boolean hasStarter = false, hasCustom = false, hasProvinceSub = false;
            for (int i = 0; i < subsAfterDirect.length(); i++) {
                JSONObject s = subsAfterDirect.getJSONObject(i);
                if (IptvDefaults.STARTER_SOURCE_ID.equals(s.getString("id"))) hasStarter = true;
                if ("我的自建源".equals(s.getString("name"))) hasCustom = true;
                if (IptvDefaults.AUTO_SOURCE_ID.equals(s.getString("id"))
                        && "广东广电 IPTV".equals(s.getString("name"))
                        && "province".equals(s.getString("kind"))) hasProvinceSub = true;
            }
            check(!hasStarter && hasCustom && hasProvinceSub, "starter removed, custom kept, provincial sub named cleanly");
            IptvStore.Catalog directCat = store.loadCatalog(IptvDefaults.AUTO_SOURCE_ID);
            check(directCat.channels.size() == 1 && directCat.channels.get(0).lines.size() == 2
                && directCat.channels.get(0).lines.get(0).url.contains("1080p"),
                "direct provincial load aggregates lines and prefers 1080P over 480P");

            // 3b. Smart probe with provinceOnly=true (default) still skips public sources completely
            IptvAutoEngine engine = new IptvAutoEngine(store, fetcher, prober);
            IptvAutoEngine.RunResult rOnly = engine.runSync(new AtomicBoolean(true), false);
            check(rOnly.succeeded && rOnly.channelCount == 1 && pubFetches.get() == 0,
                "provinceOnly=true smart probe uses ONLY provincial IPTV and never fetches public sources");
            check(regFetches.get() == 1, "12h remote registry cache reused after direct load");

            // 3c. Opting out of provinceOnly (provinceOnly=false) merges provincial + public sources
            store.saveGeoOverride("广东省", "广电", false);
            check(!store.isProvinceOnly(), "provinceOnly=false persisted");
            IptvAutoEngine.RunResult rMerged = engine.runSync(new AtomicBoolean(true), false);
            check(rMerged.succeeded && rMerged.channelCount == 2 && pubFetches.get() == 1,
                "provinceOnly=false merges Guangdong broadcast + public, drops ad notice and multicast line");
            check(regFetches.get() == 1, "12h remote registry cache skips re-fetching isp-registry.json");

            JSONObject state = store.getState();
            JSONObject meta = state.getJSONObject("autoConfig").getJSONObject("registryMeta");
            check(meta.getBoolean("isRemote") && meta.getInt("provinceCount") == 1, "state exposes cached remote registryMeta");
            IptvDefaults.RemoteRegistry cachedReg = store.loadCachedRemoteRegistry().registry;
            check(IptvDefaults.provinceSourcesFor("广东", "mobile", cachedReg).size() == 1
                && IptvDefaults.provinceSourcesFor("广东", "mobile", cachedReg).get(0).url.contains("guangdong-broadcast.m3u"),
                "loopback URL in remote registry rejected safely");

            // 3d. Forced run refreshes remote registry
            IptvAutoEngine.RunResult r3 = engine.runSync(new AtomicBoolean(true), true);
            check(r3.succeeded && regFetches.get() == 2, "forceReprobe refreshes remote isp-registry.json");
        } finally {
            deleteTree(dir);
        }
    }

    private static void testManualChannelHideRestoreAndRefreshPersistence() throws Exception {
        File dir = Files.createTempDirectory("iptv-hide-test").toFile();
        try {
            IptvStore store = new IptvStore(dir);
            String m3u = "#EXTM3U\n"
                + "#EXTINF:-1 group-title=\"央视\",CCTV-1\nhttp://live.example.com/c1.m3u8\n"
                + "#EXTINF:-1 group-title=\"央视\",CCTV-17\nhttp://live.example.com/c17.m3u8\n"
                + "#EXTINF:-1 group-title=\"购物\",快乐购\nhttp://live.example.com/shop1.m3u8\n"
                + "#EXTINF:-1 group-title=\"购物\",家有购物\nhttp://live.example.com/shop2.m3u8\n"
                + "#EXTINF:-1 group-title=\"卫视\",湖南卫视\nhttp://live.example.com/hunan.m3u8\n";
            JSONObject initial = store.addText("测试源", m3u, "text");
            String srcId = initial.getString("activeSourceId");
            check(initial.getJSONArray("channels").length() == 5, "initial 5 channels");
            check(initial.getJSONArray("groups").length() == 3, "initial 3 groups");
            check(initial.getInt("hiddenCount") == 0, "initial hiddenCount is 0");

            IptvStore.Catalog rawCat = store.loadCatalog(srcId);
            IptvStore.ChannelRecord c17 = null;
            IptvStore.ChannelRecord c1 = null;
            for (IptvStore.ChannelRecord ch : rawCat.channels) {
                if ("CCTV-17".equals(ch.name)) c17 = ch;
                if ("CCTV-1".equals(ch.name)) c1 = ch;
            }
            check(c17 != null && c1 != null, "found CCTV-1 and CCTV-17");

            // Watch CCTV-17 so it becomes lastWatched and in recent
            store.recordWatch(srcId, c17, 0);
            JSONObject watched = store.getState();
            check(watched.optJSONObject("lastWatched") != null
                && c17.id.equals(watched.getJSONObject("lastWatched").getString("channelId")), "CCTV-17 recorded as lastWatched");

            // 1. Hide single channel CCTV-17
            JSONObject afterOne = store.hideChannels(srcId, Collections.singletonList(c17.id), "");
            check(afterOne.getJSONArray("channels").length() == 4, "4 visible channels after hiding CCTV-17");
            check(afterOne.getInt("hiddenCount") == 1, "hiddenCount is 1");
            check(afterOne.getJSONArray("hiddenChannels").length() == 1
                && "CCTV-17".equals(afterOne.getJSONArray("hiddenChannels").getJSONObject(0).getString("name")),
                "hiddenChannels lists CCTV-17");
            check(afterOne.isNull("lastWatched"), "hiding lastWatched channel clears lastWatched");
            check(afterOne.getJSONArray("recent").length() == 0, "hiding channel prunes recent");
            check(store.findChannel(srcId, c17.id) == null, "findChannel does not return hidden channel");
            check(store.loadCatalog(srcId).channels.size() == 4, "loadCatalog excludes hidden channel");
            JSONObject subMeta = afterOne.getJSONArray("subscriptions").getJSONObject(0);
            check(subMeta.getInt("channelCount") == 4 && subMeta.getInt("hiddenCount") == 1, "subscription meta counts updated");

            // 2. Hide entire 购物 group
            JSONObject afterGroup = store.hideChannels(srcId, Collections.emptyList(), "购物");
            check(afterGroup.getJSONArray("channels").length() == 2, "2 visible channels after hiding 购物 group");
            check(afterGroup.getJSONArray("groups").length() == 2, "empty 购物 group dropped from visible groups");
            check(afterGroup.getInt("hiddenCount") == 3, "hiddenCount is 3 (CCTV-17 + 2 shopping)");

            // 3. Reload store from disk and verify persistence
            IptvStore reloaded = new IptvStore(dir);
            JSONObject reloadedState = reloaded.getState();
            check(reloadedState.getJSONArray("channels").length() == 2, "reloaded store keeps 2 visible channels");
            check(reloadedState.getInt("hiddenCount") == 3, "reloaded store keeps hiddenCount=3");

            // 4. Restore single channel CCTV-17
            JSONObject afterRestoreOne = reloaded.restoreChannels(srcId, Collections.singletonList(c17.id), false);
            check(afterRestoreOne.getJSONArray("channels").length() == 3, "3 visible channels after restoring CCTV-17");
            check(afterRestoreOne.getInt("hiddenCount") == 2, "hiddenCount is 2 after restoring CCTV-17");
            check(reloaded.findChannel(srcId, c17.id) != null, "restored CCTV-17 playable via findChannel");

            // 5. Hide all remaining channels -> 0 visible, restoreAll recovers all 5
            List<String> allIds = new ArrayList<>();
            for (IptvStore.ChannelRecord ch : reloaded.loadCatalog(srcId).channels) allIds.add(ch.id);
            JSONObject afterAllHidden = reloaded.hideChannels(srcId, allIds, "");
            check(afterAllHidden.getJSONArray("channels").length() == 0, "all channels hidden leaves 0 visible");
            check(afterAllHidden.getInt("hiddenCount") == 5, "hiddenCount is 5 when all hidden");
            JSONObject afterRestoreAll = reloaded.restoreChannels(srcId, Collections.emptyList(), true);
            check(afterRestoreAll.getJSONArray("channels").length() == 5, "restoreAll recovers all 5 channels");
            check(afterRestoreAll.getJSONArray("groups").length() == 3, "restoreAll recovers all 3 groups");
            check(afterRestoreAll.getInt("hiddenCount") == 0, "restoreAll resets hiddenCount to 0");

            // 6. Auto/provincial subscription keeps hidden channels across re-fetch/saveAutoSubscription
            IptvParser.Playlist autoPl = IptvParser.parse(m3u);
            reloaded.saveAutoSubscription(autoPl, "初次加载", "测试省 IPTV", "province", false, "广东省", "telecom");
            reloaded.hideChannels(IptvDefaults.AUTO_SOURCE_ID, Collections.emptyList(), "购物");
            check(reloaded.loadCatalog(IptvDefaults.AUTO_SOURCE_ID).channels.size() == 3, "auto source has 3 visible after hiding 购物");
            // Simulate refresh / re-load of same provincial source
            JSONObject afterRefresh = reloaded.saveAutoSubscription(autoPl, "重新加载", "测试省 IPTV", "province", false, "广东省", "telecom");
            check(afterRefresh.getJSONArray("channels").length() == 3, "hidden channels persist across provincial reload");
            check(afterRefresh.getInt("hiddenCount") == 2, "hiddenCount=2 preserved across reload");
            check(afterRefresh.getJSONArray("groups").length() == 2, "购物 group stays hidden across reload");
        } finally {
            deleteTree(dir);
        }
    }

    private static void testPreferredLineMemoryBackupAndSleepTimer() throws Exception {
        File dir = Files.createTempDirectory("iptv-line-backup").toFile();
        File restoreDir = Files.createTempDirectory("iptv-line-restore").toFile();
        try {
            IptvStore store = new IptvStore(dir);
            String m3u = "#EXTM3U\n"
                + "#EXTINF:-1 group-title=\"央视\",CCTV-1\n"
                + "https://live.example.com/cctv1-a.m3u8\n"
                + "#EXTINF:-1 group-title=\"央视\",CCTV-1\n"
                + "https://live.example.com/cctv1-b.m3u8\n"
                + "#EXTINF:-1 group-title=\"卫视\",湖南卫视\n"
                + "https://live.example.com/hunan.m3u8\n";
            JSONObject st = store.addText("测试源", m3u, "text");
            String sid = st.getString("activeSourceId");
            IptvStore.Catalog cat = store.loadCatalog(sid);
            IptvStore.ChannelRecord cctv1 = cat.channels.get(0);
            check(store.preferredLineIndex(sid, cctv1) == 0, "default preferredLineIndex is 0");
            store.recordWatch(sid, cctv1, 1);
            check(store.preferredLineIndex(sid, cctv1) == 1, "preferredLineIndex restores last working line 1");
            // Switch lastWatched to another channel and verify cctv1 still resolves from recent[]
            store.recordWatch(sid, cat.channels.get(1), 0);
            check(store.preferredLineIndex(sid, cctv1) == 1, "preferredLineIndex restores line from recent history");

            // Export & restore non-secret IPTV backup
            store.toggleFavorite("CCTV-1");
            store.saveGeoOverride("广东", "telecom", true);
            store.hideChannels(sid, Collections.singletonList(cat.channels.get(1).id), "");
            JSONObject backup = store.exportBackup();
            check(backup.getJSONArray("favorites").length() == 1, "backup exports IPTV favorites");
            check("广东".equals(backup.getJSONObject("autoConfig").getString("geoProvince")), "backup exports geoProvince");
            check(backup.getJSONObject("hiddenBySource").getJSONArray(sid).length() == 1, "backup exports hidden channels");

            IptvStore fresh = new IptvStore(restoreDir);
            String summary = fresh.importBackup(backup);
            check(summary.contains("+1收藏"), "importBackup reports restored favorite count");
            check(fresh.isFavorite("CCTV-1"), "importBackup restores favorite channel");
            check("广东".equals(fresh.getState().getJSONObject("autoConfig").getString("geoProvince")), "importBackup restores geo override");

            // PlayerSleepTimer pure state machine
            PlayerSleepTimer timer = new PlayerSleepTimer();
            check(!timer.isActive() && "定时".equals(timer.buttonLabel(1000L)), "sleep timer default off");
            String msg15 = timer.applyMenuSelection(1, true, 1000L);
            check(msg15.contains("15 分钟") && timer.isActive(), "sleep timer 15m armed");
            check("定时:15分".equals(timer.buttonLabel(1000L)), "sleep timer label shows 15m");
            check(!timer.consumeIfExpired(1000L + 14 * 60_000L), "sleep timer not expired at 14m");
            check(timer.consumeIfExpired(1000L + 15 * 60_000L), "sleep timer expires cleanly at 15m");
            check(!timer.consumeIfExpired(1000L + 16 * 60_000L), "sleep timer expiry fires once");

            String msgEnd = timer.applyMenuSelection(4, true, 2000L);
            check(msgEnd.contains("播完当前集") && timer.isEndOfEpisode(), "sleep timer end-of-episode armed");
            check("定时:本集".equals(timer.buttonLabel(2000L)), "sleep timer end-of-episode label");
            check(timer.consumeEndOfEpisode() && !timer.isActive(), "end-of-episode consumes once and resets");
        } finally {
            deleteTree(dir);
            deleteTree(restoreDir);
        }
    }

    private static void testEpgEngineAndPersistence() throws Exception {
        // 1. M3U header url-tvg / x-tvg-url extraction and tvg-id preservation
        String m3uWithEpg = "#EXTM3U url-tvg=\"https://epg.example.com/guide.xml.gz\"\n"
            + "#EXTINF:-1 tvg-id=\"CCTV-1\" group-title=\"央视\",CCTV-1 综合 HD\n"
            + "http://203.0.113.20/cctv1.m3u8\n";
        IptvParser.Playlist pl1 = IptvParser.parse(m3uWithEpg);
        check("https://epg.example.com/guide.xml.gz".equals(pl1.epgUrl), "M3U url-tvg parsed into Playlist.epgUrl");
        check("CCTV-1".equals(pl1.channels.get(0).tvgId), "M3U tvg-id preserved on channel");

        String m3uXTvg = "#EXTM3U x-tvg-url=\"https://epg.example.com/x.xml\"\n"
            + "#EXTINF:-1,湖南卫视\nhttp://203.0.113.20/hunan.m3u8\n";
        check("https://epg.example.com/x.xml".equals(IptvParser.parse(m3uXTvg).epgUrl), "M3U x-tvg-url parsed");

        // 2. Fuzzy channel name normalization & DIYP query name / URL formatting
        check("cctv1".equals(IptvEpgEngine.normalizeChannelKey("CCTV-1 综合 HD")), "normalize CCTV-1 综合 HD -> cctv1");
        check("cctv5+".equals(IptvEpgEngine.normalizeChannelKey("CCTV-5+ 体育赛事 [4K]")), "normalize CCTV-5+ -> cctv5+");
        check("cctv13".equals(IptvEpgEngine.normalizeChannelKey("CCTV-013 新闻 超高清")), "normalize leading-zero CCTV13");
        check("湖南卫视".equals(IptvEpgEngine.normalizeChannelKey("湖南卫视 (高清) 1080P")), "normalize 湖南卫视");
        check("CCTV1".equals(IptvEpgEngine.diypQueryName("CCTV-1 综合 HD")), "diypQueryName CCTV1");
        check("CCTV5+".equals(IptvEpgEngine.diypQueryName("CCTV-5+ 体育")), "diypQueryName CCTV5+");
        check(IptvEpgEngine.looksXmltvUrl("https://epg.example.com/e.xml.gz?v=1"), "looksXmltvUrl recognizes .xml.gz");
        check(!IptvEpgEngine.looksXmltvUrl("https://diyp.112114.xyz/"), "looksXmltvUrl rejects DIYP base");
        check(IptvEpgEngine.buildDiypUrl("https://epg.example.com/api", "CCTV1", "2026-12-04")
            .equals("https://epg.example.com/api?ch=CCTV1&date=2026-12-04"), "buildDiypUrl appends query");
        check(IptvEpgEngine.buildDiypUrl("https://epg.example.com/{ch}/{date}.json", "CCTV1", "2026-12-04")
            .equals("https://epg.example.com/CCTV1/2026-12-04.json"), "buildDiypUrl expands placeholders");

        // 3. DIYP JSON parsing (including midnight rollover) + snapshot + progress + compact summary
        String diypJson = "{\"date\":\"2026-12-04\",\"epg_data\":["
            + "{\"start\":\"19:00\",\"end\":\"19:30\",\"title\":\"新闻联播\"},"
            + "{\"start\":\"19:30\",\"end\":\"20:00\",\"title\":\"焦点访谈\"},"
            + "{\"start\":\"23:30\",\"end\":\"00:30\",\"title\":\"午夜剧场\"}"
            + "]}";
        List<IptvEpgEngine.Programme> diyp = IptvEpgEngine.parseDiypJson(diypJson, "2026-12-04", null);
        check(diyp.size() == 3, "parseDiypJson parsed 3 programmes");
        check(diyp.get(2).endMs > diyp.get(2).startMs && (diyp.get(2).endMs - diyp.get(2).startMs) == 3600_000L,
            "parseDiypJson handles midnight rollover cleanly");
        long nowAt1915 = diyp.get(0).startMs + 15 * 60_000L;
        IptvEpgEngine.EpgSnapshot snap = IptvEpgEngine.buildSnapshot("CCTV-1 综合", diyp, nowAt1915);
        check(snap != null && snap.current != null && "新闻联播".equals(snap.current.title), "snapshot current programme matches");
        check(snap.next != null && "焦点访谈".equals(snap.next.title), "snapshot next programme matches");
        check(snap.progressPercent(nowAt1915) == 50, "progressPercent computes 50%");
        String compact = snap.compactSummary(nowAt1915);
        check(compact.contains("正在播出：新闻联播 (50%)") && compact.contains("下个：焦点访谈"), "compactSummary formatted properly");

        // 4. XMLTV plain XML & GZIP parsing with channel alias lookup and time-window filtering
        String xmltv = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<tv>"
            + "<channel id=\"ch_cctv1\"><display-name>CCTV-1 综合</display-name><display-name>CCTV1</display-name></channel>"
            + "<programme start=\"20261204190000 +0800\" stop=\"20261204193000 +0800\" channel=\"ch_cctv1\"><title>新闻联播 &amp; 专题</title></programme>"
            + "<programme start=\"20261204193000 +0800\" stop=\"20261204200000 +0800\" channel=\"ch_cctv1\"><title>天气预报</title></programme>"
            + "<programme start=\"20200101080000 +0800\" stop=\"20200101090000 +0800\" channel=\"ch_cctv1\"><title>过期旧节目</title></programme>"
            + "</tv>";
        long winStart = IptvEpgEngine.parseXmltvTime("20261204000000 +0800");
        long winEnd = IptvEpgEngine.parseXmltvTime("20261205020000 +0800");
        Map<String, List<IptvEpgEngine.Programme>> plainMap = IptvEpgEngine.parseXmltv(
            new ByteArrayInputStream(xmltv.getBytes(StandardCharsets.UTF_8)), winStart, winEnd);
        check(plainMap.containsKey("cctv1") && plainMap.get("cctv1").size() == 2,
            "XMLTV plain parses 2 in-window programmes and drops out-of-window programme");
        check("新闻联播 & 专题".equals(plainMap.get("cctv1").get(0).title), "XMLTV unescapes XML entities");

        ByteArrayOutputStream gzBuf = new ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(gzBuf)) {
            gz.write(xmltv.getBytes(StandardCharsets.UTF_8));
        }
        Map<String, List<IptvEpgEngine.Programme>> gzMap = IptvEpgEngine.parseXmltv(
            new ByteArrayInputStream(gzBuf.toByteArray()), winStart, winEnd);
        check(gzMap.containsKey("cctv1") && gzMap.get("cctv1").size() == 2,
            "XMLTV auto-detects and decompresses GZIP stream");

        // 5. IptvStore EPG config persistence, template validation, SSRF rejection, and backup/restore
        File dir = Files.createTempDirectory("iptv-epg-store").toFile();
        File restoreDir = Files.createTempDirectory("iptv-epg-restore").toFile();
        try {
            IptvStore store = new IptvStore(dir);
            JSONObject imported = store.addText("带EPG源", m3uWithEpg, "paste");
            String sid = imported.getString("activeSourceId");
            check("https://epg.example.com/guide.xml.gz".equals(store.subscriptionEpgUrl(sid)),
                "store saves per-subscription epgUrl");
            check(store.epgEnabled() && store.customEpgUrl().isEmpty(), "EPG enabled by default with empty custom URL");

            boolean rejectedLoopback = false;
            try { store.saveEpgConfig(true, "http://127.0.0.1:8080/epg.xml"); }
            catch (IOException expected) { rejectedLoopback = true; }
            check(rejectedLoopback, "saveEpgConfig blocks loopback EPG URL");

            JSONObject saved = store.saveEpgConfig(true, "https://epg.example.com/diyp?ch={name}&date={date}");
            check(saved.getBoolean("epgEnabled") && saved.getString("epgUrl").contains("{name}"),
                "saveEpgConfig persists DIYP template URL");

            JSONObject backup = store.exportBackup();
            check(backup.getString("epgUrl").contains("{name}"), "exportBackup includes epgUrl");

            IptvStore restored = new IptvStore(restoreDir);
            restored.importBackup(backup);
            check(restored.epgEnabled() && restored.customEpgUrl().contains("{name}"),
                "importBackup restores epgEnabled and epgUrl");
        } finally {
            deleteTree(dir);
            deleteTree(restoreDir);
        }
    }

    private static void testCatchupAndAutoPlayPrefs() throws Exception {
        String m3u = "#EXTM3U\n"
            + "#EXTINF:-1 tvg-id=\"cctv1\" group-title=\"央视\" catchup=\"append\" catchup-source=\"?playseek=${(b)yyyyMMddHHmmss}-${(e)yyyyMMddHHmmss}\" catchup-days=\"5\",CCTV-1\n"
            + "http://203.0.113.10/live/cctv1.m3u8?token=abc\n"
            + "#EXTINF:-1 group-title=\"卫视\" catchup=\"default\" catchup-source=\"https://vod.example.com/shift/{utc}/{utcend}/{Y}{m}{d}.m3u8\",湖南卫视\n"
            + "http://203.0.113.10/live/hn.m3u8\n"
            + "#EXTINF:-1 group-title=\"安全\" catchup=\"default\" catchup-source=\"javascript:alert(1)\",非法源\n"
            + "http://203.0.113.10/live/bad.m3u8\n";
        IptvParser.Playlist pl = IptvParser.parse(m3u);
        check(pl.channels.size() == 3, "catchup M3U parses 3 channels");
        IptvParser.Channel c0 = pl.channels.get(0);
        check("append".equals(c0.catchup) && c0.catchupSource.contains("playseek=") && c0.catchupDays == 5,
            "parser extracts catchup, catchup-source, catchup-days");
        IptvParser.Channel c1 = pl.channels.get(1);
        check("default".equals(c1.catchup) && c1.catchupDays == 7,
            "parser defaults catchup-days to 7 when catchup enabled");
        IptvParser.Channel c2 = pl.channels.get(2);
        check(c2.catchupSource.isEmpty(), "parser strips dangerous javascript: catchup-source");

        long startMs = IptvEpgEngine.parseXmltvTime("20261204190000 +0800");
        long endMs = IptvEpgEngine.parseXmltvTime("20261204193000 +0800");
        long nowAfter = IptvEpgEngine.parseXmltvTime("20261204200000 +0800");
        long nowDuring = IptvEpgEngine.parseXmltvTime("20261204191500 +0800");
        long nowTooLate = startMs + 6L * 86_400_000L;
        IptvEpgEngine.Programme prog = new IptvEpgEngine.Programme("新闻联播", startMs, endMs);

        IptvStore.ChannelRecord rec0 = new IptvStore.ChannelRecord(c0.id, c0.name, c0.group, c0.logo, c0.tvgId, c0.lines, c0.catchup, c0.catchupSource, c0.catchupDays);
        check(IptvEpgEngine.canCatchup(rec0, prog, nowAfter), "canCatchup allows finished programme within 5 days");
        check(!IptvEpgEngine.canCatchup(rec0, prog, nowDuring), "canCatchup rejects currently airing programme");
        check(!IptvEpgEngine.canCatchup(rec0, prog, nowTooLate), "canCatchup rejects programme older than catchup-days");

        String url0 = IptvEpgEngine.buildCatchupUrl(c0.lines.get(0), c0.catchup, c0.catchupSource, prog, nowAfter);
        check("http://203.0.113.10/live/cctv1.m3u8?token=abc&playseek=20261204190000-20261204193000".equals(url0),
            "append catchup normalizes ? to & when live URL already has query");

        String url1 = IptvEpgEngine.buildCatchupUrl(c1.lines.get(0), c1.catchup, c1.catchupSource, prog, nowAfter);
        check(url1 != null && url1.equals("https://vod.example.com/shift/" + (startMs / 1000L) + "/" + (endMs / 1000L) + "/20261204.m3u8"),
            "default absolute catchup expands {utc}, {utcend}, {Y}{m}{d}");

        String urlFallback = IptvEpgEngine.buildCatchupUrl(c1.lines.get(0), "default", "", prog, nowAfter);
        check("http://203.0.113.10/live/hn.m3u8?playseek=20261204190000-20261204193000".equals(urlFallback),
            "default catchup without source falls back to ?playseek=...");

        String ssrfBlocked = IptvEpgEngine.buildCatchupUrl(c1.lines.get(0), "default", "http://127.0.0.1:9978/shift/{utc}", prog, nowAfter);
        check(ssrfBlocked == null, "buildCatchupUrl blocks loopback SSRF");

        File dir = Files.createTempDirectory("iptv-catchup-store").toFile();
        File restoreDir = Files.createTempDirectory("iptv-catchup-restore").toFile();
        try {
            IptvStore store = new IptvStore(dir);
            JSONObject st = store.addText("回看源", m3u, "text");
            check(!st.getBoolean("autoPlayLast"), "autoPlayLast defaults to false");
            check(st.getJSONArray("channels").getJSONObject(0).optBoolean("hasCatchup", false),
                "channel summary exposes hasCatchup=true");
            IptvStore.ChannelRecord loaded = store.loadCatalog(st.getString("activeSourceId")).channels.get(0);
            check("append".equals(loaded.catchup) && loaded.catchupDays == 5, "ChannelRecord persists catchup fields");

            JSONObject updated = store.savePlaybackPrefs(true);
            check(updated.getBoolean("autoPlayLast") && store.autoPlayLast(), "savePlaybackPrefs persists autoPlayLast=true");
            JSONObject backup = store.exportBackup();
            check(backup.getBoolean("autoPlayLast"), "exportBackup includes autoPlayLast");

            IptvStore restored = new IptvStore(restoreDir);
            restored.importBackup(backup);
            check(restored.autoPlayLast(), "importBackup restores autoPlayLast");

            // EPG batch summary, free presets & title cleanup checks
            IptvEpgEngine epgEngine = new IptvEpgEngine();
            check(epgEngine.peekCached("CCTV-1", "cctv1", "", "", true, nowAfter) == null,
                "peekCached returns null when cache is cold");
            JSONObject disabledBatch = epgEngine.lookupBatchSummary(new JSONArray().put(new JSONObject().put("id", "c1").put("name", "CCTV-1")), "", "", false, nowAfter);
            check(disabledBatch.length() == 0, "lookupBatchSummary returns empty when EPG disabled");
            JSONArray presets = IptvEpgEngine.freePresetsJson();
            check(presets.length() >= 5 && "".equals(presets.getJSONObject(0).getString("url")),
                "freePresetsJson lists default auto + free verified HTTPS EPG presets");
            for (int pi = 1; pi < presets.length(); pi++) {
                String pu = presets.getJSONObject(pi).getString("url");
                check(pu.startsWith("https://") && IptvParser.validateStreamUri(pu) != null,
                    "free EPG preset uses safe HTTPS URL: " + pu);
            }
            check("新闻大求真".equals(IptvEpgEngine.cleanProgrammeTitle("新闻大求真 --免费使用")),
                "cleanProgrammeTitle strips free-EPG watermark suffix");
            check("东方卫视".equals(IptvEpgEngine.normalizeChannelKey("东方卫视4K")),
                "normalizeChannelKey strips 4K after CJK channel name");
            check(IptvEpgEngine.isFastHttpsGzipXmltv("https://gitee.com/taksssss/tv/raw/main/epg/112114.xml.gz"),
                "isFastHttpsGzipXmltv accepts HTTPS .xml.gz");
            check(!IptvEpgEngine.isFastHttpsGzipXmltv("http://epg.51zmt.top:8000/e.xml"),
                "isFastHttpsGzipXmltv rejects legacy plain-HTTP uncompressed .xml");
            check(st.getJSONArray("epgPresets").length() == presets.length(),
                "IptvStore.getState exposes epgPresets");
        } finally {
            deleteTree(dir);
            deleteTree(restoreDir);
        }
    }

    private static void testBlockAndRestorePollutedLines() throws Exception {
        File dir = Files.createTempDirectory("iptv-block-lines").toFile();
        File restoreDir = Files.createTempDirectory("iptv-block-lines-restore").toFile();
        try {
            IptvStore store = new IptvStore(dir);
            String m3u1 = "#EXTM3U\n"
                + "#EXTINF:-1 group-title=\"央视\",CCTV-1\nhttp://clean1.example.com/c1_hd.m3u8$高清\n"
                + "#EXTINF:-1 group-title=\"央视\",CCTV-1\nhttp://polluted.bad.example.com/ad_fake.m3u8$污染线路\n"
                + "#EXTINF:-1 group-title=\"央视\",CCTV-1\nhttp://clean2.example.com/c1_bak.m3u8$备用\n"
                + "#EXTINF:-1 group-title=\"地方\",单线台\nhttp://onlyone.bad.example.com/live.m3u8\n";
            JSONObject s1 = store.addText("主订阅", m3u1, "text");
            String src1 = s1.getString("activeSourceId");
            check(s1.getJSONArray("channels").length() == 2, "initial 2 channels");
            check(s1.getInt("blockedLineCount") == 0, "initial blockedLineCount is 0");

            IptvStore.Catalog cat1 = store.loadCatalog(src1);
            IptvStore.ChannelRecord cctv1 = cat1.channels.get(0);
            IptvStore.ChannelRecord singleCh = cat1.channels.get(1);
            check(cctv1.lines.size() == 3, "CCTV-1 initially has 3 lines");
            store.recordWatch(src1, cctv1, 2);

            // Second subscription shares the same polluted URL -> global block must clean both!
            String m3u2 = "#EXTM3U\n"
                + "#EXTINF:-1 group-title=\"央视\",CCTV-1\nhttp://polluted.bad.example.com/ad_fake.m3u8$污染线路\n"
                + "#EXTINF:-1 group-title=\"央视\",CCTV-1\nhttp://clean3.example.com/c1_other.m3u8$干净\n";
            JSONObject s2 = store.addText("副订阅", m3u2, "text");
            String src2 = s2.getString("activeSourceId");
            store.selectSource(src1);

            JSONObject linesBefore = store.getChannelLines(src1, cctv1.id);
            check(linesBefore.getJSONArray("lines").length() == 3, "getChannelLines returns 3 lines before block");
            check(linesBefore.getJSONArray("lines").getJSONObject(1).getString("host").contains("polluted.bad.example.com"),
                "getChannelLines exposes host preview");

            // 1. Block polluted line 2 of CCTV-1
            JSONObject afterBlock1 = store.blockLines(src1,
                Collections.singletonList("http://polluted.bad.example.com/ad_fake.m3u8"),
                "CCTV-1", "污染线路");
            check(afterBlock1.getInt("blockedLineCount") == 1, "blockedLineCount becomes 1");
            check(afterBlock1.getJSONArray("blockedLines").length() == 1, "blockedLines array has 1 entry");
            check("CCTV-1".equals(afterBlock1.getJSONArray("blockedLines").getJSONObject(0).getString("channelName")),
                "blocked line retains channelName");

            IptvStore.ChannelRecord cctv1After = store.findChannel(src1, cctv1.id);
            check(cctv1After != null && cctv1After.lines.size() == 2, "CCTV-1 drops polluted line and keeps 2 clean lines");
            check(cctv1After.lines.get(0).url.contains("clean1") && cctv1After.lines.get(1).url.contains("clean2"),
                "remaining line order preserved");
            // Second subscription also stripped the same polluted URL immediately
            IptvStore.ChannelRecord src2Cctv1 = store.loadCatalog(src2).channels.get(0);
            check(src2Cctv1.lines.size() == 1 && src2Cctv1.lines.get(0).url.contains("clean3"),
                "polluted URL blocked globally across all subscriptions");
            // Watch entry lineIndex (was 2, now only 2 lines [0,1]) is safely clamped to 0 and lineCount updated
            JSONObject lastWatch = afterBlock1.getJSONObject("lastWatched");
            check(lastWatch.getInt("lineIndex") == 0 && lastWatch.getInt("lineCount") == 2,
                "lastWatched lineIndex clamped and lineCount refreshed after line block");

            // 2. Blocking the ONLY line of a single-line channel hides that channel & drops its watch entry
            store.recordWatch(src1, singleCh, 0);
            JSONObject afterBlockSingle = store.blockLines(src1,
                Collections.singletonList("http://onlyone.bad.example.com/live.m3u8"),
                "单线台", "");
            check(afterBlockSingle.getInt("blockedLineCount") == 2, "blockedLineCount becomes 2");
            check(afterBlockSingle.getJSONArray("channels").length() == 1, "single-line channel hidden when last line blocked");
            check(afterBlockSingle.isNull("lastWatched"), "lastWatched cleared when single-line channel disappears");

            // 3. Smart auto-engine skips blocked polluted URLs before probing
            store.saveAutoSources(new JSONArray()
                .put(new JSONObject().put("name", "AutoTest").put("url", "http://203.0.113.99/list.m3u")));
            AtomicInteger probedPolluted = new AtomicInteger(0);
            IptvAutoEngine.Fetcher fetcher = (uri, c, r, alive) -> m3u1;
            IptvAutoEngine.Prober prober = (line, t, alive) -> {
                if (line.url.contains("polluted.bad.example.com") || line.url.contains("onlyone.bad.example.com")) {
                    probedPolluted.incrementAndGet();
                }
                return new IptvAutoEngine.ProbeResult(true, 45, false, false, System.currentTimeMillis(), 1080);
            };
            IptvAutoEngine engine = new IptvAutoEngine(store, fetcher, prober);
            IptvAutoEngine.RunResult autoRes = engine.runSync(new AtomicBoolean(true), true);
            check(autoRes.succeeded && probedPolluted.get() == 0, "auto engine skips probing user-blocked polluted URLs");
            IptvStore.Catalog autoCat = store.loadCatalog(IptvDefaults.AUTO_SOURCE_ID);
            check(autoCat.channels.size() == 1 && autoCat.channels.get(0).lines.size() == 2,
                "auto engine result excludes blocked polluted lines");

            // 4. Backup export & import preserves blockedLines cleanly
            JSONObject backup = store.exportBackup();
            check(backup.has("blockedLines") && backup.getJSONArray("blockedLines").length() == 2,
                "exportBackup includes blockedLines");
            IptvStore restored = new IptvStore(restoreDir);
            restored.importBackup(backup);
            check(restored.blockedLineUrlSet().size() == 2, "importBackup restores blockedLines");
            JSONObject freshSub = restored.addText("导入测试", m3u1, "text");
            check(freshSub.getJSONArray("channels").length() == 1
                && freshSub.getJSONArray("channels").getJSONObject(0).getInt("lineCount") == 2,
                "newly imported subscription automatically respects restored blockedLines");

            // 5. Restore single line brings back single-line channel immediately
            store.selectSource(src1);
            JSONObject afterRestoreOne = store.restoreLines(
                Collections.singletonList("http://onlyone.bad.example.com/live.m3u8"), false);
            check(afterRestoreOne.getInt("blockedLineCount") == 1, "single line restored -> blockedLineCount=1");
            check(afterRestoreOne.getJSONArray("channels").length() == 2, "single-line channel reappears immediately");

            // 6. Restore all brings back all lines
            JSONObject afterRestoreAll = store.restoreLines(Collections.emptyList(), true);
            check(afterRestoreAll.getInt("blockedLineCount") == 0, "restoreAll clears blockedLines");
            check(store.findChannel(src1, cctv1.id).lines.size() == 3, "CCTV-1 restored back to 3 lines");
        } finally {
            deleteTree(dir);
            deleteTree(restoreDir);
        }
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length() / 2;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static void testLogoResolverProvinceGroupCleaningAndBootPrefs() throws Exception {
        check("https://fastly.jsdelivr.net/gh/fanmingming/live@main/tv/CCTV1.png".equals(
            IptvLogoResolver.resolve("CCTV-1 综合", "")), "CCTV-1 综合 resolves standard logo");
        check("https://fastly.jsdelivr.net/gh/fanmingming/live@main/tv/CCTV1.png".equals(
            IptvLogoResolver.resolve("CCTV1 4M1080", "")), "CCTV1 4M1080 resolves standard logo");
        check("https://fastly.jsdelivr.net/gh/fanmingming/live@main/tv/CCTV5%2B.png".equals(
            IptvLogoResolver.resolve("CCTV5+体育赛事", "")), "CCTV5+ encodes %2B in logo URL");
        check("https://fastly.jsdelivr.net/gh/fanmingming/live@main/tv/CCTV4K.png".equals(
            IptvLogoResolver.resolve("CCTV4K超高清", "")), "CCTV4K resolves 4K logo");
        check("https://fastly.jsdelivr.net/gh/fanmingming/live@main/tv/%E6%B9%96%E5%8D%97%E5%8D%AB%E8%A7%86.png".equals(
            IptvLogoResolver.resolve("湖南卫视高清", "")), "湖南卫视高清 resolves UTF-8 encoded logo");
        check("".equals(IptvLogoResolver.resolve("某县综合自办台", "")), "unknown county channel keeps empty logo for letter badge");

        // Verify ISP direct playlist cleans "默认分组" and "4M1080" bitrate suffixes
        List<IptvAutoEngine.RawCandidate> rawIsp = Arrays.asList(
            new IptvAutoEngine.RawCandidate("CCTV1 4M1080", "默认分组", "", "", new IptvParser.Line("http://120.210.1.1/c1_4m.m3u8", "", "", "")),
            new IptvAutoEngine.RawCandidate("CCTV1 8M1080", "默认分组", "", "", new IptvParser.Line("http://120.210.1.1/c1_8m.m3u8", "", "", "")),
            new IptvAutoEngine.RawCandidate("安徽卫视 4M1080", "默认分组", "", "", new IptvParser.Line("http://120.210.1.1/ahws.m3u8", "", "", "")),
            new IptvAutoEngine.RawCandidate("合肥新闻综合", "默认分组", "", "", new IptvParser.Line("http://120.210.1.1/hfxw.m3u8", "", "", ""))
        );
        IptvParser.Playlist cleaned = IptvAutoEngine.assembleDirectPlaylist(rawIsp, 5, "安徽");
        check(cleaned.channels.size() == 3, "CCTV1 4M1080 & 8M1080 merged into single channel");
        check("央视频道".equals(cleaned.channels.get(0).group) && "CCTV1".equals(cleaned.channels.get(0).name),
            "CCTV1 classified into 央视频道 with bitrate suffix stripped");
        check("卫视频道".equals(cleaned.channels.get(1).group) && "安徽卫视".equals(cleaned.channels.get(1).name),
            "安徽卫视 classified into 卫视频道");

        // Verify summary JSON populates fallback logo without mutating disk catalog logo, plus bootToLive/loudnessBoost prefs & backup
        File dir = Files.createTempDirectory("iptv-boot-logo-test").toFile();
        try {
            IptvStore store = new IptvStore(dir);
            store.addText("测试源", "#EXTM3U\n#EXTINF:-1 group-title=\"默认分组\",湖南卫视\nhttps://live.example.com/hn.m3u8\n", "text");
            JSONObject st = store.getState();
            JSONObject chSummary = st.getJSONArray("channels").getJSONObject(0);
            check(chSummary.getString("logo").startsWith("https://fastly.jsdelivr.net/gh/fanmingming/live@main/tv/"),
                "toSummaryJson resolves fallback HTTPS logo when playlist has none");
            check("".equals(store.loadCatalog(st.getString("activeSourceId")).channels.get(0).logo),
                "raw disk catalog logo remains untouched");

            check(!store.bootToLive() && !store.loudnessBoost(), "bootToLive and loudnessBoost default false");
            JSONObject saved = store.savePlaybackPrefs(true, true, true);
            check(saved.getBoolean("autoPlayLast") && saved.getBoolean("bootToLive") && saved.getBoolean("loudnessBoost"),
                "savePlaybackPrefs persists autoPlayLast, bootToLive, and loudnessBoost");
            JSONObject backup = store.exportBackup();
            check(backup.getBoolean("bootToLive") && backup.getBoolean("loudnessBoost"),
                "exportBackup includes bootToLive and loudnessBoost");

            File dir2 = Files.createTempDirectory("iptv-boot-restore-test").toFile();
            try {
                IptvStore restored = new IptvStore(dir2);
                restored.importBackup(backup);
                check(restored.bootToLive() && restored.loudnessBoost() && restored.autoPlayLast(),
                    "importBackup restores bootToLive, loudnessBoost, and autoPlayLast");
            } finally {
                deleteTree(dir2);
            }
        } finally {
            deleteTree(dir);
        }
    }

    private static void testDrmKodipropExthttpAndDashProxy() throws Exception {
        // 1. ClearKey hex-pair -> RFC 7517 base64url JWK conversion & Widevine license headers
        String kidHex = "00112233445566778899aabbccddeeff";
        String keyHex = "ffeeddccbbaa99887766554433221100";
        String m3u = "#EXTM3U\n"
            + "#KODIPROP:inputstream.adaptive.license_type=org.w3.clearkey\n"
            + "#KODIPROP:inputstream.adaptive.license_key=" + kidHex + ":" + keyHex + "\n"
            + "#EXTHTTP:{\"Origin\":\"https://tv.example.com\",\"Cookie\":\"token=xyz\",\"User-Agent\":\"DashTV/2.0\"}\n"
            + "#EXTINF:-1 group-title=\"国际频道\",HBO HD\n"
            + "http://203.0.113.88/dash/hbo/manifest.mpd\n"
            + "#KODIPROP:inputstream.adaptive.license_type=com.widevine.alpha\n"
            + "#KODIPROP:inputstream.adaptive.license_key=https://lic.example.com/wv|Authorization=Bearer%20secret123&X-Device=TV1\n"
            + "#EXTINF:-1 group-title=\"国际频道\",Cinema WV\n"
            + "https://cdn.example.com/wv/stream.mpd\n";

        IptvParser.Playlist pl = IptvParser.parse(m3u);
        check(pl.channels.size() == 2, "parsed 2 DRM DASH channels");

        IptvParser.Line ckLine = pl.channels.get(0).lines.get(0);
        check("clearkey".equals(ckLine.drmType), "ClearKey scheme normalized");
        JSONObject jwk = new JSONObject(ckLine.drmKey);
        check("temporary".equals(jwk.optString("type")), "ClearKey JWK type=temporary");
        JSONArray keys = jwk.getJSONArray("keys");
        check(keys.length() == 1 && "oct".equals(keys.getJSONObject(0).getString("kty")), "ClearKey JWK single oct key");
        check(!keys.getJSONObject(0).getString("kid").contains("=") && !keys.getJSONObject(0).getString("k").contains("="),
            "ClearKey JWK uses unpadded base64url");
        check("DashTV/2.0".equals(ckLine.userAgent), "#EXTHTTP User-Agent mapped to line.userAgent");
        check("https://tv.example.com".equals(ckLine.extraHeaders.get("Origin"))
            && "token=xyz".equals(ckLine.extraHeaders.get("Cookie")),
            "#EXTHTTP Origin & Cookie preserved on line.extraHeaders");

        IptvParser.Line wvLine = pl.channels.get(1).lines.get(0);
        check("widevine".equals(wvLine.drmType), "Widevine scheme normalized");
        check("https://lic.example.com/wv".equals(wvLine.drmKey), "Widevine license URL extracted");
        check("Bearer secret123".equals(wvLine.drmLicenseHeaders.get("Authorization"))
            && "TV1".equals(wvLine.drmLicenseHeaders.get("X-Device")),
            "Widevine |Header=Value license headers URL-decoded");

        // Security guard: loopback Widevine license URL must be rejected
        String unsafeWv = IptvDrmHelper.normalizeLicenseKey("widevine", "http://127.0.0.1:8080/wv", new LinkedHashMap<>());
        check(unsafeWv.isEmpty(), "Loopback Widevine license URL rejected");

        // 2. IptvStore JSON persistence round-trip for DRM & #EXTHTTP fields
        File dir = Files.createTempDirectory("iptv-drm-store-test").toFile();
        try {
            IptvStore store = new IptvStore(dir);
            JSONObject st = store.addText("DRM 测试源", m3u, "m3u");
            String subId = st.getString("activeSourceId");
            IptvStore reloaded = new IptvStore(dir);
            IptvStore.Catalog cat = reloaded.loadCatalog(subId);
            check(cat.channels.size() == 2, "DRM channels persisted to disk");
            IptvParser.Line persistedCk = cat.channels.get(0).lines.get(0);
            check("clearkey".equals(persistedCk.drmType) && persistedCk.drmKey.contains("\"keys\""),
                "ClearKey JWK persisted across IptvStore reload");
            check("https://tv.example.com".equals(persistedCk.extraHeaders.get("Origin")),
                "#EXTHTTP headers persisted across IptvStore reload");
            IptvParser.Line persistedWv = cat.channels.get(1).lines.get(0);
            check("widevine".equals(persistedWv.drmType)
                && "Bearer secret123".equals(persistedWv.drmLicenseHeaders.get("Authorization")),
                "Widevine license URL & headers persisted across IptvStore reload");
        } finally {
            deleteTree(dir);
        }

        // 3. IptvMediaProxy DASH .mpd loopback proxy & <BaseURL> rewriting
        String mpdXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" type=\"dynamic\">\n"
            + "  <BaseURL>http://203.0.113.88/dash/hbo/tracks/</BaseURL>\n"
            + "  <Period id=\"0\">\n"
            + "    <AdaptationSet mimeType=\"video/mp4\">\n"
            + "      <SegmentTemplate initialization=\"init.mp4\" media=\"chunk_$Number$.m4s\"/>\n"
            + "    </AdaptationSet>\n"
            + "  </Period>\n"
            + "</MPD>\n";
        byte[] initMp4Bytes = new byte[]{0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p', 'd', 'a', 's', 'h'};
        byte[] subSegBytes = "DASH_REL_SEGMENT_OK".getBytes(StandardCharsets.UTF_8);

        try {
            IptvMediaProxy.upstreamOverride = (uri, ua, ref, range, head, c, r, alive) -> {
                String path = uri.getPath();
                if ("/dash/hbo/manifest.mpd".equals(path)) {
                    byte[] b = mpdXml.getBytes(StandardCharsets.UTF_8);
                    return new IptvHttp.Reply(200, uri, "application/dash+xml", b.length, null, new ByteArrayInputStream(b), () -> {});
                }
                if ("/dash/hbo/tracks/init.mp4".equals(path)) {
                    return new IptvHttp.Reply(200, uri, "video/mp4", initMp4Bytes.length, null, new ByteArrayInputStream(initMp4Bytes), () -> {});
                }
                if ("/dash/hbo/audio/seg1.m4s".equals(path)) {
                    return new IptvHttp.Reply(200, uri, "video/iso.segment", subSegBytes.length, null, new ByteArrayInputStream(subSegBytes), () -> {});
                }
                return new IptvHttp.Reply(404, uri, "text/plain", 0, null, new ByteArrayInputStream(new byte[0]), () -> {});
            };

            IptvMediaProxy.Opened handle = IptvMediaProxy.open(ckLine);
            try {
                check(handle.isMpd && handle.playbackUrl.endsWith("/mpd/index.mpd"),
                    "DASH open() returns /live/<id>/mpd/index.mpd with isMpd=true");
                String rawMpdResp = httpGetLocal(handle.playbackUrl);
                check(rawMpdResp.contains("200") && rawMpdResp.contains("application/dash+xml"),
                    "MPD proxy serves 200 application/dash+xml");
                int bodyStart = rawMpdResp.indexOf("<?xml");
                String servedMpd = bodyStart >= 0 ? rawMpdResp.substring(bodyStart) : rawMpdResp;
                int bStart = servedMpd.indexOf("<BaseURL>");
                int bEnd = servedMpd.indexOf("</BaseURL>");
                check(bStart > 0 && bEnd > bStart, "Rewritten <BaseURL> present in proxied MPD");
                String rewrittenBase = servedMpd.substring(bStart + 9, bEnd);
                check(rewrittenBase.startsWith("/live/") && rewrittenBase.contains("/b/") && rewrittenBase.endsWith("/"),
                    "Absolute <BaseURL> rewritten to /live/<id>/b/<b64>/");

                URI mpdUri = URI.create(handle.playbackUrl);
                String origin = "http://127.0.0.1:" + mpdUri.getPort();
                byte[] initResp = httpGetLocalBytes(origin + rewrittenBase + "init.mp4");
                int initHdrEnd = indexOfHeaderEnd(initResp);
                byte[] initBody = Arrays.copyOfRange(initResp, initHdrEnd, initResp.length);
                check(Arrays.equals(initMp4Bytes, initBody),
                    "Proxied <BaseURL> init.mp4 resolves to /dash/hbo/tracks/init.mp4 bytes");

                String mpdDirUrl = handle.playbackUrl.substring(0, handle.playbackUrl.length() - "index.mpd".length());
                String relResp = httpGetLocal(mpdDirUrl + "audio/seg1.m4s");
                check(relResp.contains("DASH_REL_SEGMENT_OK"),
                    "Relative segment under /mpd/audio/seg1.m4s resolves against manifest base URI");
            } finally {
                IptvMediaProxy.closeSession(handle.sessionId);
            }
        } finally {
            IptvMediaProxy.upstreamOverride = null;
            IptvMediaProxy.shutdownIfIdle();
        }
    }

    private static byte[] buildMinimalTs(int streamType, byte[] spsNal) {
        byte[] ts = new byte[188 * 3];
        // Packet 0: PAT (PID 0x0000 -> Program 1 -> PMT PID 0x1000)
        ts[0] = 0x47; ts[1] = 0x40; ts[2] = 0x00; ts[3] = 0x10;
        ts[4] = 0x00; // pointer_field
        ts[5] = 0x00; // table_id PAT
        ts[6] = (byte) 0xB0; ts[7] = 0x0D; // section_length = 13
        ts[8] = 0x00; ts[9] = 0x01; ts[10] = (byte) 0xC1; ts[11] = 0x00; ts[12] = 0x00;
        ts[13] = 0x00; ts[14] = 0x01; // program_number = 1
        ts[15] = (byte) 0xF0; ts[16] = 0x00; // PMT PID = 0x1000
        // Packet 1: PMT (PID 0x1000 -> ES streamType on PID 0x0100)
        int p1 = 188;
        ts[p1] = 0x47; ts[p1 + 1] = 0x50; ts[p1 + 2] = 0x00; ts[p1 + 3] = 0x10;
        ts[p1 + 4] = 0x00; // pointer_field
        ts[p1 + 5] = 0x02; // table_id PMT
        ts[p1 + 6] = (byte) 0xB0; ts[p1 + 7] = 0x12; // section_length = 18
        ts[p1 + 8] = 0x00; ts[p1 + 9] = 0x01; ts[p1 + 10] = (byte) 0xC1; ts[p1 + 11] = 0x00; ts[p1 + 12] = 0x00;
        ts[p1 + 13] = (byte) 0xE1; ts[p1 + 14] = 0x00; // PCR PID = 0x0100
        ts[p1 + 15] = (byte) 0xF0; ts[p1 + 16] = 0x00; // program_info_length = 0
        ts[p1 + 17] = (byte) streamType;
        ts[p1 + 18] = (byte) 0xE1; ts[p1 + 19] = 0x00; // ES PID = 0x0100
        ts[p1 + 20] = (byte) 0xF0; ts[p1 + 21] = 0x00; // es_info_length = 0
        // Packet 2: Video PES (PID 0x0100) containing Annex-B start code + SPS NAL
        int p2 = 376;
        ts[p2] = 0x47; ts[p2 + 1] = 0x41; ts[p2 + 2] = 0x00; ts[p2 + 3] = 0x10;
        ts[p2 + 4] = 0x00; ts[p2 + 5] = 0x00; ts[p2 + 6] = 0x01; ts[p2 + 7] = (byte) 0xE0;
        ts[p2 + 8] = 0x00; ts[p2 + 9] = 0x00; ts[p2 + 10] = (byte) 0x80; ts[p2 + 11] = 0x00; ts[p2 + 12] = 0x00;
        ts[p2 + 13] = 0x00; ts[p2 + 14] = 0x00; ts[p2 + 15] = 0x00; ts[p2 + 16] = 0x01;
        System.arraycopy(spsNal, 0, ts, p2 + 17, Math.min(spsNal.length, 188 - 17));
        return ts;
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
