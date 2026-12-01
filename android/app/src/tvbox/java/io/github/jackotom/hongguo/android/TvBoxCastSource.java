package io.github.jackotom.hongguo.android;

import android.content.Context;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** DlnaSession.Source adapter for TVBox episodes (supports both DLNA and Browser Cast on Phone).
 *  Features:
 *  - Pre-probes upstream directly via TvBoxHttp (eliminating loopback proxy double-hop and session eviction).
 *  - Auto-detects HLS vs progressive MP4/MKV/FLV even when URLs lack a .m3u8 extension.
 *  - Unwraps multi-level HLS master playlists to the highest-resolution variant for picky TV DMRs.
 *  - Applies TvBoxM3u8AdFilter, strips #EXT-X-KEY, transparently decrypts AES-128 segments on phone,
 *    and strips fake PNG/JPEG/GIF headers before MPEG-TS 0x47 sync packets.
 *  - Serves HEAD/GET on index.m3u8 from memory (preventing CDN 403/405 HEAD failures on TVs).
 *  - Supports optional TS -> ISO MP4 remux compatibility mode (reusing SourceCastRemuxer.remuxTsToMp4).
 *  - Isolates history strictly to TvBoxStore, never touching Hongguo's LibraryStore. */
final class TvBoxCastSource implements DlnaSession.Source {
    static final int MAX_PLAYLIST_BYTES = 4 * 1024 * 1024;
    static final int MAX_SEGMENTS = 6000;
    static final int MAX_ENCRYPTED_SEGMENT_BYTES = 32 * 1024 * 1024;
    static final long MAX_UNENCRYPTED_SEGMENT_BYTES = 64L * 1024 * 1024;
    static final long MAX_PROGRESSIVE_BYTES = 8L * 1024 * 1024 * 1024;
    private static final String SEG_BASE_PLACEHOLDER = "__TVBOX_CAST_SEG_BASE__";
    private static final String DLNA_MP4_FEATURES = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";
    private static final Pattern RANGE_SINGLE = Pattern.compile("bytes=(?:([0-9]+)-([0-9]*)|-([0-9]+))");
    private static final Pattern CONTENT_RANGE_TOTAL = Pattern.compile("bytes\\s+[0-9]+-[0-9]+/([0-9]+)");
    private static final long REMUX_CACHE_BUDGET = 384L * 1024 * 1024;
    private static final Semaphore REMUX_SERIAL = new Semaphore(1, true);
    private static final Map<String, Integer> REMUX_PINS = new HashMap<>();

    static final class QueueSpec {
        final String siteKey, siteName, vodId, vodName, vodPic, flag, preferredParse;
        final JSONArray episodes;
        final int windowOffset;
        final boolean dlna;
        final String mode;
        final int initialPosition;
        final TvBoxParserResolver.ResolvedStream initialStream;

        QueueSpec(String siteKey, String siteName, String vodId, String vodName, String vodPic,
                  String flag, String preferredParse, JSONArray episodes) {
            this(siteKey, siteName, vodId, vodName, vodPic, flag, preferredParse, episodes,
                0, true, SourceCastSource.MODE_PROXY, -1, null);
        }

        QueueSpec(String siteKey, String siteName, String vodId, String vodName, String vodPic,
                  String flag, String preferredParse, JSONArray episodes, int windowOffset,
                  boolean dlna, String mode, int initialPosition, TvBoxParserResolver.ResolvedStream initialStream) {
            this.siteKey = siteKey == null ? "" : siteKey;
            this.siteName = siteName == null ? "" : siteName;
            this.vodId = vodId == null ? "" : vodId;
            this.vodName = vodName == null ? "" : vodName;
            this.vodPic = vodPic == null ? "" : vodPic;
            this.flag = flag == null ? "" : flag;
            this.preferredParse = preferredParse == null ? "" : preferredParse;
            this.episodes = episodes == null ? new JSONArray() : episodes;
            this.windowOffset = Math.max(0, windowOffset);
            this.dlna = dlna;
            this.mode = SourceCastSource.MODE_MP4.equals(mode) ? SourceCastSource.MODE_MP4 : SourceCastSource.MODE_PROXY;
            this.initialPosition = initialPosition;
            this.initialStream = initialStream;
        }
    }

    /** Upstream transport seam for offline unit tests; production uses TvBoxHttp.openStream. */
    interface Upstream {
        UpstreamReply open(URI target, String method, Map<String, String> headers,
                           String rangeHeader, long deadlineNanos, BooleanSupplier alive) throws IOException;
    }

    static final class UpstreamReply implements AutoCloseable {
        final int code;
        final URI finalUri;
        final String contentType;
        final long contentLength;
        final String contentRange;
        final InputStream stream;
        private final AutoCloseable closer;

        UpstreamReply(int code, URI finalUri, String contentType, long contentLength,
                      String contentRange, InputStream stream, AutoCloseable closer) {
            this.code = code;
            this.finalUri = finalUri;
            this.contentType = contentType == null ? "" : contentType;
            this.contentLength = contentLength;
            this.contentRange = contentRange;
            this.stream = stream;
            this.closer = closer;
        }

        @Override public void close() {
            if (closer != null) {
                try { closer.close(); } catch (Exception ignored) {}
            }
        }
    }

    static final class SegmentSpec {
        final String id;
        final URI uri;
        final URI keyUri;
        final byte[] iv;
        final String byteRangeHeader;
        final boolean initMap;
        final double durationSec;

        SegmentSpec(String id, URI uri, URI keyUri, byte[] iv, String byteRangeHeader, boolean initMap, double durationSec) {
            this.id = id;
            this.uri = uri;
            this.keyUri = keyUri;
            this.iv = iv;
            this.byteRangeHeader = byteRangeHeader;
            this.initMap = initMap;
            this.durationSec = durationSec;
        }
    }

    private static final class ParsedPlaylist {
        final String template;
        final LinkedHashMap<String, SegmentSpec> segments;
        final double totalSeconds;
        final boolean hasInitMap;
        final URI firstKeyUri;

