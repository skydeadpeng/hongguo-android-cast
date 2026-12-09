package io.github.jackotom.hongguo.android;

import android.content.Context;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * End-to-end offline JVM verification suite for P2 blockbuster features:
 * 1. SourceModulesHotUpdater (version ladder, SHA-256 verification, Rhino sandbox dry-run,
 *    tamper/adult-flip/top-level-fetch rejection, APK upgrade auto-pruning, reset).
 * 2. WebDavAutoSync (canonical fingerprint deduplication, 404 initial snapshot upload,
 *    bidirectional LWW pull-merge-push across TVBox/IPTV/25-source/guest stores, no-op skip).
 * 3. TvCastReceiver.Engine (SSDP M-SEARCH + DlnaDiscovery round-trip, UPnP description.xml,
 *    DlnaControl SOAP SetAVTransportURI/Play/Pause/Seek/Stop/GetPositionInfo/RenderingControl/ConnectionManager,
 *    loopback SSRF rejection) + PeerDirectCast (probe + hongguo/source/iptv/stream direct handoff)
 *    + TvBoxLanPushServer Hongguo share link extraction.
 */
public final class P2FeaturesTest {
    private static int passed = 0;

    private static void check(String name, boolean cond) {
        if (!cond) throw new AssertionError("FAIL: " + name);
        passed++;
        System.out.println("PASS " + name);
    }

    private static Context tempContext(File dir) {
        dir.mkdirs();
        return new Context() {
            @Override public File getFilesDir() { return dir; }
        };
    }

    public static void main(String[] args) throws Exception {
        testSourceModulesHotUpdater();
        testWebDavAutoSyncBidirectionalMerge();
        testDlnaDmrAndPeerDirectCastRoundTrip();
        testHongguoShareLinkExtraction();
        System.out.println("P2_FEATURES_TESTS_OK passed=" + passed);
    }

    // ==================== 1. SourceModulesHotUpdater ====================

