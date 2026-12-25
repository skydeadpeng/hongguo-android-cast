package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** WebView-free TV library. Navigation, category selection and remote focus are separate states. */
public class TvNativeActivity extends Activity {
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(4));
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<JSONObject> items = new ArrayList<>();
    private final Map<String, Button> navButtons = new LinkedHashMap<>();
    private AppUpdater updates;
    private Future<?> loadTask;
    private String mode = "catalog", category = "hot-rank", libraryView = "favorites";
    private String rankBoard = "hot-drama", radarTab = "potential", catalogSort = "hot_score", catalogTheme = "";
    private JSONObject cachedRadarPayload;
    private final Map<String, JSONArray> cachedThemesByCategory = new HashMap<>();
    private int page = 1, totalPages = 1, generation;
    private boolean loading, foreground, destroyed, hasResumed, downloadError;
    private int feedOffset;
    private String feedSession = "";
    private String libraryOwnerStamp = "";
    private LinearLayout header, navContainer, secondary, filterRow, stateRow, emptyPanel, pagePanel;
    private HorizontalScrollView filterScroll;
    private FrameLayout content;
    private GridView grid;
    private BaseAdapter adapter;
    private ScrollView pageScroll;
    private Button more, retry, continueWatching;
    private TextView status, pageSummary, updateStatus, cacheStatus, runtimeConfigStatus;
    private ProgressBar busyIndicator;
    private Button updateDownload, updateInstall, updateCancel, updateShortcut, automaticChecks, checkUpdate;
    private TextView lastChecked;
    private View updateSection;
    private boolean automaticChecksSaving;
    private JSONObject recent;
    private final Runnable heartbeat = new Runnable() {
        @Override public void run() {
            if (!foreground || destroyed) return;
            if (updates != null) { updates.automaticCheck(); refreshUpdateStatus(); }
            if (mode.equals("downloads") && !loading && !downloadError) loadDownloads(false);
            handler.postDelayed(this, 1800);
        }
    };
    private final PlaybackSources.NativeLookup lookup = RegisteredPlaybackLookup::resolve;
    private static boolean bootLiveConsumed;
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        TvUi.prepareWindow(this);
        if (saved != null) {
            String savedMode = saved.getString("mode", "catalog");
            if ("library".equals(savedMode) || "downloads".equals(savedMode) || "settings".equals(savedMode)) mode = savedMode;
            String savedCategory = saved.getString("category", "hot-rank");
            if ("hot-rank".equals(savedCategory) || "radar".equals(savedCategory) || "real-drama".equals(savedCategory)
                || "comic-drama".equals(savedCategory) || "ai-drama".equals(savedCategory)
                || "new-7d".equals(savedCategory)) category = savedCategory;
            rankBoard = NewReleaseCatalog.normalizeBoard(saved.getString("rankBoard", "hot-drama"));
            String savedRadarTab = saved.getString("radarTab", "potential");
            if ("potential".equals(savedRadarTab) || "fav".equals(savedRadarTab) || "rank_up".equals(savedRadarTab)
                || "heat_rate".equals(savedRadarTab) || "new_entries".equals(savedRadarTab) || "fav_7d".equals(savedRadarTab)) {
                radarTab = savedRadarTab;
            }
            catalogSort = "online_time".equals(saved.getString("catalogSort", "hot_score")) ? "online_time" : "hot_score";
            String savedTheme = saved.getString("catalogTheme", "");
            catalogTheme = savedTheme != null && savedTheme.matches("cate_\\d{1,8}") ? savedTheme : "";
            libraryView = saved.getString("libraryView", "favorites");
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(TvUi.BACKGROUND);
        int edge = TvUi.edgeInset(this);
        boolean narrow = getResources().getConfiguration().screenWidthDp < 700;
        header = TvUi.row(this);
        header.setBackgroundColor(TvUi.BAR);
        header.setPadding(dp(edge), dp(narrow ? 12 : 18), dp(edge), dp(12));
        TextView brand = TvUi.heading(this, "红果", narrow ? 19 : 23);
        header.addView(brand, new LinearLayout.LayoutParams(dp(narrow ? 50 : 72), -2));
        navContainer = TvUi.row(this);
        header.addView(navContainer, new LinearLayout.LayoutParams(0, -2, 1f));
        rebuildNavigation();
        updateShortcut = TvUi.button(this, "有新版本");
        updateShortcut.setTextSize(12); updateShortcut.setSingleLine(); updateShortcut.setSelected(true);
        updateShortcut.setPadding(dp(6), dp(6), dp(6), dp(6));
        updateShortcut.setVisibility(View.GONE);
        updateShortcut.setOnClickListener(view -> openUpdateSettings());
        LinearLayout.LayoutParams shortcutParams = new LinearLayout.LayoutParams(dp(72), dp(44));
        shortcutParams.leftMargin = dp(6); header.addView(updateShortcut, shortcutParams);
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));
        View divider = new View(this);
        divider.setBackgroundColor(TvUi.BORDER);
        root.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
        secondary = TvUi.row(this);
        secondary.setPadding(dp(edge), dp(12), dp(edge), dp(8));
        root.addView(secondary, new LinearLayout.LayoutParams(-1, -2));
        filterScroll = new HorizontalScrollView(this);
        filterScroll.setHorizontalScrollBarEnabled(false);
        filterScroll.setVisibility(View.GONE);
        filterRow = TvUi.row(this);
        filterRow.setPadding(dp(edge), dp(2), dp(edge), dp(8));
        filterScroll.addView(filterRow, new HorizontalScrollView.LayoutParams(-2, -2));
        root.addView(filterScroll, new LinearLayout.LayoutParams(-1, -2));
        stateRow = TvUi.row(this);
        stateRow.setPadding(dp(edge), 0, dp(edge), dp(8));
        busyIndicator = new ProgressBar(this);
        stateRow.addView(busyIndicator, new LinearLayout.LayoutParams(dp(20), dp(20)));
        status = TvUi.text(this, "", 15, TvUi.MUTED);
        if (android.os.Build.VERSION.SDK_INT >= 19) status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setMaxLines(2); status.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(0, -2, 1f);
        statusParams.leftMargin = dp(8); stateRow.addView(status, statusParams);
        retry = TvUi.button(this, "重试");
        stateRow.addView(retry, new LinearLayout.LayoutParams(-2, dp(42)));
        root.addView(stateRow, new LinearLayout.LayoutParams(-1, -2));
        content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));
        grid = new GridView(this);
        grid.setNumColumns(TvUi.posterColumns(this));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(12)); grid.setVerticalSpacing(dp(16));
        grid.setPadding(dp(edge), dp(4), dp(edge), dp(20));
        grid.setClipToPadding(false);
        TvUi.configureGrid(grid);
        adapter = new SeriesAdapter(); grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < items.size()) openSeries(items.get(position));
        });
        content.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        pageScroll = new ScrollView(this);
        pageScroll.setFillViewport(false);
        pageScroll.setPadding(dp(edge), dp(4), dp(edge), dp(20));
        pagePanel = new LinearLayout(this); pagePanel.setOrientation(LinearLayout.VERTICAL);
        pageScroll.addView(pagePanel, new ScrollView.LayoutParams(-1, -2));
        content.addView(pageScroll, new FrameLayout.LayoutParams(-1, -1));
        emptyPanel = new LinearLayout(this);
        emptyPanel.setOrientation(LinearLayout.VERTICAL); emptyPanel.setGravity(Gravity.CENTER);
        emptyPanel.setPadding(dp(28), dp(12), dp(28), dp(16));
        content.addView(emptyPanel, new FrameLayout.LayoutParams(-1, -1));
        more = TvUi.button(this, "加载更多");
        more.setOnClickListener(view -> loadCatalog(true));
        LinearLayout footer = TvUi.row(this); footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, 0, 0, dp(16));
        footer.addView(more, new LinearLayout.LayoutParams(-2, dp(44)));
        root.addView(footer, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);
        updates = new AppUpdater(this, null); updates.pageReady();
        PlaybackSources.attachNative(lookup);
        select(mode, category);
        focusNav(mode);
        if (saved == null && !bootLiveConsumed && IptvStore.shared(this).bootToLive()) {
            bootLiveConsumed = true;
            TvPlay.launch(this, new Intent(this, TvIptvActivity.class).putExtra("bootToLive", true));
        }
    }
    private void rebuildNavigation() {
        if (navContainer == null) return;
        boolean narrow = getResources().getConfiguration().screenWidthDp < 700;
        navContainer.removeAllViews();
        navButtons.clear();
        List<String[]> destinations = new ArrayList<>();
        destinations.add(new String[]{ "catalog", "发现" });
        destinations.add(new String[]{ "search", "搜索" });
        destinations.add(new String[]{ "iptv", "直播" });
        if (TvNativePrefs.showSources(this)) destinations.add(new String[]{ "sources", "影视来源" });
        if (TvNativePrefs.showTvBox(this)) destinations.add(new String[]{ "tvbox", "TVBox" });
        destinations.add(new String[]{ "library", "追剧" });
        destinations.add(new String[]{ "downloads", "下载" });
        destinations.add(new String[]{ "settings", "设置" });
        boolean dense = destinations.size() >= 7;
        for (String[] destination : destinations) {
            Button button = TvUi.navigationButton(this, destination[1]);
            button.setTag(destination[0]);
            button.setTextSize(narrow || dense ? 13 : 15);
            button.setSingleLine();
            button.setEllipsize(TextUtils.TruncateAt.END);
            button.setPadding(dp(4), dp(4), dp(4), dp(4));
            button.setSelected(mode.equals(destination[0]));
            button.setOnClickListener(view -> {
                String key = destination[0];
                if ("search".equals(key)) TvPlay.launch(this, new Intent(this, TvSearchActivity.class));
                else if ("iptv".equals(key)) TvPlay.launch(this, new Intent(this, TvIptvActivity.class));
                else if ("sources".equals(key)) TvPlay.launch(this, new Intent(this, TvSourcesActivity.class));
                else if ("tvbox".equals(key)) TvPlay.launch(this, new Intent(this, TvBoxNativeActivity.class));
                else if (!mode.equals(key)) select(key, category);
            });
            float weight = destination[1].length() >= 4 ? 1.45f : destination[1].length() == 3 ? 1.2f : 1f;
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(42), weight);
            params.leftMargin = dp(narrow || dense ? 4 : 6);
            navContainer.addView(button, params);
            navButtons.put(destination[0], button);
        }
    }
    private void focusNav(String destination) {
        Button button = navButtons.get(destination);
        if (button == null) button = navButtons.get("catalog");
        if (button != null) button.requestFocus();
    }
    private int dp(int value) { return TvUi.dp(this, value); }
    private boolean alive(int ticket) { return !destroyed && !isFinishing() && !isDestroyed() && ticket == generation; }
    private void invalidateLoad() {
        generation++; loading = false;
        if (loadTask != null) loadTask.cancel(true);
        worker.purge();
    }
    private void select(String nextMode, String nextCategory) {
        boolean categoryChanged = !category.equals(nextCategory);
        invalidateLoad(); mode = nextMode; category = nextCategory; page = totalPages = 1; downloadError = false;
        feedOffset = 0; feedSession = "";
        if (categoryChanged) { catalogTheme = ""; catalogSort = "hot_score"; }
        items.clear(); adapter.notifyDataSetChanged(); more.setVisibility(View.GONE);
        pageScroll.setVisibility(View.GONE); emptyPanel.setVisibility(View.GONE); grid.setVisibility(View.VISIBLE);
        pagePanel.removeAllViews(); pageScroll.scrollTo(0, 0);
        state("", false, null); buildSecondary(); buildFilters();
        for (Map.Entry<String, Button> nav : navButtons.entrySet()) nav.getValue().setSelected(mode.equals(nav.getKey()));
        if (mode.equals("catalog")) loadCatalog(false);
        else if (mode.equals("library")) loadLibrary();
        else if (mode.equals("downloads")) loadDownloads(true);
        else showSettings();
    }
    private void buildSecondary() {
        secondary.removeAllViews(); recent = null; continueWatching = null;
        if (mode.equals("catalog")) {
            String[][] categories = {
                { "hot-rank", "热播榜" },
                { "radar", "趋势雷达" },
                { "real-drama", "真人剧" },
                { "comic-drama", "漫剧" },
                { "ai-drama", "AI剧" },
                { "new-7d", "近7天新剧" }
            };
            for (String[] entry : categories) {
                Button button = smallButton(entry[1]); button.setTag(entry[0]); button.setSelected(category.equals(entry[0]));
                button.setOnClickListener(view -> {
                    if (!category.equals(entry[0])) { select("catalog", entry[0]); focusSecondary(entry[0]); }
                });
                addSecondary(button);
            }
            continueWatching = smallButton("继续观看"); continueWatching.setVisibility(View.GONE);
            continueWatching.setOnClickListener(view -> { if (recent != null) openSeries(recent); });
            addSecondary(continueWatching);
        } else if (mode.equals("library")) {
            for (String[] entry : new String[][] { { "favorites", "收藏" }, { "history", "观看历史" } }) {
                Button button = smallButton(entry[1]); button.setTag(entry[0]); button.setSelected(libraryView.equals(entry[0]));
                button.setOnClickListener(view -> {
                    if (libraryView.equals(entry[0])) return;
                    libraryView = entry[0]; invalidateLoad(); items.clear(); adapter.notifyDataSetChanged();
                    emptyPanel.setVisibility(View.GONE); buildSecondary(); focusSecondary(entry[0]); loadLibrary();
                });
                addSecondary(button);
            }
        } else {
            TextView heading = TvUi.heading(this, mode.equals("settings") ? "设置" : "下载", 22);
            heading.setGravity(Gravity.CENTER_VERTICAL);
            addSecondary(heading);
        }
        pageSummary = TvUi.text(this, "", 14, TvUi.MUTED);
        pageSummary.setSingleLine(); pageSummary.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams countParams = new LinearLayout.LayoutParams(0, -2, 1f); countParams.leftMargin = dp(8);
        secondary.addView(pageSummary, countParams);
        if (mode.equals("library")) {
            if ("history".equals(libraryView)) {
                Button batchDel = smallButton("批量删除");
                batchDel.setOnClickListener(view -> showBatchDeleteHistoryDialog());
                addSecondary(batchDel);
            }
            Button account = smallButton("账号");
            account.setOnClickListener(view -> TvPlay.launch(this, new Intent(this, TvAccountActivity.class)));
            addSecondary(account);
        }
        if (!mode.equals("settings")) {
            Button refresh = smallButton("刷新");
            refresh.setOnClickListener(view -> { if (!loading) reload(); }); addSecondary(refresh);
        }
    }
    private void focusSecondary(String tag) {
        View destination = secondary.findViewWithTag(tag);
        if (destination != null) destination.requestFocus();
    }
    private void focusFilter(String tag) {
        if (filterRow == null) return;
        View destination = filterRow.findViewWithTag(tag);
        if (destination != null) destination.requestFocus();
    }
    private void buildFilters() {
        if (filterScroll == null || filterRow == null) return;
        filterRow.removeAllViews();
        if (!mode.equals("catalog") || "new-7d".equals(category)) {
            filterScroll.setVisibility(View.GONE);
            return;
        }
        if ("radar".equals(category)) {
            String[][] radarTabs = {
                { "potential", "潜力新剧" },
                { "fav", "收藏飙升" },
                { "rank_up", "名次飙升" },
                { "heat_rate", "热度增速" },
                { "new_entries", "首次上榜" },
                { "fav_7d", "7日黑马" }
            };
            for (String[] entry : radarTabs) {
                Button chip = chipButton(entry[1]);
                chip.setTag("radar:" + entry[0]);
                chip.setSelected(radarTab.equals(entry[0]));
                chip.setOnClickListener(v -> {
                    if (radarTab.equals(entry[0])) return;
                    radarTab = entry[0];
                    buildFilters();
                    focusFilter("radar:" + entry[0]);
                    renderRadarItems(false);
                });
                addFilterChip(chip);
            }
            filterScroll.setVisibility(View.VISIBLE);
            return;
        }
        if ("hot-rank".equals(category)) {
            String[][] boards = {
                { "hot-drama", "综合热播" },
                { "hot-real-drama", "真人榜" },
                { "hot-comic-drama", "漫剧榜" },
                { "hot-ai-drama", "AI榜" }
            };
            for (String[] entry : boards) {
                Button chip = chipButton(entry[1]);
                chip.setTag("board:" + entry[0]);
                chip.setSelected(rankBoard.equals(entry[0]));
                chip.setOnClickListener(v -> {
                    if (rankBoard.equals(entry[0])) return;
                    rankBoard = entry[0];
                    invalidateLoad(); page = totalPages = 1; feedOffset = 0; feedSession = "";
                    items.clear(); adapter.notifyDataSetChanged(); more.setVisibility(View.GONE);
                    buildFilters(); focusFilter("board:" + entry[0]); loadCatalog(false);
                });
                addFilterChip(chip);
            }
            filterScroll.setVisibility(View.VISIBLE);
            return;
        }
        Button hotBtn = chipButton("最热");
        hotBtn.setTag("sort:hot_score");
        hotBtn.setSelected("hot_score".equals(catalogSort));
        hotBtn.setOnClickListener(v -> switchSort("hot_score"));
        addFilterChip(hotBtn);

        Button newBtn = chipButton("最新");
        newBtn.setTag("sort:online_time");
        newBtn.setSelected("online_time".equals(catalogSort));
        newBtn.setOnClickListener(v -> switchSort("online_time"));
        addFilterChip(newBtn);

        JSONArray themes = cachedThemesByCategory.get(category);
        if (themes != null && themes.length() > 0) {
            Button allBtn = chipButton("全部题材");
            allBtn.setTag("theme:");
            allBtn.setSelected(catalogTheme.isEmpty());
            allBtn.setOnClickListener(v -> switchTheme(""));
            addFilterChip(allBtn);
            for (int i = 0; i < themes.length(); i++) {
                JSONObject row = themes.optJSONObject(i);
                if (row == null) continue;
                String id = row.optString("id", "");
                String name = row.optString("name", "");
                if (!id.matches("cate_\\d{1,8}") || name.isEmpty()) continue;
                Button chip = chipButton(name);
                chip.setTag("theme:" + id);
                chip.setSelected(id.equals(catalogTheme));
                chip.setOnClickListener(v -> switchTheme(id));
                addFilterChip(chip);
            }
        }
        filterScroll.setVisibility(View.VISIBLE);
    }
    private void switchSort(String nextSort) {
        if (catalogSort.equals(nextSort)) return;
        catalogSort = nextSort;
        invalidateLoad(); page = totalPages = 1; feedOffset = 0; feedSession = "";
        items.clear(); adapter.notifyDataSetChanged(); more.setVisibility(View.GONE);
        buildFilters(); focusFilter("sort:" + nextSort); loadCatalog(false);
    }
    private void switchTheme(String nextTheme) {
        if (catalogTheme.equals(nextTheme)) return;
        catalogTheme = nextTheme;
        invalidateLoad(); page = totalPages = 1; feedOffset = 0; feedSession = "";
        items.clear(); adapter.notifyDataSetChanged(); more.setVisibility(View.GONE);
        buildFilters(); focusFilter("theme:" + nextTheme); loadCatalog(false);
    }
    private Button chipButton(String label) {
        Button button = TvUi.button(this, label);
        button.setTextSize(13);
        button.setMinHeight(dp(34)); button.setMinimumHeight(dp(34));
        button.setPadding(dp(11), dp(3), dp(11), dp(3));
        return button;
    }
    private void addFilterChip(View view) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(36));
        if (filterRow.getChildCount() > 0) params.leftMargin = dp(8);
        filterRow.addView(view, params);
    }
    private Button smallButton(String label) {
        Button button = TvUi.button(this, label);
        int horizontal = getResources().getConfiguration().screenWidthDp < 700 ? 8 : 12;
        button.setTextSize(horizontal == 8 ? 13 : 15);
        button.setPadding(dp(horizontal), dp(4), dp(horizontal), dp(4));
        return button;
    }
    private void addSecondary(View view) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(42));
        if (secondary.getChildCount() > 0) params.leftMargin = dp(8);
        secondary.addView(view, params);
    }
    private void reload() {
        if (mode.equals("catalog")) {
            invalidateLoad(); page = totalPages = 1; feedOffset = 0; feedSession = "";
            if ("radar".equals(category)) loadRadar(true);
            else loadCatalog(false);
        }
        else if (mode.equals("library")) { invalidateLoad(); loadLibrary(); }
        else if (mode.equals("downloads")) { invalidateLoad(); downloadError = false; loadDownloads(true); }
    }
    private void state(String message, boolean busy, Runnable action) {
        status.setText(message); busyIndicator.setVisibility(busy ? View.VISIBLE : View.GONE);
        retry.setVisibility(action == null ? View.GONE : View.VISIBLE);
        retry.setOnClickListener(action == null ? null : view -> action.run());
        stateRow.setVisibility(message.isEmpty() && !busy && action == null ? View.GONE : View.VISIBLE);
    }
    private void empty(String title, String note, String actionLabel, Runnable action) {
        emptyPanel.removeAllViews();
        TextView heading = TvUi.heading(this, title, 24); heading.setGravity(Gravity.CENTER);
        emptyPanel.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        TextView explanation = TvUi.text(this, note, 16, TvUi.MUTED); explanation.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(-1, -2); textParams.topMargin = dp(8);
        emptyPanel.addView(explanation, textParams);
        if (action != null) {
            Button button = TvUi.button(this, actionLabel); button.setOnClickListener(view -> action.run());
            LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(-2, dp(44)); buttonParams.topMargin = dp(16);
            emptyPanel.addView(button, buttonParams);
        }
        emptyPanel.setVisibility(View.VISIBLE); grid.setVisibility(View.GONE); pageScroll.setVisibility(View.GONE);
    }
    private void submit(int ticket, Runnable action) {
        try { loadTask = worker.submit(action); }
        catch (RejectedExecutionException rejected) { if (alive(ticket)) { loading = false; state("操作正在完成，请重试。", false, this::reload); } }
    }
    /** Native categories keep their own labels; the official feed is keyed by genre ids. */
    private static String genre(String category) {
        return category.equals("comic-drama") ? "comic_series" : category.equals("ai-drama") ? "ai_series" : "short_play";
    }
    private static JSONObject nativeRow(JSONObject row) throws JSONException {
        String id = row.optString("series_id", "");
        if (!id.matches("[0-9]{1,30}") || row.optString("title", "").isEmpty()) return null;
        JSONObject mapped = new JSONObject().put("seriesId", id).put("title", row.optString("title"))
            .put("coverUrl", EpisodeResolver.publicHttpsUrl(row.optString("cover", "")))
            .put("description", row.optString("description", ""))
            .put("episodeCount", row.optInt("episode_count", 0))
            .put("tags", row.optJSONArray("tags") == null ? new JSONArray() : row.optJSONArray("tags"));
        if (row.optInt("rank", 0) > 0) mapped.put("rank", row.optInt("rank"));
        String heat = row.optString("heat", "");
        if (!heat.isEmpty()) mapped.put("heat", heat);
        return mapped;
    }
    private void loadRadar(boolean force) {
        if (!mode.equals("catalog") || !"radar".equals(category)) return;
        final int ticket = ++generation;
        loading = true;
        more.setVisibility(View.GONE);
        emptyPanel.setVisibility(View.GONE);
        grid.setVisibility(View.VISIBLE);
        state(force ? "正在刷新短剧趋势雷达…" : "正在读取短剧趋势雷达…", true, null);
        submit(ticket, () -> {
            try {
                JSONObject payload = DramaRadarClient.fetch(this, force, () -> !alive(ticket));
                runOnUiThread(() -> {
                    if (!alive(ticket) || !mode.equals("catalog") || !"radar".equals(category)) return;
                    loading = false;
                    if (payload == null) {
                        state("短剧趋势雷达暂不可用，请稍后重试", false, () -> loadRadar(true));
                        if (items.isEmpty()) empty("趋势雷达暂未拉取成功", "请检查网络后重试，或切换回官方热播榜。", "重新加载", () -> loadRadar(true));
                        return;
                    }
                    cachedRadarPayload = payload;
                    renderRadarItems(true);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    loading = false;
                    state(TvUi.message(error), false, () -> loadRadar(true));
                    if (items.isEmpty()) empty("趋势雷达读取失败", TvUi.message(error), "重新加载", () -> loadRadar(true));
                });
            }
        });
    }
    private void renderRadarItems(boolean resetScroll) {
        if (cachedRadarPayload == null) {
            loadRadar(false);
            return;
        }
        JSONObject lists = cachedRadarPayload.optJSONObject("lists");
        JSONArray src = lists == null ? null : lists.optJSONArray(radarTab);
        items.clear();
        if (src != null) {
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < src.length() && items.size() < 60; i++) {
                JSONObject raw = src.optJSONObject(i);
                if (raw == null) continue;
                String sid = raw.optString("series_id", raw.optString("seriesId", "")).trim();
                String title = raw.optString("title", "").trim();
                if (!sid.matches("[0-9]{1,30}") || title.isEmpty() || !seen.add(sid)) continue;
                try {
                    JSONObject mapped = new JSONObject()
                        .put("seriesId", sid)
                        .put("title", title)
                        .put("coverUrl", EpisodeResolver.publicHttpsUrl(raw.optString("cover", raw.optString("coverUrl", ""))))
                        .put("description", raw.optString("description", ""))
                        .put("episodeCount", raw.optInt("episodes", raw.optInt("episodeCount", 0)))
                        .put("rank", raw.optInt("rank", items.size() + 1));
                    String heatText = raw.optString("heat_text", "").trim();
                    if (!heatText.isEmpty()) mapped.put("heat", heatText);
                    String metric = raw.optString("metric", "").trim();
                    if (!metric.isEmpty()) {
                        mapped.put("radarMetric", metric);
                        mapped.put("radarTone", metric.startsWith("NEW") ? "new" : metric.startsWith("潜力") ? "score" : "up");
                    }
                    items.add(mapped);
                } catch (JSONException ignored) {}
            }
        }
        adapter.notifyDataSetChanged();
        more.setVisibility(View.GONE);
        String date = cachedRadarPayload.optString("date", "");
        boolean stale = cachedRadarPayload.optBoolean("_stale", false);
        pageSummary.setText((date.isEmpty() ? "" : date + (stale ? "(缓存) · " : " · ")) + items.size() + " 部");
        state("", false, null);
        if (items.isEmpty()) {
            empty("该趋势榜单暂无条目", "可切换上方其他趋势维度或刷新。", "刷新雷达", () -> loadRadar(true));
        } else {
            emptyPanel.setVisibility(View.GONE);
            grid.setVisibility(View.VISIBLE);
            if (resetScroll) grid.setSelection(0);
        }
        refreshRecentHistory();
    }
    private void applyRadarBadgesToHotRank(int ticket, String boardId) {
        String radarKey = "hot-drama".equals(boardId) ? "hot"
            : "hot-real-drama".equals(boardId) ? "real"
            : "hot-comic-drama".equals(boardId) ? "comic"
            : "hot-ai-drama".equals(boardId) ? "ai" : "";
        if (radarKey.isEmpty()) return;
        JSONObject payload = cachedRadarPayload;
        if (payload != null) {
            overlayBoardTrends(payload, radarKey);
            return;
        }
        Thread t = new Thread(() -> {
            JSONObject fetched = DramaRadarClient.fetch(this, false, () -> !alive(ticket));
            if (fetched == null) return;
            runOnUiThread(() -> {
                if (!alive(ticket)) return;
                cachedRadarPayload = fetched;
                if (mode.equals("catalog") && "hot-rank".equals(category) && boardId.equals(rankBoard)) {
                    overlayBoardTrends(fetched, radarKey);
                }
            });
        }, "hongguo-tv-radar-overlay");
        t.setDaemon(true);
        t.start();
    }
    private void overlayBoardTrends(JSONObject payload, String radarKey) {
        JSONObject trends = payload == null ? null : payload.optJSONObject("board_trends");
        if (trends == null || items.isEmpty()) return;
        boolean changed = false;
        for (JSONObject row : items) {
            String sid = row.optString("seriesId", "");
            JSONObject entry = trends.optJSONObject(sid);
            JSONObject boards = entry == null ? null : entry.optJSONObject("boards");
            JSONObject b = boards == null ? null : boards.optJSONObject(radarKey);
            if (b == null) continue;
            String badge = "";
            String tone = "up";
            String bTag = b.optString("b", "");
            int delta = b.optInt("d", 0);
            if ("new".equals(bTag)) { badge = "NEW"; tone = "new"; }
            else if ("return".equals(bTag)) { badge = "回榜"; tone = "new"; }
            else if (delta > 0) { badge = "↑" + delta; tone = "up"; }
            else if (delta < 0) { badge = "↓" + Math.abs(delta); tone = "down"; }
            if (!badge.isEmpty()) {
                try { row.put("trendBadge", badge); row.put("trendTone", tone); changed = true; } catch (JSONException ignored) {}
            }
        }
        if (changed) adapter.notifyDataSetChanged();
    }
    private void loadCatalog(boolean append) {
        if ("radar".equals(category)) {
            if (!append) renderRadarItems(true);
            return;
        }
        if (!mode.equals("catalog") || loading || append && page >= totalPages) return;
        final int ticket = ++generation;
        final int target = append ? page + 1 : 1;
        final String targetCategory = category;
        final String targetBoard = rankBoard;
        final String targetSort = catalogSort;
        final String targetTheme = catalogTheme;
        final String feedMode = "hot-rank".equals(targetCategory) ? "rank" : "new-7d".equals(targetCategory) ? "new" : "category";
        final int requestOffset = append ? feedOffset : 0;
        final String requestSession = append ? feedSession : "";
        final int selection = grid.getSelectedItemPosition(), first = grid.getFirstVisiblePosition();
        final int previousCount = items.size();
        final boolean focusMore = more.hasFocus();
        loading = true; more.setEnabled(false); more.setText(append ? "加载中…" : "加载更多");
        emptyPanel.setVisibility(View.GONE); grid.setVisibility(View.VISIBLE);
        state(append ? "正在加载下一页…" : "正在读取片单…", true, null);
        submit(ticket, () -> {
            try {
                // Shared official hot-ranking & recommendation feed with dynamic theme chips.
                JSONObject result;
                try (OfficialApiClient client = new OfficialApiClient(OfficialApiClient.newSession())) {
                    client.deadlineNanos(System.nanoTime() + 20_000_000_000L);
                    client.registerDevice();
                    result = NewReleaseCatalog.feed(client, feedMode, targetBoard, genre(targetCategory), targetSort, targetTheme, requestOffset, requestSession);
                }
                JSONArray rows = result.getJSONArray("items");
                JSONArray converted = new JSONArray();
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row != null) { JSONObject mapped = nativeRow(row); if (mapped != null) converted.put(mapped); }
                }
                final JSONArray themes = result.optJSONArray("themes");
                final boolean hasMore = result.optBoolean("hasMore", false);
                final int nextOffset = result.optInt("offset", requestOffset);
                final String nextSession = result.optString("sessionId", requestSession);
                runOnUiThread(() -> {
                    if (!alive(ticket) || !mode.equals("catalog") || !targetCategory.equals(category)) return;
                    loading = false; more.setEnabled(true); more.setText("加载更多");
                    if (themes != null && themes.length() > 0 && "category".equals(feedMode)) {
                        boolean hadThemes = cachedThemesByCategory.containsKey(targetCategory);
                        cachedThemesByCategory.put(targetCategory, themes);
                        if (!hadThemes) buildFilters();
                    }
                    if (!append) { items.clear(); feedOffset = 0; feedSession = ""; }
                    Set<String> seen = new HashSet<>();
                    for (JSONObject row : items) seen.add(row.optString("seriesId"));
                    for (int i = 0; i < converted.length(); i++) {
                        JSONObject row = converted.optJSONObject(i);
                        if (row != null && seen.add(row.optString("seriesId"))) items.add(row);
                    }
                    page = target;
                    totalPages = hasMore ? page + 1 : page;
                    feedOffset = nextOffset; feedSession = nextSession;
                    adapter.notifyDataSetChanged();
                    if (append) {
                        grid.setSelection(Math.max(0, focusMore ? Math.min(previousCount, items.size() - 1) : selection >= 0 ? selection : first));
                        if (focusMore && !items.isEmpty()) grid.requestFocus();
                    }
                    more.setVisibility(page < totalPages ? View.VISIBLE : View.GONE);
                    pageSummary.setText("第 " + page + " 批 · " + items.size() + " 部");
                    if ("hot-rank".equals(targetCategory)) applyRadarBadgesToHotRank(ticket, targetBoard);
                    refreshRecentHistory();
                    state("", false, null);
                    if (items.isEmpty()) empty("这个分类暂时没有短剧", "可以刷新片单，或切换其他分类。", "重新加载", () -> loadCatalog(false));
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    loading = false; more.setEnabled(true); more.setText("加载更多");
                    state(TvUi.message(error), false, () -> loadCatalog(append));
                    if (items.isEmpty()) empty("片单读取未完成", "已有记录会保留，请检查网络后重试。", "重新加载", () -> loadCatalog(false));
                });
            }
        });
    }
    private void refreshRecentHistory() {
        if (!mode.equals("catalog") || continueWatching == null) return;
        final int ticket = generation;
        try { worker.execute(() -> {
            try {
                AccountSync.Selection owner = AccountSync.get().captureSelection();
                JSONArray rows = new LibraryStore(this).library().getJSONArray("history");
                AccountSync.get().requireCurrent(owner);
                JSONObject latest = null;
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row != null && !PlaybackSources.isRetiredSeries(row.optString("seriesId")) &&
                        (latest == null || row.optLong("updatedAt") > latest.optLong("updatedAt"))) latest = row;
                }
                final JSONObject result = latest;
                runOnUiThread(() -> {
                    if (!alive(ticket) || !mode.equals("catalog") || continueWatching == null) return;
                    try { AccountSync.get().requireCurrent(owner); }
                    catch (Exception changed) { recent = null; continueWatching.setVisibility(View.GONE); return; }
                    recent = result;
                    continueWatching.setVisibility(recent == null ? View.GONE : View.VISIBLE);
                    if (recent != null) {
                        continueWatching.setText("继续 第 " + recent.optInt("index", 1) + " 集");
                        continueWatching.setContentDescription("继续观看 " + recent.optString("title") + " 第 " + recent.optInt("index", 1) + " 集");
                    }
                });
            } catch (Exception failure) {
                runOnUiThread(() -> { if (alive(ticket) && continueWatching != null) { recent = null; continueWatching.setVisibility(View.GONE); } });
            }
        }); } catch (RejectedExecutionException ignored) { /* The catalog remains usable without a resume shortcut. */ }
    }
    private void showBatchDeleteHistoryDialog() {
        if (!mode.equals("library") || !"history".equals(libraryView) || items.isEmpty()) {
            Toast.makeText(this, "当前暂无可删除的观看记录", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<JSONObject> snapshot = new ArrayList<>(items);
        final String[] labels = new String[snapshot.size()];
        final boolean[] checked = new boolean[snapshot.size()];
        for (int i = 0; i < snapshot.size(); i++) {
            JSONObject row = snapshot.get(i);
            int idx = row.optInt("index", 1);
            labels[i] = row.optString("title", "未命名短剧") + "（第 " + idx + " 集）";
        }
        new android.app.AlertDialog.Builder(this)
            .setTitle("批量选择要删除的观看记录")
            .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
            .setPositiveButton("删除已选", (d, w) -> {
                JSONArray ids = new JSONArray();
                for (int i = 0; i < snapshot.size(); i++) {
                    if (checked[i]) {
                        String sid = snapshot.get(i).optString("seriesId", "");
                        if (!sid.isEmpty()) ids.put(sid);
                    }
                }
                if (ids.length() == 0) {
                    Toast.makeText(this, "未勾选任何记录", Toast.LENGTH_SHORT).show();
                    return;
                }
                worker.execute(() -> {
                    try {
                        int removed = new LibraryStore(this).removeHistoryBatch(ids);
                        runOnUiThread(() -> {
                            Toast.makeText(this, "已删除 " + removed + " 条观看记录", Toast.LENGTH_SHORT).show();
                            reload();
                        });
                    } catch (Exception err) {
                        runOnUiThread(() -> TvUi.error(this, TvUi.message(err), null));
                    }
                });
            })
            .setNeutralButton("清空全部", (d, w) -> new android.app.AlertDialog.Builder(this)
                .setTitle("清空全部观看记录？")
                .setMessage("确认清空当前视图下的全部观看记录？")
                .setNegativeButton("取消", null)
                .setPositiveButton("确认清空", (cd, cw) -> worker.execute(() -> {
                    try {
                        new LibraryStore(this).clearHistory();
                        runOnUiThread(() -> {
                            Toast.makeText(this, "已清空观看记录", Toast.LENGTH_SHORT).show();
                            reload();
                        });
                    } catch (Exception err) {
                        runOnUiThread(() -> TvUi.error(this, TvUi.message(err), null));
                    }
                })).show())
            .setNegativeButton("取消", null)
            .show();
    }

    private void loadLibrary() {
        if (loading || !mode.equals("library")) return;
        final int ticket = ++generation;
        final String view = libraryView;
        final int selection = grid.getSelectedItemPosition(), first = grid.getFirstVisiblePosition();
        loading = true; state("正在读取本机剧库…", true, null);
        submit(ticket, () -> {
            try {
                AccountSync.Selection owner = AccountSync.get().captureSelection();
                String ownerStamp = AccountSync.get().ownerStamp();
                JSONArray rows = new LibraryStore(this).library().getJSONArray(view);
                AccountSync.get().requireCurrent(owner);
                List<JSONObject> display = new ArrayList<>();
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject original = rows.optJSONObject(i); if (original == null) continue;
                    JSONObject row = new JSONObject(original.toString());
                    // Keep local history/favorite data untouched; do not request the removed source's artwork.
                    if (PlaybackSources.isRetiredSeries(row.optString("seriesId"))) row.remove("coverUrl");
                    if (view.equals("history")) row.put("historyLabel", "看到第 " + row.optInt("index", 1) + " 集 · " + time(row.optLong("positionMs")));
                    display.add(row);
                }
                display.sort(Comparator.comparingLong((JSONObject row) -> row.optLong(view.equals("history") ? "updatedAt" : "favoriteAt")).reversed());
                runOnUiThread(() -> {
                    if (!alive(ticket) || !view.equals(libraryView)) return;
                    try { AccountSync.get().requireCurrent(owner); }
                    catch (Exception changed) { loading = false; state(TvUi.message(changed), false, this::loadLibrary); return; }
                    loading = false; libraryOwnerStamp = ownerStamp; items.clear(); items.addAll(display); adapter.notifyDataSetChanged();
                    pageSummary.setText(items.size() + " 部"); state("", false, null);
                    if (items.isEmpty()) empty(view.equals("history") ? "还没有观看记录" : "还没有收藏", view.equals("history") ? "播放后，这里会显示最近观看的短剧与进度。" : "在短剧详情中加入收藏，下次就能在这里找到。", "去发现短剧", () -> select("catalog", category));
                    else { emptyPanel.setVisibility(View.GONE); grid.setVisibility(View.VISIBLE); grid.setSelection(Math.max(0, selection >= 0 ? selection : first)); }
                });
            } catch (Exception error) {
                runOnUiThread(() -> { if (alive(ticket)) { loading = false; state(TvUi.message(error), false, this::loadLibrary); if (items.isEmpty()) empty("剧库读取未完成", TvUi.message(error), "重新读取", this::loadLibrary); } });
            }
        });
    }
    private void loadDownloads(boolean showBusy) {
        if (loading || !mode.equals("downloads")) return;
        final int ticket = ++generation;
        loading = true;
        if (showBusy) state("正在读取下载…", true, null);
        submit(ticket, () -> {
            try {
                JSONArray rows = TvDownloads.rows(this);
                JSONObject batchSnap = BatchDownloadQueue.shared(this).status();
                runOnUiThread(() -> {
                    if (!alive(ticket) || !mode.equals("downloads")) return;
                    loading = false; downloadError = false; state("", false, null); pageSummary.setText(rows.length() + " 集");
                    boolean hasBatch = batchSnap != null && (batchSnap.optBoolean("running") || batchSnap.optInt("total") > 0);
                    if (rows.length() == 0 && !hasBatch) { empty("还没有下载", "打开短剧详情，选择单集下载或后台批量下载。本页展示原生版的本机下载。", "去发现短剧", () -> select("catalog", category)); return; }
                    emptyPanel.setVisibility(View.GONE); grid.setVisibility(View.GONE); pageScroll.setVisibility(View.VISIBLE);
                    renderDownloads(rows, batchSnap);
                });
            } catch (Exception error) {
                runOnUiThread(() -> { if (alive(ticket)) { loading = false; downloadError = true; state(TvUi.message(error), false, () -> loadDownloads(true)); if (pagePanel.getChildCount() == 0) empty("下载读取未完成", TvUi.message(error), "重新读取", () -> loadDownloads(true)); } });
            }
        });
    }
    private void renderDownloads(JSONArray rows, JSONObject batchSnap) {
        // Update existing buttons in place so the remote focus and scroll position survive polling.
        String focusedId = pagePanel.findFocus() == null ? "" : String.valueOf(pagePanel.findFocus().getTag());
        int scrollY = pageScroll.getScrollY();
        boolean showBatch = batchSnap != null && (batchSnap.optBoolean("running") || batchSnap.optInt("total") > 0);
        int expectedCount = rows.length() + (showBatch ? 1 : 0);
        boolean sameRows = pagePanel.getChildCount() == expectedCount;
        int rowStartIndex = showBatch ? 1 : 0;
        if (sameRows && showBatch && !"batch-card".equals(String.valueOf(pagePanel.getChildAt(0).getTag()))) {
            sameRows = false;
        }
        if (sameRows) for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            View child = pagePanel.getChildAt(rowStartIndex + i);
            if (!(child instanceof Button) || !String.valueOf(row == null ? -1 : row.optLong("id")).equals(String.valueOf(child.getTag()))) { sameRows = false; break; }
        }
        if (!sameRows) pagePanel.removeAllViews();
        if (showBatch) {
            boolean running = batchSnap.optBoolean("running");
            String bTitle = batchSnap.optString("title", "短剧");
            int done = batchSnap.optInt("done"), total = batchSnap.optInt("total"), succ = batchSnap.optInt("succeeded");
            JSONArray fails = batchSnap.optJSONArray("failed");
            int failCount = fails == null ? 0 : fails.length();
            String summary = (running ? "后台批量下载中：" : batchSnap.optBoolean("stopped") ? "批量下载已停止：" : "批量下载完成：")
                + bTitle + "（" + done + "/" + total + "，成功 " + succ + (failCount > 0 ? "，失败 " + failCount : "") + "）";
            Button batchCard = sameRows ? (Button) pagePanel.getChildAt(0) : TvUi.button(this, "");
            batchCard.setTag("batch-card");
            batchCard.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            batchCard.setTextSize(15);
            batchCard.setText(summary + (running ? "\n按确认键停止后台批量下载" : ""));
            batchCard.setSelected(running);
            batchCard.setOnClickListener(v -> {
                if (running) {
                    new AlertDialog.Builder(this).setTitle("停止后台批量下载？")
                        .setMessage("已入队的集数会保留，未解析的集数将不再加入。")
                        .setNegativeButton("继续下载", null)
                        .setPositiveButton("停止", (d, w) -> {
                            BatchDownloadQueue.shared(this).cancel();
                            loadDownloads(false);
                        }).show();
                }
            });
            if (!sameRows) {
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
                bp.bottomMargin = dp(10);
                pagePanel.addView(batchCard, bp);
                if ("batch-card".equals(focusedId)) batchCard.requestFocus();
            }
        }
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i); if (row == null) continue;
            Button button = sameRows ? (Button) pagePanel.getChildAt(rowStartIndex + i) : TvUi.button(this, "");
            button.setTag(Long.toString(row.optLong("id")));
            button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL); button.setTextSize(15); button.setAllCaps(false);
            JSONObject series = row.optJSONObject("series");
            String title = series == null ? row.optString("title", "短剧") : series.optString("title", "短剧");
            JSONObject episode = row.optJSONObject("episode"); int index = episode == null ? row.optInt("index", 1) : episode.optInt("index", 1);
            long downloaded = row.optLong("downloadedBytes"), total = row.optLong("totalBytes");
            String progress = total > 0 ? " · " + bytes(downloaded) + " / " + bytes(total) : downloaded > 0 ? " · " + bytes(downloaded) : "";
            button.setText(title + " · 第 " + index + " 集\n" + row.optString("statusLabel", row.optString("status")) + progress);
            button.setContentDescription(button.getText() + "，确认键打开操作");
            button.setOnClickListener(view -> showDownloadActions(row));
            if (!sameRows) {
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.bottomMargin = dp(8);
                pagePanel.addView(button, params);
                if (focusedId.equals(String.valueOf(button.getTag()))) button.requestFocus();
            }
        }
        if (!sameRows) pageScroll.post(() -> pageScroll.scrollTo(0, scrollY));
    }
    private void showDownloadActions(JSONObject row) {
        boolean playable = row.optBoolean("playable");
        new AlertDialog.Builder(this).setTitle(row.optString("title", "下载操作"))
            .setItems(playable ? new String[] { "离线播放", "删除下载" } : new String[] { "取消并删除下载" }, (dialog, which) -> {
                if (playable && which == 0) TvDownloads.play(this, row);
                else new AlertDialog.Builder(this).setTitle("删除这个下载？")
                    .setMessage("将取消任务，并删除本机视频文件和下载记录。收藏和观看历史会保留。")
                    .setNegativeButton("保留", null).setPositiveButton("确认删除", (confirm, id) -> deleteDownload(row.optLong("id", -1))).show();
            }).setNegativeButton("关闭", null).show();
    }
    private void deleteDownload(long id) {
        if (loading) invalidateLoad(); // A local status poll must not swallow a confirmed delete.
        downloadError = false;
        final int ticket = ++generation; loading = true; state("正在删除下载…", true, null);
        submit(ticket, () -> {
            try {
                TvDownloads.delete(this, id);
                runOnUiThread(() -> { if (alive(ticket)) { loading = false; loadDownloads(true); } });
            } catch (Exception error) {
                runOnUiThread(() -> { if (alive(ticket)) { loading = false; downloadError = true; state(TvUi.message(error), false, () -> deleteDownload(id)); } });
            }
        });
    }
    private void openSeries(JSONObject row) {
        String id = row.optString("seriesId");
        if (id.isEmpty()) return;
        // Reserved legacy ids may survive in local records but must not reach the official lookup.
        if (PlaybackSources.isRetiredSeries(id)) {
            Toast.makeText(this, "这个旧来源已移除，记录仍保留。", Toast.LENGTH_SHORT).show();
            return;
        }
        TvPlay.launch(this, new Intent(this, TvDetailActivity.class).putExtra("seriesId", id));
    }
    private void showSettings() {
        grid.setVisibility(View.GONE); emptyPanel.setVisibility(View.GONE); pageScroll.setVisibility(View.VISIBLE);
        pagePanel.removeAllViews(); pageScroll.scrollTo(0, 0);
        try {
            JSONObject options = PlayerOptions.read(this);
            section("播放");
            Button quality = settingRow("默认清晰度", qualityLabel(options.optString("quality", "auto")));
            quality.setOnClickListener(view -> chooseQuality(quality));
            Button speed = settingRow("默认倍速", speedLabel(options.optDouble("speed", 1)));
            speed.setOnClickListener(view -> chooseSpeed(speed));
            Button danmaku = settingRow("播放器弹幕", options.optBoolean("danmaku") ? "开启" : "关闭");
            danmaku.setOnClickListener(view -> {
                try { boolean next = !PlayerOptions.read(this).getBoolean("danmaku"); saveOption("danmaku", next, danmaku, next ? "开启" : "关闭"); }
                catch (Exception error) { state(TvUi.message(error), false, null); }
            });
            Button decoder = settingRow("解码方式", decoderLabel(options.optString("decoder", "auto")));
            decoder.setOnClickListener(view -> chooseDecoder(decoder));
            Button orient = settingRow("播放画面方向", orientationLabel(options.optBoolean("tvPortrait", false)));
            orient.setOnClickListener(view -> chooseOrientation(orient));
            section("扩展功能（默认关闭，开启后在顶栏显示入口）");
            boolean sourcesOn = TvNativePrefs.showSources(this);
            Button sourcesToggle = settingRow("显示影视来源（25 个内置源）", sourcesOn ? "已开启" : "已关闭");
            sourcesToggle.setOnClickListener(view -> {
                boolean next = !TvNativePrefs.showSources(this);
                TvNativePrefs.setShowSources(this, next);
                rebuildNavigation();
                showSettings();
                state(next ? "已开启「影视来源」，顶栏已显示入口" : "已隐藏「影视来源」入口", false, null);
            });
            if (sourcesOn) {
                Button openSources = settingRow("内置影视来源", "打开影视来源");
                openSources.setOnClickListener(view -> TvPlay.launch(this, new Intent(this, TvSourcesActivity.class)));
            }
            boolean tvboxOn = TvNativePrefs.showTvBox(this);
            Button tvboxToggle = settingRow("显示 TVBox（订阅/点播/网盘4K）", tvboxOn ? "已开启" : "已关闭");
            tvboxToggle.setOnClickListener(view -> {
                boolean next = !TvNativePrefs.showTvBox(this);
                TvNativePrefs.setShowTvBox(this, next);
                rebuildNavigation();
                showSettings();
                state(next ? "已开启「TVBox」，顶栏已显示入口" : "已隐藏「TVBox」入口", false, null);
            });
            Button tvboxConfig = settingRow("TVBox 接口配置（自定义 URL / 切换 / 重置）", TvSyncHelper.tvBoxConfigSummary(this));
            tvboxConfig.setOnClickListener(view -> TvSyncHelper.showTvBoxConfigDialog(this, message -> {
                rebuildNavigation();
                showSettings();
                if (message != null && !message.isEmpty()) state(message, false, null);
            }));
            if (tvboxOn) {
                Button openTvBox = settingRow("TVBox 订阅与点播", "打开 TVBox");
                openTvBox.setOnClickListener(view -> TvPlay.launch(this, new Intent(this, TvBoxNativeActivity.class)));
            }
            section("跨端同步与扫码伴侣");
            JSONObject dmrSt = TvCastReceiver.statusJson(this);
            boolean dmrOn = dmrSt.optBoolean("enabled", true);
            boolean dmrRun = dmrSt.optBoolean("running", false);
            String dmrLabel = !dmrOn ? "已关闭"
                : dmrRun ? ("运行中 · " + dmrSt.optString("ip", "")) : "已开启（等待局域网）";
            note("内置 DLNA / 红果直投接收端（" + dmrSt.optString("deviceName", "红果原生 TV")
                + "）：支持红果手机免中转原生直投（整剧连播+弹幕）及哔哩哔哩/夸克等第三方 DLNA 投屏。");
            Button dmrToggle = settingRow("DLNA / 红果直投接收服务", dmrLabel);
            dmrToggle.setOnClickListener(view -> {
                JSONObject nextSt = TvCastReceiver.setEnabled(this, !TvCastReceiver.isEnabled(this));
                boolean nowOn = nextSt.optBoolean("enabled", false);
                showSettings();
                state(nowOn ? ("已开启投屏接收服务：" + nextSt.optString("deviceName", "红果原生 TV")) : "已关闭内置投屏接收服务", false, null);
            });
            note("手机扫码可推送红果分享链接直开剧集、TVBox/IPTV 订阅、EPG、搜词或一键备份；WebDAV 支持自动双向增量同步。");
            Button lanCompanion = settingRow("局域网扫码伴侣", "开启扫码推送");
            lanCompanion.setOnClickListener(view -> TvSyncHelper.showLanCompanionDialog(this));
            Button webDavBtn = settingRow("WebDAV 跨端同步", "配置与同步");
            webDavBtn.setOnClickListener(view -> TvSyncHelper.showWebDavDialog(this));
            section("存储");
            cacheStatus = note("正在读取播放缓存…");
            Button clear = settingRow("播放缓存", "清除");
            clear.setOnClickListener(view -> new AlertDialog.Builder(this).setTitle("清除播放缓存？")
                .setMessage("清理临时播放缓存；手动下载的视频、收藏和观看历史会保留。")
                .setNegativeButton("取消", null).setPositiveButton("确认清除", (dialog, which) -> clearCache(clear)).show());
            readCache();
            section("播放线路配置");
            runtimeConfigStatus = note(formatRuntimeConfig(PlaybackRuntimeConfig.statusJson()));
            Button refreshConfig = settingRow("远程线路热配置", "立即更新");
            refreshConfig.setOnClickListener(view -> refreshRuntimeConfig(refreshConfig));
            section("应用更新");
            updateSection = pagePanel.getChildAt(pagePanel.getChildCount() - 1);
            note("启动时与前台定期检查，发现新版后确认下载和安装。");
            automaticChecks = settingRow("自动检查更新", updates.automaticChecksEnabled() ? "开启" : "关闭");
            automaticChecks.setOnClickListener(view -> saveAutomaticChecks(!updates.automaticChecksEnabled()));
            automaticChecks.setEnabled(!automaticChecksSaving);
            lastChecked = note("");
            note("红果原生版 " + BuildConfig.VERSION_NAME + " · 独立安装，数据保存在此应用内");
            updateStatus = note("");
            checkUpdate = settingRow("检查新版本", "检查更新");
            checkUpdate.setOnClickListener(view -> { updates.manualCheck(); refreshUpdateStatus(); });
            updateDownload = settingRow("更新包", "下载更新"); updateDownload.setOnClickListener(view -> { updates.manualDownload(); refreshUpdateStatus(); });
            updateInstall = settingRow("已就绪更新", "安装更新"); updateInstall.setOnClickListener(view -> { updates.manualInstall(); refreshUpdateStatus(); });
            updateCancel = settingRow("进行中的更新", "取消更新"); updateCancel.setOnClickListener(view -> { updates.manualCancel(); refreshUpdateStatus(); });
            refreshUpdateStatus();
        } catch (Exception error) { state(TvUi.message(error), false, () -> select("settings", category)); }
    }
    private void section(String title) {
        TextView heading = TvUi.heading(this, title, 19);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.topMargin = dp(pagePanel.getChildCount() == 0 ? 0 : 16); params.bottomMargin = dp(6);
        pagePanel.addView(heading, params);
    }
    private TextView note(String text) {
        TextView note = TvUi.text(this, text, 15, TvUi.MUTED);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.bottomMargin = dp(8);
        pagePanel.addView(note, params); return note;
    }
    private Button settingRow(String label, String value) {
        LinearLayout row = TvUi.row(this);
        row.setPadding(dp(16), dp(8), dp(8), dp(8)); row.setBackground(TvUi.panelShape(this));
        TextView text = TvUi.text(this, label, 16, TvUi.TEXT);
        row.addView(text, new LinearLayout.LayoutParams(0, -2, 1f));
        Button button = TvUi.button(this, value);
        row.addView(button, new LinearLayout.LayoutParams(-2, dp(44)));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.bottomMargin = dp(4);
        pagePanel.addView(row, params); return button;
    }
    private String orientationLabel(boolean portrait) {
        return portrait ? "竖屏（手机竖看）" : "横屏（电视默认）";
    }
    private void chooseOrientation(Button button) {
        try {
            boolean current = PlayerOptions.read(this).optBoolean("tvPortrait", false);
            String[] labels = { "横屏（电视默认）", "竖屏（低版本手机竖看短剧）" };
            int selected = current ? 1 : 0;
            new AlertDialog.Builder(this).setTitle("播放画面方向").setSingleChoiceItems(labels, selected, (dialog, which) -> {
                dialog.dismiss();
                boolean portrait = which == 1;
                saveOption("tvPortrait", portrait, button, orientationLabel(portrait));
            }).setNegativeButton("取消", null).show();
        } catch (Exception error) { state(TvUi.message(error), false, null); }
    }
    private String decoderLabel(String value) {
        return "hw".equals(value) ? "系统硬解 (VideoView)"
            : "media3".equals(value) ? "Media3 兼容解码"
            : "media3_gl".equals(value) ? "Media3 防花屏 (TextureView)"
            : "sw".equals(value) ? "内置软解 (libVLC)"
            : android.os.Build.VERSION.SDK_INT < 26 ? "自动（Media3 优先）" : "自动（异常切 Media3）";
    }
    private void chooseDecoder(Button button) {
        try {
            String autoLabel = android.os.Build.VERSION.SDK_INT < 26
                ? "自动（推荐 · Media3 硬解优先）"
                : "自动（系统优先 · 异常切 Media3）";
            String[] values = { "auto", "media3", "media3_gl", "hw", "sw" };
            String[] labels = { autoLabel, "Media3 兼容解码（流畅推荐）", "Media3 防花屏解码（TextureView）", "系统硬解 (VideoView)", "内置软解 (libVLC)" };
            String current = PlayerOptions.read(this).optString("decoder", "auto"); int selected = 0;
            for (int i = 0; i < values.length; i++) if (values[i].equals(current)) selected = i;
            new AlertDialog.Builder(this).setTitle("解码方式").setSingleChoiceItems(labels, selected, (dialog, which) -> { dialog.dismiss(); saveOption("decoder", values[which], button, decoderLabel(values[which])); }).setNegativeButton("取消", null).show();
        } catch (Exception error) { state(TvUi.message(error), false, null); }
    }
    private void chooseQuality(Button button) {        try {
            String[] values = { "auto", "720p", "1080p" }, labels = { "自动", "720p 及以上", "1080p 及以上" };
            String current = PlayerOptions.read(this).getString("quality"); int selected = 0;
            for (int i = 0; i < values.length; i++) if (values[i].equals(current)) selected = i;
            new AlertDialog.Builder(this).setTitle("默认清晰度").setSingleChoiceItems(labels, selected, (dialog, which) -> { dialog.dismiss(); saveOption("quality", values[which], button, labels[which]); }).setNegativeButton("取消", null).show();
        } catch (Exception error) { state(TvUi.message(error), false, null); }
    }
    private void chooseSpeed(Button button) {
        try {
            double[] values = { .75, 1, 1.25, 1.5, 2 }; String[] labels = { "0.75×", "1×", "1.25×", "1.5×", "2×" };
            double current = PlayerOptions.read(this).getDouble("speed"); int selected = 1;
            for (int i = 0; i < values.length; i++) if (Math.abs(values[i] - current) < .001) selected = i;
            new AlertDialog.Builder(this).setTitle("默认倍速").setSingleChoiceItems(labels, selected, (dialog, which) -> { dialog.dismiss(); saveOption("speed", values[which], button, labels[which]); }).setNegativeButton("取消", null).show();
        } catch (Exception error) { state(TvUi.message(error), false, null); }
    }
    private void saveOption(String key, Object value, Button button, String label) {
        if (!button.isEnabled()) return;
        final int ticket = generation; button.setEnabled(false);
        try {
            worker.execute(() -> {
                try {
                    PlayerOptions.update(this, new JSONObject().put(key, value));
                    runOnUiThread(() -> { if (alive(ticket)) { button.setText(label); button.setEnabled(true); state("设置已保存", false, null); } });
                } catch (Exception error) { runOnUiThread(() -> { if (alive(ticket)) { button.setEnabled(true); state(TvUi.message(error), false, null); } }); }
            });
        } catch (RejectedExecutionException rejected) { button.setEnabled(true); state("设置正在保存，请稍后重试。", false, null); }
    }
    private void readCache() {
        final int ticket = generation;
        try { worker.execute(() -> {
            try {
                JSONObject cache = PlaybackCache.get(this).status();
                runOnUiThread(() -> { if (alive(ticket) && cacheStatus != null) cacheStatus.setText(cache.optInt("files") + " 个临时文件 · " + bytes(cache.optLong("bytes")) + "，不含手动下载"); });
            } catch (Exception error) { runOnUiThread(() -> { if (alive(ticket) && cacheStatus != null) cacheStatus.setText(TvUi.message(error)); }); }
        }); } catch (RejectedExecutionException ignored) { if (cacheStatus != null) cacheStatus.setText("缓存读取正忙，可稍后重新进入设置。"); }
    }
    private void clearCache(Button button) {
        final int ticket = generation; button.setEnabled(false); state("正在清理播放缓存…", true, null);
        try { worker.execute(() -> {
            try {
                JSONObject result = PlaybackCache.get(this).clear();
                runOnUiThread(() -> { if (alive(ticket)) { button.setEnabled(true); state("已清理 " + result.optInt("removed") + " 个临时文件；手动下载保持不变。", false, null); readCache(); } });
            } catch (Exception error) { runOnUiThread(() -> { if (alive(ticket)) { button.setEnabled(true); state(TvUi.message(error), false, () -> clearCache(button)); } }); }
        }); } catch (RejectedExecutionException rejected) { button.setEnabled(true); state("缓存操作正忙，请重试。", false, () -> clearCache(button)); }
    }
    private String formatRuntimeConfig(JSONObject info) {
        String summary = info.optString("summary", "内置默认");
        String source = "remote".equals(info.optString("source"))
            ? ("远程热切" + (info.optString("route").isEmpty() ? "" : "（" + info.optString("route") + "）"))
            : "内置默认";
        String updatedAt = info.optString("updatedAt", "");
        StringBuilder sb = new StringBuilder(summary).append(" · ").append(source);
        if (!updatedAt.isEmpty()) sb.append(" · 规则 ").append(updatedAt.replace('T', ' ').replace("Z", " UTC"));
        return sb.toString();
    }
    private void refreshRuntimeConfig(Button button) {
        final int ticket = generation;
        button.setEnabled(false);
        button.setText("更新中…");
        state("正在拉取最新播放线路配置…", true, null);
        Thread t = new Thread(() -> {
            try {
                JSONObject result = PlaybackRuntimeConfig.refreshManual();
                runOnUiThread(() -> {
                    if (alive(ticket)) {
                        button.setEnabled(true);
                        button.setText("立即更新");
                        if (runtimeConfigStatus != null) runtimeConfigStatus.setText(formatRuntimeConfig(result));
                        state(result.optString("message", "播放线路配置已更新"), false, null);
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (alive(ticket)) {
                        button.setEnabled(true);
                        button.setText("立即更新");
                        state(TvUi.message(error), false, () -> refreshRuntimeConfig(button));
                    }
                });
            }
        }, "hongguo-tv-runtime-refresh");
        t.setDaemon(true);
        t.start();
    }
    private void openUpdateSettings() {
        if (!mode.equals("settings")) select("settings", category);
        pageScroll.post(() -> {
            if (destroyed || !mode.equals("settings") || updateSection == null) return;
            pageScroll.smoothScrollTo(0, Math.max(0, updateSection.getTop() - dp(8)));
            Button target = updateInstall != null && ((View) updateInstall.getParent()).getVisibility() == View.VISIBLE ? updateInstall
                : updateDownload != null && ((View) updateDownload.getParent()).getVisibility() == View.VISIBLE ? updateDownload : checkUpdate;
            if (target != null) target.requestFocus();
        });
    }
    /** Persist off the UI thread and keep the last saved value visible after a failed commit. */
    private void saveAutomaticChecks(boolean enabled) {
        if (updates == null || automaticChecksSaving) return;
        final int ticket = generation;
        automaticChecksSaving = true; refreshUpdateStatus();
        state("正在保存自动检查设置…", true, null);
        try { worker.execute(() -> {
            try {
                updates.setAutomaticChecks(enabled);
                runOnUiThread(() -> {
                    automaticChecksSaving = false;
                    if (destroyed) return;
                    refreshUpdateStatus();
                    if (alive(ticket)) state(enabled ? "自动检查更新已开启" : "自动检查更新已关闭，仍可手动检查", false, null);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    automaticChecksSaving = false;
                    if (destroyed) return;
                    refreshUpdateStatus();
                    if (alive(ticket)) state(TvUi.message(error), false, () -> saveAutomaticChecks(enabled));
                });
            }
        }); } catch (RejectedExecutionException busy) {
            automaticChecksSaving = false; refreshUpdateStatus();
            state("设置正在保存，请稍后重试。", false, () -> saveAutomaticChecks(enabled));
        }
    }
    private void refreshUpdateStatus() {
        if (updates == null) return;
        JSONObject snapshot = updates.snapshotJson(); if (snapshot == null) return;
        String state = snapshot.optString("state");
        boolean available = state.equals("available"), ready = state.equals("ready");
        if (updateShortcut != null) {
            boolean heldFocus = updateShortcut.hasFocus();
            updateShortcut.setText(ready ? "安装更新" : "有新版本");
            updateShortcut.setContentDescription((ready ? "更新已就绪" : "发现新版本 " + snapshot.optString("versionName")) + "，打开应用更新");
            updateShortcut.setVisibility(available || ready ? View.VISIBLE : View.GONE);
            if (heldFocus && !available && !ready) focusNav("downloads");
        }
        if (updateStatus == null || !mode.equals("settings")) return;
        if (automaticChecks != null) {
            automaticChecks.setText(automaticChecksSaving ? "保存中…" : snapshot.optBoolean("automaticChecks", true) ? "开启" : "关闭");
            automaticChecks.setEnabled(!automaticChecksSaving);
        }
        if (lastChecked != null) {
            long checked = snapshot.optLong("lastCheckedAt");
            String label = "尚未检查";
            if (checked > 0) {
                java.util.Date date = new java.util.Date(checked);
                label = android.text.format.DateFormat.getDateFormat(this).format(date) + " " + android.text.format.DateFormat.getTimeFormat(this).format(date);
            }
            lastChecked.setText("最近检查：" + label);
        }
        String message = snapshot.optString("message");
        long downloaded = snapshot.optLong("downloaded"), total = snapshot.optLong("size");
        if (state.equals("downloading") && total > 0) message += " · " + Math.min(100, downloaded * 100 / total) + "%";
        if (snapshot.has("versionName") && !state.equals("idle")) message += "\n新版本 " + snapshot.optString("versionName") + " · " + bytes(total);
        if (snapshot.optString("notes").length() > 0) message += "\n" + snapshot.optString("notes");
        updateStatus.setText(message.isEmpty() ? "可检查是否有新版本。" : message);
        if (updateDownload != null) ((View) updateDownload.getParent()).setVisibility(available || state.equals("error") && snapshot.has("versionName") ? View.VISIBLE : View.GONE);
        if (updateInstall != null) ((View) updateInstall.getParent()).setVisibility(ready ? View.VISIBLE : View.GONE);
        if (updateCancel != null) ((View) updateCancel.getParent()).setVisibility(snapshot.optBoolean("busy") && !state.equals("checking") ? View.VISIBLE : View.GONE);
    }
    private static String qualityLabel(String quality) { return quality.equals("1080p") ? "1080p 及以上" : quality.equals("720p") ? "720p 及以上" : "自动"; }
    private static String speedLabel(double speed) { return String.format(Locale.ROOT, "%s×", speed == Math.rint(speed) ? Integer.toString((int) speed) : Double.toString(speed)); }
    private static String bytes(long value) { return value >= 1024 * 1024 * 1024L ? String.format(Locale.ROOT, "%.1f GB", value / (1024d * 1024 * 1024)) : value >= 1024 * 1024 ? String.format(Locale.ROOT, "%.1f MB", value / (1024d * 1024)) : Math.max(0, value / 1024) + " KB"; }
    private static String time(long ms) { long seconds = Math.max(0, ms / 1000); return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60); }
    private final class SeriesAdapter extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int position) { return items.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View convert, ViewGroup parent) { return TvUi.seriesCard(TvNativeActivity.this, items.get(position), convert); }
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("mode", mode); out.putString("category", category); out.putString("libraryView", libraryView);
        out.putString("rankBoard", rankBoard); out.putString("radarTab", radarTab);
        out.putString("catalogSort", catalogSort); out.putString("catalogTheme", catalogTheme);
        super.onSaveInstanceState(out);
    }
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_BACKGROUND) TvPosterLoader.trimMemory();
    }
    @Override protected void onResume() {
        super.onResume(); foreground = true; TvBoxHook.onActivityResumed(this); AccountSync.get().foreground();
        rebuildNavigation();
        if (updates != null) { updates.resume(); refreshUpdateStatus(); }
        handler.removeCallbacks(heartbeat); handler.postDelayed(heartbeat, 1800);
        if (hasResumed && mode.equals("library")) {
            invalidateLoad();
            if (!libraryOwnerStamp.equals(AccountSync.get().ownerStamp())) {
                items.clear(); adapter.notifyDataSetChanged(); emptyPanel.setVisibility(View.GONE);
            }
            loadLibrary();
        } else if (mode.equals("downloads") && !loading) loadDownloads(true);
        else if (mode.equals("settings")) {
            refreshUpdateStatus();
            if (runtimeConfigStatus != null) runtimeConfigStatus.setText(formatRuntimeConfig(PlaybackRuntimeConfig.statusJson()));
        }
        else if (mode.equals("catalog") && !loading) refreshRecentHistory();
        hasResumed = true;
    }
    @Override protected void onPause() {
        foreground = false; TvBoxHook.onActivityPaused(this); handler.removeCallbacks(heartbeat);
        if (updates != null) updates.pause(); AccountSync.get().flush(); super.onPause();
    }
    @Override public void onBackPressed() {
        if (!mode.equals("catalog")) { select("catalog", category); focusNav("catalog"); return; }
        if (grid.hasFocus() || more.hasFocus()) { focusNav("catalog"); return; }
        super.onBackPressed();
    }
    @Override protected void onDestroy() {
        destroyed = true; invalidateLoad(); handler.removeCallbacksAndMessages(null);
        TvSyncHelper.stopLanServer();
        PlaybackSources.detachNative(lookup); if (updates != null) updates.destroy();
        worker.shutdownNow(); super.onDestroy();
    }
}
