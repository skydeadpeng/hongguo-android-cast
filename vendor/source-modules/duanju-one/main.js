const siteBaseUrl = "https://duanju.one";
const userAgent = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36";
const sourceName = "短剧one";
const tagCacheName = "tags-v1";
const tagCacheTtl = 6 * 60 * 60 * 1000;

const baseCategories = [
  { id: "free", name: "免费" },
  { id: "vip", name: "VIP / 积分" },
  { id: "completed", name: "已完结" },
];

function trim(value) {
  return String(value == null ? "" : value).replace(/\s+/g, " ").trim();
}

function nodeText(node) {
  if (!node) return "";
  let text = node.text || "";
  const children = node.children || [];
  for (const child of children) text += nodeText(child);
  return text;
}

function attr(node, name) {
  if (!node || !node.attrs) return "";
  return node.attrs[name] || "";
}

function hasClass(node, name) {
  return attr(node, "class").split(/\s+/).includes(name);
}

function findAll(root, test) {
  const found = [];
  if (!root) return found;
  const stack = [root];
  while (stack.length > 0) {
    const node = stack.pop();
    if (node.tag && test(node)) found.push(node);
    const children = node.children || [];
    for (let index = children.length - 1; index >= 0; index--) stack.push(children[index]);
  }
  return found;
}

function first(root, test) {
  const found = findAll(root, test);
  return found.length > 0 ? found[0] : null;
}

function validSlug(value) {
  return /^[A-Za-z0-9_-]{1,160}$/.test(String(value));
}

function fetchDocument(path, query) {
  let url = siteBaseUrl + path;
  if (query) url += "?" + query;
  const attempts = Math.min(Math.max(host.retries(), 1), 3);
  let lastError = null;
  for (let attempt = 0; attempt < attempts; attempt++) {
    try {
      return host.fetch({
        url,
        headers: {
          "User-Agent": userAgent,
          Accept: "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
          "Accept-Language": "zh-CN,zh;q=0.9",
          Referer: siteBaseUrl + "/",
        },
        timeoutMs: 20000,
        limit: 4 << 20,
      }).body;
    } catch (failure) {
      if (failure.backoff || failure.status >= 400) {
        throw failure;
      }
      lastError = failure;
    }
  }
  throw lastError;
}

function tagSlugFromHref(href) {
  let address = href;
  if (!/^[a-z][a-z0-9+.-]*:/i.test(address)) {
    address = siteBaseUrl + (address.startsWith("/") ? "" : "/") + address;
  }
  let parsed;
  try {
    parsed = host.parseUrl(address);
  } catch (failure) {
    return "";
  }
  const match = /^\/tag\/([A-Za-z0-9_-]{1,80})\/?$/.exec(parsed.path);
  return match ? match[1] : "";
}

function loadTagCategories() {
  const cached = host.cacheGet(tagCacheName);
  if (cached && Array.isArray(cached.items)) {
    return cached.items;
  }
  let items = [];
  try {
    const root = host.parseHtml(fetchDocument("/"));
    const strip = first(root, (node) => hasClass(node, "tag-strip"));
    if (strip) {
      for (const link of findAll(strip, (node) => node.tag === "a")) {
        const slug = tagSlugFromHref(attr(link, "href"));
        if (slug === "") continue;
        let name = trim(link.text);
        if (name === "") {
          name = trim(nodeText(link)).replace(/\s*\d+$/, "");
        }
        if (name === "" || Array.from(name).length > 24) continue;
        if (!items.some((entry) => entry.slug === slug)) {
          items.push({ slug, name });
        }
      }
    }
  } catch (failure) {
    host.log("读取" + sourceName + "标签失败：" + failure.message);
  }
  if (items.length > 0) {
    host.cacheSet(tagCacheName, { items }, tagCacheTtl);
  }
  return items;
}

