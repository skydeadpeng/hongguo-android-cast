package io.github.jackotom.hongguo.android;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure-Java parser & normalizer for IPTV #KODIPROP (ClearKey / Widevine DRM & DASH MPD),
 * #EXTHTTP custom JSON headers, and RFC 7517 ClearKey JWK conversion.
 * Kept free of Media3 imports so offline JVM parser tests compile without AndroidX jars.
 */
final class IptvDrmHelper {
    static final String DRM_CLEARKEY = "clearkey";
    static final String DRM_WIDEVINE = "widevine";

    private static final Pattern HEX_32 = Pattern.compile("^[0-9a-fA-F]{32}$");
    private static final Pattern HEADER_NAME = Pattern.compile("^[A-Za-z0-9-]{1,64}$");
    private static final Pattern BASE_URL_TAG = Pattern.compile("(<BaseURL[^>]*>)\\s*(https?://[^<\\s]+)\\s*(</BaseURL>)", Pattern.CASE_INSENSITIVE);
    private static final Set<String> FORBIDDEN_HEADERS = new HashSet<>(Arrays.asList(
        "host", "connection", "content-length", "transfer-encoding", "accept-encoding"
    ));

    private IptvDrmHelper() {}

    static String normalizeDrmType(String raw) {
        if (raw == null) return "";
        String v = raw.trim().toLowerCase(Locale.ROOT);
        if ("clearkey".equals(v) || "org.w3.clearkey".equals(v) || v.endsWith(".clearkey")) {
            return DRM_CLEARKEY;
        }
        if ("widevine".equals(v) || "com.widevine.alpha".equals(v) || v.contains("widevine")) {
            return DRM_WIDEVINE;
        }
        return "";
    }

    static String normalizeManifestType(String raw) {
        if (raw == null) return "";
        String v = raw.trim().toLowerCase(Locale.ROOT);
        if ("mpd".equals(v) || "dash".equals(v) || "ism".equals(v)) return "mpd";
        if ("hls".equals(v) || "m3u8".equals(v)) return "hls";
        return "";
    }

    /**
     * Normalizes a #KODIPROP license_key value:
     * - For ClearKey: accepts "kidHex:keyHex" (or comma-separated "kid1:key1,kid2:key2", with optional
     *   UUID hyphens), raw JWK JSON {"keys":[...]}, or an http(s) ClearKey license server URL.
     * - For Widevine: accepts an http(s) license server URL with optional "|Header=Value&..." suffix.
     */
    static String normalizeLicenseKey(String drmType, String rawLicenseKey, Map<String, String> outLicenseHeaders) {
        if (rawLicenseKey == null || rawLicenseKey.trim().isEmpty()) return "";
        String trimmed = rawLicenseKey.trim();
        if (DRM_WIDEVINE.equals(drmType)) {
            return parseLicenseServerUrl(trimmed, outLicenseHeaders);
        }
        if (DRM_CLEARKEY.equals(drmType)) {
            if (trimmed.startsWith("{")) {
                return validateAndNormalizeJwkJson(trimmed);
            }
            if (trimmed.regionMatches(true, 0, "https://", 0, 8) || trimmed.regionMatches(true, 0, "http://", 0, 7)) {
                return parseLicenseServerUrl(trimmed, outLicenseHeaders);
            }
            return hexPairsToClearKeyJwk(trimmed);
        }
        return "";
    }

    static boolean isLicenseServerUrl(String normalizedKey) {
        if (normalizedKey == null) return false;
        return normalizedKey.startsWith("https://") || normalizedKey.startsWith("http://");
    }

