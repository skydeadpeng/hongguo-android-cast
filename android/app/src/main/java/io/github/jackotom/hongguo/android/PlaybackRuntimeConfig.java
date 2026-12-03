package io.github.jackotom.hongguo.android;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Lightweight remote hot-switch for Hongguo playback & detail routes and V5 signing parameters.
 * Fetches android/playback-runtime.json from skydeadpeng/hongguo-android-cast over the
 * domestic mirror ladder (parallel racing in live mode), caches it on disk (30m TTL, stale
 * fallback, 2m failure-triggered refresh cooldown), supports manual in-app refresh, and strictly
 * validates every field against finite allowlists so remote JSON can never inject arbitrary
 * endpoints, hosts, or credentials. Pure Java, compatible with minSdk 23.
 */
final class PlaybackRuntimeConfig {
    static final String REPOSITORY = "skydeadpeng/hongguo-android-cast";
    static final String CANONICAL_RAW_URL =
        "https://raw.githubusercontent.com/" + REPOSITORY + "/main/android/playback-runtime.json";
    static final String JSDELIVR_URL =
        "https://cdn.jsdelivr.net/gh/" + REPOSITORY + "@main/android/playback-runtime.json";
    static final String FASTLY_JSDELIVR_URL =
        "https://fastly.jsdelivr.net/gh/" + REPOSITORY + "@main/android/playback-runtime.json";
    static final String GCORE_JSDELIVR_URL =
        "https://gcore.jsdelivr.net/gh/" + REPOSITORY + "@main/android/playback-runtime.json";
    static final String[] PROXY_HOSTS = {"gh-proxy.com", "v4.gh-proxy.org", "gh-proxy.org", "ghfast.top"};

    static final String ROUTE_PRELOAD_PRIMARY = "preload_primary";
    static final String ROUTE_PRELOAD_BACKUP = "preload_backup";
    static final String ROUTE_PRELOAD_DEVICE = "preload_device";
    static final String ROUTE_PLAYER_V1 = "player_v1";
    static final String ROUTE_PLAYER_V1_DEVICE = "player_v1_device";
    static final String ROUTE_VIDEO_TAB = "video_tab";
    static final String ROUTE_VIDEO_TAB_ALT = "video_tab_alt";
    static final String ROUTE_VIDEO_TAB_DEVICE = "video_tab_device";

    /** Five distinct endpoints/hosts, all using real-device Medusa f21=369 by default (2026-12-03). */
    static final List<String> DEFAULT_ORDER = Collections.unmodifiableList(Arrays.asList(
        ROUTE_PLAYER_V1_DEVICE,
        ROUTE_PRELOAD_DEVICE,
        ROUTE_PRELOAD_BACKUP,
        ROUTE_VIDEO_TAB_DEVICE,
        ROUTE_VIDEO_TAB_ALT
    ));

