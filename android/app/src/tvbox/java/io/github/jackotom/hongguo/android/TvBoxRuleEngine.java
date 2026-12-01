package io.github.jackotom.hongguo.android;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/** Rule-based codeless TVBox site engine backed by Jsoup & regex.
 *  Supports: csp_XBPQ, csp_XYQHiker / csp_XYQBiu, csp_XPath / csp_XPathFilter, and csp_AppYsV2. */
final class TvBoxRuleEngine {
    private static final int TIMEOUT_MS = 18_000;
    private static final Map<String, JSONObject> RULE_CACHE = new ConcurrentHashMap<>();

    private TvBoxRuleEngine() {}

    static void clearCache() { RULE_CACHE.clear(); }

    static JSONObject home(JSONObject site) throws Exception {
        String api = site.optString("api", "").trim();
        if ("csp_AppYsV2".equalsIgnoreCase(api)) return appYsHome(site);
        JSONObject rule = resolveRule(site);
        if (api.toLowerCase(Locale.ROOT).startsWith("csp_xpath")) return xpathHome(rule);
        return xbpqHome(rule);
    }

    static JSONObject category(JSONObject site, String tid, String page, Map<String, String> filters) throws Exception {
        String api = site.optString("api", "").trim();
        if ("csp_AppYsV2".equalsIgnoreCase(api)) return appYsCategory(site, tid, page, filters);
        JSONObject rule = resolveRule(site);
        if (api.toLowerCase(Locale.ROOT).startsWith("csp_xpath")) return xpathCategory(rule, tid, page);
        return xbpqCategory(rule, tid, page, filters);
    }

    static JSONObject search(JSONObject site, String keyword, String page) throws Exception {
        String api = site.optString("api", "").trim();
        if ("csp_AppYsV2".equalsIgnoreCase(api)) return appYsSearch(site, keyword, page);
        JSONObject rule = resolveRule(site);
        if (api.toLowerCase(Locale.ROOT).startsWith("csp_xpath")) return xpathSearch(rule, keyword);
        return xbpqSearch(rule, keyword, page);
    }

    static JSONObject detail(JSONObject site, String vodId) throws Exception {
        String api = site.optString("api", "").trim();
        if ("csp_AppYsV2".equalsIgnoreCase(api)) return appYsDetail(site, vodId);
        JSONObject rule = resolveRule(site);
        if (api.toLowerCase(Locale.ROOT).startsWith("csp_xpath")) return xpathDetail(rule, vodId);
        return xbpqDetail(rule, vodId);
    }

    static JSONObject play(JSONObject site, String flag, String id) throws Exception {
        String api = site.optString("api", "").trim();
        if ("csp_AppYsV2".equalsIgnoreCase(api)) {
            JSONObject out = new JSONObject();
            String playPrefix = site.optString("playUrl", "").trim();
            if (!playPrefix.isEmpty()) {
                out.put("parse", 1);
                out.put("jx", 0);
                out.put("url", playPrefix + id);
            } else {
                boolean direct = TvBoxStandardSite.looksDirectMedia(id);
                out.put("parse", direct ? 0 : 1);
                out.put("jx", direct ? 0 : 1);
                out.put("url", id);
            }
            if (site.optJSONObject("header") != null) out.put("header", site.optJSONObject("header"));
            return out;
        }
        JSONObject rule = resolveRule(site);
        String directPlay = rule.optString("直接播放", "0");
        String freeSniff = rule.optString("免嗅", "0");
        String playUrl = resolveRuleUrl(rule, id);
        JSONObject out = new JSONObject();
        Map<String, String> hdrs = buildRuleHeaders(rule);
        if (!hdrs.isEmpty()) out.put("header", new JSONObject(hdrs));

        if ("1".equals(directPlay) || TvBoxStandardSite.looksDirectMedia(playUrl)) {
            out.put("parse", 0);
            out.put("url", playUrl);
            return out;
        }

        // If 免嗅=1 or 跳转播放链接 is configured, inspect the play page HTML for direct m3u8/mp4
        String jumpRule = rule.optString("跳转播放链接", "");
        if ("1".equals(freeSniff) || !jumpRule.isEmpty()) {
            try {
                String html = fetchRuleHtml(playUrl, rule);
                String extracted = !jumpRule.isEmpty() ? matchBetween(html, jumpRule) : findEmbeddedMediaUrl(html);
                if (extracted != null && !extracted.isEmpty()) {
                    extracted = extracted.replace("\\/", "/");
                    if (TvBoxStandardSite.looksDirectMedia(extracted)) {
                        out.put("parse", 0);
                        out.put("url", extracted);
                        return out;
                    }
                }
            } catch (Exception ignored) {}
        }

        // Fall back to WebView sniffer with rule's sniff hints
        out.put("parse", 1);
        out.put("jx", 0);
        out.put("url", playUrl);
        if (!rule.optString("嗅探词", "").isEmpty()) out.put("sniffMatch", rule.optString("嗅探词", ""));
        if (!rule.optString("过滤词", "").isEmpty()) out.put("sniffExclude", rule.optString("过滤词", ""));
        return out;
    }

