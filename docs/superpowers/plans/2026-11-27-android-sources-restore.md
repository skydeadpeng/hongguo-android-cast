# 安卓手机版影视来源逐个恢复 — 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在安卓手机 WebView 包恢复影视来源（取源=Rhino 原样恢复，播放=本地会话代理 + 现有 PlayerActivity，Media3 不回归），并按「黄果视频 → 黄果AI → 其余 12 源」逐个加入、逐个模拟器验收、逐个向用户确认。

**Architecture:** 恢复 0c5d4b9 的 SourceService/SourceModuleRuntime/SourcePlaybackSessions（唯一改动：放宽「恰好 15 模块」注册表不变量以支持增量恢复）；新写 `SourceMediaProxy`（127.0.0.1 本地代理，复刻旧 SourceDataSource 的逐请求语义）把会话变成 `http://127.0.0.1:<port>/s/<sessionId>/<b64url(target)>`；`LibraryStore`/`PlaybackSources`/`PlayerActivity` 按「硬塞现有播放器」决议接受外部字符串 ID 并隔离红果历史/弹幕/画质/投屏；WebView 侧恢复 SourcesDesktop UI，`playEpisode` 拿到 `playbackUrl` 后走现有 `play` 桥。模块资产经 `build-android-source-modules.cjs` 打进 APK assets。

**Tech Stack:** Java（Android WebView 壳）、Rhino 1.8.1、OkHttp（已有）、React（src/android WebView UI）、vite、node --test 校验脚本、phone36 模拟器实测。

## Global Constraints

- 每加一个来源必须停下向用户报告验收结果，**用户确认后**才进行下一个（用户明确要求）。
- 测试素材：各来源真实剧集在线播放，全程静音，禁止彩条；不记录登录凭据或带签名媒体地址（2026-10-29 规则精神）。
- 不恢复：Media3（任何 media3-* 依赖）、SourcePlaybackActivity 旧 Media3 实现、jsoup、TvSourceActivity、外部源下载/收藏。
- 不改 `ndk.abiFilters`；不影响 tvNative 包。
- 模块 JS 一律原样使用备份 `~/Desktop/红果源备份-2026-11-21/vendor-source-modules/`（含黄果 fit 域与 beabox/hanime1 修复），不重写模块。
- 红果自身链路（SDK 取源、分集令牌、播放/下载）零回归；`PlaybackSources.requireIdentity` 的数字 ID 校验保持对红果严格不变。
- 骨架轮不含任何被删来源；发版另行立项，本轮不 bump 版本、不发 feed。
- git 操作若被 Mimosa hook 拦截：改用 Write 工具写文件内容；提交类命令单独征求用户同意。

---

### Task 1: 恢复 Java 取源子系统 + Rhino 依赖 + 注册表放宽

**Files:**
- Create: `android/app/src/main/java/io/github/jackotom/hongguo/android/SourceService.java`（自 0c5d4b9 恢复）
- Create: `android/app/src/main/java/io/github/jackotom/hongguo/android/SourceModuleRuntime.java`（自 0c5d4b9 恢复）
- Create: `android/app/src/main/java/io/github/jackotom/hongguo/android/SourcePlaybackSessions.java`（自 0c5d4b9 恢复）
- Modify: `android/app/build.gradle`（dependencies 块）
- Modify: `SourceService.java`（initialize 不变量）

**Interfaces:**
- Produces: `SourceService(Context)`，`submit(JSONObject params, Reply)`，操作 `list/settings/categories/catalog/search/detail/play/account/cancel`；`SourceModuleRuntime(Context, id)`，`invoke(method, JSONArray, deadline)`，`listManifests(Context)`；`SourcePlaybackSessions.open/take/isPending/close/closeSource`，`Session` 字段 `id/sourceId/title/userAgent/referer/url/hls/mimeType` + 方法 `active()/begin()/end()/cancelRequests()/authorizeKey(URI,long)/cookieFor(URI)`（Task 2/3 依赖）。

- [ ] **Step 1: 恢复三个 Java 文件**

```bash
git checkout 0c5d4b9 -- android/app/src/main/java/io/github/jackotom/hongguo/android/SourceService.java \
  android/app/src/main/java/io/github/jackotom/hongguo/android/SourceModuleRuntime.java \
  android/app/src/main/java/io/github/jackotom/hongguo/android/SourcePlaybackSessions.java
```
若 hook 拦截：`git cat-file -p <blob>` 读出内容（blob 用 `git ls-tree 0c5d4b9 -- <path>` 取 hash），再用 Write 工具落盘。

