# Android 手机 / TV WebView `0.13.29` 与原生 TV `tvNative 0.1.52` 联合发行记录（2026-12-09）

## 发行标识

- **冻结源码提交**：`96f56aa`
- **发布仓库**：`skydeadpeng/hongguo-android-cast`
- **手机版 & TV WebView 版**：`0.13.29`（`versionCode = 152`，`minSdk = 26`，标签 `v0.13.29`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.13.29
  - 更新清单：`android/update-phone.json`、`android/update-tv.json`（均含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段）
- **原生 TV 版（无 WebView）**：`0.1.52`（`versionCode = 53`，`minSdk = 21`，标签 `v0.1.52`）
  - Release：https://github.com/skydeadpeng/hongguo-android-cast/releases/tag/v0.1.52
  - 更新清单：`android/update-tvnative.json`（`minSdk = 21`，含 `arm64-v8a` / `armeabi-v7a` `abis` 分架构字段；Android 4.2–4.4 老设备由 `UpdatePolicy` 自动保留在 `0.1.48`）
- **签名证书**：沿用兼容证书（SHA-256 `3a883cc41a4ce34b462a8c12c0d289e6c985d3e2c0d6ecf2b516b5cc75e353ab`），各端设备可直接覆盖升级并完整保留本机数据。

## 核心改动

### 一、「⚡ 红果原生直投」零端口冲突发现与多通道路由兜底
1. **独立 UDP `49151` 单播直投探测**（`PeerDirectCast`、`TvCastReceiver`）：
   - 修复旧版手机端绑定 `0.0.0.0:1900` 监听 SSDP 与电视/手机同进程 UPnP 服务抢占 `1900` 端口或被家用路由器 AP 隔离丢弃组播包，导致无法发现自家电视「⚡ 红果原生直投」的根因。
   - TV 端（`tv` 与 `tvNative`）新增独立零冲突 UDP `49151` 发现响应器（`HONGGUO_PEER_DISCOVER_V1` → 单播回复 JSON 身份与 HTTP 直投端口），同时保留 SSDP `X-HONGGUO-PEER-PORT` 头广播。
2. **四路并发兜底发现与弹幕状态同步**（`PeerDirectCast`、`DlnaDiscovery`、`NativeBridge`、`TvCastReceiver`）：
   - 手机端打开投屏面板时并发执行：① 已发现 DLNA 电视 IP 的 `:49152–49155` 同主机秒测；② 上次成功直投电视 `last_host` 秒连缓存；③ 全部活跃局域网网卡定向广播 + `255.255.255.255` UDP `49151` 探测；④ 路由器彻底屏蔽广播/组播时的 `/24` 网段优先常见 DHCP 段轻量单套接字探测（12 线程并发，`650ms` 超时）；并在「手动输入电视 IP」弹窗支持直连探测置顶。
   - 修复手机端 `danmaku` 弹幕开关布尔字段在直投载荷中漏透传的问题，TV 端收到直投指令后同步弹幕开关并毫秒级起播整剧队列、25 外部源、IPTV 多线直播及 TVBox / WebDAV 原画直链。
3. **Android 14 TV WebView 切全屏播放器防 `RenderThread` 卡死**（`MainActivity`）：
   - 将 `MainActivity` 的 `web.onPause()` 由 `onPause()` 移至 `onStop()`（并在 `onStart()` / `onResume()` 成对恢复），彻底消除 TV WebView 接收直投跳转全屏 `PlayerActivity` 瞬间的 `HardwareRenderer.nSetStopped` 主线程阻塞与无响应风险。

### 二、扫码伴侣粘贴红果分享链接 / 真实短链 / 纯口令直开剧集
1. **App 真实分享短链多跳解析与纯口令剧名直开**（`TvSyncHelper`、`TvBoxLanPushServer`）：
   - 补齐红果 App 真实分享短链域名（`novelquickapp.com`、`changdunovel.com`、`snssdk.com`、`toutiaoapi.com` 等）最多 4 跳安全手动 `302` 追踪（每跳均校验公网/DNS 防 SSRF），从跳转目标 URL、`dragon1967://...book_id=` DeepLink 或落地页 HTML 的 `series_id` / `book_id` / `group_id` / `album_id` 提取 19 位数字剧集 ID。
   - 修复官网下线旧 `/search/<keyword>` HTML 页后纯文字分享口令（如 `复制口令打开红果短剧观看《剧名》`）无法反查的问题：优先请求官网 JSON 搜索接口 `https://hongguoduanju.com/api/search/result?aid=8662&query=...`（`< 0.5s` 返回），无匹配时回退原生签名搜索，在 TV WebView 与 `tvNative` 双端自动直开对应剧集详情页。
