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
            "精选采集仓（开箱直连）",
            "",
            "免Jar · 推荐",
            "内置 7 个稳定苹果CMS 采集站（非凡/极速/量子/暴风/红牛/魔都/360），零依赖秒加载，无需开启远程 Jar 即可直接搜片播放",
            false, false, true
        ),
        new Preset(
            "tvyuan_full",
            "25175 自动测速全量源",
            "https://raw.githubusercontent.com/25175/tvyuan/master/tvbox_full.json",
            "免Jar可用 · 单仓",
            "GitHub 每小时自动测速聚合（含 300+ 苹果CMS、150+ 规则、110+ JS、800+ Jar 与百余直播源），不开启 Jar 也能直接用 500+ 站点",
            false, false, false
        ),
        new Preset(
            "xyq",
            "香雅情（规则 + JS 源）",
            "https://raw.githubusercontent.com/xyq254245/xyqonlinerule/main/XYQTVBox.json",
            "免Jar可用 · 单仓",
            "经典无代码规则 + QuickJS 仓（含 21 规则源、8 JS 源与直播源），免 Jar 直接浏览播放",
            false, false, false
        ),
        new Preset(
            "gao_js",
            "高天流云 JS 仓",
            "https://raw.githubusercontent.com/gaotianliuyun/gao/master/js.json",
            "免Jar可用 · JS",
            "经典 drpy / QuickJS 站点集合，自动走 GitHub 镜像加速",
            false, false, false
        ),
        new Preset(
            "tvboxorg_multi",
            "TVboxorg 聚合多仓（21 线）",
            "https://raw.githubusercontent.com/TVboxorg/TVbox/main/dist/tvbox.json",
            "多仓 · 推荐",
            "聚合 21 条主流公开子仓，单线失效可随时在「接口与多仓」一键切换备用仓",
            true, false, false
        ),
        new Preset(
            "tvyuan_multi",
            "25175 测速多仓（87 线）",
            "https://raw.githubusercontent.com/25175/tvyuan/master/tvbox_multi.json",
            "多仓",
            "自动探测维护的 87 条主流子仓集合，涵盖采集、规则、JS 与网盘 4K 线路",
            true, false, false
        ),
        new Preset(
            "noimank_multi",
            "noimank 精选多仓（15 线）",
            "https://raw.githubusercontent.com/noimank/tvbox/main/tvboxmuti.json",
            "多仓 · 极速",
            "收录饭太硬、香雅情、高天流云 JS、FongMi 等 15 条精选子仓，响应迅速",
            true, false, false
        ),
        new Preset(
            "fantaiying",
            "饭太硬（经典网盘 4K 仓）",
            "http://www.饭太硬.net/tv",
            "热门单仓 · 需Jar",
            "人气最高的经典主仓之一（50 站 + 5 直播），含大量夸克/UC/阿里 4K 影视源（需开启远程 Jar）",
            false, true, false
        ),
        new Preset(
            "moyuer",
            "摸鱼儿（网盘 / 综合）",
            "http://我不是.摸鱼儿.top",
            "热门单仓 · 需Jar",
            "长期维护的综合大仓（100+ 站点），网盘 4K 与直连线路丰富（需开启远程 Jar）",
            false, true, false
        ),
        new Preset(
            "wangxiaoer",
            "王小二（放牛娃线路）",
            "http://tvbox.王二小放牛娃.top",
            "热门单仓 · 需Jar",
            "热门网盘 4K 影视单仓（95 站 + 2 直播），配合夸克/UC/115 凭证体验最佳（需开启远程 Jar）",
            false, true, false
        ),
        new Preset(
            "xiaosa",
            "潇洒（综合影视仓）",
            "https://qist.wyfc.qzz.io/xiaosa/api.json",
            "热门单仓 · 需Jar",
            "HTTPS 直连稳定大仓（110+ 站点），涵盖直连与多网盘 4K 资源（需开启远程 Jar）",
            false, true, false
        ),
        new Preset(
            "nanfeng",
            "南风（XC 综合仓）",
            "https://raw.githubusercontent.com/yoursmile66/TVBox/main/XC.json",
            "热门单仓 · 需Jar",
            "GitHub 镜像加速经典仓（96 站 + 直播），含规则源与热门 Jar 线路",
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