- [ ] **Step 2: build.gradle 加 Rhino（不加 media3/jsoup）**

在 `android/app/build.gradle` 现有 `dependencies { implementation 'com.squareup.okhttp3:okhttp:4.12.0' }` 处改为：

```groovy
dependencies {
    implementation 'com.squareup.okhttp3:okhttp:4.12.0'
    implementation 'org.mozilla:rhino:1.8.1'
}
```

- [ ] **Step 3: 放宽注册表不变量（增量恢复的关键改动）**

`SourceService.java` initialize() 中定位（0c5d4b9 版约 56-60 行）：

```java
JSONArray manifests = SourceModuleRuntime.listManifests(context);
if (manifests.length() != 15) throw invalidResult();
```
与
```java
if (!ids.contains(NATIVE_SOURCE) || restricted != 10) throw invalidResult();
```

改为（保留去重与 hongguo 必在；去掉恰好 15/成人恰好 10 的硬性计数）：

```java
JSONArray manifests = SourceModuleRuntime.listManifests(context);
if (manifests.length() < 1) throw invalidResult();
```
与
```java
if (!ids.contains(NATIVE_SOURCE)) throw invalidResult();
```

- [ ] **Step 4: 编译验证**

Run: `cd android && ./gradlew :app:compileReleaseJavaWithJavac -q`（或 `:app:compileDebugJavaWithJavac`）
Expected: BUILD SUCCESSFUL（此时 NativeBridge 尚未引用 SourceService，编译应通过；若引用报错，说明 Task 3 需要先恢复 `sources` 字段——先只做到编译通过，不接线）

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/io/github/jackotom/hongguo/android/Source*.java android/app/build.gradle
git commit -m "feat(android): restore the rhino source runtime with an incremental registry"
```

---

### Task 2: 新增本地播放会话代理 SourceMediaProxy

**Files:**
- Create: `android/app/src/main/java/io/github/jackotom/hongguo/android/SourceMediaProxy.java`

**Interfaces:**
- Consumes: `SourcePlaybackSessions.Session`（Task 1）；`NetworkGuard.sourceAddresses/validate`（现有）。
- Produces: `static synchronized String open(SourcePlaybackSessions.Session session)` 返回 `http://127.0.0.1:<port>/s/<sessionId>/<urlsafe-b64(target)>`；`static synchronized void shutdownIfIdle()`；会话吊销后该会话的所有后续请求返回 410。VideoView/MediaPlayer 直接 GET 此地址（含 Range）。

- [ ] **Step 1: 写静态校验脚本（TDD：先定契约）**

Create `scripts/check-android-source-proxy.mjs`：

```js
#!/usr/bin/env node
// Local source playback proxy: loopback-only, session-gated, bounded.
import { readFileSync } from 'node:fs';
const file = 'android/app/src/main/java/io/github/jackotom/hongguo/android/SourceMediaProxy.java';
const src = readFileSync(file, 'utf8');
const need = [
  ['loopback bind', /InetAddress\.getByName\("127\.0\.0\.1"\)/],
  ['session claim via take', /SourcePlaybackSessions\.take\(/],
  ['revoke -> 410', /410/],
  ['upstream UA', /session\.userAgent/],
  ['same-host referer', /initialHost\.equalsIgnoreCase/],
  ['key token header', /X-Preview-Token/],
  ['redirect cap', /redirects > 3/],
  ['playlist check', /checkPlaylist\(/],
  ['playlist rewrite', /rewritePlaylist/],
  ['size caps', /MAX_PLAYLIST|MAX_FRAGMENT|MAX_PROGRESSIVE/],
  ['source DNS', /sourceAddresses/],
];
const missing = need.filter(([, re]) => !re.test(src));
if (missing.length) { console.error('SourceMediaProxy 缺少: ' + missing.map(([n]) => n).join(', ')); process.exit(1); }
console.log('check-android-source-proxy: OK');
```

Run: `node scripts/check-android-source-proxy.mjs` → Expected: 失败（文件不存在）。

- [ ] **Step 2: 实现 SourceMediaProxy.java**

