package io.github.jackotom.hongguo.android;

import android.util.Base64;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/** Standard TVBox local HTTP proxy server bound to 127.0.0.1:9978 (falling back 9978..9998).
 *  1. Handles /proxy?do=ck ("ok") for Spider Jar port discovery.
 *  2. Routes /proxy?do=... to Jar/JS proxy handlers with full Object[4] support (206 Range,
 *     Content-Range, 302 Location, custom headers) required by Quark/UC/Ali/115 4K streams.
 *  3. Serves /media/<session>/<b64url> for Media3 playback: injects arbitrary headers,
 *     supports cleartext http:// upstream over dual-stack TvBoxHttp, and applies m3u8 ad filtering. */
final class TvBoxProxyServer {
    interface SpiderProxyDispatcher {
        Object[] dispatch(Map<String, String> params) throws Exception;
    }

    static final class MediaSession {
        final String id;
        final Map<String, String> headers;
        final List<Pattern> adPatterns;
        final boolean allowLoopbackUpstream;
        final long createdAt;

        MediaSession(String id, Map<String, String> headers, List<Pattern> adPatterns, boolean allowLoopbackUpstream) {
            this.id = id;
            this.headers = headers == null ? Collections.emptyMap() : new LinkedHashMap<>(headers);
            this.adPatterns = adPatterns == null ? Collections.emptyList() : new ArrayList<>(adPatterns);
            this.allowLoopbackUpstream = allowLoopbackUpstream;
            this.createdAt = System.currentTimeMillis();
        }
    }

    private static final int PORT_MIN = 9978;
    private static final int PORT_MAX = 9998;
    private static final int MAX_SESSIONS = 32;
    private static final int MAX_PLAYLIST_BYTES = 4 * 1024 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();

