# Android 0.12.97 发行记录（2026-11-29，发现页热播榜、题材筛选、最热/最新排序与近 7 天新剧）

冻结源码：`846329d`（功能提交 `06a8c5f` + 0.12.97/code120 提版）。两个安装包均在 `846329d` 的干净工作树中构建。`tvNative` 本轮无改动，维持 `0.1.42 / code 43`。

## 内容

- **四大官方热播榜**（`NewReleaseCatalog.java`、`NativeBridge.java`、`App.jsx`、`style.css`）：
  - 接入官方 App 榜单接口 `GET /reading/bookapi/bookmall/cell/change/v`，支持 `综合热播榜`（`hot-drama`）、`真人热播榜`（`hot-real-drama`）、`漫剧热播榜`（`hot-comic-drama`）、`AI剧热播榜`（`hot-ai-drama`），带榜单身份校验与演员榜拦截。
  - 发现页默认进入「热播榜」，卡片左上角展示金/银/铜及数字名次角标，标题下方展示实时热度（`rec_text_item.RecommendText`）。
- **修复分类排序并新增题材筛选与最热/最新切换**：
  - 修复此前 `NewReleaseCatalog.feed()` 误复用 `online_time + days_7` 上新参数导致首页推荐流仅展示近 7 天新剧的问题；分类接口 `POST /reading/distribution/category/landpage/v/` 默认改用 `sort = hot_score` 并为 `comic_series` / `ai_series` 传入对应 `req_scene`。
  - 支持 `最热 / 最新` 切换及从 `selector_rows` 动态解析官方 `category_dim_theme` 题材筛选横滑标签；栏目数据保留 2 分钟内存缓存并支持手动刷新。
- **独立「近7天新剧」栏目与 TV 导航适配**：
  - 新增「近7天新剧」主标签，支持真人剧 / 漫剧 / AI剧子切换并显示「今日上新」角标。
  - TV 遥控器网格导航（`useTvNavigation`）将 `.filter-chips` 与 `.sort-toggle` 纳入水平网格规则。

## 验证

- 离线单测：`NewReleaseCatalogTest` 6 组 35 项断言通过、`npm run check:android` 56/56 通过、`npm run build:android:ui`、`lintVitalPhoneRelease`、`lintVitalTvRelease` 全部通过。
- 模拟器真网验收（`phone36`，`1080×2340 @ 440dpi`，静音 `-no-audio` + `STREAM_MUSIC=0`）：
  - 综合热播榜正常加载出图与 1–6 名角标及实时热度；
  - 真人剧正常加载全部官方题材标签并按最热排序，`最热 / 最新` 与刷新按钮可用；
  - 近 7 天新剧正常加载并显示「今日上新」角标。
- 发行校验：手机与 TV 兼容包 `check-android-release.mjs --compatible-with` 对比 0.12.96 各 10/10，签名证书 `3a883cc4…53ab` 一致。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.12.97/code120（兼容/arm64）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.97/Hongguo-0.12.97-phone-release-compatible.apk) | `632c19f8e1f2167dfea192b13ae4a3b0fc8c1ad6facf19bc7b41595e3bd62c13` | 2775098 |
| [phone 0.12.97/code120（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.97/Hongguo-0.12.97-phone-release-compatible-arm64-v8a.apk) | `632c19f8e1f2167dfea192b13ae4a3b0fc8c1ad6facf19bc7b41595e3bd62c13` | 2775098 |
| [phone 0.12.97/code120（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.97/Hongguo-0.12.97-phone-release-compatible-armeabi-v7a.apk) | `3addfb5bccaf893e0579cd6a001543fbd0260527d64eadf57ea79d089fadb90f` | 2751637 |
| [tv 0.12.97/code120（兼容/arm64）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.97/Hongguo-0.12.97-tv-release-compatible.apk) | `b3e35b4bc0e5a7e23f21ea9f6e6c92e8d569349f0324be4cda53ec56cabbe6e9` | 2774842 |
| [tv 0.12.97/code120（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.97/Hongguo-0.12.97-tv-release-compatible-arm64-v8a.apk) | `b3e35b4bc0e5a7e23f21ea9f6e6c92e8d569349f0324be4cda53ec56cabbe6e9` | 2774842 |
| [tv 0.12.97/code120（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.97/Hongguo-0.12.97-tv-release-compatible-armeabi-v7a.apk) | `fb46f04153d7c1e1db7b8544635bdadf27e9b9b115ccc1f606da1208b3c6634d` | 2749829 |

全部 6 个包均来自冻结提交 `846329d` 的同一次构建，均已匿名整包下载回读且 SHA256 与构建产物一致。

### 分架构自动更新补充说明（同日修复 32 位电视安装失败 `-113`）

- 原因：自 `0.12.91` 引入 `arm64-v8a` 专用 `libhongguo_sdk.so` 后，`universal` 包仅含 `lib/arm64-v8a/` 而不含 `lib/armeabi-v7a/`，32 位 `armeabi-v7a` 电视（如实测 TCL Android 11 电视）触发系统安装器 `INSTALL_FAILED_NO_MATCHING_ABIS (errorCode=-113)`。
- 修复：在 `v0.12.97` 补齐冻结同构的 `arm64-v8a` 与纯 Java 无 `lib/` 的 `armeabi-v7a` 分架构包，并在 `android/update-tv.json` 与 `android/update-phone.json` 写入 `abis`（映射 `arm64-v8a`、`armeabi-v7a`、`x86_64`、`x86`）；同步升级 `scripts/build-android.sh` 与 `scripts/generate-android-update.mjs`，保证后续版本始终输出并校验分架构包。已有 0.12.80+ 客户端内置 `abis` 选择逻辑，无需卸载即可按设备架构自动更新。

## 限制

- TV WebView 新发现页的遥控器交互仅通过 `tv-navigation.mjs` 单测与静态样式规则验证，未在实体电视或 TV 模拟器截屏复测。
- 32 位电视芯片的 SDK 子进程适配改动仍暂存于本地 stash，未合入本版。
