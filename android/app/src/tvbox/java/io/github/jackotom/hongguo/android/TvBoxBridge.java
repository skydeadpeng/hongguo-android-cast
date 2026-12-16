package io.github.jackotom.hongguo.android;

import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.webkit.JavascriptInterface;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONArray;
import org.json.JSONObject;

/** Dedicated WebView bridge ("AndroidTvBox") for TVBox config/multi-repo management,
 *  LAN QR push, site browsing/search/detail/play/action, pan credentials, and Media3 player launch. */
final class TvBoxBridge {
    private static final int MAX_MESSAGE_BYTES = 4 * 1024 * 1024 + 65536;
    private static final int MAX_FILE_BYTES = 4 * 1024 * 1024;
    private static final Set<String> METHODS = new HashSet<>(Arrays.asList(
        "getState", "addConfigUrl", "addConfigText", "addPreset", "pickConfigFile",
        "switchRepo", "refreshConfig", "selectConfig", "removeConfig", "resetConfigs",
        "selectSite", "selectParse", "setAllowJar", "setConfigUa", "setDanmakuApi",
        "syncLivesToIptv", "savePanCredentials", "openPanLogin", "clearCaches",
        "toggleFavorite", "recordHistory", "removeHistory", "clearHistory",
        "startLanPush", "stopLanPush", "getLanPushStatus", "probeSites",
        "saveWebDavConfig", "testWebDav", "webDavUpload", "webDavRestore", "webDavCheckUpdate",
        "home", "category", "detail", "search", "searchAll", "searchAllStream", "cancelSearchAll", "play", "siteAction", "openPlayer"
    ));

