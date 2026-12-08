package io.github.jackotom.hongguo.android;

import android.app.DownloadManager;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Process-scoped background batch download queue for Hongguo series.
 *  Continues resolving and enqueueing episodes even after leaving SeasonDetails. */
final class BatchDownloadQueue {
    interface Listener {
        void onBatchUpdate(JSONObject snapshot);
    }

    private static volatile BatchDownloadQueue instance;

    static BatchDownloadQueue shared(Context context) {
        BatchDownloadQueue existing = instance;
        if (existing != null) return existing;
        synchronized (BatchDownloadQueue.class) {
            if (instance == null) {
                instance = new BatchDownloadQueue(context.getApplicationContext());
            }
            return instance;
        }
    }

    private final Context appContext;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "hongguo-batch-dl");
        t.setDaemon(true);
        return t;
    });
    private final Object lock = new Object();
    private volatile Listener listener;
    private volatile boolean cancelRequested;
    private Future<?> activeFuture;

    private boolean running;
    private boolean stopped;
    private String seriesId = "";
    private String title = "";
    private int startIndex;
    private int endIndex;
    private int total;
    private int done;
    private int succeeded;
    private final List<JSONObject> failed = new ArrayList<>();
    private long updatedAt;

    private BatchDownloadQueue(Context appContext) {
        this.appContext = appContext;
    }

    void attachListener(Listener l) {
        this.listener = l;
    }

    void detachListener(Listener l) {
        if (this.listener == l) this.listener = null;
    }

    JSONObject status() {
        synchronized (lock) {
            return snapshotLocked();
        }
    }

    JSONObject cancel() {
        JSONObject snap;
        synchronized (lock) {
            if (running) {
                cancelRequested = true;
                stopped = true;
                if (activeFuture != null) activeFuture.cancel(true);
                updatedAt = System.currentTimeMillis();
            }
            snap = snapshotLocked();
        }
        emit(snap);
        return snap;
    }

    JSONObject start(JSONObject rawSeries, JSONArray rawEpisodes, String rawQuality) throws Exception {
        JSONObject series = LibraryStore.series(rawSeries);
        if (rawEpisodes == null || rawEpisodes.length() == 0) {
            throw new JSONException("请选择至少一集进行批量下载");
        }
        if (rawEpisodes.length() > 200) {
            throw new JSONException("单次批量下载最多 200 集");
        }
        List<JSONObject> episodes = new ArrayList<>(rawEpisodes.length());
        int minIdx = Integer.MAX_VALUE;
        int maxIdx = 0;
        for (int i = 0; i < rawEpisodes.length(); i++) {
            JSONObject ep = LibraryStore.episode(rawEpisodes.getJSONObject(i));
            int idx = ep.getInt("index");
            if (idx < minIdx) minIdx = idx;
            if (idx > maxIdx) maxIdx = idx;
            episodes.add(ep);
        }
        final String requestedQuality = PlayerOptions.quality(rawQuality == null ? "auto" : rawQuality);
        final JSONObject initialSnap;
        synchronized (lock) {
            if (running) {
                throw new Exception("已有批量下载任务在后台运行（" + title + "），请先等待或停止");
            }
            running = true;
            stopped = false;
            cancelRequested = false;
            seriesId = series.getString("seriesId");
            title = series.optString("title", "短剧");
            startIndex = minIdx == Integer.MAX_VALUE ? 1 : minIdx;
            endIndex = Math.max(startIndex, maxIdx);
            total = episodes.size();
            done = 0;
            succeeded = 0;
            failed.clear();
            updatedAt = System.currentTimeMillis();
            initialSnap = snapshotLocked();
            activeFuture = executor.submit(() -> runJob(series, episodes, requestedQuality));
        }
        emit(initialSnap);
        return initialSnap;
    }

    private void runJob(JSONObject series, List<JSONObject> episodes, String requestedQuality) {
        LibraryStore store = new LibraryStore(appContext);
        DownloadManager downloads = (DownloadManager) appContext.getSystemService(Context.DOWNLOAD_SERVICE);
        String sid = series.optString("seriesId", "");

        for (JSONObject episode : episodes) {
            if (cancelRequested || Thread.currentThread().isInterrupted()) {
                synchronized (lock) { stopped = true; }
                break;
            }
            int epIndex = episode.optInt("index", 0);
            String vid = episode.optString("vid", "");
            try {
                if (downloads == null) throw new Exception("系统下载服务不可用");
                if (store.downloads().length() >= 200) throw new Exception("下载记录已达 200 条上限");
                PlaybackSources.Plan plan = PlaybackSources.resolve(sid, vid, requestedQuality);
                if (cancelRequested || Thread.currentThread().isInterrupted()) {
                    synchronized (lock) { stopped = true; }
                    break;
                }
                enqueueEpisode(store, downloads, series, episode, plan);
                JSONObject snap;
                synchronized (lock) {
                    done++;
                    succeeded++;
                    updatedAt = System.currentTimeMillis();
                    snap = snapshotLocked();
                }
                emit(snap);
            } catch (Exception err) {
                if (cancelRequested || Thread.currentThread().isInterrupted()) {
                    synchronized (lock) { stopped = true; }
                    break;
                }
                String reason = err.getMessage();
                if (reason == null || reason.trim().isEmpty()) reason = "取源或下载入队失败";
                if (reason.length() > 100) reason = reason.substring(0, 100) + "…";
                JSONObject snap;
                synchronized (lock) {
                    done++;
                    try {
                        failed.add(new JSONObject().put("index", epIndex).put("reason", reason));
                    } catch (JSONException ignored) {}
                    updatedAt = System.currentTimeMillis();
                    snap = snapshotLocked();
                }
                emit(snap);
            }
        }

        JSONObject finalSnap;
        synchronized (lock) {
            running = false;
            activeFuture = null;
            updatedAt = System.currentTimeMillis();
            finalSnap = snapshotLocked();
        }
        emit(finalSnap);
    }

    private void enqueueEpisode(LibraryStore store, DownloadManager downloads,
                                JSONObject series, JSONObject episode, PlaybackSources.Plan plan) throws Exception {
        String sid = series.getString("seriesId");
        String vid = episode.getString("vid");
        int index = episode.getInt("index");
        if (plan.guestPlayback || !"web".equals(plan.source)) {
            PlaybackCache cache = PlaybackCache.get(appContext);
            File target = null;
            long downloadId = -1L;
            cache.protect(sid, vid, index, plan.requestedQuality);
            try {
                File prepared = cache.fetch(sid, vid, index, plan, plan.requestedQuality);
                File directory = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (directory == null || (!directory.isDirectory() && !directory.mkdirs()) || !directory.canWrite()) {
                    directory = new File(appContext.getFilesDir(), "downloads");
                    if (!directory.isDirectory() && !directory.mkdirs()) {
                        throw new Exception("下载目录尚未准备");
                    }
                }
                target = new File(directory, sid + "_" + index + "_" + UUID.randomUUID() + ".mp4");
                LegacyFiles.copy(prepared, target, false);
                String itemTitle = series.getString("title") + " · 第 " + index + " 集";
                boolean internalOnly = !directory.getAbsolutePath().startsWith(
                    appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) == null
                        ? "\0" : appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS).getAbsolutePath());
                if (!internalOnly) {
                    try {
                        downloadId = downloads.addCompletedDownload(itemTitle, "红果 · 已准备的视频", false,
                            "video/mp4", target.getAbsolutePath(), target.length(), true);
                    } catch (Exception ignored) {
                        downloadId = -1L;
                    }
                }
                if (downloadId < 0) {
                    downloadId = -Math.abs(System.nanoTime() | 1L);
                }
                store.addPreparedDownload(downloadId, series, episode, directory, target);
            } catch (Exception error) {
                if (downloadId >= 0) downloads.remove(downloadId);
                if (target != null) target.delete();
                throw error;
            } finally {
                cache.release(sid, vid, index, plan.requestedQuality);
            }
            return;
        }
        String url = plan.url;
        String path = Uri.parse(url).getPath();
        if (path != null && path.toLowerCase(Locale.ROOT).endsWith(".m3u8")) {
            throw new Exception("当前为流式播放列表，仅支持在线播放");
        }
        String itemTitle = series.getString("title") + " · 第 " + index + " 集";
        String downloadFilename = sid + "_" + index + "_" + System.currentTimeMillis() + ".mp4";
        DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url))
            .setTitle(itemTitle)
            .setDescription("红果 · 视频下载")
            .addRequestHeader("User-Agent", plan.userAgent)
            .addRequestHeader("Referer", plan.referer)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
            .setDestinationInExternalFilesDir(appContext, Environment.DIRECTORY_DOWNLOADS, downloadFilename);
        long downloadId = downloads.enqueue(request);
        try {
            store.addManagedDownload(downloadId, series, episode, downloadFilename);
        } catch (Exception error) {
            downloads.remove(downloadId);
            throw error;
        }
    }

    private JSONObject snapshotLocked() {
        JSONObject out = new JSONObject();
        try {
            JSONArray failArr = new JSONArray();
            for (JSONObject f : failed) failArr.put(f);
            out.put("running", running)
                .put("stopped", stopped)
                .put("seriesId", seriesId)
                .put("title", title)
                .put("start", startIndex)
                .put("end", endIndex)
                .put("total", total)
                .put("done", done)
                .put("succeeded", succeeded)
                .put("failed", failArr)
                .put("updatedAt", updatedAt);
        } catch (JSONException ignored) {}
        return out;
    }

    private void emit(JSONObject snapshot) {
        Listener l = this.listener;
        if (l != null && snapshot != null) {
            try { l.onBatchUpdate(snapshot); } catch (Exception ignored) {}
        }
    }
}