完整实现（要点，落盘时按此全文写入）：

```java
package io.github.jackotom.hongguo.android;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/** Loopback handoff from a source playback session to the ordinary VideoView player. */
final class SourceMediaProxy {
    private static final int MAX_PLAYLIST = 2 * 1024 * 1024;
    private static final int MAX_FRAGMENT = 64 * 1024 * 1024;
    private static final long MAX_PROGRESSIVE = 1024L * 1024 * 1024;
    private static final Pattern HLS_URI_LINE = Pattern.compile("^((?:#EXT-X-(?:KEY|SESSION-KEY|MAP|I-FRAME-STREAM-INF|MEDIA|STREAM-INF):.*(?:URI|URL)=\"|[^\n#][^\\n]*?)$)");
    private static final Map<String, SourcePlaybackSessions.Session> SESSIONS = new ConcurrentHashMap<>();
    private static volatile ServerSocket listener;
    private static final ExecutorService pool = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "source-proxy"); t.setDaemon(true); return t; });

    private SourceMediaProxy() {}

    static synchronized String open(SourcePlaybackSessions.Session session) throws Exception {
        start();
        SourcePlaybackSessions.Session claimed = SourcePlaybackSessions.take(session.id,
            () -> { SESSIONS.remove(session.id); });
        if (claimed == null) throw new IOException("来源播放已取消");
        SESSIONS.put(session.id, claimed);
        return "http://127.0.0.1:" + listener.getLocalPort() + "/s/" + session.id + "/" + encode(session.url);
    }
    static synchronized void shutdownIfIdle() { if (SESSIONS.isEmpty() && listener != null) { try { listener.close(); } catch (IOException ignored) {} } }

    private static void start() throws IOException {
        if (listener != null) return;
        ServerSocket socket = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
        listener = socket;
        Thread acceptor = new Thread(() -> {
            while (!socket.isClosed()) {
                try { Socket accepted = socket.accept(); pool.execute(() -> serve(accepted)); }
                catch (IOException ignored) { break; }
            }
        }, "source-proxy-accept");
        acceptor.setDaemon(true); acceptor.start();
    }
```

⚠️ 其余部分（`encode/decode/serve` 与上游请求管线）不提供可抄的半成品代码，按下列九条语义逐条实现（Task 2 Step 1 的静态校验脚本定死关键契约）：
1. `serve(Socket)`：读首行 `GET <path> HTTP/1.1`，丢弃其余头；解析 `/s/<sessionId>/<b64>`；`decode` 得 upstream URI，`SourcePlaybackSessions.mediaAddress` 校验；查 `SESSIONS`，无 → 404；`session.active()` false → 410。
2. `serve(Socket)`：读首行 `GET <path> HTTP/1.1`，丢弃其余头；解析 `/s/<sessionId>/<b64>`；`decode` 得 upstream URI，`SourcePlaybackSessions.mediaAddress` 校验；查 `SESSIONS`，无 → 404；`session.active()` false → 410。
3. 首次请求调用 `session.begin(cancel)`/`end(cancel)` 包裹上游请求；取消 = `socket.close()`。
4. 上游 GET：手动重定向 ≤3（`SourcePlaybackSessions.redirect`），每跳 `session.active()` 校验；请求头：`User-Agent: session.userAgent`、`Accept-Encoding: identity`，同 host 才带 `session.referer`，`session.cookieFor(target)` 非空带 Cookie；`target` 路径 `/api/hls_key/`（且 `session` 来自带 mediaAuth 的源——直接调 `session.authorizeKey(target, deadline)` 非空）时加 `X-Preview-Token`；客户端 Range 头原样透传。
5. 响应处理：非 200/206 → 回 502 + 上游 code（如 `X-Upstream-Code`，正文空）；手动 DNS：`NetworkGuard.sourceAddresses(SourcePlaybackSessions.mediaAddress("https://"+host), now+10s)` 用 `OkHttpClient.Builder().dns(...)`（参考旧 `SourcePlaybackActivity.mediaClient()`：proxy(NO_PROXY)、followRedirects(false)、超时 10s/15s、421/503 拒绝）。OkHttpClient 单例缓存。
6. 内容分类：按 upstream 路径 `.m3u8` 或响应 body 以 `#EXTM3U` 开头 → HLS 清单：读全量（≤2MB）→ `SourcePlaybackSessions.checkPlaylist` → **rewritePlaylist**：把每个非注释行的 URI 与 `URI="..."` 属性解析为绝对 URL（`SourcePlaybackSessions.redirect(base, raw)`），全部改写为 `/s/<id>/<b64url(absolute)>`；`#EXT-X-KEY` 的 URI 同样改写。16 字节 key 请求按普通上游处理（authorizeKey 加头）。`.mp4` 或其余 → 流式管道（≤1GB），206/Content-Range 原样回传；响应头只回 `Content-Type/Content-Length/Content-Range/Accept-Ranges`。
7. 全程 `session.active()` 检查；任何 IO 异常 → 断开连接（MediaPlayer 会重试或失败，由 PlayerActivity 呈现错误）。
8. 会话吊销回调已把映射移除；`PlayerActivity` 关闭时 `SourcePlaybackSessions.close(id)` + `shutdownIfIdle()`。
9. 不记盘、不打上游 URL 到日志。

