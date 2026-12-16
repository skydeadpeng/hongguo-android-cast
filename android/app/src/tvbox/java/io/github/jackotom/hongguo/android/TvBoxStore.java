package io.github.jackotom.hongguo.android;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Process-scoped TVBox configuration, multi-repo, pan credentials, favorites, and watch-history store.
 *  Strictly isolated under filesDir/tvbox/ — never reads or writes Hongguo LibraryStore, AccountTokenVault,
 *  SourceHistoryStore, or cloud sync state. */
final class TvBoxStore {
    private static final int MAX_CONFIGS = 30;
    private static final int MAX_HISTORY = 80;
    private static final int MAX_FAVORITES = 300;

    private static volatile TvBoxStore instance;
    private final File rootDir;
    private final File indexFile;
    private final File panFile;
    private final File healthFile;
    private final File panDir;
    private final File jarDir;
    private final File jsCacheDir;
    private final Object lock = new Object();

    static TvBoxStore shared(Context context) {
        TvBoxStore existing = instance;
        if (existing != null) return existing;
        synchronized (TvBoxStore.class) {
            if (instance == null) {
                instance = new TvBoxStore(new File(context.getApplicationContext().getFilesDir(), "tvbox"));
            }
            return instance;
        }
    }

    TvBoxStore(File rootDir) {
        this.rootDir = rootDir;
        this.indexFile = new File(rootDir, "index.json");
        this.panFile = new File(rootDir, "pan.json");
        this.healthFile = new File(rootDir, "site_health.json");
        this.panDir = new File(rootDir, "pan");
        this.jarDir = new File(rootDir, "jars");
        this.jsCacheDir = new File(rootDir, "js");
    }

    File rootDir() { return rootDir; }
    File panDir() { panDir.mkdirs(); return panDir; }
    File jarDir() { jarDir.mkdirs(); return jarDir; }
    File jsCacheDir() { jsCacheDir.mkdirs(); return jsCacheDir; }

    boolean isAllowJar() {
        synchronized (lock) {
            return readIndexLocked().optBoolean("allowJar", false);
        }
    }

