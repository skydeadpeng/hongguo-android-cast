package io.github.jackotom.hongguo.android;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/** Lightweight LAN HTTP server for TV/Phone QR-code companion push & backup:
 *  lets a phone/PC browser push TVBox configs, IPTV M3U/TXT playlists, cloud-drive
 *  (Quark/UC/Ali/Baidu/115) cookies/tokens, direct video links, or export/restore non-secret backups. */
final class TvBoxLanPushServer {
    interface Listener {
        void onPushConfigUrl(String name, String url) throws Exception;
        void onPushConfigText(String name, String json) throws Exception;
        void onPushPan(String provider, String value) throws Exception;
        void onPushPlayUrl(String title, String url) throws Exception;
        default void onPushIptvUrl(String name, String url) throws Exception { throw new IOException("当前版本不支持 IPTV 推送"); }
        default void onPushIptvText(String name, String content) throws Exception { throw new IOException("当前版本不支持 IPTV 推送"); }
        default void onPushIptvEpg(String url) throws Exception { throw new IOException("当前版本不支持 EPG 推送"); }
        default String onPushDanmaku(String url, String rawContent) throws Exception { throw new IOException("当前版本不支持弹幕推送"); }
        default JSONObject onExportBackup() throws Exception { throw new IOException("当前版本不支持配置导出"); }
        default String onImportBackup(JSONObject backup) throws Exception { throw new IOException("当前版本不支持配置导入"); }
        default void onPushSearch(String target, String keyword) throws Exception { throw new IOException("当前版本不支持搜索推送"); }
        default void onPushHongguoSeries(String seriesId) throws Exception { throw new IOException("当前版本不支持短剧直达推送"); }
        default String onPushHongguoTitle(String dramaTitle) throws Exception {
            onPushSearch("hongguo", dramaTitle);
            return "已在电视搜索红果短剧《" + dramaTitle + "》";
        }
    }

    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Listener listener;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket server;
    private ExecutorService workers;
    private Thread acceptor;
    private volatile String token = "";
    private String bindIp = "";
    private int port = 0;

    TvBoxLanPushServer(Listener listener) {
        this.listener = listener;
    }

