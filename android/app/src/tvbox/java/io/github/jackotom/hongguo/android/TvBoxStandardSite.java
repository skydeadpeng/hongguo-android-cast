package io.github.jackotom.hongguo.android;

import android.util.Base64;
import android.util.Xml;
import java.io.IOException;
import java.io.StringReader;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

/** Executes TVBox standard HTTP sites:
 *  - type 0: MacCMS XML collection API
 *  - type 1: MacCMS JSON collection API
 *  - type 4: Remote HTTP spider service (CatVod/TVBox remote server protocol) */
final class TvBoxStandardSite {
    private static final int TIMEOUT_MS = 18_000;
    private static final ExecutorService HOME_DETAIL_POOL = new ThreadPoolExecutor(
        0, 6, 30L, TimeUnit.SECONDS, new SynchronousQueue<>(), r -> {
            Thread t = new Thread(r, "tvbox-maccms-home");
            t.setDaemon(true);
            return t;
        }
    );

    private TvBoxStandardSite() {}

    /** Fast single-request health probe for MacCMS JSON sites (verifies live non-empty catalog). */
    static int probeMacCmsJson(JSONObject site, int timeoutMs) throws Exception {
        String api = site.optString("api", "").trim();
        if (api.isEmpty()) throw new IOException("地址为空");
        Map<String, String> headers = extractSiteHeaders(site);
        String url = appendParams(api, mapOf("ac", "detail", "pg", "1"));
        JSONObject resp = parseJsonObject(TvBoxHttp.fetchText(url, headers, timeoutMs));
        JSONArray list = resp.optJSONArray("list");
        if (list != null && list.length() > 0) return list.length();
        throw new IOException("无影片");
    }

