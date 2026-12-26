package io.github.jackotom.hongguo.android;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.IDN;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import okhttp3.Call;
import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Dual-stack HTTP/HTTPS client for the TVBox subsystem.
 *  - HTTPS goes through OkHttp with Fake-IP-aware DoH DNS fallback.
 *  - Cleartext HTTP uses a bounded HTTP/1.1 Socket so arbitrary http:// configs,
 *    collection sites, NAS/LAN servers, and media streams work while preserving
 *    AndroidManifest's global usesCleartextTraffic="false". */
final class TvBoxHttp {
    static final String CONFIG_UA = "okhttp/3.15";
    static final String BROWSER_UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36";
    private static final int DEFAULT_CONNECT_MS = 10_000;
    private static final int DEFAULT_READ_MS = 18_000;
    private static final int MAX_REDIRECTS = 6;
    private static final int MAX_HEADER_BYTES = 64 * 1024;
    private static final Pattern CHARSET_PATTERN = Pattern.compile("charset\\s*=\\s*['\"]?([A-Za-z0-9._-]+)", Pattern.CASE_INSENSITIVE);
    private static volatile OkHttpClient httpsClient;
    private static volatile OkHttpClient playerClient;
    private static volatile String preferredGithubRoute = "";

    private TvBoxHttp() {}

    static final class Options {
        String method = "GET";
        final Map<String, String> headers = new LinkedHashMap<>();
        byte[] body;
        String contentType;
        int connectTimeoutMs = DEFAULT_CONNECT_MS;
        int readTimeoutMs = DEFAULT_READ_MS;
        boolean followRedirects = true;
        boolean allowLoopback = false;
        boolean decodeGzip = true;
        int maxBytes = 8 * 1024 * 1024;
    }

    static final class StreamReply implements AutoCloseable {
        final int code;
        final URI finalUri;
        final String contentType;
        final long contentLength;
        final String contentRange;
        final String location;
        final Map<String, List<String>> headers;
        final InputStream stream;
        private final AutoCloseable closer;

        StreamReply(int code, URI finalUri, String contentType, long contentLength, String contentRange,
                    String location, Map<String, List<String>> headers, InputStream stream, AutoCloseable closer) {
            this.code = code;
            this.finalUri = finalUri;
            this.contentType = contentType == null ? "" : contentType;
            this.contentLength = contentLength;
            this.contentRange = contentRange == null ? "" : contentRange;
            this.location = location == null ? "" : location;
            this.headers = headers == null ? Collections.emptyMap() : headers;
            this.stream = stream;
            this.closer = closer;
        }

