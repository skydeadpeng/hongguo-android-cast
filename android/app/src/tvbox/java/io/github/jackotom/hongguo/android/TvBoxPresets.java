package io.github.jackotom.hongguo.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Curated, live-verified TVBox presets.
 *  Focuses on quality over quantity: a 20-site verified built-in direct MacCMS pack (no Jar, direct .m3u8
 *  prioritized) plus actively maintained community repos; bloated/dead packs have been removed. */
final class TvBoxPresets {
    static final class Preset {
        final String id;
        final String name;
        final String url;
        final String tag;
        final String desc;
        final boolean isMulti;
        final boolean needsJar;
        final boolean builtin;

        Preset(String id, String name, String url, String tag, String desc,
               boolean isMulti, boolean needsJar, boolean builtin) {
            this.id = id;
            this.name = name;
            this.url = url;
            this.tag = tag;
            this.desc = desc;
            this.isMulti = isMulti;
            this.needsJar = needsJar;
            this.builtin = builtin;
        }
    }

    static final Preset[] ALL = new Preset[]{
        new Preset(
            "builtin_maccms",
            "精选直连仓",
            "",
            "免Jar · 20站优选",
            "内置 20 个实测高可用 HTTPS 直连站，直出 m3u8 秒播",
            false, false, true
        ),
        new Preset(
            "fantaiying",
            "饭太硬",
            "http://www.饭太硬.net/tv",
            "网盘4K · 需Jar",
            "口碑经典主仓，直连与夸克/阿里网盘 4K（建议导入后一键测速筛选）",
            false, true, false
        ),
        new Preset(
            "xiaosa",
            "潇洒",
            "https://qist.wyfc.qzz.io/xiaosa/api.json",
            "网盘4K · HTTPS",
            "HTTPS 稳定综合大仓，导入后可一键测速隐藏失效站",
            false, true, false
        ),
        new Preset(
            "moyuer",
            "摸鱼儿",
            "http://我不是.摸鱼儿.top",
            "网盘4K · 需Jar",
            "热门综合主仓，直连与夸克/阿里网盘 4K 片源",
            false, true, false
        ),
        new Preset(
            "nanfeng",
            "南风 XC",
            "https://raw.githubusercontent.com/yoursmile66/TVBox/main/XC.json",
            "综合仓 · 含直播",
            "长期维护综合仓，含点播与直播源",
            false, true, false
        ),
        new Preset(
            "tvboxorg_multi",
            "TVboxorg 多仓",
            "https://raw.githubusercontent.com/TVboxorg/TVbox/main/dist/tvbox.json",
            "多仓 · 21线",
            "聚合 21 条主流子仓，随时切换备用",
            true, false, false
        ),
        new Preset(
            "noimank_multi",
            "noimank 多仓",
            "https://raw.githubusercontent.com/noimank/tvbox/main/tvboxmuti.json",
            "多仓 · 15线",
            "精简 15 条口碑子仓，含饭太硬等主线",
            true, false, false
        ),
    };

    private TvBoxPresets() {}

    static Preset find(String id) {
        if (id == null || id.isEmpty()) return null;
        for (Preset p : ALL) {
            if (p.id.equals(id)) return p;
        }
        return null;
    }

    static JSONArray listJson() throws JSONException {
        JSONArray arr = new JSONArray();
        for (Preset p : ALL) {
            arr.put(new JSONObject()
                .put("id", p.id)
                .put("name", p.name)
                .put("url", p.url)
                .put("tag", p.tag)
                .put("desc", p.desc)
                .put("isMulti", p.isMulti)
                .put("needsJar", p.needsJar)
                .put("builtin", p.builtin));
        }
        return arr;
    }

    /** Instant offline-generated built-in MacCMS JSON config with 20 live-verified HTTPS stations.
     *  Top 7 stations pass end-to-end M3U8 even across international/proxy exits; all 20 serve full
     *  HTTPS JSON catalogs with direct .m3u8 lines auto-promoted first by TvBoxEngine.parsePlayLines(). */
    static String builtinMacCmsJson() {
        return "{\n"
            + "  \"sites\": [\n"
            + "    {\"key\":\"hnzy\",\"name\":\"红牛资源\",\"type\":1,\"api\":\"https://www.hongniuzy2.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"modu\",\"name\":\"魔都资源\",\"type\":1,\"api\":\"https://www.mdzyapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"zy360\",\"name\":\"360资源\",\"type\":1,\"api\":\"https://360zy.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"ryzy\",\"name\":\"如意资源\",\"type\":1,\"api\":\"https://cj.rycjapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"jyzy\",\"name\":\"金鹰资源\",\"type\":1,\"api\":\"https://jyzyapi.com/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"yhzy\",\"name\":\"樱花资源\",\"type\":1,\"api\":\"https://m3u8.apiyhzy.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"ikun\",\"name\":\"爱坤资源\",\"type\":1,\"api\":\"https://ikunzyapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"ffzy\",\"name\":\"非凡资源\",\"type\":1,\"api\":\"https://cj.ffzyapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"lzzy\",\"name\":\"量子资源\",\"type\":1,\"api\":\"https://cj.lziapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"bfzy\",\"name\":\"暴风资源\",\"type\":1,\"api\":\"https://bfzyapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"jszy\",\"name\":\"极速资源\",\"type\":1,\"api\":\"https://jszyapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"snzy\",\"name\":\"索尼资源\",\"type\":1,\"api\":\"https://suoniapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"wjzy\",\"name\":\"无尽资源\",\"type\":1,\"api\":\"https://api.wujinapi.me/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"zdzy\",\"name\":\"最大资源\",\"type\":1,\"api\":\"https://api.zuidapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"gszy\",\"name\":\"光速资源\",\"type\":1,\"api\":\"https://api.guangsuapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"sdzy\",\"name\":\"闪电资源\",\"type\":1,\"api\":\"https://sdzyapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"hhzy\",\"name\":\"豪华资源\",\"type\":1,\"api\":\"https://hhzyapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"sbzy\",\"name\":\"速播资源\",\"type\":1,\"api\":\"https://subocaiji.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"mtzy\",\"name\":\"茅台资源\",\"type\":1,\"api\":\"https://caiji.maotaizy.cc/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true},\n"
            + "    {\"key\":\"dytt\",\"name\":\"电影天堂\",\"type\":1,\"api\":\"https://caiji.dyttzyapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1,\"cleanCategories\":true}\n"
            + "  ],\n"
            + "  \"parses\": [],\n"
            + "  \"lives\": []\n"
            + "}";
    }
}