    static JSONObject home(JSONObject site) throws Exception {
        int type = site.optInt("type", 1);
        String api = site.optString("api", "").trim();
        if (api.isEmpty()) throw new IOException("站点 API 地址为空");
        Map<String, String> headers = extractSiteHeaders(site);
        if (type == 4) {
            String url = appendParams(api, mapOf("filter", "true"));
            return parseJsonObject(TvBoxHttp.fetchText(url, headers, TIMEOUT_MS));
        }
        if (type == 0) {
            String xml = TvBoxHttp.fetchText(api, headers, TIMEOUT_MS);
            return filterCategories(parseMacCmsXml(xml, false), site);
        }
        // type 1: MacCMS JSON — fetch ac=list (categories) and ac=detail&pg=1 (first page covers) in parallel.
        // Avoid CompletableFuture (added in API 24) so Android 5.0–6.0 (API 21–23) tvNative runs natively.
        String listUrl = appendParams(api, mapOf("ac", "list"));
        String detailUrl = appendParams(api, mapOf("ac", "detail", "pg", "1"));
        Future<JSONObject> detailFuture = null;
        try {
            detailFuture = HOME_DETAIL_POOL.submit(() -> {
                try {
                    return parseJsonObject(TvBoxHttp.fetchText(detailUrl, headers, TIMEOUT_MS));
                } catch (Exception ignored) {
                    try {
                        String videoUrl = appendParams(api, mapOf("ac", "videolist", "pg", "1"));
                        return parseJsonObject(TvBoxHttp.fetchText(videoUrl, headers, TIMEOUT_MS));
                    } catch (Exception ignored2) {
                        return null;
                    }
                }
            });
        } catch (RuntimeException ignored) {
            detailFuture = null;
        }
        JSONObject listResp = null;
        IOException listErr = null;
        try {
            listResp = parseJsonObject(TvBoxHttp.fetchText(listUrl, headers, TIMEOUT_MS));
        } catch (IOException e) {
            listErr = e;
        }
        JSONObject detailResp = null;
        if (detailFuture != null) {
            try {
                detailResp = detailFuture.get(TIMEOUT_MS + 2000L, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
                detailFuture.cancel(true);
            }
        } else {
            try {
                detailResp = parseJsonObject(TvBoxHttp.fetchText(detailUrl, headers, TIMEOUT_MS));
            } catch (Exception ignored) {}
        }
        if (listResp == null && detailResp == null) {
            throw listErr != null ? listErr : new IOException("采集站首页加载失败");
        }
        JSONObject out = new JSONObject();
        JSONArray classes = listResp != null ? listResp.optJSONArray("class") : null;
        if ((classes == null || classes.length() == 0) && detailResp != null) classes = detailResp.optJSONArray("class");
        out.put("class", filterCategoriesArray(classes, site));
        JSONArray detailList = detailResp != null ? detailResp.optJSONArray("list") : null;
        JSONArray fallbackList = listResp != null ? listResp.optJSONArray("list") : null;
        out.put("list", normalizeVodList((detailList != null && detailList.length() > 0) ? detailList : fallbackList));
        return out;
    }

    static JSONObject category(JSONObject site, String tid, String page, Map<String, String> filters) throws Exception {
        int type = site.optInt("type", 1);
        String api = site.optString("api", "").trim();
        Map<String, String> headers = extractSiteHeaders(site);
        String pg = (page == null || page.isEmpty()) ? "1" : page;
        if (type == 4) {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("ac", "detail");
            params.put("t", tid == null ? "" : tid);
            params.put("pg", pg);
            if (filters != null && !filters.isEmpty()) {
                JSONObject extObj = new JSONObject();
                for (Map.Entry<String, String> e : filters.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && !e.getValue().isEmpty()) {
                        extObj.put(e.getKey(), e.getValue());
                    }
                }
                if (extObj.length() > 0) {
                    params.put("ext", Base64.encodeToString(extObj.toString().getBytes(StandardCharsets.UTF_8), Base64.URL_SAFE | Base64.NO_WRAP));
                }
            }
            return parseJsonObject(TvBoxHttp.fetchText(appendParams(api, params), headers, TIMEOUT_MS));
        }
        if (type == 0) {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("ac", "videolist");
            if (tid != null && !tid.isEmpty()) params.put("t", tid);
            params.put("pg", pg);
            return parseMacCmsXml(TvBoxHttp.fetchText(appendParams(api, params), headers, TIMEOUT_MS), true);
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("ac", "detail");
        if (tid != null && !tid.isEmpty()) params.put("t", tid);
        params.put("pg", pg);
        JSONObject resp = parseJsonObject(TvBoxHttp.fetchText(appendParams(api, params), headers, TIMEOUT_MS));
        JSONObject out = new JSONObject();
        out.put("page", resp.optInt("page", parseInt(pg, 1)));
        out.put("pagecount", resp.optInt("pagecount", 1));
        out.put("list", normalizeVodList(resp.optJSONArray("list")));
        return out;
    }

    static JSONObject search(JSONObject site, String keyword, String page) throws Exception {
        int type = site.optInt("type", 1);
        String api = site.optString("api", "").trim();
        Map<String, String> headers = extractSiteHeaders(site);
        String pg = (page == null || page.isEmpty()) ? "1" : page;
        if (type == 4) {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("wd", keyword == null ? "" : keyword);
            params.put("quick", "false");
            params.put("pg", pg);
            return parseJsonObject(TvBoxHttp.fetchText(appendParams(api, params), headers, TIMEOUT_MS));
        }
        if (type == 0) {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("wd", keyword == null ? "" : keyword);
            params.put("pg", pg);
            JSONObject raw = parseMacCmsXml(TvBoxHttp.fetchText(appendParams(api, params), headers, TIMEOUT_MS), false);
            JSONArray list = raw.optJSONArray("list");
            if (list != null && list.length() > 0 && needsDetailCover(list)) {
                String ids = joinVodIds(list, 20);
                if (!ids.isEmpty()) {
                    try {
                        return parseMacCmsXml(TvBoxHttp.fetchText(appendParams(api, mapOf("ac", "videolist", "ids", ids)), headers, TIMEOUT_MS), true);
                    } catch (Exception ignored) {}
                }
            }
            return raw;
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("ac", "detail");
        params.put("wd", keyword == null ? "" : keyword);
        params.put("pg", pg);
        JSONObject resp = parseJsonObject(TvBoxHttp.fetchText(appendParams(api, params), headers, TIMEOUT_MS));
        return new JSONObject()
            .put("page", resp.optInt("page", 1))
            .put("pagecount", resp.optInt("pagecount", 1))
            .put("list", normalizeVodList(resp.optJSONArray("list")));
    }

    static JSONObject detail(JSONObject site, String vodId) throws Exception {
        int type = site.optInt("type", 1);
        String api = site.optString("api", "").trim();
        Map<String, String> headers = extractSiteHeaders(site);
        if (type == 4) {
            return parseJsonObject(TvBoxHttp.fetchText(appendParams(api, mapOf("ac", "detail", "ids", vodId)), headers, TIMEOUT_MS));
        }
        if (type == 0) {
            return parseMacCmsXml(TvBoxHttp.fetchText(appendParams(api, mapOf("ac", "videolist", "ids", vodId)), headers, TIMEOUT_MS), true);
        }
        JSONObject resp = parseJsonObject(TvBoxHttp.fetchText(appendParams(api, mapOf("ac", "detail", "ids", vodId)), headers, TIMEOUT_MS));
        return new JSONObject().put("list", normalizeVodList(resp.optJSONArray("list")));
    }

    static JSONObject play(JSONObject site, String flag, String id, JSONArray vipFlags) throws Exception {
        int type = site.optInt("type", 1);
        String api = site.optString("api", "").trim();
        if (type == 4) {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("play", id == null ? "" : id);
            params.put("flag", flag == null ? "" : flag);
            return parseJsonObject(TvBoxHttp.fetchText(appendParams(api, params), extractSiteHeaders(site), TIMEOUT_MS));
        }
        // type 0 / type 1: id is directly the episode URL (or requires playUrl/parse if not direct video)
        String playUrlPrefix = site.optString("playUrl", "").trim();
        JSONObject out = new JSONObject();
        if (!playUrlPrefix.isEmpty()) {
            out.put("parse", 1);
            out.put("jx", 0);
            out.put("url", playUrlPrefix + id);
        } else if (looksDirectMedia(id)) {
            out.put("parse", 0);
            out.put("jx", 0);
            out.put("url", id);
        } else {
            out.put("parse", 1);
            out.put("jx", 1);
            out.put("url", id);
        }
        if (site.optJSONObject("header") != null) out.put("header", site.optJSONObject("header"));
        return out;
    }

    static boolean looksDirectMedia(String url) {
        if (url == null) return false;
        String lower = url.trim().toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false;
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        return path.endsWith(".m3u8") || path.endsWith(".mp4") || path.endsWith(".flv")
            || path.endsWith(".mkv") || path.endsWith(".ts") || path.endsWith(".mpd")
            || path.endsWith(".webm") || lower.contains(".m3u8?") || lower.contains(".mp4?");
    }

    static JSONObject parseMacCmsXml(String xml, boolean detailMode) throws Exception {
        JSONArray classes = new JSONArray();
        JSONArray list = new JSONArray();
        int page = 1;
        int pagecount = 1;

        XmlPullParser parser = Xml.newPullParser();
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
        parser.setInput(new StringReader(xml == null ? "" : xml.trim()));

        JSONObject currentVod = null;
        List<String> playFroms = new ArrayList<>();
        List<String> playUrls = new ArrayList<>();
        String currentDdFlag = "";

        int event = parser.getEventType();
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                String tag = parser.getName();
                if ("list".equalsIgnoreCase(tag)) {
                    page = parseInt(parser.getAttributeValue(null, "page"), 1);
                    pagecount = parseInt(parser.getAttributeValue(null, "pagecount"), 1);
                } else if ("ty".equalsIgnoreCase(tag)) {
                    String tid = parser.getAttributeValue(null, "id");
                    String tname = safeNextText(parser).trim();
                    if (tid != null && !tid.isEmpty() && !tname.isEmpty()) {
                        classes.put(new JSONObject().put("type_id", tid).put("type_name", tname));
                    }
                } else if ("video".equalsIgnoreCase(tag)) {
                    currentVod = new JSONObject();
                    playFroms.clear();
                    playUrls.clear();
                } else if (currentVod != null) {
                    if ("id".equalsIgnoreCase(tag)) currentVod.put("vod_id", safeNextText(parser).trim());
                    else if ("name".equalsIgnoreCase(tag)) currentVod.put("vod_name", safeNextText(parser).trim());
                    else if ("type".equalsIgnoreCase(tag)) currentVod.put("type_name", safeNextText(parser).trim());
                    else if ("pic".equalsIgnoreCase(tag)) currentVod.put("vod_pic", safeNextText(parser).trim());
                    else if ("note".equalsIgnoreCase(tag)) currentVod.put("vod_remarks", safeNextText(parser).trim());
                    else if ("year".equalsIgnoreCase(tag)) currentVod.put("vod_year", safeNextText(parser).trim());
                    else if ("area".equalsIgnoreCase(tag)) currentVod.put("vod_area", safeNextText(parser).trim());
                    else if ("lang".equalsIgnoreCase(tag)) currentVod.put("vod_lang", safeNextText(parser).trim());
                    else if ("actor".equalsIgnoreCase(tag)) currentVod.put("vod_actor", safeNextText(parser).trim());
                    else if ("director".equalsIgnoreCase(tag)) currentVod.put("vod_director", safeNextText(parser).trim());
                    else if ("des".equalsIgnoreCase(tag)) currentVod.put("vod_content", stripHtml(safeNextText(parser)));
                    else if ("dd".equalsIgnoreCase(tag)) {
                        currentDdFlag = parser.getAttributeValue(null, "flag");
                        if (currentDdFlag == null || currentDdFlag.isEmpty()) currentDdFlag = "线路" + (playFroms.size() + 1);
                        String urls = safeNextText(parser).trim();
                        if (!urls.isEmpty()) {
                            playFroms.add(currentDdFlag);
                            playUrls.add(urls);
                        }
                    }
                }
            } else if (event == XmlPullParser.END_TAG) {
                if ("video".equalsIgnoreCase(parser.getName()) && currentVod != null) {
                    if (!playFroms.isEmpty()) {
                        currentVod.put("vod_play_from", String.join("$$$", playFroms));
                        currentVod.put("vod_play_url", String.join("$$$", playUrls));
                    }
                    if (!currentVod.optString("vod_id", "").isEmpty()) {
                        list.put(currentVod);
                    }
                    currentVod = null;
                }
            }
            event = parser.next();
        }

        JSONObject out = new JSONObject();
        out.put("class", classes);
        out.put("page", page);
        out.put("pagecount", pagecount);
        out.put("list", list);
        return out;
    }