function categories() {
  return baseCategories.concat(loadTagCategories().map((entry) => ({ id: "tag:" + entry.slug, name: entry.name })));
}

function validCategory(category) {
  if (category === "") return true;
  if (baseCategories.some((entry) => entry.id === category)) return true;
  return /^tag:[A-Za-z0-9_-]{1,80}$/.test(category);
}

function slugFromHref(href) {
  let address = href;
  if (!/^[a-z][a-z0-9+.-]*:/i.test(address)) {
    address = siteBaseUrl + (address.startsWith("/") ? "" : "/") + address;
  }
  let parsed;
  try {
    parsed = host.parseUrl(address);
  } catch (failure) {
    return "";
  }
  const match = /^\/drama\/([A-Za-z0-9_-]{1,160})\/?$/.exec(parsed.path);
  return match ? match[1] : "";
}

function coverAddress(value) {
  const raw = trim(value);
  if (raw === "") return "";
  let address = raw;
  if (address.startsWith("//")) {
    address = "https:" + address;
  } else if (address.startsWith("/")) {
    address = siteBaseUrl + address;
  }
  try {
    const parsed = host.parseUrl(address);
    return parsed.scheme === "https" || parsed.scheme === "http" ? parsed.href : "";
  } catch (failure) {
    return "";
  }
}

function parseCard(card) {
  const sourceId = slugFromHref(attr(card, "href"));
  if (!sourceId) return null;
  const image = first(card, (node) => node.tag === "img");
  const heading = first(card, (node) => node.tag === "h2");
  let title = trim(nodeText(heading));
  if (title === "") title = trim(attr(image, "alt")).replace(/封面$/, "");
  if (title === "") return null;
  let totalEpisode = 0;
  const countNode = first(card, (node) => hasClass(node, "episode-count"));
  const countMatch = /(\d+)\s*集/.exec(nodeText(countNode));
  if (countMatch) totalEpisode = parseInt(countMatch[1], 10);
  const tags = [];
  for (const tag of findAll(card, (node) => node.tag === "span")) {
    if (hasClass(tag, "badge") || hasClass(tag, "episode-count")) continue;
    const value = trim(nodeText(tag));
    if (value !== "" && !tags.includes(value)) tags.push(value);
  }
  const badge = first(card, (node) => hasClass(node, "badge"));
  const cover = coverAddress(attr(image, "src"));
  const paid = badge !== null && (hasClass(badge, "paid") || hasClass(badge, "vip"));
  return {
    id: host.dramaId(sourceId),
    source: host.source,
    sourceId,
    title,
    name: title,
    cover,
    coverUrl: cover,
    totalEpisode,
    episodeCount: totalEpisode,
    category: tags.length > 0 ? tags[0] : "",
    channelName: sourceName,
    tags,
    vip: paid,
  };
}

function parseList(body) {
  const root = host.parseHtml(body);
  const grid = first(root, (node) => hasClass(node, "drama-grid"));
  if (!grid) {
    throw new Error(sourceName + "返回的目录页面格式无效，请稍后重试");
  }
  const items = [];
  const seen = new Set();
  for (const card of findAll(grid, (node) => node.tag === "a" && hasClass(node, "drama-card"))) {
    const item = parseCard(card);
    if (!item || seen.has(item.sourceId)) continue;
    seen.add(item.sourceId);
    items.push(item);
  }
  const pager = first(root, (node) => hasClass(node, "pagination"));
  const hasMore = pager !== null && first(pager, (node) => node.tag === "a" && attr(node, "rel").split(/\s+/).includes("next")) !== null;
  return { items, hasMore };
}

function categoryQuery(page, category) {
  const params = [];
  if (category === "free" || category === "vip" || category === "completed") {
    params.push("filter=" + category);
  }
  if (page > 1) params.push("page=" + page);
  return params.join("&");
}

