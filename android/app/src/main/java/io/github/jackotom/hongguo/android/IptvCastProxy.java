package io.github.jackotom.hongguo.android;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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

/** LAN casting HTTP proxy for live IPTV streams (sliding-window live HLS with transparent
 *  AES-128 decryption + resolution-first master playlist unwrapping, continuous HTTP MPEG-TS /
 *  udpxy pass-through, and zero-copy passive MPEG-TS resolution detection). */
final class IptvCastProxy {
    private static final int MAX_PLAYLIST_BYTES = 2 * 1024 * 1024;
    private static final int MAX_SEGMENT_BYTES = 32 * 1024 * 1024;
    private static final int MAX_MASTER_DEPTH = 4;
    private static final int MAX_LIVE_SEGMENTS = 256;
    private static final int MAX_KEY_CACHE = 32;
    private static final int MAX_TS_PROBE_BYTES = 192 * 1024;
    private static final int MIN_TS_PROBE_BYTES = 32 * 1024;
    static final String DEFAULT_UA = IptvStore.SUB_UA;
    private static final Pattern ATTR_PAIR = Pattern.compile("([A-Za-z0-9-]+)\\s*=\\s*(\"[^\"]*\"|[^,]+)");
    private static final Pattern RESOLUTION_PATTERN = Pattern.compile("(\\d{2,5})\\s*[xX]\\s*(\\d{2,5})");

    private IptvCastProxy() {}

    interface Upstream {
        UpstreamReply open(URI uri, String userAgent, String referer, boolean head, BooleanSupplier alive) throws IOException;
    }

    static final class UpstreamReply implements AutoCloseable {
        final int code;
        final URI finalUri;
        final String contentType;
        final long contentLength;
        final InputStream stream;
        private final AutoCloseable closer;

        UpstreamReply(int code, URI finalUri, String contentType, long contentLength, InputStream stream, AutoCloseable closer) {
            this.code = code;
            this.finalUri = finalUri;
            this.contentType = contentType == null ? "" : contentType;
            this.contentLength = contentLength;
            this.stream = stream;
            this.closer = closer;
        }

        @Override public void close() {
            if (closer != null) {
                try { closer.close(); } catch (Exception ignored) {}
            }
        }
    }

    static final class VariantInfo {
        final URI uri;
        final int width;
        final int height;
        final long bandwidth;
        final double frameRate;
        final boolean audioOnly;
        final int totalVariants;

        VariantInfo(URI uri, int width, int height, long bandwidth, double frameRate, boolean audioOnly, int totalVariants) {
            this.uri = uri;
            this.width = width;
            this.height = height;
            this.bandwidth = bandwidth;
            this.frameRate = frameRate;
            this.audioOnly = audioOnly;
            this.totalVariants = totalVariants;
        }

        long pixels() {
            return (long) Math.max(0, width) * (long) Math.max(0, height);
        }

        String resolutionText() {
            return width > 0 && height > 0 ? (width + "×" + height) : "";
        }
    }

    static final class LiveSegment {
        final URI uri;
        final URI keyUri;
        final byte[] iv;
        final boolean mp4;

        LiveSegment(URI uri, URI keyUri, byte[] iv, boolean mp4) {
            this.uri = uri;
            this.keyUri = keyUri;
            this.iv = iv;
            this.mp4 = mp4;
        }
    }

    static final class Entry implements DlnaSession.ProxyStream {
        final boolean hls;
        final URI entryUri;
        volatile URI streamUri;
        final String userAgent;
        final String referer;
        final VariantInfo masterVariant;
        private volatile VariantInfo runtimeVariant;
        private volatile MpegTsVideoProbe.VideoInfo detectedVideo;
        private final Object probeLock = new Object();
        private ByteArrayOutputStream probeBuf;
        private boolean probeFinished;

