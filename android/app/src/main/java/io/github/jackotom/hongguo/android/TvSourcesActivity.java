package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Native Android TV UI for the 25 bundled external video sources.
 *  Features: 4-column source hub, remembered last source, isolated continue-watching history,
 *  4-way concurrent cross-source search with streaming results & per-source filter,
 *  per-source category/search pagination, and source enable/adult management. */
public class TvSourcesActivity extends Activity {
    private static final String VIEW_HUB = "hub";
    private static final String VIEW_SOURCE = "source";
    private static final String VIEW_AGGREGATE = "aggregate";
    private static final String VIEW_HISTORY = "history";
    private static final String VIEW_FAVORITES = "favorites";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService aggPool = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "tv-sources-agg");
        t.setDaemon(true);
        return t;
    });

    private SourceService service;
    private final List<JSONObject> allSources = new ArrayList<>();
    private final List<JSONObject> enabledSources = new ArrayList<>();
    private final List<JSONObject> categories = new ArrayList<>();
    private final List<JSONObject> items = new ArrayList<>();
    private final List<JSONObject> aggregateAll = new ArrayList<>();
    private final List<JSONObject> historyItems = new ArrayList<>();
    private final Map<String, String> sourceNames = new HashMap<>();

    private String viewMode = VIEW_HUB;
    private String activeSourceId = "";
    private String activeSourceName = "";
    private String activeCategory = "";
    private String sourceQuery = "";
    private String aggregateQuery = "";
    private String aggregateFilterSource = "";
    private int currentPage = 1;
    private boolean hasMore;
    private boolean loading;
    private boolean destroyed;
    private int generation;
    private int aggregateGen;

    private TextView headingView, statusView, summaryView;
    private ProgressBar busyBar;
    private LinearLayout stateRow, chipRow, quickRow, emptyPanel;
    private HorizontalScrollView chipScroll, quickScroll;
    private Button switchSourceBtn, aggSearchBtn, sourceSearchBtn, favoritesBtn, historyBtn, manageBtn, moreBtn, retryBtn;
    private GridView grid;
    private BaseAdapter hubAdapter, itemAdapter;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TvUi.prepareWindow(this);
        service = SourceService.shared(this);
        buildUi();
        loadSourceList();
    }

    private int dp(int v) { return TvUi.dp(this, v); }
    private boolean alive(int ticket) { return !destroyed && !isFinishing() && !isDestroyed() && ticket == generation; }

    private void buildUi() {
        int edge = TvUi.edgeInset(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(TvUi.BACKGROUND);

        LinearLayout header = TvUi.row(this);
        header.setBackgroundColor(TvUi.BAR);
        header.setPadding(dp(edge), dp(12), dp(edge), dp(10));

        Button backBtn = smallBtn("返回");
        backBtn.setOnClickListener(v -> onBackPressed());
        header.addView(backBtn, lpWrap(0));

        headingView = TvUi.heading(this, "影视来源", 20);
        headingView.setSingleLine();
        headingView.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(headingView, lpWrap(10));

        switchSourceBtn = smallBtn("全部来源");
        switchSourceBtn.setVisibility(View.GONE);
        switchSourceBtn.setOnClickListener(v -> showHub());
        header.addView(switchSourceBtn, lpWrap(8));

        aggSearchBtn = smallBtn("全源搜索");
        aggSearchBtn.setOnClickListener(v -> promptAggregateSearch());
        header.addView(aggSearchBtn, lpWrap(8));

        sourceSearchBtn = smallBtn("搜本源");
        sourceSearchBtn.setVisibility(View.GONE);
        sourceSearchBtn.setOnClickListener(v -> promptSourceSearch());
        header.addView(sourceSearchBtn, lpWrap(6));

        favoritesBtn = smallBtn("外源收藏");
        favoritesBtn.setOnClickListener(v -> showFavorites());
        header.addView(favoritesBtn, lpWrap(6));

        historyBtn = smallBtn("外源续看");
        historyBtn.setOnClickListener(v -> showHistory());
        header.addView(historyBtn, lpWrap(6));

        manageBtn = smallBtn("来源管理");
        manageBtn.setOnClickListener(v -> showManageSourcesDialog());
        header.addView(manageBtn, lpWrap(6));

        summaryView = TvUi.text(this, "", 13, TvUi.MUTED);
        summaryView.setSingleLine();
        summaryView.setGravity(Gravity.END);
        LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(0, -2, 1f);
        sumLp.leftMargin = dp(8);
        header.addView(summaryView, sumLp);
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        View div = new View(this);
        div.setBackgroundColor(TvUi.BORDER);
        root.addView(div, new LinearLayout.LayoutParams(-1, dp(1)));

        // Quick shortcuts row (hub: remembered last source + recent external watch)
        quickScroll = new HorizontalScrollView(this);
        quickScroll.setHorizontalScrollBarEnabled(false);
        quickScroll.setVisibility(View.GONE);
        quickRow = TvUi.row(this);
        quickRow.setPadding(dp(edge), dp(8), dp(edge), dp(4));
        quickScroll.addView(quickRow, new HorizontalScrollView.LayoutParams(-2, -2));
        root.addView(quickScroll, new LinearLayout.LayoutParams(-1, -2));

        // Category / aggregate source filter chip strip
        chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setVisibility(View.GONE);
        chipRow = TvUi.row(this);
        chipRow.setPadding(dp(edge), dp(8), dp(edge), dp(6));
        chipScroll.addView(chipRow, new HorizontalScrollView.LayoutParams(-2, -2));
        root.addView(chipScroll, new LinearLayout.LayoutParams(-1, -2));

        // Status row
        stateRow = TvUi.row(this);
        stateRow.setPadding(dp(edge), dp(2), dp(edge), dp(6));
        stateRow.setVisibility(View.GONE);
        busyBar = new ProgressBar(this);
        busyBar.setVisibility(View.GONE);
        stateRow.addView(busyBar, new LinearLayout.LayoutParams(dp(20), dp(20)));
        statusView = TvUi.text(this, "", 14, TvUi.MUTED);
        statusView.setMaxLines(2);
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(0, -2, 1f);
        stLp.leftMargin = dp(8);
        stateRow.addView(statusView, stLp);
        retryBtn = smallBtn("重试");
        retryBtn.setVisibility(View.GONE);
        stateRow.addView(retryBtn, lpWrap(8));
        root.addView(stateRow, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));

        grid = new GridView(this);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(12));
        grid.setVerticalSpacing(dp(14));
        grid.setPadding(dp(edge), dp(6), dp(edge), dp(18));
        TvUi.configureGrid(grid);
        hubAdapter = new SourceHubAdapter();
        itemAdapter = new MediaItemAdapter();
        grid.setAdapter(hubAdapter);
        grid.setOnItemClickListener((parent, view, position, id) -> onGridItemClick(position));
        grid.setOnItemLongClickListener((parent, view, position, id) -> onGridItemLongClick(position));
        content.addView(grid, new FrameLayout.LayoutParams(-1, -1));

        emptyPanel = new LinearLayout(this);
        emptyPanel.setOrientation(LinearLayout.VERTICAL);
        emptyPanel.setGravity(Gravity.CENTER);
        emptyPanel.setPadding(dp(28), dp(16), dp(28), dp(16));
        emptyPanel.setVisibility(View.GONE);
        content.addView(emptyPanel, new LinearLayout.LayoutParams(-1, -1));

        LinearLayout footer = TvUi.row(this);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, 0, 0, dp(12));
        moreBtn = smallBtn("加载更多");
        moreBtn.setVisibility(View.GONE);
        moreBtn.setOnClickListener(v -> loadSourceItems(true));
        footer.addView(moreBtn, lpWrap(0));
        root.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        setContentView(root);
        aggSearchBtn.requestFocus();
    }

    private Button smallBtn(String text) {
        Button b = TvUi.button(this, text);
        b.setTextSize(13);
        b.setSingleLine();
        b.setMinHeight(dp(38));
        b.setMinimumHeight(dp(38));
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        return b;
    }

    private LinearLayout.LayoutParams lpWrap(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(38));
        if (leftDp > 0) lp.leftMargin = dp(leftDp);
        return lp;
    }

    private void setBusy(String msg, boolean busy, Runnable retry) {
        statusView.setText(msg == null ? "" : msg);
        busyBar.setVisibility(busy ? View.VISIBLE : View.GONE);
        retryBtn.setVisibility(retry == null ? View.GONE : View.VISIBLE);
        retryBtn.setOnClickListener(retry == null ? null : v -> retry.run());
        stateRow.setVisibility((msg != null && !msg.isEmpty()) || busy || retry != null ? View.VISIBLE : View.GONE);
    }

    private void showEmpty(String title, String note, String btnText, Runnable action) {
        emptyPanel.removeAllViews();
        TextView h = TvUi.heading(this, title, 22);
        h.setGravity(Gravity.CENTER);
        emptyPanel.addView(h, new LinearLayout.LayoutParams(-1, -2));
        TextView n = TvUi.text(this, note, 15, TvUi.MUTED);
        n.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-1, -2);
        nlp.topMargin = dp(8);
        emptyPanel.addView(n, nlp);
        if (action != null) {
            Button b = TvUi.button(this, btnText);
            b.setOnClickListener(v -> action.run());
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, dp(42));
            blp.topMargin = dp(14);
            emptyPanel.addView(b, blp);
        }
        emptyPanel.setVisibility(View.VISIBLE);
        grid.setVisibility(View.GONE);
    }

    private void submitSource(JSONObject params, SourceService.Reply reply) {
        main.post(() -> {
            if (destroyed || isFinishing()) return;
            service.submit(params, new SourceService.Reply() {
                @Override public void success(Object result, String playbackSession) {
                    main.post(() -> { if (!destroyed && !isFinishing()) reply.success(result, playbackSession); });
                }
                @Override public void failure(String code, String message) {
                    main.post(() -> { if (!destroyed && !isFinishing()) reply.failure(code, message); });
                }
            });
        });
    }

    private void loadSourceList() {
        final int ticket = ++generation;
        setBusy("正在读取内置影视来源…", true, null);
        try {
            submitSource(new JSONObject().put("operation", "list"), new SourceService.Reply() {
                @Override public void success(Object result, String playbackSession) {
                    if (!alive(ticket)) return;
                    applySourceList(result instanceof JSONArray ? (JSONArray) result : new JSONArray());
                    if (VIEW_HUB.equals(viewMode)) showHub();
                }
                @Override public void failure(String code, String message) {
                    if (!alive(ticket)) return;
                    setBusy(message, false, TvSourcesActivity.this::loadSourceList);
                    showEmpty("来源清单读取失败", message, "重试", TvSourcesActivity.this::loadSourceList);
                }
            });
        } catch (JSONException ignored) {}
    }

    private void applySourceList(JSONArray list) {
        allSources.clear();
        enabledSources.clear();
        sourceNames.clear();
        for (int i = 0; i < list.length(); i++) {
            JSONObject s = list.optJSONObject(i);
            if (s == null) continue;
            allSources.add(s);
            String id = s.optString("id", "");
            String name = s.optString("name", id);
            sourceNames.put(id, name);
            if (s.optBoolean("enabled", false)) enabledSources.add(s);
        }
    }

    private void showHub() {
        generation++;
        aggregateGen++;
        viewMode = VIEW_HUB;
        activeSourceId = "";
        activeSourceName = "";
        sourceQuery = "";
        loading = false;
        headingView.setText("影视来源");
        switchSourceBtn.setVisibility(View.GONE);
        sourceSearchBtn.setVisibility(View.GONE);
        chipScroll.setVisibility(View.GONE);
        moreBtn.setVisibility(View.GONE);
        setBusy("", false, null);

        rebuildQuickRow();

        int widthDp = getResources().getConfiguration().screenWidthDp;
        grid.setNumColumns(Math.max(3, Math.min(4, widthDp / 240)));
        grid.setAdapter(hubAdapter);
        hubAdapter.notifyDataSetChanged();
        summaryView.setText(enabledSources.size() + " / " + allSources.size() + " 源已启用");

        if (enabledSources.isEmpty()) {
            showEmpty("当前没有启用的影视来源", "请点击顶部「来源管理」开启所需来源。", "来源管理", this::showManageSourcesDialog);
        } else {
            emptyPanel.setVisibility(View.GONE);
            grid.setVisibility(View.VISIBLE);
        }
    }

    private void rebuildQuickRow() {
        quickRow.removeAllViews();
        if (!VIEW_HUB.equals(viewMode)) {
            quickScroll.setVisibility(View.GONE);
            return;
        }
        String lastId = TvNativePrefs.lastSourceId(this);
        if (!lastId.isEmpty() && sourceNames.containsKey(lastId)) {
            for (JSONObject s : enabledSources) {
                if (lastId.equals(s.optString("id"))) {
                    Button b = TvUi.button(this, "上次来源：" + s.optString("name"));
                    b.setTextSize(13);
                    b.setSelected(true);
                    b.setOnClickListener(v -> openSource(s));
                    quickRow.addView(b, lpWrap(0));
                    break;
                }
            }
        }
        JSONArray hist = SourceHistoryStore.list(this);
        for (int i = 0; i < Math.min(4, hist.length()); i++) {
            JSONObject h = hist.optJSONObject(i);
            if (h == null) continue;
            String title = h.optString("title", "继续观看");
            if (title.length() > 10) title = title.substring(0, 10) + "…";
            Button b = TvUi.button(this, "续看：" + title + " 第" + h.optInt("episodeIndex", 1) + "集");
            b.setTextSize(13);
            b.setOnClickListener(v -> openExternalDetail(
                h.optString("sourceId", ""),
                sourceNames.getOrDefault(h.optString("sourceId", ""), h.optString("sourceId", "")),
                h.optString("seriesId", ""),
                h.optString("title", ""),
                h.optString("coverUrl", "")));
            quickRow.addView(b, lpWrap(quickRow.getChildCount() > 0 ? 8 : 0));
        }
        quickScroll.setVisibility(quickRow.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }

    private void openSource(JSONObject source) {
        if (source == null) return;
        String sid = source.optString("id", "");
        String sname = source.optString("name", sid);
        if (sid.isEmpty()) return;
        TvNativePrefs.setLastSourceId(this, sid);
        generation++;
        aggregateGen++;
        viewMode = VIEW_SOURCE;
        activeSourceId = sid;
        activeSourceName = sname;
        activeCategory = "";
        sourceQuery = "";
        currentPage = 1;
        hasMore = false;
        categories.clear();
        items.clear();

        headingView.setText(sname);
        switchSourceBtn.setVisibility(View.VISIBLE);
        boolean canSearch = hasCapability(source, "search");
        sourceSearchBtn.setVisibility(canSearch ? View.VISIBLE : View.GONE);
        sourceSearchBtn.setText("搜本源");
        sourceSearchBtn.setSelected(false);
        quickScroll.setVisibility(View.GONE);
        moreBtn.setVisibility(View.GONE);

        grid.setNumColumns(TvUi.posterColumns(this));
        grid.setAdapter(itemAdapter);
        itemAdapter.notifyDataSetChanged();
        loadSourceCategories();
    }

    private static boolean hasCapability(JSONObject source, String cap) {
        JSONArray arr = source == null ? null : source.optJSONArray("capabilities");
        if (arr == null) return false;
        for (int i = 0; i < arr.length(); i++) {
            if (cap.equals(arr.optString(i, ""))) return true;
        }
        return false;
    }

    private void loadSourceCategories() {
        final int ticket = ++generation;
        final String sid = activeSourceId;
        setBusy("正在读取 " + activeSourceName + " 分类…", true, null);
        try {
            submitSource(new JSONObject().put("operation", "categories").put("sourceId", sid), new SourceService.Reply() {
                @Override public void success(Object result, String playbackSession) {
                    if (!alive(ticket) || !VIEW_SOURCE.equals(viewMode) || !sid.equals(activeSourceId)) return;
                    categories.clear();
                    JSONArray list = result instanceof JSONArray ? (JSONArray) result
                        : result instanceof JSONObject ? ((JSONObject) result).optJSONArray("categories") : null;
                    if (list != null) {
                        for (int i = 0; i < list.length(); i++) {
                            JSONObject c = list.optJSONObject(i);
                            if (c != null) categories.add(c);
                        }
                    }
                    if (!categories.isEmpty()) {
                        activeCategory = categories.get(0).optString("id", "");
                    }
                    rebuildCategoryChips();
                    loadSourceItems(false);
                }
                @Override public void failure(String code, String message) {
                    if (!alive(ticket) || !VIEW_SOURCE.equals(viewMode)) return;
                    // Some sources support empty-category catalog directly
                    categories.clear();
                    activeCategory = "";
                    rebuildCategoryChips();
                    loadSourceItems(false);
                }
            });
        } catch (JSONException ignored) {}
    }

    private void rebuildCategoryChips() {
        chipRow.removeAllViews();
        if (!VIEW_SOURCE.equals(viewMode) || categories.isEmpty()) {
            chipScroll.setVisibility(View.GONE);
            return;
        }
        for (JSONObject c : categories) {
            String cid = c.optString("id", "");
            String label = c.optString("label", c.optString("name", cid));
            Button chip = TvUi.button(this, label);
            chip.setTextSize(13);
            chip.setMinHeight(dp(34));
            chip.setMinimumHeight(dp(34));
            chip.setPadding(dp(10), dp(3), dp(10), dp(3));
            chip.setSelected(sourceQuery.isEmpty() && cid.equals(activeCategory));
            chip.setOnClickListener(v -> {
                sourceQuery = "";
                sourceSearchBtn.setText("搜本源");
                sourceSearchBtn.setSelected(false);
                activeCategory = cid;
                rebuildCategoryChips();
                loadSourceItems(false);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(34));
            if (chipRow.getChildCount() > 0) lp.leftMargin = dp(6);
            chipRow.addView(chip, lp);
        }
        chipScroll.setVisibility(View.VISIBLE);
    }

    private void loadSourceItems(boolean append) {
        if (!VIEW_SOURCE.equals(viewMode) || (append && (loading || !hasMore))) return;
        final int ticket = ++generation;
        final String sid = activeSourceId;
        final int nextPage = append ? currentPage + 1 : 1;
        loading = true;
        moreBtn.setEnabled(false);
        moreBtn.setText(append ? "加载中…" : "加载更多");
        setBusy(append ? "正在加载第 " + nextPage + " 页…" : (sourceQuery.isEmpty() ? "正在加载片单…" : "正在搜索「" + sourceQuery + "」…"), true, null);
        try {
            JSONObject req = new JSONObject().put("sourceId", sid).put("page", nextPage);
            if (!sourceQuery.isEmpty()) {
                req.put("operation", "search").put("keyword", sourceQuery);
            } else {
                req.put("operation", "catalog").put("category", activeCategory);
            }
            submitSource(req, new SourceService.Reply() {
                @Override public void success(Object result, String playbackSession) {
                    if (!alive(ticket) || !VIEW_SOURCE.equals(viewMode) || !sid.equals(activeSourceId)) return;
                    loading = false;
                    moreBtn.setEnabled(true);
                    moreBtn.setText("加载更多");
                    JSONObject obj = result instanceof JSONObject ? (JSONObject) result : new JSONObject();
                    JSONArray arr = obj.optJSONArray("items");
                    if (!append) items.clear();
                    Set<String> seen = new HashSet<>();
                    for (JSONObject old : items) seen.add(old.optString("seriesId", ""));
                    int added = 0;
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject raw = arr.optJSONObject(i);
                            if (raw == null) continue;
                            String id = raw.optString("seriesId", "");
                            if (id.isEmpty() || !seen.add(id)) continue;
                            try {
                                JSONObject copy = new JSONObject(raw.toString());
                                copy.put("_sourceId", sid);
                                copy.put("_sourceName", activeSourceName);
                                items.add(copy);
                                added++;
                            } catch (JSONException ignored) {}
                        }
                    }
                    currentPage = nextPage;
                    hasMore = obj.optBoolean("hasMore", added >= 12);
                    moreBtn.setVisibility(hasMore ? View.VISIBLE : View.GONE);
                    itemAdapter.notifyDataSetChanged();
                    summaryView.setText("第 " + currentPage + " 页 · " + items.size() + " 部");
                    setBusy("", false, null);
                    if (items.isEmpty()) {
                        showEmpty("暂无内容", sourceQuery.isEmpty() ? "该分类下暂无片单，可切换分类或来源。" : "未搜索到匹配影片。",
                            "重新加载", () -> loadSourceItems(false));
                    } else {
                        emptyPanel.setVisibility(View.GONE);
                        grid.setVisibility(View.VISIBLE);
                    }
                }
                @Override public void failure(String code, String message) {
                    if (!alive(ticket) || !VIEW_SOURCE.equals(viewMode)) return;
                    loading = false;
                    moreBtn.setEnabled(true);
                    moreBtn.setText("加载更多");
                    setBusy(message, false, () -> loadSourceItems(append));
                    if (items.isEmpty()) showEmpty("片单加载失败", message, "重试", () -> loadSourceItems(false));
                }
            });
        } catch (JSONException ignored) {}
    }

    private void promptSourceSearch() {
        TvUi.promptInput(this, "搜索「" + activeSourceName + "」", "输入片名关键字", sourceQuery, "搜索",
            InputType.TYPE_CLASS_TEXT, kw -> {
                sourceQuery = kw;
                sourceSearchBtn.setText(kw.isEmpty() ? "搜本源" : "搜:" + (kw.length() > 4 ? kw.substring(0, 4) + "…" : kw));
                sourceSearchBtn.setSelected(!kw.isEmpty());
                rebuildCategoryChips();
                loadSourceItems(false);
            });
    }

    // ---- 4-way Concurrent Cross-Source Aggregate Search ----

    private void promptAggregateSearch() {
        TvUi.promptInput(this, "全源聚合搜索（25 源并发）", "输入片名关键字（同时搜索所有已启用支持搜索的源）",
            aggregateQuery, "全源搜索", InputType.TYPE_CLASS_TEXT, kw -> {
                if (kw.isEmpty()) return;
                startAggregateSearch(kw);
            });
    }

    private void startAggregateSearch(String keyword) {
        List<JSONObject> searchable = new ArrayList<>();
        for (JSONObject s : enabledSources) {
            if (hasCapability(s, "search")) searchable.add(s);
        }
        if (searchable.isEmpty()) {
            Toast.makeText(this, "当前没有已启用且支持搜索的来源", Toast.LENGTH_SHORT).show();
            return;
        }
        generation++;
        final int aggTicket = ++aggregateGen;
        viewMode = VIEW_AGGREGATE;
        aggregateQuery = keyword;
        aggregateFilterSource = "";
        aggregateAll.clear();
        items.clear();

        headingView.setText("全源搜索：" + keyword);
        switchSourceBtn.setVisibility(View.VISIBLE);
        sourceSearchBtn.setVisibility(View.GONE);
        quickScroll.setVisibility(View.GONE);
        moreBtn.setVisibility(View.GONE);

        grid.setNumColumns(TvUi.posterColumns(this));
        grid.setAdapter(itemAdapter);
        itemAdapter.notifyDataSetChanged();
        emptyPanel.setVisibility(View.GONE);
        grid.setVisibility(View.VISIBLE);
        rebuildAggregateFilterChips();

        final int totalSources = searchable.size();
        final AtomicInteger finished = new AtomicInteger(0);
        setBusy("正在并发搜索 " + totalSources + " 个来源（0/" + totalSources + "）…", true, null);

        for (JSONObject src : searchable) {
            final String sid = src.optString("id", "");
            final String sname = src.optString("name", sid);
            aggPool.execute(() -> {
                if (destroyed || aggregateGen != aggTicket) return;
                CountDownLatch latch = new CountDownLatch(1);
                try {
                    JSONObject req = new JSONObject()
                        .put("operation", "search")
                        .put("sourceId", sid)
                        .put("keyword", keyword)
                        .put("page", 1);
                    main.post(() -> {
                        if (destroyed || aggregateGen != aggTicket) { latch.countDown(); return; }
                        service.submit(req, new SourceService.Reply() {
                            @Override public void success(Object result, String playbackSession) {
                                main.post(() -> {
                                    if (!destroyed && aggregateGen == aggTicket) {
                                        JSONObject obj = result instanceof JSONObject ? (JSONObject) result : new JSONObject();
                                        JSONArray arr = obj.optJSONArray("items");
                                        if (arr != null) {
                                            for (int i = 0; i < arr.length() && i < 20; i++) {
                                                JSONObject raw = arr.optJSONObject(i);
                                                if (raw == null || raw.optString("seriesId", "").isEmpty()) continue;
                                                try {
                                                    JSONObject copy = new JSONObject(raw.toString());
                                                    copy.put("_sourceId", sid);
                                                    copy.put("_sourceName", sname);
                                                    copy.put("trendBadge", sname);
                                                    copy.put("trendTone", "score");
                                                    aggregateAll.add(copy);
                                                } catch (JSONException ignored) {}
                                            }
                                        }
                                        onAggregateSourceDone(aggTicket, finished.incrementAndGet(), totalSources);
                                    }
                                    latch.countDown();
                                });
                            }
                            @Override public void failure(String code, String message) {
                                main.post(() -> {
                                    if (!destroyed && aggregateGen == aggTicket) {
                                        onAggregateSourceDone(aggTicket, finished.incrementAndGet(), totalSources);
                                    }
                                    latch.countDown();
                                });
                            }
                        });
                    });
                    if (!latch.await(15, TimeUnit.SECONDS)) {
                        main.post(() -> {
                            if (!destroyed && aggregateGen == aggTicket) {
                                onAggregateSourceDone(aggTicket, finished.incrementAndGet(), totalSources);
                            }
                        });
                    }
                } catch (Exception ignored) {
                    main.post(() -> {
                        if (!destroyed && aggregateGen == aggTicket) {
                            onAggregateSourceDone(aggTicket, finished.incrementAndGet(), totalSources);
                        }
                    });
                }
            });
        }
    }

    private void onAggregateSourceDone(int aggTicket, int doneCount, int totalSources) {
        if (destroyed || !VIEW_AGGREGATE.equals(viewMode) || aggTicket != aggregateGen) return;
        applyAggregateFilter();
        rebuildAggregateFilterChips();
        if (doneCount < totalSources) {
            setBusy("全源搜索中（" + doneCount + "/" + totalSources + " 源完成，已找到 " + aggregateAll.size() + " 条）…", true, null);
        } else {
            setBusy("全源搜索完成：共找到 " + aggregateAll.size() + " 条结果", false, null);
            if (aggregateAll.isEmpty()) {
                showEmpty("全源未找到「" + aggregateQuery + "」", "可换用更简短的关键字重试。", "重新搜索", this::promptAggregateSearch);
            }
        }
    }

    private void applyAggregateFilter() {
        items.clear();
        for (JSONObject row : aggregateAll) {
            if (aggregateFilterSource.isEmpty() || aggregateFilterSource.equals(row.optString("_sourceId", ""))) {
                items.add(row);
            }
        }
        itemAdapter.notifyDataSetChanged();
        summaryView.setText(items.size() + " 条");
        if (!items.isEmpty()) {
            emptyPanel.setVisibility(View.GONE);
            grid.setVisibility(View.VISIBLE);
        }
    }

    private void rebuildAggregateFilterChips() {
        chipRow.removeAllViews();
        if (!VIEW_AGGREGATE.equals(viewMode) || aggregateAll.isEmpty()) {
            chipScroll.setVisibility(View.GONE);
            return;
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (JSONObject row : aggregateAll) {
            String sid = row.optString("_sourceId", "");
            counts.put(sid, counts.getOrDefault(sid, 0) + 1);
        }
        Button allBtn = TvUi.button(this, "全部 (" + aggregateAll.size() + ")");
        allBtn.setTextSize(13);
        allBtn.setSelected(aggregateFilterSource.isEmpty());
        allBtn.setOnClickListener(v -> {
            aggregateFilterSource = "";
            rebuildAggregateFilterChips();
            applyAggregateFilter();
        });
        chipRow.addView(allBtn, new LinearLayout.LayoutParams(-2, dp(34)));

        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            String sid = e.getKey();
            String label = sourceNames.getOrDefault(sid, sid) + " (" + e.getValue() + ")";
            Button chip = TvUi.button(this, label);
            chip.setTextSize(13);
            chip.setSelected(sid.equals(aggregateFilterSource));
            chip.setOnClickListener(v -> {
                aggregateFilterSource = sid;
                rebuildAggregateFilterChips();
                applyAggregateFilter();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(34));
            lp.leftMargin = dp(6);
            chipRow.addView(chip, lp);
        }
        chipScroll.setVisibility(View.VISIBLE);
    }

    // ---- Isolated External Source History ----

    private void showHistory() {
        generation++;
        aggregateGen++;
        viewMode = VIEW_HISTORY;
        headingView.setText("外部来源 · 继续观看");
        switchSourceBtn.setVisibility(View.VISIBLE);
        sourceSearchBtn.setVisibility(View.GONE);
        quickScroll.setVisibility(View.GONE);
        chipScroll.setVisibility(View.GONE);
        moreBtn.setVisibility(View.GONE);

        historyItems.clear();
        items.clear();
        JSONArray arr = SourceHistoryStore.list(this);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject h = arr.optJSONObject(i);
            if (h == null) continue;
            historyItems.add(h);
            try {
                String sid = h.optString("sourceId", "");
                String sname = sourceNames.getOrDefault(sid, sid);
                JSONObject card = new JSONObject()
                    .put("seriesId", h.optString("seriesId", ""))
                    .put("title", h.optString("title", "未命名"))
                    .put("coverUrl", h.optString("coverUrl", ""))
                    .put("episodeCount", h.optInt("episodeCount", 0))
                    .put("historyLabel", "第 " + h.optInt("episodeIndex", 1) + " 集 · " + formatTime(h.optLong("positionMs", 0L)))
                    .put("trendBadge", sname)
                    .put("trendTone", "score")
                    .put("_sourceId", sid)
                    .put("_sourceName", sname)
                    .put("_historyKey", h.optString("key", ""));
                items.add(card);
            } catch (JSONException ignored) {}
        }
        grid.setNumColumns(TvUi.posterColumns(this));
        grid.setAdapter(itemAdapter);
        itemAdapter.notifyDataSetChanged();
        summaryView.setText(items.size() + " 条记录");
        setBusy(items.isEmpty() ? "" : "长按记录可删除单条；与红果本机剧库完全隔离", false, null);

        if (items.isEmpty()) {
            showEmpty("暂无外部来源观看记录", "在任意外部影视来源播放后会自动保存在此处。", "返回来源大厅", this::showHub);
        } else {
            emptyPanel.setVisibility(View.GONE);
            grid.setVisibility(View.VISIBLE);
        }
    }

    private void showFavorites() {
        generation++;
        aggregateGen++;
        viewMode = VIEW_FAVORITES;
        headingView.setText("外部来源 · 我的收藏");
        switchSourceBtn.setVisibility(View.VISIBLE);
        sourceSearchBtn.setVisibility(View.GONE);
        quickScroll.setVisibility(View.GONE);
        chipScroll.setVisibility(View.GONE);
        moreBtn.setVisibility(View.GONE);

        items.clear();
        JSONArray arr = SourceFavoritesStore.list(this);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject f = arr.optJSONObject(i);
            if (f == null) continue;
            try {
                String sid = f.optString("sourceId", "");
                String sname = sourceNames.getOrDefault(sid, sid);
                int epCount = f.optInt("episodeCount", 0);
                JSONObject card = new JSONObject()
                    .put("seriesId", f.optString("seriesId", ""))
                    .put("title", f.optString("title", "未命名"))
                    .put("coverUrl", f.optString("coverUrl", ""))
                    .put("episodeCount", epCount)
                    .put("historyLabel", epCount > 0 ? ("共 " + epCount + " 集") : "已收藏")
                    .put("trendBadge", sname)
                    .put("trendTone", "score")
                    .put("_sourceId", sid)
                    .put("_sourceName", sname)
                    .put("_favoriteKey", f.optString("key", ""));
                items.add(card);
            } catch (JSONException ignored) {}
        }
        grid.setNumColumns(TvUi.posterColumns(this));
        grid.setAdapter(itemAdapter);
        itemAdapter.notifyDataSetChanged();
        summaryView.setText(items.size() + " 部收藏");
        setBusy(items.isEmpty() ? "" : "长按卡片可取消收藏；支持 WebDAV 跨端同步且与红果剧库隔离", false, null);

        if (items.isEmpty()) {
            showEmpty("暂无外部来源收藏", "在任意外部影视来源详情页点击「收藏」即可加入此处。", "返回来源大厅", this::showHub);
        } else {
            emptyPanel.setVisibility(View.GONE);
            grid.setVisibility(View.VISIBLE);
        }
    }

    // ---- Source Management (25 sources + Adult confirmation) ----

    private void showManageSourcesDialog() {
        if (allSources.isEmpty()) return;
        int hotActive = 0;
        for (JSONObject s : allSources) {
            if (s.optBoolean("hotUpdated", false)) hotActive++;
        }
        List<String> labels = new ArrayList<>();
        labels.add("🔄 检查 25 源模块远端热更新" + (hotActive > 0 ? "（已生效 " + hotActive + " 个补丁）" : ""));
        final boolean hasHot = hotActive > 0;
        if (hasHot) {
            labels.add("↩ 恢复内置默认来源模块");
        }
        final int actionPrefix = labels.size();
        List<JSONObject> entries = new ArrayList<>();
        for (JSONObject s : allSources) {
            boolean adult = s.optBoolean("adult", false);
            boolean on = s.optBoolean("enabled", false);
            String ver = s.optString("version", "");
            boolean hot = s.optBoolean("hotUpdated", false);
            String verTag = ver.isEmpty() ? "" : (" · v" + ver + (hot ? " 热更" : ""));
            labels.add((on ? "[已启用] " : "[已关闭] ") + s.optString("name", s.optString("id")) + verTag + (adult ? "（18+ 限制级）" : ""));
            entries.add(s);
        }
        labels.add("清空全部外部来源观看历史");
        new AlertDialog.Builder(this).setTitle("内置 25 个影视来源管理")
            .setItems(labels.toArray(new String[0]), (d, which) -> {
                if (which == 0) {
                    runHotUpdateAction("checkHotUpdate", "正在连接镜像校验 25 源模块热更新…");
                    return;
                }
                if (hasHot && which == 1) {
                    runHotUpdateAction("resetHotUpdate", "正在恢复内置默认来源模块…");
                    return;
                }
                int entryIdx = which - actionPrefix;
                if (entryIdx == entries.size()) {
                    new AlertDialog.Builder(this).setTitle("清空全部外部来源历史？")
                        .setMessage("仅清除外部影视来源续播记录，不影响红果本机追剧和云同步。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("清空", (cd, cw) -> {
                            SourceHistoryStore.clear(this);
                            Toast.makeText(this, "已清空外部来源观看历史", Toast.LENGTH_SHORT).show();
                            if (VIEW_HISTORY.equals(viewMode)) showHistory();
                            else if (VIEW_HUB.equals(viewMode)) rebuildQuickRow();
                        }).show();
                    return;
                }
                if (entryIdx < 0 || entryIdx >= entries.size()) return;
                JSONObject s = entries.get(entryIdx);
                boolean currentOn = s.optBoolean("enabled", false);
                boolean adult = s.optBoolean("adult", false);
                if (!currentOn && adult && !TvNativePrefs.adultSourcesConfirmed(this)) {
                    new AlertDialog.Builder(this).setTitle("开启限制级来源？")
                        .setMessage("「" + s.optString("name") + "」包含成人限制级内容，请确认您已满 18 周岁并希望开启。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("确认开启", (cd, cw) -> {
                            TvNativePrefs.setAdultSourcesConfirmed(this, true);
                            toggleSourceEnabled(s.optString("id", ""), true);
                        }).show();
                } else {
                    toggleSourceEnabled(s.optString("id", ""), !currentOn);
                }
            }).setNegativeButton("关闭", null).show();
    }

    private void runHotUpdateAction(String operation, String busyMsg) {
        setBusy(busyMsg, true, null);
        try {
            submitSource(new JSONObject().put("operation", operation), new SourceService.Reply() {
                @Override public void success(Object result, String playbackSession) {
                    JSONObject obj = result instanceof JSONObject ? (JSONObject) result : new JSONObject();
                    JSONArray updatedList = obj.optJSONArray("sources");
                    if (updatedList != null) {
                        applySourceList(updatedList);
                        if (VIEW_HUB.equals(viewMode)) showHub();
                    }
                    String msg = obj.optString("message", "模块热更新检查完成");
                    setBusy(msg, false, null);
                    Toast.makeText(TvSourcesActivity.this, msg, Toast.LENGTH_LONG).show();
                }
                @Override public void failure(String code, String message) {
                    String err = (message == null || message.isEmpty()) ? "模块热更新检查失败" : message;
                    setBusy(err, false, null);
                    TvUi.error(TvSourcesActivity.this, err, null);
                }
            });
        } catch (JSONException ignored) {}
    }

    private void toggleSourceEnabled(String sourceId, boolean enable) {
        try {
            submitSource(new JSONObject().put("operation", "settings").put("sourceId", sourceId).put("enabled", enable),
                new SourceService.Reply() {
                    @Override public void success(Object result, String playbackSession) {
                        if (result instanceof JSONArray) applySourceList((JSONArray) result);
                        if (VIEW_HUB.equals(viewMode)) showHub();
                        showManageSourcesDialog();
                    }
                    @Override public void failure(String code, String message) {
                        TvUi.error(TvSourcesActivity.this, message, null);
                    }
                });
        } catch (JSONException ignored) {}
    }

    private void onGridItemClick(int position) {
        if (VIEW_HUB.equals(viewMode)) {
            if (position >= 0 && position < enabledSources.size()) openSource(enabledSources.get(position));
            return;
        }
        if (position < 0 || position >= items.size()) return;
        JSONObject row = items.get(position);
        String sid = row.optString("_sourceId", activeSourceId);
        String sname = row.optString("_sourceName", sourceNames.getOrDefault(sid, sid));
        openExternalDetail(sid, sname, row.optString("seriesId", ""),
            row.optString("title", ""), row.optString("coverUrl", row.optString("cover", "")));
    }

    private boolean onGridItemLongClick(int position) {
        if (position < 0 || position >= items.size()) return false;
        if (VIEW_FAVORITES.equals(viewMode)) {
            JSONObject row = items.get(position);
            String key = row.optString("_favoriteKey", "");
            if (key.isEmpty()) return false;
            new AlertDialog.Builder(this).setTitle("取消收藏该部外部源影片？")
                .setMessage(row.optString("title", ""))
                .setNegativeButton("保留", null)
                .setPositiveButton("取消收藏", (d, w) -> {
                    SourceFavoritesStore.remove(this, key);
                    showFavorites();
                }).show();
            return true;
        }
        if (!VIEW_HISTORY.equals(viewMode)) return false;
        JSONObject row = items.get(position);
        String key = row.optString("_historyKey", "");
        if (key.isEmpty()) return false;
        new AlertDialog.Builder(this).setTitle("删除该条外部源观看记录？")
            .setMessage(row.optString("title", ""))
            .setNegativeButton("取消", null)
            .setPositiveButton("删除", (d, w) -> {
                SourceHistoryStore.remove(this, key);
                showHistory();
            }).show();
        return true;
    }

    private void openExternalDetail(String sourceId, String sourceName, String seriesId, String title, String coverUrl) {
        if (sourceId == null || sourceId.isEmpty() || seriesId == null || seriesId.isEmpty()) return;
        Intent intent = new Intent(this, TvExternalDetailActivity.class)
            .putExtra("sourceId", sourceId)
            .putExtra("sourceName", sourceName == null ? sourceId : sourceName)
            .putExtra("seriesId", seriesId)
            .putExtra("title", title == null ? "" : title)
            .putExtra("coverUrl", coverUrl == null ? "" : coverUrl);
        TvPlay.launch(this, intent);
    }

    private static String formatTime(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        return String.format(Locale.ROOT, "%d:%02d", sec / 60L, sec % 60L);
    }

    private final class SourceHubAdapter extends BaseAdapter {
        @Override public int getCount() { return enabledSources.size(); }
        @Override public Object getItem(int p) { return enabledSources.get(p); }
        @Override public long getItemId(int p) { return p; }
        @Override public View getView(int position, View convert, ViewGroup parent) {
            LinearLayout card = convert instanceof LinearLayout ? (LinearLayout) convert : new LinearLayout(TvSourcesActivity.this);
            if (card.getChildCount() == 0) {
                card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(dp(14), dp(12), dp(14), dp(12));
                card.setBackground(TvUi.chipShape(TvSourcesActivity.this, 8, TvUi.SURFACE));
                card.setFocusable(false);
                card.setClickable(false);
                TextView title = TvUi.heading(TvSourcesActivity.this, "", 16);
                title.setSingleLine();
                title.setEllipsize(TextUtils.TruncateAt.END);
                card.addView(title, new LinearLayout.LayoutParams(-1, -2));
                TextView desc = TvUi.text(TvSourcesActivity.this, "", 12, TvUi.MUTED);
                desc.setMaxLines(2);
                desc.setMinLines(2);
                desc.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, -2);
                dlp.topMargin = dp(4);
                card.addView(desc, dlp);
            }
            JSONObject s = enabledSources.get(position);
            TextView title = (TextView) card.getChildAt(0);
            TextView desc = (TextView) card.getChildAt(1);
            title.setText(s.optString("name", s.optString("id")) + (s.optBoolean("adult") ? " [18+]" : ""));
            String d = s.optString("description", "");
            if (d.isEmpty()) d = hasCapability(s, "search") ? "支持分类浏览与搜索" : "支持分类浏览";
            desc.setText(d);
            return card;
        }
    }

    private final class MediaItemAdapter extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int p) { return items.get(p); }
        @Override public long getItemId(int p) { return p; }
        @Override public View getView(int position, View convert, ViewGroup parent) {
            JSONObject row = items.get(position);
            return TvUi.seriesCard(TvSourcesActivity.this, row, convert);
        }
    }

    @Override public void onBackPressed() {
        if (VIEW_AGGREGATE.equals(viewMode) || VIEW_HISTORY.equals(viewMode) || VIEW_FAVORITES.equals(viewMode) || VIEW_SOURCE.equals(viewMode)) {
            showHub();
            return;
        }
        super.onBackPressed();
    }

    @Override protected void onResume() {
        super.onResume();
        TvBoxHook.onActivityResumed(this);
        if (VIEW_HUB.equals(viewMode) && !allSources.isEmpty()) rebuildQuickRow();
        else if (VIEW_HISTORY.equals(viewMode)) showHistory();
        else if (VIEW_FAVORITES.equals(viewMode)) showFavorites();
    }

    @Override protected void onPause() {
        TvBoxHook.onActivityPaused(this);
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        generation++;
        aggregateGen++;
        main.removeCallbacksAndMessages(null);
        aggPool.shutdownNow();
        super.onDestroy();
    }
}