function parseChapterLinks(root) {
  const chapters = [];
  const seen = new Set();
  const add = (href, title, vip, order) => {
    let match = /^\/drama\/[A-Za-z0-9_-]+\/ep\/(\d+)\/?$/.exec(href);
    let key = "";
    if (match) {
      key = "ep/" + match[1];
    } else {
      match = /^\/drama\/[A-Za-z0-9_-]+\/special\/([A-Za-z0-9_-]+)\/?$/.exec(href);
      if (!match) return;
      key = "special/" + match[1];
    }
    if (seen.has(key)) return;
    seen.add(key);
    chapters.push({ key, title, vip, order });
  };
  for (const section of findAll(root, (node) => node.tag === "section" && hasClass(node, "series-episodes"))) {
    if (hasClass(section, "specials")) continue;
    for (const link of findAll(section, (node) => node.tag === "a" && /\/ep\/\d+\/?$/.test(attr(node, "href")))) {
      const number = trim(nodeText(first(link, (node) => node.tag === "b")));
      const state = trim(nodeText(first(link, (node) => node.tag === "small")));
      const order = parseInt(number, 10);
      add(
        attr(link, "href").replace(siteBaseUrl, ""),
        "第 " + (order > 0 ? order : number) + " 集",
        hasClass(link, "episode-paid") || state.includes("需权益"),
        order > 0 ? order : chapters.length + 1
      );
    }
  }
  let specialOrder = 0;
  for (const chapter of chapters) {
    if (chapter.order > specialOrder) specialOrder = chapter.order;
  }
  for (const section of findAll(root, (node) => node.tag === "section" && hasClass(node, "series-episodes") && hasClass(node, "specials"))) {
    for (const link of findAll(section, (node) => node.tag === "a" && attr(node, "href").includes("/special/"))) {
      const label = trim(nodeText(first(link, (node) => node.tag === "b")));
      const state = trim(nodeText(first(link, (node) => node.tag === "small")));
      specialOrder += 1;
      add(
        attr(link, "href").replace(siteBaseUrl, ""),
        label !== "" ? label : "特辑 " + specialOrder,
        hasClass(link, "episode-paid") || state.includes("需权益"),
        specialOrder
      );
    }
  }
  return chapters;
}