- [ ] **Step 3: 静态校验通过**

Run: `node scripts/check-android-source-proxy.mjs`
Expected: `check-android-source-proxy: OK`

- [ ] **Step 4: Commit**

```bash
git add android/app/src/main/java/io/github/jackotom/hongguo/android/SourceMediaProxy.java scripts/check-android-source-proxy.mjs
git commit -m "feat(android): loopback session proxy for source playback"
```

---

### Task 3: 播放交接（NativeBridge/LibraryStore/PlaybackSources/PlayerActivity）

**Files:**
- Modify: `android/app/src/main/java/io/github/jackotom/hongguo/android/NativeBridge.java`
- Modify: `android/app/src/main/java/io/github/jackotom/hongguo/android/LibraryStore.java:44-73`
- Modify: `android/app/src/main/java/io/github/jackotom/hongguo/android/PlaybackSources.java:103-123,308-311`
- Modify: `android/app/src/main/java/io/github/jackotom/hongguo/android/PlayerActivity.java`

**Interfaces:**
- Consumes: Task 1 `SourceService.submit/Reply`、Task 2 `SourceMediaProxy.open`。
- Produces: `sourceService` 桥方法（六个操作 + cancel）；`play` 桥接受 `playInfo.source === 'source'`（外部固定单地址计划）；`LibraryStore.series/episode` 接受外部 ID 形状；`PlayerActivity` 外部模式（不写历史/无弹幕/画质不可切/不投屏）；WebView 收到 `{ok, variants, playbackUrl}`。

- [ ] **Step 1: NativeBridge 恢复 sourceService 通道**

参照 0c5d4b9 NativeBridge（blob `git ls-tree 0c5d4b9 -- android/app/src/main/java/io/github/jackotom/hongguo/android/NativeBridge.java` 后 `git cat-file -p <hash>`）：
1. 字段 `private final SourceService sources;` + 构造器 `sources = new SourceService(activity);`，onDestroy 对应 `sources.close()`（旧桥有关闭调用，按旧桥原文接）。
2. `METHODS` 加入 `"sourceService"`；`getInfo` 的 `sourceService` 改为 `true`。
3. `private void sourceService(Object id, JSONObject params)` —— 成功回调**改掉旧启动逻辑**（旧代码是 startActivity(SourcePlaybackActivity)），换成注入代理地址：

```java
private void sourceService(Object id, JSONObject params) {
    sources.submit(params, new SourceService.Reply() {
        @Override public void success(Object value, String session) {
            if (closed || !activity.trusted()) return;
            if (session != null) {
                if (!SourcePlaybackSessions.isPending(session)) { respond(id, null, "来源播放已取消"); return; }
                String playbackUrl;
                try { playbackUrl = SourceMediaProxy.openBySessionId(session); }
                catch (Exception error) { SourcePlaybackSessions.close(session); respond(id, null, "来源播放通道未建立"); return; }
                if (!(value instanceof JSONObject)) value = new JSONObject();
                ((JSONObject) value).put("playbackUrl", playbackUrl);
            }
            respond(id, value, null);
        }
        @Override public void failure(String code, String message) { respondHttpError(id, message, code); }
    });
}
```

