package io.github.jackotom.hongguo.android;

import android.content.Context;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** Resolves TVBox play responses through configured "parses" (type 1 JSON / type 0 WebView sniff),
 *  site playUrl / direct sniffing, m3u8 ad-rule extraction, and wraps the final stream via TvBoxProxyServer. */
final class TvBoxParserResolver {
    static final class ResolvedStream {
        final String originalUrl;
        final String playbackUrl;
        final Map<String, String> headers;
        final List<SubtitleTrack> subtitles;
        final String usedParseName;
        final String danmakuUrl;

        ResolvedStream(String originalUrl, String playbackUrl, Map<String, String> headers,
                       List<SubtitleTrack> subtitles, String usedParseName) {
            this(originalUrl, playbackUrl, headers, subtitles, usedParseName, "");
        }

        ResolvedStream(String originalUrl, String playbackUrl, Map<String, String> headers,
                       List<SubtitleTrack> subtitles, String usedParseName, String danmakuUrl) {
            this.originalUrl = originalUrl;
            this.playbackUrl = playbackUrl;
            this.headers = headers;
            this.subtitles = subtitles;
            this.usedParseName = usedParseName == null ? "" : usedParseName;
            this.danmakuUrl = danmakuUrl == null ? "" : danmakuUrl;
        }
    }

    static final class SubtitleTrack {
        final String url;
        final String name;
        final String lang;
        final String format;
        SubtitleTrack(String url, String name, String lang, String format) {
            this.url = url;
            this.name = name;
            this.lang = lang;
            this.format = format;
        }
    }

    private TvBoxParserResolver() {}

    static ResolvedStream resolve(Context context, JSONObject configPayload, JSONObject site,
                                  String flag, JSONObject rawPlayResult, String preferredParseName) throws Exception {
        if (rawPlayResult == null) throw new IOException("站点未返回播放信息");
        String url = rawPlayResult.optString("url", "").trim();
        // Some spiders return url as a JSONArray ["画质1","url1","画质2","url2"]
        if (url.isEmpty() || url.startsWith("[")) {
            JSONArray urlArr = rawPlayResult.optJSONArray("url");
            if (urlArr != null && urlArr.length() >= 2) {
                url = urlArr.optString(1, "").trim();
            }
        }
        if (url.isEmpty()) throw new IOException("未解析到有效播放地址");

        Map<String, String> headers = parseHeaderField(rawPlayResult.opt("header"));
        List<SubtitleTrack> subs = parseSubtitles(rawPlayResult);
        String danmakuUrl = extractDanmakuUrl(rawPlayResult);
        List<String> adHosts = toStringList(configPayload == null ? null : configPayload.optJSONArray("ads"));

        int parseFlag = rawPlayResult.optInt("parse", 0);
        int jxFlag = rawPlayResult.optInt("jx", 0);
        String clickJs = rawPlayResult.optString("click", site == null ? "" : site.optString("click", ""));
        String sniffMatch = rawPlayResult.optString("sniffMatch", "");
        String sniffExclude = rawPlayResult.optString("sniffExclude", "");
        String usedParse = "";

        // Handle "proxy://..." shorthand returned by some spiders
        if (url.startsWith("proxy://")) {
            url = TvBoxProxyServer.shared().getProxyBaseUrl() + "?" + url.substring("proxy://".length());
            parseFlag = 0;
            jxFlag = 0;
        }

        // 1. If jx=1 or parse=1 + VIP/official flag, try configured "parses" first
        boolean needParse = (parseFlag == 1 || jxFlag == 1 || isVipFlag(flag, configPayload));
        if (needParse && !TvBoxStandardSite.looksDirectMedia(url)) {
            List<JSONObject> candidateParses = pickParses(configPayload, flag, preferredParseName);
            boolean resolvedByParse = false;
            for (JSONObject p : candidateParses) {
                String pName = p.optString("name", "");
                int pType = p.optInt("type", 0);
                String pUrl = p.optString("url", "").trim();
                if (pUrl.isEmpty()) continue;
                try {
                    if (pType == 1) {
                        // JSON parser API
                        JSONObject parsed = callJsonParse(p, url);
                        String realUrl = parsed.optString("url", "").trim();
                        if (!realUrl.isEmpty() && (realUrl.startsWith("http://") || realUrl.startsWith("https://"))) {
                            url = realUrl;
                            headers.putAll(parseHeaderField(parsed.opt("header")));
                            usedParse = pName;
                            resolvedByParse = true;
                            break;
                        }
                    } else if (pType == 0) {
                        // Web parser -> headless WebView sniff
                        String fullPage = pUrl + URLEncoder.encode(url, "UTF-8");
                        TvBoxSniffer.Result sniffed = TvBoxSniffer.sniff(context, fullPage, headers, adHosts, sniffMatch, sniffExclude, clickJs, 12_000L);
                        url = sniffed.url;
                        headers.putAll(sniffed.headers);
                        usedParse = pName;
                        resolvedByParse = true;
                        break;
                    }
                } catch (Exception ignored) {
                    // Try next parser
                }
            }
            // 2. Fallback: direct WebView sniff on the play URL itself
            if (!resolvedByParse && !TvBoxStandardSite.looksDirectMedia(url)) {
                TvBoxSniffer.Result sniffed = TvBoxSniffer.sniff(context, url, headers, adHosts, sniffMatch, sniffExclude, clickJs, 12_000L);
                url = sniffed.url;
                headers.putAll(sniffed.headers);
                usedParse = "直嗅";
            }
        }

        // Normalize scheme-relative URL
        if (url.startsWith("//")) url = "https:" + url;

        // Collect m3u8 ad-filter regex patterns matching this URL's host from config "rules"
        List<Pattern> adPatterns = collectAdPatterns(configPayload, url);

        // Always route playback through TvBoxProxyServer (/media/<sid>/...) so:
        // - Cleartext http:// URLs (including 302 redirects from /proxy?do=...) work under usesCleartextTraffic="false"
        // - Custom headers / UA / Referer / Cookie are injected reliably
        // - HLS playlists receive ad filtering & relative segment rewriting
        TvBoxProxyServer proxy = TvBoxProxyServer.shared();
        String playbackUrl = proxy.registerMediaUrl(url, headers, adPatterns);

        // Route external subtitle URLs through the local proxy as well so http:// or header-protected
        // subtitles load reliably under global usesCleartextTraffic="false".
        List<SubtitleTrack> proxiedSubs = new ArrayList<>(subs.size());
        for (SubtitleTrack sub : subs) {
            if (sub == null || sub.url == null || sub.url.isEmpty()) continue;
            String subUrl = sub.url;
            if (subUrl.startsWith("//")) subUrl = "https:" + subUrl;
            try {
                if (subUrl.startsWith("http://") || subUrl.startsWith("https://")) {
                    subUrl = proxy.registerMediaUrl(subUrl, headers, null);
                }
            } catch (IOException ignored) {}
            proxiedSubs.add(new SubtitleTrack(subUrl, sub.name, sub.lang, sub.format));
        }

        return new ResolvedStream(url, playbackUrl, headers, proxiedSubs, usedParse, danmakuUrl);
    }

