const siteBaseUrl = "https://huangguoai.com";
const userAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_7 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.6 Mobile/15E148 Safari/604.1";
const channel = "huangguoai.com";
const searchPageSize = 20;
// baseMirrors 首位是官方 API 的 CF Worker 反代（/api/* 同路径透传）：直连 huangguoai.com
// 在国内经常超时耗尽单次调用预算，优先走反代，失败后再回落主站与镜像域。
const baseMirrors = ["https://huoguo.skydeadpeng.online", "https://huangguoai.com", "https://thu.lbvrhyir.cc", "https://pku.xxbgwypx.cc", "https://ttvoij.ediayikma.cc", "https://thu.ediayikma.cc", "https://pku.ediayikma.cc", "https://fdu.ediayikma.cc", "https://thu.agdkczeyx.cc"];
const mirrorDomains = ["lbvrhyir.cc", "xxbgwypx.cc", "ediayikma.cc", "agdkczeyx.cc"];
const categoryCacheKey = "categories";
const categoryCacheTtlMs = 10 * 60 * 1000;
const rankingBoards = {
  "huangguo-hot": { name: "热播榜", path: "hot" },
  "huangguo-recommend": { name: "推荐榜", path: "recommend" },
  "huangguo-potential": { name: "潜力榜", path: "potential" },
};