        ParsedPlaylist(String template, LinkedHashMap<String, SegmentSpec> segments,
                       double totalSeconds, boolean hasInitMap, URI firstKeyUri) {
            this.template = template;
            this.segments = segments;
            this.totalSeconds = totalSeconds;
            this.hasInitMap = hasInitMap;
            this.firstKeyUri = firstKeyUri;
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
    private final AtomicBoolean initialStreamUsed = new AtomicBoolean(false);
    private volatile RelayStream lastRelay;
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
        int realEpIdx = spec.windowOffset + position;
        String epName = ep.optString("name", "第" + (realEpIdx + 1) + "集");
        int epIndex = realEpIdx + 1;
        if (epUrl.isEmpty()) throw new IOException("分集播放地址为空");

        TvBoxParserResolver.ResolvedStream stream;
        if (position == spec.initialPosition && spec.initialStream != null
                && !spec.initialStream.originalUrl.isEmpty()
                && initialStreamUsed.compareAndSet(false, true)) {
            stream = spec.initialStream;
            lastStage = "复用已解析流 " + spec.vodName + " " + epName;
        } else {
            lastStage = "正在解析 " + spec.vodName + " " + epName;
            stream = engine.resolvePlay(spec.siteKey, spec.flag, epUrl, spec.preferredParse);
        }
        if (alive != null && !alive.getAsBoolean()) throw new InterruptedIOException("投屏已取消");

        String targetUrl = !stream.originalUrl.isEmpty() ? stream.originalUrl : stream.playbackUrl;
        List<Pattern> adPatterns = TvBoxParserResolver.collectAdPatterns(store.getActiveConfigPayload(), targetUrl);
        lastStage = "正在校验媒体清单与清晰度";
        RelayStream relay = RelayStream.prepare(targetUrl, stream.headers, adPatterns, TVBOX_UPSTREAM, alive);
        lastRelay = relay;

        boolean handedOff = false;
        try {
            String title = spec.vodName + " · " + epName;
            String qualityLabel = (relay.selectedVariant != null && !relay.selectedVariant.shortLabel.isEmpty())
                ? relay.selectedVariant.shortLabel
                : (spec.flag.isEmpty() ? "原画" : spec.flag);

            if (SourceCastSource.MODE_MP4.equals(spec.mode) && relay.hls) {
                lastStage = "正在下载并转封装 MP4（兼容模式）";
                long cap = spec.dlna ? SourceCastRemuxer.DLNA_MAX_BYTES : SourceCastRemuxer.BROWSER_MAX_BYTES;
                CachedRemux mp4 = remuxHlsToMp4(context, spec.siteKey + ":" + spec.vodId, epUrl, relay, cap, alive);
                relay.revoke();
                lastStage = "MP4 兼容文件已就绪";
                DlnaSession.Prepared prepared = new DlnaSession.Prepared(mp4.file, title, qualityLabel, epIndex, mp4.retain, mp4.release);
                handedOff = true;
                return prepared;
            }

            lastStage = relay.hls ? "HLS 代理直投已就绪" : "直连流代理投屏已就绪";
            DlnaSession.Prepared prepared = DlnaSession.Prepared.forProxy(relay, title, qualityLabel, epIndex, relay::retain, relay::release);
            handedOff = true;
            return prepared;
        } finally {
            if (!handedOff) relay.revoke();
        }
    }

    @Override public void confirmed(int position, long progressMs, boolean cleanup) {
        saveProgress(position, progressMs, 0L);
    }

    @Override public void progress(int position, long progressMs, long durationMs) {
        saveProgress(position, progressMs, durationMs);
    }

    @Override public void close() {
        pruneIdleRemux(context);
    }

    private void saveProgress(int position, long progressMs, long durationMs) {
        if (position < 0 || position >= spec.episodes.length() || spec.vodId.isEmpty()) return;
        try {
            JSONObject ep = spec.episodes.optJSONObject(position);
            int realEpIdx = spec.windowOffset + position;
            JSONObject rec = new JSONObject()
                .put("siteKey", spec.siteKey)
                .put("siteName", spec.siteName)
                .put("vodId", spec.vodId)
                .put("vodName", spec.vodName)
                .put("vodPic", spec.vodPic)
                .put("flag", spec.flag)
                .put("epName", ep == null ? ("第" + (realEpIdx + 1) + "集") : ep.optString("name", "第" + (realEpIdx + 1) + "集"))
                .put("epIndex", realEpIdx)
                .put("positionMs", Math.max(0L, progressMs))
                .put("durationMs", Math.max(0L, durationMs));
            store.recordHistory(rec);
        } catch (Exception ignored) {}
    }

    String diagnostics() {
        RelayStream cur = lastRelay;
        return "TVBox 投屏：站源=" + spec.siteName
            + "；模式=" + (SourceCastSource.MODE_MP4.equals(spec.mode) ? "转 MP4 兼容" : "代理直投")
            + "；阶段=" + lastStage
            + (cur == null ? "" : "\n" + cur.diagnostics());
    }

    // ==================== Production TvBoxHttp Upstream ====================

    static final Upstream TVBOX_UPSTREAM = (target, method, headers, rangeHeader, deadlineNanos, alive) -> {
        if (target == null) throw new IOException("TVBox 媒体地址无效");
        String urlStr = target.toASCIIString();
        boolean allowLoopback = TvBoxProxyServer.shared().isOwnLoopbackUrl(urlStr);
        URI valid = TvBoxHttp.validateUri(urlStr, allowLoopback);
        if (valid == null) throw new IOException("TVBox 媒体地址被安全策略拦截");
        long remMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (remMs <= 200) throw new java.net.SocketTimeoutException("TVBox 投屏请求超时");

        TvBoxHttp.Options opt = new TvBoxHttp.Options();
        opt.method = "HEAD".equalsIgnoreCase(method) ? "HEAD" : "GET";
        opt.allowLoopback = allowLoopback;
        opt.decodeGzip = false;
        opt.connectTimeoutMs = (int) Math.min(12_000L, Math.max(2_000L, remMs));
        opt.readTimeoutMs = (int) Math.min(30_000L, Math.max(3_000L, remMs));
        if (headers != null) opt.headers.putAll(headers);
        if (rangeHeader != null && !rangeHeader.isEmpty()) opt.headers.put("Range", rangeHeader);

        TvBoxHttp.StreamReply reply = TvBoxHttp.openStream(valid, opt, alive);
        return new UpstreamReply(reply.code, reply.finalUri, reply.contentType,
            reply.contentLength, reply.contentRange, reply.stream, reply);
    };

    // ==================== LAN Casting RelayStream ====================

    /** Pre-probed LAN cast relay for TVBox HLS and progressive streams.
     *  - HLS: master unwrapped, ad-filtered, #EXT-X-KEY stripped & decrypted transparently,
     *    fake PNG/JPEG TS headers stripped, opaque /seg/s<N> paths (with proper leading slash).
     *  - Progressive MP4/MKV/FLV: exact Content-Length / Range / DLNA headers, HEAD fallback. */
    static final class RelayStream implements DlnaSession.ProxyStream {
        final Upstream upstream;
        final Map<String, String> headers;
        final boolean hls;
        final boolean hasInitMap;
        final double durationSeconds;
        final URI resolvedProgressiveUri;
        final long knownProgressiveLength;
        final String progressiveMime;
        final HlsVariantSelector.Variant selectedVariant;
        private final String playlistTemplate;
        private final Map<String, SegmentSpec> segments;
        private final List<SegmentSpec> orderedSegments;
        private final ConcurrentHashMap<String, byte[]> keyCache = new ConcurrentHashMap<>();
        private final AtomicInteger refs = new AtomicInteger(1);
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final AtomicLong playlistGets = new AtomicLong();
        private final AtomicLong segmentGets = new AtomicLong();
        private final AtomicLong progressiveGets = new AtomicLong();
        private final AtomicLong upstreamErrors = new AtomicLong();
        private volatile int lastUpstreamStatus;

