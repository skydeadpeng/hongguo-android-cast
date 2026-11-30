package io.github.jackotom.hongguo.android;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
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
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** LAN casting HTTP proxy for live IPTV streams (sliding-window live HLS with transparent
 *  AES-128 decryption + master playlist unwrapping, and continuous HTTP MPEG-TS / udpxy). */
final class IptvCastProxy {
    private static final int MAX_PLAYLIST_BYTES = 2 * 1024 * 1024;
    private static final int MAX_SEGMENT_BYTES = 32 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 6;
    private static final int MAX_LIVE_SEGMENTS = 256;
    private static final int MAX_KEY_CACHE = 32;
    private static final String DEFAULT_UA = "okhttp/4.12.0";
    private static final Pattern ATTR_PAIR = Pattern.compile("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]+)(?:,|$)");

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

    static final class LiveSegment {
        final URI uri;
        final URI keyUri;
        final byte[] iv;
        final boolean initMap;

        LiveSegment(URI uri, URI keyUri, byte[] iv, boolean initMap) {
            this.uri = uri;
            this.keyUri = keyUri;
            this.iv = iv;
            this.initMap = initMap;
        }
    }

    static final class Entry implements DlnaSession.ProxyStream {
        final boolean hls;
        final URI streamUri;
        final String userAgent;
        final String referer;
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

        Entry(boolean hls, URI streamUri, String userAgent, String referer, Upstream upstream) {
            this.hls = hls;
            this.streamUri = streamUri;
            this.userAgent = userAgent == null || userAgent.isEmpty() ? DEFAULT_UA : userAgent;
            this.referer = referer == null ? "" : referer;
            this.upstream = upstream;
        }

        @Override public String entryName() {
            return hls ? "index.m3u8" : "stream.ts";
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
            }
        }

        String diagnostics() {
            return "直播代理：模式=" + (hls ? "Live HLS" : "连续 TS")
                + "，清单请求=" + playlistRequests.get()
                + "，分片请求=" + segmentRequests.get()
                + "，累计流量=" + streamBytes.get() + "B"
                + "，上游失败=" + upstreamErrors.get();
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
            String text;
            URI baseUri;
            try (UpstreamReply reply = openTracked(streamUri, false, live)) {
                if (reply.code < 200 || reply.code >= 300 || reply.stream == null) {
                    upstreamErrors.incrementAndGet();
                    writeStatus(output, 502, "Bad Gateway", "", onStatus);
                    return;
                }
                baseUri = reply.finalUri;
                text = new String(readBounded(reply.stream, MAX_PLAYLIST_BYTES, live), StandardCharsets.UTF_8);
            } catch (IOException error) {
                upstreamErrors.incrementAndGet();
                writeStatus(output, 502, "Bad Gateway", "", onStatus);
                return;
            }

            // If upstream returned a master playlist dynamically, unwrap the highest-bandwidth variant.
            URI variant = pickBestVariant(text, baseUri);
            if (variant != null) {
                try (UpstreamReply reply = openTracked(variant, false, live)) {
                    if (reply.code < 200 || reply.code >= 300 || reply.stream == null) {
                        upstreamErrors.incrementAndGet();
                        writeStatus(output, 502, "Bad Gateway", "", onStatus);
                        return;
                    }
                    baseUri = reply.finalUri;
                    text = new String(readBounded(reply.stream, MAX_PLAYLIST_BYTES, live), StandardCharsets.UTF_8);
                } catch (IOException error) {
                    upstreamErrors.incrementAndGet();
                    writeStatus(output, 502, "Bad Gateway", "", onStatus);
                    return;
                }
            }

            String rewritten = rewriteLiveMediaPlaylist(text, baseUri, origin + prefix + "/seg/");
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

        private String rewriteLiveMediaPlaylist(String playlist, URI baseUri, String segBaseUrl) {
            StringBuilder out = new StringBuilder(playlist.length() + 512);
            String[] lines = playlist.split("\\r?\\n", -1);
            long mediaSeq = 0;
            int segOrder = 0;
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
                    String id = shortSegmentId("s", segUri.toASCIIString() + ":" + (mediaSeq + segOrder), ".ts");
                    segments.put(id, new LiveSegment(segUri, activeKeyUri, iv, false));
                    out.append(segBaseUrl).append(id).append('\n');
                    segOrder++;
                }
            }
            return out.toString();
        }

        private void serveSegment(LiveSegment seg, String extraHeaders, boolean head, OutputStream output,
                                  BooleanSupplier live, IntConsumer onBytes, IntConsumer onStatus) throws IOException {
            String mime = seg.initMap ? "video/mp4" : "video/mp2t";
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
                int offset = seg.initMap ? 0 : stripFakeHeaderOffset(plain, plain.length);
                int length = plain.length - offset;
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
                pipe(reply.stream, output, live, onBytes);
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
                pipe(reply.stream, output, live, onBytes);
            } catch (IOException error) {
                upstreamErrors.incrementAndGet();
                throw error;
            }
        }

        private void pipe(InputStream in, OutputStream out, BooleanSupplier live, IntConsumer onBytes) throws IOException {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (!live.getAsBoolean()) break;
                out.write(buf, 0, n);
                out.flush();
                if (onBytes != null) onBytes.accept(n);
                streamBytes.addAndGet(n);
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

        try (UpstreamReply reply = upstream.open(entryUri, ua, ref, false, alive)) {
            if (reply.code < 200 || reply.code >= 300 || reply.stream == null) {
                throw new IOException("直播源连接失败（HTTP " + reply.code + "）");
            }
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
                return new Entry(false, reply.finalUri, ua, ref, upstream);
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
            URI variant = pickBestVariant(text, reply.finalUri);
            URI mediaPlaylistUri = variant != null ? variant : reply.finalUri;
            return new Entry(true, mediaPlaylistUri, ua, ref, upstream);
        }
    }

    static URI pickBestVariant(String playlist, URI baseUri) {
        if (playlist == null || !playlist.contains("#EXT-X-STREAM-INF")) return null;
        String[] lines = playlist.split("\\r?\\n", -1);
        URI best = null;
        long bestBandwidth = -1;
        long pendingBandwidth = 0;
        boolean expectUrl = false;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                Map<String, String> attrs = parseAttrs(line.substring(18));
                pendingBandwidth = 0;
                try { pendingBandwidth = Long.parseLong(attrs.getOrDefault("BANDWIDTH", "0")); } catch (NumberFormatException ignored) {}
                expectUrl = true;
            } else if (expectUrl && !line.startsWith("#")) {
                URI resolved = IptvMediaProxy.resolveSafe(baseUri, line);
                if (resolved != null && (best == null || pendingBandwidth > bestBandwidth)) {
                    best = resolved;
                    bestBandwidth = pendingBandwidth;
                }
                expectUrl = false;
            }
        }
        return best;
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

    private static Map<String, String> parseAttrs(String raw) {
        Map<String, String> map = new LinkedHashMap<>();
        Matcher m = ATTR_PAIR.matcher(raw);
        while (m.find()) map.put(m.group(1).toUpperCase(Locale.ROOT), m.group(2));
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