    private static String safeNextText(XmlPullParser parser) {
        try {
            String t = parser.nextText();
            return t == null ? "" : t;
        } catch (Exception ignored) {
            return "";
        }
    }

    private static JSONObject filterCategories(JSONObject result, JSONObject site) throws JSONException {
        result.put("class", filterCategoriesArray(result.optJSONArray("class"), site));
        return result;
    }

    static JSONArray filterCategoriesArray(JSONArray classes, JSONObject site) throws JSONException {
        if (classes == null) return new JSONArray();
        JSONArray allowed = site == null ? null : site.optJSONArray("categories");
        if (allowed == null || allowed.length() == 0) {
            if (site != null && site.optBoolean("cleanCategories", false)) {
                JSONArray cleaned = new JSONArray();
                for (int i = 0; i < classes.length(); i++) {
                    JSONObject c = classes.optJSONObject(i);
                    if (c == null) continue;
                    String n = c.optString("type_name", "").trim();
                    if (n.isEmpty() || isAdultCategoryName(n)) continue;
                    cleaned.put(c);
                }
                return cleaned.length() > 0 ? cleaned : classes;
            }
            return classes;
        }
        List<String> order = new ArrayList<>();
        Set<String> allowSet = new HashSet<>();
        for (int i = 0; i < allowed.length(); i++) {
            String n = allowed.optString(i, "").trim();
            if (!n.isEmpty()) { order.add(n); allowSet.add(n); }
        }
        Map<String, JSONObject> byName = new LinkedHashMap<>();
        for (int i = 0; i < classes.length(); i++) {
            JSONObject c = classes.optJSONObject(i);
            if (c == null) continue;
            String n = c.optString("type_name", "").trim();
            if (allowSet.contains(n)) byName.put(n, c);
        }
        JSONArray out = new JSONArray();
        for (String n : order) {
            JSONObject c = byName.get(n);
            if (c != null) out.put(c);
        }
        return out.length() > 0 ? out : classes;
    }

