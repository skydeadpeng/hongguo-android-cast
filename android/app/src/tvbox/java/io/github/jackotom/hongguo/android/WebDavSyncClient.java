package io.github.jackotom.hongguo.android;

import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONException;
import org.json.JSONObject;

/** Lightweight HTTPS WebDAV backup/restore client for cross-device sync (Nutstore / Alist / Nextcloud / NAS).
 *  Enforces HTTPS in production (compatible with global usesCleartextTraffic=false) and bounded JSON payloads. */
final class WebDavSyncClient {
    static final String DEFAULT_FILENAME = "hongguo-backup.json";
    static final int MAX_DOWNLOAD_BYTES = 4 * 1024 * 1024;
    private static final MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");

    private static volatile OkHttpClient prodClient;
    private static volatile OkHttpClient testClient;

    private static OkHttpClient client(boolean allowLoopbackForTest) {
        if (allowLoopbackForTest) {
            if (testClient == null) {
                synchronized (WebDavSyncClient.class) {
                    if (testClient == null) {
                        testClient = new OkHttpClient.Builder()
                            .proxy(Proxy.NO_PROXY)
                            .connectTimeout(5, TimeUnit.SECONDS)
                            .readTimeout(8, TimeUnit.SECONDS)
                            .writeTimeout(8, TimeUnit.SECONDS)
                            .followRedirects(true)
                            .build();
                    }
                }
            }
            return testClient;
        }
        if (prodClient == null) {
            synchronized (WebDavSyncClient.class) {
                if (prodClient == null) {
                    OkHttpClient.Builder b = new OkHttpClient.Builder()
                        .proxy(Proxy.NO_PROXY)
                        .dns(IptvStore.safeIptvDns())
                        .connectTimeout(10, TimeUnit.SECONDS)
                        .readTimeout(20, TimeUnit.SECONDS)
                        .writeTimeout(20, TimeUnit.SECONDS)
                        .followRedirects(true)
                        .followSslRedirects(true);
                    LegacyTlsCompat.configure(b);
                    prodClient = b.build();
                }
            }
        }
        return prodClient;
    }

    private WebDavSyncClient() {}

    static URI resolveBackupUri(String rawBaseUrl) throws IOException {
        return resolveBackupUri(rawBaseUrl, false);
    }

