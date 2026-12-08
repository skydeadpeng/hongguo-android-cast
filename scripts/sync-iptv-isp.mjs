#!/usr/bin/env node
// Syncs curated Chinese provincial ISP HTTP/HLS IPTV upstream lists into iptv/isp/*.m3u,
// iptv/isp-registry.json, and iptv/sync-report.md.
//
// Designed to run both locally and inside GitHub Actions (overseas runner):
// - Never probes Chinese ISP intranet media URLs from the runner (probing happens on-device
//   inside the user's home ISP network via IptvAutoEngine).
// - Strictly sanitizes protocols (http/https only), drops LAN/loopback/multicast/udpxy-template
//   IPs, drops EPG/image URLs and repeated placeholder spam URLs, deduplicates per province+ISP.
// - Preserves previous on-disk snapshot if all upstreams for a key fail temporarily.
// - Produces deterministic SHA-256 outputs so unchanged sync runs yield zero git diff.

import crypto from 'node:crypto';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const ROOT_DIR = path.resolve(__dirname, '..');
const IPTV_DIR = path.join(ROOT_DIR, 'iptv');
const UPSTREAMS_PATH = path.join(IPTV_DIR, 'upstreams.json');
const ISP_DIR = path.join(IPTV_DIR, 'isp');
const REGISTRY_PATH = path.join(IPTV_DIR, 'isp-registry.json');
const REPORT_PATH = path.join(IPTV_DIR, 'sync-report.md');

const ISP_ORDER = ['telecom', 'unicom', 'mobile', 'broadcast'];
const ISP_LABELS = {
  telecom: '电信',
  unicom: '联通',
  mobile: '移动',
  broadcast: '广电',
};

const NON_STREAM_EXTENSIONS = [
  '.xml', '.xml.gz', '.gz', '.zip', '.rar', '.7z',
  '.png', '.jpg', '.jpeg', '.gif', '.webp', '.svg', '.ico', '.bmp',
  '.json', '.md', '.html', '.htm', '.css', '.js', '.pdf', '.apk', '.exe',
];
const PLACEHOLDER_REPEAT_LIMIT = 6;
const MIN_CHANNELS_TO_PUBLISH = 3;
const MAX_ENTRIES_PER_PLAYLIST = 1500;
const FETCH_CONCURRENCY = 5;
const FETCH_TIMEOUT_MS = 20_000;

function parseArgs(argv) {
  const opts = { dryRun: false, province: '', force: false };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--dry-run') opts.dryRun = true;
    else if (arg === '--force') opts.force = true;
    else if (arg === '--province' && argv[i + 1]) opts.province = argv[++i].trim();
  }
  return opts;
}

function resolveGithubToken() {
  const envToken = (process.env.GITHUB_TOKEN || process.env.GH_TOKEN || '').trim();
  if (envToken) return envToken;
  try {
    const out = execFileSync('gh', ['auth', 'token'], {
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
      timeout: 3000,
    }).trim();
    if (out) return out;
  } catch {
    // No gh CLI or not logged in; unauthenticated requests will be used.
  }
  return '';
}

function encodeGithubPath(relPath) {
  return relPath.split('/').map(seg => encodeURIComponent(seg)).join('/');
}

async function fetchWithTimeout(url, headers = {}, timeoutMs = FETCH_TIMEOUT_MS) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      method: 'GET',
      headers,
      redirect: 'follow',
      signal: controller.signal,
    });
    if (!res.ok) {
      throw new Error(`HTTP ${res.status}`);
    }
    const buf = Buffer.from(await res.arrayBuffer());
    return decodeBestText(buf);
  } finally {
    clearTimeout(timer);
  }
}

function decodeBestText(buf) {
  // Check UTF-8 validity via fatal TextDecoder; fall back to GB18030 if upstream uses GBK/GB2312.
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(buf);
  } catch {
    try {
      return new TextDecoder('gb18030').decode(buf);
    } catch {
      return buf.toString('utf8');
    }
  }
}

