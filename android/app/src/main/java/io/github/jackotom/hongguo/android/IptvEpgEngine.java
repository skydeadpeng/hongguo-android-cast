package io.github.jackotom.hongguo.android;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/** Lightweight, zero-extra-dependency IPTV EPG engine supporting both DIYP JSON APIs
 *  and standard XMLTV (.xml / .xml.gz) guides with fuzzy channel-name matching and bounded caching. */
final class IptvEpgEngine {
    static final String[] DEFAULT_DIYP_ENDPOINTS = {
        "https://diyp.112114.xyz/",
        "https://epg.erw.cc/api/diyp/"
    };
    private static final int MAX_CHANNEL_CACHE = 128;
    private static final int MAX_XMLTV_BYTES = 24 * 1024 * 1024;
    private static final int MAX_DIYP_BYTES = 512 * 1024;
    private static final long CACHE_TTL_MS = 4 * 60 * 60 * 1000L;
    private static final TimeZone CN_TZ = TimeZone.getTimeZone("Asia/Shanghai");

    private static final Pattern XML_CHANNEL_OPEN = Pattern.compile("<channel\\b[^>]*\\bid\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern XML_DISPLAY_NAME = Pattern.compile("<display-name\\b[^>]*>(.*?)</display-name>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern XML_PROGRAMME = Pattern.compile("<programme\\b([^>]*)>(.*?)</programme>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern XML_TITLE = Pattern.compile("<title\\b[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern XML_ATTR = Pattern.compile("([a-zA-Z0-9_-]+)\\s*=\\s*[\"']([^\"']*)[\"']");
    private static final Pattern CCTV_NUM = Pattern.compile("^cctv[-_\\s]*0*([0-9]{1,2})(\\+)?.*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CATCHUP_FMT = Pattern.compile("\\$\\{\\(([be])\\)([^}|]+)(?:\\|([^}]+))?\\}");
    private static final TimeZone UTC_TZ = TimeZone.getTimeZone("UTC");

    private static volatile IptvEpgEngine instance;

    static IptvEpgEngine shared() {
        IptvEpgEngine s = instance;
        if (s != null) return s;
        synchronized (IptvEpgEngine.class) {
            if (instance == null) instance = new IptvEpgEngine();
            return instance;
        }
    }

    static final class Programme {
        final String title;
        final long startMs;
        final long endMs;

        Programme(String title, long startMs, long endMs) {
            this.title = title == null ? "" : title.trim();
            this.startMs = startMs;
            this.endMs = Math.max(startMs, endMs);
        }

        String timeRange(TimeZone tz) {
            SimpleDateFormat fmt = new SimpleDateFormat("HH:mm", Locale.ROOT);
            fmt.setTimeZone(tz == null ? CN_TZ : tz);
            return fmt.format(new Date(startMs)) + "-" + fmt.format(new Date(endMs));
        }
    }

    static final class EpgSnapshot {
        final String channelName;
        final Programme current;
        final Programme next;
        final List<Programme> schedule;

        EpgSnapshot(String channelName, Programme current, Programme next, List<Programme> schedule) {
            this.channelName = channelName == null ? "" : channelName;
            this.current = current;
            this.next = next;
            this.schedule = schedule == null ? Collections.emptyList() : Collections.unmodifiableList(schedule);
        }

        int progressPercent(long nowMs) {
            if (current == null || current.endMs <= current.startMs) return 0;
            long span = current.endMs - current.startMs;
            long elapsed = Math.max(0L, Math.min(span, nowMs - current.startMs));
            return (int) Math.round((elapsed * 100.0) / span);
        }

        String compactSummary(long nowMs) {
            if (current == null) return "";
            int pct = progressPercent(nowMs);
            StringBuilder sb = new StringBuilder();
            sb.append("正在播出：").append(current.title);
            if (pct > 0 && pct < 100) sb.append(" (").append(pct).append("%)");
            if (next != null && !next.title.isEmpty()) {
                sb.append(" · 下个：").append(next.title);
            }
            return sb.toString();
        }
    }

    private static final class CachedList {
        final List<Programme> list;
        final long fetchedAt;
        CachedList(List<Programme> list, long fetchedAt) {
            this.list = list;
            this.fetchedAt = fetchedAt;
        }
    }

    private static final class XmltvCacheEntry {
        final String url;
        final String dayKey;
        final long fetchedAt;
        final Map<String, List<Programme>> byNormalizedKey;
        XmltvCacheEntry(String url, String dayKey, long fetchedAt, Map<String, List<Programme>> byNormalizedKey) {
            this.url = url;
            this.dayKey = dayKey;
            this.fetchedAt = fetchedAt;
            this.byNormalizedKey = byNormalizedKey;
        }
    }

    private final Object lock = new Object();
    private final LinkedHashMap<String, CachedList> channelCache = new LinkedHashMap<String, CachedList>(32, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, CachedList> eldest) {
            return size() > MAX_CHANNEL_CACHE;
        }
    };
    private XmltvCacheEntry xmltvCache;

    /** Normalize Chinese/English IPTV channel names so "CCTV-1 综合 HD" and "CCTV1" map identically. */
    static String normalizeChannelKey(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        // Strip bracketed annotations like [高清], (备), 【4K】
        s = s.replaceAll("[\\[\\(（【][^\\]\\)）】]{0,24}[\\]\\)）】]", "");
        // Strip common quality / format suffixes
        s = s.replaceAll("(?i)\\b(uhd|fhd|hd|sd|4k|8k|1080p|720p|50fps|hevc|h265|ipv6|ipv4)\\b", "");
        s = s.replaceAll("(超高清|超清|高清|标清|蓝光|原画|测试|备用|频道)", "");
        s = s.replaceAll("[\\s\\-_·•.]+", "");
        String lower = s.toLowerCase(Locale.ROOT);
        Matcher cctv = CCTV_NUM.matcher(lower);
        if (cctv.matches()) {
            String num = cctv.group(1);
            String plus = cctv.group(2) != null ? "+" : "";
            return "cctv" + num + plus;
        }
        return lower;
    }

    /** Build a display query name suitable for DIYP ?ch=... lookup (e.g. "CCTV-1 综合" -> "CCTV1"). */
    static String diypQueryName(String raw) {
        if (raw == null) return "";
        String norm = normalizeChannelKey(raw);
        if (norm.startsWith("cctv")) return norm.toUpperCase(Locale.ROOT);
        String cleaned = raw.trim()
            .replaceAll("[\\[\\(（【][^\\]\\)）】]{0,24}[\\]\\)）】]", "")
            .replaceAll("(?i)\\b(uhd|fhd|hd|sd|4k|8k|1080p|720p|hevc|ipv6|ipv4)\\b", "")
            .replaceAll("(超高清|超清|高清|标清|蓝光|原画)", "")
            .trim();
        return cleaned.isEmpty() ? raw.trim() : cleaned;
    }

    static boolean looksXmltvUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        return path.endsWith(".xml") || path.endsWith(".xml.gz") || path.endsWith(".gz");
    }

