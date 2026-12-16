package io.github.jackotom.hongguo.android;

import android.app.DownloadManager;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.webkit.JavascriptInterface;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import org.json.*;

final class NativeBridge {
    private final MainActivity activity;
    private volatile boolean closed;
    private final LibraryStore store;
    private final DownloadManager downloads;
    private final SourceService sources;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16));
    // Page races have their own bounded lane and never queue behind media preparation.
    private final ThreadPoolExecutor httpWorker = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8));
    private final ConcurrentHashMap<String, FutureTask<Void>> httpRequests = new ConcurrentHashMap<>();
    // Registered playback metadata never queues behind a media download or login.
    private final ThreadPoolExecutor modelWorker = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, new SynchronousQueue<>());
    private final ConcurrentHashMap<String, RegisteredPlaybackModel> modelCalls = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, FutureTask<Void>> modelTasks = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor downloadWorker = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(4));
    // Slow search/registration must not occupy playback's request workers.
    // No queued searches: reject overload promptly rather than exceed the JS deadline.
    private final ThreadPoolExecutor searchWorker = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, new SynchronousQueue<>());
    // Login/cloud control never occupies source or media request workers.
    private final ThreadPoolExecutor accountWorker = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new SynchronousQueue<>());
    private static final Set<String> METHODS = new HashSet<>(Arrays.asList("getInfo", "httpGet", "cancelHttp", "appRequest", "appDeviceIdentity", "appEpisodeList", "appRegisteredModel", "appResolveResult", "getLibrary", "getSeriesHistory", "removeHistory", "removeHistoryBatch", "clearHistory", "toggleFavorite", "play", "download", "downloadBatch", "getBatchDownloadStatus", "cancelBatchDownload", "getDownloads", "deleteDownload", "playDownload", "getPlaybackCache", "clearPlaybackCache", "getPlaybackConfig", "refreshPlaybackConfig", "getPlaybackOptions", "setPlaybackOptions", "getSearchHistory", "addSearchHistory", "removeSearchHistory", "clearSearchHistory", "searchQuery", "openExternal", "resetPlaybackIdentity", "getAccount", "officialSendCode", "officialLoginSMS", "officialVerifyMFA", "officialCancelLogin", "officialLogout", "officialSync", "officialImportGuest", "officialWebQrcode", "officialWebPoll", "officialWebLogout", "officialWebCancel", "getAnnouncements", "getDramaRadar", "searchNewReleases", "homeFeed", "seriesReviews", "mergeDownloads", "getMergedVideos", "deleteMergedVideo", "playMergedVideo", "sourceService", "showKeyboard", "hideKeyboard", "promptTextInput", "getTvCastReceiver", "setTvCastReceiver"));
    private final BatchDownloadQueue.Listener batchListener = this::emitBatchDownloadStatus;
    NativeBridge(MainActivity activity) {
        this.activity = activity;
        store = new LibraryStore(activity);
        downloads = (DownloadManager) activity.getSystemService(Context.DOWNLOAD_SERVICE);
        sources = SourceService.shared(activity);
        PlaybackSources.share(sources);
        BatchDownloadQueue.shared(activity).attachListener(batchListener);
    }
    @JavascriptInterface public void postMessage(String message) {
        if (message == null || message.length() > 256 * 1024 || message.getBytes(StandardCharsets.UTF_8).length > 256 * 1024) return;
        final JSONObject request;
        final Object id;
        final String method;
        final JSONObject params;
        try {
            request = new JSONObject(message); id = request.get("id"); method = request.getString("method");
            if (!(id instanceof String || id instanceof Number) || String.valueOf(id).length() > 128 || !METHODS.contains(method)) throw new JSONException("请求无效");
            params = request.optJSONObject("params") == null ? new JSONObject() : request.getJSONObject("params");
        } catch (JSONException error) { return; }
        activity.runOnUiThread(() -> {
            if (closed || !activity.trusted()) return;
            // Announcements are optional and may stall in system DNS. Keep them out of
            // playback/control workers, including after a WebView reload.
            if (method.equals("getAnnouncements")) {
                AnnouncementRequests.fetch(result -> respond(id, result, null));
                return;
            }
            if (method.equals("getDramaRadar")) {
                boolean force = params.optBoolean("force", false);
                DramaRadarRequests.fetch(activity, force, result -> respond(id, result, null));
                return;
            }
            if (method.equals("getPlaybackConfig")) {
                respond(id, PlaybackRuntimeConfig.statusJson(), null);
                return;
            }
            if (method.equals("refreshPlaybackConfig")) {
                Thread t = new Thread(() -> {
                    if (closed) return;
                    try {
                        respond(id, PlaybackRuntimeConfig.refreshManual(), null);
                    } catch (Exception error) {
                        respond(id, null, error.getMessage() == null ? "线路配置更新失败，请稍后重试" : error.getMessage());
                    }
                }, "hongguo-runtime-manual");
                t.setDaemon(true);
                t.start();
                return;
            }
            // Control callbacks never enter a network queue; only registered page IDs are cancellable.
            if (method.equals("cancelHttp")) {
                Object requestId = params.opt("requestId");
                boolean cancelled = requestId instanceof String && (cancelHttp((String) requestId) | cancelRegisteredModel((String) requestId));
                try { respond(id, new JSONObject().put("cancelled", cancelled), null); } catch (JSONException ignored) { }
                return;
            }
            // Cancellation closes the active account socket immediately, never behind MFA polling.
            if (method.equals("officialCancelLogin")) {
                try { respond(id, "background".equals(params.optString("reason")) ? AccountSync.get().suspendLogin() : AccountSync.get().cancelLogin(), null); } catch (Exception error) { respond(id, null, "取消登录未完成，请重试"); }
                return;
            }
            if (method.equals("httpGet")) { startHttp(id, params); return; }
            if (method.equals("appRegisteredModel")) { startRegisteredModel(id, params); return; }
            // Completion callbacks must not wait behind HTTP or full-media preparation.
            if (method.equals("appResolveResult")) {
                try { handle(id, method, params); } catch (Exception error) { respond(id, null, "分集结果不匹配"); }
                return;
            }
            final AccountSync.Selection favoriteSelection;
            final LibraryStore favoriteStore;
            if (method.equals("toggleFavorite")) {
                try {
                    favoriteSelection = AccountSync.get().captureSelection();
                    favoriteStore = new LibraryStore(activity);
                    AccountSync.get().requireCurrent(favoriteSelection);
                } catch (Exception error) { respond(id, null, "账号正在切换，请稍后重试收藏"); return; }
            } else { favoriteSelection = null; favoriteStore = null; }
            ThreadPoolExecutor executor = method.startsWith("official") ? accountWorker : method.equals("searchQuery") || method.equals("searchNewReleases") || method.equals("homeFeed") || method.equals("appEpisodeList") ? searchWorker : method.equals("download") ? downloadWorker : worker;
            try { executor.execute(() -> { try (AutoCloseable updateLease = (method.equals("download") || method.equals("playDownload")) ? UpdateInstallCheckpoint.operation() : null) { handle(id, method, params, favoriteStore, favoriteSelection); } catch (Exception error) { respond(id, null, error.getMessage() == null ? "操作未成功，请重试" : error.getMessage()); } }); }
            catch (RejectedExecutionException error) { respond(id, null, "请求较多，请稍后重试"); }
        });
    }
    /** One anonymous registered identity per process for the WebView signing chain;
     *  the model endpoints reject synthetic device ids with empty 200s. */
    private volatile JSONObject cachedDeviceIdentity;
    private void startDeviceIdentity(Object id) {
        JSONObject cached = cachedDeviceIdentity;
        if (cached != null) { respond(id, cached, null); return; }
        try {
            worker.execute(() -> {
                if (closed) return;
                try {
                    OfficialApiClient client = new OfficialApiClient(OfficialApiClient.newSession(), new OfficialTransport());
                    try {
                        client.deadlineNanos(System.nanoTime() + 8_000_000_000L);
                        client.registerDevice();
                        JSONObject session = client.session();
                        String deviceId = session.optString("device_id"), installId = session.optString("install_id");
                        if (!OfficialApiClient.validID(deviceId) || !OfficialApiClient.validID(installId)) throw new Exception();
                        JSONObject identity = new JSONObject().put("device_id", deviceId).put("install_id", installId);
                        cachedDeviceIdentity = identity;
                        respond(id, identity, null);
                    } finally { client.close(); }
                } catch (Exception failure) {
                    respond(id, null, "设备登记未完成，请稍后重试");
                }
            });
        } catch (RejectedExecutionException busy) { respond(id, null, "设备登记繁忙，请稍后重试"); }
    }
    /** The complete numeric episode list for a page that only previews its accessible episodes.
     *  params: {seriesId, webIds?} — the official ids of those episodes stay bound to their order. */
    private JSONObject episodeList(JSONObject params) throws Exception {
        Object rawId = params.opt("seriesId");
        JSONArray ids = params.optJSONArray("webIds");
        if (!(rawId instanceof String) || !((String) rawId).matches("[0-9]{1,30}") || params.length() > 2
            || (params.has("webIds") && ids == null) || (ids != null && ids.length() > 2000)) throw new java.io.IOException("剧集请求信息无效");
        List<String> webIds = new ArrayList<>();
        for (int i = 0; ids != null && i < ids.length(); i++) {
            Object value = ids.opt(i);
            if (!(value instanceof String) || !((String) value).matches(SiteCatalog.WEB_ID)) throw new java.io.IOException("分集请求信息无效");
            webIds.add((String) value);
        }
        return SiteCatalog.completeFromWebIds((String) rawId, webIds, System.nanoTime() + 20_000_000_000L);
    }
    private void startRegisteredModel(Object id, JSONObject params) {
        final String key = String.valueOf(id), vid;
        try { vid = RegisteredPlaybackModel.requestedVid(params); }
        catch (Exception invalid) { respondHttpError(id, "分集请求信息无效", "INVALID_INPUT"); return; }
        if (closed) return;
        final RegisteredPlaybackModel operation = new RegisteredPlaybackModel();
        if (modelCalls.putIfAbsent(key, operation) != null) { operation.close(); respondHttpError(id, "片源请求编号重复", "INVALID_INPUT"); return; }
        FutureTask<Void> task = new FutureTask<Void>(() -> {
            JSONObject result = null; String error = null, code = null;
            try { result = operation.fetch(vid); }
            catch (Exception failure) {
                code = failure instanceof java.net.SocketTimeoutException ? "ETIMEDOUT" : failure instanceof java.io.InterruptedIOException ? "ERR_CANCELED" : failure instanceof RegisteredPlaybackModel.ModelError ? ((RegisteredPlaybackModel.ModelError) failure).code : "APP_INVALID_RESPONSE";
                error = code.equals("ETIMEDOUT") ? "App片源登记和取源超时，请重试" : code.equals("ERR_CANCELED") ? "App片源请求已取消" : failure instanceof RegisteredPlaybackModel.ModelError ? failure.getMessage() : "App片源登记或取源未完成，请重试";
            }
            final JSONObject ready = result; final String message = error, errorCode = code;
            activity.runOnUiThread(() -> {
                try {
                    // An expired successful model is stale, but its terminal timeout
                    // must still reach the live caller instead of waiting for its RPC timer.
                    if (!closed && (message != null || operation.current()) && modelCalls.get(key) == operation) {
                        JSONObject response = new JSONObject().put("id", id).put("result", ready == null ? JSONObject.NULL : ready).put("error", message == null ? JSONObject.NULL : message);
                        if (errorCode != null) response.put("errorCode", errorCode);
                        activity.script(callbackScript(response));
                    }
                } catch (JSONException ignored) { }
                finally { modelCalls.remove(key, operation); operation.close(); }
            });
            return null;
        }) { @Override protected void done() { modelTasks.remove(key, this); } };
        modelTasks.put(key, task);
        if (closed || modelCalls.get(key) != operation) { cancelRegisteredModel(key); return; }
        try { modelWorker.execute(task); }
        catch (RejectedExecutionException busy) { modelTasks.remove(key, task); modelCalls.remove(key, operation); operation.close(); task.cancel(true); respondHttpError(id, "片源请求较多，请稍后重试", "ETIMEDOUT"); }
    }
    private boolean cancelRegisteredModel(String id) {
        RegisteredPlaybackModel operation = modelCalls.remove(id); FutureTask<Void> task = modelTasks.remove(id);
        if (operation != null) operation.close(); if (task != null) task.cancel(true);
        return operation != null || task != null;
    }
    private void closeRegisteredModels() {
        for (String id : new ArrayList<>(modelCalls.keySet())) cancelRegisteredModel(id);
        for (FutureTask<Void> task : modelTasks.values()) task.cancel(true);
        modelCalls.clear(); modelTasks.clear(); modelWorker.shutdownNow();
    }
    private static long httpInteger(JSONObject params, String key, long fallback) throws Exception {
        if (!params.has(key)) return fallback;
        Object value = params.opt(key);
        if (!(value instanceof Number)) throw new Exception("页面请求等待期限无效");
        double number = ((Number) value).doubleValue();
        if (!Double.isFinite(number) || number != Math.rint(number) || number < 1 || number > 9007199254740991d) throw new Exception("页面请求等待期限无效");
        return ((Number) value).longValue();
    }
    private void startHttp(Object id, JSONObject params) {
        final String key = String.valueOf(id), url;
        final long deadline;
        try {
            url = LibraryStore.text(params, "url", 4096);
            deadline = NetworkGuard.pageDeadline(httpInteger(params, "timeoutMs", 25000), httpInteger(params, "deadlineMs", 0));
        } catch (Exception error) {
            respondHttpError(id, error.getMessage(), error instanceof java.net.SocketTimeoutException ? "ETIMEDOUT" : "INVALID_INPUT");
            return;
        }
        FutureTask<Void> task = new FutureTask<Void>(() -> {
            try {
                if (closed) return null;
                NetworkGuard.Reply reply = NetworkGuard.get(url, deadline);
                if (!Thread.currentThread().isInterrupted()) respond(id, new JSONObject().put("body", reply.body).put("status", reply.status).put("url", reply.url), null);
            } catch (Exception error) {
                String code = Thread.currentThread().isInterrupted() ? "ERR_CANCELED" :
                    error instanceof java.net.SocketTimeoutException || System.nanoTime() >= deadline ? "ETIMEDOUT" :
                    error instanceof java.io.InterruptedIOException ? "ERR_CANCELED" : null;
                respondHttpError(id, error.getMessage() == null ? "页面请求未成功，请重试" : error.getMessage(), code);
            }
            return null;
        }) {
            @Override protected void done() { httpRequests.remove(key, this); httpWorker.remove(this); }
        };
        if (closed) { task.cancel(true); return; }
        if (httpRequests.putIfAbsent(key, task) != null) { respondHttpError(id, "页面请求编号重复", "INVALID_INPUT"); return; }
        try { httpWorker.execute(task); }
        catch (RejectedExecutionException error) { task.cancel(true); respondHttpError(id, "页面请求较多，请稍后重试", null); }
    }
    private boolean cancelHttp(String id) {
        FutureTask<Void> task = httpRequests.remove(id);
        return task != null && task.cancel(true);
    }
    private void closeHttp() {
        for (FutureTask<Void> task : httpRequests.values()) task.cancel(true);
        httpRequests.clear();
        httpWorker.shutdownNow();
    }
    private void respondHttpError(Object id, String message, String code) {
        if (closed) return;
        try {
            JSONObject response = new JSONObject().put("id", id).put("result", JSONObject.NULL).put("error", message == null ? "页面请求未成功，请重试" : message);
            if (code != null) response.put("errorCode", code);
            final String source = callbackScript(response);
            activity.runOnUiThread(() -> { if (!closed) activity.script(source); });
        } catch (JSONException ignored) { }
    }
    private JSONObject currentSeriesHistory(JSONObject params) throws Exception {
        Object raw = params.opt("seriesId");
        if (!(raw instanceof String) || !((String) raw).matches("[0-9]{6,30}")) throw new JSONException("剧集身份无效");
        AccountSync.Selection selection = AccountSync.get().captureSelection();
        String before = AccountSync.get().ownerStamp();
        JSONObject row = new LibraryStore(activity).seriesHistory((String) raw);
        AccountSync.get().requireCurrent(selection);
        if (!before.equals(AccountSync.get().ownerStamp())) throw new JSONException("账号已切换，请重新读取本剧进度");
        return new JSONObject().put("owner", before).put("history", row == null ? JSONObject.NULL : row);
    }
    private JSONObject currentLibrary() throws Exception {
        AccountSync.Selection selection = AccountSync.get().captureSelection();
        String before = AccountSync.get().ownerStamp();
        JSONObject result = new LibraryStore(activity).library();
        AccountSync.get().requireCurrent(selection);
        if (!before.equals(AccountSync.get().ownerStamp())) throw new JSONException("账号已切换，请重新读取记录");
        return result.put("owner", before);
    }
    /** One fresh anonymous identity per lookup; the new-release endpoint needs no account. */
    private JSONObject newReleases(JSONObject params) throws Exception {
        int pages = Math.max(1, Math.min(2, params == null ? 1 : params.optInt("pages", 1)));
        long deadline = System.nanoTime() + 20_000_000_000L;
        try (OfficialApiClient client = new OfficialApiClient(OfficialApiClient.newSession())) {
            client.deadlineNanos(deadline);
            client.registerDevice();
            return new JSONObject().put("items", NewReleaseCatalog.fetch(client, pages, deadline));
        }
    }
    private static final String[] COVER_HOSTS = {".fqnovelpic.com", ".byteimg.com", ".fqnovelstatic.com"};
    private static final int COVER_CACHE_MAX_BYTES = BuildConfig.IS_TV ? 4 * 1024 * 1024 : 6 * 1024 * 1024;
    private static final android.util.LruCache<String, byte[]> COVER_CACHE = new android.util.LruCache<String, byte[]>(COVER_CACHE_MAX_BYTES) {
        @Override protected int sizeOf(String key, byte[] value) { return value == null ? 0 : value.length; }
    };
    private static boolean isTrustedCoverHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String lower = host.toLowerCase(Locale.ROOT);
        for (String suffix : COVER_HOSTS) if (lower.endsWith(suffix)) return true;
        return false;
    }
    /** Transparent WebView cover proxy for official Byte-CDN hosts (HEIC/oversized -> <=480px JPEG).
     *  Replaces eager Base64 inlining so feed responses return immediately and TV WebViews do not
     *  hold megabytes of Base64 strings in JS heap. */
    static boolean handlesCoverProxy(Uri url) {
        return url != null && "https".equalsIgnoreCase(url.getScheme()) && isTrustedCoverHost(url.getHost());
    }
    static void trimCoverCache(int level) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) COVER_CACHE.evictAll();
        else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE) COVER_CACHE.trimToSize(COVER_CACHE_MAX_BYTES / 2);
    }
    static android.webkit.WebResourceResponse loadCoverResponse(Uri url) {
        if (!handlesCoverProxy(url)) return null;
        String key = url.toString();
        byte[] jpeg = COVER_CACHE.get(key);
        if (jpeg == null) {
            jpeg = transcodeCoverJpeg(key);
            if (jpeg == null || jpeg.length == 0) return null;
            if (jpeg.length <= 512 * 1024) COVER_CACHE.put(key, jpeg);
        }
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "public, max-age=86400");
        headers.put("Access-Control-Allow-Origin", "*");
        return new android.webkit.WebResourceResponse("image/jpeg", null, 200, "OK", headers, new java.io.ByteArrayInputStream(jpeg));
    }
    private static byte[] transcodeCoverJpeg(String url) {
        try {
            byte[] bytes = downloadCover(url);
            android.graphics.Bitmap bitmap = bytes == null ? null : decodeCover(bytes);
            if (bitmap == null) {
                String twin = CoverVariants.webp(url);
                if (twin != null) {
                    byte[] retry = downloadCover(twin);
                    bitmap = retry == null ? null : decodeCover(retry);
                }
            }
            if (bitmap == null) {
                String publicTwin = CoverVariants.publicWebp(url);
                if (publicTwin != null) {
                    byte[] retry = downloadCover(publicTwin);
                    bitmap = retry == null ? null : decodeCover(retry);
                }
            }
            if (bitmap == null) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream(24576);
            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 78, out);
            bitmap.recycle();
            return out.toByteArray();
        } catch (Throwable ignored) { return null; }
    }
    private static volatile okhttp3.OkHttpClient coverHttpClient;
    private static final ConcurrentHashMap<String, CoverDnsEntry> COVER_DNS_CACHE = new ConcurrentHashMap<>();
    private static final class CoverDnsEntry {
        final List<java.net.InetAddress> addresses;
        final long expiresAt;
        CoverDnsEntry(List<java.net.InetAddress> addresses, long expiresAt) {
            this.addresses = addresses;
            this.expiresAt = expiresAt;
        }
    }
    private static okhttp3.OkHttpClient coverClient() {
        okhttp3.OkHttpClient existing = coverHttpClient;
        if (existing != null) return existing;
        synchronized (NativeBridge.class) {
            if (coverHttpClient == null) {
                coverHttpClient = new okhttp3.OkHttpClient.Builder()
                    .proxy(java.net.Proxy.NO_PROXY)
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .retryOnConnectionFailure(true)
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(8, TimeUnit.SECONDS)
                    .dns(host -> {
                        String key = host == null ? "" : host.toLowerCase(Locale.ROOT);
                        long now = System.nanoTime();
                        CoverDnsEntry cached = COVER_DNS_CACHE.get(key);
                        if (cached != null && now < cached.expiresAt) return cached.addresses;
                        try {
                            java.net.InetAddress[] resolved = NetworkGuard.sourceAddresses(
                                new java.net.URI("https://" + key), now + 6_000_000_000L);
                            List<java.net.InetAddress> list = Collections.unmodifiableList(Arrays.asList(resolved));
                            if (COVER_DNS_CACHE.size() > 32) COVER_DNS_CACHE.clear();
                            COVER_DNS_CACHE.put(key, new CoverDnsEntry(list, now + 300_000_000_000L));
                            return list;
                        } catch (Exception error) {
                            throw new java.net.UnknownHostException("封面域名解析失败");
                        }
                    })
                    .build();
            }
            return coverHttpClient;
        }
    }
    private static byte[] downloadCover(String url) {
        String current = url;
        for (int hops = 0; hops < 3; hops++) {
            try {
                java.net.URI uri = new java.net.URI(current);
                if (!"https".equalsIgnoreCase(uri.getScheme()) || !isTrustedCoverHost(uri.getHost())) return null;
                okhttp3.Request req = new okhttp3.Request.Builder()
                    .url(uri.toASCIIString())
                    .header("User-Agent", NetworkGuard.UA)
                    .header("Accept", "image/webp,image/apng,image/*,*/*;q=0.8")
                    .build();
                try (okhttp3.Response response = coverClient().newCall(req).execute()) {
                    int status = response.code();
                    if (status >= 300 && status < 400) {
                        String next = response.header("Location");
                        if (next == null || next.trim().isEmpty()) return null;
                        current = uri.resolve(next.trim()).toASCIIString();
                        continue;
                    }
                    if (status != 200 || response.body() == null) return null;
                    okhttp3.ResponseBody body = response.body();
                    if (body.contentLength() > 3_000_000L) return null;
                    try (java.io.InputStream input = body.byteStream()) {
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream(32768);
                        byte[] buffer = new byte[16384];
                        int read;
                        while ((read = input.read(buffer)) > 0) {
                            if (bytes.size() + read > 3_000_000) return null;
                            bytes.write(buffer, 0, read);
                        }
                        return bytes.toByteArray();
                    }
                }
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }
    /** HEIF needs ImageDecoder (API 28+), but some tv ROMs deny it via hidden-api enforcement
     *  (linking throws NoSuchMethodError, an Error, not an Exception). Every failure — including
     *  those — falls back to BitmapFactory, which decodes the CDN's webp twin on any API level. */
    private static android.graphics.Bitmap decodeCover(byte[] bytes) {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                android.graphics.Bitmap bitmap = android.graphics.ImageDecoder.decodeBitmap(
                    android.graphics.ImageDecoder.createSource(bytes),
                    (decoder, info, source) -> {
                        int width = info.getSize().getWidth();
                        if (width > 480) decoder.setTargetSampleSize(Math.max(1, width / 480));
                    });
                if (bitmap != null) return bitmap;
            } catch (Throwable ignored) { /* fall through to BitmapFactory */ }
        }
        android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= 480) sample *= 2;
        android.graphics.BitmapFactory.Options options = new android.graphics.BitmapFactory.Options();
        options.inSampleSize = sample;
        return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }
    private final java.util.concurrent.atomic.AtomicBoolean mergeBusy = new java.util.concurrent.atomic.AtomicBoolean(false);
    private static JSONObject rowById(JSONArray records, long downloadId) {
        for (int at = 0; at < records.length(); at++) {
            JSONObject row = records.optJSONObject(at);
            if (row != null && row.optLong("id", -1) == downloadId) return row;
        }
        return null;
    }
    private void handle(Object id, String method, JSONObject params) throws Exception { handle(id, method, params, null, null); }
    private void handle(Object id, String method, JSONObject params, LibraryStore favoriteStore, AccountSync.Selection favoriteSelection) throws Exception {
        if (closed) return;
        switch (method) {
            case "getAccount": respond(id, AccountSync.get().getAccount(), null); break;
            case "officialSendCode": respond(id, AccountSync.get().sendCode(params), null); break;
            case "officialLoginSMS": respond(id, AccountSync.get().loginSMS(params), null); break;
            case "officialVerifyMFA": respond(id, AccountSync.get().verifyMfa(), null); break;
            case "officialLogout": respond(id, AccountSync.get().logout(), null); break;
            case "officialSync": respond(id, AccountSync.get().syncNow(), null); break;
            case "officialImportGuest": respond(id, AccountSync.get().importGuest(), null); break;
            case "officialWebQrcode": respond(id, AccountSync.get().webQrcode(), null); break;
            case "officialWebPoll": respond(id, AccountSync.get().webPoll(), null); break;
            case "officialWebLogout": respond(id, AccountSync.get().webLogout(), null); break;
            case "officialWebCancel": respond(id, AccountSync.get().webCancel(), null); break;
            case "searchNewReleases": respond(id, newReleases(params), null); break;
            case "homeFeed": {
                int offset = params == null ? 0 : Math.max(0, params.optInt("offset", 0));
                String sessionId = params == null ? "" : LibraryStore.text(params, "sessionId", NewReleaseCatalog.MAX_SESSION_LEN);
                String mode = params == null ? "category" : params.optString("mode", "category");
                String board = params == null ? "hot-drama" : params.optString("board", "hot-drama");
                String genre = params == null ? "short_play" : params.optString("genre", "short_play");
                String sort = params == null ? "hot_score" : params.optString("sort", "hot_score");
                String theme = params == null ? "" : params.optString("theme", "");
                if (!genre.matches("[a-z_]{1,30}")) genre = "short_play";
                long deadline = System.nanoTime() + 20_000_000_000L;
                try (OfficialApiClient client = new OfficialApiClient(OfficialApiClient.newSession())) {
                    client.deadlineNanos(deadline);
                    client.registerDevice();
                    JSONObject result = NewReleaseCatalog.feed(client, mode, board, genre, sort, theme, offset, sessionId);
                    respond(id, result, null);
                }
                break;
            }
            case "getPlaybackOptions": respond(id, PlayerOptions.read(activity), null); break;
            case "setPlaybackOptions": respond(id, PlayerOptions.update(activity, params), null); break;
            case "getTvCastReceiver": respond(id, TvCastReceiver.statusJson(activity), null); break;
            case "setTvCastReceiver": respond(id, TvCastReceiver.setEnabled(activity, params.optBoolean("enabled", true)), null); break;
            case "getSearchHistory": respond(id, store.searchHistory(), null); break;
            case "addSearchHistory": respond(id, store.addSearchHistory(params), null); break;
            case "removeSearchHistory": respond(id, store.removeSearchHistory(params), null); break;
            case "clearSearchHistory": respond(id, store.clearSearchHistory(), null); break;
            case "searchQuery": respond(id, SearchClient.search(activity, params), null); break;
            case "getInfo": respond(id, new JSONObject().put("version", BuildConfig.VERSION_NAME).put("isTv", BuildConfig.IS_TV).put("platform", "android").put("sourceService", true).put("iptvBootToLive", IptvStore.shared(activity).bootToLive()), null); break;
            case "sourceService": sourceService(id, params); break;
            case "resetPlaybackIdentity": {
                boolean discarded = RegisteredPlaybackModel.resetSharedIdentity();
                respond(id, new JSONObject().put("reset", true).put("discarded", discarded), null);
                break;
            }
            case "appRequest": respond(id, AppTransport.request(params), null); break;
            case "appDeviceIdentity": startDeviceIdentity(id); break;
            case "appEpisodeList": respond(id, episodeList(params), null); break;
            case "appResolveResult": PlaybackSources.result(params); respond(id, new JSONObject().put("accepted", true), null); break;
            // Library reads remain on-device; the retired sync account is not selected.
            case "getLibrary": respond(id, currentLibrary(), null); break;
            case "getSeriesHistory": respond(id, currentSeriesHistory(params), null); break;
            case "removeHistory": {
                // 观看记录单条删除：返回删除后的最新库视图。
                String seriesId = params == null ? "" : LibraryStore.text(params, "seriesId", 30);
                new LibraryStore(activity).removeHistory(seriesId);
                respond(id, currentLibrary(), null);
                break;
            }
            case "removeHistoryBatch": {
                JSONArray ids = params == null ? null : params.optJSONArray("seriesIds");
                new LibraryStore(activity).removeHistoryBatch(ids);
                respond(id, currentLibrary(), null);
                break;
            }
            case "clearHistory": {
                new LibraryStore(activity).clearHistory();
                respond(id, currentLibrary(), null);
                break;
            }
            case "toggleFavorite": AccountSync.get().requireCurrent(favoriteSelection); if (favoriteStore == null) throw new JSONException("收藏操作缺少账号归属"); favoriteStore.toggle(LibraryStore.series(params.getJSONObject("series"))); respond(id, currentLibrary(), null); break;
            case "getDownloads": respond(id, downloadRows(), null); break;
            case "mergeDownloads": {
                final String seriesId = LibraryStore.text(params, "seriesId", 30);
                if (!seriesId.matches("\\d{1,30}")) throw new Exception("剧集编号无效");
                if (!mergeBusy.compareAndSet(false, true)) { respond(id, null, "已有一次合并正在进行，请等待完成"); break; }
                final JSONArray records = store.downloads();
                worker.execute(() -> {
                    File merged = null;
                    File target = null;
                    try {
                        java.util.List<MergeDownloads.Source> sources = MergeDownloads.collect(activity, records, seriesId);
                        File directory = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                        if (directory == null || (!directory.isDirectory() && !directory.mkdirs())) throw new Exception("下载目录尚未准备");
                        merged = File.createTempFile("merge-", ".mp4", directory);
                        Mp4Concat.concat(sources.stream().map(source -> source.file).collect(java.util.stream.Collectors.toList()), merged);
                        JSONObject sourceRow = rowById(records, sources.get(0).id);
                        if (sourceRow == null) throw new Exception("合并来源记录缺失，请刷新后重试");
                        JSONObject series = LibraryStore.series(sourceRow.getJSONObject("series"));
                        JSONObject episode = LibraryStore.episode(sourceRow.getJSONObject("episode"));
                        target = MergeDownloads.relocate(directory, merged, seriesId);
                        merged = null;
                        long recordId = System.currentTimeMillis();
                        while (store.mergedVideo(recordId) != null) recordId++;
                        store.addMergedVideo(recordId, series, episode, sources.size(), target.getName());
                        target = null;
                        respond(id, new JSONObject().put("merged", true).put("id", recordId).put("episodes", sources.size()).put("title", series.getString("title")), null);
                    } catch (Exception error) {
                        if (target != null && target.exists() && !target.delete()) { /* The orphan is ignored; its record was never written. */ }
                        respond(id, null, error.getMessage() == null ? "合并未完成，请重试" : error.getMessage());
                    } finally {
                        mergeBusy.set(false);
                        if (merged != null && merged.exists() && !merged.delete()) { /* A stale temporary is cleaned up by the next merge. */ }
                    }
                });
                break;
            }
            case "getMergedVideos": {
                JSONArray rows = store.mergedVideos(), listing = new JSONArray();
                java.io.File directory = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i); if (row == null) continue;
                    java.io.File file = LibraryStore.mergedFile(directory, row);
                    listing.put(new JSONObject().put("id", row.getLong("id")).put("title", row.optString("title")).put("seriesId", row.optString("seriesId"))
                        .put("episodes", row.optInt("episodes")).put("status", file == null ? "missing" : "success").put("bytes", file == null ? 0 : file.length()));
                }
                respond(id, listing, null); break;
            }
            case "deleteMergedVideo": {
                long mergedId = DownloadDeletion.confirmedId(params);
                JSONObject row = store.mergedVideo(mergedId);
                if (row == null) throw new Exception("合并记录不存在，请刷新后重试");
                java.io.File target = LibraryStore.mergedFile(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), row);
                if (target != null && !LegacyFiles.deleteIfExists(target))
                    throw new Exception("合并视频文件删除未完成，请重试");
                store.finishMergedVideo(mergedId);
                respond(id, new JSONObject().put("id", mergedId).put("deleted", true), null); break;
            }
            case "playMergedVideo": {
                long mergedId = params.optLong("id", -1);
                JSONObject row = store.mergedVideo(mergedId);
                if (row == null) throw new Exception("合并记录不存在，请刷新后重试");
                java.io.File file = LibraryStore.mergedFile(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), row);
                if (file == null) throw new Exception("合并视频文件已被移除");
                JSONObject series = LibraryStore.series(row.getJSONObject("series")), episode = LibraryStore.episode(row.getJSONObject("episode"));
                play(id, series, episode, new JSONArray().put(episode), Uri.fromFile(file).toString(), true, params);
                break;
            }
            case "deleteDownload": {
                DownloadDeletion.confirmedId(params);
                Object owner=new Object();
                try {
                    UpdateInstallCheckpoint.prepareDownloadDeletion(activity,owner);
                    respond(id,DownloadDeletion.delete(store,activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),new DownloadDeletion.Provider() {
                        public DownloadDeletion.Record query(long downloadId) throws Exception {
                            if(downloads==null)throw new java.io.IOException("系统下载服务暂不可用，请重试");
                            try(Cursor cursor=downloads.query(new DownloadManager.Query().setFilterById(downloadId))) {
                                if(cursor==null)throw new java.io.IOException("系统下载状态读取未完成，请重试");
                                if(!cursor.moveToFirst())return null;
                                if(cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID))!=downloadId)throw new java.io.IOException("系统下载身份不一致");
                                int uriColumn=cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI),descriptionColumn=cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_DESCRIPTION);
                                return new DownloadDeletion.Record(cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),cursor.isNull(uriColumn)?null:cursor.getString(uriColumn),cursor.isNull(descriptionColumn)?null:cursor.getString(descriptionColumn));
                            }
                        }
                        public int remove(long downloadId) {return downloads.remove(downloadId);}
                    },params),null);
                } finally {UpdateInstallCheckpoint.release(owner);}
                break;
            }
            case "getPlaybackCache": respond(id, PlaybackCache.get(activity).status(), null); break;
            case "clearPlaybackCache": respond(id, PlaybackCache.get(activity).clear(), null); break;
            case "seriesReviews": {
                String sid = params.optString("seriesId", "").trim();
                String epWebId = params.optString("episodeWebId", "").trim();
                respond(id, SeriesReviewsClient.load(sid, epWebId), null);
                break;
            }
            case "play": {
                JSONObject series = LibraryStore.series(params.getJSONObject("series")), episode = LibraryStore.episode(params.getJSONObject("episode"));
                Object rawQueue = params.opt("episodes");
                if (rawQueue != null && rawQueue != JSONObject.NULL && !(rawQueue instanceof JSONArray)) throw new JSONException("连续播放队列无效");
                JSONArray queue = LibraryStore.episodes(params.optJSONArray("episodes"), episode);
                if (params.has("playlist")) {
                    if (!(params.opt("playlist") instanceof JSONObject) || !params.optBoolean("resolveInPlayer", false)) throw new JSONException("跨季播放清单无效");
                    if (params.toString().getBytes(StandardCharsets.UTF_8).length > 240 * 1024) throw new JSONException("播放清单超过大小上限，请减少连播季数");
                    PlaybackPlaylist.parse(params.getJSONObject("playlist"), series, episode);
                }
                // Source preparation belongs to the player so first play, episode selection
                // and continuous playback share the same bounded quality recovery.
                if (params.has("resolveInPlayer") && !(params.opt("resolveInPlayer") instanceof Boolean)) throw new JSONException("播放准备方式无效");
                if (params.optBoolean("resolveInPlayer", false)) {
                    if (params.has("url") || params.has("playInfo")) throw new JSONException("播放准备参数冲突");
                    JSONObject defaults = PlayerOptions.read(activity);
                    Object requested = params.has("quality") ? params.get("quality") : defaults.get("quality");
                    if (!(requested instanceof String)) throw new JSONException("清晰度无效");
                    params.put("quality", MediaQuality.normalize((String) requested));
                    if (!params.has("speed")) params.put("speed", defaults.getDouble("speed"));
                    if (!(params.opt("speed") instanceof Number)) throw new JSONException("倍速无效");
                    PlayerOptions.validateSpeed(params.getDouble("speed"));
                    play(id, series, episode, queue, null, false, params); break;
                }
                JSONObject info = params.optJSONObject("playInfo");
                if (info == null) info = new JSONObject().put("url", LibraryStore.text(params, "url", 4096)).put("vid", episode.getString("vid")).put("source", "web");
                String planSid = info.optString("seriesId", series.getString("seriesId"));
                if (!planSid.equals(series.getString("seriesId"))) throw new JSONException("片源与剧集不一致");
                info.put("seriesId", planSid);
                JSONObject mediaOptions = PlayerOptions.read(activity);
                String requestedQuality = MediaQuality.normalize(params.optString("quality", info.optString("requestedQuality", "auto")));
                if (info.has("requestedQuality") && !requestedQuality.equals(info.getString("requestedQuality"))) throw new JSONException("清晰度结果不匹配");
                info.put("requestedQuality", requestedQuality);
                params.put("quality", requestedQuality);
                if (!params.has("speed")) params.put("speed", mediaOptions.getDouble("speed"));
                // Validate playback rate even when supplied directly over the bridge.
                if (!(params.opt("speed") instanceof Number)) throw new JSONException("倍速无效");
                PlayerOptions.validateSpeed(params.getDouble("speed"));
                PlaybackSources.Plan plan = PlaybackSources.registerInitial(info, series.getString("seriesId"), episode.getString("vid"), requestedQuality);
                params.put("playInfo", plan.json());
                play(id, series, episode, queue, plan.url, false, params); break;
            }
            case "download": {
                JSONObject series = LibraryStore.series(params.getJSONObject("series")), episode = LibraryStore.episode(params.getJSONObject("episode"));
                if (store.downloads().length() >= 200) throw new Exception("下载记录已达 200 条上限");
                JSONObject info = params.optJSONObject("playInfo");
                if (info == null) info = new JSONObject().put("url", LibraryStore.text(params, "url", 4096)).put("vid", episode.getString("vid")).put("source", "web");
                String planSid = info.optString("seriesId", series.getString("seriesId"));
                if (!planSid.equals(series.getString("seriesId"))) throw new JSONException("片源与剧集不一致");
                info.put("seriesId", planSid);
                JSONObject mediaOptions = PlayerOptions.read(activity);
                String requestedQuality = PlayerOptions.quality(params.optString("quality", info.optString("requestedQuality", "auto")));
                if (info.has("requestedQuality") && !requestedQuality.equals(info.getString("requestedQuality"))) throw new JSONException("清晰度结果不匹配");
                info.put("requestedQuality", requestedQuality);
                params.put("quality", requestedQuality);
                if (!params.has("speed")) params.put("speed", mediaOptions.getDouble("speed"));
                // Validate playback rate even when supplied directly over the bridge.
                if (!(params.opt("speed") instanceof Number)) throw new JSONException("倍速无效");
                PlayerOptions.validateSpeed(params.getDouble("speed"));
                PlaybackSources.Plan plan = PlaybackSources.register(info, episode.getString("vid"), true);
                String url = plan.url;
                if (plan.guestPlayback) { downloadPrepared(id, series, episode, plan); break; }
                if (!plan.source.equals("web")) { downloadPrepared(id, series, episode, plan); break; }
                if (Uri.parse(url).getPath() != null && Uri.parse(url).getPath().toLowerCase(Locale.ROOT).endsWith(".m3u8")) throw new Exception("当前为流式播放列表，请在线播放；下载支持完整视频文件");
                if (closed) return;
                String title = series.getString("title") + " · 第 " + episode.getInt("index") + " 集";
                String downloadFilename=series.getString("seriesId") + "_" + episode.getInt("index") + "_" + System.currentTimeMillis() + ".mp4";
                // Batch downloads of one series must not leave one standing notification per episode.
                DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url)).setTitle(title).setDescription("红果 · 视频下载")
                    .addRequestHeader("User-Agent", plan.userAgent).addRequestHeader("Referer", plan.referer)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                    .setAllowedOverMetered(true).setAllowedOverRoaming(false)
                    .setDestinationInExternalFilesDir(activity, Environment.DIRECTORY_DOWNLOADS, downloadFilename);
                long downloadId = downloads.enqueue(request);
                try { store.addManagedDownload(downloadId, series, episode, downloadFilename); } catch (Exception error) { downloads.remove(downloadId); throw error; }
                respond(id, new JSONObject().put("id", downloadId), null); break;
            }
            case "downloadBatch": {
                JSONObject mediaOptions = PlayerOptions.read(activity);
                String quality = params.optString("quality", mediaOptions.optString("quality", "auto"));
                JSONObject status = BatchDownloadQueue.shared(activity).start(
                    params.getJSONObject("series"),
                    params.getJSONArray("episodes"),
                    quality
                );
                respond(id, status, null); break;
            }
            case "getBatchDownloadStatus":
                respond(id, BatchDownloadQueue.shared(activity).status(), null); break;
            case "cancelBatchDownload":
                respond(id, BatchDownloadQueue.shared(activity).cancel(), null); break;
            case "playDownload": {
                long downloadId = params.optLong("id", -1); JSONObject row = store.download(downloadId);
                if (row == null) throw new Exception("下载记录不存在");
                Uri uri = downloadedUri(downloadId);
                if (uri == null) throw new Exception("下载尚未完成，或文件已被移除");
                JSONObject series = LibraryStore.series(row.getJSONObject("series")), episode = LibraryStore.episode(row.getJSONObject("episode"));
                JSONArray queue = downloadedEpisodes(series, episode);
                play(id, series, episode, queue, uri.toString(), true, params); break;
            }
            case "openExternal": {
                String url = NetworkGuard.external(LibraryStore.text(params, "url", 4096));
                activity.runOnUiThread(() -> { if (closed || activity.isFinishing() || activity.isDestroyed()) return; try { activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)); respond(id, new JSONObject().put("opened", true), null); } catch (Exception error) { respond(id, null, "设备上未找到浏览器"); } }); break;
            }
            case "showKeyboard": activity.showSoftKeyboard(); respond(id, new JSONObject().put("shown", true), null); break;
            case "hideKeyboard": activity.hideSoftKeyboard(); respond(id, new JSONObject().put("hidden", true), null); break;
            case "promptTextInput": {
                String title = params.optString("title", "").trim();
                if (title.length() > 80) title = title.substring(0, 80);
                if (title.isEmpty()) title = "输入内容";
                String value = params.optString("value", "");
                if (value.length() > 65536) value = value.substring(0, 65536);
                String placeholder = params.optString("placeholder", "").trim();
                if (placeholder.length() > 160) placeholder = placeholder.substring(0, 160);
                String inputType = params.optString("inputType", "text").trim().toLowerCase(Locale.ROOT);
                if (!("text".equals(inputType) || "search".equals(inputType) || "url".equals(inputType)
                        || "password".equals(inputType) || "number".equals(inputType)
                        || "email".equals(inputType) || "multiline".equals(inputType))) {
                    inputType = "text";
                }
                int maxLength = params.optInt("maxLength", 0);
                if (maxLength < 0) maxLength = 0;
                if (maxLength > 65536) maxLength = 65536;
                String submitLabel = params.optString("submitLabel", "").trim();
                if (submitLabel.length() > 24) submitLabel = submitLabel.substring(0, 24);
                if (submitLabel.isEmpty()) submitLabel = "search".equals(inputType) ? "搜索" : "确定";
                activity.promptTextInput(title, value, placeholder, inputType, maxLength, submitLabel, (confirmed, text) -> {
                    try {
                        JSONObject out = new JSONObject().put("confirmed", confirmed);
                        if (confirmed) out.put("value", text == null ? "" : text);
                        respond(id, out, null);
                    } catch (Exception ignored) {
                        respond(id, null, "输入结果返回失败");
                    }
                });
                break;
            }
            default: throw new Exception("操作无效");
        }
    }
    private void play(Object id, JSONObject series, JSONObject episode, JSONArray episodes, String url, boolean local, JSONObject params) {
        final UpdateOperationGate.Lease launchLease;
        try { launchLease = UpdateInstallCheckpoint.operation(); }
        catch (Exception busy) { respond(id, null, busy.getMessage()); return; }
        activity.runOnUiThread(() -> {
            try (UpdateOperationGate.Lease held = launchLease) {
                if (closed || activity.isFinishing() || activity.isDestroyed()) return;
                Intent intent = PlayLauncher.build(activity, series, episode, episodes, url, local, params);
                UpdateInstallCheckpoint.playerLaunching();
                activity.startActivity(intent); respond(id, new JSONObject().put("started", true), null);
            } catch (Exception error) { respond(id, null, "播放器启动未成功"); }
        });
    }
    /** Encrypted App media is prepared before it becomes a completed manual download. */
    private void downloadPrepared(Object id, JSONObject series, JSONObject episode, PlaybackSources.Plan plan) throws Exception {
        PlaybackCache cache = PlaybackCache.get(activity); String sid = series.getString("seriesId"), vid = episode.getString("vid"); int index = episode.getInt("index");
        java.io.File target = null; long downloadId = -1;
        cache.protect(sid, vid, index, plan.requestedQuality);
        try {
            java.io.File prepared = cache.fetch(sid, vid, index, plan, plan.requestedQuality);
            java.io.File directory = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (directory == null || (!directory.isDirectory() && !directory.mkdirs())) throw new Exception("下载目录尚未准备");
            target = new java.io.File(directory, sid + "_" + index + "_" + UUID.randomUUID() + ".mp4");
            LegacyFiles.copy(prepared, target, false);
            String title = series.getString("title") + " · 第 " + index + " 集";
            downloadId = downloads.addCompletedDownload(title, "红果 · 已准备的视频", false, "video/mp4", target.getAbsolutePath(), target.length(), true);
            if (downloadId < 0) throw new Exception("系统下载记录准备失败");
            store.addPreparedDownload(downloadId, series, episode, directory, target);
            respond(id, new JSONObject().put("id", downloadId).put("prepared", true), null);
        } catch (Exception error) {
            if (downloadId >= 0) downloads.remove(downloadId);
            if (target != null) target.delete();
            throw error;
        } finally { cache.release(sid, vid, index, plan.requestedQuality); }
    }
    private Uri downloadedUri(long downloadId) {
        try {
            JSONObject row=store.download(downloadId);if(row==null)return null;
            if(row.has("preparedFile")) { java.io.File owned=LibraryStore.preparedFile(activity,row);return owned==null?null:Uri.fromFile(owned); }
            try (Cursor cursor = downloads.query(new DownloadManager.Query().setFilterById(downloadId))) {
                if (cursor == null || !cursor.moveToFirst() || cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) != DownloadManager.STATUS_SUCCESSFUL) return null;
                java.io.File owned=recoverPreparedFile(row,cursor);if(owned!=null)return Uri.fromFile(owned);
            }
            return managedDownloadedUri(downloadId);
        } catch (Exception ignored) { return null; }
    }
    private Uri managedDownloadedUri(long downloadId) {
        try {
            Uri uri = downloads.getUriForDownloadedFile(downloadId);
            if (uri == null || !"content".equals(uri.getScheme())) return null;
            try (ParcelFileDescriptor file = activity.getContentResolver().openFileDescriptor(uri, "r")) {
                if (file == null) return null;
            }
            return uri;
        } catch (Exception ignored) { return null; }
    }
    private static String cursorText(Cursor cursor,String column) {
        try {int index=cursor.getColumnIndex(column);return index<0||cursor.isNull(index)?"":cursor.getString(index);}catch(Exception ignored){return "";}
    }
    private java.io.File recoverPreparedFile(JSONObject row,Cursor cursor) {
        try {
            java.io.File directory=activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            long bytes=cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
            java.io.File recovered=LibraryStore.recoverPreparedFile(directory,row,cursorText(cursor,DownloadManager.COLUMN_LOCAL_URI),bytes,cursorText(cursor,DownloadManager.COLUMN_DESCRIPTION));
            if(recovered==null)return null;
            store.bindPreparedDownload(row.getLong("id"),directory,recovered);
            return recovered;
        }catch(Exception ignored){return null;}
    }
    /** Never mix stream cache, failed downloads or another series into an offline queue. */
    private JSONArray downloadedEpisodes(JSONObject series, JSONObject current) throws Exception {
        JSONArray records = store.downloads(), queue = new JSONArray();
        String sid = series.getString("seriesId");
        for (int i = 0; i < records.length(); i++) {
            JSONObject row = records.optJSONObject(i);
            if (row == null || row.optJSONObject("series") == null || !sid.equals(row.getJSONObject("series").optString("seriesId"))) continue;
            if (downloadedUri(row.optLong("id", -1)) == null) continue;
            try { queue.put(LibraryStore.episode(row.getJSONObject("episode"))); } catch (JSONException ignored) { }
        }
        return LibraryStore.episodes(queue, current);
    }
    private JSONArray downloadRows() throws Exception {
        JSONArray records = store.downloads(), result = new JSONArray();
        for (int i = 0; i < records.length(); i++) {
            JSONObject row = records.optJSONObject(i); if (row == null) continue;
            long id = row.getLong("id"); String status = "failed"; long current = 0, total = -1; int reason = DownloadManager.ERROR_FILE_ERROR;
            java.io.File owned=LibraryStore.preparedFile(activity,row);
            if(owned!=null) { status="success";current=owned.length();total=current;reason=0; }
            else if(!row.has("preparedFile")) {
                try (Cursor cursor = downloads.query(new DownloadManager.Query().setFilterById(id))) {
                    if (cursor != null && cursor.moveToFirst()) {
                        int state = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                        status = state == DownloadManager.STATUS_PENDING ? "pending" : state == DownloadManager.STATUS_RUNNING ? "running" : state == DownloadManager.STATUS_PAUSED ? "paused" : state == DownloadManager.STATUS_SUCCESSFUL ? "success" : "failed";
                        current = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)); total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)); reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON));
                        if(state==DownloadManager.STATUS_SUCCESSFUL) {
                            owned=recoverPreparedFile(row,cursor);
                            if(owned!=null) {current=owned.length();total=current;reason=0;}
                            else if(managedDownloadedUri(id)==null) {status="failed";reason=DownloadManager.ERROR_FILE_ERROR;}
                        }
                    }
                } catch(Exception ignored) {status="failed";reason=DownloadManager.ERROR_FILE_ERROR;}
            }
            result.put(new JSONObject().put("id", id).put("title", row.optString("title")).put("index", row.optInt("index")).put("seriesId", row.optJSONObject("series")==null?"":row.optJSONObject("series").optString("seriesId")).put("status", status).put("downloadedBytes", current).put("totalBytes", total).put("reason", reason));
        }
        return result;
    }
    private void respond(Object id, Object result, String error) {
        if (closed) return;
        try {
            JSONObject response = new JSONObject().put("id", id).put("result", result == null ? JSONObject.NULL : result).put("error", error == null ? JSONObject.NULL : error);
            final String source = callbackScript(response);
            // Retry may replace the WebView while a worker response waits in the
            // UI queue. Check this bridge's lifetime on that queue, not only here.
            activity.runOnUiThread(() -> { if (!closed) activity.script(source); });
        } catch (JSONException ignored) { }
    }

    /** U+2028/U+2029 are valid JS line terminators that org.json leaves raw; a title or
     *  description carrying them would make every evaluateJavascript of that response a
     *  SyntaxError with the callback silently lost. Escape them at the last mile. */
    private static String callbackScript(JSONObject response) {
        return "window.__androidResponse && window.__androidResponse(" + response.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029") + ")";
    }
    /** Source catalog lane: display data and opaque ids only; playback comes back as a
     *  loopback proxy URL the ordinary player consumes. Inline operations (list/settings)
     *  reply on the calling worker, so every reply hops to the main thread before it
     *  touches the WebView or launches playback. */
    private void sourceService(Object id, JSONObject params) {
        sources.submit(params, new SourceService.Reply() {
            @Override public void success(Object value, String session) {
                activity.runOnUiThread(() -> {
                    if (closed || !activity.trusted()) return;
                    if (session != null) {
                        if (!SourcePlaybackSessions.isPending(session)) { respond(id, null, "来源播放已取消"); return; }
                        String playbackUrl;
                        try {
                            playbackUrl = SourceMediaProxy.openBySessionId(session);
                            JSONObject payload = value instanceof JSONObject ? (JSONObject) value : new JSONObject();
                            payload.put("playbackUrl", playbackUrl);
                            respond(id, payload, null);
                        }
                        catch (Exception error) { SourcePlaybackSessions.close(session); respond(id, null, "来源播放通道未建立"); }
                        return;
                    }
                    respond(id, value, null);
                });
            }
            @Override public void failure(String code, String message) { respondHttpError(id, message, code); }
        });
    }

    private void emitBatchDownloadStatus(JSONObject snapshot) {
        if (closed || snapshot == null) return;
        String script = "window.__androidBatchDownloadChanged && window.__androidBatchDownloadChanged("
            + snapshot.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029") + ")";
        activity.runOnUiThread(() -> { if (!closed) activity.script(script); });
    }

    void close() { closed = true; BatchDownloadQueue.shared(activity).detachListener(batchListener); SourceMediaProxy.shutdownIfIdle(); closeRegisteredModels(); closeHttp(); worker.shutdownNow(); downloadWorker.shutdownNow(); searchWorker.shutdownNow(); accountWorker.shutdownNow(); try { AccountSync.get().cancelLogin(); } catch (Exception ignored) { } }
}
