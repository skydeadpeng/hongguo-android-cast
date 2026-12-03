# Android 0.13.15（phone / tv）发行记录（2026-12-03，IPTV 省级源纯净模式与一键秒开）

冻结源码：`dc3b939`（标签 `v0.13.15`，手机与 TV WebView 提版至 `0.13.15 / code 138`）。本轮在冻结源码上共构建 6 个兼容签名正式包（手机 3 包、TV WebView 3 包），均通过 `lintVital*`、`aapt`、`apksigner` 与 `ANDROID_RELEASE_OK (9/9)` 校验（兼容证书 `3a883cc4…53ab`）；原生电视版 `tvNative` 无 IPTV 直播界面，无改动维持 `0.1.45 / code 46`。

## 内容

- **选定省级 IPTV 默认纯省源（`IptvStore.java`、`IptvAutoEngine.java`、`IptvDefaults.java`）**：
  - 新增持久化 `provinceOnly` 偏好（锁定省份 + 运营商时默认开启）：启用后加载与测速均只拉取所选省级 IPTV 纯单播源，不再混入 `vbskycn` / `Guovin` / `Meroser` / `Fanmingming` 四个公开大合集；极少数未收录省份自动安全回落公开源。
  - 切换省级 IPTV 成功后，自动清理多余的内置默认公开源 `精选直播（vbskycn）`（绝不误删用户手动导入的自定义订阅），订阅名称直接标识为 `{省份}{运营商} IPTV`（或 `{省份}{运营商} IPTV（测速）`），重复切省原地覆盖不堆积。
- **新增省级 IPTV「直接加载（免测速秒开）」（`IptvStore.loadProvinceDirect`、`IptvAutoEngine.fetchProvinceDirect`、`IptvBridge.java`）**：
  - 约 1 秒拉取云端同步的本省纯单播列表，自动剔除组播/中继链接、赞助广告假分组（`isNoticeOrAdGroup`）、占位垃圾链及纯 IPv4 网络下不可达的 IPv6 地址，同名频道聚合按清晰度（`4K > 1080P > 标准 > 标清`）与分组优先级（`央视 → 卫视 → 4K/高清 → 本省地方 → 其他`）排好序，并支持主页「刷新」键一键重拉；同时保留「仅测速本省源」供大省清单按需去死链。
- **订阅管理页去冗精简（`src/android/IptvPage.jsx`、`src/android/iptv.css`）**：
  - 将「省份 + 运营商」选择器直接提到订阅源管理顶部，选定后主操作直达「直接加载 {省}{运营商} IPTV」，处于「仅用本省源」时自动隐藏下方 4 个公开源清单（可按需切回开关叠加公开源）。

## 验证

- `bash android/tests/run-iptv-tests.sh`：`IptvTest` **215 / 215 全绿**（含 `loadProvinceDirect` 直连加载、纯省源跳过公开源、清理内置 `builtin_vbskycn` 同时保留用户自建订阅、公告假台/组播过滤、1080P 排序与关闭纯省源后合并公开源）。
- `npm run check:android`（62/62 + `ANDROID_PROJECT_OK`）、`npm run build:android:ui`、`lintVitalPhoneRelease`、`lintVitalTvRelease` 与 6 个安装包 `ANDROID_RELEASE_OK (9/9)` 全部零报错通过。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.15/code138（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.15/Hongguo-0.13.15-phone-release-compatible-arm64-v8a.apk) | `185aca5def2a09977f6b154fea4a59a7bbfd10dfbdcefb5906069690d2893ebc` | 6640020 |
| [phone 0.13.15/code138（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.15/Hongguo-0.13.15-phone-release-compatible-armeabi-v7a.apk) | `784ab8afe9ce68e87a7a81a1f0458bf706e3500866558f4f79baa3d8d6d4a8c3` | 6779041 |
| [phone 0.13.15/code138（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.15/Hongguo-0.13.15-phone-release-compatible.apk) | `702adae99d28a665f0ddec03103b737eaf4d35b5554d8dd7f65a3c733ee83b2c` | 8552092 |
| [tv 0.13.15/code138（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.15/Hongguo-0.13.15-tv-release-compatible-arm64-v8a.apk) | `a504dea2bde2a77e5dccc835cbe738fb512cd1f70373dcd523879b41e2759376` | 6632340 |
| [tv 0.13.15/code138（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.15/Hongguo-0.13.15-tv-release-compatible-armeabi-v7a.apk) | `086eda9259cc7c99c9a6a9542cd424993bb2f3ccb9effe7c9513aaffd019dbf6` | 6771361 |
| [tv 0.13.15/code138（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.15/Hongguo-0.13.15-tv-release-compatible.apk) | `7986dd91124c84e05677f43863569d36e5bb6dc5f2c79b78ad78a26fa190797c` | 8544408 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-phone.json`、`android/update-tv.json` 完全一致；`android/update-tvnative.json` 维持 `0.1.45` 不变。
