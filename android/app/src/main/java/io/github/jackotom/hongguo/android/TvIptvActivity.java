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
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Full-featured native Android TV IPTV screen aligned with WebView IptvPage.
 *  Reuses IptvStore, IptvAutoEngine, IptvEpgEngine, and IptvPlayerActivity (Media3). */
public class TvIptvActivity extends Activity {
    private static final String GROUP_ALL = "__all__";
    private static final String GROUP_FAV = "__fav__";
    private static final String GROUP_RECENT = "__recent__";
    private static final int[] BADGE_COLORS = {
        0xffc43d4b, 0xff2b6cb0, 0xff2f855a, 0xffb7791f, 0xff6b46c1, 0xff2c7a7b, 0xffc05621
    };

    private final ExecutorService worker = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "tv-iptv-ui");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService epgWorker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tv-iptv-epg");
        t.setDaemon(true);
        return t;
    });
    private final Handler main = new Handler(Looper.getMainLooper());

    private IptvStore store;
    private JSONObject state;
    private String activeSourceId = "";
    private String activeGroup = GROUP_ALL;
    private String searchQuery = "";
    private boolean manageMode;
    private boolean autoPlayedOnce;
    private boolean destroyed;
    private int generation;
    private int epgGeneration;

    private final List<JSONObject> visibleChannels = new ArrayList<>();
    private final Set<String> favoriteNames = new HashSet<>();
    private final Map<String, JSONObject> epgMap = new HashMap<>();

    private Button sourceBtn, provinceBtn, autoBtn, searchBtn, manageBtn, moreBtn, continueBtn, cancelAutoBtn;
    private TextView statusView, summaryView;
    private ProgressBar busyBar;
    private LinearLayout stateRow, groupRow, emptyPanel;
    private HorizontalScrollView groupScroll;
    private GridView grid;
    private BaseAdapter adapter;

    private final Runnable autoPoll = new Runnable() {
        @Override public void run() {
            if (destroyed || isFinishing()) return;
            JSONObject job = store.autoEngine().snapshotJson();
            if (job.optBoolean("running")) {
                updateAutoJobBanner(job);
                main.postDelayed(this, 1000);
            } else {
                cancelAutoBtn.setVisibility(View.GONE);
                loadState(false);
            }
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TvUi.prepareWindow(this);
        store = IptvStore.shared(this);
        if (savedInstanceState != null) {
            activeGroup = savedInstanceState.getString("activeGroup", GROUP_ALL);
            searchQuery = savedInstanceState.getString("searchQuery", "");
            autoPlayedOnce = savedInstanceState.getBoolean("autoPlayedOnce", false);
        }
        buildUi();
        loadState(true);
    }

    private int dp(int v) { return TvUi.dp(this, v); }
    private boolean alive(int ticket) { return !destroyed && !isFinishing() && !isDestroyed() && ticket == generation; }

    private void buildUi() {
        int edge = TvUi.edgeInset(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(TvUi.BACKGROUND);

        // Top action bar
        LinearLayout header = TvUi.row(this);
        header.setBackgroundColor(TvUi.BAR);
        header.setPadding(dp(edge), dp(12), dp(edge), dp(10));

        Button backBtn = smallBtn("返回");
        backBtn.setOnClickListener(v -> finish());
        header.addView(backBtn, lpWrap(0));

        TextView title = TvUi.heading(this, "电视直播", 20);
        header.addView(title, lpWrap(10));

        sourceBtn = smallBtn("切换源");
        sourceBtn.setOnClickListener(v -> showSourcePicker());
        header.addView(sourceBtn, lpWrap(10));

        provinceBtn = smallBtn("省源直连");
        provinceBtn.setOnClickListener(v -> showProvinceMenu());
        header.addView(provinceBtn, lpWrap(6));

        autoBtn = smallBtn("智能测速");
        autoBtn.setOnClickListener(v -> confirmAutoFetch());
        header.addView(autoBtn, lpWrap(6));

        searchBtn = smallBtn("搜台");
        searchBtn.setOnClickListener(v -> promptSearch());
        header.addView(searchBtn, lpWrap(6));

        manageBtn = smallBtn("管理");
        manageBtn.setOnClickListener(v -> {
            manageMode = !manageMode;
            manageBtn.setSelected(manageMode);
            manageBtn.setText(manageMode ? "退出管理" : "管理");
            statusView.setText(manageMode ? "管理模式：点击频道可收藏、管理线路、删台" : "");
            stateRow.setVisibility(manageMode ? View.VISIBLE : View.GONE);
            adapter.notifyDataSetChanged();
        });
        header.addView(manageBtn, lpWrap(6));

        moreBtn = smallBtn("更多");
        moreBtn.setOnClickListener(v -> showMoreMenu());
        header.addView(moreBtn, lpWrap(6));

        continueBtn = smallBtn("续看");
        continueBtn.setVisibility(View.GONE);
        continueBtn.setSelected(true);
        continueBtn.setOnClickListener(v -> playLastWatched());
        header.addView(continueBtn, lpWrap(6));

        summaryView = TvUi.text(this, "", 13, TvUi.MUTED);
        summaryView.setSingleLine();
        summaryView.setEllipsize(TextUtils.TruncateAt.END);
        summaryView.setGravity(Gravity.END);
        LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(0, -2, 1f);
        sumLp.leftMargin = dp(8);
        header.addView(summaryView, sumLp);
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        View div = new View(this);
        div.setBackgroundColor(TvUi.BORDER);
        root.addView(div, new LinearLayout.LayoutParams(-1, dp(1)));

        // Group strip
        groupScroll = new HorizontalScrollView(this);
        groupScroll.setHorizontalScrollBarEnabled(false);
        groupRow = TvUi.row(this);
        groupRow.setPadding(dp(edge), dp(8), dp(edge), dp(6));
        groupScroll.addView(groupRow, new HorizontalScrollView.LayoutParams(-2, -2));
        root.addView(groupScroll, new LinearLayout.LayoutParams(-1, -2));

        // Status / progress row
        stateRow = TvUi.row(this);
        stateRow.setPadding(dp(edge), 0, dp(edge), dp(6));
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
        cancelAutoBtn = smallBtn("停止测速");
        cancelAutoBtn.setVisibility(View.GONE);
        cancelAutoBtn.setOnClickListener(v -> {
            store.autoEngine().cancel();
            setBusy("正在停止智能测速…", false);
        });
        stateRow.addView(cancelAutoBtn, lpWrap(8));
        root.addView(stateRow, new LinearLayout.LayoutParams(-1, -2));

        // Main content area
        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));

        grid = new GridView(this);
        int widthDp = getResources().getConfiguration().screenWidthDp;
        grid.setNumColumns(Math.max(2, Math.min(4, (widthDp - 2 * edge) / 220)));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(10));
        grid.setVerticalSpacing(dp(10));
        grid.setPadding(dp(edge), dp(4), dp(edge), dp(20));
        TvUi.configureGrid(grid);
        adapter = new ChannelAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= visibleChannels.size()) return;
            JSONObject ch = visibleChannels.get(position);
            if (manageMode) showChannelActions(ch);
            else openChannel(ch, -1);
        });
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= visibleChannels.size()) return false;
            showChannelActions(visibleChannels.get(position));
            return true;
        });
        content.addView(grid, new FrameLayout.LayoutParams(-1, -1));

        emptyPanel = new LinearLayout(this);
        emptyPanel.setOrientation(LinearLayout.VERTICAL);
        emptyPanel.setGravity(Gravity.CENTER);
        emptyPanel.setPadding(dp(28), dp(16), dp(28), dp(16));
        emptyPanel.setVisibility(View.GONE);
        content.addView(emptyPanel, new FrameLayout.LayoutParams(-1, -1));

        setContentView(root);
        sourceBtn.requestFocus();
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

    private void setBusy(String message, boolean busy) {
        statusView.setText(message == null ? "" : message);
        busyBar.setVisibility(busy ? View.VISIBLE : View.GONE);
        stateRow.setVisibility((message != null && !message.isEmpty()) || busy || cancelAutoBtn.getVisibility() == View.VISIBLE
            ? View.VISIBLE : View.GONE);
    }

    private void loadState(boolean allowBootstrapAndAutoPlay) {
        final int ticket = ++generation;
        setBusy("正在读取直播频道…", true);
        worker.execute(() -> {
            try {
                JSONObject st = store.getState();
                JSONArray subs = st.optJSONArray("subscriptions");
                if (allowBootstrapAndAutoPlay && !st.optBoolean("bootstrapped", false) && (subs == null || subs.length() == 0)) {
                    runOnUiThread(() -> { if (alive(ticket)) setBusy("首次进入，正在加载精选默认直播源…", true); });
                    try {
                        st = store.seedStarterDefault(false);
                    } catch (Exception ignored) {
                        st = store.getState();
                    }
                }
                final JSONObject finalState = st;
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    applyState(finalState);
                    boolean bootLaunch = getIntent() != null && getIntent().getBooleanExtra("bootToLive", false);
                    if (allowBootstrapAndAutoPlay && !autoPlayedOnce && (bootLaunch || finalState.optBoolean("autoPlayLast", false) || finalState.optBoolean("bootToLive", false))) {
                        JSONObject last = finalState.optJSONObject("lastWatched");
                        if (last != null && !last.optString("channelId", "").isEmpty()) {
                            autoPlayedOnce = true;
                            playLastWatched();
                        } else if (bootLaunch && !visibleChannels.isEmpty()) {
                            autoPlayedOnce = true;
                            openChannel(visibleChannels.get(0), -1);
                        }
                    }
                });
            } catch (Exception err) {
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    setBusy(TvUi.message(err), false);
                    showEmpty("直播数据读取失败", TvUi.message(err), "重试", () -> loadState(false));
                });
            }
        });
    }

    private void applyState(JSONObject next) {
        state = next;
        activeSourceId = next.optString("activeSourceId", "");
        favoriteNames.clear();
        JSONArray favs = next.optJSONArray("favorites");
        if (favs != null) {
            for (int i = 0; i < favs.length(); i++) {
                String n = favs.optString(i, "").trim();
                if (!n.isEmpty()) favoriteNames.add(n);
            }
        }
        String activeName = "选择直播源";
        JSONArray subs = next.optJSONArray("subscriptions");
        if (subs != null) {
            for (int i = 0; i < subs.length(); i++) {
                JSONObject s = subs.optJSONObject(i);
                if (s != null && activeSourceId.equals(s.optString("id"))) {
                    activeName = s.optString("name", activeName);
                    break;
                }
            }
        }
        if (activeName.length() > 14) activeName = activeName.substring(0, 14) + "…";
        sourceBtn.setText(activeName);

        JSONObject last = next.optJSONObject("lastWatched");
        if (last != null && !last.optString("channelId", "").isEmpty()) {
            String lName = last.optString("channelName", "上次频道");
            if (lName.length() > 8) lName = lName.substring(0, 8) + "…";
            continueBtn.setText("续看:" + lName);
            continueBtn.setVisibility(View.VISIBLE);
        } else {
            continueBtn.setVisibility(View.GONE);
        }

        JSONObject autoJob = next.optJSONObject("autoJob");
        if (autoJob != null && autoJob.optBoolean("running")) {
            updateAutoJobBanner(autoJob);
            main.removeCallbacks(autoPoll);
            main.postDelayed(autoPoll, 1000);
        } else {
            cancelAutoBtn.setVisibility(View.GONE);
            setBusy(manageMode ? "管理模式：点击频道可收藏、管理线路、删台" : "", false);
        }

        rebuildGroups(next.optJSONArray("groups"));
        rebuildChannelList();
        fetchVisibleEpg();
    }

    private void updateAutoJobBanner(JSONObject job) {
        String msg = job.optString("message", "智能测速进行中…");
        int done = job.optInt("done", 0), total = job.optInt("total", 0), ok = job.optInt("reachable", 0);
        String text = total > 0 ? msg + "（" + done + "/" + total + " · 可播 " + ok + "）" : msg;
        cancelAutoBtn.setVisibility(View.VISIBLE);
        setBusy(text, true);
    }

    private void rebuildGroups(JSONArray groups) {
        groupRow.removeAllViews();
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[]{ GROUP_ALL, "全部" });
        entries.add(new String[]{ GROUP_FAV, "收藏" });
        entries.add(new String[]{ GROUP_RECENT, "常看" });
        Set<String> validKeys = new HashSet<>(Arrays.asList(GROUP_ALL, GROUP_FAV, GROUP_RECENT));
        if (groups != null) {
            for (int i = 0; i < groups.length(); i++) {
                String g = groups.optString(i, "").trim();
                if (!g.isEmpty() && validKeys.add(g)) entries.add(new String[]{ g, g });
            }
        }
        if (!validKeys.contains(activeGroup)) activeGroup = GROUP_ALL;
        for (String[] entry : entries) {
            Button chip = TvUi.button(this, entry[1]);
            chip.setTextSize(13);
            chip.setMinHeight(dp(34));
            chip.setMinimumHeight(dp(34));
            chip.setPadding(dp(11), dp(3), dp(11), dp(3));
            chip.setSelected(entry[0].equals(activeGroup));
            chip.setOnClickListener(v -> {
                if (activeGroup.equals(entry[0])) return;
                activeGroup = entry[0];
                rebuildGroups(state == null ? null : state.optJSONArray("groups"));
                rebuildChannelList();
                fetchVisibleEpg();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(34));
            if (groupRow.getChildCount() > 0) lp.leftMargin = dp(6);
            groupRow.addView(chip, lp);
        }
    }

    private void rebuildChannelList() {
        visibleChannels.clear();
        if (state == null) { adapter.notifyDataSetChanged(); return; }
        JSONArray all = state.optJSONArray("channels");
        Map<String, JSONObject> byId = new HashMap<>();
        if (all != null) {
            for (int i = 0; i < all.length(); i++) {
                JSONObject ch = all.optJSONObject(i);
                if (ch != null) byId.put(ch.optString("id", ""), ch);
            }
        }
        String q = searchQuery == null ? "" : searchQuery.trim().toLowerCase(Locale.ROOT);
        if (GROUP_RECENT.equals(activeGroup)) {
            JSONArray recent = state.optJSONArray("recent");
            if (recent != null) {
                for (int i = 0; i < recent.length(); i++) {
                    JSONObject r = recent.optJSONObject(i);
                    if (r == null) continue;
                    String cid = r.optString("channelId", "");
                    JSONObject full = byId.get(cid);
                    if (full == null) {
                        if (!activeSourceId.equals(r.optString("sourceId", ""))) continue;
                        full = r;
                    }
                    if (matchesQuery(full, q)) visibleChannels.add(full);
                }
            }
        } else if (all != null) {
            for (int i = 0; i < all.length(); i++) {
                JSONObject ch = all.optJSONObject(i);
                if (ch == null) continue;
                String name = ch.optString("name", "");
                String grp = ch.optString("group", "");
                if (GROUP_FAV.equals(activeGroup) && !favoriteNames.contains(name)) continue;
                if (!GROUP_ALL.equals(activeGroup) && !GROUP_FAV.equals(activeGroup) && !activeGroup.equals(grp)) continue;
                if (matchesQuery(ch, q)) visibleChannels.add(ch);
            }
        }
        adapter.notifyDataSetChanged();
        searchBtn.setText(q.isEmpty() ? "搜台" : "搜:" + (q.length() > 4 ? q.substring(0, 4) + "…" : q));
        searchBtn.setSelected(!q.isEmpty());
        summaryView.setText(visibleChannels.size() + " 台");

        JSONArray subs = state.optJSONArray("subscriptions");
        if (subs == null || subs.length() == 0) {
            showEmpty("还没有直播订阅源", "可使用「省源直连」一键加载本省运营商纯单播源，或使用「智能测速」/ 恢复默认精选源。",
                "加载本省直连源", this::showProvinceMenu);
        } else if (visibleChannels.isEmpty()) {
            String msg = !q.isEmpty() ? "未找到匹配「" + searchQuery + "」的频道"
                : GROUP_FAV.equals(activeGroup) ? "还没有收藏频道，在播放器内或管理模式下可收藏常看频道。"
                : "当前分组暂无可显示频道。";
            showEmpty("暂无频道", msg, !q.isEmpty() ? "清除搜索" : "查看全部", () -> {
                searchQuery = "";
                activeGroup = GROUP_ALL;
                rebuildGroups(state.optJSONArray("groups"));
                rebuildChannelList();
            });
        } else {
            emptyPanel.setVisibility(View.GONE);
            grid.setVisibility(View.VISIBLE);
        }
    }

    private static boolean matchesQuery(JSONObject ch, String q) {
        if (q.isEmpty()) return true;
        String name = ch.optString("name", ch.optString("channelName", "")).toLowerCase(Locale.ROOT);
        String grp = ch.optString("group", "").toLowerCase(Locale.ROOT);
        return name.contains(q) || grp.contains(q);
    }

    private void showEmpty(String title, String note, String actionLabel, Runnable action) {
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
            Button btn = TvUi.button(this, actionLabel);
            btn.setOnClickListener(v -> action.run());
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, dp(42));
            blp.topMargin = dp(14);
            emptyPanel.addView(btn, blp);
        }
        emptyPanel.setVisibility(View.VISIBLE);
        grid.setVisibility(View.GONE);
    }

    private void fetchVisibleEpg() {
        if (state == null || !state.optBoolean("epgEnabled", true) || visibleChannels.isEmpty()) return;
        final int ticket = ++epgGeneration;
        final String sid = activeSourceId;
        final JSONArray batch = new JSONArray();
        int limit = Math.min(48, visibleChannels.size());
        for (int i = 0; i < limit; i++) {
            JSONObject ch = visibleChannels.get(i);
            try {
                batch.put(new JSONObject()
                    .put("id", ch.optString("id", ""))
                    .put("name", ch.optString("name", ""))
                    .put("tvgId", ch.optString("tvgId", "")));
            } catch (Exception ignored) {}
        }
        epgWorker.execute(() -> {
            try {
                String sourceEpg = sid.isEmpty() ? "" : store.subscriptionEpgUrl(sid);
                JSONObject items = IptvEpgEngine.shared().lookupBatchSummary(
                    batch, sourceEpg, store.customEpgUrl(), true, System.currentTimeMillis());
                if (items == null || items.length() == 0) return;
                runOnUiThread(() -> {
                    if (destroyed || isFinishing() || ticket != epgGeneration) return;
                    Iterator<String> keys = items.keys();
                    boolean changed = false;
                    while (keys.hasNext()) {
                        String k = keys.next();
                        JSONObject val = items.optJSONObject(k);
                        if (val != null) { epgMap.put(k, val); changed = true; }
                    }
                    if (changed) adapter.notifyDataSetChanged();
                });
            } catch (Exception ignored) {}
        });
    }

    private void openChannel(JSONObject ch, int lineIndex) {
        if (ch == null) return;
        String sid = ch.optString("sourceId", activeSourceId);
        if (sid.isEmpty()) sid = activeSourceId;
        String cid = ch.optString("id", ch.optString("channelId", ""));
        if (sid.isEmpty() || cid.isEmpty()) return;
        Intent intent = new Intent(this, IptvPlayerActivity.class);
        intent.putExtra("sourceId", sid);
        intent.putExtra("channelId", cid);
        intent.putExtra("group", GROUP_RECENT.equals(activeGroup) || GROUP_FAV.equals(activeGroup) ? GROUP_ALL : activeGroup);
        if (lineIndex >= 0) intent.putExtra("lineIndex", lineIndex);
        TvPlay.launch(this, intent);
    }

    private void playLastWatched() {
        if (state == null) return;
        JSONObject last = state.optJSONObject("lastWatched");
        if (last == null) return;
        openChannel(last, -1);
    }

    // ---- Source / Province / Auto / Manage Dialogs ----

    private void showSourcePicker() {
        if (state == null) return;
        JSONArray subs = state.optJSONArray("subscriptions");
        List<String> labels = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        if (subs != null) {
            for (int i = 0; i < subs.length(); i++) {
                JSONObject s = subs.optJSONObject(i);
                if (s == null) continue;
                String id = s.optString("id", "");
                String mark = id.equals(activeSourceId) ? "✓ " : "";
                labels.add(mark + s.optString("name", "订阅") + "（" + s.optInt("channelCount", 0) + " 台）");
                ids.add(id);
            }
        }
        labels.add("+ 添加 URL 订阅");
        labels.add("+ 粘贴 M3U / TXT 订阅");
        labels.add("↻ 刷新当前订阅");
        if (!activeSourceId.isEmpty()) labels.add("✕ 删除当前订阅");

        new AlertDialog.Builder(this).setTitle("直播订阅管理")
            .setItems(labels.toArray(new String[0]), (d, which) -> {
                int subCount = ids.size();
                if (which < subCount) {
                    runStoreAction("正在切换直播源…", () -> store.selectSource(ids.get(which)));
                } else if (which == subCount) {
                    promptAddUrl();
                } else if (which == subCount + 1) {
                    promptAddText();
                } else if (which == subCount + 2) {
                    if (!activeSourceId.isEmpty()) runStoreAction("正在刷新当前直播源…", () -> store.refresh(activeSourceId));
                } else if (which == subCount + 3 && !activeSourceId.isEmpty()) {
                    new AlertDialog.Builder(this).setTitle("删除当前直播订阅？")
                        .setMessage("删除后可随时重新添加或加载省源/默认源。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除", (cd, cw) -> runStoreAction("正在删除订阅…", () -> store.remove(activeSourceId))).show();
                }
            }).setNegativeButton("关闭", null).show();
    }

    private void showProvinceMenu() {
        JSONObject autoCfg = state == null ? null : state.optJSONObject("autoConfig");
        String curProv = autoCfg == null ? "" : autoCfg.optString("geoProvince", "");
        String curIsp = autoCfg == null ? "" : autoCfg.optString("geoIsp", "");
        boolean provOnly = autoCfg == null || autoCfg.optBoolean("provinceOnly", true);
        String provLabel = curProv.isEmpty() ? "自动检测" : curProv;
        String ispLabel = curIsp.isEmpty() ? "自动检测" : IptvDefaults.ispLabel(curIsp);

        String[] items = {
            "选择省份（当前：" + provLabel + "）",
            "选择运营商（当前：" + ispLabel + "）",
            "纯本省源模式（当前：" + (provOnly ? "开启，推荐" : "关闭，含公开源") + "）",
            "⚡ 免测速一键加载本省直连 IPTV",
            "🚀 仅测速并精选本省/归属源"
        };
        new AlertDialog.Builder(this).setTitle("全国 29 省运营商纯单播 IPTV")
            .setItems(items, (d, which) -> {
                if (which == 0) showProvinceGridPicker(curProv, curIsp, provOnly);
                else if (which == 1) showIspPicker(curProv, curIsp, provOnly);
                else if (which == 2) {
                    runStoreAction("正在更新模式…", () -> store.saveGeoOverride(curProv, curIsp, !provOnly), this::showProvinceMenu);
                } else if (which == 3) {
                    if (curProv.isEmpty()) {
                        Toast.makeText(this, "请先选择所在省份", Toast.LENGTH_SHORT).show();
                        showProvinceGridPicker(curProv, curIsp, provOnly);
                    } else {
                        runStoreAction("正在高速拉取 " + curProv + " 运营商单播源…",
                            () -> store.loadProvinceDirect(curProv, curIsp));
                    }
                } else if (which == 4) {
                    startAutoFetch(true);
                }
            }).setNegativeButton("关闭", null).show();
    }

    private void showProvinceGridPicker(String currentProvince, String currentIsp, boolean provOnly) {
        List<String> provs = new ArrayList<>();
        provs.add("自动检测");
        provs.addAll(IptvDefaults.provinces());
        JSONObject autoCfg = state == null ? null : state.optJSONObject("autoConfig");
        JSONObject provinceIsps = autoCfg == null ? null : autoCfg.optJSONObject("provinceIsps");

        GridView gv = new GridView(this);
        gv.setNumColumns(4);
        gv.setHorizontalSpacing(dp(6));
        gv.setVerticalSpacing(dp(6));
        gv.setPadding(dp(12), dp(10), dp(12), dp(10));
        TvUi.configureGrid(gv);

        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("选择归属省份（31 省/直辖市）")
            .setView(gv)
            .setNegativeButton("取消", null)
            .create();

        gv.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return provs.size(); }
            @Override public Object getItem(int p) { return provs.get(p); }
            @Override public long getItemId(int p) { return p; }
            @Override public View getView(int p, View convert, ViewGroup parent) {
                TextView tv = convert instanceof TextView ? (TextView) convert : new TextView(TvIptvActivity.this);
                String name = provs.get(p);
                boolean selected = (p == 0 && currentProvince.isEmpty()) || name.equals(currentProvince);
                boolean hasIsps = p == 0 || (provinceIsps != null && provinceIsps.optJSONArray(name) != null && provinceIsps.optJSONArray(name).length() > 0);
                tv.setText(name + (selected ? " ✓" : hasIsps ? "" : " (公)"));
                tv.setTextSize(13);
                tv.setTextColor(selected ? 0xffffffff : hasIsps ? TvUi.TEXT : TvUi.MUTED);
                tv.setGravity(Gravity.CENTER);
                tv.setPadding(dp(4), dp(8), dp(4), dp(8));
                tv.setBackground(TvUi.focusSurface(6, TvIptvActivity.this));
                tv.setSelected(selected);
                return tv;
            }
        });
        gv.setOnItemClickListener((parent, view, position, id) -> {
            dialog.dismiss();
            String picked = position == 0 ? "" : provs.get(position);
            final String finalIsp = pickProvinceIsp(picked, currentIsp, provinceIsps);
            runStoreAction("正在保存省份归属…", () -> store.saveGeoOverride(picked, finalIsp, provOnly), this::showProvinceMenu);
        });
        dialog.show();
    }

    private static String pickProvinceIsp(String province, String currentIsp, JSONObject provinceIsps) {
        if (province == null || province.isEmpty()) return "";
        JSONArray avail = provinceIsps == null ? null : provinceIsps.optJSONArray(province);
        if (avail != null && avail.length() > 0) {
            if (currentIsp != null && !currentIsp.isEmpty()) {
                for (int i = 0; i < avail.length(); i++) {
                    if (avail.optString(i, "").equals(currentIsp)) return currentIsp;
                }
            }
            String first = avail.optString(0, "");
            if (!first.isEmpty()) return first;
        }
        return (currentIsp != null && !currentIsp.isEmpty()) ? currentIsp : "telecom";
    }

    private void showIspPicker(String currentProvince, String currentIsp, boolean provOnly) {
        if (currentProvince == null || currentProvince.isEmpty()) {
            Toast.makeText(this, "请先选择所在省份", Toast.LENGTH_SHORT).show();
            showProvinceGridPicker("", currentIsp, provOnly);
            return;
        }
        String[] codes = { "", "telecom", "unicom", "mobile", "broadcast" };
        String[] labels = { "自动检测（清除省份锁定）", "中国电信", "中国联通", "中国移动", "中国广电" };
        int sel = 0;
        for (int i = 0; i < codes.length; i++) if (codes[i].equals(currentIsp)) sel = i;
        new AlertDialog.Builder(this).setTitle("选择宽带运营商")
            .setSingleChoiceItems(labels, sel, (d, which) -> {
                d.dismiss();
                String code = codes[which];
                String nextProv = code.isEmpty() ? "" : currentProvince;
                runStoreAction("正在保存运营商…", () -> store.saveGeoOverride(nextProv, code, provOnly), this::showProvinceMenu);
            }).setNegativeButton("取消", null).show();
    }

    private void confirmAutoFetch() {
        JSONObject job = store.autoEngine().snapshotJson();
        if (job.optBoolean("running")) {
            new AlertDialog.Builder(this).setTitle("智能测速正在运行")
                .setMessage(job.optString("message", "测速中…"))
                .setNegativeButton("继续测速", null)
                .setPositiveButton("停止测速", (d, w) -> store.autoEngine().cancel()).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle("智能测速精选直播源")
            .setItems(new String[]{ "使用 24h 缓存快速精选", "强制重新全量并发测速" }, (d, which) -> startAutoFetch(which == 1))
            .setNegativeButton("取消", null).show();
    }

    private void startAutoFetch(boolean forceReprobe) {
        store.autoEngine().startAsync(forceReprobe);
        main.removeCallbacks(autoPoll);
        main.post(autoPoll);
    }

    private void promptSearch() {
        TvUi.promptInput(this, "搜索直播频道", "输入台名关键字（如 CCTV / 卫视 / 4K）", searchQuery, "搜索",
            InputType.TYPE_CLASS_TEXT, value -> {
                searchQuery = value;
                rebuildChannelList();
                fetchVisibleEpg();
            });
    }

    private void showMoreMenu() {
        boolean autoPlay = state != null && state.optBoolean("autoPlayLast", false);
        boolean bootLive = state != null && state.optBoolean("bootToLive", false);
        boolean loudness = state != null && state.optBoolean("loudnessBoost", false);
        int hiddenCount = state == null ? 0 : state.optInt("hiddenCount", 0);
        int blockedCount = state == null ? 0 : state.optInt("blockedLineCount", 0);
        String[] items = {
            "刷新当前直播源",
            "EPG 电子节目单设置",
            "回收站（已删 " + hiddenCount + " 台 / 屏蔽 " + blockedCount + " 线）",
            "启动应用直进电视直播·长辈模式（当前：" + (bootLive ? "开启" : "关闭") + "）",
            "进直播页自动续播上次频道（当前：" + (autoPlay ? "开启" : "关闭") + "）",
            "直播音量均衡增强 +6dB（当前：" + (loudness ? "开启" : "关闭") + "）",
            "恢复默认精选直播源（vbskycn）",
            "局域网扫码伴侣推送直播源"
        };
        new AlertDialog.Builder(this).setTitle("直播设置与管理")
            .setItems(items, (d, which) -> {
                if (which == 0 && !activeSourceId.isEmpty()) {
                    runStoreAction("正在刷新当前直播源…", () -> store.refresh(activeSourceId));
                } else if (which == 1) {
                    showEpgSettingsDialog();
                } else if (which == 2) {
                    showTrashDialog();
                } else if (which == 3) {
                    runStoreAction("正在保存偏好…", () -> store.savePlaybackPrefs(autoPlay, !bootLive, loudness));
                } else if (which == 4) {
                    runStoreAction("正在保存偏好…", () -> store.savePlaybackPrefs(!autoPlay, bootLive, loudness));
                } else if (which == 5) {
                    runStoreAction("正在保存偏好…", () -> store.savePlaybackPrefs(autoPlay, bootLive, !loudness));
                } else if (which == 6) {
                    runStoreAction("正在拉取精选直播源…", () -> store.seedStarterDefault(true));
                } else if (which == 7) {
                    TvSyncHelper.showLanCompanionDialog(this);
                }
            }).setNegativeButton("关闭", null).show();
    }

    private void showEpgSettingsDialog() {
        boolean enabled = state == null || state.optBoolean("epgEnabled", true);
        String curUrl = state == null ? "" : state.optString("epgUrl", "");
        JSONArray presets = state == null ? IptvEpgEngine.freePresetsJson() : state.optJSONArray("epgPresets");
        List<String> labels = new ArrayList<>();
        List<String> urls = new ArrayList<>();
        labels.add(enabled ? "关闭 EPG 电子节目单" : "开启 EPG 电子节目单");
        labels.add("自动免费 HTTPS EPG（清空自定义）" + (curUrl.isEmpty() ? " ✓" : ""));
        labels.add("手动输入自定义 EPG 地址");
        if (presets != null) {
            for (int i = 0; i < presets.length(); i++) {
                JSONObject p = presets.optJSONObject(i);
                if (p == null) continue;
                String u = p.optString("url", "");
                labels.add("预设：" + p.optString("name", u) + (u.equals(curUrl) ? " ✓" : ""));
                urls.add(u);
            }
        }
        new AlertDialog.Builder(this).setTitle("EPG 电子节目单（支持 XMLTV / DIYP）")
            .setItems(labels.toArray(new String[0]), (d, which) -> {
                if (which == 0) {
                    runStoreAction("正在更新 EPG 开关…", () -> store.saveEpgConfig(!enabled, curUrl));
                } else if (which == 1) {
                    runStoreAction("已切换自动免费 EPG…", () -> store.saveEpgConfig(true, ""));
                } else if (which == 2) {
                    TvUi.promptInput(this, "自定义 EPG 地址", "输入 https://...xml.gz 或 DIYP 接口", curUrl, "保存",
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                        val -> runStoreAction("正在保存 EPG 地址…", () -> store.saveEpgConfig(true, val)));
                } else {
                    int idx = which - 3;
                    if (idx >= 0 && idx < urls.size()) {
                        String u = urls.get(idx);
                        runStoreAction("正在切换 EPG 预设…", () -> store.saveEpgConfig(true, u));
                    }
                }
            }).setNegativeButton("关闭", null).show();
    }

    private void showTrashDialog() {
        if (state == null) return;
        JSONArray hidden = state.optJSONArray("hiddenChannels");
        JSONArray blocked = state.optJSONArray("blockedLines");
        int hc = hidden == null ? 0 : hidden.length();
        int bc = blocked == null ? 0 : blocked.length();
        new AlertDialog.Builder(this).setTitle("直播回收站")
            .setItems(new String[]{
                "已删除/隐藏频道（" + hc + " 台）",
                "全局屏蔽的污染线路（" + bc + " 条）"
            }, (d, which) -> {
                if (which == 0) showHiddenChannelsDialog(hidden);
                else showBlockedLinesDialog(blocked);
            }).setNegativeButton("关闭", null).show();
    }

    private void showHiddenChannelsDialog(JSONArray hidden) {
        if (hidden == null || hidden.length() == 0) {
            Toast.makeText(this, "当前没有已删除的频道", Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> labels = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        labels.add("↻ 恢复全部已删频道（" + hidden.length() + " 台）");
        for (int i = 0; i < hidden.length(); i++) {
            JSONObject ch = hidden.optJSONObject(i);
            if (ch == null) continue;
            labels.add("恢复：" + ch.optString("name", "频道") + "（" + ch.optString("group", "") + "）");
            ids.add(ch.optString("id", ""));
        }
        new AlertDialog.Builder(this).setTitle("已删频道回收站")
            .setItems(labels.toArray(new String[0]), (d, which) -> {
                if (which == 0) {
                    runStoreAction("正在恢复全部频道…", () -> store.restoreChannels(activeSourceId, Collections.emptyList(), true));
                } else {
                    int idx = which - 1;
                    if (idx >= 0 && idx < ids.size()) {
                        runStoreAction("正在恢复频道…", () -> store.restoreChannels(activeSourceId, Collections.singletonList(ids.get(idx)), false));
                    }
                }
            }).setNegativeButton("关闭", null).show();
    }

    private void showBlockedLinesDialog(JSONArray blocked) {
        if (blocked == null || blocked.length() == 0) {
            Toast.makeText(this, "当前没有屏蔽的线路", Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> labels = new ArrayList<>();
        List<String> urls = new ArrayList<>();
        labels.add("↻ 恢复全部已屏蔽线路（" + blocked.length() + " 条）");
        for (int i = 0; i < blocked.length(); i++) {
            JSONObject b = blocked.optJSONObject(i);
            if (b == null) continue;
            String u = b.optString("url", "");
            String ch = b.optString("channelName", "");
            labels.add("恢复：" + (ch.isEmpty() ? "" : ch + " · ") + shortenUrl(u));
            urls.add(u);
        }
        new AlertDialog.Builder(this).setTitle("已屏蔽的污染线路")
            .setItems(labels.toArray(new String[0]), (d, which) -> {
                if (which == 0) {
                    runStoreAction("正在恢复全部屏蔽线路…", () -> store.restoreLines(Collections.emptyList(), true));
                } else {
                    int idx = which - 1;
                    if (idx >= 0 && idx < urls.size()) {
                        runStoreAction("正在恢复线路…", () -> store.restoreLines(Collections.singletonList(urls.get(idx)), false));
                    }
                }
            }).setNegativeButton("关闭", null).show();
    }

    private void showChannelActions(JSONObject ch) {
        if (ch == null) return;
        String name = ch.optString("name", "频道");
        String cid = ch.optString("id", "");
        String group = ch.optString("group", "");
        boolean fav = favoriteNames.contains(name);
        String[] actions = {
            "立即播放",
            fav ? "取消收藏" : "加入收藏",
            "管理线路（试播 / 全局屏蔽污染线）",
            "删除此频道（移入回收站）",
            "删除整个分组「" + group + "」"
        };
        new AlertDialog.Builder(this).setTitle(name)
            .setItems(actions, (d, which) -> {
                if (which == 0) openChannel(ch, -1);
                else if (which == 1) {
                    runStoreAction("正在更新收藏…", () -> { store.toggleFavorite(name); return store.getState(); });
                } else if (which == 2) {
                    showChannelLinesDialog(ch);
                } else if (which == 3) {
                    runStoreAction("正在隐藏频道…", () -> store.hideChannels(activeSourceId, Collections.singletonList(cid), ""));
                } else if (which == 4 && !group.isEmpty()) {
                    new AlertDialog.Builder(this).setTitle("隐藏整个分组「" + group + "」？")
                        .setMessage("可在「更多 → 回收站」中随时恢复。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("隐藏", (cd, cw) -> runStoreAction("正在隐藏分组…",
                            () -> store.hideChannels(activeSourceId, Collections.emptyList(), group))).show();
                }
            }).setNegativeButton("关闭", null).show();
    }

    private void showChannelLinesDialog(JSONObject ch) {
        String cid = ch.optString("id", "");
        String name = ch.optString("name", "频道");
        final int ticket = generation;
        worker.execute(() -> {
            try {
                JSONObject data = store.getChannelLines(activeSourceId, cid);
                JSONArray lines = data.optJSONArray("lines");
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    if (lines == null || lines.length() == 0) {
                        Toast.makeText(this, "该频道暂无可用线路", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    List<String> labels = new ArrayList<>();
                    for (int i = 0; i < lines.length(); i++) {
                        JSONObject l = lines.optJSONObject(i);
                        if (l == null) continue;
                        String lbl = l.optString("label", "线路 " + (i + 1));
                        labels.add((i + 1) + ". " + lbl + "  [" + shortenUrl(l.optString("url", "")) + "]");
                    }
                    new AlertDialog.Builder(this).setTitle(name + " · 线路管理（共 " + lines.length() + " 条）")
                        .setItems(labels.toArray(new String[0]), (d, which) -> {
                            JSONObject picked = lines.optJSONObject(which);
                            if (picked == null) return;
                            String u = picked.optString("url", "");
                            String lbl = picked.optString("label", "");
                            new AlertDialog.Builder(this).setTitle("线路 " + (which + 1))
                                .setMessage(u)
                                .setPositiveButton("试播此线", (pd, pw) -> openChannel(ch, which))
                                .setNeutralButton("全局屏蔽此线", (pd, pw) -> runStoreAction("正在全局屏蔽该污染线路…",
                                    () -> store.blockLines(activeSourceId, Collections.singletonList(u), name, lbl)))
                                .setNegativeButton("取消", null).show();
                        }).setNegativeButton("关闭", null).show();
                });
            } catch (Exception err) {
                runOnUiThread(() -> TvUi.error(this, TvUi.message(err), null));
            }
        });
    }

    private void promptAddUrl() {
        TvUi.promptInput(this, "添加 IPTV 订阅链接", "输入 M3U / M3U8 / TVBox TXT 地址（https://...）", "", "添加",
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
            url -> {
                if (url.isEmpty()) return;
                runStoreAction("正在拉取并解析直播源…", () -> store.addUrl("", url));
            });
    }

    private void promptAddText() {
        TvUi.promptInput(this, "粘贴 M3U / TXT 直播列表", "粘贴 #EXTM3U 或 频道名,地址 内容", "", "导入",
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE,
            text -> {
                if (text.isEmpty()) return;
                runStoreAction("正在解析直播内容…", () -> store.addText("自定义粘贴源", text, "text"));
            });
    }

    private interface StoreCallable {
        JSONObject call() throws Exception;
    }

    private void runStoreAction(String busyMsg, StoreCallable action) {
        runStoreAction(busyMsg, action, null);
    }

    private void runStoreAction(String busyMsg, StoreCallable action, Runnable onDone) {
        final int ticket = ++generation;
        setBusy(busyMsg, true);
        worker.execute(() -> {
            try {
                JSONObject updated = action.call();
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    applyState(updated);
                    if (onDone != null) onDone.run();
                });
            } catch (Exception err) {
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    setBusy("", false);
                    TvUi.error(this, TvUi.message(err), null);
                });
            }
        });
    }

    private static String shortenUrl(String url) {
        if (url == null) return "";
        String clean = url.replaceFirst("^https?://", "");
        return clean.length() > 42 ? clean.substring(0, 42) + "…" : clean;
    }

    private final class ChannelAdapter extends BaseAdapter {
        @Override public int getCount() { return visibleChannels.size(); }
        @Override public Object getItem(int p) { return visibleChannels.get(p); }
        @Override public long getItemId(int p) { return p; }

        @Override public View getView(int position, View convert, ViewGroup parent) {
            ChannelCard card = convert instanceof ChannelCard ? (ChannelCard) convert : new ChannelCard();
            JSONObject ch = visibleChannels.get(position);
            String name = ch.optString("name", ch.optString("channelName", "频道"));
            String cid = ch.optString("id", ch.optString("channelId", ""));
            int lines = ch.optInt("lineCount", 1);
            boolean fav = favoriteNames.contains(name);

            String letter = name.isEmpty() ? "TV" : name.substring(0, Math.min(2, name.length())).toUpperCase(Locale.ROOT);
            int color = BADGE_COLORS[Math.abs(name.hashCode()) % BADGE_COLORS.length];
            card.badge.setText(letter);
            card.badge.setBackground(TvUi.chipShape(TvIptvActivity.this, 8, color));
            card.name.setText((fav ? "★ " : "") + name);

            JSONObject epg = epgMap.get(cid);
            String nowTitle = epg == null ? "" : epg.optString("nowTitle", "");
            int pct = epg == null ? -1 : epg.optInt("progress", -1);
            if (!nowTitle.isEmpty()) {
                card.epg.setText("正在播：" + nowTitle + (pct >= 0 ? " (" + pct + "%)" : ""));
                card.epg.setVisibility(View.VISIBLE);
            } else {
                card.epg.setText(ch.optString("group", "默认分组"));
                card.epg.setVisibility(View.VISIBLE);
            }
            card.meta.setText((manageMode ? "确认键管理 · " : "") + Math.max(1, lines) + " 条线路"
                + (ch.optBoolean("hasCatchup", false) ? " · 支持回看" : ""));
            return card;
        }

        private final class ChannelCard extends LinearLayout {
            final TextView badge, name, epg, meta;
            ChannelCard() {
                super(TvIptvActivity.this);
                setOrientation(HORIZONTAL);
                setGravity(Gravity.CENTER_VERTICAL);
                setPadding(dp(10), dp(10), dp(10), dp(10));
                setBackground(TvUi.chipShape(TvIptvActivity.this, 8, TvUi.SURFACE));
                setFocusable(false);
                setClickable(false);

                badge = TvUi.text(TvIptvActivity.this, "TV", 14, 0xffffffff);
                badge.setTypeface(null, Typeface.BOLD);
                badge.setGravity(Gravity.CENTER);
                addView(badge, new LinearLayout.LayoutParams(dp(44), dp(44)));

                LinearLayout info = new LinearLayout(TvIptvActivity.this);
                info.setOrientation(VERTICAL);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, -2, 1f);
                ilp.leftMargin = dp(10);
                addView(info, ilp);

                name = TvUi.text(TvIptvActivity.this, "", 15, TvUi.TEXT);
                name.setTypeface(null, Typeface.BOLD);
                name.setSingleLine();
                name.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(name, new LinearLayout.LayoutParams(-1, -2));

                epg = TvUi.text(TvIptvActivity.this, "", 12, 0xffd7c7ba);
                epg.setSingleLine();
                epg.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, -2);
                elp.topMargin = dp(2);
                info.addView(epg, elp);

                meta = TvUi.text(TvIptvActivity.this, "", 11, TvUi.MUTED);
                meta.setSingleLine();
                meta.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
                mlp.topMargin = dp(2);
                info.addView(meta, mlp);
            }
        }
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            showMoreMenu();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        outState.putString("activeGroup", activeGroup);
        outState.putString("searchQuery", searchQuery);
        outState.putBoolean("autoPlayedOnce", autoPlayedOnce);
        super.onSaveInstanceState(outState);
    }

    @Override protected void onResume() {
        super.onResume();
        TvBoxHook.onActivityResumed(this);
        if (state != null) loadState(false);
    }

    @Override protected void onPause() {
        TvBoxHook.onActivityPaused(this);
        main.removeCallbacks(autoPoll);
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        generation++;
        epgGeneration++;
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        epgWorker.shutdownNow();
        super.onDestroy();
    }
}