    private static boolean isAdultCategoryName(String name) {
        if (name == null || name.isEmpty()) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("伦理") || lower.contains("论理") || lower.contains("福利")
            || lower.contains("色情") || lower.contains("成人") || lower.contains("里番")
            || lower.contains("写真") || lower.contains("午夜") || lower.contains("情色")
            || lower.contains("av解说") || lower.contains("三级");
    }

    static JSONArray normalizeVodList(JSONArray raw) throws JSONException {
        JSONArray out = new JSONArray();
        if (raw == null) return out;
        for (int i = 0; i < raw.length(); i++) {
            JSONObject row = raw.optJSONObject(i);
            if (row == null) continue;
            JSONObject item = new JSONObject();
            item.put("vod_id", String.valueOf(row.opt("vod_id") == null ? "" : row.opt("vod_id")));
            item.put("vod_name", stripHtml(row.optString("vod_name", "")));
            item.put("vod_pic", row.optString("vod_pic", "").trim());
            item.put("vod_remarks", stripHtml(row.optString("vod_remarks", "")));
            item.put("type_name", row.optString("type_name", ""));
            item.put("vod_year", row.optString("vod_year", ""));
            item.put("vod_area", row.optString("vod_area", ""));
            item.put("vod_actor", stripHtml(row.optString("vod_actor", "")));
            item.put("vod_director", stripHtml(row.optString("vod_director", "")));
            item.put("vod_content", stripHtml(row.optString("vod_content", row.optString("vod_blurb", ""))));
            if (row.has("vod_play_from")) item.put("vod_play_from", row.optString("vod_play_from", ""));
            if (row.has("vod_play_url")) item.put("vod_play_url", row.optString("vod_play_url", ""));
            if (row.has("vod_tag")) item.put("vod_tag", row.optString("vod_tag", ""));
            if (!item.optString("vod_id").isEmpty()) out.put(item);
        }
        return out;
    }