    private static JSONObject resolveRule(JSONObject site) throws Exception {
        Object ext = site.opt("ext");
        if (ext instanceof JSONObject) return (JSONObject) ext;
        String extStr = ext == null ? "" : String.valueOf(ext).trim();
        if (extStr.isEmpty()) throw new IOException("规则源缺少 ext 规则配置");
        if (extStr.startsWith("{")) {
            return new JSONObject(TvBoxConfigLoader.stripJsonComments(extStr));
        }
        if (extStr.startsWith("http://") || extStr.startsWith("https://")) {
            JSONObject cached = RULE_CACHE.get(extStr);
            if (cached != null) return cached;
            TvBoxHttp.Options opt = new TvBoxHttp.Options();
            opt.headers.put("User-Agent", TvBoxHttp.CONFIG_UA);
            TvBoxHttp.BytesReply reply = TvBoxHttp.fetchBytesWithMirrors(extStr, opt, () -> true);
            String cleaned = TvBoxConfigLoader.stripJsonComments(reply.text());
            JSONObject parsed = new JSONObject(cleaned);
            if (RULE_CACHE.size() >= 64) RULE_CACHE.clear();
            RULE_CACHE.put(extStr, parsed);
            return parsed;
        }
        throw new IOException("不支持的规则 ext 格式");
    }

    // ---- XBPQ Engine ----

    private static JSONObject xbpqHome(JSONObject rule) throws Exception {
        JSONArray classes = new JSONArray();
        String clsDef = rule.optString("分类", "").trim();
        if (!clsDef.isEmpty()) {
            // Format: "电影$1#电视剧$2#综艺$3"
            for (String part : clsDef.split("#")) {
                String[] kv = part.split("\\$", 2);
                if (kv.length == 2 && !kv[0].trim().isEmpty() && !kv[1].trim().isEmpty()) {
                    classes.put(new JSONObject().put("type_name", kv[0].trim()).put("type_id", kv[1].trim()));
                }
            }
        }
        String homeUrl = rule.optString("主页url", rule.optString("首页", "")).trim();
        JSONArray list = new JSONArray();
        if (!homeUrl.isEmpty()) {
            String html = fetchRuleHtml(homeUrl, rule);
            if (classes.length() == 0) {
                extractXbpqCategoriesFromHtml(html, rule, classes);
            }
            list = extractXbpqCards(html, rule, homeUrl, false);
        }
        return new JSONObject().put("class", classes).put("list", list);
    }

