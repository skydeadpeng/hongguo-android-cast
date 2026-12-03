package io.github.jackotom.hongguo.android;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Built-in IPTV default sources, 31-province geo/ISP normalizers, dynamic remote ISP registry
 *  parser (backed by GitHub Actions auto-synced unicast playlists), offline fallback sources,
 *  and GitHub raw mirror routing (reusing UpdatePolicy.PROXY_HOSTS + jsDelivr). */
final class IptvDefaults {
    static final String STARTER_SOURCE_ID = "builtin_vbskycn";
    static final String STARTER_SOURCE_NAME = "精选直播（vbskycn）";
    static final String STARTER_SOURCE_URL = "https://raw.githubusercontent.com/vbskycn/iptv/master/tv/iptv4.m3u";

    static final String AUTO_SOURCE_ID = "auto_smart";
    static final String AUTO_SOURCE_NAME = "智能精选（自动测速）";

    static final String REMOTE_ISP_REGISTRY_URL =
        "https://raw.githubusercontent.com/skydeadpeng/hongguo-android-cast/main/iptv/isp-registry.json";
    static final String REPO_ISP_BASE_URL =
        "https://raw.githubusercontent.com/skydeadpeng/hongguo-android-cast/main/iptv/isp/";
    static final long REMOTE_REGISTRY_TTL_MS = 12L * 60L * 60L * 1000L;

    static final String GEO_API_CN_PRIMARY = "https://myip.ipip.net/json";
    static final String GEO_API_CN_FALLBACK = "https://whois.pconline.com.cn/ipJson.jsp?json=true";
    static final String GEO_API_URL = "http://ip-api.com/json/?lang=zh-CN&fields=status,regionName,isp";

    private static final int MAX_REMOTE_PROVINCES = 64;
    private static final int MAX_REMOTE_SPECS_PER_ISP = 10;

    static final class SourceSpec {
        final String name;
        final String url;

        SourceSpec(String name, String url) {
            this.name = name;
            this.url = url;
        }

        JSONObject toJson() throws JSONException {
            return new JSONObject().put("name", name).put("url", url);
        }
    }

    static final class FetchCandidate {
        final URI uri;
        final String routeKey;

        FetchCandidate(URI uri, String routeKey) {
            this.uri = uri;
            this.routeKey = routeKey;
        }
    }

    static final class RemoteRegistry {
        final String updatedAt;
        final int provinceCount;
        final int playlistCount;
        final int totalStreams;
        final List<String> provinces;
        final Map<String, Map<String, List<SourceSpec>>> sourcesByProvince;

        RemoteRegistry(String updatedAt, int provinceCount, int playlistCount, int totalStreams,
                       List<String> provinces, Map<String, Map<String, List<SourceSpec>>> sourcesByProvince) {
            this.updatedAt = updatedAt == null ? "" : updatedAt;
            this.provinceCount = provinceCount;
            this.playlistCount = playlistCount;
            this.totalStreams = totalStreams;
            this.provinces = Collections.unmodifiableList(provinces);
            this.sourcesByProvince = Collections.unmodifiableMap(sourcesByProvince);
        }

        JSONObject metaToJson() throws JSONException {
            return new JSONObject()
                .put("isRemote", true)
                .put("updatedAt", updatedAt)
                .put("provinceCount", provinceCount)
                .put("playlistCount", playlistCount)
                .put("totalStreams", totalStreams);
        }
    }

    static final List<SourceSpec> PUBLIC_SOURCES = Collections.unmodifiableList(Arrays.asList(
        new SourceSpec("vbskycn IPTV4", "https://raw.githubusercontent.com/vbskycn/iptv/master/tv/iptv4.m3u"),
        new SourceSpec("Guovin IPTV-API", "https://raw.githubusercontent.com/Guovin/iptv-api/gd/output/result.m3u"),
        new SourceSpec("Meroser IPTV", "https://raw.githubusercontent.com/Meroser/IPTV/main/IPTV-demo.m3u"),
        new SourceSpec("Fanmingming Live", "https://raw.githubusercontent.com/fanmingming/live/main/tv/m3u/ipv6.m3u")
    ));