        private RelayStream(Upstream upstream, Map<String, String> headers, boolean hls,
                            boolean hasInitMap, double durationSeconds, URI resolvedProgressiveUri,
                            long knownProgressiveLength, String progressiveMime,
                            String playlistTemplate, LinkedHashMap<String, SegmentSpec> segments,
                            HlsVariantSelector.Variant selectedVariant) {
            this.upstream = upstream;
            this.headers = headers == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
            this.hls = hls;
            this.hasInitMap = hasInitMap;
            this.durationSeconds = durationSeconds;
            this.resolvedProgressiveUri = resolvedProgressiveUri;
            this.knownProgressiveLength = knownProgressiveLength;
            this.progressiveMime = (progressiveMime == null || progressiveMime.isEmpty()) ? "video/mp4" : progressiveMime;
            this.selectedVariant = selectedVariant;
            this.playlistTemplate = playlistTemplate;
            if (segments != null) {
                this.segments = Collections.unmodifiableMap(new LinkedHashMap<>(segments));
                this.orderedSegments = Collections.unmodifiableList(new ArrayList<>(segments.values()));
            } else {
                this.segments = Collections.emptyMap();
                this.orderedSegments = Collections.emptyList();
            }
        }

        static RelayStream prepare(String targetUrl, Map<String, String> headers,
                                   List<Pattern> adPatterns, Upstream upstream,
                                   BooleanSupplier alive) throws IOException {
            if (targetUrl == null || targetUrl.trim().isEmpty()) throw new IOException("TVBox 媒体地址为空");
            if (upstream == null) throw new IOException("TVBox 传输通道无效");
            URI initialUri;
            try {
                initialUri = URI.create(TvBoxHttp.escapeLooseUri(targetUrl.trim()));
            } catch (Exception e) {
                throw new IOException("TVBox 媒体地址格式无效");
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
            checkAlive(alive, deadline);

            String lower = targetUrl.toLowerCase(Locale.ROOT);
            boolean likelyHls = lower.contains(".m3u8") || lower.contains(".m3u?");
            if (likelyHls) {
                return prepareHls(initialUri, headers, adPatterns, upstream, deadline, alive);
            }

            // Probe non-.m3u8 URL with GET Range: bytes=0-4095 so we detect HLS playlists served without
            // a .m3u8 extension (e.g. parsed URLs or /proxy?do=...) AND discover progressive Content-Length!
            URI finalUri = initialUri;
            long totalLen = -1L;
            String mime = "video/mp4";
            byte[] peekBytes = null;
            String contentType = "";
            try (UpstreamReply reply = upstream.open(initialUri, "GET", headers, "bytes=0-4095", deadline, alive)) {
                if (reply.code != 200 && reply.code != 206) {
                    throw new IOException("视频源响应异常（HTTP " + reply.code + "）");
                }
                finalUri = reply.finalUri != null ? reply.finalUri : initialUri;
                contentType = reply.contentType == null ? "" : reply.contentType;
                String ctLow = contentType.toLowerCase(Locale.ROOT);
                String finalPath = finalUri.getPath() == null ? "" : finalUri.getPath().toLowerCase(Locale.ROOT);

                if (ctLow.contains("mpegurl") || finalPath.endsWith(".m3u8")) {
                    // Definitely HLS — run full HLS preparation on finalUri
                    return prepareHls(finalUri, headers, adPatterns, upstream, deadline, alive);
                }
                if (reply.stream != null) {
                    peekBytes = readHeadBytes(reply.stream, 512, alive);
                }
                if (peekBytes != null && peekBytes.length >= 7) {
                    String headText = new String(peekBytes, 0, Math.min(peekBytes.length, 512), StandardCharsets.UTF_8);
                    if (headText.startsWith("\uFEFF")) headText = headText.substring(1);
                    String trimmed = headText.trim();
                    if (trimmed.startsWith("#EXTM3U") || headText.contains("#EXTM3U")) {
                        return prepareHls(finalUri, headers, adPatterns, upstream, deadline, alive);
                    }
                    String headLow = trimmed.toLowerCase(Locale.ROOT);
                    if (headLow.startsWith("<!doctype") || headLow.startsWith("<html") || headLow.startsWith("<error")) {
                        throw new IOException("视频源返回网页而非视频流，请切换线路或解析接口");
                    }
                }
                if (ctLow.startsWith("text/html") || ctLow.contains("application/json")) {
                    throw new IOException("视频源未返回有效媒体流，请切换线路或解析接口");
                }
                if (reply.code == 206 && reply.contentRange != null) {
                    Matcher m = CONTENT_RANGE_TOTAL.matcher(reply.contentRange);
                    if (m.find()) {
                        try { totalLen = Long.parseLong(m.group(1)); } catch (NumberFormatException ignored) {}
                    }
                } else if (reply.code == 200 && reply.contentLength > 0) {
                    totalLen = reply.contentLength;
                }
                mime = normalizeProgressiveMime(contentType, finalPath);
            }
            checkAlive(alive, deadline);
            return new RelayStream(upstream, headers, false, false, 0, finalUri, totalLen, mime, null, null, null);
        }

        private static RelayStream prepareHls(URI startUri, Map<String, String> headers,
                                              List<Pattern> adPatterns, Upstream upstream,
                                              long deadline, BooleanSupplier alive) throws IOException {
            URI current = startUri;
            HlsVariantSelector.Variant chosenVariant = null;
            for (int depth = 0; depth < 4; depth++) {
                checkAlive(alive, deadline);
                byte[] bytes;
                URI baseUri;
                try (UpstreamReply reply = upstream.open(current, "GET", headers, null, deadline, alive)) {
                    if (reply.code != 200 && reply.code != 206) {
                        throw new IOException("HLS 清单响应异常（HTTP " + reply.code + "）");
                    }
                    if (reply.stream == null) throw new IOException("HLS 清单内容为空");
                    bytes = SourceCastProxy.readBounded(reply.stream, MAX_PLAYLIST_BYTES, alive, deadline);
                    baseUri = reply.finalUri != null ? reply.finalUri : current;
                }
                String text = new String(bytes, StandardCharsets.UTF_8);
                if (text.startsWith("\uFEFF")) text = text.substring(1);
                if (!text.contains("#EXTM3U")) {
                    // Fallback: URL had .m3u8 but server actually returned binary MP4/media
                    String trimmedLow = text.trim().toLowerCase(Locale.ROOT);
                    if (trimmedLow.startsWith("<!doctype") || trimmedLow.startsWith("<html")) {
                        throw new IOException("视频源返回网页而非播放清单，请切换线路");
                    }
                    throw new IOException("HLS 清单格式无效");
                }
                if (text.contains("#EXT-X-STREAM-INF")) {
                    List<HlsVariantSelector.Variant> variants = HlsVariantSelector.parseMasterVariants(text, baseUri, false);
                    HlsVariantSelector.Variant best = HlsVariantSelector.pickBest(variants);
                    if (best == null || best.uri == null) {
                        throw new IOException("HLS 主清单缺少可用子流地址");
                    }
                    chosenVariant = best;
                    current = best.uri;
                    continue;
                }
                // Apply ad-block filter ONCE before parsing segments & stripping AES-128 keys
                String filtered = TvBoxM3u8AdFilter.filterAndRewrite(text, baseUri, adPatterns, null);
                ParsedPlaylist parsed = parseMediaPlaylist(filtered, baseUri);
                RelayStream relay = new RelayStream(upstream, headers, true, parsed.hasInitMap, parsed.totalSeconds,
                    null, -1L, "application/vnd.apple.mpegurl", parsed.template, parsed.segments, chosenVariant);
                if (parsed.firstKeyUri != null) {
                    try {
                        relay.fetchKey(parsed.firstKeyUri, deadline, alive);
                    } catch (IOException keyErr) {
                        relay.revoke();
                        throw keyErr;
                    }
                }
                return relay;
            }
            throw new IOException("HLS 多级清单嵌套过深");
        }

        static ParsedPlaylist parseMediaPlaylist(String text, URI baseUri) throws IOException {
            String[] lines = text.split("\\r?\\n", -1);
            boolean sawHeader = false;
            StringBuilder template = new StringBuilder(text.length() + 512);
            LinkedHashMap<String, SegmentSpec> segments = new LinkedHashMap<>();
            URI activeKeyUri = null;
            byte[] explicitIv = null;
            URI firstKeyUri = null;
            long sequence = 0L;
            int segIndex = 0;
            int mapIndex = 0;
            double pendingDuration = 0;
            double totalSeconds = 0;
            boolean hasInitMap = false;
            boolean hasPlaylistType = false;
            boolean hasEndlist = false;
            long byteRangeLength = -1;
            long byteRangeOffset = -1;
            long nextAutoOffset = 0;
            URI lastByteRangeUri = null;

            for (String raw : lines) {
                String line = raw.trim();
                if (line.isEmpty()) continue;
                if (!sawHeader) {
                    if (!"#EXTM3U".equals(line)) continue;
                    sawHeader = true;
                    template.append("#EXTM3U\n");
                    continue;
                }
                if (line.startsWith("#EXT-X-SESSION-KEY:")) continue;
                if (line.startsWith("#EXT-X-KEY:")) {
                    Map<String, String> attrs = SourceCastProxy.parseAttributes(line.substring("#EXT-X-KEY:".length()));
                    String method = attrs.getOrDefault("METHOD", "");
                    if ("NONE".equalsIgnoreCase(method)) {
                        activeKeyUri = null;
                        explicitIv = null;
                    } else if ("AES-128".equalsIgnoreCase(method)) {
                        String format = attrs.getOrDefault("KEYFORMAT", "identity");
                        if (!"identity".equalsIgnoreCase(format)) {
                            throw new IOException("该片源使用不支持的加密格式，无法投屏");
                        }
                        String keyRaw = attrs.get("URI");
                        if (keyRaw == null || keyRaw.isEmpty()) throw new IOException("HLS 清单缺少密钥地址");
                        activeKeyUri = resolveUri(baseUri, keyRaw);
                        if (firstKeyUri == null) firstKeyUri = activeKeyUri;
                        String ivAttr = attrs.get("IV");
                        explicitIv = (ivAttr == null || ivAttr.isEmpty()) ? null : SourceCastProxy.parseIv(ivAttr);
                    } else {
                        throw new IOException("该片源使用不支持的加密方式（" + method + "），无法投屏");
                    }
                    // Strip #EXT-X-KEY because RelayStream decrypts AES-128 transparently on phone.
                    continue;
                }
                if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                    String rawSeq = line.substring("#EXT-X-MEDIA-SEQUENCE:".length()).trim();
                    try { sequence = Long.parseLong(rawSeq); } catch (NumberFormatException ignored) { sequence = 0L; }
                    template.append(line).append('\n');
                    continue;
                }
                if (line.startsWith("#EXT-X-PLAYLIST-TYPE:")) {
                    hasPlaylistType = true;
                    template.append(line).append('\n');
                    continue;
                }
                if ("#EXT-X-ENDLIST".equals(line)) {
                    hasEndlist = true;
                    template.append(line).append('\n');
                    continue;
                }
                if (line.startsWith("#EXT-X-BYTERANGE:")) {
                    String specStr = line.substring("#EXT-X-BYTERANGE:".length()).trim();
                    int at = specStr.indexOf('@');
                    try {
                        if (at >= 0) {
                            byteRangeLength = Long.parseLong(specStr.substring(0, at));
                            byteRangeOffset = Long.parseLong(specStr.substring(at + 1));
                        } else {
                            byteRangeLength = Long.parseLong(specStr);
                            byteRangeOffset = -1L;
                        }
                    } catch (NumberFormatException invalid) {
                        throw new IOException("HLS 字节范围格式无效");
                    }
                    if (byteRangeLength <= 0) throw new IOException("HLS 字节范围无效");
                    continue;
                }
                if (line.startsWith("#EXT-X-MAP:")) {
                    Map<String, String> attrs = SourceCastProxy.parseAttributes(line.substring("#EXT-X-MAP:".length()));
                    String mapRaw = attrs.get("URI");
                    if (mapRaw == null || mapRaw.isEmpty()) throw new IOException("HLS 初始化段无效");
                    URI mapUri = resolveUri(baseUri, mapRaw);
                    String mapRange = null;
                    String br = attrs.get("BYTERANGE");
                    if (br != null && !br.isEmpty()) {
                        int at = br.indexOf('@');
                        long len = Long.parseLong(at >= 0 ? br.substring(0, at) : br);
                        long off = at >= 0 ? Long.parseLong(br.substring(at + 1)) : 0L;
                        if (len <= 0 || off < 0) throw new IOException("HLS 初始化段字节范围无效");
                        mapRange = "bytes=" + off + "-" + (off + len - 1);
                    }
                    String mapId = "map_" + (mapIndex++) + ".mp4";
                    byte[] iv = activeKeyUri == null ? null : (explicitIv != null ? explicitIv.clone() : SourceCastProxy.sequenceIv(sequence));
                    segments.put(mapId, new SegmentSpec(mapId, mapUri, activeKeyUri, iv, mapRange, true, 0));
                    hasInitMap = true;
                    template.append("#EXT-X-MAP:URI=\"").append(SEG_BASE_PLACEHOLDER).append('/').append(mapId).append("\"\n");
                    continue;
                }
                if (line.startsWith("#EXTINF:")) {
                    String num = line.substring("#EXTINF:".length()).split(",", 2)[0].trim();
                    try {
                        double d = Double.parseDouble(num);
                        if (Double.isFinite(d) && d > 0) pendingDuration = d;
                    } catch (NumberFormatException ignored) {}
                    template.append(line).append('\n');
                    continue;
                }
                if (line.startsWith("#")) {
                    template.append(line).append('\n');
                    continue;
                }
                if (segIndex >= MAX_SEGMENTS) throw new IOException("HLS 分片数量超出上限");
                URI segUri = resolveUri(baseUri, line);
                String segRange = null;
                if (byteRangeLength > 0) {
                    long start = byteRangeOffset >= 0 ? byteRangeOffset : (segUri.equals(lastByteRangeUri) ? nextAutoOffset : 0L);
                    long end = start + byteRangeLength - 1;
                    segRange = "bytes=" + start + "-" + end;
                    nextAutoOffset = end + 1;
                    lastByteRangeUri = segUri;
                    byteRangeLength = -1;
                    byteRangeOffset = -1;
                }
                String lowerPath = segUri.getPath() == null ? "" : segUri.getPath().toLowerCase(Locale.ROOT);
                String ext = hasInitMap || lowerPath.endsWith(".m4s") ? ".m4s" : lowerPath.endsWith(".mp4") ? ".mp4" : ".ts";
                String segId = "s" + (segIndex++) + ext;
                byte[] iv = activeKeyUri == null ? null : (explicitIv != null ? explicitIv.clone() : SourceCastProxy.sequenceIv(sequence));
                segments.put(segId, new SegmentSpec(segId, segUri, activeKeyUri, iv, segRange, false, pendingDuration));
                totalSeconds += pendingDuration;
                pendingDuration = 0;
                sequence++;
                template.append(SEG_BASE_PLACEHOLDER).append('/').append(segId).append('\n');
            }
            if (!sawHeader || segments.isEmpty()) throw new IOException("HLS 清单没有可播分片");
            String out = template.toString();
            if (hasEndlist && !hasPlaylistType) {
                out = out.replaceFirst("#EXTM3U\\n", "#EXTM3U\n#EXT-X-PLAYLIST-TYPE:VOD\n");
            }
            return new ParsedPlaylist(out, segments, totalSeconds, hasInitMap, firstKeyUri);
        }

