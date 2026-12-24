const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');

const root = path.resolve(process.argv[2] || path.join(__dirname, '..'));
const read = relative => fs.readFileSync(path.join(root, relative), 'utf8');
const required = [
  'android/app/src/main/AndroidManifest.xml',
  'android/app/src/phone/AndroidManifest.xml',
  'android/app/src/tv/AndroidManifest.xml',
  'android/app/build.gradle',
  'src/android/App.jsx',
  'src/android/bridge.mjs',
  'src/android/source.mjs',
  'src/android/index.html',
  'vite.android.config.mjs',
];
for (const file of required) {
  if (!fs.existsSync(path.join(root, file))) {
    console.error(`ANDROID_PROJECT_MISSING ${file}`);
    process.exit(1);
  }
}
try {
  const gradle = read('android/app/build.gradle');
  assert.match(gradle, /phone\s*\{/);
  assert.match(gradle, /tv\s*\{/);
  assert.match(gradle, /minSdk\s+26/);
  const manifest = read('android/app/src/main/AndroidManifest.xml');
  assert.match(manifest, /android\.permission\.INTERNET/);
  assert.match(manifest, /usesCleartextTraffic="false"/);
  assert.match(read('android/app/src/tv/AndroidManifest.xml'), /LEANBACK_LAUNCHER/);
  assert.match(read('android/app/src/tv/AndroidManifest.xml'), /android\.hardware\.touchscreen/);
  assert.match(read('android/app/src/phone/AndroidManifest.xml'), /android\.intent\.category\.LAUNCHER/);
  assert.match(read('src/android/bridge.mjs'), /AndroidBridge/);
  for (const file of ['src/android/App.jsx', 'src/android/source.mjs', 'src/android/bridge.mjs']) {
    assert.doesNotMatch(read(file), /window\.electronAPI|require\(['"]electron['"]\)/, file);
  }
  // Legacy Media3 / standalone Huangguo classes stay gone; the Rhino source runtime
  // (SourceModuleRuntime / SourceService / SourcePlaybackSessions) was restored on 2026-11-27.
  const java = 'android/app/src/main/java/io/github/jackotom/hongguo/android/';
  for (const file of ['src/android/bridge.mjs', java + 'NativeBridge.java']) {
    assert.doesNotMatch(read(file), /huangguo(?:Feed|Search|Detail|Play|Settings|VerifyPin)/);
  }
  for (const name of ['HuangguoApi', 'HuangguoCastSource', 'HuangguoHls', 'HuangguoMp4Remuxer', 'TvHuangguoDetailActivity',
    'SourcePlaybackActivity', 'TvSourceActivity']) {
    assert.equal(fs.existsSync(path.join(root, java + name + '.java')), false, name);
  }
  const tvNativeManifest = read('android/app/src/tvNative/AndroidManifest.xml');
  assert.doesNotMatch(tvNativeManifest, /TvHuangguoDetailActivity/);
  for (const act of ['TvIptvActivity', 'IptvPlayerActivity', 'TvSourcesActivity', 'TvExternalDetailActivity', 'TvBoxNativeActivity', 'TvBoxDetailActivity', 'TvBoxPlayerActivity', 'TvBoxPanLoginActivity']) {
    assert.ok(tvNativeManifest.includes(`android:name=".${act}"`), `tvNative manifest missing ${act}`);
  }

  // Enforce exact JS <-> Java method parity on IptvBridge so UI calls can never reject as invalid.
  const extractSetLiterals = (source, pattern, label) => {
    const match = source.match(pattern);
    assert.ok(match, `${label} METHODS declaration missing`);
    const names = new Set();
    for (const m of match[1].matchAll(/['"]([A-Za-z0-9_]+)['"]/g)) names.add(m[1]);
    assert.ok(names.size > 0, `${label} METHODS empty`);
    return names;
  };
  const jsMainMethods = extractSetLiterals(
    read('src/android/bridge.mjs'),
    /const\s+METHODS\s*=\s*new\s+Set\(\[([\s\S]*?)\]\)/,
    'bridge.mjs'
  );
  const javaMainMethods = extractSetLiterals(
    read(java + 'NativeBridge.java'),
    /Set<String>\s+METHODS\s*=\s*new\s+HashSet<>\(Arrays\.asList\(([\s\S]*?)\)\)/,
    'NativeBridge.java'
  );
  for (const m of javaMainMethods) {
    assert.ok(jsMainMethods.has(m), `bridge.mjs missing Java NativeBridge method: ${m}`);
  }
  for (const m of jsMainMethods) {
    assert.ok(javaMainMethods.has(m), `NativeBridge.java missing JS bridge method: ${m}`);
  }
  const appSrc = read('src/android/App.jsx');
  for (const m of appSrc.matchAll(/nativeCall\(\s*['"]([A-Za-z0-9_]+)['"]/g)) {
    assert.ok(jsMainMethods.has(m[1]), `App.jsx calls unregistered NativeBridge method: ${m[1]}`);
  }
  for (const requiredMethod of ['showKeyboard', 'hideKeyboard', 'promptTextInput']) {
    assert.ok(jsMainMethods.has(requiredMethod), `bridge.mjs missing TV input method: ${requiredMethod}`);
  }

  const jsIptvMethods = extractSetLiterals(
    read('src/android/iptv-bridge.mjs'),
    /const\s+METHODS\s*=\s*new\s+Set\(\[([\s\S]*?)\]\)/,
    'iptv-bridge.mjs'
  );
  const javaIptvMethods = extractSetLiterals(
    read(java + 'IptvBridge.java'),
    /Set<String>\s+METHODS\s*=\s*new\s+HashSet<>\(Arrays\.asList\(([\s\S]*?)\)\)/,
    'IptvBridge.java'
  );
  for (const m of javaIptvMethods) {
    assert.ok(jsIptvMethods.has(m), `iptv-bridge.mjs missing Java IptvBridge method: ${m}`);
  }
  for (const m of jsIptvMethods) {
    assert.ok(javaIptvMethods.has(m), `IptvBridge.java missing JS iptv-bridge method: ${m}`);
  }
  const iptvPageSrc = read('src/android/IptvPage.jsx');
  for (const m of iptvPageSrc.matchAll(/iptvCall\(\s*['"]([A-Za-z0-9_]+)['"]/g)) {
    assert.ok(jsIptvMethods.has(m[1]), `IptvPage.jsx calls unregistered IPTV bridge method: ${m[1]}`);
  }

  const scripts = JSON.parse(read('package.json')).scripts;
  assert.ok(scripts['build:android'] && scripts['build:android:ui']);

  // Issue #36 guard: all three video players must use pure-black PlayerTheme (never inheriting
  // light-mode #F5F5F7 windowBackground) and carry API < 30 SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
  // + LAYOUT_HIDE_NAVIGATION + LAYOUT_STABLE via PlayerFullscreen across lifecycle & focus changes.
  for (const styleFile of [
    'android/app/src/main/res/values/styles.xml',
    'android/app/src/main/res/values-night/styles.xml',
    'android/app/src/main/res/values-v28/styles.xml',
  ]) {
    const styleXml = read(styleFile);
    assert.match(styleXml, /<style\s+name="PlayerTheme"/, `${styleFile} missing PlayerTheme`);
    assert.match(styleXml, /PlayerTheme[\s\S]*?windowBackground">#000000</, `${styleFile} PlayerTheme must use #000000 windowBackground`);
    assert.match(styleXml, /PlayerTheme[\s\S]*?statusBarColor">#00000000</, `${styleFile} PlayerTheme must use transparent statusBarColor`);
  }
  assert.match(read('android/app/src/main/res/values-v28/styles.xml'), /windowLayoutInDisplayCutoutMode">shortEdges</);
  assert.match(manifest, /PlayerActivity[^>]*android:theme="@style\/PlayerTheme"/);
  assert.match(manifest, /IptvPlayerActivity[^>]*android:theme="@style\/PlayerTheme"/);
  assert.match(manifest, /android\.notch_support/);
  assert.match(read('android/app/src/phone/AndroidManifest.xml'), /TvBoxPlayerActivity[^>]*android:theme="@style\/PlayerTheme"/);
  const fullscreenJava = read(java + 'PlayerFullscreen.java');
  for (const flag of [
    'SYSTEM_UI_FLAG_LAYOUT_STABLE',
    'SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN',
    'SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION',
    'SYSTEM_UI_FLAG_FULLSCREEN',
    'SYSTEM_UI_FLAG_HIDE_NAVIGATION',
    'SYSTEM_UI_FLAG_IMMERSIVE_STICKY',
  ]) {
    assert.ok(fullscreenJava.includes(flag), `PlayerFullscreen.java missing ${flag}`);
  }
  for (const playerFile of [
    java + 'PlayerActivity.java',
    java + 'IptvPlayerActivity.java',
    'android/app/src/tvbox/java/io/github/jackotom/hongguo/android/TvBoxPlayerActivity.java',
  ]) {
    const playerSrc = read(playerFile);
    assert.ok(playerSrc.includes('PlayerFullscreen.prepareWindow(this)'), `${playerFile} missing PlayerFullscreen.prepareWindow`);
    assert.ok(playerSrc.includes('PlayerFullscreen.applyImmersive(this)'), `${playerFile} missing PlayerFullscreen.applyImmersive`);
    assert.ok(playerSrc.includes('onWindowFocusChanged(boolean hasFocus)'), `${playerFile} missing onWindowFocusChanged immersive restore`);
  }

  console.log('ANDROID_PROJECT_OK phone+tv native_bridge independent_source iptv_bridge_parity player_fullscreen_cutout');
} catch (error) {
  console.error('ANDROID_PROJECT_INVALID ' + error.message);
  process.exit(1);
}
