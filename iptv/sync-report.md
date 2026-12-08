# 全国省运营商 IPTV 直播源自动同步报告

- 仓库：`skydeadpeng/hongguo-android-cast@main`
- 最近内容变更时间：2026-12-08T06:39:52.964Z
- 覆盖省份：**29** 省 · **55** 份省运营商播放列表 · **16600** 条直连 HTTP/HLS 线路（IPv4: 14910 / IPv6: 1690）
- 说明：仅收录公开 GitHub 仓库中手机/电视可直接播放的 `http://` / `https://` 纯单播/OTT 源，已无条件剔除所有组播协议（`rtp://` / `udp://` / `igmp://`）、`rtsp://`、公网/局域网 `udpxy` 组播转发（`/rtp/` / `/udp/` / `224-239.x.x.x`）及失效占位地址；具体能否在当前宽带下秒开由手机/电视端「智能测速精选」实时判定。

| 省份 | 运营商 | 频道数 | 线路数 (IPv4 / IPv6) | 上游来源 | 文件 |
|---|---|---:|---:|---|---|
| 北京 | 电信 | 30 | 30 (30 / 0) | laobaitv | [iptv/isp/beijing-telecom.m3u](isp/beijing-telecom.m3u) |
| 北京 | 联通 | 55 | 55 (53 / 2) | laobaitv, laobaitv-bak | [iptv/isp/beijing-unicom.m3u](isp/beijing-unicom.m3u) |
| 北京 | 移动 | 282 | 401 (401 / 0) | laobaitv-ott, myiptv-cdn | [iptv/isp/beijing-mobile.m3u](isp/beijing-mobile.m3u) |
| 上海 | 联通 | 75 | 81 (81 / 0) | myiptv-bestv | [iptv/isp/shanghai-unicom.m3u](isp/shanghai-unicom.m3u) |
| 上海 | 移动 | 239 | 314 (314 / 0) | fanjunjia, sumingyd | [iptv/isp/shanghai-mobile.m3u](isp/shanghai-mobile.m3u) |
| 重庆 | 电信 | 31 | 55 (55 / 0) | myiptv-pltv | [iptv/isp/chongqing-telecom.m3u](isp/chongqing-telecom.m3u) |
| 重庆 | 广电 | 168 | 178 (178 / 0) | myiptv-cable | [iptv/isp/chongqing-broadcast.m3u](isp/chongqing-broadcast.m3u) |
| 河北 | 移动 | 86 | 86 (86 / 0) | sumingyd | [iptv/isp/hebei-mobile.m3u](isp/hebei-mobile.m3u) |
| 山西 | 移动 | 250 | 487 (487 / 0) | web1n, sumingyd | [iptv/isp/shanxi-mobile.m3u](isp/shanxi-mobile.m3u) |
| 内蒙古 | 移动 | 483 | 534 (255 / 279) | sumingyd, myiptv-hhht, myiptv-v6 | [iptv/isp/neimenggu-mobile.m3u](isp/neimenggu-mobile.m3u) |
| 辽宁 | 移动 | 143 | 168 (168 / 0) | myiptv-cdn | [iptv/isp/liaoning-mobile.m3u](isp/liaoning-mobile.m3u) |
| 辽宁 | 广电 | 229 | 263 (263 / 0) | myiptv-ln, myiptv-dl | [iptv/isp/liaoning-broadcast.m3u](isp/liaoning-broadcast.m3u) |
| 吉林 | 移动 | 115 | 204 (204 / 0) | myiptv-cc | [iptv/isp/jilin-mobile.m3u](isp/jilin-mobile.m3u) |
| 黑龙江 | 移动 | 323 | 395 (395 / 0) | sumingyd, myiptv-cdn | [iptv/isp/heilongjiang-mobile.m3u](isp/heilongjiang-mobile.m3u) |
| 江苏 | 电信 | 685 | 937 (937 / 0) | jsiptv, myiptv-nj | [iptv/isp/jiangsu-telecom.m3u](isp/jiangsu-telecom.m3u) |
| 江苏 | 联通 | 183 | 227 (227 / 0) | JSLT, lesca, sumingyd | [iptv/isp/jiangsu-unicom.m3u](isp/jiangsu-unicom.m3u) |
| 江苏 | 移动 | 908 | 1500 (933 / 567) | cicivi, 0x1301FDF, 0x1301FDF-v6, molu, sumingyd, myiptv-cdn | [iptv/isp/jiangsu-mobile.m3u](isp/jiangsu-mobile.m3u) |
| 浙江 | 联通 | 208 | 217 (217 / 0) | sumingyd, myiptv-hz | [iptv/isp/zhejiang-unicom.m3u](isp/zhejiang-unicom.m3u) |
| 浙江 | 移动 | 384 | 501 (501 / 0) | sumingyd, myiptv-cdn | [iptv/isp/zhejiang-mobile.m3u](isp/zhejiang-mobile.m3u) |
| 浙江 | 广电 | 12 | 48 (48 / 0) | myiptv-cztv | [iptv/isp/zhejiang-broadcast.m3u](isp/zhejiang-broadcast.m3u) |
| 安徽 | 电信 | 133 | 133 (133 / 0) | myiptv-hf | [iptv/isp/anhui-telecom.m3u](isp/anhui-telecom.m3u) |
| 安徽 | 移动 | 219 | 220 (220 / 0) | sumingyd | [iptv/isp/anhui-mobile.m3u](isp/anhui-mobile.m3u) |
| 安徽 | 广电 | 144 | 149 (149 / 0) | myiptv-gd | [iptv/isp/anhui-broadcast.m3u](isp/anhui-broadcast.m3u) |
| 福建 | 电信 | 89 | 113 (113 / 0) | sumingyd, zengzw81 | [iptv/isp/fujian-telecom.m3u](isp/fujian-telecom.m3u) |
| 福建 | 移动 | 319 | 394 (394 / 0) | sumingyd, myiptv-cdn | [iptv/isp/fujian-mobile.m3u](isp/fujian-mobile.m3u) |
| 福建 | 广电 | 9 | 16 (16 / 0) | myiptv-xm | [iptv/isp/fujian-broadcast.m3u](isp/fujian-broadcast.m3u) |
| 江西 | 电信 | 3 | 5 (5 / 0) | sumingyd | [iptv/isp/jiangxi-telecom.m3u](isp/jiangxi-telecom.m3u) |
| 江西 | 移动 | 259 | 294 (294 / 0) | sumingyd, myiptv-cdn | [iptv/isp/jiangxi-mobile.m3u](isp/jiangxi-mobile.m3u) |
| 江西 | 广电 | 99 | 100 (100 / 0) | myiptv-gd | [iptv/isp/jiangxi-broadcast.m3u](isp/jiangxi-broadcast.m3u) |
| 山东 | 电信 | 256 | 271 (271 / 0) | sumingyd | [iptv/isp/shandong-telecom.m3u](isp/shandong-telecom.m3u) |
| 山东 | 联通 | 33 | 33 (33 / 0) | laobaitv-jn, laobaitv-zb | [iptv/isp/shandong-unicom.m3u](isp/shandong-unicom.m3u) |
| 山东 | 移动 | 418 | 435 (435 / 0) | sumingyd, sumingyd-taian, laobaitv, myiptv-snm | [iptv/isp/shandong-mobile.m3u](isp/shandong-mobile.m3u) |
| 河南 | 电信 | 154 | 156 (156 / 0) | sumingyd | [iptv/isp/henan-telecom.m3u](isp/henan-telecom.m3u) |
| 河南 | 移动 | 534 | 1118 (663 / 455) | vnsu, elykia, sumingyd, myiptv-v6 | [iptv/isp/henan-mobile.m3u](isp/henan-mobile.m3u) |
| 湖北 | 移动 | 309 | 1500 (1500 / 0) | sumingyd, myiptv-cdn2, myiptv-wh | [iptv/isp/hubei-mobile.m3u](isp/hubei-mobile.m3u) |
| 湖南 | 移动 | 334 | 1016 (861 / 155) | sumingyd, tianunusual-v6 | [iptv/isp/hunan-mobile.m3u](isp/hunan-mobile.m3u) |
| 湖南 | 广电 | 85 | 85 (85 / 0) | myiptv-cable | [iptv/isp/hunan-broadcast.m3u](isp/hunan-broadcast.m3u) |
| 广东 | 联通 | 254 | 271 (271 / 0) | sumingyd, myiptv-gz | [iptv/isp/guangdong-unicom.m3u](isp/guangdong-unicom.m3u) |
| 广东 | 移动 | 105 | 128 (128 / 0) | sumingyd | [iptv/isp/guangdong-mobile.m3u](isp/guangdong-mobile.m3u) |
| 广东 | 广电 | 209 | 209 (209 / 0) | myiptv-gd | [iptv/isp/guangdong-broadcast.m3u](isp/guangdong-broadcast.m3u) |
| 广西 | 移动 | 167 | 450 (227 / 223) | myiptv-cdn, myiptv-gl | [iptv/isp/guangxi-mobile.m3u](isp/guangxi-mobile.m3u) |
| 四川 | 电信 | 328 | 330 (330 / 0) | sumingyd, laobaitv-cd, myiptv-cd | [iptv/isp/sichuan-telecom.m3u](isp/sichuan-telecom.m3u) |
| 四川 | 联通 | 134 | 139 (139 / 0) | sumingyd | [iptv/isp/sichuan-unicom.m3u](isp/sichuan-unicom.m3u) |
| 四川 | 移动 | 138 | 138 (138 / 0) | laobaitv, myiptv-cd | [iptv/isp/sichuan-mobile.m3u](isp/sichuan-mobile.m3u) |
| 贵州 | 电信 | 43 | 43 (43 / 0) | laobaitv, laobaitv-bak | [iptv/isp/guizhou-telecom.m3u](isp/guizhou-telecom.m3u) |
| 贵州 | 移动 | 277 | 336 (336 / 0) | sumingyd, myiptv-cdn | [iptv/isp/guizhou-mobile.m3u](isp/guizhou-mobile.m3u) |
| 云南 | 移动 | 192 | 196 (196 / 0) | myiptv-cx | [iptv/isp/yunnan-mobile.m3u](isp/yunnan-mobile.m3u) |
| 西藏 | 移动 | 198 | 258 (258 / 0) | myiptv-ls | [iptv/isp/xizang-mobile.m3u](isp/xizang-mobile.m3u) |
| 陕西 | 移动 | 183 | 333 (333 / 0) | sumingyd, myiptv-cdn | [iptv/isp/shaanxi-mobile.m3u](isp/shaanxi-mobile.m3u) |
| 陕西 | 广电 | 315 | 385 (385 / 0) | myiptv-qly | [iptv/isp/shaanxi-broadcast.m3u](isp/shaanxi-broadcast.m3u) |
| 甘肃 | 移动 | 239 | 308 (299 / 9) | sumingyd, myiptv-lz | [iptv/isp/gansu-mobile.m3u](isp/gansu-mobile.m3u) |
| 青海 | 移动 | 152 | 161 (161 / 0) | myiptv-xn | [iptv/isp/qinghai-mobile.m3u](isp/qinghai-mobile.m3u) |
| 宁夏 | 广电 | 127 | 136 (136 / 0) | myiptv-gd | [iptv/isp/ningxia-broadcast.m3u](isp/ningxia-broadcast.m3u) |
| 新疆 | 电信 | 30 | 30 (30 / 0) | laobaitv | [iptv/isp/xinjiang-telecom.m3u](isp/xinjiang-telecom.m3u) |
| 新疆 | 移动 | 30 | 30 (30 / 0) | laobaitv | [iptv/isp/xinjiang-mobile.m3u](isp/xinjiang-mobile.m3u) |
