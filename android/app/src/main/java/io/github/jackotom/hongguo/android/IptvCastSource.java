package io.github.jackotom.hongguo.android;

import android.content.Context;
import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** DlnaSession.Source adapter for live IPTV channels (both DLNA and Browser Cast).
 *  Tries preferred line first and falls back across backup lines automatically.
 *  Records watch state exclusively in IptvStore (never LibraryStore or SourceHistoryStore). */
final class IptvCastSource implements DlnaSession.Source {
    private final Context context;
    private final String sourceId;
    private final List<JSONObject> channels;
    private final int preferredLine;
    private final java.util.concurrent.atomic.AtomicBoolean firstPrepare = new java.util.concurrent.atomic.AtomicBoolean(true);
    private volatile IptvCastProxy.Entry lastEntry;
    private volatile String lastStage = "尚未开始";

    IptvCastSource(Context context, JSONObject series, List<JSONObject> channels) throws IOException {
        this.context = context.getApplicationContext();
        this.channels = channels;
        String sid = series == null ? "" : series.optString("seriesId", "");
        if (!sid.startsWith("iptv:") || sid.length() <= 5) throw new IOException("直播订阅标识无效");
        this.sourceId = sid.substring(5);
        this.preferredLine = Math.max(0, series.optInt("seasonIndex", 0));
    }

    @Override public DlnaSession.Prepared prepare(int position, String quality, BooleanSupplier alive) throws Exception {
        if (position < 0 || position >= channels.size()) throw new IOException("直播频道位置无效");
        JSONObject item = channels.get(position);
        String channelId = item.optString("vid", "");
        int index = item.optInt("index", position + 1);
        IptvStore store = IptvStore.shared(context);
        IptvStore.ChannelRecord channel = store.findChannel(sourceId, channelId);
        if (channel == null || channel.lines.isEmpty()) throw new IOException("未找到该直播频道或无线路");

        int total = channel.lines.size();
        int start = firstPrepare.compareAndSet(true, false) ? (preferredLine % total) : 0;
        IOException lastError = null;
        for (int offset = 0; offset < total; offset++) {
            if (alive != null && !alive.getAsBoolean()) throw new IOException("直播投屏已取消");
            int lineIdx = (start + offset) % total;
            IptvParser.Line line = channel.lines.get(lineIdx);
            lastStage = "正在连接 " + channel.name + "（线路 " + (lineIdx + 1) + "/" + total + "）";
            try {
                IptvCastProxy.Entry entry = IptvCastProxy.open(line, alive);
                lastEntry = entry;
                lastStage = channel.name + " · 线路 " + (lineIdx + 1) + "/" + total + "（" + (entry.hls ? "HLS 实时代理" : "TS 实时直推") + "）";
                store.recordWatch(sourceId, channel, lineIdx);
                return DlnaSession.Prepared.forProxy(entry, channel.name, "直播", index, entry::retain, entry::release);
            } catch (IOException error) {
                lastError = error;
            }
        }
        throw lastError != null ? lastError : new IOException("该频道全部线路均无法连接");
    }

    @Override public void confirmed(int position, long progressMs, boolean cleanup) {
        // Watch record already persisted on prepare; never touch Hongguo LibraryStore.
    }

    @Override public void progress(int position, long progressMs, long durationMs) {
        // Live streams have no seekable resume position.
    }

    String diagnostics() {
        IptvCastProxy.Entry current = lastEntry;
        return "IPTV 直播投屏：阶段=" + lastStage + (current == null ? "" : "\n" + current.diagnostics());
    }
}
