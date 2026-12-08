package io.github.jackotom.hongguo.android;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Dedicated HTTP/HTTPS client for IPTV subscriptions and live streams.
 *  - Uses OkHttp for https:// (TLS 1.3 / ALPN / certificate verification).
 *  - Uses direct TCP HTTP/1.1 Socket for http:// so arbitrary IPTV / IPv6 / LAN udpxy
 *    streams work without loosening AndroidManifest's usesCleartextTraffic="false" policy.
 *  - Still enforces IptvParser.validateStreamUri() + safeIptvDns() loopback SSRF blocking. */
final class IptvHttp {
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 15_000;
    private static final int MAX_REDIRECTS = 6;
    private static final int MAX_HEADER_BYTES = 32 * 1024;
    private static volatile OkHttpClient httpsClient;

    private IptvHttp() {}

    static final class Reply implements AutoCloseable {
        final int code;
        final URI finalUri;
        final String contentType;
        final long contentLength;
        final String contentRange;
        final InputStream stream;
        private final AutoCloseable closer;

        Reply(int code, URI finalUri, String contentType, long contentLength, String contentRange,
              InputStream stream, AutoCloseable closer) {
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

    private static OkHttpClient httpsClient() {
        if (httpsClient != null) return httpsClient;
        synchronized (IptvHttp.class) {
            if (httpsClient != null) return httpsClient;
            OkHttpClient.Builder b = new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(true)
                .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .dns(IptvStore.safeIptvDns());
            LegacyTlsCompat.configure(b);
            httpsClient = b.build();
            return httpsClient;
        }
    }

    static Reply open(URI initialUri, String userAgent, String referer, String rangeHeader,
                      boolean head, BooleanSupplier alive) throws IOException {
        return open(initialUri, userAgent, referer, rangeHeader, head, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, alive);
    }

    static Reply open(URI initialUri, String userAgent, String referer, String rangeHeader,
                      boolean head, int connectTimeoutMs, int readTimeoutMs, BooleanSupplier alive) throws IOException {
        return open(initialUri, userAgent, referer, null, rangeHeader, head, connectTimeoutMs, readTimeoutMs, 0L, false, alive);
    }

    static Reply open(URI initialUri, String userAgent, String referer, Map<String, String> extraHeaders,
                      String rangeHeader, boolean head, int connectTimeoutMs, int readTimeoutMs,
                      BooleanSupplier alive) throws IOException {
        return open(initialUri, userAgent, referer, extraHeaders, rangeHeader, head, connectTimeoutMs, readTimeoutMs, 0L, false, alive);
    }

    static Reply open(URI initialUri, String userAgent, String referer, String rangeHeader,
                      boolean head, int connectTimeoutMs, int readTimeoutMs, long deadlineNanos,
                      BooleanSupplier alive) throws IOException {
        return open(initialUri, userAgent, referer, null, rangeHeader, head, connectTimeoutMs, readTimeoutMs,
            deadlineNanos, false, alive);
    }

    static Reply open(URI initialUri, String userAgent, String referer, String rangeHeader,
                      boolean head, int connectTimeoutMs, int readTimeoutMs, long deadlineNanos,
                      boolean allowCompression, BooleanSupplier alive) throws IOException {
        return open(initialUri, userAgent, referer, null, rangeHeader, head, connectTimeoutMs, readTimeoutMs,
            deadlineNanos, allowCompression, alive);
    }

    static Reply open(URI initialUri, String userAgent, String referer, Map<String, String> extraHeaders,
                      String rangeHeader, boolean head, int connectTimeoutMs, int readTimeoutMs, long deadlineNanos,
                      boolean allowCompression, BooleanSupplier alive) throws IOException {
        int safeConnect = Math.max(800, connectTimeoutMs);
        int safeRead = Math.max(800, readTimeoutMs);
        URI current = initialUri;
        int redirects = 0;
        while (true) {
            if (alive != null && !alive.getAsBoolean()) throw new IOException("直播请求已取消");
            int hopConnect = safeConnect;
            int hopRead = safeRead;
            int callBudgetMs = 0;
            if (deadlineNanos > 0L) {
                long remMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                if (remMs <= 80L) throw new java.net.SocketTimeoutException("timed out");
                callBudgetMs = (int) Math.min(Integer.MAX_VALUE, remMs);
                hopConnect = (int) Math.max(500, Math.min(safeConnect, remMs));
                hopRead = (int) Math.max(500, Math.min(safeRead, remMs));
            }
            URI valid = IptvParser.validateStreamUri(current == null ? "" : current.toASCIIString());
            if (valid == null) throw new IOException("直播地址无效或被安全策略拦截");
            current = valid;

            RawReply raw = "https".equalsIgnoreCase(current.getScheme())
                ? openHttps(current, userAgent, referer, extraHeaders, rangeHeader, head, hopConnect, hopRead, callBudgetMs, allowCompression)
                : openPlainHttp(current, userAgent, referer, extraHeaders, rangeHeader, head, hopConnect, hopRead, deadlineNanos);

            int code = raw.code;
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = raw.location;
                raw.close();
                if (location == null || location.isEmpty() || ++redirects > MAX_REDIRECTS) {
                    throw new IOException("直播源重定向过多");
                }
                URI next = IptvMediaProxy.resolveSafe(current, location);
                if (next == null) throw new IOException("直播源重定向地址无效");
                current = next;
                continue;
            }
            return new Reply(raw.code, current, raw.contentType, raw.contentLength, raw.contentRange, raw.stream, raw.closer);
        }
    }

