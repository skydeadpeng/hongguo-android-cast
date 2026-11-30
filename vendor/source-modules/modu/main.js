// MacCMS V10 standard collection API (api.php/provide/vod) source module.
// Generated per provider by scripts/gen-maccms-modules.cjs; edit this template, not the copies.
const apiBase = "https://www.mdzyapi.com/api.php/provide/vod/";
const sourceName = "魔都资源";
const pageSize = 20;
const idPattern = /^[0-9]{1,12}$/;

function isRecord(value) {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

function text(value, limit) {
  if (value === null || value === undefined) {
    return "";
  }
  const cleaned = String(value).replace(/<[^>]*>/g, " ").replace(/&nbsp;/g, " ").replace(/&amp;/g, "&").replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&quot;/g, '"').replace(/\s+/g, " ").trim();
  return limit && cleaned.length > limit ? cleaned.slice(0, limit) : cleaned;
}

function https(url) {
  url = text(url);
  if (url.startsWith("//")) {
    return "https:" + url;
  }
  return url.replace(/^http:\/\//i, "https://");
}

function query(params) {
  return Object.keys(params).map((key) => encodeURIComponent(key) + "=" + encodeURIComponent(String(params[key]))).join("&");
}

function api(params) {
  const response = host.fetchText({ url: apiBase + "?" + query(params), referer: "" });
  let reply;
  try {
    reply = JSON.parse(response.body);
  } catch (error) {
    throw new Error(sourceName + "接口返回格式无效");
  }
  if (!isRecord(reply) || (reply.code !== undefined && Number(reply.code) !== 1)) {
    throw new Error(sourceName + "接口返回失败");
  }
  return reply;
}

function drama(row) {
  const id = String(row.vod_id === undefined ? "" : row.vod_id);
  const title = text(row.vod_name, 200);
  if (!idPattern.test(id) || title === "") {
    return null;
  }
  const cover = https(row.vod_pic);
  const desc = text(row.vod_content || row.vod_blurb, 4000);
  const tags = [text(row.type_name, 24), text(row.vod_year, 8), text(row.vod_area, 24)].filter(Boolean);
  return {
    id: host.dramaId(id),
    source: host.source,
    sourceId: id,
    title,
    name: title,
    cover,
    coverUrl: cover,
    desc,
    intro: desc,
    remark: text(row.vod_remarks, 64),
    categoryName: text(row.type_name, 32),
    tags,
  };
}

function listPage(reply, page) {
  const items = [];
  const seen = new Set();
  for (const row of Array.isArray(reply.list) ? reply.list : []) {
    const item = isRecord(row) ? drama(row) : null;
    if (item !== null && !seen.has(item.sourceId)) {
      seen.add(item.sourceId);
      items.push(item);
    }
  }
  const pages = Number(reply.pagecount) || 0;
  return { items, hasMore: pages > 0 ? page < pages : items.length >= pageSize };
}

function playable(url) {
  return /^https?:\/\/[^\s]+\.(?:m3u8|mp4)(?:[?#][^\s]*)?$/i.test(url);
}

// vod_play_from "a$$$b", vod_play_url "第1集$url#第2集$url$$$..."; collect every line
// with directly playable (m3u8/mp4) episodes, ordered by episode count (m3u8 preferred).
function playLines(row) {
  const names = String(row.vod_play_from || "").split("$$$");
  const lines = String(row.vod_play_url || "").split("$$$");
  const found = [];
  for (let i = 0; i < lines.length; i++) {
    const list = [];
    let m3u8 = 0;
    lines[i].split("#").forEach((part, index) => {
      const cut = part.lastIndexOf("$");
      const name = text(cut > 0 ? part.slice(0, cut) : "", 64);
      const url = https(cut >= 0 ? part.slice(cut + 1) : part);
      if (!playable(url)) {
        return;
      }
      if (/\.m3u8/i.test(url)) {
        m3u8++;
      }
      list.push({ name: name || "第" + (index + 1) + "集", url });
    });
    if (list.length === 0) {
      continue;
    }
    const score = list.length * 2 + (m3u8 === list.length ? 1 : 0);
    found.push({ from: text(names[i], 32), list, score });
  }
  found.sort((a, b) => b.score - a.score);
  return found;
}

function episodes(row) {
  const lines = playLines(row);
  return lines.length > 0 ? lines[0].list : [];
}

function detailRow(sourceId) {
  if (!idPattern.test(sourceId)) {
    throw new Error(sourceName + "影片编号无效");
  }
  const reply = api({ ac: "videolist", ids: sourceId });
  const row = Array.isArray(reply.list) ? reply.list.find((entry) => isRecord(entry) && String(entry.vod_id) === sourceId) : null;
  if (!row) {
    throw new Error(sourceName + "影片不存在");
  }
  return row;
}

module.exports = {
  validCategory(category) {
    return category === "" || idPattern.test(category);
  },

  categories() {
    const cached = host.cacheGet("classes");
    if (cached !== null) {
      return JSON.parse(cached);
    }
    const found = [{ id: "", name: "最新" }];
    try {
      const reply = api({ ac: "list" });
      for (const row of Array.isArray(reply.class) ? reply.class : []) {
        const id = String(isRecord(row) ? row.type_id : "");
        const name = text(isRecord(row) ? row.type_name : "", 24);
        if (idPattern.test(id) && name !== "" && found.length < 60) {
          found.push({ id, name });
        }
      }
    } catch (error) {
      return found;
    }
    host.cacheSet("classes", JSON.stringify(found), 3600);
    return found;
  },

  catalogPage(page, category) {
    const params = { ac: "videolist", pg: page };
    if (category !== "" && idPattern.test(category)) {
      params.t = category;
    }
    return listPage(api(params), page);
  },

  search(page, keyword) {
    keyword = text(keyword, 64);
    if (keyword === "") {
      throw new Error(sourceName + "搜索关键词无效");
    }
    return listPage(api({ ac: "videolist", wd: keyword, pg: page }), page);
  },

  detail(sourceId) {
    sourceId = String(sourceId).trim();
    const row = detailRow(sourceId);
    const item = drama(row);
    const list = episodes(row);
    if (item === null || list.length === 0) {
      throw new Error(sourceName + "该片暂无可直接播放的线路");
    }
    item.totalEpisode = String(list.length);
    item.episodeCount = String(list.length);
    const chapters = list.map((entry, index) => ({
      id: host.chapterId(sourceId, "ep-" + (index + 1)),
      source: host.source,
      title: entry.name,
      currentEpisode: index + 1,
    }));
    return { drama: item, chapters };
  },

  resolveMedia(task) {
    const prefix = host.source + ":";
    const sourceId = task.dramaId.startsWith(prefix) ? task.dramaId.slice(prefix.length).trim() : "";
    const marker = host.chapterId(sourceId, "ep-");
    const index = task.chapter.id.startsWith(marker) ? parseInt(task.chapter.id.slice(marker.length), 10) : NaN;
    const lines = playLines(detailRow(sourceId));
    const entry = lines.length > 0 && index >= 1 ? lines[0].list[index - 1] : null;
    if (!entry) {
      throw new Error(sourceName + "该集播放地址已失效，请刷新详情");
    }
    const variants = [];
    const seenUrls = new Set();
    for (let i = 0; i < lines.length; i++) {
      const candidate = lines[i].list[index - 1];
      if (!candidate || !candidate.url || seenUrls.has(candidate.url)) {
        continue;
      }
      seenUrls.add(candidate.url);
      const format = /\.m3u8/i.test(candidate.url) ? "HLS" : "MP4";
      const label = lines[i].from ? lines[i].from + " · " + format : "线路 " + (variants.length + 1) + " · " + format;
      variants.push({ url: candidate.url, referer: "", label });
    }
    const payload = { url: entry.url, referer: "" };
    if (variants.length > 1) {
      payload.variants = variants;
    }
    return host.finishMedia(payload);
  },
};
