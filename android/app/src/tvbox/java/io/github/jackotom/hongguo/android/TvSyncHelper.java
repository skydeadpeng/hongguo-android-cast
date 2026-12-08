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

    private TvSyncHelper() {}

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
                    Activity fg = TvBoxHook.foregroundActivity();
                    if (fg != null) {
                        String launchId = TvBoxPlayerActivity.stashLaunchPayload(payload);
                        Intent intent = new Intent(fg, TvBoxPlayerActivity.class).putExtra("launchId", launchId);
                        TvPlay.launch(fg, intent);
                    }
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
                    Activity fg = TvBoxHook.foregroundActivity();
                    if (fg == null) return;
                    if ("hongguo".equalsIgnoreCase(target)) {
                        TvPlay.launch(fg, new Intent(fg, TvSearchActivity.class).putExtra("keyword", kw));
                    } else {
                        TvPlay.launch(fg, new Intent(fg, TvBoxNativeActivity.class).putExtra("keyword", kw));
                    }
                    Toast.makeText(fg, "已接收手机推送搜索：" + kw, Toast.LENGTH_SHORT).show();
                });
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
        backup.put("schemaVersion", 2);
        backup.put("exportedAt", System.currentTimeMillis());
        backup.put("appVersion", BuildConfig.VERSION_NAME);
        backup.put("tvbox", TvBoxStore.shared(app).exportBackup());
        backup.put("iptv", IptvStore.shared(app).exportBackup());
        try { backup.put("playerOptions", PlayerOptions.read(app)); } catch (Exception ignored) {}
        try {
            JSONArray extHist = SourceHistoryStore.exportBackup(app);
            if (extHist.length() > 0) backup.put("sourceHistory", extHist);
        } catch (Exception ignored) {}
        return backup;
    }

    static String applyFullBackup(Context context, JSONObject backup, String sourceLabel) throws Exception {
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
        String summary = parts.isEmpty() ? "配置已校验（无新增项）" : String.join("，", parts);
        TvBoxBridge.notifyExternalStateUpdate(null, "已还原" + sourceLabel + "：" + summary);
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

                    new AlertDialog.Builder(activity)
                        .setTitle("局域网扫码伴侣（服务已启动）")
                        .setView(box)
                        .setPositiveButton("保持后台运行", null)
                        .setNegativeButton("停止扫码服务", (d, w) -> {
                            stopLanServer();
                            Toast.makeText(activity, "已停止局域网扫码伴侣服务", Toast.LENGTH_SHORT).show();
                        }).show();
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
                String user = wd == null ? "" : wd.optString("username", "");
                boolean hasPass = wd != null && wd.optBoolean("hasPassword", false);
                String lastLabel = wd == null ? "" : wd.optString("lastSyncLabel", "");
                MAIN.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    String statusLine = url.isEmpty()
                        ? "未配置（仅支持 HTTPS，如坚果云 / Alist / Nextcloud）"
                        : url + (user.isEmpty() ? "" : " · " + user) + (hasPass ? " · 密码已加密" : "")
                            + (lastLabel.isEmpty() ? "" : "\n最近同步：" + lastLabel);
                    String[] actions = {
                        "1. 设置 WebDAV 地址（" + (url.isEmpty() ? "未填写" : "已填写") + "）",
                        "2. 设置用户名（" + (user.isEmpty() ? "未填写" : user) + "）",
                        "3. 设置密码（" + (hasPass ? "已加密保存" : "未设置") + "）",
                        "🔗 测试 WebDAV 连接",
                        "⬆ 上传当前非敏感配置到云端",
                        "⬇ 从云端下载并还原配置",
                        "🔍 检查云端是否有更新",
                        "✕ 清除 WebDAV 配置"
                    };
                    new AlertDialog.Builder(activity)
                        .setTitle("WebDAV 跨端同步\n" + statusLine)
                        .setItems(actions, (d, which) -> {
                            if (which == 0) {
                                TvUi.promptInput(activity, "WebDAV HTTPS 地址", "如 https://dav.jianguoyun.com/dav/hongguo/",
                                    url, "保存", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                                    val -> saveWebDavField(activity, val, user, "", false));
                            } else if (which == 1) {
                                TvUi.promptInput(activity, "WebDAV 用户名", "输入账号或邮箱",
                                    user, "保存", InputType.TYPE_CLASS_TEXT,
                                    val -> saveWebDavField(activity, url, val, "", false));
                            } else if (which == 2) {
                                TvUi.promptInput(activity, "WebDAV 应用密码", "输入应用专用密码（本地加密保存）",
                                    "", "加密保存", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD,
                                    val -> saveWebDavField(activity, url, user, val, false));
                            } else if (which == 3) {
                                runWebDavTask(activity, "正在测试 WebDAV 连接…", () -> {
                                    String[] c = store.getWebDavCredentials();
                                    if (c[0].isEmpty()) throw new IOException("请先填写 WebDAV 地址");
                                    JSONObject r = WebDavSyncClient.testConnection(c[0], c[1], c[2]);
                                    return r.optString("message", "WebDAV 连接正常");
                                });
                            } else if (which == 4) {
                                runWebDavTask(activity, "正在上传备份到 WebDAV…", () -> {
                                    String[] c = store.getWebDavCredentials();
                                    if (c[0].isEmpty()) throw new IOException("请先填写 WebDAV 地址与凭据");
                                    JSONObject backup = buildFullBackup(activity);
                                    WebDavSyncClient.uploadBackup(c[0], c[1], c[2], backup.toString(2));
                                    store.markWebDavSynced("已上传备份");
                                    return "已成功上传非敏感配置备份（含 TVBox/IPTV/播放偏好/外源续播）";
                                });
                            } else if (which == 5) {
                                runWebDavTask(activity, "正在从 WebDAV 下载并还原…", () -> {
                                    String[] c = store.getWebDavCredentials();
                                    if (c[0].isEmpty()) throw new IOException("请先填写 WebDAV 地址与凭据");
                                    JSONObject backup = WebDavSyncClient.downloadBackup(c[0], c[1], c[2]);
                                    String summary = applyFullBackup(activity, backup, "WebDAV 云端备份");
                                    store.markWebDavSynced("已从云端还原");
                                    return "云端还原完成：" + summary;
                                });
                            } else if (which == 6) {
                                runWebDavTask(activity, "正在检查云端备份…", () -> {
                                    String[] c = store.getWebDavCredentials();
                                    if (c[0].isEmpty()) throw new IOException("请先填写 WebDAV 地址");
                                    JSONObject info = WebDavSyncClient.probeRemoteInfo(c[0], c[1], c[2]);
                                    if (!info.optBoolean("exists", false)) return "云端尚未存在备份文件";
                                    long localAt = store.getWebDavLastSyncAt();
                                    long remoteAt = info.optLong("remoteModifiedMs", 0L);
                                    boolean newer = remoteAt > 0L && (localAt <= 0L || remoteAt > localAt + 5_000L);
                                    return newer ? "检测到云端有更新的备份，可选择「从云端下载并还原配置」" : "当前配置已是最新";
                                });
                            } else if (which == 7) {
                                saveWebDavField(activity, "", "", "", true);
                            }
                        }).setNegativeButton("关闭", null).show();
                });
            } catch (Exception err) {
                MAIN.post(() -> TvUi.error(activity, TvUi.message(err), null));
            }
        });
    }

    private static void saveWebDavField(Activity activity, String url, String user, String pass, boolean clearPass) {
        WORK.execute(() -> {
            try {
                TvBoxStore.shared(activity).saveWebDavConfig(url, user, pass, clearPass, null);
                MAIN.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    Toast.makeText(activity, clearPass ? "已清除 WebDAV 配置" : "WebDAV 配置已保存", Toast.LENGTH_SHORT).show();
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
}