    /** Lookup today's EPG schedule and active/upcoming programmes for a channel. Safe to call on a background thread. */
    EpgSnapshot lookup(String channelName, String tvgId, String sourceEpgUrl, String customEpgUrl,
                       boolean enabled, long nowMs) {
        if (!enabled || (channelName == null || channelName.trim().isEmpty())) return null;
        String normName = normalizeChannelKey(channelName);
        String normTvg = normalizeChannelKey(tvgId);
        if (normName.isEmpty() && normTvg.isEmpty()) return null;

        String dayKey = formatDay(nowMs, CN_TZ);
        String effectiveUrl = (customEpgUrl != null && !customEpgUrl.trim().isEmpty())
            ? customEpgUrl.trim()
            : (sourceEpgUrl != null ? sourceEpgUrl.trim() : "");
        if ("off".equalsIgnoreCase(effectiveUrl) || "none".equalsIgnoreCase(effectiveUrl)) return null;

        String cacheKey = dayKey + "|" + effectiveUrl + "|" + normName + "|" + normTvg;
        synchronized (lock) {
            CachedList cached = channelCache.get(cacheKey);
            if (cached != null && nowMs - cached.fetchedAt < CACHE_TTL_MS) {
                return buildSnapshot(channelName, cached.list, nowMs);
            }
        }

        List<Programme> list = Collections.emptyList();
        if (!effectiveUrl.isEmpty()) {
            if (looksXmltvUrl(effectiveUrl)) {
                list = lookupFromXmltv(effectiveUrl, dayKey, normName, normTvg, nowMs);
            } else {
                list = lookupFromDiyp(effectiveUrl, channelName, tvgId, dayKey);
            }
        }
        if (list.isEmpty() && (customEpgUrl == null || customEpgUrl.trim().isEmpty())) {
            for (String endpoint : DEFAULT_DIYP_ENDPOINTS) {
                list = lookupFromDiyp(endpoint, channelName, tvgId, dayKey);
                if (!list.isEmpty()) break;
            }
        }

        synchronized (lock) {
            channelCache.put(cacheKey, new CachedList(list, nowMs));
        }
        return list.isEmpty() ? null : buildSnapshot(channelName, list, nowMs);
    }

