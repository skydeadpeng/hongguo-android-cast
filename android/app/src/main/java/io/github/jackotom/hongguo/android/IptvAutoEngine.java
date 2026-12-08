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
 *  - Filters repeated placeholder spam URLs, skips IPv6 literals on IPv4-only networks,
 *    interleaves hosts round-robin, and trips a per-host circuit breaker on dead hosts.
 *  - Probes candidate streams concurrently with strict total wall-clock deadlines,
 *    validating real HLS playlists + first segment/variant liveness or real binary media bytes.
 *  - Low-concurrency retry pass for timed-out hosts (never keeping dead timeouts as usable).
 *  - Caches verified probe results (schema v2) for 24 hours under filesDir/iptv/probe_cache.json.
 *  - Ranks surviving lines per channel by quality tier + latency (up to 5 lines per channel). */
final class IptvAutoEngine {
    static final int PROBE_CONCURRENCY = 32;
    static final int PROBE_TIMEOUT_MS = 3_500;
    static final int RETRY_CONCURRENCY = 8;
    static final int RETRY_TIMEOUT_MS = 4_500;
    static final int RETRY_CAP = 16;
    static final int FETCH_CONCURRENCY = 4;
    static final int FETCH_CONNECT_MS = 5_000;
    static final int FETCH_READ_MS = 14_000;
    static final int MAX_LINES_PER_CHANNEL = 5;
    static final int HEALTHY_QUALITY_LATENCY_MS = 2_500;
    static final int CACHE_VERSION = 2;
    static final int HOST_FAIL_THRESHOLD = 3;
    static final int PLACEHOLDER_REPEAT_LIMIT = 5;
    static final long PROBE_CACHE_TTL_MS = 24L * 60 * 60 * 1000;
    private static final int MAX_CACHE_ENTRIES = 6000;
    private static final long PROGRESS_THROTTLE_MS = 250L;
    private static final Pattern HINT_4K = Pattern.compile("(?i)(?:^|[^a-z0-9])(4k|2160p?|uhd)(?:[^a-z0-9]|$)|超高清");
    private static final Pattern HINT_1080 = Pattern.compile("(?i)(?:^|[^a-z0-9])(?:[0-9]+m)?(1080p?|fhd)(?:[^a-z0-9]|$)|1080p|蓝光|原画|超清");
    private static final Pattern HINT_SD = Pattern.compile("(?i)(?:^|[^a-z0-9])(576p|540p|480p|360p)(?:[^a-z0-9]|$)|(?:[_/-](?:sd|md|ld)|(?:cctv[0-9+]*|ws)(?:sd|md|ld))(?:[._/?&-]|$)|标清|流畅");
    private static final Pattern HINT_720 = Pattern.compile("(?i)(?:^|[^a-z0-9])720p?(?:[^a-z0-9]|$)");
    private static final Pattern MULTICAST_PATH = Pattern.compile("(?i)/(?:rtp|udp|igmp|udpxy|multicast)/");
    private static final Pattern MULTICAST_IPV4_IN_PATH = Pattern.compile(
        "(?:^|[^0-9.])2(?:2[4-9]|3\\d)\\.(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)(?:[:/?&#]|$)");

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
            return ok;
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
    private final boolean realProber;
    private final ProgressState state = new ProgressState();
    private final AtomicReference<AtomicBoolean> activeFlag = new AtomicReference<>(null);
    private final CopyOnWriteArrayList<ProgressListener> listeners = new CopyOnWriteArrayList<>();
    private volatile long lastEmitMs;

    IptvAutoEngine(IptvStore store) {
        this(store, IptvStore::fetchTextWithMirrors, IptvAutoEngine::probeStreamHttp, true);
    }

    /** Package-private constructor for deterministic offline tests. */
    IptvAutoEngine(IptvStore store, Fetcher fetcher, Prober prober) {
        this(store, fetcher, prober, false);
    }

