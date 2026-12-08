package io.github.jackotom.hongguo.android;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure Java standard Chinese TV channel logo resolver & group classifier.
 *  Provides zero-configuration HTTPS jsDelivr CDN logos (fanmingming/live) whenever
 *  an M3U/TXT or provincial ISP playlist omits tvg-logo or carries stripped HTTP logos,
 *  without altering raw persisted catalog data. */
final class IptvLogoResolver {
    private static final String CDN_BASE = "https://fastly.jsdelivr.net/gh/fanmingming/live@main/tv/";

    private static final Pattern BRACKET_NOISE = Pattern.compile(
        "(?i)[\\[(（【][^\\])）】]{0,16}[\\])）】]");
    private static final Pattern TAIL_BITRATE_QUALITY = Pattern.compile(
        "(?i)(?:\\s+|[-_])?(?:[0-9]{1,2}(?:\\.[0-9]+)?m(?:1080p?|720p?|576p?|4k)?|超高清|超清|高清|标清|蓝光|原画|极速|流畅|fhd|uhd|hd|sd|1080p?|720p?|576p?|480p?|hevc|h265|h264|ipv6|ipv4|频道|台)+$");
    private static final Pattern CCTV_NUM = Pattern.compile(
        "(?i)^(?:cctv|中央|央视)[\\s\\-_]*([0-9]{1,2})(\\+)?(?:[^0-9].*)?$");
    private static final Pattern CCTV_UHD = Pattern.compile(
        "(?i)^(?:cctv|中央|央视)[\\s\\-_]*(4k|8k|16)(?:[^0-9].*)?$");
    private static final Pattern CGTN_MATCH = Pattern.compile(
        "(?i)^cgtn[\\s\\-_]*(纪录|法语|俄语|西语|西班牙语|阿语|阿拉伯语|英语|documentary|french|russian|spanish|arabic)?.*$");
    private static final Pattern CETV_MATCH = Pattern.compile(
        "(?i)^(?:cetv|中国教育)[\\s\\-_]*([1-4]).*$");

    private static final Map<String, String> EXACT_LOGOS;
    private static final List<String> SATELLITE_PREFIXES;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        // CCTV specialty & CHC channels
        m.put("cctv风云剧场", "CCTV风云剧场");
        m.put("风云剧场", "CCTV风云剧场");
        m.put("cctv第一剧场", "CCTV第一剧场");
        m.put("第一剧场", "CCTV第一剧场");
        m.put("cctv怀旧剧场", "CCTV怀旧剧场");
        m.put("怀旧剧场", "CCTV怀旧剧场");
        m.put("cctv风云音乐", "CCTV风云音乐");
        m.put("风云音乐", "CCTV风云音乐");
        m.put("cctv风云足球", "CCTV风云足球");
        m.put("风云足球", "CCTV风云足球");
        m.put("cctv世界地理", "CCTV世界地理");
        m.put("世界地理", "CCTV世界地理");
        m.put("cctv兵器科技", "CCTV兵器科技");
        m.put("兵器科技", "CCTV兵器科技");
        m.put("cctv女性时尚", "CCTV女性时尚");
        m.put("女性时尚", "CCTV女性时尚");
        m.put("cctv央视台球", "CCTV央视台球");
        m.put("央视台球", "CCTV央视台球");
        m.put("cctv高尔夫网球", "CCTV高尔夫网球");
        m.put("高尔夫网球", "CCTV高尔夫网球");
        m.put("cctv央视文化精品", "CCTV央视文化精品");
        m.put("央视文化精品", "CCTV央视文化精品");
        m.put("cctv卫生健康", "CCTV卫生健康");
        m.put("chc高清电影", "CHC高清电影");
        m.put("chc动作电影", "CHC动作电影");
        m.put("chc家庭影院", "CHC家庭影院");
        m.put("chc影迷电影", "CHC高清电影");