    private static volatile TvBoxBridge activeBridge;
    private final MainActivity activity;
    private final TvBoxStore store;
    private final TvBoxEngine engine;
    private final TvBoxLanPushServer lanPush;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(2, 6, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32));
    private final java.util.concurrent.atomic.AtomicReference<String> activeSearchId = new java.util.concurrent.atomic.AtomicReference<>("");
    private volatile boolean closed;

    TvBoxBridge(MainActivity activity) {
        this.activity = activity;
        TvBoxHostApi.attachAppContext(activity);
        activeBridge = this;
        this.store = TvBoxStore.shared(activity);
        this.engine = TvBoxEngine.shared(activity);
        this.lanPush = new TvBoxLanPushServer(new TvBoxLanPushServer.Listener() {
            @Override public void onPushConfigUrl(String name, String url) throws Exception {
                JSONObject state = store.addConfigUrl(name, url);
                engine.resetRuntimes();
                emitEvent("state", state);
                emitEvent("notice", new JSONObject().put("text", "已接收手机推送的 TVBox 配置"));
            }
            @Override public void onPushConfigText(String name, String json) throws Exception {
                JSONObject state = store.addConfigText(name, json, "text");
                engine.resetRuntimes();
                emitEvent("state", state);
                emitEvent("notice", new JSONObject().put("text", "已接收手机推送的自定义 JSON 配置"));
            }
            @Override public void onPushPan(String provider, String value) throws Exception {
                JSONObject updates = new JSONObject().put(provider, value);
                JSONObject state = store.savePanCredentials(updates);
                engine.resetRuntimes();
                emitEvent("state", state);
                emitEvent("notice", new JSONObject().put("text", "已接收并保存手机推送的网盘凭证"));
            }
            @Override public void onPushPlayUrl(String title, String url) throws Exception {
                if (TvBoxHttp.validateUri(url, false) == null) throw new IOException("视频链接无效，仅支持 http / https");
                JSONObject payload = new JSONObject()
                    .put("siteKey", "__push__")
                    .put("siteName", "手机推送")
                    .put("vodId", "push_" + System.currentTimeMillis())
                    .put("vodName", (title == null || title.trim().isEmpty()) ? "手机推送播放" : title.trim())
                    .put("lines", new org.json.JSONArray().put(new JSONObject()
                        .put("flag", "直推")
                        .put("episodes", new org.json.JSONArray().put(new JSONObject().put("name", "第1集").put("url", url)))))
                    .put("lineIndex", 0)
                    .put("epIndex", 0);
                activity.runOnUiThread(() -> launchTvBoxPlayer(payload));
            }
            @Override public void onPushIptvUrl(String name, String url) throws Exception {
                IptvStore.shared(activity).addUrl(name, url);
                emitEvent("notice", new JSONObject().put("text", "已接收手机推送的 IPTV 直播订阅"));
            }
            @Override public void onPushIptvText(String name, String content) throws Exception {
                IptvStore.shared(activity).addText(name, content, "text");
                emitEvent("notice", new JSONObject().put("text", "已接收手机推送的 IPTV 直播列表"));
            }
            @Override public void onPushIptvEpg(String url) throws Exception {
                IptvStore.shared(activity).saveEpgConfig(true, url);
                emitEvent("notice", new JSONObject().put("text", "已更新 IPTV 电子节目单（EPG）地址"));
            }
            @Override public String onPushDanmaku(String url, String rawContent) throws Exception {
                if (!TvBoxPlayerActivity.pushLiveDanmaku(url, rawContent)) {
                    throw new IOException("当前没有正在播放的 TVBox 影片，请先打开影片后再推送弹幕");
                }
                return "弹幕已推送到正在播放的影片";
            }
            @Override public JSONObject onExportBackup() throws Exception {
                return buildFullBackup();
            }
            @Override public String onImportBackup(JSONObject backup) throws Exception {
                return applyFullBackup(backup, "局域网备份");
            }
            @Override public void onPushSearch(String target, String keyword) throws Exception {
                JSONObject payload = new JSONObject()
                    .put("target", target)
                    .put("keyword", keyword);
                String js = "window.__androidSearchPush && window.__androidSearchPush(" + JSONObject.quote(payload.toString()) + ")";
                activity.runOnUiThread(() -> { if (!closed) activity.script(js); });
                emitEvent("notice", new JSONObject().put("text", "已接收手机推送搜索：" + keyword));
            }
            @Override public void onPushHongguoSeries(String seriesId) throws Exception {
                if (seriesId == null || !seriesId.matches("[1-9][0-9]{5,29}")) throw new IOException("剧集 ID 无效");
                String js = "window.__androidOpenSeries && window.__androidOpenSeries('" + seriesId + "')";
                activity.runOnUiThread(() -> { if (!closed) activity.script(js); });
                emitEvent("notice", new JSONObject().put("text", "已在页面打开红果剧集：" + seriesId));
            }
            @Override public String onPushHongguoTitle(String dramaTitle) throws Exception {
                JSONObject matched = TvSyncHelper.lookupTopHongguoSeriesByTitle(activity, dramaTitle);
                if (matched != null) {
                    String sid = matched.optString("seriesId", "");
                    String foundTitle = matched.optString("title", dramaTitle);
                    String js = "window.__androidOpenSeries && window.__androidOpenSeries("
                        + JSONObject.quote(sid) + "," + JSONObject.quote(foundTitle) + ")";
                    activity.runOnUiThread(() -> { if (!closed) activity.script(js); });
                    emitEvent("notice", new JSONObject().put("text", "已识别并打开《" + foundTitle + "》"));
                    return "已识别《" + foundTitle + "》并在电视打开详情";
                }
                onPushSearch("hongguo", dramaTitle);
                return "已在电视搜索红果短剧《" + dramaTitle + "》";
            }
        });
    }

    private JSONObject buildFullBackup() throws Exception {
        return TvSyncHelper.buildFullBackup(activity);
    }

    private String applyFullBackup(JSONObject backup, String sourceLabel) throws Exception {
        String summary = TvSyncHelper.applyFullBackup(activity, backup, sourceLabel);
        activity.runOnUiThread(() -> {
            if (!closed) activity.script("window.__androidResume && window.__androidResume()");
        });
        return summary;
    }

    @JavascriptInterface public void postMessage(String message) {
        if (message == null || message.length() > MAX_MESSAGE_BYTES) return;
        final Object id;
        final String method;
        final JSONObject params;
        try {
            JSONObject request = new JSONObject(message);
            id = request.get("id");
            method = request.getString("method");
            if (!(id instanceof String || id instanceof Number) || String.valueOf(id).length() > 128 || !METHODS.contains(method)) {
                return;
            }
            params = request.optJSONObject("params") == null ? new JSONObject() : request.getJSONObject("params");
        } catch (JSONException ignored) {
            return;
        }

        activity.runOnUiThread(() -> {
            if (closed || !activity.trusted()) return;
            if ("pickConfigFile".equals(method)) {
                final String preferredName = params.optString("name", "");
                boolean launched = activity.pickIptvFile((uri, error) -> {
                    if (closed) return;
                    if (error != null) { respond(id, null, error); return; }
                    if (uri == null) {
                        try { respond(id, new JSONObject().put("cancelled", true), null); } catch (JSONException ignored) {}
                        return;
                    }
                    runAsync(id, () -> importConfigUri(uri, preferredName));
                });
                if (!launched) respond(id, null, "当前设备未找到可用的系统文件选择器，请改用订阅链接、粘贴内容或局域网扫码推送");
                return;
            }
            if ("openPlayer".equals(method)) {
                try {
                    launchTvBoxPlayer(params);
                    respond(id, new JSONObject().put("started", true), null);
                } catch (Exception error) {
                    respond(id, null, safeMessage(error, "无法打开 TVBox 播放器"));
                }
                return;
            }
            if ("openPanLogin".equals(method)) {
                try {
                    String provider = params.optString("provider", "").trim();
                    if (TvBoxPanLoginActivity.specFor(provider) == null) {
                        respond(id, null, "该网盘暂不支持内置快捷登录，请直接粘贴或用扫码推源");
                        return;
                    }
                    Intent intent = new Intent(activity, TvBoxPanLoginActivity.class);
                    intent.putExtra(TvBoxPanLoginActivity.EXTRA_PROVIDER, provider);
                    activity.startActivity(intent);
                    respond(id, new JSONObject().put("started", true), null);
                } catch (Exception error) {
                    respond(id, null, safeMessage(error, "无法打开网盘快捷登录页"));
                }
                return;
            }
            runAsync(id, () -> handle(method, params));
        });
    }

    private interface Task {
        JSONObject run() throws Exception;
    }

    private void runAsync(Object id, Task task) {
        try {
            worker.execute(() -> {
                if (closed) return;
                try {
                    respond(id, task.run(), null);
                } catch (Throwable error) {
                    if (error instanceof OutOfMemoryError) throw (OutOfMemoryError) error;
                    respond(id, null, safeMessage(error, "TVBox 操作未完成，请重试"));
                }
            });
        } catch (RejectedExecutionException busy) {
            respond(id, null, "请求较多，请稍后重试");
        }
    }

    private JSONObject handle(String method, JSONObject params) throws Exception {
        switch (method) {
            case "getState":
                return store.getState();
            case "addConfigUrl": {
                JSONObject res = store.addConfigUrl(params.optString("name", ""), params.optString("url", ""));
                engine.resetRuntimes();
                return res;
            }
            case "addConfigText": {
                JSONObject res = store.addConfigText(params.optString("name", ""), params.optString("content", ""), "text");
                engine.resetRuntimes();
                return res;
            }
            case "addPreset": {
                JSONObject res = store.addPreset(params.optString("presetId", ""));
                engine.resetRuntimes();
                return res;
            }
            case "switchRepo": {
                JSONObject res = store.switchRepo(params.optString("configId", ""), params.optString("repoUrl", ""));
                engine.resetRuntimes();
                return res;
            }
            case "refreshConfig": {
                JSONObject res = store.refreshConfig(params.optString("configId", ""));
                engine.resetRuntimes();
                return res;
            }
            case "selectConfig": {
                JSONObject res = store.selectConfig(params.optString("configId", ""));
                engine.resetRuntimes();
                return res;
            }
            case "removeConfig": {
                JSONObject res = store.removeConfig(params.optString("configId", ""));
                engine.resetRuntimes();
                return res;
            }
            case "resetConfigs": {
                engine.resetRuntimes();
                TvNativePrefs.finishTvBoxSiteLoad(activity);
                return store.resetConfigs();
            }
            case "selectSite":
                return store.selectSite(params.optString("siteKey", ""));
            case "selectParse":
                return store.selectParse(params.optString("parseName", ""));
            case "setAllowJar": {
                boolean allow = params.optBoolean("allow", false);
                JSONObject res = store.setAllowJar(allow);
                if (!allow) engine.resetRuntimes();
                return res;
            }
            case "setConfigUa":
                return store.setConfigUserAgent(params.optString("ua", ""));
            case "setDanmakuApi":
                return store.setDanmakuApi(params.optString("url", ""));
            case "syncLivesToIptv":
                return store.syncLivesToIptv(activity);
            case "savePanCredentials": {
                JSONObject res = store.savePanCredentials(params);
                engine.resetRuntimes();
                return res;
            }
            case "clearCaches": {
                engine.resetRuntimes();
                return store.clearCaches();
            }
            case "toggleFavorite":
                return store.toggleFavorite(params);
            case "recordHistory":
                return store.recordHistory(params);
            case "removeHistory":
                return store.removeHistory(params.optString("id", ""));
            case "clearHistory":
                return store.clearHistory();
            case "startLanPush":
                return lanPush.start();
            case "stopLanPush":
                lanPush.stop();
                return lanPush.statusJson();
            case "getLanPushStatus":
                return lanPush.statusJson();
            case "probeSites":
                return engine.probeActiveSites();
            case "saveWebDavConfig": {
                Boolean nextAuto = params.has("autoSync") ? Boolean.valueOf(params.optBoolean("autoSync", false)) : null;
                String nextMediaUrl = params.has("mediaUrl") ? params.optString("mediaUrl", "") : null;
                Boolean nextMount = params.has("mountMedia") ? Boolean.valueOf(params.optBoolean("mountMedia", true)) : null;
                JSONObject savedState = store.saveWebDavConfig(
                    params.optString("url", ""),
                    params.optString("username", ""),
                    params.optString("password", ""),
                    params.optBoolean("clearPassword", false),
                    nextAuto,
                    nextMediaUrl,
                    nextMount,
                    false
                );
                if (Boolean.TRUE.equals(nextAuto)) {
                    WebDavAutoSync.triggerOnStartup(activity);
                }
                return savedState;
            }
            case "webDavMergeSync":
                return WebDavAutoSync.syncNow(activity, false, "手动双向合并同步", true);
            case "webDavCheckUpdate": {
                String[] saved = store.getWebDavCredentials();
                if (saved[0].isEmpty()) {
                    return new JSONObject().put("ok", true).put("exists", false).put("hasNewerRemote", false);
                }
                JSONObject info = WebDavSyncClient.probeRemoteInfo(saved[0], saved[1], saved[2]);
                long localAt = store.getWebDavLastSyncAt();
                long remoteAt = info.optLong("remoteModifiedMs", 0L);
                boolean newer = info.optBoolean("exists", false) && remoteAt > 0L && (localAt <= 0L || remoteAt > localAt + 5_000L);
                info.put("localSyncAt", localAt).put("hasNewerRemote", newer);
                return info;
            }
            case "testWebDav": {
                String[] saved = store.getWebDavCredentials();
                String url = params.optString("url", "").trim();
                String user = params.optString("username", "").trim();
                String pass = params.optString("password", "");
                if (url.isEmpty()) url = saved[0];
                if (user.isEmpty() && url.equals(saved[0])) user = saved[1];
                if (pass.isEmpty()) pass = saved[2];
                return WebDavSyncClient.testConnection(url, user, pass);
            }
            case "webDavUpload": {
                String[] saved = store.getWebDavCredentials();
                if (saved[0].isEmpty()) throw new IOException("请先填写并保存 WebDAV 地址与凭据");
                JSONObject backup = buildFullBackup();
                JSONObject res = WebDavSyncClient.uploadBackup(saved[0], saved[1], saved[2], backup.toString(2));
                store.markWebDavSynced("已上传备份");
                res.put("state", store.getState());
                return res;
            }
            case "webDavRestore": {
                String[] saved = store.getWebDavCredentials();
                if (saved[0].isEmpty()) throw new IOException("请先填写并保存 WebDAV 地址与凭据");
                JSONObject backup = WebDavSyncClient.downloadBackup(saved[0], saved[1], saved[2]);
                String summary = applyFullBackup(backup, "WebDAV 云端备份");
                store.markWebDavSynced("已从云端还原");
                return new JSONObject()
                    .put("ok", true)
                    .put("summary", summary)
                    .put("state", store.getState());
            }
            case "home":
                return engine.home(params.optString("siteKey", ""));
            case "category":
                return engine.category(params.optString("siteKey", ""), params.optString("tid", ""),
                    params.optString("page", "1"), params.optJSONObject("filters"));
            case "detail":
                return engine.detail(params.optString("siteKey", ""), params.optString("vodId", ""));
            case "search":
                return engine.search(params.optString("siteKey", ""), params.optString("keyword", ""), params.optString("page", "1"));
            case "searchAll":
                return engine.searchAll(params.optString("keyword", ""), params.optJSONArray("siteKeys"));
            case "searchAllStream": {
                final String searchId = params.optString("searchId", "").trim();
                final String kw = params.optString("keyword", "").trim();
                final JSONArray siteKeys = params.optJSONArray("siteKeys");
                if (searchId.isEmpty() || kw.isEmpty()) throw new IOException("请输入搜索关键词");
                activeSearchId.set(searchId);
                Thread t = new Thread(() -> {
                    try {
                        JSONObject summary = engine.searchAllStream(
                            kw,
                            siteKeys,
                            () -> closed || !searchId.equals(activeSearchId.get()),
                            (siteStat, items, doneCount, totalCount) -> {
                                if (closed || !searchId.equals(activeSearchId.get())) return;
                                try {
                                    emitEvent("searchChunk", new JSONObject()
                                        .put("searchId", searchId)
                                        .put("site", siteStat)
                                        .put("items", items)
                                        .put("doneCount", doneCount)
                                        .put("totalCount", totalCount));
                                } catch (Exception ignored) { }
                            }
                        );
                        if (!closed && searchId.equals(activeSearchId.get())) {
                            emitEvent("searchDone", new JSONObject()
                                .put("searchId", searchId)
                                .put("doneCount", summary.optInt("doneCount", 0))
                                .put("totalCount", summary.optInt("totalCount", 0))
                                .put("cancelled", summary.optBoolean("cancelled", false)));
                        }
                    } catch (Throwable err) {
                        if (!closed && searchId.equals(activeSearchId.get())) {
                            try {
                                emitEvent("searchDone", new JSONObject()
                                    .put("searchId", searchId)
                                    .put("error", safeMessage(err, "全站搜索失败")));
                            } catch (Exception ignored) { }
                        }
                    }
                }, "tvbox-search-stream");
                t.setDaemon(true);
                t.start();
                return new JSONObject().put("started", true).put("searchId", searchId);
            }
            case "cancelSearchAll": {
                activeSearchId.set("");
                return new JSONObject().put("cancelled", true);
            }
            case "play": {
                TvBoxParserResolver.ResolvedStream s = engine.resolvePlay(
                    params.optString("siteKey", ""), params.optString("flag", ""),
                    params.optString("url", ""), params.optString("parseName", ""));
                return new JSONObject()
                    .put("playbackUrl", s.playbackUrl)
                    .put("originalUrl", s.originalUrl)
                    .put("usedParseName", s.usedParseName);
            }
            case "siteAction":
                return engine.siteAction(params.optString("siteKey", ""), params.optString("action", ""));
            default:
                throw new IOException("未知的 TVBox 操作：" + method);
        }
    }

    @androidx.media3.common.util.UnstableApi
    private void launchTvBoxPlayer(JSONObject payload) {
        String launchId = TvBoxPlayerActivity.stashLaunchPayload(payload);
        Intent intent = new Intent(activity, TvBoxPlayerActivity.class);
        intent.putExtra("launchId", launchId);
        activity.startActivity(intent);
    }

    private JSONObject importConfigUri(Uri uri, String preferredName) throws Exception {
        String displayName = preferredName == null ? "" : preferredName.trim();
        if (displayName.isEmpty()) {
            try (Cursor cursor = activity.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    String n = cursor.getString(0);
                    if (n != null && !n.trim().isEmpty()) {
                        displayName = n.trim().replaceFirst("\\.[^.]+$", "");
                    }
                }
            } catch (Exception ignored) {}
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
        try (InputStream in = activity.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("无法读取所选配置文件");
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_FILE_BYTES) throw new IOException("配置文件过大（上限 4 MB）");
                out.write(buf, 0, n);
            }
        }
        String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
        return store.addConfigText(displayName, text, "file");
    }

    void emitEvent(String type, JSONObject payload) {
        if (closed) return;
        try {
            JSONObject envelope = new JSONObject()
                .put("type", type)
                .put("payload", payload == null ? new JSONObject() : payload);
            String js = "window.__androidTvBoxEvent && window.__androidTvBoxEvent(" + JSONObject.quote(envelope.toString()) + ")";
            activity.script(js);
        } catch (Exception ignored) {}
    }

    private void respond(Object id, JSONObject result, String error) {
        if (closed) return;
        try {
            JSONObject envelope = new JSONObject().put("id", id);
            if (error != null) envelope.put("error", error);
            else envelope.put("result", result == null ? new JSONObject() : result);
            String js = "window.__androidTvBoxReply && window.__androidTvBoxReply(" + JSONObject.quote(envelope.toString()) + ")";
            activity.script(js);
        } catch (Exception ignored) {}
    }

    private static String safeMessage(Throwable error, String fallback) {
        if (error instanceof LinkageError) {
            return "该站源爬虫与当前安卓系统版本不兼容（" + error.getClass().getSimpleName() + "），请切换其他站源或改用免 Jar 接口";
        }
        String msg = error == null ? null : error.getMessage();
        if (msg == null || msg.trim().isEmpty()) return fallback;
        String clean = msg.replaceAll("[\\r\\n]+", " ").trim();
        String lower = clean.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("cleartext communication")) {
            return "该站点使用明文 HTTP，当前安全策略仅允许 HTTPS，请换用其他站点";
        }
        if (lower.contains("end of input at character 0")) {
            return "该站点返回空数据，接口可能暂不可用，请切换其他站点";
        }
        if (lower.contains("unable to resolve host")) {
            return "站点域名无法解析，可能已失效，请换用其他站点";
        }
        if (lower.contains("timed out") || lower.contains("timeout")) {
            return "站点连接超时，请重试或切换其他站点";
        }
        if (lower.contains("null object reference") || lower.contains("outofbounds") || lower.contains("nullpointer")) {
            return "该站点爬虫返回异常数据，请换用其他站点";
        }
        return clean.length() > 260 ? clean.substring(0, 260) : clean;
    }

    static void notifyExternalStateUpdate(JSONObject state, String noticeText) {
        TvBoxHook.notifyNativeStateUpdate(state, noticeText);
        TvBoxBridge bridge = activeBridge;
        if (bridge == null || bridge.closed) return;
        if (state != null) bridge.emitEvent("state", state);
        if (noticeText != null && !noticeText.isEmpty()) {
            try {
                bridge.emitEvent("notice", new JSONObject().put("text", noticeText));
            } catch (Exception ignored) {}
        }
    }

    void close() {
        closed = true;
        activeSearchId.set("");
        if (activeBridge == this) activeBridge = null;
        lanPush.stop();
        worker.shutdownNow();
    }
}
