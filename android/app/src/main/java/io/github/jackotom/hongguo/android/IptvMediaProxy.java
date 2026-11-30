package io.github.jackotom.hongguo.android;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Loopback HTTP proxy dedicated to live IPTV playback in VideoView/MediaPlayer.
 *  Differences from SourceMediaProxy:
 *  - Allows http:// cleartext, private LAN (udpxy), and IPv6 streams (still blocking loopback SSRF).
 *  - No 30s/60s total call deadline so continuous live MPEG-TS / udpxy streams play indefinitely.
 *  - Sliding-window live HLS playlists are always fetched fresh and rewritten per-request. */
final class IptvMediaProxy {
    private static final int MAX_PLAYLIST_BYTES = 2 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 6;
    private static final String DEFAULT_UA = IptvStore.SUB_UA;
    private static final Pattern URI_ATTR = Pattern.compile("(URI|URL)=\"([^\"]*)\"");
    private static final Pattern RANGE = Pattern.compile("bytes=(\\d+)-(\\d*)");

    private static final Map<String, LiveSession> SESSIONS = new ConcurrentHashMap<>();
    private static volatile ServerSocket listener;
    private static volatile OkHttpClient client;
    private static final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "iptv-proxy");
        t.setDaemon(true);
        return t;
    });

    private IptvMediaProxy() {}

    static final class LiveSession {
        final String id;
        final URI entryUrl;
        final String userAgent;
        final String referer;
        final boolean looksHls;
        final AtomicBoolean closed = new AtomicBoolean();
        final Set<AutoCloseable> activeClosers = ConcurrentHashMap.newKeySet();

        LiveSession(String id, URI entryUrl, String userAgent, String referer, boolean looksHls) {
            this.id = id;
            this.entryUrl = entryUrl;
            this.userAgent = userAgent == null || userAgent.isEmpty() ? DEFAULT_UA : userAgent;
            this.referer = referer == null ? "" : referer;
            this.looksHls = looksHls;
        }

        boolean active() { return !closed.get(); }

        void track(AutoCloseable closer) {
            if (closer == null) return;
            activeClosers.add(closer);
            if (closed.get()) closeQuietly(closer);
        }

        void untrack(AutoCloseable closer) {
            if (closer != null) activeClosers.remove(closer);
        }

        void close() {
            if (!closed.compareAndSet(false, true)) return;
            for (AutoCloseable c : activeClosers) closeQuietly(c);
            activeClosers.clear();
        }
    }

    static final class Opened {
        final String sessionId;
        final String playbackUrl;

        Opened(String sessionId, String playbackUrl) {
            this.sessionId = sessionId;
            this.playbackUrl = playbackUrl;
        }
    }

    static synchronized Opened open(IptvParser.Line line) throws IOException {
        if (line == null) throw new IOException("直播线路为空");
        URI uri = IptvParser.validateStreamUri(line.url);
        if (uri == null) throw new IOException("直播地址无效或被拦截");
        start();
        String id = UUID.randomUUID().toString().replace("-", "");
        boolean looksHls = looksLikeHlsUrl(uri);
        LiveSession session = new LiveSession(id, uri, line.userAgent, line.referer, looksHls);
        SESSIONS.put(id, session);
        String suffix = looksHls ? "index.m3u8" : "stream.ts";
        String url = "http://localhost:" + listener.getLocalPort() + "/live/" + id + "/" + suffix;
        return new Opened(id, url);
    }

    static void closeSession(String sessionId) {
        if (sessionId == null) return;
        LiveSession session = SESSIONS.remove(sessionId);
        if (session != null) session.close();
    }

    static synchronized void shutdownIfIdle() {
        if (SESSIONS.isEmpty() && listener != null) {
            try { listener.close(); } catch (IOException ignored) {}
            listener = null;
        }
    }

    static boolean looksLikeHlsUrl(URI uri) {
        if (uri == null) return false;
        String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(Locale.ROOT);
        String query = uri.getQuery() == null ? "" : uri.getQuery().toLowerCase(Locale.ROOT);
        return path.endsWith(".m3u8") || path.endsWith(".m3u") || path.contains(".m3u8") || query.contains(".m3u8") || query.contains("m3u8");
    }

    static boolean isPlaylistContentType(String contentType) {
        if (contentType == null) return false;
        String lower = contentType.toLowerCase(Locale.ROOT);
        return lower.contains("mpegurl") || lower.contains("x-mpegurl");
    }

    private static void start() throws IOException {
        if (listener != null && !listener.isClosed()) return;
        ServerSocket socket = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
        listener = socket;
        Thread acceptor = new Thread(() -> {
            while (!socket.isClosed()) {
                try {
                    Socket accepted = socket.accept();
                    pool.execute(() -> serve(accepted));
                } catch (IOException ignored) {
                    break;
                }
            }
        }, "iptv-proxy-accept");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    static OkHttpClient liveHttpClient() {
        if (client != null) return client;
        synchronized (IptvMediaProxy.class) {
            if (client != null) return client;
            client = new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(true)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .dns(IptvStore.safeIptvDns())
                .build();
            return client;
        }
    }

    private static void serve(Socket socket) {
        try {
            socket.setSoTimeout(15000);
            socket.setTcpNoDelay(true);
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII), 8192);
            String requestLine = reader.readLine();
            if (requestLine == null) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2 || (!"GET".equals(parts[0]) && !"HEAD".equals(parts[0]))) {
                sendError(socket, 405, "Method Not Allowed");
                return;
            }
            boolean head = "HEAD".equals(parts[0]);
            String range = null;
            String header;
            while ((header = reader.readLine()) != null && !header.isEmpty()) {
                if (header.regionMatches(true, 0, "Range:", 0, 6)) range = header.substring(6).trim();
            }
            String reqPath = parts[1];
            int qIdx = reqPath.indexOf('?');
            if (qIdx >= 0) reqPath = reqPath.substring(0, qIdx);
            String[] segs = reqPath.split("/", 4);
            if (segs.length < 4 || !"live".equals(segs[1])) {
                sendError(socket, 404, "Not Found");
                return;
            }
            String sessionId = segs[2];
            String sub = segs[3];
            LiveSession session = SESSIONS.get(sessionId);
            if (session == null || !session.active()) {
                sendError(socket, 410, "Gone");
                return;
            }
            URI target;
            boolean maybePlaylist;
            if ("index.m3u8".equals(sub) || "stream.ts".equals(sub) || "stream".equals(sub)) {
                target = session.entryUrl;
                maybePlaylist = true;
            } else if (sub.startsWith("r/")) {
                String encoded = sub.substring(2);
                boolean m3uSuffix = encoded.endsWith(".m3u8");
                if (m3uSuffix) encoded = encoded.substring(0, encoded.length() - 5);
                target = decodeUri(encoded);
                maybePlaylist = m3uSuffix || looksLikeHlsUrl(target);
            } else {
                sendError(socket, 404, "Not Found");
                return;
            }
            if (target == null) {
                sendError(socket, 400, "Bad Request");
                return;
            }
            String safeRange = (!maybePlaylist && range != null && RANGE.matcher(range).matches()) ? range : null;
            proxyUpstream(socket, session, target, head, safeRange, maybePlaylist);
        } catch (Exception ignored) {
            closeQuietly(socket);
        } finally {
            closeQuietly(socket);
        }
    }

    private static void proxyUpstream(Socket socket, LiveSession session, URI initialTarget,
                                      boolean head, String rangeHeader, boolean maybePlaylist) {
        AutoCloseable socketCloser = () -> closeQuietly(socket);
        session.track(socketCloser);
        IptvHttp.Reply reply = null;
        try {
            reply = IptvHttp.open(initialTarget, session.userAgent, session.referer, rangeHeader, head, session::active);
            session.track(reply);

            int code = reply.code;
            if (code < 200 || code >= 300) {
                sendError(socket, code >= 400 && code < 600 ? code : 502, "Upstream Error");
                return;
            }
            URI current = reply.finalUri;
            String contentType = reply.contentType;
            OutputStream out = socket.getOutputStream();

            if (head) {
                String mime = normalizeMime(contentType, maybePlaylist);
                String hdr = "HTTP/1.1 200 OK\r\nContent-Type: " + mime + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
                out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return;
            }
            if (reply.stream == null) {
                sendError(socket, 502, "Empty Body");
                return;
            }

            InputStream in = reply.stream;
            if (maybePlaylist) {
                // Sniff first chunk: some IPTV URLs have no ".m3u8" extension yet return an HLS playlist,
                // while others return raw MPEG-TS immediately.
                byte[] peek = new byte[4096];
                int peekLen = readSome(in, peek);
                if (peekLen <= 0) {
                    sendError(socket, 502, "Empty Stream");
                    return;
                }
                boolean isPlaylist = isPlaylistContentType(contentType) || startsWithExtM3u(peek, peekLen);
                if (isPlaylist) {
                    ByteArrayOutputStream buf = new ByteArrayOutputStream(Math.max(4096, peekLen));
                    buf.write(peek, 0, peekLen);
                    byte[] chunk = new byte[16384];
                    int n;
                    while ((n = in.read(chunk)) != -1) {
                        if (!session.active()) return;
                        if (buf.size() + n > MAX_PLAYLIST_BYTES) {
                            sendError(socket, 502, "Playlist Too Large");
                            return;
                        }
                        buf.write(chunk, 0, n);
                    }
                    String playlistText = buf.toString(StandardCharsets.UTF_8.name());
                    byte[] rewritten = rewritePlaylist(playlistText, current, session.id).getBytes(StandardCharsets.UTF_8);
                    String hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: "
                        + rewritten.length + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
                    out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                    out.write(rewritten);
                    out.flush();
                    return;
                }

                // Not a playlist — stream continuously (e.g. udpxy / raw MPEG-TS).
                String mime = normalizeMime(contentType, false);
                String hdr = "HTTP/1.1 200 OK\r\nContent-Type: " + mime + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
                out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                out.write(peek, 0, peekLen);
                out.flush();
                pipeStream(in, out, session);
                return;
            }

            // Regular segment or continuous stream.
            int status = (code == 206 && rangeHeader == null) ? 200 : code;
            String mime = normalizeMime(contentType, false);
            long contentLength = reply.contentLength;
            StringBuilder hdr = new StringBuilder("HTTP/1.1 ")
                .append(status).append(status == 206 ? " Partial Content" : " OK")
                .append("\r\nContent-Type: ").append(mime)
                .append("\r\nCache-Control: no-store\r\nConnection: close\r\n");
            if (contentLength >= 0) hdr.append("Content-Length: ").append(contentLength).append("\r\n");
            String contentRange = reply.contentRange;
            if (status == 206 && contentRange != null && !contentRange.isEmpty()) {
                hdr.append("Content-Range: ").append(contentRange).append("\r\n");
            }
            hdr.append("\r\n");
            out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
            out.flush();
            pipeStream(in, out, session);
        } catch (IOException ignored) {
            // Normal on channel zap or player stop.
        } finally {
            if (reply != null) {
                session.untrack(reply);
                reply.close();
            }
            session.untrack(socketCloser);
        }
    }

    private static void pipeStream(InputStream in, OutputStream out, LiveSession session) throws IOException {
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (!session.active()) break;
            out.write(buf, 0, n);
            out.flush();
        }
    }

    private static int readSome(InputStream in, byte[] buf) throws IOException {
        int total = 0;
        while (total < Math.min(256, buf.length)) {
            int n = in.read(buf, total, buf.length - total);
            if (n < 0) break;
            total += n;
            if (total >= 16) break;
        }
        return total;
    }

    static boolean startsWithExtM3u(byte[] data, int len) {
        int i = 0;
        if (len >= 3 && (data[0] & 255) == 0xEF && (data[1] & 255) == 0xBB && (data[2] & 255) == 0xBF) i = 3;
        while (i < len && data[i] <= 32) i++;
        if (len - i < 7) return false;
        String head = new String(data, i, 7, StandardCharsets.US_ASCII);
        return "#EXTM3U".equals(head);
    }

    static String rewritePlaylist(String playlist, URI baseUri, String sessionId) {
        StringBuilder out = new StringBuilder(playlist.length() + 512);
        String[] lines = playlist.split("\\r?\\n", -1);
        boolean nextIsVariant = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                out.append('\n');
                continue;
            }
            if (trimmed.startsWith("#")) {
                if (trimmed.startsWith("#EXT-X-STREAM-INF")) nextIsVariant = true;
                if (trimmed.contains("URI=\"") || trimmed.contains("URL=\"")) {
                    out.append(rewriteUriAttrs(line, baseUri, sessionId)).append('\n');
                } else {
                    out.append(line).append('\n');
                }
                continue;
            }
            URI resolved = resolveSafe(baseUri, trimmed);
            if (resolved != null) {
                boolean subPlaylist = nextIsVariant || looksLikeHlsUrl(resolved);
                out.append("/live/").append(sessionId).append("/r/").append(encodeUri(resolved.toASCIIString(), subPlaylist)).append('\n');
            }
            nextIsVariant = false;
        }
        return out.toString();
    }

    private static String rewriteUriAttrs(String line, URI baseUri, String sessionId) {
        Matcher m = URI_ATTR.matcher(line);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String key = m.group(1);
            String val = m.group(2);
            URI resolved = resolveSafe(baseUri, val);
            if (resolved != null) {
                boolean subPlaylist = looksLikeHlsUrl(resolved);
                String proxied = "/live/" + sessionId + "/r/" + encodeUri(resolved.toASCIIString(), subPlaylist);
                m.appendReplacement(sb, Matcher.quoteReplacement(key + "=\"" + proxied + "\""));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    static URI resolveSafe(URI base, String ref) {
        if (ref == null || ref.trim().isEmpty()) return null;
        try {
            URI resolved = base.resolve(ref.trim());
            return IptvParser.validateStreamUri(resolved.toASCIIString());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String encodeUri(String value, boolean m3uSuffix) {
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
        return m3uSuffix ? encoded + ".m3u8" : encoded;
    }

    private static URI decodeUri(String encoded) {
        if (encoded == null || encoded.isEmpty() || encoded.length() > 6000) return null;
        try {
            StringBuilder padded = new StringBuilder(encoded);
            while (padded.length() % 4 != 0) padded.append('=');
            byte[] raw = Base64.getUrlDecoder().decode(padded.toString());
            return IptvParser.validateStreamUri(new String(raw, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static String normalizeMime(String raw, boolean playlist) {
        if (playlist) return "application/vnd.apple.mpegurl";
        if (raw == null || raw.isEmpty()) return "video/mp2t";
        String clean = raw.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (clean.startsWith("image/") || clean.equals("text/plain")) return "video/mp2t";
        return clean.isEmpty() ? "video/mp2t" : clean;
    }

    private static void sendError(Socket socket, int code, String reason) {
        try {
            OutputStream out = socket.getOutputStream();
            String resp = "HTTP/1.1 " + code + " " + reason + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.US_ASCII));
            out.flush();
        } catch (IOException ignored) {}
    }

    private static void closeQuietly(AutoCloseable c) {
        if (c == null) return;
        try { c.close(); } catch (Exception ignored) {}
    }
}