    void clearCache() {
        synchronized (lock) {
            channelCache.clear();
            xmltvCache = null;
        }
    }

    static EpgSnapshot buildSnapshot(String channelName, List<Programme> schedule, long nowMs) {
        if (schedule == null || schedule.isEmpty()) return null;
        Programme current = null;
        Programme next = null;
        for (int i = 0; i < schedule.size(); i++) {
            Programme p = schedule.get(i);
            if (nowMs >= p.startMs && nowMs < p.endMs) {
                current = p;
                if (i + 1 < schedule.size()) next = schedule.get(i + 1);
                break;
            }
            if (p.startMs > nowMs) {
                next = p;
                break;
            }
        }
        return new EpgSnapshot(channelName, current, next, schedule);
    }

    private List<Programme> lookupFromDiyp(String baseUrl, String channelName, String tvgId, String dayKey) {
        Set<String> candidates = new LinkedHashSet<>();
        String q1 = diypQueryName(channelName);
        if (!q1.isEmpty()) candidates.add(q1);
        if (tvgId != null && !tvgId.trim().isEmpty()) candidates.add(tvgId.trim());
        if (channelName != null && !channelName.trim().isEmpty()) candidates.add(channelName.trim());

        for (String ch : candidates) {
            try {
                String url = buildDiypUrl(baseUrl, ch, dayKey);
                URI uri = IptvParser.validateStreamUri(url);
                if (uri == null) continue;
                try (IptvHttp.Reply reply = IptvHttp.open(uri, IptvStore.SUB_UA, "", null, false, 4000, 6000, () -> true)) {
                    if (reply.code < 200 || reply.code >= 300 || reply.stream == null) continue;
                    String text = readBoundedText(reply.stream, MAX_DIYP_BYTES);
                    List<Programme> parsed = parseDiypJson(text, dayKey, CN_TZ);
                    if (!parsed.isEmpty()) return parsed;
                }
            } catch (Exception ignored) {}
        }
        return Collections.emptyList();
    }

    static String buildDiypUrl(String baseUrl, String channelQuery, String dayKey) throws IOException {
        String encodedCh = URLEncoder.encode(channelQuery, "UTF-8");
        String encodedDate = URLEncoder.encode(dayKey, "UTF-8");
        if (baseUrl.contains("{name}") || baseUrl.contains("{ch}")) {
            return baseUrl.replace("{name}", encodedCh).replace("{ch}", encodedCh).replace("{date}", encodedDate);
        }
        String sep = baseUrl.contains("?") ? "&" : "?";
        return baseUrl + sep + "ch=" + encodedCh + "&date=" + encodedDate;
    }

    /** Parse standard DIYP JSON: {"date":"2026-12-04","epg_data":[{"start":"19:00","end":"19:30","title":"..."}]} */
    static List<Programme> parseDiypJson(String jsonText, String fallbackDay, TimeZone tz) {
        if (jsonText == null || jsonText.trim().isEmpty()) return Collections.emptyList();
        TimeZone useTz = tz == null ? CN_TZ : tz;
        try {
            JSONObject obj = new JSONObject(jsonText.trim());
            JSONArray arr = obj.optJSONArray("epg_data");
            if (arr == null) arr = obj.optJSONArray("data");
            if (arr == null || arr.length() == 0) return Collections.emptyList();
            String day = obj.optString("date", fallbackDay);
            if (day == null || !day.matches("\\d{4}-\\d{2}-\\d{2}")) day = fallbackDay;
            long dayStartMs = parseDayStartMs(day, useTz);
            if (dayStartMs <= 0L) return Collections.emptyList();

            List<Programme> out = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject row = arr.optJSONObject(i);
                if (row == null) continue;
                String title = row.optString("title", "").trim();
                String sStr = row.optString("start", "").trim();
                String eStr = row.optString("end", "").trim();
                if (title.isEmpty() || sStr.isEmpty()) continue;
                long startOff = parseHmOffsetMs(sStr);
                if (startOff < 0L) continue;
                long endOff = parseHmOffsetMs(eStr);
                if (endOff < 0L) endOff = startOff + 30 * 60_000L;
                if (endOff <= startOff) endOff += 24 * 60 * 60_000L;
                out.add(new Programme(title, dayStartMs + startOff, dayStartMs + endOff));
            }
            out.sort(Comparator.comparingLong(p -> p.startMs));
            return out;
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
    }