    private static JSONObject xbpqCategory(JSONObject rule, String tid, String page, Map<String, String> filters) throws Exception {
        String tpl = rule.optString("分类url", "").trim();
        if (tpl.isEmpty()) throw new IOException("XBPQ 规则缺少「分类url」");
        String pg = (page == null || page.isEmpty()) ? "1" : page;
        // Take first branch if ';;' separated
        String branch = tpl.split(";;")[0];
        String url = branch
            .replace("{cateId}", tid == null ? "" : tid)
            .replace("{catePg}", pg)
            .replace("{area}", filters == null ? "" : filters.getOrDefault("area", ""))
            .replace("{by}", filters == null ? "" : filters.getOrDefault("by", ""))
            .replace("{class}", filters == null ? "" : filters.getOrDefault("class", ""))
            .replace("{lang}", filters == null ? "" : filters.getOrDefault("lang", ""))
            .replace("{letter}", filters == null ? "" : filters.getOrDefault("letter", ""))
            .replace("{year}", filters == null ? "" : filters.getOrDefault("year", ""));
        // Collapse bracket syntax "[firstPage;otherPage]" -> take firstPage when pg==1 else otherPage
        url = resolveBracketPagination(url, pg);
        String html = fetchRuleHtml(url, rule);
        JSONArray list = extractXbpqCards(html, rule, url, false);
        return new JSONObject()
            .put("page", parseIntSafe(pg, 1))
            .put("pagecount", list.length() >= 8 ? parseIntSafe(pg, 1) + 1 : parseIntSafe(pg, 1))
            .put("list", list);
    }

    private static JSONObject xbpqSearch(JSONObject rule, String keyword, String page) throws Exception {
        String tpl = rule.optString("搜索url", "").trim();
        if (tpl.isEmpty()) {
            String homeUrl = rule.optString("主页url", "");
            if (!homeUrl.isEmpty()) tpl = homeUrl.replaceAll("/+$", "") + "/index.php/vod/search.html?wd={wd}";
            else throw new IOException("该规则源未配置搜索接口");
        }
        String pg = (page == null || page.isEmpty()) ? "1" : page;
        String encoded = URLEncoder.encode(keyword == null ? "" : keyword, "UTF-8");
        String url = resolveRuleUrl(rule, tpl.replace("{wd}", encoded).replace("{pg}", pg));
        String html = fetchRuleHtml(url, rule);
        JSONArray list = extractXbpqCards(html, rule, url, true);
        return new JSONObject().put("page", parseIntSafe(pg, 1)).put("pagecount", 1).put("list", list);
    }

    private static JSONObject xbpqDetail(JSONObject rule, String vodId) throws Exception {
        String url = resolveRuleUrl(rule, vodId);
        String html = fetchRuleHtml(url, rule);
        Document doc = Jsoup.parse(html, url);

        JSONObject vod = new JSONObject();
        vod.put("vod_id", vodId);
        String title = extractRuleField(html, rule.optString("标题", ""));
        if (title.isEmpty()) title = doc.title();
        vod.put("vod_name", TvBoxStandardSite.stripHtml(title));
        vod.put("vod_content", TvBoxStandardSite.stripHtml(extractRuleField(html, rule.optString("简介", ""))));
        vod.put("vod_actor", TvBoxStandardSite.stripHtml(extractRuleField(html, rule.optString("主演", ""))));
        vod.put("vod_director", TvBoxStandardSite.stripHtml(extractRuleField(html, rule.optString("导演", ""))));

        // Extract play line names
        List<String> lineNames = new ArrayList<>();
        String lineArrRule = rule.optString("线路数组", "");
        String lineTitleRule = rule.optString("线路标题", ">&&<");
        if (!lineArrRule.isEmpty()) {
            for (String block : splitBetweenAll(html, lineArrRule)) {
                String n = TvBoxStandardSite.stripHtml(matchBetween(block, lineTitleRule));
                if (!n.isEmpty()) lineNames.add(n);
            }
        }

        // Extract play episode lists
        List<String> playUrlGroups = new ArrayList<>();
        String playArrRule = rule.optString("播放数组", "");
        String playListRule = rule.optString("播放列表", "<a&&/a>");
        String playTitleRule = rule.optString("播放标题", ">&&<");
        String playLinkRule = rule.optString("播放链接", "href=\"&&\"");
        String linkPrefix = rule.optString("播放链接前缀", rule.optString("链接前缀", ""));
        String linkSuffix = rule.optString("播放链接后缀", "");

        List<String> blocks = !playArrRule.isEmpty() ? splitBetweenAll(html, playArrRule) : fallbackPlayBlocks(doc);
        for (String block : blocks) {
            List<String> eps = new ArrayList<>();
            List<String> items = splitBetweenAll(block, playListRule);
            for (String item : items) {
                String epTitle = TvBoxStandardSite.stripHtml(matchBetween(item, playTitleRule));
                String epLink = matchBetween(item, playLinkRule).trim();
                if (epLink.isEmpty()) continue;
                String fullLink = resolveHref(url, linkPrefix + epLink + linkSuffix);
                eps.add((epTitle.isEmpty() ? "播放" : epTitle) + "$" + fullLink);
            }
            if (!eps.isEmpty()) playUrlGroups.add(String.join("#", eps));
        }

        List<String> finalFroms = new ArrayList<>();
        for (int i = 0; i < playUrlGroups.size(); i++) {
            finalFroms.add(i < lineNames.size() && !lineNames.get(i).isEmpty() ? lineNames.get(i) : ("线路" + (i + 1)));
        }
        vod.put("vod_play_from", String.join("$$$", finalFroms));
        vod.put("vod_play_url", String.join("$$$", playUrlGroups));
        return new JSONObject().put("list", new JSONArray().put(vod));
    }