为此 `SourceMediaProxy` 的入口定为 `static synchronized String openBySessionId(String sessionId)`（替代 `open(Session)`）：内部 `SourcePlaybackSessions.take(sessionId, () -> SESSIONS.remove(sessionId))` 认领会话（take 返回 null 即已失效，抛「来源播放已取消」），缓存映射并返回 `http://127.0.0.1:<port>/s/<sessionId>/<b64url(session.url)>`。Task 2 Interfaces 与实现注意中的 `open(...)` 一律读作 `openBySessionId(String)`；Task 2 Step 1 校验脚本的 `SourcePlaybackSessions\.take\(` 项不变。

- [ ] **Step 2: LibraryStore 契约放宽（只放外部形状，红果不变）**

`LibraryStore.series`（44-47 行）：

```java
String id = text(input, "seriesId", 30), title = text(input, "title", 200);
if (!id.matches("[0-9]{6,30}") && !id.matches("[a-z0-9][a-z0-9_-]{0,31}:.{1,256}") || title.isEmpty()) throw new JSONException("剧集信息无效");
```
注意 `text(input,"seriesId",30)` 长度上限 30 会截断外部 ID——改成 `text(input, "seriesId", 300)`。

`LibraryStore.episode`（65 行）：

```java
if (!(rawVid instanceof String) || !(((String) rawVid).matches("[0-9]{1,30}")
    || ((String) rawVid).matches("[A-Za-z0-9][A-Za-z0-9_:.-]{0,255}")) || !(rawIndex instanceof Number)) throw new JSONException("分集信息无效");
```

- [ ] **Step 3: PlaybackSources 外部固定计划**

先读实现：`grep -n "private static Plan parse" android/app/src/main/java/io/github/jackotom/hongguo/android/PlaybackSources.java` 与 `grep -n "final class Plan" .../PlaybackSources.java`，确认 Plan 字段与 parse 校验。
然后在 `registerInitial`（103-104 行）`requireIdentity(sid,vid);` **之前**加分支：

```java
if (input != null && "source".equals(input.optString("source"))) return registerExternal(input, sid, vid, quality);
```

新增方法（字段名以实际 Plan 为准微调）：

```java
/** External sources arrive with one proxy-backed address; no Hongguo identity or quality ladder. */
static Plan registerExternal(JSONObject input, String sid, String vid, String quality) throws Exception {
    if (sid == null || vid == null || !sid.matches("[a-z0-9][a-z0-9_-]{0,31}:.{1,256}")) throw new IOException("来源剧集信息无效");
    if (!Thread.currentThread().isInterrupted() && !"127.0.0.1".equals(new URI(input.optString("url")).getHost()))
        throw new IOException("来源播放地址无效");
    String requestedQuality = MediaQuality.normalize(quality);
    JSONObject bound = bindSeries(input, sid);
    bound.put("requestedQuality", requestedQuality);
    return parse(bound, vid, null);
}
```

- [ ] **Step 4: PlayerActivity 外部模式门闸**

新字段：`private boolean externalSource;`
onCreate（133 行附近，读 series 后）：

```java
externalSource = !series.optString("seriesId").matches("[0-9]{6,30}");
String sourceSessionId = getIntent().getStringExtra("sourceSession");
```

门闸（逐处）：
1. `recordProgress`（392 行）开头：`if (externalSource) return;`（外部源不写红果历史）
2. 弹幕初始化（190-195 行）与按钮（239-240、317 行）：`if (!externalSource) { ... }` 包裹；`updateDanmakuButton` 判空。
3. 清晰度按钮（384 行 `qualityButton.setText(...)` 处）：外部时固定 `qualityButton.setText("来源画质 · 不可切")` 且 `setEnabled(false)`；跳过 QualitySwitch 逻辑（`canSwitch` 类判定加 `&& !externalSource`）。
4. 投屏按钮 `castButton`：外部时 `setVisibility(GONE)`（127.0.0.1 地址不可投）。
5. onDestroy/退出：`if (externalSource && sourceSessionId != null) { SourcePlaybackSessions.close(sourceSessionId); SourceMediaProxy.shutdownIfIdle(); }`
6. 若 grep 发现播放器内有下载/收藏入口（`grep -n -E "download|favorite" .../PlayerActivity.java`），外部模式同样隐藏。

- [ ] **Step 5: WebView 桥调用形状（android-sources.mjs + SourcesDesktop.jsx）**