    private IptvAutoEngine(IptvStore store, Fetcher fetcher, Prober prober, boolean realProber) {
        this.store = store;
        this.fetcher = fetcher;
        this.prober = prober;
        this.realProber = realProber;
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

    static final class DirectProvinceResult {
        final IptvParser.Playlist playlist;
        final String subscriptionName;
        final String summary;
        final int sourceOk;
        final int sourceTotal;

        DirectProvinceResult(IptvParser.Playlist playlist, String subscriptionName, String summary,
                             int sourceOk, int sourceTotal) {
            this.playlist = playlist;
            this.subscriptionName = subscriptionName;
            this.summary = summary;
            this.sourceOk = sourceOk;
            this.sourceTotal = sourceTotal;
        }
    }

    /** Directly fetch and clean a locked provincial IPTV playlist without probing or mixing public sources. */
    static DirectProvinceResult fetchProvinceDirect(IptvStore store, String province, String isp,
                                                    Fetcher fetcher, boolean checkLocalIpv6) throws IOException {
        BooleanSupplier alive = () -> !Thread.currentThread().isInterrupted();
        IptvDefaults.RemoteRegistry remoteRegistry = resolveRemoteRegistry(store, fetcher, false, alive);
        List<IptvDefaults.SourceSpec> specs = IptvDefaults.provinceSourcesFor(province, isp, remoteRegistry);
        if (specs.isEmpty()) {
            throw new IOException("暂未收录 " + province + " 的省级 IPTV 源，可改用智能测速或手动导入");
        }
        boolean exactMatch = IptvDefaults.hasExactProvinceIsp(province, isp, remoteRegistry);
        List<RawCandidate> collected = new ArrayList<>();
        int okSources = 0;
        for (IptvDefaults.SourceSpec spec : specs) {
            if (!alive.getAsBoolean()) throw new IOException("省级 IPTV 加载已取消");
            try {
                URI uri = IptvParser.validateStreamUri(spec.url);
                if (uri == null) continue;
                String body = fetcher.fetch(uri, FETCH_CONNECT_MS, FETCH_READ_MS, alive);
                if (body == null || body.isEmpty()) continue;
                IptvParser.Playlist parsed = IptvParser.parse(body);
                if (parsed.channels.isEmpty()) continue;
                okSources++;
                Set<String> spamUrls = detectPlaceholderUrls(parsed);
                for (IptvParser.Channel ch : parsed.channels) {
                    if (isNoticeOrAdGroup(ch.group)) continue;
                    for (IptvParser.Line line : ch.lines) {
                        if (!spamUrls.contains(line.url) && !isUnsupportedAutoRelayOrMulticastUrl(line.url)) {
                            collected.add(new RawCandidate(ch.name, ch.group, ch.logo, ch.tvgId, line));
                        }
                    }
                }
            } catch (Exception ignored) {}
        }
        if (collected.isEmpty()) {
            throw new IOException("拉取 " + province + IptvDefaults.ispLabel(isp) + " IPTV 清单失败，请稍后重试");
        }
        List<RawCandidate> deduped = dedupeCandidates(collected);
        boolean ipv6Available = !checkLocalIpv6 || hasGlobalIpv6();
        List<RawCandidate> usable = new ArrayList<>(deduped.size());
        for (RawCandidate c : deduped) {
            if (!ipv6Available && isIpv6LiteralUrl(c.line.url)) continue;
            usable.add(c);
        }
        if (usable.isEmpty()) usable = deduped; // Preserve IPv6-only playlists if filtering dropped everything
        IptvParser.Playlist clean = assembleDirectPlaylist(usable, MAX_LINES_PER_CHANNEL, province);
        if (clean.channels.isEmpty()) {
            throw new IOException(province + IptvDefaults.ispLabel(isp) + " IPTV 未解析出可用频道");
        }
        int totalLines = 0;
        for (IptvParser.Channel ch : clean.channels) totalLines += ch.lines.size();
        String subName = exactMatch
            ? (province + IptvDefaults.ispLabel(isp) + " IPTV")
            : (province + " IPTV（同省单播）");
        String summary = subName + " · " + clean.channels.size() + " 台（" + totalLines + " 条线路 · 仅省级 IPTV）";
        return new DirectProvinceResult(clean, subName, summary, okSources, specs.size());
    }

    /** Synchronous full pipeline — invoked by background worker or directly in offline tests. */
    RunResult runSync(AtomicBoolean aliveFlag, boolean forceReprobe) {
        BooleanSupplier alive = () -> aliveFlag == null || aliveFlag.get();
        try {
            // 1. Assemble geo-matched provincial ISP sources (preferring dynamic remote GitHub registry) + public sources
            List<IptvDefaults.SourceSpec> publicSources = store.getAutoSources();
            if (publicSources.isEmpty()) publicSources = IptvDefaults.PUBLIC_SOURCES;

            GeoInfo geo = resolveGeo(alive);
            String geoText = geo == null ? "" : geo.displayText();
            IptvDefaults.RemoteRegistry remoteRegistry = resolveRemoteRegistry(forceReprobe, alive);
            if (!alive.getAsBoolean()) return finishCancelled(geoText);

            List<IptvDefaults.SourceSpec> allSources = new ArrayList<>();
            Set<String> seenSourceUrls = new LinkedHashSet<>();
            int addedGeo = 0;
            if (geo != null) {
                for (IptvDefaults.SourceSpec gs : IptvDefaults.provinceSourcesFor(geo.province, geo.isp, remoteRegistry)) {
                    if (seenSourceUrls.add(gs.url)) {
                        allSources.add(gs);
                        addedGeo++;
                    }
                }
            }
            boolean provinceOnly = geo != null && geo.manual && addedGeo > 0 && store.isProvinceOnly();
            if (!provinceOnly) {
                for (IptvDefaults.SourceSpec s : publicSources) {
                    if (seenSourceUrls.add(s.url)) {
                        allSources.add(s);
                    }
                }
            }
            if (!alive.getAsBoolean()) return finishCancelled(geoText);

            String regTag = remoteRegistry != null ? "云端省源" : "省源";
            String fetchHint;
            if (provinceOnly) {
                fetchHint = "已锁定 " + geoText + "，仅拉取 " + addedGeo + " 个" + regTag + "（不混入公开源）…";
            } else if (addedGeo > 0) {
                fetchHint = "归属 " + geoText + "，拉取 " + allSources.size() + " 个直播源（含 " + addedGeo + " 个" + regTag + "）…";
            } else if (geo != null && geo.manual) {
                fetchHint = "暂未收录 " + geoText + " 省源，已回落拉取 " + allSources.size() + " 个公开直播源…";
            } else {
                fetchHint = "正在拉取 " + allSources.size() + " 个公开直播源…";
            }
            updateProgress(true, "fetching", fetchHint, 0, allSources.size(), 0, geoText, "", true, false);

            // 2. Fetch and parse all sources concurrently (failures skip without blocking)
            FetchBatch fetched = fetchAllSources(allSources, alive, geoText);
            if (!alive.getAsBoolean()) return finishCancelled(geoText);
            if (fetched.candidates.isEmpty()) {
                String msg = "拉取直播源失败（0 个可用列表），已保留原有频道";
                updateProgress(false, "error", msg, 0, 0, 0, geoText, msg, true, true);
                return new RunResult(false, false, 0, 0, 0, fetched.okSources, allSources.size(), geoText, "", msg);
            }

            // 3. Dedupe candidate lines by (url, ua, referer) and drop user-blocked polluted URLs
            List<RawCandidate> deduped = dedupeCandidates(fetched.candidates);
            Set<String> blockedUrls = store != null ? store.blockedLineUrlSet() : Collections.emptySet();
            if (!blockedUrls.isEmpty()) {
                List<RawCandidate> unblocked = new ArrayList<>(deduped.size());
                for (RawCandidate c : deduped) {
                    if (c.line.url != null && !blockedUrls.contains(c.line.url.trim())) {
                        unblocked.add(c);
                    }
                }
                deduped = unblocked;
            }
            if (!alive.getAsBoolean()) return finishCancelled(geoText);

            // 4. Load 24h probe cache unless forceReprobe
            long now = System.currentTimeMillis();
            Map<String, ProbeResult> probeMap = new ConcurrentHashMap<>();
            if (!forceReprobe) {
                Map<String, ProbeResult> cached = loadProbeCache(store.probeCacheFile(), now);
                probeMap.putAll(cached);
            }

            boolean ipv6Available = !realProber || hasGlobalIpv6();
            List<RawCandidate> needProbe = new ArrayList<>();
            int initialOk = 0;
            for (RawCandidate c : deduped) {
                ProbeResult hit = probeMap.get(c.line.url);
                if (hit == null) {
                    if (!ipv6Available && isIpv6LiteralUrl(c.line.url)) {
                        probeMap.put(c.line.url, new ProbeResult(false, 0, false, false, now));
                    } else {
                        needProbe.add(c);
                    }
                } else if (hit.ok) {
                    initialOk++;
                }
            }

            // 5. Pass 1: high-concurrency speed probe with host interleaving & dead-host circuit breaker
            if (!needProbe.isEmpty()) {
                List<RawCandidate> ordered = realProber ? interleaveByHost(needProbe) : needProbe;
                HostBreaker breaker = realProber ? new HostBreaker(HOST_FAIL_THRESHOLD) : null;
                updateProgress(true, "probing", "测速筛选 0/" + ordered.size() + "…",
                    0, ordered.size(), initialOk, geoText, "", true, false);
                probeBatch(ordered, PROBE_CONCURRENCY, PROBE_TIMEOUT_MS, probeMap, initialOk,
                    "probing", "测速筛选", geoText, breaker, alive);
                if (!alive.getAsBoolean()) {
                    saveProbeCache(store.probeCacheFile(), probeMap, System.currentTimeMillis());
                    return finishCancelled(geoText);
                }

                // 6. Pass 2: low-concurrency retry for timed-out streams whose host isn't circuit-broken (cap 32)
                List<RawCandidate> retryList = new ArrayList<>();
                for (RawCandidate c : ordered) {
                    ProbeResult r = probeMap.get(c.line.url);
                    if (r != null && r.timedOut && (breaker == null || !breaker.isTripped(hostPortKey(c.line.url)))) {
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
                        "retrying", "低并发复测", geoText, null, alive);
                    if (!alive.getAsBoolean()) {
                        saveProbeCache(store.probeCacheFile(), probeMap, System.currentTimeMillis());
                        return finishCancelled(geoText);
                    }
                    long doneTs = System.currentTimeMillis();
                    for (Map.Entry<String, ProbeResult> e : retryResults.entrySet()) {
                        ProbeResult r = e.getValue();
                        // Never keep still-timed-out dead lines as usable "unknown" channels
                        probeMap.put(e.getKey(), new ProbeResult(r.ok, r.latencyMs, false, false, doneTs, r.heightHint));
                    }
                }
                saveProbeCache(store.probeCacheFile(), probeMap, System.currentTimeMillis());
            }

            if (!alive.getAsBoolean()) return finishCancelled(geoText);

            // 7. Build multi-line ranked playlist (top 5 fastest lines per channel)
            String preferredProvince = geo == null ? "" : geo.province;
            IptvParser.Playlist ranked = assembleRankedPlaylist(deduped, probeMap, MAX_LINES_PER_CHANNEL, preferredProvince);
            if (ranked.channels.isEmpty()) {
                String msg = "共检测 " + deduped.size() + " 条线路但当前网络均不可用，已保留原有频道";
                updateProgress(false, "error", msg, deduped.size(), deduped.size(), 0, geoText, msg, true, true);
                return new RunResult(false, false, 0, 0, deduped.size(), fetched.okSources, allSources.size(), geoText, "", msg);
            }

            int totalLines = 0;
            for (IptvParser.Channel ch : ranked.channels) totalLines += ch.lines.size();
            String summary = "可用 " + ranked.channels.size() + " 台（" + totalLines + " 条线路 / 测速 " + deduped.size() + "）"
                + (geoText.isEmpty() ? "" : " · " + geoText)
                + (provinceOnly ? " · 仅省源" : "");

            if (provinceOnly) {
                String provSubName = geo.province + IptvDefaults.ispLabel(geo.isp) + " IPTV（测速）";
                store.saveAutoSubscription(ranked, summary, provSubName, "auto", true, geo.province, geo.isp);
            } else {
                store.saveAutoSubscription(ranked, summary, IptvDefaults.AUTO_SOURCE_NAME, "auto", false, "", "");
            }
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
        // 1. Prefer direct Chinese domestic IP-geo APIs (pconline is direct CN in ~400ms even behind split-routing proxies)
        GeoInfo cn1 = tryDetectGeoPconline(fetcher, alive);
        if (cn1 != null) return cn1;
        GeoInfo cn2 = tryDetectGeoIpip(fetcher, alive);
        if (cn2 != null) return cn2;
        // 2. Fallback to ip-api.com
        try {
            if (alive != null && !alive.getAsBoolean()) return null;
            URI uri = URI.create(IptvDefaults.GEO_API_URL);
            String body = fetcher.fetch(uri, 3000, 3500, alive);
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

    private static GeoInfo tryDetectGeoIpip(Fetcher fetcher, BooleanSupplier alive) {
        try {
            if (alive != null && !alive.getAsBoolean()) return null;
            String body = fetcher.fetch(URI.create(IptvDefaults.GEO_API_CN_PRIMARY), 2500, 3000, alive);
            if (body == null || body.isEmpty()) return null;
            JSONObject obj = new JSONObject(body.trim());
            if (!"ok".equalsIgnoreCase(obj.optString("ret", ""))) return null;
            JSONObject data = obj.optJSONObject("data");
            if (data == null) return null;
            org.json.JSONArray loc = data.optJSONArray("location");
            if (loc == null || loc.length() < 2) return null;
            String province = IptvDefaults.normalizeProvince(loc.optString(1, ""));
            if (province.isEmpty()) return null;
            String ispRaw = loc.length() >= 5 ? loc.optString(4, "") : "";
            return new GeoInfo(province, IptvDefaults.normalizeIsp(ispRaw), false);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static GeoInfo tryDetectGeoPconline(Fetcher fetcher, BooleanSupplier alive) {
        try {
            if (alive != null && !alive.getAsBoolean()) return null;
            String body = fetcher.fetch(URI.create(IptvDefaults.GEO_API_CN_FALLBACK), 2500, 3000, alive);
            if (body == null || body.isEmpty()) return null;
            int s = body.indexOf('{');
            int e = body.lastIndexOf('}');
            if (s < 0 || e <= s) return null;
            JSONObject obj = new JSONObject(body.substring(s, e + 1));
            String province = IptvDefaults.normalizeProvince(obj.optString("pro", ""));
            if (province.isEmpty()) return null;
            String isp = IptvDefaults.normalizeIsp(obj.optString("addr", ""));
            return new GeoInfo(province, isp, false);
        } catch (Exception ignored) {
            return null;
        }
    }

    private IptvDefaults.RemoteRegistry resolveRemoteRegistry(boolean forceRefresh, BooleanSupplier alive) {
        return resolveRemoteRegistry(store, fetcher, forceRefresh, alive);
    }

    static IptvDefaults.RemoteRegistry resolveRemoteRegistry(IptvStore store, Fetcher fetcher,
                                                             boolean forceRefresh, BooleanSupplier alive) {
        long now = System.currentTimeMillis();
        IptvStore.CachedRemoteRegistry cached = store.loadCachedRemoteRegistry();
        if (!forceRefresh && cached != null && cached.registry != null
                && (now - cached.fetchedAt) >= 0 && (now - cached.fetchedAt) < IptvDefaults.REMOTE_REGISTRY_TTL_MS) {
            return cached.registry;
        }
        try {
            if (alive != null && !alive.getAsBoolean()) {
                return cached == null ? null : cached.registry;
            }
            URI uri = URI.create(IptvDefaults.REMOTE_ISP_REGISTRY_URL);
            String body = fetcher.fetch(uri, FETCH_CONNECT_MS, FETCH_READ_MS, alive);
            if (body != null && !body.trim().isEmpty()) {
                IptvDefaults.RemoteRegistry fresh = store.saveRemoteRegistry(body, System.currentTimeMillis());
                if (fresh != null) return fresh;
            }
        } catch (Exception ignored) {}
        return cached == null ? null : cached.registry;
    }

    /** Filter out upstream sponsor/disclaimer banner pseudo-groups (not real TV channel groups). */
    static boolean isNoticeOrAdGroup(String group) {
        if (group == null) return false;
        String g = group.trim();
        if (g.isEmpty()) return false;
        return g.contains("赞助") || g.contains("请勿相信") || g.contains("广告")
            || g.contains("免责声明") || g.contains("更新公告") || g.contains("防失联");
    }

    /** Auto-scraped online playlists must not feed LAN udpxy templates or multicast relay streams
     *  into mobile/TV direct playback (manual user subscriptions still allow LAN udpxy in IptvParser). */
    static boolean isUnsupportedAutoRelayOrMulticastUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isEmpty()) return true;
        URI uri = IptvParser.validateStreamUri(rawUrl);
        if (uri == null) return true;
        String host = uri.getHost();
        if (host == null || host.isEmpty()) return true;
        if (isPrivateLanIpv4Literal(host)) return true;
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        if (MULTICAST_PATH.matcher(path).find()) return true;
        String pathAndQuery = path + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        return MULTICAST_IPV4_IN_PATH.matcher(pathAndQuery).find();
    }

    private static boolean isPrivateLanIpv4Literal(String host) {
        String[] parts = host.split("\\.");
        if (parts.length != 4) return false;
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            try {
                octets[i] = Integer.parseInt(parts[i]);
                if (octets[i] < 0 || octets[i] > 255) return false;
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        int a = octets[0], b = octets[1];
        return a == 10
            || (a == 192 && b == 168)
            || (a == 172 && b >= 16 && b <= 31)
            || (a == 169 && b == 254)
            || (a == 100 && b >= 64 && b <= 127)
            || a >= 224;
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
                                Set<String> spamUrls = detectPlaceholderUrls(parsed);
                                for (IptvParser.Channel ch : parsed.channels) {
                                    if (isNoticeOrAdGroup(ch.group)) continue;
                                    for (IptvParser.Line line : ch.lines) {
                                        if (!spamUrls.contains(line.url) && !isUnsupportedAutoRelayOrMulticastUrl(line.url)) {
                                            items.add(new RawCandidate(ch.name, ch.group, ch.logo, ch.tvgId, line));
                                        }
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

    /** Detect placeholder/error-video URLs repeated across >= PLACEHOLDER_REPEAT_LIMIT distinct
     *  channels in a single source (e.g. Meroser.mp4 mapped to 154 dead channels). */
    static Set<String> detectPlaceholderUrls(IptvParser.Playlist playlist) {
        Set<String> spam = new LinkedHashSet<>();
        if (playlist == null || playlist.channels.isEmpty()) return spam;
        Map<String, Set<String>> urlToChannels = new LinkedHashMap<>();
        for (IptvParser.Channel ch : playlist.channels) {
            String cname = normalizeChannelNameKey(ch.name);
            for (IptvParser.Line l : ch.lines) {
                if (l == null || l.url == null || l.url.isEmpty()) continue;
                urlToChannels.computeIfAbsent(l.url, k -> new LinkedHashSet<>()).add(cname);
            }
        }
        for (Map.Entry<String, Set<String>> e : urlToChannels.entrySet()) {
            if (e.getValue().size() >= PLACEHOLDER_REPEAT_LIMIT) spam.add(e.getKey());
        }
        return spam;
    }

    /** Fast local network-interface check (<2ms, zero I/O) for global IPv6 connectivity. */
    static boolean hasGlobalIpv6() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> ifaces = java.net.NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                java.net.NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress addr = addrs.nextElement();
                    if (addr instanceof java.net.Inet6Address
                            && !addr.isLoopbackAddress()
                            && !addr.isLinkLocalAddress()
                            && !addr.isSiteLocalAddress()
                            && !addr.isAnyLocalAddress()
                            && !addr.isMulticastAddress()) {
                        byte[] b = addr.getAddress();
                        if (b.length == 16 && (b[0] & 0xE0) == 0x20) return true; // Global unicast 2000::/3
                    }
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    static boolean isIpv6LiteralUrl(String url) {
        return url != null && url.contains("://[");
    }

    static String hostPortKey(String url) {
        if (url == null) return "";
        try {
            URI u = URI.create(url);
            String host = u.getHost();
            if (host == null) return "";
            int port = u.getPort();
            return port > 0 ? (host.toLowerCase(Locale.ROOT) + ":" + port) : host.toLowerCase(Locale.ROOT);
        } catch (Exception ignored) {
            return "";
        }
    }

    /** Round-robin interleave candidates across distinct host:port buckets so a dead host
     *  never monopolizes all worker threads and triggers the circuit breaker quickly. */
    static List<RawCandidate> interleaveByHost(List<RawCandidate> input) {
        if (input == null || input.size() <= 2) return input == null ? Collections.emptyList() : input;
        Map<String, List<RawCandidate>> buckets = new LinkedHashMap<>();
        for (RawCandidate c : input) {
            String hk = hostPortKey(c.line.url);
            buckets.computeIfAbsent(hk, k -> new ArrayList<>()).add(c);
        }
        List<RawCandidate> out = new ArrayList<>(input.size());
        int round = 0;
        while (out.size() < input.size()) {
            boolean progressed = false;
            for (List<RawCandidate> b : buckets.values()) {
                if (round < b.size()) {
                    out.add(b.get(round));
                    progressed = true;
                }
            }
            if (!progressed) break;
            round++;
        }
        return out;
    }

    /** Per-run dead-host circuit breaker: once a host:port fails/times out N times with 0 successes,
     *  remaining URLs on that host fail-fast in 0ms instead of burning minutes on dead servers. */
    static final class HostBreaker {
        private final int threshold;
        private final ConcurrentHashMap<String, int[]> stats = new ConcurrentHashMap<>();

        HostBreaker(int threshold) {
            this.threshold = Math.max(2, threshold);
        }

        boolean isTripped(String hostKey) {
            if (hostKey == null || hostKey.isEmpty()) return false;
            int[] pair = stats.get(hostKey);
            return pair != null && pair[0] == 0 && pair[1] >= threshold;
        }

        void record(String hostKey, boolean ok) {
            if (hostKey == null || hostKey.isEmpty()) return;
            stats.compute(hostKey, (k, v) -> {
                if (v == null) v = new int[2];
                if (ok) v[0]++;
                else v[1]++;
                return v;
            });
        }
    }

    private void probeBatch(List<RawCandidate> list, int concurrency, int timeoutMs,
                            Map<String, ProbeResult> target, int baseOkCount,
                            String phase, String label, String geoText,
                            HostBreaker breaker, BooleanSupplier alive) {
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
                    String hk = breaker != null ? hostPortKey(item.line.url) : "";
                    ProbeResult res;
                    if (breaker != null && breaker.isTripped(hk)) {
                        res = new ProbeResult(false, 0, false, false, System.currentTimeMillis());
                    } else {
                        res = prober.probe(item.line, timeoutMs, alive);
                        if (breaker != null && res != null) {
                            breaker.record(hk, res.ok);
                        }
                    }
                    if (res != null) {
                        target.put(item.line.url, res);
                        if (res.ok) foundOk.incrementAndGet();
                    }
                    int d = done.incrementAndGet();
                    boolean milestone = (d == list.size()) || (d % 16 == 0);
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

    /** Probe a single IPTV stream URL with a strict wall-clock deadline:
     *  - Checks HTTP 2xx AND reads actual body prefix for EVERY stream (not only .m3u8 URLs).
     *  - For HLS (#EXTM3U): requires at least one media/variant URI AND verifies the first
     *    segment/variant is reachable (eliminating dead-segment 404 playlists).
     *  - For non-HLS streams: rejects HTML/JSON/XML/text error pages & 0-byte bodies,
     *    requiring real binary media bytes (MPEG-TS/FLV/MP4/MKV/media stream). */
    static ProbeResult probeStreamHttp(IptvParser.Line line, int timeoutMs, BooleanSupplier alive) {
        long t0 = System.nanoTime();
        long now = System.currentTimeMillis();
        if (line == null || line.url == null) return new ProbeResult(false, timeoutMs, false, false, now);
        URI uri = IptvParser.validateStreamUri(line.url);
        if (uri == null) return new ProbeResult(false, 0, false, false, now);
        String ua = line.userAgent.isEmpty() ? IptvStore.SUB_UA : line.userAgent;
        String path = uri.getPath();
        boolean expectsM3u8 = path != null && path.toLowerCase(Locale.ROOT).endsWith(".m3u8");
        long deadlineNanos = t0 + TimeUnit.MILLISECONDS.toNanos(Math.max(1500, timeoutMs));
        int connectMs = Math.min(2_000, Math.max(1000, timeoutMs));
        try (IptvHttp.Reply reply = IptvHttp.open(uri, ua, line.referer, null, false, connectMs, timeoutMs, deadlineNanos, alive)) {
            int ttfbMs = (int) Math.min(Integer.MAX_VALUE, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
            if (reply.code < 200 || reply.code >= 300 || reply.stream == null) {
                return new ProbeResult(false, ttfbMs, false, false, System.currentTimeMillis());
            }
            String finalPath = reply.finalUri != null && reply.finalUri.getPath() != null
                ? reply.finalUri.getPath().toLowerCase(Locale.ROOT) : "";
            boolean isHlsHint = expectsM3u8 || finalPath.endsWith(".m3u8")
                || IptvMediaProxy.isPlaylistContentType(reply.contentType);
            byte[] buf = new byte[isHlsHint ? 4096 : 2048];
            int n = readProbeBytes(reply.stream, buf, isHlsHint);
            if (n <= 0) {
                return new ProbeResult(false, ttfbMs, false, false, System.currentTimeMillis());
            }
            String head = new String(buf, 0, Math.min(n, 4096), StandardCharsets.UTF_8);
            String finalUrl = reply.finalUri == null ? line.url : reply.finalUri.toASCIIString();

            if (head.contains("#EXTM3U")) {
                URI baseUri = reply.finalUri != null ? reply.finalUri : uri;
                String targetRef = pickFirstHlsTarget(head, baseUri);
                if (targetRef == null || targetRef.isEmpty()) {
                    return new ProbeResult(false, ttfbMs, false, false, System.currentTimeMillis());
                }
                URI targetUri = IptvMediaProxy.resolveSafe(baseUri, targetRef);
                if (targetUri == null) {
                    return new ProbeResult(false, ttfbMs, false, false, System.currentTimeMillis());
                }
                // Verify the first variant/media segment is actually alive (catches 404/HTML segments)
                long remMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                long segBudgetMs = Math.min(2_000L, Math.max(1_200L, remMs));
                long segDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(segBudgetMs);
                boolean targetAlive = probeTargetAlive(targetUri, ua, line.referer,
                    head.contains("#EXT-X-STREAM-INF"), (int) segBudgetMs, segDeadline, alive);
                if (!targetAlive) {
                    return new ProbeResult(false, ttfbMs, false, false, System.currentTimeMillis());
                }
                int heightHint = inferHeightHint(finalUrl, line.url, line.label, head);
                return new ProbeResult(true, Math.max(1, ttfbMs), false, false, System.currentTimeMillis(), heightHint);
            }

            // Not an HLS playlist
            if (expectsM3u8 || finalPath.endsWith(".m3u8")) {
                return new ProbeResult(false, ttfbMs, false, false, System.currentTimeMillis());
            }
            if (!isValidNonHlsMediaPayload(buf, n, reply.contentType)) {
                return new ProbeResult(false, ttfbMs, false, false, System.currentTimeMillis());
            }
            int heightHint = inferHeightHint(finalUrl, line.url, line.label, "");
            return new ProbeResult(true, Math.max(1, ttfbMs), false, false, System.currentTimeMillis(), heightHint);
        } catch (SocketTimeoutException timeout) {
            int elapsed = (int) Math.min(Integer.MAX_VALUE, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
            return new ProbeResult(false, elapsed, false, true, System.currentTimeMillis());
        } catch (IOException error) {
            int elapsed = (int) Math.min(Integer.MAX_VALUE, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
            String msg = error.getMessage();
            boolean looksTimeout = msg != null && (msg.toLowerCase(Locale.ROOT).contains("timed out")
                || msg.toLowerCase(Locale.ROOT).contains("timeout")
                || msg.toLowerCase(Locale.ROOT).contains("canceled"));
            return new ProbeResult(false, elapsed, false, looksTimeout, System.currentTimeMillis());
        }
    }

    private static int readProbeBytes(InputStream in, byte[] buf, boolean readFullPlaylist) throws IOException {
        int total = 0;
        boolean playlistDetected = readFullPlaylist;
        while (total < buf.length) {
            int n = in.read(buf, total, buf.length - total);
            if (n <= 0) break;
            total += n;
            if (!playlistDetected && total >= 7 && IptvMediaProxy.startsWithExtM3u(buf, total)) {
                playlistDetected = true;
            }
            if (!playlistDetected && total >= 512) break;
            if (playlistDetected && total >= 256) {
                String soFar = new String(buf, 0, total, StandardCharsets.UTF_8);
                if (soFar.contains("#EXTM3U") && !soFar.contains("#EXT-X-STREAM-INF") && hasPlaylistUriLine(soFar)) {
                    break;
                }
            }
        }
        return total;
    }

    private static boolean hasPlaylistUriLine(String text) {
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (!t.isEmpty() && !t.startsWith("#")) return true;
        }
        return false;
    }

    private static String pickFirstHlsTarget(String playlistText, URI baseUri) {
        if (playlistText == null) return null;
        if (playlistText.contains("#EXT-X-STREAM-INF") && baseUri != null) {
            IptvCastProxy.VariantInfo best = IptvCastProxy.pickBestVariantInfo(playlistText, baseUri);
            if (best != null && best.uri != null) return best.uri.toASCIIString();
        }
        for (String line : playlistText.split("\n")) {
            String t = line.trim();
            if (!t.isEmpty() && !t.startsWith("#")) return t;
        }
        return null;
    }

    private static boolean probeTargetAlive(URI targetUri, String ua, String referer, boolean expectPlaylist,
                                            int timeoutMs, long deadlineNanos, BooleanSupplier alive) {
        try (IptvHttp.Reply r = IptvHttp.open(targetUri, ua, referer, null, false,
                Math.min(2000, timeoutMs), timeoutMs, deadlineNanos, alive)) {
            if (r.code < 200 || r.code >= 300 || r.stream == null) return false;
            byte[] buf = new byte[expectPlaylist ? 2048 : 512];
            int n = readProbeBytes(r.stream, buf, expectPlaylist);
            if (n <= 0) return false;
            if (expectPlaylist) {
                String head = new String(buf, 0, n, StandardCharsets.UTF_8);
                return head.contains("#EXTM3U") && hasPlaylistUriLine(head);
            }
            return !looksLikeTextErrorPage(buf, n, r.contentType);
        } catch (IOException ignored) {
            return false;
        }
    }

    /** Validate a non-HLS HTTP 2xx body prefix: reject HTML/JSON/XML/text error pages and require
     *  genuine binary media signatures or binary stream content. */
    static boolean isValidNonHlsMediaPayload(byte[] buf, int len, String contentType) {
        if (buf == null || len <= 0) return false;
        if (looksLikeTextErrorPage(buf, len, contentType)) return false;
        // 1. Explicit binary container signatures
        // MPEG-TS sync byte 0x47 (with 188-byte stride check when >= 189 bytes)
        if ((buf[0] & 0xFF) == 0x47 && (len < 189 || (buf[188] & 0xFF) == 0x47)) return true;
        // FLV header "FLV"
        if (len >= 3 && buf[0] == 'F' && buf[1] == 'L' && buf[2] == 'V') return true;
        // MP4 / ISO BMFF box ("ftyp" or "moov" or "styp" at offset 4)
        if (len >= 8 && ((buf[4] == 'f' && buf[5] == 't' && buf[6] == 'y' && buf[7] == 'p')
                || (buf[4] == 's' && buf[5] == 't' && buf[6] == 'y' && buf[7] == 'p')
                || (buf[4] == 'm' && buf[5] == 'o' && buf[6] == 'o' && buf[7] == 'v'))) return true;
        // Matroska / WebM EBML header 0x1A 0x45 0xDF 0xA3
        if (len >= 4 && (buf[0] & 0xFF) == 0x1A && (buf[1] & 0xFF) == 0x45
                && (buf[2] & 0xFF) == 0xDF && (buf[3] & 0xFF) == 0xA3) return true;
        // Ogg "OggS"
        if (len >= 4 && buf[0] == 'O' && buf[1] == 'g' && buf[2] == 'g' && buf[3] == 'S') return true;
        // 2. Binary stream data with media MIME or clear non-text binary bytes
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        boolean mediaMime = ct.contains("video/") || ct.contains("audio/") || ct.contains("mp2t")
            || ct.contains("octet-stream") || ct.contains("x-flv");
        int binaryCount = 0;
        int checkLen = Math.min(len, 512);
        for (int i = 0; i < checkLen; i++) {
            int b = buf[i] & 0xFF;
            if (b == 0 || (b < 0x09) || (b > 0x0D && b < 0x20)) binaryCount++;
        }
        if (binaryCount >= 4 && len >= 64) return true;
        return mediaMime && len >= 188;
    }

    static boolean looksLikeTextErrorPage(byte[] buf, int len, String contentType) {
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        String head = new String(buf, 0, Math.min(len, 512), StandardCharsets.UTF_8).trim();
        String low = head.toLowerCase(Locale.ROOT);
        if (low.startsWith("<!doctype") || low.startsWith("<html") || low.contains("<html")
                || low.contains("<head>") || low.contains("<body") || low.contains("<title>")
                || low.startsWith("<?xml") || low.startsWith("<error")) {
            return true;
        }
        if (ct.contains("text/html") || ct.contains("application/json") || ct.contains("application/xhtml")) {
            return true;
        }
        if ((head.startsWith("{") && head.contains("\":")) || (head.startsWith("[{") && head.contains("\":"))) {
            return true;
        }
        return false;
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
        return assembleRankedPlaylist(candidates, probeMap, maxLinesPerChannel, "");
    }

    static IptvParser.Playlist assembleRankedPlaylist(List<RawCandidate> candidates,
                                                      Map<String, ProbeResult> probeMap,
                                                      int maxLinesPerChannel,
                                                      String preferredProvince) {
        Map<String, ChannelBucket> buckets = new LinkedHashMap<>();
        for (RawCandidate c : candidates) {
            ProbeResult pr = probeMap.get(c.line.url);
            if (pr == null || !pr.isUsable()) continue;
            String nameKey = normalizeChannelNameKey(c.name);
            if (nameKey.isEmpty()) continue;
            ChannelBucket bucket = buckets.get(nameKey);
            if (bucket == null) {
                String grp = (c.group == null || c.group.trim().isEmpty()) ? IptvParser.DEFAULT_GROUP : c.group.trim();
                bucket = new ChannelBucket(IptvLogoResolver.cleanDisplayName(c.name), grp, c.logo, c.tvgId);
                buckets.put(nameKey, bucket);
            } else {
                if (isGenericGroup(bucket.group) && !isGenericGroup(c.group)) {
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

        // Group channels and order priority groups (央视 -> 卫视 -> 4K/高清 -> 本省地方 -> 其他 -> 未分组)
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
            String grp = IptvLogoResolver.inferGroupIfGeneric(bucket.group, bucket.displayName, preferredProvince);
            String id = IptvParser.channelId(IptvParser.channelKey(grp, bucket.displayName));
            IptvParser.Channel ch = new IptvParser.Channel(id, bucket.displayName, grp, bucket.logo, bucket.tvgId, topLines);
            byGroup.computeIfAbsent(grp, k -> new ArrayList<>()).add(ch);
        }

        List<String> orderedGroups = new ArrayList<>(byGroup.keySet());
        Collections.sort(orderedGroups, (a, b) -> Integer.compare(groupRank(a, preferredProvince), groupRank(b, preferredProvince)));

        List<IptvParser.Channel> finalChannels = new ArrayList<>();
        for (String grp : orderedGroups) {
            List<IptvParser.Channel> grpList = byGroup.get(grp);
            if (grpList != null) finalChannels.addAll(grpList);
        }
        return new IptvParser.Playlist(orderedGroups, finalChannels);
    }

    /** Direct provincial IPTV assembly without speed probing: aggregates duplicate channels,
     *  orders lines by resolution hint (4K > 1080P > standard > SD) preserving source order on ties,
     *  and prioritizes 央视 -> 卫视 -> 4K/高清 -> local province -> others -> 未分组. */
    static IptvParser.Playlist assembleDirectPlaylist(List<RawCandidate> candidates,
                                                      int maxLinesPerChannel,
                                                      String preferredProvince) {
        Map<String, ChannelBucket> buckets = new LinkedHashMap<>();
        for (RawCandidate c : candidates) {
            if (c == null || c.line == null || c.line.url == null || c.line.url.isEmpty()) continue;
            if (isNoticeOrAdGroup(c.group)) continue;
            String nameKey = normalizeChannelNameKey(c.name);
            if (nameKey.isEmpty()) continue;
            ChannelBucket bucket = buckets.get(nameKey);
            if (bucket == null) {
                String grp = (c.group == null || c.group.trim().isEmpty()) ? IptvParser.DEFAULT_GROUP : c.group.trim();
                bucket = new ChannelBucket(IptvLogoResolver.cleanDisplayName(c.name), grp, c.logo, c.tvgId);
                buckets.put(nameKey, bucket);
            } else {
                if (isGenericGroup(bucket.group) && !isGenericGroup(c.group)) {
                    bucket.group = c.group.trim();
                }
                if (bucket.logo.isEmpty() && c.logo != null && !c.logo.isEmpty()) bucket.logo = c.logo;
                if (bucket.tvgId.isEmpty() && c.tvgId != null && !c.tvgId.isEmpty()) bucket.tvgId = c.tvgId;
            }
            int hint = inferHeightHint(null, c.line.url, c.line.label, null);
            bucket.scored.add(new ScoredLine(c.line, null, hint));
        }

        Comparator<ScoredLine> directOrder = (a, b) -> Integer.compare(
            qualityTier(b.heightHint, 1), qualityTier(a.heightHint, 1));

        Map<String, List<IptvParser.Channel>> byGroup = new LinkedHashMap<>();
        int cap = Math.max(1, maxLinesPerChannel);
        for (ChannelBucket bucket : buckets.values()) {
            Collections.sort(bucket.scored, directOrder);
            List<IptvParser.Line> topLines = new ArrayList<>(Math.min(cap, bucket.scored.size()));
            for (ScoredLine sl : bucket.scored) {
                if (topLines.size() >= cap) break;
                String label = sl.line.label;
                if (label == null || label.isEmpty()) {
                    label = sl.heightHint >= 2160 ? "4K"
                        : sl.heightHint >= 1080 ? "1080P"
                        : (sl.heightHint > 0 && sl.heightHint < 720) ? "标清" : "";
                }
                topLines.add(new IptvParser.Line(sl.line.url, sl.line.userAgent, sl.line.referer, label));
            }
            if (topLines.isEmpty()) continue;
            String grp = IptvLogoResolver.inferGroupIfGeneric(bucket.group, bucket.displayName, preferredProvince);
            String id = IptvParser.channelId(IptvParser.channelKey(grp, bucket.displayName));
            IptvParser.Channel ch = new IptvParser.Channel(id, bucket.displayName, grp, bucket.logo, bucket.tvgId, topLines);
            byGroup.computeIfAbsent(grp, k -> new ArrayList<>()).add(ch);
        }

        List<String> orderedGroups = new ArrayList<>(byGroup.keySet());
        Collections.sort(orderedGroups, (a, b) -> Integer.compare(groupRank(a, preferredProvince), groupRank(b, preferredProvince)));

        List<IptvParser.Channel> finalChannels = new ArrayList<>();
        for (String grp : orderedGroups) {
            List<IptvParser.Channel> grpList = byGroup.get(grp);
            if (grpList != null) finalChannels.addAll(grpList);
        }
        return new IptvParser.Playlist(orderedGroups, finalChannels);
    }

    private static final Pattern CHANNEL_QUALITY_NOISE = Pattern.compile(
        "(?i)(?:[\\[(（【]\\s*(?:超高清|超清|高清|标清|蓝光|原画|极速|流畅|fhd|hd|sd|1080p?|720p?|576p?|480p?)\\s*[\\])）】]|(?:超清|高清|标清|蓝光|原画|极速|流畅)|(?<![a-z0-9])[0-9]{1,2}(?:\\.[0-9]+)?m(?:1080p?|720p?|576p?|4k)?(?![a-z0-9])|(?<![a-z0-9])(?:fhd|hd|sd|1080p?|720p?|576p?|480p?)(?![a-z0-9])|(?<=[0-9+\\u4e00-\\u9fa5])(?:fhd|hd|sd)$)");
    private static final Pattern CCTV_PREFIX = Pattern.compile("(?i)^cctv[\\s\\-_]*([0-9]{1,2}\\+?|4k|8k)\\b");
    private static final Pattern CETV_PREFIX = Pattern.compile("(?i)^cetv[\\s\\-_]*([0-9]{1,2})\\b");

    /** Normalize equivalent channel variants (e.g. "CCTV1" & "CCTV-1高清", "湖南卫视" & "湖南卫视高清")
     *  into one canonical merge key so multi-line auto-failover works across upstream providers,
     *  while preserving 4K/8K and "+" channels as distinct entries. */
    static String normalizeChannelNameKey(String name) {
        if (name == null) return "";
        String clean = name.trim().replace('＋', '+').replace('－', '-').replace('—', '-');
        if (clean.isEmpty()) return "";
        String stripped = CHANNEL_QUALITY_NOISE.matcher(clean).replaceAll(" ").trim();
        if (stripped.isEmpty()) stripped = clean;
        String lower = stripped.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        java.util.regex.Matcher cctv = CCTV_PREFIX.matcher(lower);
        if (cctv.find()) {
            String rest = lower.substring(cctv.end()).trim();
            return rest.isEmpty() ? ("cctv" + cctv.group(1)) : ("cctv" + cctv.group(1) + " " + rest);
        }
        java.util.regex.Matcher cetv = CETV_PREFIX.matcher(lower);
        if (cetv.find()) {
            String rest = lower.substring(cetv.end()).trim();
            return rest.isEmpty() ? ("cetv" + cetv.group(1)) : ("cetv" + cetv.group(1) + " " + rest);
        }
        return lower;
    }

    private static boolean isGenericGroup(String g) {
        if (g == null) return true;
        String t = g.trim();
        return t.isEmpty() || IptvParser.DEFAULT_GROUP.equals(t) || "默认分组".equals(t);
    }

    private static int groupRank(String group, String preferredProvince) {
        if (group == null) return 99;
        String g = group.trim();
        if (g.contains("央视") || g.equalsIgnoreCase("CCTV")) return 1;
        if (g.contains("卫视")) return 2;
        if (g.contains("4K") || g.contains("高清")) return 3;
        if (preferredProvince != null && !preferredProvince.isEmpty() && g.contains(preferredProvince)) return 4;
        if (g.contains("省内") || g.contains("省级") || g.contains("省台")) return 5;
        if (isGenericGroup(g)) return 100;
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
            if (root.optInt("v", 1) < CACHE_VERSION) return out;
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
            JSONObject root = new JSONObject().put("v", CACHE_VERSION).put("updatedAt", now).put("entries", entries);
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