    static String hexPairsToClearKeyJwk(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String[] pairs = raw.trim().split("[,;]");
        JSONArray keys = new JSONArray();
        for (String pair : pairs) {
            String p = pair.trim();
            if (p.isEmpty()) continue;
            int colon = p.indexOf(':');
            if (colon <= 0 || colon >= p.length() - 1) return "";
            String kidHex = p.substring(0, colon).replace("-", "").trim();
            String keyHex = p.substring(colon + 1).replace("-", "").trim();
            if (!HEX_32.matcher(kidHex).matches() || !HEX_32.matcher(keyHex).matches()) {
                return "";
            }
            String kidB64 = base64UrlNoPad(hexToBytes(kidHex));
            String keyB64 = base64UrlNoPad(hexToBytes(keyHex));
            try {
                keys.put(new JSONObject()
                    .put("kty", "oct")
                    .put("kid", kidB64)
                    .put("k", keyB64));
            } catch (Exception e) {
                return "";
            }
        }
        if (keys.length() == 0) return "";
        try {
            return new JSONObject()
                .put("keys", keys)
                .put("type", "temporary")
                .toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String validateAndNormalizeJwkJson(String rawJson) {
        if (rawJson.length() > 16384) return "";
        try {
            JSONObject obj = new JSONObject(rawJson);
            JSONArray keys = obj.optJSONArray("keys");
            if (keys == null || keys.length() == 0 || keys.length() > 32) return "";
            JSONArray cleanKeys = new JSONArray();
            for (int i = 0; i < keys.length(); i++) {
                JSONObject k = keys.optJSONObject(i);
                if (k == null) return "";
                String kid = k.optString("kid", "").trim();
                String kval = k.optString("k", "").trim();
                if (kid.isEmpty() || kval.isEmpty()) return "";
                cleanKeys.put(new JSONObject()
                    .put("kty", "oct")
                    .put("kid", kid.replace("=", ""))
                    .put("k", kval.replace("=", "")));
            }
            return new JSONObject()
                .put("keys", cleanKeys)
                .put("type", obj.optString("type", "temporary"))
                .toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String parseLicenseServerUrl(String raw, Map<String, String> outHeaders) {
        String urlPart = raw;
        int pipe = raw.indexOf('|');
        if (pipe > 0) {
            urlPart = raw.substring(0, pipe).trim();
            String hdrPart = raw.substring(pipe + 1).trim();
            if (outHeaders != null && !hdrPart.isEmpty()) {
                parseQueryStyleHeaders(hdrPart, outHeaders);
            }
        }
        URI uri = IptvParser.validateStreamUri(urlPart);
        return uri == null ? "" : uri.toASCIIString();
    }

    static void parseQueryStyleHeaders(String rawPairs, Map<String, String> target) {
        if (rawPairs == null || rawPairs.isEmpty() || target == null) return;
        for (String pair : rawPairs.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String k = sanitizeHeaderName(pair.substring(0, eq));
            if (k.isEmpty()) continue;
            String rawVal = pair.substring(eq + 1);
            try {
                if (rawVal.contains("%")) rawVal = URLDecoder.decode(rawVal, "UTF-8");
            } catch (Exception ignored) {}
            String v = sanitizeHeaderValue(rawVal);
            if (!v.isEmpty() && target.size() < 16) {
                target.put(k, v);
            }
        }
    }

    static Map<String, String> parseExtHttpJson(String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty() || rawJson.length() > 8192) {
            return Collections.emptyMap();
        }
        try {
            JSONObject obj = new JSONObject(rawJson.trim());
            Map<String, String> out = new LinkedHashMap<>();
            Iterator<String> it = obj.keys();
            while (it.hasNext() && out.size() < 16) {
                String k = it.next();
                String cleanName = sanitizeHeaderName(k);
                if (cleanName.isEmpty()) continue;
                String cleanVal = sanitizeHeaderValue(obj.optString(k, ""));
                if (!cleanVal.isEmpty()) {
                    out.put(cleanName, cleanVal);
                }
            }
            return out;
        } catch (Exception e) {
            return Collections.emptyMap();
        }
    }

    static String sanitizeHeaderName(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (!HEADER_NAME.matcher(trimmed).matches()) return "";
        if (FORBIDDEN_HEADERS.contains(trimmed.toLowerCase(Locale.ROOT))) return "";
        return trimmed;
    }

    static String sanitizeHeaderValue(String raw) {
        if (raw == null) return "";
        String clean = raw.replaceAll("[\\r\\n\\p{Cc}]", "").trim();
        return clean.length() > 1024 ? clean.substring(0, 1024) : clean;
    }

    static boolean isDashMpdResponse(URI uri, String manifestTypeHint, String contentType, byte[] peek, int peekLen) {
        if ("mpd".equalsIgnoreCase(manifestTypeHint)) return true;
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("dash+xml")) return true;
        if (uri != null && uri.getPath() != null && uri.getPath().toLowerCase(Locale.ROOT).endsWith(".mpd")) {
            return true;
        }
        if (peek != null && peekLen > 0) {
            String head = new String(peek, 0, Math.min(peekLen, 1024), StandardCharsets.UTF_8);
            return head.contains("<MPD") && head.contains("urn:mpeg:dash:schema:mpd");
        }
        return false;
    }

    static String rewriteDashAbsoluteBaseUrls(String mpdXml, java.util.function.Function<String, String> urlRewriter) {
        if (mpdXml == null || !mpdXml.contains("<BaseURL") || urlRewriter == null) return mpdXml;
        Matcher m = BASE_URL_TAG.matcher(mpdXml);
        StringBuffer sb = new StringBuffer(mpdXml.length() + 128);
        while (m.find()) {
            String openTag = m.group(1);
            String absUrl = m.group(2);
            String closeTag = m.group(3);
            String mapped = urlRewriter.apply(absUrl);
            if (mapped != null && !mapped.isEmpty()) {
                m.appendReplacement(sb, Matcher.quoteReplacement(openTag + mapped + closeTag));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    static byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] out = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            int hi = Character.digit(hex.charAt(i), 16);
            int lo = Character.digit(hex.charAt(i + 1), 16);
            out[i / 2] = (byte) ((hi << 4) + lo);
        }
        return out;
    }

    static String base64UrlNoPad(byte[] bytes) {
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