    static URI resolveBackupUri(String rawBaseUrl, boolean allowLoopbackForTest) throws IOException {
        if (rawBaseUrl == null || rawBaseUrl.trim().isEmpty()) {
            throw new IOException("请先填写 WebDAV 地址");
        }
        String raw = rawBaseUrl.trim();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c <= 0x1F || c == 0x7F) throw new IOException("WebDAV 地址包含非法控制字符");
        }
        URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException e) {
            throw new IOException("WebDAV 地址格式无效");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (allowLoopbackForTest) {
            if (!"https".equals(scheme) && !"http".equals(scheme)) {
                throw new IOException("WebDAV 仅支持 HTTPS 地址");
            }
        } else {
            if (!"https".equals(scheme)) {
                throw new IOException("出于安全策略，WebDAV 仅支持 HTTPS 地址（如坚果云 https://dav.jianguoyun.com/dav/ 或自建 HTTPS Alist）");
            }
        }
        String host = uri.getHost();
        if (host == null || host.isEmpty()) throw new IOException("WebDAV 缺少有效域名");
        if (!allowLoopbackForTest && IptvParser.isBlockedLoopbackHost(host)) {
            throw new IOException("不允许连接到本机回环地址");
        }
        int port = uri.getPort();
        if (port == 0 || port > 65535) throw new IOException("WebDAV 端口无效");

        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) path = "/";
        String lowerPath = path.toLowerCase(Locale.ROOT);
        if (!lowerPath.endsWith(".json")) {
            if (!path.endsWith("/")) path = path + "/";
            path = path + DEFAULT_FILENAME;
        }
        try {
            return new URI(scheme, null, host, port, path, null, null);
        } catch (URISyntaxException e) {
            throw new IOException("无法构造 WebDAV 备份文件路径");
        }
    }

    static URI parentCollectionUri(URI fileUri) throws IOException {
        String path = fileUri.getRawPath();
        if (path == null || path.isEmpty() || "/".equals(path)) return fileUri;
        int slash = path.lastIndexOf('/');
        String dir = slash <= 0 ? "/" : path.substring(0, slash + 1);
        try {
            return new URI(fileUri.getScheme(), null, fileUri.getHost(), fileUri.getPort(), dir, null, null);
        } catch (URISyntaxException e) {
            throw new IOException("无法解析 WebDAV 目录路径");
        }
    }

    static String basicAuthHeader(String username, String password) {
        String u = username == null ? "" : username.trim();
        String p = password == null ? "" : password;
        if (u.isEmpty() && p.isEmpty()) return "";
        String raw = u + ":" + p;
        return "Basic " + Base64.encodeToString(raw.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    static JSONObject testConnection(String baseUrl, String username, String password) throws Exception {
        return testConnection(baseUrl, username, password, false);
    }

    static JSONObject testConnection(String baseUrl, String username, String password, boolean allowLoopbackForTest) throws Exception {
        URI fileUri = resolveBackupUri(baseUrl, allowLoopbackForTest);
        URI dirUri = parentCollectionUri(fileUri);
        OkHttpClient client = client(allowLoopbackForTest);
        String auth = basicAuthHeader(username, password);

        Request.Builder propfind = new Request.Builder()
            .url(dirUri.toASCIIString())
            .method("PROPFIND", RequestBody.create("", null))
            .header("Depth", "0")
            .header("User-Agent", TvBoxHttp.BROWSER_UA);
        if (!auth.isEmpty()) propfind.header("Authorization", auth);

        int code;
        try (Response resp = client.newCall(propfind.build()).execute()) {
            code = resp.code();
        }
        if (code == 405 || code == 501) {
            Request.Builder head = new Request.Builder()
                .url(fileUri.toASCIIString())
                .head()
                .header("User-Agent", TvBoxHttp.BROWSER_UA);
            if (!auth.isEmpty()) head.header("Authorization", auth);
            try (Response resp = client.newCall(head.build()).execute()) {
                code = resp.code();
            }
        }
        if (code == 401 || code == 403) {
            throw new IOException("WebDAV 鉴权失败（HTTP " + code + "），请检查用户名与应用密码");
        }
        if (code == 200 || code == 204 || code == 207 || code == 404) {
            return new JSONObject()
                .put("ok", true)
                .put("httpCode", code)
                .put("targetUrl", fileUri.toASCIIString())
                .put("message", code == 404 ? "连接与鉴权正常（目标目录将在首次上传时自动创建）" : "WebDAV 连接与鉴权正常");
        }
        throw new IOException("WebDAV 服务返回异常状态（HTTP " + code + "）");
    }

    static JSONObject probeRemoteInfo(String baseUrl, String username, String password) throws Exception {
        return probeRemoteInfo(baseUrl, username, password, false);
    }

    /** Lightweight HEAD check to inspect whether a newer remote backup exists without downloading the full payload. */
    static JSONObject probeRemoteInfo(String baseUrl, String username, String password,
                                      boolean allowLoopbackForTest) throws Exception {
        URI fileUri = resolveBackupUri(baseUrl, allowLoopbackForTest);
        OkHttpClient client = client(allowLoopbackForTest);
        String auth = basicAuthHeader(username, password);
        Request.Builder head = new Request.Builder()
            .url(fileUri.toASCIIString())
            .head()
            .header("User-Agent", TvBoxHttp.BROWSER_UA);
        if (!auth.isEmpty()) head.header("Authorization", auth);
        try (Response resp = client.newCall(head.build()).execute()) {
            int code = resp.code();
            if (code == 401 || code == 403) {
                throw new IOException("WebDAV 鉴权失败（HTTP " + code + "）");
            }
            if (code == 404) {
                return new JSONObject()
                    .put("ok", true)
                    .put("exists", false)
                    .put("remoteModifiedMs", 0L)
                    .put("bytes", 0L)
                    .put("etag", "")
                    .put("targetUrl", fileUri.toASCIIString());
            }
            if (code >= 200 && code < 300) {
                long lm = parseHttpDateMs(resp.header("Last-Modified"));
                long len = 0L;
                try {
                    String cl = resp.header("Content-Length");
                    if (cl != null && cl.trim().matches("[0-9]{1,12}")) len = Long.parseLong(cl.trim());
                } catch (Exception ignored) { }
                String etag = resp.header("ETag") == null ? "" : resp.header("ETag").trim();
                return new JSONObject()
                    .put("ok", true)
                    .put("exists", true)
                    .put("remoteModifiedMs", lm)
                    .put("bytes", len)
                    .put("etag", etag)
                    .put("targetUrl", fileUri.toASCIIString());
            }
            throw new IOException("WebDAV 状态探测失败（HTTP " + code + "）");
        }
    }

    static long parseHttpDateMs(String raw) {
        if (raw == null || raw.trim().isEmpty()) return 0L;
        String s = raw.trim();
        String[] patterns = {
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEEE, dd-MMM-yy HH:mm:ss zzz",
            "EEE MMM d HH:mm:ss yyyy"
        };
        for (String p : patterns) {
            try {
                java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat(p, Locale.US);
                fmt.setTimeZone(java.util.TimeZone.getTimeZone("GMT"));
                java.util.Date d = fmt.parse(s);
                if (d != null && d.getTime() > 0L) return d.getTime();
            } catch (Exception ignored) { }
        }
        return 0L;
    }

    static JSONObject uploadBackup(String baseUrl, String username, String password, String jsonBody) throws Exception {
        return uploadBackup(baseUrl, username, password, jsonBody, false);
    }

    static JSONObject uploadBackup(String baseUrl, String username, String password, String jsonBody,
                                   boolean allowLoopbackForTest) throws Exception {
        if (jsonBody == null || jsonBody.isEmpty()) throw new IOException("备份数据为空");
        URI fileUri = resolveBackupUri(baseUrl, allowLoopbackForTest);
        OkHttpClient client = client(allowLoopbackForTest);
        String auth = basicAuthHeader(username, password);
        byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);

        int code = putOnce(client, fileUri, auth, payload);
        if (code == 409 || code == 404) {
            // Try creating the parent directory once (e.g., /dav/hongguo/) and retry PUT
            URI dirUri = parentCollectionUri(fileUri);
            Request.Builder mkcol = new Request.Builder()
                .url(dirUri.toASCIIString())
                .method("MKCOL", RequestBody.create(new byte[0], null))
                .header("User-Agent", TvBoxHttp.BROWSER_UA);
            if (!auth.isEmpty()) mkcol.header("Authorization", auth);
            try (Response ignored = client.newCall(mkcol.build()).execute()) {}
            code = putOnce(client, fileUri, auth, payload);
        }
        if (code == 401 || code == 403) {
            throw new IOException("WebDAV 上传鉴权失败（HTTP " + code + "），请检查用户名与应用密码");
        }
        if (code < 200 || code >= 300) {
            throw new IOException("WebDAV 上传失败（HTTP " + code + "），请确认目录存在且可写");
        }
        return new JSONObject()
            .put("ok", true)
            .put("bytes", payload.length)
            .put("targetUrl", fileUri.toASCIIString());
    }

    private static int putOnce(OkHttpClient client, URI fileUri, String auth, byte[] payload) throws IOException {
        Request.Builder put = new Request.Builder()
            .url(fileUri.toASCIIString())
            .put(RequestBody.create(payload, JSON_MEDIA))
            .header("User-Agent", TvBoxHttp.BROWSER_UA);
        if (!auth.isEmpty()) put.header("Authorization", auth);
        try (Response resp = client.newCall(put.build()).execute()) {
            return resp.code();
        }
    }

    static JSONObject downloadBackup(String baseUrl, String username, String password) throws Exception {
        return downloadBackup(baseUrl, username, password, false);
    }

    static JSONObject downloadBackup(String baseUrl, String username, String password,
                                     boolean allowLoopbackForTest) throws Exception {
        URI fileUri = resolveBackupUri(baseUrl, allowLoopbackForTest);
        OkHttpClient client = client(allowLoopbackForTest);
        String auth = basicAuthHeader(username, password);
        Request.Builder get = new Request.Builder()
            .url(fileUri.toASCIIString())
            .get()
            .header("User-Agent", TvBoxHttp.BROWSER_UA);
        if (!auth.isEmpty()) get.header("Authorization", auth);

        try (Response resp = client.newCall(get.build()).execute()) {
            int code = resp.code();
            if (code == 401 || code == 403) {
                throw new IOException("WebDAV 下载鉴权失败（HTTP " + code + "），请检查用户名与应用密码");
            }
            if (code == 404) {
                throw new IOException("云端尚未找到备份文件（" + DEFAULT_FILENAME + "），请先上传备份");
            }
            if (code < 200 || code >= 300) {
                throw new IOException("WebDAV 下载失败（HTTP " + code + "）");
            }
            ResponseBody body = resp.body();
            if (body == null) throw new IOException("云端备份内容为空");
            ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
            try (InputStream in = body.byteStream()) {
                byte[] buf = new byte[8192];
                int total = 0, n;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_DOWNLOAD_BYTES) throw new IOException("云端备份文件超过 4 MB 上限");
                    out.write(buf, 0, n);
                }
            }
            String text = new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) throw new IOException("云端备份文件为空");
            try {
                return new JSONObject(text);
            } catch (JSONException e) {
                throw new IOException("云端备份 JSON 格式无效");
            }
        }
    }
}