        private static URI resolveUri(URI baseUri, String raw) throws IOException {
            if (raw == null || raw.trim().isEmpty()) throw new IOException("媒体分片地址为空");
            String clean = TvBoxHttp.escapeLooseUri(raw.trim());
            try {
                if (clean.startsWith("http://") || clean.startsWith("https://")) return URI.create(clean);
                if (clean.startsWith("//")) {
                    String scheme = (baseUri != null && baseUri.getScheme() != null) ? baseUri.getScheme() : "https";
                    return URI.create(scheme + ":" + clean);
                }
                if (baseUri == null) throw new IOException("缺少基础地址");
                return baseUri.resolve(clean);
            } catch (Exception e) {
                throw new IOException("媒体分片地址无效");
            }
        }

        List<SegmentSpec> segmentList() { return orderedSegments; }

        void retain() { refs.incrementAndGet(); }

        void release() {
            if (refs.decrementAndGet() <= 0) closeNow();
        }

        @Override public void revoke() { closeNow(); }

        private void closeNow() {
            if (!closed.compareAndSet(false, true)) return;
            for (byte[] key : keyCache.values()) {
                if (key != null) Arrays.fill(key, (byte) 0);
            }
            keyCache.clear();
        }

        String diagnostics() {
            String variant = (selectedVariant != null && !selectedVariant.label.isEmpty())
                ? "，画质=" + selectedVariant.label : "";
            return "TVBox 代理：格式=" + (hls ? "HLS" : "直连流")
                + variant
                + (hls ? "，分片数=" + orderedSegments.size() + "，清单GET=" + playlistGets.get() + "，分片GET=" + segmentGets.get()
                    : "，直连GET=" + progressiveGets.get())
                + "，上游失败=" + upstreamErrors.get()
                + "，最近上游HTTP=" + (lastUpstreamStatus == 0 ? "无" : lastUpstreamStatus);
        }

