package io.github.jackotom.hongguo.android;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;

/** Offline unit + real loopback socket integration tests for 21-source external casting
 *  (SourceCastProxy + DlnaMediaServer /ext/ + BrowserCastServer /ext/ + /hls.js + DlnaControl HLS DIDL). */
public final class SourceCastProxyTest {
    private static int checks;
    private static final InetAddress LOOP;
    static {
        try { LOOP = InetAddress.getByName("127.0.0.1"); }
        catch (Exception e) { throw new ExceptionInInitializerError(e); }
    }

    private static void check(boolean condition, String label) {
        checks++;
        if (!condition) throw new AssertionError("FAILED: " + label);
    }

    private static byte[] makeTsPacket(int packetCount, byte fill) {
        byte[] ts = new byte[packetCount * 188];
        Arrays.fill(ts, fill);
        for (int i = 0; i < packetCount; i++) ts[i * 188] = 0x47;
        return ts;
    }

    private static byte[] encryptAes128(byte[] plain, byte[] key, byte[] iv) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return cipher.doFinal(plain);
    }

    private static final class HttpReply {
        final int status;
        final Map<String, String> headers = new HashMap<>();
        final byte[] body;
        HttpReply(byte[] raw) {
            String text = new String(raw, StandardCharsets.ISO_8859_1);
            int split = text.indexOf("\r\n\r\n");
            if (split < 0) throw new AssertionError("Missing HTTP headers");
            String[] lines = text.substring(0, split).split("\r\n");
            status = Integer.parseInt(lines[0].split(" ")[1]);
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                headers.put(lines[i].substring(0, c).toLowerCase(Locale.ROOT), lines[i].substring(c + 1).trim());
            }
            body = Arrays.copyOfRange(raw, split + 4, raw.length);
        }
    }

    private static HttpReply http(URI base, String method, String path, String extraHeaders) throws Exception {
        try (Socket s = new Socket()) {
            s.setSoTimeout(4000);
            s.connect(new InetSocketAddress(LOOP, base.getPort()), 1000);
            String req = method + " " + path + " HTTP/1.1\r\nHost: " + base.getHost() + ":" + base.getPort() + "\r\n" + extraHeaders + "\r\n";
            s.getOutputStream().write(req.getBytes(StandardCharsets.US_ASCII));
            s.getOutputStream().flush();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = s.getInputStream().read(buf)) != -1) out.write(buf, 0, n);
            return new HttpReply(out.toByteArray());
        }
    }

    private static JSONObject manifest(String id, String host, boolean mediaAuth) throws Exception {
        JSONObject m = new JSONObject()
            .put("id", id)
            .put("api", 1)
            .put("runtime", "js")
            .put("baseUrl", "https://" + host + "/")
            .put("hosts", new JSONArray().put(host));
        if (mediaAuth) m.put("mediaAuthPaths", new JSONArray().put("/api/hls_key/"));
        return m;
    }

    public static void main(String[] args) throws Exception {
        // 1. Fake image header detection + fMP4 safety
        byte[] cleanTs = makeTsPacket(4, (byte) 0x11);
        check(SourceCastProxy.findTsOffset(cleanTs, cleanTs.length) == 0, "clean TS starts at 0");
        byte[] fakePng = new byte[120 + cleanTs.length];
        fakePng[0] = (byte) 0x89; fakePng[1] = 'P'; fakePng[2] = 'N'; fakePng[3] = 'G';
        System.arraycopy(cleanTs, 0, fakePng, 120, cleanTs.length);
        check(SourceCastProxy.findTsOffset(fakePng, fakePng.length) == 120, "fake PNG prefix detected before 0x47 sync");
        byte[] fmp4 = new byte[600];
        fmp4[3] = 24; System.arraycopy("ftyp".getBytes(StandardCharsets.US_ASCII), 0, fmp4, 4, 4);
        fmp4[20] = 0x47; fmp4[208] = 0x47; fmp4[396] = 0x47;
        check(SourceCastProxy.findTsOffset(fmp4, fmp4.length) == 0, "ISO BMFF ftyp never stripped");

        // 2. Master playlist unwrapping + AES-128 decryption (with key caching & X-Preview-Token) + disguised MIME + fake header
        byte[] aesKey = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
        byte[] seg0Plain = makeTsPacket(4, (byte) 0x22);
        byte[] seg0WithFakeHeader = new byte[32 + seg0Plain.length];
        Arrays.fill(seg0WithFakeHeader, 0, 32, (byte) 0xFF);
        System.arraycopy(seg0Plain, 0, seg0WithFakeHeader, 32, seg0Plain.length);
        byte[] seg0Iv = SourceCastProxy.sequenceIv(10);
        byte[] seg0Cipher = encryptAes128(seg0WithFakeHeader, aesKey, seg0Iv);

        byte[] seg1Plain = makeTsPacket(3, (byte) 0x33);
        byte[] seg1Iv = SourceCastProxy.sequenceIv(11);
        byte[] seg1Cipher = encryptAes128(seg1Plain, aesKey, seg1Iv);

        String master = "#EXTM3U\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=800000\n"
            + "http://cdn.example.com/low/index.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=2400000\n"
            + "http://cdn.example.com/high/index.m3u8\n";
        String mediaPlaylist = "#EXTM3U\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-MEDIA-SEQUENCE:10\n"
            + "#EXT-X-KEY:METHOD=AES-128,URI=\"https://hv.example.com/api/hls_key/k1\"\n"
            + "#EXTINF:5.5,\n"
            + "http://cdn.example.com/high/seg0.jpg\n"
            + "#EXTINF:4.5,\n"
            + "seg1.ts\n"
            + "#EXT-X-ENDLIST\n";

        AtomicInteger keyFetches = new AtomicInteger();
        AtomicInteger authCalls = new AtomicInteger();
        SourcePlaybackSessions.KeyAuthorization keyAuth = (keyUrl, ref, deadline) -> {
            authCalls.incrementAndGet();
            return "preview-token-xyz";
        };
        SourcePlaybackSessions.Session hlsSession = SourcePlaybackSessions.openIndependent(
            "huangguo-video",
            "测试剧 · 第 1 集",
            new JSONObject().put("url", "https://cdn.example.com/master.m3u8").put("format", "hls"),
            manifest("huangguo-video", "hv.example.com", true),
            keyAuth
        );

        SourceCastProxy.Upstream fakeHlsUpstream = (sess, target, method, range, deadline, alive) -> {
            String u = target.toASCIIString();
            if (u.equals("https://cdn.example.com/master.m3u8")) {
                byte[] b = master.getBytes(StandardCharsets.UTF_8);
                return new SourceCastProxy.UpstreamReply(200, target, "application/vnd.apple.mpegurl", b.length, null, new ByteArrayInputStream(b), null);
            }
            if (u.equals("https://cdn.example.com/high/index.m3u8")) {
                byte[] b = mediaPlaylist.getBytes(StandardCharsets.UTF_8);
                return new SourceCastProxy.UpstreamReply(200, target, "application/vnd.apple.mpegurl", b.length, null, new ByteArrayInputStream(b), null);
            }
            if (u.equals("https://hv.example.com/api/hls_key/k1")) {
                keyFetches.incrementAndGet();
                String tok = sess.authorizeKey(target, deadline);
                check("preview-token-xyz".equals(tok), "key request receives X-Preview-Token");
                return new SourceCastProxy.UpstreamReply(200, target, "application/octet-stream", aesKey.length, null, new ByteArrayInputStream(aesKey), null);
            }
            if (u.equals("https://cdn.example.com/high/seg0.jpg")) {
                return new SourceCastProxy.UpstreamReply(200, target, "image/jpeg", seg0Cipher.length, null, new ByteArrayInputStream(seg0Cipher), null);
            }
            if (u.equals("https://cdn.example.com/high/seg1.ts")) {
                return new SourceCastProxy.UpstreamReply(200, target, "video/mp2t", seg1Cipher.length, null, new ByteArrayInputStream(seg1Cipher), null);
            }
            throw new IOException("Unexpected upstream URL: " + u);
        };

        SourceCastProxy.Entry hlsEntry = SourceCastProxy.prepare(hlsSession, fakeHlsUpstream, () -> true);
        check(hlsEntry.hls && "index.m3u8".equals(hlsEntry.entryName()), "HLS entry prepared and master unwrapped");
        check(hlsEntry.segmentList().size() == 2 && Math.abs(hlsEntry.durationSeconds - 10.0) < 0.01, "HLS segments and duration parsed");
        check(keyFetches.get() == 1 && authCalls.get() == 1, "first AES key pre-fetched during prepare()");

        // 3. End-to-end real socket test on DlnaMediaServer.publishProxy
        try (DlnaMediaServer dlnaServer = new DlnaMediaServer(LOOP, LOOP, (b, t) -> {})) {
            DlnaMediaServer.StreamHandler adapter = new DlnaMediaServer.StreamHandler() {
                public String entryName() { return hlsEntry.entryName(); }
                public void serve(String sp, String m, String r, String o, String p, String e, java.io.OutputStream out,
                                  java.util.function.BooleanSupplier a, java.util.function.IntConsumer ob, java.util.function.IntConsumer os) throws IOException {
                    hlsEntry.serve(sp, m, r, o, p, e, out, a, ob, os);
                }
                public void revoke() { hlsEntry.revoke(); }
            };
            DlnaMediaServer.Publication pub = dlnaServer.publishProxy(adapter, hlsEntry::retain, hlsEntry::release);
            URI pubUri = URI.create(pub.url);
            check(pubUri.getPath().matches("/ext/[a-f0-9]{64}/index\\.m3u8"), "DLNA proxy URL has 256-bit token and .m3u8");

            HttpReply m3u8 = http(pubUri, "GET", pubUri.getPath(), "");
            String m3u8Text = new String(m3u8.body, StandardCharsets.UTF_8);
            check(m3u8.status == 200 && "application/vnd.apple.mpegurl".equals(m3u8.headers.get("content-type")), "DLNA serves m3u8 MIME");
            check(!m3u8Text.contains("#EXT-X-KEY"), "rewritten playlist strips #EXT-X-KEY after transparent decryption");
            check(m3u8Text.contains("#EXT-X-PLAYLIST-TYPE:VOD"), "VOD playlist type added");
            check(m3u8Text.contains("/seg/0.ts") && m3u8Text.contains("/seg/1.ts"), "segments rewritten to short LAN paths");
            check(!m3u8Text.contains("cdn.example.com"), "upstream host never leaked into LAN playlist");

            String prefix = pubUri.getPath().substring(0, pubUri.getPath().lastIndexOf('/'));
            HttpReply s0 = http(pubUri, "GET", prefix + "/seg/0.ts", "");
            check(s0.status == 200 && "video/mp2t".equals(s0.headers.get("content-type")), "disguised image/jpeg normalized to video/mp2t");
            check(Arrays.equals(s0.body, seg0Plain), "segment 0 decrypted and fake 32B header stripped cleanly");

            HttpReply s1Range = http(pubUri, "GET", prefix + "/seg/1.ts", "Range: bytes=0-187\r\n");
            check(s1Range.status == 206 && s1Range.body.length == 188 && s1Range.body[0] == 0x47, "decrypted segment supports Range 206");
            check(keyFetches.get() == 1, "AES key reused from cache across multiple segments");

            HttpReply traversal = http(pubUri, "GET", prefix + "/seg/..", "");
            check(traversal.status == 404, "dotdot path rejected");

            dlnaServer.revoke(pub);
            check(!hlsEntry.isAlive(), "revoke closes external session");
            check(http(pubUri, "GET", pubUri.getPath(), "").status == 404, "revoked proxy path returns 404");
        }

        // 4. Progressive MP4 proxy + BrowserCastServer /ext/ + /hls.js + CSP blob:
        byte[] mp4Data = new byte[4096];
        for (int i = 0; i < mp4Data.length; i++) mp4Data[i] = (byte) (i * 7 & 0xff);
        SourcePlaybackSessions.Session mp4Session = SourcePlaybackSessions.openIndependent(
            "hanime1",
            "Hanime 测试 · 第 1 集",
            new JSONObject().put("url", "https://mp4.example.com/v.mp4").put("format", "mp4"),
            manifest("hanime1", "mp4.example.com", false),
            null
        );
        SourceCastProxy.Upstream fakeMp4Upstream = (sess, target, method, range, deadline, alive) -> {
            if ("HEAD".equals(method)) {
                return new SourceCastProxy.UpstreamReply(405, target, "text/plain", 0, null, new ByteArrayInputStream(new byte[0]), null);
            }
            if ("bytes=0-1".equals(range)) {
                byte[] slice = Arrays.copyOfRange(mp4Data, 0, 2);
                return new SourceCastProxy.UpstreamReply(206, target, "video/mp4", 2, "bytes 0-1/" + mp4Data.length, new ByteArrayInputStream(slice), null);
            }
            if ("bytes=100-199".equals(range)) {
                byte[] slice = Arrays.copyOfRange(mp4Data, 100, 200);
                return new SourceCastProxy.UpstreamReply(206, target, "video/mp4", 100, "bytes 100-199/" + mp4Data.length, new ByteArrayInputStream(slice), null);
            }
            // Simulate upstream returning unsolicited 206 for a non-Range GET
            return new SourceCastProxy.UpstreamReply(206, target, "video/mp4", mp4Data.length, "bytes 0-4095/4096", new ByteArrayInputStream(mp4Data), null);
        };
        SourceCastProxy.Entry mp4Entry = SourceCastProxy.prepare(mp4Session, fakeMp4Upstream, () -> true);
        check(!mp4Entry.hls && "video.mp4".equals(mp4Entry.entryName()) && mp4Entry.knownMp4Length == mp4Data.length, "MP4 entry probed via 2-byte Range");

        Map<String, byte[]> assets = new HashMap<>();
        assets.put("/", "<!doctype html>".getBytes(StandardCharsets.UTF_8));
        assets.put("/receiver.js", "export {}".getBytes(StandardCharsets.UTF_8));
        assets.put("/receiver.css", "body{}".getBytes(StandardCharsets.UTF_8));
        assets.put("/hls.js", "window.Hls={};".getBytes(StandardCharsets.UTF_8));
        BrowserCastServer.Handler dummyHandler = new BrowserCastServer.Handler() {
            public JSONObject state() { return new JSONObject(); }
            public void event(JSONObject e) { }
            public void command(JSONObject c) { }
            public void paired(String n) { }
        };
        try (BrowserCastServer browserServer = new BrowserCastServer(LOOP, assets, dummyHandler, true)) {
            URI base = URI.create(browserServer.landingUrl());
            HttpReply hlsJs = http(base, "GET", "/hls.js", "");
            check(hlsJs.status == 200 && "application/javascript; charset=utf-8".equals(hlsJs.headers.get("content-type")), "BrowserCastServer serves bundled /hls.js");
            check(hlsJs.headers.get("content-security-policy").contains("media-src 'self' blob:"), "CSP allows MSE blob: media");

            DlnaSession.Prepared prep = DlnaSession.Prepared.forProxy(mp4Entry, "Hanime 测试", "auto", 1, mp4Entry::retain, mp4Entry::release);
            DlnaSession.Publication bpub = browserServer.publish(prep);
            prep.releaseOwner();
            URI bUri = URI.create(bpub.url);
            check(bUri.getPath().matches("/ext/[a-f0-9]{64}/video\\.mp4"), "BrowserCastServer publishes MP4 proxy URL");

            HttpReply headReply = http(base, "HEAD", bUri.getPath(), "");
            check(headReply.status == 200 && String.valueOf(mp4Data.length).equals(headReply.headers.get("content-length")) && headReply.body.length == 0, "HEAD 405 falls back to probed Content-Length");

            HttpReply fullReply = http(base, "GET", bUri.getPath(), "");
            check(fullReply.status == 200 && Arrays.equals(fullReply.body, mp4Data), "unsolicited 206 normalized to 200 with exact MP4 bytes");

            HttpReply rangeReply = http(base, "GET", bUri.getPath(), "Range: bytes=100-199\r\n");
            check(rangeReply.status == 206 && Arrays.equals(rangeReply.body, Arrays.copyOfRange(mp4Data, 100, 200)), "MP4 proxy forwards Range 206");

            browserServer.revoke(bpub);
            check(!mp4Entry.isAlive(), "BrowserCastServer revoke closes MP4 proxy session");
            check(http(base, "GET", bUri.getPath(), "").status == 404, "revoked BrowserCastServer proxy returns 404");
        }

        // 5. DlnaControl DIDL-Lite protocolInfo for HLS vs MP4
        String[] capturedDidl = new String[2];
        DlnaNetwork.Transport captureSoap = (uri, method, headers, body, timeoutMs) -> {
            String xml = new String(body, StandardCharsets.UTF_8);
            if (xml.contains(".m3u8")) capturedDidl[0] = xml;
            else capturedDidl[1] = xml;
            String reply = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:SetAVTransportURIResponse xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"/></s:Body></s:Envelope>";
            return new DlnaNetwork.Response(200, new HashMap<>(), reply.getBytes(StandardCharsets.UTF_8));
        };
        DlnaDevice dev = new DlnaDevice("uuid:test", "测试电视", "192.168.1.9", new URI("http://192.168.1.9:8080/ctrl"), "urn:schemas-upnp-org:service:AVTransport:1");
        DlnaControl ctrl = new DlnaControl(dev, captureSoap);
        ctrl.setMedia("http://192.168.1.2:1234/ext/" + "a".repeat(64) + "/index.m3u8", "外源剧 · 第 1 集");
        ctrl.setMedia("http://192.168.1.2:1234/media/" + "b".repeat(64) + ".mp4", "红果剧 · 第 1 集");
        check(capturedDidl[0] != null && capturedDidl[0].contains("application/vnd.apple.mpegurl:*"), "DlnaControl emits HLS protocolInfo for .m3u8");
        check(capturedDidl[1] != null && capturedDidl[1].contains("video/mp4:DLNA.ORG_OP=01"), "DlnaControl preserves video/mp4 protocolInfo for .mp4");

        // 6. HlsVariantSelector resolution-first sorting, filtering, target height, and Session auto-lock
        URI masterBase = URI.create("https://cdn.example.com/hls/master.m3u8");
        String multiMaster = "#EXTM3U\n"
            + "#EXT-X-VERSION:4\n"
            + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"Default\",URI=\"audio.m3u8\"\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=128000,CODECS=\"mp4a.40.2\",VIDEO=\"NONE\"\n"
            + "audio_only.m3u8\n"
            + "#ext-x-stream-inf:BANDWIDTH=3200000,RESOLUTION = 1280 x 720,AUDIO=\"aud\"\n"
            + "http://cdn.example.com/hls/720p.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1920x1080,AUDIO=\"aud\"\n"
            + "1080p/index.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=854x480,AUDIO=\"aud\"\n"
            + "480p.m3u8\n";
        java.util.List<HlsVariantSelector.Variant> parsedVars = HlsVariantSelector.parseMasterVariants(multiMaster, masterBase, true);
        check(parsedVars.size() == 3, "HlsVariantSelector skips audio-only rendition and keeps 3 video tiers");
        check(parsedVars.get(0).width == 1920 && parsedVars.get(0).height == 1080 && "1080P".equals(parsedVars.get(0).shortLabel),
            "resolution-first puts 1080P (2.4M) ahead of 720P (3.2M)");
        check(parsedVars.get(1).width == 1280 && parsedVars.get(1).height == 720 && "https://cdn.example.com/hls/720p.m3u8".equals(parsedVars.get(1).uri.toASCIIString()),
            "720P tier parsed case-insensitively and upgraded http->https");
        check("480P".equals(parsedVars.get(2).shortLabel), "480P tier sorted last");
        check("1080P".equals(HlsVariantSelector.resolutionBadge(1080, 1920)) && "4K".equals(HlsVariantSelector.resolutionBadge(3840, 2160)),
            "resolutionBadge handles portrait 1080x1920 and landscape 4K");

        HlsVariantSelector.Variant picked720 = HlsVariantSelector.pickByTargetHeight(parsedVars, 720);
        check(picked720 != null && picked720.height == 720, "pickByTargetHeight(720) picks exact 720P variant");
        HlsVariantSelector.Variant pickedClosest = HlsVariantSelector.pickByTargetHeight(parsedVars, 540);
        check(pickedClosest != null && pickedClosest.height == 480, "pickByTargetHeight(540) picks closest 480P variant");

        String filteredMaster = HlsVariantSelector.filterMasterPlaylistToVariant(multiMaster, masterBase, picked720.uri, true);
        check(filteredMaster.contains("#EXT-X-MEDIA:TYPE=AUDIO") && filteredMaster.contains("720p.m3u8")
            && !filteredMaster.contains("1080p/index.m3u8") && !filteredMaster.contains("480p.m3u8"),
            "filterMasterPlaylistToVariant preserves EXT-X-MEDIA and retains only locked 720P variant");

        // SourceCastProxy honors resolution-first default and session preferredHlsHeight override
        HlsVariantSelector.Variant castDefault = SourceCastProxy.selectMasterVariant(multiMaster, masterBase, 0);
        check(castDefault != null && castDefault.height == 1080 && castDefault.uri.toASCIIString().endsWith("/1080p/index.m3u8"),
            "SourceCastProxy default selects highest resolution 1080P over higher-bitrate 720P");
        HlsVariantSelector.Variant cast720 = SourceCastProxy.selectMasterVariant(multiMaster, masterBase, 720);
        check(cast720 != null && cast720.height == 720, "SourceCastProxy honors preferredHlsHeight=720");

        // Session preferredHlsHeight auto-locks inside setHlsVariants and fires listener
        AtomicInteger variantEvents = new AtomicInteger();
        java.util.List<SourcePlaybackSessions.VariantOption> modOpts = Arrays.asList(
            new SourcePlaybackSessions.VariantOption(0, "1080P"),
            new SourcePlaybackSessions.VariantOption(1, "720P")
        );
        SourcePlaybackSessions.Session prefSession = SourcePlaybackSessions.openIndependent(
            "missav",
            "多档测试 · 第 1 集",
            new JSONObject().put("url", "https://cdn.example.com/hls/master.m3u8").put("format", "hls"),
            manifest("missav", "cdn.example.com", false),
            null,
            modOpts,
            1
        );
        prefSession.setPreferredHlsHeight(720);
        prefSession.setOnHlsVariantsChanged(variantEvents::incrementAndGet);
        prefSession.setHlsVariants(parsedVars);
        check(variantEvents.get() == 1 && prefSession.lockedHlsVariant() == 1,
            "Session.setHlsVariants auto-locks matching preferredHlsHeight and notifies listener");
        check("720P".equals(prefSession.activeModuleVariantLabel()), "Session preserves moduleVariants and active label");

        SourceCastProxy.Upstream multiUpstream = (sess, target, method, range, deadline, alive) -> {
            String u = target.toASCIIString();
            if (u.equals("https://cdn.example.com/hls/master.m3u8")) {
                byte[] b = multiMaster.getBytes(StandardCharsets.UTF_8);
                return new SourceCastProxy.UpstreamReply(200, target, "application/vnd.apple.mpegurl", b.length, null, new ByteArrayInputStream(b), null);
            }
            if (u.equals("https://cdn.example.com/hls/720p.m3u8")) {
                String leaf = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\nseg0.ts\n#EXT-X-ENDLIST\n";
                byte[] b = leaf.getBytes(StandardCharsets.UTF_8);
                return new SourceCastProxy.UpstreamReply(200, target, "application/vnd.apple.mpegurl", b.length, null, new ByteArrayInputStream(b), null);
            }
            throw new IOException("Unexpected URL (expected 720p.m3u8): " + u);
        };
        SourceCastProxy.Entry prefEntry = SourceCastProxy.prepare(prefSession, multiUpstream, () -> true);
        check(prefEntry.selectedVariant != null && prefEntry.selectedVariant.height == 720
            && prefEntry.diagnostics().contains("720P"),
            "SourceCastProxy.prepare uses session.preferredHlsHeight and reports selectedVariant in diagnostics");
        prefEntry.revoke();

        System.out.println("PASS SourceCastProxyTest checks=" + checks + " hlsUnwrap=true aes128Decrypt=true fakeHeaderStrip=true mp4Range=true dlnaAndBrowserSockets=true hlsDidl=true hlsVariantSelector=true");
    }
}
