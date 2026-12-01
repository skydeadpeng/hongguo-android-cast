# Android 0.13.7 发行记录（2026-12-01，五大网盘官方扫码与单手机存码打开 App 认证 + 本地 /file 凭证接口直通）

冻结源码：`95c2da0`（标签 `v0.13.7`，新增原生五大网盘官方 HTTPS 扫码认证引擎、单手机一键「保存二维码并打开网盘 App」+ 后台保活轮询、升级版网页登录回落，并补齐本地代理 `127.0.0.1:<port>/file/...` 沙箱凭证端点与 Jar 站源自动注入，提版 `0.13.7 / code 130`）。本轮同步发布手机版与 TV WebView 版共 6 个安装包（各含 `arm64-v8a`、`armeabi-v7a`、`universal`），均在冻结源码上构建并通过兼容证书校验；原生电视版 `tvNative` 零新增依赖且无改动，维持 `0.1.42 / code 43`。

## 内容

- **五大网盘原生官方扫码认证引擎**（`TvBoxPanQrAuth.java`）：
  - 直连五大官方 HTTPS 二维码登录接口（免网页验证码与浏览器限制）：
    - **夸克网盘**：`uop.quark.cn` 令牌轮询 → `pan.quark.cn/account/info` → `drive-pc.quark.cn` 自动补齐 `__pus` + `__puus`；
    - **UC 网盘**：`api.open.uc.cn` → `drive.uc.cn/account/info` → `pc-api.uc.cn` 自动补齐 `__pus` + `__puus`；
    - **阿里云盘**：`passport.aliyundrive.com/newlogin/qrcode/generate.do` + `query.do` 解码 Base64 `bizExt` 直接取得官方 32 位 `refreshToken`（彻底解决新版 `www.alipan.com` 网页版隐藏 `refresh_token` 无法提取的问题）；
    - **115 网盘**：`qrcodeapi.115.com` 长轮询 → `passportapi.115.com` 直接换取完整 `UID / CID / SEID / KID`；
    - **百度网盘**：`passport.baidu.com/v2/api/getqrcode` + `unicast` 长轮询 → `qrbdusslogin` + `pan.baidu.com` 自动补齐 `BDUSS` + `STOKEN`。
- **单手机一键「保存二维码并打开 App」+ 后台持续轮询与升级版网页回落**（`TvBoxPanLoginActivity.java`、`phone/AndroidManifest.xml`、`TvBoxBridge.java`、`TvBoxPage.jsx`）：
  - 默认进入原生「官方扫码认证」卡片（720×720 高清纯白静区二维码）：手机端提供主按钮「保存二维码并打开 [夸克/UC/阿里云盘/115/百度网盘] App」，经 Android `MediaStore` 零存储权限保存至 `Pictures/Hongguo/`，并借助 `<queries>` 自动拉起本机已安装的官方网盘 App；切换至网盘 App 扫相册确认期间后台轮询线程保持运行，切回红果瞬间即自动写入隔离目录 `files/tvbox/pan/` 并经 `TvBoxBridge.notifyExternalStateUpdate()` 实时刷新页面状态。
  - 右上角保留懒加载「网页登录」切换入口：手机端默认使用原生移动视口（不再强制 `width=1280` 缩小）、启用 `onCreateWindow` 接管 OAuth 弹窗、扩大多域 Cookie 采集范围并在后台自动补齐夸克/UC `__puus` 与百度 `STOKEN`。
- **本地代理 `/file/...` 沙箱凭证端点与 Jar 站源注入**（`TvBoxProxyServer.java`、`TvBoxJarLoader.java`）：
  - `TvBoxProxyServer` 新增严格白名单的只读 `GET /file/...` 映射（拦截 `..` 路径穿越与任意文件访问），统一响应社区 Jar 站源请求的 `quark_cookie.txt` / `uc_cookie.txt` / `alitoken.txt` / `token.txt` / `115_cookie.txt` / `baidu_cookie.txt` / `pikpak.txt` 及合成 `tokenm.json`。
  - `TvBoxJarLoader.resolveSpiderExtText()` 自动将 `clan://localhost/...` 与 `9978` 重写为当前活跃本地代理端口，并补齐常见空白 JSON `ext` 网盘字段。

