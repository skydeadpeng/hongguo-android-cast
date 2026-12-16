package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Native Android TV detail page for TVBox items.
 *  Displays full metadata, multi-flag play lines, 30-episode grouping, parser selector,
 *  isolated favorites/history, and launches TvBoxPlayerActivity (Media3). */
public class TvBoxDetailActivity extends Activity {
    private static final int GROUP_SIZE = 30;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tv-tvbox-detail");
        t.setDaemon(true);
        return t;
    });

    private TvBoxStore store;
    private TvBoxEngine engine;
    private String siteKey = "", siteName = "", vodId = "", fallbackName = "", fallbackPic = "", fallbackRemarks = "";
    private JSONObject vod;
    private JSONObject historyEntry;
    private JSONArray lines = new JSONArray();
    private JSONArray parses = new JSONArray();
    private String activeParseName = "";
    private boolean isFavorite;
    private int currentLineIndex;
    private int episodeGroupIndex;
    private int generation;
    private boolean destroyed;

    private TextView titleView, metaView, descView, statusView;
    private LinearLayout posterSlot, lineRow, groupRow;
    private HorizontalScrollView lineScroll, groupScroll;
    private Button resumeBtn, favBtn, parseBtn, infoBtn, retryBtn;
    private GridView grid;
    private BaseAdapter adapter;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TvUi.prepareWindow(this);
        store = TvBoxStore.shared(this);
        engine = TvBoxEngine.shared(this);
        siteKey = safeExtra("siteKey");
        siteName = safeExtra("siteName");
        vodId = safeExtra("vodId");
        fallbackName = safeExtra("vodName");
        fallbackPic = safeExtra("vodPic");
        fallbackRemarks = safeExtra("vodRemarks");
        buildUi();
        loadDetail();
    }

    private String safeExtra(String k) {
        String v = getIntent().getStringExtra(k);
        return v == null ? "" : v.trim();
    }

    private int dp(int v) { return TvUi.dp(this, v); }
    private boolean alive(int ticket) { return !destroyed && !isFinishing() && !isDestroyed() && ticket == generation; }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(TvUi.BACKGROUND);
        root.setPadding(dp(24), dp(10), dp(24), dp(10));

        LinearLayout heading = TvUi.row(this);
        Button back = TvUi.button(this, "返回");
        back.setOnClickListener(v -> finish());
        heading.addView(back, new LinearLayout.LayoutParams(-2, dp(40)));
        titleView = TvUi.heading(this, fallbackName.isEmpty() ? "正在读取影片…" : fallbackName, 20);
        titleView.setSingleLine();
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1f);
        tlp.leftMargin = dp(12);
        heading.addView(titleView, tlp);
        TextView siteTag = TvUi.text(this, siteName, 14, TvUi.MUTED);
        heading.addView(siteTag, new LinearLayout.LayoutParams(-2, -2));
        root.addView(heading, new LinearLayout.LayoutParams(-1, dp(44)));

        LinearLayout overview = TvUi.row(this);
        overview.setPadding(0, dp(8), 0, dp(8));
        posterSlot = new LinearLayout(this);
        posterSlot.setGravity(Gravity.CENTER);
        posterSlot.setBackground(TvUi.chipShape(this, 10, TvUi.SURFACE));
        overview.addView(posterSlot, new LinearLayout.LayoutParams(dp(118), dp(158)));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, -1, 1f);
        ilp.leftMargin = dp(16);
        overview.addView(info, ilp);

        metaView = TvUi.text(this, fallbackRemarks, 14, TvUi.MUTED);
        metaView.setSingleLine();
        metaView.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(metaView, new LinearLayout.LayoutParams(-1, -2));

        descView = TvUi.text(this, "正在读取影片详情…", 13, TvUi.MUTED);
        descView.setMaxLines(3);
        descView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, 0, 1f);
        dlp.topMargin = dp(6);
        info.addView(descView, dlp);

        LinearLayout actions = TvUi.row(this);
        resumeBtn = TvUi.button(this, "立即播放");
        resumeBtn.setSelected(true);
        resumeBtn.setOnClickListener(v -> playAt(currentLineIndex, resolveResumeEpisode()));
        favBtn = TvUi.button(this, "收藏");
        favBtn.setOnClickListener(v -> toggleFavorite());
        parseBtn = TvUi.button(this, "解析：自动");
        parseBtn.setVisibility(View.GONE);
        parseBtn.setOnClickListener(v -> chooseParse());
        infoBtn = TvUi.button(this, "完整信息");
        infoBtn.setOnClickListener(v -> showFullInfo());
        retryBtn = TvUi.button(this, "重试");
        retryBtn.setVisibility(View.GONE);
        retryBtn.setOnClickListener(v -> loadDetail());
        for (Button b : new Button[]{ resumeBtn, favBtn, parseBtn, infoBtn, retryBtn }) {
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, dp(40));
            blp.rightMargin = dp(8);
            actions.addView(b, blp);
        }
        info.addView(actions, new LinearLayout.LayoutParams(-1, dp(40)));
        root.addView(overview, new LinearLayout.LayoutParams(-1, dp(170)));

        lineScroll = new HorizontalScrollView(this);
        lineScroll.setHorizontalScrollBarEnabled(false);
        lineScroll.setVisibility(View.GONE);
        lineRow = TvUi.row(this);
        lineScroll.addView(lineRow, new HorizontalScrollView.LayoutParams(-2, -2));
        root.addView(lineScroll, new LinearLayout.LayoutParams(-1, dp(40)));

        groupScroll = new HorizontalScrollView(this);
        groupScroll.setHorizontalScrollBarEnabled(false);
        groupScroll.setVisibility(View.GONE);
        groupRow = TvUi.row(this);
        groupScroll.addView(groupRow, new HorizontalScrollView.LayoutParams(-2, -2));
        root.addView(groupScroll, new LinearLayout.LayoutParams(-1, dp(38)));

        statusView = TvUi.text(this, "正在读取播放线路与分集…", 13, TvUi.MUTED);
        statusView.setSingleLine();
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        root.addView(statusView, new LinearLayout.LayoutParams(-1, dp(24)));

        grid = new GridView(this);
        int width = getResources().getConfiguration().screenWidthDp;
        grid.setNumColumns(Math.max(4, Math.min(8, (width - 48) / 104)));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(8));
        grid.setVerticalSpacing(dp(8));
        TvUi.configureGrid(grid);
        adapter = new EpisodeAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> playAt(currentLineIndex, groupStart() + position));
        root.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);
        bindCover(fallbackPic, fallbackName);
    }

    private void bindCover(String url, String title) {
        posterSlot.removeAllViews();
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackground(TvUi.chipShape(this, 8, 0xff302a27));
        iv.setClipToOutline(true);
        TvPosterLoader.bind(iv, url, title);
        posterSlot.addView(iv, new LinearLayout.LayoutParams(-1, -1));
    }

    private void loadDetail() {
        final int ticket = ++generation;
        retryBtn.setVisibility(View.GONE);
        resumeBtn.setEnabled(false);
        statusView.setText("正在读取影片详情…");
        worker.execute(() -> {
            try {
                JSONObject st = store.getState();
                JSONObject loaded = engine.detail(siteKey, vodId);
                JSONObject hist = store.getHistoryItem(siteKey, vodId);
                boolean fav = checkFavorite(st, siteKey, vodId);
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    parses = st.optJSONArray("parses") == null ? new JSONArray() : st.optJSONArray("parses");
                    activeParseName = st.optString("activeParseName", "");
                    historyEntry = hist;
                    isFavorite = fav;
                    applyDetail(loaded);
                });
            } catch (Throwable err) {
                if (err instanceof OutOfMemoryError) throw (OutOfMemoryError) err;
                runOnUiThread(() -> {
                    if (!alive(ticket)) return;
                    String msg = TvUi.message(err);
                    statusView.setText(msg);
                    descView.setText(msg);
                    retryBtn.setVisibility(View.VISIBLE);
                    retryBtn.requestFocus();
                });
            }
        });
    }

    private static boolean checkFavorite(JSONObject state, String sk, String vid) {
        JSONArray favs = state == null ? null : state.optJSONArray("favorites");
        if (favs == null) return false;
        String target = sk + "::" + vid;
        for (int i = 0; i < favs.length(); i++) {
            JSONObject f = favs.optJSONObject(i);
            if (f != null && target.equals(f.optString("id", ""))) return true;
        }
        return false;
    }

    private void applyDetail(JSONObject loaded) {
        vod = loaded;
        String name = loaded.optString("vod_name", fallbackName);
        String pic = loaded.optString("vod_pic", fallbackPic);
        titleView.setText(name.isEmpty() ? "影片详情" : name);
        bindCover(pic, name);

        List<String> metaParts = new ArrayList<>();
        String typeName = loaded.optString("type_name", "").trim();
        String year = loaded.optString("vod_year", "").trim();
        String area = loaded.optString("vod_area", "").trim();
        String remarks = loaded.optString("vod_remarks", fallbackRemarks).trim();
        if (!typeName.isEmpty()) metaParts.add(typeName);
        if (!year.isEmpty()) metaParts.add(year);
        if (!area.isEmpty()) metaParts.add(area);
        if (!remarks.isEmpty()) metaParts.add(remarks);
        metaView.setText(metaParts.isEmpty() ? siteName : TextUtils.join(" · ", metaParts));

        String content = loaded.optString("vod_content", "").trim();
        descView.setText(content.isEmpty() ? "暂无剧情简介" : content);

        lines = loaded.optJSONArray("lines");
        if (lines == null) lines = new JSONArray();

        currentLineIndex = 0;
        if (historyEntry != null && lines.length() > 0) {
            String savedFlag = historyEntry.optString("flag", "");
            for (int i = 0; i < lines.length(); i++) {
                JSONObject ln = lines.optJSONObject(i);
                if (ln != null && savedFlag.equals(ln.optString("flag", ""))) {
                    currentLineIndex = i;
                    break;
                }
            }
        }

        favBtn.setText(isFavorite ? "已收藏" : "收藏");
        favBtn.setSelected(isFavorite);
        if (parses.length() > 0) {
            parseBtn.setText("解析：" + (activeParseName.isEmpty() ? "自动" : activeParseName));
            parseBtn.setVisibility(View.VISIBLE);
        } else {
            parseBtn.setVisibility(View.GONE);
        }

        int resumeEp = resolveResumeEpisode();
        episodeGroupIndex = currentEpisodes().length() > GROUP_SIZE ? resumeEp / GROUP_SIZE : 0;
        renderLines();
        renderGroups();
        adapter.notifyDataSetChanged();

        boolean hasPlayable = currentEpisodes().length() > 0;
        resumeBtn.setEnabled(hasPlayable);
        if (historyEntry != null && hasPlayable) {
            resumeBtn.setText("继续：" + historyEntry.optString("epName", "第" + (resumeEp + 1) + "集"));
        } else {
            resumeBtn.setText("立即播放");
        }
        statusView.setText(hasPlayable ? "共 " + lines.length() + " 条线路 · 当前线路 " + currentEpisodes().length() + " 集" : "该影片暂无可播放线路");
        resumeBtn.requestFocus();
    }

    private JSONArray currentEpisodes() {
        if (lines == null || currentLineIndex < 0 || currentLineIndex >= lines.length()) return new JSONArray();
        JSONObject ln = lines.optJSONObject(currentLineIndex);
        JSONArray eps = ln == null ? null : ln.optJSONArray("episodes");
        return eps == null ? new JSONArray() : eps;
    }

    private int resolveResumeEpisode() {
        JSONArray eps = currentEpisodes();
        if (eps.length() == 0) return 0;
        if (historyEntry != null) {
            int idx = historyEntry.optInt("epIndex", 0);
            if (idx >= 0 && idx < eps.length()) return idx;
        }
        return 0;
    }

    private void renderLines() {
        lineRow.removeAllViews();
        if (lines == null || lines.length() <= 1) {
            lineScroll.setVisibility(View.GONE);
            return;
        }
        for (int i = 0; i < lines.length(); i++) {
            JSONObject ln = lines.optJSONObject(i);
            if (ln == null) continue;
            JSONArray eps = ln.optJSONArray("episodes");
            int cnt = eps == null ? 0 : eps.length();
            Button btn = TvUi.button(this, ln.optString("flag", "线路" + (i + 1)) + " (" + cnt + ")");
            btn.setTextSize(13);
            btn.setMinHeight(dp(34));
            btn.setMinimumHeight(dp(34));
            btn.setPadding(dp(10), dp(3), dp(10), dp(3));
            btn.setSelected(i == currentLineIndex);
            final int idx = i;
            btn.setOnClickListener(v -> {
                currentLineIndex = idx;
                episodeGroupIndex = 0;
                renderLines();
                renderGroups();
                adapter.notifyDataSetChanged();
                statusView.setText("共 " + lines.length() + " 条线路 · 当前线路 " + currentEpisodes().length() + " 集");
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(34));
            lp.rightMargin = dp(6);
            lineRow.addView(btn, lp);
        }
        lineScroll.setVisibility(View.VISIBLE);
    }

    private int groupStart() {
        JSONArray eps = currentEpisodes();
        return eps.length() <= GROUP_SIZE ? 0 : episodeGroupIndex * GROUP_SIZE;
    }

    private int groupCount() {
        JSONArray eps = currentEpisodes();
        if (eps.length() <= GROUP_SIZE) return eps.length();
        return Math.max(0, Math.min(GROUP_SIZE, eps.length() - groupStart()));
    }

    private void renderGroups() {
        groupRow.removeAllViews();
        JSONArray eps = currentEpisodes();
        if (eps.length() <= GROUP_SIZE) {
            groupScroll.setVisibility(View.GONE);
            episodeGroupIndex = 0;
            return;
        }
        int groups = (eps.length() + GROUP_SIZE - 1) / GROUP_SIZE;
        episodeGroupIndex = Math.max(0, Math.min(episodeGroupIndex, groups - 1));
        for (int g = 0; g < groups; g++) {
            int start = g * GROUP_SIZE + 1;
            int end = Math.min(eps.length(), (g + 1) * GROUP_SIZE);
            Button btn = TvUi.button(this, start + "–" + end);
            btn.setTextSize(12);
            btn.setMinHeight(dp(32));
            btn.setMinimumHeight(dp(32));
            btn.setPadding(dp(9), dp(2), dp(9), dp(2));
            btn.setSelected(g == episodeGroupIndex);
            final int target = g;
            btn.setOnClickListener(v -> {
                episodeGroupIndex = target;
                renderGroups();
                adapter.notifyDataSetChanged();
                grid.setSelection(0);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(32));
            lp.rightMargin = dp(6);
            groupRow.addView(btn, lp);
        }
        groupScroll.setVisibility(View.VISIBLE);
    }

    private void toggleFavorite() {
        if (vod == null) return;
        worker.execute(() -> {
            try {
                JSONObject entry = new JSONObject()
                    .put("siteKey", siteKey)
                    .put("siteName", siteName)
                    .put("vodId", vodId)
                    .put("vodName", vod.optString("vod_name", fallbackName))
                    .put("vodPic", vod.optString("vod_pic_raw", vod.optString("vod_pic", fallbackPic)))
                    .put("vodRemarks", vod.optString("vod_remarks", fallbackRemarks));
                JSONObject nextState = store.toggleFavorite(entry);
                boolean nextFav = checkFavorite(nextState, siteKey, vodId);
                runOnUiThread(() -> {
                    if (destroyed || isFinishing()) return;
                    isFavorite = nextFav;
                    favBtn.setText(isFavorite ? "已收藏" : "收藏");
                    favBtn.setSelected(isFavorite);
                    Toast.makeText(this, isFavorite ? "已加入 TVBox 收藏" : "已取消收藏", Toast.LENGTH_SHORT).show();
                });
            } catch (Throwable err) {
                if (err instanceof OutOfMemoryError) throw (OutOfMemoryError) err;
                runOnUiThread(() -> TvUi.error(this, TvUi.message(err), null));
            }
        });
    }

    private void chooseParse() {
        List<String> labels = new ArrayList<>();
        List<String> names = new ArrayList<>();
        labels.add("自动解析（推荐）");
        names.add("");
        for (int i = 0; i < parses.length(); i++) {
            JSONObject p = parses.optJSONObject(i);
            if (p == null) continue;
            String n = p.optString("name", "");
            if (n.isEmpty()) continue;
            labels.add(n);
            names.add(n);
        }
        int sel = Math.max(0, names.indexOf(activeParseName));
        new AlertDialog.Builder(this).setTitle("选择 TVBox 解析接口")
            .setSingleChoiceItems(labels.toArray(new String[0]), sel, (d, which) -> {
                d.dismiss();
                String picked = names.get(which);
                activeParseName = picked;
                parseBtn.setText("解析：" + (picked.isEmpty() ? "自动" : picked));
                worker.execute(() -> { try { store.selectParse(picked); } catch (Exception ignored) {} });
            }).setNegativeButton("取消", null).show();
    }

    private void showFullInfo() {
        if (vod == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append("片名：").append(vod.optString("vod_name", fallbackName)).append("\n");
        sb.append("来源：").append(siteName).append("\n");
        if (!vod.optString("type_name", "").isEmpty()) sb.append("分类：").append(vod.optString("type_name")).append("\n");
        if (!vod.optString("vod_year", "").isEmpty()) sb.append("年份：").append(vod.optString("vod_year")).append("\n");
        if (!vod.optString("vod_area", "").isEmpty()) sb.append("地区：").append(vod.optString("vod_area")).append("\n");
        if (!vod.optString("vod_remarks", "").isEmpty()) sb.append("状态：").append(vod.optString("vod_remarks")).append("\n");
        if (!vod.optString("vod_director", "").isEmpty()) sb.append("导演：").append(vod.optString("vod_director")).append("\n");
        if (!vod.optString("vod_actor", "").isEmpty()) sb.append("主演：").append(vod.optString("vod_actor")).append("\n");
        sb.append("\n简介：\n").append(vod.optString("vod_content", "暂无剧情简介"));
        ScrollView scroll = new ScrollView(this);
        TextView tv = TvUi.text(this, sb.toString(), 15, TvUi.TEXT);
        tv.setPadding(dp(24), dp(12), dp(24), dp(12));
        scroll.addView(tv);
        new AlertDialog.Builder(this).setTitle("影片详细信息")
            .setView(scroll).setPositiveButton("关闭", null).show();
    }

    @androidx.media3.common.util.UnstableApi
    private void playAt(int lineIndex, int epIndex) {
        if (vod == null || lines == null || lineIndex < 0 || lineIndex >= lines.length()) return;
        JSONArray eps = currentEpisodes();
        if (epIndex < 0 || epIndex >= eps.length()) return;
        try {
            JSONObject payload = new JSONObject()
                .put("siteKey", siteKey)
                .put("siteName", siteName)
                .put("vodId", vod.optString("vod_id", vodId))
                .put("vodName", vod.optString("vod_name", fallbackName))
                .put("vodPic", vod.optString("vod_pic_raw", vod.optString("vod_pic", fallbackPic)))
                .put("typeName", vod.optString("type_name", ""))
                .put("vodYear", vod.optString("vod_year", ""))
                .put("vodArea", vod.optString("vod_area", ""))
                .put("vodRemarks", vod.optString("vod_remarks", ""))
                .put("vodDirector", vod.optString("vod_director", ""))
                .put("vodActor", vod.optString("vod_actor", ""))
                .put("vodContent", vod.optString("vod_content", ""))
                .put("lines", lines)
                .put("lineIndex", lineIndex)
                .put("epIndex", epIndex)
                .put("parseName", activeParseName);
            String launchId = TvBoxPlayerActivity.stashLaunchPayload(payload);
            Intent intent = new Intent(this, TvBoxPlayerActivity.class);
            intent.putExtra("launchId", launchId);
            TvPlay.launch(this, intent);
        } catch (JSONException err) {
            TvUi.error(this, TvUi.message(err), null);
        }
    }

    private final class EpisodeAdapter extends BaseAdapter {
        @Override public int getCount() { return groupCount(); }
        @Override public Object getItem(int p) { return currentEpisodes().optJSONObject(groupStart() + p); }
        @Override public long getItemId(int p) { return groupStart() + p; }
        @Override public View getView(int position, View convert, ViewGroup parent) {
            int global = groupStart() + position;
            TextView tv = convert instanceof TextView ? (TextView) convert : new TextView(TvBoxDetailActivity.this);
            tv.setGravity(Gravity.CENTER);
            tv.setTextSize(13);
            tv.setTextColor(TvUi.TEXT);
            tv.setMaxLines(2);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setBackground(TvUi.focusSurface(6, TvBoxDetailActivity.this));
            tv.setPadding(dp(4), dp(6), dp(4), dp(6));
            tv.setLayoutParams(new AbsListView.LayoutParams(-1, dp(50)));
            tv.setFocusable(false);
            tv.setClickable(false);
            JSONObject ep = currentEpisodes().optJSONObject(global);
            String name = ep == null ? ("第" + (global + 1) + "集") : ep.optString("name", "第" + (global + 1) + "集");
            boolean viewed = historyEntry != null && historyEntry.optInt("epIndex", -1) == global;
            tv.setText(viewed ? name + "\n续看" : name);
            tv.setSelected(viewed);
            return tv;
        }
    }

    @Override protected void onResume() {
        super.onResume();
        TvBoxHook.onActivityResumed(this);
        if (vod != null) {
            worker.execute(() -> {
                JSONObject hist = store.getHistoryItem(siteKey, vodId);
                runOnUiThread(() -> {
                    if (destroyed || isFinishing()) return;
                    historyEntry = hist;
                    if (historyEntry != null && currentEpisodes().length() > 0) {
                        resumeBtn.setText("继续：" + historyEntry.optString("epName", "第" + (resolveResumeEpisode() + 1) + "集"));
                    }
                    adapter.notifyDataSetChanged();
                });
            });
        }
    }

    @Override protected void onPause() {
        TvBoxHook.onActivityPaused(this);
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        generation++;
        worker.shutdownNow();
        super.onDestroy();
    }
}
