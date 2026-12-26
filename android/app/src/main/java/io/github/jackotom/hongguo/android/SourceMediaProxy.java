package io.github.jackotom.hongguo.android;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Loopback handoff from a source playback session to the ordinary VideoView player.
 *  The session's per-request semantics (UA, same-host Referer, cookie, the huangguo key
 *  token, the redirect cap, playlist checks and body caps) live here so the ordinary
 *  player needs no per-source adaptation beyond the proxy address itself. */
final class SourceMediaProxy {
    private static final int MAX_PLAYLIST = 2 * 1024 * 1024;
    private static final int MAX_FRAGMENT = 64 * 1024 * 1024;
    private static final long MAX_PROGRESSIVE = 1024L * 1024 * 1024;
    private static final Pattern RANGE = Pattern.compile("bytes=(\\d+)-(\\d*)");
    private static final Pattern URI_ATTRIBUTE = Pattern.compile("(URI|URL)=\"([^\"]*)\"");
    private static final Map<String, SourcePlaybackSessions.Session> SESSIONS = new ConcurrentHashMap<>();
    private static volatile ServerSocket listener;
    private static volatile OkHttpClient client;
    private static final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread thread = new Thread(r, "source-proxy");
        thread.setDaemon(true);
        return thread;
    });

    private SourceMediaProxy() {}

    /** Claim the pending session and return its loopback playback address. */
    static synchronized String openBySessionId(String sessionId) throws IOException {
        if (sessionId == null || !sessionId.matches("[A-Za-z0-9-]{8,64}")) throw new IOException("来源播放标识无效");
        start();
        SourcePlaybackSessions.Session session = SourcePlaybackSessions.take(sessionId, () -> SESSIONS.remove(sessionId));
        if (session == null) throw new IOException("来源播放已取消");
        SESSIONS.put(sessionId, session);
        // "localhost" rather than the IP literal: the platform media stack's cleartext
        // check matches network-security-config domain entries by hostname.
        // "localhost" rather than the IP literal: the platform media stack's cleartext
        // check matches network-security-config domain entries by hostname.
        String encoded = session.hls ? encodePlaylist(session.url.toString()) : encode(session.url.toString());
        return "http://localhost:" + listener.getLocalPort() + "/s/" + sessionId + "/" + encoded;
    }

    /** Look up the active playback session backing a loopback URL returned by openBySessionId(). */
    static SourcePlaybackSessions.Session sessionForUrl(String loopbackUrl) {
        if (loopbackUrl == null || loopbackUrl.isEmpty()) return null;
        try {
            URI uri = new URI(loopbackUrl);
            String path = uri.getRawPath();
            if (path == null) return null;
            String[] segments = path.split("/", 4);
            if (segments.length < 4 || !"s".equals(segments[1])) return null;
            return SESSIONS.get(segments[2]);
        } catch (URISyntaxException ignored) {
            return null;
        }
    }

    /** Build a cache-busted loopback URL on the same active session that still terminates in ".m3u8"
     *  so VideoView/MediaPlayer reloads a newly locked HLS master variant cleanly. */
    static String urlWithVariantTag(String loopbackUrl, int tag) {
        if (loopbackUrl == null || loopbackUrl.isEmpty()) return loopbackUrl;
        try {
            URI uri = new URI(loopbackUrl);
            String path = uri.getRawPath();
            if (path == null) return loopbackUrl;
            String[] segments = path.split("/", 4);
            if (segments.length < 4 || !"s".equals(segments[1])) return loopbackUrl;
            String rest = stripVariantPrefix(segments[3]);
            String host = uri.getHost() == null ? "localhost" : uri.getHost();
            int port = uri.getPort();
            String authority = port > 0 ? host + ":" + port : host;
            return "http://" + authority + "/s/" + segments[2] + "/v" + Math.max(1, tag) + "/" + rest;
        } catch (URISyntaxException ignored) {
            return loopbackUrl;
        }
    }

    private static String stripVariantPrefix(String encodedPart) {
        if (encodedPart != null && encodedPart.startsWith("v")) {
            int slash = encodedPart.indexOf('/');
            if (slash > 1 && encodedPart.substring(1, slash).matches("[0-9]{1,8}")) {
                return encodedPart.substring(slash + 1);
            }
        }
        return encodedPart;
    }

    /** Stop the loopback listener when no playback session is left; openBySessionId restarts it. */
    static synchronized void shutdownIfIdle() {
        if (SESSIONS.isEmpty() && listener != null) {
            try { listener.close(); } catch (IOException ignored) {}
            listener = null;
        }
    }

    static int activePort() {
        ServerSocket s = listener;
        return (s != null && !s.isClosed()) ? s.getLocalPort() : -1;
    }

    static boolean isActivePort(int port) {
        int active = activePort();
        return active > 0 && port == active;
    }

    private static void start() throws IOException {
        if (listener != null) return;
        ServerSocket socket = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
        listener = socket;
        Thread acceptor = new Thread(() -> {
            while (!socket.isClosed()) {
                try {
                    Socket accepted = socket.accept();
                    pool.execute(() -> serve(accepted));
                } catch (IOException ignored) { break; }
            }
        }, "source-proxy-accept");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    private static OkHttpClient client() {
        if (client != null) return client;
        synchronized (SourceMediaProxy.class) {
            if (client != null) return client;
            OkHttpClient.Builder b = new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(true)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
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
                });
            LegacyTlsCompat.configure(b);
            client = b.build();
            return client;
        }
    }

    private static void serve(Socket socket) {
        try {
            socket.setSoTimeout(15000);
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII), 8192);
            String requestLine = reader.readLine();
            if (requestLine == null) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2 || !"GET".equals(parts[0])) { respondError(socket, 405, "method"); return; }
            String range = null;
            String header;
            while ((header = reader.readLine()) != null && !header.isEmpty()) {
                if (header.regionMatches(true, 0, "Range:", 0, 6)) range = header.substring(6).trim();
            }
            String requestPath = parts[1];
            int qIdx = requestPath.indexOf('?');
            if (qIdx >= 0) requestPath = requestPath.substring(0, qIdx);
            String[] segments = requestPath.split("/", 4);
            if (segments.length < 4 || !"s".equals(segments[1])) { respondError(socket, 404, "path"); return; }
            String sessionId = segments[2];
            SourcePlaybackSessions.Session session = SESSIONS.get(sessionId);
            if (session == null) { respondError(socket, 404, "gone"); return; }
            if (!session.active()) { SESSIONS.remove(sessionId); respondError(socket, 410, "gone"); return; }
            String encodedPart = stripVariantPrefix(segments[3]);
            if ("hlskey".equals(encodedPart) && session.hlsKey != null && session.hlsKey.length == 16) {
                writeResponse(socket, 200, "application/octet-stream", session.hlsKey, null);
                return;
            }
            URI target = decodeTarget(encodedPart);
            boolean entry = session.hls && target.equals(session.url);
            boolean playlist = entry || (target.getPath() != null && target.getPath().toLowerCase(Locale.ROOT).endsWith(".m3u8"));
            String rangeHeader = range != null && RANGE.matcher(range).matches() && !playlist ? range : null;
            fetchUpstream(socket, session, sessionId, target, rangeHeader, playlist);
        } catch (Exception failure) {
            quietClose(socket);
        } finally {
            quietClose(socket);
        }
    }

    private static URI decodeTarget(String encoded) throws IOException {
        if (encoded == null || encoded.isEmpty() || encoded.length() > 4104) throw new IOException("来源媒体地址无效");
        // Playlist addresses carry a ".m3u8" suffix so the platform media stack picks
        // its HLS source by URL shape; the suffix never reaches the upstream address.
        if (encoded.endsWith(".m3u8")) encoded = encoded.substring(0, encoded.length() - 5);
        StringBuilder padded = new StringBuilder(encoded);
        while (padded.length() % 4 != 0) padded.append('=');
        try {
            byte[] raw = Base64.getUrlDecoder().decode(padded.toString());
            return SourcePlaybackSessions.mediaAddress(new String(raw, StandardCharsets.US_ASCII));
        } catch (IllegalArgumentException error) {
            throw new IOException("来源媒体地址无效");
        }
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.US_ASCII));
    }

    /** Encoded playlist addresses end with ".m3u8" so the platform media stack picks
     *  its HLS source by URL shape alone. */
    private static String encodePlaylist(String value) {
        return encode(value) + ".m3u8";
    }

    private static void fetchUpstream(Socket socket, SourcePlaybackSessions.Session session, String sessionId, URI target, String rangeHeader, boolean playlist) {
        URI current = target;
        String initialHost = current.getHost() == null ? "" : current.getHost();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(session.hls ? 60 : 30);
        int redirects = 0;
        Response response = null;
        Runnable cancel = () -> quietClose(socket);
        try {
            if (!session.begin(cancel)) throw new IOException("来源播放已取消");
            while (true) {
                if (!session.active()) throw new IOException("来源播放已取消");
                Request.Builder builder = new Request.Builder().url(current.toASCIIString())
                    .header("User-Agent", session.userAgent)
                    .header("Accept-Encoding", "identity");
                // Referer applies to the original host only; cross-host redirects drop it.
                if (initialHost.equalsIgnoreCase(current.getHost()) && !session.referer.isEmpty()) builder.header("Referer", session.referer);
                String cookie = session.cookieFor(current);
                if (!cookie.isEmpty()) builder.header("Cookie", cookie);
                String token = session.authorizeKey(current, deadline);
                if (!token.isEmpty()) builder.header("X-Preview-Token", token);
                if (rangeHeader != null) builder.header("Range", rangeHeader);
                IOException executeFailure = null;
                for (int attempt = 0; attempt < 3; attempt++) {
                    if (!session.active()) throw new IOException("来源播放已取消");
                    Call call = client().newCall(builder.build());
                    long left = deadline - System.nanoTime();
                    if (left <= 0) throw new IOException("来源媒体请求超时");
                    call.timeout().timeout(left, TimeUnit.NANOSECONDS);
                    try {
                        response = call.execute();
                        executeFailure = null;
                        break;
                    } catch (IOException error) {
                        executeFailure = error;
                        if (attempt == 2 || !session.active() || deadline - System.nanoTime() <= 0) break;
                        try { Thread.sleep(150); } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IOException("来源播放已取消");
                        }
                    }
                }
                if (executeFailure != null) throw executeFailure;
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
                if (code != 200 && code != 206) {
                    android.util.Log.w("HongguoSources", "proxy http=" + code + " host=" + current.getHost() + " playlist=" + playlist + " redir=" + redirects + " ref=" + (!session.referer.isEmpty()));
                    throw new IOException("HTTP " + code);
                }
                if (!session.active()) throw new IOException("来源播放已取消");
                break;
            }
            okhttp3.ResponseBody body = response.body();
            if (body == null) throw new IOException("来源未返回媒体数据");
            String encoding = response.header("Content-Encoding");
            if (encoding != null && !"identity".equalsIgnoreCase(encoding)) throw new IOException("来源媒体编码无法识别");
            String contentType = response.header("Content-Type", "");
            String lowerType = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
            if (!playlist && (lowerType.startsWith("text/html") || lowerType.contains("json") || lowerType.startsWith("application/xml")))
                throw new IOException("来源未返回视频内容");
            if (playlist) {
                byte[] bytes = readBounded(body.byteStream(), MAX_PLAYLIST);
                SourcePlaybackSessions.checkPlaylist(bytes);
                String playlistText = new String(bytes, StandardCharsets.UTF_8);
                if (session.hls) {
                    List<HlsVariantSelector.Variant> variants = HlsVariantSelector.parseMasterVariants(playlistText, current, true);
                    if (variants.size() > 1) {
                        session.setHlsVariants(variants);
                        int locked = session.lockedHlsVariant();
                        if (locked >= 0 && locked < variants.size()) {
                            playlistText = HlsVariantSelector.filterMasterPlaylistToVariant(playlistText, current, variants.get(locked).uri, true);
                        }
                    }
                }
                byte[] rewritten = rewritePlaylist(playlistText, current, sessionId, session.hlsKey != null && session.hlsKey.length == 16);
                writeResponse(socket, 200, "application/vnd.apple.mpegurl", rewritten, null);
                return;
            }
            long cap = session.hls ? MAX_FRAGMENT : MAX_PROGRESSIVE;
            if (body.contentLength() > cap) throw new IOException("来源媒体超过大小限制");
            int outCode = (rangeHeader == null && response.code() == 206) ? 200 : response.code();
            String outType = session.hls && lowerType.startsWith("image/") ? "application/octet-stream" : contentType;
            writeHeaders(socket, outCode, outType, body.contentLength(), outCode == 206 ? response.header("Content-Range") : null);
            java.io.OutputStream out = socket.getOutputStream();
            byte[] buffer = new byte[16384];
            long sent = 0;
            java.io.InputStream in = body.byteStream();
            int count;
            while ((count = in.read(buffer)) != -1) {
                if (!session.active()) throw new IOException("来源播放已取消");
                sent += count;
                if (sent > cap) throw new IOException("来源媒体超过大小限制");
                out.write(buffer, 0, count);
            }
            out.flush();
        } catch (IOException failure) {
            android.util.Log.w("HongguoSources", "proxy upstream failed: " + failure.getMessage());
            respondError(socket, 502, "upstream");
        } finally {
            if (response != null) { try { response.close(); } catch (RuntimeException ignored) {} }
            session.end(cancel);
        }
    }

    /** Point every playlist URI back at this proxy so the player's own fetches stay session-gated. */
    private static byte[] rewritePlaylist(String text, URI base, String sessionId, boolean hasStaticKey) throws IOException {
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        StringBuilder result = new StringBuilder(text.length() + 1024);
        for (String rawLine : text.split("\r?\n", -1)) {
            String line = rawLine.trim();
            if (line.isEmpty()) { result.append('\n'); continue; }
            if (line.charAt(0) == '#') result.append(rewriteAttributes(line, base, sessionId, hasStaticKey)).append('\n');
            else result.append(mapUri(line, base, sessionId)).append('\n');
        }
        return result.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String rewriteAttributes(String line, URI base, String sessionId, boolean hasStaticKey) throws IOException {
        boolean isKeyTag = line.startsWith("#EXT-X-KEY:") || line.startsWith("#EXT-X-SESSION-KEY:");
        Matcher matcher = URI_ATTRIBUTE.matcher(line);
        StringBuilder result = new StringBuilder(line.length());
        int cursor = 0;
        while (matcher.find()) {
            String raw = matcher.group(2);
            if (raw.isEmpty()) continue;
            String mapped = (isKeyTag && hasStaticKey)
                ? "http://localhost:" + listener.getLocalPort() + "/s/" + sessionId + "/hlskey"
                : mapUri(raw, base, sessionId);
            result.append(line, cursor, matcher.start(2)).append(mapped);
            cursor = matcher.end(2);
        }
        result.append(line.substring(Math.min(cursor, line.length())));
        return result.toString();
    }

    private static String mapUri(String raw, URI base, String sessionId) throws IOException {
        // Some CDNs list cleartext segment URIs inside an HTTPS playlist; upstream fetches
        // stay HTTPS-only, so upgrade the scheme (the same hosts serve TLS) instead.
        if (raw.regionMatches(true, 0, "http://", 0, 7)) raw = "https://" + raw.substring(7);
        URI resolved = SourcePlaybackSessions.redirect(base, raw);
        String path = resolved.getPath() == null ? "" : resolved.getPath().toLowerCase(Locale.ROOT);
        String suffix = path.endsWith(".m3u8") ? ".m3u8" : "";
        return "http://localhost:" + listener.getLocalPort() + "/s/" + sessionId + "/" + encode(resolved.toString()) + suffix;
    }

    private static void writeResponse(Socket socket, int code, String contentType, byte[] body, String contentRange) throws IOException {
        StringBuilder head = new StringBuilder(192);
        head.append("HTTP/1.1 ").append(code).append(' ').append(message(code)).append("\r\n");
        head.append("Content-Type: ").append(contentType).append("\r\n");
        head.append("Content-Length: ").append(body.length).append("\r\n");
        if (contentRange != null) head.append("Content-Range: ").append(contentRange).append("\r\n");
        head.append("Accept-Ranges: bytes\r\nConnection: close\r\n\r\n");
        OutputStream out = socket.getOutputStream();
        out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private static void writeHeaders(Socket socket, int code, String contentType, long contentLength, String contentRange) throws IOException {
        StringBuilder head = new StringBuilder(192);
        head.append("HTTP/1.1 ").append(code).append(' ').append(message(code)).append("\r\n");
        head.append("Content-Type: ").append(contentType == null || contentType.isEmpty() ? "application/octet-stream" : contentType).append("\r\n");
        if (contentLength >= 0) head.append("Content-Length: ").append(contentLength).append("\r\n");
        if (contentRange != null) head.append("Content-Range: ").append(contentRange).append("\r\n");
        head.append("Accept-Ranges: bytes\r\nConnection: close\r\n\r\n");
        OutputStream out = socket.getOutputStream();
        out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static void respondError(Socket socket, int code, String reason) {
        try { writeResponse(socket, code, "text/plain", (code + " " + reason).getBytes(StandardCharsets.US_ASCII), null); }
        catch (IOException ignored) {}
        quietClose(socket);
    }

    private static String message(int code) {
        switch (code) {
            case 200: return "OK";
            case 206: return "Partial Content";
            case 400: return "Bad Request";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 410: return "Gone";
            case 502: return "Bad Gateway";
            default: return "Error";
        }
    }

    private static void quietClose(Socket socket) {
        try { socket.close(); } catch (IOException ignored) {}
    }

    private static byte[] readBounded(java.io.InputStream in, int limit) throws IOException {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream(limit);
        byte[] chunk = new byte[8192];
        int count;
        while ((count = in.read(chunk)) != -1) {
            if (buffer.size() + count > limit) throw new IOException("来源媒体超过大小限制");
            buffer.write(chunk, 0, count);
        }
        return buffer.toByteArray();
    }
}