        byte[] fetchKey(URI keyUri, long deadlineNanos, BooleanSupplier alive) throws IOException {
            String cacheKey = keyUri.toASCIIString();
            byte[] cached = keyCache.get(cacheKey);
            if (cached != null) return cached;
            try (UpstreamReply reply = upstream.open(keyUri, "GET", headers, null, deadlineNanos, alive)) {
                lastUpstreamStatus = reply.code;
                if (reply.code != 200 && reply.code != 206) {
                    upstreamErrors.incrementAndGet();
                    throw new IOException("AES 密钥请求失败（HTTP " + reply.code + "）");
                }
                byte[] raw = SourceCastProxy.readBounded(reply.stream, 64, alive, deadlineNanos);
                if (raw.length != 16) throw new IOException("AES 密钥长度无效（" + raw.length + "B）");
                byte[] copy = raw.clone();
                byte[] existing = keyCache.putIfAbsent(cacheKey, copy);
                if (existing != null) {
                    Arrays.fill(copy, (byte) 0);
                    return existing;
                }
                return copy;
            }
        }

        byte[] renderPlaylist(String origin, String prefix) {
            // Normalize slash so origin + prefix + "/seg" NEVER produces "<token>seg/..."
            String cleanPrefix = prefix == null ? "" : (prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix);
            String base = origin + cleanPrefix + "/seg";
            return playlistTemplate.replace(SEG_BASE_PLACEHOLDER, base).getBytes(StandardCharsets.UTF_8);
        }

        @Override public String entryName() {
            return hls ? "index.m3u8" : "video.mp4";
        }

        @Override public void serve(String subPath, String method, String rangeHeader, String origin, String prefix,
                                    String extraHeaders, OutputStream output, BooleanSupplier alive,
                                    IntConsumer onBytes, IntConsumer onStatus) throws IOException {
            BooleanSupplier active = () -> !closed.get() && (alive == null || alive.getAsBoolean());
            String extra = extraHeaders == null ? "" : extraHeaders;
            if (!active.getAsBoolean()) {
                writeEmpty(output, 410, "Gone", extra, onStatus);
                return;
            }
            boolean head = "HEAD".equalsIgnoreCase(method);
            if (!head && !"GET".equalsIgnoreCase(method)) {
                writeEmpty(output, 405, "Method Not Allowed", "Allow: GET, HEAD\r\n" + extra, onStatus);
                return;
            }
            if (hls && (subPath == null || subPath.isEmpty() || "index.m3u8".equals(subPath))) {
                playlistGets.incrementAndGet();
                byte[] body = renderPlaylist(origin, prefix);
                writeBytes(output, 200, "application/vnd.apple.mpegurl", body, null, head, extra, onBytes, onStatus);
                return;
            }
            if (hls && subPath != null && subPath.startsWith("seg/")) {
                String segId = subPath.substring(4);
                SegmentSpec seg = segments.get(segId);
                if (seg == null) {
                    writeEmpty(output, 404, "Not Found", extra, onStatus);
                    return;
                }
                segmentGets.incrementAndGet();
                serveSegment(seg, head, rangeHeader, extra, output, active, onBytes, onStatus);
                return;
            }
            if (!hls && (subPath == null || subPath.isEmpty() || "video.mp4".equals(subPath))) {
                progressiveGets.incrementAndGet();
                serveProgressive(head, rangeHeader, extra, output, active, onBytes, onStatus);
                return;
            }
            writeEmpty(output, 404, "Not Found", extra, onStatus);
        }

        private void serveSegment(SegmentSpec spec, boolean head, String rangeHeader, String extra,
                                  OutputStream output, BooleanSupplier alive,
                                  IntConsumer onBytes, IntConsumer onStatus) throws IOException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            String mime = spec.initMap || spec.id.endsWith(".mp4") || spec.id.endsWith(".m4s") ? "video/mp4" : "video/mp2t";
            if (spec.keyUri != null) {
                byte[] plain;
                try {
                    byte[] key = fetchKey(spec.keyUri, deadline, alive);
                    byte[] cipherBytes = fetchSegmentBytes(spec, MAX_ENCRYPTED_SEGMENT_BYTES, deadline, alive);
                    plain = SourceCastProxy.decryptAes128(cipherBytes, key, spec.iv);
                    if (!spec.initMap) {
                        int offset = SourceCastProxy.findTsOffset(plain, plain.length);
                        if (offset > 0) plain = Arrays.copyOfRange(plain, offset, plain.length);
                    }
                } catch (IOException error) {
                    upstreamErrors.incrementAndGet();
                    writeEmpty(output, 502, "Bad Gateway", extra, onStatus);
                    return;
                }
                serveByteArrayRange(output, mime, plain, rangeHeader, head, extra, onBytes, onStatus);
                return;
            }

