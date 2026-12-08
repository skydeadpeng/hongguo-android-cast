package io.github.jackotom.hongguo.android;

import android.content.Context;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Automatic & manual bidirectional LWW (Last-Write-Wins) incremental WebDAV sync engine.
 *
 * Sync workflow:
 * 1. Probes remote WebDAV backup file (hongguo-backup.json).
 * 2. If remote exists, downloads and merges it locally via TvSyncHelper.applyFullBackup (silent LWW
 *    timestamp merge across TVBox, IPTV, 25-source history & favorites, player options, and isolated
 *    Hongguo guest library — never touching official cloud account tokens or pan cookies).
 * 3. Builds the merged schemaVersion 3 snapshot locally.
 * 4. Compares deterministic canonical content digest (excluding volatile exportedAt/appVersion):
 *    - If remote did not exist or local+remote merged state differs from remote, uploads the merged
 *      snapshot back to WebDAV.
 *    - If remote already matches the merged state byte-for-byte semantically, skips redundant PUT.
 *
 * Background triggers (active only when user enables webdav.autoSync):
 * - Process startup (6s delay)
 * - Player exit (8s debounce + 20s minimum cooldown to coalesce episode transitions)
 */
final class WebDavAutoSync {
    static final long STARTUP_DELAY_MS = 6_000L;
    static final long PLAYBACK_EXIT_DEBOUNCE_MS = 8_000L;
    static final long AUTO_COOLDOWN_MS = 20_000L;

