package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.widget.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Native Android TV companion for LAN QR push/backup (TvBoxLanPushServer) and
 *  HTTPS WebDAV cross-device sync (WebDavSyncClient). Strictly excludes sensitive secrets
 *  (pan cookies/tokens, WebDAV passwords) and never auto-enables allowJar on restore. */
public final class TvSyncHelper {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tv-native-sync");
        t.setDaemon(true);
        return t;
    });
    private static TvBoxLanPushServer lanServer;
    private static volatile AlertDialog activeCompanionDialog;

    private TvSyncHelper() {}

    private static void dismissCompanionDialog() {
        AlertDialog dlg = activeCompanionDialog;
        activeCompanionDialog = null;
        if (dlg != null) {
            try { if (dlg.isShowing()) dlg.dismiss(); } catch (Throwable ignored) {}
        }
    }

    private static void launchOnTvOrFallback(Context app, Intent intent) {
        dismissCompanionDialog();
        Activity fg = TvBoxHook.foregroundActivity();
        if (fg != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
            TvPlay.launch(fg, intent);
        } else {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            UpdateInstallCheckpoint.playerLaunching();
            app.startActivity(intent);
        }
    }

    /** Searches Hongguo for an exact or top drama title match when a share口令 only carries 《剧名》. */
    static JSONObject lookupTopHongguoSeriesByTitle(Context context, String rawTitle) {
        if (context == null || rawTitle == null) return null;
        String query = rawTitle.trim();
        if (query.isEmpty() || query.length() > 80) return null;
        JSONObject page = null;
        // 1. Signed App search (primary; official web /api/search/result is gated)
        try {
            JSONObject params = new JSONObject().put("keyword", query).put("offset", 0).put("timeoutMs", 10000);
            page = AppSearchPage.parse(SearchClient.search(context.getApplicationContext(), params), 0, java.util.Collections.emptySet());
        } catch (Exception ignored) {}
        // 2. Official JSON search API fallback
        if (page == null || page.optJSONArray("items") == null || page.optJSONArray("items").length() == 0) {
            try {
                page = loadOfficialWebSearchApi(query);
            } catch (Exception ignored) {}
        }
        // 3. Legacy HTML web search fallback
        if (page == null || page.optJSONArray("items") == null || page.optJSONArray("items").length() == 0) {
            try { page = SiteCatalog.loadSearchWeb(query); } catch (Exception ignored) {}
        }
        JSONArray items = page == null ? null : page.optJSONArray("items");
        if (items == null || items.length() == 0) return null;
        for (int i = 0; i < items.length(); i++) {
            JSONObject row = items.optJSONObject(i);
            if (row == null) continue;
            String sid = row.optString("seriesId", "");
            String t = row.optString("title", "").trim();
            if (sid.matches("[1-9][0-9]{5,29}") && t.equalsIgnoreCase(query)) return row;
        }
        JSONObject first = items.optJSONObject(0);
        if (first != null && first.optString("seriesId", "").matches("[1-9][0-9]{5,29}")) return first;
        return null;
    }

    static JSONObject loadOfficialWebSearchApi(String query) throws Exception {
        String encoded = java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8.name()).replace("+", "%20");
        NetworkGuard.Reply reply = NetworkGuard.get("https://hongguoduanju.com/api/search/result?aid=8662&query=" + encoded + "&page=1");
        if (reply.status < 200 || reply.status >= 300 || reply.body == null) {
            return null;
        }
        String trimmed = reply.body.trim();
        if (trimmed.isEmpty() || !trimmed.startsWith("{")) return null;
        JSONObject raw = new JSONObject(trimmed);
        if (raw.has("code") && raw.optInt("code", -1) != 0) return null;
        JSONArray searchList = raw.optJSONArray("searchList");
        if (searchList == null || searchList.length() == 0) return null;
        JSONArray items = new JSONArray();
        int limit = Math.min(40, searchList.length());
        for (int i = 0; i < limit; i++) {
            JSONObject row = searchList.optJSONObject(i);
            if (row == null) continue;
            JSONObject nested = row.optJSONObject("video_data");
            JSONObject video = (nested != null && nested.length() > 0) ? nested : row;
            String sid = "";
            for (String cand : new String[]{
                video.optString("series_id", ""),
                row.optString("series_id", ""),
                row.optString("keyword", "")
            }) {
                if (cand != null && cand.matches("[1-9][0-9]{5,29}")) { sid = cand; break; }
            }
            String title = firstNonEmpty(
                video.optString("series_name", ""),
                video.optString("series_title", ""),
                row.optString("name", ""),
                video.optString("title", "")
            );
            if (!sid.isEmpty() && !title.isEmpty()) {
                items.put(new JSONObject().put("seriesId", sid).put("title", title));
            }
        }
        return new JSONObject().put("items", items);
    }

    private static String firstNonEmpty(String... values) {
        if (values == null) return "";
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    static synchronized TvBoxLanPushServer ensureLanServer(Context context) {
        if (lanServer != null) return lanServer;
        final Context app = context.getApplicationContext();
        final TvBoxStore store = TvBoxStore.shared(app);
        final TvBoxEngine engine = TvBoxEngine.shared(app);
        lanServer = new TvBoxLanPushServer(new TvBoxLanPushServer.Listener() {
            @Override public void onPushConfigUrl(String name, String url) throws Exception {
                engine.resetRuntimes();
                JSONObject st = store.addConfigUrl(name, url);
                TvBoxBridge.notifyExternalStateUpdate(st, "已接收手机推送的 TVBox 订阅");
            }
            @Override public void onPushConfigText(String name, String json) throws Exception {
                engine.resetRuntimes();
                JSONObject st = store.addConfigText(name, json, "text");
                TvBoxBridge.notifyExternalStateUpdate(st, "已接收手机推送的 TVBox 配置");
            }
            @Override public void onPushPan(String provider, String value) throws Exception {
                engine.resetRuntimes();
                JSONObject st = store.savePanCredentials(new JSONObject().put(provider, value));
                TvBoxBridge.notifyExternalStateUpdate(st, "已接收手机推送的网盘凭证（已加密保存）");
            }
            @androidx.media3.common.util.UnstableApi
            @Override public void onPushPlayUrl(String title, String url) throws Exception {
                JSONObject payload = new JSONObject()
                    .put("siteKey", "__push__")
                    .put("siteName", "手机推送")
                    .put("vodId", "push_" + System.currentTimeMillis())
                    .put("vodName", (title == null || title.trim().isEmpty()) ? "手机推送播放" : title.trim())
                    .put("lines", new JSONArray().put(new JSONObject()
                        .put("flag", "直推")
                        .put("episodes", new JSONArray().put(new JSONObject().put("name", "第1集").put("url", url)))))
                    .put("lineIndex", 0)
                    .put("epIndex", 0);
                MAIN.post(() -> {
                    String launchId = TvBoxPlayerActivity.stashLaunchPayload(payload);
                    Intent intent = new Intent(app, TvBoxPlayerActivity.class).putExtra("launchId", launchId);
                    launchOnTvOrFallback(app, intent);
                });
            }
            @Override public void onPushIptvUrl(String name, String url) throws Exception {
                IptvStore.shared(app).addUrl(name, url);
                TvBoxBridge.notifyExternalStateUpdate(null, "已接收手机推送的 IPTV 直播订阅");
            }
            @Override public void onPushIptvText(String name, String content) throws Exception {
                IptvStore.shared(app).addText(name, content, "text");
                TvBoxBridge.notifyExternalStateUpdate(null, "已接收手机推送的 IPTV 直播列表");
            }
            @Override public void onPushIptvEpg(String url) throws Exception {
                IptvStore.shared(app).saveEpgConfig(true, url);
                TvBoxBridge.notifyExternalStateUpdate(null, "已更新 IPTV 电子节目单（EPG）地址");
            }
            @Override public String onPushDanmaku(String url, String rawContent) throws Exception {
                if (!TvBoxPlayerActivity.pushLiveDanmaku(url, rawContent)) {
                    throw new IOException("当前没有正在播放的 TVBox 影片，请先打开影片后再推送弹幕");
                }
                return "弹幕已推送到正在播放的影片";
            }
            @Override public JSONObject onExportBackup() throws Exception {
                return buildFullBackup(app);
            }
            @Override public String onImportBackup(JSONObject backup) throws Exception {
                return applyFullBackup(app, backup, "局域网备份");
            }
            @Override public void onPushSearch(String target, String keyword) throws Exception {
                String kw = keyword == null ? "" : keyword.trim();
                if (kw.isEmpty()) throw new IOException("搜索关键词为空");
                MAIN.post(() -> {
                    Intent intent = "hongguo".equalsIgnoreCase(target)
                        ? new Intent(app, TvSearchActivity.class).putExtra("keyword", kw)
                        : new Intent(app, TvBoxNativeActivity.class).putExtra("keyword", kw);
                    launchOnTvOrFallback(app, intent);
                    Toast.makeText(app, "已接收手机推送搜索：" + kw, Toast.LENGTH_SHORT).show();
                });
            }
            @Override public void onPushHongguoSeries(String seriesId) throws Exception {
                if (seriesId == null || !seriesId.matches("[1-9][0-9]{5,29}")) throw new IOException("剧集 ID 无效");
                MAIN.post(() -> {
                    launchOnTvOrFallback(app, new Intent(app, TvDetailActivity.class).putExtra("seriesId", seriesId));
                    Toast.makeText(app, "已打开手机推送的红果短剧", Toast.LENGTH_SHORT).show();
                });
            }
            @Override public String onPushHongguoTitle(String dramaTitle) throws Exception {
                JSONObject matched = lookupTopHongguoSeriesByTitle(app, dramaTitle);
                if (matched != null) {
                    String sid = matched.optString("seriesId", "");
                    String foundTitle = matched.optString("title", dramaTitle);
                    onPushHongguoSeries(sid);
                    return "已识别《" + foundTitle + "》并在电视打开详情";
                }
                onPushSearch("hongguo", dramaTitle);
                return "已在电视搜索红果短剧《" + dramaTitle + "》";
            }
        });
        return lanServer;
    }

    static synchronized void stopLanServer() {
        if (lanServer != null) {
            lanServer.stop();
        }
    }

    static JSONObject buildFullBackup(Context context) throws Exception {
        Context app = context.getApplicationContext();
        JSONObject backup = new JSONObject();
        backup.put("schemaVersion", 3);
        backup.put("exportedAt", System.currentTimeMillis());
        backup.put("appVersion", BuildConfig.VERSION_NAME);
        backup.put("tvbox", TvBoxStore.shared(app).exportBackup());
        backup.put("iptv", IptvStore.shared(app).exportBackup());
        try { backup.put("playerOptions", PlayerOptions.read(app)); } catch (Exception ignored) {}
        try {
            JSONArray extHist = SourceHistoryStore.exportBackup(app);
            if (extHist.length() > 0) backup.put("sourceHistory", extHist);
        } catch (Exception ignored) {}
        try {
            JSONArray extFav = SourceFavoritesStore.exportBackup(app);
            if (extFav.length() > 0) backup.put("sourceFavorites", extFav);
        } catch (Exception ignored) {}
        try {
            JSONObject guest = LibraryStore.exportGuestBackup(app);
            if (guest.optJSONArray("favorites") != null && guest.getJSONArray("favorites").length() > 0
                || guest.optJSONArray("history") != null && guest.getJSONArray("history").length() > 0) {
                backup.put("hongguoGuest", guest);
            }
        } catch (Exception ignored) {}
        return backup;
    }

    static String applyFullBackup(Context context, JSONObject backup, String sourceLabel) throws Exception {
        return applyFullBackup(context, backup, sourceLabel, true);
    }

    static String applyFullBackup(Context context, JSONObject backup, String sourceLabel, boolean notifyToast) throws Exception {
        if (backup == null) throw new IOException("备份数据无效");
        Context app = context.getApplicationContext();
        List<String> parts = new ArrayList<>();
        JSONObject tvb = backup.optJSONObject("tvbox");
        if (tvb != null) {
            TvBoxStore store = TvBoxStore.shared(app);
            String s = store.importBackup(tvb);
            if (!s.isEmpty()) parts.add(s);
            TvBoxEngine.shared(app).resetRuntimes();
            TvBoxBridge.notifyExternalStateUpdate(store.getState(), null);
        }
        JSONObject iptv = backup.optJSONObject("iptv");
        if (iptv != null) {
            String s = IptvStore.shared(app).importBackup(iptv);
            if (!s.isEmpty()) parts.add(s);
        }
        JSONObject opts = backup.optJSONObject("playerOptions");
        if (opts != null) {
            try { PlayerOptions.update(app, opts); parts.add("播放偏好"); } catch (Exception ignored) {}
        }
        JSONArray extHist = backup.optJSONArray("sourceHistory");
        if (extHist != null && extHist.length() > 0) {
            try {
                int added = SourceHistoryStore.importBackup(app, extHist);
                if (added > 0) parts.add(added + " 条外源续播");
            } catch (Exception ignored) {}
        }
        JSONArray extFav = backup.optJSONArray("sourceFavorites");
        if (extFav != null && extFav.length() > 0) {
            try {
                int added = SourceFavoritesStore.importBackup(app, extFav);
                if (added > 0) parts.add(added + " 条外源收藏");
            } catch (Exception ignored) {}
        }
        JSONObject guest = backup.optJSONObject("hongguoGuest");
        if (guest != null) {
            try {
                String s = LibraryStore.importGuestBackup(app, guest);
                if (!s.isEmpty()) parts.add(s);
            } catch (Exception ignored) {}
        }
        String summary = parts.isEmpty() ? "配置已校验（无新增项）" : String.join("，", parts);
        if (notifyToast) {
            TvBoxBridge.notifyExternalStateUpdate(null, "已还原" + sourceLabel + "：" + summary);
        } else {
            TvBoxBridge.notifyExternalStateUpdate(TvBoxStore.shared(app).getState(), null);
        }
        return summary;
    }

    /** Opens a TV-friendly QR dialog running the LAN companion HTTP server. */
    public static void showLanCompanionDialog(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        WORK.execute(() -> {
            try {
                TvBoxLanPushServer server = ensureLanServer(activity);
                JSONObject status = server.start();
                String url = status.optString("url", "");
                Bitmap qr = TvBoxQr.renderBitmap(url, 360);
                MAIN.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    LinearLayout box = new LinearLayout(activity);
                    box.setOrientation(LinearLayout.VERTICAL);
                    box.setGravity(Gravity.CENTER_HORIZONTAL);
                    box.setPadding(TvUi.dp(activity, 20), TvUi.dp(activity, 14), TvUi.dp(activity, 20), TvUi.dp(activity, 10));

                    if (qr != null) {
                        ImageView iv = new ImageView(activity);
                        iv.setImageBitmap(qr);
                        iv.setBackgroundColor(Color.WHITE);
                        iv.setPadding(TvUi.dp(activity, 8), TvUi.dp(activity, 8), TvUi.dp(activity, 8), TvUi.dp(activity, 8));
                        box.addView(iv, new LinearLayout.LayoutParams(TvUi.dp(activity, 220), TvUi.dp(activity, 220)));
                    }

                    TextView urlTv = TvUi.text(activity, url, 15, TvUi.TEXT);
                    urlTv.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(-1, -2);
                    ulp.topMargin = TvUi.dp(activity, 10);
                    box.addView(urlTv, ulp);

                    TextView tip = TvUi.text(activity,
                        "同一 Wi-Fi 下用手机微信/浏览器扫码，即可直接推送：\n• TVBox 订阅源 / 网盘 Cookie / 视频直链 / 实时弹幕\n• IPTV 直播订阅 / EPG 节目单\n• 手机打字直搜（红果短剧或 TVBox）与一键配置备份还原",
                        13, TvUi.MUTED);
                    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
                    tlp.topMargin = TvUi.dp(activity, 8);
                    box.addView(tip, tlp);

                    dismissCompanionDialog();
                    AlertDialog dlg = new AlertDialog.Builder(activity)
                        .setTitle("局域网扫码伴侣（服务已启动）")
                        .setView(box)
                        .setPositiveButton("保持后台运行", null)
                        .setNegativeButton("停止扫码服务", (d, w) -> {
                            stopLanServer();
                            Toast.makeText(activity, "已停止局域网扫码伴侣服务", Toast.LENGTH_SHORT).show();
                        }).create();
                    activeCompanionDialog = dlg;
                    dlg.show();
                });
            } catch (Exception err) {
                MAIN.post(() -> TvUi.error(activity, TvUi.message(err), () -> showLanCompanionDialog(activity)));
            }
        });
    }

    /** Opens a TV-friendly WebDAV cross-device sync management dialog. */
    public static void showWebDavDialog(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        WORK.execute(() -> {
            try {
                TvBoxStore store = TvBoxStore.shared(activity);
                JSONObject st = store.getState();
                JSONObject wd = st.optJSONObject("webdav");
                String url = wd == null ? "" : wd.optString("url", "");
                String mediaUrl = wd == null ? "" : wd.optString("mediaUrl", "");
                boolean mountMedia = wd == null || wd.optBoolean("mountMedia", true);
                String user = wd == null ? "" : wd.optString("username", "");
                boolean hasPass = wd != null && wd.optBoolean("hasPassword", false);
                boolean autoSync = wd != null && wd.optBoolean("autoSync", false);
                String lastLabel = wd == null ? "" : wd.optString("lastAction", wd.optString("lastSyncLabel", ""));
                MAIN.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    String statusLine = (url.isEmpty() && mediaUrl.isEmpty())
                        ? "未配置（公网需 HTTPS，局域网 Alist/NAS 影视目录支持 HTTP）"
                        : (!url.isEmpty() ? url : mediaUrl) + (user.isEmpty() ? "" : " · " + user) + (hasPass ? " · 密码已加密" : "")
                            + (lastLabel.isEmpty() ? "" : "\n最近同步：" + lastLabel);
                    String[] actions = {
                        "1. 设置 WebDAV 备份地址（" + (url.isEmpty() ? "未填写" : "已填写") + "）",
                        "2. 设置用户名（" + (user.isEmpty() ? "未填写" : user) + "）",
                        "3. 设置密码（" + (hasPass ? "已加密保存" : "未设置") + "）",
                        "4. 设置云盘影视直连目录（" + (mediaUrl.isEmpty() ? "默认复用上方目录" : mediaUrl) + "）",
                        "📂 TVBox 云盘影视挂载：" + (mountMedia ? "已开启（可在 TVBox 站源直接浏览 4K 影视与字幕）" : "已关闭（点击开启）"),
                        "⚡ 自动双向同步：" + (autoSync ? "已开启（启动与退播自动合并回传）" : "已关闭（点击开启）"),
                        "🔄 立即双向合并同步（拉取合并最新进度并回传）",
                        "🔗 测试 WebDAV 连接",
                        "⬆ 上传当前非敏感配置到云端",
                        "⬇ 从云端下载并还原配置",
                        "🔍 检查云端是否有更新",
                        "✕ 清除 WebDAV 配置"
                    };
                    new AlertDialog.Builder(activity)
                        .setTitle("WebDAV 跨端同步与云盘挂载\n" + statusLine)
                        .setItems(actions, (d, which) -> {
                            if (which == 0) {
                                TvUi.promptInput(activity, "WebDAV HTTPS 备份地址", "如 https://dav.jianguoyun.com/dav/hongguo/",
                                    url, "保存", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                                    val -> saveWebDavField(activity, val, user, "", false, null, null, null));
                            } else if (which == 1) {
                                TvUi.promptInput(activity, "WebDAV 用户名", "输入账号或邮箱",
                                    user, "保存", InputType.TYPE_CLASS_TEXT,
                                    val -> saveWebDavField(activity, url, val, "", false, null, null, null));
                            } else if (which == 2) {
                                TvUi.promptInput(activity, "WebDAV 应用密码", "输入应用专用密码（本地加密保存）",
                                    "", "加密保存", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD,
                                    val -> saveWebDavField(activity, url, user, val, false, null, null, null));
                            } else if (which == 3) {
                                TvUi.promptInput(activity, "云盘影视直连目录（可选）", "留空复用上方目录；支持局域网 http://192.168.x.x:5244/dav/",
                                    mediaUrl, "保存", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                                    val -> saveWebDavField(activity, url, user, "", false, null, val, null));
                            } else if (which == 4) {
                                saveWebDavField(activity, url, user, "", false, null, null, Boolean.valueOf(!mountMedia));
                            } else if (which == 5) {
                                if (!autoSync && url.isEmpty()) {
                                    Toast.makeText(activity, "请先填写 WebDAV 备份地址再开启自动同步", Toast.LENGTH_SHORT).show();
                                    return;
                                }
                                saveWebDavField(activity, url, user, "", false, Boolean.valueOf(!autoSync), null, null);
                            } else if (which == 6) {
                                runWebDavTask(activity, "正在执行 WebDAV 双向增量合并同步…", () -> {
                                    JSONObject res = WebDavAutoSync.syncNow(activity, false, "手动双向合并同步", false);
                                    return res.optString("message", "双向合并同步完成");
                                });
                            } else if (which == 7) {
                                runWebDavTask(activity, "正在测试 WebDAV 连接…", () -> {
                                    String[] c = store.getWebDavCredentials();
                                    if (c[0].isEmpty()) throw new IOException("请先填写 WebDAV 备份地址");
                                    JSONObject r = WebDavSyncClient.testConnection(c[0], c[1], c[2]);
                                    return r.optString("message", "WebDAV 连接正常");
                                });
                            } else if (which == 8) {
                                runWebDavTask(activity, "正在上传备份到 WebDAV…", () -> {
                                    String[] c = store.getWebDavCredentials();
                                    if (c[0].isEmpty()) throw new IOException("请先填写 WebDAV 地址与凭据");
                                    JSONObject backup = buildFullBackup(activity);
                                    WebDavSyncClient.uploadBackup(c[0], c[1], c[2], backup.toString(2));
                                    store.markWebDavSynced("已上传备份");
                                    return "已成功上传非敏感配置备份（含 TVBox/IPTV/播放偏好/外源续播与收藏）";
                                });
                            } else if (which == 9) {
                                runWebDavTask(activity, "正在从 WebDAV 下载并还原…", () -> {
                                    String[] c = store.getWebDavCredentials();
                                    if (c[0].isEmpty()) throw new IOException("请先填写 WebDAV 地址与凭据");
                                    JSONObject backup = WebDavSyncClient.downloadBackup(c[0], c[1], c[2]);
                                    String summary = applyFullBackup(activity, backup, "WebDAV 云端备份");
                                    store.markWebDavSynced("已从云端还原");
                                    return "云端还原完成：" + summary;
                                });
                            } else if (which == 10) {
                                runWebDavTask(activity, "正在检查云端备份…", () -> {
                                    String[] c = store.getWebDavCredentials();
                                    if (c[0].isEmpty()) throw new IOException("请先填写 WebDAV 地址");
                                    JSONObject info = WebDavSyncClient.probeRemoteInfo(c[0], c[1], c[2]);
                                    if (!info.optBoolean("exists", false)) return "云端尚未存在备份文件";
                                    long localAt = store.getWebDavLastSyncAt();
                                    long remoteAt = info.optLong("remoteModifiedMs", 0L);
                                    boolean newer = remoteAt > 0L && (localAt <= 0L || remoteAt > localAt + 5_000L);
                                    return newer ? "检测到云端有更新的备份，可选择「双向合并同步」或「从云端下载并还原配置」" : "当前配置已是最新";
                                });
                            } else if (which == 11) {
                                saveWebDavField(activity, "", "", "", true, Boolean.FALSE, "", Boolean.TRUE);
                            }
                        }).setNegativeButton("关闭", null).show();
                });
            } catch (Exception err) {
                MAIN.post(() -> TvUi.error(activity, TvUi.message(err), null));
            }
        });
    }

    private static void saveWebDavField(Activity activity, String url, String user, String pass,
                                        boolean clearPass, Boolean autoSync, String mediaUrl, Boolean mountMedia) {
        WORK.execute(() -> {
            try {
                TvBoxStore.shared(activity).saveWebDavConfig(url, user, pass, clearPass, autoSync, mediaUrl, mountMedia, false);
                if (Boolean.TRUE.equals(autoSync)) {
                    WebDavAutoSync.triggerOnStartup(activity);
                }
                MAIN.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    String toast = clearPass ? "已清除 WebDAV 配置"
                        : autoSync != null ? (autoSync.booleanValue() ? "已开启自动双向增量同步" : "已关闭自动双向增量同步")
                        : mountMedia != null ? (mountMedia.booleanValue() ? "已开启 TVBox 云盘影视挂载" : "已关闭 TVBox 云盘影视挂载")
                        : "WebDAV 配置已保存";
                    Toast.makeText(activity, toast, Toast.LENGTH_SHORT).show();
                    if (!clearPass) showWebDavDialog(activity);
                });
            } catch (Exception err) {
                MAIN.post(() -> TvUi.error(activity, TvUi.message(err), null));
            }
        });
    }

    private interface StringTask {
        String run() throws Exception;
    }

    private static void runWebDavTask(Activity activity, String progressText, StringTask task) {
        Toast.makeText(activity, progressText, Toast.LENGTH_SHORT).show();
        WORK.execute(() -> {
            try {
                String msg = task.run();
                MAIN.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    new AlertDialog.Builder(activity).setTitle("WebDAV 同步")
                        .setMessage(msg).setPositiveButton("确定", null).show();
                });
            } catch (Exception err) {
                MAIN.post(() -> TvUi.error(activity, TvUi.message(err), null));
            }
        });
    }

    // ---- Direct TVBox Custom Interface Management Inside Settings (No need to enter TVBox) ----

    public interface SettingsCallback {
        void onUpdated(String message);
    }

    public static String tvBoxConfigSummary(Context context) {
        try {
            JSONObject st = TvBoxStore.shared(context).getState();
            JSONArray configs = st.optJSONArray("configs");
            if (configs == null || configs.length() == 0) {
                return "未配置 · 点击自定义";
            }
            String activeId = st.optString("activeConfigId", "");
            JSONObject active = null;
            for (int i = 0; i < configs.length(); i++) {
                JSONObject c = configs.optJSONObject(i);
                if (c != null && activeId.equals(c.optString("id"))) {
                    active = c;
                    break;
                }
            }
            if (active == null) active = configs.optJSONObject(0);
            String name = active == null ? "已配置" : active.optString("name", "已配置").trim();
            if (name.length() > 14) name = name.substring(0, 14) + "…";
            int siteCount = active == null ? 0 : active.optInt("siteCount", 0);
            return name + "（" + siteCount + " 站 · 点击自定义）";
        } catch (Throwable ignored) {
            return "点击自定义 / 重置";
        }
    }

    public static void showTvBoxConfigDialog(Activity activity, SettingsCallback callback) {
        WORK.execute(() -> {
            JSONObject st;
            try {
                st = TvBoxStore.shared(activity).getState();
            } catch (Throwable err) {
                if (err instanceof OutOfMemoryError) throw (OutOfMemoryError) err;
                st = new JSONObject();
            }
            final JSONObject state = st;
            MAIN.post(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                renderTvBoxConfigDialog(activity, state, callback);
            });
        });
    }

    private static void renderTvBoxConfigDialog(Activity activity, JSONObject state, SettingsCallback callback) {
        JSONArray configs = state.optJSONArray("configs");
        int cfgCount = configs == null ? 0 : configs.length();
        String activeId = state.optString("activeConfigId", "");
        String activeName = "未配置";
        String activeUrl = "";
        if (configs != null) {
            for (int i = 0; i < configs.length(); i++) {
                JSONObject c = configs.optJSONObject(i);
                if (c != null && activeId.equals(c.optString("id"))) {
                    activeName = c.optString("name", "已配置");
                    activeUrl = c.optString("url", "");
                    break;
                }
            }
        }
        boolean allowJar = state.optBoolean("allowJar", false);
        JSONArray repos = state.optJSONArray("repos");

        List<String> items = new ArrayList<>();
        items.add("+ 自定义输入 TVBox 接口地址（单仓 / 多仓 URL）");
        items.add("+ 粘贴自定义 TVBox JSON 配置内容");
        items.add("⭐ 一键导入预设接口（含免 Jar · 兼容安卓 5.0+）");
        if (cfgCount > 0) {
            items.add("📂 切换 / 刷新 / 删除已保存接口（共 " + cfgCount + " 个）");
        }
        if (repos != null && repos.length() > 1) {
            items.add("🔀 切换当前多仓子线路（当前：" + state.optString("activeRepoName", "默认") + "）");
        }
        items.add("🛡️ 远程 .jar 爬虫开关（当前：" + (allowJar ? "已开启" : "已关闭") + "，安卓 5.0 建议关闭）");
        items.add("🚨 清空全部 TVBox 接口与缓存（闪退 / 异常恢复）");

        final String prefillUrl = activeUrl;
        new AlertDialog.Builder(activity)
            .setTitle("TVBox 接口配置（当前：" + activeName + "）")
            .setItems(items.toArray(new String[0]), (d, which) -> {
                String picked = items.get(which);
                if (picked.contains("接口地址")) {
                    TvUi.promptInput(activity, "自定义 TVBox 接口地址",
                        "输入任意 http/https 单仓、多仓、加密或中文域名接口 URL（导入后自动切换并开启 TVBox 入口）",
                        prefillUrl, "导入并启用",
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                        url -> {
                            if (url.isEmpty()) return;
                            runSettingsStoreOp(activity, "正在拉取并解析自定义 TVBox 接口…", true, callback, () -> {
                                TvBoxEngine.shared(activity).resetRuntimes();
                                TvNativePrefs.finishTvBoxSiteLoad(activity);
                                JSONObject next = TvBoxStore.shared(activity).addConfigUrl("", url);
                                int count = next.optJSONArray("sites") == null ? 0 : next.optJSONArray("sites").length();
                                return new OpOutcome(next, "已启用自定义 TVBox 接口（共 " + count + " 站）");
                            });
                        });
                } else if (picked.contains("粘贴")) {
                    TvUi.promptInput(activity, "粘贴自定义 TVBox JSON 配置",
                        "粘贴标准 JSON 或带注释 TVBox 配置文本",
                        "", "导入并启用",
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE,
                        json -> {
                            if (json.isEmpty()) return;
                            runSettingsStoreOp(activity, "正在解析自定义 JSON 配置…", true, callback, () -> {
                                TvBoxEngine.shared(activity).resetRuntimes();
                                TvNativePrefs.finishTvBoxSiteLoad(activity);
                                JSONObject next = TvBoxStore.shared(activity).addConfigText("自定义 JSON", json, "text");
                                int count = next.optJSONArray("sites") == null ? 0 : next.optJSONArray("sites").length();
                                return new OpOutcome(next, "已导入自定义 TVBox JSON（共 " + count + " 站）");
                            });
                        });
                } else if (picked.startsWith("⭐")) {
                    showSettingsPresetsDialog(activity, callback);
                } else if (picked.startsWith("📂")) {
                    showSettingsSavedConfigsDialog(activity, configs, activeId, callback);
                } else if (picked.startsWith("🔀")) {
                    showSettingsMultiRepoDialog(activity, activeId, repos, state.optString("activeRepoUrl", ""), callback);
                } else if (picked.startsWith("🛡️")) {
                    if (!allowJar) {
                        new AlertDialog.Builder(activity).setTitle("开启远程 .jar 爬虫支持？")
                            .setMessage("开启后可加载第三方自定义爬虫 JAR。\n提示：部分第三方 JAR 仅针对高版本安卓编译，安卓 5.0 设备建议保持关闭或优先选用免 Jar 接口。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("确认开启", (cd, cw) -> runSettingsStoreOp(activity, "正在开启远程 Jar 支持…", false, callback, () -> {
                                TvBoxEngine.shared(activity).resetRuntimes();
                                return new OpOutcome(TvBoxStore.shared(activity).setAllowJar(true), "已开启 TVBox 远程 Jar 支持");
                            })).show();
                    } else {
                        runSettingsStoreOp(activity, "正在关闭远程 Jar 支持…", false, callback, () -> {
                            TvBoxEngine.shared(activity).resetRuntimes();
                            return new OpOutcome(TvBoxStore.shared(activity).setAllowJar(false), "已关闭 TVBox 远程 Jar 支持");
                        });
                    }
                } else if (picked.startsWith("🚨")) {
                    new AlertDialog.Builder(activity).setTitle("清空全部 TVBox 接口与缓存？")
                        .setMessage("将删除所有已保存的 TVBox 接口配置、关闭远程 Jar 并清理爬虫缓存，方便重新输入自定义接口（TVBox 收藏、观看历史与红果短剧数据保留）。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("确认清空", (cd, cw) -> runSettingsStoreOp(activity, "正在清空 TVBox 接口与缓存…", false, callback, () -> {
                            TvBoxEngine.shared(activity).resetRuntimes();
                            TvNativePrefs.finishTvBoxSiteLoad(activity);
                            JSONObject next = TvBoxStore.shared(activity).resetConfigs();
                            return new OpOutcome(next, "已清空全部 TVBox 接口与缓存，可重新添加自定义接口");
                        })).show();
                }
            })
            .setNegativeButton("关闭", null)
            .show();
    }

    private static void showSettingsPresetsDialog(Activity activity, SettingsCallback callback) {
        String[] labels = new String[TvBoxPresets.ALL.length];
        for (int i = 0; i < TvBoxPresets.ALL.length; i++) {
            TvBoxPresets.Preset p = TvBoxPresets.ALL[i];
            String compat = p.needsJar ? "含Jar · 建议安卓7.0+" : "免Jar · 兼容安卓5.0+";
            labels[i] = p.name + " [" + compat + " · " + p.tag + "]\n" + p.desc;
        }
        new AlertDialog.Builder(activity).setTitle("选择预设接口导入")
            .setItems(labels, (d, which) -> {
                TvBoxPresets.Preset p = TvBoxPresets.ALL[which];
                runSettingsStoreOp(activity, "正在导入「" + p.name + "」…", true, callback, () -> {
                    TvBoxEngine.shared(activity).resetRuntimes();
                    TvNativePrefs.finishTvBoxSiteLoad(activity);
                    JSONObject next = TvBoxStore.shared(activity).addPreset(p.id);
                    return new OpOutcome(next, "已导入「" + p.name + "」并设为当前 TVBox 接口");
                });
            })
            .setNegativeButton("取消", null).show();
    }

    private static void showSettingsSavedConfigsDialog(Activity activity, JSONArray configs, String activeId, SettingsCallback callback) {
        if (configs == null || configs.length() == 0) return;
        String[] labels = new String[configs.length()];
        for (int i = 0; i < configs.length(); i++) {
            JSONObject c = configs.optJSONObject(i);
            if (c == null) { labels[i] = "配置"; continue; }
            String id = c.optString("id", "");
            String url = c.optString("url", "");
            labels[i] = (id.equals(activeId) ? "✓ " : "") + c.optString("name", "接口")
                + "（" + c.optInt("siteCount", 0) + " 站）" + (url.isEmpty() ? "" : "\n" + url);
        }
        new AlertDialog.Builder(activity).setTitle("管理已保存的 TVBox 接口")
            .setItems(labels, (d, which) -> {
                JSONObject c = configs.optJSONObject(which);
                if (c == null) return;
                String id = c.optString("id", "");
                String name = c.optString("name", "接口");
                new AlertDialog.Builder(activity).setTitle(name)
                    .setItems(new String[]{ "切换到此接口", "在线刷新此接口", "删除此接口" }, (ad, aw) -> {
                        if (aw == 0) {
                            runSettingsStoreOp(activity, "正在切换接口…", false, callback, () -> {
                                TvBoxEngine.shared(activity).resetRuntimes();
                                TvNativePrefs.finishTvBoxSiteLoad(activity);
                                return new OpOutcome(TvBoxStore.shared(activity).selectConfig(id), "已切换 TVBox 接口为「" + name + "」");
                            });
                        } else if (aw == 1) {
                            runSettingsStoreOp(activity, "正在刷新接口…", false, callback, () -> {
                                TvBoxEngine.shared(activity).resetRuntimes();
                                TvNativePrefs.finishTvBoxSiteLoad(activity);
                                return new OpOutcome(TvBoxStore.shared(activity).refreshConfig(id), "已刷新 TVBox 接口「" + name + "」");
                            });
                        } else if (aw == 2) {
                            runSettingsStoreOp(activity, "正在删除接口…", false, callback, () -> {
                                TvBoxEngine.shared(activity).resetRuntimes();
                                TvNativePrefs.finishTvBoxSiteLoad(activity);
                                return new OpOutcome(TvBoxStore.shared(activity).removeConfig(id), "已删除 TVBox 接口「" + name + "」");
                            });
                        }
                    }).setNegativeButton("取消", null).show();
            }).setNegativeButton("关闭", null).show();
    }

    private static void showSettingsMultiRepoDialog(Activity activity, String cfgId, JSONArray repos, String activeUrl, SettingsCallback callback) {
        if (repos == null || repos.length() == 0) return;
        String[] labels = new String[repos.length()];
        for (int i = 0; i < repos.length(); i++) {
            JSONObject r = repos.optJSONObject(i);
            String u = r == null ? "" : r.optString("url", "");
            String n = r == null ? ("子仓 " + (i + 1)) : r.optString("name", "子仓 " + (i + 1));
            labels[i] = (u.equals(activeUrl) ? "✓ " : "") + n;
        }
        new AlertDialog.Builder(activity).setTitle("切换多仓子线路")
            .setItems(labels, (d, which) -> {
                JSONObject r = repos.optJSONObject(which);
                if (r == null) return;
                String u = r.optString("url", "");
                String n = r.optString("name", "子仓");
                runSettingsStoreOp(activity, "正在切换子仓「" + n + "」…", false, callback, () -> {
                    TvBoxEngine.shared(activity).resetRuntimes();
                    TvNativePrefs.finishTvBoxSiteLoad(activity);
                    return new OpOutcome(TvBoxStore.shared(activity).switchRepo(cfgId, u), "已切换多仓子线路为「" + n + "」");
                });
            }).setNegativeButton("取消", null).show();
    }

    private static final class OpOutcome {
        final JSONObject state;
        final String notice;
        OpOutcome(JSONObject state, String notice) {
            this.state = state;
            this.notice = notice;
        }
    }

    private interface OpTask {
        OpOutcome run() throws Exception;
    }

    private static void runSettingsStoreOp(Activity activity, String progressMsg, boolean autoEnableEntry, SettingsCallback callback, OpTask task) {
        Toast.makeText(activity, progressMsg, Toast.LENGTH_SHORT).show();
        WORK.execute(() -> {
            try {
                OpOutcome res = task.run();
                if (autoEnableEntry && !TvNativePrefs.showTvBox(activity)) {
                    TvNativePrefs.setShowTvBox(activity, true);
                }
                TvBoxBridge.notifyExternalStateUpdate(res.state, null);
                MAIN.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    Toast.makeText(activity, res.notice, Toast.LENGTH_LONG).show();
                    if (callback != null) callback.onUpdated(res.notice);
                });
            } catch (Throwable err) {
                if (err instanceof OutOfMemoryError) throw (OutOfMemoryError) err;
                MAIN.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    TvUi.error(activity, TvUi.message(err), null);
                });
            }
        });
    }
}