    private static void testSourceModulesHotUpdater() throws Exception {
        check("compareVersions orders major.minor.patch and hot suffix accurately",
            SourceModulesHotUpdater.compareVersions("1.0.5", "1.0.4") > 0
                && SourceModulesHotUpdater.compareVersions("1.0.4-1", "1.0.4") > 0
                && SourceModulesHotUpdater.compareVersions("1.0.4", "1.0.4") == 0
                && SourceModulesHotUpdater.compareVersions("1.0.3", "1.0.4") < 0);

        File hotDir = Files.createTempDirectory("p2-hot-modules").toFile();
        Map<String, String> bundledVersions = new LinkedHashMap<>();
        bundledVersions.put("ikanbot", "1.0.4");
        bundledVersions.put("guipian", "1.0.1");
        bundledVersions.put("huangguo-video", "1.0.1");

        String validManifest = new JSONObject()
            .put("id", "ikanbot")
            .put("name", "爱看机器人")
            .put("version", "1.0.9")
            .put("description", "热更新测试源")
            .put("api", 1)
            .put("runtime", "js")
            .put("adult", false)
            .put("capabilities", new JSONArray(Arrays.asList("categories", "catalog", "search", "detail", "play")))
            .put("hosts", new JSONArray(Collections.singletonList("v.ikanbot.com")))
            .toString();
        String validRuntime = "module.exports = {\n"
            + "  categories: function() { return []; },\n"
            + "  search: function(kw, p) { return { items: [], hasMore: false }; },\n"
            + "  detail: function(id) { return { seriesId: id, title: 'T', episodes: [] }; },\n"
            + "  play: function(sid, eid) { return { url: 'https://v.ikanbot.com/a.m3u8' }; }\n"
            + "};\n";
        String validManifestSha = SourceModulesHotUpdater.sha256Hex(validManifest.getBytes(StandardCharsets.UTF_8));
        String validRuntimeSha = SourceModulesHotUpdater.sha256Hex(validRuntime.getBytes(StandardCharsets.UTF_8));

        // Build remote feed containing:
        // (a) valid ikanbot 1.0.9 upgrade
        // (b) older guipian 1.0.1 (should be skipped as up-to-date)
        // (c) tampered huangguo-video 1.0.5 with wrong runtime SHA-256 (must be rejected)
        // (d) adult-boundary flip on sorani (ordinary source claiming adult=true -> must be rejected)
        // (e) module attempting top-level host.fetch during load (must be rejected by Rhino dry-run)
        // (f) built-in "hongguo" (must be rejected)
        String adultFlipManifest = new JSONObject()
            .put("id", "sorani").put("name", "青空").put("version", "1.0.9")
            .put("api", 1).put("runtime", "js").put("adult", true)
            .put("hosts", new JSONArray(Collections.singletonList("api.sorani.cc"))).toString();
        String topFetchManifest = new JSONObject()
            .put("id", "modu").put("name", "魔都").put("version", "1.0.9")
            .put("api", 1).put("runtime", "js").put("adult", false)
            .put("hosts", new JSONArray(Collections.singletonList("caiji.moduapi.cc"))).toString();
        String topFetchRuntime = "host.fetchText({ url: 'https://caiji.moduapi.cc/' });\n"
            + "module.exports = { detail: function(){}, play: function(){} };\n";

        JSONArray remoteMods = new JSONArray()
            .put(new JSONObject()
                .put("id", "ikanbot").put("version", "1.0.9")
                .put("sha256", new JSONObject().put("manifest.json", validManifestSha).put("runtime.js", validRuntimeSha))
                .put("manifestJson", validManifest).put("runtimeJs", validRuntime))
            .put(new JSONObject()
                .put("id", "guipian").put("version", "1.0.1")
                .put("sha256", new JSONObject().put("manifest.json", validManifestSha).put("runtime.js", validRuntimeSha))
                .put("manifestJson", validManifest).put("runtimeJs", validRuntime))
            .put(new JSONObject()
                .put("id", "huangguo-video").put("version", "1.0.5")
                .put("sha256", new JSONObject().put("manifest.json", validManifestSha).put("runtime.js", "0".repeat(64)))
                .put("manifestJson", validManifest).put("runtimeJs", validRuntime))
            .put(new JSONObject()
                .put("id", "sorani").put("version", "1.0.9")
                .put("sha256", new JSONObject()
                    .put("manifest.json", SourceModulesHotUpdater.sha256Hex(adultFlipManifest.getBytes(StandardCharsets.UTF_8)))
                    .put("runtime.js", validRuntimeSha))
                .put("manifestJson", adultFlipManifest).put("runtimeJs", validRuntime))
            .put(new JSONObject()
                .put("id", "modu").put("version", "1.0.9")
                .put("sha256", new JSONObject()
                    .put("manifest.json", SourceModulesHotUpdater.sha256Hex(topFetchManifest.getBytes(StandardCharsets.UTF_8)))
                    .put("runtime.js", SourceModulesHotUpdater.sha256Hex(topFetchRuntime.getBytes(StandardCharsets.UTF_8))))
                .put("manifestJson", topFetchManifest).put("runtimeJs", topFetchRuntime))
            .put(new JSONObject()
                .put("id", "hongguo").put("version", "9.9.9")
                .put("sha256", new JSONObject().put("manifest.json", validManifestSha).put("runtime.js", validRuntimeSha))
                .put("manifestJson", validManifest).put("runtimeJs", validRuntime));

        JSONObject feed = new JSONObject()
            .put("schema", 1)
            .put("updatedAt", "2026-12-08T12:00:00Z")
            .put("modules", remoteMods);

        JSONObject result = SourceModulesHotUpdater.checkAndApply(
            hotDir,
            bundledVersions,
            (url, maxBytes) -> feed.toString().getBytes(StandardCharsets.UTF_8)
        );

        check("HotUpdater applies only verified ikanbot 1.0.9 and rejects tampered/forbidden modules",
            result.getInt("updatedCount") == 1
                && result.getInt("skippedUpToDate") == 1
                && result.getInt("rejectedCount") == 4
                && result.getInt("activeCount") == 1);

        String[] loadedHot = SourceModulesHotUpdater.readVerifiedHotBundle(hotDir, "ikanbot", "1.0.4");
        check("readVerifiedHotBundle returns exact verified manifest and runtime",
            loadedHot != null && loadedHot[0].contains("\"1.0.9\"") && loadedHot[1].contains("v.ikanbot.com/a.m3u8"));

        // Corrupt on-disk runtime.js and verify automatic fallback to null (bundled asset)
        Files.writeString(new File(new File(hotDir, "ikanbot"), "runtime.js").toPath(), "// corrupted!", StandardCharsets.UTF_8);
        check("Corrupted on-disk hot module is rejected and pruned automatically",
            SourceModulesHotUpdater.readVerifiedHotBundle(hotDir, "ikanbot", "1.0.4") == null);

        // Re-apply valid update, then simulate APK upgrade where bundled version becomes 1.1.0 (> 1.0.9)
        SourceModulesHotUpdater.checkAndApply(hotDir, bundledVersions, (u, m) -> feed.toString().getBytes(StandardCharsets.UTF_8));
        check("APK upgrade with newer bundled version (1.1.0 >= 1.0.9) supersedes and prunes stale hot module",
            SourceModulesHotUpdater.readVerifiedHotBundle(hotDir, "ikanbot", "1.1.0") == null
                && !new File(hotDir, "ikanbot").exists());

        // Re-apply and test explicit resetAll
        SourceModulesHotUpdater.checkAndApply(hotDir, bundledVersions, (u, m) -> feed.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject resetSt = SourceModulesHotUpdater.resetAll(hotDir, bundledVersions);
        check("resetAll removes all hot overrides cleanly",
            resetSt.getInt("activeCount") == 0 && !hotDir.exists());
    }

    // ==================== 2. WebDavAutoSync Bidirectional Merge ====================

    private static void testWebDavAutoSyncBidirectionalMerge() throws Exception {
        // Test canonicalFingerprint ignores exportedAt / appVersion
        JSONObject b1 = new JSONObject()
            .put("schemaVersion", 3)
            .put("exportedAt", 1000L)
            .put("appVersion", "0.13.25")
            .put("sourceFavorites", new JSONArray().put(new JSONObject().put("key", "modu:1").put("addedAt", 500L)));
        JSONObject b2 = new JSONObject()
            .put("appVersion", "0.13.26")
            .put("exportedAt", 9999999L)
            .put("schemaVersion", 3)
            .put("sourceFavorites", new JSONArray().put(new JSONObject().put("addedAt", 500L).put("key", "modu:1")));
        check("canonicalFingerprint is key-order independent and ignores volatile exportedAt/appVersion",
            WebDavAutoSync.canonicalFingerprint(b1).equals(WebDavAutoSync.canonicalFingerprint(b2)));

        // Spin up local HTTP WebDAV server
        AtomicReference<String> cloudPayload = new AtomicReference<>("");
        AtomicInteger putCount = new AtomicInteger(0);
        try (ServerSocket ss = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Thread davThread = new Thread(() -> {
                while (!ss.isClosed()) {
                    try (Socket s = ss.accept()) {
                        s.setSoTimeout(3000);
                        BufferedInputStream in = new BufferedInputStream(s.getInputStream());
                        StringBuilder hdr = new StringBuilder();
                        int c;
                        while ((c = in.read()) != -1) {
                            hdr.append((char) c);
                            int len = hdr.length();
                            if (len >= 4 && hdr.substring(len - 4).equals("\r\n\r\n")) break;
                        }
                        String[] lines = hdr.toString().split("\r\n");
                        if (lines.length == 0) continue;
                        String method = lines[0].split(" ")[0];
                        int contentLen = 0;
                        for (int i = 1; i < lines.length; i++) {
                            int idx = lines[i].indexOf(':');
                            if (idx > 0 && "content-length".equalsIgnoreCase(lines[i].substring(0, idx).trim())) {
                                contentLen = Integer.parseInt(lines[i].substring(idx + 1).trim());
                            }
                        }
                        byte[] body = new byte[contentLen];
                        int off = 0;
                        while (off < contentLen) {
                            int n = in.read(body, off, contentLen - off);
                            if (n < 0) break;
                            off += n;
                        }
                        OutputStream out = s.getOutputStream();
                        if ("HEAD".equals(method)) {
                            if (cloudPayload.get().isEmpty()) {
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                            } else {
                                byte[] bytes = cloudPayload.get().getBytes(StandardCharsets.UTF_8);
                                out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + bytes.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                            }
                        } else if ("GET".equals(method)) {
                            byte[] bytes = cloudPayload.get().getBytes(StandardCharsets.UTF_8);
                            out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + bytes.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                            out.write(bytes);
                        } else if ("PUT".equals(method)) {
                            cloudPayload.set(new String(body, StandardCharsets.UTF_8));
                            putCount.incrementAndGet();
                            out.write("HTTP/1.1 201 Created\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                        } else {
                            out.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                        }
                        out.flush();
                    } catch (Exception ignored) {}
                }
            }, "p2-mock-webdav");
            davThread.setDaemon(true);
            davThread.start();

            File appDir = Files.createTempDirectory("p2-autosync-app").toFile();
            Context ctx = tempContext(appDir);
            TvBoxPanVault.init(ctx);
            TvBoxStore store = TvBoxStore.shared(ctx);
            String davUrl = "http://127.0.0.1:" + port + "/dav/hongguo/";
            store.saveWebDavConfig(davUrl, "user", "secret", false, Boolean.TRUE, true);
            check("TvBoxStore reports autoSync enabled", store.isWebDavAutoSyncEnabled());

            // Seed local favorite + older watch progress
            store.toggleFavorite(new JSONObject()
                .put("siteKey", "s1").put("siteName", "站1").put("vodId", "local_fav").put("vodName", "本地收藏剧"));
            store.recordHistory(new JSONObject()
                .put("siteKey", "s1").put("siteName", "站1").put("vodId", "shared_ep").put("vodName", "追更剧")
                .put("epIndex", 0).put("epName", "第1集").put("positionMs", 15_000L).put("durationMs", 120_000L));
            SourceFavoritesStore.toggle(ctx, "ikanbot", "ik_100", "本地外源收藏", "", 12);

            // Sync 1: Remote is 404 -> initial upload
            JSONObject sync1 = WebDavAutoSync.syncNow(ctx, true, "测试首传", true);
            check("First auto-sync uploads initial schema v3 snapshot when remote is 404",
                sync1.getBoolean("ok") && !sync1.getBoolean("pulledRemote") && sync1.getBoolean("uploaded") && putCount.get() == 1);

            // Sync 2: Immediately re-running with zero changes skips redundant PUT
            JSONObject sync2 = WebDavAutoSync.syncNow(ctx, true, "测试去重", true);
            check("Second auto-sync with identical converged state skips redundant PUT upload",
                sync2.getBoolean("ok") && sync2.getBoolean("pulledRemote") && !sync2.getBoolean("uploaded") && putCount.get() == 1);

            // Simulate another device (e.g. TV) uploading newer episode progress + a TV favorite to cloud
            JSONObject cloudDoc = new JSONObject(cloudPayload.get());
            JSONObject cloudTvBox = cloudDoc.getJSONObject("tvbox");
            cloudTvBox.getJSONArray("favorites").put(new JSONObject()
                .put("id", "s2::tv_fav")
                .put("siteKey", "s2").put("siteName", "站2").put("vodId", "tv_fav").put("vodName", "电视新增收藏")
                .put("addedAt", System.currentTimeMillis() + 50_000L));
            JSONArray cloudHist = cloudTvBox.getJSONArray("history");
            for (int i = 0; i < cloudHist.length(); i++) {
                JSONObject h = cloudHist.getJSONObject(i);
                if ("shared_ep".equals(h.optString("vodId"))) {
                    h.put("epIndex", 4).put("epName", "第5集").put("positionMs", 88_000L)
                        .put("updatedAt", System.currentTimeMillis() + 60_000L);
                }
            }
            // Meanwhile, phone adds another local external favorite before syncing
            SourceFavoritesStore.toggle(ctx, "modu", "md_200", "手机新增外源收藏", "", 24);
            cloudPayload.set(cloudDoc.toString(2));

            // Sync 3: Bidirectional LWW merge pulls TV's newer episode & favorite AND uploads merged union (with md_200) back!
            JSONObject sync3 = WebDavAutoSync.syncNow(ctx, true, "双向合并", true);
            check("Third auto-sync pulls remote updates, merges with new local edits, and uploads union",
                sync3.getBoolean("ok") && sync3.getBoolean("pulledRemote") && sync3.getBoolean("uploaded") && putCount.get() == 2);

            JSONObject updatedHist = store.getHistoryItem("s1", "shared_ep");
            check("Local history upgraded to TV's newer episode 5 at 88s via LWW",
                updatedHist != null && updatedHist.getInt("epIndex") == 4 && updatedHist.getLong("positionMs") == 88_000L);

            JSONObject finalCloud = new JSONObject(cloudPayload.get());
            String finalCloudStr = finalCloud.toString();
            check("Uploaded cloud snapshot preserves union of local_fav, tv_fav, ik_100, and md_200",
                finalCloudStr.contains("local_fav")
                    && finalCloudStr.contains("tv_fav")
                    && finalCloudStr.contains("ik_100")
                    && finalCloudStr.contains("md_200"));
        }
    }

    // ==================== 3. DLNA DMR + Hongguo Peer Direct Cast ====================

    private static void testDlnaDmrAndPeerDirectCastRoundTrip() throws Exception {
        String udn = "12345678-1234-1234-1234-123456789abc";
        AtomicReference<String> dmrState = new AtomicReference<>("NO_MEDIA_PRESENT");
        AtomicReference<String> dmrUri = new AtomicReference<>("");
        AtomicReference<String> dmrMeta = new AtomicReference<>("");
        AtomicReference<String> dmrTitle = new AtomicReference<>("");
        AtomicReference<Long> dmrPos = new AtomicReference<>(0L);
        AtomicReference<Long> dmrDur = new AtomicReference<>(180_000L);
        AtomicInteger dmrVol = new AtomicInteger(65);
        AtomicReference<Boolean> dmrMute = new AtomicReference<>(false);
        AtomicReference<JSONObject> lastPeerCast = new AtomicReference<>();

        TvCastReceiver.Controller ctrl = new TvCastReceiver.Controller() {
            @Override public void onDmrSetMedia(String uri, String meta, String title) {
                dmrUri.set(uri);
                dmrMeta.set(meta);
                dmrTitle.set(title);
                dmrPos.set(0L);
                dmrState.set("TRANSITIONING");
            }
            @Override public void onDmrPlay() { dmrState.set("PLAYING"); }
            @Override public void onDmrPause() { dmrState.set("PAUSED_PLAYBACK"); }
            @Override public void onDmrStop() { dmrState.set("STOPPED"); dmrPos.set(0L); }
            @Override public void onDmrSeek(long positionMs) { dmrPos.set(positionMs); }
            @Override public TvCastReceiver.DmrState onDmrQueryState() {
                return new TvCastReceiver.DmrState(
                    dmrState.get(), dmrUri.get(), dmrMeta.get(),
                    dmrPos.get(), dmrDur.get(), dmrVol.get(), dmrMute.get());
            }
            @Override public void onDmrSetVolume(int volume) { dmrVol.set(volume); }
            @Override public void onDmrSetMute(boolean muted) { dmrMute.set(muted); }
            @Override public String onPeerCast(JSONObject payload, String senderIp) {
                lastPeerCast.set(payload);
                return "accepted:" + payload.optString("kind");
            }
        };

        TvCastReceiver.Engine engine = new TvCastReceiver.Engine(udn, "红果 TV (客厅)", "0.13.26", ctrl, true);
        int port = engine.startHttp("192.168.1.88", 0);
        try {
            // 3A. SSDP M-SEARCH -> DlnaDiscovery.parseResponse compatibility
            String msearch = "M-SEARCH * HTTP/1.1\r\n"
                + "HOST: 239.255.255.250:1900\r\n"
                + "MAN: \"ssdp:discover\"\r\n"
                + "MX: 2\r\n"
                + "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n";
            String ssdpReply = TvCastReceiver.Engine.buildSsdpReply(msearch, "192.168.1.88", port, udn, "0.13.26");
            check("SSDP reply generated for MediaRenderer:1 M-SEARCH", ssdpReply != null);
            byte[] ssdpBytes = ssdpReply.getBytes(StandardCharsets.US_ASCII);
            URI parsedLocation = DlnaDiscovery.parseResponse(ssdpBytes, ssdpBytes.length, "192.168.1.88");
            check("DlnaDiscovery.parseResponse accepts TvCastReceiver SSDP packet",
                parsedLocation != null
                    && ("http://192.168.1.88:" + port + "/dmr/description.xml").equals(parsedLocation.toASCIIString()));

            // Loopback transport adapter forwarding 192.168.1.88:<port> to 127.0.0.1:<port>
            DlnaNetwork.Transport loopbackTransport = (uri, method, headers, body, timeoutMs) -> {
                byte[] payload = body == null ? new byte[0] : body;
                try (Socket sock = new Socket()) {
                    sock.connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), uri.getPort()), timeoutMs);
                    sock.setSoTimeout(timeoutMs);
                    StringBuilder req = new StringBuilder(method).append(' ').append(uri.getRawPath())
                        .append(" HTTP/1.1\r\nHost: ").append(uri.getHost()).append(':').append(uri.getPort())
                        .append("\r\nConnection: close\r\nContent-Length: ").append(payload.length).append("\r\n");
                    for (Map.Entry<String, String> h : headers.entrySet()) {
                        req.append(h.getKey()).append(": ").append(h.getValue()).append("\r\n");
                    }
                    req.append("\r\n");
                    OutputStream out = sock.getOutputStream();
                    out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
                    if (payload.length > 0) out.write(payload);
                    out.flush();
                    return DlnaNetwork.readResponse(sock.getInputStream(), DlnaNetwork.MAX_BODY);
                }
            };

            // 3B. UPnP description.xml -> DlnaDiscovery.parseDescription compatibility
            DlnaNetwork.Response descResp = loopbackTransport.exchange(parsedLocation, "GET", Collections.emptyMap(), null, 3000);
            DlnaDevice device = DlnaDiscovery.parseDescription(descResp.body, parsedLocation, "192.168.1.88");
            check("DlnaDiscovery.parseDescription parses TvCastReceiver into valid DlnaDevice",
                "红果 TV (客厅)".equals(device.name)
                    && ("uuid:" + udn).equals(device.id)
                    && device.controlUri.toASCIIString().endsWith("/dmr/control/avtransport"));

            // 3C. Full DlnaControl SOAP round-trip
            DlnaControl control = new DlnaControl(device, loopbackTransport);
            String streamUrl = "http://192.168.1.25:43210/cast/ep1.m3u8";
            control.setMedia(streamUrl, "霸总短剧 · 第1集");
            check("DMR extracts DIDL-Lite dc:title and CurrentURI on SetAVTransportURI",
                streamUrl.equals(dmrUri.get()) && "霸总短剧 · 第1集".equals(dmrTitle.get()));

            control.play();
            DlnaControl.Status stPlaying = control.status();
            check("DlnaControl.play + status() returns PLAYING and TrackDuration 180s",
                "PLAYING".equals(stPlaying.state) && streamUrl.equals(stPlaying.mediaUri) && stPlaying.durationMs == 180_000L);

            control.seek(125_000L);
            control.pause();
            DlnaControl.Status stPaused = control.status();
            check("DlnaControl.seek(125s) + pause() round-trips RelTime=00:02:05 and PAUSED_PLAYBACK",
                "PAUSED_PLAYBACK".equals(stPaused.state) && stPaused.positionMs == 125_000L);

            control.stop();
            DlnaControl.Status stStopped = control.status();
            check("DlnaControl.stop() transitions DMR to STOPPED",
                "STOPPED".equals(stStopped.state) && stStopped.positionMs == 0L);

            // 3D. RenderingControl & ConnectionManager SOAP verification
            URI rcUri = URI.create("http://192.168.1.88:" + port + "/dmr/control/rendering");
            String setVolSoap = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body>"
                + "<u:SetVolume xmlns:u=\"urn:schemas-upnp-org:service:RenderingControl:1\">"
                + "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>88</DesiredVolume>"
                + "</u:SetVolume></s:Body></s:Envelope>";
            Map<String, String> rcHdrs = new LinkedHashMap<>();
            rcHdrs.put("Content-Type", "text/xml; charset=\"utf-8\"");
            rcHdrs.put("SOAPAction", "\"urn:schemas-upnp-org:service:RenderingControl:1#SetVolume\"");
            DlnaNetwork.Response rcResp = loopbackTransport.exchange(rcUri, "POST", rcHdrs, setVolSoap.getBytes(StandardCharsets.UTF_8), 3000);
            check("RenderingControl SetVolume updates TV volume to 88", rcResp.status == 200 && dmrVol.get() == 88);

            URI cmUri = URI.create("http://192.168.1.88:" + port + "/dmr/control/connection");
            String protoSoap = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body>"
                + "<u:GetProtocolInfo xmlns:u=\"urn:schemas-upnp-org:service:ConnectionManager:1\"/>"
                + "</s:Body></s:Envelope>";
            Map<String, String> cmHdrs = new LinkedHashMap<>();
            cmHdrs.put("Content-Type", "text/xml; charset=\"utf-8\"");
            cmHdrs.put("SOAPAction", "\"urn:schemas-upnp-org:service:ConnectionManager:1#GetProtocolInfo\"");
            DlnaNetwork.Response cmResp = loopbackTransport.exchange(cmUri, "POST", cmHdrs, protoSoap.getBytes(StandardCharsets.UTF_8), 3000);
            String cmText = new String(cmResp.body, StandardCharsets.UTF_8);
            check("ConnectionManager GetProtocolInfo advertises HLS and MP4 Sink protocols",
                cmResp.status == 200 && cmText.contains("application/vnd.apple.mpegurl") && cmText.contains("video/mp4"));

            // 3E. Dedicated UDP discovery (bypasses UDP 1900 conflict with TV built-in DLNA) + PeerDirectCast handoff
            int udpPort = engine.startPeerUdp(null, 0);
            check("TvCastReceiver dedicated UDP discovery port binds cleanly", udpPort > 0);
            try ( java.net.DatagramSocket ds = new java.net.DatagramSocket() ) {
                ds.setSoTimeout(2000);
                byte[] magic = PeerDirectCast.DISCOVER_REQ_MAGIC.getBytes(StandardCharsets.US_ASCII);
                java.net.DatagramPacket probePkt = new java.net.DatagramPacket(
                    magic, magic.length, InetAddress.getByName("127.0.0.1"), udpPort);
                ds.send(probePkt);
                byte[] rbuf = new byte[1024];
                java.net.DatagramPacket replyPkt = new java.net.DatagramPacket(rbuf, rbuf.length);
                ds.receive(replyPkt);
                int announcedHttpPort = PeerDirectCast.parseUdpAnnouncementPort(
                    replyPkt.getData(), replyPkt.getOffset(), replyPkt.getLength());
                check("Dedicated UDP discovery returns exact TvCastReceiver HTTP port without needing SSDP 1900",
                    announcedHttpPort == port);
            }

            PeerDirectCast.PeerTarget peer = PeerDirectCast.probeHostPort("127.0.0.1", port, true);
            check("PeerDirectCast.probeHostPort identifies Hongguo TV peer and capabilities",
                peer != null
                    && "红果 TV (客厅)".equals(peer.name)
                    && peer.supports("hongguo") && peer.supports("source") && peer.supports("iptv") && peer.supports("stream"));

            JSONObject series = new JSONObject().put("seriesId", "740000123456").put("title", "直投测试短剧");
            JSONObject ep1 = new JSONObject().put("vid", "v1_ep1").put("index", 1);
            JSONObject ep2 = new JSONObject().put("vid", "v1_ep2").put("index", 2);
            JSONObject hgRes = PeerDirectCast.sendHongguoDrama(
                peer, series, ep2, Arrays.asList(ep1, ep2), 42_000L, "1080p", 1.25, true, true, true);
            check("PeerDirectCast.sendHongguoDrama hands off full queue + 42s resume position + danmaku state",
                hgRes.getBoolean("ok")
                    && "hongguo".equals(lastPeerCast.get().getString("kind"))
                    && lastPeerCast.get().getLong("positionMs") == 42_000L
                    && lastPeerCast.get().getBoolean("danmaku")
                    && lastPeerCast.get().getJSONArray("episodes").length() == 2);

            JSONObject srcRes = PeerDirectCast.sendExternalSource(
                peer, "ikanbot:movie_99", "外源直投电影", "https://img.example.com/a.jpg", 3, "ep_3", 61_000L, true);
            check("PeerDirectCast.sendExternalSource splits sourceId:rawSeriesId cleanly",
                srcRes.getBoolean("ok")
                    && "ikanbot".equals(lastPeerCast.get().getString("sourceId"))
                    && "movie_99".equals(lastPeerCast.get().getString("rawSeriesId"))
                    && lastPeerCast.get().getInt("episodeIndex") == 3);

            JSONObject iptvRes = PeerDirectCast.sendIptvChannel(
                peer, "CCTV-1 综合", "央视", Arrays.asList("https://live.example.com/cctv1.m3u8", "http://192.168.1.1:4022/udp/239.1.1.1:5000"), true);
            check("PeerDirectCast.sendIptvChannel transfers multi-line live stream URLs",
                iptvRes.getBoolean("ok")
                    && "CCTV-1 综合".equals(lastPeerCast.get().getString("channelName"))
                    && lastPeerCast.get().getJSONArray("urls").length() == 2);

            boolean blockedLoopbackDirect = false;
            try {
                PeerDirectCast.sendDirectStream(peer, "测试", "第1集", "http://127.0.0.1:9978/proxy?do=ali", 0L, false);
            } catch (IOException expected) {
                blockedLoopbackDirect = true;
            }
            check("PeerDirectCast blocks loopback stream URLs in production mode", blockedLoopbackDirect);
        } finally {
            engine.stop();
        }
    }

    // ==================== 4. QR Companion Share-Link & Short-URL Extraction ====================

    private static void testHongguoShareLinkExtraction() throws Exception {
        check("extractHongguoSeriesId parses plain numeric ID",
            "7412345678901234567".equals(TvBoxLanPushServer.extractHongguoSeriesId("  7412345678901234567 ")));
        check("extractHongguoSeriesId parses /player/<id>/<token> share text",
            "7398765432109876".equals(TvBoxLanPushServer.extractHongguoSeriesId("看这部超爽短剧 https://www.hongguoduanju.com/player/7398765432109876/v1_abcdef123")));
        check("extractHongguoSeriesId parses ?video_series_id= query link",
            "720011223344".equals(TvBoxLanPushServer.extractHongguoSeriesId("https://hongguoduanju.com/share?video_series_id=720011223344&from=app")));
        check("extractHongguoSeriesId parses URL-encoded dragon1967://...book_id= deep link",
            "7455667788990011223".equals(TvBoxLanPushServer.extractHongguoSeriesId(
                "https://changdunovel.com/land?schema=dragon1967%3A%2F%2Fpay_short_video%3Fbook_id%3D7455667788990011223%26source%3Dshare")));
        check("extractHongguoSeriesId rejects non-drama garbage text",
            TvBoxLanPushServer.extractHongguoSeriesId("https://example.com/not-a-drama").isEmpty());

        // Mock short-link HTTP redirect server (simulating novelquickapp.com/s/<code>/ & changdunovel.com/t/<token>)
        try (java.net.ServerSocket mockShort = new java.net.ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))) {
            int sp = mockShort.getLocalPort();
            Thread srv = new Thread(() -> {
                while (!mockShort.isClosed()) {
                    try (Socket cli = mockShort.accept()) {
                        cli.setSoTimeout(2000);
                        java.io.BufferedReader br = new java.io.BufferedReader(
                            new java.io.InputStreamReader(cli.getInputStream(), StandardCharsets.ISO_8859_1));
                        String reqLine = br.readLine();
                        if (reqLine == null) continue;
                        String h;
                        while ((h = br.readLine()) != null && !h.isEmpty()) { /* drain headers */ }
                        OutputStream out = cli.getOutputStream();
                        if (reqLine.contains("/s/app_deeplink/")) {
                            String resp = "HTTP/1.1 302 Found\r\n"
                                + "Location: dragon1967://pay_short_video?book_id=7488990011223344556&enter_from=share\r\n"
                                + "Content-Length: 0\r\nConnection: close\r\n\r\n";
                            out.write(resp.getBytes(StandardCharsets.US_ASCII));
                        } else if (reqLine.contains("/t/two_hop")) {
                            String resp = "HTTP/1.1 302 Found\r\n"
                                + "Location: /h5/landing\r\n"
                                + "Content-Length: 0\r\nConnection: close\r\n\r\n";
                            out.write(resp.getBytes(StandardCharsets.US_ASCII));
                        } else if (reqLine.contains("/h5/landing")) {
                            byte[] html = "<html><head><title>测试短剧</title></head><body><script>window.__DATA__={\"book_id\":\"7477665544332211000\"};</script></body></html>"
                                .getBytes(StandardCharsets.UTF_8);
                            String hdr = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "
                                + html.length + "\r\nConnection: close\r\n\r\n";
                            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                            out.write(html);
                        } else {
                            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                        }
                        out.flush();
                    } catch (IOException ignored) {
                        break;
                    }
                }
            }, "mock-short-share-srv");
            srv.setDaemon(true);
            srv.start();

            TvBoxLanPushServer.ShareResolution r1 = TvBoxLanPushServer.resolveHongguoShareInput(
                "《家里家外》太上头了，快来红果免费短剧看全集！http://127.0.0.1:" + sp + "/s/app_deeplink/。", true);
            check("resolveHongguoShareInput resolves short share URL 302 -> dragon1967://...book_id=",
                "7488990011223344556".equals(r1.seriesId));

            TvBoxLanPushServer.ShareResolution r2 = TvBoxLanPushServer.resolveHongguoShareInput(
                "复制口令打开 http://127.0.0.1:" + sp + "/t/two_hop 看全集", true);
            check("resolveHongguoShareInput resolves multi-hop 302 -> SSR HTML book_id",
                "7477665544332211000".equals(r2.seriesId));

            TvBoxLanPushServer.ShareResolution blocked = TvBoxLanPushServer.resolveHongguoShareInput(
                "http://127.0.0.1:" + sp + "/s/app_deeplink/", false);
            check("resolveHongguoShareInput blocks loopback/LAN SSRF in production mode",
                blocked.seriesId.isEmpty());

            TvBoxLanPushServer.ShareResolution titleOnly = TvBoxLanPushServer.resolveHongguoShareInput(
                "打开红果免费短剧搜索《好一个乖乖女》看大结局", false);
            check("resolveHongguoShareInput extracts《剧名》for pure text share口令 fallback",
                titleOnly.seriesId.isEmpty() && "好一个乖乖女".equals(titleOnly.dramaTitle));
        }
    }
}