            String validClientRange = rangeHeader != null && RANGE_SINGLE.matcher(rangeHeader).matches() ? rangeHeader : null;
            String upstreamRange = spec.byteRangeHeader != null ? spec.byteRangeHeader : validClientRange;
            if (head && spec.byteRangeHeader == null) {
                try (UpstreamReply reply = upstream.open(spec.uri, "HEAD", headers, validClientRange, deadline, alive)) {
                    lastUpstreamStatus = reply.code;
                    if (reply.code == 200 || reply.code == 206) {
                        int outCode = (validClientRange == null && reply.code == 206) ? 200 : reply.code;
                        writeStreamHeaders(output, outCode, mime, reply.contentLength, outCode == 206 ? reply.contentRange : null, extra, onStatus);
                        return;
                    }
                } catch (IOException ignored) {}
                writeStreamHeaders(output, 200, mime, -1, null, extra, onStatus);
                return;
            }

            try (UpstreamReply reply = upstream.open(spec.uri, "GET", headers, upstreamRange, deadline, alive)) {
                lastUpstreamStatus = reply.code;
                if (reply.code != 200 && reply.code != 206) {
                    upstreamErrors.incrementAndGet();
                    writeEmpty(output, 502, "Bad Gateway", extra, onStatus);
                    return;
                }
                if (reply.contentLength > MAX_UNENCRYPTED_SEGMENT_BYTES) throw new IOException("分片体积超限");
                if (spec.byteRangeHeader != null && validClientRange != null) {
                    byte[] raw = SourceCastProxy.readBounded(reply.stream, MAX_ENCRYPTED_SEGMENT_BYTES, alive, deadline);
                    if (!spec.initMap) {
                        int offset = SourceCastProxy.findTsOffset(raw, raw.length);
                        if (offset > 0) raw = Arrays.copyOfRange(raw, offset, raw.length);
                    }
                    serveByteArrayRange(output, mime, raw, validClientRange, head, extra, onBytes, onStatus);
                    return;
                }
                byte[] peek = new byte[4096];
                int peekLen = fillBuffer(reply.stream, peek, alive);
                int tsOffset = (!spec.initMap && validClientRange == null) ? SourceCastProxy.findTsOffset(peek, peekLen) : 0;
                long outLength = reply.contentLength >= 0 ? Math.max(0L, reply.contentLength - tsOffset) : -1L;
                int outCode = (validClientRange == null && reply.code == 206) ? 200 : reply.code;
                String outRange = outCode == 206 ? reply.contentRange : null;
                writeStreamHeaders(output, outCode, mime, outLength, outRange, extra, onStatus);
                if (head) return;
                long sent = 0;
                if (peekLen > tsOffset) {
                    int chunk = peekLen - tsOffset;
                    output.write(peek, tsOffset, chunk);
                    sent += chunk;
                    if (onBytes != null) onBytes.accept(chunk);
                }
                byte[] buf = new byte[32768];
                int n;
                while ((n = reply.stream.read(buf)) != -1) {
                    if (!alive.getAsBoolean()) throw new InterruptedIOException("投屏代理已停止");
                    sent += n;
                    if (sent > MAX_UNENCRYPTED_SEGMENT_BYTES) throw new IOException("分片体积超限");
                    output.write(buf, 0, n);
                    if (onBytes != null) onBytes.accept(n);
                }
                output.flush();
            } catch (IOException error) {
                upstreamErrors.incrementAndGet();
                throw error;
            }
        }

        private byte[] fetchSegmentBytes(SegmentSpec spec, int maxBytes, long deadline, BooleanSupplier alive) throws IOException {
            try (UpstreamReply reply = upstream.open(spec.uri, "GET", headers, spec.byteRangeHeader, deadline, alive)) {
                lastUpstreamStatus = reply.code;
                if (reply.code != 200 && reply.code != 206) throw new IOException("分片请求失败 HTTP " + reply.code);
                if (reply.contentLength > maxBytes) throw new IOException("加密分片超过大小限制");
                return SourceCastProxy.readBounded(reply.stream, maxBytes, alive, deadline);
            }
        }

        private void serveProgressive(boolean head, String rangeHeader, String extra,
                                      OutputStream output, BooleanSupplier alive,
                                      IntConsumer onBytes, IntConsumer onStatus) throws IOException {
            long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(15);
            String validRange = rangeHeader != null && RANGE_SINGLE.matcher(rangeHeader).matches() ? rangeHeader : null;
            String dlnaExtra = extra.contains("transferMode.dlna.org")
                ? extra + "contentFeatures.dlna.org: " + DLNA_MP4_FEATURES + "\r\nExt:\r\n"
                : extra;
            if (head) {
                try (UpstreamReply reply = upstream.open(resolvedProgressiveUri, "HEAD", headers, validRange, deadline, alive)) {
                    lastUpstreamStatus = reply.code;
                    if (reply.code == 200 || reply.code == 206) {
                        int outCode = (validRange == null && reply.code == 206) ? 200 : reply.code;
                        long len = reply.contentLength >= 0 ? reply.contentLength : (validRange == null ? knownProgressiveLength : -1L);
                        writeStreamHeaders(output, outCode, progressiveMime, len, outCode == 206 ? reply.contentRange : null, dlnaExtra, onStatus);
                        return;
                    }
                } catch (IOException ignored) {}
                writeStreamHeaders(output, 200, progressiveMime, validRange == null ? knownProgressiveLength : -1L, null, dlnaExtra, onStatus);
                return;
            }
            try (UpstreamReply reply = upstream.open(resolvedProgressiveUri, "GET", headers, validRange, deadline, alive)) {
                lastUpstreamStatus = reply.code;
                if (reply.code != 200 && reply.code != 206) {
                    upstreamErrors.incrementAndGet();
                    writeEmpty(output, reply.code == 416 ? 416 : 502, reply.code == 416 ? "Range Not Satisfiable" : "Bad Gateway", extra, onStatus);
                    return;
                }
                if (reply.contentLength > MAX_PROGRESSIVE_BYTES) throw new IOException("视频体积超限");
                int outCode = (validRange == null && reply.code == 206) ? 200 : reply.code;
                String outRange = outCode == 206 ? reply.contentRange : null;
                long outLen = reply.contentLength >= 0 ? reply.contentLength : (outCode == 200 && validRange == null ? knownProgressiveLength : -1L);
                writeStreamHeaders(output, outCode, progressiveMime, outLen, outRange, dlnaExtra, onStatus);
                byte[] buf = new byte[32768];
                long sent = 0;
                int n;
                while ((n = reply.stream.read(buf)) != -1) {
                    if (!alive.getAsBoolean()) throw new InterruptedIOException("投屏代理已停止");
                    sent += n;
                    if (sent > MAX_PROGRESSIVE_BYTES) throw new IOException("视频体积超限");
                    output.write(buf, 0, n);
                    if (onBytes != null) onBytes.accept(n);
                }
                output.flush();
            } catch (IOException error) {
                upstreamErrors.incrementAndGet();
                throw error;
            }
        }
    }