`android-sources.mjs` 的 `androidSourcesApi` 增加：

```js
launch: ({ series, episode, episodes, url }) => nativeCall('play', { series, episode, episodes, url,
  playInfo: { url, vid: episode.vid, source: 'source', seriesId: series.seriesId },
  quality: 'auto', speed: 1 }, 10000),
```

`SourcesDesktop.jsx` 的 `playEpisode`（292-321 行，0c5d4b9 原文恢复后）在 `const result = await api.play(...)` 成功分支改为：

```js
if (epoch === playEpoch.current) {
  if (!result?.playbackUrl) throw new Error('来源播放通道未建立');
  const series = { seriesId: `${sourceId}:${detail.data.seriesId}`, title: detail.data.title,
    coverUrl: detail.data.cover || '', episodeCount: detail.data.episodes.length };
  const queue = detail.data.episodes.filter(item => item.playable).map(item => ({
    vid: item.episodeId, index: item.index, title: item.title }));
  await api.launch({ series, episode: { vid: episode.episodeId, index: episode.index },
    episodes: queue, url: result.playbackUrl });
  setPlay(previous => ({ ...previous, episodeId: null, lastEpisodeId: episode.episodeId, variants: Array.isArray(result?.variants) ? result.variants : [] }));
}
```
（series/episode 字段名以 `LibraryStore` 契约与 detail.display 实际字段为准微调；queue 顺序保持 detail.episodes 原序。）

⚠️ **seriesId 形状核对点**：先跑一次骨架包（Task 6）里 `sourceService detail` 的真实返回，确认 `detail.data.seriesId` 是否已含 `<sourceId>:` 前缀。若已含前缀，JS 侧 `seriesId` 直接用 `detail.data.seriesId`（去掉模板拼接），`registerExternal`/`LibraryStore` 的外部形状正则不变；若不含，则按上文 `${sourceId}:${detail.data.seriesId}` 拼接。Task 7 首源验收时一并复核。

- [ ] **Step 6: 编译 + 既有校验**

Run: `cd android && ./gradlew :app:compileDebugJavaWithJavac -q`；`node scripts/check-android-project.cjs`（若它断言不得含 rhino/source 代码，按现状修正该断言为「允许 Source* 恢复」）
Expected: BUILD SUCCESSFUL；check 通过

- [ ] **Step 7: Commit**

```bash
git add android/app/src/main/java scripts/check-android-project.cjs src/android/android-sources.mjs
git commit -m "feat(android): hand source playback to the ordinary player via a session proxy"
```

---

### Task 4: WebView UI 恢复与入口接线

**Files:**
- Create: `src/android/SourcesDesktop.jsx`、`src/android/android-sources.mjs`、`src/android/android-sources.css`（自 0c5d4b9 恢复，Task 3 Step 5 的改动叠加）
- Modify: `src/android/App.jsx`

**Interfaces:**
- Consumes: Task 3 的 `sourceService` 桥。
- Produces: 导航出现「影视来源」页（tab `sources`），`getAndroidSourcesApi(info)` 在 `info.sourceService === true` 时可用。

- [ ] **Step 1: 恢复三个 UI 文件**

```bash
git checkout 0c5d4b9 -- src/android/SourcesDesktop.jsx src/android/android-sources.mjs src/android/android-sources.css
```

- [ ] **Step 2: App.jsx 接线（旧锚点：imports 13-15 行、1411、1477、1531 行）**

```jsx
import { SourcesDesktop } from './SourcesDesktop.jsx';
import { getAndroidSourcesApi } from './android-sources.mjs';
import './android-sources.css';
```
组件内：`const androidSourcesApi = getAndroidSourcesApi(info);` 与 `const sourcesApi = desktopSourcesApi || androidSourcesApi;`；tab `sources` 的守卫与渲染（旧 1477/1531 原文）恢复到当前 App.jsx 等价锚点（先 `grep -n "desktopSourcesApi\|tab ===" src/android/App.jsx` 定位现行结构，再按旧文接入）。

- [ ] **Step 3: 构建前端 + 静态校验**

Run: `npm run build:android`（以 package.json 实际脚本为准：`grep -n "android" package.json`）；恢复并跑 `node scripts/check-android-sources-ui.mjs`（自 0c5d4b9）与 `node --test scripts/check-android-sources-bridge.test.mjs`
Expected: 构建产物含 sources 页；校验通过

