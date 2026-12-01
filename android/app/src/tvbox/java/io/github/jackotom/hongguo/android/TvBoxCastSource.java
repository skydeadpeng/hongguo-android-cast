package io.github.jackotom.hongguo.android;

import android.content.Context;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** DlnaSession.Source adapter for TVBox episodes (supports both DLNA and Browser Cast on Phone).
 *  Resolves each episode through TvBoxEngine + TvBoxProxyServer and relays HLS / progressive /
 *  206 Range cloud-drive streams cleanly over the LAN cast server without touching LibraryStore. */
final class TvBoxCastSource implements DlnaSession.Source {
    static final class QueueSpec {
        final String siteKey, siteName, vodId, vodName, vodPic, flag, preferredParse;
        final JSONArray episodes;
        QueueSpec(String siteKey, String siteName, String vodId, String vodName, String vodPic,
                  String flag, String preferredParse, JSONArray episodes) {
            this.siteKey = siteKey;
            this.siteName = siteName;
            this.vodId = vodId;
            this.vodName = vodName;
            this.vodPic = vodPic;
            this.flag = flag;
            this.preferredParse = preferredParse;
            this.episodes = episodes;
        }
    }

    private static final Map<String, QueueSpec> QUEUES = new ConcurrentHashMap<>();

    static String registerQueue(QueueSpec spec) {
        if (QUEUES.size() > 16) QUEUES.clear();
        String token = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        QUEUES.put(token, spec);
        return "tvbox:" + token;
    }

    private final Context context;
    private final TvBoxStore store;
    private final TvBoxEngine engine;
    private final QueueSpec spec;
    private volatile String lastStage = "准备中";

    TvBoxCastSource(Context context, JSONObject series, List<JSONObject> episodes) throws IOException {
        if (context == null || series == null || episodes == null || episodes.isEmpty()) {
            throw new IOException("TVBox 投屏队列为空");
        }
        String sid = series.optString("seriesId", "");
        if (!sid.startsWith("tvbox:") || sid.length() <= 6) throw new IOException("TVBox 投屏标识无效");
        QueueSpec found = QUEUES.get(sid.substring(6));
        if (found == null || found.episodes == null || found.episodes.length() == 0) {
            throw new IOException("TVBox 投屏队列已失效，请重新发起投屏");
        }
        this.context = context.getApplicationContext();
        this.store = TvBoxStore.shared(this.context);
        this.engine = TvBoxEngine.shared(this.context);
        this.spec = found;
    }

    @Override public DlnaSession.Prepared prepare(int position, String quality, BooleanSupplier alive) throws Exception {
        if (position < 0 || position >= spec.episodes.length()) throw new IOException("TVBox 分集位置无效");
        JSONObject ep = spec.episodes.optJSONObject(position);
        if (ep == null) throw new IOException("分集信息无效");
        String epUrl = ep.optString("url", "").trim();
        String epName = ep.optString("name", "第" + (position + 1) + "集");
        int epIndex = position + 1;
        if (epUrl.isEmpty()) throw new IOException("分集播放地址为空");

        lastStage = "正在解析 " + spec.vodName + " " + epName;
        TvBoxParserResolver.ResolvedStream stream = engine.resolvePlay(spec.siteKey, spec.flag, epUrl, spec.preferredParse);
        if (alive != null && !alive.getAsBoolean()) throw new IOException("投屏已取消");

        boolean hls = stream.playbackUrl.toLowerCase(Locale.ROOT).contains(".m3u8")
            || stream.originalUrl.toLowerCase(Locale.ROOT).contains(".m3u8");
        lastStage = spec.vodName + " " + epName + (hls ? "（HLS 代理投屏）" : "（直连流代理投屏）");
        RelayStream relay = new RelayStream(stream.playbackUrl, hls);
        return DlnaSession.Prepared.forProxy(relay, spec.vodName + " " + epName, spec.flag.isEmpty() ? "原画" : spec.flag, epIndex, () -> {}, () -> {});
    }

    @Override public void confirmed(int position, long progressMs, boolean cleanup) {
        saveProgress(position, progressMs, 0L);
    }

    @Override public void progress(int position, long progressMs, long durationMs) {
        saveProgress(position, progressMs, durationMs);
    }

