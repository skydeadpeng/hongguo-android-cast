package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Phone-to-TV direct cast client for Hongguo TV peers discovered on the same private LAN.
 * Combines three zero-conflict discovery paths so Hongguo TV is always found even when the TV ROM's
 * built-in system DLNA daemon occupies UDP 1900 or the router filters IGMP multicast:
 * 1. Dedicated UDP discovery port 49151 (multicast + subnet directed broadcast + 255.255.255.255);
 * 2. Co-probing Hongguo's deterministic HTTP ports (49152..49155) on every DLNA device IP;
 * 3. Instant last-known TV IP re-probe + bounded /24 TCP :49152 sweep fallback.
 */
final class PeerDirectCast {
    static final String INFO_PATH = "/hongguo-peer/info";
    static final String CAST_PATH = "/hongguo-peer/cast";
    static final int PEER_UDP_PORT = 49151;
    static final int DEFAULT_HTTP_PORT = 49152;
    static final int[] PEER_HTTP_PORTS = {49152, 49153, 49154, 49155};
    static final String DISCOVER_REQ_MAGIC = "HONGGUO_PEER_DISCOVER_V1";

    private static final String PREFS_NAME = "hongguo_peer_cast_v1";
    private static final int PROBE_TIMEOUT_MS = 1600;
    private static final int CAST_TIMEOUT_MS = 5000;
    private static final int SWEEP_CONNECT_TIMEOUT_MS = 650;
    private static final int MAX_RESPONSE_BYTES = 128 * 1024;

    static final class PeerTarget {
        final String host;
        final int port;
        final String name;
        final String udn;
        final String version;
        final Set<String> capabilities;

        PeerTarget(String host, int port, String name, String udn, String version, Set<String> capabilities) {
            this.host = host;
            this.port = port;
            this.name = name == null || name.isEmpty() ? "红果 TV" : name;
            this.udn = udn == null ? "" : udn;
            this.version = version == null ? "" : version;
            this.capabilities = capabilities == null ? Collections.emptySet() : Collections.unmodifiableSet(capabilities);
        }

        boolean supports(String capability) {
            return capability == null || capability.isEmpty() || capabilities.contains(capability);
        }

        String dedupKey() {
            return (udn != null && !udn.isEmpty()) ? udn : (host + ":" + port);
        }
    }

    private PeerDirectCast() {}

    static PeerTarget probeFromDlnaDevice(DlnaDevice device, boolean allowLoopbackForTest) {
        return probeFromDlnaDevice(null, device, allowLoopbackForTest);
    }

    static PeerTarget probeFromDlnaDevice(Context context, DlnaDevice device, boolean allowLoopbackForTest) {
        if (device == null || device.host == null) return null;
        int dlnaPort = (device.controlUri != null && device.controlUri.getPort() > 0)
            ? device.controlUri.getPort() : 80;
        Set<Integer> candidatePorts = new LinkedHashSet<>();
        // Probe Hongguo's deterministic port 49152 first so a slow third-party DLNA daemon on
        // another port never delays recognizing Hongguo TV on the same IP.
        candidatePorts.add(DEFAULT_HTTP_PORT);
        candidatePorts.add(dlnaPort);
        for (int p : PEER_HTTP_PORTS) {
            candidatePorts.add(p);
        }
        for (int port : candidatePorts) {
            if (port != dlnaPort && !canConnectTcp(device.host, port, 350)) continue;
            PeerTarget found = probeHostPort(device.host, port, allowLoopbackForTest);
            if (found != null) {
                rememberLastPeer(context, found);
                return found;
            }
        }
        return null;
    }

