package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Full-featured native Android TV UI for TVBox subscriptions, multi-repo switching,
 *  7 live-verified presets, site health probing, streaming cross-site search with same-title
 *  merge, isolated favorites/history, 5 cloud-drive QR logins, and Media3 playback. */
public class TvBoxNativeActivity extends Activity {
    private static final String MODE_BROWSE = "browse";
    private static final String MODE_SEARCH = "search";
    private static final String MODE_FAV = "fav";
    private static final String MODE_HIST = "hist";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "tv-tvbox-ui");
        t.setDaemon(true);
        return t;
    });

    private TvBoxStore store;
    private TvBoxEngine engine;
    private JSONObject state;

    private String viewMode = MODE_BROWSE;
    private String activeSiteKey = "";
    private String activeSiteName = "";
    private String activeTid = "";
    private int currentPage = 1;
    private int pageCount = 1;
    private boolean loading;
    private boolean destroyed;
    private boolean initialBootCheckPending = true;
    private int generation;
    private final AtomicInteger searchSeq = new AtomicInteger(0);

    private final List<JSONObject> classes = new ArrayList<>();
    private final List<JSONObject> items = new ArrayList<>();
    private final List<MergedGroup> mergedSearchGroups = new ArrayList<>();
    private final Map<String, MergedGroup> mergedByTitle = new LinkedHashMap<>();
    private String lastSearchKeyword = "";

    private TextView headingView, statusView, summaryView;
    private ProgressBar busyBar;
    private LinearLayout stateRow, chipRow, emptyPanel;
    private HorizontalScrollView chipScroll;
    private Button siteBtn, searchBtn, favHistBtn, configBtn, panBtn, lanBtn, stopSearchBtn, moreBtn, retryBtn;
    private GridView grid;
    private BaseAdapter adapter;

    private final TvBoxHook.NativeObserver externalObserver = (nextState, notice) -> main.post(() -> {
        if (destroyed || isFinishing()) return;
        if (notice != null && !notice.isEmpty()) {
            Toast.makeText(this, notice, Toast.LENGTH_LONG).show();
        }
        if (nextState != null) {
            boolean configChanged = state == null
                || !nextState.optString("activeConfigId", "").equals(state.optString("activeConfigId", ""))
                || !nextState.optString("activeSiteKey", "").equals(state.optString("activeSiteKey", ""));
            applyState(nextState, configChanged);
        }
    });

    private static final class MergedGroup {
        final String normTitle;
        final String displayTitle;
        String coverUrl;
        String remarks;
        final List<JSONObject> entries = new ArrayList<>();
        final Set<String> seenSiteVod = new HashSet<>();

        MergedGroup(String normTitle, String displayTitle, String coverUrl, String remarks) {
            this.normTitle = normTitle;
            this.displayTitle = displayTitle;
            this.coverUrl = coverUrl;
            this.remarks = remarks;
        }
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TvUi.prepareWindow(this);
        store = TvBoxStore.shared(this);
        engine = TvBoxEngine.shared(this);
        buildUi();
        String pushedKw = getIntent().getStringExtra("keyword");
        loadState(true, pushedKw);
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

        headingView = TvUi.heading(this, "TVBox", 20);
        header.addView(headingView, lpWrap(10));

        siteBtn = smallBtn("选择站源");
        siteBtn.setOnClickListener(v -> showSitePicker());
        header.addView(siteBtn, lpWrap(8));

        searchBtn = smallBtn("全站搜");
        searchBtn.setOnClickListener(v -> showSearchMenu());
        header.addView(searchBtn, lpWrap(6));

        favHistBtn = smallBtn("收藏/历史");
        favHistBtn.setOnClickListener(v -> showFavHistMenu());
        header.addView(favHistBtn, lpWrap(6));

        configBtn = smallBtn("自定义/配置");
        configBtn.setOnClickListener(v -> showConfigMenu());
        header.addView(configBtn, lpWrap(6));

        panBtn = smallBtn("网盘4K");
        panBtn.setOnClickListener(v -> showPanMenu());
        header.addView(panBtn, lpWrap(6));

        lanBtn = smallBtn("扫码推源");
        lanBtn.setOnClickListener(v -> openLanCompanion());
        header.addView(lanBtn, lpWrap(6));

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

        chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setVisibility(View.GONE);
        chipRow = TvUi.row(this);
        chipRow.setPadding(dp(edge), dp(8), dp(edge), dp(6));
        chipScroll.addView(chipRow, new HorizontalScrollView.LayoutParams(-2, -2));
        root.addView(chipScroll, new LinearLayout.LayoutParams(-1, -2));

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
        stopSearchBtn = smallBtn("停止搜索");
        stopSearchBtn.setVisibility(View.GONE);
        stopSearchBtn.setOnClickListener(v -> {
            searchSeq.incrementAndGet();
            stopSearchBtn.setVisibility(View.GONE);
            setBusy("已停止全站搜索，已找到 " + mergedSearchGroups.size() + " 部影片", false, null);
        });
        stateRow.addView(stopSearchBtn, lpWrap(6));
        retryBtn = smallBtn("重试");
        retryBtn.setVisibility(View.GONE);
        stateRow.addView(retryBtn, lpWrap(6));
        root.addView(stateRow, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));

        grid = new GridView(this);
        grid.setNumColumns(TvUi.posterColumns(this));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(12));
        grid.setVerticalSpacing(dp(14));
        grid.setPadding(dp(edge), dp(4), dp(edge), dp(18));
        TvUi.configureGrid(grid);
        adapter = new VodAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> onItemClick(position));
        grid.setOnItemLongClickListener((parent, view, position, id) -> onItemLongClick(position));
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
        moreBtn.setOnClickListener(v -> loadCategory(activeTid, true));
        footer.addView(moreBtn, lpWrap(0));
        root.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        setContentView(root);
        siteBtn.requestFocus();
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
        stateRow.setVisibility((msg != null && !msg.isEmpty()) || busy || retry != null
            || stopSearchBtn.getVisibility() == View.VISIBLE ? View.VISIBLE : View.GONE);
    }

    private static void rethrowFatal(Throwable err) {
        if (err instanceof OutOfMemoryError) throw (OutOfMemoryError) err;
    }

    private void showEmpty(String title, String note, String btnText, Runnable action) {
        showEmptyActions(title, note,
            action == null ? null : new String[]{ btnText },
            action == null ? null : new Runnable[]{ action });
    }

    private void showEmptyActions(String title, String note, String[] btnTexts, Runnable[] actions) {
        emptyPanel.removeAllViews();
        TextView h = TvUi.heading(this, title, 22);
        h.setGravity(Gravity.CENTER);
        emptyPanel.addView(h, new LinearLayout.LayoutParams(-1, -2));
        TextView n = TvUi.text(this, note, 15, TvUi.MUTED);
        n.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-1, -2);
        nlp.topMargin = dp(8);
        emptyPanel.addView(n, nlp);
        if (btnTexts != null && actions != null && btnTexts.length > 0) {
            HorizontalScrollView actionScroll = new HorizontalScrollView(this);
            actionScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout row = TvUi.row(this);
            row.setGravity(Gravity.CENTER);
            Button firstBtn = null;
            int count = Math.min(btnTexts.length, actions.length);
            for (int i = 0; i < count; i++) {
                final Runnable act = actions[i];
                if (act == null) continue;
                Button b = TvUi.button(this, btnTexts[i]);
                if (i == 0) b.setSelected(true);
                b.setOnClickListener(v -> act.run());
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, dp(42));
                if (firstBtn != null) blp.leftMargin = dp(10);
                row.addView(b, blp);
                if (firstBtn == null) firstBtn = b;
            }
            actionScroll.addView(row, new HorizontalScrollView.LayoutParams(-2, -2));
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
            slp.topMargin = dp(14);
            emptyPanel.addView(actionScroll, slp);
        }
        emptyPanel.setVisibility(View.VISIBLE);
        grid.setVisibility(View.GONE);
    }

    private void loadState(boolean reloadSite, String pushedKeyword) {
        final int ticket = ++generation;
        setBusy("正在读取 TVBox 配置…", true, null);
        worker.execute(() -> {
            try {
                JSONObject st = store.getState();
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    applyState(st, reloadSite);
                    if (pushedKeyword != null && !pushedKeyword.trim().isEmpty()) {
                        startStreamingSearch(pushedKeyword.trim());
                    }
                });
            } catch (Throwable err) {
                rethrowFatal(err);
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    setBusy(TvUi.message(err), false, () -> loadState(true, null));
                });
            }
        });
    }

    private void applyState(JSONObject next, boolean reloadSite) {
        state = next;
        activeSiteKey = next.optString("activeSiteKey", "");
        activeSiteName = "";
        JSONArray sites = next.optJSONArray("sites");
        if (sites != null) {
            for (int i = 0; i < sites.length(); i++) {
                JSONObject s = sites.optJSONObject(i);
                if (s != null && activeSiteKey.equals(s.optString("key"))) {
                    activeSiteName = s.optString("name", activeSiteKey);
                    break;
                }
            }
        }
        String btnLabel = activeSiteName.isEmpty() ? "选择站源" : activeSiteName;
        if (btnLabel.length() > 11) btnLabel = btnLabel.substring(0, 11) + "…";
        siteBtn.setText(btnLabel);

        JSONArray configs = next.optJSONArray("configs");
        if (configs == null || configs.length() == 0) {
            initialBootCheckPending = false;
            TvNativePrefs.finishTvBoxSiteLoad(this);
            classes.clear();
            items.clear();
            adapter.notifyDataSetChanged();
            chipScroll.setVisibility(View.GONE);
            moreBtn.setVisibility(View.GONE);
            setBusy("", false, null);
            summaryView.setText("未配置接口");
            showEmptyActions("尚未配置 TVBox 接口",
                "并非固定接口：可自由输入任意 TVBox 单仓 / 多仓地址（URL）、粘贴 JSON 或手机扫码推源；也可在主页「设置 → TVBox 接口配置」中随时自定义。\n低版本安卓（如 Android 5.0）建议优先使用免 Jar 接口或内置「精选直连仓」。",
                new String[]{ "+ 自定义输入接口地址", "一键导入精选直连仓（免Jar · 兼容安卓5.0+）", "更多预设 / 粘贴 / 扫码" },
                new Runnable[]{ this::promptAddConfigUrl, () -> importPreset("builtin_maccms"), this::showConfigMenu });
            return;
        }
        if (MODE_FAV.equals(viewMode)) {
            showFavorites();
            return;
        }
        if (MODE_HIST.equals(viewMode)) {
            showHistory();
            return;
        }
        if (reloadSite && MODE_BROWSE.equals(viewMode)) {
            if (activeSiteKey.isEmpty()) {
                initialBootCheckPending = false;
                TvNativePrefs.finishTvBoxSiteLoad(this);
                setBusy("", false, null);
                showEmptyActions("当前配置暂无可用站源",
                    "可在「自定义/配置」中输入新接口地址、开启远程 Jar 支持或切换其他配置。",
                    new String[]{ "+ 自定义输入接口地址", "打开配置管理" },
                    new Runnable[]{ this::promptAddConfigUrl, this::showConfigMenu });
            } else if (initialBootCheckPending) {
                initialBootCheckPending = false;
                String activeConfigId = next.optString("activeConfigId", "");
                if (!TvNativePrefs.beginTvBoxSiteLoad(this, activeConfigId, activeSiteKey)) {
                    String badName = activeSiteName.isEmpty() ? activeSiteKey : activeSiteName;
                    summaryView.setText("安全恢复模式");
                    setBusy("上次加载站源「" + badName + "」异常中断，已暂停自动加载", false, null);
                    showEmptyActions("已暂停自动加载「" + badName + "」",
                        "检测到上次打开该站源时发生异常中断（常见于第三方爬虫与低版本安卓系统不兼容）。\n您可以直接输入自定义接口、切换其他站源、清空重置接口，或手动重试当前站源。",
                        new String[]{ "+ 自定义输入接口地址", "切换其他站源", "配置 / 重置接口", "仍然重试加载" },
                        new Runnable[]{ this::promptAddConfigUrl, this::showSitePicker, this::showConfigMenu, () -> loadHome(false) });
                    return;
                }
                loadHome(true);
            } else {
                loadHome(false);
            }
        }
    }

    private void loadHome() {
        loadHome(false);
    }

    private void loadHome(boolean guardAlreadyArmed) {
        if (activeSiteKey.isEmpty()) return;
        viewMode = MODE_BROWSE;
        searchSeq.incrementAndGet();
        stopSearchBtn.setVisibility(View.GONE);
        activeTid = "";
        currentPage = 1;
        pageCount = 1;
        final int ticket = ++generation;
        final String targetSite = activeSiteKey;
        if (!guardAlreadyArmed) {
            String cfgId = state == null ? "" : state.optString("activeConfigId", "");
            TvNativePrefs.finishTvBoxSiteLoad(this);
            TvNativePrefs.beginTvBoxSiteLoad(this, cfgId, targetSite);
        }
        loading = true;
        moreBtn.setVisibility(View.GONE);
        setBusy("正在加载「" + activeSiteName + "」首页…", true, null);
        worker.execute(() -> {
            try {
                JSONObject data = engine.home(targetSite);
                TvNativePrefs.finishTvBoxSiteLoad(TvBoxNativeActivity.this);
                runOnUiThread(() -> {
                    if (!alive(ticket) || !MODE_BROWSE.equals(viewMode) || !targetSite.equals(activeSiteKey)) return;
                    loading = false;
                    classes.clear();
                    JSONArray cls = data.optJSONArray("class");
                    if (cls != null) {
                        for (int i = 0; i < cls.length(); i++) {
                            JSONObject c = cls.optJSONObject(i);
                            if (c != null) classes.add(c);
                        }
                    }
                    rebuildClassChips();
                    items.clear();
                    appendVodList(data.optJSONArray("list"), targetSite, activeSiteName);
                    adapter.notifyDataSetChanged();
                    summaryView.setText(activeSiteName + " · " + items.size() + " 部");
                    setBusy("", false, null);
                    if (items.isEmpty() && !classes.isEmpty()) {
                        String firstTid = classes.get(0).optString("type_id", "");
                        if (!firstTid.isEmpty()) {
                            activeTid = firstTid;
                            rebuildClassChips();
                            loadCategory(firstTid, false);
                            return;
                        }
                    }
                    if (items.isEmpty()) {
                        showEmptyActions("该站源首页暂无片单",
                            "可切换上方分类、换用其他站源、输入自定义接口或使用「一键测速去失效」。",
                            new String[]{ "切换站源", "+ 自定义 / 切换接口" },
                            new Runnable[]{ this::showSitePicker, this::showConfigMenu });
                    } else {
                        emptyPanel.setVisibility(View.GONE);
                        grid.setVisibility(View.VISIBLE);
                        grid.setSelection(0);
                    }
                });
            } catch (Throwable err) {
                rethrowFatal(err);
                TvNativePrefs.finishTvBoxSiteLoad(TvBoxNativeActivity.this);
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    loading = false;
                    String msg = TvUi.message(err);
                    setBusy(msg, false, this::loadHome);
                    if (items.isEmpty()) {
                        showEmptyActions("站源加载失败", msg,
                            new String[]{ "切换其他站源", "+ 自定义 / 切换接口", "重试当前站源" },
                            new Runnable[]{ this::showSitePicker, this::showConfigMenu, this::loadHome });
                    }
                });
            }
        });
    }

    private void rebuildClassChips() {
        chipRow.removeAllViews();
        if (!MODE_BROWSE.equals(viewMode) || classes.isEmpty()) {
            chipScroll.setVisibility(View.GONE);
            return;
        }
        Button homeChip = chipBtn("首页推荐", activeTid.isEmpty());
        homeChip.setOnClickListener(v -> {
            if (activeTid.isEmpty()) return;
            loadHome();
        });
        chipRow.addView(homeChip, new LinearLayout.LayoutParams(-2, dp(34)));

        for (JSONObject c : classes) {
            String tid = c.optString("type_id", "");
            String tname = c.optString("type_name", tid);
            if (tid.isEmpty()) continue;
            Button chip = chipBtn(tname, tid.equals(activeTid));
            chip.setOnClickListener(v -> {
                activeTid = tid;
                rebuildClassChips();
                loadCategory(tid, false);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(34));
            lp.leftMargin = dp(6);
            chipRow.addView(chip, lp);
        }
        chipScroll.setVisibility(View.VISIBLE);
    }

    private Button chipBtn(String text, boolean selected) {
        Button b = TvUi.button(this, text);
        b.setTextSize(13);
        b.setMinHeight(dp(34));
        b.setMinimumHeight(dp(34));
        b.setPadding(dp(10), dp(3), dp(10), dp(3));
        b.setSelected(selected);
        return b;
    }

    private void loadCategory(String tid, boolean append) {
        if (activeSiteKey.isEmpty() || tid == null || tid.isEmpty()) return;
        if (append && (loading || currentPage >= pageCount)) return;
        final int ticket = ++generation;
        final String targetSite = activeSiteKey;
        final int nextPage = append ? currentPage + 1 : 1;
        loading = true;
        moreBtn.setEnabled(false);
        moreBtn.setText(append ? "加载中…" : "加载更多");
        setBusy(append ? "正在加载第 " + nextPage + " 页…" : "正在加载分类片单…", true, null);
        worker.execute(() -> {
            try {
                JSONObject data = engine.category(targetSite, tid, String.valueOf(nextPage), null);
                runOnUiThread(() -> {
                    if (!alive(ticket) || !MODE_BROWSE.equals(viewMode) || !targetSite.equals(activeSiteKey)) return;
                    loading = false;
                    moreBtn.setEnabled(true);
                    moreBtn.setText("加载更多");
                    if (!append) items.clear();
                    int added = appendVodList(data.optJSONArray("list"), targetSite, activeSiteName);
                    currentPage = nextPage;
                    int pc = data.optInt("pagecount", 0);
                    pageCount = pc > 0 ? pc : (added >= 10 ? nextPage + 1 : nextPage);
                    moreBtn.setVisibility(currentPage < pageCount ? View.VISIBLE : View.GONE);
                    adapter.notifyDataSetChanged();
                    summaryView.setText("第 " + currentPage + " 页 · " + items.size() + " 部");
                    setBusy("", false, null);
                    if (items.isEmpty()) {
                        showEmpty("该分类暂无内容", "可尝试其他分类或切换站源。", "重试", () -> loadCategory(tid, false));
                    } else {
                        emptyPanel.setVisibility(View.GONE);
                        grid.setVisibility(View.VISIBLE);
                    }
                });
            } catch (Throwable err) {
                rethrowFatal(err);
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    loading = false;
                    moreBtn.setEnabled(true);
                    moreBtn.setText("加载更多");
                    setBusy(TvUi.message(err), false, () -> loadCategory(tid, append));
                });
            }
        });
    }

    private int appendVodList(JSONArray list, String siteKey, String siteName) {
        if (list == null) return 0;
        Set<String> seen = new HashSet<>();
        for (JSONObject old : items) seen.add(old.optString("siteKey") + "::" + old.optString("vod_id"));
        int added = 0;
        for (int i = 0; i < list.length(); i++) {
            JSONObject raw = list.optJSONObject(i);
            if (raw == null) continue;
            String vid = raw.optString("vod_id", "");
            String vname = raw.optString("vod_name", "");
            if (vid.isEmpty() || vname.isEmpty()) continue;
            String sk = raw.optString("siteKey", siteKey);
            if (!seen.add(sk + "::" + vid)) continue;
            try {
                JSONObject card = new JSONObject()
                    .put("siteKey", sk)
                    .put("siteName", raw.optString("siteName", siteName))
                    .put("vod_id", vid)
                    .put("title", vname)
                    .put("coverUrl", raw.optString("vod_pic", raw.optString("vod_pic_raw", "")))
                    .put("episodeLabel", raw.optString("vod_remarks", ""))
                    .put("vod_remarks", raw.optString("vod_remarks", ""));
                items.add(card);
                added++;
            } catch (JSONException ignored) {}
        }
        return added;
    }

    // ---- Streaming Cross-Site Search with Same-Title Merging ----

    private void showSearchMenu() {
        List<String> history = TvNativePrefs.tvBoxSearchHistory(this);
        if (history.isEmpty()) {
            promptSearch();
            return;
        }
        List<String> options = new ArrayList<>();
        options.add("🔍 输入新关键词全站搜索");
        for (String kw : history) options.add("历史：" + kw);
        options.add("清空 TVBox 搜索历史");
        new AlertDialog.Builder(this).setTitle("TVBox 流式全站搜索（自动同名合并）")
            .setItems(options.toArray(new String[0]), (d, which) -> {
                if (which == 0) promptSearch();
                else if (which == options.size() - 1) {
                    TvNativePrefs.clearTvBoxSearchHistory(this);
                    Toast.makeText(this, "已清空搜索历史", Toast.LENGTH_SHORT).show();
                } else {
                    startStreamingSearch(history.get(which - 1));
                }
            }).setNegativeButton("取消", null).show();
    }

    private void promptSearch() {
        TvUi.promptInput(this, "TVBox 全站流式搜索", "输入片名/演员，自动并发检索多个站源并合并同名影片",
            lastSearchKeyword, "开始搜索", InputType.TYPE_CLASS_TEXT, kw -> {
                if (!kw.isEmpty()) startStreamingSearch(kw);
            });
    }

    private void startStreamingSearch(String keyword) {
        if (state == null || state.optJSONArray("configs") == null || state.optJSONArray("configs").length() == 0) {
            Toast.makeText(this, "请先导入 TVBox 订阅仓", Toast.LENGTH_SHORT).show();
            showConfigMenu();
            return;
        }
        TvNativePrefs.pushTvBoxSearchHistory(this, keyword);
        lastSearchKeyword = keyword;
        generation++;
        final int seq = searchSeq.incrementAndGet();
        viewMode = MODE_SEARCH;
        mergedSearchGroups.clear();
        mergedByTitle.clear();
        items.clear();
        adapter.notifyDataSetChanged();

        headingView.setText("搜：" + keyword);
        chipScroll.setVisibility(View.GONE);
        moreBtn.setVisibility(View.GONE);
        emptyPanel.setVisibility(View.GONE);
        grid.setVisibility(View.VISIBLE);
        stopSearchBtn.setVisibility(View.VISIBLE);
        setBusy("正在全站流式搜索「" + keyword + "」…", true, null);

        Thread t = new Thread(() -> {
            try {
                JSONObject summary = engine.searchAllStream(
                    keyword,
                    null,
                    () -> destroyed || searchSeq.get() != seq,
                    (siteStat, siteItems, doneCount, totalCount) -> main.post(() -> {
                        if (destroyed || searchSeq.get() != seq || !MODE_SEARCH.equals(viewMode)) return;
                        mergeSearchItems(siteItems);
                        rebuildSearchCards();
                        setBusy("全站搜索中（" + doneCount + "/" + totalCount + " 站完成，命中 "
                            + mergedSearchGroups.size() + " 部影片）…", true, null);
                    })
                );
                main.post(() -> {
                    if (destroyed || searchSeq.get() != seq || !MODE_SEARCH.equals(viewMode)) return;
                    stopSearchBtn.setVisibility(View.GONE);
                    setBusy("全站搜索完成：共合并 " + mergedSearchGroups.size() + " 部影片（"
                        + summary.optInt("doneCount") + "/" + summary.optInt("totalCount") + " 站）", false, null);
                    if (mergedSearchGroups.isEmpty()) {
                        showEmpty("未搜索到「" + keyword + "」", "可换简短关键词、开启远程 Jar 或切换其他配置仓。", "重新搜索", this::promptSearch);
                    }
                });
            } catch (Throwable err) {
                rethrowFatal(err);
                main.post(() -> {
                    if (destroyed || searchSeq.get() != seq) return;
                    stopSearchBtn.setVisibility(View.GONE);
                    setBusy(TvUi.message(err), false, () -> startStreamingSearch(keyword));
                });
            }
        }, "tv-tvbox-search-stream");
        t.setDaemon(true);
        t.start();
    }

    private void mergeSearchItems(JSONArray siteItems) {
        if (siteItems == null) return;
        for (int i = 0; i < siteItems.length(); i++) {
            JSONObject row = siteItems.optJSONObject(i);
            if (row == null) continue;
            String title = row.optString("vod_name", "").trim();
            String vid = row.optString("vod_id", "").trim();
            String sk = row.optString("siteKey", "").trim();
            if (title.isEmpty() || vid.isEmpty() || sk.isEmpty()) continue;
            String norm = normalizeMergeTitle(title);
            MergedGroup group = mergedByTitle.get(norm);
            if (group == null) {
                group = new MergedGroup(norm, title, row.optString("vod_pic", ""), row.optString("vod_remarks", ""));
                mergedByTitle.put(norm, group);
                mergedSearchGroups.add(group);
            }
            if (group.seenSiteVod.add(sk + "::" + vid)) {
                group.entries.add(row);
                if (group.coverUrl.isEmpty()) group.coverUrl = row.optString("vod_pic", "");
                if (group.remarks.isEmpty()) group.remarks = row.optString("vod_remarks", "");
            }
        }
    }

    private void rebuildSearchCards() {
        items.clear();
        for (int i = 0; i < mergedSearchGroups.size(); i++) {
            MergedGroup g = mergedSearchGroups.get(i);
            try {
                int count = g.entries.size();
                JSONObject first = g.entries.get(0);
                String badge = count > 1 ? (count + " 个站源") : first.optString("siteName", first.optString("siteKey", ""));
                JSONObject card = new JSONObject()
                    .put("title", g.displayTitle)
                    .put("coverUrl", g.coverUrl)
                    .put("episodeLabel", g.remarks.isEmpty() ? first.optString("siteName", "") : g.remarks)
                    .put("trendBadge", badge)
                    .put("trendTone", count > 1 ? "new" : "score")
                    .put("_mergeIndex", i);
                items.add(card);
            } catch (JSONException ignored) {}
        }
        adapter.notifyDataSetChanged();
        summaryView.setText(items.size() + " 部");
    }

    private static String normalizeMergeTitle(String title) {
        return title.toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Punct}《》【】（）()·・—\\-]+", "");
    }

    // ---- Site Picker & Health Probing ----

    private void showSitePicker() {
        if (state == null) return;
        JSONArray sites = state.optJSONArray("sites");
        if (sites == null || sites.length() == 0) {
            showConfigMenu();
            return;
        }
        boolean onlyOk = TvNativePrefs.tvBoxOnlyAvailable(this);
        JSONObject health = state.optJSONObject("siteHealthSummary");
        boolean hasProbed = health != null && health.optBoolean("probed", false);

        List<String> labels = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        labels.add("⚡ 一键测速去失效（自动按延迟排序）");
        labels.add(onlyOk ? "👁 当前：仅看可用站（点击显示全部）" : "👁 筛选：仅看已测可用站");

        for (int i = 0; i < sites.length(); i++) {
            JSONObject s = sites.optJSONObject(i);
            if (s == null) continue;
            String key = s.optString("key", "");
            String name = s.optString("name", key);
            String kind = s.optString("engineKind", "");
            String hs = s.optString("healthStatus", "");
            int lat = s.optInt("latencyMs", -1);
            if (onlyOk && hasProbed && !"ok".equals(hs)) continue;
            String mark = key.equals(activeSiteKey) ? "✓ " : "";
            String tag = "ok".equals(hs) ? (lat > 0 ? " [" + lat + "ms]" : " [可用]")
                : "dead".equals(hs) ? " [失效]"
                : "need_jar".equals(hs) ? " [需Jar]"
                : "jar".equals(kind) ? " [Jar]" : "";
            labels.add(mark + name + tag);
            keys.add(key);
        }

        new AlertDialog.Builder(this).setTitle("选择 TVBox 站源（共 " + sites.length() + " 站）")
            .setItems(labels.toArray(new String[0]), (d, which) -> {
                if (which == 0) {
                    runProbeSites();
                } else if (which == 1) {
                    TvNativePrefs.setTvBoxOnlyAvailable(this, !onlyOk);
                    showSitePicker();
                } else {
                    int idx = which - 2;
                    if (idx >= 0 && idx < keys.size()) {
                        String picked = keys.get(idx);
                        runStoreOp("正在切换站源…", true, () -> store.selectSite(picked));
                    }
                }
            }).setNegativeButton("关闭", null).show();
    }

    private void runProbeSites() {
        final int ticket = ++generation;
        setBusy("正在 6 路并发探活站源（跳过失效站并按延迟排序）…", true, null);
        worker.execute(() -> {
            try {
                JSONObject res = engine.probeActiveSites();
                JSONObject nextState = res.optJSONObject("state");
                String msg = "测速完成：可用 " + res.optInt("okCount") + " 站，失效 " + res.optInt("deadCount") + " 站"
                    + (res.optInt("needJarCount") > 0 ? "，需开 Jar " + res.optInt("needJarCount") + " 站" : "");
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                    if (nextState != null) applyState(nextState, true);
                    else setBusy(msg, false, null);
                });
            } catch (Throwable err) {
                rethrowFatal(err);
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    setBusy("", false, null);
                    TvUi.error(this, TvUi.message(err), null);
                });
            }
        });
    }

    // ---- Favorites & History (Isolated) ----

    private void showFavHistMenu() {
        new AlertDialog.Builder(this).setTitle("TVBox 收藏与观看历史（独立隔离）")
            .setItems(new String[]{ "我的 TVBox 收藏", "TVBox 观看历史", "返回站源浏览", "清空 TVBox 历史" }, (d, which) -> {
                if (which == 0) showFavorites();
                else if (which == 1) showHistory();
                else if (which == 2) { viewMode = MODE_BROWSE; headingView.setText("TVBox"); loadHome(); }
                else if (which == 3) {
                    new AlertDialog.Builder(this).setTitle("清空 TVBox 观看历史？")
                        .setMessage("仅清除 TVBox 观看历史，不影响红果短剧与 IPTV。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("清空", (cd, cw) -> runStoreOp("正在清空历史…", false, () -> store.clearHistory())).show();
                }
            }).setNegativeButton("取消", null).show();
    }

    private void showFavorites() {
        viewMode = MODE_FAV;
        headingView.setText("TVBox 收藏");
        chipScroll.setVisibility(View.GONE);
        moreBtn.setVisibility(View.GONE);
        items.clear();
        JSONArray favs = state == null ? null : state.optJSONArray("favorites");
        if (favs != null) {
            for (int i = 0; i < favs.length(); i++) {
                JSONObject f = favs.optJSONObject(i);
                if (f == null) continue;
                try {
                    items.add(new JSONObject()
                        .put("siteKey", f.optString("siteKey", ""))
                        .put("siteName", f.optString("siteName", ""))
                        .put("vod_id", f.optString("vodId", ""))
                        .put("title", f.optString("vodName", "影片"))
                        .put("coverUrl", f.optString("vodPic", ""))
                        .put("episodeLabel", f.optString("vodRemarks", f.optString("siteName", "")))
                        .put("trendBadge", f.optString("siteName", ""))
                        .put("trendTone", "score"));
                } catch (JSONException ignored) {}
            }
        }
        adapter.notifyDataSetChanged();
        summaryView.setText(items.size() + " 部收藏");
        setBusy("", false, null);
        if (items.isEmpty()) showEmpty("暂无 TVBox 收藏", "在影片详情页点击「收藏」即可加入。", "返回浏览", () -> { viewMode = MODE_BROWSE; headingView.setText("TVBox"); loadHome(); });
        else { emptyPanel.setVisibility(View.GONE); grid.setVisibility(View.VISIBLE); }
    }

    private void showHistory() {
        viewMode = MODE_HIST;
        headingView.setText("TVBox 历史");
        chipScroll.setVisibility(View.GONE);
        moreBtn.setVisibility(View.GONE);
        items.clear();
        JSONArray hist = state == null ? null : state.optJSONArray("history");
        if (hist != null) {
            for (int i = 0; i < hist.length(); i++) {
                JSONObject h = hist.optJSONObject(i);
                if (h == null) continue;
                try {
                    String epName = h.optString("epName", "第" + (h.optInt("epIndex", 0) + 1) + "集");
                    items.add(new JSONObject()
                        .put("_histId", h.optString("id", ""))
                        .put("siteKey", h.optString("siteKey", ""))
                        .put("siteName", h.optString("siteName", ""))
                        .put("vod_id", h.optString("vodId", ""))
                        .put("title", h.optString("vodName", "影片"))
                        .put("coverUrl", h.optString("vodPic", ""))
                        .put("historyLabel", epName + " · " + formatTime(h.optLong("positionMs", 0L)))
                        .put("trendBadge", h.optString("siteName", ""))
                        .put("trendTone", "score"));
                } catch (JSONException ignored) {}
            }
        }
        adapter.notifyDataSetChanged();
        summaryView.setText(items.size() + " 条历史");
        setBusy(items.isEmpty() ? "" : "长按可删除单条历史", false, null);
        if (items.isEmpty()) showEmpty("暂无 TVBox 观看历史", "播放任意 TVBox 影片后自动保存在此。", "返回浏览", () -> { viewMode = MODE_BROWSE; headingView.setText("TVBox"); loadHome(); });
        else { emptyPanel.setVisibility(View.GONE); grid.setVisibility(View.VISIBLE); }
    }

    // ---- Configs / Presets / Multi-Repo / Jar / Danmaku / Sync Lives ----

    private void promptAddConfigUrl() {
        TvUi.promptInput(this, "自定义 TVBox 接口地址", "支持任意单仓/多仓/加密配置/中文域名 URL", "", "导入并启用",
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, url -> {
                if (!url.isEmpty()) runStoreOp("正在拉取并解析自定义 TVBox 接口…", true, () -> {
                    engine.resetRuntimes();
                    TvNativePrefs.finishTvBoxSiteLoad(this);
                    return store.addConfigUrl("", url);
                });
            });
    }

    private void promptAddConfigJson() {
        TvUi.promptInput(this, "粘贴自定义 TVBox JSON 配置", "粘贴 JSON 或带注释 TVBox 配置", "", "导入并启用",
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, json -> {
                if (!json.isEmpty()) runStoreOp("正在解析配置内容…", true, () -> {
                    engine.resetRuntimes();
                    TvNativePrefs.finishTvBoxSiteLoad(this);
                    return store.addConfigText("自定义 JSON", json, "text");
                });
            });
    }

    private void confirmResetAllConfigs() {
        new AlertDialog.Builder(this).setTitle("清空全部 TVBox 接口与缓存？")
            .setMessage("将移除所有已导入的 TVBox 接口配置、关闭远程 Jar 并清理爬虫缓存（TVBox 收藏、观看历史与红果数据保留）。")
            .setNegativeButton("取消", null)
            .setPositiveButton("确认重置", (cd, cw) -> runStoreOp("正在清空全部 TVBox 接口与缓存…", true, () -> {
                engine.resetRuntimes();
                TvNativePrefs.finishTvBoxSiteLoad(this);
                return store.resetConfigs();
            })).show();
    }

    private void showConfigMenu() {
        boolean allowJar = state != null && state.optBoolean("allowJar", false);
        JSONArray repos = state == null ? null : state.optJSONArray("repos");
        JSONArray lives = state == null ? null : state.optJSONArray("lives");
        List<String> menu = new ArrayList<>();
        menu.add("+ 自定义输入 TVBox 接口地址（单仓 / 多仓 URL）");
        menu.add("+ 粘贴自定义 TVBox JSON 配置内容");
        menu.add("⭐ 一键导入热门实测预设仓（含免 Jar 兼容安卓 5.0+）");
        menu.add("📂 切换 / 刷新 / 删除已导入接口");
        if (repos != null && repos.length() > 1) {
            menu.add("🔀 切换多仓子线路（当前：" + state.optString("activeRepoName", "默认") + "）");
        }
        menu.add("🛡️ 允许加载远程 .jar 爬虫（当前：" + (allowJar ? "已开启" : "已关闭") + "，安卓 5.0 建议关闭）");
        if (lives != null && lives.length() > 0) {
            menu.add("📺 同步当前配置内置直播源到 IPTV（" + lives.length() + " 组）");
        }
        menu.add("💬 配置自定义弹幕 API 模板");
        menu.add("🔧 自定义拉取 User-Agent");
        menu.add("🧹 清除爬虫与代理缓存");
        menu.add("🚨 清空全部 TVBox 接口与缓存（异常恢复）");

        new AlertDialog.Builder(this).setTitle("TVBox 接口自定义与高级设置")
            .setItems(menu.toArray(new String[0]), (d, which) -> {
                String picked = menu.get(which);
                if (picked.contains("接口地址")) promptAddConfigUrl();
                else if (picked.contains("粘贴")) promptAddConfigJson();
                else if (picked.startsWith("⭐")) showPresetsDialog();
                else if (picked.startsWith("📂")) showSavedConfigsDialog();
                else if (picked.startsWith("🔀")) showMultiRepoPicker(repos);
                else if (picked.startsWith("🛡️")) toggleAllowJar(allowJar);
                else if (picked.startsWith("📺")) syncLivesToIptv();
                else if (picked.startsWith("💬")) promptDanmakuApi();
                else if (picked.startsWith("🔧")) promptConfigUa();
                else if (picked.startsWith("🧹")) {
                    runStoreOp("正在清除 TVBox 缓存…", false, () -> {
                        engine.resetRuntimes();
                        return store.clearCaches();
                    });
                } else if (picked.startsWith("🚨")) {
                    confirmResetAllConfigs();
                }
            }).setNegativeButton("关闭", null).show();
    }

    private void showPresetsDialog() {
        String[] labels = new String[TvBoxPresets.ALL.length];
        for (int i = 0; i < TvBoxPresets.ALL.length; i++) {
            TvBoxPresets.Preset p = TvBoxPresets.ALL[i];
            labels[i] = p.name + " [" + p.tag + "]\n" + p.desc;
        }
        new AlertDialog.Builder(this).setTitle("热门实测 TVBox 预设一键导入")
            .setItems(labels, (d, which) -> importPreset(TvBoxPresets.ALL[which].id))
            .setNegativeButton("取消", null).show();
    }

    private void importPreset(String presetId) {
        TvBoxPresets.Preset p = TvBoxPresets.find(presetId);
        String label = p == null ? presetId : p.name;
        runStoreOp("正在导入「" + label + "」…", true, () -> {
            engine.resetRuntimes();
            return store.addPreset(presetId);
        });
    }

    private void showSavedConfigsDialog() {
        JSONArray configs = state == null ? null : state.optJSONArray("configs");
        if (configs == null || configs.length() == 0) {
            Toast.makeText(this, "尚未导入任何配置", Toast.LENGTH_SHORT).show();
            return;
        }
        String activeId = state.optString("activeConfigId", "");
        String[] labels = new String[configs.length()];
        for (int i = 0; i < configs.length(); i++) {
            JSONObject c = configs.optJSONObject(i);
            String id = c.optString("id", "");
            labels[i] = (id.equals(activeId) ? "✓ " : "") + c.optString("name", "配置") + "（" + c.optInt("siteCount", 0) + " 站）";
        }
        new AlertDialog.Builder(this).setTitle("已导入配置仓")
            .setItems(labels, (d, which) -> {
                JSONObject c = configs.optJSONObject(which);
                if (c == null) return;
                String id = c.optString("id", "");
                new AlertDialog.Builder(this).setTitle(c.optString("name", "配置"))
                    .setItems(new String[]{ "切换到此配置", "刷新此配置", "删除此配置" }, (ad, aw) -> {
                        if (aw == 0) runStoreOp("正在切换配置…", true, () -> { engine.resetRuntimes(); return store.selectConfig(id); });
                        else if (aw == 1) runStoreOp("正在刷新配置…", true, () -> { engine.resetRuntimes(); return store.refreshConfig(id); });
                        else if (aw == 2) runStoreOp("正在删除配置…", true, () -> { engine.resetRuntimes(); return store.removeConfig(id); });
                    }).setNegativeButton("取消", null).show();
            }).setNegativeButton("关闭", null).show();
    }

    private void showMultiRepoPicker(JSONArray repos) {
        if (repos == null || repos.length() == 0) return;
        String activeUrl = state.optString("activeRepoUrl", "");
        String cfgId = state.optString("activeConfigId", "");
        String[] labels = new String[repos.length()];
        for (int i = 0; i < repos.length(); i++) {
            JSONObject r = repos.optJSONObject(i);
            String u = r.optString("url", "");
            labels[i] = (u.equals(activeUrl) ? "✓ " : "") + r.optString("name", "子仓 " + (i + 1));
        }
        new AlertDialog.Builder(this).setTitle("切换多仓子线路")
            .setItems(labels, (d, which) -> {
                JSONObject r = repos.optJSONObject(which);
                if (r == null) return;
                String u = r.optString("url", "");
                runStoreOp("正在切换子仓「" + r.optString("name", "") + "」…", true, () -> {
                    engine.resetRuntimes();
                    return store.switchRepo(cfgId, u);
                });
            }).setNegativeButton("取消", null).show();
    }

    private void toggleAllowJar(boolean current) {
        if (!current) {
            new AlertDialog.Builder(this).setTitle("开启远程 .jar 爬虫支持？")
                .setMessage("开启后可加载饭太硬/潇洒/摸鱼儿等社区仓的 4K 网盘与自定义爬虫 JAR。\n安全提示：远程 JAR 为第三方代码，请仅在信任的订阅源上开启。")
                .setNegativeButton("取消", null)
                .setPositiveButton("确认开启", (d, w) -> runStoreOp("正在开启远程 Jar 支持…", true, () -> {
                    engine.resetRuntimes();
                    return store.setAllowJar(true);
                })).show();
        } else {
            runStoreOp("正在关闭远程 Jar 支持…", true, () -> {
                engine.resetRuntimes();
                return store.setAllowJar(false);
            });
        }
    }

    private void syncLivesToIptv() {
        final int ticket = ++generation;
        setBusy("正在同步内置直播源到 IPTV…", true, null);
        worker.execute(() -> {
            try {
                JSONObject res = store.syncLivesToIptv(this);
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    setBusy("", false, null);
                    Toast.makeText(this, "已同步 " + res.optInt("synced", 0) + " 组直播源到「直播」页面", Toast.LENGTH_LONG).show();
                });
            } catch (Throwable err) {
                rethrowFatal(err);
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    setBusy("", false, null);
                    TvUi.error(this, TvUi.message(err), null);
                });
            }
        });
    }

    private void promptDanmakuApi() {
        String cur = state == null ? "" : state.optString("danmakuApi", "");
        TvUi.promptInput(this, "TVBox 弹幕 API 模板", "支持 {title} / {ep} / {url} 占位符（留空关闭自定义）", cur, "保存",
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
            val -> runStoreOp("正在保存弹幕接口…", false, () -> store.setDanmakuApi(val)));
    }

    private void promptConfigUa() {
        String cur = state == null ? TvBoxHttp.CONFIG_UA : state.optString("configUa", TvBoxHttp.CONFIG_UA);
        TvUi.promptInput(this, "TVBox 配置拉取 User-Agent", "如 okhttp/3.15（部分社区仓校验 UA）", cur, "保存",
            InputType.TYPE_CLASS_TEXT,
            val -> runStoreOp("正在保存 UA…", false, () -> store.setConfigUserAgent(val)));
    }

    // ---- 5 Cloud-Drive Official QR Logins ----

    private void showPanMenu() {
        JSONObject pan = state == null ? null : state.optJSONObject("pan");
        String[][] providers = {
            { "quark", "夸克网盘", "quark" },
            { "uc", "UC 网盘", "uc" },
            { "ali", "阿里云盘", "ali" },
            { "p115", "115 网盘", "p115" },
            { "baidu", "百度网盘", "baidu" }
        };
        String[] labels = new String[providers.length + 1];
        for (int i = 0; i < providers.length; i++) {
            boolean has = pan != null && pan.optJSONObject(providers[i][2]) != null
                && pan.optJSONObject(providers[i][2]).optBoolean("configured", false);
            labels[i] = providers[i][1] + (has ? "（已认证 ✓ · 点击更新/重扫）" : "（未配置 · 官方扫码认证）");
        }
        labels[providers.length] = "📱 手机局域网扫码推送网盘 Cookie / Token";
        new AlertDialog.Builder(this).setTitle("五大网盘 4K 凭证认证（Keystore 加密保存）")
            .setItems(labels, (d, which) -> {
                if (which == providers.length) {
                    openLanCompanion();
                    return;
                }
                String key = providers[which][0];
                String name = providers[which][1];
                new AlertDialog.Builder(this).setTitle(name)
                    .setItems(new String[]{ "大屏官方二维码扫码认证（推荐）", "手动输入 Cookie / Token", "清除该网盘凭证" }, (ad, aw) -> {
                        if (aw == 0) {
                            Intent intent = new Intent(this, TvBoxPanLoginActivity.class);
                            intent.putExtra(TvBoxPanLoginActivity.EXTRA_PROVIDER, key);
                            TvPlay.launch(this, intent);
                        } else if (aw == 1) {
                            TvUi.promptInput(this, "输入 " + name + " Cookie / Token", "粘贴凭证", "", "加密保存",
                                InputType.TYPE_CLASS_TEXT, val -> {
                                    if (!val.isEmpty()) runStoreOp("正在加密保存凭证…", false, () -> {
                                        engine.resetRuntimes();
                                        return store.savePanCredentials(new JSONObject().put(key, val));
                                    });
                                });
                        } else if (aw == 2) {
                            runStoreOp("正在清除凭证…", false, () -> {
                                engine.resetRuntimes();
                                return store.savePanCredentials(new JSONObject().put(key, ""));
                            });
                        }
                    }).setNegativeButton("取消", null).show();
            }).setNegativeButton("关闭", null).show();
    }

    private void openLanCompanion() {
        TvSyncHelper.showLanCompanionDialog(this);
    }

    // ---- Grid Click & Same-Title Multi-Source Dialog ----

    private void onItemClick(int position) {
        if (position < 0 || position >= items.size()) return;
        JSONObject row = items.get(position);
        if (MODE_SEARCH.equals(viewMode)) {
            int idx = row.optInt("_mergeIndex", -1);
            if (idx < 0 || idx >= mergedSearchGroups.size()) return;
            MergedGroup group = mergedSearchGroups.get(idx);
            if (group.entries.size() == 1) {
                openDetail(group.entries.get(0));
            } else {
                String[] opts = new String[group.entries.size()];
                for (int i = 0; i < group.entries.size(); i++) {
                    JSONObject e = group.entries.get(i);
                    String rm = e.optString("vod_remarks", "");
                    opts[i] = e.optString("siteName", e.optString("siteKey", "站源"))
                        + (rm.isEmpty() ? "" : " · " + rm);
                }
                new AlertDialog.Builder(this).setTitle(group.displayTitle + "（选择站源）")
                    .setItems(opts, (d, which) -> openDetail(group.entries.get(which)))
                    .setNegativeButton("取消", null).show();
            }
            return;
        }
        openDetail(row);
    }

    private boolean onItemLongClick(int position) {
        if (!MODE_HIST.equals(viewMode) || position < 0 || position >= items.size()) return false;
        String histId = items.get(position).optString("_histId", "");
        if (histId.isEmpty()) return false;
        new AlertDialog.Builder(this).setTitle("删除该条 TVBox 历史？")
            .setMessage(items.get(position).optString("title", ""))
            .setNegativeButton("取消", null)
            .setPositiveButton("删除", (d, w) -> runStoreOp("正在删除历史…", false, () -> store.removeHistory(histId))).show();
        return true;
    }

    private void openDetail(JSONObject item) {
        if (item == null) return;
        String sk = item.optString("siteKey", activeSiteKey);
        String sname = item.optString("siteName", activeSiteName);
        String vid = item.optString("vod_id", item.optString("vodId", ""));
        if (sk.isEmpty() || vid.isEmpty()) return;
        Intent intent = new Intent(this, TvBoxDetailActivity.class)
            .putExtra("siteKey", sk)
            .putExtra("siteName", sname)
            .putExtra("vodId", vid)
            .putExtra("vodName", item.optString("vod_name", item.optString("title", "")))
            .putExtra("vodPic", item.optString("vod_pic", item.optString("coverUrl", "")))
            .putExtra("vodRemarks", item.optString("vod_remarks", item.optString("episodeLabel", "")));
        TvPlay.launch(this, intent);
    }

    private interface StoreOp {
        JSONObject run() throws Exception;
    }

    private void runStoreOp(String busyMsg, boolean reloadSiteAfter, StoreOp op) {
        final int ticket = ++generation;
        setBusy(busyMsg, true, null);
        worker.execute(() -> {
            try {
                JSONObject updated = op.run();
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    if (updated != null && updated.has("configs")) {
                        applyState(updated, reloadSiteAfter);
                    } else {
                        loadState(reloadSiteAfter, null);
                    }
                });
            } catch (Throwable err) {
                rethrowFatal(err);
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    setBusy("", false, null);
                    TvUi.error(this, TvUi.message(err), null);
                });
            }
        });
    }

    private static String formatTime(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        return String.format(Locale.ROOT, "%d:%02d", sec / 60L, sec % 60L);
    }

    private final class VodAdapter extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int p) { return items.get(p); }
        @Override public long getItemId(int p) { return p; }
        @Override public View getView(int position, View convert, ViewGroup parent) {
            return TvUi.seriesCard(TvBoxNativeActivity.this, items.get(position), convert);
        }
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            showConfigMenu();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override public void onBackPressed() {
        if (!MODE_BROWSE.equals(viewMode)) {
            searchSeq.incrementAndGet();
            stopSearchBtn.setVisibility(View.GONE);
            viewMode = MODE_BROWSE;
            headingView.setText("TVBox");
            if (!activeSiteKey.isEmpty()) loadHome();
            else loadState(true, null);
            return;
        }
        super.onBackPressed();
    }

    @Override protected void onResume() {
        super.onResume();
        TvBoxHook.onActivityResumed(this);
        TvBoxHook.setNativeObserver(externalObserver);
        if (state != null) loadState(false, null);
    }

    @Override protected void onPause() {
        TvBoxHook.clearNativeObserver(externalObserver);
        TvBoxHook.onActivityPaused(this);
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        generation++;
        searchSeq.incrementAndGet();
        TvNativePrefs.finishTvBoxSiteLoad(this);
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        super.onDestroy();
    }
}
