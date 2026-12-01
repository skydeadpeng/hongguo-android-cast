package io.github.jackotom.hongguo.android;

import android.util.Base64;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Fetches, decrypts/unwraps, and normalizes TVBox single-repo and multi-repo configs.
 *  Supports: plain JSON, JSON with // or /* comments, **-prefixed Base64, image-stego
 *  configs (JPG/PNG/BMP + **Base64), TVBox standard AES-CBC/ECB hex configs, multi-repo
 *  "urls" and nested "storeHouse" manifests, and relative ./ ../ URL resolution. */
final class TvBoxConfigLoader {
    private static final int MAX_CONFIG_BYTES = 8 * 1024 * 1024;

    private TvBoxConfigLoader() {}

    static final class LoadedConfig {
        final boolean isMulti;
        final String resolvedUrl;
        final String rawJson;
        final JSONObject normalized;
        final JSONArray repos; // For multi-repo: [{name, url}]

        LoadedConfig(boolean isMulti, String resolvedUrl, String rawJson, JSONObject normalized, JSONArray repos) {
            this.isMulti = isMulti;
            this.resolvedUrl = resolvedUrl;
            this.rawJson = rawJson;
            this.normalized = normalized;
            this.repos = repos;
        }
    }

    static LoadedConfig loadFromUrl(String rawUrl, String userAgent) throws Exception {
        URI uri = TvBoxHttp.validateUri(rawUrl, false);
        if (uri == null) throw new IOException("配置地址格式无效，仅支持 http / https 链接");
        TvBoxHttp.Options opt = new TvBoxHttp.Options();
        opt.maxBytes = MAX_CONFIG_BYTES;
        opt.connectTimeoutMs = 10_000;
        opt.readTimeoutMs = 20_000;
        opt.headers.put("User-Agent", (userAgent == null || userAgent.trim().isEmpty()) ? TvBoxHttp.CONFIG_UA : userAgent.trim());
        TvBoxHttp.BytesReply reply = TvBoxHttp.fetchBytesWithMirrors(uri.toASCIIString(), opt, () -> true);
        String finalUrl = reply.finalUri != null ? reply.finalUri.toASCIIString() : uri.toASCIIString();
        return parseBytes(reply.bytes, finalUrl, userAgent);
    }

    static LoadedConfig parseText(String text, String baseUrl) throws Exception {
        if (text == null || text.trim().isEmpty()) throw new IOException("配置内容为空");
        return parseBytes(text.getBytes(StandardCharsets.UTF_8), baseUrl == null ? "" : baseUrl, TvBoxHttp.CONFIG_UA);
    }

    static LoadedConfig parseBytes(byte[] raw, String baseUrl, String userAgent) throws Exception {
        if (raw == null || raw.length == 0) throw new IOException("配置内容为空");
        String unwrapped = unwrapPayload(raw);
        String trimmedRaw = unwrapped.trim();
        String lowerHead = trimmedRaw.substring(0, Math.min(trimmedRaw.length(), 256)).toLowerCase(Locale.ROOT);
        if (lowerHead.startsWith("<!doctype html") || lowerHead.startsWith("<html") || lowerHead.contains("<head>") || lowerHead.contains("<body")) {
            throw new IOException("该地址返回的是网页 HTML（可能已更换域名、需要特定 UA 或暂时不可用），并非 TVBox JSON 配置");
        }
        String stripped = stripJsonComments(unwrapped).trim();
        if (stripped.isEmpty()) throw new IOException("未能识别有效的 TVBox JSON 配置");

        JSONObject root;
        try {
            root = new JSONObject(stripped);
        } catch (JSONException e) {
            // One more fallback: try trimming leading garbage before '{' and after '}'
            int start = stripped.indexOf('{');
            int end = stripped.lastIndexOf('}');
            if (start >= 0 && end > start) {
                try {
                    root = new JSONObject(stripped.substring(start, end + 1));
                } catch (JSONException e2) {
                    throw new IOException("配置 JSON 格式解析失败：" + e2.getMessage());
                }
            } else {
                throw new IOException("配置不是有效的 TVBox JSON 格式");
            }
        }

        // Case 1: storeHouse (multi-repo warehouse of warehouses)
        JSONArray storeHouse = root.optJSONArray("storeHouse");
        if (storeHouse != null && storeHouse.length() > 0 && root.optJSONArray("sites") == null) {
            JSONArray flattened = new JSONArray();
            for (int i = 0; i < storeHouse.length(); i++) {
                JSONObject item = storeHouse.optJSONObject(i);
                if (item == null) continue;
                String sUrl = resolveRelative(baseUrl, item.optString("sourceUrl", item.optString("url", "")));
                String sName = item.optString("sourceName", item.optString("name", "线路 " + (i + 1))).trim();
                if (!sUrl.isEmpty()) {
                    flattened.put(new JSONObject().put("name", sName.isEmpty() ? sUrl : sName).put("url", sUrl));
                }
            }
            if (flattened.length() > 0) {
                return new LoadedConfig(true, baseUrl, stripped, new JSONObject().put("storeHouse", flattened), flattened);
            }
        }

        // Case 2: multi-repo "urls"
        JSONArray urls = root.optJSONArray("urls");
        if (urls != null && urls.length() > 0 && root.optJSONArray("sites") == null) {
            JSONArray repos = new JSONArray();
            for (int i = 0; i < urls.length(); i++) {
                JSONObject item = urls.optJSONObject(i);
                if (item == null) continue;
                String u = resolveRelative(baseUrl, item.optString("url", ""));
                String n = item.optString("name", "子仓 " + (i + 1)).trim();
                if (!u.isEmpty()) {
                    repos.put(new JSONObject().put("name", n.isEmpty() ? u : n).put("url", u));
                }
            }
            if (repos.length() > 0) {
                return new LoadedConfig(true, baseUrl, stripped, new JSONObject().put("urls", repos), repos);
            }
        }

        // Case 3: standard single-repo config
        JSONObject normalized = normalizeSingleRepo(root, baseUrl);
        return new LoadedConfig(false, baseUrl, stripped, normalized, new JSONArray());
    }