    static String extractDanmakuUrl(JSONObject raw) {
        if (raw == null) return "";
        for (String key : new String[]{"danmaku", "danmu", "dm", "barrage"}) {
            String v = raw.optString(key, "").trim();
            if (v.startsWith("http://") || v.startsWith("https://") || v.startsWith("//")) {
                return v.startsWith("//") ? ("https:" + v) : v;
            }
        }
        return "";
    }

    private static JSONObject callJsonParse(JSONObject parseDef, String targetUrl) throws Exception {
        String apiUrl = parseDef.optString("url", "").trim() + URLEncoder.encode(targetUrl, "UTF-8");
        Map<String, String> hdrs = new LinkedHashMap<>();
        hdrs.put("User-Agent", TvBoxHttp.BROWSER_UA);
        JSONObject ext = parseDef.optJSONObject("ext");
        if (ext != null && ext.optJSONObject("header") != null) {
            hdrs.putAll(parseHeaderField(ext.optJSONObject("header")));
        }
        if (parseDef.optJSONObject("header") != null) {
            hdrs.putAll(parseHeaderField(parseDef.optJSONObject("header")));
        }
        String text = TvBoxHttp.fetchText(apiUrl, hdrs, 10_000);
        return new JSONObject(text.trim());
    }

    private static List<JSONObject> pickParses(JSONObject configPayload, String flag, String preferredName) {
        List<JSONObject> result = new ArrayList<>();
        JSONArray all = configPayload == null ? null : configPayload.optJSONArray("parses");
        if (all == null || all.length() == 0) return result;

        // 1. User explicitly selected parser goes first
        if (preferredName != null && !preferredName.isEmpty()) {
            for (int i = 0; i < all.length(); i++) {
                JSONObject p = all.optJSONObject(i);
                if (p != null && preferredName.equals(p.optString("name"))) {
                    result.add(p);
                    break;
                }
            }
        }
        // 2. JSON parsers (type=1) matching flag first, then remaining type=1, then type=0
        List<JSONObject> type1Match = new ArrayList<>();
        List<JSONObject> type1Other = new ArrayList<>();
        List<JSONObject> type0Match = new ArrayList<>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject p = all.optJSONObject(i);
            if (p == null) continue;
            if (preferredName != null && preferredName.equals(p.optString("name"))) continue;
            int t = p.optInt("type", 0);
            boolean matches = parseMatchesFlag(p, flag);
            if (t == 1) {
                if (matches) type1Match.add(p);
                else type1Other.add(p);
            } else if (t == 0 && matches) {
                type0Match.add(p);
            }
        }
        result.addAll(type1Match);
        result.addAll(type1Other);
        result.addAll(type0Match);
        // Cap attempts to avoid long hangs
        return result.size() > 5 ? result.subList(0, 5) : result;
    }

    private static boolean parseMatchesFlag(JSONObject parseDef, String flag) {
        if (flag == null || flag.isEmpty()) return true;
        JSONObject ext = parseDef.optJSONObject("ext");
        JSONArray flags = ext == null ? null : ext.optJSONArray("flag");
        if (flags == null || flags.length() == 0) return true;
        String lower = flag.toLowerCase(Locale.ROOT);
        for (int i = 0; i < flags.length(); i++) {
            String f = flags.optString(i, "").trim().toLowerCase(Locale.ROOT);
            if (!f.isEmpty() && (lower.equals(f) || lower.contains(f) || f.contains(lower))) return true;
        }
        return false;
    }

    private static boolean isVipFlag(String flag, JSONObject configPayload) {
        if (flag == null || flag.isEmpty() || configPayload == null) return false;
        JSONArray flags = configPayload.optJSONArray("flags");
        if (flags == null) return false;
        String lower = flag.toLowerCase(Locale.ROOT);
        for (int i = 0; i < flags.length(); i++) {
            String f = flags.optString(i, "").trim().toLowerCase(Locale.ROOT);
            if (!f.isEmpty() && lower.equals(f)) return true;
        }
        return false;
    }

    static List<Pattern> collectAdPatterns(JSONObject configPayload, String url) {
        List<Pattern> patterns = new ArrayList<>();
        if (configPayload == null || url == null) return patterns;
        String host = "";
        try { host = URI.create(url).getHost(); } catch (Exception ignored) {}
        if (host == null) host = "";
        String lowerHost = host.toLowerCase(Locale.ROOT);

        JSONArray rules = configPayload.optJSONArray("rules");
        if (rules == null) return patterns;
        for (int i = 0; i < rules.length(); i++) {
            JSONObject r = rules.optJSONObject(i);
            if (r == null) continue;
            JSONArray hosts = r.optJSONArray("hosts");
            boolean hostHit = (hosts == null || hosts.length() == 0);
            if (!hostHit) {
                for (int h = 0; h < hosts.length(); h++) {
                    String pat = hosts.optString(h, "").trim().toLowerCase(Locale.ROOT);
                    if (pat.isEmpty()) continue;
                    if ("*".equals(pat) || lowerHost.contains(pat.replace("*", ""))) { hostHit = true; break; }
                }
            }
            if (!hostHit) continue;
            JSONArray regexes = r.optJSONArray("regex");
            if (regexes == null) continue;
            for (int k = 0; k < regexes.length(); k++) {
                String expr = regexes.optString(k, "").trim();
                if (expr.isEmpty()) continue;
                try { patterns.add(Pattern.compile(expr, Pattern.CASE_INSENSITIVE)); } catch (Exception ignored) {}
            }
        }
        return patterns;
    }

    static Map<String, String> parseHeaderField(Object headerObj) {
        Map<String, String> out = new LinkedHashMap<>();
        if (headerObj == null || headerObj == JSONObject.NULL) return out;
        JSONObject obj = null;
        if (headerObj instanceof JSONObject) {
            obj = (JSONObject) headerObj;
        } else if (headerObj instanceof String) {
            String s = ((String) headerObj).trim();
            if (s.startsWith("{")) {
                try { obj = new JSONObject(s); } catch (Exception ignored) {}
            }
        }
        if (obj == null) return out;
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            String v = obj.optString(k, "").trim();
            if (!k.isEmpty() && !v.isEmpty()) out.put(k, v);
        }
        return out;
    }

    private static List<SubtitleTrack> parseSubtitles(JSONObject raw) {
        List<SubtitleTrack> list = new ArrayList<>();
        JSONArray subs = raw.optJSONArray("subs");
        if (subs != null) {
            for (int i = 0; i < subs.length(); i++) {
                JSONObject s = subs.optJSONObject(i);
                if (s == null) continue;
                String u = s.optString("url", "").trim();
                if (!u.isEmpty()) {
                    list.add(new SubtitleTrack(u, s.optString("name", "外挂字幕 " + (i + 1)), s.optString("lang", "zh"), s.optString("format", "")));
                }
            }
        }
        String singleSubt = raw.optString("subt", "").trim();
        if (!singleSubt.isEmpty()) {
            list.add(new SubtitleTrack(singleSubt, "外挂字幕", "zh", ""));
        }
        return list;
    }

    private static List<String> toStringList(JSONArray arr) {
        List<String> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "").trim();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }
}