async function fetchUpstream(spec, ghToken) {
  const errors = [];
  if (spec.repo && spec.path) {
    const branch = spec.branch || 'main';
    const encPath = encodeGithubPath(spec.path);
    const apiUrl = `https://api.github.com/repos/${spec.repo}/contents/${encPath}?ref=${encodeURIComponent(branch)}`;
    const apiHeaders = {
      'Accept': 'application/vnd.github.raw+json',
      'User-Agent': 'hongguo-iptv-isp-sync/1.0',
      'X-GitHub-Api-Version': '2022-11-28',
    };
    if (ghToken) apiHeaders['Authorization'] = `Bearer ${ghToken}`;
    try {
      const text = await fetchWithTimeout(apiUrl, apiHeaders);
      if (text && text.trim().length > 0) return { ok: true, text, via: 'github-api' };
      errors.push('github-api: empty body');
    } catch (err) {
      errors.push(`github-api: ${err.message || err}`);
    }

    const rawUrl = `https://raw.githubusercontent.com/${spec.repo}/${encodeURIComponent(branch)}/${encPath}`;
    try {
      const text = await fetchWithTimeout(rawUrl, { 'User-Agent': 'hongguo-iptv-isp-sync/1.0' });
      if (text && text.trim().length > 0) return { ok: true, text, via: 'raw-github' };
      errors.push('raw-github: empty body');
    } catch (err) {
      errors.push(`raw-github: ${err.message || err}`);
    }

    const jsdUrl = `https://cdn.jsdelivr.net/gh/${spec.repo}@${encodeURIComponent(branch)}/${encPath}`;
    try {
      const text = await fetchWithTimeout(jsdUrl, { 'User-Agent': 'hongguo-iptv-isp-sync/1.0' });
      if (text && text.trim().length > 0) return { ok: true, text, via: 'jsdelivr' };
      errors.push('jsdelivr: empty body');
    } catch (err) {
      errors.push(`jsdelivr: ${err.message || err}`);
    }
    return { ok: false, error: errors.join('; ') };
  }

  if (spec.url) {
    try {
      const text = await fetchWithTimeout(spec.url, { 'User-Agent': 'hongguo-iptv-isp-sync/1.0' });
      if (text && text.trim().length > 0) return { ok: true, text, via: 'direct' };
      return { ok: false, error: 'direct: empty body' };
    } catch (err) {
      return { ok: false, error: `direct: ${err.message || err}` };
    }
  }

  return { ok: false, error: 'invalid upstream spec' };
}

function isIpv4(host) {
  const parts = host.split('.');
  if (parts.length !== 4) return false;
  for (const p of parts) {
    if (!/^\d{1,3}$/.test(p)) return false;
    const n = Number(p);
    if (n < 0 || n > 255) return false;
  }
  return true;
}

function isBlockedIpv4(host) {
  const [a, b] = host.split('.').map(Number);
  if (a === 0 || a === 10 || a === 127) return true;
  if (a === 169 && b === 254) return true;
  if (a === 172 && b >= 16 && b <= 31) return true;
  if (a === 192 && b === 168) return true;
  if (a === 100 && b >= 64 && b <= 127) return true; // CGNAT
  if (a === 198 && (b === 18 || b === 19)) return true; // Fake-IP / benchmark
  if (a >= 224) return true; // Multicast & reserved
  return false;
}

function isIpv6Host(hostname) {
  return hostname.startsWith('[') && hostname.endsWith(']');
}

function isBlockedIpv6(hostname) {
  const inner = hostname.slice(1, -1).toLowerCase();
  if (!inner || inner === '::' || inner === '::1') return true;
  if (inner.startsWith('fe80:') || inner.startsWith('fc') || inner.startsWith('fd') || inner.startsWith('ff')) {
    return true;
  }
  return false;
}

