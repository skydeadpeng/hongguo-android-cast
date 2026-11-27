#!/usr/bin/env node
// The loopback playback proxy must keep the exact per-request semantics the retired
// Media3 data source had: session-gated, same-host referer, key token, bounded bodies.
import { readFileSync } from 'node:fs';

const file = 'android/app/src/main/java/io/github/jackotom/hongguo/android/SourceMediaProxy.java';
let src;
try { src = readFileSync(file, 'utf8'); }
catch { console.error('SourceMediaProxy.java 不存在'); process.exit(1); }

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
if (missing.length) {
  console.error('SourceMediaProxy 缺少: ' + missing.map(([name]) => name).join(', '));
  process.exit(1);
}
console.log('check-android-source-proxy: OK');