    private static JSONArray extractXbpqCards(String html, JSONObject rule, String baseUrl, boolean isSearch) throws JSONException {
        String arrRule = isSearch && !rule.optString("搜索数组", "").isEmpty()
            ? rule.optString("搜索数组")
            : rule.optString("数组", "");
        String titleRule = isSearch && !rule.optString("搜索标题", "").isEmpty()
            ? rule.optString("搜索标题")
            : rule.optString("标题", "title=\"&&\"");
        String picRule = isSearch && !rule.optString("搜索图片", "").isEmpty()
            ? rule.optString("搜索图片")
            : rule.optString("图片", "data-original=\"&&\"");
        String linkRule = isSearch && !rule.optString("搜索链接", "").isEmpty()
            ? rule.optString("搜索链接")
            : rule.optString("链接", "href=\"&&\"");
        String subRule = isSearch && !rule.optString("搜索副标题", "").isEmpty()
            ? rule.optString("搜索副标题")
            : rule.optString("副标题", "");
        String linkPrefix = isSearch && !rule.optString("搜索链接前缀", "").isEmpty()
            ? rule.optString("搜索链接前缀")
            : rule.optString("链接前缀", "");
        String picPrefix = rule.optString("图片前缀", "");

        JSONArray list = new JSONArray();
        List<String> blocks = !arrRule.isEmpty() ? splitBetweenAll(html, arrRule) : fallbackCardBlocks(html);
        for (String block : blocks) {
            String title = TvBoxStandardSite.stripHtml(matchBetween(block, titleRule));
            String link = matchBetween(block, linkRule).trim();
            if (title.isEmpty() || link.isEmpty()) continue;
            String pic = matchBetween(block, picRule).trim();
            if (pic.isEmpty()) pic = matchBetween(block, "src=\"&&\"").trim();
            String sub = subRule.isEmpty() ? "" : TvBoxStandardSite.stripHtml(matchBetween(block, subRule));
            JSONObject item = new JSONObject();
            item.put("vod_id", resolveHref(baseUrl, linkPrefix + link));
            item.put("vod_name", title);
            item.put("vod_pic", pic.isEmpty() ? "" : resolveHref(baseUrl, picPrefix + pic));
            item.put("vod_remarks", sub);
            list.put(item);
            if (list.length() >= 80) break;
        }
        return list;
    }

