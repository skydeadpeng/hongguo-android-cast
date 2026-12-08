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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Dedicated WebView bridge for IPTV subscriptions, favorites, SAF local import, and live player launch.
 *  Accepts up to 4 MB payloads for pasted M3U/TXT playlists without loosening NativeBridge's 256 KB cap. */
final class IptvBridge {
    private static final int MAX_MESSAGE_BYTES = 4 * 1024 * 1024 + 65536;
    private static final int MAX_FILE_BYTES = 4 * 1024 * 1024;
    private static final Set<String> METHODS = new HashSet<>(Arrays.asList(
        "getState", "addUrl", "addText", "pickFile", "refresh", "rename", "remove",
        "selectSource", "toggleFavorite", "playChannel",
        "hideChannels", "restoreChannels", "getChannelLines", "blockLines", "restoreLines",
        "saveEpgConfig", "savePlaybackPrefs",
        "getChannelEpgBatch",
        "seedDefault", "startAutoFetch", "cancelAutoFetch",
        "saveAutoSources", "resetAutoSources", "saveGeoOverride", "loadProvinceDirect"
    ));

    private final MainActivity activity;
    private final IptvStore store;
    private final IptvAutoEngine.ProgressListener autoListener;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(2, 4, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16));
    private final ThreadPoolExecutor epgWorker = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(4));
    private volatile boolean closed;

    IptvBridge(MainActivity activity) {
        this.activity = activity;
        this.store = IptvStore.shared(activity);
        this.worker.allowCoreThreadTimeOut(true);
        this.epgWorker.allowCoreThreadTimeOut(true);
        this.autoListener = (snapshot, completed) -> emitAutoProgress(snapshot, completed);
        this.store.autoEngine().addListener(this.autoListener);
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
            if ("pickFile".equals(method)) {
                final String preferredName = params.optString("name", "");
                boolean launched = activity.pickIptvFile((uri, error) -> {
                    if (closed) return;
                    if (error != null) { respond(id, null, error); return; }
                    if (uri == null) {
                        try { respond(id, new JSONObject().put("cancelled", true), null); } catch (JSONException ignored) {}
                        return;
                    }
                    runAsync(worker, id, () -> importDocumentUri(uri, preferredName));
                });
                if (!launched) respond(id, null, "当前设备未找到可用的系统文件选择器，请改用订阅链接或粘贴内容导入");
                return;
            }
            if ("playChannel".equals(method)) {
                try {
                    String sourceId = params.optString("sourceId", "");
                    String channelId = params.optString("channelId", "");
                    String group = params.optString("group", "");
                    int lineIndex = params.has("lineIndex") ? params.optInt("lineIndex", -1) : -1;
                    if (sourceId.isEmpty() || channelId.isEmpty()) throw new IllegalArgumentException("频道信息不完整");
                    Intent intent = new Intent(activity, IptvPlayerActivity.class)
                        .putExtra("sourceId", sourceId)
                        .putExtra("channelId", channelId)
                        .putExtra("group", group)
                        .putExtra("lineIndex", lineIndex);
                    activity.startActivity(intent);
                    respond(id, new JSONObject().put("started", true), null);
                } catch (Exception error) {
                    respond(id, null, safeMessage(error, "无法打开直播播放器"));
                }
                return;
            }
            if ("getChannelEpgBatch".equals(method)) {
                runAsync(epgWorker, id, () -> handle(method, params));
                return;
            }
            runAsync(worker, id, () -> handle(method, params));
        });
    }

    private interface Task {
        JSONObject run() throws Exception;
    }

    private void runAsync(ThreadPoolExecutor pool, Object id, Task task) {
        try {
            pool.execute(() -> {
                if (closed) return;
                try {
                    respond(id, task.run(), null);
                } catch (Exception error) {
                    respond(id, null, safeMessage(error, "操作未完成，请重试"));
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
            case "addUrl":
                return store.addUrl(params.optString("name", ""), params.optString("url", ""));
            case "addText":
                return store.addText(params.optString("name", ""), params.optString("content", ""), "text");
            case "refresh":
                return store.refresh(params.optString("sourceId", ""));
            case "rename":
                return store.rename(params.optString("sourceId", ""), params.optString("name", ""));
            case "remove":
                return store.remove(params.optString("sourceId", ""));
            case "selectSource":
                return store.selectSource(params.optString("sourceId", ""));
            case "toggleFavorite": {
                boolean fav = store.toggleFavorite(params.optString("name", ""));
                return new JSONObject().put("favorite", fav).put("state", store.getState());
            }
            case "hideChannels":
                return store.hideChannels(
                    params.optString("sourceId", ""),
                    readStringList(params.optJSONArray("channelIds")),
                    params.optString("group", "")
                );
            case "restoreChannels":
                return store.restoreChannels(
                    params.optString("sourceId", ""),
                    readStringList(params.optJSONArray("channelIds")),
                    params.optBoolean("all", false)
                );
            case "getChannelLines":
                return store.getChannelLines(
                    params.optString("sourceId", ""),
                    params.optString("channelId", "")
                );
            case "blockLines":
                return store.blockLines(
                    params.optString("sourceId", ""),
                    readStringList(params.optJSONArray("urls")),
                    params.optString("channelName", ""),
                    params.optString("label", "")
                );
            case "restoreLines":
                return store.restoreLines(
                    readStringList(params.optJSONArray("urls")),
                    params.optBoolean("all", false)
                );
            case "saveEpgConfig":
                return store.saveEpgConfig(
                    params.optBoolean("enabled", true),
                    params.optString("url", "")
                );
            case "savePlaybackPrefs":
                return store.savePlaybackPrefs(
                    params.optBoolean("autoPlayLast", store.autoPlayLast()),
                    params.has("bootToLive") ? params.optBoolean("bootToLive", false) : null,
                    params.has("loudnessBoost") ? params.optBoolean("loudnessBoost", false) : null
                );
            case "getChannelEpgBatch": {
                if (!store.epgEnabled()) return new JSONObject().put("items", new JSONObject());
                String sid = params.optString("sourceId", "");
                String sourceEpg = sid.isEmpty() ? "" : store.subscriptionEpgUrl(sid);
                JSONObject items = IptvEpgEngine.shared().lookupBatchSummary(
                    params.optJSONArray("channels"),
                    sourceEpg,
                    store.customEpgUrl(),
                    true,
                    System.currentTimeMillis()
                );
                return new JSONObject().put("items", items);
            }
            case "seedDefault":
                return store.seedStarterDefault(params.optBoolean("force", false));
            case "startAutoFetch": {
                boolean forceReprobe = params.optBoolean("forceReprobe", false);
                boolean started = store.autoEngine().startAsync(forceReprobe);
                return new JSONObject()
                    .put("started", started)
                    .put("autoJob", store.autoEngine().snapshotJson());
            }
            case "cancelAutoFetch": {
                boolean cancelled = store.autoEngine().cancel();
                return new JSONObject()
                    .put("cancelled", cancelled)
                    .put("autoJob", store.autoEngine().snapshotJson());
            }
            case "saveAutoSources":
                return store.saveAutoSources(params.optJSONArray("sources"));
            case "resetAutoSources":
                return store.resetAutoSources();
            case "saveGeoOverride": {
                Boolean provinceOnly = params.has("provinceOnly") ? Boolean.valueOf(params.optBoolean("provinceOnly", true)) : null;
                return store.saveGeoOverride(params.optString("province", ""), params.optString("isp", ""), provinceOnly);
            }
            case "loadProvinceDirect":
                return store.loadProvinceDirect(params.optString("province", ""), params.optString("isp", ""));
            default:
                throw new IllegalArgumentException("不支持的操作");
        }
    }

    private static List<String> readStringList(JSONArray arr) {
        List<String> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            String val = arr.optString(i, "").trim();
            if (!val.isEmpty()) out.add(val);
        }
        return out;
    }

    private JSONObject importDocumentUri(Uri uri, String preferredName) throws Exception {
        String displayName = preferredName == null ? "" : preferredName.trim();
        if (displayName.isEmpty()) {
            displayName = queryDisplayName(uri);
        }
        String text;
        try (InputStream in = activity.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("无法读取所选文件");
            ByteArrayOutputStream out = new ByteArrayOutputStream(32768);
            byte[] buf = new byte[16384];
            int total = 0, n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_FILE_BYTES) throw new IOException("所选文件超过 4 MB 上限");
                out.write(buf, 0, n);
            }
            text = out.toString(StandardCharsets.UTF_8.name());
        }
        return store.addText(displayName, text, "file");
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor cursor = activity.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String raw = cursor.getString(0);
                if (raw != null && !raw.trim().isEmpty()) {
                    return raw.trim().replaceAll("(?i)\\.(m3u8?|txt)$", "");
                }
            }
        } catch (Exception ignored) {}
        return "本地直播源";
    }

    private void respond(Object id, JSONObject result, String error) {
        if (closed) return;
        try {
            JSONObject payload = new JSONObject()
                .put("id", id)
                .put("result", result == null ? JSONObject.NULL : result)
                .put("error", error == null ? JSONObject.NULL : error);
            String script = "window.__androidIptvResponse && window.__androidIptvResponse("
                + payload.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029") + ")";
            activity.runOnUiThread(() -> { if (!closed) activity.script(script); });
        } catch (JSONException ignored) {}
    }

    private void emitAutoProgress(JSONObject snapshot, boolean completed) {
        if (closed || snapshot == null) return;
        try {
            JSONObject payload = new JSONObject(snapshot.toString()).put("completed", completed);
            String script = "window.__androidIptvAutoProgress && window.__androidIptvAutoProgress("
                + payload.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029") + ")";
            activity.runOnUiThread(() -> { if (!closed) activity.script(script); });
        } catch (JSONException ignored) {}
    }

    private static String safeMessage(Exception error, String fallback) {
        String msg = error == null ? null : error.getMessage();
        if (msg == null || msg.trim().isEmpty()) return fallback;
        String clean = msg.replaceAll("https?://[^\\s\"'<>]+", "[链接]").replaceAll("[\\p{Cc}]", " ").trim();
        return clean.length() > 180 ? clean.substring(0, 180) + "…" : clean;
    }

    void close() {
        closed = true;
        store.autoEngine().removeListener(autoListener);
        worker.shutdownNow();
        epgWorker.shutdownNow();
    }
}
