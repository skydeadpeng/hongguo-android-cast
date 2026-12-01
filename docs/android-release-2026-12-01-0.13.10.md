# Android 0.13.10 发行记录（2026-12-01，全国 29 省运营商纯单播 IPTV 源库、每日自动更新与 Android 云端动态接入）

冻结源码：`f897639`（标签 `v0.13.10`，仓库新增全国 29 省运营商纯单播 IPTV 源库 `iptv/` 与 GitHub Actions 每日自动同步工作流，严格剔除所有组播/`udpxy` 转发地址；Android 手机与 TV WebView 端扩展 31 省与广电识别、接入云端 `iptv/isp-registry.json` 动态索引并在自动测速入口二次拦截组播/局域网转发，提版 `0.13.10 / code 133`）。本轮同步发布手机版与 TV WebView 版共 6 个安装包（各含 `arm64-v8a`、`armeabi-v7a`、`universal`），均在冻结源码上构建并通过兼容证书校验；原生电视版 `tvNative` 零新增依赖且无改动，维持 `0.1.42 / code 43`。

## 内容

- **GitHub 全国省运营商纯单播源库与每日自动更新**（`iptv/upstreams.json`、`scripts/sync-iptv-isp.mjs`、`.github/workflows/update-iptv-isp.yml`）：
  - 收录经实网审核的 95 份公开 GitHub 省运营商直连 HTTP/HLS 单播/OTT 上游清单，汇总生成 **29 省 / 55 份省运营商播放列表 / 16,472 条直连线路**（IPv4 `14,782` + IPv6 `1,690`，覆盖电信、联通、移动、广电四大运营商），产出总索引 `iptv/isp-registry.json` 与报告 `iptv/sync-report.md`。
  - 清洗脚本无条件剔除所有组播协议（`rtp://` / `udp://` / `igmp://`）、`rtsp://`、公网/局域网 `udpxy` 转发（`/rtp/`、`/udp/`、`/udpxy/` 及 `224–239.x.x.x` 组播地址）、内网 IP（含 VLAN `10.x`）、EPG/图片地址及失效占位链接；全量审计 16,472 条地址组播残留为 0。
  - GitHub Actions 工作流 `Update IPTV ISP Sources` 每日北京时间 04:00（`cron: '0 20 * * *'`）定时运行并支持手动 `workflow_dispatch`；海外 Runner 仅做拉取、清洗与去重（不在海外淘汰国内运营商内网流），按内容 SHA-256 判重实现无变动零提交，有变动自动提交并带 `[skip ci]` 推送。
- **Android 客户端动态省源索引与 31 省/广电支持**（`IptvDefaults.java`、`IptvStore.java`、`IptvAutoEngine.java`、`src/android/IptvPage.jsx`）：
  - `IptvDefaults` 将省份归属规范化由 6 省扩展至全部 **31 省/直辖市**，运营商识别新增 **广电**（`broadcast`）；新增 `parseRemoteRegistry()` 与 `provinceSourcesFor(province, isp, remote)`，按「精确省+运营商 → 同省其他运营商 → 离线内置 6 省源」优先级匹配。
  - `IptvStore` 将云端 `iptv/isp-registry.json` 缓存在隔离目录 `filesDir/iptv/isp_registry_cache.json`（12 小时 TTL），向前端暴露 31 省列表与 `registryMeta`。
  - `IptvAutoEngine` 启动「智能测速精选」时自动经 `UpdatePolicy.PROXY_HOSTS + jsDelivr → 直连` 镜像梯子拉取云端省源并在本机宽带下实时测速，并在自动抓源入口二次拦截任何组播与局域网 `udpxy` 地址（不影响手动导入自家路由器 `udpxy` 订阅）。
  - `IptvPage.jsx` 归属设置新增「广电」与全部 31 省锁定选项，并动态展示云端省源库同步状态。

## 验证

- 离线单测与门禁：
  - `android/tests/run-iptv-tests.sh`（`IptvTest`）：**205 / 205 通过**（覆盖 31 省与广电识别、实盘 `iptv/isp-registry.json` 解析、12h 缓存复用与强制刷新、组播/`udpxy`/VLAN `10.x` 二次拦截）。
  - `android/tests/run-tvbox-core-tests.sh`（`TvBoxCoreTest`）：**101 / 101 通过**；`npm run check:android`：**62 / 62 通过** + `ANDROID_PROJECT_OK`；`scripts/check-android-browser-receiver.mjs`：**9 组 / 48 项通过**。
  - `lintVitalPhoneRelease`、`lintVitalTvRelease` 零报错；`compileTvNativeDebugJavaWithJavac` 确认 `tvNative` 零改动；`main/AndroidManifest.xml`（`usesCleartextTraffic="false"`）与 `network_security_config.xml` 零改动。
  - 6 个 `0.13.10` 兼容签名正式包经 `check-android-release.mjs --compatible-with`（对比 `0.13.9` 同端正式包）均 **10 / 10 通过**，签名证书 `3a883cc4…53ab` 一致。
- 云端自动化实测：
  - `scripts/sync-iptv-isp.mjs` 全量 95/95 上游拉取成功，二次重跑 `changed=false` 验证幂等；全量扫描 16,472 条 URL 组播/`udpxy` 残留为 0。
  - GitHub Actions `Update IPTV ISP Sources` 手动触发试跑（Run `46650650539`）在 Ubuntu Runner 上 4 秒完成 95/95 上游同步并返回 `success`（`changed=false` 正确跳过无意义提交）。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.10/code133（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.10/Hongguo-0.13.10-phone-release-compatible-arm64-v8a.apk) | `1c8711f8eded0c099c3fc35981c6b1b586f37c03fa130951cedb43af03acd426` | 6618760 |
| [phone 0.13.10/code133（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.10/Hongguo-0.13.10-phone-release-compatible-armeabi-v7a.apk) | `91882812702bd1333957fbfb134b3e8c86256b509fb1d31a45ec5cb8b0436173` | 6757777 |
| [phone 0.13.10/code133（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.10/Hongguo-0.13.10-phone-release-compatible.apk) | `cfb9e522707a84c48cb630d72143cc995086c90bb801fb258e6807a5a0742785` | 8530828 |
| [tv 0.13.10/code133（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.10/Hongguo-0.13.10-tv-release-compatible-arm64-v8a.apk) | `4340d54e858fbf1454af75a6fc5259b1f6895c8588d4751bf434f323e862eae3` | 6611228 |
| [tv 0.13.10/code133（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.10/Hongguo-0.13.10-tv-release-compatible-armeabi-v7a.apk) | `fff15c750b0990b12a932018d293be3caaa57fd361689571c61271967677f4a4` | 6750249 |
| [tv 0.13.10/code133（通用多架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.10/Hongguo-0.13.10-tv-release-compatible.apk) | `53cd5cd96be50f68dc615338c70f641f360bec7b236863c99434a26302186462` | 8523300 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物完全一致。

## 限制

- 天津、海南暂未在公开 GitHub 仓库发现直连 HTTP/HLS 单播源（仅见 `rtp://` 组播），后续只需补充至 `iptv/upstreams.json` 即可由每日工作流自动同步生效。
- 原生电视版 `tvNative` 本轮无改动，维持 `0.1.42 / code 43`。