    private List<Programme> lookupFromXmltv(String xmlUrl, String dayKey, String normName, String normTvg, long nowMs) {
        XmltvCacheEntry entry;
        synchronized (lock) {
            entry = xmltvCache;
        }
        if (entry == null || !xmlUrl.equals(entry.url) || !dayKey.equals(entry.dayKey) || nowMs - entry.fetchedAt >= CACHE_TTL_MS) {
            try {
                URI uri = IptvParser.validateStreamUri(xmlUrl);
                if (uri == null) return Collections.emptyList();
                long dayStart = parseDayStartMs(dayKey, CN_TZ);
                long windowStart = dayStart - 2 * 60 * 60_000L;
                long windowEnd = dayStart + 26 * 60 * 60_000L;
                Map<String, List<Programme>> parsed = Collections.emptyMap();
                try (IptvHttp.Reply reply = IptvHttp.open(uri, IptvStore.SUB_UA, "", null, false, 6000, 15000, () -> true)) {
                    if (reply.code >= 200 && reply.code < 300 && reply.stream != null) {
                        parsed = parseXmltv(reply.stream, windowStart, windowEnd);
                    }
                }
                entry = new XmltvCacheEntry(xmlUrl, dayKey, nowMs, parsed);
                synchronized (lock) {
                    xmltvCache = entry;
                }
            } catch (Exception ignored) {
                return Collections.emptyList();
            }
        }
        if (entry == null || entry.byNormalizedKey == null) return Collections.emptyList();
        List<Programme> hit = !normTvg.isEmpty() ? entry.byNormalizedKey.get(normTvg) : null;
        if (hit == null || hit.isEmpty()) hit = entry.byNormalizedKey.get(normName);
        return hit == null ? Collections.emptyList() : hit;
    }