    /** Decode image-stego (**Base64), **-prefixed Base64, TVBox AES-CBC/ECB hex, or plain Base64. */
    static String unwrapPayload(byte[] raw) {
        // 1. Scan raw bytes for "**" marker (covers both image-stego JPG/PNG/BMP and "**Base64" text)
        int starIdx = indexOfDoubleStar(raw);
        if (starIdx >= 0 && starIdx + 2 < raw.length) {
            String tail = new String(raw, starIdx + 2, raw.length - starIdx - 2, StandardCharsets.UTF_8).trim();
            String decoded = tryBase64Utf8(tail);
            if (decoded != null && looksLikeJsonOrComment(decoded)) {
                return decoded;
            }
        }

        String text = new String(raw, StandardCharsets.UTF_8).trim();
        if (text.startsWith("\uFEFF")) text = text.substring(1).trim();

        // 2. Direct JSON or commented JSON
        if (looksLikeJsonOrComment(text)) {
            return text;
        }

        // 3. TVBox standard AES-128-CBC hex format (starts with 2423...2324 i.e. "$#key#$")
        String cbc = tryDecryptTvBoxCbc(text);
        if (cbc != null && looksLikeJsonOrComment(cbc)) {
            return cbc;
        }

        // 4. Pure Base64 encoded JSON
        String b64 = tryBase64Utf8(text);
        if (b64 != null && looksLikeJsonOrComment(b64)) {
            return b64;
        }

        // 5. Fallback: try ECB with zero-padded / known empty key if hex
        if (isHexString(text) && text.length() >= 32) {
            String ecb = tryDecryptTvBoxEcb(text);
            if (ecb != null && looksLikeJsonOrComment(ecb)) {
                return ecb;
            }
        }
        return text;
    }

    private static int indexOfDoubleStar(byte[] raw) {
        // If starts with '{' or '/' it's likely plain JSON; skip scanning to avoid matching ** inside JSON strings.
        if (raw.length > 0 && (raw[0] == '{' || raw[0] == '/' || raw[0] == '[' || raw[0] == ' ' || raw[0] == '\n' || raw[0] == '\r')) {
            String head = new String(raw, 0, Math.min(raw.length, 64), StandardCharsets.UTF_8).trim();
            if (head.startsWith("{") || head.startsWith("//") || head.startsWith("/*")) return -1;
        }
        for (int i = 0; i < raw.length - 1; i++) {
            if (raw[i] == '*' && raw[i + 1] == '*') return i;
        }
        return -1;
    }