    private static boolean needsDetailCover(JSONArray list) {
        for (int i = 0; i < Math.min(3, list.length()); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item != null && !item.optString("vod_pic", "").isEmpty()) return false;
        }
        return true;
    }

    private static String joinVodIds(JSONArray list, int limit) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(limit, list.length()); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("vod_id", "").trim();
            if (id.isEmpty()) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(id);
        }
        return sb.toString();
    }

    static Map<String, String> extractSiteHeaders(JSONObject site) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("User-Agent", TvBoxHttp.BROWSER_UA);
        JSONObject hdr = site == null ? null : site.optJSONObject("header");
        if (hdr != null) {
            Iterator<String> keys = hdr.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                String v = hdr.optString(k, "").trim();
                if (!v.isEmpty()) out.put(k, v);
            }
        }
        return out;
    }

    static String appendParams(String base, Map<String, String> params) {
        if (params == null || params.isEmpty()) return base;
        int qIdx = base.indexOf('?');
        String basePath = qIdx >= 0 ? base.substring(0, qIdx) : base;
        Map<String, String> merged = new LinkedHashMap<>();
        if (qIdx >= 0 && qIdx + 1 < base.length()) {
            for (String pair : base.substring(qIdx + 1).split("&")) {
                if (pair.isEmpty()) continue;
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    String k = pair.substring(0, eq);
                    String v = pair.substring(eq + 1);
                    if (!params.containsKey(k)) merged.put(k, v);
                }
            }
        }
        StringBuilder sb = new StringBuilder(basePath);
        boolean hasQuery = false;
        for (Map.Entry<String, String> e : merged.entrySet()) {
            sb.append(hasQuery ? '&' : '?');
            hasQuery = true;
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) continue;
            sb.append(hasQuery ? '&' : '?');
            hasQuery = true;
            try {
                sb.append(URLEncoder.encode(e.getKey(), "UTF-8")).append('=').append(URLEncoder.encode(e.getValue(), "UTF-8"));
            } catch (Exception ignored) {}
        }
        return sb.toString();
    }

    private static Map<String, String> mapOf(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    private static JSONObject parseJsonObject(String text) throws IOException {
        if (text == null || text.trim().isEmpty()) throw new IOException("站点返回空响应");
        String t = text.trim();
        if (t.startsWith("\uFEFF")) t = t.substring(1).trim();
        try {
            return new JSONObject(t);
        } catch (JSONException e) {
            int s = t.indexOf('{');
            int end = t.lastIndexOf('}');
            if (s >= 0 && end > s) {
                try { return new JSONObject(t.substring(s, end + 1)); } catch (JSONException ignored) {}
            }
            throw new IOException("站点 JSON 响应解析失败");
        }
    }

    static String stripHtml(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.replaceAll("<[^>]*>", " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replaceAll("\\s+", " ")
            .trim();
    }

    private static int parseInt(String s, int def) {
        if (s == null) return def;
        try { return Integer.parseInt(s.trim()); } catch (Exception ignored) { return def; }
    }
}