        private final Upstream upstream;
        private final AtomicBoolean revoked = new AtomicBoolean();
        private final AtomicInteger leases = new AtomicInteger(1);
        private final AtomicLong playlistRequests = new AtomicLong();
        private final AtomicLong segmentRequests = new AtomicLong();
        private final AtomicLong streamBytes = new AtomicLong();
        private final AtomicLong upstreamErrors = new AtomicLong();
        private final Set<AutoCloseable> activeClosers = ConcurrentHashMap.newKeySet();
        private final Map<String, LiveSegment> segments = Collections.synchronizedMap(
            new LinkedHashMap<String, LiveSegment>(64, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, LiveSegment> eldest) {
                    return size() > MAX_LIVE_SEGMENTS;
                }
            });
        private final Map<String, byte[]> keyCache = Collections.synchronizedMap(
            new LinkedHashMap<String, byte[]>(16, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
                    return size() > MAX_KEY_CACHE;
                }
            });

        Entry(boolean hls, URI entryUri, URI streamUri, String userAgent, String referer,
              VariantInfo masterVariant, MpegTsVideoProbe.VideoInfo initialVideo, Upstream upstream) {
            this.hls = hls;
            this.entryUri = entryUri;
            this.streamUri = streamUri;
            this.userAgent = userAgent == null || userAgent.isEmpty() ? DEFAULT_UA : userAgent;
            this.referer = referer == null ? "" : referer;
            this.masterVariant = masterVariant;
            this.detectedVideo = initialVideo;
            this.probeFinished = initialVideo != null;
            this.upstream = upstream;
        }

        @Override public String entryName() {
            return hls ? "index.m3u8" : "stream.ts";
        }

        String resolutionLabel() {
            MpegTsVideoProbe.VideoInfo vid = detectedVideo;
            if (vid != null) return vid.displayLabel();
            VariantInfo v = runtimeVariant != null ? runtimeVariant : masterVariant;
            if (v != null && v.width > 0 && v.height > 0) return v.resolutionText();
            return "";
        }

        MpegTsVideoProbe.VideoInfo detectedVideo() {
            return detectedVideo;
        }

        void retain() {
            int current;
            do {
                current = leases.get();
                if (current <= 0 || revoked.get()) throw new IllegalStateException("直播投屏通道已关闭");
            } while (!leases.compareAndSet(current, current + 1));
        }

        void release() {
            if (leases.decrementAndGet() <= 0) revoke();
        }

        @Override public void revoke() {
            if (revoked.compareAndSet(false, true)) {
                for (AutoCloseable c : activeClosers) {
                    try { c.close(); } catch (Exception ignored) {}
                }
                activeClosers.clear();
                segments.clear();
                keyCache.clear();
                synchronized (probeLock) {
                    probeFinished = true;
                    probeBuf = null;
                }
            }
        }

        String diagnostics() {
            StringBuilder sb = new StringBuilder(192);
            sb.append("直播代理：模式=").append(hls ? "Live HLS" : "连续 TS");
            String res = resolutionLabel();
            if (!res.isEmpty()) sb.append("，实测视频=").append(res);
            VariantInfo v = runtimeVariant != null ? runtimeVariant : masterVariant;
            if (v != null) {
                sb.append("，主清单选档=");
                if (v.width > 0 && v.height > 0) sb.append(v.resolutionText());
                if (v.bandwidth > 0) {
                    if (v.width > 0 && v.height > 0) sb.append('/');
                    sb.append(Math.round(v.bandwidth / 1000.0)).append("kbps");
                }
                if (v.totalVariants > 1) sb.append("(共").append(v.totalVariants).append("档)");
            }
            sb.append("，清单请求=").append(playlistRequests.get())
                .append("，分片请求=").append(segmentRequests.get())
                .append("，累计流量=").append(streamBytes.get()).append('B')
                .append("，上游失败=").append(upstreamErrors.get());
            return sb.toString();
        }

        private void feedTsProbe(byte[] data, int off, int len, boolean endOfChunk) {
            if (probeFinished || data == null || len <= 0) return;
            byte[] candidate = null;
            synchronized (probeLock) {
                if (probeFinished) return;
                if (probeBuf == null) probeBuf = new ByteArrayOutputStream(MIN_TS_PROBE_BYTES);
                int remain = MAX_TS_PROBE_BYTES - probeBuf.size();
                if (remain > 0) {
                    probeBuf.write(data, off, Math.min(len, remain));
                }
                boolean atLimit = probeBuf.size() >= MAX_TS_PROBE_BYTES;
                if (atLimit || endOfChunk || probeBuf.size() >= MIN_TS_PROBE_BYTES) {
                    candidate = probeBuf.toByteArray();
                    if (atLimit) {
                        probeFinished = true;
                        probeBuf = null;
                    }
                }
            }
            if (candidate != null) {
                MpegTsVideoProbe.VideoInfo info = MpegTsVideoProbe.probe(candidate, candidate.length);
                if (info != null) {
                    synchronized (probeLock) {
                        detectedVideo = info;
                        probeFinished = true;
                        probeBuf = null;
                    }
                }
            }
        }

        @Override public void serve(String subPath, String method, String rangeHeader, String origin, String prefix,
                                    String extraHeaders, OutputStream output, BooleanSupplier alive,
                                    IntConsumer onBytes, IntConsumer onStatus) throws IOException {
            BooleanSupplier live = () -> !revoked.get() && (alive == null || alive.getAsBoolean());
            if (!live.getAsBoolean()) { writeStatus(output, 410, "Gone", "", onStatus); return; }
            boolean head = "HEAD".equals(method);

            if (hls && "index.m3u8".equals(subPath)) {
                playlistRequests.incrementAndGet();
                serveLivePlaylist(origin, prefix, extraHeaders, head, output, live, onBytes, onStatus);
                return;
            }
            if (hls && subPath != null && subPath.startsWith("seg/")) {
                String segId = subPath.substring(4);
                LiveSegment seg = segments.get(segId);
                if (seg == null) { writeStatus(output, 404, "Not Found", "", onStatus); return; }
                segmentRequests.incrementAndGet();
                serveSegment(seg, extraHeaders, head, output, live, onBytes, onStatus);
                return;
            }
            if (!hls && "stream.ts".equals(subPath)) {
                serveContinuousStream(extraHeaders, head, output, live, onBytes, onStatus);
                return;
            }
            writeStatus(output, 404, "Not Found", "", onStatus);
        }

        private void serveLivePlaylist(String origin, String prefix, String extraHeaders, boolean head,
                                       OutputStream output, BooleanSupplier live,
                                       IntConsumer onBytes, IntConsumer onStatus) throws IOException {
            if (head) {
                String hdr = "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: application/vnd.apple.mpegurl\r\n"
                    + "Cache-Control: no-store\r\n" + safeExtra(extraHeaders) + "\r\n";
                output.write(hdr.getBytes(StandardCharsets.US_ASCII));
                output.flush();
                if (onStatus != null) onStatus.accept(200);
                return;
            }

            ResolvedPlaylist resolved = fetchLiveMediaPlaylist(streamUri, live);
            // If a dynamic session/redirect variant expired (403/404/410), re-resolve once from entryUri.
            if (resolved == null && entryUri != null && !entryUri.equals(streamUri)) {
                resolved = fetchLiveMediaPlaylist(entryUri, live);
                if (resolved != null && resolved.resolvedUri != null) {
                    streamUri = resolved.resolvedUri;
                }
            }
            if (resolved == null) {
                upstreamErrors.incrementAndGet();
                writeStatus(output, 502, "Bad Gateway", "", onStatus);
                return;
            }
            if (resolved.variant != null) runtimeVariant = resolved.variant;

            String rewritten = rewriteLiveMediaPlaylist(resolved.text, resolved.baseUri, origin + prefix + "/seg/");
            byte[] payload = rewritten.getBytes(StandardCharsets.UTF_8);
            String hdr = "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: application/vnd.apple.mpegurl\r\n"
                + "Content-Length: " + payload.length + "\r\nCache-Control: no-store\r\n"
                + safeExtra(extraHeaders) + "\r\n";
            output.write(hdr.getBytes(StandardCharsets.US_ASCII));
            output.write(payload);
            output.flush();
            if (onStatus != null) onStatus.accept(200);
            if (onBytes != null) onBytes.accept(payload.length);
            streamBytes.addAndGet(payload.length);
        }

        private static final class ResolvedPlaylist {
            final String text;
            final URI baseUri;
            final URI resolvedUri;
            final VariantInfo variant;

            ResolvedPlaylist(String text, URI baseUri, URI resolvedUri, VariantInfo variant) {
                this.text = text;
                this.baseUri = baseUri;
                this.resolvedUri = resolvedUri;
                this.variant = variant;
            }
        }

        private ResolvedPlaylist fetchLiveMediaPlaylist(URI target, BooleanSupplier live) {
            URI current = target;
            VariantInfo bestVariant = null;
            for (int depth = 0; depth < MAX_MASTER_DEPTH; depth++) {
                String text;
                URI baseUri;
                try (UpstreamReply reply = openTracked(current, false, live)) {
                    if (reply.code < 200 || reply.code >= 300 || reply.stream == null) {
                        return null;
                    }
                    baseUri = reply.finalUri != null ? reply.finalUri : current;
                    text = new String(readBounded(reply.stream, MAX_PLAYLIST_BYTES, live), StandardCharsets.UTF_8);
                } catch (IOException error) {
                    return null;
                }
                VariantInfo next = pickBestVariantInfo(text, baseUri);
                if (next == null) {
                    return new ResolvedPlaylist(text, baseUri, current, bestVariant);
                }
                bestVariant = next;
                current = next.uri;
            }
            return null;
        }

        private String rewriteLiveMediaPlaylist(String playlist, URI baseUri, String segBaseUrl) {
            StringBuilder out = new StringBuilder(playlist.length() + 512);
            String[] lines = playlist.split("\\r?\\n", -1);
            long mediaSeq = 0;
            int segOrder = 0;
            boolean hasInitMap = false;
            URI activeKeyUri = null;
            byte[] activeExplicitIv = null;

            for (String rawLine : lines) {
                String trimmed = rawLine.trim();
                if (trimmed.isEmpty()) continue;
                if (trimmed.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                    try { mediaSeq = Long.parseLong(trimmed.substring(22).trim()); } catch (NumberFormatException ignored) {}
                    out.append(rawLine).append('\n');
                    continue;
                }
                if (trimmed.startsWith("#EXT-X-KEY:")) {
                    Map<String, String> attrs = parseAttrs(trimmed.substring(11));
                    String method = attrs.getOrDefault("METHOD", "NONE").toUpperCase(Locale.ROOT);
                    if ("NONE".equals(method)) {
                        activeKeyUri = null;
                        activeExplicitIv = null;
                    } else if ("AES-128".equals(method)) {
                        String keyHref = unquote(attrs.get("URI"));
                        activeKeyUri = IptvMediaProxy.resolveSafe(baseUri, keyHref);
                        activeExplicitIv = parseHexIv(attrs.get("IV"));
                    }
                    // Strip #EXT-X-KEY because this proxy decrypts AES-128 segments transparently.
                    continue;
                }
                if (trimmed.startsWith("#EXT-X-MAP:")) {
                    Map<String, String> attrs = parseAttrs(trimmed.substring(11));
                    URI mapUri = IptvMediaProxy.resolveSafe(baseUri, unquote(attrs.get("URI")));
                    if (mapUri != null) {
                        hasInitMap = true;
                        String id = shortSegmentId("m", mapUri.toASCIIString(), ".mp4");
                        segments.put(id, new LiveSegment(mapUri, activeKeyUri, activeExplicitIv, true));
                        out.append("#EXT-X-MAP:URI=\"").append(segBaseUrl).append(id).append("\"\n");
                    }
                    continue;
                }
                if (trimmed.startsWith("#")) {
                    out.append(rawLine).append('\n');
                    continue;
                }
                URI segUri = IptvMediaProxy.resolveSafe(baseUri, trimmed);
                if (segUri != null) {
                    byte[] iv = activeKeyUri == null ? null : (activeExplicitIv != null ? activeExplicitIv : sequenceIv(mediaSeq + segOrder));
                    String lowerPath = segUri.getPath() == null ? "" : segUri.getPath().toLowerCase(Locale.ROOT);
                    boolean isMp4 = hasInitMap || lowerPath.endsWith(".m4s") || lowerPath.endsWith(".mp4");
                    String ext = lowerPath.endsWith(".m4s") ? ".m4s" : isMp4 ? ".mp4" : ".ts";
                    String id = shortSegmentId("s", segUri.toASCIIString() + ":" + (mediaSeq + segOrder), ext);
                    segments.put(id, new LiveSegment(segUri, activeKeyUri, iv, isMp4));
                    out.append(segBaseUrl).append(id).append('\n');
                    segOrder++;
                }
            }
            return out.toString();
        }

        private void serveSegment(LiveSegment seg, String extraHeaders, boolean head, OutputStream output,
                                  BooleanSupplier live, IntConsumer onBytes, IntConsumer onStatus) throws IOException {
            String mime = seg.mp4 ? "video/mp4" : "video/mp2t";
            if (head) {
                String hdr = "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: " + mime + "\r\n"
                    + "Cache-Control: no-store\r\n" + safeExtra(extraHeaders) + "\r\n";
                output.write(hdr.getBytes(StandardCharsets.US_ASCII));
                output.flush();
                if (onStatus != null) onStatus.accept(200);
                return;
            }
            if (seg.keyUri != null) {
                byte[] key = fetchKey(seg.keyUri, live);
                byte[] encrypted;
                try (UpstreamReply reply = openTracked(seg.uri, false, live)) {
                    if (reply.code < 200 || reply.code >= 300 || reply.stream == null) {
                        upstreamErrors.incrementAndGet();
                        writeStatus(output, 502, "Bad Gateway", "", onStatus);
                        return;
                    }
                    encrypted = readBounded(reply.stream, MAX_SEGMENT_BYTES, live);
                }
                byte[] plain = decryptAes128(encrypted, key, seg.iv);
                int offset = seg.mp4 ? 0 : stripFakeHeaderOffset(plain, plain.length);
                int length = plain.length - offset;
                if (!seg.mp4 && !probeFinished) feedTsProbe(plain, offset, length, true);
                String hdr = "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: " + mime
                    + "\r\nContent-Length: " + length + "\r\nCache-Control: no-store\r\n"
                    + safeExtra(extraHeaders) + "\r\n";
                output.write(hdr.getBytes(StandardCharsets.US_ASCII));
                output.write(plain, offset, length);
                output.flush();
                if (onStatus != null) onStatus.accept(200);
                if (onBytes != null) onBytes.accept(length);
                streamBytes.addAndGet(length);
                return;
            }

            try (UpstreamReply reply = openTracked(seg.uri, false, live)) {
                if (reply.code < 200 || reply.code >= 300 || reply.stream == null) {
                    upstreamErrors.incrementAndGet();
                    writeStatus(output, 502, "Bad Gateway", "", onStatus);
                    return;
                }
                StringBuilder hdr = new StringBuilder("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: ")
                    .append(mime).append("\r\nCache-Control: no-store\r\n").append(safeExtra(extraHeaders));
                if (reply.contentLength >= 0) hdr.append("Content-Length: ").append(reply.contentLength).append("\r\n");
                hdr.append("\r\n");
                output.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
                if (onStatus != null) onStatus.accept(200);
                pipe(reply.stream, output, live, onBytes, !seg.mp4);
            } catch (IOException error) {
                upstreamErrors.incrementAndGet();
                throw error;
            }
        }

        private void serveContinuousStream(String extraHeaders, boolean head, OutputStream output,
                                           BooleanSupplier live, IntConsumer onBytes, IntConsumer onStatus) throws IOException {
            if (head) {
                String hdr = "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: video/mp2t\r\n"
                    + "contentFeatures.dlna.org: DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n"
                    + "Cache-Control: no-store\r\n" + safeExtra(extraHeaders) + "\r\n";
                output.write(hdr.getBytes(StandardCharsets.US_ASCII));
                output.flush();
                if (onStatus != null) onStatus.accept(200);
                return;
            }
            try (UpstreamReply reply = openTracked(streamUri, false, live)) {
                if (reply.code < 200 || reply.code >= 300 || reply.stream == null) {
                    upstreamErrors.incrementAndGet();
                    writeStatus(output, 502, "Bad Gateway", "", onStatus);
                    return;
                }
                String hdr = "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: video/mp2t\r\n"
                    + "contentFeatures.dlna.org: DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n"
                    + "Cache-Control: no-store\r\n" + safeExtra(extraHeaders) + "\r\n";
                output.write(hdr.getBytes(StandardCharsets.US_ASCII));
                output.flush();
                if (onStatus != null) onStatus.accept(200);
                pipe(reply.stream, output, live, onBytes, true);
            } catch (IOException error) {
                upstreamErrors.incrementAndGet();
                throw error;
            }
        }

        private void pipe(InputStream in, OutputStream out, BooleanSupplier live, IntConsumer onBytes, boolean probeTs) throws IOException {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (!live.getAsBoolean()) break;
                if (probeTs && !probeFinished) feedTsProbe(buf, 0, n, false);
                out.write(buf, 0, n);
                out.flush();
                if (onBytes != null) onBytes.accept(n);
                streamBytes.addAndGet(n);
            }
            if (probeTs && !probeFinished) {
                byte[] snapshot;
                synchronized (probeLock) {
                    snapshot = probeBuf == null ? null : probeBuf.toByteArray();
                }
                if (snapshot != null && snapshot.length >= 376) {
                    MpegTsVideoProbe.VideoInfo info = MpegTsVideoProbe.probe(snapshot, snapshot.length);
                    if (info != null) {
                        synchronized (probeLock) {
                            detectedVideo = info;
                            probeFinished = true;
                            probeBuf = null;
                        }
                    }
                }
            }
        }

        private byte[] fetchKey(URI keyUri, BooleanSupplier live) throws IOException {
            String keyId = keyUri.toASCIIString();
            byte[] cached = keyCache.get(keyId);
            if (cached != null) return cached;
            try (UpstreamReply reply = openTracked(keyUri, false, live)) {
                if (reply.code < 200 || reply.code >= 300 || reply.stream == null) {
                    upstreamErrors.incrementAndGet();
                    throw new IOException("AES 密钥获取失败");
                }
                byte[] key = readBounded(reply.stream, 64, live);
                if (key.length != 16) throw new IOException("AES 密钥长度无效");
                keyCache.put(keyId, key);
                return key;
            }
        }

        private UpstreamReply openTracked(URI uri, boolean head, BooleanSupplier live) throws IOException {
            UpstreamReply reply = upstream.open(uri, userAgent, referer, head, live);
            activeClosers.add(reply);
            if (revoked.get()) {
                reply.close();
                activeClosers.remove(reply);
                throw new IOException("直播投屏已停止");
            }
            return new UpstreamReply(reply.code, reply.finalUri, reply.contentType, reply.contentLength, reply.stream, () -> {
                activeClosers.remove(reply);
                reply.close();
            });
        }
    }

    static Entry open(IptvParser.Line line, BooleanSupplier alive) throws IOException {
        return open(line, alive, OKHTTP_UPSTREAM);
    }

    static Entry open(IptvParser.Line line, BooleanSupplier alive, Upstream upstream) throws IOException {
        if (line == null) throw new IOException("直播线路无效");
        URI entryUri = IptvParser.validateStreamUri(line.url);
        if (entryUri == null) throw new IOException("直播地址无效或被拦截");
        String ua = line.userAgent == null || line.userAgent.isEmpty() ? DEFAULT_UA : line.userAgent;
        String ref = line.referer == null ? "" : line.referer;

        URI current = entryUri;
        VariantInfo bestVariant = null;
        for (int depth = 0; depth < MAX_MASTER_DEPTH; depth++) {
            try (UpstreamReply reply = upstream.open(current, ua, ref, false, alive)) {
                if (reply.code < 200 || reply.code >= 300 || reply.stream == null) {
                    throw new IOException("直播源连接失败（HTTP " + reply.code + "）");
                }
                URI finalUri = reply.finalUri != null ? reply.finalUri : current;
                byte[] peek = new byte[4096];
                int peekLen = 0;
                while (peekLen < 16) {
                    int n = reply.stream.read(peek, peekLen, peek.length - peekLen);
                    if (n < 0) break;
                    peekLen += n;
                }
                if (peekLen <= 0) throw new IOException("直播源返回空流");
                boolean isHls = IptvMediaProxy.isPlaylistContentType(reply.contentType)
                    || IptvMediaProxy.startsWithExtM3u(peek, peekLen);
                if (!isHls) {
                    MpegTsVideoProbe.VideoInfo initial = MpegTsVideoProbe.probe(peek, peekLen);
                    return new Entry(false, entryUri, finalUri, ua, ref, null, initial, upstream);
                }
                ByteArrayOutputStream buf = new ByteArrayOutputStream(Math.max(4096, peekLen));
                buf.write(peek, 0, peekLen);
                byte[] chunk = new byte[16384];
                int n;
                while ((n = reply.stream.read(chunk)) != -1) {
                    if (alive != null && !alive.getAsBoolean()) throw new IOException("直播投屏已取消");
                    if (buf.size() + n > MAX_PLAYLIST_BYTES) throw new IOException("直播清单过大");
                    buf.write(chunk, 0, n);
                }
                String text = buf.toString(StandardCharsets.UTF_8.name());
                VariantInfo variant = pickBestVariantInfo(text, finalUri);
                if (variant == null) {
                    return new Entry(true, entryUri, finalUri, ua, ref, bestVariant, null, upstream);
                }
                bestVariant = variant;
                current = variant.uri;
            }
        }
        return new Entry(true, entryUri, current, ua, ref, bestVariant, null, upstream);
    }

    static URI pickBestVariant(String playlist, URI baseUri) {
        VariantInfo info = pickBestVariantInfo(playlist, baseUri);
        return info == null ? null : info.uri;
    }

    /** Resolution-first HLS master playlist variant selector:
     *  skips audio-only renditions, compares RESOLUTION pixel area first, then BANDWIDTH /
     *  AVERAGE-BANDWIDTH and FRAME-RATE, with case-insensitive & whitespace-tolerant parsing. */
    static VariantInfo pickBestVariantInfo(String playlist, URI baseUri) {
        if (playlist == null || !containsStreamInf(playlist)) return null;
        String[] lines = playlist.split("\\r?\\n", -1);
        VariantInfo best = null;
        int totalVariants = 0;

        boolean expectUrl = false;
        int pendingW = 0, pendingH = 0;
        long pendingBw = 0;
        double pendingFps = 0;
        boolean pendingAudioOnly = false;

        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.regionMatches(true, 0, "#EXT-X-STREAM-INF:", 0, 18)) {
                Map<String, String> attrs = parseAttrs(line.substring(18));
                int[] res = parseResolution(unquote(attrs.get("RESOLUTION")));
                pendingW = res[0];
                pendingH = res[1];
                long bw = parseLongSafe(unquote(attrs.get("BANDWIDTH")));
                long avgBw = parseLongSafe(unquote(attrs.get("AVERAGE-BANDWIDTH")));
                pendingBw = bw > 0 ? bw : avgBw;
                pendingFps = parseDoubleSafe(unquote(attrs.get("FRAME-RATE")));
                pendingAudioOnly = isAudioOnlyVariant(pendingW, pendingH, unquote(attrs.get("CODECS")), unquote(attrs.get("VIDEO")));
                expectUrl = true;
            } else if (expectUrl && !line.startsWith("#")) {
                URI resolved = IptvMediaProxy.resolveSafe(baseUri, line);
                if (resolved != null) {
                    totalVariants++;
                    VariantInfo candidate = new VariantInfo(resolved, pendingW, pendingH, pendingBw, pendingFps, pendingAudioOnly, 0);
                    if (best == null || isBetterVariant(candidate, best)) {
                        best = candidate;
                    }
                }
                expectUrl = false;
            }
        }
        if (best == null) return null;
        return new VariantInfo(best.uri, best.width, best.height, best.bandwidth, best.frameRate, best.audioOnly, totalVariants);
    }

    private static boolean isBetterVariant(VariantInfo cand, VariantInfo best) {
        if (cand.audioOnly != best.audioOnly) return !cand.audioOnly;
        long cp = cand.pixels();
        long bp = best.pixels();
        if (cp > 0 && bp > 0) {
            if (cp != bp) return cp > bp;
            if (cand.bandwidth != best.bandwidth) return cand.bandwidth > best.bandwidth;
            return cand.frameRate > best.frameRate + 0.5;
        }
        if (cp > 0 || bp > 0) {
            // If both carry realistic bitrates (>10 kbps), trust bandwidth when one omits RESOLUTION;
            // otherwise prefer the variant with an explicit RESOLUTION.
            if (cand.bandwidth > 10_000 && best.bandwidth > 10_000 && cand.bandwidth != best.bandwidth) {
                return cand.bandwidth > best.bandwidth;
            }
            return cp > bp;
        }
        if (cand.bandwidth != best.bandwidth) return cand.bandwidth > best.bandwidth;
        return cand.frameRate > best.frameRate + 0.5;
    }

    private static boolean containsStreamInf(String text) {
        return text.contains("#EXT-X-STREAM-INF") || text.toUpperCase(Locale.ROOT).contains("#EXT-X-STREAM-INF");
    }

    private static int[] parseResolution(String raw) {
        if (raw == null || raw.isEmpty()) return new int[]{0, 0};
        Matcher m = RESOLUTION_PATTERN.matcher(raw);
        if (!m.find()) return new int[]{0, 0};
        try {
            int w = Integer.parseInt(m.group(1));
            int h = Integer.parseInt(m.group(2));
            if (w >= 64 && w <= 15360 && h >= 64 && h <= 8640) return new int[]{w, h};
        } catch (NumberFormatException ignored) {}
        return new int[]{0, 0};
    }

    private static long parseLongSafe(String raw) {
        if (raw == null || raw.isEmpty()) return 0;
        String clean = raw.trim();
        try {
            long v = Long.parseLong(clean);
            return v > 0 ? v : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static double parseDoubleSafe(String raw) {
        if (raw == null || raw.isEmpty()) return 0;
        try {
            double v = Double.parseDouble(raw.trim());
            return Double.isFinite(v) && v > 0 ? v : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static boolean isAudioOnlyVariant(int width, int height, String codecs, String videoGroup) {
        if ("NONE".equalsIgnoreCase(videoGroup == null ? "" : videoGroup.trim())) return true;
        if (width > 0 && height > 0) return false;
        if (codecs == null || codecs.trim().isEmpty()) return false;
        String lower = codecs.toLowerCase(Locale.ROOT);
        boolean hasVideo = lower.contains("avc1") || lower.contains("avc3") || lower.contains("hev1")
            || lower.contains("hvc1") || lower.contains("dvh1") || lower.contains("dvhe")
            || lower.contains("vp09") || lower.contains("vp8") || lower.contains("av01")
            || lower.contains("mp4v") || lower.contains("mp2v");
        boolean hasAudio = lower.contains("mp4a") || lower.contains("ac-3") || lower.contains("ec-3")
            || lower.contains("opus") || lower.contains("flac") || lower.contains("alac");
        return !hasVideo && hasAudio;
    }

    private static final Upstream OKHTTP_UPSTREAM = (uri, ua, referer, head, alive) -> {
        IptvHttp.Reply reply = IptvHttp.open(uri, ua, referer, null, head, alive);
        return new UpstreamReply(
            reply.code,
            reply.finalUri,
            reply.contentType,
            reply.contentLength,
            reply.stream,
            reply
        );
    };

    private static byte[] readBounded(InputStream in, int maxBytes, BooleanSupplier live) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (live != null && !live.getAsBoolean()) throw new IOException("已取消");
            if (out.size() + n > maxBytes) throw new IOException("媒体数据超过上限");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static byte[] decryptAes128(byte[] data, byte[] key, byte[] iv) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return cipher.doFinal(data);
        } catch (Exception error) {
            throw new IOException("AES 分片解密失败", error);
        }
    }

    private static int stripFakeHeaderOffset(byte[] data, int len) {
        if (len < 188 || (data[0] & 255) == 0x47) return 0;
        int limit = Math.min(len - 188, 1024);
        for (int i = 1; i <= limit; i++) {
            if ((data[i] & 255) == 0x47 && (data[i + 188] & 255) == 0x47) return i;
        }
        return 0;
    }

    private static String shortSegmentId(String prefix, String key, String ext) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(prefix.length() + 18 + ext.length());
            out.append(prefix).append('_');
            for (int i = 0; i < 8; i++) out.append(String.format(Locale.ROOT, "%02x", hash[i] & 255));
            out.append(ext);
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static Map<String, String> parseAttrs(String raw) {
        Map<String, String> map = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) return map;
        Matcher m = ATTR_PAIR.matcher(raw);
        while (m.find()) {
            map.put(m.group(1).toUpperCase(Locale.ROOT), m.group(2).trim());
        }
        return map;
    }

    private static String unquote(String v) {
        if (v == null) return "";
        String t = v.trim();
        return t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"") ? t.substring(1, t.length() - 1) : t;
    }

    private static byte[] parseHexIv(String raw) {
        if (raw == null) return null;
        String hex = raw.trim();
        if (hex.startsWith("0x") || hex.startsWith("0X")) hex = hex.substring(2);
        if (hex.length() == 0 || hex.length() > 32) return null;
        while (hex.length() < 32) hex = "0" + hex;
        byte[] out = new byte[16];
        for (int i = 0; i < 16; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static byte[] sequenceIv(long seq) {
        byte[] iv = new byte[16];
        for (int i = 0; i < 8; i++) iv[15 - i] = (byte) ((seq >>> (i * 8)) & 0xFF);
        return iv;
    }

    private static String safeExtra(String extra) {
        return extra == null ? "" : extra;
    }

    private static void writeStatus(OutputStream output, int code, String reason, String extra, IntConsumer onStatus) throws IOException {
        String resp = "HTTP/1.1 " + code + " " + reason + "\r\nConnection: close\r\nContent-Length: 0\r\n" + safeExtra(extra) + "\r\n";
        output.write(resp.getBytes(StandardCharsets.US_ASCII));
        output.flush();
        if (onStatus != null) onStatus.accept(code);
    }
}
