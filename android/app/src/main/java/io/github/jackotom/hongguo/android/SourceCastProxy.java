package io.github.jackotom.hongguo.android;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.Proxy;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** LAN casting HTTP proxy for the 21 external sources (HLS with transparent AES-128
 *  decryption + master playlist unwrapping + fake-header TS stripping, and progressive
 *  MP4 with Range forwarding). Shares the bound LAN servers' peer/token isolation. */
final class SourceCastProxy {
    static final int MAX_PLAYLIST_BYTES = 2 * 1024 * 1024;
    static final int MAX_SEGMENTS = 6000;
    static final int MAX_ENCRYPTED_SEGMENT_BYTES = 32 * 1024 * 1024;
    static final long MAX_UNENCRYPTED_SEGMENT_BYTES = 64L * 1024 * 1024;
    static final long MAX_PROGRESSIVE_BYTES = 4L * 1024 * 1024 * 1024;
    private static final String SEG_BASE_PLACEHOLDER = "__HONGGUO_CAST_SEG_BASE__";
    private static final String DLNA_MP4_FEATURES = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";
    private static final Pattern RANGE_SINGLE = Pattern.compile("bytes=(?:([0-9]+)-([0-9]*)|-([0-9]+))");
    private static final Pattern CONTENT_RANGE_TOTAL = Pattern.compile("bytes\\s+[0-9]+-[0-9]+/([0-9]+)");
    private static final Pattern ATTR_PAIR = Pattern.compile("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]+)(?:,|$)");
    private static volatile OkHttpClient sharedClient;

    private SourceCastProxy() { }