    static final List<String> ALL_PROVINCES = Collections.unmodifiableList(Arrays.asList(
        "北京", "天津", "上海", "重庆",
        "河北", "山西", "内蒙古",
        "辽宁", "吉林", "黑龙江",
        "江苏", "浙江", "安徽", "福建", "江西", "山东",
        "河南", "湖北", "湖南",
        "广东", "广西", "海南",
        "四川", "贵州", "云南", "西藏",
        "陕西", "甘肃", "青海", "宁夏", "新疆"
    ));

    private static final Set<String> ALL_PROVINCES_SET = Collections.unmodifiableSet(new LinkedHashSet<>(ALL_PROVINCES));

    /** Built-in 29-province / 55-playlist repository map pointing directly to this project's
     *  GitHub iptv/isp/<code>-<isp>.m3u files, used immediately even before isp-registry.json syncs. */
    static final Map<String, Map<String, List<SourceSpec>>> PROVINCE_SOURCES = buildProvinceSources();

    private static final Map<String, String> PROVINCE_ALIASES = buildProvinceAliases();

    private IptvDefaults() {}

    private static void addRepoProvince(Map<String, Map<String, List<SourceSpec>>> root,
                                        String province, String code, String... isps) {
        Map<String, List<SourceSpec>> byIsp = new LinkedHashMap<>();
        for (String isp : isps) {
            String url = REPO_ISP_BASE_URL + code + "-" + isp + ".m3u";
            byIsp.put(isp, Collections.unmodifiableList(Collections.singletonList(
                new SourceSpec(province + ispLabel(isp) + "单播", url)
            )));
        }
        root.put(province, Collections.unmodifiableMap(byIsp));
    }

    private static Map<String, Map<String, List<SourceSpec>>> buildProvinceSources() {
        Map<String, Map<String, List<SourceSpec>>> root = new LinkedHashMap<>();
        addRepoProvince(root, "北京", "beijing", "telecom", "unicom", "mobile");
        addRepoProvince(root, "上海", "shanghai", "unicom", "mobile");
        addRepoProvince(root, "重庆", "chongqing", "telecom", "broadcast");
        addRepoProvince(root, "河北", "hebei", "mobile");
        addRepoProvince(root, "山西", "shanxi", "mobile");
        addRepoProvince(root, "内蒙古", "neimenggu", "mobile");
        addRepoProvince(root, "辽宁", "liaoning", "mobile", "broadcast");
        addRepoProvince(root, "吉林", "jilin", "mobile");
        addRepoProvince(root, "黑龙江", "heilongjiang", "mobile");
        addRepoProvince(root, "江苏", "jiangsu", "telecom", "unicom", "mobile");
        addRepoProvince(root, "浙江", "zhejiang", "unicom", "mobile", "broadcast");
        addRepoProvince(root, "安徽", "anhui", "telecom", "mobile", "broadcast");
        addRepoProvince(root, "福建", "fujian", "telecom", "mobile", "broadcast");
        addRepoProvince(root, "江西", "jiangxi", "telecom", "mobile", "broadcast");
        addRepoProvince(root, "山东", "shandong", "telecom", "unicom", "mobile");
        addRepoProvince(root, "河南", "henan", "telecom", "mobile");
        addRepoProvince(root, "湖北", "hubei", "mobile");
        addRepoProvince(root, "湖南", "hunan", "mobile", "broadcast");
        addRepoProvince(root, "广东", "guangdong", "unicom", "mobile", "broadcast");
        addRepoProvince(root, "广西", "guangxi", "mobile");
        addRepoProvince(root, "四川", "sichuan", "telecom", "unicom", "mobile");
        addRepoProvince(root, "贵州", "guizhou", "telecom", "mobile");
        addRepoProvince(root, "云南", "yunnan", "mobile");
        addRepoProvince(root, "西藏", "xizang", "mobile");
        addRepoProvince(root, "陕西", "shaanxi", "mobile", "broadcast");
        addRepoProvince(root, "甘肃", "gansu", "mobile");
        addRepoProvince(root, "青海", "qinghai", "mobile");
        addRepoProvince(root, "宁夏", "ningxia", "broadcast");
        addRepoProvince(root, "新疆", "xinjiang", "telecom", "mobile");
        return Collections.unmodifiableMap(root);
    }

