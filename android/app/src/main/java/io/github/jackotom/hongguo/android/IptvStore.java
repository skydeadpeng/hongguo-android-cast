package io.github.jackotom.hongguo.android;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import okhttp3.Dns;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Process-scoped IPTV subscription, channel cache, favorite, and recent-watch store.
 *  Stored strictly under filesDir/iptv/ and fully isolated from Hongguo LibraryStore & cloud sync. */
final class IptvStore {
    private static final int MAX_SUBSCRIPTIONS = 20;
    private static final int MAX_AUTO_SOURCES = 20;
    private static final int MAX_RECENT = 24;
    private static final int MAX_FAVORITES = 200;
    private static final int MAX_HIDDEN_PER_SOURCE = 5000;
    private static final int MAX_BLOCKED_LINES = 2000;
    private static final int MAX_FETCH_BYTES = 4 * 1024 * 1024;
    static final String SUB_UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    private static volatile IptvStore instance;
    private static volatile String preferredGithubRoute = "";
    /** Package-private test seam for Fake-IP DoH fallback verification. */
    static volatile Function<String, List<InetAddress>> dohFallbackOverride;
    /** Package-private test seam for system DNS lookup verification. */
    static volatile Function<String, List<InetAddress>> systemDnsOverride;

    private final File rootDir;
    private final File indexFile;
    private final Object lock = new Object();
    private final IptvAutoEngine autoEngine;

    static IptvStore shared(Context context) {
        IptvStore existing = instance;
        if (existing != null) return existing;
        synchronized (IptvStore.class) {
            if (instance == null) {
                instance = new IptvStore(new File(context.getApplicationContext().getFilesDir(), "iptv"));
            }
            return instance;
        }
    }

    /** Package-private constructor for offline tests. */
    IptvStore(File rootDir) {
        this.rootDir = rootDir;
        this.indexFile = new File(rootDir, "index.json");
        this.autoEngine = new IptvAutoEngine(this);
    }

    IptvAutoEngine autoEngine() {
        return autoEngine;
    }

    File probeCacheFile() {
        return new File(rootDir, "probe_cache.json");
    }

    File ispRegistryCacheFile() {
        return new File(rootDir, "isp_registry_cache.json");
    }

    static final class CachedRemoteRegistry {
        final IptvDefaults.RemoteRegistry registry;
        final long fetchedAt;

        CachedRemoteRegistry(IptvDefaults.RemoteRegistry registry, long fetchedAt) {
            this.registry = registry;
            this.fetchedAt = fetchedAt;
        }
    }

    CachedRemoteRegistry loadCachedRemoteRegistry() {
        File file = ispRegistryCacheFile();
        if (!file.isFile()) return null;
        try {
            String raw = readFileText(file);
            if (raw == null || raw.trim().isEmpty()) return null;
            JSONObject obj = new JSONObject(raw.trim());
            JSONObject data = obj.optJSONObject("data");
            if (data != null) {
                IptvDefaults.RemoteRegistry parsed = IptvDefaults.parseRemoteRegistry(data.toString());
                if (parsed == null) return null;
                long fetchedAt = obj.optLong("fetchedAt", file.lastModified());
                return new CachedRemoteRegistry(parsed, fetchedAt);
            }
            // Fallback: accept raw isp-registry.json directly
            IptvDefaults.RemoteRegistry parsed = IptvDefaults.parseRemoteRegistry(raw);
            if (parsed == null) return null;
            return new CachedRemoteRegistry(parsed, file.lastModified());
        } catch (Exception ignored) {
            return null;
        }
    }

    IptvDefaults.RemoteRegistry saveRemoteRegistry(String rawJson, long nowMs) {
        IptvDefaults.RemoteRegistry parsed = IptvDefaults.parseRemoteRegistry(rawJson);
        if (parsed == null) return null;
        try {
            synchronized (lock) {
                ensureRootDir();
                JSONObject wrapped = new JSONObject()
                    .put("fetchedAt", nowMs)
                    .put("data", new JSONObject(rawJson.trim()));
                writeAtomic(ispRegistryCacheFile(), wrapped.toString());
            }
        } catch (Exception ignored) {}
        return parsed;
    }

    static final class ChannelRecord {
        final String id;
        final String name;
        final String group;
        final String logo;
        final String tvgId;
        final List<IptvParser.Line> lines;
        final String catchup;
        final String catchupSource;
        final int catchupDays;

        ChannelRecord(String id, String name, String group, String logo, List<IptvParser.Line> lines) {
            this(id, name, group, logo, "", lines, "", "", 0);
        }

        ChannelRecord(String id, String name, String group, String logo, String tvgId, List<IptvParser.Line> lines) {
            this(id, name, group, logo, tvgId, lines, "", "", 0);
        }

        ChannelRecord(String id, String name, String group, String logo, String tvgId, List<IptvParser.Line> lines,
                      String catchup, String catchupSource, int catchupDays) {
            this.id = id;
            this.name = name;
            this.group = group;
            this.logo = logo;
            this.tvgId = tvgId == null ? "" : tvgId;
            this.lines = lines;
            this.catchup = catchup == null ? "" : catchup;
            this.catchupSource = catchupSource == null ? "" : catchupSource;
            this.catchupDays = Math.max(0, Math.min(30, catchupDays));
        }

        boolean hasCatchup() {
            return !catchup.isEmpty() || !catchupSource.isEmpty();
        }

        JSONObject toJson() throws JSONException {
            JSONArray lineArr = new JSONArray();
            for (IptvParser.Line line : lines) {
                JSONObject lo = new JSONObject()
                    .put("url", line.url)
                    .put("ua", line.userAgent)
                    .put("referer", line.referer)
                    .put("label", line.label);
                if (!line.drmType.isEmpty()) lo.put("drmType", line.drmType);
                if (!line.drmKey.isEmpty()) lo.put("drmKey", line.drmKey);
                if (!line.manifestType.isEmpty()) lo.put("manifestType", line.manifestType);
                if (!line.drmLicenseHeaders.isEmpty()) lo.put("drmHeaders", new JSONObject(line.drmLicenseHeaders));
                if (!line.extraHeaders.isEmpty()) lo.put("headers", new JSONObject(line.extraHeaders));
                lineArr.put(lo);
            }
            JSONObject obj = new JSONObject()
                .put("id", id)
                .put("name", name)
                .put("group", group)
                .put("logo", logo)
                .put("lineCount", lines.size())
                .put("lines", lineArr);
            if (!tvgId.isEmpty()) obj.put("tvgId", tvgId);
            if (!catchup.isEmpty()) obj.put("catchup", catchup);
            if (!catchupSource.isEmpty()) obj.put("catchupSource", catchupSource);
            if (catchupDays > 0) obj.put("catchupDays", catchupDays);
            return obj;
        }

        JSONObject toSummaryJson() throws JSONException {
            String effectiveLogo = (logo == null || logo.isEmpty()) ? IptvLogoResolver.resolve(name, tvgId) : logo;
            JSONObject obj = new JSONObject()
                .put("id", id)
                .put("name", name)
                .put("group", group)
                .put("logo", effectiveLogo)
                .put("lineCount", lines.size());
            if (hasCatchup()) obj.put("hasCatchup", true);
            return obj;
        }