    private void saveProgress(int position, long progressMs, long durationMs) {
        if (position < 0 || position >= spec.episodes.length() || spec.vodId.isEmpty()) return;
        try {
            JSONObject ep = spec.episodes.optJSONObject(position);
            JSONObject rec = new JSONObject()
                .put("siteKey", spec.siteKey)
                .put("siteName", spec.siteName)
                .put("vodId", spec.vodId)
                .put("vodName", spec.vodName)
                .put("vodPic", spec.vodPic)
                .put("flag", spec.flag)
                .put("epName", ep == null ? ("第" + (position + 1) + "集") : ep.optString("name", "第" + (position + 1) + "集"))
                .put("epIndex", position)
                .put("positionMs", Math.max(0L, progressMs))
                .put("durationMs", Math.max(0L, durationMs));
            store.recordHistory(rec);
        } catch (Exception ignored) {}
    }

    String diagnostics() {
        return "TVBox 投屏：站源=" + spec.siteName + " 阶段=" + lastStage;
    }

    /** Relays local 127.0.0.1:<proxyPort> media/proxy stream over the LAN cast HTTP server.
     *  Uses opaque per-session segment IDs (never client-supplied URLs) to prevent LAN SSRF. */
    static final class RelayStream implements DlnaSession.ProxyStream {
        private static final int MAX_REGISTERED_SEGMENTS = 16_384;
        private final String localPlaybackUrl;
        private final boolean hls;
        private final Map<String, String> segById = new ConcurrentHashMap<>();
        private final Map<String, String> idByUrl = new ConcurrentHashMap<>();
        private final AtomicInteger nextSegId = new AtomicInteger(0);

        RelayStream(String localPlaybackUrl, boolean hls) {
            this.localPlaybackUrl = localPlaybackUrl;
            this.hls = hls;
        }

        private String registerSegment(String absUrl, boolean childPlaylist) {
            String existing = idByUrl.get(absUrl);
            if (existing != null) return existing;
            if (segById.size() >= MAX_REGISTERED_SEGMENTS) {
                segById.clear();
                idByUrl.clear();
            }
            String ext = childPlaylist ? ".m3u8" : guessCastExtension(absUrl);
            String id = "s" + nextSegId.getAndIncrement() + ext;
            String prev = idByUrl.putIfAbsent(absUrl, id);
            if (prev != null) return prev;
            segById.put(id, absUrl);
            return id;
        }

        private static String guessCastExtension(String absUrl) {
            if (absUrl == null) return ".ts";
            String lower = absUrl.toLowerCase(Locale.ROOT);
            int q = lower.indexOf('?');
            String path = q >= 0 ? lower.substring(0, q) : lower;
            if (path.endsWith(".key")) return ".key";
            if (path.endsWith(".m4s")) return ".m4s";
            if (path.endsWith(".mp4")) return ".mp4";
            return ".ts";
        }

        @Override public String entryName() {
            return hls ? "index.m3u8" : "video.mp4";
        }