    /** Parse XMLTV (.xml or .xml.gz) keeping only programmes intersecting [windowStartMs, windowEndMs]. */
    static Map<String, List<Programme>> parseXmltv(InputStream rawStream, long windowStartMs, long windowEndMs) throws IOException {
        if (rawStream == null) return Collections.emptyMap();
        PushbackInputStream pb = new PushbackInputStream(new BufferedInputStream(rawStream, 8192), 2);
        byte[] head = new byte[2];
        int n = pb.read(head);
        if (n <= 0) return Collections.emptyMap();
        pb.unread(head, 0, n);
        boolean isGzip = (n == 2 && (head[0] & 0xFF) == 0x1F && (head[1] & 0xFF) == 0x8B);
        InputStream in = isGzip ? new GZIPInputStream(pb, 8192) : pb;
        String xml = readBoundedText(in, MAX_XMLTV_BYTES);

        // 1. Map channel id -> normalized aliases
        Map<String, Set<String>> idToKeys = new HashMap<>();
        int chSearch = 0;
        while (chSearch < xml.length()) {
            Matcher om = XML_CHANNEL_OPEN.matcher(xml);
            if (!om.find(chSearch)) break;
            String id = unescapeXml(om.group(1)).trim();
            int bodyStart = om.end();
            int close = xml.indexOf("</channel>", bodyStart);
            if (close < 0) break;
            chSearch = close + 10;
            String block = xml.substring(bodyStart, close);
            Set<String> aliases = idToKeys.computeIfAbsent(id, k -> new LinkedHashSet<>());
            String normId = normalizeChannelKey(id);
            if (!normId.isEmpty()) aliases.add(normId);
            Matcher dm = XML_DISPLAY_NAME.matcher(block);
            while (dm.find()) {
                String dn = normalizeChannelKey(unescapeXml(dm.group(1)));
                if (!dn.isEmpty()) aliases.add(dn);
            }
        }

        // 2. Extract programmes within time window
        Map<String, List<Programme>> byKey = new HashMap<>();
        Matcher pm = XML_PROGRAMME.matcher(xml);
        while (pm.find()) {
            String attrs = pm.group(1);
            String body = pm.group(2);
            String startStr = "", stopStr = "", chId = "";
            Matcher am = XML_ATTR.matcher(attrs);
            while (am.find()) {
                String k = am.group(1).toLowerCase(Locale.ROOT);
                if ("start".equals(k)) startStr = am.group(2);
                else if ("stop".equals(k)) stopStr = am.group(2);
                else if ("channel".equals(k)) chId = unescapeXml(am.group(2)).trim();
            }
            if (chId.isEmpty() || startStr.isEmpty()) continue;
            long startMs = parseXmltvTime(startStr);
            if (startMs <= 0L) continue;
            long stopMs = stopStr.isEmpty() ? (startMs + 30 * 60_000L) : parseXmltvTime(stopStr);
            if (stopMs <= startMs) stopMs = startMs + 30 * 60_000L;
            if (stopMs < windowStartMs || startMs > windowEndMs) continue;

            Matcher tm = XML_TITLE.matcher(body);
            if (!tm.find()) continue;
            String title = unescapeXml(tm.group(1)).trim();
            if (title.isEmpty()) continue;

            Programme prog = new Programme(title, startMs, stopMs);
            Set<String> keys = idToKeys.get(chId);
            if (keys == null || keys.isEmpty()) {
                String nk = normalizeChannelKey(chId);
                if (!nk.isEmpty()) byKey.computeIfAbsent(nk, k -> new ArrayList<>()).add(prog);
            } else {
                for (String k : keys) {
                    byKey.computeIfAbsent(k, x -> new ArrayList<>()).add(prog);
                }
            }
        }
        for (List<Programme> list : byKey.values()) {
            list.sort(Comparator.comparingLong(p -> p.startMs));
        }
        return byKey;
    }

    /** Parse XMLTV timestamp e.g. "20261204190000 +0800" or "20261204190000". */
    static long parseXmltvTime(String raw) {
        if (raw == null) return -1L;
        String s = raw.trim();
        if (s.length() < 12) return -1L;
        try {
            String digits = s.substring(0, Math.min(14, s.length()));
            while (digits.length() < 14) digits += "0";
            int year = Integer.parseInt(digits.substring(0, 4));
            int month = Integer.parseInt(digits.substring(4, 6));
            int day = Integer.parseInt(digits.substring(6, 8));
            int hour = Integer.parseInt(digits.substring(8, 10));
            int min = Integer.parseInt(digits.substring(10, 12));
            int sec = Integer.parseInt(digits.substring(12, 14));
            TimeZone tz = CN_TZ;
            int space = s.indexOf(' ');
            if (space > 0) {
                String tzPart = s.substring(space + 1).trim();
                if (tzPart.matches("[+-]\\d{4}")) {
                    tz = TimeZone.getTimeZone("GMT" + tzPart.substring(0, 3) + ":" + tzPart.substring(3));
                }
            }
            Calendar cal = Calendar.getInstance(tz, Locale.ROOT);
            cal.clear();
            cal.set(year, month - 1, day, hour, min, sec);
            return cal.getTimeInMillis();
        } catch (Exception ignored) {
            return -1L;
        }
    }

    private static long parseDayStartMs(String yyyyMmDd, TimeZone tz) {
        try {
            String[] p = yyyyMmDd.split("-");
            if (p.length != 3) return -1L;
            Calendar cal = Calendar.getInstance(tz, Locale.ROOT);
            cal.clear();
            cal.set(Integer.parseInt(p[0]), Integer.parseInt(p[1]) - 1, Integer.parseInt(p[2]), 0, 0, 0);
            return cal.getTimeInMillis();
        } catch (Exception ignored) {
            return -1L;
        }
    }

