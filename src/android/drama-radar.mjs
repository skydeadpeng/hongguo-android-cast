/**
 * Pure parsing, formatting, and trend-overlay helpers for Drama Radar data
 * (skydeadpeng/drama-radar -> data/app-radar.json).
 */

export const DEFAULT_RADAR_DASHBOARD_URL = 'https://skydeadpeng.github.io/drama-radar/';

export const RADAR_SUBTABS = [
  { id: 'potential', label: '潜力新剧', heading: '潜力新剧榜', hint: '上线 7 天内或新上榜，综合收藏增速、热度增速、名次与评分打分' },
  { id: 'fav', label: '收藏飙升', heading: '收藏日增榜', hint: '单日新增收藏最多，最接近真实新观众流入' },
  { id: 'rank_up', label: '名次飙升', heading: '名次上升最快', hint: '官方四大热播榜中单日跃升名次最多' },
  { id: 'heat_rate', label: '热度增速', heading: '热度增速榜', hint: '单日热度环比涨幅最高的短剧' },
  { id: 'new_entries', label: '首次上榜', heading: '首次上榜新面孔', hint: '首次进入官方热播榜的新剧' },
  { id: 'fav_7d', label: '7日黑马', heading: '7 日收藏增量榜', hint: '近一周累计吸粉最多的黑马短剧' },
];

export const BOARD_ID_TO_RADAR_KEY = {
  'hot-drama': 'hot',
  'hot-real-drama': 'real',
  'hot-comic-drama': 'comic',
  'hot-ai-drama': 'ai',
};

function safeHttpsUrl(value, limit = 2048) {
  if (typeof value !== 'string') return '';
  const clean = value.trim();
  if (!clean || clean.length > limit || /\s/.test(clean)) return '';
  try {
    const parsed = new URL(clean);
    return parsed.protocol === 'https:' ? parsed.href : '';
  } catch {
    return '';
  }
}

function cleanLine(value, limit = 180) {
  if (typeof value !== 'string') return '';
  return value.replace(/[\u0000-\u001f\u007f]/g, ' ').replace(/\s+/g, ' ').trim().slice(0, limit);
}

export function formatRadarCount(value, signed = false) {
  const num = Number(value);
  if (!Number.isFinite(num)) return '';
  const sign = signed ? (num > 0 ? '+' : num < 0 ? '-' : '') : (num < 0 ? '-' : '');
  const abs = Math.abs(num);
  if (abs >= 1e8) return `${sign}${(abs / 1e8).toFixed(2)}亿`;
  if (abs >= 1e4) return `${sign}${(abs / 1e4).toFixed(1)}万`;
  return `${sign}${Math.round(abs)}`;
}

function normalizeItem(raw, fallbackRank) {
  if (!raw || typeof raw !== 'object') return null;
  const seriesId = String(raw.series_id ?? raw.seriesId ?? '').trim();
  const title = cleanLine(raw.title, 200);
  if (!/^\d{1,30}$/.test(seriesId) || !title) return null;
  const rankNum = Number(raw.rank);
  const rank = Number.isSafeInteger(rankNum) && rankNum > 0 ? rankNum : fallbackRank;
  const episodeNum = Number(raw.episodes ?? raw.episodeCount);
  const episodeCount = Number.isFinite(episodeNum) && episodeNum > 0 && episodeNum <= 10000 ? Math.round(episodeNum) : 0;
  const ratingNum = Number(raw.rating);
  const rating = Number.isFinite(ratingNum) && ratingNum > 0 && ratingNum <= 10 ? Number(ratingNum.toFixed(1)) : 0;
  const dFavNum = Number(raw.d_fav);
  const dFav = Number.isFinite(dFavNum) && dFavNum !== 0 ? Math.round(dFavNum) : 0;
  const scoreNum = Number(raw.score);
  const score = Number.isFinite(scoreNum) && scoreNum > 0 ? Number(scoreNum.toFixed(1)) : 0;
  const ageNum = Number(raw.age_days);
  const ageDays = Number.isFinite(ageNum) && ageNum >= 0 ? Math.round(ageNum) : null;
  const tags = Array.isArray(raw.tags)
    ? raw.tags.map(t => cleanLine(String(t || ''), 24)).filter(Boolean).slice(0, 3)
    : [];
  const reasons = Array.isArray(raw.reasons)
    ? raw.reasons.map(r => cleanLine(String(r || ''), 60)).filter(Boolean).slice(0, 2)
    : [];
  const heatText = cleanLine(raw.heat_text, 24) || (Number(raw.heat) > 0 ? formatRadarCount(raw.heat) : '');
  const metric = cleanLine(raw.metric, 32);

  return {
    seriesId,
    title,
    coverUrl: safeHttpsUrl(raw.cover ?? raw.coverUrl, 2048),
    description: cleanLine(raw.description, 240),
    episodeCount,
    episodeLabel: episodeCount > 0 ? `${episodeCount} 集` : '',
    tags,
    rank,
    heat: heatText,
    rating,
    dFav,
    score,
    ageDays,
    isNew: raw.is_new === true,
    reasons,
    radarMetric: metric,
    radarTone: metric.startsWith('NEW') ? 'new' : metric.startsWith('潜力') ? 'score' : 'up',
  };
}

