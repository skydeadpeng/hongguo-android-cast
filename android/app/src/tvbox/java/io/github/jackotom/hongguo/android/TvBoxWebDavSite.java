package io.github.jackotom.hongguo.android;

import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

/** Built-in TVBox virtual site (__webdav__) mounting a user's WebDAV / Alist / Nextcloud / NAS directory
 *  for direct 4K folder browsing, natural multi-episode playlist grouping, 206 Range playback via TvBoxProxyServer,
 *  and automatic sibling external subtitle (.srt/.ass/.ssa/.vtt) attachment. */
final class TvBoxWebDavSite {
    static final String SITE_KEY = "__webdav__";
    static final String SITE_NAME = "📂 WebDAV / Alist 云盘";
    private static final int MAX_PROPFIND_BYTES = 4 * 1024 * 1024;
    private static final int MAX_ENTRIES_PER_DIR = 5000;
    private static final int MAX_SUBFOLDER_TABS = 8;
    private static final int MAX_SEARCH_SUBDIRS = 16;
    private static final int MAX_SEARCH_RESULTS = 80;
    private static final long DIR_CACHE_TTL_MS = 30_000L;

    private static final Set<String> VIDEO_EXTS = new HashSet<>(Arrays.asList(
        "mp4", "mkv", "avi", "ts", "m2ts", "mov", "flv", "webm",
        "m4v", "mpg", "mpeg", "wmv", "3gp", "m3u8", "mpd"
    ));
    private static final Set<String> SUBTITLE_EXTS = new HashSet<>(Arrays.asList(
        "srt", "ass", "ssa", "vtt"
    ));

    static final class DavEntry {
        final String decodedPath;
        final String name;
        final boolean isDirectory;
        final long sizeBytes;
        final String contentType;

        DavEntry(String decodedPath, String name, boolean isDirectory, long sizeBytes, String contentType) {
            this.decodedPath = decodedPath;
            this.name = name;
            this.isDirectory = isDirectory;
            this.sizeBytes = sizeBytes;
            this.contentType = contentType == null ? "" : contentType;
        }
    }

    private static final class CachedListing {
        final List<DavEntry> entries;
        final long fetchedAtMs;
        CachedListing(List<DavEntry> entries, long fetchedAtMs) {
            this.entries = entries;
            this.fetchedAtMs = fetchedAtMs;
        }
    }

    private static final Map<String, CachedListing> DIR_CACHE = new ConcurrentHashMap<>();

    private TvBoxWebDavSite() {}

    static void clearCache() {
        DIR_CACHE.clear();
    }

    static JSONObject buildSiteDescriptor() throws JSONException {
        return new JSONObject()
            .put("key", SITE_KEY)
            .put("name", SITE_NAME)
            .put("type", 3)
            .put("api", "builtin_webdav")
            .put("engineKind", "webdav")
            .put("searchable", 1)
            .put("quickSearch", 1)
            .put("filterable", 0)
            .put("changeable", 0);
    }