    private static final class RawReply implements AutoCloseable {
        final int code;
        final String location, contentType, contentRange;
        final long contentLength;
        final InputStream stream;
        final AutoCloseable closer;

        RawReply(int code, String location, String contentType, long contentLength, String contentRange,
                 InputStream stream, AutoCloseable closer) {
            this.code = code;
            this.location = location;
            this.contentType = contentType;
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

    private static RawReply openHttps(URI uri, String ua, String referer, Map<String, String> extraHeaders,
                                      String range, boolean head,
                                      int connectTimeoutMs, int readTimeoutMs, int callTimeoutMs,
                                      boolean allowCompression) throws IOException {
        Request.Builder req = new Request.Builder()
            .url(uri.toASCIIString())
            .header("User-Agent", ua);
        // Keep identity encoding for media proxies / range requests; let OkHttp transparently
        // negotiate gzip for text playlist/JSON subscriptions (up to ~8x smaller transfers).
        if (!allowCompression || head || (range != null && !range.isEmpty())) {
            req.header("Accept-Encoding", "identity");
        }
        if (referer != null && !referer.isEmpty()) req.header("Referer", referer);
        if (extraHeaders != null && !extraHeaders.isEmpty()) {
            for (Map.Entry<String, String> h : extraHeaders.entrySet()) {
                String k = IptvDrmHelper.sanitizeHeaderName(h.getKey());
                String v = IptvDrmHelper.sanitizeHeaderValue(h.getValue());
                if (!k.isEmpty() && !v.isEmpty()) req.header(k, v);
            }
        }
        if (range != null && !range.isEmpty()) req.header("Range", range);
        if (head) req.head();
        OkHttpClient client = (connectTimeoutMs == CONNECT_TIMEOUT_MS && readTimeoutMs == READ_TIMEOUT_MS && callTimeoutMs <= 0)
            ? httpsClient()
            : httpsClient().newBuilder()
                .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(callTimeoutMs > 0 ? callTimeoutMs : 0, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(callTimeoutMs <= 0)
                .build();
        Call call = client.newCall(req.build());
        Response resp = call.execute();
        ResponseBody body = resp.body();
        return new RawReply(
            resp.code(),
            resp.header("Location"),
            resp.header("Content-Type", ""),
            body == null ? -1L : body.contentLength(),
            resp.header("Content-Range"),
            body == null ? null : body.byteStream(),
            () -> { call.cancel(); resp.close(); }
        );
    }

    private static RawReply openPlainHttp(URI uri, String ua, String referer, Map<String, String> extraHeaders,
                                          String range, boolean head,
                                          int connectTimeoutMs, int readTimeoutMs, long deadlineNanos) throws IOException {
        String rawHost = uri.getHost();
        if (rawHost == null || rawHost.isEmpty()) throw new IOException("主机地址为空");
        String lookupHost = rawHost.startsWith("[") && rawHost.endsWith("]")
            ? rawHost.substring(1, rawHost.length() - 1) : rawHost;
        List<InetAddress> addrs = IptvStore.safeIptvDns().lookup(lookupHost);
        int port = uri.getPort() > 0 ? uri.getPort() : 80;

        Socket socket = null;
        IOException lastConnect = null;
        int maxAddrs = deadlineNanos > 0L ? Math.min(2, addrs.size()) : addrs.size();
        for (int i = 0; i < maxAddrs; i++) {
            InetAddress addr = addrs.get(i);
            int addrConnectMs = connectTimeoutMs;
            int addrReadMs = readTimeoutMs;
            if (deadlineNanos > 0L) {
                long remMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                if (remMs <= 80L) throw new java.net.SocketTimeoutException("timed out");
                addrConnectMs = (int) Math.max(400, Math.min(connectTimeoutMs, remMs));
                addrReadMs = (int) Math.max(400, Math.min(readTimeoutMs, remMs));
            }
            Socket candidate = new Socket(Proxy.NO_PROXY);
            try {
                candidate.setTcpNoDelay(true);
                candidate.connect(new InetSocketAddress(addr, port), addrConnectMs);
                candidate.setSoTimeout(addrReadMs);
                socket = candidate;
                break;
            } catch (IOException error) {
                lastConnect = error;
                try { candidate.close(); } catch (IOException ignored) {}
            }
        }
        if (socket == null) {
            throw lastConnect != null ? lastConnect : new IOException("无法连接直播服务器");
        }

        final Socket connected = socket;
        boolean handedOff = false;
        try {
            String path = uri.getRawPath();
            if (path == null || path.isEmpty()) path = "/";
            String query = uri.getRawQuery();
            String target = query == null || query.isEmpty() ? path : path + "?" + query;
            String hostHeader = (rawHost.contains(":") && !rawHost.startsWith("[")) ? ("[" + rawHost + "]") : rawHost;
            if (port != 80) hostHeader = hostHeader + ":" + port;

            StringBuilder req = new StringBuilder(256);
            req.append(head ? "HEAD " : "GET ").append(target).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(hostHeader).append("\r\n");
            req.append("User-Agent: ").append(ua).append("\r\n");
            req.append("Accept: */*\r\n");
            req.append("Accept-Encoding: identity\r\n");
            if (referer != null && !referer.isEmpty()) req.append("Referer: ").append(referer).append("\r\n");
            if (extraHeaders != null && !extraHeaders.isEmpty()) {
                for (Map.Entry<String, String> h : extraHeaders.entrySet()) {
                    String k = IptvDrmHelper.sanitizeHeaderName(h.getKey());
                    String v = IptvDrmHelper.sanitizeHeaderValue(h.getValue());
                    if (!k.isEmpty() && !v.isEmpty()) req.append(k).append(": ").append(v).append("\r\n");
                }
            }
            if (range != null && !range.isEmpty()) req.append("Range: ").append(range).append("\r\n");
            req.append("Connection: close\r\n\r\n");

            OutputStream out = connected.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.flush();

            BufferedInputStream in = new BufferedInputStream(connected.getInputStream(), 16384);
            String statusLine = readHeaderLine(in);
            if (statusLine == null || !statusLine.startsWith("HTTP/")) {
                throw new IOException("直播服务器响应无效");
            }
            int code = parseStatusCode(statusLine);
            Map<String, String> headers = new LinkedHashMap<>();
            int headerBytes = statusLine.length();
            String line;
            while ((line = readHeaderLine(in)) != null && !line.isEmpty()) {
                headerBytes += line.length();
                if (headerBytes > MAX_HEADER_BYTES) throw new IOException("响应头过大");
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String k = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String v = line.substring(colon + 1).trim();
                    headers.put(k, v);
                }
            }

            String location = headers.get("location");
            String contentType = headers.getOrDefault("content-type", "");
            String contentRange = headers.get("content-range");
            String te = headers.getOrDefault("transfer-encoding", "").toLowerCase(Locale.ROOT);
            long contentLength = -1L;
            String clRaw = headers.get("content-length");
            if (clRaw != null) {
                try { contentLength = Long.parseLong(clRaw.trim()); } catch (NumberFormatException ignored) {}
            }

            InputStream bodyStream;
            if (head || code == 204 || code == 304) {
                bodyStream = null;
            } else if (te.contains("chunked")) {
                bodyStream = new ChunkedInputStream(in);
                contentLength = -1L;
            } else if (contentLength >= 0) {
                bodyStream = new FixedLengthInputStream(in, contentLength);
            } else {
                bodyStream = in;
            }

            handedOff = true;
            return new RawReply(code, location, contentType, contentLength, contentRange, bodyStream, () -> {
                try { connected.close(); } catch (IOException ignored) {}
            });
        } finally {
            if (!handedOff) {
                try { connected.close(); } catch (IOException ignored) {}
            }
        }
    }

    private static String readHeaderLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') {
                buf.write(b);
                if (buf.size() > 8192) throw new IOException("响应头行过长");
            }
        }
        if (b == -1 && buf.size() == 0) return null;
        return buf.toString(StandardCharsets.ISO_8859_1.name());
    }

