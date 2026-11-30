package io.github.jackotom.hongguo.android;

import android.content.Context;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** DlnaSession.Source adapter for live IPTV channels (both DLNA and Browser Cast).
 *  Tries preferred line first (with live line-switching support during active casting)
 *  and falls back across backup lines automatically.
 *  Records watch state exclusively in IptvStore (never LibraryStore or SourceHistoryStore). */
final class IptvCastSource implements DlnaSession.Source {
    private final IptvStore store;
    private final IptvCastProxy.Upstream upstream;
    private final String sourceId;
    private final List<JSONObject> channels;
    private final int initialPreferredLine;
    private final AtomicBoolean firstPrepare = new AtomicBoolean(true);
    private final ConcurrentHashMap<Integer, Integer> preferredLines = new ConcurrentHashMap<>();
    private volatile IptvCastProxy.Entry lastEntry;
    private volatile String lastStage = "尚未开始";
    private volatile String activeChannelId = "";
    private volatile int activeQueuePos = -1;
    private volatile int activeLineIndex = -1;
    private volatile int activeLineCount;

    IptvCastSource(Context context, JSONObject series, List<JSONObject> channels) throws IOException {
        this(IptvStore.shared(context), null, series, channels);
    }

    /** Package-private constructor for offline unit tests. */
    IptvCastSource(IptvStore store, IptvCastProxy.Upstream upstream, JSONObject series, List<JSONObject> channels) throws IOException {
        if (store == null) throw new IOException("直播数据存储无效");
        this.store = store;
        this.upstream = upstream;
        this.channels = channels;
        String sid = series == null ? "" : series.optString("seriesId", "");
        if (!sid.startsWith("iptv:") || sid.length() <= 5) throw new IOException("直播订阅标识无效");
        this.sourceId = sid.substring(5);
        this.initialPreferredLine = Math.max(0, series.optInt("seasonIndex", 0));
    }

    void setPreferredLine(int queuePosition, int lineIndex) {
        if (queuePosition < 0 || queuePosition >= channels.size()) return;
        preferredLines.put(queuePosition, Math.max(0, lineIndex));
        firstPrepare.set(false);
    }

    int activeQueuePosition() { return activeQueuePos; }
    int activeLineIndex() { return activeLineIndex; }
    int activeLineCount() { return activeLineCount; }
    String activeChannelId() { return activeChannelId; }

    String activeResolution() {
        IptvCastProxy.Entry entry = lastEntry;
        return entry == null ? "" : entry.resolutionLabel();
    }

    @Override public DlnaSession.Prepared prepare(int position, String quality, BooleanSupplier alive) throws Exception {
        if (position < 0 || position >= channels.size()) throw new IOException("直播频道位置无效");
        JSONObject item = channels.get(position);
        String channelId = item.optString("vid", "");
        int index = item.optInt("index", position + 1);
        IptvStore.ChannelRecord channel = store.findChannel(sourceId, channelId);
        if (channel == null || channel.lines.isEmpty()) throw new IOException("未找到该直播频道或无线路");

        int total = channel.lines.size();
        Integer explicit = preferredLines.get(position);
        int start = explicit != null
            ? (explicit % total)
            : (firstPrepare.compareAndSet(true, false) ? (initialPreferredLine % total) : 0);
        IOException lastError = null;
        for (int offset = 0; offset < total; offset++) {
            if (alive != null && !alive.getAsBoolean()) throw new IOException("直播投屏已取消");
            int lineIdx = (start + offset) % total;
            IptvParser.Line line = channel.lines.get(lineIdx);
            lastStage = "正在连接 " + channel.name + "（线路 " + (lineIdx + 1) + "/" + total + "）";
            try {
                IptvCastProxy.Entry entry = upstream == null
                    ? IptvCastProxy.open(line, alive)
                    : IptvCastProxy.open(line, alive, upstream);
                lastEntry = entry;
                activeQueuePos = position;
                activeChannelId = channel.id;
                activeLineIndex = lineIdx;
                activeLineCount = total;
                preferredLines.put(position, lineIdx);
                String res = entry.resolutionLabel();
                lastStage = channel.name + " · 线路 " + (lineIdx + 1) + "/" + total
                    + "（" + (entry.hls ? "HLS 实时代理" : "TS 实时直推")
                    + (res.isEmpty() ? "" : " · " + res) + "）";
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
