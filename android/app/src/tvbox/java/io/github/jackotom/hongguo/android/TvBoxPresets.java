package io.github.jackotom.hongguo.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Curated, live-verified popular TVBox single-repo, multi-repo, and built-in no-Jar presets.
 *  Users can import any preset in one tap without hunting for working URLs. */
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
            "精选采集仓",
            "",
            "免Jar · 推荐",
            "内置 7 个稳定苹果CMS 站，开箱直连",
            false, false, true
        ),
        new Preset(
            "tvyuan_full",
            "25175 全量源",
            "https://raw.githubusercontent.com/25175/tvyuan/master/tvbox_full.json",
            "免Jar可用",
            "每小时测速聚合，含 500+ 免 Jar 站",
            false, false, false
        ),
        new Preset(
            "xyq",
            "香雅情",
            "https://raw.githubusercontent.com/xyq254245/xyqonlinerule/main/XYQTVBox.json",
            "免Jar可用",
            "规则 + QuickJS 仓，含直播源",
            false, false, false
        ),
        new Preset(
            "gao_js",
            "高天流云 JS",
            "https://raw.githubusercontent.com/gaotianliuyun/gao/master/js.json",
            "免Jar · JS",
            "drpy / QuickJS 站点集合",
            false, false, false
        ),
        new Preset(
            "tvboxorg_multi",
            "TVboxorg 多仓",
            "https://raw.githubusercontent.com/TVboxorg/TVbox/main/dist/tvbox.json",
            "多仓 · 21线",
            "聚合 21 条主流子仓，随时切换",
            true, false, false
        ),
        new Preset(
            "tvyuan_multi",
            "25175 多仓",
            "https://raw.githubusercontent.com/25175/tvyuan/master/tvbox_multi.json",
            "多仓 · 87线",
            "自动维护的 87 条主流子仓",
            true, false, false
        ),
        new Preset(
            "noimank_multi",
            "noimank 多仓",
            "https://raw.githubusercontent.com/noimank/tvbox/main/tvboxmuti.json",
            "多仓 · 15线",
            "饭太硬 / 香雅情等 15 条精选线",
            true, false, false
        ),
        new Preset(
            "fantaiying",
            "饭太硬",
            "http://www.饭太硬.net/tv",
            "网盘4K · 需Jar",
            "经典主仓，50 站 + 网盘 4K 源",
            false, true, false
        ),
        new Preset(
            "moyuer",
            "摸鱼儿",
            "http://我不是.摸鱼儿.top",
            "网盘4K · 需Jar",
            "100+ 站点，直连与网盘 4K",
            false, true, false
        ),
        new Preset(
            "wangxiaoer",
            "王小二",
            "http://tvbox.王二小放牛娃.top",
            "网盘4K · 需Jar",
            "95 站网盘 4K 线路",
            false, true, false
        ),
        new Preset(
            "xiaosa",
            "潇洒",
            "https://qist.wyfc.qzz.io/xiaosa/api.json",
            "网盘4K · 需Jar",
            "HTTPS 稳定综合大仓，110+ 站",
            false, true, false
        ),
        new Preset(
            "nanfeng",
            "南风 XC",
            "https://raw.githubusercontent.com/yoursmile66/TVBox/main/XC.json",
            "网盘4K · 需Jar",
            "经典综合仓，96 站 + 直播源",
            false, true, false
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

    /** Instant offline-generated built-in MacCMS JSON config using live-verified providers. */
    static String builtinMacCmsJson() {
        return "{\n"
            + "  \"sites\": [\n"
            + "    {\"key\":\"ffzy\",\"name\":\"非凡资源\",\"type\":1,\"api\":\"https://cj.ffzyapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1},\n"
            + "    {\"key\":\"jszy\",\"name\":\"极速资源\",\"type\":1,\"api\":\"https://jszyapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1},\n"
            + "    {\"key\":\"lzzy\",\"name\":\"量子资源\",\"type\":1,\"api\":\"https://cj.lziapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1},\n"
            + "    {\"key\":\"bfzy\",\"name\":\"暴风资源\",\"type\":1,\"api\":\"https://bfzyapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1},\n"
            + "    {\"key\":\"hnzy\",\"name\":\"红牛资源\",\"type\":1,\"api\":\"https://hongniuzy2.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1},\n"
            + "    {\"key\":\"modu\",\"name\":\"魔都资源\",\"type\":1,\"api\":\"https://www.mdzyapi.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1},\n"
            + "    {\"key\":\"zy360\",\"name\":\"360资源\",\"type\":1,\"api\":\"https://360zy.com/api.php/provide/vod/\",\"searchable\":1,\"quickSearch\":1,\"filterable\":1}\n"
            + "  ],\n"
            + "  \"parses\": [],\n"
            + "  \"lives\": []\n"
            + "}";
    }
}