    private static volatile TvBoxProxyServer instance;
    private volatile ServerSocket server;
    private volatile int port = -1;
    private volatile SpiderProxyDispatcher dispatcher;
    private final Map<String, MediaSession> sessions = new ConcurrentHashMap<>();
    private final ExecutorService workers = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "tvbox-proxy-worker");
        t.setDaemon(true);
        return t;
    });

    private TvBoxProxyServer() {}

    static TvBoxProxyServer shared() {
        TvBoxProxyServer existing = instance;
        if (existing != null) return existing;
        synchronized (TvBoxProxyServer.class) {
            if (instance == null) instance = new TvBoxProxyServer();
            return instance;
        }
    }

    synchronized int ensureStarted() throws IOException {
        if (server != null && !server.isClosed() && port > 0) return port;
        InetAddress lo = InetAddress.getByName("127.0.0.1");
        IOException last = null;
        for (int candidate = PORT_MIN; candidate <= PORT_MAX; candidate++) {
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(lo, candidate), 64);
                server = ss;
                port = candidate;
                Thread acceptor = new Thread(this::acceptLoop, "tvbox-proxy-accept");
                acceptor.setDaemon(true);
                acceptor.start();
                return port;
            } catch (IOException e) {
                last = e;
            }
        }
        // Fallback to any ephemeral loopback port
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(lo, 0), 64);
        server = ss;
        port = ss.getLocalPort();
        Thread acceptor = new Thread(this::acceptLoop, "tvbox-proxy-accept");
        acceptor.setDaemon(true);
        acceptor.start();
        return port;
    }

    int getPort() {
        try { return ensureStarted(); } catch (IOException e) { return PORT_MIN; }
    }

    int activePort() {
        ServerSocket ss = server;
        return (ss != null && !ss.isClosed() && port > 0) ? port : -1;
    }

    boolean isOwnLoopbackUrl(String rawUrl) {
        int p = activePort();
        if (p <= 0 || rawUrl == null) return false;
        String lower = rawUrl.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://127.0.0.1:" + p + "/") || lower.startsWith("http://localhost:" + p + "/");
    }

    boolean isOwnProxyEndpoint(String rawUrl) {
        int p = activePort();
        if (p <= 0 || rawUrl == null) return false;
        String lower = rawUrl.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://127.0.0.1:" + p + "/proxy") || lower.startsWith("http://localhost:" + p + "/proxy");
    }

    String getProxyBaseUrl() {
        return "http://127.0.0.1:" + getPort() + "/proxy";
    }

    void setDispatcher(SpiderProxyDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    /** Register a media playback session and return a loopback URL safe for Media3 & cleartext policy. */
    String registerMediaUrl(String targetUrl, Map<String, String> headers, List<Pattern> adPatterns) throws IOException {
        int p = ensureStarted();
        trimOldSessions();
        String sid = randomId();
        boolean isLocal = isOwnLoopbackUrl(targetUrl);
        sessions.put(sid, new MediaSession(sid, headers, adPatterns, isLocal));
        return buildMediaUrl(p, sid, targetUrl, looksLikePlaylist(targetUrl));
    }

    private static String buildMediaUrl(int port, String sid, String url, boolean isPlaylist) {
        String enc = Base64.encodeToString(url.getBytes(StandardCharsets.UTF_8), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        String ext = isPlaylist ? ".m3u8" : guessExtension(url);
        return "http://127.0.0.1:" + port + "/media/" + sid + "/" + enc + ext;
    }

    private void trimOldSessions() {
        if (sessions.size() < MAX_SESSIONS) return;
        String oldestKey = null;
        long oldestAt = Long.MAX_VALUE;
        for (Map.Entry<String, MediaSession> e : sessions.entrySet()) {
            if (e.getValue().createdAt < oldestAt) {
                oldestAt = e.getValue().createdAt;
                oldestKey = e.getKey();
            }
        }
        if (oldestKey != null) sessions.remove(oldestKey);
    }

    private void acceptLoop() {
        while (true) {
            ServerSocket ss = server;
            if (ss == null || ss.isClosed()) break;
            try {
                Socket client = ss.accept();
                workers.execute(() -> handleSocket(client));
            } catch (IOException ignored) {
                if (server == null || server.isClosed()) break;
            }
        }
    }

    private void handleSocket(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(30_000);
            BufferedInputStream in = new BufferedInputStream(s.getInputStream(), 8192);
            OutputStream out = s.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) { writeSimple(out, 400, "text/plain", "Bad Request"); return; }
            String method = parts[0].toUpperCase(Locale.ROOT);
            String target = parts[1];

            Map<String, String> reqHeaders = new LinkedHashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    reqHeaders.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT), line.substring(colon + 1).trim());
                }
            }

            String path = target;
            String query = "";
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                query = target.substring(q + 1);
            }

            if ("/proxy".equals(path)) {
                handleSpiderProxy(method, query, reqHeaders, out);
                return;
            }
            if (path.startsWith("/file/")) {
                handlePanVirtualFile(method, path, out);
                return;
            }
            if (path.startsWith("/media/")) {
                handleMediaProxy(method, path, reqHeaders, out);
                return;
            }
            if ("/ping".equals(path)) {
                writeSimple(out, 200, "text/plain; charset=utf-8", "ok");
                return;
            }
            writeSimple(out, 404, "text/plain", "Not Found");
        } catch (Exception ignored) {
        }
    }

    private void handleSpiderProxy(String method, String query, Map<String, String> reqHeaders, OutputStream out) throws IOException {
        Map<String, String> params = parseQuery(query);
        String doParam = params.getOrDefault("do", "");
        if ("ck".equals(doParam)) {
            writeSimple(out, 200, "text/plain; charset=utf-8", "ok");
            return;
        }
        // Forward client Range / User-Agent / Cookie headers into params map (FongMi / CatVod convention)
        for (Map.Entry<String, String> h : reqHeaders.entrySet()) {
            String k = h.getKey();
            if ("range".equals(k) || "user-agent".equals(k) || "referer".equals(k) || "cookie".equals(k) || "authorization".equals(k)) {
                params.putIfAbsent(k, h.getValue());
            }
        }
        SpiderProxyDispatcher d = dispatcher;
        if (d == null) {
            writeSimple(out, 503, "text/plain; charset=utf-8", "proxy dispatcher unavailable");
            return;
        }
        Object[] result;
        try {
            result = d.dispatch(params);
        } catch (Exception e) {
            writeSimple(out, 500, "text/plain; charset=utf-8", e.getMessage() == null ? "proxy error" : e.getMessage());
            return;
        }
        if (result == null || result.length < 3) {
            writeSimple(out, 404, "text/plain; charset=utf-8", "empty proxy response");
            return;
        }
        int status = (result[0] instanceof Number) ? ((Number) result[0]).intValue() : 200;
        String mime = result[1] == null ? "application/octet-stream" : String.valueOf(result[1]);
        Object bodyObj = result[2];
        Map<String, String> extraHeaders = new LinkedHashMap<>();
        if (result.length >= 4 && result[3] instanceof Map) {
            Map<?, ?> rawMap = (Map<?, ?>) result[3];
            for (Map.Entry<?, ?> e : rawMap.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    extraHeaders.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
                }
            }
        }

        if (bodyObj instanceof InputStream) {
            try (InputStream bodyStream = (InputStream) bodyObj) {
                streamHttpResponse(out, status, mime, extraHeaders, "HEAD".equals(method) ? null : bodyStream);
            }
        } else if (bodyObj instanceof byte[]) {
            byte[] bytes = (byte[]) bodyObj;
            extraHeaders.putIfAbsent("Content-Length", String.valueOf(bytes.length));
            streamHttpResponse(out, status, mime, extraHeaders, "HEAD".equals(method) ? null : new ByteArrayInputStream(bytes));
        } else {
            byte[] bytes = bodyObj == null ? new byte[0] : String.valueOf(bodyObj).getBytes(StandardCharsets.UTF_8);
            extraHeaders.putIfAbsent("Content-Length", String.valueOf(bytes.length));
            streamHttpResponse(out, status, mime, extraHeaders, "HEAD".equals(method) ? null : new ByteArrayInputStream(bytes));
        }
    }

    /** Serve saved cloud-drive credentials on standard TVBox /file/... paths (sandboxed to TvBoxStore pan map). */
    private void handlePanVirtualFile(String method, String path, OutputStream out) throws IOException {
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            writeSimple(out, 405, "text/plain", "Method Not Allowed");
            return;
        }
        String content = resolvePanVirtualFile(path, TvBoxHostApi.panCredentials());
        if (content == null) {
            writeSimple(out, 404, "text/plain; charset=utf-8", "Not Found");
            return;
        }
        String mime = path.toLowerCase(Locale.ROOT).endsWith(".json")
            ? "application/json; charset=utf-8"
            : "text/plain; charset=utf-8";
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        Map<String, String> hdrs = new LinkedHashMap<>();
        hdrs.put("Content-Length", String.valueOf(bytes.length));
        hdrs.put("Cache-Control", "no-store");
        streamHttpResponse(out, 200, mime, hdrs, "HEAD".equals(method) ? null : new ByteArrayInputStream(bytes));
    }

    /** Strictly maps known TVBox cloud-drive filenames under /file/... to saved credentials; never reads arbitrary files. */
    static String resolvePanVirtualFile(String rawPath, Map<String, String> pan) {
        if (rawPath == null || !rawPath.startsWith("/file/") || rawPath.contains("..") || rawPath.indexOf('\0') >= 0 || rawPath.indexOf('\\') >= 0) {
            return null;
        }
        String decoded;
        try {
            decoded = URLDecoder.decode(rawPath, "UTF-8");
        } catch (Exception ignored) {
            return null;
        }
        if (decoded.contains("..") || decoded.indexOf('\0') >= 0 || decoded.indexOf('\\') >= 0) return null;
        int slash = decoded.lastIndexOf('/');
        String name = (slash >= 0 ? decoded.substring(slash + 1) : decoded).trim().toLowerCase(Locale.ROOT);
        if (name.isEmpty()) return null;
        Map<String, String> creds = pan == null ? Collections.emptyMap() : pan;
        switch (name) {
            case "quark_cookie.txt":
            case "quark.txt":
            case "quarkcookie.txt":
                return creds.getOrDefault("quark", "");
            case "uc_cookie.txt":
            case "uc.txt":
            case "uccookie.txt":
                return creds.getOrDefault("uc", "");
            case "alitoken.txt":
            case "token.txt":
            case "ali_token.txt":
            case "ali.txt":
            case "aliyundrive.txt":
                return creds.getOrDefault("ali", "");
            case "115_cookie.txt":
            case "115.txt":
            case "pan115.txt":
            case "115cookie.txt":
                return creds.getOrDefault("pan115", "");
            case "baidu_cookie.txt":
            case "baidu.txt":
            case "bd_cookie.txt":
                return creds.getOrDefault("baidu", "");
            case "pikpak.txt":
            case "pikpak_token.txt":
                return creds.getOrDefault("pikpak", "");
            case "tokenm.json":
            case "tokentemplate.json": {
                try {
                    org.json.JSONObject obj = new org.json.JSONObject();
                    obj.put("token", creds.getOrDefault("ali", ""));
                    obj.put("quark_cookie", creds.getOrDefault("quark", ""));
                    obj.put("uc_cookie", creds.getOrDefault("uc", ""));
                    obj.put("pan115_cookie", creds.getOrDefault("pan115", ""));
                    obj.put("baidu_cookie", creds.getOrDefault("baidu", ""));
                    obj.put("pikpak_token", creds.getOrDefault("pikpak", ""));
                    return obj.toString();
                } catch (Exception ignored) {
                    return "{}";
                }
            }
            default:
                return null;
        }
    }

    private void handleMediaProxy(String method, String path, Map<String, String> reqHeaders, OutputStream out) throws IOException {
        // /media/<sid>/<b64>[.ext]
        String[] segs = path.split("/", 4);
        if (segs.length < 4) { writeSimple(out, 400, "text/plain", "Bad media path"); return; }
        String sid = segs[2];
        MediaSession session = sessions.get(sid);
        if (session == null) { writeSimple(out, 404, "text/plain", "Session expired"); return; }

        String encoded = segs[3];
        int dot = encoded.lastIndexOf('.');
        String b64 = dot > 0 ? encoded.substring(0, dot) : encoded;
        String targetUrl;
        try {
            targetUrl = new String(Base64.decode(b64, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING), StandardCharsets.UTF_8);
        } catch (Exception e) {
            writeSimple(out, 400, "text/plain", "Bad target");
            return;
        }

        boolean allowLoopback = isOwnLoopbackUrl(targetUrl) && (session.allowLoopbackUpstream || isOwnProxyEndpoint(targetUrl));
        URI targetUri = TvBoxHttp.validateUri(targetUrl, allowLoopback);
        if (targetUri == null) { writeSimple(out, 403, "text/plain", "Blocked URI"); return; }

        TvBoxHttp.Options opt = new TvBoxHttp.Options();
        opt.method = "HEAD".equals(method) ? "HEAD" : "GET";
        opt.allowLoopback = allowLoopback;
        opt.decodeGzip = false; // preserve Range byte offsets
        opt.connectTimeoutMs = 12_000;
        opt.readTimeoutMs = 30_000;
        opt.headers.putAll(session.headers);
        String clientRange = reqHeaders.get("range");
        if (clientRange != null && !clientRange.isEmpty()) {
            opt.headers.put("Range", clientRange);
        }

        try (TvBoxHttp.StreamReply reply = TvBoxHttp.openStream(targetUri, opt, () -> true)) {
            int code = reply.code;
            // Normalize unsolicited 206 -> 200 when client didn't ask for Range
            if (code == 206 && (clientRange == null || clientRange.isEmpty())) code = 200;

            boolean isM3u8 = isPlaylistResponse(targetUrl, reply.contentType);
            if (isM3u8 && !"HEAD".equals(method) && code >= 200 && code < 300) {
                byte[] bytes = TvBoxHttp.readBounded(reply.stream, MAX_PLAYLIST_BYTES, () -> true);
                String text = new String(bytes, StandardCharsets.UTF_8);
                if (text.contains("#EXTM3U")) {
                    String rewritten = TvBoxM3u8AdFilter.filterAndRewrite(text, reply.finalUri, session.adPatterns,
                        (absUrl, isChildPlaylist) -> buildMediaUrl(port, sid, absUrl, isChildPlaylist));
                    byte[] outBytes = rewritten.getBytes(StandardCharsets.UTF_8);
                    Map<String, String> hdrs = new LinkedHashMap<>();
                    hdrs.put("Content-Length", String.valueOf(outBytes.length));
                    hdrs.put("Accept-Ranges", "none");
                    streamHttpResponse(out, 200, "application/vnd.apple.mpegurl", hdrs, new ByteArrayInputStream(outBytes));
                    return;
                }
                Map<String, String> hdrs = new LinkedHashMap<>();
                hdrs.put("Content-Length", String.valueOf(bytes.length));
                streamHttpResponse(out, code, normalizeSegmentMime(reply.contentType, targetUrl), hdrs, new ByteArrayInputStream(bytes));
                return;
            }

            boolean isDash = isDashResponse(targetUrl, reply.contentType);
            if (isDash && !"HEAD".equals(method) && code >= 200 && code < 300) {
                byte[] bytes = TvBoxHttp.readBounded(reply.stream, MAX_PLAYLIST_BYTES, () -> true);
                String text = new String(bytes, StandardCharsets.UTF_8);
                if (text.contains("<MPD")) {
                    String rewritten = rewriteDashManifest(text, reply.finalUri, port, sid);
                    byte[] outBytes = rewritten.getBytes(StandardCharsets.UTF_8);
                    Map<String, String> hdrs = new LinkedHashMap<>();
                    hdrs.put("Content-Length", String.valueOf(outBytes.length));
                    hdrs.put("Accept-Ranges", "none");
                    streamHttpResponse(out, 200, "application/dash+xml", hdrs, new ByteArrayInputStream(outBytes));
                    return;
                }
                Map<String, String> hdrs = new LinkedHashMap<>();
                hdrs.put("Content-Length", String.valueOf(bytes.length));
                streamHttpResponse(out, code, normalizeSegmentMime(reply.contentType, targetUrl), hdrs, new ByteArrayInputStream(bytes));
                return;
            }

            Map<String, String> hdrs = new LinkedHashMap<>();
            if (reply.contentLength >= 0) hdrs.put("Content-Length", String.valueOf(reply.contentLength));
            if (reply.contentRange != null && !reply.contentRange.isEmpty() && code == 206) {
                hdrs.put("Content-Range", reply.contentRange);
            }
            String acceptRanges = reply.firstHeader("Accept-Ranges");
            if (!acceptRanges.isEmpty()) hdrs.put("Accept-Ranges", acceptRanges);
            else hdrs.put("Accept-Ranges", "bytes");
            String mime = normalizeSegmentMime(reply.contentType, targetUrl);
            streamHttpResponse(out, code, mime, hdrs, "HEAD".equals(method) ? null : reply.stream);
        } catch (IOException e) {
            writeSimple(out, 502, "text/plain; charset=utf-8", e.getMessage() == null ? "upstream error" : e.getMessage());
        }
    }

    private static void streamHttpResponse(OutputStream out, int status, String mime, Map<String, String> headers, InputStream body) throws IOException {
        String reason = status == 200 ? "OK" : status == 206 ? "Partial Content" : status == 302 ? "Found"
            : status == 404 ? "Not Found" : status == 416 ? "Range Not Satisfiable" : "OK";
        StringBuilder sb = new StringBuilder(256);
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
        boolean hasCt = false;
        boolean hasConn = false;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (k == null || v == null) continue;
            if ("transfer-encoding".equalsIgnoreCase(k)) continue;
            if ("content-type".equalsIgnoreCase(k)) hasCt = true;
            if ("connection".equalsIgnoreCase(k)) hasConn = true;
            sb.append(k).append(": ").append(v.replace("\r", "").replace("\n", "")).append("\r\n");
        }
        if (!hasCt) sb.append("Content-Type: ").append(mime == null || mime.isEmpty() ? "application/octet-stream" : mime).append("\r\n");
        if (!hasConn) sb.append("Connection: close\r\n");
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (body != null) {
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = body.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
        }
        out.flush();
    }

    private static void writeSimple(OutputStream out, int status, String mime, String body) throws IOException {
        byte[] bytes = (body == null ? "" : body).getBytes(StandardCharsets.UTF_8);
        Map<String, String> hdrs = new LinkedHashMap<>();
        hdrs.put("Content-Length", String.valueOf(bytes.length));
        streamHttpResponse(out, status, mime, hdrs, new ByteArrayInputStream(bytes));
    }

    private static boolean isPlaylistResponse(String url, String contentType) {
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (ct.contains("mpegurl") || ct.contains("x-mpegurl")) return true;
        return looksLikePlaylist(url);
    }

    static boolean looksLikePlaylist(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        return path.endsWith(".m3u8") || path.endsWith(".m3u")
            || lower.contains(".m3u8?") || lower.contains(".m3u8&")
            || lower.contains("do=m3u8") || lower.contains("%2em3u8") || lower.contains("index.m3u8");
    }

    private static boolean isDashResponse(String url, String contentType) {
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (ct.contains("dash+xml")) return true;
        return ".mpd".equals(guessExtension(url));
    }

    private static final Pattern DASH_BASE_URL_PATTERN = Pattern.compile(
        "(<BaseURL[^>]*>)([^<]+)(</BaseURL>)", Pattern.CASE_INSENSITIVE
    );
    private static final Pattern DASH_HEVC_ADAPTATION_PATTERN = Pattern.compile(
        "<AdaptationSet\\b[^>]*>(?:(?!</AdaptationSet>).)*?codecs\\s*=\\s*['\"](?:hvc1|hev1)[^'\"]*['\"](?:(?!</AdaptationSet>).)*?</AdaptationSet>",
        Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );

    /** Rewrite <BaseURL> media segment URLs inside DASH MPD manifests through this loopback proxy
     *  so Referer/UA/Cookie headers (e.g. Bilibili) and Fake-IP-safe DoH are applied automatically.
     *  When an avc1 (H.264) track is already present alongside an hvc1/hev1 track (e.g. Bilibili MPD),
     *  drop the redundant HEVC AdaptationSet to avoid Media3 1.5.1 HevcConfig.parseImpl OOB crashes. */
    static String rewriteDashManifest(String xml, URI baseUri, int proxyPort, String sid) {
        if (xml == null || xml.isEmpty()) return xml;
        String work = xml;
        if (work.contains("codecs=\"avc1") || work.contains("codecs='avc1")) {
            String stripped = DASH_HEVC_ADAPTATION_PATTERN.matcher(work).replaceAll("");
            if (stripped.contains("<AdaptationSet")) work = stripped;
        }
        java.util.regex.Matcher m = DASH_BASE_URL_PATTERN.matcher(work);
        StringBuffer sb = new StringBuffer(work.length() + 512);
        while (m.find()) {
            String open = m.group(1);
            String rawInner = m.group(2) == null ? "" : m.group(2).trim();
            String close = m.group(3);
            String unescaped = rawInner.replace("&amp;", "&");
            String abs = unescaped;
            if (!unescaped.startsWith("http://") && !unescaped.startsWith("https://") && baseUri != null && !unescaped.isEmpty()) {
                try { abs = baseUri.resolve(unescaped).toASCIIString(); } catch (Exception ignored) {}
            }
            if (abs.startsWith("http://") || abs.startsWith("https://")) {
                String proxied = buildMediaUrl(proxyPort, sid, abs, false).replace("&", "&amp;");
                m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(open + proxied + close));
            } else {
                m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String normalizeSegmentMime(String contentType, String url) {
        String ct = contentType == null ? "" : contentType.trim();
        // Many sites disguise HLS TS fragments as image/png or image/jpeg
        if (ct.toLowerCase(Locale.ROOT).startsWith("image/") && !isActualImageUrl(url)) {
            return "video/mp2t";
        }
        return ct.isEmpty() ? "application/octet-stream" : ct;
    }

    private static boolean isActualImageUrl(String url) {
        String lower = url == null ? "" : url.toLowerCase(Locale.ROOT);
        return lower.contains("/poster") || lower.contains("/cover");
    }

    static String guessExtension(String url) {
        if (url == null) return "";
        String lower = url.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        String p = q >= 0 ? lower.substring(0, q) : lower;
        if (p.endsWith(".mp4")) return ".mp4";
        if (p.endsWith(".mkv")) return ".mkv";
        if (p.endsWith(".flv")) return ".flv";
        if (p.endsWith(".ts")) return ".ts";
        if (p.endsWith(".mpd") || lower.contains("type=mpd") || lower.contains(".mpd?")
                || lower.contains(".mpd&") || lower.contains("%2empd")) {
            return ".mpd";
        }
        return "";
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> map = new LinkedHashMap<>();
        if (q == null || q.isEmpty()) return map;
        for (String pair : q.split("&")) {
            int eq = pair.indexOf('=');
            try {
                if (eq > 0) map.put(URLDecoder.decode(pair.substring(0, eq), "UTF-8"), URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
                else if (!pair.isEmpty()) map.put(URLDecoder.decode(pair, "UTF-8"), "");
            } catch (Exception ignored) {}
        }
        return map;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
            if (buf.size() > 16 * 1024) throw new IOException("Header line too long");
        }
        if (b == -1 && buf.size() == 0) return null;
        return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static String randomId() {
        byte[] b = new byte[8];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder(16);
        for (byte v : b) sb.append(String.format(Locale.ROOT, "%02x", v & 0xFF));
        return sb.toString();
    }
}