    /** Runs dedicated UDP 49151 broadcast/multicast discovery, cached last-IP probe, and bounded
     *  /24 TCP :49152 fallback sweep concurrently with standard SSDP discovery. */
    static void discoverPeers(Context context, String localWifiIpv4, int timeoutMs,
                              String requiredCap, Consumer<PeerTarget> onPeer,
                              BooleanSupplier cancelled) {
        if (localWifiIpv4 == null || !DlnaNetwork.isPrivateIpv4(localWifiIpv4) || onPeer == null) return;
        final BooleanSupplier isCancelled = cancelled != null ? cancelled : () -> false;
        if (isCancelled.getAsBoolean()) return;

        final Set<String> seenKeys = Collections.synchronizedSet(new HashSet<>());
        final Consumer<PeerTarget> emit = peer -> {
            if (peer == null || isCancelled.getAsBoolean()) return;
            if (requiredCap != null && !requiredCap.isEmpty() && !peer.supports(requiredCap)) return;
            rememberLastPeer(context, peer);
            if (seenKeys.add(peer.dedupKey())) {
                onPeer.accept(peer);
            }
        };

        // 1. Instant last-known TV IP probe (< 50ms when reconnecting to the living-room TV)
        Thread cachedProbe = new Thread(() -> {
            if (context == null || isCancelled.getAsBoolean()) return;
            try {
                SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                String lastHost = prefs.getString("last_host", "");
                int lastPort = prefs.getInt("last_port", DEFAULT_HTTP_PORT);
                if (lastHost != null && DlnaNetwork.isPrivateIpv4(lastHost)) {
                    Set<Integer> ports = new LinkedHashSet<>();
                    if (lastPort > 0 && lastPort <= 65535) ports.add(lastPort);
                    ports.add(DEFAULT_HTTP_PORT);
                    ports.add(DEFAULT_HTTP_PORT + 1);
                    for (int p : ports) {
                        if (isCancelled.getAsBoolean()) return;
                        if (canConnectTcp(lastHost, p, 320)) {
                            PeerTarget t = probeHostPort(lastHost, p, false);
                            if (t != null) { emit.accept(t); return; }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }, "hongguo-peer-last-ip");
        cachedProbe.setDaemon(true);
        cachedProbe.start();

        // 2. Dedicated UDP 49151 discovery (multicast + subnet directed broadcast + global broadcast)
        Thread udpTask = new Thread(() -> runUdpDiscovery(localWifiIpv4, Math.min(Math.max(800, timeoutMs), 3200), emit, isCancelled),
            "hongguo-peer-udp-discover");
        udpTask.setDaemon(true);
        udpTask.start();

        // 3. Router multicast/broadcast isolation fallback: sweep /24 subnet on TCP :49152
        // Uses 650ms connect timeout to accommodate 802.11 Wi-Fi DTIM power-save wakeup (~300-500ms),
        // probing common home DHCP ranges (.2-.40, .100-.160) first so living-room TVs appear in <0.5s.
        Thread sweepTask = new Thread(() -> {
            try { Thread.sleep(150L); } catch (InterruptedException e) { return; }
            if (isCancelled.getAsBoolean() || !seenKeys.isEmpty()) return;
            int lastDot = localWifiIpv4.lastIndexOf('.');
            if (lastDot <= 0) return;
            final String prefix = localWifiIpv4.substring(0, lastDot + 1);
            List<Integer> orderedHosts = new ArrayList<>(254);
            for (int h = 2; h <= 40; h++) orderedHosts.add(h);
            for (int h = 100; h <= 160; h++) orderedHosts.add(h);
            orderedHosts.add(1);
            for (int h = 41; h <= 99; h++) orderedHosts.add(h);
            for (int h = 161; h <= 254; h++) orderedHosts.add(h);

            ExecutorService pool = Executors.newFixedThreadPool(12, r -> {
                Thread t = new Thread(r, "hongguo-peer-sweep");
                t.setDaemon(true);
                return t;
            });
            try {
                List<Future<?>> futures = new ArrayList<>(254);
                for (int hostNum : orderedHosts) {
                    final String candidateIp = prefix + hostNum;
                    if (candidateIp.equals(localWifiIpv4)) continue;
                    futures.add(pool.submit(() -> {
                        if (isCancelled.getAsBoolean()) return;
                        PeerTarget found = probeHostPort(candidateIp, DEFAULT_HTTP_PORT, SWEEP_CONNECT_TIMEOUT_MS, false);
                        if (found != null) emit.accept(found);
                    }));
                }
                long waitMs = Math.max(1500L, Math.min(5200L, timeoutMs));
                long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs);
                for (Future<?> f : futures) {
                    if (isCancelled.getAsBoolean()) break;
                    long rem = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                    if (rem <= 0) break;
                    try { f.get(rem, TimeUnit.MILLISECONDS); } catch (Exception ignored) {}
                }
            } finally {
                pool.shutdownNow();
            }
        }, "hongguo-peer-subnet-sweep");
        sweepTask.setDaemon(true);
        sweepTask.start();
    }

    private static void runUdpDiscovery(String localWifiIpv4, int budgetMs,
                                        Consumer<PeerTarget> emit, BooleanSupplier isCancelled) {
        byte[] reqBytes = DISCOVER_REQ_MAGIC.getBytes(StandardCharsets.US_ASCII);
        Set<String> targets = new LinkedHashSet<>();
        targets.add("239.255.255.250");
        int dot = localWifiIpv4.lastIndexOf('.');
        if (dot > 0) targets.add(localWifiIpv4.substring(0, dot + 1) + "255");
        try {
            NetworkInterface nif = NetworkInterface.getByInetAddress(InetAddress.getByName(localWifiIpv4));
            if (nif != null) {
                for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    InetAddress bcast = ia.getBroadcast();
                    if (bcast instanceof Inet4Address) {
                        String bIp = bcast.getHostAddress();
                        if (bIp != null && !bIp.isEmpty()) targets.add(bIp);
                    }
                }
            }
        } catch (Exception ignored) {}
        targets.add("255.255.255.255");

        Set<String> probedEndpoints = new HashSet<>();
        try (DatagramSocket ds = new DatagramSocket(new InetSocketAddress(InetAddress.getByName(localWifiIpv4), 0))) {
            ds.setBroadcast(true);
            sendUdpBursts(ds, reqBytes, targets, PEER_UDP_PORT);
            long start = System.nanoTime();
            long deadline = start + TimeUnit.MILLISECONDS.toNanos(budgetMs);
            boolean resent = false;
            byte[] buf = new byte[2048];
            while (!isCancelled.getAsBoolean() && System.nanoTime() < deadline) {
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                if (!resent && elapsedMs >= 550L) {
                    resent = true;
                    sendUdpBursts(ds, reqBytes, targets, PEER_UDP_PORT);
                }
                long remMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (remMs <= 0) break;
                ds.setSoTimeout((int) Math.max(80L, Math.min(260L, remMs)));
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                try {
                    ds.receive(pkt);
                } catch (SocketTimeoutException idle) {
                    continue;
                }
                InetAddress sender = pkt.getAddress();
                if (!(sender instanceof Inet4Address)) continue;
                String senderIp = sender.getHostAddress();
                if (!DlnaNetwork.isPrivateIpv4(senderIp)) continue;
                int port = parseUdpAnnouncementPort(pkt.getData(), pkt.getOffset(), pkt.getLength());
                if (port <= 0) continue;
                String ep = senderIp + ":" + port;
                if (!probedEndpoints.add(ep)) continue;
                PeerTarget verified = probeHostPort(senderIp, port, false);
                if (verified != null) emit.accept(verified);
            }
        } catch (Exception ignored) {}
    }

    private static void sendUdpBursts(DatagramSocket ds, byte[] payload, Set<String> targetIps, int port) {
        for (String ip : targetIps) {
            try {
                DatagramPacket p = new DatagramPacket(payload, payload.length, InetAddress.getByName(ip), port);
                ds.send(p);
            } catch (Exception ignored) {}
        }
    }

    static int parseUdpAnnouncementPort(byte[] data, int offset, int length) {
        try {
            String text = new String(data, offset, length, StandardCharsets.UTF_8).trim();
            if (!text.startsWith("{")) return 0;
            JSONObject obj = new JSONObject(text);
            if (!obj.optBoolean("ok", false) || !"hongguo-tv".equals(obj.optString("app", ""))) return 0;
            int port = obj.optInt("port", 0);
            return (port > 0 && port <= 65535) ? port : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private static boolean canConnectTcp(String ipv4, int port, int timeoutMs) {
        try {
            String[] parts = ipv4.split("\\.");
            if (parts.length != 4) return false;
            byte[] raw = new byte[4];
            for (int i = 0; i < 4; i++) raw[i] = (byte) Integer.parseInt(parts[i]);
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(InetAddress.getByAddress(raw), port), timeoutMs);
                return true;
            }
        } catch (Exception e) {
            return false;
        }
    }

    private static void rememberLastPeer(Context context, PeerTarget peer) {
        if (context == null || peer == null || !DlnaNetwork.isPrivateIpv4(peer.host)) return;
        try {
            SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().putString("last_host", peer.host).putInt("last_port", peer.port).apply();
        } catch (Throwable ignored) {}
    }

    static PeerTarget probeHostPort(String host, int port, boolean allowLoopbackForTest) {
        return probeHostPort(host, port, PROBE_TIMEOUT_MS, allowLoopbackForTest);
    }

    static PeerTarget probeHostPort(String host, int port, int connectTimeoutMs, boolean allowLoopbackForTest) {
        try {
            validatePeerEndpoint(host, port, allowLoopbackForTest);
            JSONObject res = exchangeJson(host, port, "GET", INFO_PATH, null, connectTimeoutMs, PROBE_TIMEOUT_MS, allowLoopbackForTest);
            if (!res.optBoolean("ok", false) || !"hongguo-tv".equals(res.optString("app", ""))) {
                return null;
            }
            Set<String> caps = new LinkedHashSet<>();
            JSONArray arr = res.optJSONArray("capabilities");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String c = arr.optString(i, "").trim();
                    if (!c.isEmpty()) caps.add(c);
                }
            }
            return new PeerTarget(
                host,
                port,
                res.optString("name", "红果 TV").trim(),
                res.optString("udn", "").trim(),
                res.optString("version", "").trim(),
                caps
            );
        } catch (Exception ignored) {
            return null;
        }
    }