    /** Resolve and validate the root WebDAV media collection URI.
     *  Enforces HTTPS on public networks; permits cleartext HTTP strictly for private LAN NAS/Alist hosts
     *  (or loopback when allowLoopbackForTest=true) so Basic Auth credentials never cross WAN in cleartext. */
    static URI resolveRootCollectionUri(String rawUrl, boolean allowLoopbackForTest) throws IOException {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            throw new IOException("请先在 TVBox「配置与网盘 → 扫码与备份」中配置 WebDAV / Alist 地址");
        }
        String trimmed = rawUrl.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c <= 0x1F || c == 0x7F) throw new IOException("WebDAV 目录地址包含非法控制字符");
        }
        URI parsed = TvBoxHttp.validateUri(trimmed, allowLoopbackForTest);
        if (parsed == null) {
            throw new IOException("WebDAV 目录地址格式无效");
        }
        String scheme = parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
        String host = parsed.getHost() == null ? "" : parsed.getHost();
        if (!allowLoopbackForTest && TvBoxHttp.isLoopbackHost(host)) {
            throw new IOException("不允许连接到本机回环地址");
        }
        if ("http".equals(scheme) && !allowLoopbackForTest && !isPrivateLanHost(host)) {
            throw new IOException("公网 WebDAV 云盘必须使用 HTTPS 地址（仅家庭局域网 NAS / Alist 允许使用 HTTP）");
        }
        String decodedPath = decodeUriPathPercent(parsed.getRawPath());
        if (decodedPath.isEmpty()) decodedPath = "/";
        if (!decodedPath.startsWith("/")) decodedPath = "/" + decodedPath;
        // If user reused their backup file URL (.../hongguo-backup.json), mount its parent directory
        if (decodedPath.toLowerCase(Locale.ROOT).endsWith(".json")) {
            int slash = decodedPath.lastIndexOf('/');
            decodedPath = slash <= 0 ? "/" : decodedPath.substring(0, slash + 1);
        }
        if (!decodedPath.endsWith("/")) decodedPath = decodedPath + "/";
        return buildUriWithDecodedPath(parsed, decodedPath);
    }

    static boolean isPrivateLanHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) h = h.substring(1, h.length() - 1);
        if (TvBoxHttp.isLoopbackHost(h)) return false;
        if (h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home") || h.indexOf('.') < 0) {
            return !h.contains(":"); // single-label LAN hostname like "nas" or "alist.local"
        }
        if (h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")) return true;
        String[] parts = h.split("\\.");
        if (parts.length == 4) {
            try {
                int a = Integer.parseInt(parts[0]);
                int b = Integer.parseInt(parts[1]);
                int c = Integer.parseInt(parts[2]);
                int d = Integer.parseInt(parts[3]);
                if ((a | b | c | d) < 0 || a > 255 || b > 255 || c > 255 || d > 255) return false;
                if (a == 10) return true;
                if (a == 192 && b == 168) return true;
                if (a == 172 && b >= 16 && b <= 31) return true;
                if (a == 100 && b >= 64 && b <= 127) return true; // Tailscale / CGNAT mesh LAN
            } catch (NumberFormatException ignored) {}
        }
        return false;
    }

    static JSONObject home(TvBoxStore store) throws Exception {
        return home(store, false);
    }

    static JSONObject home(TvBoxStore store, boolean allowLoopbackForTest) throws Exception {
        Creds creds = requireCreds(store, allowLoopbackForTest);
        String rootDecoded = decodeUriPathPercent(creds.rootUri.getRawPath());
        List<DavEntry> entries = listDirectory(creds, rootDecoded, false);

        List<DavEntry> dirs = new ArrayList<>();
        List<DavEntry> videos = new ArrayList<>();
        for (DavEntry e : entries) {
            if (e.isDirectory) dirs.add(e);
            else if (isVideoFile(e.name)) videos.add(e);
        }
        dirs.sort((a, b) -> compareNatural(a.name, b.name));
        videos.sort((a, b) -> compareNatural(a.name, b.name));

        JSONArray classes = new JSONArray();
        JSONArray list = new JSONArray();
        for (DavEntry d : dirs) {
            String tid = encodePathToken(d.decodedPath);
            classes.put(new JSONObject()
                .put("type_id", tid)
                .put("type_name", "📁 " + d.name));
            list.put(toFolderVodItem(d));
        }
        for (DavEntry v : videos) {
            list.put(toFileVodItem(v));
        }
        // If root only has subfolders and zero root videos, also preview videos/items from first subfolder if list is empty
        return new JSONObject()
            .put("page", 1)
            .put("pagecount", 1)
            .put("class", classes)
            .put("list", list);
    }

    static JSONObject category(TvBoxStore store, String tid, String page) throws Exception {
        return category(store, tid, page, false);
    }

    static JSONObject category(TvBoxStore store, String tid, String page, boolean allowLoopbackForTest) throws Exception {
        Creds creds = requireCreds(store, allowLoopbackForTest);
        String rootDecoded = decodeUriPathPercent(creds.rootUri.getRawPath());
        String dirPath = (tid == null || tid.trim().isEmpty()) ? rootDecoded : decodePathToken(tid.trim());
        dirPath = ensureSubPath(rootDecoded, dirPath, true);

        List<DavEntry> entries = listDirectory(creds, dirPath, false);
        List<DavEntry> dirs = new ArrayList<>();
        List<DavEntry> videos = new ArrayList<>();
        for (DavEntry e : entries) {
            if (e.isDirectory) dirs.add(e);
            else if (isVideoFile(e.name)) videos.add(e);
        }
        dirs.sort((a, b) -> compareNatural(a.name, b.name));
        videos.sort((a, b) -> compareNatural(a.name, b.name));

        JSONArray list = new JSONArray();
        for (DavEntry d : dirs) list.put(toFolderVodItem(d));
        for (DavEntry v : videos) list.put(toFileVodItem(v));
        return new JSONObject()
            .put("page", 1)
            .put("pagecount", 1)
            .put("list", list);
    }

    static JSONObject detail(TvBoxStore store, String vodId) throws Exception {
        return detail(store, vodId, false);
    }

    static JSONObject detail(TvBoxStore store, String vodId, boolean allowLoopbackForTest) throws Exception {
        if (vodId == null || vodId.trim().isEmpty()) throw new IOException("缺少云盘条目 ID");
        Creds creds = requireCreds(store, allowLoopbackForTest);
        String rootDecoded = decodeUriPathPercent(creds.rootUri.getRawPath());
        String raw = vodId.trim();

        if (raw.startsWith("dir:")) {
            String dirPath = ensureSubPath(rootDecoded, decodePathToken(raw.substring(4)), true);
            String folderTitle = baseName(dirPath);
            if (folderTitle.isEmpty()) folderTitle = "云盘目录";
            List<DavEntry> entries = listDirectory(creds, dirPath, true);
            List<DavEntry> directVideos = new ArrayList<>();
            List<DavEntry> subDirs = new ArrayList<>();
            int subtitleCount = 0;
            for (DavEntry e : entries) {
                if (e.isDirectory) subDirs.add(e);
                else if (isVideoFile(e.name)) directVideos.add(e);
                else if (isSubtitleFile(e.name)) subtitleCount++;
            }
            directVideos.sort((a, b) -> compareNatural(a.name, b.name));
            subDirs.sort((a, b) -> compareNatural(a.name, b.name));

            List<String> fromTabs = new ArrayList<>();
            List<String> urlGroups = new ArrayList<>();
            if (!directVideos.isEmpty()) {
                fromTabs.add("云盘直连");
                urlGroups.add(joinEpisodeGroup(directVideos));
            }
            int inspected = 0;
            for (DavEntry sub : subDirs) {
                if (inspected >= MAX_SUBFOLDER_TABS) break;
                inspected++;
                try {
                    List<DavEntry> subEntries = listDirectory(creds, sub.decodedPath, true);
                    List<DavEntry> subVideos = new ArrayList<>();
                    for (DavEntry se : subEntries) {
                        if (!se.isDirectory && isVideoFile(se.name)) subVideos.add(se);
                        else if (!se.isDirectory && isSubtitleFile(se.name)) subtitleCount++;
                    }
                    if (!subVideos.isEmpty()) {
                        subVideos.sort((a, b) -> compareNatural(a.name, b.name));
                        fromTabs.add(sanitizePlayToken(sub.name));
                        urlGroups.add(joinEpisodeGroup(subVideos));
                    }
                } catch (Exception ignored) {}
            }
            if (urlGroups.isEmpty()) {
                throw new IOException("该云盘文件夹内未发现可播放的视频文件（支持 MP4/MKV/TS/AVI/MOV/M3U8 等）");
            }
            int totalEps = 0;
            for (String g : urlGroups) totalEps += g.split("#").length;
            String remarks = totalEps + " 个视频" + (subtitleCount > 0 ? (" · 含 " + subtitleCount + " 个外挂字幕") : "");
            JSONObject vod = new JSONObject()
                .put("vod_id", raw)
                .put("vod_name", folderTitle)
                .put("vod_pic", "")
                .put("vod_remarks", remarks)
                .put("type_name", "WebDAV 云盘")
                .put("vod_content", "云盘路径：" + dirPath + (subtitleCount > 0 ? "\n已自动识别同目录外挂字幕（.srt / .ass / .vtt）。" : ""))
                .put("vod_play_from", String.join("$$$", fromTabs))
                .put("vod_play_url", String.join("$$$", urlGroups));
            return new JSONObject().put("list", new JSONArray().put(vod));
        }

        String token = raw.startsWith("file:") ? raw.substring(5) : raw;
        String filePath = ensureSubPath(rootDecoded, decodePathToken(token), false);
        String fileName = baseName(filePath);
        String parentDir = parentDirPath(filePath);

        List<DavEntry> siblings = Collections.emptyList();
        try {
            siblings = listDirectory(creds, parentDir, true);
        } catch (Exception ignored) {}

        DavEntry targetEntry = null;
        List<DavEntry> siblingVideos = new ArrayList<>();
        for (DavEntry e : siblings) {
            if (e.isDirectory) continue;
            if (filePath.equals(e.decodedPath)) targetEntry = e;
            if (isVideoFile(e.name)) siblingVideos.add(e);
        }
        if (targetEntry == null) {
            targetEntry = new DavEntry(filePath, fileName, false, -1L, "");
        }
        List<DavEntry> matchedSubs = matchSiblingSubtitles(fileName, siblings, siblingVideos.size());

        List<String> fromTabs = new ArrayList<>();
        List<String> urlGroups = new ArrayList<>();
        fromTabs.add("云盘直连");
        urlGroups.add(joinEpisodeGroup(Collections.singletonList(targetEntry)));
        if (siblingVideos.size() > 1) {
            siblingVideos.sort((a, b) -> compareNatural(a.name, b.name));
            fromTabs.add("同目录连播(" + siblingVideos.size() + ")");
            urlGroups.add(joinEpisodeGroup(siblingVideos));
        }
        String sizeText = formatSize(targetEntry.sizeBytes);
        String remarks = (sizeText.isEmpty() ? "云盘原画" : sizeText)
            + (matchedSubs.isEmpty() ? "" : (" · 外挂字幕×" + matchedSubs.size()));
        JSONObject vod = new JSONObject()
            .put("vod_id", raw)
            .put("vod_name", stripExtension(fileName))
            .put("vod_pic", "")
            .put("vod_remarks", remarks)
            .put("type_name", "WebDAV 云盘")
            .put("vod_content", "文件：" + fileName + "\n路径：" + parentDir
                + (matchedSubs.isEmpty() ? "" : ("\n已匹配外挂字幕：" + joinSubNames(matchedSubs))))
            .put("vod_play_from", String.join("$$$", fromTabs))
            .put("vod_play_url", String.join("$$$", urlGroups));
        return new JSONObject().put("list", new JSONArray().put(vod));
    }

    static JSONObject search(TvBoxStore store, String keyword) throws Exception {
        return search(store, keyword, false);
    }

    static JSONObject search(TvBoxStore store, String keyword, boolean allowLoopbackForTest) throws Exception {
        String q = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return new JSONObject().put("list", new JSONArray());
        Creds creds = requireCreds(store, allowLoopbackForTest);
        String rootDecoded = decodeUriPathPercent(creds.rootUri.getRawPath());

        List<DavEntry> rootEntries = listDirectory(creds, rootDecoded, true);
        JSONArray out = new JSONArray();
        List<DavEntry> subDirs = new ArrayList<>();
        for (DavEntry e : rootEntries) {
            if (e.isDirectory) {
                subDirs.add(e);
                if (e.name.toLowerCase(Locale.ROOT).contains(q) && out.length() < MAX_SEARCH_RESULTS) {
                    out.put(toFolderVodItem(e));
                }
            } else if (isVideoFile(e.name) && e.name.toLowerCase(Locale.ROOT).contains(q)) {
                if (out.length() < MAX_SEARCH_RESULTS) out.put(toFileVodItem(e));
            }
        }
        int scanned = 0;
        for (DavEntry sub : subDirs) {
            if (scanned >= MAX_SEARCH_SUBDIRS || out.length() >= MAX_SEARCH_RESULTS) break;
            scanned++;
            try {
                List<DavEntry> children = listDirectory(creds, sub.decodedPath, true);
                for (DavEntry c : children) {
                    if (out.length() >= MAX_SEARCH_RESULTS) break;
                    if (c.isDirectory) {
                        if (c.name.toLowerCase(Locale.ROOT).contains(q)) out.put(toFolderVodItem(c));
                    } else if (isVideoFile(c.name) && c.name.toLowerCase(Locale.ROOT).contains(q)) {
                        out.put(toFileVodItem(c));
                    }
                }
            } catch (Exception ignored) {}
        }
        return new JSONObject().put("page", 1).put("pagecount", 1).put("list", out);
    }

    static JSONObject play(TvBoxStore store, String flag, String epUrl) throws Exception {
        return play(store, flag, epUrl, false);
    }

    static JSONObject play(TvBoxStore store, String flag, String epUrl, boolean allowLoopbackForTest) throws Exception {
        if (epUrl == null || epUrl.trim().isEmpty()) throw new IOException("缺少云盘视频路径");
        Creds creds = requireCreds(store, allowLoopbackForTest);
        String rootDecoded = decodeUriPathPercent(creds.rootUri.getRawPath());
        String raw = epUrl.trim();
        String filePath;
        if (raw.startsWith("wdfile:")) {
            filePath = ensureSubPath(rootDecoded, decodePathToken(raw.substring(7)), false);
        } else if (raw.startsWith("http://") || raw.startsWith("https://")) {
            URI u = TvBoxHttp.validateUri(raw, allowLoopbackForTest);
            if (u == null) throw new IOException("云盘视频地址无效");
            filePath = ensureSubPath(rootDecoded, decodeUriPathPercent(u.getRawPath()), false);
        } else {
            filePath = ensureSubPath(rootDecoded, decodePathToken(raw), false);
        }

        URI mediaUri = buildUriWithDecodedPath(creds.rootUri, filePath);
        JSONObject header = new JSONObject();
        header.put("User-Agent", TvBoxHttp.BROWSER_UA);
        if (!creds.authHeader.isEmpty()) {
            header.put("Authorization", creds.authHeader);
        }

        // Discover sibling external subtitles (.srt / .ass / .ssa / .vtt) in the same directory
        JSONArray subs = new JSONArray();
        String parentDir = parentDirPath(filePath);
        String fileName = baseName(filePath);
        try {
            List<DavEntry> siblings = listDirectory(creds, parentDir, true);
            int videoCount = 0;
            for (DavEntry e : siblings) if (!e.isDirectory && isVideoFile(e.name)) videoCount++;
            List<DavEntry> matchedSubs = matchSiblingSubtitles(fileName, siblings, videoCount);
            for (DavEntry sub : matchedSubs) {
                URI subUri = buildUriWithDecodedPath(creds.rootUri, sub.decodedPath);
                String ext = extensionOf(sub.name);
                subs.put(new JSONObject()
                    .put("name", subtitleDisplayLabel(fileName, sub.name))
                    .put("url", subUri.toASCIIString())
                    .put("format", ext)
                    .put("lang", inferSubtitleLang(sub.name)));
            }
        } catch (Exception ignored) {}

        return new JSONObject()
            .put("parse", 0)
            .put("url", mediaUri.toASCIIString())
            .put("header", header)
            .put("subs", subs);
    }

    static int probeCount(TvBoxStore store, boolean allowLoopbackForTest) throws Exception {
        Creds creds = requireCreds(store, allowLoopbackForTest);
        String rootDecoded = decodeUriPathPercent(creds.rootUri.getRawPath());
        List<DavEntry> entries = listDirectory(creds, rootDecoded, false);
        int count = 0;
        for (DavEntry e : entries) {
            if (e.isDirectory || isVideoFile(e.name)) count++;
        }
        return count;
    }

    // ---- Sibling External Subtitle Matching ----

    static List<DavEntry> matchSiblingSubtitles(String videoFileName, List<DavEntry> siblings, int videoCountInDir) {
        if (videoFileName == null || siblings == null || siblings.isEmpty()) return Collections.emptyList();
        String videoStem = stripExtension(videoFileName).toLowerCase(Locale.ROOT);
        List<DavEntry> allSubs = new ArrayList<>();
        List<DavEntry> matched = new ArrayList<>();
        for (DavEntry e : siblings) {
            if (e.isDirectory || !isSubtitleFile(e.name)) continue;
            allSubs.add(e);
            String subStem = stripExtension(e.name).toLowerCase(Locale.ROOT);
            if (subStem.equals(videoStem)) {
                matched.add(e);
            } else if (subStem.startsWith(videoStem) && subStem.length() > videoStem.length()) {
                char sep = subStem.charAt(videoStem.length());
                if (sep == '.' || sep == '_' || sep == '-' || sep == ' ') {
                    matched.add(e);
                }
            }
        }
        // Single-movie folder fallback (e.g. Movie.4K.mkv + chs.ass)
        if (matched.isEmpty() && videoCountInDir == 1 && allSubs.size() <= 4) {
            matched.addAll(allSubs);
        }
        matched.sort((a, b) -> compareNatural(a.name, b.name));
        return matched;
    }

    private static String subtitleDisplayLabel(String videoName, String subName) {
        String vStem = stripExtension(videoName);
        String sStem = stripExtension(subName);
        String ext = extensionOf(subName).toUpperCase(Locale.ROOT);
        if (sStem.length() > vStem.length() && sStem.regionMatches(true, 0, vStem, 0, vStem.length())) {
            String suffix = sStem.substring(vStem.length()).replaceAll("^[._\\-\\s]+", "").trim();
            if (!suffix.isEmpty()) return suffix + " (" + ext + ")";
        }
        return subName;
    }

    private static String inferSubtitleLang(String subName) {
        String lower = subName == null ? "" : subName.toLowerCase(Locale.ROOT);
        if (lower.contains("cht") || lower.contains("zh-tw") || lower.contains("zh-hk") || lower.contains("繁")) return "zh-Hant";
        if (lower.contains("chs") || lower.contains("zh") || lower.contains("chi") || lower.contains("简") || lower.contains("中")) return "zh";
        if (lower.contains(".en") || lower.contains("_en") || lower.contains("eng") || lower.contains("英")) return "en";
        if (lower.contains("jpn") || lower.contains(".ja") || lower.contains("日")) return "ja";
        return "zh";
    }

    private static String joinSubNames(List<DavEntry> subs) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < subs.size(); i++) {
            if (i > 0) sb.append("、");
            sb.append(subs.get(i).name);
        }
        return sb.toString();
    }

    // ---- WebDAV PROPFIND Networking & Streaming SAX Parser ----

    private static final class Creds {
        final URI rootUri;
        final String authHeader;
        final boolean allowLoopbackForTest;

        Creds(URI rootUri, String authHeader, boolean allowLoopbackForTest) {
            this.rootUri = rootUri;
            this.authHeader = authHeader;
            this.allowLoopbackForTest = allowLoopbackForTest;
        }
    }

    private static Creds requireCreds(TvBoxStore store, boolean allowLoopbackForTest) throws IOException {
        if (store == null) throw new IOException("TVBox 存储未初始化");
        String[] raw = store.getWebDavMediaCredentials();
        URI root = resolveRootCollectionUri(raw[0], allowLoopbackForTest);
        String auth = WebDavSyncClient.basicAuthHeader(raw[1], raw[2]);
        return new Creds(root, auth, allowLoopbackForTest);
    }

    private static List<DavEntry> listDirectory(Creds creds, String decodedDirPath, boolean allowCache) throws IOException {
        String normDir = decodedDirPath.endsWith("/") ? decodedDirPath : (decodedDirPath + "/");
        String cacheKey = creds.rootUri.getScheme() + "://" + creds.rootUri.getAuthority() + normDir;
        long now = System.currentTimeMillis();
        if (allowCache) {
            CachedListing cached = DIR_CACHE.get(cacheKey);
            if (cached != null && now - cached.fetchedAtMs < DIR_CACHE_TTL_MS) {
                return cached.entries;
            }
        }

        URI dirUri = buildUriWithDecodedPath(creds.rootUri, normDir);
        TvBoxHttp.Options opt = new TvBoxHttp.Options();
        opt.method = "PROPFIND";
        opt.allowLoopback = creds.allowLoopbackForTest;
        opt.maxBytes = MAX_PROPFIND_BYTES;
        opt.connectTimeoutMs = 8_000;
        opt.readTimeoutMs = 15_000;
        opt.headers.put("Depth", "1");
        opt.headers.put("User-Agent", TvBoxHttp.BROWSER_UA);
        if (!creds.authHeader.isEmpty()) {
            opt.headers.put("Authorization", creds.authHeader);
        }
        String propBody = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
            + "<d:propfind xmlns:d=\"DAV:\"><d:prop>"
            + "<d:displayname/><d:resourcetype/><d:getcontentlength/><d:getcontenttype/>"
            + "</d:prop></d:propfind>";
        opt.body = propBody.getBytes(StandardCharsets.UTF_8);
        opt.contentType = "application/xml; charset=utf-8";

        TvBoxHttp.BytesReply reply = TvBoxHttp.fetchBytes(dirUri.toASCIIString(), opt, () -> true);
        if (reply.code == 401 || reply.code == 403) {
            throw new IOException("WebDAV 云盘鉴权失败（HTTP " + reply.code + "），请检查用户名与应用密码");
        }
        if (reply.code == 404) {
            throw new IOException("WebDAV 云盘目录不存在（HTTP 404）：" + normDir);
        }
        if (reply.code != 207 && (reply.code < 200 || reply.code >= 300)) {
            throw new IOException("WebDAV 目录读取失败（HTTP " + reply.code + "）");
        }

        List<DavEntry> parsed = parseMultiStatus(reply.bytes, normDir);
        if (DIR_CACHE.size() > 64) DIR_CACHE.clear();
        DIR_CACHE.put(cacheKey, new CachedListing(parsed, now));
        return parsed;
    }

    static List<DavEntry> parseMultiStatus(byte[] xmlBytes, String requestedDecodedDir) throws IOException {
        if (xmlBytes == null || xmlBytes.length == 0) return Collections.emptyList();
        if (xmlBytes.length > MAX_PROPFIND_BYTES) throw new IOException("WebDAV 目录响应过大");
        final String xml;
        try {
            xml = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)
                .decode(ByteBuffer.wrap(xmlBytes))
                .toString();
        } catch (CharacterCodingException e) {
            throw new IOException("WebDAV XML 编码无效", e);
        }
        if (xml.indexOf('\0') >= 0 || xml.matches("(?is).*<!\\s*(?:DOCTYPE|ENTITY)\\b.*")) {
            throw new IOException("WebDAV XML 禁止 DTD 或外部实体");
        }

        String selfTrimmed = trimTrailingSlash(requestedDecodedDir);
        List<DavEntry> out = new ArrayList<>();
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setValidating(false);
            for (String feat : Arrays.asList(
                    "http://xml.org/sax/features/external-general-entities",
                    "http://xml.org/sax/features/external-parameter-entities",
                    "http://apache.org/xml/features/nonvalidating/load-external-dtd")) {
                try { factory.setFeature(feat, false); } catch (ParserConfigurationException | SAXException ignored) {}
            }
            XMLReader reader = factory.newSAXParser().getXMLReader();
            reader.setEntityResolver((pub, sys) -> { throw new SAXException("External entity rejected"); });

            DefaultHandler handler = new DefaultHandler() {
                final Deque<String> path = new ArrayDeque<>();
                final StringBuilder text = new StringBuilder();
                boolean inResponse;
                boolean inPropstat;
                boolean inProp;
                boolean inResourceType;
                String respHref = "";
                String okDisplayName = "";
                boolean okCollection;
                long okSize = -1L;
                String okContentType = "";

                String psStatus = "";
                String psDisplayName = "";
                boolean psCollection;
                long psSize = -1L;
                String psContentType = "";

                @Override
                public void startElement(String ns, String local, String qname, Attributes attrs) throws SAXException {
                    if (path.size() >= 32) throw new SAXException("XML depth exceeded");
                    String tag = stripPrefix(local.isEmpty() ? qname : local).toLowerCase(Locale.ROOT);
                    path.push(tag);
                    text.setLength(0);
                    if ("response".equals(tag)) {
                        inResponse = true;
                        respHref = "";
                        okDisplayName = "";
                        okCollection = false;
                        okSize = -1L;
                        okContentType = "";
                    } else if (inResponse && "propstat".equals(tag)) {
                        inPropstat = true;
                        psStatus = "";
                        psDisplayName = "";
                        psCollection = false;
                        psSize = -1L;
                        psContentType = "";
                    } else if (inPropstat && "prop".equals(tag)) {
                        inProp = true;
                    } else if (inProp && "resourcetype".equals(tag)) {
                        inResourceType = true;
                    } else if (inResourceType && "collection".equals(tag)) {
                        psCollection = true;
                    }
                }

                @Override
                public void characters(char[] ch, int start, int length) throws SAXException {
                    if (text.length() + length <= 16384) {
                        text.append(ch, start, length);
                    }
                }

                @Override
                public void endElement(String ns, String local, String qname) throws SAXException {
                    String tag = stripPrefix(local.isEmpty() ? qname : local).toLowerCase(Locale.ROOT);
                    String val = text.toString().trim();
                    if (inResponse && !inPropstat && "href".equals(tag) && respHref.isEmpty()) {
                        respHref = val;
                    } else if (inPropstat && !inProp && "status".equals(tag)) {
                        psStatus = val;
                    } else if (inProp) {
                        if ("displayname".equals(tag)) {
                            psDisplayName = val;
                        } else if ("getcontentlength".equals(tag)) {
                            try { psSize = Long.parseLong(val); } catch (NumberFormatException ignored) {}
                        } else if ("getcontenttype".equals(tag)) {
                            psContentType = val;
                        } else if ("resourcetype".equals(tag)) {
                            inResourceType = false;
                        } else if ("prop".equals(tag)) {
                            inProp = false;
                        }
                    }
                    if (inPropstat && "propstat".equals(tag)) {
                        inPropstat = false;
                        boolean isOk = psStatus.isEmpty() || psStatus.contains(" 200 ");
                        if (isOk) {
                            if (psCollection) okCollection = true;
                            if (!psDisplayName.isEmpty()) okDisplayName = psDisplayName;
                            if (psSize >= 0L) okSize = psSize;
                            if (!psContentType.isEmpty()) okContentType = psContentType;
                        }
                    } else if (inResponse && "response".equals(tag)) {
                        inResponse = false;
                        if (out.size() < MAX_ENTRIES_PER_DIR) {
                            DavEntry entry = buildDavEntry(respHref, okCollection, okDisplayName, okSize, okContentType, selfTrimmed);
                            if (entry != null) out.add(entry);
                        }
                    }
                    text.setLength(0);
                    if (!path.isEmpty()) path.pop();
                }

                @Override public void error(SAXParseException e) throws SAXException { throw e; }
                @Override public void fatalError(SAXParseException e) throws SAXException { throw e; }
            };
            reader.setContentHandler(handler);
            reader.setErrorHandler(handler);
            reader.parse(new InputSource(new StringReader(xml)));
            return out;
        } catch (ParserConfigurationException | SAXException e) {
            throw new IOException("WebDAV 目录 XML 解析失败", e);
        }
    }

    private static DavEntry buildDavEntry(String rawHref, boolean isCollection, String propDisplayName,
                                          long sizeBytes, String contentType, String selfTrimmed) {
        if (rawHref == null || rawHref.trim().isEmpty()) return null;
        String href = rawHref.trim();
        String rawPath = href;
        if (href.startsWith("http://") || href.startsWith("https://")) {
            int schemeEnd = href.indexOf("://");
            int pathSlash = href.indexOf('/', schemeEnd + 3);
            rawPath = pathSlash >= 0 ? href.substring(pathSlash) : "/";
        }
        int qIdx = rawPath.indexOf('?');
        if (qIdx >= 0) rawPath = rawPath.substring(0, qIdx);
        boolean hrefEndsSlash = rawPath.length() > 1 && rawPath.endsWith("/");
        String decoded = decodeUriPathPercent(rawPath);
        if (decoded.isEmpty() || !decoded.startsWith("/") || decoded.contains("/../") || decoded.endsWith("/..")) {
            return null;
        }
        String trimmed = trimTrailingSlash(decoded);
        if (trimmed.equals(selfTrimmed)) return null; // Skip current directory self entry
        // Only accept direct children of selfTrimmed
        String expectedParent = selfTrimmed.isEmpty() ? "/" : (selfTrimmed + "/");
        if (!"/".equals(expectedParent)) {
            if (!trimmed.startsWith(expectedParent)) return null;
            String rel = trimmed.substring(expectedParent.length());
            if (rel.isEmpty() || rel.indexOf('/') >= 0) return null;
        } else {
            String rel = trimmed.startsWith("/") ? trimmed.substring(1) : trimmed;
            if (rel.isEmpty() || rel.indexOf('/') >= 0) return null;
        }

        boolean isDir = isCollection || hrefEndsSlash || "httpd/unix-directory".equalsIgnoreCase(contentType);
        String canonicalPath = isDir ? (trimmed + "/") : trimmed;
        String name = baseName(trimmed);
        if (name.isEmpty() && propDisplayName != null) name = propDisplayName.trim();
        if (name.isEmpty() || name.startsWith(".") || WebDavSyncClient.DEFAULT_FILENAME.equalsIgnoreCase(name)) {
            return null;
        }
        return new DavEntry(canonicalPath, name, isDir, sizeBytes, contentType);
    }

    // ---- Natural Episode Sorting & Helpers ----

    static int compareNatural(String a, String b) {
        if (a == null || b == null) return a == null ? (b == null ? 0 : -1) : 1;
        int ia = 0, ib = 0;
        int na = a.length(), nb = b.length();
        while (ia < na && ib < nb) {
            char ca = a.charAt(ia);
            char cb = b.charAt(ib);
            if (isAsciiDigit(ca) && isAsciiDigit(cb)) {
                int za = ia;
                while (za < na && a.charAt(za) == '0') za++;
                int ea = za;
                while (ea < na && isAsciiDigit(a.charAt(ea))) ea++;

                int zb = ib;
                while (zb < nb && b.charAt(zb) == '0') zb++;
                int eb = zb;
                while (eb < nb && isAsciiDigit(b.charAt(eb))) eb++;

                int lenA = ea - za;
                int lenB = eb - zb;
                if (lenA != lenB) return Integer.compare(lenA, lenB);
                for (int k = 0; k < lenA; k++) {
                    char da = a.charAt(za + k);
                    char db = b.charAt(zb + k);
                    if (da != db) return Character.compare(da, db);
                }
                int rawLenA = ea - ia;
                int rawLenB = eb - ib;
                if (rawLenA != rawLenB) return Integer.compare(rawLenA, rawLenB);
                ia = ea;
                ib = eb;
                continue;
            }
            char la = Character.toLowerCase(ca);
            char lb = Character.toLowerCase(cb);
            if (la != lb) return Character.compare(la, lb);
            ia++;
            ib++;
        }
        return Integer.compare(na - ia, nb - ib);
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static JSONObject toFolderVodItem(DavEntry d) throws JSONException {
        return new JSONObject()
            .put("vod_id", "dir:" + encodePathToken(d.decodedPath))
            .put("vod_name", d.name)
            .put("vod_pic", "")
            .put("vod_remarks", "📁 文件夹")
            .put("vod_tag", "folder");
    }

    private static JSONObject toFileVodItem(DavEntry f) throws JSONException {
        String size = formatSize(f.sizeBytes);
        String ext = extensionOf(f.name).toUpperCase(Locale.ROOT);
        String remark = size.isEmpty() ? ext : (ext + " · " + size);
        return new JSONObject()
            .put("vod_id", "file:" + encodePathToken(f.decodedPath))
            .put("vod_name", stripExtension(f.name))
            .put("vod_pic", "")
            .put("vod_remarks", remark);
    }

    private static String joinEpisodeGroup(List<DavEntry> videos) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < videos.size(); i++) {
            DavEntry v = videos.get(i);
            if (i > 0) sb.append('#');
            sb.append(sanitizePlayToken(stripExtension(v.name)))
              .append("$wdfile:")
              .append(encodePathToken(v.decodedPath));
        }
        return sb.toString();
    }

    private static String sanitizePlayToken(String s) {
        if (s == null || s.isEmpty()) return "正片";
        return s.replace('$', '＄').replace('#', '＃').replace("\r", "").replace("\n", " ").trim();
    }

    static String encodePathToken(String path) {
        return Base64.encodeToString(
            (path == null ? "/" : path).getBytes(StandardCharsets.UTF_8),
            Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING
        );
    }

    static String decodePathToken(String token) throws IOException {
        if (token == null || token.isEmpty()) return "/";
        if (token.startsWith("/")) return token;
        try {
            byte[] bytes = Base64.decode(token, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new IOException("云盘路径参数无效");
        }
    }

    private static String ensureSubPath(String rootDecodedDir, String candidatePath, boolean asDirectory) throws IOException {
        if (candidatePath == null || candidatePath.isEmpty() || !candidatePath.startsWith("/")) {
            throw new IOException("云盘路径格式无效");
        }
        if (candidatePath.contains("/../") || candidatePath.endsWith("/..") || candidatePath.indexOf('\0') >= 0) {
            throw new IOException("禁止越权访问上级云盘路径");
        }
        String rootPrefix = rootDecodedDir.endsWith("/") ? rootDecodedDir : (rootDecodedDir + "/");
        String normalized = asDirectory
            ? (candidatePath.endsWith("/") ? candidatePath : (candidatePath + "/"))
            : trimTrailingSlash(candidatePath);
        if (!"/".equals(rootPrefix)) {
            String check = normalized.endsWith("/") ? normalized : (normalized + "/");
            if (!check.startsWith(rootPrefix)) {
                throw new IOException("云盘路径超出已挂载根目录范围");
            }
        }
        return normalized;
    }

    private static URI buildUriWithDecodedPath(URI base, String decodedPath) throws IOException {
        try {
            return new URI(base.getScheme(), null, base.getHost(), base.getPort(), decodedPath, null, null);
        } catch (URISyntaxException e) {
            throw new IOException("无法构造云盘资源地址：" + decodedPath, e);
        }
    }

    /** Decode %HH UTF-8 sequences in a URI path while preserving literal '+' signs (e.g. HDR10+.mkv). */
    static String decodeUriPathPercent(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) return "";
        if (rawPath.indexOf('%') < 0) return rawPath;
        byte[] src = rawPath.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream(src.length);
        for (int i = 0; i < src.length; i++) {
            int b = src[i] & 0xFF;
            if (b == '%' && i + 2 < src.length) {
                int hi = Character.digit((char) (src[i + 1] & 0xFF), 16);
                int lo = Character.digit((char) (src[i + 2] & 0xFF), 16);
                if (hi >= 0 && lo >= 0) {
                    out.write((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            out.write(b);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String stripPrefix(String qname) {
        int colon = qname.indexOf(':');
        return colon >= 0 ? qname.substring(colon + 1) : qname;
    }

    private static String trimTrailingSlash(String p) {
        if (p == null || p.length() <= 1) return p == null ? "" : p;
        int end = p.length();
        while (end > 1 && p.charAt(end - 1) == '/') end--;
        return p.substring(0, end);
    }

    private static String baseName(String p) {
        String t = trimTrailingSlash(p);
        int slash = t.lastIndexOf('/');
        return slash >= 0 ? t.substring(slash + 1) : t;
    }

    private static String parentDirPath(String p) {
        String t = trimTrailingSlash(p);
        int slash = t.lastIndexOf('/');
        return slash <= 0 ? "/" : t.substring(0, slash + 1);
    }

    private static String extensionOf(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return (dot > 0 && dot < name.length() - 1) ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }

    private static String stripExtension(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    static boolean isVideoFile(String name) {
        return VIDEO_EXTS.contains(extensionOf(name));
    }

    static boolean isSubtitleFile(String name) {
        return SUBTITLE_EXTS.contains(extensionOf(name));
    }

    static String formatSize(long bytes) {
        if (bytes < 0L) return "";
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        }
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.0f MB", bytes / (1024.0 * 1024.0));
        }
        if (bytes >= 1024L) {
            return String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0);
        }
        return bytes + " B";
    }
}
