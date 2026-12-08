package io.github.jackotom.hongguo.android;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Phone-to-TV direct cast client for Hongguo TV peers discovered on the same private LAN.
 * Probes /hongguo-peer/info on discovered DLNA renderers and hands off full Hongguo drama queues,
 * 25-source external dramas, IPTV live channels, or resolved streams directly to the TV's native
 * player without holding a phone relay proxy.
 */
final class PeerDirectCast {
    static final String INFO_PATH = "/hongguo-peer/info";
    static final String CAST_PATH = "/hongguo-peer/cast";
    private static final int PROBE_TIMEOUT_MS = 1400;
    private static final int CAST_TIMEOUT_MS = 4500;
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
            return capabilities.contains(capability);
        }
    }

    private PeerDirectCast() {}

    static PeerTarget probeFromDlnaDevice(DlnaDevice device, boolean allowLoopbackForTest) {
        if (device == null || device.controlUri == null || device.host == null) return null;
        int port = device.controlUri.getPort();
        if (port <= 0) port = 80;
        return probeHostPort(device.host, port, allowLoopbackForTest);
    }

    static PeerTarget probeHostPort(String host, int port, boolean allowLoopbackForTest) {
        try {
            validatePeerEndpoint(host, port, allowLoopbackForTest);
            JSONObject res = exchangeJson(host, port, "GET", INFO_PATH, null, PROBE_TIMEOUT_MS, allowLoopbackForTest);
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
            .put("autoplay", autoplay);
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
        byte[] payload = body == null ? new byte[0] : body;
        if (!allowLoopbackForTest) {
            URI uri = new URI("http", null, host, port, path, null, null);
            Map<String, String> headers = new LinkedHashMap<>();
            if (payload.length > 0) headers.put("Content-Type", "application/json; charset=utf-8");
            DlnaNetwork.Response resp = DlnaNetwork.request(uri, method, headers, payload, timeoutMs);
            String text = new String(resp.body, StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) throw new IOException("电视端返回空响应（HTTP " + resp.status + "）");
            return new JSONObject(text);
        }
        // Loopback socket path used exclusively in offline unit tests
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getByName(host), port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            StringBuilder req = new StringBuilder(method).append(' ').append(path)
                .append(" HTTP/1.1\r\nHost: ").append(host).append(':').append(port)
                .append("\r\nConnection: close\r\nContent-Length: ").append(payload.length).append("\r\n");
            if (payload.length > 0) req.append("Content-Type: application/json; charset=utf-8\r\n");
            req.append("\r\n");
            OutputStream out = socket.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            if (payload.length > 0) out.write(payload);
            out.flush();
            InputStream in = socket.getInputStream();
            DlnaNetwork.Response resp = DlnaNetwork.readResponse(in, MAX_RESPONSE_BYTES);
            return new JSONObject(new String(resp.body, StandardCharsets.UTF_8).trim());
        }
    }
}
