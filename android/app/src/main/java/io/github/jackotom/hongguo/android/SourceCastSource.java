package io.github.jackotom.hongguo.android;

import android.content.Context;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** Shared DlnaSession.Source adapter for the 21 external sources (both DLNA and Browser Cast).
 *  Supports streaming LAN proxy mode (default) and optional TS->MP4 compatibility remux mode.
 *  Strictly writes watch progress only to SourceHistoryStore, never Hongguo's LibraryStore. */
final class SourceCastSource implements DlnaSession.Source {
    static final String MODE_PROXY = "proxy";
    static final String MODE_MP4 = "mp4";
    private static final class Selection {
        final int moduleVariant;
        final int preferredHlsHeight;
        Selection(int moduleVariant, int preferredHlsHeight) {
            this.moduleVariant = moduleVariant;
            this.preferredHlsHeight = preferredHlsHeight;
        }
    }
    private static final Map<String, Selection> REMEMBERED_SELECTIONS = new ConcurrentHashMap<>();
    private final Context context;
    private final JSONObject series;
    private final List<JSONObject> episodes;
    private final String sourceId;
    private final String rawSeriesId;
    private final boolean dlna;
    private final String mode;
    private final int preferredModuleVariant;
    private final int preferredHlsHeight;
    private volatile SourceCastProxy.Entry lastEntry;
    private volatile String lastStage = "尚未开始";

    static void rememberSelection(String compositeSeriesId, int moduleVariant, int preferredHlsHeight) {
        if (compositeSeriesId == null || compositeSeriesId.isEmpty()) return;
        if (REMEMBERED_SELECTIONS.size() > 64) REMEMBERED_SELECTIONS.clear();
        REMEMBERED_SELECTIONS.put(compositeSeriesId, new Selection(moduleVariant, Math.max(0, preferredHlsHeight)));
    }

    SourceCastSource(Context context, JSONObject series, List<JSONObject> episodes, boolean dlna, String mode) throws IOException {
        this.context = context.getApplicationContext();
        this.series = series;
        this.episodes = episodes;
        this.dlna = dlna;
        this.mode = MODE_MP4.equals(mode) ? MODE_MP4 : MODE_PROXY;
        String composite = series.optString("seriesId", "");
        String[] parts = SourceHistoryStore.splitKey(composite);
        if (parts == null) throw new IOException("外部影视来源剧集标识无效");
        this.sourceId = parts[0];
        this.rawSeriesId = parts[1];
        Selection sel = REMEMBERED_SELECTIONS.get(composite);
        this.preferredModuleVariant = sel == null ? -1 : sel.moduleVariant;
        this.preferredHlsHeight = sel == null ? 0 : sel.preferredHlsHeight;
    }

    static String readMode(Context context) {
        String raw = context.getApplicationContext().getSharedPreferences("hongguo.cast", Context.MODE_PRIVATE)
            .getString("externalCastMode", MODE_PROXY);
        return MODE_MP4.equals(raw) ? MODE_MP4 : MODE_PROXY;
    }

    static void saveMode(Context context, String mode) {
        String clean = MODE_MP4.equals(mode) ? MODE_MP4 : MODE_PROXY;
        context.getApplicationContext().getSharedPreferences("hongguo.cast", Context.MODE_PRIVATE)
            .edit().putString("externalCastMode", clean).apply();
    }

    @Override public DlnaSession.Prepared prepare(int position, String quality, BooleanSupplier alive) throws Exception {
        if (position < 0 || position >= episodes.size()) throw new IOException("外源分集位置无效");
        JSONObject episode = episodes.get(position);
        String episodeId = episode.optString("vid", "");
        int index = episode.optInt("index", position + 1);
        String title = series.optString("title", "外源影视") + " · 第 " + index + " 集";
        lastStage = "正在向 " + sourceId + " 解析第 " + index + " 集";
        SourcePlaybackSessions.Session session = SourceService.shared(context)
            .openCastSession(sourceId, rawSeriesId, episodeId, preferredModuleVariant, alive);
        if (preferredHlsHeight > 0) session.setPreferredHlsHeight(preferredHlsHeight);
        SourceCastProxy.Entry entry = null;
        boolean handedOff = false;
        try {
            lastStage = "正在校验外源媒体清单";
            entry = SourceCastProxy.prepare(session, alive);
            lastEntry = entry;
            if (MODE_MP4.equals(mode) && entry.hls) {
                lastStage = "正在下载并转封装 MP4（兼容模式）";
                long cap = dlna ? SourceCastRemuxer.DLNA_MAX_BYTES : SourceCastRemuxer.BROWSER_MAX_BYTES;
                SourceCastRemuxer.CachedMp4 mp4 = SourceCastRemuxer.prepare(
                    context, series.optString("seriesId", ""), episodeId, entry, cap, alive);
                entry.revoke();
                lastStage = "MP4 兼容文件已就绪";
                DlnaSession.Prepared prepared = new DlnaSession.Prepared(mp4.file, title, "auto", index, mp4.retain, mp4.release);
                handedOff = true;
                return prepared;
            }
            lastStage = entry.hls ? "HLS 代理直投已就绪" : "MP4 代理直投已就绪";
            DlnaSession.Prepared prepared = DlnaSession.Prepared.forProxy(entry, title, "auto", index, entry::retain, entry::release);
            handedOff = true;
            return prepared;
        } finally {
            if (!handedOff) {
                if (entry != null) entry.revoke();
                else session.closeSession();
            }
        }
    }

    @Override public void confirmed(int position, long progressMs, boolean cleanup) {
        progress(position, progressMs, 0L);
    }

    @Override public void progress(int position, long progressMs, long durationMs) {
        if (position < 0 || position >= episodes.size()) return;
        JSONObject episode = episodes.get(position);
        SourceHistoryStore.record(context, series, episode, Math.max(0L, progressMs), Math.max(0L, durationMs));
    }

    @Override public void close() {
        SourceCastRemuxer.pruneIdle(context);
    }

    String diagnostics() {
        SourceCastProxy.Entry current = lastEntry;
        return "外源投屏：来源=" + sourceId + "；模式=" + (MODE_MP4.equals(mode) ? "转 MP4 兼容" : "代理直投")
            + "；阶段=" + lastStage
            + (current == null ? "" : "\n" + current.diagnostics());
    }
}
