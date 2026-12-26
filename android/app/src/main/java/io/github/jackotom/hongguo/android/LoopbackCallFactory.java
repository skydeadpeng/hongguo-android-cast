package io.github.jackotom.hongguo.android;

import android.annotation.TargetApi;
import android.os.Build;
import android.security.NetworkSecurityPolicy;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProtocolException;
import java.net.Proxy;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.Okio;
import okio.Timeout;

/**
 * {@link Call.Factory} wrapper for Media3's {@code OkHttpDataSource.Factory} that keeps global
 * {@code android:usesCleartextTraffic="false"} intact while rescuing local loopback proxy playback
 * on Android 6.0 (API 23) and any vendor ROM where {@link NetworkSecurityPolicy} blocks cleartext
 * to {@code localhost} / {@code 127.0.0.1}.
 *
 * <p>Why this is needed:
 * <ul>
 *   <li>{@code network_security_config.xml} per-domain cleartext exemptions were introduced in
 *       Android 7.0 (API 24).</li>
 *   <li>On Android 6.0 (API 23), OkHttp's {@code AndroidPlatform.isCleartextTrafficPermitted(host)}
 *       falls back to the no-arg {@code NetworkSecurityPolicy.isCleartextTrafficPermitted()}, which
 *       returns {@code false} for every host including {@code localhost} and {@code 127.0.0.1}.</li>
 *   <li>Direct TCP {@link Socket} connections to our own in-process loopback proxy port bypass the
 *       OS HTTP cleartext gate while strictly refusing unknown ports and external hosts.</li>
 * </ul>
 */
final class LoopbackCallFactory implements Call.Factory {
    private static final int MAX_HEADER_BYTES = 64 * 1024;
    private static final int MAX_REDIRECTS = 10;
    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 10_000;

    @FunctionalInterface
    interface PortGuard {
        boolean isAllowedPort(int port);
    }

    @FunctionalInterface
    interface BypassPolicy {
        boolean needsBypass(String host);
    }

    private final OkHttpClient delegate;
    private final PortGuard portGuard;
    private final BypassPolicy bypassPolicy;

    private LoopbackCallFactory(OkHttpClient delegate, PortGuard portGuard, BypassPolicy bypassPolicy) {
        this.delegate = delegate;
        this.portGuard = portGuard;
        this.bypassPolicy = bypassPolicy;
    }

    /** Wrap an OkHttpClient so loopback HTTP requests to our own active proxy port work on API 23. */
    static Call.Factory wrap(OkHttpClient delegate, PortGuard portGuard) {
        return new LoopbackCallFactory(delegate, portGuard, LoopbackCallFactory::needsPlatformBypass);
    }

    /** Package-private test factory allowing deterministic bypass policy injection on JVM. */
    static Call.Factory wrapForTest(OkHttpClient delegate, PortGuard portGuard, BypassPolicy policy) {
        return new LoopbackCallFactory(delegate, portGuard, policy);
    }