    private static void extractXbpqCategoriesFromHtml(String html, JSONObject rule, JSONArray classes) throws JSONException {
        String catArr = rule.optString("分类数组", "");
        if (catArr.isEmpty()) return;
        String nameRule = rule.optString("分类标题", ">&&<");
        String idRule = rule.optString("分类ID", "href=\"&&\"");
        for (String block : splitBetweenAll(html, catArr)) {
            String name = TvBoxStandardSite.stripHtml(matchBetween(block, nameRule));
            String id = matchBetween(block, idRule).trim();
            if (!name.isEmpty() && !id.isEmpty()) {
                classes.put(new JSONObject().put("type_name", name).put("type_id", id));
            }
        }
    }

    // ---- XPath / CSS Rule Engine (simplified Jsoup mapping) ----

    private static JSONObject xpathHome(JSONObject rule) throws Exception {
        JSONArray classes = new JSONArray();
        JSONObject cateManual = rule.optJSONObject("cateManual");
        if (cateManual != null) {
            Iterator<String> keys = cateManual.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                classes.put(new JSONObject().put("type_name", k).put("type_id", cateManual.optString(k, "")));
            }
        }
        String homeUrl = rule.optString("homeUrl", "");
        JSONArray list = new JSONArray();
        if (!homeUrl.isEmpty()) {
            String html = fetchRuleHtml(homeUrl, rule);
            list = extractGenericCardsFromDoc(Jsoup.parse(html, homeUrl), homeUrl);
        }
        return new JSONObject().put("class", classes).put("list", list);
    }

    private static JSONObject xpathCategory(JSONObject rule, String tid, String page) throws Exception {
        String tpl = rule.optString("cateUrl", "");
        if (tpl.isEmpty()) throw new IOException("XPath 规则缺少 cateUrl");
        String pg = (page == null || page.isEmpty()) ? "1" : page;
        String url = tpl.replace("{cateId}", tid == null ? "" : tid).replace("{catePg}", pg);
        String html = fetchRuleHtml(url, rule);
        JSONArray list = extractGenericCardsFromDoc(Jsoup.parse(html, url), url);
        return new JSONObject().put("page", parseIntSafe(pg, 1)).put("pagecount", list.length() >= 8 ? parseIntSafe(pg, 1) + 1 : parseIntSafe(pg, 1)).put("list", list);
    }

    private static JSONObject xpathSearch(JSONObject rule, String keyword) throws Exception {
        String tpl = rule.optString("searchUrl", "");
        if (tpl.isEmpty()) throw new IOException("XPath 规则缺少 searchUrl");
        String url = tpl.replace("{wd}", URLEncoder.encode(keyword == null ? "" : keyword, "UTF-8"));
        String html = fetchRuleHtml(url, rule);
        return new JSONObject().put("list", extractGenericCardsFromDoc(Jsoup.parse(html, url), url));
    }

    private static JSONObject xpathDetail(JSONObject rule, String vodId) throws Exception {
        String prefix = rule.optString("dtUrl", "");
        String url = !prefix.isEmpty() && prefix.contains("{vid}") ? prefix.replace("{vid}", vodId) : resolveRuleUrl(rule, vodId);
        String html = fetchRuleHtml(url, rule);
        Document doc = Jsoup.parse(html, url);
        JSONObject vod = new JSONObject();
        vod.put("vod_id", vodId);
        vod.put("vod_name", doc.title());
        List<String> froms = new ArrayList<>();
        List<String> urls = new ArrayList<>();
        int idx = 1;
        for (String block : fallbackPlayBlocks(doc)) {
            List<String> eps = new ArrayList<>();
            Document frag = Jsoup.parseBodyFragment(block, url);
            for (Element a : frag.select("a[href]")) {
                String href = a.absUrl("href");
                String t = a.text().trim();
                if (!href.isEmpty() && !t.isEmpty()) eps.add(t + "$" + href);
            }
            if (!eps.isEmpty()) {
                froms.add("线路" + (idx++));
                urls.add(String.join("#", eps));
            }
        }
        vod.put("vod_play_from", String.join("$$$", froms));
        vod.put("vod_play_url", String.join("$$$", urls));
        return new JSONObject().put("list", new JSONArray().put(vod));
    }

    // ---- AppYsV2 (MacCMS App API v1.vod / xgapp.php) ----

    private static String requireAppYsBase(JSONObject site) throws IOException {
        Object ext = site.opt("ext");
        String api = (ext == null || ext == JSONObject.NULL) ? "" : String.valueOf(ext).trim();
        if (api.isEmpty()) throw new IOException("AppYsV2 缺少 ext API 地址");
        return api.replaceAll("/+$", "");
    }

    private static JSONObject appYsHome(JSONObject site) throws Exception {
        String base = requireAppYsBase(site);
        String navUrl = base + (base.contains("api.php") ? "/types" : "/nav");
        JSONObject resp = new JSONObject(TvBoxHttp.fetchText(navUrl, TvBoxStandardSite.extractSiteHeaders(site), TIMEOUT_MS));
        JSONArray raw = resp.optJSONArray("data");
        if (raw == null) raw = resp.optJSONArray("list");
        JSONArray classes = new JSONArray();
        if (raw != null) {
            for (int i = 0; i < raw.length(); i++) {
                JSONObject c = raw.optJSONObject(i);
                if (c == null) continue;
                String id = String.valueOf(c.opt("type_id"));
                String name = c.optString("type_name", "");
                if (!id.isEmpty() && !name.isEmpty()) classes.put(new JSONObject().put("type_id", id).put("type_name", name));
            }
        }
        return new JSONObject().put("class", classes).put("list", new JSONArray());
    }

    private static JSONObject appYsCategory(JSONObject site, String tid, String page, Map<String, String> filters) throws Exception {
        String base = requireAppYsBase(site);
        String url = base + "?type=" + URLEncoder.encode(tid == null ? "" : tid, "UTF-8") + "&page=" + (page == null ? "1" : page);
        JSONObject resp = new JSONObject(TvBoxHttp.fetchText(url, TvBoxStandardSite.extractSiteHeaders(site), TIMEOUT_MS));
        JSONObject data = resp.optJSONObject("data");
        JSONArray raw = data != null ? data.optJSONArray("list") : resp.optJSONArray("list");
        return new JSONObject().put("page", parseIntSafe(page, 1)).put("pagecount", parseIntSafe(page, 1) + 1).put("list", TvBoxStandardSite.normalizeVodList(raw));
    }

    private static JSONObject appYsSearch(JSONObject site, String keyword, String page) throws Exception {
        String base = requireAppYsBase(site);
        String url = base + "?wd=" + URLEncoder.encode(keyword == null ? "" : keyword, "UTF-8") + "&page=" + (page == null ? "1" : page);
        JSONObject resp = new JSONObject(TvBoxHttp.fetchText(url, TvBoxStandardSite.extractSiteHeaders(site), TIMEOUT_MS));
        JSONObject data = resp.optJSONObject("data");
        JSONArray raw = data != null ? data.optJSONArray("list") : resp.optJSONArray("list");
        return new JSONObject().put("list", TvBoxStandardSite.normalizeVodList(raw));
    }

    private static JSONObject appYsDetail(JSONObject site, String vodId) throws Exception {
        String base = requireAppYsBase(site);
        String url = base + "/detail?vod_id=" + URLEncoder.encode(vodId, "UTF-8");
        JSONObject resp = new JSONObject(TvBoxHttp.fetchText(url, TvBoxStandardSite.extractSiteHeaders(site), TIMEOUT_MS));
        JSONObject data = resp.optJSONObject("data");
        if (data == null) throw new IOException("影片详情为空");
        JSONArray urls = data.optJSONArray("vod_url_with_player");
        if (urls != null && urls.length() > 0) {
            List<String> froms = new ArrayList<>();
            List<String> groups = new ArrayList<>();
            for (int i = 0; i < urls.length(); i++) {
                JSONObject p = urls.optJSONObject(i);
                if (p == null) continue;
                String name = p.optString("name", p.optString("code", "线路" + (i + 1)));
                String u = p.optString("url", "");
                if (!u.isEmpty()) { froms.add(name); groups.add(u); }
            }
            data.put("vod_play_from", String.join("$$$", froms));
            data.put("vod_play_url", String.join("$$$", groups));
        }
        return new JSONObject().put("list", TvBoxStandardSite.normalizeVodList(new JSONArray().put(data)));
    }

    // ---- Rule text matching helpers ----

    private static String fetchRuleHtml(String url, JSONObject rule) throws IOException {
        TvBoxHttp.Options opt = new TvBoxHttp.Options();
        opt.connectTimeoutMs = 10_000;
        opt.readTimeoutMs = TIMEOUT_MS;
        opt.headers.putAll(buildRuleHeaders(rule));
        TvBoxHttp.BytesReply reply = TvBoxHttp.fetchBytes(url, opt, () -> true);
        if (reply.code < 200 || reply.code >= 400) throw new IOException("规则页面请求失败 HTTP " + reply.code);
        String charset = rule.optString("编码", "").trim();
        return charset.isEmpty() ? reply.text() : reply.text(charset);
    }

    private static Map<String, String> buildRuleHeaders(JSONObject rule) {
        Map<String, String> hdrs = new LinkedHashMap<>();
        hdrs.put("User-Agent", TvBoxHttp.BROWSER_UA);
        String raw = rule.optString("请求头", "").trim();
        if (!raw.isEmpty()) {
            for (String part : raw.split("#")) {
                String[] kv = part.split("\\$", 2);
                if (kv.length == 2 && !kv[0].trim().isEmpty()) {
                    String k = kv[0].trim();
                    String v = kv[1].trim();
                    if ("手机".equals(v)) v = TvBoxHttp.BROWSER_UA;
                    else if ("电脑".equals(v)) v = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
                    hdrs.put(k, v);
                }
            }
        }
        return hdrs;
    }

    static List<String> splitBetweenAll(String source, String ruleExpr) {
        List<String> out = new ArrayList<>();
        if (source == null || source.isEmpty() || ruleExpr == null || ruleExpr.isEmpty()) return out;
        // Support multiple fallback expressions separated by "||"
        for (String expr : ruleExpr.split("\\|\\|")) {
            String[] parts = expr.split("&&", 2);
            if (parts.length != 2) continue;
            String start = parts[0];
            String end = parts[1];
            if (start.isEmpty() || end.isEmpty()) continue;
            int idx = 0;
            while (idx < source.length()) {
                int s = source.indexOf(start, idx);
                if (s < 0) break;
                int contentStart = s + start.length();
                int e = source.indexOf(end, contentStart);
                if (e < 0) break;
                out.add(source.substring(contentStart, e));
                idx = e + end.length();
                if (out.size() >= 200) break;
            }
            if (!out.isEmpty()) break;
        }
        return out;
    }

    static String matchBetween(String source, String ruleExpr) {
        if (source == null || source.isEmpty() || ruleExpr == null || ruleExpr.isEmpty()) return "";
        for (String expr : ruleExpr.split("\\|\\|")) {
            // Support XBPQ chained anchors: "a&&b&&c" advances sequentially past a, then b, then slices up to c.
            String[] parts = expr.split("&&", -1);
            if (parts.length < 2) continue;
            int pos = 0;
            boolean ok = true;
            for (int i = 0; i < parts.length - 1; i++) {
                String anchor = parts[i];
                if (anchor.isEmpty()) continue;
                int idx = source.indexOf(anchor, pos);
                if (idx < 0) { ok = false; break; }
                pos = idx + anchor.length();
            }
            if (!ok) continue;
            String end = parts[parts.length - 1];
            int endIdx = end.isEmpty() ? source.length() : source.indexOf(end, pos);
            if (endIdx < pos) continue;
            String matched = source.substring(pos, endIdx);
            if (!matched.isEmpty()) return matched;
        }
        return "";
    }

    private static String extractRuleField(String html, String ruleExpr) {
        return ruleExpr == null || ruleExpr.isEmpty() ? "" : matchBetween(html, ruleExpr);
    }

    private static String resolveBracketPagination(String url, String pg) {
        int l = url.indexOf('[');
        int r = url.indexOf(']', l + 1);
        if (l >= 0 && r > l) {
            String inner = url.substring(l + 1, r);
            String[] pair = inner.split(";", 2);
            if (pair.length == 2) {
                String chosen = "1".equals(pg) ? pair[0] : pair[1];
                return url.substring(0, l) + chosen + url.substring(r + 1);
            }
        }
        return url;
    }

    private static String resolveRuleUrl(JSONObject rule, String pathOrUrl) {
        if (pathOrUrl == null) return "";
        String s = pathOrUrl.trim();
        if (s.startsWith("http://") || s.startsWith("https://")) return s;
        String base = rule.optString("主页url", rule.optString("homeUrl", "")).trim();
        return resolveHref(base, s);
    }

    private static String resolveHref(String baseUrl, String href) {
        if (href == null) return "";
        String h = href.trim();
        if (h.startsWith("http://") || h.startsWith("https://")) return h;
        if (h.startsWith("//")) return "https:" + h;
        if (baseUrl == null || baseUrl.isEmpty()) return h;
        try {
            return URI.create(baseUrl).resolve(h).toASCIIString();
        } catch (Exception ignored) {
            return h;
        }
    }

    private static List<String> fallbackCardBlocks(String html) {
        List<String> blocks = new ArrayList<>();
        Document doc = Jsoup.parse(html);
        for (Element el : doc.select("a[title][href]")) {
            if (el.selectFirst("img") != null || !el.attr("data-original").isEmpty()) {
                blocks.add(el.outerHtml());
            }
            if (blocks.size() >= 60) break;
        }
        return blocks;
    }

    private static List<String> fallbackPlayBlocks(Document doc) {
        List<String> blocks = new ArrayList<>();
        for (Element ul : doc.select("ul.stui-content__playlist, ul.myui-content__list, div.module-play-list, ul.playlist, div.play-list")) {
            blocks.add(ul.outerHtml());
        }
        if (blocks.isEmpty()) {
            for (Element ul : doc.select("ul")) {
                Elements links = ul.select("a[href]");
                if (links.size() >= 2 && links.size() <= 500) {
                    String sample = links.first().attr("href").toLowerCase(Locale.ROOT);
                    if (sample.contains("play") || sample.contains("vod")) blocks.add(ul.outerHtml());
                }
            }
        }
        return blocks;
    }

    private static JSONArray extractGenericCardsFromDoc(Document doc, String baseUrl) throws JSONException {
        JSONArray out = new JSONArray();
        for (Element a : doc.select("a[href]")) {
            String href = a.absUrl("href");
            String title = a.attr("title").trim();
            Element img = a.selectFirst("img");
            if (title.isEmpty() && img != null) title = img.attr("alt").trim();
            if (title.isEmpty()) title = a.text().trim();
            String pic = img != null ? (img.hasAttr("data-original") ? img.absUrl("data-original") : img.absUrl("src")) : "";
            if (pic.isEmpty() && a.hasAttr("data-original")) pic = resolveHref(baseUrl, a.attr("data-original"));
            if (!href.isEmpty() && !title.isEmpty() && !pic.isEmpty()) {
                out.put(new JSONObject().put("vod_id", href).put("vod_name", title).put("vod_pic", pic).put("vod_remarks", ""));
                if (out.length() >= 60) break;
            }
        }
        return out;
    }

    private static String findEmbeddedMediaUrl(String html) {
        if (html == null) return "";
        Pattern p = Pattern.compile("(https?:\\\\?/\\\\?/[^\"'\\s<>]+\\.(?:m3u8|mp4)(?:\\?[^\"'\\s<>]*)?)", Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(html);
        return m.find() ? m.group(1).replace("\\/", "/") : "";
    }

    private static int parseIntSafe(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception ignored) { return def; }
    }
}