    static int builtInProvincePlaylistCount() {
        int count = 0;
        for (Map<String, List<SourceSpec>> byIsp : PROVINCE_SOURCES.values()) {
            for (List<SourceSpec> list : byIsp.values()) count += list.size();
        }
        return count;
    }

    private static Map<String, String> buildProvinceAliases() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("beijing", "北京"); map.put("bj", "北京");
        map.put("tianjin", "天津"); map.put("tj", "天津");
        map.put("shanghai", "上海"); map.put("sh", "上海");
        map.put("chongqing", "重庆"); map.put("cq", "重庆");
        map.put("hebei", "河北"); map.put("he", "河北");
        map.put("shanxi", "山西"); map.put("sx", "山西");
        map.put("neimenggu", "内蒙古"); map.put("inner mongolia", "内蒙古"); map.put("neimeng", "内蒙古"); map.put("nmg", "内蒙古");
        map.put("liaoning", "辽宁"); map.put("ln", "辽宁");
        map.put("jilin", "吉林"); map.put("jl", "吉林");
        map.put("heilongjiang", "黑龙江"); map.put("hlj", "黑龙江");
        map.put("jiangsu", "江苏"); map.put("js", "江苏");
        map.put("zhejiang", "浙江"); map.put("zj", "浙江");
        map.put("anhui", "安徽"); map.put("ah", "安徽");
        map.put("fujian", "福建"); map.put("fj", "福建");
        map.put("jiangxi", "江西"); map.put("jx", "江西");
        map.put("shandong", "山东"); map.put("sd", "山东");
        map.put("henan", "河南"); map.put("ha", "河南");
        map.put("hubei", "湖北"); map.put("hb", "湖北");
        map.put("hunan", "湖南"); map.put("hn", "湖南");
        map.put("guangdong", "广东"); map.put("gd", "广东");
        map.put("guangxi", "广西"); map.put("gx", "广西");
        map.put("hainan", "海南"); map.put("hi", "海南");
        map.put("sichuan", "四川"); map.put("sc", "四川");
        map.put("guizhou", "贵州"); map.put("gz", "贵州");
        map.put("yunnan", "云南"); map.put("yn", "云南");
        map.put("xizang", "西藏"); map.put("tibet", "西藏"); map.put("xz", "西藏");
        map.put("shaanxi", "陕西"); map.put("sn", "陕西");
        map.put("gansu", "甘肃"); map.put("gs", "甘肃");
        map.put("qinghai", "青海"); map.put("qh", "青海");
        map.put("ningxia", "宁夏"); map.put("nx", "宁夏");
        map.put("xinjiang", "新疆"); map.put("xj", "新疆");
        return Collections.unmodifiableMap(map);
    }

    static List<String> provinces() {
        return ALL_PROVINCES;
    }

    static JSONArray provincesJson() {
        JSONArray out = new JSONArray();
        for (String p : ALL_PROVINCES) out.put(p);
        return out;
    }

    static JSONObject provinceIspsJson(RemoteRegistry remote) throws JSONException {
        JSONObject out = new JSONObject();
        String[] ispOrder = {"telecom", "unicom", "mobile", "broadcast"};
        for (String province : ALL_PROVINCES) {
            Map<String, List<SourceSpec>> byIsp = null;
            if (remote != null && remote.sourcesByProvince != null) {
                byIsp = remote.sourcesByProvince.get(province);
            }
            if (byIsp == null || byIsp.isEmpty()) {
                byIsp = PROVINCE_SOURCES.get(province);
            }
            JSONArray arr = new JSONArray();
            if (byIsp != null && !byIsp.isEmpty()) {
                for (String isp : ispOrder) {
                    List<SourceSpec> specs = byIsp.get(isp);
                    if (specs != null && !specs.isEmpty()) arr.put(isp);
                }
            }
            out.put(province, arr);
        }
        return out;
    }

    static JSONArray specsToJson(List<SourceSpec> specs) throws JSONException {
        JSONArray out = new JSONArray();
        if (specs != null) {
            for (SourceSpec spec : specs) out.put(spec.toJson());
        }
        return out;
    }

    static String normalizeProvince(String raw) {
        if (raw == null) return "";
        String clean = raw.trim();
        if (clean.isEmpty()) return "";
        if (ALL_PROVINCES_SET.contains(clean)) return clean;
        String stripped = clean.replace("维吾尔自治区", "")
            .replace("回族自治区", "")
            .replace("壮族自治区", "")
            .replace("自治区", "")
            .replace("特别行政区", "")
            .replace("省", "")
            .replace("市", "")
            .trim();
        if (ALL_PROVINCES_SET.contains(stripped)) return stripped;
        String lower = stripped.toLowerCase(Locale.ROOT)
            .replace(" province", "")
            .replace(" municipality", "")
            .replace(" autonomous region", "")
            .trim();
        String alias = PROVINCE_ALIASES.get(lower);
        return alias == null ? "" : alias;
    }

    static String normalizeIsp(String raw) {
        if (raw == null) return "other";
        String s = raw.toLowerCase(Locale.ROOT);
        if (s.contains("telecom") || s.contains("chinanet") || s.contains("电信")) return "telecom";
        if (s.contains("unicom") || s.contains("联通")) return "unicom";
        if (s.contains("mobile") || s.contains("cmcc") || s.contains("移动")) return "mobile";
        if (s.contains("broadcast") || s.contains("cable") || s.contains("广电")
                || s.contains("有线") || s.contains("华数") || s.contains("歌华")
                || s.contains("天威") || s.contains("珠江宽频")) {
            return "broadcast";
        }
        return "other";
    }

    static String ispLabel(String isp) {
        if ("telecom".equals(isp)) return "电信";
        if ("unicom".equals(isp)) return "联通";
        if ("mobile".equals(isp)) return "移动";
        if ("broadcast".equals(isp)) return "广电";
        return "其他";
    }

    /** Parse the GitHub Actions synced iptv/isp-registry.json payload into a validated immutable registry.
     *  Returns null if malformed or empty. */
    static RemoteRegistry parseRemoteRegistry(String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty()) return null;
        try {
            JSONObject root = new JSONObject(rawJson.trim());
            if (root.optInt("schemaVersion", 0) < 1) return null;
            JSONArray provArr = root.optJSONArray("provinces");
            if (provArr == null || provArr.length() == 0) return null;

            Map<String, Map<String, List<SourceSpec>>> byProvince = new LinkedHashMap<>();
            List<String> provNames = new ArrayList<>();
            int playlistCount = 0;
            int streamSum = 0;

            int limit = Math.min(provArr.length(), MAX_REMOTE_PROVINCES);
            for (int i = 0; i < limit; i++) {
                JSONObject pObj = provArr.optJSONObject(i);
                if (pObj == null) continue;
                String provName = normalizeProvince(pObj.optString("name", ""));
                if (provName.isEmpty()) continue;
                JSONObject ispsObj = pObj.optJSONObject("isps");
                if (ispsObj == null) continue;

                Map<String, List<SourceSpec>> ispMap = new LinkedHashMap<>();
                Iterator<String> keys = ispsObj.keys();
                while (keys.hasNext()) {
                    String rawKey = keys.next();
                    String ispKey = normalizeIsp(rawKey);
                    if ("other".equals(ispKey)) continue;
                    JSONArray arr = ispsObj.optJSONArray(rawKey);
                    if (arr == null || arr.length() == 0) continue;

                    List<SourceSpec> specs = new ArrayList<>();
                    Set<String> seenUrls = new LinkedHashSet<>();
                    int specLimit = Math.min(arr.length(), MAX_REMOTE_SPECS_PER_ISP);
                    for (int j = 0; j < specLimit; j++) {
                        JSONObject item = arr.optJSONObject(j);
                        if (item == null) continue;
                        String rawUrl = item.optString("url", "").trim();
                        URI uri = IptvParser.validateStreamUri(rawUrl);
                        if (uri == null) continue;
                        String canonical = uri.toASCIIString();
                        if (!seenUrls.add(canonical)) continue;
                        String label = item.optString("name", "").trim();
                        if (label.isEmpty()) label = provName + ispLabel(ispKey) + "单播";
                        specs.add(new SourceSpec(label, canonical));
                        playlistCount++;
                        streamSum += Math.max(0, item.optInt("streamCount", 0));
                    }
                    if (!specs.isEmpty()) {
                        ispMap.put(ispKey, Collections.unmodifiableList(specs));
                    }
                }
                if (!ispMap.isEmpty()) {
                    byProvince.put(provName, Collections.unmodifiableMap(ispMap));
                    provNames.add(provName);
                }
            }

            if (byProvince.isEmpty()) return null;
            JSONObject stats = root.optJSONObject("stats");
            int totalStreams = stats != null ? stats.optInt("totalStreams", streamSum) : streamSum;
            String updatedAt = root.optString("updatedAt", "").trim();
            return new RemoteRegistry(updatedAt, byProvince.size(), playlistCount, totalStreams, provNames, byProvince);
        } catch (Exception ignored) {
            return null;
        }
    }

    static List<SourceSpec> provinceSourcesFor(String rawProvince, String rawIsp) {
        return provinceSourcesFor(rawProvince, rawIsp, null);
    }

    static List<SourceSpec> provinceSourcesFor(String rawProvince, String rawIsp, RemoteRegistry remote) {
        String province = normalizeProvince(rawProvince);
        if (province.isEmpty()) return Collections.emptyList();
        String isp = normalizeIsp(rawIsp);

        if (remote != null) {
            List<SourceSpec> fromRemote = lookupProvinceSources(remote.sourcesByProvince, province, isp);
            if (!fromRemote.isEmpty()) return fromRemote;
        }
        return lookupProvinceSources(PROVINCE_SOURCES, province, isp);
    }

    static boolean hasExactProvinceIsp(String rawProvince, String rawIsp, RemoteRegistry remote) {
        String province = normalizeProvince(rawProvince);
        String isp = normalizeIsp(rawIsp);
        if (province.isEmpty() || "other".equals(isp)) return false;
        if (remote != null && remote.sourcesByProvince != null) {
            Map<String, List<SourceSpec>> byIsp = remote.sourcesByProvince.get(province);
            if (byIsp != null && byIsp.get(isp) != null && !byIsp.get(isp).isEmpty()) return true;
            if (byIsp != null && !byIsp.isEmpty()) return false;
        }
        Map<String, List<SourceSpec>> fallback = PROVINCE_SOURCES.get(province);
        return fallback != null && fallback.get(isp) != null && !fallback.get(isp).isEmpty();
    }

    private static List<SourceSpec> lookupProvinceSources(
            Map<String, Map<String, List<SourceSpec>>> sourceMap, String province, String isp) {
        if (sourceMap == null) return Collections.emptyList();
        Map<String, List<SourceSpec>> byIsp = sourceMap.get(province);
        if (byIsp == null || byIsp.isEmpty()) return Collections.emptyList();
        List<SourceSpec> exact = byIsp.get(isp);
        if (exact != null && !exact.isEmpty()) return exact;
        List<SourceSpec> all = new ArrayList<>();
        for (List<SourceSpec> list : byIsp.values()) all.addAll(list);
        return all;
    }

    /** Expand raw.githubusercontent.com URLs into diverse jsDelivr edges + mirror proxies + direct,
     *  ordering Wave 1 across independent CDNs (fastly, gcore, cdn.jsdelivr, gh-proxy.org) so parallel
     *  mirror racing finishes fast, while promoting the last known fastest route to index 0. */
    static List<FetchCandidate> fetchCandidates(URI canonical, String preferredRouteKey) {
        if (canonical == null) return Collections.emptyList();
        if (!"https".equalsIgnoreCase(canonical.getScheme())
                || !"raw.githubusercontent.com".equalsIgnoreCase(canonical.getHost())) {
            return Collections.singletonList(new FetchCandidate(canonical, "direct"));
        }
        String raw = canonical.toASCIIString();
        List<FetchCandidate> list = new ArrayList<>();
        URI fastly = toJsDelivrUri(canonical, "fastly.jsdelivr.net");
        if (fastly != null) list.add(new FetchCandidate(fastly, "fastly"));
        URI gcore = toJsDelivrUri(canonical, "gcore.jsdelivr.net");
        if (gcore != null) list.add(new FetchCandidate(gcore, "gcore"));
        URI jsdelivr = toJsDelivrUri(canonical, "cdn.jsdelivr.net");
        if (jsdelivr != null) list.add(new FetchCandidate(jsdelivr, "jsdelivr"));
        boolean promotedGhProxyOrg = false;
        for (String proxyHost : UpdatePolicy.PROXY_HOSTS) {
            if ("gh-proxy.org".equals(proxyHost)) {
                try {
                    list.add(new FetchCandidate(new URI("https://" + proxyHost + "/" + raw), proxyHost));
                    promotedGhProxyOrg = true;
                } catch (Exception ignored) {}
            }
        }
        for (String proxyHost : UpdatePolicy.PROXY_HOSTS) {
            if (promotedGhProxyOrg && "gh-proxy.org".equals(proxyHost)) continue;
            try {
                list.add(new FetchCandidate(new URI("https://" + proxyHost + "/" + raw), proxyHost));
            } catch (Exception ignored) {}
        }
        list.add(new FetchCandidate(canonical, "direct"));
        if (preferredRouteKey != null && !preferredRouteKey.isEmpty() && list.size() > 1) {
            int idx = -1;
            for (int i = 0; i < list.size(); i++) {
                if (preferredRouteKey.equals(list.get(i).routeKey)) { idx = i; break; }
            }
            if (idx > 0) {
                FetchCandidate winner = list.remove(idx);
                list.add(0, winner);
            }
        }
        return list;
    }

    static URI toJsDelivrUri(URI rawGithub) {
        return toJsDelivrUri(rawGithub, "cdn.jsdelivr.net");
    }

    static URI toJsDelivrUri(URI rawGithub, String cdnHost) {
        if (rawGithub == null || !"raw.githubusercontent.com".equalsIgnoreCase(rawGithub.getHost())) return null;
        if (cdnHost == null || cdnHost.isEmpty()) return null;
        String path = rawGithub.getRawPath();
        if (path == null || !path.startsWith("/")) return null;
        // /{owner}/{repo}/{branch}/{rest...}
        String[] parts = path.substring(1).split("/", 4);
        if (parts.length < 4 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty() || parts[3].isEmpty()) {
            return null;
        }
        try {
            return new URI("https://" + cdnHost + "/gh/" + parts[0] + "/" + parts[1] + "@" + parts[2] + "/" + parts[3]);
        } catch (Exception ignored) {
            return null;
        }
    }
}
