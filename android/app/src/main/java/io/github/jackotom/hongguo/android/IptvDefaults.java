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

    /** Offline fallback ISP sources used when the remote GitHub ISP registry is not yet cached/reachable. */
    static final Map<String, Map<String, List<SourceSpec>>> PROVINCE_SOURCES = buildProvinceSources();

    private static final Map<String, String> PROVINCE_ALIASES = buildProvinceAliases();

    private IptvDefaults() {}

    private static Map<String, Map<String, List<SourceSpec>>> buildProvinceSources() {
        Map<String, Map<String, List<SourceSpec>>> root = new LinkedHashMap<>();

        Map<String, List<SourceSpec>> jiangsu = new LinkedHashMap<>();
        jiangsu.put("mobile", Collections.unmodifiableList(Arrays.asList(
            new SourceSpec("江苏移动(cicivi)", "https://raw.githubusercontent.com/cicivi/jsyd-iptv/main/m3u/iptv.m3u8"),
            new SourceSpec("江苏移动(molu)", "https://raw.githubusercontent.com/molu8072/IPTV/main/%E6%B1%9F%E8%8B%8F%E7%A7%BB%E5%8A%A8.m3u"),
            new SourceSpec("江苏移动(0x13)", "https://raw.githubusercontent.com/0x1301FDF/iptv/main/iptv.m3u8")
        )));
        jiangsu.put("unicom", Collections.unmodifiableList(Arrays.asList(
            new SourceSpec("江苏联通(JSLT)", "https://raw.githubusercontent.com/cainiaoxiaoyuan/JSLT_iptv/main/JSLT.m3u8"),
            new SourceSpec("江苏联通(lesca)", "https://raw.githubusercontent.com/lesca/jiangsu-iptv/main/iptv_js_full-latest.m3u")
        )));
        jiangsu.put("telecom", Collections.unmodifiableList(Collections.singletonList(
            new SourceSpec("江苏电信(ott)", "https://raw.githubusercontent.com/beckjimmy1005-beep/jsiptv/main/JSIPTV.m3u")
        )));
        root.put("江苏", Collections.unmodifiableMap(jiangsu));

        Map<String, List<SourceSpec>> beijing = new LinkedHashMap<>();
        beijing.put("telecom", Collections.unmodifiableList(Collections.singletonList(
            new SourceSpec("北京电信(laobaitv)", "https://raw.githubusercontent.com/zqs1qiwan/laobaitv/main/chinatelecom/beijing/main.m3u")
        )));
        beijing.put("unicom", Collections.unmodifiableList(Collections.singletonList(
            new SourceSpec("北京联通(laobaitv)", "https://raw.githubusercontent.com/zqs1qiwan/laobaitv/main/chinaunicom/beijing/main.m3u")
        )));
        beijing.put("mobile", Collections.unmodifiableList(Collections.singletonList(
            new SourceSpec("北京移动OTT(laobaitv)", "https://raw.githubusercontent.com/zqs1qiwan/laobaitv/main/chinamobile/beijing/ott/main.m3u")
        )));
        root.put("北京", Collections.unmodifiableMap(beijing));

        Map<String, List<SourceSpec>> shandong = new LinkedHashMap<>();
        shandong.put("mobile", Collections.unmodifiableList(Collections.singletonList(
            new SourceSpec("山东移动(laobaitv)", "https://raw.githubusercontent.com/zqs1qiwan/laobaitv/main/chinamobile/shandong/main.m3u")
        )));
        shandong.put("unicom", Collections.unmodifiableList(Collections.singletonList(
            new SourceSpec("山东联通·济南(laobaitv)", "https://raw.githubusercontent.com/zqs1qiwan/laobaitv/main/chinaunicom/shandong/jinan/main.m3u")
        )));
        root.put("山东", Collections.unmodifiableMap(shandong));

        Map<String, List<SourceSpec>> sichuan = new LinkedHashMap<>();
        sichuan.put("telecom", Collections.unmodifiableList(Collections.singletonList(
            new SourceSpec("四川电信·成都(laobaitv)", "https://raw.githubusercontent.com/zqs1qiwan/laobaitv/main/chinatelecom/sichuan/chengdu/main.m3u")
        )));
        sichuan.put("mobile", Collections.unmodifiableList(Collections.singletonList(
            new SourceSpec("四川移动(laobaitv)", "https://raw.githubusercontent.com/zqs1qiwan/laobaitv/main/chinamobile/sichuan/main.m3u")
        )));
        root.put("四川", Collections.unmodifiableMap(sichuan));

        Map<String, List<SourceSpec>> xinjiang = new LinkedHashMap<>();
        xinjiang.put("telecom", Collections.unmodifiableList(Collections.singletonList(
            new SourceSpec("新疆电信(laobaitv)", "https://raw.githubusercontent.com/zqs1qiwan/laobaitv/main/chinatelecom/xinjiang/main.m3u")
        )));
        xinjiang.put("mobile", Collections.unmodifiableList(Collections.singletonList(
            new SourceSpec("新疆移动(laobaitv)", "https://raw.githubusercontent.com/zqs1qiwan/laobaitv/main/chinamobile/xinjiang/main.m3u")
        )));
        root.put("新疆", Collections.unmodifiableMap(xinjiang));

        Map<String, List<SourceSpec>> guizhou = new LinkedHashMap<>();
        guizhou.put("telecom", Collections.unmodifiableList(Collections.singletonList(
            new SourceSpec("贵州电信(laobaitv)", "https://raw.githubusercontent.com/zqs1qiwan/laobaitv/main/chinatelecom/guizhou/main.m3u")
        )));
        root.put("贵州", Collections.unmodifiableMap(guizhou));

        return Collections.unmodifiableMap(root);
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

    /** Expand raw.githubusercontent.com URLs into mirror + jsDelivr + direct candidates,
     *  prioritizing the last known fastest working route. Non-GitHub URLs stay untouched. */
    static List<FetchCandidate> fetchCandidates(URI canonical, String preferredRouteKey) {
        if (canonical == null) return Collections.emptyList();
        if (!"https".equalsIgnoreCase(canonical.getScheme())
                || !"raw.githubusercontent.com".equalsIgnoreCase(canonical.getHost())) {
            return Collections.singletonList(new FetchCandidate(canonical, "direct"));
        }
        String raw = canonical.toASCIIString();
        List<FetchCandidate> list = new ArrayList<>();
        for (String proxyHost : UpdatePolicy.PROXY_HOSTS) {
            try {
                list.add(new FetchCandidate(new URI("https://" + proxyHost + "/" + raw), proxyHost));
            } catch (Exception ignored) {}
        }
        URI jsdelivr = toJsDelivrUri(canonical);
        if (jsdelivr != null) {
            list.add(new FetchCandidate(jsdelivr, "jsdelivr"));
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
        if (rawGithub == null || !"raw.githubusercontent.com".equalsIgnoreCase(rawGithub.getHost())) return null;
        String path = rawGithub.getRawPath();
        if (path == null || !path.startsWith("/")) return null;
        // /{owner}/{repo}/{branch}/{rest...}
        String[] parts = path.substring(1).split("/", 4);
        if (parts.length < 4 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty() || parts[3].isEmpty()) {
            return null;
        }
        try {
            return new URI("https://cdn.jsdelivr.net/gh/" + parts[0] + "/" + parts[1] + "@" + parts[2] + "/" + parts[3]);
        } catch (Exception ignored) {
            return null;
        }
    }
}
