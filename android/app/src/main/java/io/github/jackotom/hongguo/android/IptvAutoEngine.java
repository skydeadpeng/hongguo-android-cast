package io.github.jackotom.hongguo.android;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/** Process-scoped IPTV smart auto-source engine:
 *  - Combines public sources + geo-matched/locked province ISP unicast sources.
 *  - Probes candidate streams concurrently (16 workers, 5s timeout, #EXTM3U validation for HLS).
 *  - Low-concurrency retry pass (2 workers, 8s timeout, cap 80) for timed-out hosts (e.g. JSBC).
 *  - Caches probe results for 24 hours under filesDir/iptv/probe_cache.json.
 *  - Ranks surviving lines per channel by latency and keeps up to 5 fastest lines for seamless failover. */
final class IptvAutoEngine {
    static final int PROBE_CONCURRENCY = 16;
    static final int PROBE_TIMEOUT_MS = 5_000;
    static final int RETRY_CONCURRENCY = 2;
    static final int RETRY_TIMEOUT_MS = 8_000;
    static final int RETRY_CAP = 80;
    static final int FETCH_CONCURRENCY = 4;
    static final int FETCH_CONNECT_MS = 6_000;
    static final int FETCH_READ_MS = 18_000;
    static final int MAX_LINES_PER_CHANNEL = 5;
    static final int HEALTHY_QUALITY_LATENCY_MS = 2_500;
    static final long PROBE_CACHE_TTL_MS = 24L * 60 * 60 * 1000;
    private static final int MAX_CACHE_ENTRIES = 6000;
    private static final long PROGRESS_THROTTLE_MS = 250L;
    private static final Pattern HINT_4K = Pattern.compile("(?i)(?:^|[^a-z0-9])(4k|2160p?|uhd)(?:[^a-z0-9]|$)|超高清");
    private static final Pattern HINT_1080 = Pattern.compile("(?i)(?:^|[^a-z0-9])(?:[0-9]+m)?(1080p?|fhd)(?:[^a-z0-9]|$)|1080p|蓝光|原画|超清");
    private static final Pattern HINT_SD = Pattern.compile("(?i)(?:^|[^a-z0-9])(576p|540p|480p|360p)(?:[^a-z0-9]|$)|(?:[_/-](?:sd|md|ld)|(?:cctv[0-9+]*|ws)(?:sd|md|ld))(?:[._/?&-]|$)|标清|流畅");
    private static final Pattern HINT_720 = Pattern.compile("(?i)(?:^|[^a-z0-9])720p?(?:[^a-z0-9]|$)");

    interface Fetcher {
        String fetch(URI uri, int connectMs, int readMs, BooleanSupplier alive) throws IOException;
    }

    interface Prober {
        ProbeResult probe(IptvParser.Line line, int timeoutMs, BooleanSupplier alive);
    }

    interface ProgressListener {
        void onProgress(JSONObject snapshot, boolean completed);
    }

    static final class ProbeResult {
        final boolean ok;
        final int latencyMs;
        final boolean unknown;
        final boolean timedOut;
        final long checkedAt;
        final int heightHint;

        ProbeResult(boolean ok, int latencyMs, boolean unknown, boolean timedOut, long checkedAt) {
            this(ok, latencyMs, unknown, timedOut, checkedAt, 0);
        }

        ProbeResult(boolean ok, int latencyMs, boolean unknown, boolean timedOut, long checkedAt, int heightHint) {
            this.ok = ok;
            this.latencyMs = latencyMs;
            this.unknown = unknown;
            this.timedOut = timedOut;
            this.checkedAt = checkedAt;
            this.heightHint = Math.max(0, heightHint);
        }

        boolean isUsable() {
            return ok || unknown;
        }
    }

    static final class GeoInfo {
        final String province;
        final String isp;
        final boolean manual;

        GeoInfo(String province, String isp, boolean manual) {
            this.province = province;
            this.isp = isp;
            this.manual = manual;
        }

        String displayText() {
            return province + "/" + IptvDefaults.ispLabel(isp) + (manual ? "（已锁定）" : "（自动）");
        }
    }

    static final class RawCandidate {
        final String name;
        final String group;
        final String logo;
        final String tvgId;
        final IptvParser.Line line;

        RawCandidate(String name, String group, String logo, String tvgId, IptvParser.Line line) {
            this.name = name;
            this.group = group;
            this.logo = logo;
            this.tvgId = tvgId;
            this.line = line;
        }
    }

