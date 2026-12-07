# Android 0.13.26 TV WebView 版发行记录（2026-12-07，修复 IPTV 直播播放器焦点锁死与遥控导航优化）

冻结源码：`37bb424`（标签 `v0.13.26`，TV WebView 版提版至 `0.13.26 / code 149`）。本轮仅发 TV WebView 版 3 个兼容签名正式包（`arm64-v8a`、`armeabi-v7a`、通用双架构），均在冻结源码上构建并通过 `lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease`、`aapt`、`apksigner` 与 `ANDROID_RELEASE_OK (11/11)` 校验（含全部 25 个模块资源与兼容证书 `3a883cc4…53ab` 一致性）；手机版维持 `0.13.25 / code 148`（`android/update-phone.json` 不变），原生电视版 `tvNative` 维持 `0.1.48 / code 49`（`android/update-tvnative.json` 不变）。

## 改动汇总

- **修复 IPTV 直播播放器 TV 遥控器焦点锁死在「频道列表」按钮问题**（`IptvPlayerActivity.java`）：
  - 根因：控制栏可见时每次按键触发 `dispatchKeyEvent` 里的 `hud.interact()`（以及按钮点击回调）都会经 `PlayerHud.reveal()` 再次调用 `surface.visible(true)`，原回调无条件执行 `drawerBtn.post(() -> drawerBtn.requestFocus())`，导致方向键移开焦点后下一帧立刻被拉回「频道列表」按钮。
  - 修复：新增 `shouldRestoreTvHudFocus(hudWasVisible, hudAlreadyHasFocus)` 与 `hasHudFocus()` / `isDescendantOf()` 校验；仅在控制栏从隐藏变为显示时同步落焦 `drawerBtn`（避免系统先自动落焦左上角「返回」），或在控制栏内当前无有效可用焦点时兜底恢复；控制栏已显示且焦点已在任意顶/底栏按钮上时，`hud.interact()` 仅重置 4 秒自动隐藏倒计时，不再抢焦。
- **遥控器边界防跨栏误跳与频道抽屉焦点隔离**（`IptvPlayerActivity.java`）：
  - 关闭底栏 `HorizontalScrollView` 与「线路切换与删除」弹窗 `ScrollView` 容器自身抢焦；为顶栏 `返回` / `画面比例` 与底栏 `上一台` / `删此台` 绑定左右边界 `nextFocusLeftId` / `nextFocusRightId`，防止在底栏最左/最右继续按键跨栏跳到顶栏。
  - 频道抽屉打开时将背后 `topBar` / `bottomBar` 置为 `View.GONE`，关闭 `drawerOverlay` 与 `panel` 的 `focusable`，并在抽屉内钳制左/右边界（空列表不盲切右栏），杜绝焦点泄漏到遮罩背后。
  - 补齐 `KEYCODE_INFO` / `KEYCODE_SETTINGS` 呼出控制栏，并在控制栏已显示按 `KEYCODE_MENU` 切换画面比例时同步续期倒计时。
- **新增真实 Activity 方法离线回归测试**（`android/tests/IptvPlayerHudFocusTest.java`、`android/tests/run-iptv-player-hud-tests.sh`）：
  - 从 `IptvPlayerActivity.java` 提取真实 `PlayerHud` 回调、`shouldRestoreTvHudFocus`、`hasHudFocus`、`dispatchKeyEvent`、`closeChannelDrawer` 与 `updateHudEligibility`，在确定性主循环与 Android `topBar` 自动落焦模拟下验证 39 项 TV 焦点、跨栏导航、点击保焦、抽屉隔离与隐藏快捷键用例。

## 验证

- **离线单测与静态校验**：
  - `bash android/tests/run-iptv-player-hud-tests.sh`（`PASS IptvPlayerHudFocusTest checks=39`）；
  - `bash android/tests/run-iptv-tests.sh`（`PASS IptvTest checks=471`）；
  - `bash android/tests/run-player-hud-tests.sh`（`PASS PlayerHudActivityTest checks=84` + `PlayerHudTest checks=65`）；
  - `npm run check:android`（66/66 + `ANDROID_PROJECT_OK`）、`generate-android-update.test.mjs` + `check-android-updates.test.mjs`（37/37）全绿。
- **构建与发布校验**：`npm run build:android:ui`、`lintVitalPhoneRelease`、`lintVitalTvRelease`、`lintVitalTvNativeRelease`（`minSdk 17` 零 `NewApi`）及 3 个兼容签名 TV 正式包 `ANDROID_RELEASE_OK (11/11)`（对比 `0.13.24` 兼容证书一致）全绿。
- **静音 TV 模拟器（`tv34_dpad` API 34，`-no-audio` + `STREAM_MUSIC = 0`）纯遥控器端到端实测**：
  - 纯方向键进入直播 `CCTV13`（1080P 实时画面），验证 4 秒自动隐藏 → `MENU` 唤出精准落焦「频道列表」→ 右键依次移动 `节目单 → ☆ 收藏（点击切换 ★ 已收藏 / ☆ 收藏保持当前焦点不跳回）→ 定时 → 删此线 → 删此台（右边界钳制不跳顶栏）` → 上键切至顶栏 `线路 1/1 ↔ 铺满（右钳制）↔ 返回（左钳制）` → 下键回底栏 `上一台（左钳制）` → 打开频道抽屉背后控制栏完全隐藏（`visible_btns=1`）且分组/频道栏左右切换正常 → 返回关闭抽屉回到「频道列表」→ 再按返回隐藏控栏，全程 `logcat` 零异常（验收完毕已关机）。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [tv 0.13.26/code149（arm64-v8a）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.26/Hongguo-0.13.26-tv-release-compatible-arm64-v8a.apk) | `f753dcd683ebcacec874f22a31332af07435b58f0af99acde99a1366d3ca9b3f` | 6849551 |
| [tv 0.13.26/code149（armeabi-v7a / 32 位）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.26/Hongguo-0.13.26-tv-release-compatible-armeabi-v7a.apk) | `d9d6237720216ebbf55deb1cfd5f6ba8e8dbdf6ccec7c9094849a47a2dc866f8` | 6988572 |
| [tv 0.13.26/code149（通用双架构）](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.13.26/Hongguo-0.13.26-tv-release-compatible.apk) | `26532095512f61bbbbd1c75de6843af5c4619d6392562c0ee09f19a8cfd4e9fb` | 8761623 |

全部 3 个资产已通过 GitHub 公开 Releases API 核对服务端计算的 `sha256` 摘要、精确字节数与 `state=uploaded`，与本地冻结构建产物及 `android/update-tv.json` 完全一致；`android/update-phone.json` 维持 `0.13.25`、`android/update-tvnative.json` 维持 `0.1.48` 不变。