    /** Seam for offline unit tests; production uses OkHttp + NetworkGuard DoH DNS. */
    interface Upstream {
        UpstreamReply open(SourcePlaybackSessions.Session session, URI target, String method,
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
                try { closer.close(); } catch (Exception ignored) { }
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

    static final class Entry implements DlnaSession.ProxyStream {
        final SourcePlaybackSessions.Session session;
        final Upstream upstream;
        final boolean hls;
        final boolean hasInitMap;
        final double durationSeconds;
        final URI resolvedMp4Uri;
        final long knownMp4Length;
        final HlsVariantSelector.Variant selectedVariant;
        private final String playlistTemplate;
        private final Map<String, SegmentSpec> segments;
        private final List<SegmentSpec> orderedSegments;
        private final ConcurrentHashMap<String, byte[]> keyCache = new ConcurrentHashMap<>();
        private final AtomicInteger refs = new AtomicInteger(1);
        private final AtomicBoolean closed = new AtomicBoolean();
        private final AtomicLong playlistGets = new AtomicLong();
        private final AtomicLong segmentGets = new AtomicLong();
        private final AtomicLong mp4Gets = new AtomicLong();
        private final AtomicLong upstreamErrors = new AtomicLong();
        private volatile int lastUpstreamStatus;

        private Entry(SourcePlaybackSessions.Session session, Upstream upstream, boolean hls,
                      boolean hasInitMap, double durationSeconds, URI resolvedMp4Uri, long knownMp4Length,
                      String playlistTemplate, LinkedHashMap<String, SegmentSpec> segments,
                      HlsVariantSelector.Variant selectedVariant) {
            this.session = session;
            this.upstream = upstream;
            this.hls = hls;
            this.hasInitMap = hasInitMap;
            this.durationSeconds = durationSeconds;
            this.resolvedMp4Uri = resolvedMp4Uri;
            this.knownMp4Length = knownMp4Length;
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

        @Override public String entryName() {
            return hls ? "index.m3u8" : "video.mp4";
        }

        List<SegmentSpec> segmentList() { return orderedSegments; }

        void retain() { refs.incrementAndGet(); }

        void release() {
            if (refs.decrementAndGet() <= 0) closeNow();
        }

        @Override public void revoke() {
            closeNow();
        }

        private void closeNow() {
            if (!closed.compareAndSet(false, true)) return;
            session.closeSession();
            for (byte[] key : keyCache.values()) {
                if (key != null) Arrays.fill(key, (byte) 0);
            }
            keyCache.clear();
        }

        boolean isAlive() {
            return !closed.get() && session.active();
        }

        String diagnostics() {
            String variantInfo = selectedVariant != null && !selectedVariant.label.isEmpty()
                ? "，画质=" + selectedVariant.label
                : (!session.activeModuleVariantLabel().isEmpty() ? "，线路=" + session.activeModuleVariantLabel() : "");
            return "外源代理(" + session.sourceId + ")：格式=" + (hls ? "HLS" : "MP4")
                + variantInfo
                + (hls ? "，分片数=" + orderedSegments.size() + "，清单GET=" + playlistGets.get() + "，分片GET=" + segmentGets.get()
                    : "，MP4 GET=" + mp4Gets.get())
                + "，上游失败=" + upstreamErrors.get()
                + "，最近上游HTTP=" + (lastUpstreamStatus == 0 ? "无" : lastUpstreamStatus);
        }

        byte[] fetchKey(URI keyUri, long deadlineNanos, BooleanSupplier alive) throws IOException {
            if (session.hlsKey != null && session.hlsKey.length == 16) {
                return session.hlsKey.clone();
            }
            String cacheKey = keyUri.toASCIIString();
            byte[] cached = keyCache.get(cacheKey);
            if (cached != null) return cached;
            try (UpstreamReply reply = upstream.open(session, keyUri, "GET", null, deadlineNanos, alive)) {
                lastUpstreamStatus = reply.code;
                if (reply.code != 200 && reply.code != 206) {
                    upstreamErrors.incrementAndGet();
                    throw new IOException("AES 密钥请求失败（HTTP " + reply.code + "）");
                }
                byte[] raw = readBounded(reply.stream, 64, alive, deadlineNanos);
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
            String base = origin + prefix + "/seg";
            return playlistTemplate.replace(SEG_BASE_PLACEHOLDER, base).getBytes(StandardCharsets.UTF_8);
        }

        @Override public void serve(String subPath, String method, String rangeHeader, String origin, String prefix,
                                    String extraHeaders, OutputStream output, BooleanSupplier alive,
                                    IntConsumer onBytes, IntConsumer onStatus) throws IOException {
            BooleanSupplier active = () -> !closed.get() && session.active() && (alive == null || alive.getAsBoolean());
            String extra = extraHeaders == null ? "" : extraHeaders;
            if (!active.getAsBoolean()) {
                writeEmpty(output, 410, "Gone", extra, onStatus);
                return;
            }
            boolean head = "HEAD".equals(method);
            if (!head && !"GET".equals(method)) {
                writeEmpty(output, 405, "Method Not Allowed", "Allow: GET, HEAD\r\n" + extra, onStatus);
                return;
            }
            if (hls && "index.m3u8".equals(subPath)) {
                playlistGets.incrementAndGet();
                byte[] body = renderPlaylist(origin, prefix);
                writeBytes(output, 200, "application/vnd.apple.mpegurl", body, null, head, extra, onBytes, onStatus);
                return;
            }
            if (hls && subPath != null && subPath.startsWith("seg/")) {
                String segId = subPath.substring(4);
                SegmentSpec spec = segments.get(segId);
                if (spec == null) {
                    writeEmpty(output, 404, "Not Found", extra, onStatus);
                    return;
                }
                segmentGets.incrementAndGet();
                serveSegment(spec, head, rangeHeader, extra, output, active, onBytes, onStatus);
                return;
            }
            if (!hls && "video.mp4".equals(subPath)) {
                mp4Gets.incrementAndGet();
                serveProgressiveMp4(head, rangeHeader, extra, output, active, onBytes, onStatus);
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
                // Transparent AES-128 decryption on phone so every TV and browser sees clean unencrypted segments.
                byte[] plain;
                try {
                    byte[] key = fetchKey(spec.keyUri, deadline, alive);
                    byte[] cipherBytes = fetchSegmentBytes(spec, MAX_ENCRYPTED_SEGMENT_BYTES, deadline, alive);
                    plain = decryptAes128(cipherBytes, key, spec.iv);
                    if (!spec.initMap) {
                        int offset = findTsOffset(plain, plain.length);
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
            // Unencrypted segment: stream directly to keep memory footprint tiny, stripping fake image headers if present.
            String validClientRange = rangeHeader != null && RANGE_SINGLE.matcher(rangeHeader).matches() ? rangeHeader : null;
            String upstreamRange = spec.byteRangeHeader != null ? spec.byteRangeHeader : validClientRange;
            if (head && spec.byteRangeHeader == null) {
                try (UpstreamReply reply = upstream.open(session, spec.uri, "HEAD", validClientRange, deadline, alive)) {
                    lastUpstreamStatus = reply.code;
                    if (reply.code == 200 || reply.code == 206) {
                        int outCode = (validClientRange == null && reply.code == 206) ? 200 : reply.code;
                        writeStreamHeaders(output, outCode, mime, reply.contentLength, outCode == 206 ? reply.contentRange : null, extra, onStatus);
                        return;
                    }
                } catch (IOException ignored) { }
                // Fallback when CDN rejects HEAD: reply 200 without Content-Length so player proceeds to GET.
                writeStreamHeaders(output, 200, mime, -1, null, extra, onStatus);
                return;
            }
            try (UpstreamReply reply = upstream.open(session, spec.uri, "GET", upstreamRange, deadline, alive)) {
                lastUpstreamStatus = reply.code;
                if (reply.code != 200 && reply.code != 206) {
                    upstreamErrors.incrementAndGet();
                    writeEmpty(output, 502, "Bad Gateway", extra, onStatus);
                    return;
                }
                rejectNonMediaContentType(reply.contentType);
                if (reply.contentLength > MAX_UNENCRYPTED_SEGMENT_BYTES) throw new IOException("分片体积超限");
                if (spec.byteRangeHeader != null && validClientRange != null) {
                    // Rare case: both playlist BYTERANGE and client Range present. Buffer bounded segment slice.
                    byte[] raw = readBounded(reply.stream, MAX_ENCRYPTED_SEGMENT_BYTES, alive, deadline);
                    if (!spec.initMap) {
                        int offset = findTsOffset(raw, raw.length);
                        if (offset > 0) raw = Arrays.copyOfRange(raw, offset, raw.length);
                    }
                    serveByteArrayRange(output, mime, raw, validClientRange, head, extra, onBytes, onStatus);
                    return;
                }
                byte[] peek = new byte[4096];
                int peekLen = fillBuffer(reply.stream, peek, alive);
                int tsOffset = (!spec.initMap && validClientRange == null) ? findTsOffset(peek, peekLen) : 0;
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
            try (UpstreamReply reply = upstream.open(session, spec.uri, "GET", spec.byteRangeHeader, deadline, alive)) {
                lastUpstreamStatus = reply.code;
                if (reply.code != 200 && reply.code != 206) throw new IOException("分片请求失败 HTTP " + reply.code);
                rejectNonMediaContentType(reply.contentType);
                if (reply.contentLength > maxBytes) throw new IOException("加密分片超过大小限制");
                return readBounded(reply.stream, maxBytes, alive, deadline);
            }
        }

        private void serveProgressiveMp4(boolean head, String rangeHeader, String extra,
                                         OutputStream output, BooleanSupplier alive,
                                         IntConsumer onBytes, IntConsumer onStatus) throws IOException {
            long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(10);
            String validRange = rangeHeader != null && RANGE_SINGLE.matcher(rangeHeader).matches() ? rangeHeader : null;
            String dlnaExtra = extra.contains("transferMode.dlna.org")
                ? extra + "contentFeatures.dlna.org: " + DLNA_MP4_FEATURES + "\r\nExt:\r\n"
                : extra;
            if (head) {
                try (UpstreamReply reply = upstream.open(session, resolvedMp4Uri, "HEAD", validRange, deadline, alive)) {
                    lastUpstreamStatus = reply.code;
                    if (reply.code == 200 || reply.code == 206) {
                        int outCode = (validRange == null && reply.code == 206) ? 200 : reply.code;
                        long len = reply.contentLength >= 0 ? reply.contentLength : (validRange == null ? knownMp4Length : -1L);
                        writeStreamHeaders(output, outCode, "video/mp4", len, outCode == 206 ? reply.contentRange : null, dlnaExtra, onStatus);
                        return;
                    }
                } catch (IOException ignored) { }
                // Some MP4 CDNs reject HEAD (403/405): synthesize from probed size if known.
                if (validRange == null && knownMp4Length > 0) {
                    writeStreamHeaders(output, 200, "video/mp4", knownMp4Length, null, dlnaExtra, onStatus);
                    return;
                }
                writeStreamHeaders(output, 200, "video/mp4", -1, null, dlnaExtra, onStatus);
                return;
            }
            try (UpstreamReply reply = upstream.open(session, resolvedMp4Uri, "GET", validRange, deadline, alive)) {
                lastUpstreamStatus = reply.code;
                if (reply.code != 200 && reply.code != 206) {
                    upstreamErrors.incrementAndGet();
                    writeEmpty(output, reply.code == 416 ? 416 : 502, reply.code == 416 ? "Range Not Satisfiable" : "Bad Gateway", extra, onStatus);
                    return;
                }
                rejectNonMediaContentType(reply.contentType);
                if (reply.contentLength > MAX_PROGRESSIVE_BYTES) throw new IOException("视频体积超限");
                int outCode = (validRange == null && reply.code == 206) ? 200 : reply.code;
                String outRange = outCode == 206 ? reply.contentRange : null;
                long outLen = reply.contentLength >= 0 ? reply.contentLength : (outCode == 200 && validRange == null ? knownMp4Length : -1L);
                writeStreamHeaders(output, outCode, "video/mp4", outLen, outRange, dlnaExtra, onStatus);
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

    /** Resolves an external session (unwrapping master playlists, checking AES-128 keys or
     *  probing progressive MP4 reachability) BEFORE publishing a LAN URL to TV or browser. */
    static Entry prepare(SourcePlaybackSessions.Session session, BooleanSupplier alive) throws IOException {
        return prepare(session, OKHTTP_UPSTREAM, alive);
    }

    static Entry prepare(SourcePlaybackSessions.Session session, Upstream upstream, BooleanSupplier alive) throws IOException {
        if (session == null || upstream == null) throw new IOException("外源投屏会话无效");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        checkAlive(alive, deadline);
        if (!session.hls) {
            return prepareMp4(session, upstream, deadline, alive);
        }
        return prepareHls(session, upstream, deadline, alive);
    }

    private static Entry prepareMp4(SourcePlaybackSessions.Session session, Upstream upstream,
                                    long deadline, BooleanSupplier alive) throws IOException {
        URI finalUri = session.url;
        long totalLen = -1;
        // Probe with 2-byte GET Range first (works even on CDNs that reject HEAD).
        try (UpstreamReply reply = upstream.open(session, session.url, "GET", "bytes=0-1", deadline, alive)) {
            if (reply.code != 200 && reply.code != 206) throw new IOException("外源视频响应 HTTP " + reply.code);
            rejectNonMediaContentType(reply.contentType);
            finalUri = reply.finalUri != null ? reply.finalUri : session.url;
            if (reply.code == 206 && reply.contentRange != null) {
                Matcher m = CONTENT_RANGE_TOTAL.matcher(reply.contentRange);
                if (m.find()) totalLen = Long.parseLong(m.group(1));
            } else if (reply.code == 200 && reply.contentLength > 0) {
                totalLen = reply.contentLength;
            }
        }
        checkAlive(alive, deadline);
        return new Entry(session, upstream, false, false, 0, finalUri, totalLen, null, null, null);
    }

    private static Entry prepareHls(SourcePlaybackSessions.Session session, Upstream upstream,
                                    long deadline, BooleanSupplier alive) throws IOException {
        URI current = session.url;
        int preferredHeight = session.preferredHlsHeight();
        HlsVariantSelector.Variant chosenVariant = null;
        for (int depth = 0; depth < 4; depth++) {
            checkAlive(alive, deadline);
            byte[] bytes;
            URI baseUri;
            try (UpstreamReply reply = upstream.open(session, current, "GET", null, deadline, alive)) {
                if (reply.code != 200 && reply.code != 206) throw new IOException("外源清单响应 HTTP " + reply.code);
                bytes = readBounded(reply.stream, MAX_PLAYLIST_BYTES, alive, deadline);
                baseUri = reply.finalUri != null ? reply.finalUri : current;
            }
            SourcePlaybackSessions.checkPlaylist(bytes);
            String text = new String(bytes, StandardCharsets.UTF_8);
            if (text.startsWith("\uFEFF")) text = text.substring(1);
            HlsVariantSelector.Variant variant = selectMasterVariant(text, baseUri, preferredHeight);
            if (variant != null) {
                chosenVariant = variant;
                current = variant.uri;
                continue;
            }
            ParsedPlaylist parsed = parseMediaPlaylist(text, baseUri);
            Entry entry = new Entry(session, upstream, true, parsed.hasInitMap, parsed.totalSeconds,
                null, -1, parsed.template, parsed.segments, chosenVariant);
            if (parsed.firstKeyUri != null) {
                try {
                    entry.fetchKey(parsed.firstKeyUri, deadline, alive);
                } catch (IOException keyError) {
                    entry.revoke();
                    throw keyError;
                }
            }
            return entry;
        }
        throw new IOException("外源 HLS 多级清单嵌套过深");
    }

    static URI pickBestMasterVariant(String text, URI baseUri) throws IOException {
        HlsVariantSelector.Variant chosen = selectMasterVariant(text, baseUri, 0);
        return chosen == null ? null : chosen.uri;
    }

    static HlsVariantSelector.Variant selectMasterVariant(String text, URI baseUri, int preferredHeight) throws IOException {
        boolean sawStreamInf = false;
        for (String raw : text.split("\\r?\\n", -1)) {
            if (raw.trim().regionMatches(true, 0, "#EXT-X-STREAM-INF:", 0, 18)) {
                sawStreamInf = true;
                break;
            }
        }
        if (!sawStreamInf) return null;
        List<HlsVariantSelector.Variant> variants = HlsVariantSelector.parseMasterVariants(text, baseUri, true);
        HlsVariantSelector.Variant chosen = preferredHeight > 0
            ? HlsVariantSelector.pickByTargetHeight(variants, preferredHeight)
            : HlsVariantSelector.pickBest(variants);
        if (chosen == null) throw new IOException("外源主清单缺少可用子流地址");
        URI validated = SourcePlaybackSessions.mediaAddress(chosen.uri.toASCIIString());
        return new HlsVariantSelector.Variant(validated, chosen.width, chosen.height, chosen.bandwidth,
            chosen.frameRate, chosen.audioOnly, chosen.label, chosen.shortLabel);
    }

    static ParsedPlaylist parseMediaPlaylist(String text, URI baseUri) throws IOException {
        String[] lines = text.split("\\r?\\n", -1);
        if (lines.length == 0 || !"#EXTM3U".equals(lines[0].trim())) throw new IOException("外源 HLS 清单无效");
        StringBuilder template = new StringBuilder(text.length() + 512);
        LinkedHashMap<String, SegmentSpec> segments = new LinkedHashMap<>();
        URI activeKeyUri = null;
        byte[] explicitIv = null;
        URI firstKeyUri = null;
        long sequence = 0;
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

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-KEY:") || line.startsWith("#EXT-X-SESSION-KEY:")) {
                if (line.startsWith("#EXT-X-SESSION-KEY:")) continue;
                Map<String, String> attrs = parseAttributes(line.substring("#EXT-X-KEY:".length()));
                String method = attrs.getOrDefault("METHOD", "");
                if ("NONE".equals(method)) {
                    activeKeyUri = null;
                    explicitIv = null;
                } else if ("AES-128".equals(method)) {
                    String format = attrs.getOrDefault("KEYFORMAT", "identity");
                    if (!"identity".equals(format)) throw new IOException("该外源使用不支持的加密格式，无法投屏");
                    String keyRaw = attrs.get("URI");
                    if (keyRaw == null || keyRaw.isEmpty()) throw new IOException("外源清单缺少密钥地址");
                    activeKeyUri = resolveHttps(baseUri, keyRaw);
                    if (firstKeyUri == null) firstKeyUri = activeKeyUri;
                    String ivAttr = attrs.get("IV");
                    explicitIv = ivAttr == null ? null : parseIv(ivAttr);
                } else {
                    throw new IOException("该外源使用不支持的加密方式（" + method + "），无法投屏");
                }
                // Strip #EXT-X-KEY because SourceCastProxy decrypts transparently.
                continue;
            }
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                String rawSeq = line.substring("#EXT-X-MEDIA-SEQUENCE:".length()).trim();
                try { sequence = Long.parseLong(rawSeq); } catch (NumberFormatException ignored) { sequence = 0; }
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
                String spec = line.substring("#EXT-X-BYTERANGE:".length()).trim();
                int at = spec.indexOf('@');
                try {
                    if (at >= 0) {
                        byteRangeLength = Long.parseLong(spec.substring(0, at));
                        byteRangeOffset = Long.parseLong(spec.substring(at + 1));
                    } else {
                        byteRangeLength = Long.parseLong(spec);
                        byteRangeOffset = -1;
                    }
                } catch (NumberFormatException invalid) {
                    throw new IOException("外源清单字节范围无效");
                }
                if (byteRangeLength <= 0) throw new IOException("外源清单字节范围无效");
                // Omitted from rewritten playlist because the proxy serves the exact sliced bytes.
                continue;
            }
            if (line.startsWith("#EXT-X-MAP:")) {
                Map<String, String> attrs = parseAttributes(line.substring("#EXT-X-MAP:".length()));
                String mapRaw = attrs.get("URI");
                if (mapRaw == null || mapRaw.isEmpty()) throw new IOException("外源清单初始化段无效");
                URI mapUri = resolveHttps(baseUri, mapRaw);
                String mapRange = null;
                String br = attrs.get("BYTERANGE");
                if (br != null && !br.isEmpty()) {
                    int at = br.indexOf('@');
                    long len = Long.parseLong(at >= 0 ? br.substring(0, at) : br);
                    long off = at >= 0 ? Long.parseLong(br.substring(at + 1)) : 0L;
                    if (len <= 0 || off < 0) throw new IOException("外源初始化段字节范围无效");
                    mapRange = "bytes=" + off + "-" + (off + len - 1);
                }
                String mapId = "map_" + (mapIndex++) + ".mp4";
                byte[] iv = activeKeyUri == null ? null : (explicitIv != null ? explicitIv.clone() : sequenceIv(sequence));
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
                } catch (NumberFormatException ignored) { }
                template.append(line).append('\n');
                continue;
            }
            if (line.startsWith("#")) {
                template.append(line).append('\n');
                continue;
            }
            if (segIndex >= MAX_SEGMENTS) throw new IOException("外源分片数量超出上限");
            URI segUri = resolveHttps(baseUri, line);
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
            String segId = (segIndex++) + ext;
            byte[] iv = activeKeyUri == null ? null : (explicitIv != null ? explicitIv.clone() : sequenceIv(sequence));
            segments.put(segId, new SegmentSpec(segId, segUri, activeKeyUri, iv, segRange, false, pendingDuration));
            totalSeconds += pendingDuration;
            pendingDuration = 0;
            sequence++;
            template.append(SEG_BASE_PLACEHOLDER).append('/').append(segId).append('\n');
        }
        if (segments.isEmpty()) throw new IOException("外源 HLS 清单没有可播分片");
        String out = template.toString();
        if (hasEndlist && !hasPlaylistType) {
            out = out.replaceFirst("#EXTM3U\\n", "#EXTM3U\n#EXT-X-PLAYLIST-TYPE:VOD\n");
        }
        return new ParsedPlaylist(out, segments, totalSeconds, hasInitMap, firstKeyUri);
    }

    static URI resolveHttps(URI base, String raw) throws IOException {
        if (raw == null || raw.isEmpty()) throw new IOException("外源媒体地址为空");
        String clean = raw.trim();
        if (clean.regionMatches(true, 0, "http://", 0, 7)) clean = "https://" + clean.substring(7);
        return SourcePlaybackSessions.redirect(base, clean);
    }

    static Map<String, String> parseAttributes(String input) {
        Map<String, String> result = new LinkedHashMap<>();
        if (input == null) return result;
        Matcher matcher = ATTR_PAIR.matcher(input.trim());
        int cursor = 0;
        while (cursor < input.length()) {
            matcher.region(cursor, input.length());
            if (!matcher.lookingAt()) break;
            String key = matcher.group(1);
            String val = matcher.group(2);
            if (val.length() >= 2 && val.startsWith("\"") && val.endsWith("\"")) {
                val = val.substring(1, val.length() - 1);
            }
            result.put(key, val);
            cursor = matcher.end();
        }
        return result;
    }

    static byte[] parseIv(String value) throws IOException {
        if (value == null || !value.matches("0[xX][0-9a-fA-F]{1,32}")) throw new IOException("外源 AES IV 无效");
        String hex = value.substring(2);
        StringBuilder padded = new StringBuilder(32);
        for (int i = hex.length(); i < 32; i++) padded.append('0');
        padded.append(hex);
        byte[] result = new byte[16];
        for (int i = 0; i < 16; i++) {
            result[i] = (byte) Integer.parseInt(padded.substring(i * 2, i * 2 + 2), 16);
        }
        return result;
    }

    static byte[] sequenceIv(long sequence) {
        byte[] iv = new byte[16];
        long value = sequence;
        for (int i = 15; i >= 8; i--) {
            iv[i] = (byte) value;
            value >>>= 8;
        }
        return iv;
    }

    static byte[] decryptAes128(byte[] data, byte[] key, byte[] iv) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return cipher.doFinal(data);
        } catch (Exception error) {
            throw new IOException("AES-128 分片解密失败");
        }
    }

    /** Detects a fake PNG/JPEG/GIF prefix prepended before MPEG-TS sync packets (0x47 every 188B). */
    static int findTsOffset(byte[] buf, int len) {
        if (buf == null || len < 188) return 0;
        if (buf[0] == 0x47 && (len < 376 || buf[188] == 0x47)) return 0;
        if (len >= 8) {
            String box = new String(buf, 4, 4, StandardCharsets.US_ASCII);
            if ("ftyp".equals(box) || "styp".equals(box) || "moof".equals(box) || "sidx".equals(box)) return 0;
        }
        int limit = Math.min(len - 377, 4096);
        for (int i = 1; i <= limit; i++) {
            if (buf[i] == 0x47 && buf[i + 188] == 0x47 && buf[i + 376] == 0x47) return i;
        }
        return 0;
    }

    private static void rejectNonMediaContentType(String contentType) throws IOException {
        String lower = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (lower.startsWith("text/html") || lower.contains("json") || lower.startsWith("application/xml")) {
            throw new IOException("来源未返回视频内容");
        }
    }

    private static void checkAlive(BooleanSupplier alive, long deadlineNanos) throws IOException {
        if (Thread.currentThread().isInterrupted() || (alive != null && !alive.getAsBoolean())) {
            throw new InterruptedIOException("投屏准备已取消");
        }
        if (System.nanoTime() - deadlineNanos >= 0) {
            throw new java.net.SocketTimeoutException("外源媒体准备超时");
        }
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

    static byte[] readBounded(InputStream in, int maxBytes, BooleanSupplier alive, long deadlineNanos) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 65536));
        byte[] chunk = new byte[16384];
        int n;
        while ((n = in.read(chunk)) != -1) {
            checkAlive(alive, deadlineNanos);
            if (out.size() + n > maxBytes) throw new IOException("来源媒体超过大小限制");
            out.write(chunk, 0, n);
        }
        return out.toByteArray();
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
        output.flush();
        if (onStatus != null) onStatus.accept(code);
    }

    private static void writeEmpty(OutputStream output, int code, String text, String extra, IntConsumer onStatus) throws IOException {
        StringBuilder head = new StringBuilder(192);
        head.append("HTTP/1.1 ").append(code).append(' ').append(text).append("\r\n");
        head.append("Connection: close\r\nContent-Length: 0\r\n");
        if (extra != null && !extra.isEmpty()) head.append(extra);
        head.append("\r\n");
        output.write(head.toString().getBytes(StandardCharsets.US_ASCII));
        output.flush();
        if (onStatus != null) onStatus.accept(code);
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
            default: return "Error";
        }
    }

    private static OkHttpClient client() {
        if (sharedClient != null) return sharedClient;
        synchronized (SourceCastProxy.class) {
            if (sharedClient != null) return sharedClient;
            sharedClient = new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(true)
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .addNetworkInterceptor(chain -> {
                    Response reply = chain.proceed(chain.request());
                    if (reply.code() == 421 || reply.code() == 503) {
                        reply.close();
                        throw new IOException("来源媒体请求失败");
                    }
                    return reply;
                })
                .dns(host -> {
                    try {
                        URI url = SourcePlaybackSessions.mediaAddress("https://" + host);
                        return Arrays.asList(NetworkGuard.sourceAddresses(url, System.nanoTime() + 10_000_000_000L));
                    } catch (IOException error) { throw new UnknownHostException("来源媒体域名解析失败"); }
                })
                .build();
            return sharedClient;
        }
    }

    private static final Upstream OKHTTP_UPSTREAM = (session, target, method, rangeHeader, deadlineNanos, alive) -> {
        URI current = target;
        String initialHost = current.getHost() == null ? "" : current.getHost();
        int redirects = 0;
        final Call[] activeCall = new Call[1];
        Runnable cancel = () -> { Call c = activeCall[0]; if (c != null) c.cancel(); };
        if (!session.begin(cancel)) throw new IOException("来源投屏会话已取消");
        Response response = null;
        boolean handedOff = false;
        try {
            while (true) {
                checkAlive(alive, deadlineNanos);
                if (!session.active()) throw new IOException("来源投屏会话已取消");
                Request.Builder builder = new Request.Builder()
                    .url(current.toASCIIString())
                    .method(method, null)
                    .header("User-Agent", session.userAgent)
                    .header("Accept-Encoding", "identity");
                if (initialHost.equalsIgnoreCase(current.getHost()) && !session.referer.isEmpty()) {
                    builder.header("Referer", session.referer);
                }
                String cookie = session.cookieFor(current);
                if (!cookie.isEmpty()) builder.header("Cookie", cookie);
                String token = session.authorizeKey(current, deadlineNanos);
                if (!token.isEmpty()) builder.header("X-Preview-Token", token);
                if (rangeHeader != null && !rangeHeader.isEmpty()) builder.header("Range", rangeHeader);

                IOException lastFailure = null;
                for (int attempt = 0; attempt < 3; attempt++) {
                    checkAlive(alive, deadlineNanos);
                    if (!session.active()) throw new IOException("来源投屏会话已取消");
                    Call call = client().newCall(builder.build());
                    activeCall[0] = call;
                    long left = deadlineNanos - System.nanoTime();
                    if (left <= 0) throw new java.net.SocketTimeoutException("来源媒体请求超时");
                    call.timeout().timeout(left, TimeUnit.NANOSECONDS);
                    try {
                        response = call.execute();
                        lastFailure = null;
                        break;
                    } catch (IOException error) {
                        lastFailure = error;
                        if (attempt == 2 || !session.active() || (alive != null && !alive.getAsBoolean()) || deadlineNanos - System.nanoTime() <= 0) break;
                        try { Thread.sleep(150); } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new InterruptedIOException("投屏准备已取消");
                        }
                    }
                }
                if (lastFailure != null) throw lastFailure;
                int code = response.code();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    if (++redirects > 3) throw new IOException("来源媒体跳转次数超限");
                    String loc = response.header("Location");
                    if (loc != null && loc.regionMatches(true, 0, "http://", 0, 7)) loc = "https://" + loc.substring(7);
                    URI next = SourcePlaybackSessions.redirect(current, loc);
                    response.close();
                    response = null;
                    current = next;
                    continue;
                }
                String encoding = response.header("Content-Encoding");
                if (encoding != null && !"identity".equalsIgnoreCase(encoding)) {
                    throw new IOException("来源媒体编码无法识别");
                }
                ResponseBody body = response.body();
                final Response ownedResponse = response;
                handedOff = true;
                return new UpstreamReply(
                    code,
                    current,
                    response.header("Content-Type", ""),
                    body == null ? -1L : body.contentLength(),
                    response.header("Content-Range"),
                    body == null ? new java.io.ByteArrayInputStream(new byte[0]) : body.byteStream(),
                    () -> {
                        try { ownedResponse.close(); } catch (RuntimeException ignored) { }
                        finally { session.end(cancel); }
                    }
                );
            }
        } finally {
            if (!handedOff) {
                if (response != null) { try { response.close(); } catch (RuntimeException ignored) { } }
                session.end(cancel);
            }
        }
    };
}