    static final class RunResult {
        final boolean succeeded;
        final boolean cancelled;
        final int channelCount;
        final int lineCount;
        final int probedTotal;
        final int sourceOk;
        final int sourceTotal;
        final String geoText;
        final String summary;
        final String error;

        RunResult(boolean succeeded, boolean cancelled, int channelCount, int lineCount,
                  int probedTotal, int sourceOk, int sourceTotal, String geoText,
                  String summary, String error) {
            this.succeeded = succeeded;
            this.cancelled = cancelled;
            this.channelCount = channelCount;
            this.lineCount = lineCount;
            this.probedTotal = probedTotal;
            this.sourceOk = sourceOk;
            this.sourceTotal = sourceTotal;
            this.geoText = geoText;
            this.summary = summary;
            this.error = error;
        }
    }

    private static final class ProgressState {
        volatile boolean running;
        volatile String phase = "idle";
        volatile String detail = "";
        volatile int done;
        volatile int total;
        volatile int okCount;
        volatile String geoText = "";
        volatile String error = "";
        volatile long updatedAt;

        JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("running", running)
                    .put("phase", phase)
                    .put("detail", detail)
                    .put("done", done)
                    .put("total", total)
                    .put("okCount", okCount)
                    .put("geoText", geoText)
                    .put("error", error)
                    .put("updatedAt", updatedAt);
            } catch (JSONException ignored) {}
            return obj;
        }
    }

    private final IptvStore store;
    private final Fetcher fetcher;
    private final Prober prober;
    private final ProgressState state = new ProgressState();
    private final AtomicReference<AtomicBoolean> activeFlag = new AtomicReference<>(null);
    private final CopyOnWriteArrayList<ProgressListener> listeners = new CopyOnWriteArrayList<>();
    private volatile long lastEmitMs;

    IptvAutoEngine(IptvStore store) {
        this(store, IptvStore::fetchTextWithMirrors, IptvAutoEngine::probeStreamHttp);
    }

    /** Package-private constructor for deterministic offline tests. */
    IptvAutoEngine(IptvStore store, Fetcher fetcher, Prober prober) {
        this.store = store;
        this.fetcher = fetcher;
        this.prober = prober;
    }

    void addListener(ProgressListener listener) {
        if (listener != null) listeners.addIfAbsent(listener);
    }

    void removeListener(ProgressListener listener) {
        if (listener != null) listeners.remove(listener);
    }

    JSONObject snapshotJson() {
        return state.toJson();
    }

    boolean isRunning() {
        return state.running;
    }

    boolean startAsync(boolean forceReprobe) {
        AtomicBoolean alive = new AtomicBoolean(true);
        if (!activeFlag.compareAndSet(null, alive)) {
            return false;
        }
        updateProgress(true, "init", "准备智能精选直播源…", 0, 0, 0, "", "", true, false);
        Thread worker = new Thread(() -> {
            try {
                runSync(alive, forceReprobe);
            } finally {
                activeFlag.compareAndSet(alive, null);
            }
        }, "iptv-auto-fetch");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    boolean cancel() {
        AtomicBoolean flag = activeFlag.get();
        if (flag == null) return false;
        flag.set(false);
        updateProgress(true, "cancelling", "正在停止测速…", state.done, state.total, state.okCount, state.geoText, "", true, false);
        return true;
    }

    /** Synchronous full pipeline — invoked by background worker or directly in offline tests. */
    RunResult runSync(AtomicBoolean aliveFlag, boolean forceReprobe) {
        BooleanSupplier alive = () -> aliveFlag == null || aliveFlag.get();
        try {
            // 1. Assemble public sources + geo province sources
            List<IptvDefaults.SourceSpec> publicSources = store.getAutoSources();
            if (publicSources.isEmpty()) publicSources = IptvDefaults.PUBLIC_SOURCES;

            GeoInfo geo = resolveGeo(alive);
            String geoText = geo == null ? "" : geo.displayText();
            List<IptvDefaults.SourceSpec> allSources = new ArrayList<>(publicSources);
            Set<String> seenSourceUrls = new LinkedHashSet<>();
            for (IptvDefaults.SourceSpec s : publicSources) seenSourceUrls.add(s.url);
            int addedGeo = 0;
            if (geo != null) {
                for (IptvDefaults.SourceSpec gs : IptvDefaults.provinceSourcesFor(geo.province, geo.isp)) {
                    if (seenSourceUrls.add(gs.url)) {
                        allSources.add(gs);
                        addedGeo++;
                    }
                }
            }
            if (!alive.getAsBoolean()) return finishCancelled(geoText);

            String fetchHint = addedGeo > 0
                ? "归属 " + geoText + "，拉取 " + allSources.size() + " 个直播源（含 " + addedGeo + " 个省源）…"
                : "正在拉取 " + allSources.size() + " 个公开直播源…";
            updateProgress(true, "fetching", fetchHint, 0, allSources.size(), 0, geoText, "", true, false);

            // 2. Fetch and parse all sources concurrently (failures skip without blocking)
            FetchBatch fetched = fetchAllSources(allSources, alive, geoText);
            if (!alive.getAsBoolean()) return finishCancelled(geoText);
            if (fetched.candidates.isEmpty()) {
                String msg = "拉取直播源失败（0 个可用列表），已保留原有频道";
                updateProgress(false, "error", msg, 0, 0, 0, geoText, msg, true, true);
                return new RunResult(false, false, 0, 0, 0, fetched.okSources, allSources.size(), geoText, "", msg);
            }

            // 3. Dedupe candidate lines by (url, ua, referer)
            List<RawCandidate> deduped = dedupeCandidates(fetched.candidates);
            if (!alive.getAsBoolean()) return finishCancelled(geoText);

            // 4. Load 24h probe cache unless forceReprobe
            long now = System.currentTimeMillis();
            Map<String, ProbeResult> probeMap = new ConcurrentHashMap<>();
            if (!forceReprobe) {
                Map<String, ProbeResult> cached = loadProbeCache(store.probeCacheFile(), now);
                probeMap.putAll(cached);
            }

            List<RawCandidate> needProbe = new ArrayList<>();
            int initialOk = 0;
            for (RawCandidate c : deduped) {
                ProbeResult hit = probeMap.get(c.line.url);
                if (hit == null) {
                    needProbe.add(c);
                } else if (hit.ok) {
                    initialOk++;
                }
            }

            // 5. Pass 1: 16-concurrency 5s speed probe
            if (!needProbe.isEmpty()) {
                updateProgress(true, "probing", "测速筛选 0/" + needProbe.size() + "…",
                    0, needProbe.size(), initialOk, geoText, "", true, false);
                probeBatch(needProbe, PROBE_CONCURRENCY, PROBE_TIMEOUT_MS, probeMap, initialOk,
                    "probing", "测速筛选", geoText, alive);
                if (!alive.getAsBoolean()) {
                    // Save partial cache so progress isn't wasted if user runs again
                    saveProbeCache(store.probeCacheFile(), probeMap, System.currentTimeMillis());
                    return finishCancelled(geoText);
                }

                // 6. Pass 2: low-concurrency retry for timed-out streams (cap 80)
                List<RawCandidate> retryList = new ArrayList<>();
                for (RawCandidate c : needProbe) {
                    ProbeResult r = probeMap.get(c.line.url);
                    if (r != null && r.timedOut) {
                        retryList.add(c);
                        if (retryList.size() >= RETRY_CAP) break;
                    }
                }
                if (!retryList.isEmpty()) {
                    int currentOk = countOk(deduped, probeMap);
                    updateProgress(true, "retrying", "低并发复测超时线路 0/" + retryList.size() + "…",
                        0, retryList.size(), currentOk, geoText, "", true, false);
                    Map<String, ProbeResult> retryResults = new ConcurrentHashMap<>();
                    probeBatch(retryList, RETRY_CONCURRENCY, RETRY_TIMEOUT_MS, retryResults, currentOk,
                        "retrying", "低并发复测", geoText, alive);
                    if (!alive.getAsBoolean()) {
                        saveProbeCache(store.probeCacheFile(), probeMap, System.currentTimeMillis());
                        return finishCancelled(geoText);
                    }
                    long doneTs = System.currentTimeMillis();
                    for (Map.Entry<String, ProbeResult> e : retryResults.entrySet()) {
                        ProbeResult r = e.getValue();
                        if (r.timedOut) {
                            // Still timed out at low concurrency -> conservatively mark unknown (ranked last)
                            probeMap.put(e.getKey(), new ProbeResult(false, r.latencyMs, true, false, doneTs, r.heightHint));
                        } else {
                            probeMap.put(e.getKey(), new ProbeResult(r.ok, r.latencyMs, false, false, doneTs, r.heightHint));
                        }
                    }
                }
                saveProbeCache(store.probeCacheFile(), probeMap, System.currentTimeMillis());
            }

            if (!alive.getAsBoolean()) return finishCancelled(geoText);

            // 7. Build multi-line ranked playlist (top 5 fastest lines per channel)
            IptvParser.Playlist ranked = assembleRankedPlaylist(deduped, probeMap, MAX_LINES_PER_CHANNEL);
            if (ranked.channels.isEmpty()) {
                String msg = "共检测 " + deduped.size() + " 条线路但当前网络均不可用，已保留原有频道";
                updateProgress(false, "error", msg, deduped.size(), deduped.size(), 0, geoText, msg, true, true);
                return new RunResult(false, false, 0, 0, deduped.size(), fetched.okSources, allSources.size(), geoText, "", msg);
            }

            int totalLines = 0;
            for (IptvParser.Channel ch : ranked.channels) totalLines += ch.lines.size();
            String summary = "可用 " + ranked.channels.size() + " 台（" + totalLines + " 条线路 / 测速 " + deduped.size() + "）"
                + (geoText.isEmpty() ? "" : " · " + geoText);

            store.saveAutoSubscription(ranked, summary);
            updateProgress(false, "done", summary, deduped.size(), deduped.size(), totalLines, geoText, "", true, true);
            return new RunResult(true, false, ranked.channels.size(), totalLines, deduped.size(),
                fetched.okSources, allSources.size(), geoText, summary, "");
        } catch (Exception error) {
            String msg = "智能精选未完成：" + (error.getMessage() == null ? "网络异常" : error.getMessage());
            updateProgress(false, "error", msg, state.done, state.total, state.okCount, state.geoText, msg, true, true);
            return new RunResult(false, false, 0, 0, 0, 0, 0, state.geoText, "", msg);
        }
    }

    private RunResult finishCancelled(String geoText) {
        updateProgress(false, "cancelled", "已停止测速，原有频道列表未改动",
            state.done, state.total, state.okCount, geoText, "", true, true);
        return new RunResult(false, true, 0, 0, 0, 0, 0, geoText, "", "");
    }

    private GeoInfo resolveGeo(BooleanSupplier alive) {
        String[] override = store.getGeoOverride();
        if (override != null && !override[0].isEmpty() && !override[1].isEmpty()) {
            String p = IptvDefaults.normalizeProvince(override[0]);
            String isp = IptvDefaults.normalizeIsp(override[1]);
            if (!p.isEmpty() && !"other".equals(isp)) {
                return new GeoInfo(p, isp, true);
            }
        }
        return detectGeo(fetcher, alive);
    }

    static GeoInfo detectGeo(Fetcher fetcher, BooleanSupplier alive) {
        try {
            if (alive != null && !alive.getAsBoolean()) return null;
            URI uri = URI.create(IptvDefaults.GEO_API_URL);
            String body = fetcher.fetch(uri, 3500, 4000, alive);
            if (body == null || body.isEmpty()) return null;
            JSONObject obj = new JSONObject(body);
            if (!"success".equalsIgnoreCase(obj.optString("status", ""))) return null;
            String province = IptvDefaults.normalizeProvince(obj.optString("regionName", ""));
            if (province.isEmpty()) return null;
            String isp = IptvDefaults.normalizeIsp(obj.optString("isp", ""));
            return new GeoInfo(province, isp, false);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static final class FetchBatch {
        final List<RawCandidate> candidates;
        final int okSources;

        FetchBatch(List<RawCandidate> candidates, int okSources) {
            this.candidates = candidates;
            this.okSources = okSources;
        }
    }

    private FetchBatch fetchAllSources(List<IptvDefaults.SourceSpec> sources, BooleanSupplier alive, String geoText) {
        if (sources.isEmpty()) return new FetchBatch(Collections.emptyList(), 0);
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(FETCH_CONCURRENCY, sources.size()));
        List<Future<List<RawCandidate>>> futures = new ArrayList<>(sources.size());
        AtomicInteger done = new AtomicInteger(0);
        AtomicInteger okSources = new AtomicInteger(0);
        for (IptvDefaults.SourceSpec spec : sources) {
            futures.add(pool.submit(() -> {
                List<RawCandidate> items = new ArrayList<>();
                if (!alive.getAsBoolean()) return items;
                try {
                    URI uri = IptvParser.validateStreamUri(spec.url);
                    if (uri != null) {
                        String body = fetcher.fetch(uri, FETCH_CONNECT_MS, FETCH_READ_MS, alive);
                        if (body != null && !body.isEmpty() && alive.getAsBoolean()) {
                            IptvParser.Playlist parsed = IptvParser.parse(body);
                            if (!parsed.channels.isEmpty()) {
                                okSources.incrementAndGet();
                                for (IptvParser.Channel ch : parsed.channels) {
                                    for (IptvParser.Line line : ch.lines) {
                                        items.add(new RawCandidate(ch.name, ch.group, ch.logo, ch.tvgId, line));
                                    }
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {}
                int finished = done.incrementAndGet();
                updateProgress(true, "fetching",
                    "已拉取 " + finished + "/" + sources.size() + " 个源（成功 " + okSources.get() + "）…",
                    finished, sources.size(), okSources.get(), geoText, "", false, false);
                return items;
            }));
        }
        List<RawCandidate> all = new ArrayList<>();
        try {
            for (Future<List<RawCandidate>> f : futures) {
                if (!alive.getAsBoolean()) { f.cancel(true); continue; }
                try {
                    all.addAll(f.get(30, TimeUnit.SECONDS));
                } catch (Exception ignored) {
                    f.cancel(true);
                }
            }
        } finally {
            pool.shutdownNow();
        }
        return new FetchBatch(all, okSources.get());
    }

    /** Dedupe candidate stream lines by (url, ua, referer), preferring entries with non-empty group/logo. */
    static List<RawCandidate> dedupeCandidates(List<RawCandidate> raw) {
        Map<String, RawCandidate> seen = new LinkedHashMap<>();
        for (RawCandidate c : raw) {
            if (c == null || c.line == null || c.line.url == null || c.line.url.isEmpty()) continue;
            String key = c.line.url + "\0" + c.line.userAgent + "\0" + c.line.referer;
            RawCandidate existing = seen.get(key);
            if (existing == null) {
                seen.put(key, c);
            } else {
                String bestGroup = !IptvParser.DEFAULT_GROUP.equals(existing.group) && !existing.group.isEmpty()
                    ? existing.group : c.group;
                String bestLogo = !existing.logo.isEmpty() ? existing.logo : c.logo;
                String bestTvg = !existing.tvgId.isEmpty() ? existing.tvgId : c.tvgId;
                if (!bestGroup.equals(existing.group) || !bestLogo.equals(existing.logo) || !bestTvg.equals(existing.tvgId)) {
                    seen.put(key, new RawCandidate(existing.name, bestGroup, bestLogo, bestTvg, existing.line));
                }
            }
        }
        return new ArrayList<>(seen.values());
    }

    private void probeBatch(List<RawCandidate> list, int concurrency, int timeoutMs,
                            Map<String, ProbeResult> target, int baseOkCount,
                            String phase, String label, String geoText, BooleanSupplier alive) {
        if (list.isEmpty()) return;
        int workers = Math.max(1, Math.min(concurrency, list.size()));
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        AtomicInteger cursor = new AtomicInteger(0);
        AtomicInteger done = new AtomicInteger(0);
        AtomicInteger foundOk = new AtomicInteger(baseOkCount);
        List<Future<?>> futures = new ArrayList<>(workers);
        for (int w = 0; w < workers; w++) {
            futures.add(pool.submit(() -> {
                while (alive.getAsBoolean()) {
                    int idx = cursor.getAndIncrement();
                    if (idx >= list.size()) break;
                    RawCandidate item = list.get(idx);
                    ProbeResult res = prober.probe(item.line, timeoutMs, alive);
                    if (res != null) {
                        target.put(item.line.url, res);
                        if (res.ok) foundOk.incrementAndGet();
                    }
                    int d = done.incrementAndGet();
                    boolean milestone = (d == list.size()) || (d % 12 == 0);
                    updateProgress(true, phase,
                        label + " " + d + "/" + list.size() + " · 可用 " + foundOk.get(),
                        d, list.size(), foundOk.get(), geoText, "", milestone, false);
                }
            }));
        }
        try {
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (Exception ignored) {
                    f.cancel(true);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static int countOk(List<RawCandidate> list, Map<String, ProbeResult> map) {
        int count = 0;
        for (RawCandidate c : list) {
            ProbeResult r = map.get(c.line.url);
            if (r != null && r.ok) count++;
        }
        return count;
    }

    /** Probe a single IPTV stream URL: GET TTFB with tight timeout, check HTTP 2xx,
     *  verify '#EXTM3U' for HLS playlists, and extract declared/URL resolution hints. */
    static ProbeResult probeStreamHttp(IptvParser.Line line, int timeoutMs, BooleanSupplier alive) {
        long t0 = System.nanoTime();
        long now = System.currentTimeMillis();
        if (line == null || line.url == null) return new ProbeResult(false, timeoutMs, false, false, now);
        URI uri = IptvParser.validateStreamUri(line.url);
        if (uri == null) return new ProbeResult(false, 0, false, false, now);
        String ua = line.userAgent.isEmpty() ? IptvStore.SUB_UA : line.userAgent;
        String path = uri.getPath();
        boolean isM3u8 = path != null && path.toLowerCase(Locale.ROOT).endsWith(".m3u8");
        try (IptvHttp.Reply reply = IptvHttp.open(uri, ua, line.referer, null, false, timeoutMs, timeoutMs, alive)) {
            int elapsed = (int) Math.min(Integer.MAX_VALUE, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
            if (reply.code < 200 || reply.code >= 300) {
                return new ProbeResult(false, elapsed, false, false, System.currentTimeMillis());
            }
            String head = "";
            if (isM3u8) {
                if (reply.stream == null) {
                    return new ProbeResult(false, elapsed, false, false, System.currentTimeMillis());
                }
                head = readPrefix(reply.stream, 2048);
                if (!head.contains("#EXTM3U")) {
                    return new ProbeResult(false, elapsed, false, false, System.currentTimeMillis());
                }
            }
            String finalUrl = reply.finalUri == null ? line.url : reply.finalUri.toASCIIString();
            int heightHint = inferHeightHint(finalUrl, line.url, line.label, head);
            return new ProbeResult(true, Math.max(1, elapsed), false, false, System.currentTimeMillis(), heightHint);
        } catch (SocketTimeoutException timeout) {
            int elapsed = (int) Math.min(Integer.MAX_VALUE, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
            return new ProbeResult(false, elapsed, false, true, System.currentTimeMillis());
        } catch (IOException error) {
            int elapsed = (int) Math.min(Integer.MAX_VALUE, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
            String msg = error.getMessage();
            boolean looksTimeout = msg != null && msg.toLowerCase(Locale.ROOT).contains("timed out");
            return new ProbeResult(false, elapsed, false, looksTimeout, System.currentTimeMillis());
        }
    }

    private static String readPrefix(InputStream in, int maxBytes) throws IOException {
        byte[] buf = new byte[maxBytes];
        int total = 0;
        while (total < maxBytes) {
            int n = in.read(buf, total, maxBytes - total);
            if (n <= 0) break;
            total += n;
            if (total >= 512) {
                String soFar = new String(buf, 0, total, StandardCharsets.UTF_8);
                if (soFar.contains("#EXTM3U") && !soFar.contains("#EXT-X-STREAM-INF")) return soFar;
            }
        }
        return total > 0 ? new String(buf, 0, total, StandardCharsets.UTF_8) : "";
    }

    static int inferHeightHint(String finalUrl, String originalUrl, String label, String playlistHead) {
        if (playlistHead != null && playlistHead.contains("#EXT-X-STREAM-INF")) {
            URI base = IptvParser.validateStreamUri(finalUrl != null ? finalUrl : originalUrl);
            if (base != null) {
                IptvCastProxy.VariantInfo best = IptvCastProxy.pickBestVariantInfo(playlistHead, base);
                if (best != null && best.height > 0) return best.height;
            }
        }
        int fromFinal = inferHeightFromText(finalUrl);
        if (fromFinal > 0) return fromFinal;
        int fromOrig = inferHeightFromText(originalUrl);
        if (fromOrig > 0) return fromOrig;
        return inferHeightFromText(label);
    }

    private static int inferHeightFromText(String text) {
        if (text == null || text.isEmpty()) return 0;
        if (HINT_4K.matcher(text).find()) return 2160;
        if (HINT_1080.matcher(text).find()) return 1080;
        if (HINT_SD.matcher(text).find()) return 540;
        if (HINT_720.matcher(text).find()) return 720;
        return 0;
    }

    private static int qualityTier(int heightHint, int latencyMs) {
        if (latencyMs > HEALTHY_QUALITY_LATENCY_MS) return 0;
        if (heightHint >= 2160) return 3;
        if (heightHint >= 1080) return 2;
        if (heightHint == 0 || heightHint >= 720) return 1;
        return 0;
    }

    private static final class ScoredLine {
        final IptvParser.Line line;
        final ProbeResult probe;
        final int heightHint;

        ScoredLine(IptvParser.Line line, ProbeResult probe, int heightHint) {
            this.line = line;
            this.probe = probe;
            this.heightHint = heightHint;
        }
    }

    private static final class ChannelBucket {
        final String displayName;
        String group;
        String logo;
        String tvgId;
        final List<ScoredLine> scored = new ArrayList<>();

        ChannelBucket(String displayName, String group, String logo, String tvgId) {
            this.displayName = displayName;
            this.group = group;
            this.logo = logo;
            this.tvgId = tvgId;
        }
    }

    /** Filter to usable lines (ok || unknown), aggregate by normalized channel name, sort lines
     *  by verified-first + ascending latency, and keep up to maxLinesPerChannel fastest lines. */
    static IptvParser.Playlist assembleRankedPlaylist(List<RawCandidate> candidates,
                                                      Map<String, ProbeResult> probeMap,
                                                      int maxLinesPerChannel) {
        Map<String, ChannelBucket> buckets = new LinkedHashMap<>();
        for (RawCandidate c : candidates) {
            ProbeResult pr = probeMap.get(c.line.url);
            if (pr == null || !pr.isUsable()) continue;
            String nameKey = normalizeChannelNameKey(c.name);
            if (nameKey.isEmpty()) continue;
            ChannelBucket bucket = buckets.get(nameKey);
            if (bucket == null) {
                String grp = (c.group == null || c.group.trim().isEmpty()) ? IptvParser.DEFAULT_GROUP : c.group.trim();
                bucket = new ChannelBucket(c.name.trim(), grp, c.logo, c.tvgId);
                buckets.put(nameKey, bucket);
            } else {
                if ((bucket.group.isEmpty() || IptvParser.DEFAULT_GROUP.equals(bucket.group))
                        && c.group != null && !c.group.trim().isEmpty() && !IptvParser.DEFAULT_GROUP.equals(c.group.trim())) {
                    bucket.group = c.group.trim();
                }
                if (bucket.logo.isEmpty() && c.logo != null && !c.logo.isEmpty()) bucket.logo = c.logo;
                if (bucket.tvgId.isEmpty() && c.tvgId != null && !c.tvgId.isEmpty()) bucket.tvgId = c.tvgId;
            }
            int effectiveHeight = pr.heightHint > 0 ? pr.heightHint : inferHeightHint(null, c.line.url, c.line.label, null);
            bucket.scored.add(new ScoredLine(c.line, pr, effectiveHeight));
        }

        Comparator<ScoredLine> lineOrder = (a, b) -> {
            if (a.probe.ok != b.probe.ok) return a.probe.ok ? -1 : 1;
            int la = a.probe.latencyMs <= 0 ? Integer.MAX_VALUE : a.probe.latencyMs;
            int lb = b.probe.latencyMs <= 0 ? Integer.MAX_VALUE : b.probe.latencyMs;
            if (a.probe.ok) {
                int ta = qualityTier(a.heightHint, la);
                int tb = qualityTier(b.heightHint, lb);
                if (ta != tb) return Integer.compare(tb, ta);
            }
            return Integer.compare(la, lb);
        };

        // Group channels and order priority groups (央视 -> 卫视 -> others -> 未分组)
        Map<String, List<IptvParser.Channel>> byGroup = new LinkedHashMap<>();
        int cap = Math.max(1, maxLinesPerChannel);
        for (ChannelBucket bucket : buckets.values()) {
            Collections.sort(bucket.scored, lineOrder);
            List<IptvParser.Line> topLines = new ArrayList<>(Math.min(cap, bucket.scored.size()));
            for (ScoredLine sl : bucket.scored) {
                if (topLines.size() >= cap) break;
                String label = sl.line.label;
                if (label == null || label.isEmpty()) {
                    if (sl.probe.ok) {
                        String qTag = sl.heightHint >= 2160 ? "4K · "
                            : sl.heightHint >= 1080 ? "1080P · "
                            : (sl.heightHint > 0 && sl.heightHint < 720) ? "标清 · " : "";
                        label = qTag + sl.probe.latencyMs + "ms";
                    } else {
                        label = "备用";
                    }
                }
                topLines.add(new IptvParser.Line(sl.line.url, sl.line.userAgent, sl.line.referer, label));
            }
            if (topLines.isEmpty()) continue;
            String grp = bucket.group.isEmpty() ? IptvParser.DEFAULT_GROUP : bucket.group;
            String id = IptvParser.channelId(IptvParser.channelKey(grp, bucket.displayName));
            IptvParser.Channel ch = new IptvParser.Channel(id, bucket.displayName, grp, bucket.logo, bucket.tvgId, topLines);
            byGroup.computeIfAbsent(grp, k -> new ArrayList<>()).add(ch);
        }

        List<String> orderedGroups = new ArrayList<>(byGroup.keySet());
        Collections.sort(orderedGroups, (a, b) -> Integer.compare(groupRank(a), groupRank(b)));

        List<IptvParser.Channel> finalChannels = new ArrayList<>();
        for (String grp : orderedGroups) {
            List<IptvParser.Channel> grpList = byGroup.get(grp);
            if (grpList != null) finalChannels.addAll(grpList);
        }
        return new IptvParser.Playlist(orderedGroups, finalChannels);
    }

    static String normalizeChannelNameKey(String name) {
        if (name == null) return "";
        return name.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static int groupRank(String group) {
        if (group == null) return 99;
        String g = group.trim();
        if (g.contains("央视") || g.equalsIgnoreCase("CCTV")) return 1;
        if (g.contains("卫视")) return 2;
        if (g.contains("4K") || g.contains("高清")) return 3;
        if (IptvParser.DEFAULT_GROUP.equals(g)) return 100;
        return 10;
    }

    static Map<String, ProbeResult> loadProbeCache(File file, long now) {
        Map<String, ProbeResult> out = new LinkedHashMap<>();
        if (file == null || !file.isFile()) return out;
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream buf = new ByteArrayOutputStream((int) Math.min(file.length(), 65536))) {
            byte[] chunk = new byte[16384];
            int n;
            while ((n = in.read(chunk)) != -1) buf.write(chunk, 0, n);
            JSONObject root = new JSONObject(buf.toString(StandardCharsets.UTF_8.name()));
            JSONObject entries = root.optJSONObject("entries");
            if (entries == null) return out;
            Iterator<String> keys = entries.keys();
            while (keys.hasNext()) {
                String url = keys.next();
                JSONObject row = entries.optJSONObject(url);
                if (row == null) continue;
                long at = row.optLong("at", 0L);
                if (at <= 0 || now - at >= PROBE_CACHE_TTL_MS || at > now + 60_000L) continue;
                out.put(url, new ProbeResult(
                    row.optBoolean("ok", false),
                    row.optInt("ms", 0),
                    row.optBoolean("u", false),
                    false,
                    at,
                    row.optInt("h", 0)
                ));
            }
        } catch (Exception ignored) {}
        return out;
    }

    static void saveProbeCache(File file, Map<String, ProbeResult> map, long now) {
        if (file == null || map == null) return;
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            JSONObject entries = new JSONObject();
            int count = 0;
            for (Map.Entry<String, ProbeResult> e : map.entrySet()) {
                if (count >= MAX_CACHE_ENTRIES) break;
                ProbeResult r = e.getValue();
                if (r == null || r.timedOut) continue; // Never persist transient timedOut state
                long at = r.checkedAt > 0 ? r.checkedAt : now;
                if (now - at >= PROBE_CACHE_TTL_MS) continue;
                JSONObject row = new JSONObject()
                    .put("ok", r.ok)
                    .put("ms", r.latencyMs)
                    .put("u", r.unknown)
                    .put("at", at);
                if (r.heightHint > 0) row.put("h", r.heightHint);
                entries.put(e.getKey(), row);
                count++;
            }
            JSONObject root = new JSONObject().put("updatedAt", now).put("entries", entries);
            File tmp = new File(parent, file.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(root.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            if (!tmp.renameTo(file)) {
                if (file.exists()) file.delete();
                tmp.renameTo(file);
            }
        } catch (Exception ignored) {}
    }

    private void updateProgress(boolean running, String phase, String detail,
                                int done, int total, int okCount, String geoText,
                                String error, boolean forceEmit, boolean completed) {
        long now = System.currentTimeMillis();
        state.running = running;
        state.phase = phase;
        state.detail = detail == null ? "" : detail;
        state.done = done;
        state.total = total;
        state.okCount = okCount;
        state.geoText = geoText == null ? "" : geoText;
        state.error = error == null ? "" : error;
        state.updatedAt = now;
        if (!forceEmit && now - lastEmitMs < PROGRESS_THROTTLE_MS) return;
        lastEmitMs = now;
        JSONObject snap = state.toJson();
        for (ProgressListener listener : listeners) {
            try {
                listener.onProgress(snap, completed);
            } catch (Exception ignored) {}
        }
    }
}