    private static boolean looksLikeJsonOrComment(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.startsWith("\uFEFF")) t = t.substring(1).trim();
        return t.startsWith("{") || t.startsWith("//") || t.startsWith("/*");
    }

    private static String tryBase64Utf8(String input) {
        if (input == null || input.length() < 8) return null;
        String cleaned = input.replaceAll("\\s+", "");
        try {
            byte[] decoded = Base64.decode(cleaned, Base64.DEFAULT);
            if (decoded == null || decoded.length < 2) return null;
            return new String(decoded, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            try {
                byte[] decoded = Base64.decode(cleaned, Base64.URL_SAFE);
                if (decoded == null || decoded.length < 2) return null;
                return new String(decoded, StandardCharsets.UTF_8);
            } catch (Exception ignored2) {
                return null;
            }
        }
    }

    /** TVBox/FongMi standard CBC wrapper:
     *  hex("$#") + hex(keyRaw) + hex("#$") + hex(ciphertext) + hex(iv13chars) */
    static String tryDecryptTvBoxCbc(String raw) {
        if (raw == null) return null;
        String hex = raw.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        if (!hex.startsWith("2423") || !isHexString(hex)) return null;
        int endKeyMarker = hex.indexOf("2324", 4);
        if (endKeyMarker < 0 || hex.length() < endKeyMarker + 4 + 26 + 32) return null;
        try {
            String keyHex = hex.substring(4, endKeyMarker);
            String ivHex = hex.substring(hex.length() - 26);
            String cipherHex = hex.substring(endKeyMarker + 4, hex.length() - 26);
            byte[] keyBytes = padRight16(hexToBytes(keyHex));
            byte[] ivBytes = padRight16(hexToBytes(ivHex));
            byte[] cipherBytes = hexToBytes(cipherHex);
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyBytes, "AES"), new IvParameterSpec(ivBytes));
            return new String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String tryDecryptTvBoxEcb(String rawHex) {
        // Common FongMi ECB convention when key is embedded or blank; best-effort only.
        try {
            byte[] data = hexToBytes(rawHex.trim());
            byte[] key = padRight16("0000000000000000".getBytes(StandardCharsets.UTF_8));
            Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
            return new String(cipher.doFinal(data), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static byte[] padRight16(byte[] src) {
        byte[] out = new byte[16];
        for (int i = 0; i < 16; i++) {
            out[i] = i < src.length ? src[i] : (byte) '0';
        }
        return out;
    }

    private static boolean isHexString(String s) {
        if (s == null || s.isEmpty() || (s.length() & 1) != 0) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) return false;
        }
        return true;
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] out = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            out[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4) + Character.digit(hex.charAt(i + 1), 16));
        }
        return out;
    }

    /** Strip // line comments and /* block comments outside quoted JSON strings,
     *  and remove trailing commas before } or ] (common in community TVBox JSONs). */
    static String stripJsonComments(String input) {
        if (input == null) return "";
        StringBuilder out = new StringBuilder(input.length());
        int n = input.length();
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < n; i++) {
            char c = input.charAt(i);
            if (inString) {
                out.append(c);
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
                continue;
            }
            if (c == '/' && i + 1 < n) {
                char next = input.charAt(i + 1);
                if (next == '/') {
                    i += 2;
                    while (i < n && input.charAt(i) != '\n' && input.charAt(i) != '\r') i++;
                    if (i < n) out.append(input.charAt(i));
                    continue;
                }
                if (next == '*') {
                    i += 2;
                    while (i + 1 < n && !(input.charAt(i) == '*' && input.charAt(i + 1) == '/')) i++;
                    i++; // skip '/'
                    continue;
                }
            }
            // Some community configs use '#' line comments at column 0
            if (c == '#' && (out.length() == 0 || out.charAt(out.length() - 1) == '\n' || out.charAt(out.length() - 1) == '\r')) {
                while (i < n && input.charAt(i) != '\n' && input.charAt(i) != '\r') i++;
                if (i < n) out.append(input.charAt(i));
                continue;
            }
            out.append(c);
        }
        return removeTrailingCommas(out.toString());
    }

    private static String removeTrailingCommas(String json) {
        StringBuilder out = new StringBuilder(json.length());
        int n = json.length();
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < n; i++) {
            char c = json.charAt(i);
            if (inString) {
                out.append(c);
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
                continue;
            }
            if (c == ',') {
                int j = i + 1;
                while (j < n && Character.isWhitespace(json.charAt(j))) j++;
                if (j < n && (json.charAt(j) == '}' || json.charAt(j) == ']')) {
                    continue; // drop trailing comma
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    private static JSONObject normalizeSingleRepo(JSONObject root, String baseUrl) throws JSONException {
        JSONObject out = new JSONObject();
        String spiderRaw = root.optString("spider", "").trim();
        String spiderResolved = resolveSpiderSpec(baseUrl, spiderRaw);
        out.put("baseUrl", baseUrl == null ? "" : baseUrl);
        out.put("spider", spiderResolved);
        out.put("wallpaper", resolveRelative(baseUrl, root.optString("wallpaper", "")));
        out.put("logo", resolveRelative(baseUrl, root.optString("logo", "")));

        // Sites
        JSONArray rawSites = root.optJSONArray("sites");
        JSONArray sites = new JSONArray();
        if (rawSites != null) {
            for (int i = 0; i < rawSites.length(); i++) {
                JSONObject s = rawSites.optJSONObject(i);
                if (s == null) continue;
                String key = s.optString("key", "").trim();
                String name = s.optString("name", "").trim();
                if (key.isEmpty()) key = "site_" + i;
                if (name.isEmpty()) name = key;
                int type = s.optInt("type", 3);
                String api = s.optString("api", "").trim();
                if (api.startsWith("./") || api.startsWith("../")) {
                    api = resolveRelative(baseUrl, api);
                }
                String jar = resolveSpiderSpec(baseUrl, s.optString("jar", "").trim());
                Object extVal = s.opt("ext");
                Object normalizedExt = normalizeExt(baseUrl, extVal);

                JSONObject row = new JSONObject();
                row.put("key", key);
                row.put("name", name);
                row.put("type", type);
                row.put("api", api);
                row.put("searchable", s.optInt("searchable", 1));
                row.put("quickSearch", s.optInt("quickSearch", 1));
                row.put("filterable", s.optInt("filterable", 1));
                row.put("changeable", s.optInt("changeable", 1));
                row.put("playUrl", s.optString("playUrl", ""));
                row.put("playerType", s.optInt("playerType", 0));
                row.put("jar", jar);
                row.put("click", s.optString("click", ""));
                row.put("timeout", s.optInt("timeout", 25));
                if (normalizedExt != null) row.put("ext", normalizedExt);
                if (s.optJSONArray("categories") != null) row.put("categories", s.optJSONArray("categories"));
                if (s.optBoolean("cleanCategories", false)) row.put("cleanCategories", true);
                if (s.optJSONObject("header") != null) row.put("header", s.optJSONObject("header"));
                row.put("engineKind", classifySiteKind(type, api, jar, spiderResolved));
                sites.put(row);
            }
        }
        out.put("sites", sites);

        // Lives
        JSONArray rawLives = root.optJSONArray("lives");
        JSONArray lives = new JSONArray();
        if (rawLives != null) {
            for (int i = 0; i < rawLives.length(); i++) {
                JSONObject lv = rawLives.optJSONObject(i);
                if (lv == null) continue;
                String name = lv.optString("name", "直播源 " + (i + 1)).trim();
                String url = lv.optString("url", "").trim();
                if (!url.isEmpty()) {
                    url = resolveRelative(baseUrl, url);
                    JSONObject item = new JSONObject();
                    item.put("name", name.isEmpty() ? "直播源 " + (i + 1) : name);
                    item.put("url", url);
                    item.put("type", lv.optInt("type", 0));
                    item.put("ua", lv.optString("ua", ""));
                    item.put("epg", lv.optString("epg", ""));
                    lives.put(item);
                } else if (lv.optJSONArray("channels") != null) {
                    // Legacy embedded channels format
                    JSONObject item = new JSONObject();
                    item.put("name", lv.optString("group", name));
                    item.put("channels", lv.optJSONArray("channels"));
                    item.put("type", 99);
                    lives.put(item);
                }
            }
        }
        out.put("lives", lives);

        // Parses
        JSONArray rawParses = root.optJSONArray("parses");
        JSONArray parses = new JSONArray();
        if (rawParses != null) {
            for (int i = 0; i < rawParses.length(); i++) {
                JSONObject p = rawParses.optJSONObject(i);
                if (p == null) continue;
                String url = p.optString("url", "").trim();
                if (url.isEmpty()) continue;
                JSONObject item = new JSONObject();
                item.put("name", p.optString("name", "解析 " + (i + 1)).trim());
                item.put("type", p.optInt("type", 0));
                item.put("url", url);
                if (p.opt("ext") != null) item.put("ext", p.opt("ext"));
                if (p.optJSONObject("header") != null) item.put("header", p.optJSONObject("header"));
                parses.put(item);
            }
        }
        out.put("parses", parses);

        // Flags, rules, ads, doh
        out.put("flags", root.optJSONArray("flags") != null ? root.optJSONArray("flags") : new JSONArray());
        out.put("rules", root.optJSONArray("rules") != null ? root.optJSONArray("rules") : new JSONArray());
        out.put("ads", root.optJSONArray("ads") != null ? root.optJSONArray("ads") : new JSONArray());
        out.put("doh", root.optJSONArray("doh") != null ? root.optJSONArray("doh") : new JSONArray());
        return out;
    }

    static String classifySiteKind(int type, String api, String siteJar, String globalSpider) {
        if (type == 0) return "maccms_xml";
        if (type == 1) return "maccms_json";
        if (type == 4) return "remote_api";
        String a = api == null ? "" : api.trim();
        String lower = a.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".js") || lower.contains(".js?") || lower.contains("drpy")) return "js";
        if (a.equalsIgnoreCase("csp_XBPQ") || a.equalsIgnoreCase("csp_XYQHiker") || a.equalsIgnoreCase("csp_XYQBiu")
            || a.equalsIgnoreCase("csp_XPath") || a.equalsIgnoreCase("csp_XPathFilter") || a.equalsIgnoreCase("csp_XPathMacFilter")
            || a.equalsIgnoreCase("csp_AppYsV2")) {
            return "rule";
        }
        if (a.equalsIgnoreCase("csp_LocalFile") || a.equalsIgnoreCase("push_agent")) {
            return "builtin";
        }
        if (type == 3 && (!siteJar.isEmpty() || !globalSpider.isEmpty() || a.startsWith("csp_"))) {
            return "jar";
        }
        return "other";
    }

    private static Object normalizeExt(String baseUrl, Object extVal) {
        if (extVal == null || extVal == JSONObject.NULL) return "";
        if (extVal instanceof String) {
            String s = ((String) extVal).trim();
            if (s.startsWith("./") || s.startsWith("../")) {
                return resolveRelative(baseUrl, s);
            }
            return s;
        }
        return extVal;
    }

    /** Preserve ";md5;xxxx" suffix while resolving relative jar paths against config baseUrl. */
    static String resolveSpiderSpec(String baseUrl, String spec) {
        if (spec == null || spec.trim().isEmpty()) return "";
        String trimmed = spec.trim();
        int semi = trimmed.indexOf(';');
        if (semi < 0) return resolveRelative(baseUrl, trimmed);
        String urlPart = trimmed.substring(0, semi).trim();
        String suffix = trimmed.substring(semi);
        return resolveRelative(baseUrl, urlPart) + suffix;
    }

    static String resolveRelative(String baseUrl, String target) {
        if (target == null) return "";
        String t = target.trim();
        if (t.isEmpty()) return "";
        if (t.startsWith("http://") || t.startsWith("https://") || t.startsWith("proxy://") || t.startsWith("clan://") || t.startsWith("assets://")) {
            return t;
        }
        if (t.startsWith("//")) return "https:" + t;
        if (baseUrl == null || baseUrl.isEmpty()) return t;
        if (t.startsWith("./") || t.startsWith("../") || t.startsWith("/")) {
            try {
                URI base = URI.create(TvBoxHttp.escapeLooseUri(baseUrl.trim()));
                URI resolved = base.resolve(TvBoxHttp.escapeLooseUri(t));
                return resolved.toASCIIString();
            } catch (Exception ignored) {
                return t;
            }
        }
        return t;
    }

    /** Convert legacy embedded lives JSON (group/channels) into TVBox TXT format for IptvStore. */
    static String legacyLivesToTxt(JSONArray lives) {
        StringBuilder sb = new StringBuilder();
        if (lives == null) return "";
        for (int i = 0; i < lives.length(); i++) {
            JSONObject item = lives.optJSONObject(i);
            if (item == null || item.optInt("type", 0) != 99) continue;
            String group = item.optString("name", "TVBox直播").trim();
            sb.append(group.isEmpty() ? "TVBox直播" : group).append(",#genre#\n");
            JSONArray channels = item.optJSONArray("channels");
            if (channels == null) continue;
            for (int c = 0; c < channels.length(); c++) {
                JSONObject ch = channels.optJSONObject(c);
                if (ch == null) continue;
                String chName = ch.optString("name", "").trim();
                JSONArray urls = ch.optJSONArray("urls");
                if (chName.isEmpty() || urls == null) continue;
                for (int u = 0; u < urls.length(); u++) {
                    String rawUrl = urls.optString(u, "").trim();
                    if (rawUrl.isEmpty()) continue;
                    // Strip legacy "proxy://do=..." or "ext=..." prefixes if not direct http(s)
                    int dollar = rawUrl.indexOf('$');
                    String cleanUrl = dollar > 0 ? rawUrl.substring(0, dollar) : rawUrl;
                    if (cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://")) {
                        sb.append(chName).append(',').append(cleanUrl).append('\n');
                    }
                }
            }
        }
        return sb.toString();
    }
}
