package io.github.jackotom.hongguo.android;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** Pure Java TVBox danmaku loader & parser supporting standard Bilibili / DanDanPlay XML
 *  (<d p="sec,mode,size,color,...">text</d>) and DPlayer / TVBox JSON danmaku responses. */
final class TvBoxDanmakuClient {
    static final int MAX_ITEMS = 6000;
    private static final Pattern XML_D_TAG = Pattern.compile(
        "<d\\b[^>]*\\bp\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</d>",
        Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );

    private TvBoxDanmakuClient() {}

    static String buildApiUrl(String template, String title, String epName, String videoUrl) throws IOException {
        if (template == null || template.trim().isEmpty()) return "";
        String raw = template.trim();
        String t = URLEncoder.encode(title == null ? "" : title.trim(), "UTF-8");
        String ep = URLEncoder.encode(epName == null ? "" : epName.trim(), "UTF-8");
        String vu = URLEncoder.encode(videoUrl == null ? "" : videoUrl.trim(), "UTF-8");
        if (raw.contains("{title}") || raw.contains("{name}") || raw.contains("{ep}") || raw.contains("{url}")) {
            return raw.replace("{title}", t)
                .replace("{name}", t)
                .replace("{ep}", ep)
                .replace("{url}", vu);
        }
        String sep = raw.contains("?") ? "&" : "?";
        return raw + sep + "title=" + t + (ep.isEmpty() ? "" : "&ep=" + ep);
    }

    static List<DanmakuClient.Item> fetch(String url) throws Exception {
        if (url == null || url.trim().isEmpty()) return Collections.emptyList();
        String target = url.trim();
        if (target.startsWith("//")) target = "https:" + target;
        boolean allowLoopback = TvBoxProxyServer.shared().isOwnProxyEndpoint(target);
        if (TvBoxHttp.validateUri(target, allowLoopback) == null) {
            throw new IOException("弹幕地址无效，仅支持公网 http / https 链接");
        }
        TvBoxHttp.Options opt = new TvBoxHttp.Options();
        opt.allowLoopback = allowLoopback;
        opt.connectTimeoutMs = 6_000;
        opt.readTimeoutMs = 10_000;
        opt.maxBytes = 4 * 1024 * 1024;
        opt.headers.put("User-Agent", TvBoxHttp.BROWSER_UA);
        TvBoxHttp.BytesReply reply = TvBoxHttp.fetchBytes(target, opt, () -> true);
        String text = reply.text();
        if (reply.code < 200 || reply.code >= 300 || text == null || text.trim().isEmpty()) {
            return Collections.emptyList();
        }
        return parseAny(text);
    }