    static JSONObject sendHongguoDrama(PeerTarget target, JSONObject series, JSONObject episode,
                                       List<JSONObject> queue, long positionMs, String quality,
                                       double speed, boolean autoplay, boolean allowLoopbackForTest) throws Exception {
        return sendHongguoDrama(target, series, episode, queue, positionMs, quality, speed, autoplay, false, allowLoopbackForTest);
    }

    static JSONObject sendHongguoDrama(PeerTarget target, JSONObject series, JSONObject episode,
                                       List<JSONObject> queue, long positionMs, String quality,
                                       double speed, boolean autoplay, boolean danmaku,
                                       boolean allowLoopbackForTest) throws Exception {
        if (target == null) throw new IOException("直投目标设备不可用");
        if (series == null || episode == null || queue == null || queue.isEmpty()) {
            throw new IOException("当前剧集信息不完整，无法直投");
        }
        JSONArray eps = new JSONArray();
        int limit = Math.min(1000, queue.size());
        for (int i = 0; i < limit; i++) {
            eps.put(queue.get(i));
        }
        JSONObject payload = new JSONObject()
            .put("kind", "hongguo")
            .put("series", series)
            .put("episode", episode)
            .put("episodes", eps)
            .put("positionMs", Math.max(0L, positionMs))
            .put("quality", quality == null || quality.isEmpty() ? "auto" : quality)
            .put("speed", speed > 0 ? speed : 1.0)
            .put("autoplay", autoplay)
            .put("danmaku", danmaku);
        return postCast(target, payload, allowLoopbackForTest);
    }