function sanitizeStreamUrl(rawUrl) {
  if (!rawUrl || typeof rawUrl !== 'string') return null;
  let cleaned = rawUrl.trim().replace(/^['"]+|['"]+$/g, '');
  if (!cleaned) return null;

  // Strip $remark suffix (e.g., http://.../1.m3u8$标清)
  const dollarIdx = cleaned.indexOf('$');
  if (dollarIdx > 0) cleaned = cleaned.slice(0, dollarIdx).trim();

  // Extract optional pipe headers (|User-Agent=...&Referer=...)
  let pipeUa = '';
  let pipeRef = '';
  const pipeIdx = cleaned.indexOf('|');
  if (pipeIdx > 0) {
    const tail = cleaned.slice(pipeIdx + 1);
    cleaned = cleaned.slice(0, pipeIdx).trim();
    for (const part of tail.split('&')) {
      const eq = part.indexOf('=');
      if (eq <= 0) continue;
      const k = part.slice(0, eq).trim().toLowerCase();
      const v = part.slice(eq + 1).trim();
      if (k === 'user-agent' && v) pipeUa = v;
      else if ((k === 'referer' || k === 'referrer') && v) pipeRef = v;
    }
  }

  // Strip trailing stray whitespace / control chars
  if (/[\s\u0000-\u001f]/.test(cleaned)) return null;
  if (!/^https?:\/\//i.test(cleaned)) return null;
  // Drop template placeholders like http://192.168.x.x/... or http://[ip]:[port]/...
  if (/\{|\}|<|>|\[ip\]|\[port\]/i.test(cleaned)) return null;

  let parsed;
  try {
    parsed = new URL(cleaned);
  } catch {
    return null;
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return null;

  const host = (parsed.hostname || '').toLowerCase();
  if (!host) return null;
  if (
    host === 'localhost' ||
    host.endsWith('.local') ||
    host.endsWith('.lan') ||
    host.endsWith('.internal') ||
    host === 'example.com' ||
    host.endsWith('.example.com')
  ) {
    return null;
  }

  let ipv6 = false;
  if (isIpv6Host(host)) {
    ipv6 = true;
    if (isBlockedIpv6(host)) return null;
  } else if (isIpv4(host)) {
    if (isBlockedIpv4(host)) return null;
  } else if (!host.includes('.')) {
    return null;
  }

  const lowerPath = (parsed.pathname || '').toLowerCase();
  for (const ext of NON_STREAM_EXTENSIONS) {
    if (lowerPath.endsWith(ext)) return null;
  }
  // Unconditionally drop multicast / udpxy forwarding URLs (both LAN & public IPs):
  // mobile/TV direct playback needs true HTTP/HLS unicast/OTT streams, not multicast relay.
  if (/\/(?:rtp|udp|igmp|udpxy|multicast)\//i.test(lowerPath)) {
    return null;
  }
  const pathAndQuery = `${parsed.pathname || ''}${parsed.search || ''}`;
  if (/(?:^|[^0-9.])2(?:2[4-9]|3\d)\.(?:25[0-5]|2[0-4]\d|1?\d?\d)\.(?:25[0-5]|2[0-4]\d|1?\d?\d)\.(?:25[0-5]|2[0-4]\d|1?\d?\d)(?:[:/?&#]|$)/.test(pathAndQuery)) {
    return null;
  }

  return {
    url: cleaned,
    ipv6,
    ua: pipeUa,
    referer: pipeRef,
  };
}

function sanitizeLogo(rawLogo) {
  if (!rawLogo) return '';
  const clean = rawLogo.trim();
  if (!clean.startsWith('https://')) return '';
  if (/[\s\r\n"']/.test(clean)) return '';
  return clean;
}

function cleanTextField(raw) {
  return String(raw || '')
    .replace(/[\r\n\t]+/g, ' ')
    .replace(/"/g, '')
    .trim();
}

function extractAttr(header, attr) {
  const re = new RegExp(`${attr}\\s*=\\s*"([^"]*)"`, 'i');
  const m = header.match(re);
  return m ? m[1].trim() : '';
}

function parsePlaylistText(rawText) {
  if (!rawText || typeof rawText !== 'string') return [];
  const text = rawText.replace(/^\uFEFF/, '');
  const lines = text.split(/\r?\n/);

  const entries = [];
  let isM3u = false;
  for (let i = 0; i < Math.min(lines.length, 30); i++) {
    const trimmed = lines[i].trim();
    if (trimmed.startsWith('#EXTM3U') || trimmed.startsWith('#EXTINF')) {
      isM3u = true;
      break;
    }
  }

  if (isM3u) {
    let pending = null;
    for (const rawLine of lines) {
      const line = rawLine.trim();
      if (!line) continue;
      if (line.startsWith('#EXTINF')) {
        const commaIdx = line.lastIndexOf(',');
        const header = commaIdx >= 0 ? line.slice(0, commaIdx) : line;
        const name = cleanTextField(commaIdx >= 0 ? line.slice(commaIdx + 1) : '');
        pending = {
          name: name || cleanTextField(extractAttr(header, 'tvg-name')),
          group: cleanTextField(extractAttr(header, 'group-title')),
          logo: sanitizeLogo(extractAttr(header, 'tvg-logo')),
          tvgId: cleanTextField(extractAttr(header, 'tvg-id')),
          ua: cleanTextField(extractAttr(header, 'http-user-agent')),
          referer: cleanTextField(extractAttr(header, 'http-referrer') || extractAttr(header, 'http-referer')),
        };
      } else if (line.startsWith('#EXTVLCOPT:')) {
        if (!pending) continue;
        const opt = line.slice('#EXTVLCOPT:'.length).trim();
        const eq = opt.indexOf('=');
        if (eq > 0) {
          const k = opt.slice(0, eq).trim().toLowerCase();
          const v = opt.slice(eq + 1).trim();
          if (k === 'http-user-agent' && v) pending.ua = v;
          else if ((k === 'http-referrer' || k === 'http-referer') && v) pending.referer = v;
        }
      } else if (line.startsWith('#')) {
        // Ignore other directives / comments.
      } else {
        const meta = pending || { name: '', group: '', logo: '', tvgId: '', ua: '', referer: '' };
        pending = null;
        const sanitized = sanitizeStreamUrl(line);
        if (!sanitized) continue;
        const name = meta.name || fallbackChannelName(sanitized.url);
        entries.push({
          name,
          group: meta.group || '默认分组',
          logo: meta.logo,
          tvgId: meta.tvgId,
          url: sanitized.url,
          ipv6: sanitized.ipv6,
          ua: meta.ua || sanitized.ua,
          referer: meta.referer || sanitized.referer,
        });
      }
    }
  } else {
    // TVBox / DIYP TXT format:
    // GroupName,#genre#
    // ChannelName,http://url1#http://url2
    let currentGroup = '默认分组';
    for (const rawLine of lines) {
      const line = rawLine.trim();
      if (!line || line.startsWith('#') || line.startsWith('//')) continue;
      if (line.includes('#genre#')) {
        const g = cleanTextField(line.split(',')[0]);
        if (g) currentGroup = g;
        continue;
      }
      const commaIdx = line.indexOf(',');
      if (commaIdx <= 0) continue;
      const name = cleanTextField(line.slice(0, commaIdx));
      const rhs = line.slice(commaIdx + 1).trim();
      if (!name || !rhs) continue;
      // Split multi-line entries separated by #http
      const parts = rhs.split(/#(?=https?:\/\/)/i);
      for (const part of parts) {
        const sanitized = sanitizeStreamUrl(part);
        if (!sanitized) continue;
        entries.push({
          name,
          group: currentGroup,
          logo: '',
          tvgId: '',
          url: sanitized.url,
          ipv6: sanitized.ipv6,
          ua: sanitized.ua,
          referer: sanitized.referer,
        });
      }
    }
  }

  // Drop placeholder spam URLs within a single file (>= 6 distinct channels pointing to exact same URL).
  const urlChannels = new Map();
  for (const e of entries) {
    let set = urlChannels.get(e.url);
    if (!set) {
      set = new Set();
      urlChannels.set(e.url, set);
    }
    set.add(e.name.toLowerCase());
  }
  const spamUrls = new Set();
  for (const [u, names] of urlChannels.entries()) {
    if (names.size >= PLACEHOLDER_REPEAT_LIMIT) spamUrls.add(u);
  }
  if (spamUrls.size === 0) return entries;
  return entries.filter(e => !spamUrls.has(e.url));
}

function fallbackChannelName(url) {
  try {
    const u = new URL(url);
    const segs = u.pathname.split('/').filter(Boolean);
    return segs.length ? segs[segs.length - 1].replace(/\.[a-z0-9]+$/i, '') : u.hostname;
  } catch {
    return '直播频道';
  }
}

function inferGroupForDefault(group, channelName, provinceName = '') {
  const g = (group || '').trim();
  if (g && g !== '默认分组' && g !== '未分组' && g !== '全部' && g !== '默认') return g;
  const n = (channelName || '').trim();
  const upper = n.toUpperCase();
  if (upper.includes('4K') || upper.includes('8K')) return '4K超高清';
  if (upper.startsWith('CCTV') || upper.startsWith('CGTN') || upper.startsWith('CETV')
      || n.startsWith('中央') || n.startsWith('央视') || n.startsWith('中国教育') || upper.startsWith('CHC')) {
    return '央视频道';
  }
  if (n.includes('卫视')) return '卫视频道';
  if (n.includes('少儿') || n.includes('卡通') || n.includes('动漫') || n.includes('动画')) return '少儿动画';
  if (provinceName && n.includes(provinceName)) return `${provinceName}频道`;
  return g || '默认分组';
}

function mergeEntries(entryLists, provinceName = '') {
  // Deduplicate by exact URL, keeping richest metadata; order IPv4 entries before IPv6 entries
  // while preserving relative channel order within each family.
  const byUrl = new Map();
  for (const list of entryLists) {
    for (const e of list) {
      const cleanedName = (e.name || '').replace(/\s+[0-9]{1,2}(?:\.[0-9]+)?m(?:1080p?|720p?|576p?|4k)?$/i, '').trim() || e.name;
      const inferredGroup = inferGroupForDefault(e.group, cleanedName, provinceName);
      const existing = byUrl.get(e.url);
      if (!existing) {
        byUrl.set(e.url, { ...e, name: cleanedName, group: inferredGroup });
      } else {
        if (!existing.logo && e.logo) existing.logo = e.logo;
        if (!existing.tvgId && e.tvgId) existing.tvgId = e.tvgId;
        if ((existing.group === '默认分组' || !existing.group) && inferredGroup && inferredGroup !== '默认分组') {
          existing.group = inferredGroup;
        }
        if (!existing.ua && e.ua) existing.ua = e.ua;
        if (!existing.referer && e.referer) existing.referer = e.referer;
      }
    }
  }

  const ipv4 = [];
  const ipv6 = [];
  for (const item of byUrl.values()) {
    if (item.ipv6) ipv6.push(item);
    else ipv4.push(item);
  }
  const combined = ipv4.concat(ipv6);
  if (combined.length > MAX_ENTRIES_PER_PLAYLIST) {
    return combined.slice(0, MAX_ENTRIES_PER_PLAYLIST);
  }
  return combined;
}

function renderM3u(entries) {
  const out = ['#EXTM3U'];
  for (const e of entries) {
    const attrs = [];
    if (e.tvgId) attrs.push(`tvg-id="${e.tvgId}"`);
    if (e.logo) attrs.push(`tvg-logo="${e.logo}"`);
    if (e.group) attrs.push(`group-title="${e.group}"`);
    const attrStr = attrs.length ? ' ' + attrs.join(' ') : '';
    out.push(`#EXTINF:-1${attrStr},${e.name}`);
    if (e.ua) out.push(`#EXTVLCOPT:http-user-agent=${e.ua}`);
    if (e.referer) out.push(`#EXTVLCOPT:http-referrer=${e.referer}`);
    out.push(e.url);
  }
  return out.join('\n') + '\n';
}

function sha256(text) {
  return crypto.createHash('sha256').update(text, 'utf8').digest('hex');
}

function countDistinctChannels(entries) {
  const set = new Set();
  for (const e of entries) set.add(e.name.trim().toLowerCase());
  return set.size;
}

async function mapWithConcurrency(items, limit, worker) {
  const results = new Array(items.length);
  let cursor = 0;
  async function run() {
    while (cursor < items.length) {
      const idx = cursor++;
      results[idx] = await worker(items[idx], idx);
    }
  }
  const pool = [];
  for (let i = 0; i < Math.min(limit, items.length); i++) pool.push(run());
  await Promise.all(pool);
  return results;
}

function loadExistingRegistry() {
  try {
    if (!fs.existsSync(REGISTRY_PATH)) return null;
    return JSON.parse(fs.readFileSync(REGISTRY_PATH, 'utf8'));
  } catch {
    return null;
  }
}

function findPrevEntry(prevRegistry, provinceName, ispKey) {
  if (!prevRegistry || !Array.isArray(prevRegistry.provinces)) return null;
  const prov = prevRegistry.provinces.find(p => p.name === provinceName);
  if (!prov || !prov.isps || !Array.isArray(prov.isps[ispKey])) return null;
  return prov.isps[ispKey][0] || null;
}

function buildReportMarkdown(registry, fetchStats) {
  const lines = [
    '# 全国省运营商 IPTV 直播源自动同步报告',
    '',
    `- 仓库：` + '`' + `${registry.repo}@${registry.branch}` + '`',
    `- 最近内容变更时间：${registry.updatedAt}`,
    `- 覆盖省份：**${registry.stats.provinceCount}** 省 · **${registry.stats.playlistCount}** 份省运营商播放列表 · **${registry.stats.totalStreams}** 条直连 HTTP/HLS 线路（IPv4: ${registry.stats.ipv4Streams} / IPv6: ${registry.stats.ipv6Streams}）`,
    '- 说明：仅收录公开 GitHub 仓库中手机/电视可直接播放的 `http://` / `https://` 纯单播/OTT 源，已无条件剔除所有组播协议（`rtp://` / `udp://` / `igmp://`）、`rtsp://`、公网/局域网 `udpxy` 组播转发（`/rtp/` / `/udp/` / `224-239.x.x.x`）及失效占位地址；具体能否在当前宽带下秒开由手机/电视端「智能测速精选」实时判定。',
    '',
    '| 省份 | 运营商 | 频道数 | 线路数 (IPv4 / IPv6) | 上游来源 | 文件 |',
    '|---|---|---:|---:|---|---|',
  ];

  for (const prov of registry.provinces) {
    for (const isp of ISP_ORDER) {
      const list = prov.isps[isp];
      if (!Array.isArray(list) || list.length === 0) continue;
      for (const item of list) {
        const upstreamsText = (item.upstreams || []).join(', ');
        lines.push(
          `| ${prov.name} | ${ISP_LABELS[isp] || isp} | ${item.channelCount} | ${item.streamCount} (${item.ipv4Count} / ${item.ipv6Count}) | ${upstreamsText} | [${item.file}](${item.file.replace(/^iptv\//, '')}) |`
        );
      }
    }
  }

  if (fetchStats.failed.length > 0) {
    lines.push('', '## 上游拉取异常记录（保留旧快照或跳过）', '');
    for (const f of fetchStats.failed) {
      lines.push(`- ${f.province} / ${ISP_LABELS[f.isp] || f.isp} · \`${f.id}\`: ${f.error}`);
    }
  }
  lines.push('');
  return lines.join('\n');
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  const config = JSON.parse(fs.readFileSync(UPSTREAMS_PATH, 'utf8'));
  const prevRegistry = loadExistingRegistry();
  const ghToken = resolveGithubToken();
  const nowIso = new Date().toISOString();

  const repo = config.repo || 'skydeadpeng/hongguo-android-cast';
  const branch = config.branch || 'main';
  const rawBase = `https://raw.githubusercontent.com/${repo}/${branch}`;

  const targetProvinces = opts.province
    ? config.provinces.filter(p => p.name === opts.province || p.code === opts.province)
    : config.provinces;

  if (targetProvinces.length === 0) {
    console.error(`No province matched: ${opts.province}`);
    process.exit(1);
  }

  // Flatten all unique upstream fetch tasks so shared files are fetched at most once.
  const taskMap = new Map();
  for (const prov of targetProvinces) {
    for (const isp of ISP_ORDER) {
      const specs = prov.isps?.[isp] || [];
      for (const spec of specs) {
        const id = spec.repo ? `${spec.repo}@${spec.branch || 'main'}:${spec.path}` : spec.url;
        if (!taskMap.has(id)) {
          taskMap.set(id, { id, spec, province: prov.name, isp });
        }
      }
    }
  }

  const tasks = Array.from(taskMap.values());
  console.log(`[sync-iptv-isp] Fetching ${tasks.length} upstream files (token=${ghToken ? 'yes' : 'no'}, concurrency=${FETCH_CONCURRENCY})...`);

  const fetchResults = new Map();
  const failed = [];
  let okCount = 0;

  await mapWithConcurrency(tasks, FETCH_CONCURRENCY, async task => {
    const res = await fetchUpstream(task.spec, ghToken);
    fetchResults.set(task.id, res);
    if (res.ok) {
      okCount++;
    } else {
      failed.push({ province: task.province, isp: task.isp, id: task.id, error: res.error });
      console.warn(`  [WARN] ${task.province}/${task.isp} ${task.id} -> ${res.error}`);
    }
  });

  console.log(`[sync-iptv-isp] Fetched ${okCount}/${tasks.length} upstreams successfully (${failed.length} failed).`);

  if (!opts.dryRun) {
    fs.mkdirSync(ISP_DIR, { recursive: true });
  }

  let anyContentChanged = opts.force || !prevRegistry;
  let playlistCount = 0;
  let totalStreams = 0;
  let ipv4Streams = 0;
  let ipv6Streams = 0;
  const outProvinces = [];
  const writtenFiles = new Set();

  for (const prov of config.provinces) {
    const isSelected = !opts.province || prov.name === opts.province || prov.code === opts.province;
    const provIsps = {};

    for (const isp of ISP_ORDER) {
      const specs = prov.isps?.[isp] || [];
      if (specs.length === 0) continue;

      const relFile = `iptv/isp/${prov.code}-${isp}.m3u`;
      const absFile = path.join(ROOT_DIR, relFile);
      const prevEntry = findPrevEntry(prevRegistry, prov.name, isp);

      if (!isSelected) {
        if (prevEntry && fs.existsSync(absFile)) {
          provIsps[isp] = [prevEntry];
          writtenFiles.add(path.basename(relFile));
          playlistCount++;
          totalStreams += prevEntry.streamCount || 0;
          ipv4Streams += prevEntry.ipv4Count || 0;
          ipv6Streams += prevEntry.ipv6Count || 0;
        }
        continue;
      }

      const parsedLists = [];
      const activeLabels = [];
      for (const spec of specs) {
        const id = spec.repo ? `${spec.repo}@${spec.branch || 'main'}:${spec.path}` : spec.url;
        const res = fetchResults.get(id);
        if (!res || !res.ok) continue;
        const parsed = parsePlaylistText(res.text);
        if (parsed.length > 0) {
          parsedLists.push(parsed);
          activeLabels.push(spec.label || spec.repo || 'upstream');
        }
      }

      const merged = mergeEntries(parsedLists);
      const channelCount = countDistinctChannels(merged);

      if (channelCount < MIN_CHANNELS_TO_PUBLISH) {
        if (prevEntry && fs.existsSync(absFile)) {
          console.warn(`  [KEEP] ${prov.name}/${isp}: fresh yielded ${channelCount} channels, preserving previous snapshot (${prevEntry.channelCount} ch).`);
          provIsps[isp] = [prevEntry];
          writtenFiles.add(path.basename(relFile));
          playlistCount++;
          totalStreams += prevEntry.streamCount || 0;
          ipv4Streams += prevEntry.ipv4Count || 0;
          ipv6Streams += prevEntry.ipv6Count || 0;
        } else {
          console.warn(`  [SKIP] ${prov.name}/${isp}: only ${channelCount} valid HTTP/HLS channels found.`);
        }
        continue;
      }

      const m3uText = renderM3u(merged);
      const digest = sha256(m3uText);
      const ipv4Count = merged.filter(e => !e.ipv6).length;
      const ipv6Count = merged.length - ipv4Count;

      const unchanged = prevEntry && prevEntry.sha256 === digest && fs.existsSync(absFile);
      if (!unchanged) {
        anyContentChanged = true;
        if (!opts.dryRun) {
          fs.writeFileSync(absFile, m3uText, 'utf8');
        }
      }

      const entry = {
        name: `${prov.name}${ISP_LABELS[isp] || isp}单播`,
        file: relFile,
        url: `${rawBase}/${relFile}`,
        channelCount,
        streamCount: merged.length,
        ipv4Count,
        ipv6Count,
        sha256: digest,
        updatedAt: unchanged ? prevEntry.updatedAt : nowIso,
        upstreams: activeLabels,
      };
      provIsps[isp] = [entry];
      writtenFiles.add(path.basename(relFile));
      playlistCount++;
      totalStreams += merged.length;
      ipv4Streams += ipv4Count;
      ipv6Streams += ipv6Count;
    }

    if (Object.keys(provIsps).length > 0) {
      outProvinces.push({
        code: prov.code,
        name: prov.name,
        aliases: prov.aliases || [prov.code],
        isps: provIsps,
      });
    }
  }

  // Clean up orphaned .m3u files when running a full sync (not --province).
  if (!opts.dryRun && !opts.province && fs.existsSync(ISP_DIR)) {
    for (const fname of fs.readdirSync(ISP_DIR)) {
      if (fname.endsWith('.m3u') && !writtenFiles.has(fname)) {
        fs.unlinkSync(path.join(ISP_DIR, fname));
        anyContentChanged = true;
      }
    }
  }

  const registry = {
    schemaVersion: 1,
    repo,
    branch,
    updatedAt: anyContentChanged ? nowIso : (prevRegistry?.updatedAt || nowIso),
    stats: {
      provinceCount: outProvinces.length,
      playlistCount,
      totalStreams,
      ipv4Streams,
      ipv6Streams,
    },
    provinces: outProvinces,
  };

  if (!opts.dryRun && anyContentChanged) {
    fs.writeFileSync(REGISTRY_PATH, JSON.stringify(registry, null, 2) + '\n', 'utf8');
    fs.writeFileSync(REPORT_PATH, buildReportMarkdown(registry, { failed }), 'utf8');
  }

  console.log(
    `[sync-iptv-isp] Done: ${outProvinces.length} provinces, ${playlistCount} playlists, ` +
    `${totalStreams} streams (IPv4=${ipv4Streams}, IPv6=${ipv6Streams}), changed=${anyContentChanged}${opts.dryRun ? ' (dry-run)' : ''}.`
  );
}

main().catch(err => {
  console.error('[sync-iptv-isp] Fatal error:', err);
  process.exit(1);
});
