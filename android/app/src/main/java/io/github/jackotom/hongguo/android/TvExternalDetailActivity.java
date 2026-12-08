package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Native Android TV detail page for the 25 external video sources.
 *  Loads encrypted/Referer-protected covers via TvPosterLoader, supports multi-line selection,
 *  30-episode grouping, isolated SourceHistoryStore resume, and launches PlayerActivity via SourceMediaProxy. */
public class TvExternalDetailActivity extends Activity {
    private static final int GROUP_SIZE = 30;
    private final Handler main = new Handler(Looper.getMainLooper());

    private SourceService service;
    private String sourceId = "", sourceName = "", seriesId = "", fallbackTitle = "", fallbackCover = "";
    private JSONObject detail;
    private final List<JSONObject> episodes = new ArrayList<>();
    private final List<JSONObject> lineOptions = new ArrayList<>();
    private String selectedLineId = "";
    private JSONObject historyEntry;
    private int episodeGroupIndex;
    private int generation;
    private boolean playBusy;
    private boolean destroyed;

    private TextView titleView, metaView, descView, statusView;
    private LinearLayout posterSlot, episodeGroups;
    private HorizontalScrollView groupScroll;
    private Button resumeBtn, favBtn, lineBtn, moreBtn, retryBtn;
    private GridView grid;
    private BaseAdapter adapter;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TvUi.prepareWindow(this);
        service = SourceService.shared(this);
        sourceId = safeExtra("sourceId");
        sourceName = safeExtra("sourceName");
        seriesId = safeExtra("seriesId");
        fallbackTitle = safeExtra("title");
        fallbackCover = safeExtra("coverUrl");
        buildUi();
        loadDetail();
    }

    private String safeExtra(String key) {
        String v = getIntent().getStringExtra(key);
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
        titleView = TvUi.heading(this, fallbackTitle.isEmpty() ? "正在读取影片…" : fallbackTitle, 20);
        titleView.setSingleLine();
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1f);
        tlp.leftMargin = dp(12);
        heading.addView(titleView, tlp);
        TextView srcTag = TvUi.text(this, sourceName, 14, TvUi.MUTED);
        heading.addView(srcTag, new LinearLayout.LayoutParams(-2, -2));
        root.addView(heading, new LinearLayout.LayoutParams(-1, dp(44)));

        LinearLayout overview = TvUi.row(this);
        overview.setPadding(0, dp(8), 0, dp(8));
        posterSlot = new LinearLayout(this);
        posterSlot.setGravity(Gravity.CENTER);
        posterSlot.setBackground(TvUi.chipShape(this, 10, TvUi.SURFACE));
        overview.addView(posterSlot, new LinearLayout.LayoutParams(dp(116), dp(156)));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, -1, 1f);
        ilp.leftMargin = dp(16);
        overview.addView(info, ilp);

        metaView = TvUi.text(this, sourceName, 14, TvUi.MUTED);
        metaView.setSingleLine();
        metaView.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(metaView, new LinearLayout.LayoutParams(-1, -2));

        descView = TvUi.text(this, "正在读取外部来源详情…", 13, TvUi.MUTED);
        descView.setMaxLines(3);
        descView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, 0, 1f);
        dlp.topMargin = dp(6);
        info.addView(descView, dlp);

        LinearLayout actions = TvUi.row(this);
        resumeBtn = TvUi.button(this, "开始观看");
        resumeBtn.setSelected(true);
        resumeBtn.setOnClickListener(v -> playEpisode(resolveResumeIndex()));
        favBtn = TvUi.button(this, "收藏");
        favBtn.setOnClickListener(v -> toggleFavorite());
        lineBtn = TvUi.button(this, "线路：默认");
        lineBtn.setVisibility(View.GONE);
        lineBtn.setOnClickListener(v -> chooseLine());
        moreBtn = TvUi.button(this, "完整简介");
        moreBtn.setOnClickListener(v -> showFullDescription());
        retryBtn = TvUi.button(this, "重新加载");
        retryBtn.setVisibility(View.GONE);
        retryBtn.setOnClickListener(v -> loadDetail());
        for (Button b : new Button[]{ resumeBtn, favBtn, lineBtn, moreBtn, retryBtn }) {
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, dp(40));
            blp.rightMargin = dp(8);
            actions.addView(b, blp);
        }
        info.addView(actions, new LinearLayout.LayoutParams(-1, dp(40)));
        root.addView(overview, new LinearLayout.LayoutParams(-1, dp(170)));

        groupScroll = new HorizontalScrollView(this);
        groupScroll.setHorizontalScrollBarEnabled(false);
        groupScroll.setVisibility(View.GONE);
        episodeGroups = TvUi.row(this);
        groupScroll.addView(episodeGroups, new HorizontalScrollView.LayoutParams(-2, -2));
        root.addView(groupScroll, new LinearLayout.LayoutParams(-1, dp(40)));

        statusView = TvUi.text(this, "正在加载分集…", 13, TvUi.MUTED);
        statusView.setSingleLine();
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        root.addView(statusView, new LinearLayout.LayoutParams(-1, dp(24)));

        grid = new GridView(this);
        int width = getResources().getConfiguration().screenWidthDp;
        grid.setNumColumns(Math.max(4, Math.min(8, (width - 48) / 100)));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(8));
        grid.setVerticalSpacing(dp(8));
        TvUi.configureGrid(grid);
        adapter = new EpisodeAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> playEpisode(groupStart() + position));
        root.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);
        bindCover(fallbackCover, fallbackTitle);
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
        statusView.setText("正在读取分集详情…");
        try {
            JSONObject req = new JSONObject()
                .put("operation", "detail")
                .put("sourceId", sourceId)
                .put("seriesId", seriesId);
            service.submit(req, new SourceService.Reply() {
                @Override public void success(Object result, String playbackSession) {
                    main.post(() -> {
                        if (!alive(ticket)) return;
                        JSONObject data = result instanceof JSONObject ? (JSONObject) result : null;
                        if (data == null) {
                            statusView.setText("详情返回为空");
                            retryBtn.setVisibility(View.VISIBLE);
                            return;
                        }
                        applyDetail(data);
                    });
                }
                @Override public void failure(String code, String message) {
                    main.post(() -> {
                        if (!alive(ticket)) return;
                        statusView.setText(message);
                        descView.setText(message);
                        retryBtn.setVisibility(View.VISIBLE);
                        retryBtn.requestFocus();
                    });
                }
            });
        } catch (JSONException ignored) {}
    }

    private void applyDetail(JSONObject data) {
        detail = data;
        String title = data.optString("title", fallbackTitle);
        String cover = data.optString("coverUrl", data.optString("cover", fallbackCover));
        titleView.setText(title.isEmpty() ? "影片详情" : title);
        bindCover(cover, title);
        String desc = data.optString("description", "").trim();
        descView.setText(desc.isEmpty() ? "暂无简介" : desc);

        episodes.clear();
        lineOptions.clear();
        Map<String, JSONObject> uniqueLines = new LinkedHashMap<>();
        JSONArray eps = data.optJSONArray("episodes");
        if (eps != null) {
            for (int i = 0; i < eps.length(); i++) {
                JSONObject ep = eps.optJSONObject(i);
                if (ep == null) continue;
                episodes.add(ep);
                JSONArray lo = ep.optJSONArray("lineOptions");
                if (lo != null) {
                    for (int j = 0; j < lo.length(); j++) {
                        JSONObject opt = lo.optJSONObject(j);
                        if (opt == null) continue;
                        String lid = opt.optString("id", "");
                        if (!lid.isEmpty() && !uniqueLines.containsKey(lid)) uniqueLines.put(lid, opt);
                    }
                }
            }
        }
        lineOptions.addAll(uniqueLines.values());
        if (!lineOptions.isEmpty()) {
            if (selectedLineId.isEmpty() || !uniqueLines.containsKey(selectedLineId)) {
                selectedLineId = lineOptions.get(0).optString("id", "");
            }
            updateLineButton();
            lineBtn.setVisibility(View.VISIBLE);
        } else {
            selectedLineId = "";
            lineBtn.setVisibility(View.GONE);
        }

        metaView.setText(sourceName + " · 共 " + episodes.size() + " 集" + (lineOptions.size() > 1 ? " · " + lineOptions.size() + " 条线路" : ""));
        refreshHistoryState();
        refreshFavoriteButton();
        int resumePos = resolveResumeIndex();
        episodeGroupIndex = episodes.size() > GROUP_SIZE ? resumePos / GROUP_SIZE : 0;
        renderEpisodeGroups();
        adapter.notifyDataSetChanged();
        resumeBtn.setEnabled(!episodes.isEmpty());
        statusView.setText(episodes.isEmpty() ? "该片暂无可播分集" : "选集 · 按确认键开始播放（进度独立保存，不混入红果剧库）");
        resumeBtn.requestFocus();
    }

    private void refreshFavoriteButton() {
        if (favBtn == null) return;
        String rawId = detail != null ? detail.optString("seriesId", seriesId) : seriesId;
        boolean fav = SourceFavoritesStore.isFavorite(this, sourceId + ":" + rawId);
        favBtn.setText(fav ? "★ 已收藏" : "☆ 收藏");
        favBtn.setSelected(fav);
    }

    private void toggleFavorite() {
        String rawId = detail != null ? detail.optString("seriesId", seriesId) : seriesId;
        String title = detail != null ? detail.optString("title", fallbackTitle) : fallbackTitle;
        String cover = detail != null ? detail.optString("coverUrl", detail.optString("cover", fallbackCover)) : fallbackCover;
        SourceFavoritesStore.toggle(this, sourceId, rawId, title, cover, episodes.size());
        boolean fav = SourceFavoritesStore.isFavorite(this, sourceId + ":" + rawId);
        refreshFavoriteButton();
        Toast.makeText(this, fav ? "已加入外源收藏" : "已取消外源收藏", Toast.LENGTH_SHORT).show();
    }

    private void refreshHistoryState() {
        historyEntry = null;
        String key = sourceId + ":" + (detail != null ? detail.optString("seriesId", seriesId) : seriesId);
        JSONArray hist = SourceHistoryStore.list(this);
        for (int i = 0; i < hist.length(); i++) {
            JSONObject row = hist.optJSONObject(i);
            if (row != null && key.equals(row.optString("key", ""))) {
                historyEntry = row;
                break;
            }
        }
        int idx = resolveResumeIndex();
        if (historyEntry != null && idx >= 0 && idx < episodes.size()) {
            resumeBtn.setText("继续第 " + episodes.get(idx).optInt("index", idx + 1) + " 集");
        } else {
            resumeBtn.setText("开始观看");
        }
    }

    private int resolveResumeIndex() {
        if (episodes.isEmpty()) return 0;
        if (historyEntry != null) {
            String epId = historyEntry.optString("episodeId", "");
            for (int i = 0; i < episodes.size(); i++) {
                if (epId.equals(episodes.get(i).optString("episodeId", ""))) return i;
            }
            int savedIndex = historyEntry.optInt("episodeIndex", 1);
            for (int i = 0; i < episodes.size(); i++) {
                if (episodes.get(i).optInt("index", i + 1) == savedIndex) return i;
            }
        }
        return 0;
    }

    private void updateLineButton() {
        String label = "默认";
        for (JSONObject opt : lineOptions) {
            if (selectedLineId.equals(opt.optString("id", ""))) {
                label = opt.optString("label", opt.optString("name", selectedLineId));
                break;
            }
        }
        lineBtn.setText("线路：" + label);
    }

    private void chooseLine() {
        if (lineOptions.isEmpty()) return;
        String[] labels = new String[lineOptions.size()];
        int sel = 0;
        for (int i = 0; i < lineOptions.size(); i++) {
            JSONObject opt = lineOptions.get(i);
            labels[i] = opt.optString("label", opt.optString("name", "线路 " + (i + 1)));
            if (selectedLineId.equals(opt.optString("id", ""))) sel = i;
        }
        new AlertDialog.Builder(this).setTitle("选择播放线路")
            .setSingleChoiceItems(labels, sel, (d, which) -> {
                d.dismiss();
                selectedLineId = lineOptions.get(which).optString("id", "");
                updateLineButton();
            }).setNegativeButton("取消", null).show();
    }

    private int groupStart() {
        return episodes.size() <= GROUP_SIZE ? 0 : episodeGroupIndex * GROUP_SIZE;
    }

    private int groupCount() {
        if (episodes.isEmpty()) return 0;
        if (episodes.size() <= GROUP_SIZE) return episodes.size();
        return Math.max(0, Math.min(GROUP_SIZE, episodes.size() - groupStart()));
    }

    private void renderEpisodeGroups() {
        episodeGroups.removeAllViews();
        if (episodes.size() <= GROUP_SIZE) {
            groupScroll.setVisibility(View.GONE);
            episodeGroupIndex = 0;
            return;
        }
        int groups = (episodes.size() + GROUP_SIZE - 1) / GROUP_SIZE;
        episodeGroupIndex = Math.max(0, Math.min(episodeGroupIndex, groups - 1));
        for (int g = 0; g < groups; g++) {
            int start = g * GROUP_SIZE + 1;
            int end = Math.min(episodes.size(), (g + 1) * GROUP_SIZE);
            Button btn = TvUi.button(this, start + "–" + end);
            btn.setTextSize(13);
            btn.setMinHeight(dp(34));
            btn.setMinimumHeight(dp(34));
            btn.setPadding(dp(10), dp(3), dp(10), dp(3));
            btn.setSelected(g == episodeGroupIndex);
            final int target = g;
            btn.setOnClickListener(v -> {
                episodeGroupIndex = target;
                renderEpisodeGroups();
                adapter.notifyDataSetChanged();
                grid.setSelection(0);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(34));
            lp.rightMargin = dp(6);
            episodeGroups.addView(btn, lp);
        }
        groupScroll.setVisibility(View.VISIBLE);
    }

    private void playEpisode(int position) {
        if (playBusy || detail == null || position < 0 || position >= episodes.size()) return;
        JSONObject ep = episodes.get(position);
        if (!ep.optBoolean("playable", true)) {
            Toast.makeText(this, "该分集暂不可播", Toast.LENGTH_SHORT).show();
            return;
        }
        final String epId = ep.optString("episodeId", "");
        final int epIndex = ep.optInt("index", position + 1);
        final String rawSid = detail.optString("seriesId", seriesId);
        if (epId.isEmpty()) return;

        playBusy = true;
        resumeBtn.setEnabled(false);
        statusView.setText("正在解析第 " + epIndex + " 集播放地址…");
        final int ticket = generation;
        try {
            JSONObject req = new JSONObject()
                .put("operation", "play")
                .put("sourceId", sourceId)
                .put("seriesId", rawSid)
                .put("episodeId", epId);
            if (!selectedLineId.isEmpty() && selectedLineId.matches("(?:0|[1-9][0-9]?)")) {
                req.put("variant", selectedLineId);
            }
            service.submit(req, new SourceService.Reply() {
                @Override public void success(Object result, String session) {
                    main.post(() -> {
                        if (!alive(ticket)) {
                            if (session != null) SourcePlaybackSessions.close(session);
                            return;
                        }
                        playBusy = false;
                        resumeBtn.setEnabled(true);
                        if (session == null || !SourcePlaybackSessions.isPending(session)) {
                            statusView.setText("播放通道已取消，请重试");
                            return;
                        }
                        try {
                            String playbackUrl = SourceMediaProxy.openBySessionId(session);
                            String compositeSid = sourceId + ":" + rawSid;
                            String cover = detail.optString("coverUrl", detail.optString("cover", fallbackCover));
                            JSONObject seriesObj = new JSONObject()
                                .put("seriesId", compositeSid)
                                .put("title", detail.optString("title", fallbackTitle))
                                .put("coverUrl", cover)
                                .put("episodeCount", episodes.size());
                            JSONObject epObj = new JSONObject()
                                .put("vid", epId)
                                .put("index", epIndex);
                            JSONArray queue = new JSONArray();
                            for (int i = 0; i < episodes.size(); i++) {
                                JSONObject item = episodes.get(i);
                                if (!item.optBoolean("playable", true)) continue;
                                queue.put(new JSONObject()
                                    .put("vid", item.optString("episodeId", ""))
                                    .put("index", item.optInt("index", i + 1)));
                            }
                            JSONObject info = new JSONObject()
                                .put("url", playbackUrl)
                                .put("vid", epId)
                                .put("seriesId", compositeSid)
                                .put("source", "source")
                                .put("requestedQuality", "auto");
                            PlaybackSources.Plan plan = PlaybackSources.registerInitial(info, compositeSid, epId, "auto");
                            JSONObject launchParams = new JSONObject()
                                .put("quality", "auto")
                                .put("playInfo", plan.json());
                            statusView.setText("已打开播放器 · 第 " + epIndex + " 集");
                            TvPlay.launch(TvExternalDetailActivity.this,
                                PlayLauncher.build(TvExternalDetailActivity.this, seriesObj, epObj, queue, plan.url, false, launchParams));
                        } catch (Exception err) {
                            SourcePlaybackSessions.close(session);
                            statusView.setText("播放启动失败：" + TvUi.message(err));
                            TvUi.error(TvExternalDetailActivity.this, TvUi.message(err), () -> playEpisode(position));
                        }
                    });
                }
                @Override public void failure(String code, String message) {
                    main.post(() -> {
                        if (!alive(ticket)) return;
                        playBusy = false;
                        resumeBtn.setEnabled(true);
                        statusView.setText("第 " + epIndex + " 集解析失败：" + message);
                        TvUi.error(TvExternalDetailActivity.this, message, () -> playEpisode(position));
                    });
                }
            });
        } catch (JSONException ignored) {
            playBusy = false;
            resumeBtn.setEnabled(true);
        }
    }

    private void showFullDescription() {
        if (detail == null) return;
        ScrollView scroll = new ScrollView(this);
        TextView tv = TvUi.text(this, detail.optString("description", "暂无简介"), 15, TvUi.TEXT);
        tv.setPadding(dp(24), dp(12), dp(24), dp(12));
        scroll.addView(tv);
        new AlertDialog.Builder(this).setTitle(detail.optString("title", "剧情简介"))
            .setView(scroll).setPositiveButton("关闭", null).show();
    }

    private final class EpisodeAdapter extends BaseAdapter {
        @Override public int getCount() { return groupCount(); }
        @Override public Object getItem(int p) { return episodes.get(groupStart() + p); }
        @Override public long getItemId(int p) { return groupStart() + p; }
        @Override public View getView(int position, View convert, ViewGroup parent) {
            int global = groupStart() + position;
            TextView tv = convert instanceof TextView ? (TextView) convert : new TextView(TvExternalDetailActivity.this);
            tv.setGravity(Gravity.CENTER);
            tv.setTextSize(13);
            tv.setTextColor(TvUi.TEXT);
            tv.setMaxLines(2);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setBackground(TvUi.focusSurface(6, TvExternalDetailActivity.this));
            tv.setPadding(dp(4), dp(6), dp(4), dp(6));
            tv.setLayoutParams(new AbsListView.LayoutParams(-1, dp(50)));
            tv.setFocusable(false);
            tv.setClickable(false);
            JSONObject ep = episodes.get(global);
            String label = ep.optString("title", "").trim();
            if (label.isEmpty()) label = "第 " + ep.optInt("index", global + 1) + " 集";
            boolean viewed = historyEntry != null && ep.optString("episodeId", "").equals(historyEntry.optString("episodeId", ""));
            tv.setText(viewed ? label + "\n续看" : label);
            tv.setSelected(viewed);
            return tv;
        }
    }

    @Override protected void onResume() {
        super.onResume();
        TvBoxHook.onActivityResumed(this);
        if (detail != null) {
            refreshHistoryState();
            refreshFavoriteButton();
            adapter.notifyDataSetChanged();
        }
    }

    @Override protected void onPause() {
        TvBoxHook.onActivityPaused(this);
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        generation++;
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
