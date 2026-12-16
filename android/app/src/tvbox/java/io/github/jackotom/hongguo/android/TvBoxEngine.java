package io.github.jackotom.hongguo.android;

import android.content.Context;
import com.github.catvod.crawler.Spider;
import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Unified TVBox site coordinator routing standard (0/1/4), rule (XBPQ/XPath/AppYsV2),
 *  QuickJS (drpy2/CatVod JS), and remote JAR (CatVod Spider) sites through one normalized API. */
final class TvBoxEngine {
    private static final int AGG_CONCURRENCY = 4;
    private static final long AGG_SITE_TIMEOUT_MS = 12_000L;
    private static final int PROBE_CONCURRENCY = 6;
    private static final long PROBE_SITE_TIMEOUT_MS = 6_500L;
    private static final long PROBE_JAR_TIMEOUT_MS = 9_000L;
    private static final int PROBE_MAX_SITES = 60;
    private static volatile TvBoxEngine instance;

    private final Context appContext;
    private final TvBoxStore store;
    private final TvBoxJarLoader jarLoader;
    private final TvBoxJsEngine jsEngine;
    private final ExecutorService searchPool = Executors.newFixedThreadPool(AGG_CONCURRENCY, r -> {
        Thread t = new Thread(r, "tvbox-search");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService probePool = Executors.newFixedThreadPool(PROBE_CONCURRENCY, r -> {
        Thread t = new Thread(r, "tvbox-probe");
        t.setDaemon(true);
        return t;
    });

    private TvBoxEngine(Context context) {
        this.appContext = context.getApplicationContext();
        this.store = TvBoxStore.shared(appContext);
        this.jarLoader = TvBoxJarLoader.shared(appContext);
        this.jsEngine = TvBoxJsEngine.shared(appContext);
        TvBoxHostApi.attachAppContext(appContext);
        // Wire 9978 local proxy dispatcher to both Jar spiders and JS spiders
        TvBoxProxyServer.shared().setDispatcher(params -> {
            Object[] jarRes = jarLoader.dispatchProxy(params);
            if (jarRes != null) return jarRes;
            return jsEngine.dispatchProxy(params);
        });
    }

    static TvBoxEngine shared(Context context) {
        TvBoxEngine existing = instance;
        if (existing != null) return existing;
        synchronized (TvBoxEngine.class) {
            if (instance == null) instance = new TvBoxEngine(context);
            return instance;
        }
    }

    void resetRuntimes() {
        jarLoader.clearAll();
        jsEngine.clearAll();
        TvBoxRuleEngine.clearCache();
        TvBoxWebDavSite.clearCache();
    }

    /** Converts LinkageError / VerifyError / NoSuchMethodError / StackOverflowError thrown by
     *  incompatible third-party spiders on legacy Android versions (e.g. Android 5.0 API 21) into
     *  a recoverable IOException so background worker threads never crash the app process. */
    static Exception wrapSpiderError(String siteLabel, Throwable err) {
        if (err instanceof OutOfMemoryError) throw (OutOfMemoryError) err;
        if (err instanceof Exception) return (Exception) err;
        String label = (siteLabel == null || siteLabel.trim().isEmpty()) ? "当前站源" : siteLabel.trim();
        Throwable root = err;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        String detail = root.getMessage();
        if (detail == null || detail.trim().isEmpty()) detail = root.getClass().getSimpleName();
        else if (detail.length() > 96) detail = detail.substring(0, 96) + "…";
        String ver = android.os.Build.VERSION.RELEASE;
        String verText = (ver == null || ver.isEmpty()) ? "当前低版本系统" : ("Android " + ver);
        if (err instanceof LinkageError) {
            return new IOException("站源「" + label + "」使用了高版本系统接口，与 " + verText + " 不兼容（" + detail + "），请切换免 Jar 直连站或在设置中自定义兼容接口", err);
        }
        return new IOException("站源「" + label + "」运行异常（" + detail + "），请切换其他站源或更换接口", err);
    }

    JSONObject home(String siteKey) throws Exception {
        JSONObject payload = store.getActiveConfigPayload();
        JSONObject site = requireSite(payload, siteKey);
        String kind = site.optString("engineKind", "other");
        try {
            JSONObject raw;
            if ("maccms_xml".equals(kind) || "maccms_json".equals(kind) || "remote_api".equals(kind)) {
                raw = TvBoxStandardSite.home(site);
            } else if ("rule".equals(kind)) {
                raw = TvBoxRuleEngine.home(site);
            } else if ("js".equals(kind)) {
                raw = jsEngine.home(site);
            } else if ("webdav".equals(kind)) {
                raw = TvBoxWebDavSite.home(store);
            } else if ("jar".equals(kind)) {
                Spider spider = jarLoader.getSpider(site, payload.optString("spider", ""));
                raw = parseSpiderJson(spider.homeContent(true));
                JSONArray list = raw.optJSONArray("list");
                if (list == null || list.length() == 0) {
                    try {
                        JSONObject videoHome = parseSpiderJson(spider.homeVideoContent());
                        if (videoHome.optJSONArray("list") != null && videoHome.optJSONArray("list").length() > 0) {
                            raw.put("list", videoHome.optJSONArray("list"));
                        }
                    } catch (Throwable ignored) {}
                }
            } else {
                throw new IOException("当前站源类型暂不支持浏览（" + site.optString("api") + "）");
            }
            return normalizeBrowseResponse(raw, siteKey, site.optString("name", siteKey));
        } catch (Throwable err) {
            throw wrapSpiderError(site.optString("name", siteKey), err);
        }
    }

    JSONObject category(String siteKey, String tid, String page, JSONObject filtersObj) throws Exception {
        JSONObject payload = store.getActiveConfigPayload();
        JSONObject site = requireSite(payload, siteKey);
        String kind = site.optString("engineKind", "other");
        HashMap<String, String> filters = toHashMap(filtersObj);
        String pg = (page == null || page.trim().isEmpty()) ? "1" : page.trim();
        try {
            JSONObject raw;
            if ("maccms_xml".equals(kind) || "maccms_json".equals(kind) || "remote_api".equals(kind)) {
                raw = TvBoxStandardSite.category(site, tid, pg, filters);
            } else if ("rule".equals(kind)) {
                raw = TvBoxRuleEngine.category(site, tid, pg, filters);
            } else if ("js".equals(kind)) {
                raw = jsEngine.category(site, tid, pg, filters);
            } else if ("webdav".equals(kind)) {
                raw = TvBoxWebDavSite.category(store, tid, pg);
            } else if ("jar".equals(kind)) {
                Spider spider = jarLoader.getSpider(site, payload.optString("spider", ""));
                raw = parseSpiderJson(spider.categoryContent(tid == null ? "" : tid, pg, !filters.isEmpty(), filters));
            } else {
                throw new IOException("当前站源类型暂不支持分类浏览");
            }
            return normalizeBrowseResponse(raw, siteKey, site.optString("name", siteKey));
        } catch (Throwable err) {
            throw wrapSpiderError(site.optString("name", siteKey), err);
        }
    }

    JSONObject detail(String siteKey, String vodId) throws Exception {
        JSONObject payload = store.getActiveConfigPayload();
        JSONObject site = requireSite(payload, siteKey);
        String kind = site.optString("engineKind", "other");
        try {
            JSONObject raw;
            if ("maccms_xml".equals(kind) || "maccms_json".equals(kind) || "remote_api".equals(kind)) {
                raw = TvBoxStandardSite.detail(site, vodId);
            } else if ("rule".equals(kind)) {
                raw = TvBoxRuleEngine.detail(site, vodId);
            } else if ("js".equals(kind)) {
                raw = jsEngine.detail(site, vodId);
            } else if ("webdav".equals(kind)) {
                raw = TvBoxWebDavSite.detail(store, vodId);
            } else if ("jar".equals(kind)) {
                Spider spider = jarLoader.getSpider(site, payload.optString("spider", ""));
                raw = parseSpiderJson(spider.detailContent(Collections.singletonList(vodId)));
            } else {
                throw new IOException("当前站源暂不支持详情读取");
            }
            return normalizeDetailResponse(raw, siteKey, site.optString("name", siteKey), vodId,
                "maccms_json".equals(kind) || "maccms_xml".equals(kind));
        } catch (Throwable err) {
            throw wrapSpiderError(site.optString("name", siteKey), err);
        }
    }

    JSONObject search(String siteKey, String keyword, String page) throws Exception {
        JSONObject payload = store.getActiveConfigPayload();
        JSONObject site = requireSite(payload, siteKey);
        return searchOneSite(payload, site, keyword, page);
    }

    interface SearchStreamListener {
        void onSiteResult(JSONObject siteStat, JSONArray items, int doneCount, int totalCount);
    }

    /** Concurrent cross-site aggregate search across searchable sites (capped at 16 sites per query). */
    JSONObject searchAll(String keyword, JSONArray requestedSiteKeys) throws Exception {
        return searchAllStream(keyword, requestedSiteKeys, () -> false, null);
    }

    /** Streaming cross-site aggregate search using ExecutorCompletionService so fast sites emit
     *  immediately (<1s) instead of blocking behind slow sites, with cooperative cancellation. */
    JSONObject searchAllStream(String keyword, JSONArray requestedSiteKeys,
                               java.util.function.BooleanSupplier isCancelled,
                               SearchStreamListener listener) throws Exception {
        String q = keyword == null ? "" : keyword.trim();
        if (q.isEmpty()) throw new IOException("请输入搜索关键词");
        JSONObject payload = store.getActiveConfigPayload();
        JSONArray allSites = payload.optJSONArray("sites");
        if (allSites == null || allSites.length() == 0) throw new IOException("当前配置暂无可用站源");

        boolean allowJar = store.isAllowJar();
        List<JSONObject> targets = new ArrayList<>();
        if (requestedSiteKeys != null && requestedSiteKeys.length() > 0) {
            for (int i = 0; i < requestedSiteKeys.length(); i++) {
                String k = requestedSiteKeys.optString(i, "");
                JSONObject s = findSiteInPayload(payload, k);
                if (s != null) targets.add(s);
            }
        } else {
            JSONObject healthMap = store.getSiteHealthMap(store.getActiveConfigId());
            List<JSONObject> verifiedOk = new ArrayList<>();
            List<JSONObject> untested = new ArrayList<>();
            for (int i = 0; i < allSites.length(); i++) {
                JSONObject s = allSites.optJSONObject(i);
                if (s == null || s.optInt("searchable", 1) == 0) continue;
                String kind = s.optString("engineKind", "other");
                if ("builtin".equals(kind) || "other".equals(kind)) continue;
                if ("jar".equals(kind) && !allowJar) continue;
                if (TvBoxStore.looksUtilityOrBannerSite(s.optString("name", ""), s.optString("api", ""))) continue;
                JSONObject h = healthMap.optJSONObject(s.optString("key", ""));
                String st = h == null ? "" : h.optString("status", "");
                if ("dead".equals(st) || "utility".equals(st)) continue;
                if ("ok".equals(st)) verifiedOk.add(s);
                else untested.add(s);
            }
            verifiedOk.sort((a, b) -> {
                JSONObject ha = healthMap.optJSONObject(a.optString("key", ""));
                JSONObject hb = healthMap.optJSONObject(b.optString("key", ""));
                int la = ha == null ? Integer.MAX_VALUE : ha.optInt("latencyMs", Integer.MAX_VALUE);
                int lb = hb == null ? Integer.MAX_VALUE : hb.optInt("latencyMs", Integer.MAX_VALUE);
                return Integer.compare(la, lb);
            });
            for (JSONObject s : verifiedOk) {
                if (targets.size() >= 16) break;
                targets.add(s);
            }
            for (JSONObject s : untested) {
                if (targets.size() >= 16) break;
                targets.add(s);
            }
        }

        int totalCount = targets.size();
        JSONArray merged = new JSONArray();
        JSONArray siteStats = new JSONArray();
        if (totalCount == 0) {
            return new JSONObject().put("keyword", q).put("list", merged).put("sites", siteStats)
                .put("doneCount", 0).put("totalCount", 0).put("cancelled", false);
        }

        java.util.concurrent.ExecutorCompletionService<JSONObject> ecs =
            new java.util.concurrent.ExecutorCompletionService<>(searchPool);
        Map<Future<JSONObject>, JSONObject> pending = new java.util.IdentityHashMap<>();
        for (JSONObject site : targets) {
            Future<JSONObject> f = ecs.submit(() -> {
                try {
                    if (isCancelled != null && isCancelled.getAsBoolean()) {
                        return new JSONObject()
                            .put("siteKey", site.optString("key"))
                            .put("siteName", site.optString("name"))
                            .put("ok", false).put("error", "已取消").put("list", new JSONArray());
                    }
                    JSONObject res = searchOneSite(payload, site, q, "1");
                    return new JSONObject()
                        .put("siteKey", site.optString("key"))
                        .put("siteName", site.optString("name"))
                        .put("ok", true)
                        .put("list", res.optJSONArray("list") == null ? new JSONArray() : res.optJSONArray("list"));
                } catch (Throwable err) {
                    return new JSONObject()
                        .put("siteKey", site.optString("key"))
                        .put("siteName", site.optString("name"))
                        .put("ok", false)
                        .put("error", err.getMessage() == null ? "搜索失败" : err.getMessage())
                        .put("list", new JSONArray());
                }
            });
            pending.put(f, site);
        }

        long deadline = System.currentTimeMillis() + Math.max(AGG_SITE_TIMEOUT_MS, 10_000L) + 4_000L;
        int doneCount = 0;
        boolean cancelled = false;
        while (doneCount < totalCount) {
            if (isCancelled != null && isCancelled.getAsBoolean()) {
                cancelled = true;
                break;
            }
            long left = deadline - System.currentTimeMillis();
            if (left <= 0L) break;
            Future<JSONObject> finished;
            try {
                finished = ecs.poll(Math.min(250L, left), TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                cancelled = true;
                break;
            }
            if (finished == null) continue;
            JSONObject site = pending.remove(finished);
            doneCount++;
            JSONObject stat;
            JSONArray items = new JSONArray();
            try {
                JSONObject row = finished.get();
                items = row.optJSONArray("list");
                if (items == null) items = new JSONArray();
                stat = new JSONObject()
                    .put("siteKey", row.optString("siteKey", site == null ? "" : site.optString("key")))
                    .put("siteName", row.optString("siteName", site == null ? "" : site.optString("name")))
                    .put("ok", row.optBoolean("ok", false))
                    .put("count", items.length())
                    .put("error", row.optString("error", ""));
            } catch (Exception err) {
                stat = new JSONObject()
                    .put("siteKey", site == null ? "" : site.optString("key"))
                    .put("siteName", site == null ? "" : site.optString("name"))
                    .put("ok", false).put("count", 0).put("error", "搜索失败");
            }
            siteStats.put(stat);
            for (int k = 0; k < items.length(); k++) merged.put(items.opt(k));
            if (listener != null && !(isCancelled != null && isCancelled.getAsBoolean())) {
                try { listener.onSiteResult(stat, items, doneCount, totalCount); } catch (Exception ignored) { }
            }
        }
        // Cancel remaining slow sites and record timeout stats if not cancelled
        for (Map.Entry<Future<JSONObject>, JSONObject> entry : pending.entrySet()) {
            entry.getKey().cancel(true);
            if (!cancelled) {
                doneCount++;
                JSONObject site = entry.getValue();
                JSONObject stat = new JSONObject()
                    .put("siteKey", site.optString("key"))
                    .put("siteName", site.optString("name"))
                    .put("ok", false).put("count", 0).put("error", "搜索超时");
                siteStats.put(stat);
                if (listener != null) {
                    try { listener.onSiteResult(stat, new JSONArray(), doneCount, totalCount); } catch (Exception ignored) { }
                }
            }
        }
        return new JSONObject()
            .put("keyword", q)
            .put("list", merged)
            .put("sites", siteStats)
            .put("doneCount", doneCount)
            .put("totalCount", totalCount)
            .put("cancelled", cancelled);
    }

    private JSONObject searchOneSite(JSONObject payload, JSONObject site, String keyword, String page) throws Exception {
        String kind = site.optString("engineKind", "other");
        String pg = (page == null || page.trim().isEmpty()) ? "1" : page.trim();
        try {
            JSONObject raw;
            if ("maccms_xml".equals(kind) || "maccms_json".equals(kind) || "remote_api".equals(kind)) {
                raw = TvBoxStandardSite.search(site, keyword, pg);
            } else if ("rule".equals(kind)) {
                raw = TvBoxRuleEngine.search(site, keyword, pg);
            } else if ("js".equals(kind)) {
                raw = jsEngine.search(site, keyword, pg);
            } else if ("webdav".equals(kind)) {
                raw = TvBoxWebDavSite.search(store, keyword);
            } else if ("jar".equals(kind)) {
                Spider spider = jarLoader.getSpider(site, payload.optString("spider", ""));
                String res;
                if (!"1".equals(pg)) {
                    try { res = spider.searchContent(keyword, false, pg); }
                    catch (Throwable ignored) { res = spider.searchContent(keyword, false); }
                } else {
                    res = spider.searchContent(keyword, false);
                }
                raw = parseSpiderJson(res);
            } else {
                throw new IOException("当前站源暂不支持搜索");
            }
            return normalizeBrowseResponse(raw, site.optString("key"), site.optString("name", site.optString("key")));
        } catch (Throwable err) {
            throw wrapSpiderError(site.optString("name", site.optString("key")), err);
        }
    }

    TvBoxParserResolver.ResolvedStream resolvePlay(String siteKey, String flag, String epUrl, String preferredParseName) throws Exception {
        JSONObject payload = store.getActiveConfigPayload();
        // Direct pushed URL or built-in DLNA DMR stream bypasses site lookup
        if ("__push__".equals(siteKey) || "__dmr__".equals(siteKey)) {
            int parseFlag = ("__dmr__".equals(siteKey) || TvBoxStandardSite.looksDirectMedia(epUrl)) ? 0 : 1;
            JSONObject directRaw = new JSONObject().put("parse", parseFlag).put("url", epUrl);
            return TvBoxParserResolver.resolve(appContext, payload, null, flag, directRaw, preferredParseName);
        }
        JSONObject site = requireSite(payload, siteKey);
        String kind = site.optString("engineKind", "other");
        JSONArray vipFlags = payload.optJSONArray("flags");
        try {
            JSONObject rawPlay;
            if ("maccms_xml".equals(kind) || "maccms_json".equals(kind) || "remote_api".equals(kind)) {
                rawPlay = TvBoxStandardSite.play(site, flag, epUrl, vipFlags);
            } else if ("rule".equals(kind)) {
                rawPlay = TvBoxRuleEngine.play(site, flag, epUrl);
            } else if ("js".equals(kind)) {
                rawPlay = jsEngine.play(site, flag, epUrl);
            } else if ("webdav".equals(kind)) {
                rawPlay = TvBoxWebDavSite.play(store, flag, epUrl);
            } else if ("jar".equals(kind)) {
                Spider spider = jarLoader.getSpider(site, payload.optString("spider", ""));
                List<String> flagList = new ArrayList<>();
                if (vipFlags != null) {
                    for (int i = 0; i < vipFlags.length(); i++) flagList.add(vipFlags.optString(i, ""));
                }
                rawPlay = parseSpiderJson(spider.playerContent(flag == null ? "" : flag, epUrl == null ? "" : epUrl, flagList));
            } else {
                rawPlay = new JSONObject().put("parse", 1).put("url", epUrl);
            }
            return TvBoxParserResolver.resolve(appContext, payload, site, flag, rawPlay, preferredParseName);
        } catch (Throwable err) {
            throw wrapSpiderError(site.optString("name", siteKey), err);
        }
    }

    /** Concurrently probe active config's sites, record real latency/health, sort fastest first,
     *  and automatically switch away from a dead active site. */
    JSONObject probeActiveSites() throws Exception {
        String configId = store.getActiveConfigId();
        JSONObject payload = store.getActiveConfigPayload();
        JSONArray allSites = payload.optJSONArray("sites");
        if (configId.isEmpty() || allSites == null || allSites.length() == 0) {
            throw new IOException("当前配置暂无可测速的站源");
        }
        boolean allowJar = store.isAllowJar();
        JSONObject results = new JSONObject();
        List<JSONObject> toProbe = new ArrayList<>();
        int needJarCount = 0;

        for (int i = 0; i < allSites.length(); i++) {
            JSONObject s = allSites.optJSONObject(i);
            if (s == null) continue;
            String key = s.optString("key", "").trim();
            if (key.isEmpty()) continue;
            String kind = s.optString("engineKind", "other");
            String name = s.optString("name", "");
            String api = s.optString("api", "");
            if ("builtin".equals(kind) || TvBoxStore.looksUtilityOrBannerSite(key, name, api)) {
                results.put(key, new JSONObject().put("status", "utility").put("latencyMs", -1).put("reason", "辅助"));
                continue;
            }
            if ("jar".equals(kind) && !allowJar) {
                needJarCount++;
                results.put(key, new JSONObject().put("status", "need_jar").put("latencyMs", -1).put("reason", "需开Jar"));
                continue;
            }
            if ("other".equals(kind)) {
                results.put(key, new JSONObject().put("status", "dead").put("latencyMs", -1).put("reason", "不支持"));
                continue;
            }
            if (toProbe.size() < PROBE_MAX_SITES) {
                toProbe.add(s);
            }
        }

        List<Future<JSONObject>> futures = new ArrayList<>();
        for (JSONObject site : toProbe) {
            futures.add(probePool.submit(() -> probeSingleSite(payload, site)));
        }

        int okCount = 0;
        int deadCount = 0;
        for (int i = 0; i < futures.size(); i++) {
            JSONObject site = toProbe.get(i);
            String key = site.optString("key", "");
            long budget = "jar".equals(site.optString("engineKind")) ? PROBE_JAR_TIMEOUT_MS : PROBE_SITE_TIMEOUT_MS;
            JSONObject row;
            try {
                row = futures.get(i).get(budget, TimeUnit.MILLISECONDS);
            } catch (Exception timeout) {
                futures.get(i).cancel(true);
                row = new JSONObject().put("status", "dead").put("latencyMs", (int) budget).put("reason", "超时");
            }
            results.put(key, row);
            String st = row.optString("status");
            if ("ok".equals(st)) okCount++;
            else if ("dead".equals(st)) deadCount++;
        }

        JSONObject nextState = store.saveSiteHealth(configId, results, true);
        return new JSONObject()
            .put("state", nextState)
            .put("okCount", okCount)
            .put("deadCount", deadCount)
            .put("needJarCount", needJarCount)
            .put("probedCount", toProbe.size());
    }

    private JSONObject probeSingleSite(JSONObject payload, JSONObject site) throws JSONException {
        long start = System.currentTimeMillis();
        String kind = site.optString("engineKind", "other");
        try {
            int vodCount = 0;
            int classCount = 0;
            if ("maccms_json".equals(kind)) {
                vodCount = TvBoxStandardSite.probeMacCmsJson(site, (int) PROBE_SITE_TIMEOUT_MS - 500);
            } else if ("maccms_xml".equals(kind) || "remote_api".equals(kind)) {
                JSONObject raw = TvBoxStandardSite.home(site);
                vodCount = countVodItems(raw);
                classCount = countClasses(raw);
                if (vodCount == 0 && classCount > 0) {
                    String tid = firstClassId(raw);
                    if (!tid.isEmpty()) vodCount = countVodItems(TvBoxStandardSite.category(site, tid, "1", null));
                }
            } else if ("rule".equals(kind)) {
                JSONObject raw = TvBoxRuleEngine.home(site);
                vodCount = countVodItems(raw);
                classCount = countClasses(raw);
                if (vodCount == 0 && classCount > 0) {
                    String tid = firstClassId(raw);
                    if (!tid.isEmpty()) vodCount = countVodItems(TvBoxRuleEngine.category(site, tid, "1", new HashMap<>()));
                }
            } else if ("js".equals(kind)) {
                JSONObject raw = jsEngine.home(site);
                vodCount = countVodItems(raw);
                classCount = countClasses(raw);
                if (vodCount == 0 && classCount > 0) {
                    String tid = firstClassId(raw);
                    if (!tid.isEmpty()) vodCount = countVodItems(jsEngine.category(site, tid, "1", new HashMap<>()));
                }
            } else if ("webdav".equals(kind)) {
                vodCount = TvBoxWebDavSite.probeCount(store, false);
            } else if ("jar".equals(kind)) {
                Spider spider = jarLoader.getSpider(site, payload.optString("spider", ""));
                JSONObject raw = parseSpiderJson(spider.homeContent(true));
                vodCount = countVodItems(raw);
                classCount = countClasses(raw);
                if (vodCount == 0) {
                    try {
                        vodCount = countVodItems(parseSpiderJson(spider.homeVideoContent()));
                    } catch (Throwable ignored) {}
                }
                if (vodCount == 0 && classCount > 0) {
                    String tid = firstClassId(raw);
                    if (!tid.isEmpty()) {
                        try {
                            vodCount = countVodItems(parseSpiderJson(spider.categoryContent(tid, "1", false, new HashMap<>())));
                        } catch (Throwable ignored) {}
                    }
                }
            }
            int ms = (int) Math.max(1L, System.currentTimeMillis() - start);
            if (vodCount > 0) {
                return new JSONObject().put("status", "ok").put("latencyMs", ms).put("items", vodCount).put("reason", "");
            }
            if (isSearchOnlySite(site, classCount)) {
                return new JSONObject().put("status", "search_only").put("latencyMs", -1).put("items", 0).put("reason", "仅搜索");
            }
            return new JSONObject().put("status", "dead").put("latencyMs", ms).put("reason", "无影片");
        } catch (Throwable err) {
            int ms = (int) Math.max(1L, System.currentTimeMillis() - start);
            return new JSONObject().put("status", "dead").put("latencyMs", ms).put("reason", shortProbeError(err));
        }
    }

    private static int countVodItems(JSONObject raw) {
        if (raw == null) return 0;
        JSONArray list = raw.optJSONArray("list");
        return list == null ? 0 : list.length();
    }

    private static int countClasses(JSONObject raw) {
        if (raw == null) return 0;
        JSONArray cls = raw.optJSONArray("class");
        return cls == null ? 0 : cls.length();
    }

    private static String firstClassId(JSONObject raw) {
        if (raw == null) return "";
        JSONArray cls = raw.optJSONArray("class");
        if (cls == null || cls.length() == 0) return "";
        JSONObject first = cls.optJSONObject(0);
        return first == null ? "" : first.optString("type_id", "").trim();
    }

    private static boolean isSearchOnlySite(JSONObject site, int classCount) {
        if (site == null || classCount <= 0 || site.optInt("searchable", 0) != 1) return false;
        String name = site.optString("name", "") + " " + site.optString("key", "");
        return classCount <= 2 || name.contains("搜") || name.contains("盘") || name.contains("磁力");
    }

    private static String shortProbeError(Throwable err) {
        String msg = err == null || err.getMessage() == null ? "" : err.getMessage().toLowerCase(Locale.ROOT);
        if (msg.contains("timeout") || msg.contains("timed out") || msg.contains("超时")) return "超时";
        if (msg.contains("403")) return "403";
        if (msg.contains("404")) return "404";
        if (msg.contains("502") || msg.contains("503") || msg.contains("500")) return "服务异常";
        if (msg.contains("resolve") || msg.contains("unknownhost") || msg.contains("解析")) return "域名失效";
        if (msg.contains("json") || msg.contains("html")) return "接口失效";
        return "不可用";
    }

    /** Invoke CatVod Spider.action(action) for cloud-drive QR login, cookie prompts, and config cards. */
    JSONObject siteAction(String siteKey, String actionStr) throws Exception {
        JSONObject payload = store.getActiveConfigPayload();
        JSONObject site = requireSite(payload, siteKey);
        if (!"jar".equals(site.optString("engineKind"))) {
            throw new IOException("仅远程 Jar 站源支持 Action 交互");
        }
        Spider spider = jarLoader.getSpider(site, payload.optString("spider", ""));
        String raw = spider.action(actionStr == null ? "" : actionStr);
        JSONObject out = new JSONObject();
        out.put("raw", raw == null ? "" : raw);
        if (raw != null && raw.trim().startsWith("{")) {
            try {
                JSONObject parsed = new JSONObject(raw.trim());
                out.put("action", parsed);
                // If action contains a QR URL or image URL, generate crisp QR data URL for WebView display
                String qrUrl = parsed.optString("qrcode", parsed.optString("url", "")).trim();
                String image = parsed.optString("image", "").trim();
                if (!image.isEmpty()) {
                    out.put("imageUrl", wrapPosterUrl(image));
                }
                if (!qrUrl.isEmpty() && (qrUrl.startsWith("http://") || qrUrl.startsWith("https://"))) {
                    out.put("qrDataUrl", TvBoxQr.renderDataUrl(qrUrl, 320));
                }
            } catch (Exception ignored) {}
        }
        return out;
    }

    // ---- Normalization & Poster Proxy Wrapping ----

    private JSONObject normalizeBrowseResponse(JSONObject raw, String siteKey, String siteName) throws JSONException {
        JSONObject out = new JSONObject();
        out.put("siteKey", siteKey);
        out.put("siteName", siteName);
        out.put("page", raw.optInt("page", 1));
        out.put("pagecount", raw.optInt("pagecount", 1));
        JSONArray classes = raw.optJSONArray("class");
        out.put("class", classes == null ? new JSONArray() : classes);
        JSONObject filters = raw.optJSONObject("filters");
        out.put("filters", filters == null ? new JSONObject() : filters);

        JSONArray rawList = raw.optJSONArray("list");
        JSONArray list = new JSONArray();
        if (rawList != null) {
            for (int i = 0; i < rawList.length(); i++) {
                JSONObject row = rawList.optJSONObject(i);
                if (row == null) continue;
                JSONObject item = new JSONObject();
                item.put("siteKey", siteKey);
                item.put("siteName", siteName);
                item.put("vod_id", String.valueOf(row.opt("vod_id") == null ? "" : row.opt("vod_id")));
                item.put("vod_name", TvBoxStandardSite.stripHtml(row.optString("vod_name", "")));
                String pic = row.optString("vod_pic", "").trim();
                item.put("vod_pic", wrapPosterUrl(pic));
                item.put("vod_pic_raw", pic);
                item.put("vod_remarks", TvBoxStandardSite.stripHtml(row.optString("vod_remarks", "")));
                item.put("vod_tag", row.optString("vod_tag", ""));
                if (!item.optString("vod_id").isEmpty() && !item.optString("vod_name").isEmpty()) {
                    list.put(item);
                }
            }
        }
        out.put("list", list);
        return out;
    }

    private JSONObject normalizeDetailResponse(JSONObject raw, String siteKey, String siteName, String fallbackVodId, boolean preferDirectMedia) throws Exception {
        JSONArray list = raw.optJSONArray("list");
        JSONObject row = (list != null && list.length() > 0) ? list.optJSONObject(0) : null;
        if (row == null) throw new IOException("未获取到影片详情");

        JSONObject vod = new JSONObject();
        vod.put("siteKey", siteKey);
        vod.put("siteName", siteName);
        vod.put("vod_id", row.optString("vod_id", fallbackVodId));
        vod.put("vod_name", TvBoxStandardSite.stripHtml(row.optString("vod_name", "")));
        String pic = row.optString("vod_pic", "").trim();
        vod.put("vod_pic", wrapPosterUrl(pic));
        vod.put("vod_pic_raw", pic);
        vod.put("vod_remarks", TvBoxStandardSite.stripHtml(row.optString("vod_remarks", "")));
        vod.put("type_name", row.optString("type_name", ""));
        vod.put("vod_year", row.optString("vod_year", ""));
        vod.put("vod_area", row.optString("vod_area", ""));
        vod.put("vod_actor", TvBoxStandardSite.stripHtml(row.optString("vod_actor", "")));
        vod.put("vod_director", TvBoxStandardSite.stripHtml(row.optString("vod_director", "")));
        vod.put("vod_content", TvBoxStandardSite.stripHtml(row.optString("vod_content", row.optString("vod_blurb", ""))));
        vod.put("lines", parsePlayLines(row.optString("vod_play_from", ""), row.optString("vod_play_url", ""), preferDirectMedia));
        return vod;
    }

    static JSONArray parsePlayLines(String playFrom, String playUrl) throws JSONException {
        return parsePlayLines(playFrom, playUrl, false);
    }

    static JSONArray parsePlayLines(String playFrom, String playUrl, boolean preferDirectMedia) throws JSONException {
        JSONArray lines = new JSONArray();
        if (playUrl == null || playUrl.trim().isEmpty()) return lines;
        String[] fromParts = (playFrom == null ? "" : playFrom).split("\\$\\$\\$", -1);
        String[] urlGroups = playUrl.split("\\$\\$\\$", -1);
        for (int i = 0; i < urlGroups.length; i++) {
            String group = urlGroups[i].trim();
            if (group.isEmpty()) continue;
            String flag = (i < fromParts.length && !fromParts[i].trim().isEmpty())
                ? fromParts[i].trim()
                : ("线路" + (lines.length() + 1));
            JSONArray episodes = new JSONArray();
            String[] items = group.split("#");
            for (int k = 0; k < items.length; k++) {
                String entry = items[k].trim();
                if (entry.isEmpty()) continue;
                int dollar = entry.indexOf('$');
                String name;
                String url;
                if (dollar > 0) {
                    name = entry.substring(0, dollar).trim();
                    url = entry.substring(dollar + 1).trim();
                } else {
                    name = "第" + (episodes.length() + 1) + "集";
                    url = entry;
                }
                if (!url.isEmpty()) {
                    episodes.put(new JSONObject().put("name", name.isEmpty() ? ("第" + (episodes.length() + 1) + "集") : name).put("url", url));
                }
            }
            if (episodes.length() > 0) {
                lines.put(new JSONObject().put("flag", flag).put("episodes", episodes));
            }
        }
        // For MacCMS sites, stably promote direct-playable media lines (.m3u8/.mp4/etc.) ahead of HTML share wrappers
        // (e.g. "feifan$$$ffm3u8", "liangzi$$$lzm3u8", "hnyun$$$hnm3u8") without disturbing Jar/4K pan line order.
        if (preferDirectMedia && lines.length() > 1) {
            List<JSONObject> direct = new ArrayList<>();
            List<JSONObject> other = new ArrayList<>();
            for (int i = 0; i < lines.length(); i++) {
                JSONObject ln = lines.optJSONObject(i);
                if (ln == null) continue;
                JSONArray eps = ln.optJSONArray("episodes");
                String firstUrl = (eps != null && eps.length() > 0) ? eps.optJSONObject(0).optString("url", "") : "";
                String fl = ln.optString("flag", "").toLowerCase(Locale.ROOT);
                if (TvBoxStandardSite.looksDirectMedia(firstUrl) || fl.contains("m3u8")) {
                    direct.add(ln);
                } else {
                    other.add(ln);
                }
            }
            if (!direct.isEmpty() && !other.isEmpty()) {
                JSONArray sorted = new JSONArray();
                for (JSONObject ln : direct) sorted.put(ln);
                for (JSONObject ln : other) sorted.put(ln);
                return sorted;
            }
        }
        return lines;
    }

    /** Wrap HTTP / localhost / Douban hotlink-protected posters via MainActivity's /tvbox-img proxy
     *  so the strict WebView CSP (img-src 'self' https: data:) displays every TVBox poster reliably. */
    static String wrapPosterUrl(String rawUrl) {
        if (rawUrl == null) return "";
        String u = rawUrl.trim();
        if (u.isEmpty()) return "";
        if (u.startsWith("data:image/")) return u;
        if (u.startsWith("//")) u = "https:" + u;
        // Strip TVBox "@Referer=..." / "@User-Agent=..." / "@Headers=..." suffixes if present
        String referer = "";
        int firstAt = u.indexOf('@');
        if (firstAt > 0) {
            String suffix = u.substring(firstAt);
            u = u.substring(0, firstAt).trim();
            for (String part : suffix.split("@")) {
                if (part.isEmpty()) continue;
                String lowerPart = part.toLowerCase(Locale.ROOT);
                if (lowerPart.startsWith("referer=")) {
                    referer = part.substring(8).trim();
                    break;
                }
            }
        }
        if (u.startsWith("proxy://")) {
            u = TvBoxProxyServer.shared().getProxyBaseUrl() + "?" + u.substring("proxy://".length());
        }
        String lower = u.toLowerCase(Locale.ROOT);
        boolean needsProxy = lower.startsWith("http://") || !referer.isEmpty() || lower.contains("doubanio.com");
        if (!needsProxy) return u;
        try {
            StringBuilder sb = new StringBuilder(MainActivity.ORIGIN).append(TvBoxHook.IMAGE_PROXY_PATH)
                .append("?u=").append(URLEncoder.encode(u, "UTF-8"));
            if (!referer.isEmpty()) sb.append("&r=").append(URLEncoder.encode(referer, "UTF-8"));
            return sb.toString();
        } catch (Exception ignored) {
            return u;
        }
    }

    private static JSONObject requireSite(JSONObject payload, String siteKey) throws IOException {
        JSONObject site = findSiteInPayload(payload, siteKey);
        if (site == null) throw new IOException("未找到站源：" + siteKey);
        return site;
    }

    private static JSONObject findSiteInPayload(JSONObject payload, String siteKey) {
        if (payload == null || siteKey == null) return null;
        JSONArray sites = payload.optJSONArray("sites");
        if (sites == null) return null;
        for (int i = 0; i < sites.length(); i++) {
            JSONObject s = sites.optJSONObject(i);
            if (s != null && siteKey.equals(s.optString("key"))) return s;
        }
        return null;
    }

    private static JSONObject parseSpiderJson(String raw) throws IOException {
        if (raw == null || raw.trim().isEmpty()) return new JSONObject();
        String t = raw.trim();
        try { return new JSONObject(t); }
        catch (JSONException e) {
            int s = t.indexOf('{');
            int end = t.lastIndexOf('}');
            if (s >= 0 && end > s) {
                try { return new JSONObject(t.substring(s, end + 1)); } catch (JSONException ignored) {}
            }
            throw new IOException("站源返回非 JSON 数据");
        }
    }

    private static HashMap<String, String> toHashMap(JSONObject obj) {
        HashMap<String, String> map = new HashMap<>();
        if (obj == null) return map;
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            String v = obj.optString(k, "").trim();
            if (!k.isEmpty() && !v.isEmpty()) map.put(k, v);
        }
        return map;
    }
}