    private static long parseHmOffsetMs(String hm) {
        try {
            String[] p = hm.split(":");
            if (p.length < 2) return -1L;
            int h = Integer.parseInt(p[0].trim());
            int m = Integer.parseInt(p[1].trim());
            int sec = p.length >= 3 ? Integer.parseInt(p[2].trim()) : 0;
            if (h < 0 || h > 24 || m < 0 || m > 59 || sec < 0 || sec > 59) return -1L;
            return ((h * 60L + m) * 60L + sec) * 1000L;
        } catch (Exception ignored) {
            return -1L;
        }
    }

    /** Whether a finished programme is within the channel's catch-up window and has catch-up metadata. */
    static boolean canCatchup(IptvStore.ChannelRecord ch, Programme prog, long nowMs) {
        if (ch == null || prog == null) return false;
        if (ch.catchup.isEmpty() && ch.catchupSource.isEmpty()) return false;
        if (prog.endMs > nowMs) return false;
        int days = ch.catchupDays > 0 ? ch.catchupDays : 7;
        long oldestMs = nowMs - (long) days * 24L * 60L * 60L * 1000L;
        return prog.startMs >= oldestMs;
    }

    /** Build and SSRF-validate a standard IPTV catch-up URL from M3U catchup / catchup-source tags. */
    static String buildCatchupUrl(IptvParser.Line liveLine, String catchupMode, String catchupSource, Programme prog) {
        return buildCatchupUrl(liveLine, catchupMode, catchupSource, prog, System.currentTimeMillis());
    }

    static String buildCatchupUrl(IptvParser.Line liveLine, String catchupMode, String catchupSource, Programme prog, long nowMs) {
        if (liveLine == null || liveLine.url == null || liveLine.url.isEmpty() || prog == null) return null;
        String mode = catchupMode == null ? "" : catchupMode.trim().toLowerCase(Locale.ROOT);
        String src = catchupSource == null ? "" : catchupSource.trim();
        if (mode.isEmpty() && src.isEmpty()) return null;

        String liveUrl = liveLine.url.trim();
        String expanded = src.isEmpty() ? "" : expandCatchupTemplate(src, prog.startMs, prog.endMs, nowMs);
        String candidate;
        if (!expanded.isEmpty()) {
            boolean isAbs = expanded.regionMatches(true, 0, "http://", 0, 7)
                || expanded.regionMatches(true, 0, "https://", 0, 8);
            if ("append".equals(mode) && !isAbs) {
                candidate = appendQueryOrSuffix(liveUrl, expanded);
            } else if (isAbs) {
                candidate = expanded;
            } else if (expanded.startsWith("?") || expanded.startsWith("&")) {
                candidate = appendQueryOrSuffix(liveUrl, expanded);
            } else if (expanded.startsWith("/")) {
                URI base = IptvParser.validateStreamUri(liveUrl);
                if (base == null) return null;
                String port = base.getPort() > 0 ? (":" + base.getPort()) : "";
                candidate = base.getScheme() + "://" + base.getHost() + port + expanded;
            } else {
                candidate = appendQueryOrSuffix(liveUrl, expanded);
            }
        } else {
            // Default Chinese ISP / TiviMate playseek fallback when only catchup="default"/"shift"/"append" is set
            String defQuery = expandCatchupTemplate("?playseek=${(b)yyyyMMddHHmmss}-${(e)yyyyMMddHHmmss}", prog.startMs, prog.endMs, nowMs);
            candidate = appendQueryOrSuffix(liveUrl, defQuery);
        }
        URI valid = IptvParser.validateStreamUri(candidate);
        return valid == null ? null : valid.toASCIIString();
    }

    private static String appendQueryOrSuffix(String baseUrl, String suffix) {
        if (suffix.isEmpty()) return baseUrl;
        if (suffix.startsWith("?")) {
            return baseUrl.contains("?") ? (baseUrl + "&" + suffix.substring(1)) : (baseUrl + suffix);
        }
        if (suffix.startsWith("&")) {
            return baseUrl.contains("?") ? (baseUrl + suffix) : (baseUrl + "?" + suffix.substring(1));
        }
        if (suffix.contains("=") && !suffix.contains("://") && !suffix.startsWith("/")) {
            return baseUrl + (baseUrl.contains("?") ? "&" : "?") + suffix;
        }
        return baseUrl + suffix;
    }