    // ==================== Optional TS -> MP4 Compatibility Remux ====================

    private static final class CachedRemux {
        final File file;
        final Runnable retain;
        final Runnable release;
        CachedRemux(File file, Runnable retain, Runnable release) {
            this.file = file;
            this.retain = retain;
            this.release = release;
        }
    }

    private static CachedRemux remuxHlsToMp4(Context context, String seriesKey, String epKey,
                                             RelayStream relay, long maxBytes, BooleanSupplier alive) throws Exception {
        if (relay == null || !relay.hls) throw new IOException("仅 HLS 片源需要转 MP4");
        if (relay.hasInitMap) throw new IOException("该片源为分段 MP4 HLS，请切换「代理直投」模式投屏");
        File dir = remuxCacheDir(context);
        String name = sha256(seriesKey + "\n" + epKey + "\nv1") + ".mp4";
        File target = new File(dir, name);
        pinRemux(name);
        boolean handedOff = false;
        try {
            long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
            checkAlive(alive, deadline);
            if (target.isFile() && target.length() > 0 && target.length() <= maxBytes) {
                try {
                    DlnaSessionFile.validate(target);
                    target.setLastModified(System.currentTimeMillis());
                    CachedRemux hit = new CachedRemux(target, () -> pinRemux(name), () -> unpinRemux(dir, name));
                    handedOff = true;
                    return hit;
                } catch (IOException invalid) {
                    target.delete();
                }
            }
            boolean acquired = false;
            try {
                while (!acquired) {
                    checkAlive(alive, deadline);
                    acquired = REMUX_SERIAL.tryAcquire(100, TimeUnit.MILLISECONDS);
                }
                checkAlive(alive, deadline);
                pruneIdleRemux(dir, maxBytes);
                if (target.isFile() && target.length() > 0 && target.length() <= maxBytes) {
                    try {
                        DlnaSessionFile.validate(target);
                        target.setLastModified(System.currentTimeMillis());
                        CachedRemux hit = new CachedRemux(target, () -> pinRemux(name), () -> unpinRemux(dir, name));
                        handedOff = true;
                        return hit;
                    } catch (IOException ignored) {
                        target.delete();
                    }
                }
                File scratch = new File(dir, "work");
                if (LegacyFiles.isSymbolicLink(scratch) || (!scratch.isDirectory() && !scratch.mkdirs())) {
                    throw new IOException("TVBox 转码临时目录创建失败");
                }
                File tsFile = new File(scratch, "source.ts");
                File partFile = new File(dir, name + ".part");
                if (tsFile.exists()) tsFile.delete();
                if (partFile.exists()) partFile.delete();
                try {
                    downloadSegmentsToTs(relay, tsFile, maxBytes, alive, deadline);
                    SourceCastRemuxer.remuxTsToMp4(tsFile, partFile, maxBytes, alive, deadline);
                    DlnaSessionFile.validate(partFile);
                    if (partFile.length() > maxBytes) {
                        throw new IOException("本集转 MP4 后超出大小限制（" + (maxBytes / (1024 * 1024)) + " MB），请切回「代理直投」模式");
                    }
                    LegacyFiles.move(partFile, target, true);
                    target.setLastModified(System.currentTimeMillis());
                } finally {
                    if (tsFile.exists()) tsFile.delete();
                    if (partFile.exists()) partFile.delete();
                }
                CachedRemux built = new CachedRemux(target, () -> pinRemux(name), () -> unpinRemux(dir, name));
                handedOff = true;
                return built;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("TVBox 转 MP4 已取消");
            } finally {
                if (acquired) REMUX_SERIAL.release();
            }
        } finally {
            if (!handedOff) unpinRemux(dir, name);
        }
    }