        @Override public void serve(String subPath, String method, String rangeHeader, String origin, String prefix,
                                    String extraHeaders, OutputStream output, BooleanSupplier alive,
                                    IntConsumer onBytes, IntConsumer onStatus) throws IOException {
            String targetUrl;
            boolean isEntry = subPath == null || subPath.isEmpty() || subPath.equals(entryName());
            if (isEntry) {
                targetUrl = localPlaybackUrl;
            } else if (subPath.startsWith("seg/")) {
                String segId = subPath.substring(4);
                targetUrl = segById.get(segId);
                if (targetUrl == null) {
                    writeSimple(output, 404, "text/plain", extraHeaders, "unknown segment", onStatus);
                    return;
                }
            } else {
                writeSimple(output, 404, "text/plain", extraHeaders, "not found", onStatus);
                return;
            }

            boolean allowLoopback = TvBoxProxyServer.shared().isOwnLoopbackUrl(targetUrl);
            URI uri = TvBoxHttp.validateUri(targetUrl, allowLoopback);
            if (uri == null) {
                writeSimple(output, 403, "text/plain", extraHeaders, "invalid target", onStatus);
                return;
            }

            TvBoxHttp.Options opt = new TvBoxHttp.Options();
            opt.method = "HEAD".equalsIgnoreCase(method) ? "HEAD" : "GET";
            opt.allowLoopback = allowLoopback;
            opt.decodeGzip = false;
            opt.connectTimeoutMs = 12_000;
            opt.readTimeoutMs = 30_000;
            if (rangeHeader != null && !rangeHeader.isEmpty()) opt.headers.put("Range", rangeHeader);

            try (TvBoxHttp.StreamReply reply = TvBoxHttp.openStream(uri, opt, alive)) {
                int code = reply.code;
                boolean isM3u8 = (hls && isEntry) || targetUrl.toLowerCase(Locale.ROOT).contains(".m3u8")
                    || reply.contentType.toLowerCase(Locale.ROOT).contains("mpegurl");
                if (isM3u8 && !"HEAD".equalsIgnoreCase(method) && code >= 200 && code < 300) {
                    byte[] raw = TvBoxHttp.readBounded(reply.stream, 4 * 1024 * 1024, alive);
                    String text = new String(raw, StandardCharsets.UTF_8);
                    if (text.contains("#EXTM3U")) {
                        String rewritten = TvBoxM3u8AdFilter.filterAndRewrite(text, reply.finalUri, null, (absUrl, childPl) -> {
                            String id = registerSegment(absUrl, childPl);
                            return origin + prefix + "seg/" + id;
                        });
                        byte[] outBytes = rewritten.getBytes(StandardCharsets.UTF_8);
                        writeRaw(output, 200, "application/vnd.apple.mpegurl", outBytes.length, "", extraHeaders, outBytes, onBytes, onStatus);
                        return;
                    }
                    writeRaw(output, code, reply.contentType.isEmpty() ? "application/octet-stream" : reply.contentType, raw.length, "", extraHeaders, raw, onBytes, onStatus);
                    return;
                }

                if (onStatus != null) onStatus.accept(code);
                String reason = code == 206 ? "Partial Content" : "OK";
                StringBuilder hdr = new StringBuilder(256);
                hdr.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
                hdr.append("Content-Type: ").append(reply.contentType.isEmpty() ? "video/mp4" : reply.contentType).append("\r\n");
                if (reply.contentLength >= 0) hdr.append("Content-Length: ").append(reply.contentLength).append("\r\n");
                if (code == 206 && reply.contentRange != null && !reply.contentRange.isEmpty()) {
                    hdr.append("Content-Range: ").append(reply.contentRange).append("\r\n");
                }
                hdr.append("Accept-Ranges: bytes\r\n");
                if (extraHeaders != null) hdr.append(extraHeaders);
                hdr.append("Connection: close\r\n\r\n");
                output.write(hdr.toString().getBytes(StandardCharsets.ISO_8859_1));
                if (!"HEAD".equalsIgnoreCase(method)) {
                    byte[] buf = new byte[32 * 1024];
                    int n;
                    while ((n = reply.stream.read(buf)) != -1) {
                        if (alive != null && !alive.getAsBoolean()) break;
                        output.write(buf, 0, n);
                        if (onBytes != null) onBytes.accept(n);
                    }
                }
                output.flush();
            }
        }

        private static void writeRaw(OutputStream out, int code, String mime, int len, String range, String extraHeaders,
                                     byte[] data, IntConsumer onBytes, IntConsumer onStatus) throws IOException {
            if (onStatus != null) onStatus.accept(code);
            StringBuilder hdr = new StringBuilder(256);
            hdr.append("HTTP/1.1 ").append(code).append(" OK\r\n");
            hdr.append("Content-Type: ").append(mime).append("\r\n");
            hdr.append("Content-Length: ").append(len).append("\r\n");
            if (range != null && !range.isEmpty()) hdr.append("Content-Range: ").append(range).append("\r\n");
            if (extraHeaders != null) hdr.append(extraHeaders);
            hdr.append("Connection: close\r\n\r\n");
            out.write(hdr.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.write(data);
            out.flush();
            if (onBytes != null) onBytes.accept(data.length);
        }

        private static void writeSimple(OutputStream out, int code, String mime, String extraHeaders, String body, IntConsumer onStatus) throws IOException {
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            writeRaw(out, code, mime, b.length, "", extraHeaders, b, null, onStatus);
        }
    }
}
