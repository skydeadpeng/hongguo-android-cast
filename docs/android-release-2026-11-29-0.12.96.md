# Android 0.12.96 发行记录（2026-11-29，手机播放器控制栏紧凑美化与点击即隐）

冻结源码：`7da6b19`（功能提交 `0400873` + 0.12.96/code119 提版）。两个安装包均在 `7da6b19` 的干净工作树中构建。`tvNative` 本轮无改动，维持 `0.1.42 / code 43`。

## 内容

- **点击画面立即隐藏 / 唤出控制栏**（`PlayerHud.java`、`PlayerActivity.java`）：
  - `PlayerHud` 新增 `hideNow()`，在播放中满足隐藏条件时立刻取消 4 秒倒计时并同步隐藏顶部与底部控制栏。
  - `PlayerActivity` 在控制栏可见时响应视频画面轻点（含横屏或宽屏视频周围黑边区域，经根容器转发至 `video` 触摸监听）立即隐藏；隐藏状态下轻点唤出且仍消费该次点击防误触按钮；点击顶/底控制栏、上下滑切集、暂停/缓冲/投屏或打开弹窗时保持显示。
- **手机播放器控制栏紧凑美化**（`MobileLayoutPolicy.java`、`PlayerActivity.java`）：
  - 顶部与底部由不透明黑块改为上下柔和渐变蒙层（`GradientDrawable`），`top`/`bottom` 设为可点击以隔离空白区透传。
  - 进度条与时间文本合并为单行细进度条（主题红 `#E8503A` 进度 + 12dp 白色圆点滑块）。
  - 手机端按钮去除系统默认灰块与阴影动画，改为紧凑圆角深色玻璃胶囊，主控「暂停/播放」以主题红高亮，禁用态低透明度弱化。
  - 常规竖屏（360dp+）与横屏下，主操作（`上一集 / 暂停 / 下一集 / 选集 / 连播 / 投屏`）合并为 1 排（高 34dp / 横屏 32dp），次级项（`清晰度 / 倍速 / 弹幕`）合并为 1 排细标签（高 28dp / 横屏 26dp），底部整体占屏由约 35% 缩减至约 13%；窄屏（320dp）与大字体缩放（如 2.5×）自动折行并支持内部滚动。
  - TV 端（`BuildConfig.IS_TV`）布局、焦点与遥控器逻辑保持不变。

## 验证

- 离线单测：`PlayerHudActivityTest` 84 项、`PlayerHudTest` 65 项、`MobileLayoutTest` 2314 项（含 SDK 35 phone/tv 生产编译）、`DlnaUiTest` 74 项、`BrowserCastUiTest` 25 项、`npm run check:android` 56 项、`lintVitalPhoneRelease`、`lintVitalTvRelease` 全部通过。
- 模拟器真剧验收（`phone36`，`1080×2340 @ 440dpi`，静音 `-no-audio` + `STREAM_MUSIC=0`，真实红果短剧《温夜潮湿》第 1 集）：
  - 竖屏与横屏控制栏紧凑无截断，点击「连播 开」切换状态且不误隐藏控制栏；
  - 竖屏轻点视频、横屏轻点视频及横屏左侧黑边区域均在 0.4 秒内立即隐藏控制栏，再点立刻唤出。
- 发行校验：手机与 TV 兼容包 `check-android-release.mjs --compatible-with` 对比 0.12.95 各 10/10，签名证书 `3a883cc4…53ab` 与 0.12.95 一致。

## 资产

| 资产 | SHA256 | 字节 |
|---|---|---|
| [phone 0.12.96/code119](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.96/Hongguo-0.12.96-phone-release-compatible.apk) | `dca80f00357d902846eb7f6e22379e2eaa7cf758c4af05c1cb3466011e0d53e3` | 2773366 |
| [tv 0.12.96/code119](https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.12.96/Hongguo-0.12.96-tv-release-compatible.apk) | `8f34fd93e05d664289c7700aeff9fb420036fae977cff90d8e6c5815cf7939d4` | 2773110 |

两个包均已匿名整包下载回读，SHA256 与冻结构建产物一致。

## 限制

- 未在实体手机做手势/全面屏手势边缘实测，视觉与点按验证均基于 `phone36` 模拟器（静音，真实红果短剧）。
- TV WebView 包随版本号同步提升；32 位电视芯片的 SDK 子进程适配改动仍暂存于本地 stash，未合入本版。
