# Android 0.13.5 发行记录（2026-12-01，TVBox 热门源一键导入 + 手机网盘 4K 凭证快捷登录自动提取）

冻结源码：`804b203`（标签 `v0.13.5`，在手机与 TV WebView 的 TVBox 子系统中加入 12 组实测可用的热门 TVBox 源一键导入与内置网盘 4K 凭证官方 HTTPS 快捷登录自动提取页，并提版 `0.13.5 / code 128`）。本轮同步发布手机版与 TV WebView 版共 6 个安装包（各含 `arm64-v8a`、`armeabi-v7a`、`universal`），均在冻结源码上构建并通过兼容证书校验；原生电视版 `tvNative` 零新增依赖且无改动，维持 `0.1.42 / code 43`。

## 内容

- **12 组热门 TVBox 源一键导入与多仓回落增强**（`TvBoxPresets.java`、`TvBoxStore.java`、`TvBoxConfigLoader.java`、`TvBoxBridge.java`、`TvBoxPage.jsx`、`tvbox.css`、`App.jsx`）：
  - 在 TVBox 空状态引导页及「配置与网盘 → 接口与多仓」内置 12 组实网探测通过的热门仓卡片（含 TV 遥控器 `.tvbox-preset-grid` 焦点网格适配）：
    - 开箱免 Jar：`精选采集仓（开箱直连）`（内置 7 个稳定苹果CMS 站：非凡/极速/量子/暴风/红牛/魔都/360，0ms 加载）；
    - 免 Jar 可用单仓：`25175 自动测速全量源`、`香雅情（规则 + JS 源）`、`高天流云 JS 仓`；
    - 多仓聚合：`TVboxorg 聚合多仓（21 线）`、`25175 测速多仓（87 线）`、`noimank 精选多仓（15 线）`；
    - 热门网盘 4K 仓（需开启远程 Jar）：`饭太硬`、`摸鱼儿`、`王小二`、`潇洒`、`南风`。
  - `TvBoxStore.pickDefaultSiteKey(sites, allowJar)` 在未开启远程 Jar 时自动优先选中首个免 Jar 可播站点（`maccms_*` / `remote_api` / `rule` / `js`），需要远程 Jar 的站点在错误提示框直接提供「确认开启远程 Jar」一键入口。
  - 多仓 URL 与粘贴文本导入均自动探测前 6 条子仓（含嵌套多仓前 4 条）直至命中含有效站点或直播源的子仓；`TvBoxConfigLoader` 拦截失效链接返回的 HTML 页面并返回简明中文错误。
- **手机端网盘 4K 凭证快捷登录与自动提取**（`TvBoxPanLoginActivity.java`、`phone/AndroidManifest.xml`、`tv/AndroidManifest.xml`、`TvBoxBridge.java`、`tvbox-bridge.mjs`、`TvBoxPage.jsx`）：
  - 在「TVBox → 配置与网盘 → 网盘 4K 凭证」为 **夸克网盘、UC 网盘、阿里云盘、115 网盘、百度网盘** 提供红色「快捷登录获取」入口，调起内置 `TvBoxPanLoginActivity`（强制 HTTPS、拒绝无效 SSL、拦截跳转外部自定义协议）。
  - 针对各家网盘页面行为自动匹配默认视口与 UA：夸克 / UC / 115 默认启用电脑版宽屏自适应视口（首屏直达扫码 / 手机验证码登录框，避免手机 UA 跳下载落地页或登录框裁切），阿里云盘 / 百度网盘默认启用手机版原生表单；顶栏支持一键切换 `手机版 ↔ 电脑版/扫码` 与手动「提取凭证」，并适配 Android 15/16 edge-to-edge 系统栏与输入法安全区。
  - 登录完成后自动轮询检测完整凭证（夸克/UC `__pus`/`__puus`、阿里云盘 `localStorage.token.refresh_token`、115 `UID+CID+SEID`、百度 `BDUSS`），直接写入隔离目录 `files/tvbox/pan/` 并重置爬虫运行环境后自动关闭返回；绝不调用 `CookieManager.removeAllCookies()`（不触碰红果主账号 Cookie）且绝不记录凭证日志。