const sourceIdPattern = /^[a-zA-Z0-9_-]{1,100}$/;
const titleFragmentPattern = /(?:\b(?:class|type|title|aria-label)\s*=|(?:data|ata)-search-input|hg-search(?:__|-))/i;
const episodeNumberPattern = /(?:第\s*0*(\d+)\s*(?:集|话|期)|(?:更新至|共|全)\s*0*(\d+)\s*(?:集|话|期)|(?:episode|ep)\s*#?\s*0*(\d+))/i;

function isRecord(value) {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

function byteLength(text) {
  return host.utf8Encode(text).length;
}

function firstNonEmpty(...values) {
  for (const value of values) {
    if (typeof value === "string" && value.trim() !== "") {
      return value.trim();
    }
  }
  return "";
}

function mapString(row, ...keys) {
  if (!isRecord(row)) {
    return "";
  }
  for (const key of keys) {
    const value = row[key];
    if (typeof value === "string") {
      const trimmed = value.trim();
      if (trimmed !== "") {
        return trimmed;
      }
    } else if (typeof value === "boolean" || typeof value === "number") {
      return String(value);
    }
  }
  return "";
}

function mapStringSlice(row, ...keys) {
  const found = [];
  const add = (text) => {
    text = String(text).trim();
    if (text !== "" && !found.includes(text)) {
      found.push(text);
    }
  };
  if (!isRecord(row)) {
    return found;
  }
  for (const key of keys) {
    const value = row[key];
    if (typeof value === "string") {
      for (const part of value.split(/[,\/，、]/)) {
        add(part);
      }
    } else if (Array.isArray(value)) {
      for (const item of value) {
        if (isRecord(item)) {
          const name = mapString(item, "name", "title", "label", "tag");
          if (name !== "") {
            add(name);
          }
          continue;
        }
        add(item === null ? "<nil>" : typeof item === "object" ? JSON.stringify(item) : item);
      }
    }
  }
  return found;
}

function atoi(text) {
  return /^[+-]?\d+$/.test(text) ? parseInt(text, 10) : NaN;
}

function goJson(value) {
  return JSON.stringify(value).replace(/[<>&\u2028\u2029]/g, (character) => "\\u" + character.charCodeAt(0).toString(16).padStart(4, "0"));
}

function htmlUnescape(text) {
  const named = { amp: "&", lt: "<", gt: ">", quot: '"', apos: "'", nbsp: "\u00a0" };
  return text.replace(/&(#[xX][0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);/g, (entity, body) => {
    if (body[0] === "#") {
      const code = body[1] === "x" || body[1] === "X" ? parseInt(body.slice(2), 16) : parseInt(body.slice(1), 10);
      return code > 0 && code <= 0x10ffff ? String.fromCodePoint(code) : entity;
    }
    return Object.prototype.hasOwnProperty.call(named, body) ? named[body] : entity;
  });
}

function normalizeViews(text) {
  text = text.trim();
  if (text === "") {
    return "";
  }
  if (text.includes("次播放")) {
    return text;
  }
  if (/[w万]/.test(text.toLowerCase())) {
    return text + "次播放";
  }
  if (!/^[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?$/.test(text)) {
    return text;
  }
  const number = Number(text);
  return number <= 0 ? "" : String(number) + "次播放";
}

function pad2(value) {
  return value < 10 ? "0" + value : String(value);
}

function normalizeDate(text) {
  const matches = String(text).trim().match(/\d{4}-\d{1,2}-\d{1,2}/g) || [];
  for (const match of matches) {
    const [year, month, day] = match.split("-").map((part) => parseInt(part, 10));
    if (year >= 2000 && year <= 2100 && month >= 1 && month <= 12 && day >= 1 && day <= 31) {
      return year + "-" + pad2(month) + "-" + pad2(day);
    }
  }
  return "";
}

function validDate(date) {
  const [year, month, day] = date.split("-").map((part) => parseInt(part, 10));
  const parsed = new Date(Date.UTC(year, month - 1, day));
  return parsed.getUTCFullYear() === year && parsed.getUTCMonth() === month - 1 && parsed.getUTCDate() === day;
}

function releaseDate(value) {
  value = String(value || "").trim();
  if (/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})$/.test(value)) {
    const stamp = Date.parse(value.replace(/(\.\d{3})\d+/, "$1"));
    if (!isNaN(stamp)) {
      const date = new Date(stamp + 8 * 3600 * 1000);
      value = date.getUTCFullYear() + "-" + pad2(date.getUTCMonth() + 1) + "-" + pad2(date.getUTCDate());
    }
  }
  const date = normalizeDate(value);
  return date !== "" && validDate(date) ? date : "";
}

function parseAddress(raw) {
  try {
    return host.parseUrl(raw);
  } catch (error) {
    return null;
  }
}

function resolveUrl(base, ref) {
  ref = htmlUnescape(String(ref || "")).trim();
  if (ref === "") {
    return "";
  }
  ref = ref.replace(/\\\//g, "/");
  if (ref.startsWith("//")) {
    return "https:" + ref;
  }
  const parsed = parseAddress(ref);
  if (!parsed) {
    return ref;
  }
  let resolved = parsed.href;
  if (parsed.scheme === "") {
    try {
      resolved = host.resolveUrl(base, ref);
    } catch (error) {
      return ref;
    }
  }
  return resolved.replace(/^http:/, "https:");
}

function goUnquote(text) {
  if (text.includes("\n")) {
    return null;
  }
  const simple = { a: 7, b: 8, f: 12, n: 10, r: 13, t: 9, v: 11, "\\": 92, '"': 34 };
  const bytes = [];
  const pushText = (value) => {
    for (const byte of host.utf8Encode(value)) {
      bytes.push(byte);
    }
  };
  for (let index = 0; index < text.length; index++) {
    const character = text[index];
    if (character === '"') {
      return null;
    }
    if (character !== "\\") {
      pushText(character);
      continue;
    }
    const escape = text[++index];
    if (escape === undefined) {
      return null;
    }
    if (Object.prototype.hasOwnProperty.call(simple, escape)) {
      bytes.push(simple[escape]);
    } else if (escape === "x") {
      const hex = text.slice(index + 1, index + 3);
      if (!/^[0-9a-fA-F]{2}$/.test(hex)) {
        return null;
      }
      bytes.push(parseInt(hex, 16));
      index += 2;
    } else if (escape === "u" || escape === "U") {
      const size = escape === "u" ? 4 : 8;
      const hex = text.slice(index + 1, index + 1 + size);
      const code = /^[0-9a-fA-F]+$/.test(hex) && hex.length === size ? parseInt(hex, 16) : -1;
      if (code < 0 || code > 0x10ffff || (code >= 0xd800 && code <= 0xdfff)) {
        return null;
      }
      pushText(String.fromCodePoint(code));
      index += size;
    } else if (escape >= "0" && escape <= "7") {
      const octal = text.slice(index, index + 3);
      if (!/^[0-7]{3}$/.test(octal) || parseInt(octal, 8) > 255) {
        return null;
      }
      bytes.push(parseInt(octal, 8));
      index += 2;
    } else {
      return null;
    }
  }
  return host.utf8Decode(bytes);
}

function normalizeMediaUrl(pageUrl, raw) {
  raw = htmlUnescape(String(raw || "")).trim().replace(/^[ \t\r\n"']+|[ \t\r\n"']+$/g, "");
  if (raw === "") {
    return "";
  }
  const unquoted = goUnquote(raw.replace(/"/g, '\\"'));
  if (unquoted !== null) {
    raw = unquoted;
  }
  raw = raw.replace(/\\\//g, "/");
  const resolved = resolveUrl(pageUrl, raw);
  const lower = resolved.toLowerCase();
  return lower.includes(".m3u8") || lower.includes(".mp4") ? resolved : "";
}

function queryEscape(text) {
  return encodeURIComponent(text)
    .replace(/[!'()*]/g, (character) => "%" + character.charCodeAt(0).toString(16).toUpperCase())
    .replace(/%20/g, "+");
}

function encodeQuery(params) {
  return Object.keys(params)
    .sort()
    .map((key) => queryEscape(key) + "=" + queryEscape(String(params[key])))
    .join("&");
}

function episodeIndex(text, fallback) {
  const match = text.match(episodeNumberPattern);
  if (match) {
    for (const group of match.slice(1)) {
      if (group !== undefined && group !== "") {
        const number = parseInt(group, 10);
        if (number > 0) {
          return number;
        }
      }
    }
  }
  return fallback;
}

function chapterEpisode(chapter, fallback) {
  const current = chapter.currentEpisode;
  if (Number.isInteger(current) && current > 0) {
    return current;
  }
  if (typeof current === "string") {
    return episodeIndex(current, fallback);
  }
  return episodeIndex(chapter.title || "", fallback);
}

function cleanId(text) {
  text = htmlUnescape(text).trim().replace(/^[ /\t\r\n"']+|[ /\t\r\n"']+$/g, "");
  const cut = text.search(/[?#]/);
  return cut < 0 ? text : text.slice(0, cut);
}

function detailIdFrom(text) {
  const parsed = parseAddress(htmlUnescape(text));
  const parts = (parsed ? parsed.path : text).replace(/^\/+|\/+$/g, "").split("/");
  for (let index = 0; index + 1 < parts.length; index++) {
    if (parts[index] === "detail") {
      return cleanId(parts[index + 1]);
    }
  }
  return "";
}

function titleNeedsRepair(title, sourceId) {
  title = title.trim();
  return title === "" || title === sourceId || title === "短剧" || title === "搜索" || titleFragmentPattern.test(title) || (title.includes("搜索记录") && title.includes("暂无搜索记录"));
}

function mapEpisodes(row) {
  for (const key of ["episode_count", "episodeCount", "total_episodes", "totalEpisodes", "totalEpisode", "total_episode", "episodes", "total"]) {
    const count = atoi(mapString(row, key));
    if (count > 0) {
      return String(count);
    }
  }
  return "";
}

function dramaFromMap(row, pageUrl, category) {
  let sourceId = firstNonEmpty(mapString(row, "id"), mapString(row, "videoId"), mapString(row, "video_id"), mapString(row, "vid"), mapString(row, "slug"));
  if (sourceId === "") {
    for (const value of Object.values(row)) {
      if (typeof value === "string") {
        const id = detailIdFrom(value);
        if (id !== "") {
          sourceId = id;
          break;
        }
      }
    }
  }
  const detailId = detailIdFrom(sourceId);
  if (detailId !== "") {
    sourceId = detailId;
  }
  sourceId = cleanId(sourceId);
  if (sourceId === "") {
    return null;
  }
  const title = firstNonEmpty(mapString(row, "title"), mapString(row, "name"), mapString(row, "videoTitle"), mapString(row, "video_title"), mapString(row, "videoName"), mapString(row, "video_name"));
  if (titleNeedsRepair(title, sourceId)) {
    return null;
  }
  const cover = resolveUrl(pageUrl, firstNonEmpty(...["cover", "coverUrl", "cover_url", "coverImage", "cover_image", "image", "imageUrl", "thumbnail", "poster", "posterUrl"].map((key) => mapString(row, key))));
  const description = firstNonEmpty(mapString(row, "desc"), mapString(row, "description"), mapString(row, "intro"), mapString(row, "summary"));
  const episodes = mapEpisodes(row);
  let status = "";
  const finished = mapString(row, "is_finished").toLowerCase();
  if (finished === "true" || finished === "1") {
    status = "finished";
  } else if (finished === "false" || finished === "0") {
    status = "ongoing";
  }
  let remark = firstNonEmpty(mapString(row, "vod_remarks"), mapString(row, "remark"), mapString(row, "remarks"));
  if (remark === "" && episodes !== "") {
    remark = status === "finished" ? "全" + episodes + "集" : "更新至 " + episodes + " 集";
  }
  const viewKeys = ["views", "view_count", "viewCount", "view_num", "viewNum", "views_text", "view_count_text", "play_count", "playCount", "play_num", "playNum", "play_count_text", "hits", "hit_count", "plays", "play"];
  const dateKeys = ["onlineDate", "online_date", "online_time", "onlineTime", "publish_date", "publishDate", "publish_time", "publishTime", "release_date", "releaseDate"];
  const drama = {
    id: host.dramaId(sourceId),
    source: host.source,
    sourceId,
    title,
    name: title,
    desc: description,
    intro: description,
    cover,
    coverUrl: cover,
    totalEpisode: episodes,
    episodeCount: episodes,
    categoryName: category,
    channelName: channel,
    remark,
    score: firstNonEmpty(mapString(row, "score"), mapString(row, "rating")),
    views: normalizeViews(firstNonEmpty(...viewKeys.map((key) => mapString(row, key)))),
    onlineDate: releaseDate(firstNonEmpty(...dateKeys.map((key) => mapString(row, key)))),
    releaseStatus: status,
  };
  const tags = mapStringSlice(row, "tags", "tag", "categories", "category");
  if (tags.length > 0) {
    drama.tags = tags;
  }
  return drama;
}

function parseCards(value, pageUrl, category) {
  const seen = new Set();
  const items = [];
  const walk = (node) => {
    if (Array.isArray(node)) {
      for (const item of node) {
        walk(item);
      }
    } else if (isRecord(node)) {
      const drama = dramaFromMap(node, pageUrl, category);
      if (drama !== null) {
        if (!seen.has(drama.sourceId)) {
          seen.add(drama.sourceId);
          items.push(drama);
        }
        return;
      }
      for (const child of Object.values(node)) {
        walk(child);
      }
    }
  };
  walk(value);
  return items;
}

function rehost(raw, mirror) {
  const address = parseAddress(raw);
  const target = parseAddress(mirror);
  if (!address || !target || target.host === "") {
    return "";
  }
  return target.scheme + "://" + target.host + raw.slice((address.scheme + "://" + address.host).length);
}

function generatedMirrors(seed, count) {
  const found = [];
  const seen = new Set();
  for (let index = 0; found.length < count && index < count * 4; index++) {
    const hex = host.hexEncode(host.sha256(host.utf8Encode(seed + ":" + index)));
    let sub = hex.slice(0, 6).replace(/^[0-9]+/, "");
    if (sub.length < 4) {
      sub = hex.slice(6, 12);
    }
    if (sub.length > 6) {
      sub = sub.slice(0, 6);
    }
    if (sub.length < 3 || seen.has(sub)) {
      continue;
    }
    seen.add(sub);
    found.push("https://" + sub + "." + mirrorDomains[found.length % mirrorDomains.length]);
  }
  return found;
}

function urlCandidates(raw) {
  const address = parseAddress(raw);
  if (!address || address.hostname !== "huangguoai.com") {
    return [raw];
  }
  const found = [];
  const add = (candidate) => {
    if (candidate !== "" && !found.includes(candidate)) {
      found.push(candidate);
    }
  };
  baseMirrors.forEach((mirror) => add(rehost(raw, mirror)));
  for (const generated of generatedMirrors(raw, 8)) {
    add(rehost(raw, generated));
  }
  return found.length === 0 ? [raw] : found;
}

function apiReply(text) {
  let reply;
  try {
    reply = JSON.parse(text);
  } catch (error) {
    throw new Error("黄果接口返回格式无效：" + error.message);
  }
  if (reply === null) {
    reply = {};
  }
  if (!isRecord(reply) || !(reply.status === undefined || reply.status === null || Number.isInteger(reply.status)) || !(reply.msg === undefined || reply.msg === null || typeof reply.msg === "string")) {
    throw new Error("黄果接口返回格式无效：字段类型不符");
  }
  if (reply.status !== 1) {
    throw new Error("黄果接口返回失败：" + firstNonEmpty(reply.msg || "", "未知错误"));
  }
  return reply.data === undefined ? null : reply.data;
}

function publicCall(method, path, body) {
  const address = siteBaseUrl + path;
  const headers = {
    "User-Agent": userAgent,
    Accept: "application/json, text/plain, */*",
    "X-HG-Public-JSON": "1",
    Referer: siteBaseUrl + "/",
  };
  if (body !== undefined) {
    headers["Content-Type"] = "application/json";
  }
  let lastError = null;
  for (const candidate of urlCandidates(address)) {
    const request = { method, url: candidate, headers, limit: 8 << 20, timeoutMs: 15000, followRedirects: true, anyStatus: true };
    if (body !== undefined) {
      request.body = goJson(body);
    }
    let response;
    try {
      response = host.fetch(request);
    } catch (error) {
      lastError = error;
      continue;
    }
    if (response.status >= 200 && response.status < 300) {
      return apiReply(response.body);
    }
    if (response.status === 410 || response.status === 404) {
      try {
        const parsed = JSON.parse(response.body);
        if (isRecord(parsed) && parsed.status === 0) {
          throw new Error("黄果接口返回失败：" + firstNonEmpty(parsed.msg || "", "HTTP " + response.status));
        }
      } catch (err) {
        if (err && String(err.message || "").startsWith("黄果接口返回失败：")) {
          throw err;
        }
      }
    }
    lastError = new Error("黄果接口请求失败：HTTP " + response.status);
  }
  throw lastError || new Error("黄果接口请求失败");
}

function api(path) {
  return publicCall("GET", path);
}

function cachedCategories() {
  const raw = host.cacheGet(categoryCacheKey);
  if (raw === null) {
    return null;
  }
  try {
    const list = JSON.parse(raw);
    return Array.isArray(list) ? list : null;
  } catch (error) {
    return null;
  }
}

function categoryList(force) {
  if (!force) {
    const cached = cachedCategories();
    if (cached !== null) {
      return cached;
    }
  }
  let result;
  try {
    result = api("/api/site/categories/video");
  } catch (error) {
    const cached = cachedCategories();
    if (cached !== null) {
      return cached;
    }
    throw error;
  }
  if (result !== null && !isRecord(result)) {
    throw dataShapeError("分类类型不符");
  }
  const rows = (isRecord(result) && Array.isArray(result.items) ? result.items : []).slice().sort((left, right) => {
    const ls = isRecord(left) && Number.isFinite(Number(left.sort)) ? Number(left.sort) : 0;
    const rs = isRecord(right) && Number.isFinite(Number(right.sort)) ? Number(right.sort) : 0;
    return rs - ls;
  });
  const list = [];
  const seen = new Set();
  for (const value of rows) {
    const row = isRecord(value) ? value : {};
    const id = mapString(row, "route");
    const name = mapString(row, "name");
    if (id === "" || name === "" || !sourceIdPattern.test(id) || seen.has(id)) {
      continue;
    }
    seen.add(id);
    list.push({ id, name });
  }
  if (list.length === 0) {
    throw new Error("黄果暂未返回分类");
  }
  host.cacheSet(categoryCacheKey, JSON.stringify(list), categoryCacheTtlMs);
  return list;
}

function dataShapeError(message) {
  return new Error("黄果接口数据格式已变化：" + message);
}

function chapterOf(sourceId, episode, title) {
  let key = "auto-1";
  let pageUrl = siteBaseUrl + "/video/" + sourceId + "/";
  if (episode > 1) {
    key = "ep-" + episode;
    pageUrl += key + "/";
  }
  return { id: host.chapterId(sourceId, key), source: host.source, title: firstNonEmpty(title, "第" + episode + "集"), pageUrl, currentEpisode: episode };
}

function sortChapters(chapters) {
  return chapters
    .map((chapter, position) => ({ chapter, position }))
    .sort((left, right) => left.chapter.currentEpisode - right.chapter.currentEpisode || (left.chapter.id < right.chapter.id ? -1 : left.chapter.id > right.chapter.id ? 1 : left.position - right.position))
    .map((entry) => entry.chapter);
}

function uniqueChapters(chapters) {
  const seen = new Set();
  return chapters.filter((chapter, index) => {
    const key = chapter.id || chapter.videoUrl || "idx_" + index;
    if (seen.has(key)) {
      return false;
    }
    seen.add(key);
    return true;
  });
}

function stringFields(value, keys) {
  return keys.every((key) => value[key] === undefined || value[key] === null || typeof value[key] === "string");
}

function integerFields(value, keys) {
  return keys.every((key) => value[key] === undefined || value[key] === null || Number.isInteger(value[key]));
}

function playUrl(sourceId, episode) {
  if (!sourceIdPattern.test(sourceId) || episode < 1) {
    throw new Error("黄果集数无效");
  }
  const play = publicCall("POST", "/api/videos/" + encodeURIComponent(sourceId) + "/episodes/" + episode + "/playback", {});
  const streams = isRecord(play) ? play.streams : null;
  if (streams !== undefined && streams !== null && (!isRecord(streams) || !stringFields(streams, ["main", "hevc"]))) {
    throw dataShapeError("播放地址字段类型不符");
  }
  const found = isRecord(streams) ? firstNonEmpty(streams.main || "", streams.hevc || "") : "";
  return normalizeMediaUrl(siteBaseUrl + "/", found);
}

function rankingMetric(row) {
  const label = mapString(row, "metric_label");
  const text = mapString(row, "metric_value");
  const value = /^[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?$/.test(text) ? Number(text) : NaN;
  if (label === "" || isNaN(value)) {
    return "";
  }
  if (value >= 10000) {
    return label + " " + (value / 10000).toFixed(1) + "万";
  }
  return label + " " + String(value);
}

function parseRanking(rows, pageUrl) {
  const failure = new Error("黄果未返回有效榜单");
  if (!Array.isArray(rows) || rows.length === 0 || rows.length > 100) {
    throw failure;
  }
  const items = [];
  const seen = new Set();
  rows.forEach((row, index) => {
    if (!isRecord(row)) {
      throw failure;
    }
    row.id = row.video_id === undefined ? null : row.video_id;
    const drama = dramaFromMap(row, pageUrl, mapString(row, "cate_name"));
    if (drama === null || !sourceIdPattern.test(drama.sourceId) || seen.has(drama.sourceId)) {
      throw failure;
    }
    seen.add(drama.sourceId);
    let rank = atoi(mapString(row, "rank"));
    if (!(rank >= 1)) {
      rank = index + 1;
    }
    const item = { rank, drama };
    const metric = rankingMetric(row);
    if (metric !== "") {
      item.metric = metric;
    }
    items.push(item);
  });
  return { items, totalPages: 1 };
}

module.exports = {
  validCategory(category) {
    const cached = cachedCategories();
    if (cached !== null) {
      return cached.some((entry) => entry.id === category);
    }
    return sourceIdPattern.test(category);
  },

  categories(force) {
    return categoryList(force === true);
  },

  catalogPage(page, category) {
    if (category === "") {
      const result = api("/api/videos?" + encodeQuery({ sort: "hot", page: String(page), size: "24" }));
      if (result !== null && !isRecord(result)) {
        throw dataShapeError("目录类型不符");
      }
      const pagination = result === null ? null : result.pagination;
      if (pagination !== undefined && pagination !== null && (!isRecord(pagination) || !integerFields(pagination, ["pages"]))) {
        throw dataShapeError("分页字段类型不符");
      }
      const pages = isRecord(pagination) ? pagination.pages || 0 : 0;
      const items = parseCards(result === null ? null : result.items, siteBaseUrl + "/", "");
      return { items, hasMore: pages > 0 ? page < pages : items.length >= 24 };
    }
    const entry = categoryList(false).find((item) => item.id === category);
    if (!entry) {
      throw new Error("黄果分类无效");
    }
    let items = [];
    try {
      const body = api("/api/videos/category/" + encodeURIComponent(entry.id) + "?sort=hot&page=" + page + "&size=24");
      items = parseCards(body, siteBaseUrl + "/", entry.name);
    } catch (error) {
      return { items: [], hasMore: false, warning: entry.name + ": " + error.message };
    }
    return { items, hasMore: items.length >= 24 };
  },

  search(page, query) {
    query = query.trim();
    if (query === "" || byteLength(query) > 256) {
      throw new Error("黄果搜索关键词无效");
    }
    const result = api("/api/search?" + encodeQuery({ q: query, page: String(page), size: String(searchPageSize) }));
    if (result !== null && !isRecord(result)) {
      throw dataShapeError("搜索结果类型不符");
    }
    const pagination = result === null ? null : result.pagination;
    if (pagination !== undefined && pagination !== null && (!isRecord(pagination) || !integerFields(pagination, ["pages"]))) {
      throw dataShapeError("分页字段类型不符");
    }
    const pages = isRecord(pagination) ? pagination.pages || 0 : 0;
    const items = parseCards(result === null ? null : result.items, siteBaseUrl + "/", "");
    return { items, hasMore: page < pages };
  },

  detail(sourceId) {
    sourceId = sourceId.trim().replace(/^\/+|\/+$/g, "");
    if (sourceId.startsWith("detail/")) {
      sourceId = sourceId.slice("detail/".length);
    }
    if (!sourceIdPattern.test(sourceId)) {
      throw new Error("无效的黄果剧集 ID");
    }
    const detail = api("/api/videos/" + encodeURIComponent(sourceId));
    if (detail !== null && !isRecord(detail)) {
      throw dataShapeError("详情类型不符");
    }
    const drama = detail === null ? null : dramaFromMap(detail, siteBaseUrl + "/", "");
    if (drama === null || drama.sourceId !== sourceId) {
      throw new Error("黄果详情与请求剧集不符");
    }
    const rows = Array.isArray(detail.episodes) ? detail.episodes : [];
    let chapters = [];
    for (const value of rows) {
      const row = isRecord(value) ? value : null;
      const episode = atoi(mapString(row, "ep_num"));
      if (!(episode >= 1)) {
        continue;
      }
      chapters.push(chapterOf(sourceId, episode, mapString(row, "title")));
    }
    if (rows.length === 0) {
      chapters.push(chapterOf(sourceId, 1, drama.title.trim() !== "" ? drama.title : "短剧"));
    }
    chapters = uniqueChapters(sortChapters(chapters));
    return { drama, chapters };
  },

  resolveMedia(task) {
    const dramaId = task.dramaId.trim();
    const separator = dramaId.indexOf(":");
    const sourceId = separator < 0 ? "" : dramaId.slice(separator + 1).trim();
    if (separator < 0 || sourceId === "") {
      throw new Error("黄果剧集信息无效");
    }
    const address = playUrl(sourceId, chapterEpisode(task.chapter, task.index));
    return host.finishMedia({ url: address, referer: firstNonEmpty(task.chapter.referer || "", siteBaseUrl + "/") });
  },

  rankingPage(boardId, page) {
    const board = rankingBoards[boardId];
    if (!board) {
      throw new Error("未知的黄果榜单");
    }
    if (page !== 1) {
      throw new Error("该榜单只有一页");
    }
    const ranking = api("/api/ranks/" + board.path);
    if (ranking !== null && !isRecord(ranking)) {
      throw dataShapeError("榜单类型不符");
    }
    const rows = ranking === null || ranking.items === undefined || ranking.items === null ? [] : ranking.items;
    if (!Array.isArray(rows)) {
      throw dataShapeError("榜单类型不符");
    }
    try {
      return parseRanking(rows, siteBaseUrl + "/");
    } catch (error) {
      throw new Error(board.name + ": " + error.message);
    }
  },
};