module.exports = {
  validCategory,

  categories,

  catalogPage(page, category) {
    if (!Number.isInteger(page) || page < 1 || page > 1000) {
      throw new Error(sourceName + "目录页码无效");
    }
    if (!validCategory(category)) {
      throw new Error(sourceName + "内容分类无效");
    }
    const actual = category === "" ? "all" : category;
    if (actual.startsWith("tag:")) {
      if (page > 1) return { items: [], hasMore: false };
      return parseList(fetchDocument("/tag/" + encodeURIComponent(actual.slice(4))));
    }
    return parseList(fetchDocument("/", categoryQuery(page, actual)));
  },

  search(page, query) {
    if (!Number.isInteger(page) || page < 1 || page > 1000) {
      throw new Error(sourceName + "搜索页码无效");
    }
    const keyword = trim(query);
    if (keyword === "") return { items: [], hasMore: false };
    if (Array.from(keyword).length > 100) {
      throw new Error(sourceName + "搜索关键词过长");
    }
    const params = ["q=" + encodeURIComponent(keyword)];
    if (page > 1) params.push("page=" + page);
    return parseList(fetchDocument("/", params.join("&")));
  },

  detail(sourceId) {
    if (!validSlug(sourceId)) {
      throw new Error(sourceName + "剧集 ID 无效");
    }
    const root = host.parseHtml(fetchDocument("/drama/" + encodeURIComponent(sourceId)));
    const heading = first(root, (node) => hasClass(node, "series-watch-heading"));
    let title = trim(nodeText(heading ? first(heading, (node) => node.tag === "h1") : null));
    if (title === "") {
      title = trim(attr(first(root, (node) => node.tag === "meta" && attr(node, "property") === "og:title"), "content"));
    }
    if (title === "") {
      throw new Error(sourceName + "剧集详情格式无效");
    }
    const description = trim(nodeText(first(root, (node) => hasClass(node, "drama-description-content")))).slice(0, 12000);
    const tags = [];
    const tagBox = first(root, (node) => hasClass(node, "series-tags"));
    if (tagBox) {
      for (const link of findAll(tagBox, (node) => node.tag === "a")) {
        const value = trim(nodeText(link));
        if (value !== "" && !tags.includes(value)) tags.push(value);
      }
    }
    let cover = coverAddress(attr(first(root, (node) => node.tag === "video" && attr(node, "poster") !== ""), "poster"));
    if (cover === "") {
      cover = coverAddress(attr(first(root, (node) => node.tag === "meta" && attr(node, "property") === "og:image"), "content"));
    }
    const chapters = [];
    for (const chapter of parseChapterLinks(root)) {
      chapters.push({
        id: host.chapterId(sourceId, chapter.key),
        source: host.source,
        title: chapter.title,
        currentEpisode: chapter.order,
        videoUrl: "duanju-one-play://" + encodeURIComponent(chapter.key),
        vip: chapter.vip,
        referer: siteBaseUrl + "/",
      });
    }
    if (chapters.length === 0) {
      throw new Error(sourceName + "未返回可用的分集目录");
    }
    chapters.sort((left, right) => left.currentEpisode - right.currentEpisode);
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
      totalEpisode: chapters.length,
      episodeCount: chapters.length,
      category: tags.length > 0 ? tags[0] : "",
      channelName: sourceName,
      tags,
    };
    return { drama, chapters };
  },

  resolveMedia(task) {
    const dramaPrefix = host.source + ":";
    const dramaId = String(task.dramaId || "");
    const sourceId = dramaId.startsWith(dramaPrefix) ? dramaId.slice(dramaPrefix.length).trim() : "";
    if (!validSlug(sourceId)) {
      throw new Error(sourceName + "播放剧集信息无效，请刷新详情");
    }
    const chapterPrefix = host.chapterId(sourceId, "");
    const chapterId = String((task.chapter && task.chapter.id) || "");
    if (!chapterId.startsWith(chapterPrefix)) {
      throw new Error(sourceName + "播放分集信息无效，请刷新详情");
    }
    const key = chapterId.slice(chapterPrefix.length);
    if (!/^(ep\/\d{1,6}|special\/[A-Za-z0-9_-]{1,64})$/.test(key)) {
      throw new Error(sourceName + "分集地址无效");
    }
    const pagePath = "/drama/" + encodeURIComponent(sourceId) + "/" + key.split("/").map((part) => encodeURIComponent(part)).join("/");
    const root = host.parseHtml(fetchDocument(pagePath));
    const video = first(root, (node) => node.tag === "video" && attr(node, "data-public-media-url") !== "");
    const publicMedia = video ? attr(video, "data-public-media-url").replace(/&amp;/g, "&") : "";
    if (publicMedia === "") {
      if (first(root, (node) => attr(node, "data-player-can-watch") === "0")) {
        throw new Error(sourceName + "本集需要 VIP 或积分观看，暂无可用的免费播放地址");
      }
      throw new Error(sourceName + "本集暂无可用的播放地址，请稍后重试");
    }
    let parsed = null;
    try {
      parsed = host.parseUrl(publicMedia);
    } catch (failure) {
      parsed = null;
    }
    if (!parsed || (parsed.scheme !== "https" && parsed.scheme !== "http") || !/(^|\.)duanju\.one$/.test(parsed.hostname)) {
      throw new Error(sourceName + "播放地址无效");
    }
    const isHls = /\.m3u8(?:$|\?)/i.test(parsed.path);
    return {
      url: parsed.href,
      format: isHls ? "hls" : "mp4",
      referer: siteBaseUrl + pagePath,
    };
  },
};