    private static int parseStatusCode(String statusLine) throws IOException {
        int sp1 = statusLine.indexOf(' ');
        if (sp1 < 0) throw new IOException("HTTP 状态行无效");
        int start = sp1 + 1;
        while (start < statusLine.length() && statusLine.charAt(start) == ' ') start++;
        int sp2 = statusLine.indexOf(' ', start);
        String codeStr = sp2 < 0 ? statusLine.substring(start) : statusLine.substring(start, sp2);
        try {
            return Integer.parseInt(codeStr.trim());
        } catch (NumberFormatException error) {
            throw new IOException("HTTP 状态码无效", error);
        }
    }

    private static final class FixedLengthInputStream extends InputStream {
        private final InputStream in;
        private long remaining;

        FixedLengthInputStream(InputStream in, long length) {
            this.in = in;
            this.remaining = length;
        }

        @Override public int read() throws IOException {
            if (remaining <= 0) return -1;
            int v = in.read();
            if (v >= 0) remaining--;
            return v;
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) return -1;
            int n = in.read(b, off, (int) Math.min(len, remaining));
            if (n > 0) remaining -= n;
            return n;
        }
    }

    private static final class ChunkedInputStream extends InputStream {
        private final InputStream in;
        private long chunkRemaining = -1;
        private boolean eof;

        ChunkedInputStream(InputStream in) {
            this.in = in;
        }

        private boolean nextChunk() throws IOException {
            if (chunkRemaining == 0) {
                // Consume trailing CRLF after previous chunk payload
                readHeaderLine(in);
            }
            String sizeLine = readHeaderLine(in);
            if (sizeLine == null) { eof = true; return false; }
            int semi = sizeLine.indexOf(';');
            String hex = (semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim();
            try {
                chunkRemaining = Long.parseLong(hex, 16);
            } catch (NumberFormatException error) {
                throw new IOException("分块大小无效");
            }
            if (chunkRemaining == 0) {
                eof = true;
                return false;
            }
            return true;
        }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : (one[0] & 255);
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (eof) return -1;
            if (chunkRemaining <= 0 && !nextChunk()) return -1;
            int n = in.read(b, off, (int) Math.min(len, chunkRemaining));
            if (n < 0) throw new EOFException("分块流提前结束");
            chunkRemaining -= n;
            return n;
        }
    }
}