    private static final ReentrantLock SYNC_LOCK = new ReentrantLock();
    private static final Object SCHEDULE_LOCK = new Object();
    private static final ScheduledExecutorService SCHEDULER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "hongguo-webdav-autosync");
        t.setDaemon(true);
        return t;
    });

    private static ScheduledFuture<?> pendingTask;
    private static volatile long lastAutoAttemptElapsedMs = 0L;

    private WebDavAutoSync() {}

    static void triggerOnStartup(Context context) {
        if (context == null) return;
        scheduleBackgroundSync(context.getApplicationContext(), STARTUP_DELAY_MS, "启动自动双向同步");
    }

    static void triggerAfterPlayback(Context context) {
        if (context == null) return;
        scheduleBackgroundSync(context.getApplicationContext(), PLAYBACK_EXIT_DEBOUNCE_MS, "退播自动双向同步");
    }

    private static void scheduleBackgroundSync(final Context app, long delayMs, final String label) {
        try {
            if (!TvBoxStore.shared(app).isWebDavAutoSyncEnabled()) return;
        } catch (Throwable ignored) {
            return;
        }
        synchronized (SCHEDULE_LOCK) {
            if (pendingTask != null && !pendingTask.isDone()) {
                pendingTask.cancel(false);
            }
            pendingTask = SCHEDULER.schedule(() -> runBackgroundIfDue(app, label), delayMs, TimeUnit.MILLISECONDS);
        }
    }

    private static void runBackgroundIfDue(Context app, String label) {
        try {
            TvBoxStore store = TvBoxStore.shared(app);
            if (!store.isWebDavAutoSyncEnabled()) return;
            long now = System.currentTimeMillis();
            if (lastAutoAttemptElapsedMs > 0L && now >= lastAutoAttemptElapsedMs && (now - lastAutoAttemptElapsedMs) < AUTO_COOLDOWN_MS) {
                return;
            }
            lastAutoAttemptElapsedMs = now;
            syncNow(app, false, label, true);
        } catch (Throwable ignored) {
            // Silent background failure: never disrupt playback or UI navigation.
        }
    }

    /** Runs one full bidirectional LWW pull-merge-push cycle synchronously on a worker thread. */
    static JSONObject syncNow(Context context, boolean allowLoopbackForTest, String actionLabel, boolean silentUi) throws Exception {
        if (context == null) throw new IOException("应用上下文不可用");
        Context app = context.getApplicationContext();
        SYNC_LOCK.lock();
        try {
            TvBoxStore store = TvBoxStore.shared(app);
            String[] creds = store.getWebDavCredentials();
            if (creds[0] == null || creds[0].trim().isEmpty()) {
                throw new IOException("请先填写并保存 WebDAV 地址");
            }
            String url = creds[0].trim();
            String user = creds[1] == null ? "" : creds[1];
            String pass = creds[2] == null ? "" : creds[2];

            JSONObject probe = WebDavSyncClient.probeRemoteInfo(url, user, pass, allowLoopbackForTest);
            boolean remoteExists = probe.optBoolean("exists", false);
            String remoteFingerprint = "";
            String mergeSummary = "";
            boolean pulledRemote = false;

            if (remoteExists) {
                JSONObject remoteBackup = WebDavSyncClient.downloadBackup(url, user, pass, allowLoopbackForTest);
                remoteFingerprint = canonicalFingerprint(remoteBackup);
                mergeSummary = TvSyncHelper.applyFullBackup(app, remoteBackup, "WebDAV 自动合并", !silentUi);
                pulledRemote = true;
            }

            JSONObject mergedLocal = TvSyncHelper.buildFullBackup(app);
            String mergedFingerprint = canonicalFingerprint(mergedLocal);
            boolean uploaded = false;
            int uploadedBytes = 0;

            if (!remoteExists || !mergedFingerprint.equals(remoteFingerprint)) {
                String jsonBody = mergedLocal.toString(2);
                JSONObject putRes = WebDavSyncClient.uploadBackup(url, user, pass, jsonBody, allowLoopbackForTest);
                uploaded = true;
                uploadedBytes = putRes.optInt("bytes", jsonBody.getBytes(StandardCharsets.UTF_8).length);
            }

            String recordAction;
            String base = (actionLabel == null || actionLabel.trim().isEmpty()) ? "双向同步" : actionLabel.trim();
            if (pulledRemote && uploaded) {
                recordAction = base + "（已合并回传）";
            } else if (!pulledRemote && uploaded) {
                recordAction = base + "（首次建档上传）";
            } else {
                recordAction = base + "（双端已一致）";
            }
            store.markWebDavSynced(recordAction);
            JSONObject nextState = store.getState();
            TvBoxBridge.notifyExternalStateUpdate(nextState, null);

            String userMessage;
            if (pulledRemote && uploaded) {
                userMessage = "双向合并同步完成：" + mergeSummary + "，并已回传最新进度（" + Math.max(1, Math.round(uploadedBytes / 1024f)) + " KB）";
            } else if (!pulledRemote && uploaded) {
                userMessage = "云端尚无备份，已上传本机完整快照（" + Math.max(1, Math.round(uploadedBytes / 1024f)) + " KB）";
            } else {
                userMessage = "双向校验完成：本机与云端数据已完全一致";
            }

            return new JSONObject()
                .put("ok", true)
                .put("pulledRemote", pulledRemote)
                .put("uploaded", uploaded)
                .put("bytes", uploadedBytes)
                .put("mergeSummary", mergeSummary)
                .put("message", userMessage)
                .put("state", nextState);
        } finally {
            SYNC_LOCK.unlock();
        }
    }

    static void resetCooldownForTest() {
        lastAutoAttemptElapsedMs = 0L;
    }

    /**
     * Computes a deterministic SHA-256 over the backup payload excluding volatile metadata
     * ("exportedAt", "appVersion") so identical merged states do not trigger redundant PUT uploads.
     */
    static String canonicalFingerprint(JSONObject backup) {
        if (backup == null) return "";
        try {
            StringBuilder sb = new StringBuilder(4096);
            appendCanonicalJson(backup, sb, true);
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            return String.valueOf(System.nanoTime());
        }
    }

    private static void appendCanonicalJson(Object val, StringBuilder out, boolean rootObject) {
        if (val == null || val == JSONObject.NULL) {
            out.append("null");
            return;
        }
        if (val instanceof JSONObject) {
            JSONObject obj = (JSONObject) val;
            List<String> keys = new ArrayList<>();
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (rootObject && ("exportedAt".equals(k) || "appVersion".equals(k))) continue;
                keys.add(k);
            }
            Collections.sort(keys);
            out.append('{');
            for (int i = 0; i < keys.size(); i++) {
                if (i > 0) out.append(',');
                String k = keys.get(i);
                out.append(JSONObject.quote(k)).append(':');
                appendCanonicalJson(obj.opt(k), out, false);
            }
            out.append('}');
            return;
        }
        if (val instanceof JSONArray) {
            JSONArray arr = (JSONArray) val;
            out.append('[');
            for (int i = 0; i < arr.length(); i++) {
                if (i > 0) out.append(',');
                appendCanonicalJson(arr.opt(i), out, false);
            }
            out.append(']');
            return;
        }
        if (val instanceof String) {
            out.append(JSONObject.quote((String) val));
            return;
        }
        if (val instanceof Number) {
            if (val instanceof Long || val instanceof Integer || val instanceof Short || val instanceof Byte) {
                out.append(((Number) val).longValue());
            } else {
                double d = ((Number) val).doubleValue();
                if (Double.isFinite(d) && d == Math.rint(d) && d >= -9007199254740991d && d <= 9007199254740991d) {
                    out.append((long) d);
                } else {
                    out.append(Double.toString(d));
                }
            }
            return;
        }
        out.append(val.toString());
    }
}