    static boolean isLoopbackHost(String host) {
        return host != null && ("localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host));
    }

    /** Returns true when Android's NetworkSecurityPolicy blocks cleartext to the loopback host
     *  (always true on API 23 with usesCleartextTraffic="false", false on healthy API 24+ and API < 23). */
    static boolean needsPlatformBypass(String host) {
        int sdk = Build.VERSION.SDK_INT;
        if (sdk < 23) return false;
        try {
            if (sdk >= 24) {
                return !Api24Policy.isCleartextPermitted(host);
            }
            return !Api23Policy.isCleartextPermitted();
        } catch (Throwable ignored) {
            return sdk == 23;
        }
    }

    @TargetApi(23)
    private static final class Api23Policy {
        static boolean isCleartextPermitted() {
            NetworkSecurityPolicy policy = NetworkSecurityPolicy.getInstance();
            return policy == null || policy.isCleartextTrafficPermitted();
        }
    }

    @TargetApi(24)
    private static final class Api24Policy {
        static boolean isCleartextPermitted(String host) {
            NetworkSecurityPolicy policy = NetworkSecurityPolicy.getInstance();
            return policy == null || policy.isCleartextTrafficPermitted(host);
        }
    }

    private boolean matchesLoopbackBypass(HttpUrl url) {
        if (url == null) return false;
        if (!"http".equalsIgnoreCase(url.scheme())) return false;
        String host = url.host();
        if (!isLoopbackHost(host)) return false;
        int port = url.port();
        if (port <= 0 || !portGuard.isAllowedPort(port)) return false;
        return bypassPolicy.needsBypass(host);
    }

    @Override public Call newCall(Request request) {
        if (request != null && matchesLoopbackBypass(request.url())) {
            return new LoopbackSocketCall(delegate, request, portGuard, bypassPolicy);
        }
        return delegate.newCall(request);
    }

    private static final class LoopbackSocketCall implements Call {
        private final OkHttpClient delegate;
        private final Request originalRequest;
        private final PortGuard portGuard;
        private final BypassPolicy bypassPolicy;
        private final AtomicBoolean executed = new AtomicBoolean(false);
        private final AtomicBoolean canceled = new AtomicBoolean(false);
        private volatile Socket activeSocket;
        private volatile Call delegatedCall;

        LoopbackSocketCall(OkHttpClient delegate, Request originalRequest,
                           PortGuard portGuard, BypassPolicy bypassPolicy) {
            this.delegate = delegate;
            this.originalRequest = originalRequest;
            this.portGuard = portGuard;
            this.bypassPolicy = bypassPolicy;
        }

        @Override public Request request() { return originalRequest; }

        @Override public boolean isExecuted() { return executed.get(); }

        @Override public boolean isCanceled() { return canceled.get(); }

        @Override public Timeout timeout() { return Timeout.NONE; }

        @Override public Call clone() {
            return new LoopbackSocketCall(delegate, originalRequest, portGuard, bypassPolicy);
        }

        @Override public void cancel() {
            canceled.set(true);
            Socket s = activeSocket;
            if (s != null) closeQuietly(s);
            Call c = delegatedCall;
            if (c != null) c.cancel();
        }

        @Override public Response execute() throws IOException {
            if (!executed.compareAndSet(false, true)) {
                throw new IllegalStateException("Already Executed");
            }
            return executeInternal();
        }

        @Override public void enqueue(Callback responseCallback) {
            if (!executed.compareAndSet(false, true)) {
                throw new IllegalStateException("Already Executed");
            }
            try {
                delegate.dispatcher().executorService().execute(() -> {
                    try {
                        Response resp = executeInternal();
                        responseCallback.onResponse(LoopbackSocketCall.this, resp);
                    } catch (IOException e) {
                        responseCallback.onFailure(LoopbackSocketCall.this, e);
                    }
                });
            } catch (RejectedExecutionException e) {
                responseCallback.onFailure(this, new IOException("Dispatcher rejected loopback call", e));
            }
        }

        private boolean canHandleLoopback(HttpUrl url) {
            if (url == null || !"http".equalsIgnoreCase(url.scheme())) return false;
            String host = url.host();
            if (!isLoopbackHost(host)) return false;
            int port = url.port();
            return port > 0 && portGuard.isAllowedPort(port) && bypassPolicy.needsBypass(host);
        }

        private Response executeInternal() throws IOException {
            Request current = originalRequest;
            boolean followRedirects = delegate.followRedirects();
            boolean followSslRedirects = delegate.followSslRedirects();
            int redirects = 0;

            while (true) {
                if (canceled.get()) throw new IOException("Canceled");
                Response response = openOnce(current);
                int code = response.code();
                if (!followRedirects || !isRedirectCode(code)) {
                    return response;
                }
                String location = response.header("Location");
                if (location == null || location.isEmpty()) {
                    return response;
                }
                HttpUrl nextUrl = current.url().resolve(location);
                if (nextUrl == null) {
                    return response;
                }
                boolean sameScheme = nextUrl.scheme().equalsIgnoreCase(current.url().scheme());
                if (!sameScheme && !followSslRedirects) {
                    return response;
                }
                closeQuietly(response);
                if (++redirects > MAX_REDIRECTS) {
                    throw new ProtocolException("Too many follow-up requests: " + redirects);
                }

                Request nextReq = buildRedirectRequest(current, nextUrl, code);
                if (canHandleLoopback(nextUrl)) {
                    current = nextReq;
                    continue;
                }
                // Redirected off our loopback proxy (e.g. /proxy 302 -> https://cdn...):
                // hand back to OkHttpClient so TLS, Conscrypt, DoH, and anti-SSRF interceptors apply.
                Call nextCall = delegate.newCall(nextReq);
                delegatedCall = nextCall;
                if (canceled.get()) {
                    nextCall.cancel();
                    throw new IOException("Canceled");
                }
                return nextCall.execute();
            }
        }

        private Response openOnce(Request req) throws IOException {
            HttpUrl url = req.url();
            int port = url.port();
            if (port <= 0 || !portGuard.isAllowedPort(port)) {
                throw new IOException("Loopback port not permitted: " + port);
            }
            if (canceled.get()) throw new IOException("Canceled");

            long sentAt = System.currentTimeMillis();
            Socket socket = new Socket(Proxy.NO_PROXY);
            activeSocket = socket;
            boolean handedOff = false;
            try {
                if (canceled.get()) throw new IOException("Canceled");
                int connectMs = delegate.connectTimeoutMillis();
                int readMs = delegate.readTimeoutMillis();
                socket.setTcpNoDelay(true);
                InetAddress lo = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
                socket.connect(new InetSocketAddress(lo, port), connectMs > 0 ? connectMs : DEFAULT_CONNECT_TIMEOUT_MS);
                if (readMs > 0) socket.setSoTimeout(readMs);
                if (canceled.get()) throw new IOException("Canceled");

                writeHttpRequest(socket.getOutputStream(), req);

                BufferedInputStream in = new BufferedInputStream(socket.getInputStream(), 16 * 1024);
                StatusLine statusLine;
                Headers.Builder headersBuilder;
                String contentType;
                String transferEncoding;
                String contentEncoding;
                long contentLength;

                // Loop past interim 100 Continue responses if any.
                while (true) {
                    String rawStatus = readHeaderLine(in);
                    if (rawStatus == null) throw new EOFException("Unexpected end of stream on loopback proxy");
                    statusLine = parseStatusLine(rawStatus);
                    headersBuilder = new Headers.Builder();
                    contentType = "";
                    transferEncoding = "";
                    contentEncoding = "";
                    contentLength = -1L;

                    int headerBytes = rawStatus.length();
                    String line;
                    while ((line = readHeaderLine(in)) != null && !line.isEmpty()) {
                        headerBytes += line.length();
                        if (headerBytes > MAX_HEADER_BYTES) {
                            throw new ProtocolException("Loopback response headers too large");
                        }
                        int colon = line.indexOf(':');
                        if (colon <= 0) continue;
                        String name = line.substring(0, colon).trim();
                        String value = line.substring(colon + 1).trim();
                        if (name.isEmpty()) continue;
                        try {
                            headersBuilder.addUnsafeNonAscii(name, value);
                        } catch (IllegalArgumentException ignored) {
                            // Drop malformed header names from third-party spider proxies rather than crashing playback.
                        }
                        if ("content-type".equalsIgnoreCase(name)) contentType = value;
                        else if ("transfer-encoding".equalsIgnoreCase(name)) transferEncoding = value;
                        else if ("content-encoding".equalsIgnoreCase(name)) contentEncoding = value;
                        else if ("content-length".equalsIgnoreCase(name)) contentLength = parseLongSafe(value, -1L);
                    }
                    if (statusLine.code != 100) break;
                }

                int code = statusLine.code;
                boolean noBody = "HEAD".equalsIgnoreCase(req.method())
                    || code == 204 || code == 304 || (code >= 100 && code < 200);
                MediaType mediaType = contentType.isEmpty() ? null : MediaType.parse(contentType);
                long reportedLength;
                ResponseBody body;

                if (noBody) {
                    reportedLength = 0L;
                    closeQuietly(socket);
                    if (activeSocket == socket) activeSocket = null;
                    body = ResponseBody.create(
                        Okio.buffer(Okio.source(new ByteArrayInputStream(new byte[0]))),
                        mediaType,
                        reportedLength
                    );
                } else {
                    InputStream bodyStream;
                    if (transferEncoding.toLowerCase(Locale.ROOT).contains("chunked")) {
                        bodyStream = new ChunkedInputStream(in);
                        reportedLength = -1L;
                    } else if (contentLength >= 0L) {
                        bodyStream = new FixedLengthInputStream(in, contentLength);
                        reportedLength = contentLength;
                    } else {
                        bodyStream = in;
                        reportedLength = -1L;
                    }

                    if (contentEncoding.toLowerCase(Locale.ROOT).contains("gzip")) {
                        bodyStream = new GZIPInputStream(bodyStream);
                        headersBuilder.removeAll("Content-Encoding");
                        headersBuilder.removeAll("Content-Length");
                        reportedLength = -1L;
                    }

                    SocketClosingInputStream closing = new SocketClosingInputStream(bodyStream, socket, () -> {
                        if (activeSocket == socket) activeSocket = null;
                    });
                    body = ResponseBody.create(Okio.buffer(Okio.source(closing)), mediaType, reportedLength);
                    handedOff = true;
                }

                return new Response.Builder()
                    .request(req)
                    .protocol(statusLine.protocol)
                    .code(code)
                    .message(statusLine.message)
                    .headers(headersBuilder.build())
                    .body(body)
                    .sentRequestAtMillis(sentAt)
                    .receivedResponseAtMillis(System.currentTimeMillis())
                    .build();
            } finally {
                if (!handedOff) {
                    closeQuietly(socket);
                    if (activeSocket == socket) activeSocket = null;
                }
            }
        }

        private static void writeHttpRequest(OutputStream out, Request req) throws IOException {
            HttpUrl url = req.url();
            String path = url.encodedPath();
            if (path.isEmpty()) path = "/";
            String query = url.encodedQuery();
            String target = query == null ? path : path + "?" + query;

            String hostHeader = req.header("Host");
            if (hostHeader == null || hostHeader.isEmpty()) {
                hostHeader = url.port() == 80 ? url.host() : (url.host() + ":" + url.port());
            }

            byte[] payload = null;
            RequestBody reqBody = req.body();
            if (reqBody != null) {
                Buffer buf = new Buffer();
                reqBody.writeTo(buf);
                payload = buf.readByteArray();
            }

            StringBuilder sb = new StringBuilder(512);
            sb.append(req.method()).append(' ').append(target).append(" HTTP/1.1\r\n");
            sb.append("Host: ").append(hostHeader).append("\r\n");
            sb.append("Connection: close\r\n");

            boolean hasAcceptEncoding = false;
            boolean hasContentType = false;
            Headers reqHeaders = req.headers();
            for (int i = 0, size = reqHeaders.size(); i < size; i++) {
                String name = reqHeaders.name(i);
                String value = reqHeaders.value(i);
                if ("host".equalsIgnoreCase(name) || "connection".equalsIgnoreCase(name)
                        || "content-length".equalsIgnoreCase(name) || "transfer-encoding".equalsIgnoreCase(name)) {
                    continue;
                }
                if ("accept-encoding".equalsIgnoreCase(name)) hasAcceptEncoding = true;
                if ("content-type".equalsIgnoreCase(name)) hasContentType = true;
                sb.append(name).append(": ").append(value).append("\r\n");
            }
            if (!hasAcceptEncoding) {
                sb.append("Accept-Encoding: identity\r\n");
            }
            if (payload != null) {
                if (!hasContentType && reqBody.contentType() != null) {
                    sb.append("Content-Type: ").append(reqBody.contentType().toString()).append("\r\n");
                }
                sb.append("Content-Length: ").append(payload.length).append("\r\n");
            }
            sb.append("\r\n");

            out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (payload != null && payload.length > 0) {
                out.write(payload);
            }
            out.flush();
        }

        private static Request buildRedirectRequest(Request current, HttpUrl nextUrl, int code) {
            Request.Builder rb = current.newBuilder().url(nextUrl);
            boolean sameOrigin = current.url().scheme().equalsIgnoreCase(nextUrl.scheme())
                && current.url().host().equalsIgnoreCase(nextUrl.host())
                && current.url().port() == nextUrl.port();
            if (!sameOrigin) {
                rb.removeHeader("Authorization");
            }
            if (!current.url().host().equalsIgnoreCase(nextUrl.host())) {
                rb.removeHeader("Cookie");
            }
            String method = current.method();
            if (code == 303 || ((code == 301 || code == 302) && "POST".equalsIgnoreCase(method))) {
                rb.method("GET", null);
                rb.removeHeader("Transfer-Encoding");
                rb.removeHeader("Content-Length");
                rb.removeHeader("Content-Type");
            }
            return rb.build();
        }

        private static boolean isRedirectCode(int code) {
            return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
        }
    }

    private static final class StatusLine {
        final Protocol protocol;
        final int code;
        final String message;

        StatusLine(Protocol protocol, int code, String message) {
            this.protocol = protocol;
            this.code = code;
            this.message = message;
        }
    }

    private static StatusLine parseStatusLine(String line) throws ProtocolException {
        if (line == null || !line.startsWith("HTTP/")) {
            throw new ProtocolException("Unexpected status line: " + line);
        }
        int sp1 = line.indexOf(' ');
        if (sp1 < 0) throw new ProtocolException("Unexpected status line: " + line);
        String protoRaw = line.substring(0, sp1);
        Protocol protocol = "HTTP/1.0".equalsIgnoreCase(protoRaw) ? Protocol.HTTP_1_0 : Protocol.HTTP_1_1;
        int codeStart = sp1 + 1;
        while (codeStart < line.length() && line.charAt(codeStart) == ' ') codeStart++;
        int sp2 = line.indexOf(' ', codeStart);
        String codeRaw = sp2 < 0 ? line.substring(codeStart) : line.substring(codeStart, sp2);
        String message = sp2 < 0 ? "" : line.substring(sp2 + 1).trim();
        try {
            int code = Integer.parseInt(codeRaw.trim());
            if (code < 100 || code > 999) throw new ProtocolException("Invalid status code: " + line);
            return new StatusLine(protocol, code, message);
        } catch (NumberFormatException e) {
            throw new ProtocolException("Unexpected status line: " + line);
        }
    }

    private static String readHeaderLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') {
                buf.write(b);
                if (buf.size() > 16 * 1024) throw new ProtocolException("HTTP header line too long");
            }
        }
        if (b == -1 && buf.size() == 0) return null;
        return buf.toString(StandardCharsets.ISO_8859_1.name());
    }

    private static long parseLongSafe(String raw, long fallback) {
        if (raw == null) return fallback;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static void closeQuietly(AutoCloseable c) {
        if (c != null) {
            try { c.close(); } catch (Exception ignored) {}
        }
    }

    private static final class SocketClosingInputStream extends InputStream {
        private final InputStream delegate;
        private final Socket socket;
        private final Runnable onClose;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        SocketClosingInputStream(InputStream delegate, Socket socket, Runnable onClose) {
            this.delegate = delegate;
            this.socket = socket;
            this.onClose = onClose;
        }

        @Override public int read() throws IOException {
            return delegate.read();
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            return delegate.read(b, off, len);
        }

        @Override public int available() throws IOException {
            return delegate.available();
        }

        @Override public void close() throws IOException {
            if (!closed.compareAndSet(false, true)) return;
            try {
                delegate.close();
            } finally {
                closeQuietly(socket);
                if (onClose != null) onClose.run();
            }
        }
    }

    private static final class FixedLengthInputStream extends InputStream {
        private final InputStream in;
        private long remaining;

        FixedLengthInputStream(InputStream in, long length) {
            this.in = in;
            this.remaining = Math.max(0L, length);
        }

        @Override public int read() throws IOException {
            if (remaining <= 0L) return -1;
            int v = in.read();
            if (v >= 0) remaining--;
            return v;
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (remaining <= 0L) return -1;
            int n = in.read(b, off, (int) Math.min(len, remaining));
            if (n > 0) remaining -= n;
            return n;
        }
    }

    private static final class ChunkedInputStream extends InputStream {
        private final InputStream in;
        private long chunkRemaining = -1L;
        private boolean eof;

        ChunkedInputStream(InputStream in) {
            this.in = in;
        }

        private boolean nextChunk() throws IOException {
            if (chunkRemaining == 0L) {
                // Consume CRLF after previous chunk payload.
                readHeaderLine(in);
            }
            String sizeLine = readHeaderLine(in);
            if (sizeLine == null) {
                eof = true;
                return false;
            }
            int semi = sizeLine.indexOf(';');
            String hex = (semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim();
            try {
                chunkRemaining = Long.parseLong(hex, 16);
            } catch (NumberFormatException e) {
                throw new ProtocolException("Invalid chunk size: " + sizeLine);
            }
            if (chunkRemaining == 0L) {
                // Consume optional trailing headers until empty line.
                String trailer;
                while ((trailer = readHeaderLine(in)) != null && !trailer.isEmpty()) {
                    // ignore trailers
                }
                eof = true;
                return false;
            }
            return true;
        }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : (one[0] & 0xFF);
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (eof) return -1;
            if (chunkRemaining <= 0L && !nextChunk()) return -1;
            int n = in.read(b, off, (int) Math.min(len, chunkRemaining));
            if (n < 0) throw new EOFException("Truncated chunked loopback response");
            chunkRemaining -= n;
            return n;
        }
    }
}