    private static void downloadSegmentsToTs(RelayStream relay, File outputTs, long maxBytes,
                                             BooleanSupplier alive, long deadlineNanos) throws IOException {
        List<SegmentSpec> segs = relay.segmentList();
        if (segs.isEmpty()) throw new IOException("HLS 清单没有可转码分片");
        long written = 0;
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(outputTs), 65536)) {
            for (SegmentSpec seg : segs) {
                checkAlive(alive, deadlineNanos);
                if (seg.initMap) throw new IOException("该片源为分段 MP4 HLS，请切换「代理直投」模式投屏");
                long remaining = maxBytes - written;
                if (remaining <= 0) {
                    throw new IOException("本集体积超过转 MP4 限制（" + (maxBytes / (1024 * 1024)) + " MB），请切回「代理直投」模式");
                }
                int segCap = (int) Math.min(MAX_ENCRYPTED_SEGMENT_BYTES, remaining);
                byte[] raw;
                try (UpstreamReply reply = relay.upstream.open(seg.uri, "GET", relay.headers, seg.byteRangeHeader, deadlineNanos, alive)) {
                    if (reply.code != 200 && reply.code != 206) throw new IOException("分片下载失败（HTTP " + reply.code + "）");
                    raw = SourceCastProxy.readBounded(reply.stream, segCap, alive, deadlineNanos);
                }
                byte[] plain = seg.keyUri != null
                    ? SourceCastProxy.decryptAes128(raw, relay.fetchKey(seg.keyUri, deadlineNanos, alive), seg.iv)
                    : raw;
                try {
                    int offset = SourceCastProxy.findTsOffset(plain, plain.length);
                    int len = plain.length - offset;
                    if (len < 188 || plain[offset] != 0x47) {
                        throw new IOException("分片不是标准 MPEG-TS，请切回「代理直投」模式");
                    }
                    len -= (len % 188);
                    if (len > remaining) {
                        throw new IOException("本集体积超过转 MP4 限制（" + (maxBytes / (1024 * 1024)) + " MB），请切回「代理直投」模式");
                    }
                    out.write(plain, offset, len);
                    written += len;
                } finally {
                    if (seg.keyUri != null) Arrays.fill(plain, (byte) 0);
                }
            }
            out.flush();
        }
        if (written < 188) throw new IOException("视频分片为空");
    }

    private static File remuxCacheDir(Context context) throws IOException {
        File dir = new File(context.getApplicationContext().getCacheDir(), "tvbox-cast-mp4");
        if (LegacyFiles.isSymbolicLink(dir)) throw new IOException("TVBox 缓存目录无效");
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException("TVBox 缓存目录创建失败");
        return dir;
    }

    private static synchronized void pinRemux(String name) {
        REMUX_PINS.put(name, REMUX_PINS.getOrDefault(name, 0) + 1);
    }

    private static void unpinRemux(File dir, String name) {
        synchronized (TvBoxCastSource.class) {
            int c = REMUX_PINS.getOrDefault(name, 0);
            if (c <= 1) REMUX_PINS.remove(name);
            else REMUX_PINS.put(name, c - 1);
        }
        try { pruneIdleRemux(dir, 0L); } catch (IOException ignored) {}
    }

    private static void pruneIdleRemux(Context context) {
        try { pruneIdleRemux(remuxCacheDir(context), 0L); } catch (IOException ignored) {}
    }

    private static synchronized void pruneIdleRemux(File dir, long reserveBytes) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) return;
        List<File> cached = new ArrayList<>();
        long total = 0;
        for (File f : files) {
            if (!f.isFile() || !f.getName().endsWith(".mp4")) continue;
            cached.add(f);
            total += f.length();
        }
        cached.sort(Comparator.comparingLong(File::lastModified));
        long budget = Math.max(0L, REMUX_CACHE_BUDGET - reserveBytes);
        int idleKept = 0;
        for (int i = cached.size() - 1; i >= 0; i--) {
            File f = cached.get(i);
            if (REMUX_PINS.containsKey(f.getName())) continue;
            idleKept++;
            if (idleKept > 2 || total > budget) {
                total -= f.length();
                f.delete();
            }
        }
    }

    // ==================== HTTP Wire & Utility Helpers ====================

    private static String normalizeProgressiveMime(String contentType, String lowerPath) {
        String ct = contentType == null ? "" : contentType.trim();
        int semi = ct.indexOf(';');
        if (semi >= 0) ct = ct.substring(0, semi).trim();
        String low = ct.toLowerCase(Locale.ROOT);
        if (low.startsWith("video/") || low.startsWith("audio/")) return ct;
        if (lowerPath != null) {
            if (lowerPath.endsWith(".mkv")) return "video/x-matroska";
            if (lowerPath.endsWith(".flv")) return "video/x-flv";
            if (lowerPath.endsWith(".webm")) return "video/webm";
            if (lowerPath.endsWith(".ts")) return "video/mp2t";
        }
        return "video/mp4";
    }

    private static byte[] readHeadBytes(InputStream in, int max, BooleanSupplier alive) throws IOException {
        byte[] buf = new byte[max];
        int total = 0;
        while (total < max) {
            if (alive != null && !alive.getAsBoolean()) throw new InterruptedIOException("投屏准备已取消");
            int n = in.read(buf, total, max - total);
            if (n < 0) break;
            total += n;
            if (total >= 64) break;
        }
        return total == buf.length ? buf : Arrays.copyOf(buf, total);
    }

    private static int fillBuffer(InputStream in, byte[] buf, BooleanSupplier alive) throws IOException {
        int total = 0;
        while (total < buf.length) {
            if (!alive.getAsBoolean()) throw new InterruptedIOException("投屏代理已停止");
            int n = in.read(buf, total, buf.length - total);
            if (n < 0) break;
            total += n;
        }
        return total;
    }

    private static void checkAlive(BooleanSupplier alive, long deadlineNanos) throws IOException {
        if (Thread.currentThread().isInterrupted() || (alive != null && !alive.getAsBoolean())) {
            throw new InterruptedIOException("投屏准备已取消");
        }
        if (System.nanoTime() - deadlineNanos >= 0) {
            throw new java.net.SocketTimeoutException("TVBox 投屏媒体准备超时");
        }
    }

    private static void serveByteArrayRange(OutputStream output, String mime, byte[] data, String rangeHeader,
                                            boolean head, String extra, IntConsumer onBytes, IntConsumer onStatus) throws IOException {
        int size = data.length;
        if (rangeHeader == null || rangeHeader.isEmpty()) {
            writeBytes(output, 200, mime, data, null, head, extra, onBytes, onStatus);
            return;
        }
        Matcher m = RANGE_SINGLE.matcher(rangeHeader);
        if (!m.matches() || size == 0) {
            writeEmpty(output, 416, "Range Not Satisfiable", "Content-Range: bytes */" + size + "\r\n" + extra, onStatus);
            return;
        }
        long start, end;
        try {
            if (m.group(3) != null) {
                long suffix = Long.parseLong(m.group(3));
                if (suffix <= 0) throw new IllegalArgumentException();
                start = Math.max(0L, size - suffix);
                end = size - 1L;
            } else {
                start = Long.parseLong(m.group(1));
                end = m.group(2).isEmpty() ? size - 1L : Long.parseLong(m.group(2));
            }
        } catch (RuntimeException bad) {
            writeEmpty(output, 416, "Range Not Satisfiable", "Content-Range: bytes */" + size + "\r\n" + extra, onStatus);
            return;
        }
        if (start >= size || start > end) {
            writeEmpty(output, 416, "Range Not Satisfiable", "Content-Range: bytes */" + size + "\r\n" + extra, onStatus);
            return;
        }
        end = Math.min(end, size - 1L);
        byte[] slice = Arrays.copyOfRange(data, (int) start, (int) end + 1);
        writeBytes(output, 206, mime, slice, "bytes " + start + "-" + end + "/" + size, head, extra, onBytes, onStatus);
    }

    private static void writeBytes(OutputStream output, int code, String mime, byte[] body, String contentRange,
                                   boolean head, String extra, IntConsumer onBytes, IntConsumer onStatus) throws IOException {
        writeStreamHeaders(output, code, mime, body.length, contentRange, extra, onStatus);
        if (!head && body.length > 0) {
            int offset = 0;
            while (offset < body.length) {
                int len = Math.min(32768, body.length - offset);
                output.write(body, offset, len);
                if (onBytes != null) onBytes.accept(len);
                offset += len;
            }
            output.flush();
        }
    }

    private static void writeStreamHeaders(OutputStream output, int code, String mime, long length,
                                           String contentRange, String extra, IntConsumer onStatus) throws IOException {
        StringBuilder head = new StringBuilder(256);
        head.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n");
        head.append("Connection: close\r\n");
        head.append("Content-Type: ").append(mime).append("\r\n");
        head.append("Accept-Ranges: bytes\r\n");
        if (length >= 0) head.append("Content-Length: ").append(length).append("\r\n");
        if (contentRange != null) head.append("Content-Range: ").append(contentRange).append("\r\n");
        if (extra != null && !extra.isEmpty()) head.append(extra);
        head.append("\r\n");
        output.write(head.toString().getBytes(StandardCharsets.US_ASCII));
        if (onStatus != null) onStatus.accept(code);
        output.flush();
    }

    private static void writeEmpty(OutputStream output, int code, String reason, String extra, IntConsumer onStatus) throws IOException {
        String hdr = "HTTP/1.1 " + code + " " + reason + "\r\nConnection: close\r\nContent-Length: 0\r\n"
            + (extra == null ? "" : extra) + "\r\n";
        output.write(hdr.getBytes(StandardCharsets.US_ASCII));
        if (onStatus != null) onStatus.accept(code);
        output.flush();
    }

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 206: return "Partial Content";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 410: return "Gone";
            case 416: return "Range Not Satisfiable";
            case 502: return "Bad Gateway";
            default: return "OK";
        }
    }

    private static String sha256(String text) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(64);
            for (byte b : digest) out.append(String.format(Locale.ROOT, "%02x", b & 255));
            return out.toString();
        } catch (Exception e) {
            throw new IOException("摘要计算失败", e);
        }
    }
}
