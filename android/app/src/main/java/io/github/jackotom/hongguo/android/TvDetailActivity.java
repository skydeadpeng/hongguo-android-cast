package io.github.jackotom.hongguo.android;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.app.AlertDialog;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.concurrent.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Content-first TV detail. Focus, viewed progress and the selected download target are separate states. */
public class TvDetailActivity extends Activity {
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8));
    private String seriesId;
    private JSONObject detail, history;
    private JSONArray episodes;
    private TextView title, meta, description, status;
    private static final int EPISODE_GROUP_SIZE = 30;
    private static final int REQ_STORAGE_PERMISSION = 409;
    private Button resume, favorite, download, batchDownload, more, retry;
    private LinearLayout seasons, episodeGroups, posterSlot, chips;
    private HorizontalScrollView seasonScroll, episodeGroupScroll;
    private GridView grid;
    private BaseAdapter adapter;
    private boolean favoriteOn, favoriteBusy, downloadBusy, libraryReady, storagePermissionAsked;
    private JSONObject pendingDownloadItem, pendingDownloadEpisode;
    private String pendingDownloadQuality;
    private int generation, selectedPosition, episodeGroupIndex, libraryGeneration;
    private Future<?> detailTask, seasonTask, downloadTask;
    private final BatchDownloadQueue.Listener batchListener = snap -> runOnUiThread(() -> renderBatchStatus(snap));

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TvUi.prepareWindow(this);
        seriesId = getIntent().getStringExtra("seriesId");
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(TvUi.BACKGROUND);
        root.setPadding(TvUi.dp(this, 24), TvUi.dp(this, 8), TvUi.dp(this, 24), TvUi.dp(this, 8));
        LinearLayout heading = TvUi.row(this);
        Button back = TvUi.button(this, "返回"); back.setOnClickListener(view -> onBackPressed());
        heading.addView(back, new LinearLayout.LayoutParams(-2, TvUi.dp(this, 40)));
        title = TvUi.text(this, "读取剧集…", 21, TvUi.TEXT); title.setSingleLine(); title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, -2, 1f); titleParams.leftMargin = TvUi.dp(this, 12);
        heading.addView(title, titleParams); root.addView(heading, new LinearLayout.LayoutParams(-1, TvUi.dp(this, 44)));

        LinearLayout overview = TvUi.row(this); overview.setPadding(0, TvUi.dp(this, 8), 0, TvUi.dp(this, 8));
        posterSlot = new LinearLayout(this);
        posterSlot.setGravity(Gravity.CENTER);
        posterSlot.setBackground(TvUi.chipShape(this, 12, TvUi.SURFACE));
        overview.addView(posterSlot, new LinearLayout.LayoutParams(TvUi.dp(this, 118), TvUi.dp(this, 158)));
        LinearLayout info = new LinearLayout(this); info.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams infoParams = new LinearLayout.LayoutParams(0, -1, 1f); infoParams.leftMargin = TvUi.dp(this, 16);
        overview.addView(info, infoParams);
        meta = TvUi.text(this, "", 13, TvUi.MUTED); meta.setSingleLine(); meta.setEllipsize(TextUtils.TruncateAt.END);
        meta.setVisibility(View.GONE);
        info.addView(meta, new LinearLayout.LayoutParams(-1, -2));
        chips = TvUi.row(this); chips.setPadding(0, TvUi.dp(this, 2), 0, TvUi.dp(this, 2));
        info.addView(chips, new LinearLayout.LayoutParams(-1, -2));
        description = TvUi.text(this, "正在读取剧集详情…", 13, TvUi.MUTED); description.setMaxLines(2); description.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(description, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout actions = TvUi.row(this);
        resume = TvUi.button(this, "开始观看"); resume.setOnClickListener(view -> play(resolveResume()));
        resume.setTextColor(0xffffffff);
        resume.setBackground(TvUi.focusSurface(8, this));
        favorite = TvUi.button(this, "收藏"); favorite.setOnClickListener(view -> toggleFavorite());
        download = TvUi.button(this, "下载第 1 集"); download.setOnClickListener(view -> confirmDownload());
        batchDownload = TvUi.button(this, "批量下载"); batchDownload.setOnClickListener(view -> showBatchDownloadMenu());
        more = TvUi.button(this, "更多"); more.setOnClickListener(view -> showMore());
        for (Button button : new Button[]{ resume, favorite, download, batchDownload, more }) {
            actions.addView(button, new LinearLayout.LayoutParams(-2, TvUi.dp(this, 40)));
            ((LinearLayout.LayoutParams) button.getLayoutParams()).rightMargin = TvUi.dp(this, 8);
        }
        info.addView(actions, new LinearLayout.LayoutParams(-1, TvUi.dp(this, 40)));
        root.addView(overview, new LinearLayout.LayoutParams(-1, TvUi.dp(this, 170)));
        seasonScroll = new HorizontalScrollView(this); seasonScroll.setHorizontalScrollBarEnabled(false); seasonScroll.setVisibility(View.GONE);
        seasons = TvUi.row(this); seasonScroll.addView(seasons, new HorizontalScrollView.LayoutParams(-2, -2));
        root.addView(seasonScroll, new LinearLayout.LayoutParams(-1, TvUi.dp(this, 42)));
        episodeGroupScroll = new HorizontalScrollView(this); episodeGroupScroll.setHorizontalScrollBarEnabled(false); episodeGroupScroll.setVisibility(View.GONE);
        episodeGroups = TvUi.row(this); episodeGroupScroll.addView(episodeGroups, new HorizontalScrollView.LayoutParams(-2, -2));
        root.addView(episodeGroupScroll, new LinearLayout.LayoutParams(-1, TvUi.dp(this, 40)));
        status = TvUi.text(this, "正在读取选集…", 12, TvUi.MUTED); status.setSingleLine(); status.setEllipsize(TextUtils.TruncateAt.END);
        root.addView(status, new LinearLayout.LayoutParams(-1, TvUi.dp(this, 24)));
        retry = TvUi.button(this, "重新加载剧集"); retry.setVisibility(View.GONE); retry.setOnClickListener(view -> load(seriesId));
        root.addView(retry, new LinearLayout.LayoutParams(-2, TvUi.dp(this, 40)));
        grid = new GridView(this);
        int width = getResources().getConfiguration().screenWidthDp;
        grid.setNumColumns(Math.max(5, Math.min(10, (width - 48) / 72)));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH); grid.setHorizontalSpacing(TvUi.dp(this, 8)); grid.setVerticalSpacing(TvUi.dp(this, 8));
        grid.setPadding(0, TvUi.dp(this, 2), 0, TvUi.dp(this, 4)); TvUi.configureGrid(grid);
        adapter = new EpisodeAdapter(); grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> play(groupStart() + position));
        grid.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) { selectedPosition = groupStart() + position; updateDownloadLabel(); }
            public void onNothingSelected(AdapterView<?> parent) { }
        });
        root.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root); load(seriesId);
    }
    private boolean current(int ticket, String id) { return !isFinishing() && !isDestroyed() && ticket == generation && id.equals(seriesId); }
    /** Count chip in accent + up to three muted tag chips, streaming-app style. */
    private void renderChips(int count, JSONArray tags) {
        chips.removeAllViews();
        addChip("全 " + count + " 集", true);
        if (tags != null) for (int i = 0; i < Math.min(3, tags.length()); i++) {
            String tag = tags.optString(i, "").trim(); if (!tag.isEmpty()) addChip(tag, false);
        }
    }
    private void addChip(String text, boolean strong) {
        TextView chip = new TextView(this); chip.setText(text); chip.setTextSize(13);
        chip.setTextColor(strong ? 0xffffffff : TvUi.MUTED);
        chip.setGravity(Gravity.CENTER); chip.setPadding(TvUi.dp(this, 12), 0, TvUi.dp(this, 12), 0);
        chip.setHeight(TvUi.dp(this, 30));
        GradientDrawable background = TvUi.chipShape(this, 15, strong ? TvUi.ACCENT : 0xff2a2d30);
        chip.setBackground(background);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, TvUi.dp(this, 30));
        params.rightMargin = TvUi.dp(this, 8); chips.addView(chip, params);
    }
    private void setActions() {
        boolean ready = detail != null && episodes != null && episodes.length() > 0;
        resume.setEnabled(ready && libraryReady && !downloadBusy); favorite.setEnabled(detail != null && libraryReady && !favoriteBusy && !downloadBusy);
        download.setEnabled(ready && !downloadBusy);
        if (batchDownload != null) batchDownload.setEnabled(ready && !downloadBusy);
        more.setEnabled(detail != null && !downloadBusy);
        for (int i = 0; i < seasons.getChildCount(); i++) seasons.getChildAt(i).setEnabled(!downloadBusy);
    }
    private void load(String id) {
        if (downloadBusy) return;
        if (id == null || !id.matches("[0-9]{1,30}")) { title.setText("剧集信息无效"); status.setText("请返回列表重新选择剧集。"); return; }
        if (detailTask != null) detailTask.cancel(true); if (seasonTask != null) seasonTask.cancel(true);
        final String target = id; final int ticket = ++generation; seriesId = target;
        detail = null; episodes = null; history = null; selectedPosition = 0; episodeGroupIndex = 0; favoriteBusy = false; libraryReady = false;
        title.setText("读取剧集…"); meta.setText(""); description.setText("正在读取剧集详情…"); status.setText("正在读取选集…");
        posterSlot.removeAllViews(); seasons.removeAllViews(); seasonScroll.setVisibility(View.GONE);
        episodeGroups.removeAllViews(); episodeGroupScroll.setVisibility(View.GONE); retry.setVisibility(View.GONE);
        adapter.notifyDataSetChanged(); setActions();
        detailTask = worker.submit(() -> {
            try {
                JSONObject loaded = SiteCatalog.loadDetail(target);
                if (loaded.optJSONArray("episodes") == null || loaded.getJSONArray("episodes").length() == 0) throw new java.io.IOException("此剧暂无可读取的分集，请稍后重试");
                runOnUiThread(() -> {
                    if (!current(ticket, target)) return;
                    detail = loaded; episodes = loaded.optJSONArray("episodes"); title.setText(loaded.optString("title", "短剧详情"));
                    renderChips(episodes.length(), loaded.optJSONArray("tags"));
                    meta.setText("全 " + episodes.length() + " 集"); description.setText(loaded.optString("description", "暂无剧情简介"));
                    ImageView poster = TvUi.poster(this, loaded); posterSlot.addView(poster, new LinearLayout.LayoutParams(-1, -1));
                    episodeGroupIndex = 0; renderEpisodeGroups();
                    status.setText("选集 · 确认播放，方向键选择下载目标"); setActions(); adapter.notifyDataSetChanged(); resume.requestFocus();
                    refreshLibrary(true); loadSeasons(target, ticket);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!current(ticket, target)) return;
                    title.setText("剧集加载未完成"); description.setText(TvUi.message(error)); status.setText("检查网络后重新加载，或返回列表选择其他短剧。");
                    retry.setVisibility(View.VISIBLE); retry.requestFocus();
                });
            }
        });
    }
    private void loadSeasons(String id, int ticket) {
        seasonTask = worker.submit(() -> {
            try {
                JSONArray rows = new OfficialSeriesService(this).load(id, client -> { }).getJSONArray("items");
                runOnUiThread(() -> {
                    if (!current(ticket, id)) return;
                    seasons.removeAllViews(); if (rows.length() < 2) { seasonScroll.setVisibility(View.GONE); return; }
                    int selectedOffset = 0;
                    for (int i = 0; i < rows.length(); i++) {
                        JSONObject row = rows.optJSONObject(i); if (row == null) continue;
                        String sid = row.optString("seriesId", ""); if (sid.isEmpty()) continue;
                        Button season = TvUi.button(this, row.optString("seasonLabel", "系列剧")); season.setSelected(sid.equals(seriesId));
                        season.setOnClickListener(view -> { if (!sid.equals(seriesId)) load(sid); });
                        seasons.addView(season, new LinearLayout.LayoutParams(-2, TvUi.dp(this, 36)));
                        ((LinearLayout.LayoutParams) season.getLayoutParams()).rightMargin = TvUi.dp(this, 8);
                        if (sid.equals(seriesId)) selectedOffset = i;
                    }
                    seasonScroll.setVisibility(View.VISIBLE); setActions();
                    final int offset = selectedOffset; seasonScroll.post(() -> { if (current(ticket, id) && offset < seasons.getChildCount()) seasonScroll.smoothScrollTo(seasons.getChildAt(offset).getLeft(), 0); });
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!current(ticket, id)) return;
                    seasons.removeAllViews(); Button again = TvUi.button(this, "分季未读取 · 重试");
                    again.setOnClickListener(view -> loadSeasons(id, ticket)); seasons.addView(again, new LinearLayout.LayoutParams(-2, TvUi.dp(this, 36))); seasonScroll.setVisibility(View.VISIBLE);
                });
            }
        });
    }
    private int resolveResume() {
        if (episodes == null || history == null) return 0;
        String vid = history.optString("vid", "");
        for (int i = 0; i < episodes.length(); i++) if (episodes.optJSONObject(i) != null && vid.equals(episodes.optJSONObject(i).optString("vid"))) return i;
        return 0;
    }
    private void refreshLibrary(boolean locate) {
        if (detail == null) return;
        final String target = seriesId; final int ticket = generation, libraryTicket = ++libraryGeneration;
        libraryReady = false; resume.setText("读取记录…"); setActions();
        worker.execute(() -> {
            try {
                AccountSync.Selection selection = AccountSync.get().captureSelection(); LibraryStore store = new LibraryStore(this);
                JSONObject last = store.seriesHistory(target); JSONArray favorites = store.library().getJSONArray("favorites");
                AccountSync.get().requireCurrent(selection);
                boolean saved = false; for (int i = 0; i < favorites.length(); i++) if (target.equals(favorites.optJSONObject(i) == null ? "" : favorites.optJSONObject(i).optString("seriesId"))) saved = true;
                final boolean on = saved;
                runOnUiThread(() -> {
                    if (!current(ticket, target) || libraryTicket != libraryGeneration || detail == null) return;
                    try { AccountSync.get().requireCurrent(selection); } catch (Exception changed) { return; }
                    history = last; favoriteOn = on; libraryReady = true; favorite.setText(on ? "已收藏" : "收藏"); favorite.setSelected(on);
                    updateResume(locate);
                });
            } catch (Exception error) {
                runOnUiThread(() -> { if (current(ticket, target) && libraryTicket == libraryGeneration) status.setText("观看记录读取未完成 · 更多中可刷新"); });
            }
        });
    }
    private int groupStart() {
        if (episodes == null || episodes.length() <= EPISODE_GROUP_SIZE) return 0;
        int maxGroup = Math.max(0, (episodes.length() - 1) / EPISODE_GROUP_SIZE);
        int g = Math.max(0, Math.min(episodeGroupIndex, maxGroup));
        return g * EPISODE_GROUP_SIZE;
    }
    private int groupCount() {
        if (episodes == null) return 0;
        if (episodes.length() <= EPISODE_GROUP_SIZE) return episodes.length();
        return Math.max(0, Math.min(EPISODE_GROUP_SIZE, episodes.length() - groupStart()));
    }
    private void renderEpisodeGroups() {
        if (episodeGroups == null || episodeGroupScroll == null) return;
        episodeGroups.removeAllViews();
        if (episodes == null || episodes.length() <= EPISODE_GROUP_SIZE) {
            episodeGroupScroll.setVisibility(View.GONE);
            episodeGroupIndex = 0;
            return;
        }
        int total = episodes.length();
        int groups = (total + EPISODE_GROUP_SIZE - 1) / EPISODE_GROUP_SIZE;
        episodeGroupIndex = Math.max(0, Math.min(episodeGroupIndex, groups - 1));
        for (int g = 0; g < groups; g++) {
            int start = g * EPISODE_GROUP_SIZE + 1;
            int end = Math.min(total, (g + 1) * EPISODE_GROUP_SIZE);
            Button btn = TvUi.button(this, start + "–" + end + " 集");
            btn.setTextSize(13);
            btn.setMinHeight(TvUi.dp(this, 34)); btn.setMinimumHeight(TvUi.dp(this, 34));
            btn.setPadding(TvUi.dp(this, 10), TvUi.dp(this, 3), TvUi.dp(this, 10), TvUi.dp(this, 3));
            btn.setSelected(g == episodeGroupIndex);
            final int targetGroup = g;
            btn.setOnClickListener(v -> selectEpisodeGroup(targetGroup, true));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, TvUi.dp(this, 34));
            lp.rightMargin = TvUi.dp(this, 8);
            episodeGroups.addView(btn, lp);
        }
        episodeGroupScroll.setVisibility(View.VISIBLE);
        final int activeGroup = episodeGroupIndex;
        episodeGroupScroll.post(() -> {
            if (activeGroup < episodeGroups.getChildCount()) {
                episodeGroupScroll.smoothScrollTo(Math.max(0, episodeGroups.getChildAt(activeGroup).getLeft() - TvUi.dp(this, 16)), 0);
            }
        });
    }
    private void selectEpisodeGroup(int targetGroup, boolean focusChip) {
        if (episodes == null || episodes.length() <= EPISODE_GROUP_SIZE) return;
        int groups = (episodes.length() + EPISODE_GROUP_SIZE - 1) / EPISODE_GROUP_SIZE;
        int clamped = Math.max(0, Math.min(targetGroup, groups - 1));
        if (clamped == episodeGroupIndex) return;
        episodeGroupIndex = clamped;
        selectedPosition = groupStart();
        renderEpisodeGroups();
        adapter.notifyDataSetChanged();
        grid.setSelection(0);
        updateDownloadLabel();
        if (focusChip && clamped < episodeGroups.getChildCount()) {
            episodeGroups.getChildAt(clamped).requestFocus();
        }
    }
    private void updateResume(boolean locate) {
        int position = resolveResume();
        resume.setText(history == null ? "开始观看" : "继续第 " + (position + 1) + " 集"); resume.setSelected(true);
        if (locate) {
            selectedPosition = position;
            if (episodes != null && episodes.length() > EPISODE_GROUP_SIZE) {
                episodeGroupIndex = position / EPISODE_GROUP_SIZE;
                renderEpisodeGroups();
            }
            grid.setSelection(Math.max(0, position - groupStart()));
        }
        updateDownloadLabel(); adapter.notifyDataSetChanged(); setActions();
    }
    private void updateDownloadLabel() { if (download != null) download.setText(downloadBusy ? "准备下载…" : "下载第 " + (selectedPosition + 1) + " 集"); }
    private void play(int position) {
        if (downloadBusy || detail == null || episodes == null || position < 0 || position >= episodes.length()) return;
        try {
            JSONObject series = LibraryStore.series(detail), episode = LibraryStore.episode(episodes.getJSONObject(position));
            TvPlay.launch(this, PlayLauncher.build(this, series, episode, LibraryStore.episodes(episodes, episode), null, false, new JSONObject().put("resolveInPlayer", true)));
        } catch (Exception error) { TvUi.error(this, TvUi.message(error), null); }
    }
    private void toggleFavorite() {
        if (favoriteBusy || downloadBusy || detail == null) return;
        final JSONObject item = detail; final String target = seriesId; final int ticket = generation;
        final AccountSync.Selection selection; final LibraryStore store; final JSONObject series;
        try {
            selection = AccountSync.get().captureSelection(); store = new LibraryStore(this); series = LibraryStore.series(item);
        } catch (Exception error) { TvUi.error(this, TvUi.message(error), null); return; }
        libraryGeneration++; favoriteBusy = true; favorite.setText("保存中…"); setActions();
        worker.execute(() -> {
            Exception failure = null;
            try {
                AccountSync.get().requireCurrent(selection); store.toggle(series);
            } catch (Exception error) { failure = error; }
            final Exception error = failure;
            runOnUiThread(() -> {
                if (!current(ticket, target)) return;
                favoriteBusy = false; favorite.setText(favoriteOn ? "已收藏" : "收藏"); setActions();
                if (error == null) refreshLibrary(false); else TvUi.error(this, TvUi.message(error), this::toggleFavorite);
            });
        });
    }
    private void confirmDownload() {
        if (detail == null || episodes == null || downloadBusy || selectedPosition >= episodes.length()) return;
        final JSONObject item = detail, episode = episodes.optJSONObject(selectedPosition);
        try {
            String quality = PlayerOptions.read(this).getString("quality");
            new AlertDialog.Builder(this).setTitle("下载第 " + (selectedPosition + 1) + " 集？")
                .setMessage("保存到本机，完成后可在「下载」中离线观看。清晰度：" + (quality.equals("auto") ? "自动" : quality + " 及以上") + "；下载不自动降低清晰度。")
                .setNegativeButton("取消", null).setPositiveButton("开始下载", (dialog, which) -> startDownload(item, episode, quality)).show();
        } catch (Exception error) { TvUi.error(this, TvUi.message(error), null); }
    }
    private void startDownload(JSONObject item, JSONObject episode, String quality) {
        if (downloadBusy || detail != item || episode == null) return;
        // On Android 6.0–9.0 ROMs (e.g. Xiaomi sdcardfs), external app-private dirs may return
        // EACCES until WRITE_EXTERNAL_STORAGE is granted; request once, then fall back to internal storage.
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT <= 28 && !storagePermissionAsked
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                && !TvDownloads.isExternalDownloadsWritable(this)) {
            storagePermissionAsked = true;
            pendingDownloadItem = item;
            pendingDownloadEpisode = episode;
            pendingDownloadQuality = quality;
            requestPermissions(new String[]{ Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE }, REQ_STORAGE_PERMISSION);
            return;
        }
        startDownloadNow(item, episode, quality);
    }
    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_STORAGE_PERMISSION) return;
        JSONObject item = pendingDownloadItem, ep = pendingDownloadEpisode;
        String q = pendingDownloadQuality;
        pendingDownloadItem = null; pendingDownloadEpisode = null; pendingDownloadQuality = null;
        if (item != null && ep != null && q != null && detail == item && !isFinishing() && !isDestroyed()) {
            startDownloadNow(item, ep, q);
        }
    }
    private void startDownloadNow(JSONObject item, JSONObject episode, String quality) {
        if (downloadBusy || detail != item || episode == null) return;
        final int ticket = generation; final String target = seriesId;
        downloadBusy = true; updateDownloadLabel(); setActions(); status.setText("正在准备本集下载，完成前请保留此页面…");
        downloadTask = worker.submit(() -> {
            Exception failure = null;
            try { TvDownloads.start(this, item, episode, quality); } catch (Exception error) { failure = error; }
            final Exception error = failure;
            runOnUiThread(() -> {
                if (!current(ticket, target)) return;
                downloadBusy = false; updateDownloadLabel(); setActions();
                if (error == null) status.setText("已加入本机下载 · 返回首页的「下载」查看");
                else { status.setText("下载准备未完成，可重试"); TvUi.error(this, TvUi.message(error), this::confirmDownload); }
            });
        });
    }
    /** Offers the completed download of the selected episode to an external player (MX Player/VLC
     *  decode H.265 in software where the device lacks hardware support). */
    private void externalOpen() {
        if (detail == null || episodes == null || selectedPosition >= episodes.length()) return;
        try {
            String hint = TvDownloads.external(this, LibraryStore.series(detail), LibraryStore.episode(episodes.getJSONObject(selectedPosition)));
            if (hint != null) TvUi.error(this, hint, null);
        } catch (Exception error) { TvUi.error(this, TvUi.message(error), null); }
    }
    private void showBatchDownloadMenu() {
        if (detail == null || episodes == null || episodes.length() == 0 || downloadBusy) return;
        BatchDownloadQueue queue = BatchDownloadQueue.shared(this);
        JSONObject snap = queue.status();
        if (snap.optBoolean("running")) {
            String msg = "后台正在批量下载「" + snap.optString("title", "短剧") + "」\n进度："
                + snap.optInt("done") + " / " + snap.optInt("total")
                + "（成功 " + snap.optInt("succeeded") + "）\n离开本页仍会自动继续。";
            new AlertDialog.Builder(this).setTitle("后台批量下载进行中")
                .setMessage(msg)
                .setNegativeButton("继续后台下载", null)
                .setPositiveButton("停止批量下载", (d, w) -> {
                    queue.cancel();
                    status.setText("已请求停止后台批量下载");
                }).show();
            return;
        }
        int total = episodes.length();
        int from = Math.max(0, Math.min(selectedPosition, total - 1));
        int remCount = Math.min(200, total - from);
        int next30 = Math.min(30, total - from);
        int fullCount = Math.min(200, total);
        String[] labels = {
            "从第 " + (from + 1) + " 集到末集（" + remCount + " 集）",
            "从第 " + (from + 1) + " 集起下 " + next30 + " 集",
            "下载全剧（第 1–" + fullCount + " 集）"
        };
        new AlertDialog.Builder(this).setTitle("后台批量下载")
            .setItems(labels, (dialog, which) -> {
                int startIdx = which == 2 ? 0 : from;
                int count = which == 0 ? remCount : which == 1 ? next30 : fullCount;
                startBatchRange(startIdx, count);
            })
            .setNegativeButton("取消", null).show();
    }
    private void startBatchRange(int startIdx, int count) {
        if (detail == null || episodes == null || count <= 0) return;
        try {
            String quality = PlayerOptions.read(this).optString("quality", "auto");
            JSONArray slice = new JSONArray();
            for (int i = startIdx; i < Math.min(episodes.length(), startIdx + count); i++) {
                JSONObject ep = episodes.optJSONObject(i);
                if (ep != null) slice.put(ep);
            }
            if (slice.length() == 0) return;
            JSONObject snap = BatchDownloadQueue.shared(this).start(detail, slice, quality);
            renderBatchStatus(snap);
            Toast.makeText(this, "已提交后台批量下载（共 " + slice.length() + " 集），可在「下载」页查看进度", Toast.LENGTH_LONG).show();
        } catch (Exception error) {
            TvUi.error(this, TvUi.message(error), null);
        }
    }
    private void renderBatchStatus(JSONObject snap) {
        if (snap == null || isFinishing() || isDestroyed()) return;
        if (snap.optBoolean("running")) {
            status.setText("后台批量下载「" + snap.optString("title", "短剧") + "」：" + snap.optInt("done") + "/" + snap.optInt("total")
                + "（成功 " + snap.optInt("succeeded") + "）· 可返回首页查看");
            if (batchDownload != null) batchDownload.setText("批下 " + snap.optInt("done") + "/" + snap.optInt("total"));
        } else {
            if (batchDownload != null) batchDownload.setText("批量下载");
            if (snap.optInt("total") > 0 && seriesId != null && seriesId.equals(snap.optString("seriesId"))) {
                status.setText((snap.optBoolean("stopped") ? "批量下载已停止：" : "批量下载已完成：")
                    + "成功 " + snap.optInt("succeeded") + "/" + snap.optInt("total") + " 集");
            }
        }
    }
    private void chooseDecoderEngine() {
        try {
            String autoLabel = Build.VERSION.SDK_INT < 26
                ? "自动（推荐 · Media3 硬解优先）"
                : "自动（系统优先 · 异常切 Media3）";
            String[] values = { "auto", "media3", "media3_gl", "hw", "sw" };
            String[] labels = { autoLabel, "Media3 兼容解码（流畅推荐）", "Media3 防花屏解码（TextureView）", "系统硬解 (VideoView)", "内置软解 (libVLC)" };
            String current = PlayerOptions.read(this).optString("decoder", "auto");
            int selected = 0;
            for (int i = 0; i < values.length; i++) if (values[i].equals(current)) selected = i;
            new AlertDialog.Builder(this).setTitle("播放解码引擎")
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    dialog.dismiss();
                    worker.execute(() -> {
                        try {
                            PlayerOptions.update(this, new JSONObject().put("decoder", values[which]));
                            runOnUiThread(() -> {
                                if (!isFinishing() && !isDestroyed()) {
                                    status.setText("播放解码引擎已切换为：" + labels[which]);
                                }
                            });
                        } catch (Exception err) {
                            runOnUiThread(() -> TvUi.error(this, TvUi.message(err), null));
                        }
                    });
                }).setNegativeButton("取消", null).show();
        } catch (Exception error) { TvUi.error(this, TvUi.message(error), null); }
    }
    private void showMore() {
        if (detail == null || downloadBusy) return;
        String orientSummary = "播放画面方向（" + (TvPlayerOrientation.isPortraitPreference(this) ? "竖屏" : "默认横屏") + "）";
        new AlertDialog.Builder(this).setTitle("剧集操作").setItems(new String[]{ "完整简介", "热门短评", "播放解码引擎", orientSummary, "从第 1 集播放", "定位续看集", "外部播放器打开本集", "刷新剧集与记录" }, (dialog, which) -> {
            if (which == 0) {
                ScrollView scroll = new ScrollView(this); TextView text = TvUi.text(this, detail.optString("description", "暂无剧情简介"), 16, TvUi.TEXT);
                text.setPadding(TvUi.dp(this, 24), TvUi.dp(this, 12), TvUi.dp(this, 24), TvUi.dp(this, 12)); scroll.addView(text);
                new AlertDialog.Builder(this).setTitle("剧情简介").setView(scroll).setPositiveButton("关闭", null).show();
            } else if (which == 1) showReviews();
            else if (which == 2) chooseDecoderEngine();
            else if (which == 3) choosePlayerOrientation();
            else if (which == 4) play(0);
            else if (which == 5) {
                selectedPosition = resolveResume();
                if (episodes != null && episodes.length() > EPISODE_GROUP_SIZE) {
                    episodeGroupIndex = selectedPosition / EPISODE_GROUP_SIZE;
                    renderEpisodeGroups();
                    adapter.notifyDataSetChanged();
                }
                grid.setSelection(Math.max(0, selectedPosition - groupStart()));
                updateDownloadLabel();
                grid.requestFocus();
            }
            else if (which == 6) externalOpen();
            else load(seriesId);
        }).show();
    }
    private void choosePlayerOrientation() {
        boolean current = TvPlayerOrientation.isPortraitPreference(this);
        String[] labels = { "横屏（电视默认）", "竖屏（低版本手机竖看短剧）" };
        new AlertDialog.Builder(this)
            .setTitle("播放画面方向")
            .setSingleChoiceItems(labels, current ? 1 : 0, (d, which) -> {
                d.dismiss();
                boolean portrait = which == 1;
                TvPlayerOrientation.savePortraitPreference(this, portrait);
                Toast.makeText(this, portrait ? "已设为竖屏播放（播放器右上角也可随时切换）" : "已恢复默认横屏播放", Toast.LENGTH_SHORT).show();
            })
            .setNegativeButton("取消", null)
            .show();
    }
    private void showReviews() {
        if (detail == null || seriesId == null) return;
        final String targetId = seriesId;
        final int ticket = generation;
        status.setText("正在读取公开热门短评…");
        worker.execute(() -> {
            try {
                JSONObject data = SeriesReviewsClient.load(targetId, "");
                runOnUiThread(() -> {
                    if (!current(ticket, targetId)) return;
                    status.setText("选集 · 确认播放，方向键选择下载目标");
                    StringBuilder sb = new StringBuilder();
                    double rating = data.optDouble("rating", 0d);
                    long seriesTotal = data.optLong("seriesTotal", 0L);
                    if (rating > 0d) sb.append(String.format(java.util.Locale.ROOT, "评分 %.1f", rating));
                    if (seriesTotal > 0L) sb.append(sb.length() > 0 ? " · " : "").append("共 ").append(seriesTotal).append(" 条公开剧评");
                    String notice = data.optString("notice", "");
                    if (!notice.isEmpty()) sb.append(sb.length() > 0 ? "\n" : "").append(notice);
                    JSONArray rows = data.optJSONArray("seriesReviews");
                    if (rows == null || rows.length() == 0) {
                        sb.append("\n\n当前暂无可展示的公开短评。");
                    } else {
                        for (int i = 0; i < rows.length(); i++) {
                            JSONObject r = rows.optJSONObject(i);
                            if (r == null) continue;
                            sb.append("\n\n").append(i + 1).append(". ").append(r.optString("author", "观众"));
                            if (r.optLong("likes", 0L) > 0L) sb.append(" · 赞 ").append(r.optLong("likes"));
                            sb.append("\n").append(r.optString("content", ""));
                        }
                    }
                    ScrollView scroll = new ScrollView(this);
                    TextView tv = TvUi.text(this, sb.toString().trim(), 15, TvUi.TEXT);
                    tv.setPadding(TvUi.dp(this, 24), TvUi.dp(this, 12), TvUi.dp(this, 24), TvUi.dp(this, 12));
                    scroll.addView(tv);
                    new AlertDialog.Builder(this).setTitle("热门短评").setView(scroll).setPositiveButton("关闭", null).show();
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!current(ticket, targetId)) return;
                    status.setText("选集 · 确认播放，方向键选择下载目标");
                    TvUi.error(this, TvUi.message(error), this::showReviews);
                });
            }
        });
    }
    private final class EpisodeAdapter extends BaseAdapter {
        @Override public int getCount() { return groupCount(); }
        @Override public Object getItem(int position) { int idx = groupStart() + position; return episodes == null || idx >= episodes.length() ? null : episodes.optJSONObject(idx); }
        @Override public long getItemId(int position) { return groupStart() + position; }
        @Override public View getView(int position, View convert, ViewGroup parent) {
            int globalPos = groupStart() + position;
            TextView item = convert instanceof TextView ? (TextView) convert : new TextView(TvDetailActivity.this);
            item.setGravity(Gravity.CENTER); item.setTextSize(14); item.setTextColor(TvUi.TEXT); item.setMaxLines(2);
            item.setBackground(TvUi.focusSurface(6, TvDetailActivity.this)); item.setPadding(0, TvUi.dp(TvDetailActivity.this, 6), 0, TvUi.dp(TvDetailActivity.this, 6));
            item.setLayoutParams(new AbsListView.LayoutParams(-1, TvUi.dp(TvDetailActivity.this, 52))); item.setFocusable(false); item.setClickable(false);
            JSONObject episode = episodes != null && globalPos < episodes.length() ? episodes.optJSONObject(globalPos) : null;
            boolean viewed = history != null && episode != null && history.optString("vid").equals(episode.optString("vid"));
            boolean complete = viewed && history.optLong("durationMs") > 0 && history.optLong("positionMs") >= history.optLong("durationMs") - 5000;
            String state = viewed ? complete ? "已看" : "续看" : episode != null && !episode.optBoolean("webAvailable") ? "自动取源" : "";
            item.setText((globalPos + 1) + (state.isEmpty() ? "" : "\n" + state)); item.setActivated(viewed);
            item.setContentDescription("第 " + (globalPos + 1) + " 集" + (state.isEmpty() ? "" : "，" + state) + "，确认播放");
            return item;
        }
    }
    @Override protected void onResume() {
        super.onResume();
        AccountSync.get().foreground();
        BatchDownloadQueue queue = BatchDownloadQueue.shared(this);
        queue.attachListener(batchListener);
        renderBatchStatus(queue.status());
        if (detail != null) refreshLibrary(true);
    }
    @Override protected void onPause() {
        BatchDownloadQueue.shared(this).detachListener(batchListener);
        AccountSync.get().flush();
        super.onPause();
    }
    @Override public void onBackPressed() {
        if (downloadBusy) new AlertDialog.Builder(this).setTitle("下载正在准备").setMessage("返回会结束本次尚未完成的下载准备，已完成的下载会保留。").setNegativeButton("继续等待", null).setPositiveButton("返回", (dialog, which) -> { if (downloadTask != null) downloadTask.cancel(true); finish(); }).show();
        else super.onBackPressed();
    }
    @Override protected void onDestroy() { generation++; worker.shutdownNow(); super.onDestroy(); }
}