        String firstHeader(String name) {
            if (name == null) return "";
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name) && e.getValue() != null && !e.getValue().isEmpty()) {
                    return e.getValue().get(0);
                }
            }
            return "";
        }

        @Override public void close() {
            if (closer != null) {
                try { closer.close(); } catch (Exception ignored) {}
            }
        }
    }

    static final class BytesReply {
        final int code;
        final URI finalUri;
        final String contentType;
        final Map<String, List<String>> headers;
        final byte[] bytes;

        BytesReply(int code, URI finalUri, String contentType, Map<String, List<String>> headers, byte[] bytes) {
            this.code = code;
            this.finalUri = finalUri;
            this.contentType = contentType == null ? "" : contentType;
            this.headers = headers == null ? Collections.emptyMap() : headers;
            this.bytes = bytes == null ? new byte[0] : bytes;
        }

        String text() {
            return decodeBytes(bytes, contentType, null);
        }

        String text(String forcedCharset) {
            return decodeBytes(bytes, contentType, forcedCharset);
        }

        String firstHeader(String name) {
            if (name == null) return "";
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name) && e.getValue() != null && !e.getValue().isEmpty()) {
                    return e.getValue().get(0);
                }
            }
            return "";
        }
    }

    static OkHttpClient sharedHttpsClient() {
        if (httpsClient != null) return httpsClient;
        synchronized (TvBoxHttp.class) {
            if (httpsClient != null) return httpsClient;
            OkHttpClient.Builder b = new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(true)
                .connectTimeout(DEFAULT_CONNECT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(DEFAULT_READ_MS, TimeUnit.MILLISECONDS)
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .dns(IptvStore.safeIptvDns());
            LegacyTlsCompat.configure(b);
            httpsClient = b.build();
            return httpsClient;
        }
    }

    /** Call.Factory for Media3 playback that keeps OkHttp for HTTPS/API 24+ while routing
     *  TvBoxProxyServer loopback HTTP over direct Socket on Android 6.0 (API 23) where
     *  NetworkSecurityPolicy ignores per-domain network_security_config exemptions. */
    static Call.Factory playerCallFactory() {
        return LoopbackCallFactory.wrap(playerHttpClient(), port -> {
            int active = TvBoxProxyServer.shared().activePort();
            return active > 0 && port == active;
        });
    }

    /** OkHttpClient dedicated to Media3 playback:
     *  - Permits loopback strictly to TvBoxProxyServer's own active port (sharedHttpsClient's
     *    safeIptvDns blocks 127.0.0.1, which would block local /media/ and /proxy playback).
     *  - Enables redirect following while blocking external-to-loopback redirect SSRF.
     *  - Delegates all non-loopback hostnames to Fake-IP-aware safeIptvDns(). */
    static OkHttpClient playerHttpClient() {
        if (playerClient != null) return playerClient;
        synchronized (TvBoxHttp.class) {
            if (playerClient != null) return playerClient;
            okhttp3.Dns baseDns = IptvStore.safeIptvDns();
            okhttp3.Dns playerDns = hostname -> {
                if ("127.0.0.1".equals(hostname) || "localhost".equalsIgnoreCase(hostname)) {
                    return Collections.singletonList(InetAddress.getByName("127.0.0.1"));
                }
                return baseDns.lookup(hostname);
            };
            OkHttpClient.Builder pb = new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .connectTimeout(12_000, TimeUnit.MILLISECONDS)
                .readTimeout(30_000, TimeUnit.MILLISECONDS)
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .dns(playerDns)
                .addNetworkInterceptor(chain -> {
                    okhttp3.Request req = chain.request();
                    okhttp3.HttpUrl url = req.url();
                    String host = url.host().toLowerCase(Locale.ROOT);
                    if (isLoopbackHost(host)) {
                        int allowedPort = TvBoxProxyServer.shared().activePort();
                        if (allowedPort <= 0 || url.port() != allowedPort) {
                            throw new IOException("播放器禁止访问非本地代理回环端口");
                        }
                        String origHost = chain.call().request().url().host().toLowerCase(Locale.ROOT);
                        if (!isLoopbackHost(origHost)) {
                            throw new IOException("禁止外部重定向回本机代理");
                        }
                    }
                    return chain.proceed(req);
                });
            LegacyTlsCompat.configure(pb);
            playerClient = pb.build();
            return playerClient;
        }
    }

    static boolean isLoopbackHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String lower = host.toLowerCase(Locale.ROOT);
        return "localhost".equals(lower) || "127.0.0.1".equals(lower) || "::1".equals(lower)
            || "[::1]".equals(lower) || "0.0.0.0".equals(lower) || lower.endsWith(".localhost") || lower.startsWith("127.");
    }

    static URI validateUri(String raw, boolean allowLoopback) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 8192) return null;
        if (trimmed.indexOf('\r') >= 0 || trimmed.indexOf('\n') >= 0 || trimmed.indexOf('\0') >= 0) return null;
        trimmed = normalizeIdnUrl(trimmed);
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException e) {
            String escaped = escapeLooseUri(trimmed);
            try { uri = new URI(escaped); } catch (URISyntaxException ignored) { return null; }
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) return null;
        String host = uri.getHost();
        if (host == null || host.isEmpty()) return null;
        if (isLoopbackHost(host) && !allowLoopback) return null;
        int port = uri.getPort();
        if (port < -1 || port == 0 || port > 65535) return null;
        return uri;
    }

    /** Convert internationalized (e.g. Chinese) domain names like http://www.饭太硬.com/tv to ASCII Punycode. */
    static String normalizeIdnUrl(String url) {
        int sep = url.indexOf("://");
        if (sep <= 0) return url;
        int hostStart = sep + 3;
        int hostEnd = url.length();
        for (int i = hostStart; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c == '/' || c == '?' || c == '#') { hostEnd = i; break; }
        }
        String authority = url.substring(hostStart, hostEnd);
        boolean hasNonAscii = false;
        for (int i = 0; i < authority.length(); i++) {
            if (authority.charAt(i) > 0x7F) { hasNonAscii = true; break; }
        }
        if (!hasNonAscii) return url;
        String userInfo = "";
        int at = authority.indexOf('@');
        if (at >= 0) {
            userInfo = authority.substring(0, at + 1);
            authority = authority.substring(at + 1);
        }
        String host = authority;
        String portPart = "";
        int colon = authority.lastIndexOf(':');
        if (colon > 0 && !authority.startsWith("[")) {
            host = authority.substring(0, colon);
            portPart = authority.substring(colon);
        }
        try {
            String asciiHost = IDN.toASCII(host);
            return url.substring(0, hostStart) + userInfo + asciiHost + portPart + url.substring(hostEnd);
        } catch (Exception ignored) {
            return url;
        }
    }

    static String escapeLooseUri(String s) {
        if (s == null || s.isEmpty()) return "";
        int pathStart = 0;
        int sep = s.indexOf("://");
        if (sep > 0) {
            int slash = s.indexOf('/', sep + 3);
            pathStart = slash >= 0 ? slash : s.length();
        }
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ') out.append("%20");
            else if (c == '|') out.append("%7C");
            else if (c == '{') out.append("%7B");
            else if (c == '}') out.append("%7D");
            else if (c == '[' && i >= pathStart) out.append("%5B");
            else if (c == ']' && i >= pathStart) out.append("%5D");
            else if (c == '"') out.append("%22");
            else if (c == '<') out.append("%3C");
            else if (c == '>') out.append("%3E");
            else if (c == '^') out.append("%5E");
            else if (c == '`') out.append("%60");
            else if (c == '\\') out.append("%5C");
            else if (c > 0x7E) {
                byte[] utf8 = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                for (byte b : utf8) {
                    out.append(String.format(Locale.ROOT, "%%%02X", b & 0xFF));
                }
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    static URI resolveSafe(URI base, String ref, boolean allowLoopback) {
        if (base == null || ref == null) return null;
        String cleaned = ref.trim();
        if (cleaned.isEmpty()) return null;
        if (cleaned.startsWith("//")) {
            cleaned = (base.getScheme() == null ? "https" : base.getScheme()) + ":" + cleaned;
        }
        try {
            URI resolved = base.resolve(cleaned);
            return validateUri(resolved.toASCIIString(), allowLoopback);
        } catch (IllegalArgumentException e) {
            try {
                URI resolved = base.resolve(escapeLooseUri(cleaned));
                return validateUri(resolved.toASCIIString(), allowLoopback);
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
    }

    static BytesReply fetchBytes(String rawUrl, Options options, BooleanSupplier alive) throws IOException {
        Options opt = options == null ? new Options() : options;
        URI uri = validateUri(rawUrl, opt.allowLoopback);
        if (uri == null) throw new IOException("地址无效或不受支持");
        try (StreamReply reply = openStream(uri, opt, alive)) {
            byte[] data = readBounded(reply.stream, Math.max(1024, opt.maxBytes), alive);
            return new BytesReply(reply.code, reply.finalUri, reply.contentType, reply.headers, data);
        }
    }

    static String fetchText(String rawUrl, Map<String, String> headers, int timeoutMs) throws IOException {
        Options opt = new Options();
        opt.connectTimeoutMs = Math.min(timeoutMs, DEFAULT_CONNECT_MS);
        opt.readTimeoutMs = timeoutMs;
        if (headers != null) opt.headers.putAll(headers);
        BytesReply reply = fetchBytes(rawUrl, opt, () -> true);
        if (reply.code < 200 || reply.code >= 400) {
            throw new IOException("HTTP " + reply.code);
        }
        return reply.text();
    }

    /** Fetch bytes from a URL, automatically trying GitHub acceleration mirrors when the host is GitHub. */
    static BytesReply fetchBytesWithMirrors(String rawUrl, Options options, BooleanSupplier alive) throws IOException {
        Options opt = options == null ? new Options() : options;
        URI uri = validateUri(rawUrl, opt.allowLoopback);
        if (uri == null) throw new IOException("订阅或资源链接格式无效，仅支持 http / https");
        URI canonical = unwrapKnownGithubProxy(uri);
        List<URI> candidates = buildMirrorCandidates(canonical);
        boolean multi = candidates.size() > 1;
        Options tryOpt = opt;
        if (multi) {
            tryOpt = new Options();
            tryOpt.method = opt.method;
            tryOpt.headers.putAll(opt.headers);
            tryOpt.body = opt.body;
            tryOpt.contentType = opt.contentType;
            tryOpt.connectTimeoutMs = Math.min(opt.connectTimeoutMs, 4_500);
            tryOpt.readTimeoutMs = Math.min(opt.readTimeoutMs, 12_000);
            tryOpt.followRedirects = opt.followRedirects;
            tryOpt.allowLoopback = opt.allowLoopback;
            tryOpt.decodeGzip = opt.decodeGzip;
            tryOpt.maxBytes = opt.maxBytes;
        }
        IOException lastError = null;
        for (URI candidate : candidates) {
            if (alive != null && !alive.getAsBoolean()) throw new IOException("请求已取消");
            try {
                BytesReply reply = fetchBytes(candidate.toASCIIString(), tryOpt, alive);
                if (reply.code >= 200 && reply.code < 300 && reply.bytes.length > 0) {
                    if (multi) preferredGithubRoute = routeKeyFor(candidate);
                    return new BytesReply(reply.code, canonical, reply.contentType, reply.headers, reply.bytes);
                }
                lastError = new IOException("HTTP " + reply.code);
            } catch (IOException e) {
                lastError = e;
            }
        }
        throw lastError == null ? new IOException("网络请求失败") : lastError;
    }

    /** Unwrap stale third-party GitHub mirror prefixes (e.g. ghproxy.net, github.moeyy.xyz)
     *  back to canonical raw.githubusercontent.com / github.com so our healthy mirror ladder handles them. */
    static URI unwrapKnownGithubProxy(URI uri) {
        if (uri == null || uri.getHost() == null) return uri;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        boolean isWrapper = host.contains("ghproxy") || host.contains("gh-proxy") || host.equals("ghfast.top")
            || host.equals("github.moeyy.xyz") || host.equals("ghp.ci") || host.equals("gh.ddlc.top")
            || host.equals("raw.gitmirror.com") || host.equals("gh.con.sh");
        if (!isWrapper) return uri;
        String rawPath = uri.getRawPath();
        if (rawPath == null || rawPath.length() < 10) return uri;
        String trimmed = rawPath.startsWith("/") ? rawPath.substring(1) : rawPath;
        String target = null;
        if (trimmed.startsWith("https://raw.githubusercontent.com/") || trimmed.startsWith("https://github.com/")
                || trimmed.startsWith("https://gist.githubusercontent.com/")) {
            target = trimmed;
        } else if (trimmed.startsWith("http://raw.githubusercontent.com/") || trimmed.startsWith("http://github.com/")) {
            target = "https://" + trimmed.substring(7);
        } else if (trimmed.startsWith("raw.githubusercontent.com/") || trimmed.startsWith("github.com/")) {
            target = "https://" + trimmed;
        }
        if (target == null) return uri;
        // Collapse accidental double slashes in path after host
        int sep = target.indexOf("://");
        int slash = target.indexOf('/', sep + 3);
        if (slash > 0) {
            target = target.substring(0, slash) + target.substring(slash).replaceAll("/{2,}", "/");
        }
        if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
            target = target + "?" + uri.getRawQuery();
        }
        URI parsed = validateUri(target, false);
        return parsed != null ? parsed : uri;
    }

    static List<URI> buildMirrorCandidates(URI uri) {
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!"raw.githubusercontent.com".equals(host) && !"github.com".equals(host) && !"gist.githubusercontent.com".equals(host)) {
            return Collections.singletonList(uri);
        }
        List<URI> list = new ArrayList<>();
        String raw = uri.toASCIIString();
        // Put live-verified fast proxy hosts first, then jsDelivr (cdn + fastly), then direct
        for (String proxy : UpdatePolicy.PROXY_HOSTS) {
            URI proxied = validateUri("https://" + proxy + "/" + raw, false);
            if (proxied != null) list.add(proxied);
        }
        if ("raw.githubusercontent.com".equals(host)) {
            for (String jsdHost : new String[]{"cdn.jsdelivr.net", "fastly.jsdelivr.net"}) {
                String jsd = toJsDelivr(uri, jsdHost);
                if (jsd != null) {
                    URI j = validateUri(jsd, false);
                    if (j != null) list.add(j);
                }
            }
        }
        list.add(uri);
        String pref = preferredGithubRoute;
        if (pref != null && !pref.isEmpty()) {
            list.sort((a, b) -> {
                boolean ap = pref.equals(routeKeyFor(a));
                boolean bp = pref.equals(routeKeyFor(b));
                return Boolean.compare(bp, ap);
            });
        }
        return list;
    }

    private static String routeKeyFor(URI uri) {
        return uri == null || uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
    }

    private static String toJsDelivr(URI rawGh, String jsdHost) {
        String path = rawGh.getRawPath();
        if (path == null) return null;
        String[] parts = path.split("/");
        // /owner/repo/branch/rest...
        if (parts.length < 5) return null;
        String owner = parts[1], repo = parts[2], branch = parts[3];
        if (owner.isEmpty() || repo.isEmpty() || branch.isEmpty()) return null;
        if ("refs".equals(branch) && parts.length >= 7 && "heads".equals(parts[4])) {
            branch = parts[5];
            StringBuilder rest = new StringBuilder();
            for (int i = 6; i < parts.length; i++) rest.append('/').append(parts[i]);
            return "https://" + jsdHost + "/gh/" + owner + "/" + repo + "@" + branch + rest;
        }
        StringBuilder rest = new StringBuilder();
        for (int i = 4; i < parts.length; i++) rest.append('/').append(parts[i]);
        return "https://" + jsdHost + "/gh/" + owner + "/" + repo + "@" + branch + rest;
    }

    static StreamReply openStream(URI initialUri, Options options, BooleanSupplier alive) throws IOException {
        Options opt = options == null ? new Options() : options;
        int connectMs = Math.max(1000, opt.connectTimeoutMs);
        int readMs = Math.max(1000, opt.readTimeoutMs);
        URI current = initialUri;
        String method = sanitizeMethod(opt.method);
        byte[] body = opt.body;
        int redirects = 0;
        boolean currentAllowLoopback = opt.allowLoopback;

        while (true) {
            if (alive != null && !alive.getAsBoolean()) throw new IOException("请求已取消");
            URI valid = validateUri(current == null ? "" : current.toASCIIString(), currentAllowLoopback);
            if (valid == null) throw new IOException("地址无效或被安全策略拦截");
            current = valid;
            // Once a request reaches a non-loopback host, never allow a subsequent redirect back to loopback.
            if (!isLoopbackHost(current.getHost())) {
                currentAllowLoopback = false;
            }

            StreamReply raw = "https".equalsIgnoreCase(current.getScheme())
                ? openHttps(current, method, opt, body, connectMs, readMs)
                : openPlainHttp(current, method, opt, body, connectMs, readMs);

            int code = raw.code;
            if (opt.followRedirects && (code == 301 || code == 302 || code == 303 || code == 307 || code == 308)) {
                String loc = raw.location;
                raw.close();
                if (loc.isEmpty() || ++redirects > MAX_REDIRECTS) {
                    throw new IOException("重定向次数过多");
                }
                URI next = resolveSafe(current, loc, currentAllowLoopback);
                if (next == null) throw new IOException("重定向地址无效");
                // Strip sensitive Authorization header across origins (prevents credential leaks and
                // avoids S3/OSS/AliyunDrive 400 InvalidArgument on Alist 302 presigned redirects).
                if (!isSameOrigin(current, next) && findHeaderIgnoreCase(opt.headers, "Authorization") != null) {
                    Options stripped = new Options();
                    stripped.method = opt.method;
                    stripped.body = opt.body;
                    stripped.contentType = opt.contentType;
                    stripped.connectTimeoutMs = opt.connectTimeoutMs;
                    stripped.readTimeoutMs = opt.readTimeoutMs;
                    stripped.followRedirects = opt.followRedirects;
                    stripped.allowLoopback = opt.allowLoopback;
                    stripped.decodeGzip = opt.decodeGzip;
                    stripped.maxBytes = opt.maxBytes;
                    for (Map.Entry<String, String> he : opt.headers.entrySet()) {
                        if (he.getKey() != null && !"authorization".equalsIgnoreCase(he.getKey())) {
                            stripped.headers.put(he.getKey(), he.getValue());
                        }
                    }
                    opt = stripped;
                }
                if (code == 303 || ((code == 301 || code == 302) && "POST".equals(method))) {
                    method = "GET";
                    body = null;
                }
                current = next;
                continue;
            }
            return raw;
        }
    }

    private static boolean isSameOrigin(URI a, URI b) {
        if (a == null || b == null) return false;
        String sa = a.getScheme() == null ? "" : a.getScheme().toLowerCase(Locale.ROOT);
        String sb = b.getScheme() == null ? "" : b.getScheme().toLowerCase(Locale.ROOT);
        if (!sa.equals(sb)) return false;
        String ha = a.getHost() == null ? "" : a.getHost().toLowerCase(Locale.ROOT);
        String hb = b.getHost() == null ? "" : b.getHost().toLowerCase(Locale.ROOT);
        if (!ha.equals(hb)) return false;
        int pa = a.getPort() > 0 ? a.getPort() : ("https".equals(sa) ? 443 : 80);
        int pb = b.getPort() > 0 ? b.getPort() : ("https".equals(sb) ? 443 : 80);
        return pa == pb;
    }

    private static StreamReply openHttps(URI uri, String method, Options opt, byte[] body, int connectMs, int readMs) throws IOException {
        OkHttpClient client = sharedHttpsClient().newBuilder()
            .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
            .readTimeout(readMs, TimeUnit.MILLISECONDS)
            .build();
        Request.Builder rb = new Request.Builder().url(uri.toASCIIString());
        boolean hasUa = false;
        boolean hasAcceptEncoding = false;
        for (Map.Entry<String, String> e : opt.headers.entrySet()) {
            String k = cleanHeaderName(e.getKey());
            String v = cleanHeaderValue(e.getValue());
            if (k.isEmpty()) continue;
            if ("user-agent".equalsIgnoreCase(k)) hasUa = true;
            if ("accept-encoding".equalsIgnoreCase(k)) hasAcceptEncoding = true;
            rb.header(k, v);
        }
        if (!hasUa) rb.header("User-Agent", CONFIG_UA);
        if (!opt.decodeGzip && !hasAcceptEncoding) rb.header("Accept-Encoding", "identity");

        if ("HEAD".equals(method)) {
            rb.head();
        } else if ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method)
                || "PROPFIND".equals(method) || "MKCOL".equals(method)) {
            byte[] payload = body == null ? new byte[0] : body;
            String ct = opt.contentType != null && !opt.contentType.isEmpty()
                ? opt.contentType
                : findHeaderIgnoreCase(opt.headers, "Content-Type");
            MediaType mt = (ct == null || ct.isEmpty())
                ? (payload.length == 0 ? null : MediaType.parse("application/x-www-form-urlencoded; charset=utf-8"))
                : MediaType.parse(ct);
            rb.method(method, RequestBody.create(payload, mt));
        } else if ("DELETE".equals(method)) {
            rb.delete();
        } else {
            rb.get();
        }

        Request request = rb.build();
        IOException lastTlsErr = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            Call call = client.newCall(request);
            try {
                Response resp = call.execute();
                ResponseBody rbBody = resp.body();
                InputStream in = rbBody == null ? new ByteArrayInputStream(new byte[0]) : rbBody.byteStream();
                String ct = resp.header("Content-Type", "");
                long len = rbBody == null ? -1L : rbBody.contentLength();
                String range = resp.header("Content-Range", "");
                String loc = resp.header("Location", "");
                Map<String, List<String>> hdrs = resp.headers().toMultimap();
                return new StreamReply(resp.code(), uri, ct, len, range, loc, hdrs, in, resp);
            } catch (IOException err) {
                lastTlsErr = err;
                boolean retryable = attempt < 2 && ("GET".equals(method) || "HEAD".equals(method))
                    && isTransientTlsReset(err);
                if (!retryable) throw err;
            }
        }
        throw lastTlsErr;
    }

    private static boolean isTransientTlsReset(IOException err) {
        if (err instanceof javax.net.ssl.SSLHandshakeException || err instanceof EOFException) return true;
        String msg = err.getMessage();
        if (msg == null) return false;
        String lower = msg.toLowerCase(Locale.ROOT);
        return lower.contains("connection reset") || lower.contains("unexpected end of stream")
            || lower.contains("software caused connection abort") || lower.contains("broken pipe");
    }

    private static StreamReply openPlainHttp(URI uri, String method, Options opt, byte[] body, int connectMs, int readMs) throws IOException {
        String host = uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : 80;
        List<InetAddress> addrs;
        if (opt.allowLoopback && ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host))) {
            addrs = Collections.singletonList(InetAddress.getByName("127.0.0.1"));
        } else {
            addrs = IptvStore.safeIptvDns().lookup(host);
        }
        if (addrs == null || addrs.isEmpty()) throw new IOException("无法解析域名：" + host);

        Socket socket = null;
        IOException connectErr = null;
        for (InetAddress addr : addrs) {
            Socket candidate = new Socket(Proxy.NO_PROXY);
            try {
                candidate.connect(new InetSocketAddress(addr, port), connectMs);
                candidate.setSoTimeout(readMs);
                socket = candidate;
                break;
            } catch (IOException e) {
                connectErr = e;
                try { candidate.close(); } catch (IOException ignored) {}
            }
        }
        if (socket == null) throw connectErr != null ? connectErr : new IOException("连接失败：" + host);

        try {
            String path = uri.getRawPath();
            if (path == null || path.isEmpty()) path = "/";
            if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) path += "?" + uri.getRawQuery();
            String hostHeader = host;
            if (hostHeader.indexOf(':') >= 0 && !hostHeader.startsWith("[")) hostHeader = "[" + hostHeader + "]";
            if (port != 80) hostHeader += ":" + port;

            StringBuilder req = new StringBuilder(512);
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(hostHeader).append("\r\n");
            req.append("Connection: close\r\n");
            boolean hasUa = false, hasAcceptEncoding = false, hasContentType = false;
            for (Map.Entry<String, String> e : opt.headers.entrySet()) {
                String k = cleanHeaderName(e.getKey());
                String v = cleanHeaderValue(e.getValue());
                if (k.isEmpty() || "host".equalsIgnoreCase(k) || "connection".equalsIgnoreCase(k) || "content-length".equalsIgnoreCase(k)) continue;
                if ("user-agent".equalsIgnoreCase(k)) hasUa = true;
                if ("accept-encoding".equalsIgnoreCase(k)) hasAcceptEncoding = true;
                if ("content-type".equalsIgnoreCase(k)) hasContentType = true;
                req.append(k).append(": ").append(v).append("\r\n");
            }
            if (!hasUa) req.append("User-Agent: ").append(CONFIG_UA).append("\r\n");
            if (!hasAcceptEncoding) {
                req.append("Accept-Encoding: ").append(opt.decodeGzip ? "gzip" : "identity").append("\r\n");
            }
            byte[] payload = ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method))
                ? (body == null ? new byte[0] : body)
                : null;
            if (payload != null) {
                if (!hasContentType) {
                    String ct = (opt.contentType != null && !opt.contentType.isEmpty())
                        ? opt.contentType
                        : "application/x-www-form-urlencoded; charset=utf-8";
                    req.append("Content-Type: ").append(cleanHeaderValue(ct)).append("\r\n");
                }
                req.append("Content-Length: ").append(payload.length).append("\r\n");
            }
            req.append("\r\n");

            OutputStream out = socket.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (payload != null && payload.length > 0) out.write(payload);
            out.flush();

            BufferedInputStream in = new BufferedInputStream(socket.getInputStream(), 16 * 1024);
            String statusLine = readHeaderLine(in);
            if (statusLine == null || !statusLine.startsWith("HTTP/")) {
                throw new IOException("HTTP 响应格式无效");
            }
            String[] parts = statusLine.split("\\s+");
            int code = parts.length >= 2 ? parseIntSafe(parts[1], 0) : 0;
            if (code <= 0) throw new IOException("HTTP 状态码无效");

            Map<String, List<String>> hdrs = new LinkedHashMap<>();
            String contentType = "", contentRange = "", location = "", transferEncoding = "", contentEncoding = "";
            long contentLength = -1L;
            int headerBytes = statusLine.length();
            while (true) {
                String line = readHeaderLine(in);
                if (line == null || line.isEmpty()) break;
                headerBytes += line.length();
                if (headerBytes > MAX_HEADER_BYTES) throw new IOException("HTTP 响应头过大");
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String k = line.substring(0, colon).trim();
                String v = line.substring(colon + 1).trim();
                hdrs.computeIfAbsent(k, ignored -> new ArrayList<>()).add(v);
                if ("content-type".equalsIgnoreCase(k)) contentType = v;
                else if ("content-range".equalsIgnoreCase(k)) contentRange = v;
                else if ("location".equalsIgnoreCase(k)) location = v;
                else if ("transfer-encoding".equalsIgnoreCase(k)) transferEncoding = v;
                else if ("content-encoding".equalsIgnoreCase(k)) contentEncoding = v;
                else if ("content-length".equalsIgnoreCase(k)) contentLength = parseLongSafe(v, -1L);
            }

            InputStream bodyStream;
            if ("HEAD".equals(method) || code == 204 || code == 304) {
                bodyStream = new ByteArrayInputStream(new byte[0]);
            } else if (transferEncoding.toLowerCase(Locale.ROOT).contains("chunked")) {
                bodyStream = new ChunkedInputStream(in);
                contentLength = -1L;
            } else if (contentLength >= 0) {
                bodyStream = new FixedLengthInputStream(in, contentLength);
            } else {
                bodyStream = in;
            }

            if (opt.decodeGzip && contentEncoding.toLowerCase(Locale.ROOT).contains("gzip") && !"HEAD".equals(method) && code != 204 && code != 304) {
                bodyStream = new GZIPInputStream(bodyStream);
                contentLength = -1L;
            }

            final Socket closerSocket = socket;
            return new StreamReply(code, uri, contentType, contentLength, contentRange, location, hdrs, bodyStream, closerSocket);
        } catch (IOException e) {
            try { socket.close(); } catch (IOException ignored) {}
            throw e;
        }
    }

    static byte[] readBounded(InputStream in, int maxBytes, BooleanSupplier alive) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[16 * 1024];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            if (alive != null && !alive.getAsBoolean()) throw new IOException("请求已取消");
            total += n;
            if (total > maxBytes) throw new IOException("响应体超过大小上限");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    static String decodeBytes(byte[] data, String contentType, String forcedCharset) {
        if (data == null || data.length == 0) return "";
        if (forcedCharset != null && !forcedCharset.isEmpty()) {
            try { return new String(data, Charset.forName(forcedCharset)); } catch (Exception ignored) {}
        }
        if (contentType != null) {
            Matcher m = CHARSET_PATTERN.matcher(contentType);
            if (m.find()) {
                try { return new String(data, Charset.forName(m.group(1))); } catch (Exception ignored) {}
            }
        }
        // Check BOM
        if (data.length >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF) {
            return new String(data, 3, data.length - 3, StandardCharsets.UTF_8);
        }
        String utf8 = new String(data, StandardCharsets.UTF_8);
        // Quick meta charset sniff for GBK/GB18030 HTML pages
        String head = utf8.length() > 1536 ? utf8.substring(0, 1536) : utf8;
        if (head.toLowerCase(Locale.ROOT).contains("charset=gb") || head.toLowerCase(Locale.ROOT).contains("charset=\"gb") || head.toLowerCase(Locale.ROOT).contains("charset='gb")) {
            try { return new String(data, Charset.forName("GB18030")); } catch (Exception ignored) {}
        }
        return utf8;
    }

    private static String sanitizeMethod(String m) {
        if (m == null) return "GET";
        String up = m.trim().toUpperCase(Locale.ROOT);
        switch (up) {
            case "GET": case "POST": case "HEAD": case "PUT": case "DELETE": case "PATCH":
            case "PROPFIND": case "MKCOL":
                return up;
            default:
                return "GET";
        }
    }

    private static String cleanHeaderName(String name) {
        if (name == null) return "";
        String s = name.trim();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c >= 0x7F || c == ':') return "";
        }
        return s;
    }

    private static String cleanHeaderValue(String value) {
        if (value == null) return "";
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0') continue;
            sb.append(c);
        }
        return sb.toString().trim();
    }

    private static String findHeaderIgnoreCase(Map<String, String> headers, String target) {
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(target)) return e.getValue();
        }
        return null;
    }

    private static String readHeaderLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
            if (buf.size() > 16 * 1024) throw new IOException("HTTP 头单行过长");
        }
        if (b == -1 && buf.size() == 0) return null;
        return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static int parseIntSafe(String s, int fallback) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return fallback; }
    }

    private static long parseLongSafe(String s, long fallback) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return fallback; }
    }

    private static final class FixedLengthInputStream extends InputStream {
        private final InputStream delegate;
        private long remaining;
        FixedLengthInputStream(InputStream delegate, long length) { this.delegate = delegate; this.remaining = length; }
        @Override public int read() throws IOException {
            if (remaining <= 0) return -1;
            int b = delegate.read();
            if (b >= 0) remaining--;
            return b;
        }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) return -1;
            int toRead = (int) Math.min(len, remaining);
            int n = delegate.read(b, off, toRead);
            if (n > 0) remaining -= n;
            return n;
        }
    }

    private static final class ChunkedInputStream extends InputStream {
        private final InputStream in;
        private long chunkRemaining = 0;
        private boolean eof = false;
        private boolean first = true;

        ChunkedInputStream(InputStream in) { this.in = in; }

        private boolean nextChunk() throws IOException {
            if (eof) return false;
            if (!first) {
                // Consume CRLF after previous chunk
                readHeaderLine(in);
            }
            first = false;
            String line = readHeaderLine(in);
            if (line == null) { eof = true; return false; }
            int semi = line.indexOf(';');
            String hex = (semi >= 0 ? line.substring(0, semi) : line).trim();
            if (hex.isEmpty()) { eof = true; return false; }
            long size;
            try { size = Long.parseLong(hex, 16); }
            catch (NumberFormatException e) { throw new IOException("HTTP chunk 长度无效"); }
            if (size <= 0) {
                eof = true;
                return false;
            }
            chunkRemaining = size;
            return true;
        }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n <= 0 ? -1 : (one[0] & 0xFF);
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (eof) return -1;
            if (chunkRemaining <= 0 && !nextChunk()) return -1;
            int toRead = (int) Math.min(len, chunkRemaining);
            int n = in.read(b, off, toRead);
            if (n < 0) throw new EOFException("HTTP chunk 提前结束");
            chunkRemaining -= n;
            return n;
        }
    }
}