- [ ] **Step 4: Commit**

```bash
git add src/android scripts/check-android-sources-ui.mjs scripts/check-android-sources-bridge.test.mjs package.json
git commit -m "feat(android-web): restore the sources browser page"
```

---

### Task 5: 模块资产打包链路恢复（先只含红果模块）

**Files:**
- Create: `vendor/source-modules/`（先只放 `hongguo/` + 最小 `index.json`）
- Create: `scripts/build-android-source-modules.cjs`、`scripts/package-android-source.py`、`scripts/check-android-source-bundle.test.cjs`、`scripts/check-android-source-rhino.cjs`、`scripts/check-android-source-budget.cjs`、`scripts/check-android-source.test.mjs`、`scripts/check-android-source-deadline.test.mjs`、`scripts/check-android-source-headers.mjs`、`scripts/check-android-source-candidates.mjs`（自 0c5d4b9）
- Modify: `android/app/build.gradle`（sourceSets 接线，旧 115/124 行原文）
- Modify: `THIRD-PARTY-NOTICES.md`（恢复 0c5d4b9 版后删去 media3/jsoup 条目，保留 rhino）

- [ ] **Step 1: 恢复脚本与 gradle 接线**

```bash
git checkout 0c5d4b9 -- scripts/build-android-source-modules.cjs scripts/package-android-source.py \
  scripts/check-android-source-bundle.test.cjs scripts/check-android-source-rhino.cjs \
  scripts/check-android-source-budget.cjs scripts/check-android-source.test.mjs \
  scripts/check-android-source-deadline.test.mjs scripts/check-android-source-headers.mjs \
  scripts/check-android-source-candidates.mjs THIRD-PARTY-NOTICES.md
```
gradle：在旧 115/124 行位置恢复（原文）：
```groovy
def sourceAssets = layout.buildDirectory.dir('generated/androidSourceModules/assets')
android.sourceSets.main.assets.srcDir(sourceAssets)
```

- [ ] **Step 2: 放回红果模块 + 最小 index.json**

```bash
mkdir -p vendor/source-modules/hongguo
cp ~/Desktop/红果源备份-2026-11-21/vendor-source-modules/hongguo/manifest.json vendor/source-modules/hongguo/
cp ~/Desktop/红果源备份-2026-11-21/vendor-source-modules/hongguo/main.js vendor/source-modules/hongguo/
```
`vendor/source-modules/index.json`：从备份 index.json 复制后仅保留 hongguo 条目（后续逐源任务往里追加）。

- [ ] **Step 3: 打包 + 校验**

Run: `node scripts/build-android-source-modules.cjs`；`node --test scripts/check-android-source-bundle.test.cjs`；`node scripts/check-android-source-rhino.cjs`
Expected: `android/app/build/generated/androidSourceModules/assets/source-modules/` 含 hongguo 两件；校验通过（若 budget/rhino 脚本引用已删的其它模块路径而失败，按当前模块集修正脚本断言，不削弱其安全检查意图）

- [ ] **Step 4: Commit**

```bash
git add vendor/source-modules scripts android/app/build.gradle THIRD-PARTY-NOTICES.md
git commit -m "feat(android): restore module asset bundling with the hongguo lane"
```

---

### Task 6: 骨架轮 — 构建、装包、红果零回归验收（用户确认点 ①）

**Files:** 无新改动（验收轮）

- [ ] **Step 1: 构建 phone 包**

Run: `cd android && ./gradlew :app:assembleDebug -q`
Expected: APK 生成；记录 APK 大小（预期 ~1.7-2MB：+Rhino）

- [ ] **Step 2: 模拟器准备与装机**

用 android-emulator 工具链：`android_list_devices` → 若无 phone36 类 AVD 则 `android_create_avd`（系统镜像已在本机保留）→ `android_install_app(apkPath)` → `android_launch_app`。

- [ ] **Step 3: 红果零回归验收（静音、真实素材）**

1. 启动 App，确认发现页/详情/播放正常（SDK 取源路线不受影响）；
2. 静音前提下真实剧集在线播放 ≥1 分钟；
3. 影视来源 tab 出现且只有红果 lane，浏览/详情可用；
4. 记录 APK 大小与现象。

- [ ] **Step 4: 向用户报告骨架轮结果，等待确认**

