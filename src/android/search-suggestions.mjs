// Pure search suggestion & hot-drama recommendation engine for Phone and TV WebView.
// Combines official hot-rank drama titles (10-minute memory cache), recent search
// history, and library items into:
//   1. Idle "热播热搜" chips (top ranked dramas with rank & heat badges)
//   2. Live "实时联想" chips while typing (prefix > substring > subsequence > tag match)

export const HOT_SUGGESTIONS_TTL_MS = 10 * 60 * 1000;

let hotRankCache = { items: [], expiresAt: 0 };

export function normalizeSuggestionTitle(raw) {
  return String(raw || '')
    .toLowerCase()
    .replace(/[\s\-_·•:：,，.。!！?？()（）\[\]【】《》'"“”‘’/\\]+/g, '')
    .trim();
}

export function normalizeHotRankItems(rawResult, limit = 16) {
  const rows = Array.isArray(rawResult?.items) ? rawResult.items : Array.isArray(rawResult) ? rawResult : [];
  const out = [];
  const seen = new Set();
  for (let i = 0; i < rows.length && out.length < limit; i++) {
    const row = rows[i];
    const title = String(row?.title || '').trim();
    if (!title || title.length > 80) continue;
    const norm = normalizeSuggestionTitle(title);
    if (!norm || seen.has(norm)) continue;
    seen.add(norm);
    const seriesId = /^\d{1,30}$/.test(String(row?.seriesId || row?.series_id || ''))
      ? String(row?.seriesId || row?.series_id)
      : '';
    const rawRank = Number(row?.rank);
    const rank = Number.isSafeInteger(rawRank) && rawRank > 0 ? rawRank : (out.length + 1);
    const heat = typeof row?.heat === 'string' ? row.heat.trim() : '';
    const tags = Array.isArray(row?.tags)
      ? row.tags.map(t => String(t || '').trim()).filter(Boolean).slice(0, 4)
      : [];
    out.push({ seriesId, title, rank, heat, tags });
  }
  return out;
}

export function rememberHotRankSuggestions(rawResult, nowMs = Date.now()) {
  const items = normalizeHotRankItems(rawResult, 20);
  if (items.length > 0) {
    hotRankCache = { items, expiresAt: nowMs + HOT_SUGGESTIONS_TTL_MS };
  }
  return hotRankCache.items;
}

export function readHotRankSuggestions(nowMs = Date.now()) {
  if (hotRankCache.items.length > 0 && hotRankCache.expiresAt > nowMs) {
    return hotRankCache.items;
  }
  return [];
}

export function resetHotRankSuggestionsForTest() {
  hotRankCache = { items: [], expiresAt: 0 };
}

function isOrderedSubsequence(needle, haystack) {
  if (!needle || !haystack || needle.length > haystack.length) return false;
  let ni = 0;
  for (let hi = 0; hi < haystack.length && ni < needle.length; hi++) {
    if (haystack[hi] === needle[ni]) ni++;
  }
  return ni === needle.length;
}

function scoreCandidate(title, tags, rawQuery, normQuery, sourceBonus) {
  const cleanTitle = String(title || '').trim();
  if (!cleanTitle) return null;
  const lowerTitle = cleanTitle.toLowerCase();
  const lowerQuery = rawQuery.toLowerCase();
  const normTitle = normalizeSuggestionTitle(cleanTitle);
  if (!normTitle) return null;

  if (lowerTitle === lowerQuery || normTitle === normQuery) {
    return { score: 110 + sourceBonus, matchedTag: '' };
  }
  if (lowerTitle.startsWith(lowerQuery) || (normQuery && normTitle.startsWith(normQuery))) {
    const lenPenalty = Math.min(10, Math.max(0, cleanTitle.length - rawQuery.length) * 0.4);
    return { score: 96 + sourceBonus - lenPenalty, matchedTag: '' };
  }
  const subIdx = normQuery ? normTitle.indexOf(normQuery) : lowerTitle.indexOf(lowerQuery);
  if (subIdx >= 0) {
    const posPenalty = Math.min(12, subIdx * 1.2);
    return { score: 80 + sourceBonus - posPenalty, matchedTag: '' };
  }
  if (normQuery.length >= 2 && isOrderedSubsequence(normQuery, normTitle)) {
    return { score: 60 + sourceBonus, matchedTag: '' };
  }
  if (Array.isArray(tags) && normQuery.length >= 1) {
    for (const tag of tags) {
      const normTag = normalizeSuggestionTitle(tag);
      if (normTag && (normTag.includes(normQuery) || normQuery.includes(normTag))) {
        return { score: 54 + sourceBonus, matchedTag: tag };
      }
    }
  }
  return null;
}

export function buildSearchSuggestions({
  keyword = '',
  submittedQuery = '',
  hotItems = [],
  historyKeywords = [],
  libraryItems = [],
  maxHot = 12,
  maxRealtime = 8,
} = {}) {
  const trimmedKey = String(keyword || '').trim();
  const trimmedSubmitted = String(submittedQuery || '').trim();

  // While user is actively typing a new/edited query, show ranked real-time suggestions
  if (trimmedKey && trimmedKey !== trimmedSubmitted) {
    const normQuery = normalizeSuggestionTitle(trimmedKey);
    const scored = [];
    const seen = new Set();

    const consider = (entry) => {
      const norm = normalizeSuggestionTitle(entry.title);
      if (!norm || seen.has(norm)) return;
      const hit = scoreCandidate(entry.title, entry.tags, trimmedKey, normQuery, entry.bonus);
      if (!hit) return;
      seen.add(norm);
      scored.push({
        title: entry.title,
        seriesId: entry.seriesId || '',
        rank: entry.rank || 0,
        heat: entry.heat || '',
        badge: hit.matchedTag || entry.badge || '',
        kind: entry.kind,
        score: hit.score,
      });
    };

    for (const kw of (Array.isArray(historyKeywords) ? historyKeywords : [])) {
      const t = String(kw || '').trim();
      if (t) consider({ title: t, kind: 'history', badge: '历史', bonus: 8 });
    }
    for (const item of (Array.isArray(libraryItems) ? libraryItems : [])) {
      const t = String(item?.title || '').trim();
      if (t) consider({ title: t, seriesId: String(item?.seriesId || ''), kind: 'library', badge: '追剧', bonus: 6 });
    }
    const normalizedHot = normalizeHotRankItems(hotItems, 24);
    for (let i = 0; i < normalizedHot.length; i++) {
      const h = normalizedHot[i];
      const rankBonus = Math.max(1, 10 - i * 0.4);
      consider({
        title: h.title,
        seriesId: h.seriesId,
        rank: h.rank,
        heat: h.heat,
        tags: h.tags,
        kind: 'hot',
        badge: h.heat || (h.rank <= 3 ? `热榜#${h.rank}` : ''),
        bonus: rankBonus,
      });
    }

    scored.sort((a, b) => b.score - a.score || (a.rank || 99) - (b.rank || 99));
    return {
      mode: 'realtime',
      items: scored.slice(0, maxRealtime),
    };
  }

  // Idle / empty input: show top hot-rank drama chips before results or when input is cleared
  if (!trimmedKey && !trimmedSubmitted) {
    const hot = normalizeHotRankItems(hotItems, maxHot);
    return {
      mode: hot.length ? 'hot' : 'none',
      items: hot.map(item => ({
        title: item.title,
        seriesId: item.seriesId,
        rank: item.rank,
        heat: item.heat,
        badge: item.heat || (item.tags?.[0] || ''),
        kind: 'hot',
      })),
    };
  }

  return { mode: 'none', items: [] };
}