export function normalizeRadarPayload(raw) {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  if (Number(raw.schema) !== 1) return null;
  const date = cleanLine(raw.date, 20);
  if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) return null;
  const rawLists = raw.lists;
  if (!rawLists || typeof rawLists !== 'object' || Array.isArray(rawLists)) return null;

  const lists = {};
  for (const tab of RADAR_SUBTABS) {
    const src = Array.isArray(rawLists[tab.id]) ? rawLists[tab.id] : [];
    const seen = new Set();
    const out = [];
    for (let i = 0; i < src.length && out.length < 60; i++) {
      const item = normalizeItem(src[i], out.length + 1);
      if (!item || seen.has(item.seriesId)) continue;
      seen.add(item.seriesId);
      out.push(item);
    }
    lists[tab.id] = out;
  }

  const insights = Array.isArray(raw.insights)
    ? raw.insights
        .map(entry => ({
          kind: cleanLine(entry?.kind, 24),
          text: cleanLine(entry?.text, 160),
          seriesId: /^\d{1,30}$/.test(String(entry?.series_id || '')) ? String(entry.series_id) : '',
        }))
        .filter(entry => entry.text)
        .slice(0, 6)
    : [];

  const risingTags = Array.isArray(raw.rising_tags)
    ? raw.rising_tags
        .map(entry => ({
          tag: cleanLine(entry?.tag, 24),
          count: Math.max(0, Number(entry?.count) || 0),
          momentum: Number.isFinite(Number(entry?.momentum)) ? Number(Number(entry.momentum).toFixed(1)) : null,
        }))
        .filter(entry => entry.tag)
        .slice(0, 8)
    : [];

  const boardTrends = {};
  if (raw.board_trends && typeof raw.board_trends === 'object' && !Array.isArray(raw.board_trends)) {
    for (const [sid, entry] of Object.entries(raw.board_trends)) {
      if (!/^\d{1,30}$/.test(sid) || !entry || typeof entry !== 'object') continue;
      const boards = {};
      if (entry.boards && typeof entry.boards === 'object') {
        for (const [bKey, bVal] of Object.entries(entry.boards)) {
          if (!['hot', 'real', 'comic', 'ai'].includes(bKey) || !bVal || typeof bVal !== 'object') continue;
          boards[bKey] = {
            rank: Number.isSafeInteger(Number(bVal.r)) ? Number(bVal.r) : 0,
            delta: Number.isSafeInteger(Number(bVal.d)) ? Number(bVal.d) : 0,
            badge: bVal.b === 'new' || bVal.b === 'return' ? bVal.b : '',
            streak: Number.isSafeInteger(Number(bVal.st)) ? Number(bVal.st) : 0,
          };
        }
      }
      const ratingNum = Number(entry.rating);
      const dFavNum = Number(entry.d_fav);
      const scoreNum = Number(entry.score);
      boardTrends[sid] = {
        boards,
        rating: Number.isFinite(ratingNum) && ratingNum > 0 && ratingNum <= 10 ? Number(ratingNum.toFixed(1)) : 0,
        dFav: Number.isFinite(dFavNum) && dFavNum !== 0 ? Math.round(dFavNum) : 0,
        score: Number.isFinite(scoreNum) && scoreNum > 0 ? Number(scoreNum.toFixed(1)) : 0,
        isNew: entry.is_new === true,
      };
    }
  }

  return {
    date,
    prevDate: cleanLine(raw.prev_date, 20),
    historyDays: Math.max(0, Number(raw.history_days) || 0),
    dashboardUrl: safeHttpsUrl(raw.dashboard_url, 512) || DEFAULT_RADAR_DASHBOARD_URL,
    fromCache: raw._from_cache === true,
    stale: raw._stale === true,
    insights,
    risingTags,
    lists,
    boardTrends,
  };
}

/**
 * Resolves the compact trend pill & caption hint for a drama on one of the 4 official boards.
 */
export function resolveBoardTrend(radar, boardId, seriesId) {
  if (!radar || !radar.boardTrends || !seriesId) return null;
  const entry = radar.boardTrends[String(seriesId)];
  if (!entry) return null;
  const radarKey = BOARD_ID_TO_RADAR_KEY[boardId] || 'hot';
  const board = entry.boards?.[radarKey];

  let pill = '';
  let tone = '';
  if (board?.badge === 'new') {
    pill = 'NEW';
    tone = 'new';
  } else if (board?.badge === 'return') {
    pill = '回榜';
    tone = 'new';
  } else if (board?.delta > 0) {
    pill = `↑${board.delta}`;
    tone = 'up';
  } else if (board?.delta < 0) {
    pill = `↓${Math.abs(board.delta)}`;
    tone = 'down';
  }

  const extras = [];
  if (entry.rating > 0) extras.push(`${entry.rating.toFixed(1)}分`);
  if (entry.dFav >= 10000) extras.push(`藏${formatRadarCount(entry.dFav, true)}`);

  if (!pill && !extras.length) return null;
  return {
    pill,
    tone,
    extra: extras.join(' · '),
    rating: entry.rating,
    dFav: entry.dFav,
    score: entry.score,
    streak: board?.streak || 0,
  };
}