    /** Auto-detect and parse XML or JSON danmaku text into sorted DanmakuClient.Item list. */
    static List<DanmakuClient.Item> parseAny(String rawText) {
        if (rawText == null) return Collections.emptyList();
        String trimmed = rawText.trim();
        if (trimmed.isEmpty()) return Collections.emptyList();
        if (trimmed.startsWith("<") || trimmed.contains("<d ")) {
            List<DanmakuClient.Item> xmlItems = parseXml(trimmed);
            if (!xmlItems.isEmpty()) return xmlItems;
        }
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return parseJson(trimmed);
        }
        return Collections.emptyList();
    }

    /** Parse standard Bilibili / DanDanPlay XML (<d p="timeSec,mode,size,color,...">text</d>). */
    static List<DanmakuClient.Item> parseXml(String xml) {
        if (xml == null || xml.isEmpty()) return Collections.emptyList();
        List<DanmakuClient.Item> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Matcher m = XML_D_TAG.matcher(xml);
        int seq = 0;
        while (m.find() && out.size() < MAX_ITEMS) {
            String pAttr = m.group(1);
            String text = cleanText(unescapeXml(m.group(2)));
            if (text.isEmpty() || pAttr == null) continue;
            String[] parts = pAttr.split(",");
            if (parts.length == 0) continue;
            long timeMs = parseSecondsToMs(parts[0]);
            if (timeMs < 0L) continue;
            int color = 0xFFFFFFFF;
            if (parts.length >= 4) {
                color = parseColor(parts[3]);
            } else if (parts.length >= 3) {
                color = parseColor(parts[2]);
            }
            String key = (timeMs / 500L) + ":" + text;
            if (seen.add(key)) {
                out.add(new DanmakuClient.Item("x" + (++seq), text, timeMs, color));
            }
        }
        out.sort(Comparator.comparingLong(x -> x.timeMs));
        return out;
    }

    /** Parse DPlayer / DanDanPlay / Artplayer / TVBox JSON danmaku formats. */
    static List<DanmakuClient.Item> parseJson(String jsonText) {
        if (jsonText == null || jsonText.isEmpty()) return Collections.emptyList();
        JSONArray rows = null;
        try {
            if (jsonText.startsWith("[")) {
                rows = new JSONArray(jsonText);
            } else {
                JSONObject obj = new JSONObject(jsonText);
                for (String k : new String[]{"danmuku", "danmaku", "comments", "data", "list"}) {
                    JSONArray candidate = obj.optJSONArray(k);
                    if (candidate != null && candidate.length() > 0) {
                        rows = candidate;
                        break;
                    }
                }
                if (rows == null && obj.optJSONObject("data") != null) {
                    JSONObject nested = obj.optJSONObject("data");
                    for (String k : new String[]{"danmuku", "danmaku", "comments", "list"}) {
                        JSONArray candidate = nested.optJSONArray(k);
                        if (candidate != null && candidate.length() > 0) {
                            rows = candidate;
                            break;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
        if (rows == null || rows.length() == 0) return Collections.emptyList();

        List<DanmakuClient.Item> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int seq = 0;
        for (int i = 0; i < rows.length() && out.size() < MAX_ITEMS; i++) {
            Object raw = rows.opt(i);
            long timeMs = -1L;
            int color = 0xFFFFFFFF;
            String text = "";

            if (raw instanceof JSONArray) {
                // DPlayer / TVBox tuple: [timeSec, type/pos, color, author, text]
                JSONArray tuple = (JSONArray) raw;
                if (tuple.length() >= 5) {
                    timeMs = parseSecondsToMs(tuple.opt(0));
                    color = parseColor(tuple.opt(2));
                    text = cleanText(tuple.optString(4, ""));
                } else if (tuple.length() >= 2) {
                    timeMs = parseSecondsToMs(tuple.opt(0));
                    text = cleanText(tuple.optString(tuple.length() - 1, ""));
                }
            } else if (raw instanceof JSONObject) {
                JSONObject item = (JSONObject) raw;
                String p = item.optString("p", "").trim();
                if (!p.isEmpty()) {
                    // DanDanPlay JSON format: {"cid":1, "p":"12.34,1,16777215", "m":"hello"}
                    String[] parts = p.split(",");
                    if (parts.length >= 1) timeMs = parseSecondsToMs(parts[0]);
                    if (parts.length >= 3) color = parseColor(parts[2]);
                    text = cleanText(item.optString("m", item.optString("text", "")));
                } else {
                    Object tObj = item.has("time") ? item.opt("time")
                        : item.has("t") ? item.opt("t")
                        : item.has("timepoint") ? item.opt("timepoint")
                        : item.opt("offset");
                    timeMs = parseSecondsToMs(tObj);
                    if (item.has("color")) color = parseColor(item.opt("color"));
                    text = cleanText(item.optString("text",
                        item.optString("content",
                            item.optString("m", item.optString("msg", "")))));
                }
            }
            if (timeMs < 0L || text.isEmpty()) continue;
            String key = (timeMs / 500L) + ":" + text;
            if (seen.add(key)) {
                out.add(new DanmakuClient.Item("j" + (++seq), text, timeMs, color));
            }
        }
        out.sort(Comparator.comparingLong(x -> x.timeMs));
        return out;
    }

    private static long parseSecondsToMs(Object val) {
        if (val == null || val == JSONObject.NULL) return -1L;
        try {
            double sec = val instanceof Number ? ((Number) val).doubleValue() : Double.parseDouble(String.valueOf(val).trim());
            if (!Double.isFinite(sec) || sec < 0d || sec > 86400d) return -1L;
            return Math.round(sec * 1000.0);
        } catch (Exception ignored) {
            return -1L;
        }
    }

    private static int parseColor(Object val) {
        if (val == null || val == JSONObject.NULL) return 0xFFFFFFFF;
        if (val instanceof Number) {
            long n = ((Number) val).longValue();
            return n < 0 ? 0xFFFFFFFF : (0xFF000000 | (int) (n & 0xFFFFFF));
        }
        String s = String.valueOf(val).trim();
        if (s.isEmpty()) return 0xFFFFFFFF;
        if ("white".equalsIgnoreCase(s)) return 0xFFFFFFFF;
        if ("red".equalsIgnoreCase(s)) return 0xFFFF5252;
        if ("yellow".equalsIgnoreCase(s)) return 0xFFFFEB3B;
        if ("green".equalsIgnoreCase(s)) return 0xFF69F0AE;
        if ("blue".equalsIgnoreCase(s)) return 0xFF40C4FF;
        int c = DanmakuClient.color(s);
        return c == -1 ? 0xFFFFFFFF : c;
    }

    private static String cleanText(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replaceAll("[\\r\\n\\t]+", " ").trim();
        return cleaned.length() > 120 ? cleaned.substring(0, 120) : cleaned;
    }

    private static String unescapeXml(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("<![CDATA[", "")
            .replace("]]>", "");
    }
}