    static String expandCatchupTemplate(String tpl, long startMs, long endMs, long nowMs) {
        if (tpl == null || tpl.isEmpty()) return "";
        Matcher m = CATCHUP_FMT.matcher(tpl);
        StringBuffer sb = new StringBuffer(tpl.length() + 32);
        while (m.find()) {
            boolean isEnd = "e".equals(m.group(1));
            String pattern = m.group(2);
            String modifier = m.group(3);
            TimeZone tz = (modifier != null && modifier.toLowerCase(Locale.ROOT).contains("utc")) ? UTC_TZ : CN_TZ;
            String formatted = formatCatchupPattern(pattern, isEnd ? endMs : startMs, tz);
            m.appendReplacement(sb, Matcher.quoteReplacement(formatted));
        }
        m.appendTail(sb);
        String out = sb.toString();

        long startSec = startMs / 1000L;
        long endSec = endMs / 1000L;
        long durationSec = Math.max(1L, endSec - startSec);
        long offsetSec = Math.max(0L, (nowMs - startMs) / 1000L);

        out = out.replace("{utc}", String.valueOf(startSec))
            .replace("{utcend}", String.valueOf(endSec))
            .replace("{start}", String.valueOf(startSec))
            .replace("{end}", String.valueOf(endSec))
            .replace("{duration}", String.valueOf(durationSec))
            .replace("{offset}", String.valueOf(offsetSec));

        if (out.indexOf('{') >= 0) {
            Calendar startCal = Calendar.getInstance(CN_TZ, Locale.ROOT);
            startCal.setTimeInMillis(startMs);
            Calendar endCal = Calendar.getInstance(CN_TZ, Locale.ROOT);
            endCal.setTimeInMillis(endMs);
            out = out.replace("{Y}", String.format(Locale.ROOT, "%04d", startCal.get(Calendar.YEAR)))
                .replace("{m}", String.format(Locale.ROOT, "%02d", startCal.get(Calendar.MONTH) + 1))
                .replace("{d}", String.format(Locale.ROOT, "%02d", startCal.get(Calendar.DAY_OF_MONTH)))
                .replace("{H}", String.format(Locale.ROOT, "%02d", startCal.get(Calendar.HOUR_OF_DAY)))
                .replace("{M}", String.format(Locale.ROOT, "%02d", startCal.get(Calendar.MINUTE)))
                .replace("{S}", String.format(Locale.ROOT, "%02d", startCal.get(Calendar.SECOND)))
                .replace("{endY}", String.format(Locale.ROOT, "%04d", endCal.get(Calendar.YEAR)))
                .replace("{endm}", String.format(Locale.ROOT, "%02d", endCal.get(Calendar.MONTH) + 1))
                .replace("{endd}", String.format(Locale.ROOT, "%02d", endCal.get(Calendar.DAY_OF_MONTH)))
                .replace("{endH}", String.format(Locale.ROOT, "%02d", endCal.get(Calendar.HOUR_OF_DAY)))
                .replace("{endM}", String.format(Locale.ROOT, "%02d", endCal.get(Calendar.MINUTE)))
                .replace("{endS}", String.format(Locale.ROOT, "%02d", endCal.get(Calendar.SECOND)));
        }
        return out;
    }

    private static String formatCatchupPattern(String pattern, long timeMs, TimeZone tz) {
        if ("timestamp".equalsIgnoreCase(pattern) || "utc".equalsIgnoreCase(pattern)) {
            return String.valueOf(timeMs / 1000L);
        }
        try {
            SimpleDateFormat fmt = new SimpleDateFormat(pattern, Locale.ROOT);
            fmt.setTimeZone(tz == null ? CN_TZ : tz);
            return fmt.format(new Date(timeMs));
        } catch (IllegalArgumentException ignored) {
            SimpleDateFormat fallback = new SimpleDateFormat("yyyyMMddHHmmss", Locale.ROOT);
            fallback.setTimeZone(tz == null ? CN_TZ : tz);
            return fallback.format(new Date(timeMs));
        }
    }

    private static String formatDay(long nowMs, TimeZone tz) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        fmt.setTimeZone(tz);
        return fmt.format(new Date(nowMs));
    }

    private static String readBoundedText(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            int take = Math.min(n, maxBytes - total);
            if (take > 0) {
                out.write(buf, 0, take);
                total += take;
            }
            if (total >= maxBytes) break;
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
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
