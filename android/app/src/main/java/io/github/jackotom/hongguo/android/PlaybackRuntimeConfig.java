package io.github.jackotom.hongguo.android;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Lightweight remote hot-switch for Hongguo playback routes and V5 signing parameters.
 * Fetches android/playback-runtime.json from skydeadpeng/hongguo-android-cast over the
 * domestic mirror ladder, caches it on disk (2h TTL, stale fallback, 5m hollow cooldown),
 * and strictly validates every field against finite allowlists so remote JSON can never
 * inject arbitrary endpoints, hosts, or credentials.
 */
final class PlaybackRuntimeConfig {
    static final String REPOSITORY = "skydeadpeng/hongguo-android-cast";
    static final String CANONICAL_RAW_URL =
        "https://raw.githubusercontent.com/" + REPOSITORY + "/main/android/playback-runtime.json";
    static final String JSDELIVR_URL =
        "https://cdn.jsdelivr.net/gh/" + REPOSITORY + "@main/android/playback-runtime.json";
    static final String FASTLY_JSDELIVR_URL =
        "https://fastly.jsdelivr.net/gh/" + REPOSITORY + "@main/android/playback-runtime.json";
    static final String[] PROXY_HOSTS = {"gh-proxy.com", "v4.gh-proxy.org", "gh-proxy.org", "ghfast.top"};

    static final String ROUTE_PRELOAD_PRIMARY = "preload_primary";
    static final String ROUTE_PRELOAD_BACKUP = "preload_backup";
    static final String ROUTE_PRELOAD_DEVICE = "preload_device";
    static final String ROUTE_PLAYER_V1 = "player_v1";
    static final String ROUTE_PLAYER_V1_DEVICE = "player_v1_device";
    static final String ROUTE_VIDEO_TAB = "video_tab";
    static final String ROUTE_VIDEO_TAB_ALT = "video_tab_alt";
    static final String ROUTE_VIDEO_TAB_DEVICE = "video_tab_device";

    static final List<String> DEFAULT_ORDER = Collections.unmodifiableList(Arrays.asList(
        ROUTE_PLAYER_V1_DEVICE,
        ROUTE_PRELOAD_DEVICE,
        ROUTE_PRELOAD_PRIMARY,
        ROUTE_PRELOAD_BACKUP,
        ROUTE_VIDEO_TAB,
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
    static final long CACHE_TTL_MS = 2L * 60L * 60L * 1000L;
    static final long HOLLOW_REFRESH_COOLDOWN_MS = 5L * 60L * 1000L;
    private static final int CONNECT_TIMEOUT_MS = 4000;
    private static final int READ_TIMEOUT_MS = 5000;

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
            "auto",
            PlaybackSignerV5.FLAGS_ZERO,
            74532,
            "7.4.5.32",
            PlaybackSignerV5.DETAIL_FIELD21,
            PlaybackSignerV5.DEVICE_FIELD21,
            4,
            1,
            1,
            true,
            74532,
            "7.4.5.32",
            PlaybackSignerV5.DETAIL_FIELD21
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

    private static final AtomicReference<Policy> ACTIVE = new AtomicReference<>(Policy.DEFAULT);
    private static final AtomicBoolean REFRESHING = new AtomicBoolean();
    private static volatile File cacheFile;
    private static volatile long lastFetchedAt;
    private static volatile long lastHollowRefreshMs;
    private static volatile String preferredRoute = "";

    private PlaybackRuntimeConfig() { }

    static Policy current() {
        Policy policy = ACTIVE.get();
        return policy == null ? Policy.DEFAULT : policy;
    }

    /** Test hook: injects an explicit policy without touching disk or spawning threads. */
    static void setForTest(Policy policy) {
        ACTIVE.set(policy == null ? Policy.DEFAULT : policy);
    }

    /** Test hook: resets state back to the built-in default policy. */
    static void resetForTest() {
        ACTIVE.set(Policy.DEFAULT);
        cacheFile = null;
        lastFetchedAt = 0L;
        lastHollowRefreshMs = 0L;
        preferredRoute = "";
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
            if (cached.fetchedAt > 0 && cached.fetchedAt <= now && (now - cached.fetchedAt) < CACHE_TTL_MS) {
                return;
            }
        }
        refreshAsync();
    }

    /** Non-blocking emergency refresh when playback hits an all-hollow round (bounded by 5m cooldown). */
    static void refreshOnHollowAsync() {
        File target = cacheFile;
        if (target == null) return;
        long now = System.currentTimeMillis();
        if (now - lastHollowRefreshMs < HOLLOW_REFRESH_COOLDOWN_MS) return;
        lastHollowRefreshMs = now;
        refreshAsync();
    }

    private static void refreshAsync() {
        File target = cacheFile;
        if (target == null || !REFRESHING.compareAndSet(false, true)) return;
        Thread worker = new Thread(() -> {
            try {
                refreshNow(target, System.currentTimeMillis(), PlaybackRuntimeConfig::httpGet);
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
        for (Candidate candidate : candidates(prefer)) {
            String raw = null;
            try {
                raw = transport.get(candidate.url);
            } catch (Exception ignored) { }
            if (raw == null) continue;
            Policy parsed = parse(raw);
            if (parsed != null) {
                try {
                    writeCache(file, nowMs, candidate.routeKey, new JSONObject(raw.trim()));
                } catch (Exception ignored) { }
                ACTIVE.set(parsed);
                lastFetchedAt = nowMs;
                preferredRoute = candidate.routeKey;
                trace("loaded channel=" + parsed.channel + " ver=" + parsed.versionName
                    + " f21=" + parsed.field21 + "/" + parsed.deviceField21
                    + " medusa=" + parsed.medusaMode + " route=" + candidate.routeKey);
                return parsed;
            }
        }
        if (existing != null) {
            ACTIVE.set(existing.policy);
            return existing.policy;
        }
        return current();
    }

    static List<Candidate> candidates(String prefer) {
        List<Candidate> list = new ArrayList<>();
        for (String host : PROXY_HOSTS) {
            list.add(new Candidate("https://" + host + "/" + CANONICAL_RAW_URL, host));
        }
        list.add(new Candidate(JSDELIVR_URL, "jsdelivr"));
        list.add(new Candidate(FASTLY_JSDELIVR_URL, "fastly"));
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

            String channel = normalizeChannel(playback.optString("channel", "auto"));
            String medusaMode = normalizeMedusaMode(playback.optString("medusaMode", "auto"));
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
                detailVersionCode, detailVersionName, detailField21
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
        if (raw == null) return "auto";
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if ("device".equals(value) || "classic".equals(value)) return value;
        return "auto";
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
        HttpURLConnection connection = null;
        try {
            URL url = new URL(line);
            if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null
                    || (url.getPort() != -1 && url.getPort() != 443)) {
                return null;
            }
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json");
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
