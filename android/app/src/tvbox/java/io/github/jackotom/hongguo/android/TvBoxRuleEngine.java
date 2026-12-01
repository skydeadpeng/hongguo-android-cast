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
        if (isXyqRule(api, rule)) return xyqHome(rule);
        return xbpqHome(rule);
    }

    static JSONObject category(JSONObject site, String tid, String page, Map<String, String> filters) throws Exception {
        String api = site.optString("api", "").trim();
        if ("csp_AppYsV2".equalsIgnoreCase(api)) return appYsCategory(site, tid, page, filters);
        JSONObject rule = resolveRule(site);
        if (api.toLowerCase(Locale.ROOT).startsWith("csp_xpath")) return xpathCategory(rule, tid, page);
        if (isXyqRule(api, rule)) return xyqCategory(rule, tid, page, filters);
        return xbpqCategory(rule, tid, page, filters);
    }

    static JSONObject search(JSONObject site, String keyword, String page) throws Exception {
        String api = site.optString("api", "").trim();
        if ("csp_AppYsV2".equalsIgnoreCase(api)) return appYsSearch(site, keyword, page);
        JSONObject rule = resolveRule(site);
        if (api.toLowerCase(Locale.ROOT).startsWith("csp_xpath")) return xpathSearch(rule, keyword);
        if (isXyqRule(api, rule)) return xyqSearch(rule, keyword, page);
        return xbpqSearch(rule, keyword, page);
    }

    static JSONObject detail(JSONObject site, String vodId) throws Exception {
        String api = site.optString("api", "").trim();
        if ("csp_AppYsV2".equalsIgnoreCase(api)) return appYsDetail(site, vodId);
        JSONObject rule = resolveRule(site);
        if (api.toLowerCase(Locale.ROOT).startsWith("csp_xpath")) return xpathDetail(rule, vodId);
        if (isXyqRule(api, rule)) return xyqDetail(rule, vodId);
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
        if (isXyqRule(api, rule)) return xyqPlay(rule, flag, id);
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

    private static boolean isXyqRule(String api, JSONObject rule) {
        String lower = api == null ? "" : api.toLowerCase(Locale.ROOT);
        if (lower.contains("xyqhiker") || lower.contains("xyqbiu")) return true;
        return rule != null && (rule.has("分类名称") || rule.has("分类链接") || rule.has("首页推荐链接") || rule.has("分类截取模式"));
    }

    // ---- XYQHiker / XYQBiu Engine ----

    private static JSONObject xyqHome(JSONObject rule) throws Exception {
        JSONArray classes = new JSONArray();
        String namesRaw = rule.optString("分类名称", "").trim();
        String idsRaw = rule.optString("分类名称替换词", "").trim();
        if (!namesRaw.isEmpty()) {
            String[] names = namesRaw.split("&");
            String[] ids = idsRaw.isEmpty() ? names : idsRaw.split("&");
            for (int i = 0; i < names.length; i++) {
                String n = names[i].trim();
                String id = (i < ids.length ? ids[i].trim() : n);
                if (!n.isEmpty() && !id.isEmpty()) {
                    classes.put(new JSONObject().put("type_name", n).put("type_id", id));
                }
            }
        }
        JSONArray list = new JSONArray();
        boolean fetchHome = "1".equals(rule.optString("是否开启获取首页数据", "0"));
        String homeUrl = rule.optString("首页推荐链接", "").trim();
        if (fetchHome && !homeUrl.isEmpty()) {
            try {
                String html = fetchRuleHtml(homeUrl, rule);
                String listArrRule = rule.optString("首页列表数组规则", "").trim();
                String cardArrRule = rule.optString("首页片单列表数组规则", "li").trim();
                Document doc = Jsoup.parse(html, homeUrl);
                Elements containers = listArrRule.isEmpty() ? new Elements(doc) : xyqSelectAll(doc, listArrRule);
                Elements cards = new Elements();
                for (Element c : containers) {
                    if (cardArrRule.isEmpty()) cards.add(c);
                    else cards.addAll(xyqSelectAll(c, cardArrRule));
                }
                list = xyqExtractHtmlCards(cards, homeUrl,
                    rule.optString("首页片单标题", "a&&title"),
                    rule.optString("首页片单链接", "a&&href"),
                    rule.optString("首页片单图片", "img&&data-original||data-src||src"),
                    rule.optString("首页片单副标题", ""),
                    rule.optString("首页片单链接加前缀", ""),
                    rule.optString("首页片单链接加后缀", ""),
                    rule.optString("首页片单图片加前缀", ""));
            } catch (Exception ignored) {
                // Keep classes even if home recommendations fail; UI auto-loads first category
            }
        }
        return new JSONObject().put("class", classes).put("list", list);
    }

    private static JSONObject xyqCategory(JSONObject rule, String tid, String page, Map<String, String> filters) throws Exception {
        String tpl = rule.optString("分类链接", "").trim();
        if (tpl.isEmpty()) throw new IOException("XYQHiker 规则缺少「分类链接」");
        int pgNum = Math.max(1, parseIntSafe(page, 1));
        int startPage = parseIntSafe(rule.optString("分类起始页码", "1"), 1);
        int effectivePg = startPage <= 0 ? (pgNum - 1) : pgNum;
        String url = resolveXyqPagination(tpl, pgNum == 1);
        url = url
            .replace("{cateId}", tid == null ? "" : tid)
            .replace("{catePg}", String.valueOf(effectivePg))
            .replace("{area}", filters == null ? "" : filters.getOrDefault("area", ""))
            .replace("{by}", filters == null ? "" : filters.getOrDefault("by", ""))
            .replace("{class}", filters == null ? "" : filters.getOrDefault("class", ""))
            .replace("{lang}", filters == null ? "" : filters.getOrDefault("lang", ""))
            .replace("{letter}", filters == null ? "" : filters.getOrDefault("letter", ""))
            .replace("{year}", filters == null ? "" : filters.getOrDefault("year", ""));
        String body = fetchRuleHtml(url, rule);
        String mode = rule.optString("分类截取模式", "1").trim();
        JSONArray list;
        if ("0".equals(mode)) {
            list = xyqExtractJsonCards(body, url,
                rule.optString("分类列表数组规则", "list"),
                rule.optString("分类片单标题", "name"),
                rule.optString("分类片单链接", "id"),
                rule.optString("分类片单图片", "pic"),
                rule.optString("分类片单副标题", ""),
                rule.optString("分类片单链接加前缀", ""),
                rule.optString("分类片单链接加后缀", ""),
                rule.optString("分类片单图片加前缀", ""));
        } else {
            Document doc = Jsoup.parse(body, url);
            Elements cards = xyqSelectAll(doc, rule.optString("分类列表数组规则", ""));
            list = xyqExtractHtmlCards(cards, url,
                rule.optString("分类片单标题", "a&&title"),
                rule.optString("分类片单链接", "a&&href"),
                rule.optString("分类片单图片", "img&&data-original||data-src||src"),
                rule.optString("分类片单副标题", ""),
                rule.optString("分类片单链接加前缀", ""),
                rule.optString("分类片单链接加后缀", ""),
                rule.optString("分类片单图片加前缀", ""));
        }
        return new JSONObject()
            .put("page", pgNum)
            .put("pagecount", list.length() >= 8 ? pgNum + 1 : pgNum)
            .put("list", list);
    }

    private static JSONObject xyqSearch(JSONObject rule, String keyword, String page) throws Exception {
        String tpl = firstNonEmpty(rule, "搜索链接", "search_url");
        if (tpl.isEmpty()) throw new IOException("该规则源未配置搜索接口");
        int pgNum = Math.max(1, parseIntSafe(page, 1));
        int startPage = parseIntSafe(rule.optString("搜索起始页码", "1"), 1);
        int effectivePg = startPage <= 0 ? (pgNum - 1) : pgNum;
        String encoded = URLEncoder.encode(keyword == null ? "" : keyword, "UTF-8");
        boolean isPost = tpl.toLowerCase(Locale.ROOT).endsWith(";post");
        if (isPost) tpl = tpl.substring(0, tpl.length() - 5).trim();
        String url = tpl.replace("{wd}", encoded).replace("{SearchPg}", String.valueOf(effectivePg)).replace("{pg}", String.valueOf(effectivePg));
        String postBody = firstNonEmpty(rule, "POST请求数据", "sea_PtBody")
            .replace("{wd}", encoded).replace("{SearchPg}", String.valueOf(effectivePg));

        Map<String, String> hdrs = buildRuleHeaders(rule);
        String searchHdr = rule.optString("搜索请求头参数", "").trim();
        if (!searchHdr.isEmpty()) hdrs.putAll(parseRuleHeaderString(searchHdr));

        TvBoxHttp.Options opt = new TvBoxHttp.Options();
        opt.connectTimeoutMs = 10_000;
        opt.readTimeoutMs = TIMEOUT_MS;
        opt.headers.putAll(hdrs);
        if (isPost) {
            opt.method = "POST";
            opt.body = postBody.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            opt.contentType = "application/x-www-form-urlencoded; charset=utf-8";
        }
        TvBoxHttp.BytesReply reply = TvBoxHttp.fetchBytes(url, opt, () -> true);
        if (reply.code < 200 || reply.code >= 400) throw new IOException("搜索请求失败 HTTP " + reply.code);
        String charset = firstNonEmpty(rule, "网页编码格式", "编码");
        String body = charset.isEmpty() ? reply.text() : reply.text(charset);

        String mode = firstNonEmpty(rule, "搜索截取模式", "search_mode");
        String arrRule = firstNonEmpty(rule, "搜索列表数组规则", "sea_arr_rule");
        String titleRule = firstNonEmpty(rule, "搜索片单标题", "sea_title");
        String linkRule = firstNonEmpty(rule, "搜索片单链接", "sea_url");
        String picRule = firstNonEmpty(rule, "搜索片单图片", "sea_pic");
        String subRule = rule.optString("搜索片单副标题", "");
        String linkPrefix = rule.optString("搜索片单链接加前缀", "");
        String linkSuffix = rule.optString("搜索片单链接加后缀", "");
        String picPrefix = rule.optString("搜索片单图片加前缀", "");

        JSONArray list = "0".equals(mode)
            ? xyqExtractJsonCards(body, url, arrRule, titleRule, linkRule, picRule, subRule, linkPrefix, linkSuffix, picPrefix)
            : xyqExtractHtmlCards(xyqSelectAll(Jsoup.parse(body, url), arrRule), url, titleRule, linkRule, picRule, subRule, linkPrefix, linkSuffix, picPrefix);
        return new JSONObject().put("page", pgNum).put("pagecount", 1).put("list", list);
    }

    private static JSONObject xyqDetail(JSONObject rule, String vodId) throws Exception {
        if ("1".equals(rule.optString("链接是否直接播放", "0"))) {
            String directPrefix = rule.optString("直接播放链接加前缀", "");
            String directSuffix = rule.optString("直接播放链接加后缀", "");
            String playTarget = directPrefix + vodId + directSuffix;
            JSONObject vod = new JSONObject();
            vod.put("vod_id", vodId);
            vod.put("vod_name", rule.optString("规则名", "直连播放"));
            vod.put("vod_play_from", "直连");
            vod.put("vod_play_url", "立即播放$" + playTarget);
            return new JSONObject().put("list", new JSONArray().put(vod));
        }
        String url = resolveRuleUrl(rule, vodId);
        String html = fetchRuleHtml(url, rule);
        Document doc = Jsoup.parse(html, url);

        JSONObject vod = new JSONObject();
        vod.put("vod_id", vodId);
        String title = doc.title();
        vod.put("vod_name", TvBoxStandardSite.stripHtml(title));
        vod.put("type_name", xyqExtractValue(doc, rule.optString("类型详情", ""), url));
        vod.put("vod_year", xyqExtractValue(doc, rule.optString("年代详情", ""), url));
        vod.put("vod_area", xyqExtractValue(doc, rule.optString("地区详情", ""), url));
        vod.put("vod_actor", xyqExtractValue(doc, rule.optString("演员详情", ""), url));
        vod.put("vod_content", xyqExtractValue(doc, rule.optString("简介详情", ""), url));

        List<String> lineNames = new ArrayList<>();
        String lineArrRule = rule.optString("线路列表数组规则", "").trim();
        String lineTitleRule = rule.optString("线路标题", "Text").trim();
        if (!lineArrRule.isEmpty()) {
            for (Element el : xyqSelectAll(doc, lineArrRule)) {
                String n = xyqExtractValue(el, lineTitleRule, url);
                if (!n.isEmpty()) lineNames.add(n);
            }
        }

        List<String> playUrlGroups = new ArrayList<>();
        String playArrRule = rule.optString("播放列表数组规则", "").trim();
        String epArrRule = rule.optString("选集列表数组规则", "a").trim();
        String epTitleRule = rule.optString("选集标题", "a&&Text").trim();
        String epLinkRule = rule.optString("选集链接", "a&&href").trim();
        String linkPrefix = rule.optString("选集链接加前缀", "");
        String linkSuffix = rule.optString("选集链接加后缀", "");
        boolean reverse = "1".equals(rule.optString("是否反转选集序列", "0"));

        Elements groups = !playArrRule.isEmpty() ? xyqSelectAll(doc, playArrRule) : new Elements();
        if (groups.isEmpty()) {
            for (String block : fallbackPlayBlocks(doc)) {
                groups.add(Jsoup.parseBodyFragment(block, url).body());
            }
        }
        for (Element g : groups) {
            Elements epEls = epArrRule.isEmpty() ? g.select("a[href]") : xyqSelectAll(g, epArrRule);
            List<String> eps = new ArrayList<>();
            for (Element ep : epEls) {
                String epTitle = xyqExtractValue(ep, epTitleRule, url);
                String epLink = xyqExtractValue(ep, epLinkRule, "");
                if (epLink.isEmpty()) epLink = ep.attr("href").trim();
                if (epLink.isEmpty()) continue;
                String fullLink = resolveHref(url, linkPrefix + epLink + linkSuffix);
                eps.add((epTitle.isEmpty() ? "播放" : epTitle) + "$" + fullLink);
            }
            if (reverse && eps.size() > 1) java.util.Collections.reverse(eps);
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

    private static JSONObject xyqPlay(JSONObject rule, String flag, String id) throws Exception {
        String rawId = id == null ? "" : id.trim();
        boolean isVideoTag = rawId.contains("#isVideo=true#");
        if (isVideoTag) rawId = rawId.replace("#isVideo=true#", "");
        String playUrl = resolveRuleUrl(rule, rawId);
        JSONObject out = new JSONObject();
        Map<String, String> hdrs = buildRuleHeaders(rule);
        String directHdr = rule.optString("直接播放直链视频请求头", "").trim();
        if (!directHdr.isEmpty()) hdrs.putAll(parseRuleHeaderString(directHdr));
        if (!hdrs.isEmpty()) out.put("header", new JSONObject(hdrs));

        if (isVideoTag || "1".equals(rule.optString("链接是否直接播放", "0")) || TvBoxStandardSite.looksDirectMedia(playUrl)) {
            out.put("parse", 0);
            out.put("url", playUrl);
            return out;
        }
        // Try MacCMS player_aaaa JSON or embedded direct media URL in play page HTML
        try {
            String html = fetchRuleHtml(playUrl, rule);
            String macUrl = extractMacPlayerUrl(html);
            if (!macUrl.isEmpty() && TvBoxStandardSite.looksDirectMedia(macUrl)) {
                out.put("parse", 0);
                out.put("url", macUrl);
                return out;
            }
            String embedded = findEmbeddedMediaUrl(html);
            if (!embedded.isEmpty() && TvBoxStandardSite.looksDirectMedia(embedded)) {
                out.put("parse", 0);
                out.put("url", embedded);
                return out;
            }
        } catch (Exception ignored) {}

        out.put("parse", 1);
        out.put("jx", 0);
        out.put("url", playUrl);
        String match = rule.optString("手动嗅探视频链接关键词", "").trim();
        String exclude = rule.optString("手动嗅探视频链接过滤词", "").trim();
        if (!match.isEmpty()) out.put("sniffMatch", match);
        if (!exclude.isEmpty()) out.put("sniffExclude", exclude);
        return out;
    }

    private static String extractMacPlayerUrl(String html) {
        if (html == null || html.isEmpty()) return "";
        Matcher m = Pattern.compile("player_aaaa\\s*=\\s*(\\{[^<]+\\})").matcher(html);
        if (!m.find()) return "";
        try {
            JSONObject obj = new JSONObject(m.group(1));
            String u = obj.optString("url", "").trim();
            int encrypt = obj.optInt("encrypt", 0);
            if (encrypt == 1) u = java.net.URLDecoder.decode(u, "UTF-8");
            else if (encrypt == 2) u = java.net.URLDecoder.decode(new String(android.util.Base64.decode(u, android.util.Base64.DEFAULT), java.nio.charset.StandardCharsets.UTF_8), "UTF-8");
            return u.replace("\\/", "/");
        } catch (Exception ignored) {
            return "";
        }
    }

    private static JSONArray xyqExtractHtmlCards(Elements cards, String baseUrl, String titleRule, String linkRule,
                                                 String picRule, String subRule, String linkPrefix, String linkSuffix,
                                                 String picPrefix) throws JSONException {
        JSONArray list = new JSONArray();
        if (cards == null) return list;
        for (Element el : cards) {
            String title = TvBoxStandardSite.stripHtml(xyqExtractValue(el, titleRule, ""));
            String link = xyqExtractValue(el, linkRule, "");
            if (title.isEmpty() || link.isEmpty()) continue;
            String pic = xyqExtractValue(el, picRule, "");
            String sub = subRule == null || subRule.isEmpty() ? "" : TvBoxStandardSite.stripHtml(xyqExtractValue(el, subRule, ""));
            JSONObject item = new JSONObject();
            item.put("vod_id", resolveHref(baseUrl, linkPrefix + link + linkSuffix));
            item.put("vod_name", title);
            item.put("vod_pic", pic.isEmpty() ? "" : resolveHref(baseUrl, picPrefix + pic));
            item.put("vod_remarks", sub);
            list.put(item);
            if (list.length() >= 80) break;
        }
        return list;
    }

    private static JSONArray xyqExtractJsonCards(String body, String baseUrl, String arrPath, String titleKey,
                                                 String linkKey, String picKey, String subKey, String linkPrefix,
                                                 String linkSuffix, String picPrefix) throws JSONException {
        JSONArray list = new JSONArray();
        if (body == null || body.trim().isEmpty()) return list;
        String trimmed = body.trim();
        int s = trimmed.indexOf('{');
        int sArr = trimmed.indexOf('[');
        JSONArray arr = null;
        if (sArr >= 0 && (s < 0 || sArr < s)) {
            try { arr = new JSONArray(trimmed.substring(sArr)); } catch (Exception ignored) {}
        }
        if (arr == null && s >= 0) {
            try {
                JSONObject root = new JSONObject(trimmed.substring(s));
                Object cur = root;
                if (arrPath != null && !arrPath.trim().isEmpty()) {
                    for (String seg : arrPath.trim().split("\\.")) {
                        if (cur instanceof JSONObject) cur = ((JSONObject) cur).opt(seg.trim());
                        else { cur = null; break; }
                    }
                }
                if (cur instanceof JSONArray) arr = (JSONArray) cur;
            } catch (Exception ignored) {}
        }
        if (arr == null) return list;
        for (int i = 0; i < arr.length() && list.length() < 80; i++) {
            JSONObject row = arr.optJSONObject(i);
            if (row == null) continue;
            String title = jsonField(row, titleKey);
            String link = jsonField(row, linkKey);
            if (title.isEmpty() || link.isEmpty()) continue;
            String pic = jsonField(row, picKey);
            String sub = subKey == null || subKey.isEmpty() ? "" : jsonField(row, subKey);
            JSONObject item = new JSONObject();
            item.put("vod_id", (linkPrefix.isEmpty() && linkSuffix.isEmpty()) ? link : resolveHref(baseUrl, linkPrefix + link + linkSuffix));
            item.put("vod_name", TvBoxStandardSite.stripHtml(title));
            item.put("vod_pic", pic.isEmpty() ? "" : resolveHref(baseUrl, picPrefix + pic));
            item.put("vod_remarks", TvBoxStandardSite.stripHtml(sub));
            list.put(item);
        }
        return list;
    }

    private static String jsonField(JSONObject obj, String keySpec) {
        if (obj == null || keySpec == null || keySpec.trim().isEmpty()) return "";
        for (String alt : keySpec.split("\\|\\|")) {
            Object cur = obj;
            for (String seg : alt.trim().split("\\.")) {
                if (cur instanceof JSONObject) cur = ((JSONObject) cur).opt(seg.trim());
                else { cur = null; break; }
            }
            if (cur != null && cur != JSONObject.NULL) {
                String v = String.valueOf(cur).trim();
                if (!v.isEmpty()) return v;
            }
        }
        return "";
    }

    private static Elements xyqSelectAll(Element root, String expr) {
        Elements current = new Elements();
        if (root == null || expr == null || expr.trim().isEmpty()) return current;
        current.add(root);
        String[] steps = expr.trim().split("&&");
        for (int i = 0; i < steps.length; i++) {
            String step = steps[i].trim();
            if (step.isEmpty() || "body".equalsIgnoreCase(step)) continue;
            Elements next = new Elements();
            for (Element el : current) {
                next.addAll(xyqSelectSingleStep(el, step));
            }
            current = next;
            if (current.isEmpty()) break;
        }
        return current;
    }

    private static Elements xyqSelectSingleStep(Element root, String rawStep) {
        if (root == null || rawStep == null || rawStep.isEmpty()) return new Elements();
        // Handle XYQHiker comma index suffix: e.g. ".sDes,-1" or "li,0"
        int index = Integer.MIN_VALUE;
        String sel = rawStep.trim();
        int comma = sel.lastIndexOf(',');
        if (comma > 0) {
            String tail = sel.substring(comma + 1).trim();
            if (tail.matches("-?\\d+")) {
                try {
                    index = Integer.parseInt(tail);
                    sel = sel.substring(0, comma).trim();
                } catch (Exception ignored) {}
            }
        }
        String[] excl = sel.split("--");
        String css = excl[0].trim();
        Elements found;
        try {
            found = css.isEmpty() ? new Elements(root) : root.select(css);
        } catch (Exception ignored) {
            return new Elements();
        }
        if (excl.length > 1) {
            for (Element el : found) {
                for (int i = 1; i < excl.length; i++) {
                    try { el.select(excl[i].trim()).remove(); } catch (Exception ignored) {}
                }
            }
        }
        if (index != Integer.MIN_VALUE) {
            int idx = index < 0 ? found.size() + index : index;
            return (idx >= 0 && idx < found.size()) ? new Elements(found.get(idx)) : new Elements();
        }
        return found;
    }

    private static String xyqExtractValue(Element root, String rawRule, String baseUrl) {
        if (root == null || rawRule == null || rawRule.trim().isEmpty()) return "";
        String expr = rawRule.trim();
        // Extract optional [替换:old=>new#old2=>new2] directive
        String replaceSpec = "";
        int repStart = expr.indexOf("[替换:");
        if (repStart >= 0 && expr.endsWith("]")) {
            replaceSpec = expr.substring(repStart + 4, expr.length() - 1);
            expr = expr.substring(0, repStart).trim();
        }
        // Extract optional !strip1!strip2 suffix (e.g. "Text!年代：")
        List<String> strips = new ArrayList<>();
        int bang = expr.indexOf('!');
        if (bang > 0) {
            String stripPart = expr.substring(bang + 1);
            expr = expr.substring(0, bang).trim();
            for (String s : stripPart.split("!")) {
                if (!s.isEmpty()) strips.add(s);
            }
        }
        String[] parts = expr.split("&&");
        Element target = root;
        String attrSpec;
        if (parts.length == 1) {
            attrSpec = parts[0].trim();
        } else {
            attrSpec = parts[parts.length - 1].trim();
            for (int i = 0; i < parts.length - 1 && target != null; i++) {
                String step = parts[i].trim();
                if (step.isEmpty() || "body".equalsIgnoreCase(step)) continue;
                Elements found = xyqSelectSingleStep(target, step);
                target = found.isEmpty() ? null : found.first();
            }
        }
        if (target == null) return "";
        String val = "";
        for (String attrAlt : attrSpec.split("\\|\\|")) {
            String a = attrAlt.trim();
            if (a.isEmpty()) continue;
            if ("Text".equalsIgnoreCase(a)) val = target.text().trim();
            else if ("Html".equalsIgnoreCase(a)) val = target.html();
            else val = target.attr(a).trim();
            if (!val.isEmpty()) break;
        }
        for (String s : strips) val = val.replace(s, "");
        if (!replaceSpec.isEmpty()) {
            for (String pair : replaceSpec.split("#")) {
                String[] kv = pair.split("=>", 2);
                if (kv.length == 2 && !kv[0].isEmpty()) val = val.replace(kv[0], kv[1]);
            }
        }
        val = val.trim();
        if (!val.isEmpty() && baseUrl != null && !baseUrl.isEmpty()
                && (attrSpec.toLowerCase(Locale.ROOT).contains("href") || attrSpec.toLowerCase(Locale.ROOT).contains("src"))) {
            return resolveHref(baseUrl, val);
        }
        return val;
    }

    private static String resolveXyqPagination(String tpl, boolean isFirstPage) {
        int fp = tpl.indexOf("[firstPage=");
        if (fp >= 0) {
            int end = tpl.indexOf(']', fp);
            if (end > fp) {
                String first = tpl.substring(fp + 11, end).trim();
                String other = tpl.substring(0, fp) + tpl.substring(end + 1);
                return isFirstPage && !first.isEmpty() ? first : other;
            }
        }
        return resolveBracketPagination(tpl, isFirstPage ? "1" : "2");
    }

    private static String firstNonEmpty(JSONObject obj, String... keys) {
        if (obj == null) return "";
        for (String k : keys) {
            String v = obj.optString(k, "").trim();
            if (!v.isEmpty()) return v;
        }
        return "";
    }

    private static String fetchRuleHtml(String url, JSONObject rule) throws IOException {
        TvBoxHttp.Options opt = new TvBoxHttp.Options();
        opt.connectTimeoutMs = 10_000;
        opt.readTimeoutMs = TIMEOUT_MS;
        opt.headers.putAll(buildRuleHeaders(rule));
        TvBoxHttp.BytesReply reply = TvBoxHttp.fetchBytes(url, opt, () -> true);
        if (reply.code < 200 || reply.code >= 400) throw new IOException("规则页面请求失败 HTTP " + reply.code);
        String charset = firstNonEmpty(rule, "网页编码格式", "编码");
        return charset.isEmpty() ? reply.text() : reply.text(charset);
    }

    private static Map<String, String> buildRuleHeaders(JSONObject rule) {
        Map<String, String> hdrs = new LinkedHashMap<>();
        hdrs.put("User-Agent", TvBoxHttp.BROWSER_UA);
        String raw = firstNonEmpty(rule, "请求头参数", "请求头");
        if (!raw.isEmpty()) {
            hdrs.putAll(parseRuleHeaderString(raw));
        }
        return hdrs;
    }

    private static Map<String, String> parseRuleHeaderString(String raw) {
        Map<String, String> hdrs = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) return hdrs;
        for (String part : raw.split("#")) {
            String[] kv = part.split("\\$", 2);
            if (kv.length == 2 && !kv[0].trim().isEmpty()) {
                String k = kv[0].trim();
                String v = kv[1].trim();
                if ("手机".equals(v) || "MOBILE_UA".equalsIgnoreCase(v)) v = TvBoxHttp.BROWSER_UA;
                else if ("电脑".equals(v) || "PC_UA".equalsIgnoreCase(v)) v = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
                hdrs.put(k, v);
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
        String base = firstNonEmpty(rule, "主页url", "首页推荐链接", "homeUrl");
        return resolveHref(base, s);
    }

    private static String resolveHref(String baseUrl, String href) {
        if (href == null) return "";
        String h = href.trim();
        if (h.startsWith("http://") || h.startsWith("https://")) return h;
        if (h.startsWith("//")) return "https:" + h;
        if (baseUrl == null || baseUrl.isEmpty()) return h;
        try {
            return URI.create(TvBoxHttp.escapeLooseUri(baseUrl.trim())).resolve(TvBoxHttp.escapeLooseUri(h)).toASCIIString();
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
