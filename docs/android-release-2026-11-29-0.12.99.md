# Android 0.12.99 发行记录（2026-11-29，TV WebView 开放 21 个影视来源与大屏遥控器适配）

冻结源码：`8050cd1`（放开 TV WebView「影视来源」设置开关与左侧导航、4 列大屏目录与遥控器交互并提版 `0.12.99 / code 122`）。6 个安装包均在冻结源码上构建并通过兼容证书校验。`tvNative` 本轮无改动，维持 `0.1.42 / code 43`。

## 内容

- **TV WebView 版开放 21 个内置影视来源**（`src/android/App.jsx`、`src/android/SourcesDesktop.jsx`、`src/android/android-sources.css`）：
  - 移除 `App.jsx` 中对 `!info.isTv` 的入口限制，手机与 TV WebView 均在「关于 → 影视来源 → 显示影视来源」提供按需开关（默认关闭）；
  - TV 端开启后在左侧主导航栏加入「影视来源」入口（位于「搜索」之后），并同步在设置卡片提供直达按钮；手机端仍维持发现页快捷入口。
- **电视遥控器与大屏交互适配**：
  - TV 端未选择具体来源前，将 21 个来源以 4 列大屏网格平铺展示，方向键上下左右与左侧导航平滑衔接；选中来源后折叠为顶部横滑栏并展示分类标签、搜索与海报网格；
  - 返回键逐层回退（分集详情 → 来源管理面板 → 返回发现页），切换来源启停开关后保持焦点不丢失；线性登录表单（`.sources-login`）与复选框已接入 TV 方向键与确认键处理；
  - 播放复用现有 `PlayerActivity`、`SourceMediaProxy` 与 `SourceImageLoader`，TV 端自动隐藏投屏与弹幕按钮、保留遥控器选集/倍速/进度拖动/连播，并完整继承 `0.12.98` 的 32 位电视子进程 SDK 取源能力。

## 验证

- 离线单测：`npm run check:android`（57/57，含新增 TV 4 列影视来源目录方向键单测）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）、`UpdatePolicy` 实时清单校验全部通过。
- 真实 DOM 电视布局验证（无头 Chrome 1280×720、`isTv=true`、`sourceService=true`）：确认默认 5 项导航隐藏来源、开启后 6 项导航显示「影视来源」、未选源前为 4 列网格、方向键遍历卡片并从最左列回到侧边栏、返回键先后关闭来源管理与分集详情，全程 0 报错。
- 发行校验：手机与 TV 共 6 个安装包 `check-android-release.mjs --compatible-with` 对比 `0.12.98` 各 10/10，签名证书 `3a883cc4…53ab` 一致。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.12.99/code122（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.99/Hongguo-0.12.99-phone-release-compatible-arm64-v8a.apk) | `ddc95617b31013f0649fea31d28d16d3282fac6de9362c6444b81f4a7f5b1c81` | 2762534 |
| [phone 0.12.99/code122（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.99/Hongguo-0.12.99-phone-release-compatible-armeabi-v7a.apk) | `e51137efcfdcc2bd4be3f0f4c57001d0c8ef4bb99e2a8464385dc0b6ce10f272` | 2949601 |
| [phone 0.12.99/code122（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.99/Hongguo-0.12.99-phone-release-compatible.apk) | `790f12852dab4c7220e7a247f3475180a51970459ad46757d4342fe727df4229` | 2958526 |
| [tv 0.12.99/code122（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.99/Hongguo-0.12.99-tv-release-compatible-arm64-v8a.apk) | `00d749c0f0c624534b1b10e5f99a4fa7bf373c283e8444d039238e2a6d928d1b` | 2760230 |
| [tv 0.12.99/code122（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.99/Hongguo-0.12.99-tv-release-compatible-armeabi-v7a.apk) | `709b93f26c5c3da2d04a551d7b58121508e0c47fe1a69fcf215760f5a8144594` | 2947301 |
| [tv 0.12.99/code122（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.99/Hongguo-0.12.99-tv-release-compatible.apk) | `c7d46b32e6d0869b92cc388594682cda3a001f1bc9a4ff87482df54d589c56f6` | 2956226 |

全部 6 个包均已匿名整包下载回读，SHA256 与冻结构建产物一致。

## 限制

- 外部影视来源在 TV 端仅支持在线播放（不含下载、收藏与 DLNA 投屏），部分源站可用性仍取决于源站状态与网络线路。
- 原生电视版 `tvNative` 保持专注红果短剧，维持 `0.1.42`。