    private static final Set<String> ALLOWED_ROUTES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        ROUTE_PRELOAD_PRIMARY,
        ROUTE_PRELOAD_BACKUP,
        ROUTE_PRELOAD_DEVICE,
        ROUTE_PLAYER_V1,
        ROUTE_PLAYER_V1_DEVICE,
        ROUTE_VIDEO_TAB,
        ROUTE_VIDEO_TAB_ALT,
        ROUTE_VIDEO_TAB_DEVICE
    )));

    static final int MAX_BYTES = 64 * 1024;
    static final long CACHE_TTL_MS = 30L * 60L * 1000L;
    static final long HOLLOW_REFRESH_COOLDOWN_MS = 2L * 60L * 1000L;
    private static final int CONNECT_TIMEOUT_MS = 3500;
    private static final int READ_TIMEOUT_MS = 4500;
    private static final int RACE_BATCH_SIZE = 4;

    static final class Candidate {
        final String url;
        final String routeKey;
        Candidate(String url, String routeKey) {
            this.url = url;
            this.routeKey = routeKey;
        }
    }

    interface Transport {
        String get(String url);
    }

    static final class Policy {
        static final Policy DEFAULT = new Policy(
            "auto",
            DEFAULT_ORDER,
            "device",
            PlaybackSignerV5.FLAGS_ZERO,
            74532,
            "7.4.5.32",
            PlaybackSignerV5.DEVICE_FIELD21,
            PlaybackSignerV5.DEVICE_FIELD21,
            4,
            1,
            1,
            true,
            74532,
            "7.4.5.32",
            PlaybackSignerV5.DEVICE_FIELD21,
            ""
        );

        final String channel;
        final List<String> order;
        final String medusaMode;
        final String medusaFlags;
        final int versionCode;
        final String versionName;
        final int field21;
        final int deviceField21;
        final int preloadDeviceLevel;
        final int playerDeviceLevel;
        final int videoTabDeviceLevel;
        final boolean sdkFallback;
        final int detailVersionCode;
        final String detailVersionName;
        final int detailField21;
        final String updatedAt;

        Policy(
                String channel,
                List<String> order,
                String medusaMode,
                String medusaFlags,
                int versionCode,
                String versionName,
                int field21,
                int deviceField21,
                int preloadDeviceLevel,
                int playerDeviceLevel,
                int videoTabDeviceLevel,
                boolean sdkFallback,
                int detailVersionCode,
                String detailVersionName,
                int detailField21) {
            this(channel, order, medusaMode, medusaFlags, versionCode, versionName, field21, deviceField21,
                preloadDeviceLevel, playerDeviceLevel, videoTabDeviceLevel, sdkFallback,
                detailVersionCode, detailVersionName, detailField21, "");
        }

        Policy(
                String channel,
                List<String> order,
                String medusaMode,
                String medusaFlags,
                int versionCode,
                String versionName,
                int field21,
                int deviceField21,
                int preloadDeviceLevel,
                int playerDeviceLevel,
                int videoTabDeviceLevel,
                boolean sdkFallback,
                int detailVersionCode,
                String detailVersionName,
                int detailField21,
                String updatedAt) {
            this.channel = channel;
            this.order = Collections.unmodifiableList(new ArrayList<>(order));
            this.medusaMode = medusaMode;
            this.medusaFlags = medusaFlags;
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.field21 = field21;
            this.deviceField21 = deviceField21;
            this.preloadDeviceLevel = preloadDeviceLevel;
            this.playerDeviceLevel = playerDeviceLevel;
            this.videoTabDeviceLevel = videoTabDeviceLevel;
            this.sdkFallback = sdkFallback;
            this.detailVersionCode = detailVersionCode;
            this.detailVersionName = detailVersionName;
            this.detailField21 = detailField21;
            this.updatedAt = updatedAt == null ? "" : updatedAt;
        }

        boolean sdkFirst() {
            return "sdk".equals(channel);
        }

        List<String> effectiveOrder() {
            if ("preload".equals(channel) || "preload_v1".equals(channel)) {
                return Arrays.asList(ROUTE_PRELOAD_PRIMARY, ROUTE_PRELOAD_BACKUP);
            }
            if ("v5".equals(channel) || "player".equals(channel) || "player_v1".equals(channel)) {
                return Arrays.asList(ROUTE_PLAYER_V1_DEVICE, ROUTE_PLAYER_V1);
            }
            if ("device".equals(channel) || "v5_device".equals(channel)) {
                return Arrays.asList(ROUTE_PLAYER_V1_DEVICE, ROUTE_PRELOAD_DEVICE, ROUTE_VIDEO_TAB_DEVICE);
            }
            if ("video_tab".equals(channel) || "videotab".equals(channel) || "tab".equals(channel)) {
                return Arrays.asList(ROUTE_VIDEO_TAB, ROUTE_VIDEO_TAB_ALT, ROUTE_VIDEO_TAB_DEVICE);
            }
            return order.isEmpty() ? DEFAULT_ORDER : order;
        }

        boolean useRealDeviceMedusa(String route) {
            if ("device".equals(medusaMode)) return true;
            if ("classic".equals(medusaMode)) return false;
            return route != null && route.endsWith("_device");
        }

        int field21For(String route) {
            if (route != null && route.endsWith("_device")) return deviceField21;
            return "device".equals(medusaMode) ? deviceField21 : field21;
        }

        boolean detailRealDeviceMedusa() {
            return "device".equals(medusaMode);
        }

        /** True when two policies produce identical routing, endpoints and signing parameters. */
        boolean sameRouting(Policy other) {
            if (this == other) return true;
            if (other == null) return false;
            return versionCode == other.versionCode
                && field21 == other.field21
                && deviceField21 == other.deviceField21
                && preloadDeviceLevel == other.preloadDeviceLevel
                && playerDeviceLevel == other.playerDeviceLevel
                && videoTabDeviceLevel == other.videoTabDeviceLevel
                && sdkFallback == other.sdkFallback
                && detailVersionCode == other.detailVersionCode
                && detailField21 == other.detailField21
                && channel.equals(other.channel)
                && medusaMode.equals(other.medusaMode)
                && medusaFlags.equals(other.medusaFlags)
                && versionName.equals(other.versionName)
                && detailVersionName.equals(other.detailVersionName)
                && effectiveOrder().equals(other.effectiveOrder());
        }

        String summaryLabel() {
            String modeLabel = "device".equals(medusaMode) ? "真机模式" : "classic".equals(medusaMode) ? "经典模式" : "自动模式";
            String f21Label = detailField21 == deviceField21
                ? ("f21=" + detailField21)
                : ("f21=" + detailField21 + "/" + deviceField21);
            return modeLabel + " · " + f21Label + " · " + versionName + "（" + effectiveOrder().size() + " 路）";
        }
    }

    static final class CacheRecord {
        final long fetchedAt;
        final String route;
        final JSONObject payload;
        final Policy policy;

        CacheRecord(long fetchedAt, String route, JSONObject payload, Policy policy) {
            this.fetchedAt = fetchedAt;
            this.route = route == null ? "" : route;
            this.payload = payload;
            this.policy = policy;
        }
    }

    private static final class FetchHit {
        final String routeKey;
        final String raw;
        final Policy policy;
        FetchHit(String routeKey, String raw, Policy policy) {
            this.routeKey = routeKey;
            this.raw = raw;
            this.policy = policy;
        }
    }

    private static final AtomicReference<Policy> ACTIVE = new AtomicReference<>(Policy.DEFAULT);
    private static final AtomicBoolean REFRESHING = new AtomicBoolean();
    private static final Object REFRESH_LOCK = new Object();
    private static volatile File cacheFile;
    private static volatile long lastFetchedAt;
    private static volatile long lastHollowRefreshMs;
    private static volatile String preferredRoute = "";
    private static volatile String activeSource = "builtin";
    private static volatile Transport liveTransportOverride;

    private PlaybackRuntimeConfig() { }

    static Policy current() {
        Policy policy = ACTIVE.get();
        return policy == null ? Policy.DEFAULT : policy;
    }

    /** Test hook: injects an explicit policy without touching disk or spawning threads. */
    static void setForTest(Policy policy) {
        ACTIVE.set(policy == null ? Policy.DEFAULT : policy);
    }

    /** Test hook: injects a custom transport for manual/failure-triggered live refresh tests. */
    static void setLiveTransportForTest(Transport transport, File file) {
        liveTransportOverride = transport;
        cacheFile = file;
        lastHollowRefreshMs = 0L;
    }

    /** Test hook: resets state back to the built-in default policy. */
    static void resetForTest() {
        ACTIVE.set(Policy.DEFAULT);
        cacheFile = null;
        lastFetchedAt = 0L;
        lastHollowRefreshMs = 0L;
        preferredRoute = "";
        activeSource = "builtin";
        liveTransportOverride = null;
        REFRESHING.set(false);
    }

    /** Called once from Application.onCreate(): loads disk cache synchronously, refreshes async if stale. */
    static void install(File file) {
        cacheFile = file;
        long now = System.currentTimeMillis();
        CacheRecord cached = readCache(file);
        if (cached != null) {
            ACTIVE.set(cached.policy);
            lastFetchedAt = cached.fetchedAt;
            preferredRoute = cached.route;
            activeSource = "remote";
            if (cached.fetchedAt > 0 && cached.fetchedAt <= now && (now - cached.fetchedAt) < CACHE_TTL_MS) {
                return;
            }
        }
        refreshAsync();
    }

    /** Snapshot of the currently active runtime config for Settings / About UI. */
    static JSONObject statusJson() {
        Policy policy = current();
        JSONObject out = new JSONObject();
        try {
            out.put("source", activeSource);
            out.put("route", preferredRoute == null ? "" : preferredRoute);
            out.put("updatedAt", policy.updatedAt);
            out.put("fetchedAt", lastFetchedAt);
            out.put("channel", policy.channel);
            out.put("medusaMode", policy.medusaMode);
            out.put("medusaFlags", policy.medusaFlags);
            out.put("versionCode", policy.versionCode);
            out.put("versionName", policy.versionName);
            out.put("field21", policy.field21);
            out.put("deviceField21", policy.deviceField21);
            out.put("detailVersionCode", policy.detailVersionCode);
            out.put("detailVersionName", policy.detailVersionName);
            out.put("detailField21", policy.detailField21);
            out.put("routeCount", policy.effectiveOrder().size());
            out.put("order", new JSONArray(policy.effectiveOrder()));
            out.put("summary", policy.summaryLabel());
        } catch (JSONException ignored) { }
        return out;
    }

    /**
     * User-initiated manual refresh from Settings / About: bypasses cache TTL and failure cooldown,
     * races domestic mirrors, persists and applies the latest remote config immediately.
     */
    static JSONObject refreshManual() throws IOException {
        Policy before = current();
        long now = System.currentTimeMillis();
        File target = cacheFile;
        Transport transport = liveTransportOverride;
        FetchHit hit = transport != null
            ? fetchSequential(candidates(preferredRoute), transport)
            : fetchParallel(candidates(preferredRoute), 10_000L);
        if (hit == null) {
            throw new IOException("暂未获取到远程线路配置，请检查网络后重试");
        }
        applyHit(target, now, hit);
        boolean changed = !before.sameRouting(hit.policy) || !before.updatedAt.equals(hit.policy.updatedAt);
        JSONObject status = statusJson();
        try {
            status.put("refreshed", true);
            status.put("changed", changed);
            status.put("message", changed
                ? ("已更新线路配置：" + hit.policy.summaryLabel())
                : ("当前已是最新线路配置：" + hit.policy.summaryLabel()));
        } catch (JSONException ignored) { }
        return status;
    }

    /**
     * Error-triggered bounded synchronous hot-refresh (called on detail 110001/empty or all-hollow
     * playback rounds). Respects the 2-minute cooldown and stays strictly inert (no network) in
     * offline tests where neither cacheFile nor liveTransportOverride is installed.
     * Returns true iff a remote policy with different routing/signing parameters was loaded.
     */
    static boolean refreshOnFailureBlocking(long budgetMs) {
        File target = cacheFile;
        Transport transport = liveTransportOverride;
        if (target == null && transport == null) return false;
        long clampedBudget = Math.max(1000L, Math.min(4500L, budgetMs));
        Policy before = current();
        synchronized (REFRESH_LOCK) {
            if (!REFRESHING.compareAndSet(false, true)) {
                long waitUntil = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.min(clampedBudget, 2500L));
                while (REFRESHING.get() && System.nanoTime() < waitUntil) {
                    try { Thread.sleep(50L); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return false; }
                }
                return !before.sameRouting(current());
            }
            try {
                long now = System.currentTimeMillis();
                if (lastHollowRefreshMs > 0 && (now - lastHollowRefreshMs) < HOLLOW_REFRESH_COOLDOWN_MS) {
                    return false;
                }
                lastHollowRefreshMs = now;
                FetchHit hit = transport != null
                    ? fetchSequential(candidates(preferredRoute), transport)
                    : fetchParallel(candidates(preferredRoute), clampedBudget);
                if (hit == null) return false;
                applyHit(target, System.currentTimeMillis(), hit);
                return !before.sameRouting(hit.policy);
            } catch (Throwable ignored) {
                return false;
            } finally {
                REFRESHING.set(false);
            }
        }
    }

    /** Non-blocking emergency refresh when playback/detail fails (bounded by 2m cooldown). */
    static void refreshOnHollowAsync() {
        File target = cacheFile;
        if (target == null && liveTransportOverride == null) return;
        long now = System.currentTimeMillis();
        if (lastHollowRefreshMs > 0 && (now - lastHollowRefreshMs) < HOLLOW_REFRESH_COOLDOWN_MS) return;
        lastHollowRefreshMs = now;
        refreshAsync();
    }

    private static void refreshAsync() {
        File target = cacheFile;
        Transport transport = liveTransportOverride;
        if ((target == null && transport == null) || !REFRESHING.compareAndSet(false, true)) return;
        Thread worker = new Thread(() -> {
            try {
                if (transport != null) {
                    refreshNow(target, System.currentTimeMillis(), transport);
                } else {
                    FetchHit hit = fetchParallel(candidates(preferredRoute), 8000L);
                    if (hit != null) {
                        applyHit(target, System.currentTimeMillis(), hit);
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                REFRESHING.set(false);
            }
        }, "hongguo-runtime-config");
        worker.setDaemon(true);
        worker.start();
    }

    static Policy refreshNow(File file, long nowMs, Transport transport) {
        CacheRecord existing = readCache(file);
        String prefer = !preferredRoute.isEmpty() ? preferredRoute : (existing == null ? "" : existing.route);
        FetchHit hit = fetchSequential(candidates(prefer), transport);
        if (hit != null) {
            applyHit(file, nowMs, hit);
            return hit.policy;
        }
        if (existing != null) {
            ACTIVE.set(existing.policy);
            activeSource = "remote";
            return existing.policy;
        }
        return current();
    }

    private static void applyHit(File file, long nowMs, FetchHit hit) {
        if (file != null) {
            try {
                writeCache(file, nowMs, hit.routeKey, new JSONObject(hit.raw.trim()));
            } catch (Exception ignored) { }
        }
        ACTIVE.set(hit.policy);
        lastFetchedAt = nowMs;
        preferredRoute = hit.routeKey;
        activeSource = "remote";
        trace("loaded channel=" + hit.policy.channel + " ver=" + hit.policy.versionName
            + " f21=" + hit.policy.field21 + "/" + hit.policy.deviceField21 + "/" + hit.policy.detailField21
            + " medusa=" + hit.policy.medusaMode + " route=" + hit.routeKey);
    }

    private static FetchHit fetchSequential(List<Candidate> list, Transport transport) {
        for (Candidate candidate : list) {
            String raw = null;
            try {
                raw = transport.get(candidate.url);
            } catch (Exception ignored) { }
            if (raw == null) continue;
            Policy parsed = parse(raw);
            if (parsed != null) {
                return new FetchHit(candidate.routeKey, raw, parsed);
            }
        }
        return null;
    }

    /** Races mirrors in parallel batches so one slow or blocked mirror never stalls hot-switching. */
    private static FetchHit fetchParallel(List<Candidate> list, long budgetMs) {
        if (list.isEmpty()) return null;
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(1000L, budgetMs));
        for (int start = 0; start < list.size(); start += RACE_BATCH_SIZE) {
            long remainMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
            if (remainMs <= 200L) break;
            List<Candidate> batch = list.subList(start, Math.min(list.size(), start + RACE_BATCH_SIZE));
            int connectMs = (int) Math.min(CONNECT_TIMEOUT_MS, Math.max(800L, remainMs - 200L));
            int readMs = (int) Math.min(READ_TIMEOUT_MS, Math.max(800L, remainMs));
            ExecutorService pool = Executors.newFixedThreadPool(batch.size(), runnable -> {
                Thread t = new Thread(runnable, "hongguo-runtime-mirror");
                t.setDaemon(true);
                return t;
            });
            try {
                CompletionService<FetchHit> service = new ExecutorCompletionService<>(pool);
                List<Future<FetchHit>> futures = new ArrayList<>(batch.size());
                for (Candidate candidate : batch) {
                    futures.add(service.submit(() -> {
                        String raw = httpGet(candidate.url, connectMs, readMs);
                        if (raw == null) return null;
                        Policy parsed = parse(raw);
                        return parsed == null ? null : new FetchHit(candidate.routeKey, raw, parsed);
                    }));
                }
                for (int done = 0; done < futures.size(); done++) {
                    long leftMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                    if (leftMs <= 0L) break;
                    Future<FetchHit> finished;
                    try {
                        finished = service.poll(leftMs, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                    if (finished == null) break;
                    try {
                        FetchHit hit = finished.get();
                        if (hit != null) return hit;
                    } catch (Exception ignored) { }
                }
            } finally {
                pool.shutdownNow();
            }
        }
        return null;
    }

    static List<Candidate> candidates(String prefer) {
        List<Candidate> list = new ArrayList<>();
        for (String host : PROXY_HOSTS) {
            list.add(new Candidate("https://" + host + "/" + CANONICAL_RAW_URL, host));
        }
        list.add(new Candidate(JSDELIVR_URL, "jsdelivr"));
        list.add(new Candidate(FASTLY_JSDELIVR_URL, "fastly"));
        list.add(new Candidate(GCORE_JSDELIVR_URL, "gcore"));
        list.add(new Candidate(CANONICAL_RAW_URL, "direct"));
        if (prefer != null && !prefer.isEmpty() && list.size() > 1) {
            int match = -1;
            for (int i = 0; i < list.size(); i++) {
                if (prefer.equals(list.get(i).routeKey)) {
                    match = i;
                    break;
                }
            }
            if (match > 0) {
                Candidate best = list.remove(match);
                list.add(0, best);
            }
        }
        return Collections.unmodifiableList(list);
    }

    static Policy parse(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_BYTES) return null;
        try {
            JSONObject root = new JSONObject(trimmed);
            if (root.optInt("schema", 0) != 1) return null;
            JSONObject playback = root.optJSONObject("playback");
            if (playback == null) return null;

            String updatedAt = validUpdatedAt(root.optString("updatedAt", ""));
            String channel = normalizeChannel(playback.optString("channel", "auto"));
            String medusaMode = normalizeMedusaMode(playback.optString("medusaMode", Policy.DEFAULT.medusaMode));
            String medusaFlags = normalizeMedusaFlags(playback.optString("medusaFlags", PlaybackSignerV5.FLAGS_ZERO));

            List<String> order = new ArrayList<>();
            JSONArray rawOrder = playback.optJSONArray("order");
            if (rawOrder != null) {
                Set<String> seen = new LinkedHashSet<>();
                for (int i = 0; i < rawOrder.length() && seen.size() < 8; i++) {
                    String item = rawOrder.optString(i, "").trim().toLowerCase(Locale.ROOT);
                    if (ALLOWED_ROUTES.contains(item)) seen.add(item);
                }
                order.addAll(seen);
            }
            if (order.isEmpty()) order.addAll(DEFAULT_ORDER);

            int versionCode = boundedInt(playback, "versionCode", 50000, 999999, Policy.DEFAULT.versionCode);
            String versionName = validVersionName(playback.optString("versionName", ""), Policy.DEFAULT.versionName);
            int field21 = boundedInt(playback, "field21", 1, 10000, Policy.DEFAULT.field21);
            int deviceField21 = boundedInt(playback, "deviceField21", 1, 10000, Policy.DEFAULT.deviceField21);
            int preloadLevel = boundedInt(playback, "preloadDeviceLevel", 1, 8, Policy.DEFAULT.preloadDeviceLevel);
            int playerLevel = boundedInt(playback, "playerDeviceLevel", 1, 8, Policy.DEFAULT.playerDeviceLevel);
            int videoTabLevel = boundedInt(playback, "videoTabDeviceLevel", 1, 8, Policy.DEFAULT.videoTabDeviceLevel);
            boolean sdkFallback = playback.optBoolean("sdkFallback", Policy.DEFAULT.sdkFallback);

            int detailVersionCode = boundedInt(playback, "detailVersionCode", 50000, 999999, versionCode);
            String detailVersionName = validVersionName(playback.optString("detailVersionName", ""), versionName);
            int detailField21 = boundedInt(playback, "detailField21", 1, 10000, field21);

            return new Policy(
                channel, order, medusaMode, medusaFlags,
                versionCode, versionName, field21, deviceField21,
                preloadLevel, playerLevel, videoTabLevel, sdkFallback,
                detailVersionCode, detailVersionName, detailField21,
                updatedAt
            );
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String normalizeChannel(String raw) {
        if (raw == null) return "auto";
        String value = raw.trim().toLowerCase(Locale.ROOT);
        switch (value) {
            case "preload":
            case "preload_v1":
            case "v5":
            case "player":
            case "player_v1":
            case "device":
            case "v5_device":
            case "video_tab":
            case "videotab":
            case "tab":
            case "sdk":
                return value;
            default:
                return "auto";
        }
    }

    private static String normalizeMedusaMode(String raw) {
        if (raw == null) return Policy.DEFAULT.medusaMode;
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if ("device".equals(value) || "classic".equals(value) || "auto".equals(value)) return value;
        return Policy.DEFAULT.medusaMode;
    }

    private static String normalizeMedusaFlags(String raw) {
        if (raw == null) return PlaybackSignerV5.FLAGS_ZERO;
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (PlaybackSignerV5.FLAGS_08.equals(value) || PlaybackSignerV5.FLAGS_0405.equals(value)) return value;
        return PlaybackSignerV5.FLAGS_ZERO;
    }

    private static int boundedInt(JSONObject obj, String key, int min, int max, int fallback) {
        if (!obj.has(key) || obj.isNull(key)) return fallback;
        int value = obj.optInt(key, fallback);
        return value >= min && value <= max ? value : fallback;
    }

    private static String validVersionName(String raw, String fallback) {
        if (raw == null) return fallback;
        String value = raw.trim();
        return value.matches("[0-9]{1,3}(\\.[0-9]{1,3}){2,3}") ? value : fallback;
    }

    private static String validUpdatedAt(String raw) {
        if (raw == null) return "";
        String value = raw.trim();
        return value.length() <= 64 && value.matches("[0-9A-Za-z:+\\-_\\. T]+") ? value : "";
    }

    static CacheRecord readCache(File file) {
        if (file == null || !file.isFile() || file.length() <= 0 || file.length() > MAX_BYTES + 4096) {
            return null;
        }
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = in.read(chunk)) >= 0) {
                if (buf.size() + n > MAX_BYTES + 4096) return null;
                buf.write(chunk, 0, n);
            }
            JSONObject wrapper = new JSONObject(new String(buf.toByteArray(), StandardCharsets.UTF_8));
            JSONObject rawPayload = wrapper.optJSONObject("payload");
            if (rawPayload == null) return null;
            Policy policy = parse(rawPayload.toString());
            if (policy == null) return null;
            return new CacheRecord(wrapper.optLong("fetchedAt", 0L), wrapper.optString("route", ""), rawPayload, policy);
        } catch (Exception ignored) {
            return null;
        }
    }

    static void writeCache(File file, long fetchedAt, String route, JSONObject payload) {
        if (file == null || payload == null) return;
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent, file.getName() + ".tmp");
        try {
            JSONObject wrapper = new JSONObject()
                .put("fetchedAt", fetchedAt)
                .put("route", route == null ? "" : route)
                .put("payload", payload);
            byte[] data = wrapper.toString().getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(data);
                out.flush();
            }
            if (!tmp.renameTo(file)) {
                if (file.exists()) file.delete();
                tmp.renameTo(file);
            }
        } catch (Exception ignored) {
            if (tmp.exists()) tmp.delete();
        }
    }

    private static String httpGet(String line) {
        return httpGet(line, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
    }

    private static String httpGet(String line, int connectMs, int readMs) {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(line);
            if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null
                    || (url.getPort() != -1 && url.getPort() != 443)) {
                return null;
            }
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(connectMs);
            connection.setReadTimeout(readMs);
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setRequestProperty("Pragma", "no-cache");
            connection.setRequestProperty("User-Agent", "Hongguo-Android-RuntimeConfig");
            if (connection.getResponseCode() != 200) return null;
            if (connection.getContentLength() > MAX_BYTES) return null;
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] chunk = new byte[4096];
                for (int read; (read = input.read(chunk)) >= 0; ) {
                    if (buffer.size() + read > MAX_BYTES) return null;
                    buffer.write(chunk, 0, read);
                }
                return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static void trace(String message) {
        try { android.util.Log.i("HongguoRuntime", message); } catch (Throwable ignored) { }
    }
}