        // Kids & popular national channels
        m.put("金鹰卡通", "金鹰卡通");
        m.put("卡酷少儿", "卡酷少儿");
        m.put("北京卡酷", "卡酷少儿");
        m.put("卡酷动画", "卡酷少儿");
        m.put("哈哈炫动", "哈哈炫动");
        m.put("炫动卡通", "哈哈炫动");
        m.put("嘉佳卡通", "嘉佳卡通");
        m.put("优漫卡通", "优漫卡通");
        m.put("第一财经", "第一财经");
        m.put("新视觉", "新视觉");

        // HK / Macau / International
        m.put("凤凰中文", "凤凰中文");
        m.put("凤凰卫视中文", "凤凰中文");
        m.put("凤凰资讯", "凤凰资讯");
        m.put("凤凰卫视资讯", "凤凰资讯");
        m.put("凤凰香港", "凤凰香港");
        m.put("凤凰卫视香港", "凤凰香港");
        m.put("翡翠", "翡翠台");
        m.put("tvb翡翠", "翡翠台");
        m.put("明珠", "明珠台");
        m.put("tvb明珠", "明珠台");
        m.put("星空卫视", "星空卫视");
        EXACT_LOGOS = Collections.unmodifiableMap(m);

        SATELLITE_PREFIXES = Collections.unmodifiableList(Arrays.asList(
            "湖南卫视", "浙江卫视", "江苏卫视", "东方卫视", "北京卫视", "广东卫视", "深圳卫视",
            "山东卫视", "四川卫视", "湖北卫视", "安徽卫视", "天津卫视", "重庆卫视", "黑龙江卫视",
            "辽宁卫视", "东南卫视", "江西卫视", "河南卫视", "河北卫视", "广西卫视", "云南卫视",
            "贵州卫视", "山西卫视", "陕西卫视", "吉林卫视", "海南卫视", "甘肃卫视", "宁夏卫视",
            "青海卫视", "新疆卫视", "西藏卫视", "内蒙古卫视", "兵团卫视", "农林卫视", "大湾区卫视",
            "厦门卫视", "三沙卫视", "延边卫视", "康巴卫视", "安多卫视", "海峡卫视", "南方卫视"
        ));
    }

    private IptvLogoResolver() { }

    /** Returns a trusted HTTPS standard TV logo URL if recognized, or "" when unknown. */
    static String resolve(String channelName, String tvgId) {
        String key = canonicalLogoName(channelName);
        if (key.isEmpty() && tvgId != null && !tvgId.isEmpty()) {
            key = canonicalLogoName(tvgId);
        }
        if (key.isEmpty()) return "";
        return CDN_BASE + encodeFileName(key) + ".png";
    }

    static String canonicalLogoName(String raw) {
        if (raw == null) return "";
        String s = raw.trim().replace('＋', '+').replace('－', '-').replace('—', '-');
        if (s.isEmpty()) return "";
        s = BRACKET_NOISE.matcher(s).replaceAll(" ").trim();

        // Check 4K / 8K CCTV first before stripping quality tokens
        Matcher uhd = CCTV_UHD.matcher(s);
        if (uhd.matches()) {
            String tag = uhd.group(1).toUpperCase(Locale.ROOT);
            if ("16".equals(tag)) return "CCTV16";
            return "CCTV" + tag;
        }

        Matcher cctv = CCTV_NUM.matcher(s);
        if (cctv.matches()) {
            int num;
            try { num = Integer.parseInt(cctv.group(1)); } catch (NumberFormatException e) { num = 0; }
            String plus = cctv.group(2) != null || s.contains("5+") ? "+" : "";
            if (num == 5 && !plus.isEmpty()) return "CCTV5+";
            if (num >= 1 && num <= 17) return "CCTV" + num;
        }

        Matcher cgtn = CGTN_MATCH.matcher(s);
        if (cgtn.matches()) {
            String sub = cgtn.group(1) == null ? "" : cgtn.group(1).toLowerCase(Locale.ROOT);
            if (sub.contains("纪录") || sub.contains("doc")) return "CGTN纪录";
            if (sub.contains("法") || sub.contains("french")) return "CGTN法语";
            if (sub.contains("俄") || sub.contains("russian")) return "CGTN俄语";
            if (sub.contains("西") || sub.contains("spanish")) return "CGTN西语";
            if (sub.contains("阿") || sub.contains("arabic")) return "CGTN阿语";
            return "CGTN";
        }

        Matcher cetv = CETV_MATCH.matcher(s);
        if (cetv.matches()) {
            return "CETV" + cetv.group(1);
        }

        String cleaned = s;
        for (int i = 0; i < 3; i++) {
            String next = TAIL_BITRATE_QUALITY.matcher(cleaned).replaceAll("").trim();
            if (next.isEmpty() || next.equals(cleaned)) break;
            cleaned = next;
        }
        String compact = cleaned.toLowerCase(Locale.ROOT).replaceAll("[\\s\\-_]+", "");
        String exact = EXACT_LOGOS.get(compact);
        if (exact != null) return exact;

        if (compact.contains("上海东方卫视") || compact.startsWith("东方卫视")) return "东方卫视";
        for (String sat : SATELLITE_PREFIXES) {
            if (cleaned.contains(sat)) return sat;
        }
        return "";
    }

    /** Classifies generic/default groups ("未分组", "默认分组", "") into standard Chinese TV categories. */
    static String inferGroupIfGeneric(String currentGroup, String channelName, String preferredProvince) {
        String grp = currentGroup == null ? "" : currentGroup.trim();
        boolean generic = grp.isEmpty()
            || IptvParser.DEFAULT_GROUP.equals(grp)
            || "默认分组".equals(grp)
            || "默认".equals(grp)
            || "全部".equals(grp)
            || "其他".equals(grp)
            || "其它".equals(grp)
            || "default".equalsIgnoreCase(grp)
            || "other".equalsIgnoreCase(grp);
        if (!generic) return grp;
        if (channelName == null || channelName.trim().isEmpty()) {
            return grp.isEmpty() ? IptvParser.DEFAULT_GROUP : grp;
        }
        String n = channelName.trim();
        String upper = n.toUpperCase(Locale.ROOT);
        if (upper.contains("4K") || upper.contains("8K")) return "4K超高清";
        if (upper.startsWith("CCTV") || upper.startsWith("CGTN") || upper.startsWith("CETV")
            || n.startsWith("中央") || n.startsWith("央视") || n.startsWith("中国教育") || upper.startsWith("CHC")) {
            return "央视频道";
        }
        if (n.contains("卫视")) return "卫视频道";
        if (n.contains("少儿") || n.contains("卡通") || n.contains("动画") || n.contains("动漫")) return "少儿动画";
        if (preferredProvince != null && !preferredProvince.isEmpty() && n.contains(preferredProvince)) {
            return preferredProvince + "频道";
        }
        return grp.isEmpty() ? IptvParser.DEFAULT_GROUP : grp;
    }

    /** Strips trailing ISP bitrate suffixes like "CCTV1 4M1080" -> "CCTV1" for clean display names. */
    static String cleanDisplayName(String rawName) {
        if (rawName == null) return "";
        String t = rawName.trim();
        String stripped = t.replaceAll("(?i)\\s+[0-9]{1,2}(?:\\.[0-9]+)?m(?:1080p?|720p?|576p?|4k)?$", "").trim();
        return stripped.isEmpty() ? t : stripped;
    }

    private static String encodeFileName(String name) {
        // Keep ASCII letters/digits, encode '+' as %2B and UTF-8 bytes as %XX for strict URI safety
        StringBuilder sb = new StringBuilder(name.length() * 3);
        byte[] bytes = name.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        for (byte b : bytes) {
            int c = b & 0xFF;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                sb.append((char) c);
            } else {
                sb.append('%');
                char hi = Character.forDigit((c >> 4) & 0xF, 16);
                char lo = Character.forDigit(c & 0xF, 16);
                sb.append(Character.toUpperCase(hi)).append(Character.toUpperCase(lo));
            }
        }
        return sb.toString();
    }
}
