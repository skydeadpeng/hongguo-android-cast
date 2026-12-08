package io.github.jackotom.hongguo.android;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure Java M3U/M3U8 and TVBox-style TXT IPTV playlist parser with automatic
 *  same-channel multi-line aggregation and strict stream URL validation. */
final class IptvParser {
    static final int MAX_INPUT_CHARS = 4 * 1024 * 1024;
    static final int MAX_CHANNELS = 5000;
    static final int MAX_LINES_PER_CHANNEL = 20;
    static final String DEFAULT_GROUP = "未分组";

    private static final Pattern ATTR = Pattern.compile("([A-Za-z0-9_-]+)\\s*=\\s*\"([^\"]*)\"");

    private IptvParser() {}

    static final class Line {
        final String url;
        final String userAgent;
        final String referer;
        final String label;
        final String drmType;
        final String drmKey;
        final Map<String, String> drmLicenseHeaders;
        final String manifestType;
        final Map<String, String> extraHeaders;

        Line(String url, String userAgent, String referer, String label) {
            this(url, userAgent, referer, label, "", "", null, "", null);
        }

        Line(String url, String userAgent, String referer, String label,
             String drmType, String drmKey, Map<String, String> drmLicenseHeaders,
             String manifestType, Map<String, String> extraHeaders) {
            this.url = url;
            this.userAgent = userAgent == null ? "" : userAgent;
            this.referer = referer == null ? "" : referer;
            this.label = label == null ? "" : label;
            this.drmType = drmType == null ? "" : drmType;
            this.drmKey = drmKey == null ? "" : drmKey;
            this.drmLicenseHeaders = (drmLicenseHeaders == null || drmLicenseHeaders.isEmpty())
                ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(drmLicenseHeaders));
            this.manifestType = manifestType == null ? "" : manifestType;
            this.extraHeaders = (extraHeaders == null || extraHeaders.isEmpty())
                ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(extraHeaders));
        }

        boolean hasDrm() {
            return !drmType.isEmpty() && !drmKey.isEmpty();
        }
    }

    static final class Channel {
        final String id;
        final String name;
        final String group;
        final String logo;
        final String tvgId;
        final List<Line> lines;
        final String catchup;
        final String catchupSource;
        final int catchupDays;

        Channel(String id, String name, String group, String logo, String tvgId, List<Line> lines) {
            this(id, name, group, logo, tvgId, lines, "", "", 0);
        }

        Channel(String id, String name, String group, String logo, String tvgId, List<Line> lines,
                String catchup, String catchupSource, int catchupDays) {
            this.id = id;
            this.name = name;
            this.group = group;
            this.logo = logo;
            this.tvgId = tvgId;
            this.lines = Collections.unmodifiableList(lines);
            this.catchup = catchup == null ? "" : catchup;
            this.catchupSource = catchupSource == null ? "" : catchupSource;
            this.catchupDays = Math.max(0, Math.min(30, catchupDays));
        }
    }

    static final class Playlist {
        final List<String> groups;
        final List<Channel> channels;
        final String epgUrl;

        Playlist(List<String> groups, List<Channel> channels) {
            this(groups, channels, "");
        }

        Playlist(List<String> groups, List<Channel> channels, String epgUrl) {
            this.groups = Collections.unmodifiableList(groups);
            this.channels = Collections.unmodifiableList(channels);
            this.epgUrl = epgUrl == null ? "" : epgUrl;
        }
    }

    private static final class MutableChannel {
        final String id;
        final String name;
        final String group;
        String logo;
        String tvgId;
        String catchup;
        String catchupSource;
        int catchupDays;
        final List<Line> lines = new ArrayList<>();
        final Set<String> seenUrls = new LinkedHashSet<>();

        MutableChannel(String id, String name, String group, String logo, String tvgId,
                       String catchup, String catchupSource, int catchupDays) {
            this.id = id;
            this.name = name;
            this.group = group;
            this.logo = logo;
            this.tvgId = tvgId;
            this.catchup = catchup == null ? "" : catchup;
            this.catchupSource = catchupSource == null ? "" : catchupSource;
            this.catchupDays = Math.max(0, Math.min(30, catchupDays));
        }
    }

    static Playlist parse(String rawInput) {
        if (rawInput == null || rawInput.isEmpty()) {
            return new Playlist(Collections.emptyList(), Collections.emptyList());
        }
        String text = rawInput.length() > MAX_INPUT_CHARS ? rawInput.substring(0, MAX_INPUT_CHARS) : rawInput;
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);

        boolean looksM3u = containsM3uMarkers(text);
        LinkedHashMap<String, MutableChannel> byKey = new LinkedHashMap<>();
        LinkedHashSet<String> groups = new LinkedHashSet<>();
        String[] epgHolder = new String[]{""};

        if (looksM3u) {
            parseM3u(text, byKey, groups, epgHolder);
        } else {
            parseTxt(text, byKey, groups);
            if (byKey.isEmpty()) {
                parseM3u(text, byKey, groups, epgHolder);
            }
        }

        List<Channel> channels = new ArrayList<>(byKey.size());
        for (MutableChannel item : byKey.values()) {
            if (!item.lines.isEmpty()) {
                channels.add(new Channel(item.id, item.name, item.group, item.logo, item.tvgId,
                    new ArrayList<>(item.lines), item.catchup, item.catchupSource, item.catchupDays));
            }
        }
        return new Playlist(new ArrayList<>(groups), channels, epgHolder[0]);
    }

    private static boolean containsM3uMarkers(String text) {
        int limit = Math.min(text.length(), 8192);
        String head = text.substring(0, limit);
        return head.contains("#EXTM3U") || head.contains("#EXTINF");
    }

    private static void parseM3u(String text, Map<String, MutableChannel> byKey, Set<String> groups, String[] epgHolder) {
        String pendingName = "";
        String pendingGroup = DEFAULT_GROUP;
        String pendingLogo = "";
        String pendingTvgId = "";
        String pendingUa = "";
        String pendingReferer = "";
        String pendingCatchup = "";
        String pendingCatchupSource = "";
        int pendingCatchupDays = 0;
        String pendingRawDrmType = "";
        String pendingRawDrmKey = "";
        String pendingManifestType = "";
        Map<String, String> pendingExtraHeaders = new LinkedHashMap<>();
        boolean hasExtinf = false;

        int len = text.length();
        int start = 0;
        while (start < len) {
            int end = text.indexOf('\n', start);
            if (end < 0) end = len;
            String line = trimLine(text, start, end);
            start = end + 1;
            if (line.isEmpty()) continue;

            if (line.startsWith("#")) {
                if (line.startsWith("#EXTM3U") && epgHolder != null && epgHolder[0].isEmpty()) {
                    Matcher hm = ATTR.matcher(line);
                    while (hm.find()) {
                        String hk = hm.group(1).toLowerCase(Locale.ROOT);
                        if ("url-tvg".equals(hk) || "x-tvg-url".equals(hk)) {
                            String rawUrls = hm.group(2).trim();
                            for (String part : rawUrls.split(",")) {
                                URI valid = validateStreamUri(part.trim());
                                if (valid != null) {
                                    epgHolder[0] = valid.toASCIIString();
                                    break;
                                }
                            }
                            if (!epgHolder[0].isEmpty()) break;
                        }
                    }
                } else if (line.startsWith("#EXTINF")) {
                    if (hasExtinf) {
                        // Orphan EXTINF without a stream URL; reset stale per-item options.
                        pendingUa = "";
                        pendingReferer = "";
                        pendingRawDrmType = "";
                        pendingRawDrmKey = "";
                        pendingManifestType = "";
                        pendingExtraHeaders.clear();
                    }
                    hasExtinf = true;
                    pendingName = "";
                    pendingGroup = DEFAULT_GROUP;
                    pendingLogo = "";
                    pendingTvgId = "";
                    pendingCatchup = "";
                    pendingCatchupSource = "";
                    pendingCatchupDays = 0;

                    int comma = findExtinfComma(line);
                    String meta = comma >= 0 ? line.substring(0, comma) : line;
                    String display = comma >= 0 ? line.substring(comma + 1).trim() : "";

                    Matcher matcher = ATTR.matcher(meta);
                    String tvgName = "";
                    while (matcher.find()) {
                        String key = matcher.group(1).toLowerCase(Locale.ROOT);
                        String rawVal = matcher.group(2);
                        String val = cleanText(rawVal, 1024);
                        switch (key) {
                            case "group-title":
                                if (!val.isEmpty()) pendingGroup = cleanText(val, 64);
                                break;
                            case "tvg-logo":
                                pendingLogo = sanitizeLogoUrl(val);
                                break;
                            case "tvg-id":
                                pendingTvgId = cleanText(val, 128);
                                break;
                            case "tvg-name":
                                tvgName = cleanText(val, 120);
                                break;
                            case "user-agent":
                            case "http-user-agent":
                                pendingUa = cleanHeader(val);
                                break;
                            case "referer":
                            case "http-referrer":
                                pendingReferer = cleanHeader(val);
                                break;
                            case "catchup":
                                pendingCatchup = sanitizeCatchupMode(val);
                                break;
                            case "catchup-source":
                                pendingCatchupSource = sanitizeCatchupSource(rawVal);
                                break;
                            case "catchup-days":
                            case "timeshift":
                                pendingCatchupDays = parseCatchupDays(val);
                                break;
                            default:
                                break;
                        }
                    }
                    if ((!pendingCatchup.isEmpty() || !pendingCatchupSource.isEmpty()) && pendingCatchupDays <= 0) {
                        pendingCatchupDays = 7;
                    }
                    pendingName = cleanText(display.isEmpty() ? tvgName : display, 120);
                } else if (line.startsWith("#EXTGRP:")) {
                    String grp = cleanText(line.substring(8), 64);
                    if (!grp.isEmpty()) pendingGroup = grp;
                } else if (line.startsWith("#EXTVLCOPT:")) {
                    String opt = line.substring(11).trim();
                    if (opt.regionMatches(true, 0, "http-user-agent=", 0, 16)) {
                        pendingUa = cleanHeader(opt.substring(16));
                    } else if (opt.regionMatches(true, 0, "http-referrer=", 0, 14)) {
                        pendingReferer = cleanHeader(opt.substring(14));
                    }
                } else if (line.regionMatches(true, 0, "#KODIPROP:", 0, 10)
                        || line.regionMatches(true, 0, "#EXTVLCOPT:inputstream", 0, 22)) {
                    int colon = line.indexOf(':');
                    String prop = colon >= 0 ? line.substring(colon + 1).trim() : "";
                    int eq = prop.indexOf('=');
                    if (eq > 0) {
                        String pk = prop.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                        String pv = prop.substring(eq + 1).trim();
                        if (pk.endsWith("license_type")) {
                            String dt = IptvDrmHelper.normalizeDrmType(pv);
                            if (!dt.isEmpty()) pendingRawDrmType = dt;
                        } else if (pk.endsWith("license_key")) {
                            pendingRawDrmKey = pv;
                        } else if (pk.endsWith("manifest_type")) {
                            String mt = IptvDrmHelper.normalizeManifestType(pv);
                            if (!mt.isEmpty()) pendingManifestType = mt;
                        } else if (pk.endsWith("stream_headers") || pk.endsWith("http-headers")) {
                            IptvDrmHelper.parseQueryStyleHeaders(pv, pendingExtraHeaders);
                        }
                    }
                } else if (line.regionMatches(true, 0, "#EXTHTTP:", 0, 9)) {
                    Map<String, String> extHdrs = IptvDrmHelper.parseExtHttpJson(line.substring(9).trim());
                    for (Map.Entry<String, String> e : extHdrs.entrySet()) {
                        String lk = e.getKey().toLowerCase(Locale.ROOT);
                        if ("user-agent".equals(lk)) pendingUa = e.getValue();
                        else if ("referer".equals(lk) || "referrer".equals(lk)) pendingReferer = e.getValue();
                        else pendingExtraHeaders.put(e.getKey(), e.getValue());
                    }
                }
                continue;
            }

            if (!hasExtinf && !line.regionMatches(true, 0, "http://", 0, 7) && !line.regionMatches(true, 0, "https://", 0, 8)) {
                continue;
            }
            ParsedUrl parsed = parseStreamUrl(line, pendingUa, pendingReferer, pendingExtraHeaders,
                pendingRawDrmType, pendingRawDrmKey, pendingManifestType);
            if (parsed != null) {
                String name = pendingName.isEmpty() ? fallbackChannelName(parsed.url) : pendingName;
                String group = pendingGroup.isEmpty() ? DEFAULT_GROUP : pendingGroup;
                addChannelLine(byKey, groups, group, name, pendingLogo, pendingTvgId,
                    pendingCatchup, pendingCatchupSource, pendingCatchupDays, parsed);
            }
            hasExtinf = false;
            pendingName = "";
            pendingGroup = DEFAULT_GROUP;
            pendingLogo = "";
            pendingTvgId = "";
            pendingUa = "";
            pendingReferer = "";
            pendingCatchup = "";
            pendingCatchupSource = "";
            pendingCatchupDays = 0;
            pendingRawDrmType = "";
            pendingRawDrmKey = "";
            pendingManifestType = "";
            pendingExtraHeaders.clear();
        }
    }

    private static void parseTxt(String text, Map<String, MutableChannel> byKey, Set<String> groups) {
        String currentGroup = DEFAULT_GROUP;
        int len = text.length();
        int start = 0;
        while (start < len) {
            int end = text.indexOf('\n', start);
            if (end < 0) end = len;
            String line = trimLine(text, start, end);
            start = end + 1;
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue;

            int comma = line.indexOf(',');
            if (comma <= 0 || comma >= line.length() - 1) continue;
            String left = cleanText(line.substring(0, comma), 120);
            String right = line.substring(comma + 1).trim();
            if (left.isEmpty() || right.isEmpty()) continue;
            if ("#genre#".equalsIgnoreCase(right)) {
                currentGroup = cleanText(left, 64);
                if (currentGroup.isEmpty()) currentGroup = DEFAULT_GROUP;
                continue;
            }
            // TXT lines may pack backup sources with '#' (only split when next piece starts with http/https).
            List<String> candidates = splitTxtUrls(right);
            for (String candidate : candidates) {
                ParsedUrl parsed = parseStreamUrl(candidate, "", "");
                if (parsed != null) {
                    addChannelLine(byKey, groups, currentGroup, left, "", "", "", "", 0, parsed);
                }
            }
        }
    }

    private static List<String> splitTxtUrls(String raw) {
        List<String> out = new ArrayList<>();
        int start = 0;
        int idx = 0;
        while ((idx = raw.indexOf('#', idx)) >= 0) {
            String rest = raw.substring(idx + 1).trim();
            if (rest.regionMatches(true, 0, "http://", 0, 7) || rest.regionMatches(true, 0, "https://", 0, 8)) {
                String piece = raw.substring(start, idx).trim();
                if (!piece.isEmpty()) out.add(piece);
                start = idx + 1;
            }
            idx++;
        }
        String tail = raw.substring(start).trim();
        if (!tail.isEmpty()) out.add(tail);
        return out;
    }

    private static void addChannelLine(Map<String, MutableChannel> byKey, Set<String> groups,
                                       String group, String name, String logo, String tvgId,
                                       String catchup, String catchupSource, int catchupDays, ParsedUrl parsed) {
        String key = channelKey(group, name);
        MutableChannel entry = byKey.get(key);
        if (entry == null) {
            if (byKey.size() >= MAX_CHANNELS) return;
            entry = new MutableChannel(channelId(key), name, group, logo, tvgId, catchup, catchupSource, catchupDays);
            byKey.put(key, entry);
            groups.add(group);
        } else {
            if (entry.logo.isEmpty() && !logo.isEmpty()) entry.logo = logo;
            if (entry.tvgId.isEmpty() && !tvgId.isEmpty()) entry.tvgId = tvgId;
            if (entry.catchup.isEmpty() && catchup != null && !catchup.isEmpty()) entry.catchup = catchup;
            if (entry.catchupSource.isEmpty() && catchupSource != null && !catchupSource.isEmpty()) entry.catchupSource = catchupSource;
            if (entry.catchupDays <= 0 && catchupDays > 0) entry.catchupDays = catchupDays;
        }
        if (entry.lines.size() >= MAX_LINES_PER_CHANNEL) return;
        String dedupKey = parsed.url + "\0" + parsed.userAgent + "\0" + parsed.referer + "\0" + parsed.drmType + "\0" + parsed.drmKey;
        if (entry.seenUrls.add(dedupKey)) {
            entry.lines.add(new Line(parsed.url, parsed.userAgent, parsed.referer, parsed.label,
                parsed.drmType, parsed.drmKey, parsed.drmLicenseHeaders, parsed.manifestType, parsed.extraHeaders));
        }
    }

    static String channelKey(String group, String name) {
        return (group == null ? DEFAULT_GROUP : group.trim()).toLowerCase(Locale.ROOT)
            + "\u0000" + (name == null ? "" : name.trim()).toLowerCase(Locale.ROOT);
    }

    static String channelId(String key) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(18);
            out.append("ch_");
            for (int i = 0; i < 8; i++) out.append(String.format(Locale.ROOT, "%02x", hash[i] & 255));
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static final class ParsedUrl {
        final String url;
        final String userAgent;
        final String referer;
        final String label;
        final String drmType;
        final String drmKey;
        final Map<String, String> drmLicenseHeaders;
        final String manifestType;
        final Map<String, String> extraHeaders;

        ParsedUrl(String url, String userAgent, String referer, String label) {
            this(url, userAgent, referer, label, "", "", Collections.emptyMap(), "", Collections.emptyMap());
        }

        ParsedUrl(String url, String userAgent, String referer, String label,
                  String drmType, String drmKey, Map<String, String> drmLicenseHeaders,
                  String manifestType, Map<String, String> extraHeaders) {
            this.url = url;
            this.userAgent = userAgent;
            this.referer = referer;
            this.label = label;
            this.drmType = drmType == null ? "" : drmType;
            this.drmKey = drmKey == null ? "" : drmKey;
            this.drmLicenseHeaders = drmLicenseHeaders == null ? Collections.emptyMap() : drmLicenseHeaders;
            this.manifestType = manifestType == null ? "" : manifestType;
            this.extraHeaders = extraHeaders == null ? Collections.emptyMap() : extraHeaders;
        }
    }

    /** Parse a stream line, stripping optional '$label' suffix and '|User-Agent=...&Referer=...' headers. */
    static ParsedUrl parseStreamUrl(String raw, String defaultUa, String defaultReferer) {
        return parseStreamUrl(raw, defaultUa, defaultReferer, null, "", "", "");
    }

    static ParsedUrl parseStreamUrl(String raw, String defaultUa, String defaultReferer,
                                    Map<String, String> defaultExtraHeaders,
                                    String rawDrmType, String rawDrmKey, String rawManifestType) {
        if (raw == null) return null;
        String value = raw.trim();
        if (value.isEmpty() || value.length() > 4096) return null;

        String label = "";
        String ua = defaultUa == null ? "" : defaultUa;
        String referer = defaultReferer == null ? "" : defaultReferer;
        Map<String, String> extra = new LinkedHashMap<>();
        if (defaultExtraHeaders != null) extra.putAll(defaultExtraHeaders);

        // Handle Kodi/TVBox style inline headers: url|User-Agent=...&Referer=...&Origin=...
        int pipe = value.indexOf('|');
        if (pipe > 0) {
            String headerPart = value.substring(pipe + 1).trim();
            value = value.substring(0, pipe).trim();
            for (String pair : headerPart.split("&")) {
                int eq = pair.indexOf('=');
                if (eq <= 0) continue;
                String rawName = pair.substring(0, eq).trim();
                String k = rawName.toLowerCase(Locale.ROOT);
                String v = cleanHeader(pair.substring(eq + 1));
                if (k.equals("user-agent")) ua = v;
                else if (k.equals("referer") || k.equals("referrer")) referer = v;
                else {
                    String safeName = IptvDrmHelper.sanitizeHeaderName(rawName);
                    if (!safeName.isEmpty() && !v.isEmpty() && extra.size() < 16) {
                        extra.put(safeName, v);
                    }
                }
            }
        }

        // Handle TVBox style '$线路标签' suffix (only if after path/query and no spaces before $).
        int dollar = value.indexOf('$');
        if (dollar > 8) {
            String candidateLabel = cleanText(value.substring(dollar + 1), 32);
            String candidateUrl = value.substring(0, dollar).trim();
            if (isAllowedStreamUrl(candidateUrl)) {
                value = candidateUrl;
                label = candidateLabel;
            }
        }

        URI uri = validateStreamUri(value);
        if (uri == null) return null;

        String effectiveDrmType = rawDrmType == null ? "" : rawDrmType;
        if (effectiveDrmType.isEmpty() && rawDrmKey != null && !rawDrmKey.isEmpty()) {
            // Auto-infer ClearKey vs Widevine when license_key is present without license_type
            String rk = rawDrmKey.trim();
            if (rk.startsWith("{") || rk.contains(":") && !rk.regionMatches(true, 0, "http", 0, 4)) {
                effectiveDrmType = IptvDrmHelper.DRM_CLEARKEY;
            }
        }
        Map<String, String> licenseHeaders = new LinkedHashMap<>();
        String normalizedDrmKey = "";
        if (!effectiveDrmType.isEmpty() && rawDrmKey != null && !rawDrmKey.isEmpty()) {
            normalizedDrmKey = IptvDrmHelper.normalizeLicenseKey(effectiveDrmType, rawDrmKey, licenseHeaders);
            if (normalizedDrmKey.isEmpty()) effectiveDrmType = "";
        } else {
            effectiveDrmType = "";
        }

        String effectiveManifest = rawManifestType == null ? "" : rawManifestType;
        if (effectiveManifest.isEmpty() && uri.getPath() != null && uri.getPath().toLowerCase(Locale.ROOT).endsWith(".mpd")) {
            effectiveManifest = "mpd";
        }

        return new ParsedUrl(uri.toASCIIString(), ua, referer, label,
            effectiveDrmType, normalizedDrmKey, licenseHeaders, effectiveManifest, extra);
    }

    /** Allow http/https IPTV streams including IPv6 and LAN udpxy; block loopback & unsafe schemes. */
    static URI validateStreamUri(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 4096) return null;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c <= 0x1F || c == 0x7F) return null;
        }
        try {
            URI uri = new URI(raw.trim());
            String scheme = uri.getScheme();
            if (scheme == null) return null;
            String lowerScheme = scheme.toLowerCase(Locale.ROOT);
            if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) return null;
            String host = uri.getHost();
            if (host == null || host.isEmpty()) return null;
            if (isBlockedLoopbackHost(host)) return null;
            int port = uri.getPort();
            if (port == 0 || port > 65535) return null;
            return uri;
        } catch (URISyntaxException ignored) {
            return null;
        }
    }

    static boolean isAllowedStreamUrl(String raw) {
        return validateStreamUri(raw) != null;
    }

    /** Block localhost / loopback / unspecified addresses to prevent local-service SSRF. */
    static boolean isBlockedLoopbackHost(String host) {
        if (host == null || host.isEmpty()) return true;
        String clean = host.trim().toLowerCase(Locale.ROOT);
        if (clean.startsWith("[") && clean.endsWith("]")) clean = clean.substring(1, clean.length() - 1);
        if (clean.equals("localhost") || clean.endsWith(".localhost") || clean.equals("0.0.0.0") || clean.equals("::") || clean.equals("::1")) {
            return true;
        }
        if (clean.startsWith("127.")) return true;
        return false;
    }

    static boolean isBlockedLoopbackAddress(InetAddress address) {
        if (address == null) return true;
        if (address.isLoopbackAddress() || address.isAnyLocalAddress()) return true;
        if (address instanceof Inet4Address) {
            byte[] b = address.getAddress();
            int first = b[0] & 255;
            if (first == 0 || first == 127) return true;
        } else if (address instanceof Inet6Address) {
            byte[] b = address.getAddress();
            // Reject IPv4-mapped loopback ::ffff:127.x.x.x or ::ffff:0.x.x.x
            boolean v4Mapped = true;
            for (int i = 0; i < 10; i++) if (b[i] != 0) { v4Mapped = false; break; }
            if (v4Mapped && (b[10] & 255) == 0xff && (b[11] & 255) == 0xff) {
                int first = b[12] & 255;
                if (first == 0 || first == 127) return true;
            }
        }
        return false;
    }

    /** Detect RFC 2544 benchmark / Clash-style VPN Fake-IP addresses (198.18.0.0/15).
     *  Real private LAN ranges (192.168/16, 10/8, 172.16/12) return false so udpxy keeps working. */
    static boolean isFakeIpAddress(InetAddress address) {
        if (!(address instanceof Inet4Address)) return false;
        byte[] b = address.getAddress();
        int a = b[0] & 255;
        int c = b[1] & 255;
        return a == 198 && (c == 18 || c == 19);
    }

    static String sanitizeLogoUrl(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 1024) return "";
        String value = raw.trim();
        try {
            URI uri = new URI(value);
            if (!"https".equalsIgnoreCase(uri.getScheme())) return "";
            String host = uri.getHost();
            if (host == null || host.isEmpty() || isBlockedLoopbackHost(host)) return "";
            return uri.toASCIIString();
        } catch (URISyntaxException ignored) {
            return "";
        }
    }

    private static int findExtinfComma(String line) {
        boolean inQuotes = false;
        for (int i = 7; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') inQuotes = !inQuotes;
            else if (c == ',' && !inQuotes) return i;
        }
        return -1;
    }

    private static String fallbackChannelName(String url) {
        try {
            URI uri = new URI(url);
            String path = uri.getPath();
            if (path != null && !path.isEmpty()) {
                int slash = path.lastIndexOf('/');
                String tail = slash >= 0 ? path.substring(slash + 1) : path;
                tail = cleanText(tail, 60);
                if (!tail.isEmpty()) return tail;
            }
            return cleanText(uri.getHost(), 60);
        } catch (Exception ignored) {
            return "直播频道";
        }
    }

    private static String trimLine(String text, int start, int end) {
        while (start < end && (text.charAt(start) <= ' ')) start++;
        while (end > start && (text.charAt(end - 1) <= ' ')) end--;
        return text.substring(start, end);
    }

    private static String cleanText(String value, int max) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
        return clean.length() > max ? clean.substring(0, max) : clean;
    }

    static String sanitizeCatchupMode(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String clean = raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "");
        return clean.length() > 24 ? clean.substring(0, 24) : clean;
    }

    static String sanitizeCatchupSource(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String clean = raw.replaceAll("[\\r\\n\\p{Cc}]", "").trim();
        if (clean.isEmpty() || clean.length() > 1024) return "";
        String lower = clean.toLowerCase(Locale.ROOT);
        if (lower.startsWith("javascript:") || lower.startsWith("file:") || lower.startsWith("data:") || lower.startsWith("content:")) {
            return "";
        }
        return clean;
    }

    static int parseCatchupDays(String raw) {
        if (raw == null || raw.isEmpty()) return 0;
        try {
            int days = Integer.parseInt(raw.trim().replaceAll("[^0-9]", ""));
            return Math.max(0, Math.min(30, days));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static String cleanHeader(String value) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\r\\n\\p{Cc}]", "").trim();
        return clean.length() > 256 ? clean.substring(0, 256) : clean;
    }
}