        static ChannelRecord fromJson(JSONObject obj) {
            if (obj == null) return null;
            String id = obj.optString("id", "");
            String name = obj.optString("name", "");
            String group = obj.optString("group", IptvParser.DEFAULT_GROUP);
            String logo = obj.optString("logo", "");
            String tvgId = obj.optString("tvgId", "");
            String catchup = obj.optString("catchup", "");
            String catchupSource = obj.optString("catchupSource", "");
            int catchupDays = obj.optInt("catchupDays", 0);
            JSONArray arr = obj.optJSONArray("lines");
            List<IptvParser.Line> lines = new ArrayList<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject row = arr.optJSONObject(i);
                    if (row == null) continue;
                    String url = row.optString("url", "");
                    if (!url.isEmpty()) {
                        lines.add(new IptvParser.Line(
                            url,
                            row.optString("ua", ""),
                            row.optString("referer", ""),
                            row.optString("label", ""),
                            row.optString("drmType", ""),
                            row.optString("drmKey", ""),
                            jsonToStringMap(row.optJSONObject("drmHeaders")),
                            row.optString("manifestType", ""),
                            jsonToStringMap(row.optJSONObject("headers"))
                        ));
                    }
                }
            }
            if (id.isEmpty() || name.isEmpty() || lines.isEmpty()) return null;
            return new ChannelRecord(id, name, group, logo, tvgId, lines, catchup, catchupSource, catchupDays);
        }

        private static Map<String, String> jsonToStringMap(JSONObject obj) {
            if (obj == null || obj.length() == 0) return Collections.emptyMap();
            Map<String, String> out = new LinkedHashMap<>();
            java.util.Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String k = IptvDrmHelper.sanitizeHeaderName(it.next());
                if (k.isEmpty()) continue;
                String v = IptvDrmHelper.sanitizeHeaderValue(obj.optString(k, ""));
                if (!v.isEmpty()) out.put(k, v);
            }
            return out;
        }
    }

    static final class Catalog {
        final List<String> groups;
        final List<ChannelRecord> channels;

        Catalog(List<String> groups, List<ChannelRecord> channels) {
            this.groups = groups;
            this.channels = channels;
        }
    }

    JSONObject getState() throws JSONException {
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            String activeId = index.optString("activeSourceId", "");
            JSONArray subs = index.optJSONArray("subscriptions");
            if (subs == null) subs = new JSONArray();
            boolean activeFound = false;
            for (int i = 0; i < subs.length(); i++) {
                JSONObject s = subs.optJSONObject(i);
                if (s != null && activeId.equals(s.optString("id"))) { activeFound = true; break; }
            }
            if (!activeFound && subs.length() > 0) {
                JSONObject first = subs.optJSONObject(0);
                activeId = first == null ? "" : first.optString("id", "");
                index.put("activeSourceId", activeId);
                writeIndexLocked(index);
            }

            JSONArray groupsArr = new JSONArray();
            JSONArray channelsArr = new JSONArray();
            JSONArray hiddenChannelsArr = new JSONArray();
            Set<String> blockedUrls = blockedLineUrlSetLocked(index);
            JSONArray blockedLinesArr = blockedLinesJsonLocked(index);
            Set<String> visibleActiveIds = null;
            if (!activeId.isEmpty()) {
                Catalog rawCatalog = readRawCatalogLocked(activeId);
                Set<String> hiddenIds = hiddenSetForSourceLocked(index, activeId);
                Catalog catalog = filterCatalog(rawCatalog, hiddenIds, blockedUrls);
                visibleActiveIds = new LinkedHashSet<>(catalog.channels.size());
                for (String g : catalog.groups) groupsArr.put(g);
                for (ChannelRecord ch : catalog.channels) {
                    visibleActiveIds.add(ch.id);
                    channelsArr.put(ch.toSummaryJson());
                }
                if (!hiddenIds.isEmpty()) {
                    for (ChannelRecord ch : rawCatalog.channels) {
                        if (hiddenIds.contains(ch.id)) hiddenChannelsArr.put(ch.toSummaryJson());
                    }
                }
            }

            JSONArray favArr = index.optJSONArray("favorites");
            if (favArr == null) favArr = new JSONArray();
            JSONArray rawRecent = index.optJSONArray("recent");
            JSONArray recentArr = new JSONArray();
            if (rawRecent != null) {
                for (int i = 0; i < rawRecent.length(); i++) {
                    JSONObject item = rawRecent.optJSONObject(i);
                    if (item == null) continue;
                    String rSrc = item.optString("sourceId", "");
                    String rCh = item.optString("channelId", "");
                    if (isHiddenLocked(index, rSrc, rCh)) continue;
                    if (activeId.equals(rSrc) && visibleActiveIds != null && !visibleActiveIds.contains(rCh)) continue;
                    recentArr.put(item);
                }
            }
            JSONObject last = index.optJSONObject("lastWatched");
            if (last != null) {
                String lSrc = last.optString("sourceId", "");
                String lCh = last.optString("channelId", "");
                if (isHiddenLocked(index, lSrc, lCh) || (activeId.equals(lSrc) && visibleActiveIds != null && !visibleActiveIds.contains(lCh))) {
                    last = null;
                }
            }

            return new JSONObject()
                .put("subscriptions", subs)
                .put("activeSourceId", activeId)
                .put("groups", groupsArr)
                .put("channels", channelsArr)
                .put("hiddenChannels", hiddenChannelsArr)
                .put("hiddenCount", hiddenChannelsArr.length())
                .put("blockedLines", blockedLinesArr)
                .put("blockedLineCount", blockedLinesArr.length())
                .put("favorites", favArr)
                .put("recent", recentArr)
                .put("lastWatched", last == null ? JSONObject.NULL : last)
                .put("bootstrapped", index.optBoolean("bootstrapped", false))
                .put("epgEnabled", index.optBoolean("epgEnabled", true))
                .put("epgUrl", index.optString("epgUrl", ""))
                .put("epgPresets", IptvEpgEngine.freePresetsJson())
                .put("autoPlayLast", index.optBoolean("autoPlayLast", false))
                .put("bootToLive", index.optBoolean("bootToLive", false))
                .put("loudnessBoost", index.optBoolean("loudnessBoost", false))
                .put("autoConfig", buildAutoConfigJsonLocked(index))
                .put("autoJob", autoEngine.snapshotJson());
        }
    }

    /** Instant starter default subscription (vbskycn IPTV4) for first-launch or manual restore.
     *  When force=false, skips network if already bootstrapped or user already has subscriptions. */
    JSONObject seedStarterDefault(boolean force) throws Exception {
        return seedStarterDefault(force, IptvStore::fetchTextWithMirrors);
    }

    JSONObject seedStarterDefault(boolean force, IptvAutoEngine.Fetcher fetcher) throws Exception {
        if (!force) {
            synchronized (lock) {
                JSONObject index = readIndexLocked();
                JSONArray subs = index.optJSONArray("subscriptions");
                if (index.optBoolean("bootstrapped", false) || (subs != null && subs.length() > 0)) {
                    return getState();
                }
            }
        }
        URI uri = IptvParser.validateStreamUri(IptvDefaults.STARTER_SOURCE_URL);
        if (uri == null) throw new IOException("默认直播源地址无效");
        String body = fetcher.fetch(uri, 6_000, 18_000, () -> true);
        IptvParser.Playlist parsed = IptvParser.parse(body);
        if (parsed.channels.isEmpty()) throw new IOException("默认直播源暂未返回有效频道，请稍后重试或改用智能测速");
        synchronized (lock) {
            return upsertFixedSubscriptionLocked(
                IptvDefaults.STARTER_SOURCE_ID,
                IptvDefaults.STARTER_SOURCE_NAME,
                "url",
                IptvDefaults.STARTER_SOURCE_URL,
                parsed,
                force
            );
        }
    }

    /** Save/replace the deterministic smart auto-source subscription after speed probing. */
    JSONObject saveAutoSubscription(IptvParser.Playlist parsed, String summary) throws IOException, JSONException {
        return saveAutoSubscription(parsed, summary, IptvDefaults.AUTO_SOURCE_NAME, "auto", false, "", "");
    }

    /** Save/replace the fixed smart/provincial subscription, optionally renaming it and pruning
     *  the built-in starter public source so provincial IPTV stays clean without extra clutter. */
    JSONObject saveAutoSubscription(IptvParser.Playlist parsed, String summary, String displayName,
                                    String kind, boolean pruneBuiltinStarter,
                                    String geoProvince, String geoIsp) throws IOException, JSONException {
        String safeName = (displayName == null || displayName.trim().isEmpty())
            ? IptvDefaults.AUTO_SOURCE_NAME : displayName.trim();
        String safeKind = "province".equals(kind) ? "province" : "auto";
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONObject autoCfg = index.optJSONObject("autoConfig");
            if (autoCfg == null) { autoCfg = new JSONObject(); index.put("autoConfig", autoCfg); }
            autoCfg.put("lastRunAt", System.currentTimeMillis());
            autoCfg.put("lastSummary", summary == null ? "" : summary);
            if (pruneBuiltinStarter) {
                removeFixedSubscriptionLocked(index, IptvDefaults.STARTER_SOURCE_ID);
            }
            writeIndexLocked(index);
            return upsertFixedSubscriptionLocked(
                IptvDefaults.AUTO_SOURCE_ID,
                safeName,
                safeKind,
                "",
                parsed,
                true,
                true,
                geoProvince,
                geoIsp
            );
        }
    }

    /** Instantly load a locked provincial IPTV unicast playlist without slow speed probing,
     *  cleaning multicast/spam/ad groups and unreachable IPv6 on IPv4-only networks, and pruning
     *  the built-in public starter source so the channel list contains only the chosen province IPTV. */
    JSONObject loadProvinceDirect(String rawProvince, String rawIsp) throws Exception {
        return loadProvinceDirect(rawProvince, rawIsp, IptvStore::fetchTextWithMirrors, true);
    }

    JSONObject loadProvinceDirect(String rawProvince, String rawIsp,
                                  IptvAutoEngine.Fetcher fetcher, boolean checkLocalIpv6) throws Exception {
        String province = IptvDefaults.normalizeProvince(rawProvince);
        String isp = IptvDefaults.normalizeIsp(rawIsp);
        if (province.isEmpty() || "other".equals(isp)) {
            throw new IOException("请先选择具体的省份和运营商");
        }
        saveGeoOverride(province, isp, true);
        IptvAutoEngine.DirectProvinceResult res = IptvAutoEngine.fetchProvinceDirect(
            this, province, isp, fetcher, checkLocalIpv6);
        return saveAutoSubscription(
            res.playlist,
            res.summary,
            res.subscriptionName,
            "province",
            true,
            province,
            isp
        );
    }

    List<IptvDefaults.SourceSpec> getAutoSources() {
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONObject autoCfg = index.optJSONObject("autoConfig");
            JSONArray custom = autoCfg == null ? null : autoCfg.optJSONArray("sources");
            if (custom == null) return IptvDefaults.PUBLIC_SOURCES;
            List<IptvDefaults.SourceSpec> out = new ArrayList<>();
            for (int i = 0; i < custom.length(); i++) {
                JSONObject item = custom.optJSONObject(i);
                if (item == null) continue;
                String url = item.optString("url", "").trim();
                String name = item.optString("name", "").trim();
                if (IptvParser.validateStreamUri(url) != null) {
                    out.add(new IptvDefaults.SourceSpec(name.isEmpty() ? url : name, url));
                }
            }
            return out.isEmpty() ? IptvDefaults.PUBLIC_SOURCES : out;
        }
    }

    JSONObject saveAutoSources(JSONArray rawSources) throws Exception {
        if (rawSources == null || rawSources.length() == 0) {
            throw new IOException("请至少保留一个自动测速来源，或点击「恢复默认清单」");
        }
        if (rawSources.length() > MAX_AUTO_SOURCES) {
            throw new IOException("自动测速来源最多保存 " + MAX_AUTO_SOURCES + " 个");
        }
        JSONArray clean = new JSONArray();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < rawSources.length(); i++) {
            JSONObject row = rawSources.optJSONObject(i);
            if (row == null) continue;
            String rawUrl = row.optString("url", "").trim();
            URI uri = IptvParser.validateStreamUri(rawUrl);
            if (uri == null) throw new IOException("包含无效的直播源链接，仅支持 http / https 地址");
            String canonical = uri.toASCIIString();
            if (!seen.add(canonical)) continue;
            String name = normalizeSubName(row.optString("name", ""), defaultNameFromUri(uri));
            clean.put(new JSONObject().put("name", name).put("url", canonical));
        }
        if (clean.length() == 0) throw new IOException("未找到有效的直播源链接");
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONObject autoCfg = index.optJSONObject("autoConfig");
            if (autoCfg == null) { autoCfg = new JSONObject(); index.put("autoConfig", autoCfg); }
            autoCfg.put("sources", clean);
            writeIndexLocked(index);
        }
        return getState();
    }

    JSONObject resetAutoSources() throws JSONException {
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONObject autoCfg = index.optJSONObject("autoConfig");
            if (autoCfg != null) {
                autoCfg.remove("sources");
                writeIndexLocked(index);
            }
        }
        return getState();
    }

    String[] getGeoOverride() {
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONObject autoCfg = index.optJSONObject("autoConfig");
            if (autoCfg == null) return null;
            String p = IptvDefaults.normalizeProvince(autoCfg.optString("geoProvince", ""));
            String isp = IptvDefaults.normalizeIsp(autoCfg.optString("geoIsp", ""));
            if (p.isEmpty() || "other".equals(isp)) return null;
            return new String[]{p, isp};
        }
    }

    boolean isProvinceOnly() {
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONObject autoCfg = index.optJSONObject("autoConfig");
            return autoCfg == null || autoCfg.optBoolean("provinceOnly", true);
        }
    }

    JSONObject saveGeoOverride(String rawProvince, String rawIsp) throws JSONException {
        return saveGeoOverride(rawProvince, rawIsp, null);
    }

    JSONObject saveGeoOverride(String rawProvince, String rawIsp, Boolean provinceOnly) throws JSONException {
        String p = IptvDefaults.normalizeProvince(rawProvince);
        String isp = IptvDefaults.normalizeIsp(rawIsp);
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONObject autoCfg = index.optJSONObject("autoConfig");
            if (autoCfg == null) { autoCfg = new JSONObject(); index.put("autoConfig", autoCfg); }
            if (!p.isEmpty() && !"other".equals(isp)) {
                autoCfg.put("geoProvince", p);
                autoCfg.put("geoIsp", isp);
                if (provinceOnly != null) {
                    autoCfg.put("provinceOnly", provinceOnly.booleanValue());
                } else if (!autoCfg.has("provinceOnly")) {
                    autoCfg.put("provinceOnly", true);
                }
            } else {
                autoCfg.remove("geoProvince");
                autoCfg.remove("geoIsp");
                if (provinceOnly != null) {
                    autoCfg.put("provinceOnly", provinceOnly.booleanValue());
                }
            }
            writeIndexLocked(index);
        }
        return getState();
    }

    private JSONObject buildAutoConfigJsonLocked(JSONObject index) throws JSONException {
        JSONObject autoCfg = index.optJSONObject("autoConfig");
        JSONArray custom = autoCfg == null ? null : autoCfg.optJSONArray("sources");
        boolean isCustom = custom != null && custom.length() > 0;
        JSONArray sourcesJson = isCustom ? custom : IptvDefaults.specsToJson(IptvDefaults.PUBLIC_SOURCES);
        String geoProvince = autoCfg == null ? "" : IptvDefaults.normalizeProvince(autoCfg.optString("geoProvince", ""));
        String geoIsp = autoCfg == null ? "" : IptvDefaults.normalizeIsp(autoCfg.optString("geoIsp", ""));
        if (geoProvince.isEmpty() || "other".equals(geoIsp)) { geoProvince = ""; geoIsp = ""; }
        boolean provinceOnly = autoCfg == null || autoCfg.optBoolean("provinceOnly", true);
        CachedRemoteRegistry cachedReg = loadCachedRemoteRegistry();
        IptvDefaults.RemoteRegistry remote = cachedReg == null ? null : cachedReg.registry;
        JSONObject registryMeta;
        if (remote != null) {
            registryMeta = remote.metaToJson().put("fetchedAt", cachedReg.fetchedAt);
        } else {
            registryMeta = new JSONObject()
                .put("isRemote", false)
                .put("updatedAt", "")
                .put("provinceCount", IptvDefaults.PROVINCE_SOURCES.size())
                .put("playlistCount", IptvDefaults.builtInProvincePlaylistCount())
                .put("totalStreams", 0)
                .put("fetchedAt", 0L);
        }
        return new JSONObject()
            .put("sources", sourcesJson)
            .put("isCustomSources", isCustom)
            .put("provinces", IptvDefaults.provincesJson())
            .put("provinceIsps", IptvDefaults.provinceIspsJson(remote))
            .put("registryMeta", registryMeta)
            .put("geoProvince", geoProvince)
            .put("geoIsp", geoIsp)
            .put("provinceOnly", provinceOnly)
            .put("lastRunAt", autoCfg == null ? 0L : autoCfg.optLong("lastRunAt", 0L))
            .put("lastSummary", autoCfg == null ? "" : autoCfg.optString("lastSummary", ""));
    }

    JSONObject addUrl(String rawName, String rawUrl) throws Exception {
        URI uri = IptvParser.validateStreamUri(rawUrl);
        if (uri == null) throw new IOException("订阅链接格式无效，仅支持 http / https 地址");
        String body = fetchSubscription(uri);
        IptvParser.Playlist parsed = IptvParser.parse(body);
        if (parsed.channels.isEmpty()) throw new IOException("未能从该订阅链接解析出有效频道，请检查 M3U/TXT 内容");
        String name = normalizeSubName(rawName, defaultNameFromUri(uri));
        synchronized (lock) {
            return saveNewSubscriptionLocked(name, "url", uri.toASCIIString(), parsed);
        }
    }

    JSONObject addText(String rawName, String content, String kind) throws Exception {
        if (content == null || content.trim().isEmpty()) throw new IOException("直播源内容为空");
        if (content.length() > IptvParser.MAX_INPUT_CHARS) throw new IOException("直播源文件过大（上限 4 MB）");
        IptvParser.Playlist parsed = IptvParser.parse(content);
        if (parsed.channels.isEmpty()) throw new IOException("未解析出有效频道，请确认包含 #EXTM3U / #EXTINF 或「频道名,地址」行");
        String cleanKind = "file".equals(kind) ? "file" : "text";
        String name = normalizeSubName(rawName, "file".equals(cleanKind) ? "本地直播源" : "粘贴直播源");
        synchronized (lock) {
            return saveNewSubscriptionLocked(name, cleanKind, "", parsed);
        }
    }

    JSONObject refresh(String sourceId) throws Exception {
        String url = "";
        String kind;
        String geoProvince = "";
        String geoIsp = "";
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONObject sub = findSubscription(index, sourceId);
            if (sub == null) throw new IOException("未找到该订阅源");
            kind = sub.optString("kind", "");
            if ("province".equals(kind)) {
                geoProvince = sub.optString("geoProvince", "");
                geoIsp = sub.optString("geoIsp", "");
                if (geoProvince.isEmpty() || geoIsp.isEmpty()) {
                    String[] ov = getGeoOverride();
                    if (ov != null) { geoProvince = ov[0]; geoIsp = ov[1]; }
                }
            } else if ("url".equals(kind)) {
                url = sub.optString("url", "");
            } else {
                throw new IOException("仅在线订阅或省级 IPTV 支持在线刷新");
            }
        }
        if ("province".equals(kind)) {
            return loadProvinceDirect(geoProvince, geoIsp);
        }
        URI uri = IptvParser.validateStreamUri(url);
        if (uri == null) throw new IOException("订阅链接无效");
        String body = fetchSubscription(uri);
        IptvParser.Playlist parsed = IptvParser.parse(body);
        if (parsed.channels.isEmpty()) throw new IOException("刷新失败：订阅返回了空频道列表，已保留旧缓存");

        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONObject sub = findSubscription(index, sourceId);
            if (sub == null) throw new IOException("订阅源已被删除");
            writeCatalogLocked(sourceId, parsed);
            applyPlaylistCountsLocked(index, sub, sourceId, parsed);
            if (!parsed.epgUrl.isEmpty()) sub.put("epgUrl", parsed.epgUrl);
            sub.put("updatedAt", System.currentTimeMillis());
            writeIndexLocked(index);
        }
        return getState();
    }

    JSONObject rename(String sourceId, String rawName) throws Exception {
        String name = normalizeSubName(rawName, "");
        if (name.isEmpty()) throw new IOException("请输入有效的订阅名称");
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONObject sub = findSubscription(index, sourceId);
            if (sub == null) throw new IOException("未找到该订阅源");
            sub.put("name", name);
            writeIndexLocked(index);
        }
        return getState();
    }

    JSONObject remove(String sourceId) throws Exception {
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONArray subs = index.optJSONArray("subscriptions");
            JSONArray next = new JSONArray();
            boolean removed = false;
            if (subs != null) {
                for (int i = 0; i < subs.length(); i++) {
                    JSONObject item = subs.optJSONObject(i);
                    if (item == null) continue;
                    if (sourceId != null && sourceId.equals(item.optString("id"))) {
                        removed = true;
                        continue;
                    }
                    next.put(item);
                }
            }
            if (!removed) throw new IOException("未找到该订阅源");
            index.put("subscriptions", next);
            if (sourceId.equals(index.optString("activeSourceId"))) {
                index.put("activeSourceId", next.length() > 0 ? next.getJSONObject(0).optString("id", "") : "");
            }
            JSONObject last = index.optJSONObject("lastWatched");
            if (last != null && sourceId.equals(last.optString("sourceId"))) {
                index.remove("lastWatched");
            }
            JSONArray recent = index.optJSONArray("recent");
            if (recent != null) {
                JSONArray kept = new JSONArray();
                for (int i = 0; i < recent.length(); i++) {
                    JSONObject r = recent.optJSONObject(i);
                    if (r != null && !sourceId.equals(r.optString("sourceId"))) kept.put(r);
                }
                index.put("recent", kept);
            }
            removeHiddenSourceLocked(index, sourceId);
            writeIndexLocked(index);
            File subFile = catalogFile(sourceId);
            if (subFile.exists()) subFile.delete();
        }
        return getState();
    }

    JSONObject hideChannels(String sourceId, List<String> channelIds, String groupName) throws Exception {
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONObject sub = findSubscription(index, sourceId);
            if (sub == null) throw new IOException("未找到该订阅源");
            Catalog raw = readRawCatalogLocked(sourceId);
            Set<String> rawIds = new LinkedHashSet<>(raw.channels.size());
            for (ChannelRecord ch : raw.channels) rawIds.add(ch.id);

            Set<String> toHide = new LinkedHashSet<>();
            if (channelIds != null) {
                for (String cid : channelIds) {
                    if (cid == null) continue;
                    String clean = cid.trim();
                    if (!clean.isEmpty() && rawIds.contains(clean)) toHide.add(clean);
                }
            }
            String cleanGroup = groupName == null ? "" : groupName.trim();
            if (!cleanGroup.isEmpty()) {
                for (ChannelRecord ch : raw.channels) {
                    if (cleanGroup.equals(ch.group)) toHide.add(ch.id);
                }
            }

            if (!toHide.isEmpty()) {
                LinkedHashSet<String> hidden = hiddenSetForSourceLocked(index, sourceId);
                for (String id : toHide) {
                    hidden.remove(id);
                    hidden.add(id);
                }
                while (hidden.size() > MAX_HIDDEN_PER_SOURCE) {
                    String oldest = hidden.iterator().next();
                    hidden.remove(oldest);
                }
                writeHiddenSetLocked(index, sourceId, hidden);
                applyCatalogCountsLocked(sub, raw, hidden, blockedLineUrlSetLocked(index));
                pruneHiddenWatchEntriesLocked(index, sourceId, hidden);
                writeIndexLocked(index);
            }
        }
        return getState();
    }

    JSONObject restoreChannels(String sourceId, List<String> channelIds, boolean restoreAll) throws Exception {
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONObject sub = findSubscription(index, sourceId);
            if (sub == null) throw new IOException("未找到该订阅源");
            Catalog raw = readRawCatalogLocked(sourceId);
            LinkedHashSet<String> hidden = hiddenSetForSourceLocked(index, sourceId);
            boolean changed = false;
            if (restoreAll) {
                if (!hidden.isEmpty()) {
                    hidden.clear();
                    changed = true;
                }
            } else if (channelIds != null) {
                for (String cid : channelIds) {
                    if (cid == null) continue;
                    if (hidden.remove(cid.trim())) changed = true;
                }
            }
            if (changed) {
                writeHiddenSetLocked(index, sourceId, hidden);
                applyCatalogCountsLocked(sub, raw, hidden, blockedLineUrlSetLocked(index));
                writeIndexLocked(index);
            }
        }
        return getState();
    }

    /** Return visible lines for a single channel on demand (avoids bloating getState with all URLs). */
    JSONObject getChannelLines(String sourceId, String channelId) throws Exception {
        if (sourceId == null || sourceId.trim().isEmpty() || channelId == null || channelId.trim().isEmpty()) {
            throw new IOException("频道参数不完整");
        }
        ChannelRecord ch = findChannel(sourceId.trim(), channelId.trim());
        if (ch == null) throw new IOException("未找到该频道或所有线路均已删除");
        JSONArray arr = new JSONArray();
        for (int i = 0; i < ch.lines.size(); i++) {
            IptvParser.Line l = ch.lines.get(i);
            arr.put(new JSONObject()
                .put("index", i)
                .put("url", l.url)
                .put("label", l.label)
                .put("host", summarizeLineHost(l.url)));
        }
        return new JSONObject()
            .put("sourceId", sourceId.trim())
            .put("channelId", ch.id)
            .put("name", ch.name)
            .put("group", ch.group)
            .put("lines", arr);
    }

    /** Block one or more polluted stream line URLs globally across all IPTV subscriptions & refreshes. */
    JSONObject blockLines(String sourceId, List<String> urls, String channelName, String label) throws Exception {
        if (urls == null || urls.isEmpty()) return getState();
        String cleanSource = sourceId == null ? "" : sourceId.trim();
        String cleanChannel = channelName == null ? "" : channelName.trim();
        if (cleanChannel.length() > 80) cleanChannel = cleanChannel.substring(0, 80);
        String cleanLabel = label == null ? "" : label.trim();
        if (cleanLabel.length() > 60) cleanLabel = cleanLabel.substring(0, 60);

        synchronized (lock) {
            JSONObject index = readIndexLocked();
            LinkedHashMap<String, JSONObject> map = blockedLinesMapLocked(index);
            long now = System.currentTimeMillis();
            boolean changed = false;
            for (String rawUrl : urls) {
                String norm = normalizeLineUrl(rawUrl);
                if (norm.isEmpty() || norm.length() > 2048) continue;
                JSONObject existing = map.remove(norm);
                JSONObject entry = existing != null ? existing : new JSONObject();
                entry.put("url", norm);
                if (!cleanChannel.isEmpty()) entry.put("channelName", cleanChannel);
                else if (!entry.has("channelName")) entry.put("channelName", "");
                if (!cleanLabel.isEmpty()) entry.put("label", cleanLabel);
                else if (!entry.has("label")) entry.put("label", "");
                if (!cleanSource.isEmpty()) entry.put("sourceId", cleanSource);
                else if (!entry.has("sourceId")) entry.put("sourceId", "");
                entry.put("host", summarizeLineHost(norm));
                entry.put("blockedAt", now);
                map.put(norm, entry);
                changed = true;
            }
            while (map.size() > MAX_BLOCKED_LINES) {
                String oldest = map.keySet().iterator().next();
                map.remove(oldest);
            }
            if (changed) {
                writeBlockedLinesMapLocked(index, map);
                recountAllSubscriptionsLocked(index);
                reconcileWatchEntriesLocked(index);
                writeIndexLocked(index);
            }
        }
        return getState();
    }

    /** Restore one or all previously blocked stream line URLs. */
    JSONObject restoreLines(List<String> urls, boolean restoreAll) throws Exception {
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            LinkedHashMap<String, JSONObject> map = blockedLinesMapLocked(index);
            boolean changed = false;
            if (restoreAll) {
                if (!map.isEmpty()) {
                    map.clear();
                    changed = true;
                }
            } else if (urls != null) {
                for (String rawUrl : urls) {
                    String norm = normalizeLineUrl(rawUrl);
                    if (!norm.isEmpty() && map.remove(norm) != null) changed = true;
                }
            }
            if (changed) {
                writeBlockedLinesMapLocked(index, map);
                recountAllSubscriptionsLocked(index);
                writeIndexLocked(index);
            }
        }
        return getState();
    }

    Set<String> blockedLineUrlSet() {
        synchronized (lock) {
            return blockedLineUrlSetLocked(readIndexLocked());
        }
    }

    static String summarizeLineHost(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return "";
        try {
            URI u = URI.create(rawUrl.trim());
            String host = u.getHost();
            if (host == null || host.isEmpty()) return rawUrl.trim();
            int port = u.getPort();
            String hp = port > 0 ? (host + ":" + port) : host;
            String path = u.getPath();
            if (path == null || path.isEmpty() || "/".equals(path)) return hp;
            if (path.length() > 32) path = "…" + path.substring(path.length() - 31);
            return hp + path;
        } catch (Exception ignored) {
            String t = rawUrl.trim();
            return t.length() > 48 ? t.substring(0, 47) + "…" : t;
        }
    }

    JSONObject selectSource(String sourceId) throws Exception {
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            if (findSubscription(index, sourceId) == null) throw new IOException("未找到该订阅源");
            index.put("activeSourceId", sourceId);
            writeIndexLocked(index);
        }
        return getState();
    }

    boolean toggleFavorite(String channelName) throws JSONException {
        String key = normalizeFavKey(channelName);
        if (key.isEmpty()) return false;
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONArray arr = index.optJSONArray("favorites");
            LinkedHashSet<String> favs = new LinkedHashSet<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String s = normalizeFavKey(arr.optString(i, ""));
                    if (!s.isEmpty()) favs.add(s);
                }
            }
            boolean nowFav;
            if (favs.contains(key)) {
                favs.remove(key);
                nowFav = false;
            } else {
                if (favs.size() >= MAX_FAVORITES) {
                    String first = favs.iterator().next();
                    favs.remove(first);
                }
                favs.add(key);
                nowFav = true;
            }
            JSONArray out = new JSONArray();
            for (String f : favs) out.put(f);
            index.put("favorites", out);
            writeIndexLocked(index);
            return nowFav;
        }
    }

    boolean isFavorite(String channelName) {
        String key = normalizeFavKey(channelName);
        if (key.isEmpty()) return false;
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONArray arr = index.optJSONArray("favorites");
            if (arr == null) return false;
            for (int i = 0; i < arr.length(); i++) {
                if (key.equals(normalizeFavKey(arr.optString(i, "")))) return true;
            }
            return false;
        }
    }

    Set<String> favoriteSet() {
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONArray arr = index.optJSONArray("favorites");
            Set<String> out = new LinkedHashSet<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String s = normalizeFavKey(arr.optString(i, ""));
                    if (!s.isEmpty()) out.add(s);
                }
            }
            return out;
        }
    }

    /** Return the last successfully played line index for this channel, clamped to its line count (0 if unknown). */
    int preferredLineIndex(String sourceId, ChannelRecord channel) {
        if (sourceId == null || sourceId.isEmpty() || channel == null || channel.lines.size() <= 1) return 0;
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONObject last = index.optJSONObject("lastWatched");
            if (last != null
                    && sourceId.equals(last.optString("sourceId"))
                    && channel.id.equals(last.optString("channelId"))) {
                int saved = last.optInt("lineIndex", 0);
                if (saved >= 0 && saved < channel.lines.size()) return saved;
            }
            JSONArray recent = index.optJSONArray("recent");
            if (recent != null) {
                for (int i = 0; i < recent.length(); i++) {
                    JSONObject item = recent.optJSONObject(i);
                    if (item == null) continue;
                    if (sourceId.equals(item.optString("sourceId")) && channel.id.equals(item.optString("channelId"))) {
                        int saved = item.optInt("lineIndex", 0);
                        return (saved >= 0 && saved < channel.lines.size()) ? saved : 0;
                    }
                }
            }
            return 0;
        }
    }

    void recordWatch(String sourceId, ChannelRecord channel, int lineIndex) {
        if (sourceId == null || sourceId.isEmpty() || channel == null) return;
        int safeLine = Math.max(0, Math.min(Math.max(0, channel.lines.size() - 1), lineIndex));
        synchronized (lock) {
            try {
                JSONObject index = readIndexLocked();
                JSONObject entry = new JSONObject()
                    .put("sourceId", sourceId)
                    .put("channelId", channel.id)
                    .put("name", channel.name)
                    .put("group", channel.group)
                    .put("logo", channel.logo)
                    .put("lineIndex", safeLine)
                    .put("lineCount", channel.lines.size())
                    .put("watchedAt", System.currentTimeMillis());
                index.put("lastWatched", entry);

                JSONArray existing = index.optJSONArray("recent");
                JSONArray next = new JSONArray();
                next.put(entry);
                if (existing != null) {
                    for (int i = 0; i < existing.length() && next.length() < MAX_RECENT; i++) {
                        JSONObject item = existing.optJSONObject(i);
                        if (item == null) continue;
                        if (sourceId.equals(item.optString("sourceId")) && channel.id.equals(item.optString("channelId"))) continue;
                        next.put(item);
                    }
                }
                index.put("recent", next);
                writeIndexLocked(index);
            } catch (JSONException ignored) {}
        }
    }

    Catalog loadCatalog(String sourceId) {
        synchronized (lock) {
            if (sourceId == null || sourceId.isEmpty()) return new Catalog(Collections.emptyList(), Collections.emptyList());
            JSONObject index = readIndexLocked();
            Catalog raw = readRawCatalogLocked(sourceId);
            return filterCatalog(raw, hiddenSetForSourceLocked(index, sourceId), blockedLineUrlSetLocked(index));
        }
    }

    ChannelRecord findChannel(String sourceId, String channelId) {
        if (sourceId == null || channelId == null) return null;
        Catalog catalog = loadCatalog(sourceId);
        for (ChannelRecord ch : catalog.channels) {
            if (channelId.equals(ch.id)) return ch;
        }
        return null;
    }

    String subscriptionName(String sourceId) {
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONObject sub = findSubscription(index, sourceId);
            return sub == null ? "电视直播" : sub.optString("name", "电视直播");
        }
    }

    String subscriptionEpgUrl(String sourceId) {
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONObject sub = findSubscription(index, sourceId);
            return sub == null ? "" : sub.optString("epgUrl", "");
        }
    }

    boolean epgEnabled() {
        synchronized (lock) {
            return readIndexLocked().optBoolean("epgEnabled", true);
        }
    }

    String customEpgUrl() {
        synchronized (lock) {
            return readIndexLocked().optString("epgUrl", "").trim();
        }
    }

    JSONObject saveEpgConfig(boolean enabled, String rawUrl) throws Exception {
        String cleanUrl = rawUrl == null ? "" : rawUrl.trim();
        if (!cleanUrl.isEmpty()) {
            String probe = cleanUrl.replace("{name}", "CCTV1").replace("{ch}", "CCTV1").replace("{date}", "2026-12-04");
            URI valid = IptvParser.validateStreamUri(probe);
            if (valid == null) throw new IOException("EPG 地址无效，仅支持 http / https 地址（留空则使用默认节目单）");
            if (probe.equals(cleanUrl)) cleanUrl = valid.toASCIIString();
        }
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            index.put("epgEnabled", enabled);
            index.put("epgUrl", cleanUrl);
            writeIndexLocked(index);
        }
        IptvEpgEngine.shared().clearCache();
        return getState();
    }

    boolean autoPlayLast() {
        synchronized (lock) {
            return readIndexLocked().optBoolean("autoPlayLast", false);
        }
    }

    boolean bootToLive() {
        synchronized (lock) {
            return readIndexLocked().optBoolean("bootToLive", false);
        }
    }

    boolean loudnessBoost() {
        synchronized (lock) {
            return readIndexLocked().optBoolean("loudnessBoost", false);
        }
    }

    void setLoudnessBoost(boolean enabled) {
        synchronized (lock) {
            try {
                JSONObject index = readIndexLocked();
                index.put("loudnessBoost", enabled);
                writeIndexLocked(index);
            } catch (JSONException ignored) {}
        }
    }

    JSONObject savePlaybackPrefs(boolean autoPlayLast) throws JSONException {
        return savePlaybackPrefs(autoPlayLast, null, null);
    }

    JSONObject savePlaybackPrefs(boolean autoPlayLast, Boolean bootToLive, Boolean loudnessBoost) throws JSONException {
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            index.put("autoPlayLast", autoPlayLast);
            if (bootToLive != null) index.put("bootToLive", bootToLive);
            if (loudnessBoost != null) index.put("loudnessBoost", loudnessBoost);
            writeIndexLocked(index);
        }
        return getState();
    }

    /** Export non-secret IPTV subscriptions, favorites, hidden channels, and geo preferences. */
    JSONObject exportBackup() throws JSONException {
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            JSONArray subs = index.optJSONArray("subscriptions");
            JSONArray outSubs = new JSONArray();
            if (subs != null) {
                for (int i = 0; i < subs.length(); i++) {
                    JSONObject sub = subs.optJSONObject(i);
                    if (sub == null) continue;
                    String kind = sub.optString("kind", "");
                    String url = sub.optString("url", "");
                    if ("url".equals(kind) && !url.isEmpty()) {
                        outSubs.put(new JSONObject()
                            .put("name", sub.optString("name", ""))
                            .put("kind", "url")
                            .put("url", url));
                    } else if ("province_direct".equals(kind)) {
                        outSubs.put(new JSONObject()
                            .put("name", sub.optString("name", ""))
                            .put("kind", "province_direct")
                            .put("geoProvince", sub.optString("geoProvince", ""))
                            .put("geoIsp", sub.optString("geoIsp", "")));
                    }
                }
            }
            JSONObject out = new JSONObject();
            out.put("subscriptions", outSubs);
            out.put("epgEnabled", index.optBoolean("epgEnabled", true));
            out.put("epgUrl", index.optString("epgUrl", ""));
            out.put("autoPlayLast", index.optBoolean("autoPlayLast", false));
            out.put("bootToLive", index.optBoolean("bootToLive", false));
            out.put("loudnessBoost", index.optBoolean("loudnessBoost", false));
            JSONArray favs = index.optJSONArray("favorites");
            out.put("favorites", favs != null ? new JSONArray(favs.toString()) : new JSONArray());
            JSONObject hidden = index.optJSONObject("hiddenBySource");
            if (hidden != null && hidden.length() > 0) {
                out.put("hiddenBySource", new JSONObject(hidden.toString()));
            }
            JSONArray blocked = blockedLinesJsonLocked(index);
            if (blocked.length() > 0) {
                out.put("blockedLines", blocked);
            }
            JSONObject autoCfg = index.optJSONObject("autoConfig");
            if (autoCfg != null) {
                JSONObject cleanAuto = new JSONObject();
                String p = IptvDefaults.normalizeProvince(autoCfg.optString("geoProvince", ""));
                String isp = IptvDefaults.normalizeIsp(autoCfg.optString("geoIsp", ""));
                if (!p.isEmpty()) cleanAuto.put("geoProvince", p);
                if (!isp.isEmpty()) cleanAuto.put("geoIsp", isp);
                if (autoCfg.has("provinceOnly")) cleanAuto.put("provinceOnly", autoCfg.optBoolean("provinceOnly", true));
                if (cleanAuto.length() > 0) out.put("autoConfig", cleanAuto);
            }
            return out;
        }
    }

    /** Restore non-secret IPTV preferences, favorites, hidden channels, and URL subscriptions (best-effort). */
    String importBackup(JSONObject data) throws JSONException {
        if (data == null) return "";
        int restoredFavs = 0;
        int restoredSubs = 0;
        List<String[]> pendingUrls = new ArrayList<>();
        synchronized (lock) {
            JSONObject index = readIndexLocked();
            if (data.has("epgEnabled")) index.put("epgEnabled", data.optBoolean("epgEnabled", true));
            if (data.has("autoPlayLast")) index.put("autoPlayLast", data.optBoolean("autoPlayLast", false));
            if (data.has("bootToLive")) index.put("bootToLive", data.optBoolean("bootToLive", false));
            if (data.has("loudnessBoost")) index.put("loudnessBoost", data.optBoolean("loudnessBoost", false));
            String inEpgUrl = data.optString("epgUrl", "").trim();
            String epgProbe = inEpgUrl.replace("{name}", "CCTV1").replace("{ch}", "CCTV1").replace("{date}", "2026-12-04");
            if (!inEpgUrl.isEmpty() && IptvParser.validateStreamUri(epgProbe) != null) {
                index.put("epgUrl", inEpgUrl);
            }
            JSONArray inFavs = data.optJSONArray("favorites");
            if (inFavs != null && inFavs.length() > 0) {
                LinkedHashSet<String> seen = new LinkedHashSet<>();
                JSONArray merged = new JSONArray();
                JSONArray cur = index.optJSONArray("favorites");
                if (cur != null) {
                    for (int i = 0; i < cur.length(); i++) {
                        String n = cur.optString(i, "").trim();
                        String k = normalizeFavKey(n);
                        if (!k.isEmpty() && seen.add(k) && merged.length() < MAX_FAVORITES) merged.put(n);
                    }
                }
                for (int i = 0; i < inFavs.length() && merged.length() < MAX_FAVORITES; i++) {
                    String n = inFavs.optString(i, "").trim();
                    String k = normalizeFavKey(n);
                    if (!k.isEmpty() && seen.add(k)) {
                        merged.put(n);
                        restoredFavs++;
                    }
                }
                index.put("favorites", merged);
            }
            JSONObject inAuto = data.optJSONObject("autoConfig");
            if (inAuto != null) {
                String p = IptvDefaults.normalizeProvince(inAuto.optString("geoProvince", ""));
                String isp = IptvDefaults.normalizeIsp(inAuto.optString("geoIsp", ""));
                if (!p.isEmpty() && !isp.isEmpty() && !"other".equals(isp)) {
                    JSONObject autoCfg = index.optJSONObject("autoConfig");
                    if (autoCfg == null) { autoCfg = new JSONObject(); index.put("autoConfig", autoCfg); }
                    autoCfg.put("geoProvince", p);
                    autoCfg.put("geoIsp", isp);
                    if (inAuto.has("provinceOnly")) autoCfg.put("provinceOnly", inAuto.optBoolean("provinceOnly", true));
                }
            }
            JSONObject inHidden = data.optJSONObject("hiddenBySource");
            if (inHidden != null) {
                JSONObject curHidden = index.optJSONObject("hiddenBySource");
                if (curHidden == null) { curHidden = new JSONObject(); index.put("hiddenBySource", curHidden); }
                java.util.Iterator<String> keys = inHidden.keys();
                while (keys.hasNext()) {
                    String sid = keys.next();
                    JSONArray arr = inHidden.optJSONArray(sid);
                    if (arr == null || arr.length() == 0) continue;
                    LinkedHashSet<String> set = hiddenSetForSourceLocked(index, sid);
                    for (int i = 0; i < arr.length() && set.size() < MAX_HIDDEN_PER_SOURCE; i++) {
                        String cid = arr.optString(i, "").trim();
                        if (!cid.isEmpty()) set.add(cid);
                    }
                    writeHiddenSetLocked(index, sid, set);
                }
            }
            JSONArray inBlocked = data.optJSONArray("blockedLines");
            if (inBlocked != null && inBlocked.length() > 0) {
                LinkedHashMap<String, JSONObject> map = blockedLinesMapLocked(index);
                for (int i = 0; i < inBlocked.length() && map.size() < MAX_BLOCKED_LINES; i++) {
                    JSONObject row = inBlocked.optJSONObject(i);
                    if (row == null) continue;
                    String url = normalizeLineUrl(row.optString("url", ""));
                    if (url.isEmpty() || url.length() > 2048 || IptvParser.validateStreamUri(url) == null) continue;
                    if (!map.containsKey(url)) {
                        String chName = row.optString("channelName", "").trim();
                        if (chName.length() > 80) chName = chName.substring(0, 80);
                        String lbl = row.optString("label", "").trim();
                        if (lbl.length() > 60) lbl = lbl.substring(0, 60);
                        map.put(url, new JSONObject()
                            .put("url", url)
                            .put("channelName", chName)
                            .put("label", lbl)
                            .put("host", summarizeLineHost(url))
                            .put("blockedAt", row.optLong("blockedAt", System.currentTimeMillis())));
                    }
                }
                writeBlockedLinesMapLocked(index, map);
                recountAllSubscriptionsLocked(index);
            }
            Set<String> existingUrls = new LinkedHashSet<>();
            JSONArray curSubs = index.optJSONArray("subscriptions");
            if (curSubs != null) {
                for (int i = 0; i < curSubs.length(); i++) {
                    JSONObject s = curSubs.optJSONObject(i);
                    if (s != null && !s.optString("url", "").isEmpty()) existingUrls.add(s.optString("url").trim());
                }
            }
            JSONArray inSubs = data.optJSONArray("subscriptions");
            if (inSubs != null) {
                for (int i = 0; i < inSubs.length() && pendingUrls.size() < MAX_SUBSCRIPTIONS; i++) {
                    JSONObject s = inSubs.optJSONObject(i);
                    if (s == null) continue;
                    if ("url".equals(s.optString("kind", ""))) {
                        String u = s.optString("url", "").trim();
                        if (!u.isEmpty() && !existingUrls.contains(u)) {
                            pendingUrls.add(new String[]{s.optString("name", ""), u});
                            existingUrls.add(u);
                        }
                    }
                }
            }
            writeIndexLocked(index);
        }
        for (String[] pair : pendingUrls) {
            try {
                addUrl(pair[0], pair[1]);
                restoredSubs++;
            } catch (Exception ignored) {}
        }
        if (restoredSubs == 0 && restoredFavs == 0) return "";
        return "IPTV +" + restoredSubs + "订阅/+" + restoredFavs + "收藏";
    }

    private JSONObject saveNewSubscriptionLocked(String name, String kind, String url, IptvParser.Playlist parsed) throws IOException, JSONException {
        JSONObject index = readIndexLocked();
        JSONArray subs = index.optJSONArray("subscriptions");
        if (subs == null) { subs = new JSONArray(); index.put("subscriptions", subs); }
        if (subs.length() >= MAX_SUBSCRIPTIONS) {
            throw new IOException("最多保存 " + MAX_SUBSCRIPTIONS + " 个直播订阅，请先删除旧订阅");
        }
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        writeCatalogLocked(id, parsed);
        JSONObject meta = new JSONObject()
            .put("id", id)
            .put("name", name)
            .put("kind", kind)
            .put("url", url)
            .put("epgUrl", parsed.epgUrl)
            .put("updatedAt", System.currentTimeMillis());
        applyPlaylistCountsLocked(index, meta, id, parsed);
        subs.put(meta);
        index.put("activeSourceId", id);
        index.put("bootstrapped", true);
        writeIndexLocked(index);
        return getState();
    }

    private void removeFixedSubscriptionLocked(JSONObject index, String fixedId) throws JSONException {
        if (fixedId == null || fixedId.isEmpty()) return;
        JSONArray subs = index.optJSONArray("subscriptions");
        if (subs == null) return;
        JSONArray next = new JSONArray();
        boolean removed = false;
        for (int i = 0; i < subs.length(); i++) {
            JSONObject item = subs.optJSONObject(i);
            if (item == null) continue;
            if (fixedId.equals(item.optString("id"))) {
                removed = true;
                continue;
            }
            next.put(item);
        }
        if (!removed) return;
        index.put("subscriptions", next);
        JSONObject last = index.optJSONObject("lastWatched");
        if (last != null && fixedId.equals(last.optString("sourceId"))) {
            index.remove("lastWatched");
        }
        JSONArray recent = index.optJSONArray("recent");
        if (recent != null) {
            JSONArray kept = new JSONArray();
            for (int i = 0; i < recent.length(); i++) {
                JSONObject r = recent.optJSONObject(i);
                if (r != null && !fixedId.equals(r.optString("sourceId"))) kept.put(r);
            }
            index.put("recent", kept);
        }
        removeHiddenSourceLocked(index, fixedId);
        File subFile = catalogFile(fixedId);
        if (subFile.exists()) subFile.delete();
    }

    private JSONObject upsertFixedSubscriptionLocked(String fixedId, String defaultName, String kind,
                                                     String url, IptvParser.Playlist parsed,
                                                     boolean selectAlways) throws IOException, JSONException {
        return upsertFixedSubscriptionLocked(fixedId, defaultName, kind, url, parsed, selectAlways, false, "", "");
    }

    private JSONObject upsertFixedSubscriptionLocked(String fixedId, String defaultName, String kind,
                                                     String url, IptvParser.Playlist parsed,
                                                     boolean selectAlways, boolean updateName,
                                                     String geoProvince, String geoIsp) throws IOException, JSONException {
        JSONObject index = readIndexLocked();
        JSONArray subs = index.optJSONArray("subscriptions");
        if (subs == null) { subs = new JSONArray(); index.put("subscriptions", subs); }
        JSONObject existing = findSubscription(index, fixedId);
        if (existing == null && subs.length() >= MAX_SUBSCRIPTIONS) {
            throw new IOException("最多保存 " + MAX_SUBSCRIPTIONS + " 个直播订阅，请先删除旧订阅");
        }
        writeCatalogLocked(fixedId, parsed);
        long now = System.currentTimeMillis();
        if (existing != null) {
            if (updateName && defaultName != null && !defaultName.isEmpty()) existing.put("name", defaultName);
            existing.put("kind", kind);
            existing.put("url", url);
            applyPlaylistCountsLocked(index, existing, fixedId, parsed);
            existing.put("updatedAt", now);
            if (geoProvince != null && !geoProvince.isEmpty()) existing.put("geoProvince", geoProvince);
            else existing.remove("geoProvince");
            if (geoIsp != null && !geoIsp.isEmpty()) existing.put("geoIsp", geoIsp);
            else existing.remove("geoIsp");
        } else {
            JSONObject meta = new JSONObject()
                .put("id", fixedId)
                .put("name", defaultName)
                .put("kind", kind)
                .put("url", url)
                .put("updatedAt", now);
            applyPlaylistCountsLocked(index, meta, fixedId, parsed);
            if (geoProvince != null && !geoProvince.isEmpty()) meta.put("geoProvince", geoProvince);
            if (geoIsp != null && !geoIsp.isEmpty()) meta.put("geoIsp", geoIsp);
            // Insert fixed built-in/auto source at top for immediate visibility
            JSONArray next = new JSONArray();
            next.put(meta);
            for (int i = 0; i < subs.length(); i++) next.put(subs.get(i));
            index.put("subscriptions", next);
        }
        if (selectAlways || index.optString("activeSourceId", "").isEmpty()) {
            index.put("activeSourceId", fixedId);
        }
        index.put("bootstrapped", true);
        writeIndexLocked(index);
        return getState();
    }

    private JSONObject findSubscription(JSONObject index, String sourceId) {
        if (sourceId == null || sourceId.isEmpty()) return null;
        JSONArray subs = index.optJSONArray("subscriptions");
        if (subs == null) return null;
        for (int i = 0; i < subs.length(); i++) {
            JSONObject sub = subs.optJSONObject(i);
            if (sub != null && sourceId.equals(sub.optString("id"))) return sub;
        }
        return null;
    }

    private File catalogFile(String sourceId) {
        String safe = sourceId.replaceAll("[^A-Za-z0-9_-]", "");
        return new File(rootDir, "sub_" + safe + ".json");
    }

    private Catalog readRawCatalogLocked(String sourceId) {
        File file = catalogFile(sourceId);
        if (!file.isFile()) return new Catalog(Collections.emptyList(), Collections.emptyList());
        try {
            JSONObject obj = new JSONObject(readFileText(file));
            JSONArray groupsArr = obj.optJSONArray("groups");
            JSONArray channelsArr = obj.optJSONArray("channels");
            List<String> groups = new ArrayList<>();
            if (groupsArr != null) {
                for (int i = 0; i < groupsArr.length(); i++) {
                    String g = groupsArr.optString(i, "");
                    if (!g.isEmpty()) groups.add(g);
                }
            }
            List<ChannelRecord> channels = new ArrayList<>();
            if (channelsArr != null) {
                for (int i = 0; i < channelsArr.length(); i++) {
                    ChannelRecord record = ChannelRecord.fromJson(channelsArr.optJSONObject(i));
                    if (record != null) channels.add(record);
                }
            }
            return new Catalog(groups, channels);
        } catch (Exception ignored) {
            return new Catalog(Collections.emptyList(), Collections.emptyList());
        }
    }

    private static Catalog filterCatalog(Catalog raw, Set<String> hiddenIds, Set<String> blockedUrls) {
        if (raw == null) return new Catalog(Collections.emptyList(), Collections.emptyList());
        boolean hasHidden = hiddenIds != null && !hiddenIds.isEmpty();
        boolean hasBlocked = blockedUrls != null && !blockedUrls.isEmpty();
        if (!hasHidden && !hasBlocked) return raw;
        List<ChannelRecord> visible = new ArrayList<>(raw.channels.size());
        Set<String> presentGroups = new LinkedHashSet<>();
        for (ChannelRecord ch : raw.channels) {
            if (hasHidden && hiddenIds.contains(ch.id)) continue;
            ChannelRecord effective = ch;
            if (hasBlocked) {
                List<IptvParser.Line> keptLines = null;
                for (int i = 0; i < ch.lines.size(); i++) {
                    IptvParser.Line line = ch.lines.get(i);
                    boolean blocked = blockedUrls.contains(normalizeLineUrl(line.url));
                    if (blocked) {
                        if (keptLines == null) keptLines = new ArrayList<>(ch.lines.subList(0, i));
                    } else if (keptLines != null) {
                        keptLines.add(line);
                    }
                }
                if (keptLines != null) {
                    if (keptLines.isEmpty()) continue;
                    effective = new ChannelRecord(ch.id, ch.name, ch.group, ch.logo, ch.tvgId,
                        Collections.unmodifiableList(keptLines), ch.catchup, ch.catchupSource, ch.catchupDays);
                }
            }
            visible.add(effective);
            if (effective.group != null && !effective.group.isEmpty()) presentGroups.add(effective.group);
        }
        List<String> groups = new ArrayList<>(presentGroups.size());
        for (String g : raw.groups) {
            if (presentGroups.remove(g)) groups.add(g);
        }
        groups.addAll(presentGroups);
        return new Catalog(groups, visible);
    }

    private static String normalizeLineUrl(String url) {
        return url == null ? "" : url.trim();
    }

    private static LinkedHashMap<String, JSONObject> blockedLinesMapLocked(JSONObject index) {
        LinkedHashMap<String, JSONObject> out = new LinkedHashMap<>();
        if (index == null) return out;
        JSONArray arr = index.optJSONArray("blockedLines");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String url = normalizeLineUrl(obj.optString("url", ""));
            if (!url.isEmpty()) out.put(url, obj);
        }
        return out;
    }

    private static LinkedHashSet<String> blockedLineUrlSetLocked(JSONObject index) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (index == null) return out;
        JSONArray arr = index.optJSONArray("blockedLines");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String url = normalizeLineUrl(obj.optString("url", ""));
            if (!url.isEmpty()) out.add(url);
        }
        return out;
    }

    private static JSONArray blockedLinesJsonLocked(JSONObject index) throws JSONException {
        JSONArray out = new JSONArray();
        if (index == null) return out;
        JSONArray arr = index.optJSONArray("blockedLines");
        if (arr == null) return out;
        // Return newest first so recently deleted lines appear at the top of trash
        for (int i = arr.length() - 1; i >= 0; i--) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String url = normalizeLineUrl(obj.optString("url", ""));
            if (url.isEmpty()) continue;
            out.put(new JSONObject()
                .put("url", url)
                .put("channelName", obj.optString("channelName", ""))
                .put("label", obj.optString("label", ""))
                .put("host", obj.optString("host", summarizeLineHost(url)))
                .put("blockedAt", obj.optLong("blockedAt", 0L)));
        }
        return out;
    }

    private static void writeBlockedLinesMapLocked(JSONObject index, Map<String, JSONObject> map) throws JSONException {
        if (map == null || map.isEmpty()) {
            index.remove("blockedLines");
            return;
        }
        JSONArray arr = new JSONArray();
        for (JSONObject obj : map.values()) arr.put(obj);
        index.put("blockedLines", arr);
    }

    private void recountAllSubscriptionsLocked(JSONObject index) throws JSONException {
        JSONArray subs = index.optJSONArray("subscriptions");
        if (subs == null) return;
        Set<String> blocked = blockedLineUrlSetLocked(index);
        for (int i = 0; i < subs.length(); i++) {
            JSONObject sub = subs.optJSONObject(i);
            if (sub == null) continue;
            String sid = sub.optString("id", "");
            if (sid.isEmpty()) continue;
            Catalog raw = readRawCatalogLocked(sid);
            applyCatalogCountsLocked(sub, raw, hiddenSetForSourceLocked(index, sid), blocked);
        }
    }

    private void reconcileWatchEntriesLocked(JSONObject index) throws JSONException {
        Set<String> blocked = blockedLineUrlSetLocked(index);
        Map<String, Catalog> cache = new LinkedHashMap<>();
        JSONObject last = index.optJSONObject("lastWatched");
        if (last != null) {
            if (!reconcileSingleWatchEntry(index, last, blocked, cache)) {
                index.remove("lastWatched");
            }
        }
        JSONArray recent = index.optJSONArray("recent");
        if (recent != null) {
            JSONArray kept = new JSONArray();
            for (int i = 0; i < recent.length(); i++) {
                JSONObject r = recent.optJSONObject(i);
                if (r != null && reconcileSingleWatchEntry(index, r, blocked, cache)) kept.put(r);
            }
            index.put("recent", kept);
        }
    }

    private boolean reconcileSingleWatchEntry(JSONObject index, JSONObject entry, Set<String> blocked,
                                              Map<String, Catalog> cache) throws JSONException {
        String sid = entry.optString("sourceId", "");
        String cid = entry.optString("channelId", "");
        if (sid.isEmpty() || cid.isEmpty()) return false;
        Catalog cat = cache.get(sid);
        if (cat == null) {
            cat = filterCatalog(readRawCatalogLocked(sid), hiddenSetForSourceLocked(index, sid), blocked);
            cache.put(sid, cat);
        }
        for (ChannelRecord ch : cat.channels) {
            if (cid.equals(ch.id)) {
                int saved = entry.optInt("lineIndex", 0);
                if (saved < 0 || saved >= ch.lines.size()) entry.put("lineIndex", 0);
                entry.put("lineCount", ch.lines.size());
                return true;
            }
        }
        return false;
    }

    private static LinkedHashSet<String> hiddenSetForSourceLocked(JSONObject index, String sourceId) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (index == null || sourceId == null || sourceId.isEmpty()) return out;
        JSONObject map = index.optJSONObject("hiddenBySource");
        if (map == null) return out;
        JSONArray arr = map.optJSONArray(sourceId);
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            String cid = arr.optString(i, "").trim();
            if (!cid.isEmpty()) out.add(cid);
        }
        return out;
    }

    private static boolean isHiddenLocked(JSONObject index, String sourceId, String channelId) {
        if (index == null || sourceId == null || sourceId.isEmpty() || channelId == null || channelId.isEmpty()) return false;
        JSONObject map = index.optJSONObject("hiddenBySource");
        if (map == null) return false;
        JSONArray arr = map.optJSONArray(sourceId);
        if (arr == null) return false;
        for (int i = 0; i < arr.length(); i++) {
            if (channelId.equals(arr.optString(i, ""))) return true;
        }
        return false;
    }

    private static void writeHiddenSetLocked(JSONObject index, String sourceId, Set<String> hidden) throws JSONException {
        JSONObject map = index.optJSONObject("hiddenBySource");
        if (hidden == null || hidden.isEmpty()) {
            if (map != null) {
                map.remove(sourceId);
                if (map.length() == 0) index.remove("hiddenBySource");
            }
            return;
        }
        if (map == null) {
            map = new JSONObject();
            index.put("hiddenBySource", map);
        }
        JSONArray arr = new JSONArray();
        for (String cid : hidden) arr.put(cid);
        map.put(sourceId, arr);
    }

    private static void removeHiddenSourceLocked(JSONObject index, String sourceId) {
        if (index == null || sourceId == null || sourceId.isEmpty()) return;
        JSONObject map = index.optJSONObject("hiddenBySource");
        if (map != null) {
            map.remove(sourceId);
            if (map.length() == 0) index.remove("hiddenBySource");
        }
    }

    private static void applyCatalogCountsLocked(JSONObject subMeta, Catalog raw, Set<String> hidden, Set<String> blockedUrls) throws JSONException {
        Catalog visible = filterCatalog(raw, hidden, blockedUrls);
        int hiddenInRaw = 0;
        if (hidden != null && !hidden.isEmpty()) {
            for (ChannelRecord ch : raw.channels) {
                if (hidden.contains(ch.id)) hiddenInRaw++;
            }
        }
        subMeta.put("channelCount", visible.channels.size());
        subMeta.put("groupCount", visible.groups.size());
        subMeta.put("hiddenCount", hiddenInRaw);
    }

    private static void applyPlaylistCountsLocked(JSONObject index, JSONObject subMeta, String sourceId, IptvParser.Playlist parsed) throws JSONException {
        Set<String> hidden = hiddenSetForSourceLocked(index, sourceId);
        Set<String> blocked = blockedLineUrlSetLocked(index);
        if (hidden.isEmpty() && blocked.isEmpty()) {
            subMeta.put("channelCount", parsed.channels.size());
            subMeta.put("groupCount", parsed.groups.size());
            subMeta.put("hiddenCount", 0);
            return;
        }
        int visibleCount = 0;
        int hiddenInRaw = 0;
        Set<String> visibleGroups = new LinkedHashSet<>();
        for (IptvParser.Channel ch : parsed.channels) {
            if (hidden.contains(ch.id)) {
                hiddenInRaw++;
                continue;
            }
            if (!blocked.isEmpty()) {
                boolean anyLine = false;
                for (IptvParser.Line l : ch.lines) {
                    if (!blocked.contains(normalizeLineUrl(l.url))) { anyLine = true; break; }
                }
                if (!anyLine) continue;
            }
            visibleCount++;
            if (ch.group != null && !ch.group.isEmpty()) visibleGroups.add(ch.group);
        }
        subMeta.put("channelCount", visibleCount);
        subMeta.put("groupCount", visibleGroups.size());
        subMeta.put("hiddenCount", hiddenInRaw);
    }

    private static void pruneHiddenWatchEntriesLocked(JSONObject index, String sourceId, Set<String> hidden) throws JSONException {
        if (hidden == null || hidden.isEmpty()) return;
        JSONObject last = index.optJSONObject("lastWatched");
        if (last != null && sourceId.equals(last.optString("sourceId")) && hidden.contains(last.optString("channelId"))) {
            index.remove("lastWatched");
        }
        JSONArray recent = index.optJSONArray("recent");
        if (recent != null) {
            JSONArray kept = new JSONArray();
            for (int i = 0; i < recent.length(); i++) {
                JSONObject r = recent.optJSONObject(i);
                if (r == null) continue;
                if (sourceId.equals(r.optString("sourceId")) && hidden.contains(r.optString("channelId"))) continue;
                kept.put(r);
            }
            index.put("recent", kept);
        }
    }

    private void writeCatalogLocked(String sourceId, IptvParser.Playlist parsed) throws IOException, JSONException {
        ensureRootDir();
        JSONArray groupsArr = new JSONArray();
        for (String g : parsed.groups) groupsArr.put(g);
        JSONArray channelsArr = new JSONArray();
        for (IptvParser.Channel ch : parsed.channels) {
            ChannelRecord record = new ChannelRecord(ch.id, ch.name, ch.group, ch.logo, ch.tvgId, ch.lines,
                ch.catchup, ch.catchupSource, ch.catchupDays);
            channelsArr.put(record.toJson());
        }
        JSONObject payload = new JSONObject()
            .put("groups", groupsArr)
            .put("channels", channelsArr);
        writeAtomic(catalogFile(sourceId), payload.toString());
    }

    private JSONObject readIndexLocked() {
        if (!indexFile.isFile()) return new JSONObject();
        try {
            return new JSONObject(readFileText(indexFile));
        } catch (Exception ignored) {
            return new JSONObject();
        }
    }

    private void writeIndexLocked(JSONObject index) {
        try {
            ensureRootDir();
            writeAtomic(indexFile, index.toString());
        } catch (IOException ignored) {}
    }

    private void ensureRootDir() throws IOException {
        if (!rootDir.exists() && !rootDir.mkdirs()) throw new IOException("无法创建直播目录");
    }

    private static void writeAtomic(File target, String content) throws IOException {
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (!tmp.renameTo(target)) {
            if (target.exists() && !target.delete()) throw new IOException("保存直播数据失败");
            if (!tmp.renameTo(target)) throw new IOException("保存直播数据失败");
        }
    }

    private static String readFileText(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(file.length(), 65536))) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static String fetchSubscription(URI uri) throws IOException {
        return fetchTextWithMirrors(uri, 8_000, 18_000, () -> true);
    }

    private static final int MIRROR_RACE_CONCURRENCY = 4;
    private static final long MIRROR_PREFERRED_HEDGE_MS = 1_500L;

    interface MirrorRunner {
        String fetch(URI uri, int connectTimeoutMs, int readTimeoutMs, long deadlineNanos, BooleanSupplier alive) throws IOException;
    }

    private static final class RaceOutcome {
        final String routeKey;
        final String body;
        final IOException error;

        RaceOutcome(String routeKey, String body, IOException error) {
            this.routeKey = routeKey;
            this.body = body;
            this.error = error;
        }
    }

    static void resetPreferredGithubRouteForTest() {
        preferredGithubRoute = "";
    }

    static String preferredGithubRouteForTest() {
        return preferredGithubRoute;
    }

    /** Fetch subscription/playlist text, racing GitHub mirrors + jsDelivr edges in parallel waves
     *  (with fast hedging when a preferred route is already cached) and remembering the fastest route. */
    static String fetchTextWithMirrors(URI canonical, int connectTimeoutMs, int readTimeoutMs,
                                       BooleanSupplier alive) throws IOException {
        return fetchTextWithMirrors(canonical, connectTimeoutMs, readTimeoutMs, alive,
            (uri, c, r, deadline, a) -> fetchSingleText(canonical, uri, c, r, deadline, a));
    }

    static String fetchTextWithMirrors(URI canonical, int connectTimeoutMs, int readTimeoutMs,
                                       BooleanSupplier alive, MirrorRunner runner) throws IOException {
        String preferred = preferredGithubRoute;
        List<IptvDefaults.FetchCandidate> candidates = IptvDefaults.fetchCandidates(canonical, preferred);
        if (candidates.isEmpty()) throw new IOException("订阅地址无效");
        if (candidates.size() == 1) {
            if (alive != null && !alive.getAsBoolean()) throw new IOException("订阅拉取已取消");
            return runner.fetch(candidates.get(0).uri, connectTimeoutMs, readTimeoutMs, 0L, alive);
        }

        int perConnect = Math.min(connectTimeoutMs, 4_500);
        int perRead = Math.min(readTimeoutMs, 8_500);
        long waveBudgetMs = Math.max(4_500L, Math.min(9_500L, (long) perConnect + perRead));
        boolean hasPreferred = preferred != null && !preferred.isEmpty()
            && preferred.equals(candidates.get(0).routeKey);
        IOException lastError = null;

        for (int start = 0; start < candidates.size(); start += MIRROR_RACE_CONCURRENCY) {
            if (alive != null && !alive.getAsBoolean()) throw new IOException("订阅拉取已取消");
            int end = Math.min(candidates.size(), start + MIRROR_RACE_CONCURRENCY);
            List<IptvDefaults.FetchCandidate> wave = candidates.subList(start, end);
            boolean hedgeFirst = (start == 0 && hasPreferred && wave.size() > 1);
            long waveDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waveBudgetMs);

            AtomicBoolean won = new AtomicBoolean(false);
            BooleanSupplier raceAlive = () -> !won.get() && (alive == null || alive.getAsBoolean());
            ExecutorService pool = Executors.newFixedThreadPool(wave.size(), r -> {
                Thread t = new Thread(r, "iptv-mirror-race");
                t.setDaemon(true);
                return t;
            });
            CompletionService<RaceOutcome> cs = new ExecutorCompletionService<>(pool);
            List<Future<RaceOutcome>> futures = new ArrayList<>(wave.size());
            try {
                IptvDefaults.FetchCandidate firstCand = wave.get(0);
                futures.add(cs.submit(() -> runMirrorCandidate(firstCand, perConnect, perRead, waveDeadline, raceAlive, runner)));
                int inFlight = 1;

                if (hedgeFirst) {
                    long hedgeWait = Math.min(MIRROR_PREFERRED_HEDGE_MS, Math.max(200L, waveBudgetMs / 3L));
                    Future<RaceOutcome> fast = cs.poll(hedgeWait, TimeUnit.MILLISECONDS);
                    if (fast != null) {
                        inFlight--;
                        RaceOutcome o = extractOutcome(fast);
                        if (o.body != null) {
                            won.set(true);
                            preferredGithubRoute = o.routeKey;
                            return o.body;
                        }
                        if (o.error != null) lastError = o.error;
                    }
                }

                for (int i = 1; i < wave.size(); i++) {
                    IptvDefaults.FetchCandidate cand = wave.get(i);
                    futures.add(cs.submit(() -> runMirrorCandidate(cand, perConnect, perRead, waveDeadline, raceAlive, runner)));
                    inFlight++;
                }

                while (inFlight > 0) {
                    if (alive != null && !alive.getAsBoolean()) throw new IOException("订阅拉取已取消");
                    long remMs = TimeUnit.NANOSECONDS.toMillis(waveDeadline - System.nanoTime());
                    long waitMs = remMs <= 0L ? 150L : Math.min(500L, remMs);
                    Future<RaceOutcome> done = cs.poll(waitMs, TimeUnit.MILLISECONDS);
                    if (done == null) {
                        if (System.nanoTime() >= waveDeadline) {
                            if (lastError == null) lastError = new java.net.SocketTimeoutException("镜像请求超时");
                            break;
                        }
                        continue;
                    }
                    inFlight--;
                    RaceOutcome o = extractOutcome(done);
                    if (o.body != null) {
                        won.set(true);
                        preferredGithubRoute = o.routeKey;
                        return o.body;
                    }
                    if (o.error != null) lastError = o.error;
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IOException("订阅拉取已取消");
            } finally {
                won.set(true);
                for (Future<RaceOutcome> f : futures) f.cancel(true);
                pool.shutdownNow();
            }
        }
        throw lastError != null ? lastError : new IOException("订阅请求失败");
    }

    private static RaceOutcome runMirrorCandidate(IptvDefaults.FetchCandidate cand, int connectTimeoutMs,
                                                  int readTimeoutMs, long deadlineNanos,
                                                  BooleanSupplier alive, MirrorRunner runner) {
        try {
            if (alive != null && !alive.getAsBoolean()) return new RaceOutcome(cand.routeKey, null, null);
            String body = runner.fetch(cand.uri, connectTimeoutMs, readTimeoutMs, deadlineNanos, alive);
            if (body == null || body.trim().isEmpty()) {
                return new RaceOutcome(cand.routeKey, null, new IOException("订阅返回空内容"));
            }
            return new RaceOutcome(cand.routeKey, body, null);
        } catch (IOException error) {
            return new RaceOutcome(cand.routeKey, null, error);
        } catch (Exception error) {
            return new RaceOutcome(cand.routeKey, null, new IOException(error.getMessage() == null ? "镜像请求失败" : error.getMessage(), error));
        }
    }

    private static RaceOutcome extractOutcome(Future<RaceOutcome> future) {
        try {
            RaceOutcome o = future.get();
            return o != null ? o : new RaceOutcome("", null, new IOException("镜像请求失败"));
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            IOException io = c instanceof IOException ? (IOException) c : new IOException(c == null ? "镜像请求失败" : c.getMessage());
            return new RaceOutcome("", null, io);
        } catch (Exception e) {
            return new RaceOutcome("", null, new IOException("镜像请求失败"));
        }
    }

    private static String fetchSingleText(URI canonical, URI targetUri, int connectTimeoutMs, int readTimeoutMs,
                                          long deadlineNanos, BooleanSupplier alive) throws IOException {
        try (IptvHttp.Reply reply = IptvHttp.open(targetUri, SUB_UA, "", null, false,
                connectTimeoutMs, readTimeoutMs, deadlineNanos, true, alive)) {
            if (reply.code < 200 || reply.code >= 300 || reply.stream == null) {
                throw new IOException("订阅请求失败（HTTP " + reply.code + "）");
            }
            if (reply.contentLength > MAX_FETCH_BYTES) throw new IOException("订阅文件超过 4 MB 上限");
            try (ByteArrayOutputStream out = new ByteArrayOutputStream(32768)) {
                byte[] buf = new byte[16384];
                int total = 0, n;
                while ((n = reply.stream.read(buf)) != -1) {
                    if (alive != null && !alive.getAsBoolean()) throw new IOException("订阅拉取已取消");
                    total += n;
                    if (total > MAX_FETCH_BYTES) throw new IOException("订阅文件超过 4 MB 上限");
                    out.write(buf, 0, n);
                }
                String text = decodeTextBytes(out.toByteArray(), reply.contentType);
                validateFetchedText(canonical, text, reply.contentType);
                return text;
            }
        }
    }

    /** Reject HTML parking / WAF challenge pages returned with HTTP 200 by misbehaving proxy mirrors
     *  so the parallel race discards them and accepts a genuine JSON or M3U/TXT response. */
    static void validateFetchedText(URI canonical, String text, String contentType) throws IOException {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.startsWith("\uFEFF")) trimmed = trimmed.substring(1).trim();
        if (trimmed.isEmpty()) throw new IOException("订阅返回空内容");
        String path = canonical == null || canonical.getPath() == null
            ? "" : canonical.getPath().toLowerCase(Locale.ROOT);
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (path.endsWith(".json")) {
            char first = trimmed.charAt(0);
            if (first != '{' && first != '[') {
                throw new IOException("镜像返回非 JSON 响应");
            }
            return;
        }
        if (path.endsWith(".m3u") || path.endsWith(".m3u8") || path.endsWith(".txt")) {
            String head = trimmed.substring(0, Math.min(256, trimmed.length())).toLowerCase(Locale.ROOT);
            boolean looksHtml = head.startsWith("<!doctype html") || head.startsWith("<html") || head.startsWith("<?xml");
            boolean hasPlaylist = trimmed.contains("#EXTM3U") || trimmed.contains("#EXTINF");
            if (looksHtml && !hasPlaylist) {
                throw new IOException("镜像返回网页拦截页");
            }
            if (ct.contains("text/html") && !hasPlaylist
                    && !trimmed.contains("http://") && !trimmed.contains("https://")) {
                throw new IOException("镜像返回网页错误页");
            }
        }
    }

    /** Decode response bytes respecting HTTP Content-Type charset (including GBK/GB2312/GB18030
     *  used by Chinese Geo APIs and legacy M3U/TXT lists), defaulting to UTF-8. */
    static String decodeTextBytes(byte[] bytes, String contentType) {
        if (bytes == null || bytes.length == 0) return "";
        Charset cs = charsetFromContentType(contentType);
        return new String(bytes, cs != null ? cs : StandardCharsets.UTF_8);
    }

    private static Charset charsetFromContentType(String contentType) {
        if (contentType == null || contentType.isEmpty()) return null;
        String lower = contentType.toLowerCase(Locale.ROOT);
        int idx = lower.indexOf("charset=");
        if (idx < 0) return null;
        String raw = contentType.substring(idx + 8).trim();
        int semi = raw.indexOf(';');
        if (semi >= 0) raw = raw.substring(0, semi).trim();
        if (raw.length() >= 2 && ((raw.startsWith("\"") && raw.endsWith("\"")) || (raw.startsWith("'") && raw.endsWith("'")))) {
            raw = raw.substring(1, raw.length() - 1).trim();
        }
        if (raw.isEmpty()) return null;
        String norm = raw.toLowerCase(Locale.ROOT);
        if ("gbk".equals(norm) || "gb2312".equals(norm) || "gb18030".equals(norm)) {
            try { return Charset.forName("GB18030"); } catch (Exception ignored) {}
        }
        try {
            return Charset.forName(raw);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** Allow public & private LAN (udpxy) & IPv6 addresses, while blocking loopback SSRF
     *  and falling back to trusted DoH whenever a router returns VPN Fake-IP (198.18/15)
     *  or system DNS fails to resolve a public hostname. */
    static Dns safeIptvDns() {
        return hostname -> {
            if (IptvParser.isBlockedLoopbackHost(hostname)) throw new UnknownHostException("禁止访问本机回环地址");
            List<InetAddress> all;
            try {
                all = systemDnsOverride != null
                    ? systemDnsOverride.apply(hostname)
                    : Dns.SYSTEM.lookup(hostname);
            } catch (UnknownHostException sysErr) {
                if (looksLikePublicDomain(hostname)) {
                    List<InetAddress> viaDoh = resolveFakeIpViaDoh(hostname);
                    if (!viaDoh.isEmpty()) return viaDoh;
                }
                throw sysErr;
            }
            if (all == null) all = Collections.emptyList();
            List<InetAddress> allowed = new ArrayList<>(all.size());
            boolean allFakeIp = !all.isEmpty();
            for (InetAddress addr : all) {
                if (addr == null || IptvParser.isBlockedLoopbackAddress(addr)) continue;
                allowed.add(addr);
                if (!IptvParser.isFakeIpAddress(addr)) allFakeIp = false;
            }
            if (allowed.isEmpty()) throw new UnknownHostException("目标地址被安全策略拦截");
            if (allFakeIp) {
                List<InetAddress> real = resolveFakeIpViaDoh(hostname);
                if (!real.isEmpty()) return real;
            }
            return allowed;
        };
    }

    private static boolean looksLikePublicDomain(String host) {
        if (host == null) return false;
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.isEmpty() || !h.contains(".") || h.contains(":") || h.matches("[0-9.]+")) return false;
        return !h.endsWith(".local") && !h.endsWith(".lan") && !h.endsWith(".home") && !h.endsWith(".internal");
    }

    private static List<InetAddress> resolveFakeIpViaDoh(String hostname) {
        try {
            List<InetAddress> raw;
            Function<String, List<InetAddress>> override = dohFallbackOverride;
            if (override != null) {
                raw = override.apply(hostname);
            } else {
                InetAddress[] resolved = NetworkGuard.resolvePublicViaDoh(hostname, System.nanoTime() + 5_000_000_000L);
                raw = resolved == null ? Collections.emptyList() : Arrays.asList(resolved);
            }
            if (raw == null || raw.isEmpty()) return Collections.emptyList();
            List<InetAddress> clean = new ArrayList<>(raw.size());
            for (InetAddress addr : raw) {
                if (addr != null && !IptvParser.isBlockedLoopbackAddress(addr) && !IptvParser.isFakeIpAddress(addr)) {
                    clean.add(addr);
                }
            }
            return clean;
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
    }

    private static String normalizeSubName(String raw, String fallback) {
        String clean = raw == null ? "" : raw.replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
        if (clean.length() > 40) clean = clean.substring(0, 40);
        return clean.isEmpty() ? fallback : clean;
    }

    private static String defaultNameFromUri(URI uri) {
        String path = uri.getPath();
        if (path != null && !path.isEmpty()) {
            int slash = path.lastIndexOf('/');
            String file = slash >= 0 ? path.substring(slash + 1) : path;
            file = file.replaceAll("(?i)\\.(m3u8?|txt)$", "").trim();
            if (!file.isEmpty() && file.length() <= 32) return file;
        }
        String host = uri.getHost();
        return host == null || host.isEmpty() ? "直播订阅" : host;
    }

    static String normalizeFavKey(String channelName) {
        if (channelName == null) return "";
        return channelName.trim().toLowerCase(Locale.ROOT);
    }
}