    static JSONObject sendExternalSource(PeerTarget target, String compositeSeriesId, String title,
                                         String coverUrl, int episodeIndex, String episodeVid,
                                         long positionMs, boolean allowLoopbackForTest) throws Exception {
        if (target == null) throw new IOException("直投目标设备不可用");
        if (compositeSeriesId == null || !compositeSeriesId.contains(":")) {
            throw new IOException("外部来源标识无效");
        }
        int sep = compositeSeriesId.indexOf(':');
        String sourceId = compositeSeriesId.substring(0, sep).trim();
        String rawSeriesId = compositeSeriesId.substring(sep + 1).trim();
        if (sourceId.isEmpty() || rawSeriesId.isEmpty()) {
            throw new IOException("外部来源剧集参数无效");
        }
        JSONObject payload = new JSONObject()
            .put("kind", "source")
            .put("sourceId", sourceId)
            .put("rawSeriesId", rawSeriesId)
            .put("title", title == null ? "" : title)
            .put("coverUrl", coverUrl == null ? "" : coverUrl)
            .put("episodeIndex", Math.max(1, episodeIndex))
            .put("episodeVid", episodeVid == null ? "" : episodeVid)
            .put("positionMs", Math.max(0L, positionMs));
        return postCast(target, payload, allowLoopbackForTest);
    }

    static JSONObject sendIptvChannel(PeerTarget target, String channelName, String group,
                                      List<String> urls, boolean allowLoopbackForTest) throws Exception {
        if (target == null) throw new IOException("直投目标设备不可用");
        if (urls == null || urls.isEmpty()) throw new IOException("当前频道没有可直投的直播线路");
        JSONArray linesArr = new JSONArray();
        for (String u : urls) {
            if (u == null) continue;
            URI checked = TvBoxHttp.validateUri(u.trim(), false);
            if (checked != null) linesArr.put(checked.toASCIIString());
        }
        if (linesArr.length() == 0) throw new IOException("当前直播线路仅限本机回环，请使用 DLNA 代理投屏");
        JSONObject payload = new JSONObject()
            .put("kind", "iptv")
            .put("channelName", channelName == null || channelName.trim().isEmpty() ? "电视直播" : channelName.trim())
            .put("group", group == null ? "" : group)
            .put("urls", linesArr);
        return postCast(target, payload, allowLoopbackForTest);
    }