    synchronized JSONObject start() throws Exception {
        if (running.get() && server != null && !server.isClosed()) {
            return statusJson();
        }
        String ip = detectLanIpv4();
        if (ip == null || ip.isEmpty()) {
            throw new IOException("未检测到可用的局域网 IPv4 地址，请确认设备已连接 Wi-Fi 或有线网络");
        }
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        try {
            ss.bind(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), 9979), 16);
        } catch (IOException busy) {
            ss.bind(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), 0), 16);
        }
        this.server = ss;
        this.bindIp = ip;
        this.port = ss.getLocalPort();
        this.token = randomHex(12);
        this.running.set(true);
        this.workers = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "tvbox-lan-worker");
            t.setDaemon(true);
            return t;
        });
        this.acceptor = new Thread(this::acceptLoop, "tvbox-lan-accept");
        this.acceptor.setDaemon(true);
        this.acceptor.start();
        return statusJson();
    }

    synchronized void stop() {
        running.set(false);
        if (server != null) {
            try { server.close(); } catch (IOException ignored) {}
            server = null;
        }
        if (workers != null) {
            workers.shutdownNow();
            workers = null;
        }
        acceptor = null;
        port = 0;
        bindIp = "";
        token = "";
    }

    synchronized JSONObject statusJson() {
        JSONObject out = new JSONObject();
        try {
            boolean active = running.get() && server != null && !server.isClosed() && port > 0;
            out.put("running", active);
            if (active) {
                String url = "http://" + bindIp + ":" + port + "/?t=" + token;
                out.put("url", url);
                out.put("ip", bindIp);
                out.put("port", port);
                out.put("qrDataUrl", TvBoxQr.renderDataUrl(url, 320));
            } else {
                out.put("url", "");
                out.put("qrDataUrl", "");
            }
        } catch (Exception ignored) {}
        return out;
    }

    private void acceptLoop() {
        while (running.get()) {
            ServerSocket ss = server;
            if (ss == null || ss.isClosed()) break;
            try {
                Socket client = ss.accept();
                ExecutorService pool = workers;
                if (pool != null && !pool.isShutdown()) {
                    pool.execute(() -> handleClient(client));
                } else {
                    client.close();
                }
            } catch (IOException e) {
                if (!running.get()) break;
            }
        }
    }

    private void handleClient(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(15_000);
            BufferedInputStream in = new BufferedInputStream(s.getInputStream(), 8192);
            OutputStream out = s.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) { writeResp(out, 400, "text/plain", "Bad Request"); return; }
            String method = parts[0].toUpperCase(Locale.ROOT);
            String target = parts[1];

            int contentLength = 0;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0 && "content-length".equalsIgnoreCase(line.substring(0, colon).trim())) {
                    try { contentLength = Integer.parseInt(line.substring(colon + 1).trim()); } catch (Exception ignored) {}
                }
            }
            if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                writeResp(out, 413, "application/json", "{\"ok\":false,\"error\":\"请求内容过大\"}");
                return;
            }

            String path = target;
            String query = "";
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                query = target.substring(q + 1);
            }
            Map<String, String> qParams = parseQuery(query);

            if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
                String t = qParams.getOrDefault("t", "");
                if (!token.equals(t)) {
                    writeResp(out, 403, "text/html; charset=utf-8", "<h3>访问凭证无效，请重新扫描电视上的二维码。</h3>");
                    return;
                }
                writeResp(out, 200, "text/html; charset=utf-8", buildPushHtml(token));
                return;
            }

            if ("GET".equals(method) && "/api/backup".equals(path)) {
                String t = qParams.getOrDefault("t", "");
                if (!token.equals(t)) {
                    writeResp(out, 403, "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"访问凭证无效，请重新扫码\"}");
                    return;
                }
                try {
                    JSONObject backup = listener.onExportBackup();
                    writeAttachmentJson(out, "hongguo-backup.json", backup == null ? "{}" : backup.toString(2));
                } catch (Exception err) {
                    String msg = err.getMessage() == null || err.getMessage().isEmpty() ? "导出备份失败" : err.getMessage();
                    writeJson(out, 500, new JSONObject().put("ok", false).put("error", msg));
                }
                return;
            }

            if ("POST".equals(method) && "/api/push".equals(path)) {
                byte[] bodyBytes = readExact(in, contentLength);
                JSONObject req;
                try {
                    req = new JSONObject(new String(bodyBytes, StandardCharsets.UTF_8));
                } catch (Exception e) {
                    writeResp(out, 400, "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"JSON 格式无效\"}");
                    return;
                }
                if (!token.equals(req.optString("token", ""))) {
                    writeResp(out, 403, "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"推送口令已过期，请重新扫码\"}");
                    return;
                }
                String action = req.optString("action", "");
                try {
                    if ("config_url".equals(action)) {
                        listener.onPushConfigUrl(req.optString("name", ""), req.optString("url", ""));
                        writeJson(out, 200, new JSONObject().put("ok", true).put("message", "配置已推送并加载完成"));
                    } else if ("config_text".equals(action)) {
                        listener.onPushConfigText(req.optString("name", ""), req.optString("content", ""));
                        writeJson(out, 200, new JSONObject().put("ok", true).put("message", "自定义 JSON 配置已推送并加载"));
                    } else if ("pan".equals(action)) {
                        listener.onPushPan(req.optString("provider", ""), req.optString("value", ""));
                        writeJson(out, 200, new JSONObject().put("ok", true).put("message", "网盘凭证已保存"));
                    } else if ("play".equals(action)) {
                        listener.onPushPlayUrl(req.optString("title", "推送播放"), req.optString("url", ""));
                        writeJson(out, 200, new JSONObject().put("ok", true).put("message", "已推送到播放器"));
                    } else if ("iptv_url".equals(action)) {
                        listener.onPushIptvUrl(req.optString("name", ""), req.optString("url", ""));
                        writeJson(out, 200, new JSONObject().put("ok", true).put("message", "IPTV 直播源已推送并导入"));
                    } else if ("iptv_text".equals(action)) {
                        listener.onPushIptvText(req.optString("name", ""), req.optString("content", ""));
                        writeJson(out, 200, new JSONObject().put("ok", true).put("message", "IPTV 直播文本已推送并导入"));
                    } else if ("iptv_epg".equals(action)) {
                        listener.onPushIptvEpg(req.optString("url", ""));
                        writeJson(out, 200, new JSONObject().put("ok", true).put("message", "IPTV 电子节目单（EPG）地址已更新"));
                    } else if ("danmaku_push".equals(action)) {
                        String msg = listener.onPushDanmaku(req.optString("url", ""), req.optString("content", ""));
                        writeJson(out, 200, new JSONObject().put("ok", true).put("message", msg == null || msg.isEmpty() ? "弹幕已推送到播放器" : msg));
                    } else if ("import_backup".equals(action)) {
                        JSONObject backup = req.optJSONObject("backup");
                        if (backup == null) throw new IOException("请提供有效的备份 JSON 内容");
                        String summary = listener.onImportBackup(backup);
                        writeJson(out, 200, new JSONObject().put("ok", true).put("message", summary == null || summary.isEmpty() ? "配置已还原" : ("还原完成：" + summary)));
                    } else if ("search_push".equals(action)) {
                        String kw = req.optString("keyword", "").trim();
                        if (kw.isEmpty()) throw new IOException("请输入要搜索的关键词");
                        if (kw.length() > 100) kw = kw.substring(0, 100);
                        String tgt = "hongguo".equals(req.optString("target", "")) ? "hongguo" : "tvbox";
                        listener.onPushSearch(tgt, kw);
                        writeJson(out, 200, new JSONObject().put("ok", true).put("message", "已推送搜索词「" + kw + "」到设备"));
                    } else if ("hongguo_open".equals(action)) {
                        String rawIn = req.optString("input", "");
                        ShareResolution resolved = resolveHongguoShareInput(rawIn, false);
                        if (!resolved.seriesId.isEmpty()) {
                            listener.onPushHongguoSeries(resolved.seriesId);
                            writeJson(out, 200, new JSONObject().put("ok", true)
                                .put("message", "已在电视打开红果剧集（ID: " + resolved.seriesId + "）"));
                        } else if (!resolved.dramaTitle.isEmpty()) {
                            String msg = listener.onPushHongguoTitle(resolved.dramaTitle);
                            writeJson(out, 200, new JSONObject().put("ok", true)
                                .put("message", (msg == null || msg.isEmpty()) ? ("已在电视查找《" + resolved.dramaTitle + "》") : msg));
                        } else {
                            throw new IOException("未识别到有效的红果分享短链、口令剧名或数字剧集 ID");
                        }
                    } else {
                        writeJson(out, 400, new JSONObject().put("ok", false).put("error", "不支持的推送动作"));
                    }
                } catch (Exception err) {
                    String msg = err.getMessage() == null || err.getMessage().isEmpty() ? "推送处理失败" : err.getMessage();
                    writeJson(out, 200, new JSONObject().put("ok", false).put("error", msg));
                }
                return;
            }

            writeResp(out, 404, "text/plain", "Not Found");
        } catch (Exception ignored) {
        }
    }

    private static void writeJson(OutputStream out, int code, JSONObject obj) throws IOException {
        writeResp(out, code, "application/json; charset=utf-8", obj.toString());
    }

    private static void writeAttachmentJson(OutputStream out, String filename, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 200 OK\r\n"
            + "Content-Type: application/json; charset=utf-8\r\n"
            + "Content-Disposition: attachment; filename=\"" + filename + "\"\r\n"
            + "Content-Length: " + bytes.length + "\r\n"
            + "Cache-Control: no-store\r\n"
            + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.ISO_8859_1));
        out.write(bytes);
        out.flush();
    }

    private static void writeResp(OutputStream out, int code, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String reason = code == 200 ? "OK" : code == 403 ? "Forbidden" : code == 404 ? "Not Found" : "Error";
        String hdr = "HTTP/1.1 " + code + " " + reason + "\r\n"
            + "Content-Type: " + contentType + "\r\n"
            + "Content-Length: " + bytes.length + "\r\n"
            + "Cache-Control: no-store\r\n"
            + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.ISO_8859_1));
        out.write(bytes);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
            if (buf.size() > 8192) throw new IOException("header too long");
        }
        if (b == -1 && buf.size() == 0) return null;
        return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static byte[] readExact(InputStream in, int length) throws IOException {
        byte[] out = new byte[length];
        int off = 0;
        while (off < length) {
            int n = in.read(out, off, length - off);
            if (n < 0) throw new java.io.EOFException("请求体未传输完整");
            off += n;
        }
        return out;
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

    static String detectLanIpv4() {
        try {
            String fallback = "";
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return "";
            for (NetworkInterface nif : Collections.list(ifaces)) {
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                String name = nif.getName() == null ? "" : nif.getName().toLowerCase(Locale.ROOT);
                if (name.startsWith("tun") || name.startsWith("utun") || name.startsWith("ppp")
                        || name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("dummy")) {
                    continue;
                }
                boolean preferred = name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("en");
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress() || addr.isLinkLocalAddress()) continue;
                    String ip = addr.getHostAddress();
                    if (ip == null || !DlnaNetwork.isPrivateIpv4(ip)) continue;
                    if (preferred) return ip;
                    if (fallback.isEmpty()) fallback = ip;
                }
            }
            return fallback;
        } catch (Exception ignored) {
            return "";
        }
    }

    static final class ShareResolution {
        final String seriesId;
        final String dramaTitle;
        ShareResolution(String seriesId, String dramaTitle) {
            this.seriesId = seriesId == null ? "" : seriesId;
            this.dramaTitle = dramaTitle == null ? "" : dramaTitle;
        }
    }

    private static volatile okhttp3.OkHttpClient shareResolveClient;

    private static okhttp3.OkHttpClient getShareResolveClient() {
        okhttp3.OkHttpClient existing = shareResolveClient;
        if (existing != null) return existing;
        synchronized (TvBoxLanPushServer.class) {
            if (shareResolveClient == null) {
                okhttp3.OkHttpClient.Builder b = new okhttp3.OkHttpClient.Builder()
                    .proxy(java.net.Proxy.NO_PROXY)
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                    .dns(host -> {
                        java.util.List<InetAddress> addrs = IptvStore.safeIptvDns().lookup(host);
                        java.util.List<InetAddress> safe = new java.util.ArrayList<>();
                        for (InetAddress a : addrs) {
                            if (a == null) continue;
                            if (a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()
                                || a.isAnyLocalAddress() || a.isMulticastAddress()) {
                                continue;
                            }
                            if (a instanceof Inet4Address && DlnaNetwork.isPrivateIpv4(a.getHostAddress())) {
                                continue;
                            }
                            safe.add(a);
                        }
                        if (safe.isEmpty()) throw new java.net.UnknownHostException("Blocked non-public share host: " + host);
                        return safe;
                    });
                LegacyTlsCompat.configure(b);
                shareResolveClient = b.build();
            }
            return shareResolveClient;
        }
    }

    static String extractHongguoSeriesId(String rawInput) {
        if (rawInput == null) return "";
        String s = rawInput.trim();
        if (s.isEmpty()) return "";
        if (s.matches("[1-9][0-9]{5,29}")) return s;
        String id = matchHongguoSeriesIdOnce(s);
        if (!id.isEmpty()) return id;
        // Nested deep-link parameters (e.g. schema=dragon1967%3A%2F%2Fpay_short_video%3Fbook_id%3D74...)
        if (s.contains("%")) {
            String cur = s;
            for (int pass = 0; pass < 2; pass++) {
                try {
                    String decoded = URLDecoder.decode(cur.replace("+", "%2B"), "UTF-8");
                    if (decoded.equals(cur)) break;
                    id = matchHongguoSeriesIdOnce(decoded);
                    if (!id.isEmpty()) return id;
                    cur = decoded;
                } catch (Exception ignored) {
                    break;
                }
            }
        }
        return "";
    }

    private static String matchHongguoSeriesIdOnce(String s) {
        java.util.regex.Matcher qMatch = java.util.regex.Pattern
            .compile("(?i)(?:video_series_id|series_id|book_id|seriesId|bookId|short_play_id)\\s*=\\s*([1-9][0-9]{5,29})")
            .matcher(s);
        if (qMatch.find()) return qMatch.group(1);
        java.util.regex.Matcher pMatch = java.util.regex.Pattern
            .compile("(?i)/(?:player|detail|series|short_video|playlet|book)/([1-9][0-9]{5,29})(?:[/#?&\"'\\s]|$)")
            .matcher(s);
        if (pMatch.find()) return pMatch.group(1);
        java.util.regex.Matcher jMatch = java.util.regex.Pattern
            .compile("(?i)\\\\?\"(?:video_series_id|series_id|series_id_str|book_id|seriesId|bookId)\\\\?\"\\s*:\\s*\\\\?\"?([1-9][0-9]{5,29})(?:\\\\?\"|[,}\\s])")
            .matcher(s);
        if (jMatch.find()) return jMatch.group(1);
        return "";
    }

    static String extractFirstShareUrl(String rawInput) {
        if (rawInput == null || rawInput.isEmpty()) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("(https?://[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-]+)")
            .matcher(rawInput);
        if (!m.find()) return "";
        String url = m.group(1);
        while (!url.isEmpty()) {
            char last = url.charAt(url.length() - 1);
            if (".,;:!?)>'\"】》」".indexOf(last) >= 0) {
                url = url.substring(0, url.length() - 1);
            } else {
                break;
            }
        }
        return url;
    }

    static String extractShareDramaTitle(String rawInput) {
        if (rawInput == null) return "";
        String s = rawInput.trim();
        if (s.isEmpty()) return "";
        java.util.regex.Matcher mBook = java.util.regex.Pattern.compile("《([^》\\r\\n]{1,60})》").matcher(s);
        if (mBook.find()) {
            String t = mBook.group(1).trim();
            if (!t.isEmpty()) return t;
        }
        java.util.regex.Matcher mBracket = java.util.regex.Pattern.compile("【([^】\\r\\n]{1,60})】").matcher(s);
        if (mBracket.find()) {
            String t = mBracket.group(1).trim();
            if (!t.isEmpty() && !t.contains("红果") && !t.contains("免费短剧")) return t;
        }
        if (!s.contains("://") && !s.startsWith("http") && s.length() <= 60 && !s.matches("[0-9]+")) {
            return s;
        }
        return "";
    }

    /** Resolves numeric IDs, official share short links (novelquickapp.com / changdunovel.com /
     *  s.hongguoduanju.com / fqnovel.com 302 redirects & SSR landing HTML), or口令《剧名》. */
    static ShareResolution resolveHongguoShareInput(String rawInput, boolean allowLoopbackForTest) {
        String directId = extractHongguoSeriesId(rawInput);
        if (!directId.isEmpty()) return new ShareResolution(directId, "");

        String shareUrl = extractFirstShareUrl(rawInput);
        String htmlTitle = "";
        if (!shareUrl.isEmpty()) {
            ShareResolution fromNet = followHongguoShareRedirects(shareUrl, allowLoopbackForTest);
            if (!fromNet.seriesId.isEmpty()) return fromNet;
            htmlTitle = fromNet.dramaTitle;
        }

        String textTitle = extractShareDramaTitle(rawInput);
        if (!textTitle.isEmpty()) return new ShareResolution("", textTitle);
        if (!htmlTitle.isEmpty()) return new ShareResolution("", htmlTitle);
        return new ShareResolution("", "");
    }

    private static boolean isAllowedShareHost(String host, boolean allowLoopbackForTest) {
        if (host == null || host.trim().isEmpty()) return false;
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (allowLoopbackForTest && ("127.0.0.1".equals(h) || "localhost".equals(h))) return true;
        if (TvBoxHttp.isLoopbackHost(h) || DlnaNetwork.isPrivateIpv4(h)) return false;
        if (h.endsWith(".local") || h.endsWith(".lan") || h.contains(":")) return false;
        return h.contains(".");
    }

    static ShareResolution followHongguoShareRedirects(String initialUrl, boolean allowLoopbackForTest) {
        String current = initialUrl == null ? "" : initialUrl.trim();
        String discoveredTitle = "";
        okhttp3.OkHttpClient client = allowLoopbackForTest
            ? new okhttp3.OkHttpClient.Builder()
                .proxy(java.net.Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            : getShareResolveClient();

        for (int hop = 0; hop < 6 && !current.isEmpty(); hop++) {
            String quickId = extractHongguoSeriesId(current);
            if (!quickId.isEmpty()) return new ShareResolution(quickId, "");
            java.net.URI uri;
            try {
                uri = new java.net.URI(current);
                if (!allowLoopbackForTest && "http".equalsIgnoreCase(uri.getScheme())) {
                    uri = new java.net.URI("https", uri.getUserInfo(), uri.getHost(),
                        uri.getPort() == 80 ? -1 : uri.getPort(), uri.getPath(), uri.getQuery(), uri.getFragment());
                }
            } catch (Exception badUri) {
                break;
            }
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!"https".equals(scheme) && !(allowLoopbackForTest && "http".equals(scheme))) break;
            if (!isAllowedShareHost(uri.getHost(), allowLoopbackForTest)) break;

            okhttp3.Request req = new okhttp3.Request.Builder()
                .url(uri.toASCIIString())
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Range", "bytes=0-196607")
                .get()
                .build();
            try (okhttp3.Response resp = client.newCall(req).execute()) {
                int code = resp.code();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = resp.header("Location");
                    if (loc == null || loc.trim().isEmpty()) break;
                    String idInLoc = extractHongguoSeriesId(loc);
                    if (!idInLoc.isEmpty()) return new ShareResolution(idInLoc, "");
                    java.net.URI nextUri = uri.resolve(loc.trim());
                    String idInResolved = extractHongguoSeriesId(nextUri.toString());
                    if (!idInResolved.isEmpty()) return new ShareResolution(idInResolved, "");
                    current = nextUri.toString();
                    continue;
                }
                if (code >= 200 && code < 300 && resp.body() != null) {
                    InputStream bodyIn = resp.body().byteStream();
                    ByteArrayOutputStream buf = new ByteArrayOutputStream(16384);
                    byte[] chunk = new byte[4096];
                    int maxRead = 192 * 1024;
                    int n;
                    while (buf.size() < maxRead && (n = bodyIn.read(chunk, 0, Math.min(chunk.length, maxRead - buf.size()))) != -1) {
                        buf.write(chunk, 0, n);
                    }
                    String html = new String(buf.toByteArray(), StandardCharsets.UTF_8);
                    String idInHtml = extractHongguoSeriesId(html);
                    if (!idInHtml.isEmpty()) return new ShareResolution(idInHtml, "");
                    discoveredTitle = extractHtmlDramaTitle(html);
                }
                break;
            } catch (Exception netErr) {
                break;
            }
        }
        return new ShareResolution("", discoveredTitle);
    }

    private static String extractHtmlDramaTitle(String html) {
        if (html == null || html.isEmpty()) return "";
        java.util.regex.Matcher jTitle = java.util.regex.Pattern
            .compile("\"(?:series_title|book_name|short_play_title)\"\\s*:\\s*\"([^\"]{1,60})\"")
            .matcher(html);
        if (jTitle.find()) {
            String t = jTitle.group(1).trim();
            if (!t.isEmpty()) return t;
        }
        java.util.regex.Matcher hTitle = java.util.regex.Pattern
            .compile("(?is)<title[^>]*>([^<]{1,80})</title>")
            .matcher(html);
        if (hTitle.find()) {
            String raw = hTitle.group(1).replaceAll("\\s+", " ").trim();
            String fromQuotes = extractShareDramaTitle(raw);
            if (!fromQuotes.isEmpty() && !fromQuotes.equals(raw)) return fromQuotes;
            int dash = raw.indexOf(" - ");
            if (dash > 0) raw = raw.substring(0, dash).trim();
            int bar = raw.indexOf(" | ");
            if (bar > 0) raw = raw.substring(0, bar).trim();
            if (!raw.isEmpty() && !raw.contains("红果") && raw.length() <= 40) return raw;
        }
        return "";
    }

    private static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte v : b) sb.append(String.format(Locale.ROOT, "%02x", v & 0xFF));
        return sb.toString();
    }

    private static String buildPushHtml(String tok) {
        return "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'/>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1'/>"
            + "<title>红果 TVBox 推送配置</title>"
            + "<style>"
            + "body{margin:0;padding:18px;background:#111318;color:#eef1f6;font-family:-apple-system,BlinkMacSystemFont,sans-serif;}"
            + ".wrap{max-width:560px;margin:0 auto;}h1{font-size:20px;margin:0 0 6px;}p.sub{margin:0 0 18px;color:#9aa3b2;font-size:13px;}"
            + ".card{background:#1b1f27;border:1px solid #2b313e;border-radius:14px;padding:16px;margin-bottom:14px;}"
            + "h2{font-size:15px;margin:0 0 10px;color:#fff;}label{display:block;font-size:12px;color:#9aa3b2;margin:8px 0 4px;}"
            + "input,select,textarea{width:100%;box-sizing:border-box;background:#101319;border:1px solid #303746;border-radius:10px;color:#fff;padding:10px 12px;font-size:14px;}"
            + "textarea{min-height:92px;resize:vertical;}button{margin-top:12px;width:100%;background:#d64232;color:#fff;border:0;border-radius:10px;padding:11px;font-size:15px;font-weight:600;cursor:pointer;}"
            + "button:disabled{opacity:.6;}#msg{position:fixed;left:16px;right:16px;bottom:16px;max-width:528px;margin:0 auto;padding:12px 14px;border-radius:10px;font-size:14px;display:none;}"
            + ".ok{background:#1c5f3b;color:#e8fff2;}.err{background:#7c2424;color:#ffecec;}"
            + "</style></head><body><div class='wrap'>"
            + "<h1>红果局域网伴侣与推送</h1><p class='sub'>手机直接向电视/当前设备推送搜索词、TVBox 仓、IPTV 直播源、网盘凭证、直链播放，或一键备份还原配置</p>"
            + "<div class='card'><h2>0. 手机打字搜片 & 红果分享链接直开（免遥控器输入）</h2>"
            + "<label>剧名 / 电影 / 演员关键词</label><input id='searchKw' placeholder='例如：庆余年 / 霸总 / 凡人修仙传'/>"
            + "<div style='display:flex;gap:8px'>"
            + "<button style='flex:1' onclick=\"send('search_push',{target:'tvbox',keyword:v('searchKw')},this)\">搜 TVBox 全站</button>"
            + "<button style='flex:1;background:#2f6fed' onclick=\"send('search_push',{target:'hongguo',keyword:v('searchKw')},this)\">搜红果短剧</button>"
            + "</div>"
            + "<label>粘贴红果短剧分享口令 / 短链 / 网页链接 / 剧名 / 数字ID</label><input id='hgOpen' placeholder='支持红果App分享短链(novelquickapp/changdunovel)、口令《剧名》或剧集ID'/>"
            + "<button onclick=\"send('hongguo_open',{input:v('hgOpen')},this)\">立即在电视打开该红果短剧</button></div>"
            + "<div class='card'><h2>1. 推送单仓 / 多仓接口地址</h2>"
            + "<label>配置名称（可选）</label><input id='cfgName' placeholder='例如：常用多仓'/>"
            + "<label>接口 URL（支持单仓 / 多仓 / 加密配置）</label><input id='cfgUrl' placeholder='https://...'/>"
            + "<button onclick=\"send('config_url',{name:v('cfgName'),url:v('cfgUrl')},this)\">推送并立即加载</button></div>"
            + "<div class='card'><h2>2. 推送网盘 Cookie / Token（4K 原画）</h2>"
            + "<label>网盘类型</label><select id='panProv'>"
            + "<option value='quark'>夸克网盘 (Cookie)</option>"
            + "<option value='uc'>UC 网盘 (Cookie)</option>"
            + "<option value='ali'>阿里云盘 (Token / RefreshToken)</option>"
            + "<option value='pan115'>115 网盘 (Cookie)</option>"
            + "<option value='baidu'>百度网盘 (Cookie)</option>"
            + "<option value='pikpak'>PikPak (Token)</option></select>"
            + "<label>Cookie 或 Token 内容</label><textarea id='panVal' placeholder='粘贴完整 Cookie 或 Token，留空可清除'></textarea>"
            + "<button onclick=\"send('pan',{provider:v('panProv'),value:v('panVal')},this)\">保存到设备</button></div>"
            + "<div class='card'><h2>3. 推送视频直链播放</h2>"
            + "<label>标题（可选）</label><input id='playTitle' placeholder='推送影片'/>"
            + "<label>视频地址（m3u8 / mp4 / flv / mkv）</label><input id='playUrl' placeholder='https://...'/>"
            + "<button onclick=\"send('play',{title:v('playTitle'),url:v('playUrl')},this)\">立即推送播放</button></div>"
            + "<div class='card'><h2>4. 粘贴原始配置 JSON</h2>"
            + "<label>配置名称</label><input id='txtName' placeholder='自定义配置'/>"
            + "<label>JSON 内容</label><textarea id='txtBody' placeholder='{ \"sites\": [...] }'></textarea>"
            + "<button onclick=\"send('config_text',{name:v('txtName'),content:v('txtBody')},this)\">推送 JSON 配置</button></div>"
            + "<div class='card'><h2>5. 推送 IPTV 电视直播源（M3U / TXT）</h2>"
            + "<label>订阅名称（可选）</label><input id='iptvName' placeholder='例如：家里光猫直播'/>"
            + "<label>直播源订阅链接（http / https）</label><input id='iptvUrl' placeholder='https://.../live.m3u'/>"
            + "<button onclick=\"send('iptv_url',{name:v('iptvName'),url:v('iptvUrl')},this)\">推送 IPTV 链接</button>"
            + "<label>或直接粘贴 M3U / TXT 频道列表</label><textarea id='iptvTxt' placeholder='#EXTM3U 或 频道名,http://...'></textarea>"
            + "<button onclick=\"send('iptv_text',{name:v('iptvName'),content:v('iptvTxt')},this)\">推送 IPTV 文本</button>"
            + "<label>自定义 IPTV 电子节目单 EPG（XMLTV / DIYP，留空恢复默认）</label><input id='iptvEpg' placeholder='https://.../e.xml.gz'/>"
            + "<button onclick=\"send('iptv_epg',{url:v('iptvEpg')},this)\">保存 EPG 地址</button></div>"
            + "<div class='card'><h2>6. 推送弹幕到正在播放的 TVBox 影片</h2>"
            + "<label>弹幕链接（B站 / 弹弹play XML 或 JSON 接口）</label><input id='dmUrl' placeholder='https://...'/>"
            + "<label>或粘贴 XML / JSON 弹幕正文</label><textarea id='dmBody' placeholder='<i><d p=\"12.5,1,25,16777215\">弹幕内容</d></i>'></textarea>"
            + "<button onclick=\"send('danmaku_push',{url:v('dmUrl'),content:v('dmBody')},this)\">立即推送弹幕到播放器</button></div>"
            + "<div class='card'><h2>7. 整机配置一键备份与换机还原</h2>"
            + "<p class='sub' style='margin:0 0 8px'>含 TVBox 仓库/收藏/历史、IPTV 订阅/收藏/隐藏频道与播放偏好（自动排除网盘与账号凭据，确保安全）</p>"
            + "<button onclick=\"location.href='/api/backup?t='+encodeURIComponent(TOKEN)\">下载本机配置备份 (JSON)</button>"
            + "<label>选择或粘贴备份 JSON 还原到当前设备</label>"
            + "<input type='file' id='bkFile' accept='.json,application/json' onchange='loadBackupFile(this)'/>"
            + "<textarea id='bkBody' placeholder='选择上方备份文件，或直接粘贴备份 JSON'></textarea>"
            + "<button onclick='restoreBackup(this)'>导入并合并还原</button></div>"
            + "</div><div id='msg'></div><script>"
            + "const TOKEN=" + JSONObject.quote(tok) + ";"
            + "const v=id=>document.getElementById(id).value.trim();"
            + "function toast(text,ok){const m=document.getElementById('msg');m.textContent=text;m.className=ok?'ok':'err';m.style.display='block';clearTimeout(window._t);window._t=setTimeout(()=>m.style.display='none',4200);}"
            + "async function send(action,data,btn){btn.disabled=true;try{const r=await fetch('/api/push',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({token:TOKEN,action,...data})});const j=await r.json();toast(j.ok?(j.message||'推送成功'):(j.error||'推送失败'),!!j.ok);}catch(e){toast('网络异常：'+e.message,false);}finally{btn.disabled=false;}}"
            + "function loadBackupFile(inp){const f=inp.files&&inp.files[0];if(!f)return;const r=new FileReader();r.onload=()=>{document.getElementById('bkBody').value=String(r.result||'');toast('已读取备份文件，请点导入还原',true);};r.readAsText(f);}"
            + "function restoreBackup(btn){const raw=v('bkBody');if(!raw){toast('请先选择备份文件或粘贴 JSON',false);return;}try{const obj=JSON.parse(raw);send('import_backup',{backup:obj},btn);}catch(e){toast('备份 JSON 格式有误',false);}}"
            + "</script></body></html>";
    }
}
