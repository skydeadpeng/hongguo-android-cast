package io.github.jackotom.hongguo.android;

import android.os.Build;
import android.security.NetworkSecurityPolicy;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.UnknownServiceException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

public final class LoopbackCallFactoryTest {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAILED: " + msg);
    }

    private static void runTest(String name, ThrowingRunnable r) throws Exception {
        r.run();
        passed++;
        System.out.println("PASS: " + name);
    }

    @FunctionalInterface
    interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static OkHttpClient api23BlockingClient(boolean followRedirects, AtomicInteger delegateHits) {
        return new OkHttpClient.Builder()
            .followRedirects(followRedirects)
            .followSslRedirects(followRedirects)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .addInterceptor(chain -> {
                if (delegateHits != null) delegateHits.incrementAndGet();
                Request req = chain.request();
                if ("http".equalsIgnoreCase(req.url().scheme())) {
                    throw new UnknownServiceException(
                        "CLEARTEXT communication to " + req.url().host() + " not permitted by network security policy");
                }
                return new Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("X-Delegated", "1")
                    .body(ResponseBody.create("delegated:" + req.url(), MediaType.parse("text/plain")))
                    .build();
            })
            .build();
    }

    private interface Handler {
        void handle(String method, String path, Map<String, String> headers, Socket socket) throws IOException;
    }

    private static final class MiniServer implements AutoCloseable {
        final ServerSocket ss;
        final ExecutorService pool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "mini-loopback-srv");
            t.setDaemon(true);
            return t;
        });

        MiniServer(Handler handler) throws IOException {
            this.ss = new ServerSocket(0, 16, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
            Thread accept = new Thread(() -> {
                while (!ss.isClosed()) {
                    try {
                        Socket s = ss.accept();
                        pool.execute(() -> {
                            try (Socket sock = s) {
                                sock.setSoTimeout(5000);
                                BufferedReader br = new BufferedReader(
                                    new InputStreamReader(sock.getInputStream(), StandardCharsets.ISO_8859_1));
                                String reqLine = br.readLine();
                                if (reqLine == null) return;
                                String[] parts = reqLine.split(" ");
                                String method = parts.length > 0 ? parts[0] : "GET";
                                String path = parts.length > 1 ? parts[1] : "/";
                                Map<String, String> hdrs = new LinkedHashMap<>();
                                String line;
                                while ((line = br.readLine()) != null && !line.isEmpty()) {
                                    int c = line.indexOf(':');
                                    if (c > 0) {
                                        hdrs.put(line.substring(0, c).trim().toLowerCase(Locale.ROOT),
                                            line.substring(c + 1).trim());
                                    }
                                }
                                handler.handle(method, path, hdrs, sock);
                            } catch (Exception ignored) {}
                        });
                    } catch (IOException ignored) {
                        break;
                    }
                }
            }, "mini-loopback-accept");
            accept.setDaemon(true);
            accept.start();
        }

        int port() { return ss.getLocalPort(); }

        @Override public void close() {
            try { ss.close(); } catch (IOException ignored) {}
            pool.shutdownNow();
        }
    }

    public static void main(String[] args) throws Exception {
        runTest("platform_bypass_policy_matrix", () -> {
            // API 21 & 22: never bypass (NetworkSecurityPolicy did not exist)
            Build.VERSION.SDK_INT = 21;
            NetworkSecurityPolicy.setTestState(false, host -> false);
            check(!LoopbackCallFactory.needsPlatformBypass("localhost"), "API 21 must not bypass");
            Build.VERSION.SDK_INT = 22;
            check(!LoopbackCallFactory.needsPlatformBypass("127.0.0.1"), "API 22 must not bypass");

            // API 23 (Android 6.0): usesCleartextTraffic="false" => must bypass for loopback
            Build.VERSION.SDK_INT = 23;
            NetworkSecurityPolicy.setTestState(false, host -> true);
            check(LoopbackCallFactory.needsPlatformBypass("localhost"), "API 23 with global false must bypass localhost");
            check(LoopbackCallFactory.needsPlatformBypass("127.0.0.1"), "API 23 with global false must bypass 127.0.0.1");

            // API 23 with global cleartext permitted => no bypass needed
            NetworkSecurityPolicy.setTestState(true, host -> false);
            check(!LoopbackCallFactory.needsPlatformBypass("localhost"), "API 23 with global true should not bypass");

            // API 24+ healthy ROM: localhost & 127.0.0.1 allowed by network_security_config => no bypass
            Build.VERSION.SDK_INT = 24;
            NetworkSecurityPolicy.setTestState(false, host -> "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host));
            check(!LoopbackCallFactory.needsPlatformBypass("localhost"), "API 24+ healthy localhost must stay on OkHttp");
            check(!LoopbackCallFactory.needsPlatformBypass("127.0.0.1"), "API 24+ healthy 127.0.0.1 must stay on OkHttp");

            // API 24+ quirky ROM ignoring IP literal domain entry => rescue 127.0.0.1 only
            NetworkSecurityPolicy.setTestState(false, host -> "localhost".equalsIgnoreCase(host));
            check(!LoopbackCallFactory.needsPlatformBypass("localhost"), "API 24+ permitted localhost stays on OkHttp");
            check(LoopbackCallFactory.needsPlatformBypass("127.0.0.1"), "API 24+ blocked 127.0.0.1 must bypass");

            // Reset to API 23 blocked state for remaining tests
            Build.VERSION.SDK_INT = 23;
            NetworkSecurityPolicy.setTestState(false, host -> false);
        });

        runTest("fixed_length_and_headers_localhost_and_127", () -> {
            AtomicReference<String> seenUa = new AtomicReference<>();
            AtomicReference<String> seenConn = new AtomicReference<>();
            try (MiniServer srv = new MiniServer((method, path, hdrs, sock) -> {
                seenUa.set(hdrs.get("user-agent"));
                seenConn.set(hdrs.get("connection"));
                byte[] body = ("hello:" + path).getBytes(StandardCharsets.UTF_8);
                String head = "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "
                    + body.length + "\r\nX-Custom: ok\r\nConnection: close\r\n\r\n";
                OutputStream out = sock.getOutputStream();
                out.write(head.getBytes(StandardCharsets.US_ASCII));
                out.write(body);
                out.flush();
            })) {
                AtomicInteger hits = new AtomicInteger();
                OkHttpClient client = api23BlockingClient(false, hits);
                Call.Factory factory = LoopbackCallFactory.wrap(client, p -> p == srv.port());

                for (String host : new String[]{"localhost", "127.0.0.1"}) {
                    Request req = new Request.Builder()
                        .url("http://" + host + ":" + srv.port() + "/test?a=1")
                        .header("User-Agent", "TestPlayer/1.0")
                        .build();
                    try (Response resp = factory.newCall(req).execute()) {
                        check(resp.code() == 200, "200 expected for " + host);
                        check("ok".equals(resp.header("X-Custom")), "custom header preserved");
                        check(resp.body() != null && resp.body().contentLength() == "hello:/test?a=1".length(),
                            "exact contentLength expected");
                        check("hello:/test?a=1".equals(resp.body().string()), "body mismatch for " + host);
                    }
                }
                check("TestPlayer/1.0".equals(seenUa.get()), "User-Agent forwarded");
                check("close".equalsIgnoreCase(seenConn.get()), "Connection: close sent");
                check(hits.get() == 0, "delegate OkHttp must not be invoked on API 23 bypass");
            }
        });

        runTest("range_206_partial_content", () -> {
            byte[] full = "0123456789ABCDEF".getBytes(StandardCharsets.US_ASCII);
            try (MiniServer srv = new MiniServer((method, path, hdrs, sock) -> {
                String range = hdrs.get("range");
                check("bytes=4-9".equals(range), "Range header expected, got: " + range);
                byte[] slice = new byte[6];
                System.arraycopy(full, 4, slice, 0, 6);
                String head = "HTTP/1.1 206 Partial Content\r\nContent-Type: video/mp4\r\nContent-Length: 6\r\n"
                    + "Content-Range: bytes 4-9/16\r\nConnection: close\r\n\r\n";
                OutputStream out = sock.getOutputStream();
                out.write(head.getBytes(StandardCharsets.US_ASCII));
                out.write(slice);
                out.flush();
            })) {
                Call.Factory factory = LoopbackCallFactory.wrap(api23BlockingClient(false, null), p -> p == srv.port());
                Request req = new Request.Builder()
                    .url("http://127.0.0.1:" + srv.port() + "/media/clip.mp4")
                    .header("Range", "bytes=4-9")
                    .build();
                try (Response resp = factory.newCall(req).execute()) {
                    check(resp.code() == 206, "206 expected");
                    check("bytes 4-9/16".equals(resp.header("Content-Range")), "Content-Range preserved");
                    check(resp.body().contentLength() == 6L, "206 length == 6");
                    check("456789".equals(resp.body().string()), "206 bytes mismatch");
                }
            }
        });

        runTest("chunked_transfer_encoding_with_extension_and_trailer", () -> {
            try (MiniServer srv = new MiniServer((method, path, hdrs, sock) -> {
                String resp = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n"
                    + "5;ext=1\r\nhello\r\n"
                    + "6\r\n world\r\n"
                    + "0\r\nX-Trailer: done\r\n\r\n";
                OutputStream out = sock.getOutputStream();
                out.write(resp.getBytes(StandardCharsets.US_ASCII));
                out.flush();
            })) {
                Call.Factory factory = LoopbackCallFactory.wrap(api23BlockingClient(false, null), p -> p == srv.port());
                Request req = new Request.Builder().url("http://localhost:" + srv.port() + "/chunked").build();
                try (Response resp = factory.newCall(req).execute()) {
                    check(resp.code() == 200, "chunked 200 expected");
                    check(resp.body().contentLength() == -1L, "chunked length must be -1");
                    check("hello world".equals(resp.body().string()), "chunked body decoded");
                }
            }
        });

        runTest("continuous_live_stream_and_close", () -> {
            AtomicBoolean serverSawClose = new AtomicBoolean(false);
            CountDownLatch serverClosedLatch = new CountDownLatch(1);
            try (MiniServer srv = new MiniServer((method, path, hdrs, sock) -> {
                OutputStream out = sock.getOutputStream();
                out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.write(new byte[]{0x47, 0x00, 0x11, 0x22});
                out.flush();
                // Keep streaming until client closes the response
                try {
                    for (int i = 0; i < 200; i++) {
                        Thread.sleep(25);
                        out.write(new byte[]{0x47, 0x01, 0x02, 0x03});
                        out.flush();
                    }
                } catch (Exception expected) {
                    serverSawClose.set(true);
                } finally {
                    serverClosedLatch.countDown();
                }
            })) {
                Call.Factory factory = LoopbackCallFactory.wrap(api23BlockingClient(false, null), p -> p == srv.port());
                Request req = new Request.Builder().url("http://localhost:" + srv.port() + "/live/abc/stream.ts").build();
                try (Response resp = factory.newCall(req).execute()) {
                    check(resp.code() == 200, "live stream 200 expected");
                    check(resp.body().contentLength() == -1L, "live stream length must be -1");
                    InputStream in = resp.body().byteStream();
                    byte[] head = new byte[4];
                    int n = in.read(head);
                    check(n == 4 && head[0] == 0x47 && head[3] == 0x22, "first TS packet read immediately");
                }
                check(serverClosedLatch.await(2, TimeUnit.SECONDS) && serverSawClose.get(),
                    "closing Response must immediately close loopback socket");
            }
        });

        runTest("head_and_100_continue_and_post", () -> {
            AtomicReference<String> postBodySeen = new AtomicReference<>();
            try (MiniServer srv = new MiniServer((method, path, hdrs, sock) -> {
                OutputStream out = sock.getOutputStream();
                if ("HEAD".equals(method)) {
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: 9999\r\nConnection: close\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                } else if ("POST".equals(method)) {
                    int len = Integer.parseInt(hdrs.getOrDefault("content-length", "0"));
                    // Note: BufferedReader may have buffered body; for small test check header + 100 continue
                    postBodySeen.set(hdrs.get("content-type") + ":" + len);
                    out.write("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                        .getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                }
            })) {
                Call.Factory factory = LoopbackCallFactory.wrap(api23BlockingClient(false, null), p -> p == srv.port());
                try (Response resp = factory.newCall(new Request.Builder().url("http://localhost:" + srv.port() + "/h").head().build()).execute()) {
                    check(resp.code() == 200, "HEAD 200");
                    check(resp.body().contentLength() == 0L, "HEAD body length 0");
                    check(resp.body().bytes().length == 0, "HEAD body empty");
                }
                Request post = new Request.Builder()
                    .url("http://localhost:" + srv.port() + "/p")
                    .post(RequestBody.create("abc", MediaType.parse("text/plain")))
                    .build();
                try (Response resp = factory.newCall(post).execute()) {
                    check(resp.code() == 200, "100 Continue -> 200");
                    check("ok".equals(resp.body().string()), "POST response ok");
                    check(postBodySeen.get() != null && postBodySeen.get().endsWith(":3"), "POST Content-Length sent");
                }
            }
        });

        runTest("redirects_same_proxy_and_external_handoff", () -> {
            try (MiniServer srv = new MiniServer((method, path, hdrs, sock) -> {
                OutputStream out = sock.getOutputStream();
                if ("/r1".equals(path)) {
                    out.write("HTTP/1.1 302 Found\r\nLocation: /r2\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
                } else if ("/r2".equals(path)) {
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: 5\r\nConnection: close\r\n\r\nfinal"
                        .getBytes(StandardCharsets.US_ASCII));
                } else if ("/to-https".equals(path)) {
                    out.write("HTTP/1.1 302 Found\r\nLocation: https://cdn.example.com/v.mp4\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
                }
                out.flush();
            })) {
                // 1) followRedirects=false returns 302 untouched (IptvExoSurface behavior)
                Call.Factory noFollow = LoopbackCallFactory.wrap(api23BlockingClient(false, null), p -> p == srv.port());
                try (Response resp = noFollow.newCall(new Request.Builder().url("http://127.0.0.1:" + srv.port() + "/r1").build()).execute()) {
                    check(resp.code() == 302, "noFollow must return 302");
                    check("/r2".equals(resp.header("Location")), "Location preserved");
                }

                // 2) followRedirects=true follows intra-proxy 302 and updates request URL
                AtomicInteger hits = new AtomicInteger();
                Call.Factory follow = LoopbackCallFactory.wrap(api23BlockingClient(true, hits), p -> p == srv.port());
                try (Response resp = follow.newCall(new Request.Builder().url("http://127.0.0.1:" + srv.port() + "/r1").build()).execute()) {
                    check(resp.code() == 200, "intra-proxy redirect must reach 200");
                    check("final".equals(resp.body().string()), "intra-proxy body");
                    check(resp.request().url().encodedPath().equals("/r2"), "final URI updated to /r2");
                    check(hits.get() == 0, "intra-proxy redirect stays on loopback socket");
                }

                // 3) 302 from loopback proxy to external HTTPS hands off to OkHttpClient
                try (Response resp = follow.newCall(new Request.Builder().url("http://127.0.0.1:" + srv.port() + "/to-https").build()).execute()) {
                    check(resp.code() == 200, "external HTTPS handoff must succeed");
                    check("1".equals(resp.header("X-Delegated")), "must hand off to delegate OkHttpClient");
                    check("https://cdn.example.com/v.mp4".equals(resp.request().url().toString()), "final external URL");
                    check(hits.get() == 1, "delegate called once for external HTTPS");
                }
            }
        });

        runTest("port_guard_and_external_cleartext_stay_blocked", () -> {
            AtomicInteger hits = new AtomicInteger();
            OkHttpClient client = api23BlockingClient(true, hits);
            Call.Factory factory = LoopbackCallFactory.wrap(client, p -> p == 19999);

            // Wrong loopback port must NOT be bypassed
            boolean threwWrongPort = false;
            try {
                factory.newCall(new Request.Builder().url("http://127.0.0.1:18888/secret").build()).execute();
            } catch (UnknownServiceException e) {
                threwWrongPort = e.getMessage() != null && e.getMessage().contains("CLEARTEXT");
            }
            check(threwWrongPort, "wrong loopback port must fall through to OkHttp and be rejected");

            // External cleartext HTTP must NOT be bypassed
            boolean threwExternal = false;
            try {
                factory.newCall(new Request.Builder().url("http://example.com/plain.mp4").build()).execute();
            } catch (UnknownServiceException e) {
                threwExternal = e.getMessage() != null && e.getMessage().contains("CLEARTEXT");
            }
            check(threwExternal, "external HTTP must never be bypassed");

            // HTTPS to localhost must stay on OkHttp
            try (Response resp = factory.newCall(new Request.Builder().url("https://localhost:19999/tls").build()).execute()) {
                check("1".equals(resp.header("X-Delegated")), "HTTPS must stay on delegate OkHttp");
            }
            check(hits.get() == 3, "all three non-matching requests delegated to OkHttp");
        });

        runTest("enqueue_and_cancel_unblocks_immediately", () -> {
            CountDownLatch accepted = new CountDownLatch(1);
            CountDownLatch releaseServer = new CountDownLatch(1);
            try (MiniServer srv = new MiniServer((method, path, hdrs, sock) -> {
                accepted.countDown();
                // Stall indefinitely without sending response headers
                try { releaseServer.await(10, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            })) {
                OkHttpClient client = new OkHttpClient.Builder()
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .build();
                Call.Factory factory = LoopbackCallFactory.wrap(client, p -> p == srv.port());
                Call call = factory.newCall(new Request.Builder().url("http://localhost:" + srv.port() + "/stall").build());

                CountDownLatch failed = new CountDownLatch(1);
                AtomicReference<IOException> errRef = new AtomicReference<>();
                call.enqueue(new Callback() {
                    @Override public void onFailure(Call c, IOException e) {
                        errRef.set(e);
                        failed.countDown();
                    }
                    @Override public void onResponse(Call c, Response r) {
                        r.close();
                    }
                });

                check(accepted.await(2, TimeUnit.SECONDS), "server accepted stalled request");
                long t0 = System.nanoTime();
                call.cancel();
                boolean unblocked = failed.await(1, TimeUnit.SECONDS);
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
                releaseServer.countDown();
                client.dispatcher().executorService().shutdown();
                check(unblocked, "cancel() must unblock stalled read promptly");
                check(call.isCanceled(), "call.isCanceled() must be true");
                check(errRef.get() != null, "onFailure must receive IOException");
                check(elapsedMs < 1000L, "cancel took too long: " + elapsedMs + "ms");
            }
        });

        runTest("end_to_end_iptv_media_proxy_under_api23_cleartext_block", () -> {
            IptvMediaProxy.UpstreamOpener prev = IptvMediaProxy.upstreamOverride;
            IptvMediaProxy.Opened opened = null;
            try {
                String playlist = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\nseg0.ts\n";
                byte[] segBytes = new byte[]{0x47, 0x40, 0x00, 0x10, 0x55, 0x66, 0x77};
                IptvMediaProxy.upstreamOverride = (uri, ua, ref, range, head, connectMs, readMs, alive) -> {
                    if (uri.toString().endsWith(".m3u8")) {
                        byte[] b = playlist.getBytes(StandardCharsets.UTF_8);
                        return new IptvHttp.Reply(200, uri, "application/vnd.apple.mpegurl", b.length, null,
                            new ByteArrayInputStream(b), () -> {});
                    }
                    return new IptvHttp.Reply(200, uri, "video/mp2t", segBytes.length, null,
                        new ByteArrayInputStream(segBytes), () -> {});
                };

                IptvParser.Line line = new IptvParser.Line(
                    "http://203.0.113.10/live/cctv1/index.m3u8", "", "", "");
                opened = IptvMediaProxy.open(line);
                check(opened.isHls, "opened HLS");
                check(opened.playbackUrl.startsWith("http://localhost:"), "proxy returns localhost URL");
                int activePort = IptvMediaProxy.activePort();
                check(activePort > 0 && IptvMediaProxy.isActivePort(activePort), "activePort exposed");

                // Simulate exact Android 6.0 OkHttp cleartext rejection on delegate client
                OkHttpClient api23Client = api23BlockingClient(false, null);
                Call.Factory factory = LoopbackCallFactory.wrap(api23Client, IptvMediaProxy::isActivePort);

                String segUrl = null;
                try (Response plResp = factory.newCall(new Request.Builder().url(opened.playbackUrl).build()).execute()) {
                    check(plResp.code() == 200, "HLS playlist fetched under API 23 block");
                    String body = plResp.body().string();
                    check(body.contains("#EXTM3U"), "rewritten playlist contains #EXTM3U");
                    for (String ln : body.split("\n")) {
                        String trimmed = ln.trim();
                        if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                            okhttp3.HttpUrl resolved = plResp.request().url().resolve(trimmed);
                            if (resolved != null) {
                                segUrl = resolved.toString();
                                break;
                            }
                        }
                    }
                }
                check(segUrl != null && segUrl.startsWith("http://localhost:" + activePort + "/live/"),
                    "rewritten segment URL present: " + segUrl);
                try (Response segResp = factory.newCall(new Request.Builder().url(segUrl).build()).execute()) {
                    check(segResp.code() == 200, "HLS segment fetched under API 23 block");
                    byte[] got = segResp.body().bytes();
                    check(got.length == segBytes.length && got[0] == 0x47 && got[6] == 0x77,
                        "segment payload intact");
                }
            } finally {
                if (opened != null) IptvMediaProxy.closeSession(opened.sessionId);
                IptvMediaProxy.upstreamOverride = prev;
                IptvMediaProxy.shutdownIfIdle();
            }
        });

        System.out.println("ALL_LOOPBACK_CALL_FACTORY_TESTS_PASSED (" + passed + ")");
    }
}