    static JSONObject sendDirectStream(PeerTarget target, String title, String episodeName,
                                       String streamUrl, long positionMs, boolean allowLoopbackForTest) throws Exception {
        if (target == null) throw new IOException("直投目标设备不可用");
        URI checked = TvBoxHttp.validateUri(streamUrl, allowLoopbackForTest);
        if (checked == null || (!allowLoopbackForTest && TvBoxHttp.isLoopbackHost(checked.getHost()))) {
            throw new IOException("当前流依赖本机回环代理，请选择下方标准 DLNA 投屏");
        }
        JSONObject payload = new JSONObject()
            .put("kind", "stream")
            .put("title", title == null || title.trim().isEmpty() ? "手机直投影片" : title.trim())
            .put("episodeName", episodeName == null || episodeName.trim().isEmpty() ? "第1集" : episodeName.trim())
            .put("url", checked.toASCIIString())
            .put("positionMs", Math.max(0L, positionMs));
        return postCast(target, payload, allowLoopbackForTest);
    }

    private static JSONObject postCast(PeerTarget target, JSONObject payload, boolean allowLoopbackForTest) throws Exception {
        validatePeerEndpoint(target.host, target.port, allowLoopbackForTest);
        byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
        JSONObject res = exchangeJson(target.host, target.port, "POST", CAST_PATH, body, CAST_TIMEOUT_MS, allowLoopbackForTest);
        if (!res.optBoolean("ok", false)) {
            String err = res.optString("error", "电视端拒绝了直投请求");
            throw new IOException(err);
        }
        return res;
    }

    private static void validatePeerEndpoint(String host, int port, boolean allowLoopbackForTest) throws IOException {
        if (host == null || host.isEmpty() || port <= 0 || port > 65535) {
            throw new IOException("直投设备地址无效");
        }
        if (allowLoopbackForTest && ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host))) {
            return;
        }
        if (!DlnaNetwork.isPrivateIpv4(host)) {
            throw new IOException("红果直投仅允许同一局域网私有 IPv4 设备");
        }
    }

    private static JSONObject exchangeJson(String host, int port, String method, String path,
                                           byte[] body, int timeoutMs, boolean allowLoopbackForTest) throws Exception {
        return exchangeJson(host, port, method, path, body, timeoutMs, timeoutMs, allowLoopbackForTest);
    }

    private static JSONObject exchangeJson(String host, int port, String method, String path,
                                           byte[] body, int connectTimeoutMs, int readTimeoutMs,
                                           boolean allowLoopbackForTest) throws Exception {
        byte[] payload = body == null ? new byte[0] : body;
        InetAddress addr;
        if (allowLoopbackForTest && ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host))) {
            addr = InetAddress.getByName(host);
        } else {
            String[] parts = host.split("\\.");
            if (parts.length != 4 || !DlnaNetwork.isPrivateIpv4(host)) {
                throw new IOException("红果直投仅允许同一局域网私有 IPv4 设备");
            }
            byte[] raw = new byte[4];
            for (int i = 0; i < 4; i++) raw[i] = (byte) Integer.parseInt(parts[i]);
            addr = InetAddress.getByAddress(raw);
            if (addr.isLoopbackAddress() || addr.isAnyLocalAddress() || addr.isLinkLocalAddress() || addr.isMulticastAddress()) {
                throw new IOException("红果直投拒绝非局域网地址");
            }
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(addr, port), connectTimeoutMs);
            socket.setSoTimeout(readTimeoutMs);
            StringBuilder req = new StringBuilder(method).append(' ').append(path)
                .append(" HTTP/1.1\r\nHost: ").append(host).append(':').append(port)
                .append("\r\nUser-Agent: HongguoPeerCast/1.0\r\nConnection: close\r\nContent-Length: ")
                .append(payload.length).append("\r\n");
            if (payload.length > 0) req.append("Content-Type: application/json; charset=utf-8\r\n");
            req.append("\r\n");
            OutputStream out = socket.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            if (payload.length > 0) out.write(payload);
            out.flush();
            InputStream in = socket.getInputStream();
            DlnaNetwork.Response resp = DlnaNetwork.readResponse(in, MAX_RESPONSE_BYTES);
            String text = new String(resp.body, StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) throw new IOException("电视端返回空响应（HTTP " + resp.status + "）");
            return new JSONObject(text);
        }
    }
}