## 验证

- 离线单测与校验：
  - `android/tests/run-tvbox-core-tests.sh`（`TvBoxCoreTest`）：**58/58 通过**（新增 10 项覆盖热门预设清单、内置 7 站采集仓导入、`pickDefaultSiteKey` 免 Jar 优先选站、HTML 失效页拦截及 5 大网盘 Cookie/Token 提取校验）。
  - `npm run check:android`：**57/57 通过** + `ANDROID_PROJECT_OK`。
  - `lintVitalPhoneRelease`、`lintVitalTvRelease` 零报错；`compileTvNativeDebugJavaWithJavac` 确认 `tvNative` 零改动。
  - 6 个 `0.13.5` 兼容签名正式包经 `check-android-release.mjs --compatible-with`（对比 `0.13.4` 同端正式包）均 **10/10 通过**，签名证书 `3a883cc4…53ab` 一致。
- 静音模拟器实测（`phone36`，API 36，`-no-audio` + `STREAM_MUSIC` 静音，音量 0）：
  - 实测 12 个热门 TVBox 预设卡片渲染与一键导入：`精选采集仓（开箱直连）`秒开 20 部实时海报、`香雅情` 2.06s 实网拉通并免 Jar 展示 20 部内容与 32 分类、`TVboxorg 聚合多仓（21 线）` 4.5s 自动展开子仓「王二小」并呈现清晰纵向 Jar 开启引导卡。
  - 实测「网盘 4K 凭证」页拉起 `TvBoxPanLoginActivity`：夸克、UC 首屏直接展示扫码/验证码登录框且无右边缘裁切，阿里云盘首屏直接展示手机号验证码表单，顶栏完美避开 Android 16 状态栏，返回键干净退回主界面；同时在实测中捕获并修复了 `TvBoxPage.jsx` 一处 React Hooks 顺序问题（`#310`）与切源旧列表残留。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.5/code128（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.5/Hongguo-0.13.5-phone-release-compatible-arm64-v8a.apk) | `c206a3fcb80e9a17d19022470c4cd058fc8ebc2c5df97d225595664ea7db1c3c` | 6557500 |
| [phone 0.13.5/code128（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.5/Hongguo-0.13.5-phone-release-compatible-armeabi-v7a.apk) | `9b21fbc1e3d08ca9a3f83cb44724ec6d9df76698442f01df3cb689039a920276` | 6696521 |
| [phone 0.13.5/code128（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.5/Hongguo-0.13.5-phone-release-compatible.apk) | `365ddb46baf33862f2451454432ef99deda2e22ced1a6c6bceaced4572c6f3c6` | 8469572 |
| [tv 0.13.5/code128（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.5/Hongguo-0.13.5-tv-release-compatible-arm64-v8a.apk) | `2733ec70528f33f17e4f7eee1f94cfa564ec3134685a385efe33c14f926c79ff` | 6551844 |
| [tv 0.13.5/code128（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.5/Hongguo-0.13.5-tv-release-compatible-armeabi-v7a.apk) | `f4ee5fb12699aba3960c3c5d64cd895ea7b3ecdd29b32266faf764aefe762598` | 6690861 |
| [tv 0.13.5/code128（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.5/Hongguo-0.13.5-tv-release-compatible.apk) | `2ae821a24d692d2a55d16386f60bccc15571b4a6ccd488fbef8c166a162be4c0` | 8463912 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物完全一致。

## 限制

- 原生电视版 `tvNative` 本轮无改动，维持 `0.1.42 / code 43`。
- 社区第三方公开仓地址可能随上游维护者变动而偶发失效，内置「精选采集仓（开箱直连）」与多仓子仓回落机制提供兜底，用户仍可随时手动粘贴自定义单仓/多仓 URL 或扫码推源。
- PikPak 无通用网页 Cookie 抓取入口，继续在「网盘 4K 凭证」保留手动粘贴 Token。