## 验证

- 离线单测与门禁：
  - `android/tests/run-tvbox-core-tests.sh`（`TvBoxCoreTest`）：**90 / 90 通过**（新增 16 项覆盖五大网盘官方扫码解析、Cookie 收集、`/file/...` 白名单与防穿越、Jar `ext` 注入）。
  - `npm run check:android`：**62 / 62 通过** + `ANDROID_PROJECT_OK`；`scripts/check-android-browser-receiver.mjs`：**9 组 / 48 项通过**。
  - `lintVitalPhoneRelease`、`lintVitalTvRelease` 零报错；`compileTvNativeDebugJavaWithJavac` 确认 `tvNative` 零改动；`main/AndroidManifest.xml`（`usesCleartextTraffic="false"`）与 `network_security_config.xml` 零改动。
  - 6 个 `0.13.7` 兼容签名正式包经 `check-android-release.mjs --compatible-with`（对比 `0.13.6` 同端正式包）均 **10 / 10 通过**，签名证书 `3a883cc4…53ab` 一致。
- 静音 `phone36`（Android 16）模拟器端到端实测：
  - 夸克、UC、阿里云盘、115、百度网盘 **5 / 5** 均在真机系统实网生成官方二维码（`二维码已就绪`），零权限 `MediaStore` 保存 `Pictures/Hongguo/hongguo_*_qr_*.png` 均成功（5.0–5.8 KB），`网页登录 ↔ 官方扫码` 切换与 `savePanCredentials` 落盘清理均通过。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.7/code130（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.7/Hongguo-0.13.7-phone-release-compatible-arm64-v8a.apk) | `bf210028a12ce9d3b35c72898c431a9a80605fc08d01875863d9e93b4a6abf09` | 6601288 |
| [phone 0.13.7/code130（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.7/Hongguo-0.13.7-phone-release-compatible-armeabi-v7a.apk) | `b91a480a0e0ef9ca8d58aa19f77ae40586d692981be522398e1bfb2ade908eca` | 6740309 |
| [phone 0.13.7/code130（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.7/Hongguo-0.13.7-phone-release-compatible.apk) | `ee56059d661432b6a66491f5c0180051d45a117064df2a666a4424fbd90c2776` | 8513360 |
| [tv 0.13.7/code130（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.7/Hongguo-0.13.7-tv-release-compatible-arm64-v8a.apk) | `2c409091a5a9fc1f9b8ca10e16399a126d437cedd7c8455e55718f6de81989f3` | 6598480 |
| [tv 0.13.7/code130（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.7/Hongguo-0.13.7-tv-release-compatible-armeabi-v7a.apk) | `6cc2b924f02afe9b1247f22e28d7b57e866a6a868fe633008b7323b1d63523b5` | 6737501 |
| [tv 0.13.7/code130（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.7/Hongguo-0.13.7-tv-release-compatible.apk) | `a2b85ffc0d68d8f4695afb6e0f3c1d3ab33dc8c3386fe9e969dbb08a6aa02be3` | 8510552 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物完全一致。

## 限制

- 原生电视版 `tvNative` 本轮无改动，维持 `0.1.42 / code 43`。
- 实机模拟器无私人网盘账号，完整扫码确认回写已通过协议级单测（含 `bizExt` 解码、`Set-Cookie` 合并、`115`/`Baidu` 状态机）与实网二维码生成/相册存码双重验证，真实账号扫码登录效果以实机为准。
- PikPak 继续在「网盘 4K 凭证」保留手动粘贴或扫码推源。