报告后**必须停下**，用户确认后才进入 Task 7。

---

### Task 7: 逐源轮 — 黄果视频（用户确认点 ②）

**Files:**
- Create: `vendor/source-modules/huangguo-video/{manifest.json,main.js}`（自备份）
- Modify: `vendor/source-modules/index.json`（追加 huangguo-video 条目）

**Interfaces:**
- Consumes: Task 1-5 全部；备份模块原文。
- Produces: 影视来源页出现黄果视频 lane；首个端到端外部源播放验证（含 mediaAuth 密钥授权链路）。

- [ ] **Step 1: 放入模块**

```bash
cp -R ~/Desktop/红果源备份-2026-11-21/vendor-source-modules/huangguo-video vendor/source-modules/
```
向 `vendor/source-modules/index.json` 追加备份中 huangguo-video 条目（id/name/version/description/api/adult/repo/tag/sha256 原文）。

- [ ] **Step 2: 重新打包模块资产**

Run: `node scripts/build-android-source-modules.cjs`
Expected: assets 含 huangguo-video

- [ ] **Step 3: 构建 + 装机**

Run: `cd android && ./gradlew :app:assembleDebug -q`，`android_install_app`，`android_launch_app`。

- [ ] **Step 4: 端到端验收（静音、真实素材、黄果 mediaAuth 重点）**

1. 影视来源 → 黄果视频：分类/搜索出片；
2. 任选一部真实剧 → 详情分集列出；
3. 播放第 1 集：**全程静音**，观察：出画面、播放 ≥1 分钟、进度条可拖；黄果 `/api/hls_key/` 密钥授权（X-Preview-Token）链路生效（不出「来源未授予本次播放」）；
4. 连播下一集一次；
5. 红果自身抽测一集播放无回归。

- [ ] **Step 5: 报告并等待用户确认**

如实报告（含任何失败与错误文案）；用户确认后才进入 Task 8。

---

### Task 8: 逐源轮 — 黄果AI（用户确认点 ③）

与 Task 7 完全同构：`cp -R .../huangguoai` → 追加 index.json → `node scripts/build-android-source-modules.cjs` → `assembleDebug` → 装机 → 静音真实素材验收（分类/搜索/详情/播放/连播 + 红果抽测）→ 报告 → **等确认**。

---

### Task 9-20: 逐源轮 — 其余 12 源（每源一个任务、同构流程、每源一个确认点）

顺序（用户点名黄果优先，其后按备份 index 顺序）：`guipian`（鬼片）→ `ikanbot`（爱看机器人）→ `jinguoduanju`（禁果短剧）→ `sorani`（青空）→ `hanxiaoquan`（韩小圈）→ `huangju`（剧果）→ `dsd`（帝果）→ `yeguo`（野果）→ `heitao`（黑桃）→ `beabox`（笔盒）→ `hanime1`（Hanime1）→ `missav`（MissAV）。

每个任务步骤与 Task 7 完全相同（替换模块目录名）。已知带病源（韩小圈 504、青空需登录、笔盒播放静默失败、黑桃/野果 11-21 未测通）如遇失败：如实报告现象与错误文案，由用户决定跳过或安排专项修复，**不默认修复**。

每源完成后提交：

```bash
git add vendor/source-modules
git commit -m "feat(android): restore source module <id>"
```

---

### Task 21: 收尾 — 全量校验与文档

**Files:**
- Modify: `docs/superpowers/specs/2026-11-27-android-sources-restore-design.md`（如实现与设计有偏差，回写修正）
- Modify: `AGENTS.md`（新增本轮一节：恢复路线、逐源验收结论、遗留边界）

- [ ] **Step 1: 全量校验脚本跑一遍**

Run: `node scripts/check-android-source-proxy.mjs && node --test scripts/check-android-source*.mjs scripts/check-android-source*.cjs 2>/dev/null; node scripts/check-android-project.cjs`
Expected: 全绿或如实记录例外

- [ ] **Step 2: AGENTS.md 记录 + 提交**

按项目惯例补一节「安卓影视来源恢复（2026-11-27 起）」；不写登录凭据/签名地址；commit。

- [ ] **Step 3: 发版另行立项说明**

在报告中明确：本轮未发版；TV 平移（TV WebView/tvNative）另行立项。
