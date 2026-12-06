# Android 0.13.24（phone / tv）发行记录（2026-12-06，IPTV 单条污染线路删除、全局屏蔽与恢复）

冻结源码：`08ba236`（标签 `v0.13.24`，手机与 TV WebView 提版至 `0.13.24 / code 147`）。本轮共构建 6 个兼容签名正式包（手机 3 包、TV WebView 3 包），均通过 `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease`、`aapt`、`apksigner` 与 `ANDROID_RELEASE_OK (11/11)` 校验（含全部 25 个模块资源与兼容证书 `3a883cc4…53ab` 一致性）；原生电视版 `tvNative` 无 IPTV 直播界面，维持 `0.1.48 / code 49`（`android/update-tvnative.json` 不变）。

## 改动汇总

- **IPTV 污染线路全局屏蔽与持久化恢复**（`IptvStore.java`、`IptvAutoEngine.java`）：
  - 在 IPTV 独立隔离存储 `filesDir/iptv/index.json` 新增 `blockedLines` 全局屏蔽表（上限 2000 条，记录 `url`、`channelName`、`label`、`sourceId`、`host`、`blockedAt`），严禁混入红果 `LibraryStore` 或云同步；同时纳入非敏感 `exportBackup` / `importBackup`。
  - 升级 `filterCatalog`、`applyCatalogCountsLocked`、`applyPlaylistCountsLocked`、`loadCatalog`、`getState`、`saveNewSubscriptionLocked`、`recountAllSubscriptionsLocked`、`reconcileWatchEntriesLocked` 与 `IptvAutoEngine.runInternal`：所有已屏蔽线路 URL 跨订阅、刷新、省源直连与智能测速全链路自动跳过（既不会被刷回，也不会抢占智能测速前 5 路候选名额）；频道最后一条线路被删后自动隐藏并在回收站恢复后无须联网立即复原；同步修正 `lastWatched` / `recent` 的 `lineIndex` 与 `lineCount`。
  - 新增按需接口 `getChannelLines`、`blockLines`、`restoreLines`，避免在 `getState` 中全量下发所有频道 URL 导致状态包膨胀。
- **桥接扩展与并发防阻塞**（`IptvBridge.java`、`src/android/iptv-bridge.mjs`）：
  - 双向白名单新增 `getChannelLines`、`blockLines`、`restoreLines`。
  - 将后台 EPG 批量拉取（`getChannelEpgBatch`）拆分至独立 `epgWorker` 线程池，并将交互池扩为 2 核心线程 + 空闲回收，彻底解决冷启动拉取 XMLTV 节目单期间点击删除/恢复/切源等按钮排队阻塞的问题。
- **直播播放器内删线路（手机 + TV）**（`IptvPlayerActivity.java`）：
  - 底部控制栏新增 **「删此线」**（位于「删此台」旁），顶部栏 **「线路」** 按钮对单线路频道同样开放，弹窗升级为可滚动 **「线路切换与删除」** 列表（逐行展示线路序号/标签与 `host/path` 预览、右侧独立红色「删除」按钮并带 3dp 白色 TV 焦点环）。
  - 删除当前在播线路时自动无缝切换至下一条可用线路（含投屏同步切线 `castSwitchLineByUrl`）；删除最后一条线路自动隐藏本台并切至下一台；删除非当前线路不打断当前播放。
- **直播频道列表线路管理与双标签回收站（手机 + TV）**（`src/android/IptvPage.jsx`、`src/android/iptv.css`、`src/android/tv-input-guard.mjs`）：
  - 「删除频道」升级为 **「管理删除」**，管理态卡片采用清爽双行布局（上方完整展示台名与当前 EPG 节目不挤压，下方提供 **「管理线路」** 与 **「删台」** 按钮）。
  - 新增 `lineModal` 线路管理弹窗（接入 TV 模态焦点锁与 `tvdialogback`/`Escape` 返回拦截），支持单条 **「试播」** 与 **「删除」**。
  - **「已删 (N)」** 升级为 **「已删频道」 / 「已删线路」** 双标签页（仅剩已删线路时自动定位「已删线路」），支持关键词筛选、单条 **「恢复」** 与 **「全部恢复」**。

## 验证

- **离线单测与静态校验**：`bash android/tests/run-iptv-tests.sh`（`PASS IptvTest checks=471`，新增 `testBlockAndRestorePollutedLines` 覆盖多线删改、跨源屏蔽、续看索引收敛、单线隐藏、`IptvAutoEngine` 跳过、备份导入导出与单条/全部恢复）、`npm run check:android`（66/66 + `ANDROID_PROJECT_OK phone+tv native_bridge independent_source iptv_bridge_parity`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）全绿。
- **编译与发布校验**：`npm run build:android:ui`、`lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease` 及全部 6 个兼容签名正式包 `ANDROID_RELEASE_OK (11/11)`（对比 `0.13.22` 手机包与 `0.13.23` TV 包证书一致）全绿。
- **静音 TV 模拟器（`tv34_dpad` API 34，`-no-audio` + `STREAM_MUSIC = 0`）端到端实测**：
  - 管理态双行卡片台名与 EPG 标题展示完整无挤压；遥控器打开「管理线路」弹窗删除 `CCTV13` 唯一线路，频道数实时由 330 降至 329 且出现「已删 (1)」；
  - 强停冷启动后台正拉 EPG 期间立即点击「已删 (1) → 全部恢复 (1)」，1 秒内完成恢复（验证 `epgWorker` 拆分无阻塞）；
  - 直播播放器内验证顶栏「线路 1/1」、底栏「删此线」及「线路切换与删除」弹窗，确认删除超时线路 `CCTV3` 后自动平滑切至 `CCTV13` 正常出 1080P 实时直播画面，返回列表自动同步「已删 (1)」并在「已删线路」单条恢复回 330 台；全程 `logcat` 零 `AndroidRuntime:E` / `HongguoWebView:E`（验收完毕已关机）。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.13.24/code147（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.24/Hongguo-0.13.24-phone-release-compatible-arm64-v8a.apk) | `920c08e428c5d1870d14b2c025d5bda1289408c3cd1ba51d262bd77b61eff639` | 6848035 |
| [phone 0.13.24/code147（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.24/Hongguo-0.13.24-phone-release-compatible-armeabi-v7a.apk) | `e36aa131040e11dd4e57edb1205f5c5e3d99f8220f882004bd3add2b8dbcfc17` | 6987056 |
| [phone 0.13.24/code147（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.24/Hongguo-0.13.24-phone-release-compatible.apk) | `c533a8e850ad51a56550f1dc572c79afedf5c937c17ce1c2ff10130cf2c5c599` | 8760107 |
| [tv 0.13.24/code147（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.24/Hongguo-0.13.24-tv-release-compatible-arm64-v8a.apk) | `3f7b19cca2356f244cd55ae44263290c7c8f83cd0eac66182719e791cda9b45d` | 6839347 |
| [tv 0.13.24/code147（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.24/Hongguo-0.13.24-tv-release-compatible-armeabi-v7a.apk) | `88fd46632a5865695d415f83dc8d3713de7a869248cb74aa66aca5da1072c45c` | 6978364 |
| [tv 0.13.24/code147（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.24/Hongguo-0.13.24-tv-release-compatible.apk) | `619aafec7849e5a93d7ab242b2a8a88f9a14f4ea4903e5a5c52864fc0c0b29ae` | 8751415 |

全部 6 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-phone.json`、`android/update-tv.json` 完全一致；`android/update-tvnative.json` 维持 `0.1.48` 不变。