    JSONObject setAllowJar(boolean allow) throws JSONException {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            idx.put("allowJar", allow);
            writeIndexLocked(idx);
        }
        return getState();
    }

    String getConfigUserAgent() {
        synchronized (lock) {
            String ua = readIndexLocked().optString("configUa", TvBoxHttp.CONFIG_UA).trim();
            return ua.isEmpty() ? TvBoxHttp.CONFIG_UA : ua;
        }
    }

    JSONObject setConfigUserAgent(String ua) throws JSONException {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            idx.put("configUa", (ua == null || ua.trim().isEmpty()) ? TvBoxHttp.CONFIG_UA : ua.trim());
            writeIndexLocked(idx);
        }
        return getState();
    }

    String getDanmakuApi() {
        synchronized (lock) {
            return readIndexLocked().optString("danmakuApi", "").trim();
        }
    }

    JSONObject setDanmakuApi(String rawUrl) throws Exception {
        String clean = rawUrl == null ? "" : rawUrl.trim();
        if (!clean.isEmpty()) {
            String probe = clean.replace("{title}", "test").replace("{name}", "test").replace("{ep}", "1").replace("{url}", "https://example.com");
            if (TvBoxHttp.validateUri(probe, false) == null) {
                throw new IOException("弹幕接口格式无效，仅支持 http / https 地址（可使用 {title} 与 {ep} 占位符）");
            }
        }
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            idx.put("danmakuApi", clean);
            writeIndexLocked(idx);
        }
        return getState();
    }

    JSONObject getState() throws JSONException {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            String activeId = idx.optString("activeConfigId", "");
            JSONArray configs = idx.optJSONArray("configs");
            if (configs == null) configs = new JSONArray();
            JSONObject activeMeta = null;
            for (int i = 0; i < configs.length(); i++) {
                JSONObject c = configs.optJSONObject(i);
                if (c != null && activeId.equals(c.optString("id"))) { activeMeta = c; break; }
            }
            if (activeMeta == null && configs.length() > 0) {
                activeMeta = configs.optJSONObject(0);
                activeId = activeMeta == null ? "" : activeMeta.optString("id", "");
                idx.put("activeConfigId", activeId);
                writeIndexLocked(idx);
            }

            JSONObject activePayload = activeId.isEmpty() ? new JSONObject() : readConfigPayloadLocked(activeId);
            JSONArray sites = injectVirtualSitesLocked(idx, activePayload.optJSONArray("sites"));
            String activeSiteKey = idx.optString("activeSiteKey", "");
            boolean siteFound = false;
            for (int i = 0; i < sites.length(); i++) {
                JSONObject s = sites.optJSONObject(i);
                if (s != null && activeSiteKey.equals(s.optString("key"))) { siteFound = true; break; }
            }
            boolean allowJar = idx.optBoolean("allowJar", false);
            if (!siteFound && sites.length() > 0) {
                // Pick first playable site (prefer non-Jar when allowJar is false)
                activeSiteKey = pickDefaultSiteKey(sites, allowJar);
                idx.put("activeSiteKey", activeSiteKey);
                writeIndexLocked(idx);
            }

            JSONObject healthRoot = activeId.isEmpty() ? null : readConfigHealthLocked(activeId);
            JSONObject healthSites = healthRoot == null ? null : healthRoot.optJSONObject("sites");
            List<JSONObject> summaryList = new ArrayList<>();
            int okCount = 0;
            int deadCount = 0;
            int needJarCount = 0;
            for (int i = 0; i < sites.length(); i++) {
                JSONObject s = sites.optJSONObject(i);
                if (s == null) continue;
                String sKey = s.optString("key");
                JSONObject h = healthSites == null ? null : healthSites.optJSONObject(sKey);
                String hStatus = h == null ? "" : h.optString("status", "");
                int latencyMs = h == null ? -1 : h.optInt("latencyMs", -1);
                String hReason = h == null ? "" : h.optString("reason", "");
                if ("ok".equals(hStatus)) okCount++;
                else if ("dead".equals(hStatus)) deadCount++;
                else if ("need_jar".equals(hStatus)) needJarCount++;
                summaryList.add(new JSONObject()
                    .put("key", sKey)
                    .put("name", s.optString("name"))
                    .put("type", s.optInt("type", 3))
                    .put("api", s.optString("api"))
                    .put("engineKind", s.optString("engineKind", "other"))
                    .put("searchable", s.optInt("searchable", 1))
                    .put("quickSearch", s.optInt("quickSearch", 1))
                    .put("filterable", s.optInt("filterable", 1))
                    .put("changeable", s.optInt("changeable", 1))
                    .put("healthStatus", hStatus)
                    .put("latencyMs", latencyMs)
                    .put("healthReason", hReason));
            }
            if (healthSites != null && healthSites.length() > 0) {
                summaryList.sort((a, b) -> {
                    int ra = healthSortRank(a.optString("healthStatus", ""));
                    int rb = healthSortRank(b.optString("healthStatus", ""));
                    if (ra != rb) return Integer.compare(ra, rb);
                    if (ra == 0) {
                        int la = a.optInt("latencyMs", Integer.MAX_VALUE);
                        int lb = b.optInt("latencyMs", Integer.MAX_VALUE);
                        return Integer.compare(la < 0 ? Integer.MAX_VALUE : la, lb < 0 ? Integer.MAX_VALUE : lb);
                    }
                    return 0;
                });
            }
            JSONArray siteSummaries = new JSONArray();
            for (JSONObject item : summaryList) siteSummaries.put(item);

            JSONObject healthSummary = new JSONObject()
                .put("probed", healthSites != null && healthSites.length() > 0)
                .put("ok", okCount)
                .put("dead", deadCount)
                .put("needJar", needJarCount)
                .put("total", summaryList.size())
                .put("updatedAt", healthRoot == null ? 0L : healthRoot.optLong("updatedAt", 0L));

            JSONArray lives = activePayload.optJSONArray("lives");
            if (lives == null) lives = new JSONArray();
            JSONArray parses = activePayload.optJSONArray("parses");
            if (parses == null) parses = new JSONArray();

            return new JSONObject()
                .put("allowJar", idx.optBoolean("allowJar", false))
                .put("configUa", getConfigUserAgent())
                .put("danmakuApi", idx.optString("danmakuApi", ""))
                .put("configs", configs)
                .put("activeConfigId", activeId)
                .put("activeRepoUrl", activeMeta == null ? "" : activeMeta.optString("activeRepoUrl", ""))
                .put("activeRepoName", activeMeta == null ? "" : activeMeta.optString("activeRepoName", ""))
                .put("repos", activeMeta == null || activeMeta.optJSONArray("repos") == null ? new JSONArray() : activeMeta.optJSONArray("repos"))
                .put("activeSiteKey", activeSiteKey)
                .put("sites", siteSummaries)
                .put("siteHealthSummary", healthSummary)
                .put("lives", lives)
                .put("parses", parses)
                .put("activeParseName", idx.optString("activeParseName", ""))
                .put("spider", activePayload.optString("spider", ""))
                .put("favorites", wrapPosterField(idx.optJSONArray("favorites")))
                .put("history", wrapPosterField(idx.optJSONArray("history")))
                .put("pan", getPanMaskedSummaryLocked())
                .put("webdav", getWebDavSummaryLocked(idx))
                .put("presets", TvBoxPresets.listJson());
        }
    }

    JSONObject addPreset(String presetId) throws Exception {
        TvBoxPresets.Preset preset = TvBoxPresets.find(presetId);
        if (preset == null) throw new IOException("未找到该热门源预设");
        if (preset.builtin) {
            return upsertBuiltinConfig(preset.id, preset.name, TvBoxPresets.builtinMacCmsJson());
        }
        return addConfigUrl(preset.name, preset.url);
    }

    private JSONObject upsertBuiltinConfig(String presetId, String name, String jsonContent) throws Exception {
        TvBoxConfigLoader.LoadedConfig loaded = TvBoxConfigLoader.parseText(jsonContent, "");
        JSONObject payload = loaded.normalized;
        int siteCount = payload.optJSONArray("sites") == null ? 0 : payload.optJSONArray("sites").length();
        int liveCount = payload.optJSONArray("lives") == null ? 0 : payload.optJSONArray("lives").length();
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONArray configs = idx.optJSONArray("configs");
            if (configs == null) configs = new JSONArray();
            String id = "preset_" + presetId;
            JSONObject meta = new JSONObject()
                .put("id", id)
                .put("name", name)
                .put("kind", "builtin")
                .put("url", "")
                .put("presetId", presetId)
                .put("isMulti", false)
                .put("repos", new JSONArray())
                .put("activeRepoUrl", "")
                .put("activeRepoName", "")
                .put("siteCount", siteCount)
                .put("liveCount", liveCount)
                .put("updatedAt", System.currentTimeMillis());
            writeConfigPayloadLocked(id, payload);
            upsertConfigMetaLocked(idx, configs, meta);
            idx.put("activeConfigId", id);
            idx.put("activeSiteKey", pickDefaultSiteKey(payload.optJSONArray("sites"), idx.optBoolean("allowJar", false)));
            writeIndexLocked(idx);
        }
        return getState();
    }

    private static JSONArray wrapPosterField(JSONArray src) throws JSONException {
        JSONArray out = new JSONArray();
        if (src == null) return out;
        for (int i = 0; i < src.length(); i++) {
            JSONObject orig = src.optJSONObject(i);
            if (orig == null) continue;
            JSONObject copy = new JSONObject(orig.toString());
            String rawPic = copy.optString("vodPic", "").trim();
            if (!rawPic.isEmpty()) {
                copy.put("vodPicRaw", rawPic);
                copy.put("vodPic", TvBoxEngine.wrapPosterUrl(rawPic));
            }
            out.put(copy);
        }
        return out;
    }

    private static boolean hasUsableContent(JSONObject payload) {
        if (payload == null) return false;
        JSONArray s = payload.optJSONArray("sites");
        JSONArray l = payload.optJSONArray("lives");
        return (s != null && s.length() > 0) || (l != null && l.length() > 0);
    }

    private static String pickDefaultSiteKey(JSONArray sites, boolean allowJar) {
        if (sites == null || sites.length() == 0) return "";
        String firstPlayable = "";
        String firstJarOrOther = "";
        for (int i = 0; i < sites.length(); i++) {
            JSONObject s = sites.optJSONObject(i);
            if (s == null) continue;
            String api = s.optString("api", "");
            String name = s.optString("name", "");
            String kind = s.optString("engineKind", "other");
            if ("builtin".equals(kind) || "push_agent".equalsIgnoreCase(api) || "csp_LocalFile".equalsIgnoreCase(api)) continue;
            if (!allowJar && "jar".equals(kind)) {
                if (firstJarOrOther.isEmpty()) firstJarOrOther = s.optString("key", "");
                continue;
            }
            if (!"other".equals(kind)) {
                if (firstPlayable.isEmpty()) firstPlayable = s.optString("key", "");
                if (!looksUtilityOrBannerSite(s.optString("key", ""), name, api)) {
                    return s.optString("key", "");
                }
            } else if (firstJarOrOther.isEmpty()) {
                firstJarOrOther = s.optString("key", "");
            }
        }
        if (!firstPlayable.isEmpty()) return firstPlayable;
        if (!firstJarOrOther.isEmpty()) return firstJarOrOther;
        JSONObject first = sites.optJSONObject(0);
        return first == null ? "" : first.optString("key", "");
    }

    static boolean looksUtilityOrBannerSite(String name, String api) {
        return looksUtilityOrBannerSite("", name, api);
    }

    static boolean looksUtilityOrBannerSite(String key, String name, String api) {
        if (TvBoxWebDavSite.SITE_KEY.equals(key)) return false;
        String a = api == null ? "" : api.toLowerCase(java.util.Locale.ROOT);
        if (a.contains("config") || a.contains("mypan") || a.contains("mydrive") || a.contains("local")
                || a.contains("push") || a.contains("notice")) {
            return true;
        }
        String k = key == null ? "" : key;
        if (k.contains("切源") || k.contains("公告") || k.contains("说明") || k.contains("配置")) {
            return true;
        }
        String n = name == null ? "" : name;
        return n.contains("更新日期") || n.contains("免费分享") || n.contains("配置") || n.contains("设置中心")
            || n.contains("我的网盘") || n.contains("我的云盘") || n.contains("文件浏览") || n.contains("使用说明")
            || n.contains("公告") || n.contains("点我切源") || n.contains("切源") || n.contains("修复")
            || n.contains("扫码");
    }

    JSONObject getActiveConfigPayload() {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            String activeId = idx.optString("activeConfigId", "");
            JSONObject base = activeId.isEmpty() ? new JSONObject() : readConfigPayloadLocked(activeId);
            if (!isWebDavMediaMountedLocked(idx)) return base;
            try {
                JSONObject copy = new JSONObject(base.toString());
                copy.put("sites", injectVirtualSitesLocked(idx, base.optJSONArray("sites")));
                return copy;
            } catch (JSONException ignored) {
                return base;
            }
        }
    }

    private static JSONArray injectVirtualSitesLocked(JSONObject idx, JSONArray rawSites) throws JSONException {
        JSONArray out = new JSONArray();
        boolean hasWebDav = false;
        if (rawSites != null) {
            for (int i = 0; i < rawSites.length(); i++) {
                JSONObject s = rawSites.optJSONObject(i);
                if (s == null) continue;
                if (TvBoxWebDavSite.SITE_KEY.equals(s.optString("key"))) hasWebDav = true;
                out.put(s);
            }
        }
        if (!hasWebDav && isWebDavMediaMountedLocked(idx)) {
            out.put(TvBoxWebDavSite.buildSiteDescriptor());
        }
        return out;
    }

    private static boolean isWebDavMediaMountedLocked(JSONObject idx) {
        JSONObject wd = idx == null ? null : idx.optJSONObject("webdav");
        if (wd == null || !wd.optBoolean("mountMedia", true)) return false;
        String mediaUrl = wd.optString("mediaUrl", "").trim();
        String backupUrl = wd.optString("url", "").trim();
        return !mediaUrl.isEmpty() || !backupUrl.isEmpty();
    }

    JSONObject findSite(String siteKey) {
        JSONObject payload = getActiveConfigPayload();
        JSONArray sites = payload.optJSONArray("sites");
        if (sites == null) return null;
        for (int i = 0; i < sites.length(); i++) {
            JSONObject s = sites.optJSONObject(i);
            if (s != null && siteKey != null && siteKey.equals(s.optString("key"))) return s;
        }
        return null;
    }

    private static final class MultiRepoResolution {
        final JSONArray repos;
        final String activeRepoUrl;
        final String activeRepoName;
        final JSONObject payload;

        MultiRepoResolution(JSONArray repos, String activeRepoUrl, String activeRepoName, JSONObject payload) {
            this.repos = repos;
            this.activeRepoUrl = activeRepoUrl;
            this.activeRepoName = activeRepoName;
            this.payload = payload;
        }
    }

    private static MultiRepoResolution resolveFirstWorkingMultiRepo(JSONArray initialRepos, String ua) throws Exception {
        if (initialRepos == null || initialRepos.length() == 0) {
            throw new IOException("多仓配置内未找到有效子仓");
        }
        Exception lastSubErr = null;
        int probeLimit = Math.min(8, initialRepos.length());
        int probed = 0;
        for (int i = 0; i < initialRepos.length() && probed < probeLimit; i++) {
            JSONObject cand = initialRepos.optJSONObject(i);
            if (cand == null) continue;
            String candUrl = cand.optString("url", "").trim();
            String candName = cand.optString("name", "默认子仓");
            if (candUrl.isEmpty()) continue;
            String lowerUrl = candUrl.toLowerCase(java.util.Locale.ROOT);
            if (lowerUrl.endsWith(".m3u") || lowerUrl.endsWith(".m3u8") || lowerUrl.endsWith(".txt")) continue;
            probed++;
            try {
                TvBoxConfigLoader.LoadedConfig sub = TvBoxConfigLoader.loadFromUrl(candUrl, ua);
                if (sub.isMulti && sub.repos.length() > 0) {
                    JSONArray innerRepos = sub.repos;
                    for (int j = 0; j < Math.min(4, innerRepos.length()); j++) {
                        JSONObject inner = innerRepos.optJSONObject(j);
                        if (inner == null) continue;
                        String innerUrl = inner.optString("url", "").trim();
                        if (innerUrl.isEmpty()) continue;
                        try {
                            TvBoxConfigLoader.LoadedConfig leaf = TvBoxConfigLoader.loadFromUrl(innerUrl, ua);
                            if (hasUsableContent(leaf.normalized)) {
                                return new MultiRepoResolution(innerRepos, innerUrl, inner.optString("name", candName), leaf.normalized);
                            }
                        } catch (Exception e2) {
                            lastSubErr = e2;
                        }
                    }
                } else if (hasUsableContent(sub.normalized)) {
                    return new MultiRepoResolution(initialRepos, candUrl, candName, sub.normalized);
                }
            } catch (Exception e) {
                lastSubErr = e;
            }
        }
        throw lastSubErr != null ? lastSubErr : new IOException("多仓前 " + probeLimit + " 条子仓均暂时不可用，请换其他仓库或稍后重试");
    }

    JSONObject addConfigUrl(String rawName, String rawUrl) throws Exception {
        String ua = getConfigUserAgent();
        TvBoxConfigLoader.LoadedConfig loaded = TvBoxConfigLoader.loadFromUrl(rawUrl, ua);
        JSONObject singlePayload;
        JSONArray repos = new JSONArray();
        String activeRepoUrl = "";
        String activeRepoName = "";
        boolean isMulti = loaded.isMulti;

        if (isMulti) {
            MultiRepoResolution resolved = resolveFirstWorkingMultiRepo(loaded.repos, ua);
            repos = resolved.repos;
            activeRepoUrl = resolved.activeRepoUrl;
            activeRepoName = resolved.activeRepoName;
            singlePayload = resolved.payload;
        } else {
            singlePayload = loaded.normalized;
        }

        int siteCount = singlePayload.optJSONArray("sites") == null ? 0 : singlePayload.optJSONArray("sites").length();
        int liveCount = singlePayload.optJSONArray("lives") == null ? 0 : singlePayload.optJSONArray("lives").length();
        if (siteCount == 0 && liveCount == 0) {
            throw new IOException("配置已解析，但未包含任何点播站点（sites）或直播源（lives）");
        }

        String name = normalizeName(rawName, defaultNameFromUrl(rawUrl));
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONArray configs = idx.optJSONArray("configs");
            if (configs == null) configs = new JSONArray();
            // Deduplicate by URL
            String existingId = "";
            for (int i = 0; i < configs.length(); i++) {
                JSONObject c = configs.optJSONObject(i);
                if (c != null && rawUrl.trim().equals(c.optString("url"))) {
                    existingId = c.optString("id", "");
                    break;
                }
            }
            String id = existingId.isEmpty() ? ("cfg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12)) : existingId;
            if (existingId.isEmpty() && configs.length() >= MAX_CONFIGS) {
                throw new IOException("最多保存 " + MAX_CONFIGS + " 个 TVBox 配置源，请先删除旧配置");
            }

            JSONObject meta = new JSONObject()
                .put("id", id)
                .put("name", name)
                .put("kind", "url")
                .put("url", rawUrl.trim())
                .put("isMulti", isMulti)
                .put("repos", repos)
                .put("activeRepoUrl", activeRepoUrl)
                .put("activeRepoName", activeRepoName)
                .put("siteCount", siteCount)
                .put("liveCount", liveCount)
                .put("updatedAt", System.currentTimeMillis());

            writeConfigPayloadLocked(id, singlePayload);
            upsertConfigMetaLocked(idx, configs, meta);
            idx.put("activeConfigId", id);
            idx.put("activeSiteKey", pickDefaultSiteKey(singlePayload.optJSONArray("sites"), idx.optBoolean("allowJar", false)));
            writeIndexLocked(idx);
        }
        return getState();
    }

    JSONObject addConfigText(String rawName, String content, String kind) throws Exception {
        TvBoxConfigLoader.LoadedConfig loaded = TvBoxConfigLoader.parseText(content, "");
        if (loaded.isMulti) {
            MultiRepoResolution resolved = resolveFirstWorkingMultiRepo(loaded.repos, getConfigUserAgent());
            return saveLocalConfig(rawName, kind, true, resolved.repos, resolved.activeRepoUrl, resolved.activeRepoName, resolved.payload);
        }
        return saveLocalConfig(rawName, kind, false, new JSONArray(), "", "", loaded.normalized);
    }

    private JSONObject saveLocalConfig(String rawName, String kind, boolean isMulti, JSONArray repos,
                                       String activeRepoUrl, String activeRepoName, JSONObject payload) throws Exception {
        int siteCount = payload.optJSONArray("sites") == null ? 0 : payload.optJSONArray("sites").length();
        int liveCount = payload.optJSONArray("lives") == null ? 0 : payload.optJSONArray("lives").length();
        if (siteCount == 0 && liveCount == 0) {
            throw new IOException("配置中未包含任何点播站点（sites）或直播源（lives）");
        }
        String cleanKind = "file".equals(kind) ? "file" : "text";
        String name = normalizeName(rawName, "file".equals(cleanKind) ? "本地 TVBox 配置" : "自定义 TVBox 配置");
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONArray configs = idx.optJSONArray("configs");
            if (configs == null) configs = new JSONArray();
            if (configs.length() >= MAX_CONFIGS) throw new IOException("最多保存 " + MAX_CONFIGS + " 个 TVBox 配置源");
            String id = "cfg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            JSONObject meta = new JSONObject()
                .put("id", id)
                .put("name", name)
                .put("kind", cleanKind)
                .put("url", "")
                .put("isMulti", isMulti)
                .put("repos", repos)
                .put("activeRepoUrl", activeRepoUrl)
                .put("activeRepoName", activeRepoName)
                .put("siteCount", siteCount)
                .put("liveCount", liveCount)
                .put("updatedAt", System.currentTimeMillis());
            writeConfigPayloadLocked(id, payload);
            upsertConfigMetaLocked(idx, configs, meta);
            idx.put("activeConfigId", id);
            idx.put("activeSiteKey", pickDefaultSiteKey(payload.optJSONArray("sites"), idx.optBoolean("allowJar", false)));
            writeIndexLocked(idx);
        }
        return getState();
    }

    JSONObject switchRepo(String configId, String repoUrl) throws Exception {
        String ua = getConfigUserAgent();
        String targetConfigId;
        String targetRepoName = "";
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            targetConfigId = (configId == null || configId.isEmpty()) ? idx.optString("activeConfigId", "") : configId;
            JSONObject meta = findConfigMetaLocked(idx, targetConfigId);
            if (meta == null) throw new IOException("未找到该配置源");
            JSONArray repos = meta.optJSONArray("repos");
            if (repos != null) {
                for (int i = 0; i < repos.length(); i++) {
                    JSONObject r = repos.optJSONObject(i);
                    if (r != null && repoUrl.equals(r.optString("url"))) {
                        targetRepoName = r.optString("name", "");
                        break;
                    }
                }
            }
        }
        TvBoxConfigLoader.LoadedConfig loaded = TvBoxConfigLoader.loadFromUrl(repoUrl, ua);
        JSONObject payload = loaded.normalized;
        JSONArray expandedRepos = null;
        if (loaded.isMulti && loaded.repos.length() > 0) {
            expandedRepos = loaded.repos;
            JSONObject inner = expandedRepos.optJSONObject(0);
            repoUrl = inner.optString("url", "");
            targetRepoName = inner.optString("name", targetRepoName);
            payload = TvBoxConfigLoader.loadFromUrl(repoUrl, ua).normalized;
        }
        int siteCount = payload.optJSONArray("sites") == null ? 0 : payload.optJSONArray("sites").length();
        int liveCount = payload.optJSONArray("lives") == null ? 0 : payload.optJSONArray("lives").length();
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONObject meta = findConfigMetaLocked(idx, targetConfigId);
            if (meta == null) throw new IOException("配置源已被删除");
            writeConfigPayloadLocked(targetConfigId, payload);
            clearConfigHealthLocked(targetConfigId);
            meta.put("activeRepoUrl", repoUrl);
            meta.put("activeRepoName", targetRepoName);
            if (expandedRepos != null) meta.put("repos", expandedRepos);
            meta.put("siteCount", siteCount);
            meta.put("liveCount", liveCount);
            meta.put("updatedAt", System.currentTimeMillis());
            idx.put("activeConfigId", targetConfigId);
            idx.put("activeSiteKey", pickDefaultSiteKey(payload.optJSONArray("sites"), idx.optBoolean("allowJar", false)));
            writeIndexLocked(idx);
        }
        return getState();
    }

    JSONObject refreshConfig(String configId) throws Exception {
        String url;
        String activeRepoUrl;
        boolean isMulti;
        String name;
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            String id = (configId == null || configId.isEmpty()) ? idx.optString("activeConfigId", "") : configId;
            JSONObject meta = findConfigMetaLocked(idx, id);
            if (meta == null) throw new IOException("未找到该配置源");
            url = meta.optString("url", "");
            activeRepoUrl = meta.optString("activeRepoUrl", "");
            isMulti = meta.optBoolean("isMulti", false);
            name = meta.optString("name", "");
            if (url.isEmpty() && activeRepoUrl.isEmpty()) throw new IOException("仅 URL 配置支持在线刷新");
        }
        if (isMulti && !activeRepoUrl.isEmpty()) {
            return switchRepo(configId, activeRepoUrl);
        }
        return addConfigUrl(name, url);
    }

    JSONObject selectConfig(String configId) throws Exception {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONObject meta = findConfigMetaLocked(idx, configId);
            if (meta == null) throw new IOException("未找到该配置源");
            idx.put("activeConfigId", configId);
            JSONObject payload = readConfigPayloadLocked(configId);
            idx.put("activeSiteKey", pickDefaultSiteKey(payload.optJSONArray("sites"), idx.optBoolean("allowJar", false)));
            writeIndexLocked(idx);
        }
        return getState();
    }

    JSONObject removeConfig(String configId) throws Exception {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONArray configs = idx.optJSONArray("configs");
            JSONArray next = new JSONArray();
            boolean removed = false;
            if (configs != null) {
                for (int i = 0; i < configs.length(); i++) {
                    JSONObject c = configs.optJSONObject(i);
                    if (c == null) continue;
                    if (configId != null && configId.equals(c.optString("id"))) {
                        removed = true;
                        continue;
                    }
                    next.put(c);
                }
            }
            if (!removed) throw new IOException("未找到该配置源");
            idx.put("configs", next);
            File f = configPayloadFile(configId);
            if (f.exists()) f.delete();
            clearConfigHealthLocked(configId);
            if (configId.equals(idx.optString("activeConfigId"))) {
                String nextId = next.length() > 0 ? next.getJSONObject(0).optString("id", "") : "";
                idx.put("activeConfigId", nextId);
                idx.put("activeSiteKey", "");
            }
            writeIndexLocked(idx);
        }
        return getState();
    }

    JSONObject selectSite(String siteKey) throws JSONException {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            idx.put("activeSiteKey", siteKey == null ? "" : siteKey);
            writeIndexLocked(idx);
        }
        return getState();
    }

    JSONObject selectParse(String parseName) throws JSONException {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            idx.put("activeParseName", parseName == null ? "" : parseName);
            writeIndexLocked(idx);
        }
        return getState();
    }

    /** Sync active TVBox config's "lives" array into Hongguo's existing IptvStore. */
    JSONObject syncLivesToIptv(Context context) throws Exception {
        JSONObject payload = getActiveConfigPayload();
        JSONArray lives = payload.optJSONArray("lives");
        if (lives == null || lives.length() == 0) {
            throw new IOException("当前 TVBox 配置不包含直播源（lives）");
        }
        IptvStore iptv = IptvStore.shared(context);
        int imported = 0;
        List<String> errors = new ArrayList<>();
        for (int i = 0; i < lives.length(); i++) {
            JSONObject lv = lives.optJSONObject(i);
            if (lv == null) continue;
            String name = "TVBox · " + lv.optString("name", "直播 " + (i + 1));
            int type = lv.optInt("type", 0);
            if (type == 99) continue;
            String url = lv.optString("url", "").trim();
            if (url.startsWith("http://") || url.startsWith("https://")) {
                try {
                    iptv.addUrl(name, url);
                    imported++;
                } catch (Exception e) {
                    errors.add(lv.optString("name", "") + ": " + e.getMessage());
                }
            }
        }
        String legacyTxt = TvBoxConfigLoader.legacyLivesToTxt(lives);
        if (!legacyTxt.trim().isEmpty()) {
            try {
                iptv.addText("TVBox · 内嵌直播", legacyTxt, "text");
                imported++;
            } catch (Exception e) {
                errors.add("内嵌直播: " + e.getMessage());
            }
        }
        if (imported == 0) {
            throw new IOException(errors.isEmpty() ? "未发现可导入的标准 http/https 直播订阅" : String.join("；", errors));
        }
        return new JSONObject()
            .put("imported", imported)
            .put("failed", errors.size())
            .put("message", "已同步 " + imported + " 个直播源到「直播」页" + (errors.isEmpty() ? "" : "（" + errors.size() + " 个不可用已跳过）"));
    }

    // ---- Watch history & Favorites (strictly isolated under filesDir/tvbox/) ----

    JSONObject recordHistory(JSONObject entry) throws JSONException {
        if (entry == null) return getState();
        String siteKey = entry.optString("siteKey", "").trim();
        String vodId = entry.optString("vodId", "").trim();
        if (siteKey.isEmpty() || vodId.isEmpty()) return getState();
        String id = siteKey + "::" + vodId;
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONArray list = idx.optJSONArray("history");
            if (list == null) list = new JSONArray();
            JSONArray next = new JSONArray();
            JSONObject item = new JSONObject();
            item.put("id", id);
            item.put("siteKey", siteKey);
            item.put("siteName", entry.optString("siteName", siteKey));
            item.put("vodId", vodId);
            item.put("vodName", entry.optString("vodName", ""));
            item.put("vodPic", entry.optString("vodPic", ""));
            item.put("flag", entry.optString("flag", ""));
            item.put("epName", entry.optString("epName", ""));
            item.put("epIndex", Math.max(0, entry.optInt("epIndex", 0)));
            item.put("positionMs", Math.max(0L, entry.optLong("positionMs", 0L)));
            item.put("durationMs", Math.max(0L, entry.optLong("durationMs", 0L)));
            item.put("introSkipMs", Math.max(0L, entry.optLong("introSkipMs", 0L)));
            item.put("outroSkipMs", Math.max(0L, entry.optLong("outroSkipMs", 0L)));
            item.put("updatedAt", System.currentTimeMillis());
            next.put(item);
            for (int i = 0; i < list.length() && next.length() < MAX_HISTORY; i++) {
                JSONObject prev = list.optJSONObject(i);
                if (prev != null && !id.equals(prev.optString("id"))) next.put(prev);
            }
            idx.put("history", next);
            writeIndexLocked(idx);
        }
        return getState();
    }

    JSONObject getHistoryItem(String siteKey, String vodId) {
        if (siteKey == null || vodId == null) return null;
        String id = siteKey + "::" + vodId;
        synchronized (lock) {
            JSONArray list = readIndexLocked().optJSONArray("history");
            if (list == null) return null;
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item != null && id.equals(item.optString("id"))) return item;
            }
            return null;
        }
    }

    JSONObject removeHistory(String id) throws JSONException {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONArray list = idx.optJSONArray("history");
            JSONArray next = new JSONArray();
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject item = list.optJSONObject(i);
                    if (item != null && (id == null || !id.equals(item.optString("id")))) next.put(item);
                }
            }
            idx.put("history", next);
            writeIndexLocked(idx);
        }
        return getState();
    }

    JSONObject clearHistory() throws JSONException {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            idx.put("history", new JSONArray());
            writeIndexLocked(idx);
        }
        return getState();
    }

    /** Export non-secret TVBox URL configs, favorites, watch history, and UA (never exports pan cookies/tokens). */
    JSONObject exportBackup() throws JSONException {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONArray configs = idx.optJSONArray("configs");
            JSONArray outConfigs = new JSONArray();
            if (configs != null) {
                for (int i = 0; i < configs.length(); i++) {
                    JSONObject c = configs.optJSONObject(i);
                    if (c == null) continue;
                    String url = c.optString("url", "").trim();
                    if (!url.isEmpty() && ("url".equals(c.optString("kind", "")) || url.startsWith("http://") || url.startsWith("https://"))) {
                        outConfigs.put(new JSONObject()
                            .put("name", c.optString("name", ""))
                            .put("url", url));
                    }
                }
            }
            JSONObject out = new JSONObject();
            out.put("configs", outConfigs);
            JSONArray favs = idx.optJSONArray("favorites");
            out.put("favorites", favs != null ? new JSONArray(favs.toString()) : new JSONArray());
            JSONArray hist = idx.optJSONArray("history");
            out.put("history", hist != null ? new JSONArray(hist.toString()) : new JSONArray());
            out.put("configUa", idx.optString("configUa", TvBoxHttp.CONFIG_UA));
            out.put("danmakuApi", idx.optString("danmakuApi", ""));
            return out;
        }
    }

    /** Restore non-secret TVBox favorites, watch history, UA, and URL configs (never enables allowJar automatically). */
    String importBackup(JSONObject data) throws JSONException {
        if (data == null) return "";
        int restoredFavs = 0;
        int restoredHist = 0;
        int restoredConfigs = 0;
        List<String[]> pendingConfigs = new ArrayList<>();
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            String ua = data.optString("configUa", "").trim();
            if (!ua.isEmpty() && ua.length() <= 200 && !ua.contains("\r") && !ua.contains("\n")) {
                idx.put("configUa", ua);
            }
            String dmApi = data.optString("danmakuApi", "").trim();
            if (!dmApi.isEmpty() && dmApi.length() <= 512) {
                String probe = dmApi.replace("{title}", "t").replace("{name}", "t").replace("{ep}", "1").replace("{url}", "https://example.com");
                if (TvBoxHttp.validateUri(probe, false) != null) idx.put("danmakuApi", dmApi);
            }
            JSONArray inFavs = data.optJSONArray("favorites");
            if (inFavs != null && inFavs.length() > 0) {
                Map<String, JSONObject> favMap = new LinkedHashMap<>();
                JSONArray cur = idx.optJSONArray("favorites");
                if (cur != null) {
                    for (int i = 0; i < cur.length(); i++) {
                        JSONObject f = cur.optJSONObject(i);
                        String fid = f == null ? "" : f.optString("id", "").trim();
                        if (!fid.isEmpty() && !favMap.containsKey(fid)) {
                            favMap.put(fid, f);
                        }
                    }
                }
                for (int i = 0; i < inFavs.length() && i < MAX_FAVORITES * 2; i++) {
                    JSONObject f = inFavs.optJSONObject(i);
                    String fid = f == null ? "" : f.optString("id", "").trim();
                    if (fid.isEmpty()) continue;
                    JSONObject prev = favMap.get(fid);
                    if (prev == null) {
                        favMap.put(fid, f);
                        restoredFavs++;
                    } else if (f.optLong("addedAt", 0L) > prev.optLong("addedAt", 0L)) {
                        favMap.put(fid, f);
                        restoredFavs++;
                    }
                }
                List<JSONObject> sortedFavs = new ArrayList<>(favMap.values());
                sortedFavs.sort((a, b) -> Long.compare(b.optLong("addedAt", 0L), a.optLong("addedAt", 0L)));
                JSONArray merged = new JSONArray();
                for (int i = 0; i < sortedFavs.size() && merged.length() < MAX_FAVORITES; i++) {
                    merged.put(sortedFavs.get(i));
                }
                idx.put("favorites", merged);
            }
            JSONArray inHist = data.optJSONArray("history");
            if (inHist != null && inHist.length() > 0) {
                Map<String, JSONObject> histMap = new LinkedHashMap<>();
                JSONArray cur = idx.optJSONArray("history");
                if (cur != null) {
                    for (int i = 0; i < cur.length(); i++) {
                        JSONObject h = cur.optJSONObject(i);
                        String hid = h == null ? "" : h.optString("id", "").trim();
                        if (!hid.isEmpty() && !histMap.containsKey(hid)) {
                            histMap.put(hid, h);
                        }
                    }
                }
                for (int i = 0; i < inHist.length() && i < MAX_HISTORY * 2; i++) {
                    JSONObject h = inHist.optJSONObject(i);
                    String hid = h == null ? "" : h.optString("id", "").trim();
                    if (hid.isEmpty()) continue;
                    JSONObject prev = histMap.get(hid);
                    if (prev == null) {
                        histMap.put(hid, h);
                        restoredHist++;
                    } else if (h.optLong("updatedAt", 0L) > prev.optLong("updatedAt", 0L)) {
                        histMap.put(hid, h);
                        restoredHist++;
                    }
                }
                List<JSONObject> sortedHist = new ArrayList<>(histMap.values());
                sortedHist.sort((a, b) -> Long.compare(b.optLong("updatedAt", 0L), a.optLong("updatedAt", 0L)));
                JSONArray merged = new JSONArray();
                for (int i = 0; i < sortedHist.size() && merged.length() < MAX_HISTORY; i++) {
                    merged.put(sortedHist.get(i));
                }
                idx.put("history", merged);
            }
            Set<String> existingUrls = new LinkedHashSet<>();
            JSONArray curCfgs = idx.optJSONArray("configs");
            if (curCfgs != null) {
                for (int i = 0; i < curCfgs.length(); i++) {
                    JSONObject c = curCfgs.optJSONObject(i);
                    if (c != null && !c.optString("url", "").isEmpty()) existingUrls.add(c.optString("url").trim());
                }
            }
            JSONArray inCfgs = data.optJSONArray("configs");
            if (inCfgs != null) {
                for (int i = 0; i < inCfgs.length() && pendingConfigs.size() < MAX_CONFIGS; i++) {
                    JSONObject c = inCfgs.optJSONObject(i);
                    if (c == null) continue;
                    String u = c.optString("url", "").trim();
                    if (!u.isEmpty() && !existingUrls.contains(u)) {
                        pendingConfigs.add(new String[]{c.optString("name", ""), u});
                        existingUrls.add(u);
                    }
                }
            }
            writeIndexLocked(idx);
        }
        for (String[] pair : pendingConfigs) {
            try {
                addConfigUrl(pair[0], pair[1]);
                restoredConfigs++;
            } catch (Exception ignored) {}
        }
        if (restoredConfigs == 0 && restoredFavs == 0 && restoredHist == 0) return "";
        return "TVBox +" + restoredConfigs + "仓/+" + restoredFavs + "收藏/+" + restoredHist + "历史";
    }

    JSONObject toggleFavorite(JSONObject entry) throws JSONException {
        if (entry == null) return getState();
        String siteKey = entry.optString("siteKey", "").trim();
        String vodId = entry.optString("vodId", "").trim();
        if (siteKey.isEmpty() || vodId.isEmpty()) return getState();
        String id = siteKey + "::" + vodId;
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONArray list = idx.optJSONArray("favorites");
            if (list == null) list = new JSONArray();
            JSONArray next = new JSONArray();
            boolean existed = false;
            for (int i = 0; i < list.length(); i++) {
                JSONObject prev = list.optJSONObject(i);
                if (prev == null) continue;
                if (id.equals(prev.optString("id"))) { existed = true; continue; }
                next.put(prev);
            }
            if (!existed) {
                JSONObject item = new JSONObject()
                    .put("id", id)
                    .put("siteKey", siteKey)
                    .put("siteName", entry.optString("siteName", siteKey))
                    .put("vodId", vodId)
                    .put("vodName", entry.optString("vodName", ""))
                    .put("vodPic", entry.optString("vodPic", ""))
                    .put("vodRemarks", entry.optString("vodRemarks", ""))
                    .put("addedAt", System.currentTimeMillis());
                JSONArray prepended = new JSONArray().put(item);
                for (int i = 0; i < next.length() && prepended.length() < MAX_FAVORITES; i++) {
                    prepended.put(next.get(i));
                }
                next = prepended;
            }
            idx.put("favorites", next);
            writeIndexLocked(idx);
        }
        return getState();
    }

    // ---- Cloud-drive (Pan) Credentials (Keystore AES-256-GCM sealed at rest) ----

    Map<String, String> getPanCredentials() {
        synchronized (lock) {
            return readPanDecryptedLocked();
        }
    }

    String getPanCredential(String provider) {
        if (provider == null || provider.isEmpty()) return "";
        synchronized (lock) {
            String val = readPanDecryptedLocked().get(provider);
            return val == null ? "" : val;
        }
    }

    JSONObject savePanCredentials(JSONObject updates) throws JSONException {
        if (updates == null) return getState();
        synchronized (lock) {
            JSONObject rawPan = readPanLocked();
            String[] allowed = {"quark", "uc", "ali", "baidu", "pan115", "pikpak", "tianyi", "yidong"};
            for (String key : allowed) {
                if (!updates.has(key)) continue;
                String val = updates.optString(key, "").trim();
                if (val.isEmpty()) {
                    rawPan.remove(key);
                } else {
                    rawPan.put(key, sealPanValue(key, val));
                }
            }
            writeJsonFile(panFile, rawPan);
            wipeLegacyPlaintextPanFilesLocked();
        }
        return getState();
    }

    private String sealPanValue(String key, String plaintext) {
        try {
            return TvBoxPanVault.seal(plaintext, "pan:" + key);
        } catch (Exception err) {
            throw new IllegalStateException("网盘凭证加密失败：" + err.getMessage(), err);
        }
    }

    private Map<String, String> readPanDecryptedLocked() {
        JSONObject rawPan = readPanLocked();
        Map<String, String> out = new LinkedHashMap<>();
        boolean migrated = false;
        Iterator<String> keys = rawPan.keys();
        List<String> keyList = new ArrayList<>();
        while (keys.hasNext()) keyList.add(keys.next());
        for (String k : keyList) {
            if ("__webdav_pass__".equals(k)) continue;
            String stored = rawPan.optString(k, "").trim();
            if (stored.isEmpty()) continue;
            if (TvBoxPanVault.isSealed(stored)) {
                try {
                    String plain = TvBoxPanVault.open(stored, "pan:" + k).trim();
                    if (!plain.isEmpty()) out.put(k, plain);
                } catch (Exception ignored) {
                    // Keystore rotated or restored across devices: skip corrupted ciphertext cleanly
                }
            } else {
                // Auto-migrate legacy plaintext entry to Keystore AES-GCM
                out.put(k, stored);
                try {
                    rawPan.put(k, TvBoxPanVault.seal(stored, "pan:" + k));
                    migrated = true;
                } catch (Exception ignored) {}
            }
        }
        if (migrated) {
            writeJsonFile(panFile, rawPan);
        }
        wipeLegacyPlaintextPanFilesLocked();
        return out;
    }

    /** Remove any legacy plaintext pan/*.txt files; Jar spiders read pan tokens in-memory via TvBoxProxyServer /file/. */
    private void wipeLegacyPlaintextPanFilesLocked() {
        if (!panDir.isDirectory()) return;
        File[] files = panDir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isFile() && f.getName().endsWith(".txt")) {
                f.delete();
            }
        }
    }

    private JSONObject getPanMaskedSummaryLocked() throws JSONException {
        Map<String, String> pan = readPanDecryptedLocked();
        JSONObject summary = new JSONObject();
        String[] providers = {"quark", "uc", "ali", "baidu", "pan115", "pikpak", "tianyi", "yidong"};
        for (String p : providers) {
            String v = pan.getOrDefault(p, "");
            summary.put(p, new JSONObject()
                .put("configured", !v.isEmpty())
                .put("preview", maskSecret(v)));
        }
        return summary;
    }

    // ---- WebDAV Cross-Device Backup Config (password sealed in Keystore, never exported) ----

    JSONObject saveWebDavConfig(String rawUrl, String rawUser, String rawPass, boolean clearPassword) throws Exception {
        return saveWebDavConfig(rawUrl, rawUser, rawPass, clearPassword, null);
    }

    JSONObject saveWebDavConfig(String rawUrl, String rawUser, String rawPass, boolean clearPassword, Boolean autoSync) throws Exception {
        return saveWebDavConfig(rawUrl, rawUser, rawPass, clearPassword, autoSync, false);
    }

    JSONObject saveWebDavConfig(String rawUrl, String rawUser, String rawPass, boolean clearPassword, Boolean autoSync,
                                boolean allowLoopbackForTest) throws Exception {
        return saveWebDavConfig(rawUrl, rawUser, rawPass, clearPassword, autoSync, null, null, allowLoopbackForTest);
    }

    JSONObject saveWebDavConfig(String rawUrl, String rawUser, String rawPass, boolean clearPassword, Boolean autoSync,
                                String rawMediaUrl, Boolean mountMedia, boolean allowLoopbackForTest) throws Exception {
        String cleanUrl = rawUrl == null ? "" : rawUrl.trim();
        if (!cleanUrl.isEmpty()) {
            WebDavSyncClient.resolveBackupUri(cleanUrl, allowLoopbackForTest);
        }
        String cleanMediaUrl = rawMediaUrl == null ? null : rawMediaUrl.trim();
        if (cleanMediaUrl != null && !cleanMediaUrl.isEmpty()) {
            TvBoxWebDavSite.resolveRootCollectionUri(cleanMediaUrl, allowLoopbackForTest);
        }
        String cleanUser = rawUser == null ? "" : rawUser.trim();
        String cleanPass = rawPass == null ? "" : rawPass;
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONObject wd = idx.optJSONObject("webdav");
            if (wd == null) wd = new JSONObject();
            wd.put("url", cleanUrl);
            wd.put("username", cleanUser);
            if (autoSync != null) wd.put("autoSync", autoSync.booleanValue());
            if (cleanMediaUrl != null) wd.put("mediaUrl", cleanMediaUrl);
            if (mountMedia != null) wd.put("mountMedia", mountMedia.booleanValue());
            else if (!wd.has("mountMedia")) wd.put("mountMedia", true);
            idx.put("webdav", wd);
            writeIndexLocked(idx);

            if (clearPassword) {
                JSONObject rawPan = readPanLocked();
                rawPan.remove("__webdav_pass__");
                writeJsonFile(panFile, rawPan);
            } else if (!cleanPass.isEmpty()) {
                JSONObject rawPan = readPanLocked();
                rawPan.put("__webdav_pass__", sealPanValue("__webdav_pass__", cleanPass));
                writeJsonFile(panFile, rawPan);
            }
        }
        TvBoxWebDavSite.clearCache();
        return getState();
    }

    String[] getWebDavCredentials() {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONObject wd = idx.optJSONObject("webdav");
            String url = wd == null ? "" : wd.optString("url", "").trim();
            String user = wd == null ? "" : wd.optString("username", "").trim();
            String pass = readWebDavPasswordLocked();
            return new String[]{url, user, pass};
        }
    }

    String[] getWebDavMediaCredentials() {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONObject wd = idx.optJSONObject("webdav");
            String mediaUrl = wd == null ? "" : wd.optString("mediaUrl", "").trim();
            String backupUrl = wd == null ? "" : wd.optString("url", "").trim();
            String effective = !mediaUrl.isEmpty() ? mediaUrl : backupUrl;
            String user = wd == null ? "" : wd.optString("username", "").trim();
            String pass = readWebDavPasswordLocked();
            return new String[]{effective, user, pass};
        }
    }

    void markWebDavSynced(String actionLabel) {
        synchronized (lock) {
            try {
                JSONObject idx = readIndexLocked();
                JSONObject wd = idx.optJSONObject("webdav");
                if (wd == null) wd = new JSONObject();
                wd.put("lastSyncAt", System.currentTimeMillis());
                wd.put("lastAction", actionLabel == null ? "" : actionLabel);
                idx.put("webdav", wd);
                writeIndexLocked(idx);
            } catch (JSONException ignored) {}
        }
    }

    private String readWebDavPasswordLocked() {
        JSONObject rawPan = readPanLocked();
        String stored = rawPan.optString("__webdav_pass__", "").trim();
        if (stored.isEmpty()) return "";
        try {
            return TvBoxPanVault.open(stored, "pan:__webdav_pass__");
        } catch (Exception ignored) {
            return "";
        }
    }

    long getWebDavLastSyncAt() {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONObject wd = idx.optJSONObject("webdav");
            return wd == null ? 0L : wd.optLong("lastSyncAt", 0L);
        }
    }

    boolean isWebDavAutoSyncEnabled() {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONObject wd = idx.optJSONObject("webdav");
            return wd != null && wd.optBoolean("autoSync", false) && !wd.optString("url", "").trim().isEmpty();
        }
    }

    private JSONObject getWebDavSummaryLocked(JSONObject idx) throws JSONException {
        JSONObject wd = idx == null ? null : idx.optJSONObject("webdav");
        boolean hasPass = !readWebDavPasswordLocked().isEmpty();
        return new JSONObject()
            .put("url", wd == null ? "" : wd.optString("url", ""))
            .put("mediaUrl", wd == null ? "" : wd.optString("mediaUrl", ""))
            .put("mountMedia", wd == null || wd.optBoolean("mountMedia", true))
            .put("mounted", isWebDavMediaMountedLocked(idx))
            .put("siteKey", TvBoxWebDavSite.SITE_KEY)
            .put("username", wd == null ? "" : wd.optString("username", ""))
            .put("hasPassword", hasPass)
            .put("autoSync", wd != null && wd.optBoolean("autoSync", false))
            .put("lastSyncAt", wd == null ? 0L : wd.optLong("lastSyncAt", 0L))
            .put("lastAction", wd == null ? "" : wd.optString("lastAction", ""));
    }

    private static String maskSecret(String v) {
        if (v == null || v.isEmpty()) return "";
        if (v.length() <= 10) return "已配置 (" + v.length() + " 字符)";
        return v.substring(0, 4) + "…" + v.substring(v.length() - 4) + " (" + v.length() + " 字符)";
    }

    JSONObject clearCaches() {
        long bytes = deleteDirContents(jarDir) + deleteDirContents(jsCacheDir);
        try {
            return new JSONObject().put("clearedBytes", bytes);
        } catch (JSONException ignored) {
            return new JSONObject();
        }
    }

    /** Removes all imported TVBox source configs, resets active config/site/parse and disables remote Jar,
     *  and clears Jar/JS/health caches while keeping isolated TVBox favorites, watch history, and pan tokens. */
    JSONObject resetConfigs() throws JSONException {
        synchronized (lock) {
            JSONObject idx = readIndexLocked();
            JSONArray configs = idx.optJSONArray("configs");
            if (configs != null) {
                for (int i = 0; i < configs.length(); i++) {
                    JSONObject c = configs.optJSONObject(i);
                    if (c == null) continue;
                    File f = configPayloadFile(c.optString("id", ""));
                    if (f.exists()) f.delete();
                }
            }
            if (rootDir != null && rootDir.isDirectory()) {
                File[] files = rootDir.listFiles();
                if (files != null) {
                    for (File f : files) {
                        String n = f.getName();
                        if (f.isFile() && n.startsWith("config_") && n.endsWith(".json")) {
                            f.delete();
                        }
                    }
                }
            }
            if (healthFile.exists()) healthFile.delete();
            idx.put("configs", new JSONArray());
            idx.put("activeConfigId", "");
            idx.put("activeSiteKey", "");
            idx.put("activeParseName", "");
            idx.put("allowJar", false);
            writeIndexLocked(idx);
        }
        clearCaches();
        return getState();
    }

    private static long deleteDirContents(File dir) {
        if (dir == null || !dir.isDirectory()) return 0L;
        long total = 0L;
        File[] files = dir.listFiles();
        if (files == null) return 0L;
        for (File f : files) {
            if (f.isDirectory()) total += deleteDirContents(f);
            else total += f.length();
            f.setWritable(true);
            f.delete();
        }
        return total;
    }

    String getActiveConfigId() {
        synchronized (lock) {
            return readIndexLocked().optString("activeConfigId", "");
        }
    }

    JSONObject getSiteHealthMap(String configId) {
        if (configId == null || configId.isEmpty()) return new JSONObject();
        synchronized (lock) {
            JSONObject entry = readConfigHealthLocked(configId);
            JSONObject sites = entry == null ? null : entry.optJSONObject("sites");
            return sites == null ? new JSONObject() : sites;
        }
    }

    JSONObject saveSiteHealth(String configId, JSONObject siteResults, boolean autoSwitchFastest) throws JSONException {
        if (configId == null || configId.isEmpty() || siteResults == null) return getState();
        synchronized (lock) {
            JSONObject all = readJsonFile(healthFile);
            if (all == null) all = new JSONObject();
            JSONObject entry = new JSONObject()
                .put("updatedAt", System.currentTimeMillis())
                .put("sites", siteResults);
            all.put(configId, entry);
            writeJsonFile(healthFile, all);

            if (autoSwitchFastest) {
                JSONObject idx = readIndexLocked();
                if (configId.equals(idx.optString("activeConfigId", ""))) {
                    String curKey = idx.optString("activeSiteKey", "");
                    JSONObject curHealth = siteResults.optJSONObject(curKey);
                    boolean curHealthy = curHealth != null && "ok".equals(curHealth.optString("status"));
                    if (!curHealthy) {
                        String bestKey = "";
                        int bestMs = Integer.MAX_VALUE;
                        Iterator<String> keys = siteResults.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            JSONObject h = siteResults.optJSONObject(k);
                            if (h != null && "ok".equals(h.optString("status"))) {
                                int ms = h.optInt("latencyMs", Integer.MAX_VALUE);
                                if (ms < bestMs) {
                                    bestMs = ms;
                                    bestKey = k;
                                }
                            }
                        }
                        if (!bestKey.isEmpty()) {
                            idx.put("activeSiteKey", bestKey);
                            writeIndexLocked(idx);
                        }
                    }
                }
            }
        }
        return getState();
    }

    private void clearConfigHealthLocked(String configId) {
        if (configId == null || configId.isEmpty()) return;
        JSONObject all = readJsonFile(healthFile);
        if (all != null && all.has(configId)) {
            all.remove(configId);
            writeJsonFile(healthFile, all);
        }
    }

    private JSONObject readConfigHealthLocked(String configId) {
        JSONObject all = readJsonFile(healthFile);
        if (all == null) return null;
        JSONObject entry = all.optJSONObject(configId);
        if (entry == null) return null;
        long updatedAt = entry.optLong("updatedAt", 0L);
        if (updatedAt > 0 && System.currentTimeMillis() - updatedAt > 24L * 3600L * 1000L) {
            return null; // expire stale 24h probe cache
        }
        return entry;
    }

    private static int healthSortRank(String status) {
        if ("ok".equals(status)) return 0;
        if (status == null || status.isEmpty()) return 1;
        if ("search_only".equals(status)) return 2;
        if ("need_jar".equals(status) || "utility".equals(status)) return 3;
        return 4; // dead
    }

    // ---- Low-level file I/O ----

    private File configPayloadFile(String id) {
        String safe = (id == null ? "" : id).replaceAll("[^a-zA-Z0-9_-]", "_");
        return new File(rootDir, "config_" + safe + ".json");
    }

    private JSONObject readIndexLocked() {
        JSONObject obj = readJsonFile(indexFile);
        return obj == null ? new JSONObject() : obj;
    }

    private void writeIndexLocked(JSONObject idx) {
        writeJsonFile(indexFile, idx);
    }

    private JSONObject readPanLocked() {
        JSONObject obj = readJsonFile(panFile);
        return obj == null ? new JSONObject() : obj;
    }

    private JSONObject readConfigPayloadLocked(String id) {
        JSONObject obj = readJsonFile(configPayloadFile(id));
        return obj == null ? new JSONObject() : obj;
    }

    private void writeConfigPayloadLocked(String id, JSONObject payload) {
        writeJsonFile(configPayloadFile(id), payload);
    }

    private static JSONObject findConfigMetaLocked(JSONObject idx, String id) {
        JSONArray configs = idx.optJSONArray("configs");
        if (configs == null || id == null || id.isEmpty()) return null;
        for (int i = 0; i < configs.length(); i++) {
            JSONObject c = configs.optJSONObject(i);
            if (c != null && id.equals(c.optString("id"))) return c;
        }
        return null;
    }

    private static void upsertConfigMetaLocked(JSONObject idx, JSONArray configs, JSONObject meta) throws JSONException {
        String id = meta.getString("id");
        JSONArray next = new JSONArray();
        next.put(meta);
        for (int i = 0; i < configs.length(); i++) {
            JSONObject prev = configs.optJSONObject(i);
            if (prev != null && !id.equals(prev.optString("id"))) next.put(prev);
        }
        idx.put("configs", next);
    }

    private static JSONObject readJsonFile(File f) {
        if (f == null || !f.isFile()) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(f.length(), 65536));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } catch (Exception ignored) {
            return null;
        }
    }

    private void writeJsonFile(File f, JSONObject obj) {
        writeTextFile(f, obj == null ? "{}" : obj.toString());
    }

    private void writeTextFile(File f, String content) {
        if (f == null) return;
        File parent = f.getParentFile();
        if (parent != null) parent.mkdirs();
        File tmp = new File(parent, f.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write((content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (IOException ignored) {
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(f)) {
            f.delete();
            tmp.renameTo(f);
        }
    }

    private static String normalizeName(String raw, String fallback) {
        String s = raw == null ? "" : raw.trim().replaceAll("[\\r\\n\\t]+", " ");
        if (s.length() > 40) s = s.substring(0, 40);
        return s.isEmpty() ? fallback : s;
    }

    private static String defaultNameFromUrl(String rawUrl) {
        try {
            java.net.URI u = new java.net.URI(rawUrl.trim());
            String host = u.getHost();
            String path = u.getPath();
            if (path != null && !path.isEmpty() && !"/".equals(path)) {
                String tail = path.substring(path.lastIndexOf('/') + 1);
                if (!tail.isEmpty() && tail.length() <= 24) return host + "/" + tail;
            }
            return host != null ? host : "TVBox 接口";
        } catch (Exception ignored) {
            return "TVBox 接口";
        }
    }
}