2. **扫码伴侣卡片容错增强**（`TvBoxLanPushServer`）：
   - 放宽伴侣页前端输入预检，支持无 `https://` 链接的纯《剧名》分享口令与裸 19 位剧集 ID 直接提交，并在结果栏实时回显解析出的剧名或 `seriesId`。

## 产物与 GitHub Releases 公开 API 回读核对（8/8 一致）

| 通道 / 标签 | 文件名 | 字节数 | 本地与 GitHub API 服务端 SHA-256 |
| --- | --- | ---: | --- |
| `phone` (`v0.13.29`) | `Hongguo-0.13.29-phone-release-compatible.apk` | `8,949,131` | `2548a68fdd336f99d7ae6b1830918f535903df7e83749616fea4285e4db38328` |
| `phone` (`v0.13.29`) | `Hongguo-0.13.29-phone-release-compatible-arm64-v8a.apk` | `7,037,059` | `4d3ab7081776e2cb4f05c880cbb866ea704f5929958fea5ffd5e62648b30d2ac` |
| `phone` (`v0.13.29`) | `Hongguo-0.13.29-phone-release-compatible-armeabi-v7a.apk` | `7,176,080` | `832f71dce9d4f2b627bf348df4099229b8729b73cfde2914091f24bfc98fd3fd` |
| `tv` (`v0.13.29`) | `Hongguo-0.13.29-tv-release-compatible.apk` | `8,939,611` | `de78d776fbdc8c2b022eba7964b202128c3d4ae07fcad1c6f5a6dad3da065b10` |
| `tv` (`v0.13.29`) | `Hongguo-0.13.29-tv-release-compatible-arm64-v8a.apk` | `7,027,543` | `088c2e524fc41b646069644bf16f132023e393018a0c8c0c159083e5c5ec82ef` |
| `tv` (`v0.13.29`) | `Hongguo-0.13.29-tv-release-compatible-armeabi-v7a.apk` | `7,166,560` | `a0726948a819c31069153c1dc17be875ce4ddaa7aad71acf20365eaf15e52ea2` |
| `tvNative` (`v0.1.52`) | `HongguoNative-0.1.52-tvNative-release-compatible-arm64-v8a.apk` | `28,485,014` | `ed5c97cea30cecc03211beed16317d8606984940680d9f1ded35c20bdaefd696` |
| `tvNative` (`v0.1.52`) | `HongguoNative-0.1.52-tvNative-release-compatible-armeabi-v7a.apk` | `28,277,818` | `d113dbe3274f710d82a871cfeebe5b6619e8c98fd7d046e12b874fb7d25e59f8` |

## 验证汇总

- **离线单测与静态门禁**：`P2FeaturesTest`（38/38，覆盖 UDP `49151` 发现、同主机探测、缓存 IP 秒连、`danmaku` 透传、红果分享短链 `302` / `dragon1967://` / 落地页提取及纯《剧名》口令解析）、`npm run check:android`（66/66 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）。
- **静音双模拟器真剧联调**：在全程静音 `tv34_dpad` + `phone36` 双模拟器跨 NAT 隔离网络下实测：① 手机自动发现并置顶 `⚡ Android SDK built for arm64（红果直投）`，一键将真实红果短剧（含集序、毫秒进度与弹幕状态）直投至电视全屏流畅连播且零 ANR；② 电视打开「手机扫码伴侣」，分别推送红果分享链接与纯文字口令 `复制口令打开红果短剧观看《家里家外》`，电视均在 `< 1s` 内自动弹出目标剧集详情页；验证完毕后双模拟器已干净关闭。
- **安装包校验**：`lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 零错误通过；6 个手机/TV 包均通过 `check-android-release.mjs`（11/11），全部 8 个包通过 `apksigner verify`、`aapt dump badging` 与 GitHub 公开 Releases API 服务端 SHA-256 摘要一致性校验。
