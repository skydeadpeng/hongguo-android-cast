import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Home, Search, Bookmark, Download, Settings, Play, Heart, Clock, ChevronRight, ExternalLink, RefreshCw, Film, Tv, Radio } from '../components/icons.jsx';
import { getPlaybackPreferences, nativeCall, requestHtml, setPlaybackPreference } from './bridge.mjs';
import { updateCall } from './update-bridge.mjs';
import { CATEGORIES, createSource } from './source.mjs';
import { createSeasonLookup, parseSeasonTitle, seasonCandidates } from './seasons.mjs';
import { latestSeasonHistory, assertPlaybackRequestSize } from './season-playback.mjs';
import { fetchAppPlayUrl } from './generated/mac-app-source.mjs';
import gplLicense from '../../LICENSE?raw';
import AccountPanel from './AccountPanel.jsx';
import UpdatePanel from './UpdatePanel.jsx';
import IptvPage from './IptvPage.jsx';
import TvBoxPage from './TvBoxPage.jsx';
import TvSelect from './TvSelect.jsx';
import { hasAndroidTvBox, tvboxCall } from './tvbox-bridge.mjs';
import { JuguoPage, JuguoSettings, useJuguoSettings } from './JuguoDesktop.jsx';
import { SourcesDesktop } from './SourcesDesktop.jsx';
import { getAndroidSourcesApi } from './android-sources.mjs';
import './android-sources.css';
import { createOfficialSeasonLookup, requestOfficialSeries } from './official-series.mjs';
import { announcementLink, createAnnouncements } from './announcements.mjs';
import { RADAR_SUBTABS, normalizeRadarPayload, resolveBoardTrend } from './drama-radar.mjs';
import { completedEpisode, filterHistory, withHistoryHints } from './history-view.mjs';
import { buildSearchSuggestions, readHotRankSuggestions, rememberHotRankSuggestions } from './search-suggestions.mjs';
import { pickSpatialCandidate, pickInitialControl } from './tv-navigation.mjs';
import {
  TV_GRID_SELECTORS,
  isTextInputControl,
  isTvEditing,
  guardTextInput,
  guardAllTextInputs,
  enterTvEditMode,
  exitTvEditMode,
  decideTvInputKeyAction,
  normalizeTvKey,
  isPrintableTypingKey,
  extractInputPromptConfig,
  applyInputValue,
  submitParentForm,
} from './tv-input-guard.mjs';

const source = createSource(requestHtml, { fallback: fetchAppPlayUrl,
  searchPage: params => nativeCall('searchQuery', params, 60000),
  newReleases: params => nativeCall('searchNewReleases', params, 30000),
  // The official page previews only its accessible episodes; native code signs the App detail for the full list.
  appDetail: params => nativeCall('appEpisodeList', params, 30000) });
const seasonLookup = createOfficialSeasonLookup(requestOfficialSeries, createSeasonLookup((keyword, page) => source.search(keyword, page)));
const EMPTY_LIBRARY = { favorites: [], history: [] };
const NAV = [
  { id: 'discover', label: '发现', Icon: Home },
  { id: 'iptv', label: '直播', Icon: Tv },
  { id: 'search', label: '搜索', Icon: Search },
  { id: 'library', label: '我的追剧', shortLabel: '追剧', Icon: Bookmark },
  { id: 'downloads', label: '下载', Icon: Download },
  { id: 'about', label: '关于', Icon: Settings },
];
const errorText = (error) => error?.message || String(error || '请求未完成，请重试。');
// Native network errors sometimes contain the DNS/CDN peer rather than an
// actionable explanation. Keep other errors (including HTTP status) intact.
const discoverErrorText = error => {
  const text = errorText(error);
  return /^(?:Failed to connect to |Unable to resolve host |No address associated with hostname|Network is unreachable|Connection refused)/i.test(text)
    ? '网络连接失败，请检查设备是否联网，然后重新加载。' : text;
};
// Keep history RPCs ordered across SearchPage unmount/remount. A late old write
// must finish before a newly mounted page reads the persisted native history.
let searchHistoryQueue = Promise.resolve();
const SEARCH_HISTORY_METHODS = new Set(['getSearchHistory', 'addSearchHistory', 'removeSearchHistory', 'clearSearchHistory']);
function requestSearchHistory(method, keyword) {
  if (!SEARCH_HISTORY_METHODS.has(method)) return Promise.reject(new Error('搜索历史操作无效'));
  const request = searchHistoryQueue.then(async () => {
    const result = await nativeCall(method, keyword === undefined ? {} : { keyword });
    const values = result?.keywords;
    if (!Array.isArray(values) || values.length > 20 || values.some((value) => typeof value !== 'string' || !value.length || value.length > 100 || value.trim() !== value) || new Set(values).size !== values.length) throw new Error('设备返回的搜索历史无效，请重新读取。');
    return values.slice();
  });
  searchHistoryQueue = request.catch(() => {});
  return request;
}
const sameSeries = (a, b) => String(a?.seriesId) === String(b?.seriesId);
// The removed source stored 10-digit 99-prefixed IDs in the shared library.
const isRetiredSeriesId = value => /^99[0-9]{8}$/.test(String(value ?? ''));
const timeText = (ms) => { const s = Math.floor((Number(ms) || 0) / 1000); return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`; };
const byteText = (bytes) => { const n = Number(bytes) || 0; return n >= 1024 ** 2 ? `${(n / 1024 ** 2).toFixed(1)} MB` : `${Math.round(n / 1024)} KB`; };
// Do not duplicate an entire episode list inside library entries or bridge payloads.
const seriesSyncMetadata = value => ({
  ...(Number.isSafeInteger(value?.seasonIndex) && value.seasonIndex >= 0 && value.seasonIndex <= 10000 ? { seasonIndex: value.seasonIndex } : {}),
  ...(typeof value?.multiSeason === 'boolean' ? { multiSeason: value.multiSeason } : {}),
});
const compactSeries = value => { const { seriesId, title, coverUrl, episodeCount, episodeLabel, tags } = value; return { seriesId, title, coverUrl, episodeCount, episodeLabel, tags, ...seriesSyncMetadata(value) }; };
const needsSeriesPoint = (library, series) => !!(library.projection?.historyHasMore && !library.history.some(row => sameSeries(row, series)) || library.projection?.favoritesHasMore && !library.favorites.some(row => sameSeries(row, series)));
const POINT_FAVORITE_ERROR = '当前剧的账号状态暂未读取，请重试详情后再修改追剧。';
const POINT_RESUME_ERROR = '较早的本机进度暂未读取；可以重试详情或手动选集。';
const compactEpisode = ({ vid, index, webAvailable, availability }) => ({ vid, index, webAvailable: !!webAvailable, availability: availability || (webAvailable ? 'available' : 'unknown') });

function Status({ busy, error, onRetry, empty, children, preserve = false, errorTitle = '这次没有加载成功', retryLabel = '重新加载' }) {
  if (preserve) return <>
    {busy ? <div className="state-inline" role="status"><RefreshCw size={18} /><p>正在更新，仍可查看已有内容。</p></div> : error ? <div className="state-inline error-state" role="alert"><p><strong>{errorTitle}</strong><span>{error}，仍显示上次内容。</span></p><button type="button" className="button" onClick={onRetry}><RefreshCw />{retryLabel}</button></div> : null}
    {children}
  </>;
  if (busy) return <div className="skeleton-grid" role="status" aria-label="正在加载">{Array.from({ length: 9 }, (_, i) => <div className="skeleton-item" key={i}><div className="skeleton-card" /><div className="skeleton-line" /><div className="skeleton-line short" /></div>)}</div>;
  if (error) return <div className="state-panel error-state" role="alert"><h2>{errorTitle}</h2><p>{error}</p><button type="button" className="button" onClick={onRetry}><RefreshCw />{retryLabel}</button></div>;
  if (empty) return <div className="state-panel"><Film size={28} /><h2>{empty.title}</h2><p>{empty.text}</p></div>;
  return children;
}

// Byte-CDN covers deliver HEIC when addressed by their original ".image"/".heic"
// extension; the same template serves a WebView-safe webp twin. Used as the last
// resort when the native inline transcode left the raw URL in place (old TVs).
const webpCover = url => typeof url === 'string' && url.length > 6 && url.slice(-5).toLowerCase() === '.heic' ? url.slice(0, -5) + '.webp'
  : typeof url === 'string' && url.length > 7 && url.slice(-6).toLowerCase() === '.image' ? url.slice(0, -6) + '.webp' : null;
const publicWebpCover = url => {
  if (typeof url !== 'string' || url.length > 4096) return null;
  try {
    const parsed = new URL(url);
    if (parsed.protocol !== 'https:' || !/(?:^|\.)(?:fqnovelpic\.com|byteimg\.com)$/i.test(parsed.hostname)) return null;
    const match = /^(\/novel-pic\/[A-Za-z0-9_-]{8,128})~.+\.(?:heic|image)$/i.exec(parsed.pathname);
    if (!match) return null;
    const candidate = `https://p3-novel.byteimg.com${match[1]}~tplv-shrink:640:0.webp`;
    return candidate === url ? null : candidate;
  } catch { return null; }
};
const fallbackCover = url => webpCover(url) || publicWebpCover(url);

function DetailCover({ url }) {
  const [src, setSrc] = useState(url || '');
  const [failed, setFailed] = useState(false);
  useEffect(() => { setSrc(url || ''); setFailed(false); }, [url]);
  if (!src || failed) return <Film size={48} />;
  return <img src={src} alt="" onError={() => {
    const twin = fallbackCover(src);
    if (twin && twin !== src) setSrc(twin); else setFailed(true);
  }} />;
}

function Poster({ item, onOpen, history, onDelete, selectable = false, selected = false, onToggleSelect }) {
  const [failed, setFailed] = useState(false);
  const cover = !item.sourceId && isRetiredSeriesId(item.seriesId) ? '' : item.coverUrl;
  const [src, setSrc] = useState(cover);
  const imageRef = useRef(null);
  useEffect(() => { setSrc(cover); setFailed(false); }, [cover]);
  // IPv6 黑洞等网络下图片请求可能无限挂起：限时未出图按失败处理，显示占位不留白块。
  useEffect(() => {
    if (!src || failed) return undefined;
    const timer = setTimeout(() => {
      const image = imageRef.current;
      if (image && !(image.complete && image.naturalWidth > 0)) setFailed(true);
    }, 8000);
    return () => clearTimeout(timer);
  }, [src, failed]);
  const coverError = () => { const twin = fallbackCover(src); if (twin && twin !== src) setSrc(twin); else setFailed(true); };
  const open = () => onOpen(item, history?.vid);
  const rank = !history && Number.isSafeInteger(item.rank) && item.rank > 0 ? item.rank : 0;
  const trendPill = !history && typeof item.trendPill === 'string' ? item.trendPill : '';
  const cornerLabel = item.episodeLabel || (item.releasedToday ? '今日上新' : item.episodeCount ? `${item.episodeCount} 集` : '');
  const captionExtra = !history && typeof item.trendExtra === 'string' ? item.trendExtra : '';
  const radarReason = !history && typeof item.radarReason === 'string' ? item.radarReason : '';
  // 卡片可携带删除入口与多选模式：外层用可聚焦 div（避免按钮嵌套），删除键独立成按钮并阻断冒泡。
  const activate = () => {
    if (selectable && typeof onToggleSelect === 'function') onToggleSelect(item.seriesId);
    else open();
  };
  return <div className={selectable && selected ? "poster poster-selected" : "poster"} role={selectable ? "checkbox" : "button"} aria-checked={selectable ? selected : undefined} tabIndex={0} aria-label={selectable ? `${selected ? '取消选择' : '选择'}${item.title}` : `打开${item.title}`}
    onClick={event => { if (event.target.closest('.poster-delete')) return; activate(); }}
    onKeyDown={event => { if ((event.key !== 'Enter' && event.key !== ' ') || event.target.closest('.poster-delete')) return; event.preventDefault(); activate(); }}>
    <span className="poster-art">
      {src && !failed ? <img ref={imageRef} src={src} alt="" loading="lazy" onError={coverError} /> : <span className="poster-fallback"><Film size={32} /><span>暂无封面</span></span>}
      {rank > 0 ? <span className={`poster-rank ${rank <= 3 ? `rank-${rank}` : 'rank-other'}`} aria-label={`第 ${rank} 名`}>{rank}</span> : null}
      {trendPill ? <span className={`poster-trend trend-${item.trendTone || 'up'}`}>{trendPill}</span> : null}
      {cornerLabel ? <span className="poster-label">{cornerLabel}</span> : null}
      {selectable ? <span className={`poster-select-badge${selected ? ' is-selected' : ''}`} aria-hidden="true">{selected ? '✓' : ''}</span> : onDelete ? <button type="button" className="poster-delete" onClick={event => { event.stopPropagation(); onDelete(item); }} aria-label={`删除${item.title}的观看记录`}>×</button> : null}
    </span>
    <strong>{item.title || '未命名短剧'}</strong>
    {history ? <span className="poster-caption">看到第 {history.index} 集 · {timeText(history.positionMs)}</span>
      : radarReason ? <span className="poster-caption"><span className="poster-radar-note">{radarReason}</span></span>
        : item.heat ? <span className="poster-caption"><span className="poster-heat">{item.heat}</span>{captionExtra ? ` · ${captionExtra}` : item.tags?.length ? ` · ${item.tags[0]}` : ''}</span>
          : item.tags?.length ? <span className="poster-caption">{item.tags.slice(0, 2).join(' / ')}</span> : null}
    {history?.hint ? <span className="poster-hint">{history.hint}</span> : null}
  </div>;
}

function PosterGrid({ items, onOpen, history = false, onDelete, selectable = false, selectedIds, onToggleSelect }) {
  return <div className="poster-grid">{items.map((item, index) => <Poster key={`${item.seriesId}-${index}`} item={item} onOpen={onOpen} history={history ? item : null} onDelete={onDelete} selectable={selectable} selected={Boolean(selectable && selectedIds?.has(item.seriesId))} onToggleSelect={onToggleSelect} />)}</div>;
}

const RANK_BOARDS = [
  { id: 'hot-drama', label: '综合热播', heading: '综合热播榜' },
  { id: 'hot-real-drama', label: '真人热播', heading: '真人热播榜' },
  { id: 'hot-comic-drama', label: '漫剧热播', heading: '漫剧热播榜' },
  { id: 'hot-ai-drama', label: 'AI热播', heading: 'AI剧热播榜' },
];
const DEFAULT_GENRES = [
  { id: 'short_play', label: '真人剧' },
  { id: 'comic_series', label: '漫剧' },
  { id: 'ai_series', label: 'AI剧' },
];
const FEED_CACHE_MS = 120_000;

function Discover({ onOpen, library, onSearch, onUpdates, onSources, sourceEntry, polishUi }) {
  const [category, setCategory] = useState(CATEGORIES[0]?.id || 'all');
  const [page, setPage] = useState(1);
  const [reload, setReload] = useState(0);
  const [state, setState] = useState({ busy: true, items: [], category, page: 1 });
  const [update, setUpdate] = useState(null);
  const generation = useRef(0), fetching = useRef(false), refreshCatalog = useRef(false);
  // Per-category positions: switching back resumes the last browsed batch.
  const positions = useRef({});
  // A slim home banner when a newer build is published; taps jump to the updater.
  useEffect(() => {
    let alive = true;
    const receive = value => { if (alive && value && typeof value.state === 'string') setUpdate(value.versionCode > value.installedCode && ['available', 'ready'].includes(value.state) ? value : null); };
    updateCall('status').then(receive).catch(() => { });
    const changed = event => receive(event.detail);
    window.addEventListener('androidupdateschanged', changed);
    return () => { alive = false; window.removeEventListener('androidupdateschanged', changed); };
  }, []);
  // Official App hot rankings, hot/new categories with dynamic theme filters, and 7-day new releases;
  // falls back cleanly to the web catalog only when the official feed endpoint is unreachable at startup.
  const [feed, setFeed] = useState({ busy: true, items: [], tab: 'rank', board: 'hot-drama', sort: 'hot_score', theme: '', newGenre: 'short_play', offset: 0, sessionId: '', hasMore: false, error: '' });
  const [feedError, setFeedError] = useState(false);
  const [genres, setGenres] = useState(DEFAULT_GENRES);
  const [themesByGenre, setThemesByGenre] = useState({});
  const [radar, setRadar] = useState({ busy: false, loaded: false, data: null, error: '', subtab: 'potential' });
  const radarGen = useRef(0);
  const radarHasData = useRef(false);
  const radarBusy = useRef(false);
  const feedGen = useRef(0);
  const feedEverLoaded = useRef(false);
  const feedCache = useRef(new Map());

  const loadRadar = useCallback((force = false) => {
    const current = ++radarGen.current;
    radarBusy.current = true;
    setRadar(prev => ({ ...prev, busy: true, error: '' }));
    nativeCall('getDramaRadar', { force }, 20000).then(raw => {
      if (radarGen.current !== current) return;
      radarBusy.current = false;
      const parsed = normalizeRadarPayload(raw);
      if (!parsed) {
        setRadar(prev => ({ ...prev, busy: false, loaded: true, error: prev.data ? '' : '暂时无法获取短剧雷达数据，请稍后重试。' }));
        return;
      }
      radarHasData.current = true;
      setRadar(prev => ({ ...prev, busy: false, loaded: true, data: parsed, error: '' }));
    }).catch(error => {
      if (radarGen.current !== current) return;
      radarBusy.current = false;
      setRadar(prev => ({ ...prev, busy: false, loaded: true, error: prev.data ? '' : discoverErrorText(error) }));
    });
  }, []);

  useEffect(() => { loadRadar(false); }, [loadRadar]);

  const cacheKey = ({ tab, board, sort, theme, newGenre }) =>
    tab === 'rank' ? `rank:${board}` : tab === 'new' ? `new:${newGenre}` : `cat:${tab}:${sort}:${theme}`;

  const loadFeed = useCallback((query, { append = false, refresh = false } = {}) => {
    const tab = query.tab || 'rank';
    if (tab === 'radar') {
      feedGen.current++;
      setFeed(previous => ({
        ...(previous || { items: [], board: 'hot-drama', sort: 'hot_score', theme: '', newGenre: 'short_play', offset: 0, sessionId: '', hasMore: false }),
        tab: 'radar', busy: false, error: '',
      }));
      if (refresh || (!radarHasData.current && !radarBusy.current)) loadRadar(refresh);
      return;
    }
    const board = query.board || 'hot-drama';
    const sort = query.sort === 'online_time' ? 'online_time' : 'hot_score';
    const theme = tab === 'rank' || tab === 'new' ? '' : (query.theme || '');
    const newGenre = query.newGenre || 'short_play';
    const key = cacheKey({ tab, board, sort, theme, newGenre });
    if (!append && !refresh) {
      const cached = feedCache.current.get(key);
      if (cached && cached.expires > Date.now()) {
        feedGen.current++;
        setFeed({ ...cached.value, busy: false, error: '' });
        return;
      }
    }
    const current = ++feedGen.current;
    const offset = append ? (query.offset || 0) : 0;
    const sessionId = append ? (query.sessionId || '') : '';
    const mode = tab === 'rank' ? 'rank' : tab === 'new' ? 'new' : 'category';
    const genre = tab === 'new' ? newGenre : (tab === 'rank' ? 'short_play' : tab);
    setFeed(previous => {
      const keep = append && previous?.items?.length ? previous.items : [];
      return {
        ...(previous || {}),
        busy: true, error: '', tab, board, sort, theme, newGenre,
        items: keep, offset: append ? (previous?.offset || 0) : 0, sessionId: append ? (previous?.sessionId || '') : '', hasMore: append ? !!previous?.hasMore : false,
      };
    });
    nativeCall('homeFeed', { mode, board, genre, sort, theme, offset, sessionId }).then(result => {
      if (feedGen.current !== current) return;
      const rows = Array.isArray(result?.items) ? result.items : [];
      const items = rows.map(row => ({
        seriesId: String(row?.series_id || ''), title: String(row?.title || ''),
        coverUrl: String(row?.cover || ''), description: String(row?.description || ''),
        episodeCount: Number(row?.episode_count) || 0,
        releasedToday: row?.released_today === true,
        rank: Number.isSafeInteger(Number(row?.rank)) && Number(row?.rank) > 0 ? Number(row.rank) : 0,
        heat: typeof row?.heat === 'string' ? row.heat.trim() : '',
        tags: Array.isArray(row?.tags) ? row.tags.slice(0, 4) : [],
      })).filter(row => /^\d{1,30}$/.test(row.seriesId) && row.title);
      if (!items.length) throw new Error(mode === 'rank' ? '红果热播榜暂无内容' : '当前分类暂无内容');
      if (mode === 'rank' && board === 'hot-drama' && !append) rememberHotRankSuggestions(items);
      feedEverLoaded.current = true;
      if (Array.isArray(result?.genres) && result.genres.length >= 2) {
        const parsedGenres = result.genres.map(chip => ({ id: String(chip?.id || ''), label: String(chip?.label || '') })).filter(chip => /^[a-z_]{1,30}$/.test(chip.id) && chip.label);
        if (parsedGenres.length >= 2) setGenres(parsedGenres);
      }
      if (mode === 'category' && Array.isArray(result?.themes) && result.themes.length) {
        const parsedThemes = result.themes.map(chip => ({ id: String(chip?.id || ''), label: String(chip?.label || '') })).filter(chip => /^cate_\d{1,8}$/.test(chip.id) && chip.label);
        if (parsedThemes.length) setThemesByGenre(prev => ({ ...prev, [genre]: parsedThemes }));
      }
      setFeed(previous => {
        const base = append && previous?.items?.length ? previous.items : [];
        const seen = new Set(base.map(row => row.seriesId));
        const merged = base.concat(items.filter(row => !seen.has(row.seriesId)));
        const next = {
          busy: false, error: '', tab, board, sort, theme, newGenre,
          items: merged, offset: Number(result.offset) || 0, sessionId: String(result.sessionId || ''), hasMore: result.hasMore === true,
        };
        feedCache.current.set(key, { value: next, expires: Date.now() + FEED_CACHE_MS });
        if (feedCache.current.size > 24) feedCache.current.delete(feedCache.current.keys().next().value);
        return next;
      });
    }).catch(error => {
      if (feedGen.current !== current) return;
      if (!feedEverLoaded.current) {
        setFeed(null); setFeedError(true);
      } else {
        setFeed(previous => ({ ...(previous || { items: [], tab, board, sort, theme, newGenre }), busy: false, error: discoverErrorText(error) }));
      }
    });
  }, [loadRadar]);

  useEffect(() => { loadFeed({ tab: 'rank', board: 'hot-drama' }); }, [loadFeed]);

  const mainTabs = useMemo(() => [
    { id: 'rank', label: '热播榜' },
    { id: 'radar', label: '趋势雷达' },
    ...genres,
    { id: 'new', label: '近7天新剧' },
  ], [genres]);
  useEffect(() => {
    if (!feedError) return;
    const current = ++generation.current;
    fetching.current = true;
    const previous = state.category === category ? state : { items: [], category, page: 1 };
    setState({ ...previous, busy: true, error: '', requestedPage: page });
    const refresh = refreshCatalog.current;
    refreshCatalog.current = false;
    Promise.resolve().then(() => source.catalog(category, page, { refresh })).then((result) => {
      if (generation.current !== current) return;
      if (!Array.isArray(result?.items)) throw new Error('来源返回的片单无效，请重试。');
      if (result.page !== undefined && result.page !== page) throw new Error('来源返回的片单页码不一致，请重试。');
      if (!result.items.length && previous.items.length) throw new Error('这次未返回片单，请重试。');
      fetching.current = false;
      positions.current[category] = result.page || page;
      setState({ ...result, category, requestedPage: page, page: result.page || page, busy: false });
    }).catch((error) => {
      if (generation.current !== current) return;
      fetching.current = false;
      setState({ ...previous, busy: false, error: discoverErrorText(error), requestedPage: page });
    });
    return () => { generation.current++; };
  }, [category, page, reload, feedError]);
  // A changed query never renders the previous query's cards or page controls,
  // including the render before its effect has started.
  const shown = state.category === category ? state : { busy: true, items: [], page: 1 };
  const visiblePage = shown.page || 1;
  const loadPage = (target, refresh = false) => {
    if (fetching.current || target < 1) return;
    fetching.current = true; generation.current++;
    refreshCatalog.current = refresh;
    setState(previous => ({ ...previous, busy: true, error: '', requestedPage: target }));
    setPage(target); setReload(value => value + 1);
  };
  const changeCategory = (value) => {
    if (value === category) return;
    generation.current++; fetching.current = true; refreshCatalog.current = false;
    const remembered = positions.current[value] || 1;
    setState({ busy: true, items: [], category: value, page: remembered, requestedPage: remembered });
    setCategory(value); setPage(remembered);
  };
  // 换一批 advances the current category to its real next page and wraps at the end.
  const nextBatch = () => {
    const next = shown.totalPages ? (visiblePage >= shown.totalPages ? 1 : visiblePage + 1) : visiblePage + 1;
    loadPage(next);
  };
  // Keep real in-progress episodes above the recommendation catalogue.
  // Short dramas are 60-90s/episode: show anything past episode 1 or watched >= 3s.
  const continueRows = useMemo(() => (library?.history || [])
    .filter(row => ((row.index || 1) > 1 || (row.positionMs || 0) >= 3_000) && !completedEpisode(row))
    .slice(0, 12), [library?.history]);
  const feedMode = feed !== null;
  const isRankTab = feedMode && feed.tab === 'rank';
  const isRadarTab = feedMode && feed.tab === 'radar';
  const isNewTab = feedMode && feed.tab === 'new';
  const isCategoryTab = feedMode && !isRankTab && !isRadarTab && !isNewTab;
  const activeThemes = isCategoryTab ? (themesByGenre[feed.tab] || []) : [];
  const activeBoardMeta = RANK_BOARDS.find(b => b.id === feed?.board) || RANK_BOARDS[0];
  const activeRadarMeta = RADAR_SUBTABS.find(b => b.id === radar.subtab) || RADAR_SUBTABS[0];
  const activeGenreMeta = genres.find(g => g.id === feed?.tab);
  const activeThemeMeta = activeThemes.find(t => t.id === feed?.theme);
  const sectionHeading = isRankTab ? activeBoardMeta.heading
    : isRadarTab ? activeRadarMeta.heading
      : isNewTab ? '近7天新剧'
        : activeGenreMeta ? (activeThemeMeta ? `${activeGenreMeta.label} · ${activeThemeMeta.label}` : activeGenreMeta.label) : '热门推荐';
  const displayedFeedItems = useMemo(() => {
    if (!feedMode || !Array.isArray(feed?.items)) return [];
    if (!isRankTab || !radar.data) return feed.items;
    return feed.items.map(item => {
      const overlay = resolveBoardTrend(radar.data, feed.board, item.seriesId);
      if (!overlay) return item;
      return { ...item, trendPill: overlay.pill, trendTone: overlay.tone, trendExtra: overlay.extra };
    });
  }, [feedMode, feed?.items, feed?.board, isRankTab, radar.data]);
  const displayedRadarItems = useMemo(() => {
    const rows = radar.data?.lists?.[radar.subtab] || [];
    return rows.map(item => {
      const reason = item.reasons?.length ? item.reasons[0]
        : item.rating > 0 && item.tags?.length ? `${item.rating.toFixed(1)}分 · ${item.tags[0]}`
          : item.heat && item.tags?.length ? `${item.heat} · ${item.tags[0]}`
            : item.tags?.slice(0, 2).join(' / ') || item.heat || '';
      return {
        ...item,
        trendPill: item.radarMetric,
        trendTone: item.radarTone,
        radarReason: reason,
      };
    });
  }, [radar.data, radar.subtab]);
  const openRadarDashboard = () => {
    const url = radar.data?.dashboardUrl;
    if (url) nativeCall('openExternal', { url }).catch(() => { });
  };
  const searchButton = <button type="button" className="home-search" onClick={onSearch}><Search size={17} /><span>搜索短剧名称</span></button>;
  const sourceShortcuts = onSources ? <div className="android-source-shortcuts">{searchButton}<button ref={sourceEntry} type="button" className="button" onClick={onSources}><Film size={16} />影视来源</button></div> : searchButton;
  return <>
    <h1 className="visually-hidden">发现短剧</h1>
    {update && <button type="button" className="home-update" onClick={onUpdates}><RefreshCw size={16} /><span>新版本 {update.versionName} 已发布 · 查看更新</span></button>}
    {sourceShortcuts}
    {feedMode && <div className="category-tabs" role="group" aria-label="发现栏目">{mainTabs.map(chip => <button key={chip.id} type="button" aria-pressed={feed.tab === chip.id} disabled={!!feed.busy && feed.tab === chip.id} onClick={() => loadFeed({ tab: chip.id, board: feed.board, sort: feed.sort, theme: '', newGenre: feed.newGenre })}>{chip.label}</button>)}</div>}
    {isRankTab && <div className="filter-chips" role="group" aria-label="热播榜单">{RANK_BOARDS.map(item => <button key={item.id} type="button" aria-pressed={feed.board === item.id} onClick={() => loadFeed({ tab: 'rank', board: item.id })}>{item.label}</button>)}</div>}
    {isRadarTab && <div className="filter-chips" role="group" aria-label="趋势榜单">{RADAR_SUBTABS.map(item => <button key={item.id} type="button" aria-pressed={radar.subtab === item.id} onClick={() => setRadar(prev => ({ ...prev, subtab: item.id }))}>{item.label}</button>)}</div>}
    {isNewTab && <div className="filter-chips" role="group" aria-label="新剧分类">{DEFAULT_GENRES.map(item => <button key={item.id} type="button" aria-pressed={feed.newGenre === item.id} onClick={() => loadFeed({ tab: 'new', newGenre: item.id })}>{item.label}</button>)}</div>}
    {isCategoryTab && !!activeThemes.length && <div className="filter-chips" role="group" aria-label="题材筛选">
      <button type="button" aria-pressed={!feed.theme} onClick={() => loadFeed({ tab: feed.tab, sort: feed.sort, theme: '' })}>全部</button>
      {activeThemes.map(item => <button key={item.id} type="button" aria-pressed={feed.theme === item.id} onClick={() => loadFeed({ tab: feed.tab, sort: feed.sort, theme: item.id })}>{item.label}</button>)}
    </div>}
    {feedError && <div className="category-tabs" role="group" aria-label="短剧分类">{CATEGORIES.map((item) => <button key={item.id} aria-pressed={item.id === category} onClick={() => changeCategory(item.id)}>{item.label}</button>)}</div>}
    {!!continueRows.length && <section className="home-continue" aria-label="继续观看">
      <h2>继续观看</h2>
      <div className="home-continue-row"><PosterGrid items={continueRows} onOpen={onOpen} history /></div>
    </section>}
    {isRadarTab ? <>
      {radar.data && <section className="radar-brief" aria-label="今日趋势要点">
        <div className="radar-brief-head">
          <div className="radar-brief-meta">
            <strong>短剧雷达 · {radar.data.date}</strong>
            <span>已连续追踪 {radar.data.historyDays} 天{radar.data.stale ? ' · 离线缓存' : ''}</span>
          </div>
          <button type="button" className="radar-dash-btn" onClick={openRadarDashboard}><ExternalLink size={14} /><span>完整看板</span></button>
        </div>
        {!!radar.data.insights?.length && <p className="radar-brief-text">{radar.data.insights.slice(0, 2).map(i => i.text).join(' ')}</p>}
        {!!radar.data.risingTags?.length && <div className="radar-rising-tags" aria-label="升温题材">
          <span className="radar-rising-label">升温题材</span>
          {radar.data.risingTags.slice(0, 6).map(t => <span key={t.tag} className="radar-tag-pill">{t.tag}{t.momentum != null && t.momentum > 0 ? ` +${t.momentum.toFixed(1)}%` : ''}</span>)}
        </div>}
      </section>}
      <div className="home-section-head">
        <h2>{sectionHeading}</h2>
        <div className="home-head-actions">
          <button type="button" className="home-next" disabled={!!radar.busy} aria-label="刷新趋势雷达" onClick={() => loadRadar(true)}><RefreshCw size={14} /><span>刷新</span></button>
        </div>
      </div>
      <p className="radar-subtab-hint">{activeRadarMeta.hint}</p>
      <Status busy={!!radar.busy && !displayedRadarItems.length} error={radar.error || ''} preserve={!!displayedRadarItems.length} onRetry={() => loadRadar(true)} empty={!displayedRadarItems.length && { title: '趋势雷达暂无数据', text: '请稍后点右上角刷新重试，或在浏览器查看完整看板。' }}>
        <PosterGrid items={displayedRadarItems} onOpen={onOpen} />
      </Status>
    </> : feedMode ? <>
      <div className="home-section-head">
        <h2>{sectionHeading}</h2>
        <div className="home-head-actions">
          {isCategoryTab && <div className="sort-toggle" role="group" aria-label="排序方式">
            <button type="button" aria-pressed={feed.sort === 'hot_score'} onClick={() => loadFeed({ tab: feed.tab, sort: 'hot_score', theme: feed.theme })}>最热</button>
            <button type="button" aria-pressed={feed.sort === 'online_time'} onClick={() => loadFeed({ tab: feed.tab, sort: 'online_time', theme: feed.theme })}>最新</button>
          </div>}
          <button type="button" className="home-next" disabled={!!feed.busy} aria-label="刷新列表" onClick={() => loadFeed(feed, { refresh: true })}><RefreshCw size={14} /><span>刷新</span></button>
        </div>
      </div>
      <Status busy={!!feed.busy && !displayedFeedItems.length} error={feed.error || ''} preserve={!!displayedFeedItems.length} onRetry={() => loadFeed(feed, { refresh: true })} empty={!displayedFeedItems.length && { title: '暂时没有内容', text: '稍后再来看看，或用搜索找到想看的短剧。' }}>
        <PosterGrid items={displayedFeedItems} onOpen={onOpen} />
      </Status>
      {!!displayedFeedItems.length && <div className="home-more">
        {feed.busy ? <span className="home-more-note">正在加载…</span>
          : feed.hasMore ? <button type="button" className="button" onClick={() => loadFeed(feed, { append: true })}>{isRankTab ? '加载更多榜单' : '加载更多'}</button>
            : <span className="home-more-note">到底了</span>}
      </div>}
    </> : <>
      <div className="home-section-head">
        <h2>为你推荐</h2>
        <button type="button" className="home-next" disabled={shown.busy} aria-label="换一批片单" onClick={nextBatch}><RefreshCw size={15} /><span>换一批</span></button>
      </div>
      <Status busy={shown.busy} error={shown.error} preserve={!!shown.items.length} onRetry={() => loadPage(shown.requestedPage || page, true)} empty={!shown.items.length && { title: '这个分类暂时没有内容', text: '试试其他分类，或稍后回来查看。' }}>
        <PosterGrid items={shown.items} onOpen={onOpen} />
      </Status>
      {(!!shown.items.length || !shown.busy && !shown.error) && <div className="pagination" aria-label="分页"><button className="button" disabled={shown.busy || visiblePage <= 1} onClick={() => loadPage(visiblePage - 1)}>上一页</button><span>第 {visiblePage} 页{shown.totalPages ? ` / ${shown.totalPages}` : ''}{shown.busy ? ' · 读取中' : shown.error && shown.requestedPage !== visiblePage ? ` · 第 ${shown.requestedPage} 页未加载` : ''}</span><button className="button" disabled={shown.busy || !!shown.error || (shown.totalPages ? visiblePage >= shown.totalPages : !shown.items.length)} onClick={() => loadPage(visiblePage + 1)}>下一页</button></div>}
    </>}
  </>;
}

function SearchPage({ onOpen, isTv = false, library = EMPTY_LIBRARY, onOpenLanCompanion = null }) {
  const [keyword, setKeyword] = useState('');
  const [query, setQuery] = useState('');
  const [page, setPage] = useState(1);
  const [reload, setReload] = useState(0);
  const [state, setState] = useState({ items: [], busy: false });
  const [history, setHistory] = useState({ keywords: [], busy: true, error: '' });
  const [hotItems, setHotItems] = useState(() => readHotRankSuggestions());
  const [confirmClear, setConfirmClear] = useState(false);
  const generation = useRef(0);
  const fetching = useRef(false);
  const refreshSearch = useRef(false);
  const results = useRef(null);
  const pageFocus = useRef(null);
  const historyVersion = useRef(0);
  const mounted = useRef(false);
  const input = useRef(null);
  const historyList = useRef(null);
  const clearButton = useRef(null);
  const confirmButton = useRef(null);
  const updateHistory = useCallback(async (method, value) => {
    const version = ++historyVersion.current;
    if (mounted.current) setHistory((previous) => ({ ...previous, busy: true, error: '' }));
    try {
      const keywords = await requestSearchHistory(method, value);
      if (!mounted.current) return;
      if (method === 'clearSearchHistory') setConfirmClear(false);
      if (version !== historyVersion.current) {
        // Mutations are serialized: even an older confirmed commit is the right
        // fallback if the newer queued mutation later fails. A stale read is not.
        if (method !== 'getSearchHistory') setHistory((previous) => ({ ...previous, keywords }));
        return;
      }
      setHistory({ keywords, busy: false, error: '' });
      if (method === 'clearSearchHistory' || method === 'removeSearchHistory') requestAnimationFrame(() => {
        if (!mounted.current || version !== historyVersion.current) return;
        (method === 'removeSearchHistory' ? historyList.current?.querySelector('.history-keyword') : null)?.focus();
        if (method === 'clearSearchHistory' || !keywords.length) input.current?.focus();
      });
    } catch (error) {
      if (!mounted.current || version !== historyVersion.current) return;
      const context = method === 'getSearchHistory' ? '搜索历史读取失败' : method === 'addSearchHistory' ? '搜索已提交，但历史保存失败' : method === 'removeSearchHistory' ? '删除搜索历史未成功' : '清空搜索历史未成功';
      setHistory((previous) => ({ ...previous, busy: false, error: `${context}：${errorText(error)}` }));
    }
  }, []);
  useEffect(() => {
    mounted.current = true;
    updateHistory('getSearchHistory');
    const cached = readHotRankSuggestions();
    if (cached.length) {
      setHotItems(cached);
    } else {
      nativeCall('homeFeed', { mode: 'rank', board: 'hot-drama', genre: 'short_play', sort: 'hot_score', theme: '', offset: 0, sessionId: '' })
        .then(res => { if (mounted.current) setHotItems(rememberHotRankSuggestions(res)); })
        .catch(() => {});
    }
    return () => { mounted.current = false; historyVersion.current++; };
  }, [updateHistory]);
  const suggestionView = useMemo(() => buildSearchSuggestions({
    keyword,
    submittedQuery: query,
    hotItems,
    historyKeywords: history.keywords,
    libraryItems: [...(library?.favorites || []), ...(library?.history || [])],
  }), [keyword, query, hotItems, history.keywords, library?.favorites, library?.history]);
  useEffect(() => { if (confirmClear) confirmButton.current?.focus(); }, [confirmClear]);
  useEffect(() => {
    const current = ++generation.current;
    if (!query) return;
    fetching.current = true;
    const previous = state.query === query ? state : { items: [], query, page: 1 };
    setState({ ...previous, busy: true, error: '', errorCode: undefined, requestedPage: page });
    const refresh = refreshSearch.current;
    refreshSearch.current = false;
    // Pager validation can reject synchronously (for example an expired cursor).
    Promise.resolve().then(() => source.search(query, page, { refresh })).then((result) => {
      if (generation.current !== current) return;
      if (!Array.isArray(result?.items)) throw new Error('来源返回的搜索结果无效，请重试。');
      if (result.page !== undefined && result.page !== page) throw new Error('来源返回的搜索页码不一致，请重试。');
      if (!result.items.length && previous.items.length) {
        // A valid empty terminal page is cached by the pager. Retrying it as a
        // transport failure would loop forever; retain the last useful page and
        // remember this boundary when returning through earlier cached pages.
        if (result.hasMore === false && page > (previous.page || 1)) {
          fetching.current = false;
          setState({ ...previous, busy: false, error: '', errorCode: undefined, hasMore: false,
            endBeforePage: Math.min(previous.endBeforePage || page, page), requestedPage: previous.page || 1,
            notice: [previous.notice, `没有更多结果，仍显示第 ${previous.page || 1} 页。`].filter(Boolean).join(' ') });
          return;
        }
        throw new Error('这次未返回搜索结果，请重试。');
      }
      fetching.current = false;
      const atKnownEnd = previous.endBeforePage && page + 1 >= previous.endBeforePage;
      setState({ ...result, query, page: result.page || page, requestedPage: page, busy: false,
        endBeforePage: previous.endBeforePage,
        ...(atKnownEnd ? { hasMore: false, notice: [result.notice, `没有更多结果，仍显示第 ${page} 页。`].filter(Boolean).join(' ') } : {}) });
    }).catch((error) => {
      if (generation.current !== current) return;
      fetching.current = false;
      setState({ ...previous, busy: false, query, requestedPage: page, error: errorText(error), errorCode: error?.code });
    });
    return () => { generation.current++; };
  }, [query, page, reload]);
  useEffect(() => {
    if (state.busy || !pageFocus.current) return;
    const previous = pageFocus.current;
    pageFocus.current = null;
    // A disabled paging button may lose focus while loading. Restore remote
    // navigation to the new results, unless the user moved elsewhere meanwhile.
    if (!results.current || results.current.closest('[hidden]') || (document.activeElement !== previous && document.activeElement !== document.body)) return;
    const next = results.current.querySelector('.poster, .error-state button, .search-pagination button:not(:disabled)');
    next?.focus();
    next?.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  }, [state.busy]);
  const runSearch = (raw) => {
    const value = raw.trim();
    if (!value || value.length > 100) return;
    // Invalidate immediately, before effects run: an older keyword/page reply
    // must not replace a just-submitted search. Repeating a word starts at page 1.
    generation.current++;
    fetching.current = true;
    refreshSearch.current = true;
    pageFocus.current = null;
    setState(previous => previous.query === value ? { ...previous, busy: true, error: '', errorCode: undefined, endBeforePage: undefined, requestedPage: 1 } : { busy: true, items: [], query: value, page: 1, requestedPage: 1 });
    setKeyword(value); setQuery(value); setPage(1); setReload((n) => n + 1);
    updateHistory('addSearchHistory', value);
  };
  const runSearchRef = useRef(runSearch);
  runSearchRef.current = runSearch;
  useEffect(() => {
    const consumePending = () => {
      const pending = window.__pendingHongguoSearch;
      if (pending && pending.keyword && Date.now() - (pending.ts || 0) < 30000) {
        delete window.__pendingHongguoSearch;
        runSearchRef.current(String(pending.keyword));
      }
    };
    consumePending();
    const onPush = (ev) => {
      const kw = ev?.detail?.keyword;
      if (kw) {
        delete window.__pendingHongguoSearch;
        runSearchRef.current(String(kw));
      }
    };
    window.addEventListener('hongguopushsearch', onPush);
    return () => window.removeEventListener('hongguopushsearch', onPush);
  }, []);
  const visiblePage = state.page || 1;
  const loadPage = (nextPage, refresh = false) => {
    if (fetching.current || nextPage < 1) return;
    fetching.current = true;
    refreshSearch.current = refresh;
    generation.current++;
    pageFocus.current = results.current?.contains(document.activeElement) ? document.activeElement : null;
    setState(previous => ({ ...previous, busy: true, error: '', errorCode: undefined, requestedPage: nextPage }));
    setPage(nextPage); setReload((n) => n + 1);
  };
  const submit = (event) => { event.preventDefault(); runSearch(keyword); };
  const cancelClear = () => { setConfirmClear(false); clearButton.current?.focus(); };
  return <>
    <header className="page-heading heading-actions">
      <div><h1>搜索短剧</h1></div>
      {isTv && onOpenLanCompanion && <div className="heading-buttons"><button type="button" className="button" onClick={onOpenLanCompanion}>手机扫码搜剧 / 粘贴分享链接</button></div>}
    </header>
    <form className="search-form" onSubmit={submit}><div className="search-controls"><input ref={input} id="search-keyword" type="search" value={keyword} onChange={(event) => setKeyword(event.target.value)} placeholder={isTv ? '按确认键输入剧名' : '搜索短剧名称'} aria-label="搜索短剧名称" maxLength={100} enterKeyHint="search" /><button className="button primary" type="submit" disabled={!keyword.trim()}><Search />搜索</button></div></form>
    {!!suggestionView.items.length && <section className="search-suggestions" aria-labelledby="search-suggestions-title">
      <header>
        <h2 id="search-suggestions-title">{suggestionView.mode === 'realtime' ? '实时联想' : '热播热搜'}</h2>
        <span className="search-suggestions-note">{suggestionView.mode === 'realtime' ? '点选即刻搜索' : '红果实时热榜推荐'}</span>
      </header>
      <div className="search-suggestions-grid">
        {suggestionView.items.map(item => (
          <button key={`${item.kind}-${item.title}`} type="button" className="search-suggest-chip" onClick={() => runSearch(item.title)} aria-label={`搜索推荐：${item.title}`}>
            {suggestionView.mode === 'hot' && item.rank > 0 && <span className={`search-suggest-rank${item.rank <= 3 ? ` top-${item.rank}` : ''}`}>{item.rank}</span>}
            <span className="search-suggest-title">{item.title}</span>
            {!!item.badge && <span className="search-suggest-badge">{item.badge}</span>}
          </button>
        ))}
      </div>
    </section>}
    {(history.busy || history.error || !!history.keywords.length) && <section className="search-history" aria-labelledby="search-history-title" aria-busy={history.busy}>
      <header><h2 id="search-history-title">最近搜索</h2><button ref={clearButton} className="history-clear" type="button" disabled={history.busy || !history.keywords.length} onClick={() => setConfirmClear(true)} aria-expanded={confirmClear} aria-controls="search-history-confirm">清空</button></header>
      {confirmClear && <div id="search-history-confirm" className="search-history-confirm" role="group" aria-label="确认清空搜索历史"><p>确认清空全部搜索历史？</p><div><button ref={confirmButton} className="button" type="button" disabled={history.busy} onClick={() => updateHistory('clearSearchHistory')}>{history.busy ? '清空中…' : '确认清空'}</button><button className="button" type="button" disabled={history.busy} onClick={cancelClear}>取消</button></div></div>}
      {history.error && <div className="search-history-error" role="alert"><p>{history.error}</p><button type="button" className="history-clear" disabled={history.busy} onClick={() => updateHistory('getSearchHistory')}>重试</button></div>}
      {!!history.keywords.length && <ul ref={historyList} className="search-history-list">{history.keywords.map((value) => <li key={value}><button type="button" className="history-keyword" onClick={() => runSearch(value)} aria-label={`搜索：${value}`}>{value}</button><button type="button" className="history-remove" disabled={history.busy} onClick={() => updateHistory('removeSearchHistory', value)} aria-label={`删除搜索历史：${value}`} title={`删除“${value}”`}><span aria-hidden="true">×</span></button></li>)}</ul>}
    </section>}
    {query && <section ref={results} aria-label="搜索结果" aria-busy={state.busy}>
      <p className="result-caption">“{query}”{!state.busy && !state.error ? state.totalKnown !== false && Number.isSafeInteger(state.total) ? ` · 共 ${state.total} 个结果` : ` · 本页 ${state.items.length} 个结果` : ''}</p>
      {!state.busy && !state.error && state.notice && <p className="result-caption" role="status">{state.notice}</p>}
      <Status busy={state.busy} error={state.error} preserve={!!state.items.length} errorTitle={state.errorCode === 'SEARCH_EXPIRED' ? '搜索已过期' : undefined} retryLabel={state.errorCode === 'SEARCH_EXPIRED' ? '重新搜索' : undefined} onRetry={() => state.errorCode === 'SEARCH_EXPIRED' ? runSearch(query) : loadPage(state.requestedPage || page, (state.requestedPage || page) === 1)} empty={!state.items.length && { title: visiblePage > 1 ? '这一页没有更多结果' : '未找到相关短剧', text: '试试换个关键词。' }}><PosterGrid items={state.items} onOpen={onOpen} /></Status>
      <div className="pagination search-pagination" aria-label="搜索结果分页">
        <button type="button" className="button" disabled={state.busy || visiblePage <= 1} onClick={() => loadPage(visiblePage - 1)}>上一页</button>
        <span className="search-page-status" aria-live="polite">第 {visiblePage} 页{state.totalPages ? ` / ${state.totalPages}` : ''}{state.busy ? ' · 读取中' : state.error && state.requestedPage !== visiblePage ? ` · 第 ${state.requestedPage} 页未加载` : ''}</span>
        <button type="button" className="button" disabled={state.busy || !!state.error || !state.hasMore} onClick={() => loadPage(visiblePage + 1)}>下一页</button>
      </div>
    </section>}
  </>;
}

function Library({ library, error, busy, onRetry, onOpen, onAccount, onLibrary, notify }) {
  const [view, setView] = useState('favorites');
  const [historyView, setHistoryView] = useState('all');
  const [confirmClear, setConfirmClear] = useState(false);
  const [historyBusy, setHistoryBusy] = useState(false);
  const [batchMode, setBatchMode] = useState(false);
  const [selectedIds, setSelectedIds] = useState(() => new Set());
  const items = library[view] || [];
  // 观看记录删除：以设备返回的最新库视图整体替换，失败仅提示不动列表。
  const applyHistoryResult = result => {
    if (!result) return;
    onLibrary({ favorites: result.favorites || [], history: result.history || [], projection: result.projection || null, owner: result.owner });
  };
  const removeRow = async item => {
    if (historyBusy) return;
    setHistoryBusy(true);
    try { applyHistoryResult(await nativeCall('removeHistory', { seriesId: item.seriesId })); }
    catch (cause) { notify(`删除未成功：${errorText(cause)}`); }
    finally { setHistoryBusy(false); }
  };
  const toggleSelect = id => {
    setSelectedIds(prev => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  };
  const removeSelected = async () => {
    if (historyBusy || !selectedIds.size) return;
    setHistoryBusy(true);
    try {
      const ids = [...selectedIds];
      applyHistoryResult(await nativeCall('removeHistoryBatch', { seriesIds: ids }));
      setSelectedIds(new Set());
      setBatchMode(false);
      notify(`已删除 ${ids.length} 条观看记录`);
    } catch (cause) {
      notify(`批量删除未成功：${errorText(cause)}`);
    } finally {
      setHistoryBusy(false);
    }
  };
  const clearAll = async () => {
    setHistoryBusy(true);
    try { applyHistoryResult(await nativeCall('clearHistory')); setConfirmClear(false); setBatchMode(false); setSelectedIds(new Set()); }
    catch (cause) { notify(`清空未成功：${errorText(cause)}`); }
    finally { setHistoryBusy(false); }
  };
  // Completed means the last episode played near its end; hints only inform, never hide.
  const rows = useMemo(() => {
    const { decorate } = withHistoryHints(library.history || []);
    return (library.history || []).map(decorate);
  }, [library.history]);
  const shown = view === 'history' ? filterHistory(rows, historyView) : items;
  const allShownSelected = view === 'history' && shown.length > 0 && shown.every(row => selectedIds.has(row.seriesId));
  const toggleSelectAllShown = () => {
    setSelectedIds(prev => {
      const next = new Set(prev);
      if (allShownSelected) {
        for (const row of shown) next.delete(row.seriesId);
      } else {
        for (const row of shown) if (row?.seriesId) next.add(row.seriesId);
      }
      return next;
    });
  };
  const completedCount = useMemo(() => (library.history || []).filter(row => completedEpisode(row)).length, [library.history]);
  return <>
    <header className="page-heading heading-actions">
      <div><h1>我的追剧</h1></div>
      <div className="heading-buttons">
        {view === 'history' && !!(library.history || []).length && (batchMode ? <>
          <button type="button" className="button" disabled={historyBusy || !shown.length} onClick={toggleSelectAllShown}>{allShownSelected ? '取消全选' : '全选'}</button>
          <button type="button" className="button primary" disabled={historyBusy || !selectedIds.size} onClick={removeSelected}>{historyBusy ? '正在删除…' : `删除已选 (${selectedIds.size})`}</button>
          <button type="button" className="button" disabled={historyBusy} onClick={() => { setBatchMode(false); setSelectedIds(new Set()); }}>完成</button>
        </> : <>
          <button type="button" className="button" onClick={() => { setBatchMode(true); setSelectedIds(new Set()); setConfirmClear(false); }}>批量管理</button>
          <button type="button" className="button" onClick={() => setConfirmClear(true)}>清空记录</button>
        </>)}
        <button type="button" className="button" onClick={onAccount}>账号</button>
      </div>
    </header>
    <div className="section-tabs" role="group" aria-label="我的内容"><button aria-pressed={view === 'favorites'} onClick={() => { setView('favorites'); setBatchMode(false); setSelectedIds(new Set()); }}><Heart />追剧 ({library.favorites.length})</button><button aria-pressed={view === 'history'} onClick={() => { setView('history'); setConfirmClear(false); }}><Clock />观看历史 ({library.history.length})</button></div>
    {view === 'history' && <div className="section-tabs" role="group" aria-label="观看状态">
      <button aria-pressed={historyView === 'all'} onClick={() => setHistoryView('all')}>全部 ({(library.history || []).length})</button>
      <button aria-pressed={historyView === 'watching'} onClick={() => setHistoryView('watching')}>未看完 ({(library.history || []).length - completedCount})</button>
      <button aria-pressed={historyView === 'completed'} onClick={() => setHistoryView('completed')}>已看完 ({completedCount})</button>
    </div>}
    {library.projection?.[view === 'favorites' ? 'favoritesHasMore' : 'historyHasMore'] && <p className="account-note" role="status">当前展示最近 {items.length} 项；完整记录已保存在账号库，较早剧集的原生播放进度仍保留。</p>}
    {view === 'history' && confirmClear && <div className="search-history-confirm" role="group" aria-label="确认清空观看记录"><p>清空这台设备上的全部观看记录？</p><div><button className="button" type="button" disabled={historyBusy} onClick={clearAll}>{historyBusy ? '正在更新…' : '确认清空'}</button><button className="button" type="button" disabled={historyBusy} onClick={() => setConfirmClear(false)}>取消</button></div></div>}
    <Status busy={busy} error={error} preserve={!!shown.length} onRetry={onRetry} empty={!shown.length && { title: view === 'favorites' ? '还没有追剧' : historyView === 'completed' ? '还没有看完的短剧' : historyView === 'watching' ? '没有正在观看的短剧' : '还没有观看记录', text: view === 'favorites' ? '打开短剧详情，点击「加入追剧」。' : '播放短剧后，进度会自动记录。' }}><PosterGrid items={shown} onOpen={onOpen} history={view === 'history'} onDelete={view === 'history' && !batchMode ? removeRow : undefined} selectable={view === 'history' && batchMode} selectedIds={selectedIds} onToggleSelect={toggleSelect} /></Status>
  </>;
}

function Downloads({ notify }) {
  const [state, setState] = useState({ busy: true, items: [], merged: [] });
  const [batchJob, setBatchJob] = useState(null);
  const [opening, setOpening] = useState(null);
  const [confirm, setConfirm] = useState(null);
  const [deleting, setDeleting] = useState(null);
  const [deleteError, setDeleteError] = useState('');
  const alive = useRef(false);
  const fetching = useRef(false);
  const loaded = useRef(false);
  const queuedRefresh = useRef(false);
  const readEpoch = useRef(0);
  const operation = useRef(null);
  const deletedIds = useRef(new Set());
  const deletedMergedIds = useRef(new Set());
  const list = useRef(null);
  const refreshButton = useRef(null);
  const cancelButton = useRef(null);
  const restoreIndex = useRef(null);

  // Keep one list RPC across refreshes/mutations. Invalidating an old read does
  // not launch a replacement until that read settles, even after deletion.
  const refresh = useCallback(async function refresh(force = false) {
    if (!alive.current || document.visibilityState === 'hidden' || operation.current) return;
    if (fetching.current) { if (force) queuedRefresh.current = true; return; }
    fetching.current = true;
    const epoch = ++readEpoch.current;
    setState(previous => ({ ...previous, busy: true, error: '' }));
    try {
      const [result, merged] = await Promise.all([nativeCall('getDownloads'), nativeCall('getMergedVideos').catch(() => [])]);
      if (alive.current && epoch === readEpoch.current) {
        setState({ busy: false, items: (Array.isArray(result) ? result : []).filter(item => !deletedIds.current.has(item.id)), merged: (Array.isArray(merged) ? merged : []).filter(entry => !deletedMergedIds.current.has(entry.id)) });
        loaded.current = true;
      }
    } catch (error) {
      if (alive.current && epoch === readEpoch.current) setState(previous => ({ ...previous, busy: false, error: errorText(error) }));
    } finally {
      fetching.current = false;
      if (alive.current && queuedRefresh.current) { queuedRefresh.current = false; refresh(true); }
    }
  }, []);
  useEffect(() => {
    alive.current = true;
    refresh();
    nativeCall('getBatchDownloadStatus').then(st => { if (alive.current && st?.total > 0) setBatchJob(st); }).catch(() => {});
    const onBatch = ev => {
      const st = ev?.detail;
      if (!alive.current || !st) return;
      setBatchJob(st);
      if (st.done > 0) refresh(true);
    };
    const interval = setInterval(() => { if (loaded.current) refresh(); }, 2500);
    const onVisible = () => { if (document.visibilityState !== 'hidden') refresh(); };
    const onResume = () => refresh();
    document.addEventListener('visibilitychange', onVisible);
    window.addEventListener('androidresume', onResume);
    window.addEventListener('androidbatchdownloadchanged', onBatch);
    return () => {
      alive.current = false; readEpoch.current++; queuedRefresh.current = false;
      clearInterval(interval); document.removeEventListener('visibilitychange', onVisible);
      window.removeEventListener('androidresume', onResume);
      window.removeEventListener('androidbatchdownloadchanged', onBatch);
    };
  }, [refresh]);

  const cancelConfirmation = useCallback(() => {
    if (operation.current?.kind !== 'confirm') return;
    operation.current = null; setConfirm(null); setDeleteError('');
    refresh(true);
  }, [refresh]);
  useEffect(() => {
    const back = event => {
      const kind = operation.current?.kind;
      if (['confirm', 'delete'].includes(kind)) { event.preventDefault(); cancelConfirmation(); return; }
      if (kind === 'group-delete') event.preventDefault();
    };
    window.addEventListener('androiddownloadback', back);
    return () => window.removeEventListener('androiddownloadback', back);
  }, [cancelConfirmation]);
  useEffect(() => {
    if (confirm) { if (deleting === null) cancelButton.current?.focus(); return; }
    if (restoreIndex.current === null || opening !== null || deleting !== null) return;
    const buttons = list.current?.querySelectorAll('.download-delete') || [];
    const target = buttons[Math.min(restoreIndex.current, buttons.length - 1)] || (!state.busy && refreshButton.current);
    if (target && !target.disabled) { target.focus(); restoreIndex.current = null; }
  }, [confirm, deleting, opening, state.items, state.busy]);

  const askDelete = (item, index) => {
    if (operation.current) return;
    operation.current = { kind: 'confirm', key: String(item.id) };
    readEpoch.current++; restoreIndex.current = index;
    setState(previous => ({ ...previous, busy: false }));
    setDeleteError(''); setConfirm({ kind: 'episode', key: String(item.id), ...item });
  };
  const askDeleteMerged = (entry, group) => {
    if (operation.current) return;
    operation.current = { kind: 'confirm', key: `m${entry.id}` };
    readEpoch.current++;
    setState(previous => ({ ...previous, busy: false }));
    setDeleteError(''); setConfirm({ kind: 'merged', key: `m${entry.id}`, groupTitle: group.title, ...entry });
  };
  const askDeleteGroup = (group, mergedCount) => {
    if (operation.current) return;
    operation.current = { kind: 'confirm', key: `g${group.seriesId}` };
    readEpoch.current++;
    setState(previous => ({ ...previous, busy: false }));
    setDeleteError('');
    setConfirm({ kind: 'group', key: `g${group.seriesId}`, seriesId: group.seriesId, title: group.title, count: group.items.length, mergedCount, active: group.items.some(activeDownload) });
  };
  const remove = async () => {
    const selected = operation.current;
    if (selected?.kind !== 'confirm' || !confirm || selected.key !== confirm.key) return;
    if (confirm.kind === 'group') { await removeGroup(); return; }
    const deletingMerged = confirm.kind === 'merged';
    const id = confirm.id;
    operation.current = { kind: 'delete', key: selected.key };
    readEpoch.current++; setDeleting(deletingMerged ? `m${id}` : id); setDeleteError('');
    try {
      const result = deletingMerged
        ? await nativeCall('deleteMergedVideo', { id, confirmed: true })
        : await nativeCall('deleteDownload', { id, confirmed: true });
      if (!alive.current) return;
      if (result?.deleted !== true || result.id !== id) throw new Error('删除结果未确认，请重试。');
      if (deletingMerged) {
        deletedMergedIds.current.add(id);
        setState(previous => ({ ...previous, busy: false, merged: previous.merged.filter(entry => entry.id !== id) }));
      } else {
        deletedIds.current.add(id);
        setState(previous => ({ ...previous, busy: false, items: previous.items.filter(item => item.id !== id) }));
      }
      setConfirm(null); operation.current = null;
      refresh(true);
    } catch (error) {
      if (alive.current) { operation.current = { kind: 'confirm', key: selected.key }; setDeleteError(errorText(error)); }
    } finally {
      if (alive.current) setDeleting(null);
    }
  };
  const removeGroup = async () => {
    const group = confirm;
    operation.current = { kind: 'group-delete', seriesId: group.seriesId };
    readEpoch.current++; setDeleting(group.key); setDeleteError('');
    try {
      for (const item of state.items) {
        if ((item.seriesId || `single-${item.id}`) !== group.seriesId) continue;
        const result = await nativeCall('deleteDownload', { id: item.id, confirmed: true });
        if (result?.deleted !== true || result.id !== item.id) throw new Error('删除结果未确认，请重试。');
        deletedIds.current.add(item.id);
      }
      for (const entry of state.merged) {
        if (entry.seriesId !== group.seriesId) continue;
        const result = await nativeCall('deleteMergedVideo', { id: entry.id, confirmed: true });
        if (result?.deleted !== true || result.id !== entry.id) throw new Error('删除结果未确认，请重试。');
        deletedMergedIds.current.add(entry.id);
      }
      if (!alive.current) return;
      setState(previous => ({ ...previous, busy: false,
        items: previous.items.filter(item => (item.seriesId || `single-${item.id}`) !== group.seriesId),
        merged: previous.merged.filter(entry => entry.seriesId !== group.seriesId) }));
      setConfirm(null); operation.current = null;
      notify(`已删除整部《${group.title}》`);
      refresh(true);
    } catch (error) {
      if (alive.current) {
        setState(previous => ({ ...previous, busy: false,
          items: previous.items.filter(item => !deletedIds.current.has(item.id)),
          merged: previous.merged.filter(entry => !deletedMergedIds.current.has(entry.id)) }));
        operation.current = { kind: 'confirm', key: group.key };
        setDeleteError(errorText(error));
      }
    } finally {
      if (alive.current) setDeleting(null);
    }
  };
  const open = async id => {
    if (operation.current) return;
    operation.current = { kind: 'open', id }; setOpening(id);
    try { await nativeCall('playDownload', { id, ...getPlaybackPreferences() }); }
    catch (error) { if (alive.current) notify(errorText(error)); }
    finally { if (alive.current) { operation.current = null; setOpening(null); } }
  };
  const openMerged = async id => {
    if (operation.current) return;
    operation.current = { kind: 'open', id: `m${id}` }; setOpening(`m${id}`);
    try { await nativeCall('playMergedVideo', { id, ...getPlaybackPreferences() }); }
    catch (error) { if (alive.current) notify(errorText(error)); }
    finally { if (alive.current) { operation.current = null; setOpening(null); } }
  };
  const statuses = { pending: '等待下载', running: '正在下载', paused: '已暂停', success: '下载完成', failed: '下载失败' };
  const activeDownload = item => ['pending', 'running', 'paused'].includes(item.status);
  const locked = !!confirm || deleting !== null || opening !== null;
  // Same-series merge: every completed episode of one series, offered per group.
  const [merging, setMerging] = useState('');
  const groups = {};
  for (const item of state.items) {
    if (item.status !== 'success' || !item.seriesId) continue;
    const group = groups[item.seriesId] || (groups[item.seriesId] = { seriesId: item.seriesId, title: item.title || '短剧', count: 0 });
    group.count++;
  }
  const mergeable = Object.values(groups).filter(group => group.count >= 2);
  // Group every download row under its series header, video-app style.
  const [openGroups, setOpenGroups] = useState(null);
  const seriesGroups = [];
  const bySeries = new Map();
  state.items.forEach(item => {
    const key = item.seriesId || `single-${item.id}`;
    let group = bySeries.get(key);
    if (!group) { group = { seriesId: key, title: item.title || '短剧', items: [], done: 0, bytes: 0 }; bySeries.set(key, group); seriesGroups.push(group); }
    group.items.push(item);
    if (item.status === 'success') group.done++;
    group.bytes += item.downloadedBytes || 0;
  });
  // A merged video outlives the episodes it was built from: keep its group visible.
  (state.merged || []).forEach(entry => {
    if (!entry.seriesId || bySeries.has(entry.seriesId)) return;
    const group = { seriesId: entry.seriesId, title: entry.title || '短剧', items: [], done: 0, bytes: 0 };
    bySeries.set(entry.seriesId, group); seriesGroups.push(group);
  });
  const groupOpen = group => openGroups === null ? seriesGroups.length <= 1 || group === seriesGroups[0] : openGroups.has(group.seriesId);
  const toggleGroup = group => {
    setOpenGroups(previous => {
      const base = previous === null ? new Set(seriesGroups.filter(entry => groupOpen(entry)).map(entry => entry.seriesId)) : new Set(previous);
      if (base.has(group.seriesId)) base.delete(group.seriesId); else base.add(group.seriesId);
      return base;
    });
  };
  const merge = async group => {
    if (merging) return;
    setMerging(group.seriesId);
    try {
      const result = await nativeCall('mergeDownloads', { seriesId: group.seriesId }, 600000);
      if (alive.current) notify(`已合并 ${result.episodes} 集 · 合并版已加入本剧分组，可直接播放`);
      refresh(true);
    } catch (error) { if (alive.current) notify(errorText(error)); }
    finally { if (alive.current) setMerging(''); }
  };
  const mergedOf = seriesId => (state.merged || []).filter(entry => entry.seriesId === seriesId);
  return <>
    <header className="page-heading heading-actions"><div><h1>下载</h1><p>系统下载任务与设备上的离线视频。</p></div><button ref={refreshButton} className="button" onClick={() => refresh(true)} disabled={state.busy || locked} aria-label="刷新下载列表"><RefreshCw /><span>刷新</span></button></header>
    {batchJob?.running && <div className="batch-panel" role="status" aria-label="后台批量下载队列" style={{ marginBottom: 12 }}>
      <p>后台批量入队中：{batchJob.title || '短剧'}（第 {batchJob.start}–{batchJob.end} 集） · {batchJob.done} / {batchJob.total}{batchJob.failed?.length ? ` · 失败 ${batchJob.failed.length}` : ''}</p>
      <progress value={batchJob.done} max={Math.max(1, batchJob.total)} aria-label="后台批量下载进度" />
      <div className="about-links"><button type="button" className="button" onClick={() => nativeCall('cancelBatchDownload').catch(() => {})}>停止后续取源</button></div>
    </div>}
    {confirm && <div className="download-confirm" role="group" aria-label="确认删除下载">
      {confirm.kind === 'episode' && <>
        <h2>{activeDownload(confirm) ? '取消并删除这个下载？' : '删除这个下载？'}</h2>
        <p>{confirm.title || '短剧'} · 第 {confirm.index} 集</p>
        <p>{activeDownload(confirm) ? '将取消下载，并删除本机视频文件和下载记录。' : '将删除本机视频文件和下载记录。'}收藏和观看历史会保留。</p>
      </>}
      {confirm.kind === 'merged' && <>
        <h2>删除这个合并版视频？</h2>
        <p>{confirm.groupTitle || confirm.title || '短剧'} · 合并版 · {confirm.episodes} 集</p>
        <p>将删除合并后的完整视频文件和记录，各单集下载不受影响。收藏和观看历史会保留。</p>
      </>}
      {confirm.kind === 'group' && <>
        <h2>{confirm.active ? '取消并删除整部下载？' : '删除整部下载？'}</h2>
        <p>{confirm.title} · {confirm.count} 集{confirm.mergedCount > 0 ? ` · 合并版 × ${confirm.mergedCount}` : ''}</p>
        <p>将删除本剧全部离线视频（含未完成任务与合并版）及下载记录。收藏和观看历史会保留。</p>
      </>}
      {deleteError && <p className="download-delete-error" role="alert">{deleteError}</p>}
      <div className="download-confirm-actions"><button ref={cancelButton} type="button" className="button" onClick={cancelConfirmation} disabled={deleting !== null}>取消</button><button type="button" className="button download-destructive" onClick={remove} disabled={deleting !== null}>{deleting !== null ? '删除中…' : '确认删除'}</button></div>
    </div>}
    <Status busy={state.busy} error={state.error} preserve={!!state.items.length || !!(state.merged || []).length} onRetry={() => refresh(true)} empty={!state.items.length && !(state.merged || []).length && { title: '还没有下载任务', text: '在短剧详情中选择一集，点「下载」；或多集用「批量下载」。' }}>
      <div className="download-list" ref={list}>{seriesGroups.map(group => {
        const expanded = groupOpen(group);
        const doneLabel = group.done >= group.items.length ? `${group.items.length} 集` : `${group.done}/${group.items.length} 集`;
        const mergeInfo = mergeable.find(entry => entry.seriesId === group.seriesId);
        const groupMerged = mergedOf(group.seriesId);
        return <div className="download-group" key={group.seriesId}>
          <div className="download-group-header">
            <button type="button" className="download-group-toggle" onClick={() => toggleGroup(group)} disabled={locked} aria-expanded={expanded}><strong>{group.title}</strong><span className="download-group-meta">{doneLabel} · {byteText(group.bytes)}</span><span className="download-group-chev">{expanded ? '收起' : '展开'}</span></button>
            {mergeInfo && <button type="button" className="button download-group-merge" disabled={locked || merging !== ''} onClick={() => merge(mergeInfo)}>{merging === group.seriesId ? '合并中…' : '合并本剧'}</button>}
            <button type="button" className="button download-group-delete" aria-label={`删除整部 ${group.title}`} disabled={locked} onClick={() => askDeleteGroup(group, groupMerged.length)}>删除整部</button>
          </div>
          {expanded && group.items.map(item => {
            const percent = item.totalBytes > 0 ? Math.min(100, Math.max(0, Math.round(item.downloadedBytes / item.totalBytes * 100))) : null;
            return <article className="download-row" key={item.id}><div className="download-icon"><Download size={24} /></div><div className="download-info"><h2>第 {item.index} 集</h2><p className={item.status === 'failed' ? 'text-error' : ''}>{statuses[item.status] || item.status}{percent !== null && item.status !== 'success' ? ` · ${percent}%` : ''} · {byteText(item.downloadedBytes)}{item.totalBytes > 0 ? ` / ${byteText(item.totalBytes)}` : ''}</p>{item.status === 'running' && <progress value={percent ?? undefined} max="100" aria-label={`${group.title}第 ${item.index} 集下载进度`} />}{item.reason && item.status !== 'success' ? <p className="download-reason">{item.reason}</p> : null}</div><div className="download-actions">{item.status === 'success' && <button type="button" className="button" onClick={() => open(item.id)} disabled={locked}><Play />{opening === item.id ? '打开中…' : '播放'}</button>}<button type="button" className="button download-delete" aria-label={`${activeDownload(item) ? '取消并删除' : '删除'} ${group.title} 第 ${item.index} 集`} onClick={() => askDelete(item, group.items.indexOf(item))} disabled={locked}>{activeDownload(item) ? '取消并删除' : '删除'}</button></div></article>;
          })}
          {expanded && groupMerged.map(entry => <article className="download-row merged-row" key={`m${entry.id}`}>
            <div className="download-icon"><Film size={24} /></div>
            <div className="download-info"><h2>合并版 · {entry.episodes} 集</h2><p className={entry.status === 'missing' ? 'text-error' : ''}>{entry.status === 'missing' ? '文件缺失 · 请重新合并' : `下载完成 · ${byteText(entry.bytes)}`}</p></div>
            <div className="download-actions">{entry.status === 'success' && <button type="button" className="button" onClick={() => openMerged(entry.id)} disabled={locked}><Play />{opening === `m${entry.id}` ? '打开中…' : '播放'}</button>}<button type="button" className="button download-delete" aria-label={`删除 ${group.title} 合并版`} onClick={() => askDeleteMerged(entry, group)} disabled={locked}>删除</button></div>
          </article>)}
        </div>;
      })}</div>
    </Status>
  </>;
}

function About({ info, notify, accountFocus, announcementsRef, juguoSettings, sourcesSettings, tvboxSettings }) {
  const [cache, setCache] = useState({ busy: true });
  const [clearing, setClearing] = useState(false);
  const mounted = useRef(true);
  const refreshCache = useCallback(async () => {
    try { const result = await nativeCall('getPlaybackCache'); if (mounted.current) setCache({ ...result, busy: false }); }
    catch (error) { if (mounted.current) setCache((previous) => ({ ...previous, busy: false, error: errorText(error) })); }
  }, []);
  useEffect(() => { mounted.current = true; refreshCache(); window.addEventListener('androidresume', refreshCache); return () => { mounted.current = false; window.removeEventListener('androidresume', refreshCache); }; }, [refreshCache]);
  const clearCache = async () => {
    setClearing(true);
    try { const result = await nativeCall('clearPlaybackCache'); if (mounted.current) { notify(`已清理 ${result.removed || 0} 个播放缓存 · ${byteText(result.bytes)}`); await refreshCache(); } }
    catch (error) { if (mounted.current) setCache((previous) => ({ ...previous, error: errorText(error) })); }
    finally { if (mounted.current) setClearing(false); }
  };
  const [resettingIdentity, setResettingIdentity] = useState(false);
  const resetIdentity = async () => {
    setResettingIdentity(true);
    try {
      const result = await nativeCall('resetPlaybackIdentity');
      if (mounted.current) notify(result?.discarded ? '播放身份已重置，下次播放将注册全新匿名身份。' : '本机没有已保存的播放身份，下次播放将注册全新匿名身份。');
    }
    catch (error) { if (mounted.current) notify(errorText(error)); }
    finally { if (mounted.current) setResettingIdentity(false); }
  };
  const [runtimeConfig, setRuntimeConfig] = useState({ busy: true });
  const [refreshingConfig, setRefreshingConfig] = useState(false);
  const [autoAudio, setAutoAudio] = useState(false);
  const [autoAudioBusy, setAutoAudioBusy] = useState(false);
  const [tvPortrait, setTvPortrait] = useState(false);
  const [tvPortraitBusy, setTvPortraitBusy] = useState(false);
  const [tvReceiver, setTvReceiver] = useState({ enabled: true, running: false, deviceName: '红果 TV', ip: '', port: 0, busy: false });
  const [lanCompanion, setLanCompanion] = useState({ running: false, url: '', qrDataUrl: '', busy: false });
  const [aboutTvbox, setAboutTvbox] = useState({ configs: [], activeConfigId: '', allowJar: false, sitesCount: 0, busy: false });
  const [aboutTvboxUrl, setAboutTvboxUrl] = useState('');
  const applyAboutTvboxState = useCallback((st) => {
    if (!mounted.current || !st) return;
    setAboutTvbox({
      configs: Array.isArray(st.configs) ? st.configs : [],
      activeConfigId: st.activeConfigId || '',
      allowJar: !!st.allowJar,
      sitesCount: Array.isArray(st.sites) ? st.sites.length : 0,
      busy: false,
    });
  }, []);
  const loadAboutTvbox = useCallback(async () => {
    if (!hasAndroidTvBox()) return;
    try {
      const st = await tvboxCall('getState');
      applyAboutTvboxState(st);
    } catch (_) { }
  }, [applyAboutTvboxState]);
  const submitAboutTvboxUrl = async (event) => {
    event?.preventDefault?.();
    const clean = aboutTvboxUrl.trim();
    if (!hasAndroidTvBox() || !clean || aboutTvbox.busy) return;
    setAboutTvbox(prev => ({ ...prev, busy: true }));
    try {
      const st = await tvboxCall('addConfigUrl', { name: '', url: clean }, 45000);
      applyAboutTvboxState(st);
      setAboutTvboxUrl('');
      if (tvboxSettings && !tvboxSettings.enabled) tvboxSettings.onToggle(true);
      notify(`已导入并启用自定义 TVBox 接口（共 ${Array.isArray(st?.sites) ? st.sites.length : 0} 站）`);
    } catch (err) {
      if (mounted.current) { setAboutTvbox(prev => ({ ...prev, busy: false })); notify(errorText(err)); }
    }
  };
  const importAboutCompatTvboxPreset = async () => {
    if (!hasAndroidTvBox() || aboutTvbox.busy) return;
    setAboutTvbox(prev => ({ ...prev, busy: true }));
    try {
      const st = await tvboxCall('addPreset', { presetId: 'builtin_maccms' });
      applyAboutTvboxState(st);
      if (tvboxSettings && !tvboxSettings.enabled) tvboxSettings.onToggle(true);
      notify('已导入免 Jar「精选直连仓」（兼容低版本安卓）');
    } catch (err) {
      if (mounted.current) { setAboutTvbox(prev => ({ ...prev, busy: false })); notify(errorText(err)); }
    }
  };
  const selectAboutTvboxConfig = async (configId) => {
    if (!hasAndroidTvBox() || aboutTvbox.busy) return;
    setAboutTvbox(prev => ({ ...prev, busy: true }));
    try {
      const st = await tvboxCall('selectConfig', { configId });
      applyAboutTvboxState(st);
      notify('已切换 TVBox 当前接口');
    } catch (err) {
      if (mounted.current) { setAboutTvbox(prev => ({ ...prev, busy: false })); notify(errorText(err)); }
    }
  };
  const removeAboutTvboxConfig = async (configId) => {
    if (!hasAndroidTvBox() || aboutTvbox.busy) return;
    setAboutTvbox(prev => ({ ...prev, busy: true }));
    try {
      const st = await tvboxCall('removeConfig', { configId });
      applyAboutTvboxState(st);
      notify('已删除该 TVBox 接口');
    } catch (err) {
      if (mounted.current) { setAboutTvbox(prev => ({ ...prev, busy: false })); notify(errorText(err)); }
    }
  };
  const resetAboutTvboxConfigs = async () => {
    if (!hasAndroidTvBox() || aboutTvbox.busy) return;
    setAboutTvbox(prev => ({ ...prev, busy: true }));
    try {
      const st = await tvboxCall('resetConfigs');
      applyAboutTvboxState(st);
      notify('已清空全部 TVBox 接口与爬虫缓存，可重新输入自定义接口');
    } catch (err) {
      if (mounted.current) { setAboutTvbox(prev => ({ ...prev, busy: false })); notify(errorText(err)); }
    }
  };
  const startAboutLanCompanion = async () => {
    if (!hasAndroidTvBox() || lanCompanion.busy) return;
    setLanCompanion(prev => ({ ...prev, busy: true }));
    try {
      const st = await tvboxCall('startLanPush');
      if (mounted.current && st) setLanCompanion({ running: !!st.running, url: st.url || '', qrDataUrl: st.qrDataUrl || '', busy: false });
    } catch (err) {
      if (mounted.current) { setLanCompanion(prev => ({ ...prev, busy: false })); notify(errorText(err)); }
    }
  };
  const stopAboutLanCompanion = async () => {
    if (!hasAndroidTvBox() || lanCompanion.busy) return;
    setLanCompanion(prev => ({ ...prev, busy: true }));
    try {
      const st = await tvboxCall('stopLanPush');
      if (mounted.current) setLanCompanion({ running: !!st?.running, url: st?.url || '', qrDataUrl: st?.qrDataUrl || '', busy: false });
    } catch (err) {
      if (mounted.current) setLanCompanion(prev => ({ ...prev, busy: false }));
    }
  };
  const loadTvReceiver = useCallback(async () => {
    if (!info.isTv) return;
    try {
      const st = await nativeCall('getTvCastReceiver');
      if (mounted.current && st) {
        setTvReceiver(prev => ({
          ...prev,
          enabled: st.enabled !== false,
          running: !!st.running,
          deviceName: st.deviceName || '红果 TV',
          ip: st.ip || '',
          port: st.port || 0,
        }));
      }
    } catch (_) { }
  }, [info.isTv]);
  useEffect(() => {
    loadTvReceiver();
    loadAboutTvbox();
    if (hasAndroidTvBox()) {
      tvboxCall('getLanPushStatus').then(st => {
        if (mounted.current && st) setLanCompanion({ running: !!st.running, url: st.url || '', qrDataUrl: st.qrDataUrl || '', busy: false });
      }).catch(() => {});
    }
    const onResume = () => { loadTvReceiver(); loadAboutTvbox(); };
    window.addEventListener('androidresume', onResume);
    return () => window.removeEventListener('androidresume', onResume);
  }, [loadTvReceiver, loadAboutTvbox]);
  const toggleTvReceiver = async () => {
    if (!info.isTv || tvReceiver.busy) return;
    setTvReceiver(prev => ({ ...prev, busy: true }));
    try {
      const st = await nativeCall('setTvCastReceiver', { enabled: !tvReceiver.enabled });
      if (mounted.current && st) {
        setTvReceiver({
          busy: false,
          enabled: !!st.enabled,
          running: !!st.running,
          deviceName: st.deviceName || '红果 TV',
          ip: st.ip || '',
          port: st.port || 0,
        });
        notify(st.enabled ? `已开启投屏接收（${st.deviceName || '红果 TV'}）` : '已关闭内置投屏接收服务');
      }
    } catch (error) {
      if (mounted.current) {
        setTvReceiver(prev => ({ ...prev, busy: false }));
        notify(errorText(error));
      }
    }
  };
  const loadAutoAudio = useCallback(async () => {
    try {
      const options = await nativeCall('getPlaybackOptions');
      if (mounted.current && options) {
        if (!info.isTv) setAutoAudio(!!options.autoBackgroundAudio);
        else setTvPortrait(!!options.tvPortrait);
      }
    } catch (_) { }
  }, [info.isTv]);
  useEffect(() => {
    loadAutoAudio();
    window.addEventListener('androidresume', loadAutoAudio);
    return () => window.removeEventListener('androidresume', loadAutoAudio);
  }, [loadAutoAudio]);
  const toggleTvPortrait = async () => {
    if (!info.isTv || tvPortraitBusy) return;
    setTvPortraitBusy(true);
    try {
      const options = await nativeCall('setPlaybackOptions', { tvPortrait: !tvPortrait });
      if (mounted.current && options) setTvPortrait(!!options.tvPortrait);
    } catch (error) {
      if (mounted.current) notify(errorText(error));
    } finally {
      if (mounted.current) setTvPortraitBusy(false);
    }
  };
  const toggleAutoAudio = async () => {
    if (info.isTv || autoAudioBusy) return;
    setAutoAudioBusy(true);
    try {
      const options = await nativeCall('setPlaybackOptions', { autoBackgroundAudio: !autoAudio });
      if (mounted.current && options) setAutoAudio(!!options.autoBackgroundAudio);
    } catch (error) {
      if (mounted.current) notify(errorText(error));
    } finally {
      if (mounted.current) setAutoAudioBusy(false);
    }
  };
  const loadRuntimeConfig = useCallback(async () => {
    try {
      const result = await nativeCall('getPlaybackConfig');
      if (mounted.current) setRuntimeConfig({ ...result, busy: false, error: '' });
    } catch (error) {
      if (mounted.current) setRuntimeConfig((previous) => ({ ...previous, busy: false, error: errorText(error) }));
    }
  }, []);
  useEffect(() => {
    loadRuntimeConfig();
    window.addEventListener('androidresume', loadRuntimeConfig);
    return () => window.removeEventListener('androidresume', loadRuntimeConfig);
  }, [loadRuntimeConfig]);
  const refreshRuntimeConfig = async () => {
    setRefreshingConfig(true);
    setRuntimeConfig((previous) => ({ ...previous, error: '' }));
    try {
      const result = await nativeCall('refreshPlaybackConfig', {}, 15000);
      if (mounted.current) {
        setRuntimeConfig({ ...result, busy: false, error: '' });
        notify(result?.message || '播放线路配置已更新。');
      }
    } catch (error) {
      const msg = errorText(error);
      if (mounted.current) {
        setRuntimeConfig((previous) => ({ ...previous, busy: false, error: msg }));
        notify(msg);
      }
    } finally {
      if (mounted.current) setRefreshingConfig(false);
    }
  };
  const runtimeConfigDetail = (() => {
    if (runtimeConfig.busy) return '读取中…';
    const summary = runtimeConfig.summary || '内置默认';
    const sourceText = runtimeConfig.source === 'remote'
      ? `远程热切${runtimeConfig.route ? `（${runtimeConfig.route}）` : ''}`
      : '内置默认';
    const parts = [summary, sourceText];
    if (runtimeConfig.updatedAt) parts.push(`规则 ${runtimeConfig.updatedAt.replace('T', ' ').replace('Z', ' UTC')}`);
    return parts.join(' · ');
  })();
  const external = async (url) => { try { await nativeCall('openExternal', { url }); } catch (error) { notify(errorText(error)); } };
  return <>
    <header className="page-heading"><h1>关于</h1></header>
    <AccountPanel isTv={!!info.isTv} focusRequest={accountFocus} />
    <UpdatePanel />
    {info.isTv && <section className="about-section" aria-label="局域网投屏与红果直投接收设置">
      <h2>局域网投屏与红果直投接收</h2>
      <div className="playback-setting">
        <div>
          <strong>内置 DLNA / 红果直投接收端</strong>
          <p id="tv-cast-receiver-desc">
            {tvReceiver.enabled
              ? (tvReceiver.running
                ? `运行中：${tvReceiver.deviceName}（${tvReceiver.ip}:${tvReceiver.port}）· 支持红果手机免中转直投与第三方 App DLNA 投屏`
                : `已开启（${tvReceiver.deviceName}）· 连接局域网后自动广播`)
              : '关闭后局域网手机将不会在投屏设备列表中发现本电视'}
          </p>
        </div>
        <button className="setting-switch" type="button" role="switch" aria-label="内置 DLNA 与红果直投接收端" aria-describedby="tv-cast-receiver-desc" aria-checked={tvReceiver.enabled} disabled={tvReceiver.busy} onClick={toggleTvReceiver}>{tvReceiver.enabled ? '开启' : '关闭'}</button>
      </div>
      {hasAndroidTvBox() && <div className="playback-setting" style={{ marginTop: 12, flexWrap: 'wrap', gap: 12 }}>
        <div style={{ flex: 1, minWidth: 220 }}>
          <strong>手机扫码伴侣（粘贴红果分享链接直开剧集 / 手机打字搜片）</strong>
          <p>{lanCompanion.running ? `已启动：${lanCompanion.url}（手机扫码即可粘贴红果App分享短链/口令直开剧集、打字搜片或推送配置）` : '无需开启 TVBox，启动后用手机微信/浏览器扫码即可粘贴红果分享口令直开短剧或手机打字搜剧。'}</p>
        </div>
        {lanCompanion.running
          ? <button type="button" className="button" disabled={lanCompanion.busy} onClick={stopAboutLanCompanion}>停止扫码服务</button>
          : <button type="button" className="button primary" disabled={lanCompanion.busy} onClick={startAboutLanCompanion}>{lanCompanion.busy ? '启动中…' : '显示扫码二维码'}</button>}
        {lanCompanion.running && lanCompanion.qrDataUrl && <div style={{ width: '100%', display: 'flex', alignItems: 'center', gap: 14, marginTop: 6 }}>
          <img src={lanCompanion.qrDataUrl} alt="手机扫码伴侣二维码" style={{ width: 168, height: 168, borderRadius: 10, background: '#fff', padding: 6 }} />
          <span className="cache-note">同一 Wi-Fi 下手机扫码打开页面，在第 0 栏粘贴红果免费短剧分享口令/短链即可在电视直接打开该剧详情页。</span>
        </div>}
      </div>}
    </section>}
    {info.isTv && <section className="about-section" aria-label="播放画面方向设置">
      <h2>播放画面方向</h2>
      <div className="playback-setting">
        <div><strong>默认竖屏播放（手机装 TV 版竖看短剧）</strong><p id="tv-portrait-description">电视默认关闭（横屏）；低版本安卓手机安装 TV 版时开启即可竖屏全屏观看竖版短剧，也可在播放器右上角随时切换。</p></div>
        <button className="setting-switch" type="button" role="switch" aria-label="默认竖屏播放" aria-describedby="tv-portrait-description" aria-checked={tvPortrait} disabled={tvPortraitBusy} onClick={toggleTvPortrait}>{tvPortrait ? '竖屏' : '默认横屏'}</button>
      </div>
    </section>}
    {!info.isTv && <section className="about-section" aria-label="后台与息屏听剧设置">
      <h2>息屏听剧</h2>
      <div className="playback-setting">
        <div><strong>切后台 / 熄屏自动听剧</strong><p id="auto-bg-audio-description">按 Home 切其他应用或锁屏时自动切为仅音频继续播放，回前台无缝恢复画面；主动暂停、小窗或投屏时不触发。</p></div>
        <button className="setting-switch" type="button" role="switch" aria-label="切后台或熄屏自动听剧" aria-describedby="auto-bg-audio-description" aria-checked={autoAudio} disabled={autoAudioBusy} onClick={toggleAutoAudio}>{autoAudio ? '开启' : '关闭'}</button>
      </div>
    </section>}
    {sourcesSettings && <section className="about-section" aria-label="影视来源设置">
      <h2>影视来源</h2>
      <div className="playback-setting">
        <div><strong>显示影视来源</strong><p id="sources-entry-description">开启后可浏览 25 个外部影视来源。</p></div>
        <button className="setting-switch" type="button" role="switch" aria-label="显示影视来源" aria-describedby="sources-entry-description" aria-checked={sourcesSettings.enabled} onClick={() => sourcesSettings.onToggle(!sourcesSettings.enabled)}>{sourcesSettings.enabled ? '开启' : '关闭'}</button>
      </div>
      {sourcesSettings.enabled && <div className="about-links"><button type="button" className="button" onClick={sourcesSettings.onOpen}><Film size={16} />打开影视来源</button></div>}
    </section>}
    {tvboxSettings && <section className="about-section" aria-label="TVBox 订阅设置">
      <h2>TVBox 订阅与自定义接口</h2>
      <div className="playback-setting">
        <div><strong>显示 TVBox 订阅</strong><p id="tvbox-entry-description">独立订阅源与 Media3 播放，数据隔离；无需先进入 TVBox，可直接在下方自定义或重置源接口。</p></div>
        <button className="setting-switch" type="button" role="switch" aria-label="显示 TVBox 订阅" aria-describedby="tvbox-entry-description" aria-checked={tvboxSettings.enabled} onClick={() => tvboxSettings.onToggle(!tvboxSettings.enabled)}>{tvboxSettings.enabled ? '开启' : '关闭'}</button>
      </div>
      {hasAndroidTvBox() && <div style={{ marginTop: 12 }}>
        <p className="cache-status" role="status">
          {(() => {
            const activeCfg = aboutTvbox.configs.find(c => c.id === aboutTvbox.activeConfigId) || aboutTvbox.configs[0];
            return activeCfg
              ? `当前接口：${activeCfg.name || '已配置'}（${aboutTvbox.sitesCount || activeCfg.siteCount || 0} 站${aboutTvbox.allowJar ? ' · 已开 Jar' : ' · 免 Jar 安全模式'}）`
              : '当前接口：未配置（可在下方直接输入自定义 TVBox 单仓 / 多仓地址，或导入免 Jar 直连仓）';
          })()}
        </p>
        <form className="tvbox-form" style={{ marginTop: 8 }} onSubmit={submitAboutTvboxUrl}>
          <input
            type="url"
            value={aboutTvboxUrl}
            onChange={e => setAboutTvboxUrl(e.target.value)}
            aria-label="自定义 TVBox 接口地址"
            placeholder={info.isTv ? '按确认键输入自定义 TVBox 接口 https://...' : '输入自定义 TVBox 单仓 / 多仓接口地址 https://...'}
            disabled={aboutTvbox.busy}
          />
          <div className="about-links" style={{ marginTop: 8 }}>
            <button type="submit" className="button primary" disabled={aboutTvbox.busy || !aboutTvboxUrl.trim()}>{aboutTvbox.busy ? '处理中…' : '导入自定义接口'}</button>
            <button type="button" className="button" disabled={aboutTvbox.busy} onClick={importAboutCompatTvboxPreset}>导入免Jar直连仓（兼容低版本）</button>
            {aboutTvbox.configs.length > 0 && <button type="button" className="button" disabled={aboutTvbox.busy} onClick={resetAboutTvboxConfigs}>清空重置接口</button>}
            {tvboxSettings.enabled && <button type="button" className="button" onClick={tvboxSettings.onOpen}><Radio size={16} />打开 TVBox</button>}
          </div>
        </form>
        {aboutTvbox.configs.length > 0 && <div className="tvbox-list-stack" style={{ marginTop: 10 }}>
          {aboutTvbox.configs.map(cfg => {
            const isCurrent = cfg.id === aboutTvbox.activeConfigId;
            return (
              <div key={cfg.id} className={`tvbox-config-row${isCurrent ? ' active' : ''}`}>
                <div className="tvbox-config-info">
                  <strong>{isCurrent ? '✓ ' : ''}{cfg.name}{cfg.isMulti ? ' · 多仓' : ''}</strong>
                  <span>{cfg.siteCount || 0} 站{cfg.url ? ` · ${cfg.url}` : ''}</span>
                </div>
                <div className="tvbox-header-actions">
                  {!isCurrent && <button type="button" className="button" disabled={aboutTvbox.busy} onClick={() => selectAboutTvboxConfig(cfg.id)}>启用</button>}
                  <button type="button" className="button" disabled={aboutTvbox.busy} onClick={() => removeAboutTvboxConfig(cfg.id)}>删除</button>
                </div>
              </div>
            );
          })}
        </div>}
      </div>}
      {!hasAndroidTvBox() && tvboxSettings.enabled && <div className="about-links"><button type="button" className="button" onClick={tvboxSettings.onOpen}><Radio size={16} />打开 TVBox</button></div>}
    </section>}
    <AnnouncementSettings announcementsRef={announcementsRef} notify={notify} />
    {juguoSettings && <JuguoSettings config={juguoSettings} />}
    <section className="about-section"><h2>应用信息</h2><dl><div><dt>版本</dt><dd>{info.version || '读取中'}</dd></div><div><dt>设备</dt><dd>{info.isTv ? 'Android TV' : 'Android 手机 / 平板'}</dd></div></dl></section>
    <section className="about-section" aria-label="播放线路配置">
      <h2>播放线路配置</h2>
      <p className="cache-status" role="status">{runtimeConfigDetail}</p>
      <p className="cache-note">红果上游接口变动时，可一键拉取最新线路与签名配置，无需重装应用；点剧或播放报错也会自动触发更新。</p>
      <div className="about-links">
        <button type="button" className="button" disabled={refreshingConfig} onClick={refreshRuntimeConfig}><RefreshCw size={16} />{refreshingConfig ? '更新中…' : '更新线路配置'}</button>
        {runtimeConfig.error && <p className="text-error" role="alert">{runtimeConfig.error}</p>}
      </div>
    </section>
    <section className="about-section"><h2>播放缓存</h2><p className="cache-status" role="status">{cache.busy ? '读取中…' : typeof cache.files === 'number' ? `${cache.files} 个文件 · ${byteText(cache.bytes)}` : '暂未读取'}</p><div className="about-links"><button className="button" disabled={cache.busy || clearing} onClick={clearCache}>{clearing ? '清理中…' : '清理播放缓存'}</button>{cache.error && <p className="text-error" role="alert">{cache.error}</p>}</div></section>
    <section className="about-section"><h2>播放身份</h2><p className="cache-note">取源异常时可重置匿名身份。</p><div className="about-links"><button className="button" disabled={resettingIdentity} onClick={resetIdentity}>{resettingIdentity ? '重置中…' : '重置播放身份'}</button></div></section>
    <section className="about-section"><h2>开源与许可</h2><div className="about-links"><button className="button" onClick={() => external('https://github.com/jackotom/hongguo-drama')}><ExternalLink />上游项目</button><button className="button" onClick={() => external('https://www.gnu.org/licenses/gpl-3.0.html')}><ExternalLink />GPL-3.0 许可</button></div><details className="license-details"><summary tabIndex={0}>许可全文</summary><pre className="license-text" tabIndex={0} aria-label="GPL-3.0 许可全文，可滚动阅读">{gplLicense}</pre></details></section>
  </>;
}

/** Own the family directory outside the keyed detail, never merge season queues. */
function SeasonDetails({ seed, initialVid, ...props }) {
  // Only the entry's own detail may correct the family basis. Browsing another
  // season/edition must not silently switch the directory to a different family.
  const [familySeed, setFamilySeed] = useState(seed);
  const familySeedRef = useRef(familySeed);
  familySeedRef.current = familySeed;
  const [selection, setSelection] = useState({ seed, initialVid, epoch: 0 });
  const [directory, setDirectory] = useState(() => {
    const empty = { items: [], page: 0, busy: false, searched: false, hasMore: false, error: '', errorCode: '', notice: '' };
    if (!String(seed?.title || '').trim()) return empty;
    try { return { ...empty, items: seasonCandidates(seed, []) }; }
    catch (_) { return { ...empty, searched: true, error: '当前标题暂不适合查找分季，可在搜索页继续查找。' }; }
  });
  const [locked, setLocked] = useState(false);
  const mounted = useRef(true);
  const selectionEpoch = useRef(0);
  const lookupEpoch = useRef(0);
  const seasonAbort = useRef(null);
  const fetching = useRef(false);
  const autoRetry = useRef(-1);
  const directoryRef = useRef(directory);
  const currentSelection = useRef(selection);
  const selectionGuard = useRef(null);
  const selector = useRef(null);
  const focusSelection = useRef(false);
  const [focusedSeasonId, setFocusedSeasonId] = useState(seed.seriesId);
  directoryRef.current = directory;
  currentSelection.current = selection;
  const loadSeasons = useCallback(async (page = 1, isRetry = false) => {
    if (fetching.current) return;
    const generation = ++lookupEpoch.current;
    const controller = new AbortController(); seasonAbort.current = controller;
    const previous = directoryRef.current;
    const focused = selector.current?.contains(document.activeElement) ? document.activeElement : null;
    fetching.current = true;
    setDirectory(value => ({ ...value, busy: true, searched: true, error: '', errorCode: '', failedPage: page }));
    try {
      const result = await seasonLookup.load(familySeed, { page, previous: page > 1 ? previous.items : [], signal: controller.signal });
      if (!mounted.current || generation !== lookupEpoch.current) return;
      const selectedSeed = currentSelection.current.seed;
      let items = result.items;
      if (items.some(candidate => sameSeries(candidate, selectedSeed) && candidate.title !== selectedSeed.title)) {
        const confirmed = seasonCandidates(selectedSeed, [])[0];
        items = items.map(candidate => sameSeries(candidate, selectedSeed) ? { ...candidate, ...confirmed, seasonLabel: candidate.official ? candidate.seasonLabel : confirmed.seasonLabel, seasonNumber: candidate.official ? candidate.seasonNumber : confirmed.seasonNumber } : candidate);
      }
      // A later page can insert lower ordinals before the 40-row cap. Keep
      // both the entry season and the user's current season reachable.
      if (!items.some(candidate => sameSeries(candidate, selectedSeed))) {
        items = [...items];
        if (items.length >= 40) {
          let remove = items.length - 1;
          while (remove >= 0 && sameSeries(items[remove], familySeed)) remove--;
          if (remove >= 0) items.splice(remove, 1);
        }
        items.push(seasonCandidates(selectedSeed, [])[0]);
        items.sort((a, b) => (a.seasonNumber ?? 0) - (b.seasonNumber ?? 0) || a.seriesId.localeCompare(b.seriesId));
      }
      setDirectory({ ...result, items, busy: false, searched: true, error: '', errorCode: '', failedPage: null });
    } catch (error) {
      if (!mounted.current || generation !== lookupEpoch.current) return;
      // The app-API resolution occasionally refuses the first cold request and
      // succeeds on an immediate retry, so each load silently retries once
      // before the error is allowed to reach the screen.
      if (autoRetry.current !== generation && !isRetry) {
        autoRetry.current = generation;
        setTimeout(() => { if (mounted.current && generation === lookupEpoch.current) loadSeasons(page, true); }, 900);
        return;
      }
      setDirectory(value => ({ ...value, busy: false, error: errorText(error), errorCode: error?.code || '', failedPage: page }));
    } finally {
      if (mounted.current && generation === lookupEpoch.current) {
        fetching.current = false;
        if (focused) requestAnimationFrame(() => {
          if (!mounted.current || generation !== lookupEpoch.current || (document.activeElement !== focused && document.activeElement !== document.body)) return;
          const next = focused.isConnected && !focused.disabled ? focused : selector.current?.querySelector('[data-season-action="retry"], [data-season-id][aria-selected="true"]');
          next?.focus();
        });
      }
    }
  }, [familySeed]);
  useEffect(() => {
    mounted.current = true;
    const pauseLookup = () => { if (!fetching.current) return; seasonAbort.current?.abort(); lookupEpoch.current++; fetching.current = false; setDirectory(value => ({ ...value, busy: false, error: '分季读取已暂停，返回后可重试。', failedPage: 1 })); };
    window.addEventListener('androidseriespause', pauseLookup);
    if (parseSeasonTitle(familySeed.title)?.explicit) loadSeasons();
    return () => { mounted.current = false; lookupEpoch.current++; fetching.current = false; seasonAbort.current?.abort(); window.removeEventListener('androidseriespause', pauseLookup); };
  }, [familySeed, loadSeasons]);
  useEffect(() => {
    if (!focusSelection.current) return;
    focusSelection.current = false;
    const button = selector.current?.querySelector('[data-season-id][aria-selected="true"]');
    button?.focus();
    button?.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  }, [selection.epoch]);
  useEffect(() => {
    // Newly loaded seasons can insert before the entry tab. Reveal the current
    // selection without stealing focus from search/retry or a browsing user.
    if (!directory.items.some(candidate => candidate.seriesId === focusedSeasonId)) setFocusedSeasonId(selection.seed.seriesId);
    const focused = document.activeElement;
    const tab = selector.current?.contains(focused) && focused?.matches('[role="tab"]')
      ? focused : selector.current?.querySelector('[role="tab"][aria-selected="true"]');
    const list = tab?.parentElement;
    if (tab && list) {
      const tabBox = tab.getBoundingClientRect(), listBox = list.getBoundingClientRect();
      if (tabBox.left < listBox.left + 6) list.scrollLeft -= listBox.left + 6 - tabBox.left;
      else if (tabBox.right > listBox.right - 6) list.scrollLeft += tabBox.right - listBox.right + 6;
    }
  }, [directory.items]);
  const moveSeasonFocus = event => {
    if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
    // Manual activation: the D-pad moves only focus; native button Enter/Space
    // activates the chosen season. Keep horizontal keys out of TV navigation.
    event.preventDefault(); event.stopPropagation();
    const tabs = [...event.currentTarget.querySelectorAll('[role="tab"]:not(:disabled)')];
    if (!tabs.length) return;
    const current = tabs.indexOf(document.activeElement);
    const index = event.key === 'Home' ? 0 : event.key === 'End' ? tabs.length - 1
      : (Math.max(0, current) + (event.key === 'ArrowRight' ? 1 : -1) + tabs.length) % tabs.length;
    tabs[index].focus();
  };
  const chooseSeason = candidate => {
    if (locked || sameSeries(candidate, selection.seed)) return;
    if (candidate.playable === false || candidate.upcoming) { props.notify(candidate.upcoming ? "这一季尚未上线" : "这一季暂不可播放"); return; }
    // The guard reads refs, not a possibly stale rendered disabled state. In
    // particular, invalidate an old options promise before React can remount.
    if (selectionGuard.current && !selectionGuard.current()) return;
    const epoch = ++selectionEpoch.current;
    focusSelection.current = true;
    setFocusedSeasonId(candidate.seriesId);
    setLocked(false);
    const next = { seed: candidate, initialVid: null, epoch };
    currentSelection.current = next;
    setSelection(next);
  };
  const recent = latestSeasonHistory(familySeed, props.library.history);
  const continueSeason = () => {
    if (!recent || locked || selectionGuard.current && !selectionGuard.current()) return;
    const epoch = ++selectionEpoch.current;
    const candidate = { ...recent };
    const next = { seed: candidate, initialVid: recent.vid, epoch, resumeIntent: { token: epoch, seriesId: recent.seriesId, vid: recent.vid } };
    currentSelection.current = next; focusSelection.current = true; setFocusedSeasonId(candidate.seriesId); setLocked(false);
    setDirectory(value => {
      if (value.items.some(item => sameSeries(item, candidate))) return value;
      const items = value.items.length < 40 ? [...value.items] : value.items.filter(item => !sameSeries(item, seed)).slice(0, 38).concat(value.items.find(item => sameSeries(item, seed)) || []);
      try { items.push(seasonCandidates(candidate, [])[0]); } catch (_) { /* Legacy history can still open its exact detail. */ }
      return { ...value, items };
    });
    setSelection(next);
  };
  const isSeasonCurrent = () => mounted.current && selectionEpoch.current === selection.epoch;
  const onSeasonLock = value => { if (isSeasonCurrent()) setLocked(value); };
  const onDetailResolved = item => {
    const current = currentSelection.current;
    if (!isSeasonCurrent() || current.epoch !== selection.epoch || !sameSeries(item, current.seed)) return;
    let confirmed;
    try { confirmed = seasonCandidates(item, [])[0]; } catch (_) { return; }
    if (confirmed.title !== current.seed.title) {
      // Same key/epoch: publishing metadata must not remount Detail, reset its
      // remembered episode, or turn an ordinary directory update into playback.
      const next = { ...current, seed: { ...current.seed, ...confirmed } };
      currentSelection.current = next; setSelection(next);
    }
    const correctEntry = sameSeries(confirmed, familySeedRef.current) && confirmed.title !== familySeedRef.current.title;
    if (correctEntry) {
      // Invalidate synchronously, before React's effect cleanup, so an old
      // unmarked/abbreviated-title search cannot publish its filtered results.
      lookupEpoch.current++; fetching.current = false; seasonAbort.current?.abort();
      familySeedRef.current = confirmed; setFamilySeed(confirmed);
      setDirectory(value => ({ ...value, items: value.matching === "official" ? value.items.map(row => sameSeries(row, confirmed) ? { ...row, title: confirmed.title } : row) : seasonCandidates(confirmed, value.items), page: 0, busy: false, searched: false, hasMore: false, error: '', errorCode: '', notice: '', failedPage: null }));
    } else {
      setDirectory(value => value.items.some(candidate => sameSeries(candidate, confirmed) && candidate.title !== confirmed.title)
        ? { ...value, items: value.items.map(candidate => sameSeries(candidate, confirmed) ? { ...candidate, ...confirmed, seasonLabel: candidate.official ? candidate.seasonLabel : confirmed.seasonLabel, seasonNumber: candidate.official ? candidate.seasonNumber : confirmed.seasonNumber } : candidate) } : value);
    }
  };
  const seasonCount = candidate => candidate.upcoming ? "待上线" : candidate.playable === false ? "暂不可播放" : candidate.episodeCount ? `${candidate.episodeCount} 集` : candidate.episodeLabel || '集数待读取';
  const seasonProgress = candidate => props.library.history.find(entry => sameSeries(entry, candidate));
  const seasonEditions = candidate => directory.items.filter(other => other.seasonLabel === candidate.seasonLabel);
  const tabLabel = candidate => {
    const label = candidate.seasonLabel.replace(/\s+/g, '') + (candidate.upcoming ? ' · 待上线' : candidate.playable === false ? ' · 暂不可播' : '');
    const editions = seasonEditions(candidate);
    if (editions.length < 2) return label;
    const matchingCount = editions.filter(other => seasonCount(other) === seasonCount(candidate));
    return `${label} · ${seasonCount(candidate)}${matchingCount.length > 1 ? ` · 版本 ${matchingCount.findIndex(other => sameSeries(other, candidate)) + 1}` : ''}`;
  };
  const tabDescription = candidate => {
    const progress = seasonProgress(candidate);
    return `${candidate.seasonLabel}，${candidate.title}，${seasonCount(candidate)}${progress ? `，看到第 ${progress.index} 集 · ${timeText(progress.positionMs)}` : ''}${seasonEditions(candidate).length > 1 ? `，版本 ${candidate.seriesId}` : ''}`;
  };
  const selectedSeason = directory.items.find(candidate => sameSeries(candidate, selection.seed)) || selection.seed;
  // Single-season shows nothing here — the episode grid starts right under the summary.
  const crossSeasonRecent = recent && !sameSeries(recent, selection.seed) ? recent : null;
  const seasonWanted = directory.items.length > 1 || directory.searched || directory.busy || !!directory.error || !!crossSeasonRecent;
  const seasonSelector = !seasonWanted ? null : <section ref={selector} className="season-selector" aria-label="选择季" aria-busy={directory.busy}>
    <header><h2>选择季</h2>{!directory.searched && <button type="button" className="button" data-season-action="search" disabled={locked || directory.busy} onClick={() => loadSeasons()}>查找其他季</button>}</header>
    {crossSeasonRecent && <div className="season-history" aria-label="同系列观看进度"><div><strong>上次看到 {parseSeasonTitle(recent.title)?.explicit ? `${parseSeasonTitle(recent.title).label} · ` : ''}第 {recent.index} 集 · {timeText(recent.positionMs)}</strong><p>{recent.title}</p></div><button type="button" className="button" data-season-action="resume" disabled={locked} onClick={continueSeason}>继续播放</button></div>}
    <div className="season-list" role="tablist" aria-label="分季候选" aria-orientation="horizontal" onKeyDown={moveSeasonFocus}>{directory.items.map(candidate => <button key={candidate.seriesId} id={`season-tab-${candidate.seriesId}`} type="button" role="tab" className="season-choice" data-season-id={candidate.seriesId} aria-selected={sameSeries(candidate, selection.seed)} aria-controls={`season-panel-${candidate.seriesId}`} aria-label={tabDescription(candidate)} tabIndex={!locked && candidate.seriesId === focusedSeasonId ? 0 : -1} disabled={locked} onFocus={event => { setFocusedSeasonId(candidate.seriesId); event.currentTarget.scrollIntoView({ block: 'nearest', inline: 'nearest' }); }} onClick={() => chooseSeason(candidate)}><span className="season-label">{tabLabel(candidate)}</span></button>)}</div>
    {seasonEditions(selectedSeason).length > 1 && <p className="season-version">版本 {selectedSeason.seriesId}</p>}
    {directory.items.filter(candidate => !sameSeries(candidate, selection.seed)).map(candidate => <div key={candidate.seriesId} id={`season-panel-${candidate.seriesId}`} role="tabpanel" aria-labelledby={`season-tab-${candidate.seriesId}`} hidden />)}
    {directory.matching !== 'official' && directory.searched && !directory.busy && !directory.error && <details className="season-match-note"><summary>分季匹配说明</summary><p className="season-note">{directory.notice || '按标题匹配，可能存在不同版本；切季不会自动播放。'}</p></details>}
    {directory.busy && <p className="season-status" role="status">正在查找分季…</p>}
    {directory.error && <div className="season-error" role="alert"><p>分季查找未完成：{directory.error} 当前季仍可播放。</p><button type="button" className="button" data-season-action="retry" disabled={locked || directory.busy} onClick={() => loadSeasons(directory.errorCode === 'SEARCH_EXPIRED' ? 1 : directory.failedPage || 1)}>{directory.errorCode === 'SEARCH_EXPIRED' ? '重新查找分季' : '重试查找'}</button></div>}
    {!directory.busy && !directory.error && directory.searched && directory.items.length === 1 && <p className="season-status">本页未匹配到其他季{directory.hasMore ? '，可继续查找。' : '；也可到搜索页查找不同剧名。'}</p>}
    {directory.hasMore && !directory.error && <button type="button" className="button season-more" data-season-action="more" disabled={locked || directory.busy} onClick={() => loadSeasons(directory.page + 1)}>{directory.busy ? '正在查找…' : '加载更多分季'}</button>}
  </section>;
  return <Detail key={`${selection.seed.seriesId}-${selection.epoch}`} {...props} seed={selection.seed} initialVid={selection.initialVid} resumeIntent={selection.resumeIntent} seasonSelector={seasonSelector} seasonPanel={seasonWanted && directory.items.some(candidate => sameSeries(candidate, selection.seed)) ? { id: `season-panel-${selection.seed.seriesId}`, role: 'tabpanel', 'aria-labelledby': `season-tab-${selection.seed.seriesId}` } : null} selectionGuard={selectionGuard} isSeasonCurrent={isSeasonCurrent} onSeasonLock={onSeasonLock} onDetailResolved={onDetailResolved} />;
}

function Detail({ seed, initialVid, resumeIntent, library, onBack, onLibrary, notify, isTv = false, polishUi, seasonSelector = null, seasonPanel = null, selectionGuard, isSeasonCurrent = () => true, onSeasonLock = () => {}, onDetailResolved = () => {} }) {
  const [state, setState] = useState({ busy: true });
  const [reload, setReload] = useState(0);
  const [selectedVid, setSelectedVid] = useState(initialVid || null);
  const [operation, setOperation] = useState(null);
  const [playDispatched, setPlayDispatched] = useState(false);
  const [opError, setOpError] = useState(null);
  const [resumeError, setResumeError] = useState('');
  const consumedResume = useRef(null);
  // 详情偶发失败自动重试标记：每部剧只自动重试一次，重试仍失败则自动返回。
  const detailRetried = useRef(null);
  const [favoriteBusy, setFavoriteBusy] = useState(false);
  const [favoriteError, setFavoriteError] = useState('');
  const [pointEntry, setPointEntry] = useState(null);
  const [pointError, setPointError] = useState(false), [pointBusy, setPointBusy] = useState(false);
  const favoritePending = useRef(false);
  const [preferences, setPreferences] = useState(getPlaybackPreferences);
  const [mediaOptions, setMediaOptions] = useState({ quality: 'auto', speed: 1, decoder: 'auto', autoBackgroundAudio: false, tvPortrait: false });
  const [reviewsOpen, setReviewsOpen] = useState(false);
  const [reviewsState, setReviewsState] = useState({ loading: false, data: null, error: '' });
  // Batch download: driven by process-scoped native BatchDownloadQueue so leaving the
  // detail page never interrupts remaining episode resolution & enqueueing.
  const [batch, setBatch] = useState(null);
  const [batchPanel, setBatchPanel] = useState(false);
  const [batchStart, setBatchStart] = useState('1');
  const [batchEnd, setBatchEnd] = useState('1');
  const batchRunningRef = useRef(false);
  useEffect(() => {
    let active = true;
    const syncStatus = (st) => {
      if (!active || !st || !st.total) return;
      const wasRunning = batchRunningRef.current;
      batchRunningRef.current = !!st.running;
      setBatch(st);
      if (st.running && String(st.seriesId) === String(seed.seriesId)) setBatchPanel(true);
      if (wasRunning && !st.running && String(st.seriesId) === String(seed.seriesId)) {
        const failCount = Array.isArray(st.failed) ? st.failed.length : 0;
        if (st.stopped) notify(`批量下载已停止：已入队 ${st.succeeded || 0} 集`);
        else notify(failCount ? `批量下载完成：${st.succeeded || 0} 集入队，${failCount} 集失败` : `批量下载完成：${st.succeeded || st.total} 集已全部入队`);
      }
    };
    nativeCall('getBatchDownloadStatus').then(syncStatus).catch(() => {});
    const onBatch = ev => syncStatus(ev?.detail);
    window.addEventListener('androidbatchdownloadchanged', onBatch);
    return () => { active = false; window.removeEventListener('androidbatchdownloadchanged', onBatch); };
  }, [seed.seriesId, notify]);
  const [mediaBusy, setMediaBusy] = useState(false);
  const [mediaError, setMediaError] = useState('');
  const [episodeGroup, setEpisodeGroup] = useState(0);
  const [descriptionExpanded, setDescriptionExpanded] = useState(false);
  const description = useRef(null);
  const episodeGrid = useRef(null);
  const operationError = useRef(null);
  const activeOperation = useRef(null);
  const dispatchedPlay = useRef(null);
  const mediaVersion = useRef(0);
  const libraryRef = useRef(library);
  libraryRef.current = library;
  useEffect(() => {
    if (!selectionGuard) return;
    const guard = () => {
      if (dispatchedPlay.current || activeOperation.current?.action === 'download') return false;
      activeOperation.current = null;
      return true;
    };
    selectionGuard.current = guard;
    return () => { if (selectionGuard.current === guard) selectionGuard.current = null; };
  }, [selectionGuard]);
  useEffect(() => {
    let current = true;
    const refresh = () => { const version = mediaVersion.current; return nativeCall('getPlaybackOptions').then(value => { if (current && version === mediaVersion.current && value?.quality && Number.isFinite(Number(value.speed))) setMediaOptions({ quality: value.quality, speed: Number(value.speed), decoder: value.decoder || 'auto', autoBackgroundAudio: !!value.autoBackgroundAudio, tvPortrait: !!value.tvPortrait }); }).catch(error => { if (current && version === mediaVersion.current) setMediaError(errorText(error)); }); };
    refresh(); window.addEventListener('androidresume', refresh);
    return () => { current = false; window.removeEventListener('androidresume', refresh); };
  }, []);
  const changeMediaOption = async (key, value) => {
    const version = ++mediaVersion.current;
    // A pending options read belongs to the old preference. Never let it open
    // an episode after a new quality/speed choice (or overwrite that choice).
    if (!dispatchedPlay.current && activeOperation.current?.action === 'play') { activeOperation.current = null; setOperation(null); }
    setMediaBusy(true); setMediaError('');
    try { const options = await nativeCall('setPlaybackOptions', { [key]: value }); if (mounted.current && version === mediaVersion.current && options?.quality && Number.isFinite(Number(options.speed))) setMediaOptions({ quality: options.quality, speed: Number(options.speed), decoder: options.decoder || 'auto', autoBackgroundAudio: !!options.autoBackgroundAudio, tvPortrait: !!options.tvPortrait }); }
    catch (error) { if (mounted.current && version === mediaVersion.current) setMediaError(errorText(error)); }
    finally { if (mounted.current && version === mediaVersion.current) setMediaBusy(false); }
  };
  useEffect(() => { setReviewsOpen(false); setReviewsState({ loading: false, data: null, error: '' }); }, [seed.seriesId]);
  const loadSeriesReviews = async (seriesId, episodeWebId = '') => {
    if (!seriesId || reviewsState.loading) return;
    setReviewsState(prev => ({ ...prev, loading: true, error: '' }));
    try {
      const data = await nativeCall('seriesReviews', { seriesId: String(seriesId), episodeWebId: String(episodeWebId || '') }, 20000);
      if (mounted.current) setReviewsState({ loading: false, data, error: '' });
    } catch (error) {
      if (mounted.current) setReviewsState({ loading: false, data: null, error: errorText(error) });
    }
  };
  const mounted = useRef(true);
  const syncReturnedEpisode = useRef(false);
  const playButtonRef = useRef(null);
  const tvInitialFocused = useRef('');
  useEffect(() => { mounted.current = true; return () => { mounted.current = false; activeOperation.current = null; mediaVersion.current++; }; }, []);
  useEffect(() => { const resume = () => { syncReturnedEpisode.current = true; }; window.addEventListener('androidresume', resume); return () => window.removeEventListener('androidresume', resume); }, []);
  useEffect(() => {
    let current = true;
    setState({ busy: true }); setPointEntry(null); setPointError(false); setPointBusy(false); setFavoriteError('');
    source.detail(seed.seriesId).then(async (resolved) => {
      if (!current || !isSeasonCurrent()) return;
      let item = { ...resolved, ...seriesSyncMetadata(seed), ...seriesSyncMetadata(resolved) };
      let rememberedRow = libraryRef.current.history.find((entry) => sameSeries(entry, seed));
      const favoriteRow = libraryRef.current.favorites.find((entry) => sameSeries(entry, seed));
      item = { ...item, ...seriesSyncMetadata(favoriteRow), ...seriesSyncMetadata(rememberedRow), ...seriesSyncMetadata(resolved) };
      if (needsSeriesPoint(libraryRef.current, seed)) {
        const owner = libraryRef.current.owner;
        try { const result = await nativeCall('getSeriesHistory', { seriesId: seed.seriesId }, 10000); if (!current || owner !== libraryRef.current.owner) return; if (result?.owner !== owner || result.history && result.history.seriesId !== seed.seriesId) throw new Error('剧集账号状态不匹配'); const row = result.history; if (row) { setPointEntry({ ...row, __owner: owner }); item = { ...item, ...seriesSyncMetadata(row), ...seriesSyncMetadata(resolved) }; if (row.index > 0 && typeof row.vid === 'string') rememberedRow = row; } setPointError(false); }
        catch (_) { if (current && owner === libraryRef.current.owner) { setPointError(true); setFavoriteError(POINT_FAVORITE_ERROR); setResumeError(POINT_RESUME_ERROR); } }
      }
      if (!current || !isSeasonCurrent()) return;
      setState({ busy: false, item });
      onDetailResolved(item);
      const remembered = initialVid || rememberedRow?.vid;
      const first = item.episodes?.[0];
      setSelectedVid(item.episodes?.some((episode) => String(episode.vid) === String(remembered)) ? remembered : first?.vid || null);
    }).catch((error) => {
      if (!current) return;
      // 偶发失败自动重试一次；仍失败则自动返回列表并提示原因，不停留在错误页。
      if (detailRetried.current !== seed.seriesId) {
        detailRetried.current = seed.seriesId;
        setState({ busy: true });
        setTimeout(() => { if (current) setReload((value) => value + 1); }, 800);
        return;
      }
      notify(`《${seed.title || '这部剧'}》加载未成功：${errorText(error)}`);
      onBack();
    });
    return () => { current = false; };
  }, [seed.seriesId, initialVid, reload, library.owner]);
  // A same-owner cloud refresh may change a row omitted from the bounded lists.
  // Re-read that point without re-fetching source detail or moving the user's selection.
  useEffect(() => {
    if (!state.item || typeof library.owner !== 'string') return;
    const clearPointErrors = () => { setPointError(false); setFavoriteError(value => value === POINT_FAVORITE_ERROR ? '' : value); setResumeError(value => value === POINT_RESUME_ERROR ? '' : value); };
    if (!needsSeriesPoint(library, seed)) { setPointEntry(null); setPointBusy(false); clearPointErrors(); return; }
    let current = true;
    const owner = library.owner; setPointBusy(true);
    nativeCall('getSeriesHistory', { seriesId: seed.seriesId }, 10000).then(result => {
      if (!current || owner !== libraryRef.current.owner) return;
      if (result?.owner !== owner || result.history && result.history.seriesId !== seed.seriesId) throw new Error('剧集账号状态不匹配');
      setPointEntry(result.history ? { ...result.history, __owner: owner } : null); clearPointErrors();
    }).catch(() => { if (current && owner === libraryRef.current.owner) { setPointError(true); setFavoriteError(POINT_FAVORITE_ERROR); setResumeError(POINT_RESUME_ERROR); } })
      .finally(() => { if (current && owner === libraryRef.current.owner) setPointBusy(false); });
    return () => { current = false; };
  }, [library]);
  const item = state.item || seed;
  const isFavorite = pointEntry && pointEntry.__owner === library.owner ? pointEntry.favoriteAt > 0 : library.favorites.some((entry) => sameSeries(entry, item));
  const episode = state.item?.episodes?.find((entry) => String(entry.vid) === String(selectedVid));
  // The collapsed row shows a single line; long synopses offer an inline expander.
  // Length is deterministic here — DOM measurement raced layout in embedded WebViews.
  const synopsisLong = (item.description || '').length > 60;
  const lastWatchedVid = library.history.find((entry) => sameSeries(entry, item))?.vid || (pointEntry?.__owner === library.owner && pointEntry?.seriesId === item.seriesId ? pointEntry.vid : null);
  const episodes = state.item?.episodes || [];
  // Batch range derives from the loaded directory; the inputs reset when it changes.
  const batchCount = Math.max(0, Math.min(Number(batchEnd) || 0, episodes.length) - Math.max(1, Number(batchStart) || 1) + 1);
  const batchRangeValid = batchCount > 0 && batchCount <= 200 && Number(batchStart) >= 1 && Number(batchEnd) <= episodes.length;
  useEffect(() => { if (!batch?.running) { setBatchStart('1'); setBatchEnd(String(Math.min(episodes.length || 1, 200))); } }, [episodes.length]);
  const selectedPosition = episodes.findIndex((entry) => String(entry.vid) === String(selectedVid));
  const grouped = episodes.length > 30;
  const groupCount = Math.ceil(episodes.length / 30);
  const visibleEpisodes = grouped ? episodes.slice(episodeGroup * 30, episodeGroup * 30 + 30) : episodes;
  // Returning from continuous playback reveals the last watched group without
  // launching a video. Browsing a group never changes the playback selection.
  useEffect(() => { if (grouped && selectedPosition >= 0) setEpisodeGroup(Math.floor(selectedPosition / 30)); }, [grouped, selectedVid, state.item]);
  useEffect(() => { if (opError) operationError.current?.scrollIntoView({ block: 'nearest' }); }, [opError]);
  const locateEpisode = () => {
    if (selectedPosition < 0) return;
    setEpisodeGroup(Math.floor(selectedPosition / 30));
    requestAnimationFrame(() => requestAnimationFrame(() => {
      const button = episodeGrid.current?.querySelector('[aria-pressed="true"]');
      button?.focus({ preventScroll: true });
      button?.scrollIntoView({ block: 'center', inline: 'nearest' });
    }));
  };
  useEffect(() => { if (syncReturnedEpisode.current && lastWatchedVid && state.item?.episodes?.some((entry) => String(entry.vid) === String(lastWatchedVid))) { syncReturnedEpisode.current = false; setSelectedVid(lastWatchedVid); } }, [lastWatchedVid]);
  const changePreference = (key) => setPreferences((previous) => {
    const next = { ...previous, [key]: !previous[key] };
    setPlaybackPreference(key, next[key]);
    return next;
  });
  const favorite = async () => {
    if (favoritePending.current || pointError || pointBusy) return;
    const owner = libraryRef.current.owner; favoritePending.current = true;
    setFavoriteBusy(true); setFavoriteError('');
    try { const result = await nativeCall('toggleFavorite', { series: compactSeries(item) }); if (mounted.current && owner === libraryRef.current.owner && (result.owner === undefined || result.owner === owner)) { setPointEntry(null); onLibrary(result); } }
    catch (error) { if (mounted.current && owner === libraryRef.current.owner) setFavoriteError(errorText(error)); }
    finally { favoritePending.current = false; if (mounted.current) setFavoriteBusy(false); }
  };
  const startBatch = async (start, end) => {
    if (batch?.running || !isSeasonCurrent() || mediaBusy) return;
    const list = episodes.filter(entry => entry.index >= start && entry.index <= end);
    if (!list.length) { notify('这个范围内没有剧集'); return; }
    try {
      const options = await nativeCall('getPlaybackOptions');
      const status = await nativeCall('downloadBatch', {
        series: compactSeries(item),
        episodes: list.map(compactEpisode),
        quality: options?.quality || 'auto',
      });
      if (mounted.current && status) {
        batchRunningRef.current = !!status.running;
        setBatch(status);
        notify(`已启动后台批量下载（${list.length} 集），可随时返回浏览`);
      }
    } catch (error) {
      if (mounted.current) notify(errorText(error));
    }
  };
  const stopBatch = () => {
    nativeCall('cancelBatchDownload').then(st => { if (mounted.current && st) setBatch(st); }).catch(() => {});
  };
  const run = async (action, target = episode) => {
    if (!isSeasonCurrent() || !target || mediaBusy || dispatchedPlay.current || activeOperation.current?.action === 'download') return;
    if (activeOperation.current?.action === action && String(activeOperation.current.vid) === String(target.vid)) return;
    // The event's episode, not a future React state update, is authoritative.
    // Different pending play choices supersede one another; repeated confirms
    // on the same episode coalesce before any asynchronous bridge work starts.
    const request = { action, vid: target.vid };
    activeOperation.current = request;
    const current = () => mounted.current && isSeasonCurrent() && activeOperation.current === request;
    setOperation(action); setOpError(null); setResumeError('');
    if (action === 'download') onSeasonLock(true);
    try {
      const options = await nativeCall('getPlaybackOptions');
      if (!current()) return;
      setMediaOptions(options);
      const params = { series: compactSeries(item), episode: compactEpisode(target), quality: options.quality, speed: options.speed };
      if (action === 'play') {
        // Initial, selected and continuous episodes now use the same native
        // resolver/fallback state machine. No JS preflight can fail beforehand.
        Object.assign(params, { episodes: item.episodes.map(compactEpisode), ...preferences, resolveInPlayer: true });
        // Only the selected season enters native playback/casting. Manual season
        // discovery and history navigation must not delay play or extend its queue.
        assertPlaybackRequestSize(params);
        dispatchedPlay.current = request; setPlayDispatched(true); onSeasonLock(true);
      } else {
        // Manual downloads keep their exact chosen quality and existing model.
        const video = await source.playback(item.seriesId, target.vid, { quality: options.quality });
        if (!current()) return;
        const playInfo = { ...video, contentKey: video.contentKey ?? null, source: video.source || 'web', codec: video.codec || '', userAgent: video.userAgent || 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36', referer: video.referer ?? (['app', 'api'].includes(video.source) ? '' : 'https://hongguoduanju.com/'), vid: target.vid };
        Object.assign(params, { url: playInfo.url, playInfo });
      }
      await nativeCall(action, params);
      if (current() && action === 'download') notify(`第 ${target.index} 集已加入系统下载`);
    } catch (error) { if (current()) { const text = errorText(error); setOpError({ text: /HTTP\s*404/i.test(text) ? '官网当前未提供本集片源（HTTP 404）。公开网页片源与官方 App 的剧集范围可能不同。' : text, action, episode: target }); } }
    finally {
      if (dispatchedPlay.current === request) { dispatchedPlay.current = null; if (mounted.current) setPlayDispatched(false); }
      if (current()) { activeOperation.current = null; setOperation(null); onSeasonLock(false); }
    }
  };
  const playEpisode = (entry) => {
    if (mediaBusy || dispatchedPlay.current || activeOperation.current?.action === 'download') return;
    consumedResume.current = resumeIntent?.token; syncReturnedEpisode.current = false; setSelectedVid(entry.vid);
    run('play', entry);
  };
  useEffect(() => {
    if (!resumeIntent || consumedResume.current === resumeIntent.token || state.busy || state.error || !state.item) return;
    consumedResume.current = resumeIntent.token;
    const target = state.item.seriesId === resumeIntent.seriesId && state.item.episodes.find(entry => entry.vid === resumeIntent.vid);
    if (!target) { setSelectedVid(null); setResumeError('上次观看的分集已不在当前目录，请手动选择；未自动播放其他集。'); return; }
    setSelectedVid(target.vid); run('play', target);
  }, [state.item, resumeIntent?.token]);
  // On TV, move initial focus from the top Back button straight onto the hero Play button
  // once the drama finishes loading so one OK press starts playback immediately.
  useEffect(() => {
    if (!isTv || state.busy || state.error || !state.item || !episode) return;
    const sid = String(state.item.seriesId || '');
    if (!sid || tvInitialFocused.current === sid) return;
    tvInitialFocused.current = sid;
    const active = document.activeElement;
    const canMove = !active || active === document.body || active.classList?.contains('back-button');
    if (canMove) {
      requestAnimationFrame(() => {
        const button = playButtonRef.current;
        if (button && button.isConnected && !button.disabled) button.focus({ preventScroll: true });
      });
    }
  }, [isTv, state.busy, state.error, state.item, episode]);
  const synopsis = !isTv && synopsisLong ? (
    <div className="desc-row">
      <p ref={description} id="detail-description" className={`detail-description${!descriptionExpanded ? ' description-collapsed' : ''}`}>{item.description || '暂无剧情简介。'}</p>
      <button className="description-toggle" type="button" aria-expanded={descriptionExpanded} aria-controls="detail-description" onClick={() => setDescriptionExpanded(value => !value)}>{descriptionExpanded ? '收起' : '展开'}</button>
    </div>
  ) : <p ref={description} id="detail-description" className="detail-description">{item.description || '暂无剧情简介。'}</p>;
  const separateSynopsis = polishUi && !isTv;
  const favoriteButton = <button type="button" className={`favorite-chip chip-fav${isFavorite ? ' on' : ''}`} onClick={favorite} disabled={favoriteBusy || pointError || pointBusy} aria-pressed={isFavorite}>
    <Heart size={isTv ? 18 : 16} />{favoriteBusy ? '保存中…' : isFavorite ? '已追' : '追剧'}
  </button>;
  const playActions = !state.busy && !state.error && state.item ? <div className="play-actions">{!episode && <p role="status">选择要播放的集数</p>}<div><button ref={playButtonRef} className="button primary dock-play" disabled={!episode || !!operation || mediaBusy} onClick={() => run('play')}><Play />{operation === 'play' ? '正在打开…' : episode ? `${String(episode.vid) === String(lastWatchedVid) ? '继续播放' : '播放'} · 第 ${episode.index} 集` : '播放'}</button><button className="button dock-download" disabled={!episode || !!operation || mediaBusy} onClick={() => run('download')} aria-label="下载本集"><Download />{operation === 'download' ? '准备中…' : '缓存'}</button></div></div> : null;
  return <div className="detail-page">
    <div className="detail-scroll">
    <button className="back-button" onClick={onBack}><ChevronRight size={20} />返回</button>
    <div className="season-detail-panel" {...seasonPanel}>
    {resumeError && <p className="resume-error" role="alert">{resumeError}</p>}
    <Status busy={state.busy} error={state.error} onRetry={() => setReload((n) => n + 1)}>
      <section className="detail-summary">
        <div className="detail-cover"><DetailCover url={item.coverUrl} /></div>
        <div className="detail-copy">
          <h1 className="title-clamp">{item.title}</h1>
          <div className="detail-chips">
            <span className="chip chip-strong">{item.episodeLabel || (item.episodeCount ? `全 ${item.episodeCount} 集` : '剧集详情')}</span>
            {(item.tags || []).slice(0, 3).map(tag => <span key={tag} className="chip">{tag}</span>)}
            {!isTv && favoriteButton}
          </div>
          {isTv && <div className="tv-detail-actions">{playActions}{favoriteButton}</div>}
          {!separateSynopsis && synopsis}
          {favoriteError && <p className="text-error" role="alert">{favoriteError} {pointError ? <button type="button" className="button" onClick={() => setReload(n => n + 1)}>重试剧集状态</button> : "点击追剧按钮重试。"}</p>}
        </div>
        {separateSynopsis && <div className="detail-synopsis">{synopsis}</div>}
      </section>
    </Status>
    {seasonSelector}
    {!state.busy && !state.error && state.item && <>
      <section className="episode-section"><header><h2>选集</h2><span className="episode-count">{state.item?.episodes?.length || 0} 集</span><button className="text-toggle" type="button" disabled={!!batch?.running || mediaBusy} onClick={() => setBatchPanel(value => !value)}>{batchPanel ? '收起' : '批量下载'}</button></header>
      {batchPanel && <div className="batch-panel" role="group" aria-label="批量下载">
        <div className="batch-range">
          <label htmlFor="batch-start">起始集<input id="batch-start" type="number" min={1} max={episodes.length} value={batchStart} onChange={(event) => setBatchStart(event.target.value)} /></label>
          <label htmlFor="batch-end">结束集<input id="batch-end" type="number" min={1} max={episodes.length} value={batchEnd} onChange={(event) => setBatchEnd(event.target.value)} /></label>
        </div>
        <p className="account-note">按所选清晰度后台队列缓存（单次最多 200 集），失败集数会自动跳过。离开本页或切去「下载」页查看进度不受影响。</p>
        {batch?.running ? <div className="batch-progress" role="status">
          <p>后台批量下载中{batch.title && String(batch.seriesId) !== String(item.seriesId) ? `（${batch.title}）` : ''}：已完成 {batch.done} / {batch.total}{batch.failed?.length ? ` · 失败 ${batch.failed.length}` : ''}</p>
          <progress value={batch.done} max={Math.max(1, batch.total)} aria-label="批量下载进度" />
          <div className="about-links"><button type="button" className="button" onClick={stopBatch}>停止后续取源</button></div>
          {!!batch.failed?.length && <p className="text-error">{batch.failed.map(failure => `第 ${failure.index} 集：${failure.reason}`).join('；')}</p>}
        </div> : <div className="about-links"><button type="button" className="button primary" disabled={!batchRangeValid} onClick={() => startBatch(Number(batchStart), Number(batchEnd))}>开始下载 {batchCount} 集</button></div>}
      </div>}
      <div className="episode-browser" hidden={!grouped}>{isTv ? <div className="filter-chips episode-group-chips" role="group" aria-label="分集范围">{Array.from({ length: groupCount }, (_, group) => <button key={group} type="button" aria-pressed={episodeGroup === group} onClick={() => setEpisodeGroup(group)}>{group * 30 + 1}–{Math.min((group + 1) * 30, episodes.length)} 集</button>)}</div> : <label htmlFor="episode-range"><select id="episode-range" aria-label="分集范围" value={episodeGroup} onChange={(event) => setEpisodeGroup(Number(event.target.value))}>{Array.from({ length: groupCount }, (_, group) => <option key={group} value={group}>第 {group * 30 + 1}–{Math.min((group + 1) * 30, episodes.length)} 集</option>)}</select></label>}<button className="button" type="button" disabled={!episode} onClick={locateEpisode}>定位第 {episode?.index || '—'} 集</button></div><div ref={episodeGrid} className="episode-grid" role="group" aria-label="选择剧集">{visibleEpisodes.map((entry) => <button key={`${entry.index}-${entry.vid}`} disabled={operation === 'download' || mediaBusy || playDispatched} title={`播放第 ${entry.index} 集`} aria-label={`播放第 ${entry.index} 集`} aria-pressed={String(entry.vid) === String(selectedVid)} onClick={() => playEpisode(entry)}><span>{entry.index}</span></button>)}</div>{!state.item?.episodes?.length && <p className="empty-episodes">当前没有剧集。</p>}</section>
      <details className="detail-settings" open={isTv ? true : undefined}><summary>播放设置<ChevronRight size={16} /></summary>
      <section className="playback-settings" aria-label="清晰度与倍速">
        <div className="playback-setting"><div><h2>清晰度</h2><p>播放失败时自动尝试较低清晰度，缓存仍按所选清晰度。</p></div><TvSelect isTv={isTv} ariaLabel="清晰度" title="选择清晰度" value={mediaOptions.quality} disabled={!!operation || mediaBusy} onChange={val => changeMediaOption('quality', val)} options={[{ value: 'auto', label: '自动' }, { value: '720p', label: '720p 及以上' }, { value: '1080p', label: '1080p 及以上' }]} /></div>
        <div className="playback-setting"><div><h2>播放倍速</h2><p>仅影响播放，不改变缓存文件。</p></div><TvSelect isTv={isTv} ariaLabel="播放倍速" title="选择播放倍速" value={mediaOptions.speed} disabled={!!operation || mediaBusy} onChange={val => changeMediaOption('speed', Number(val))} options={[0.75, 1, 1.25, 1.5, 2].map(speed => ({ value: speed, label: `${speed}×` }))} /></div>
        <div className="playback-setting"><div><h2>播放解码引擎</h2><p>默认优先系统播放、异常切 Media3；可选直接优先 Media3（支持 0.5×–3.0× 与强兼容解码；花屏/撕裂时可切 TextureView 防花屏模式）。</p></div><TvSelect isTv={isTv} ariaLabel="播放解码引擎" title="选择播放解码引擎" value={mediaOptions.decoder || 'auto'} disabled={!!operation || mediaBusy} onChange={val => changeMediaOption('decoder', val)} options={[{ value: 'auto', label: '自动（系统优先）' }, { value: 'media3', label: '优先 Media3 播放' }, { value: 'media3_gl', label: 'Media3 兼容（TextureView 防花屏）' }, { value: 'hw', label: '仅系统硬解' }]} /></div>
        {isTv && <div className="playback-setting"><div><h2>播放画面方向</h2><p>电视默认横屏；低版本安卓手机安装 TV 版时可设为竖屏全屏看短剧，也可在播放器右上角随时切换。</p></div><TvSelect isTv={isTv} ariaLabel="播放画面方向" title="选择播放画面方向" value={mediaOptions.tvPortrait ? 'portrait' : 'landscape'} disabled={!!operation || mediaBusy} onChange={val => changeMediaOption('tvPortrait', val === 'portrait')} options={[{ value: 'landscape', label: '横屏（电视默认）' }, { value: 'portrait', label: '竖屏（手机竖看）' }]} /></div>}
        {!isTv && <div className="playback-setting"><div><h2>切后台 / 熄屏自动听剧</h2><p>切其他应用或锁屏时自动切纯音频继续播放，回前台无缝恢复画面；主动暂停、小窗与投屏时不触发。</p></div><button className="setting-switch" type="button" role="switch" aria-checked={!!mediaOptions.autoBackgroundAudio} aria-label="切后台或熄屏自动听剧" disabled={!!operation || mediaBusy} onClick={() => changeMediaOption('autoBackgroundAudio', !mediaOptions.autoBackgroundAudio)}>{mediaOptions.autoBackgroundAudio ? '开启' : '关闭'}</button></div>}
        {mediaError && <p className="text-error" role="alert">{mediaError}</p>}
      </section>
      <section className="playback-settings" aria-label="播放设置"><div className="playback-setting"><div><h2>自动连播</h2><p>自动播放本季下一集，不跨季。</p></div><button className="setting-switch" type="button" role="switch" aria-checked={preferences.autoplay} aria-label="自动连播" disabled={!!operation} onClick={() => changePreference('autoplay')}>{preferences.autoplay ? '开启' : '关闭'}</button></div><div className="playback-setting"><div><h2>清理已看播放缓存</h2><p>保留当前集和前一集，手动下载不受影响。</p></div><button className="setting-switch" type="button" role="switch" aria-checked={preferences.cleanupPlaybackCache} aria-label="清理已看播放缓存" disabled={!!operation} onClick={() => changePreference('cleanupPlaybackCache')}>{preferences.cleanupPlaybackCache ? '开启' : '关闭'}</button></div></section>
      </details>
      <details
        className="detail-settings"
        open={reviewsOpen}
        onToggle={event => {
          const next = event.currentTarget.open;
          setReviewsOpen(next);
          if (next && !reviewsState.data && !reviewsState.loading && item?.seriesId) {
            loadSeriesReviews(item.seriesId, episode?.webId || '');
          }
        }}
      >
        <summary>
          评分与热门短评{reviewsState.data?.rating > 0 ? ` · ${Number(reviewsState.data.rating).toFixed(1)} 分` : ''}
          <ChevronRight size={16} />
        </summary>
        <section className="review-panel" aria-label="评分与热门短评">
          {reviewsState.loading ? <p className="account-note">正在读取官网公开热门短评…</p> : reviewsState.error ? (
            <div className="about-links">
              <p className="text-error">{reviewsState.error}</p>
              <button type="button" className="button" onClick={() => loadSeriesReviews(item.seriesId, episode?.webId || '')}>重试读取</button>
            </div>
          ) : reviewsState.data ? (
            (() => {
              const sList = Array.isArray(reviewsState.data.seriesReviews) ? reviewsState.data.seriesReviews : [];
              const eList = Array.isArray(reviewsState.data.episodeReviews) ? reviewsState.data.episodeReviews : [];
              const shown = sList.length > 0 ? sList : eList;
              const showingEpisodeFallback = sList.length === 0 && eList.length > 0;
              const totalLabel = sList.length > 0
                ? (reviewsState.data.seriesTotal > 0 ? ` · 共 ${reviewsState.data.seriesTotal} 条剧评` : '')
                : (reviewsState.data.episodeTotal > 0 ? ` · 首集共 ${reviewsState.data.episodeTotal} 条评论` : '');
              return (
                <>
                  <p className="account-note">
                    {reviewsState.data.rating > 0 ? `公开评分 ${Number(reviewsState.data.rating).toFixed(1)}` : (showingEpisodeFallback ? '首集公开热评' : '公开热评')}
                    {totalLabel}
                    {reviewsState.data.notice ? ` · ${reviewsState.data.notice}` : ''}
                  </p>
                  {shown.length > 0 ? (
                    <div className="review-list">
                      {shown.slice(0, 10).map((rev, idx) => (
                        <article key={`${rev.author}-${rev.createdAt || idx}`} className="review-card">
                          <header>
                            <strong>{rev.author || '红果观众'}</strong>
                            <span>{rev.rating > 0 ? `${rev.rating}分 · ` : ''}{rev.likes > 0 ? `赞 ${rev.likes}` : ''}</span>
                          </header>
                          <p>{rev.content}</p>
                        </article>
                      ))}
                    </div>
                  ) : <p className="account-note">当前暂无可展示的公开短评。</p>}
                </>
              );
            })()
          ) : <p className="account-note">展开后将读取官网公开热门短评（只读）。</p>}
        </section>
      </details>
      {opError && <div ref={operationError} className="operation-error" role="alert"><p>{opError.text}</p><button className="button" onClick={() => run(opError.action, opError.episode)}>重试{opError.action === 'play' ? '播放' : '下载'}</button></div>}
    </>}
    </div>
    </div>
    {!isTv && playActions}
  </div>;
}

/** Spatial D-pad navigation with focus-vs-edit separation & native prompt for TV text inputs.
 * Geometry and edge rules live in tv-navigation.mjs and tv-input-guard.mjs.
 * Guarded text inputs stay readOnly while navigating so Up/Down/Left/Right
 * glide across search bars and forms without popping up the IME or trapping
 * focus; pressing OK/Enter opens the reliable native EditText dialog on Android TV
 * (or falls back to WebView edit mode), while modal dialogs trap spatial focus cleanly. */
function useTvNavigation(isTv) {
  useEffect(() => {
    if (!isTv) return;
    let prompting = false;
    let lastPromptClosedAt = 0;
    const toggleKeyboard = (dir) => {
      nativeCall(dir === 'show' ? 'showKeyboard' : 'hideKeyboard').catch(() => {});
    };
    const openNativePrompt = (element) => {
      if (!isTextInputControl(element) || element.disabled || element.getAttribute?.('data-tv-native-readonly') === '1') return;
      if (prompting) return;
      const canNativePrompt = typeof window !== 'undefined' && typeof window.AndroidBridge?.postMessage === 'function';
      if (!canNativePrompt) {
        enterTvEditMode(element, toggleKeyboard);
        return;
      }
      const config = extractInputPromptConfig(element);
      if (!config) return;
      prompting = true;
      nativeCall('promptTextInput', {
        title: config.title,
        value: config.value,
        placeholder: config.placeholder,
        inputType: config.inputType,
        maxLength: config.maxLength,
        submitLabel: config.submitLabel,
      }, 10 * 60 * 1000).then((result) => {
        prompting = false;
        lastPromptClosedAt = Date.now();
        if (result?.confirmed && element.isConnected) {
          const nextValue = String(result.value ?? '');
          applyInputValue(element, nextValue);
          element.focus?.();
          if (config.shouldAutoSubmit && nextValue.trim()) {
            setTimeout(() => { if (element.isConnected) submitParentForm(element); }, 0);
          }
        } else if (element.isConnected) {
          element.focus?.();
        }
      }).catch(() => {
        prompting = false;
        lastPromptClosedAt = Date.now();
        if (element.isConnected) enterTvEditMode(element, toggleKeyboard);
      });
    };

    guardAllTextInputs(document);
    const observer = typeof MutationObserver === 'function' ? new MutationObserver((records) => {
      for (const rec of records) {
        for (const node of rec.addedNodes) {
          if (node.nodeType !== 1) continue;
          if (isTextInputControl(node)) guardTextInput(node);
          else if (node.querySelectorAll) guardAllTextInputs(node);
        }
      }
    }) : null;
    if (observer && document.body) observer.observe(document.body, { childList: true, subtree: true });

    const onFocusIn = (event) => {
      const target = event.target;
      if (isTextInputControl(target) && !isTvEditing(target)) {
        guardTextInput(target);
      }
    };
    const onBlur = (event) => {
      const target = event.target;
      if (isTextInputControl(target) && isTvEditing(target)) {
        exitTvEditMode(target, toggleKeyboard);
      }
    };
    const onClick = (event) => {
      const target = event.target;
      if (isTextInputControl(target) && !isTvEditing(target)) {
        if (prompting || Date.now() - lastPromptClosedAt < 250) {
          event.preventDefault();
          return;
        }
        event.preventDefault();
        openNativePrompt(target);
      }
    };

    const keydown = (event) => {
      if (event.defaultPrevented || prompting) return;
      const key = normalizeTvKey(event);
      if (!key) return;
      const focused = document.activeElement;
      if (isTextInputControl(focused)) {
        const editing = isTvEditing(focused);
        // Hardware/Bluetooth keyboard: direct typing unlocks edit mode immediately.
        if (!editing && isPrintableTypingKey(event)) {
          enterTvEditMode(focused, toggleKeyboard);
          return;
        }
        if (!['ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight', 'Enter', 'Escape', ' '].includes(key)) return;
        const valueLength = typeof focused.value === 'string' ? focused.value.length : 0;
        let selectionStart = 0;
        let selectionEnd = 0;
        try {
          selectionStart = typeof focused.selectionStart === 'number' ? focused.selectionStart : 0;
          selectionEnd = typeof focused.selectionEnd === 'number' ? focused.selectionEnd : selectionStart;
        } catch { /* unsupported input type */ }
        const action = decideTvInputKeyAction({
          tagName: focused.tagName,
          type: focused.type,
          key,
          isEditing: editing,
          selectionStart,
          selectionEnd,
          valueLength,
        });
        if (action === 'enter_edit') {
          event.preventDefault();
          openNativePrompt(focused);
          return;
        }
        if (action === 'exit_edit') {
          event.preventDefault();
          exitTvEditMode(focused, toggleKeyboard);
          return;
        }
        if (action === 'submit_and_exit') {
          event.preventDefault();
          exitTvEditMode(focused, toggleKeyboard);
          setTimeout(() => { if (focused.isConnected) submitParentForm(focused); }, 0);
          return;
        }
        if (action === 'passthrough') return;
        // action === 'navigate': leave edit mode if needed and continue to spatial navigation
        if (editing) exitTvEditMode(focused, toggleKeyboard);
      }
      if (!['ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight', 'Enter', 'Escape'].includes(key)) return;
      if (key === 'Escape') return;
      if (key === 'Enter') {
        if (focused?.matches('button, [role="button"], [role="option"], [role="switch"], [role="tab"], summary, a[href], input[type="checkbox"]')) {
          event.preventDefault();
          focused.click();
        }
        return;
      }
      // Strictly single-column login forms step vertically in DOM order.
      const accountForm = focused?.closest('.account-form, .sources-login');
      if (accountForm && ['ArrowUp', 'ArrowDown'].includes(key)) {
        const fields = [...accountForm.querySelectorAll('input:not(:disabled),textarea:not(:disabled),select:not(:disabled),button:not(:disabled)')].filter(element => element.getClientRects().length);
        const at = fields.indexOf(focused), next = at + (key === 'ArrowDown' ? 1 : -1);
        if (at >= 0 && next >= 0 && next < fields.length) {
          event.preventDefault(); fields[next].focus(); fields[next].scrollIntoView({ block: 'nearest', inline: 'nearest' }); return;
        }
      }
      if (focused?.matches('.license-text') && ['ArrowUp', 'ArrowDown'].includes(key)) {
        const down = key === 'ArrowDown';
        if (down ? focused.scrollTop + focused.clientHeight < focused.scrollHeight - 1 : focused.scrollTop > 0) {
          event.preventDefault();
          focused.scrollTop += (down ? 1 : -1) * focused.clientHeight * 0.7;
          return;
        }
      }
      // Trap D-pad navigation inside the topmost open modal dialog when one is visible.
      const dialogs = [...document.querySelectorAll('[role="dialog"][aria-modal="true"]')]
        .filter((el) => el.getClientRects().length && getComputedStyle(el).visibility !== 'hidden');
      const scope = dialogs.length ? dialogs[dialogs.length - 1] : document;
      const controls = [...scope.querySelectorAll('button:not(:disabled),input:not(:disabled),textarea:not(:disabled),select:not(:disabled),summary,a[href],[tabindex="0"]')]
        .filter((element) => element.getClientRects().length && getComputedStyle(element).visibility !== 'hidden'
          && (!element.matches('.season-choice[role="tab"]') || element.tabIndex >= 0 || element === focused))
        .map((element) => ({ element, rect: element.getBoundingClientRect(), boundary: element.closest(TV_GRID_SELECTORS),
          poster: element.classList.contains('poster'), nav: !!element.closest('.app-nav') }));
      if (!controls.length) { event.preventDefault(); return; }
      event.preventDefault();
      const current = controls.find((control) => control.element === focused);
      const target = current ? pickSpatialCandidate(controls, current, key) : pickInitialControl(controls);
      if (target) { target.element.focus(); target.element.scrollIntoView({ block: 'nearest', inline: 'nearest' }); }
    };
    document.addEventListener('focusin', onFocusIn, true);
    document.addEventListener('blur', onBlur, true);
    document.addEventListener('click', onClick, true);
    document.addEventListener('keydown', keydown);
    return () => {
      observer?.disconnect();
      document.removeEventListener('focusin', onFocusIn, true);
      document.removeEventListener('blur', onBlur, true);
      document.removeEventListener('click', onClick, true);
      document.removeEventListener('keydown', keydown);
    };
  }, [isTv]);
}

/** Remote announcement dialog: urgent waits for acknowledgement, normal auto-collapses. */
function AnnouncementDialog({ announcement, onClose }) {
  const [remaining, setRemaining] = useState(30);
  const urgent = announcement.urgent === true;
  const link = announcementLink(announcement.body);
  useEffect(() => {
    if (urgent) return undefined;
    const timer = setInterval(() => setRemaining(value => value - 1), 1000);
    return () => clearInterval(timer);
  }, [urgent]);
  useEffect(() => { if (!urgent && remaining <= 0) onClose(''); }, [remaining, urgent, onClose]);
  return <div className="announcement-overlay" role="dialog" aria-modal="true" aria-label={urgent ? '紧急公告' : '公告'}>
    <div className="announcement-card">
      <p className={`announcement-tag${urgent ? ' urgent' : ''}`}>{urgent ? '紧急公告' : '公告'}</p>
      <h2>{announcement.title}</h2>
      <p className="announcement-body">{announcement.body}</p>
      {link && <div className="announcement-actions"><button type="button" className="button" onClick={() => { nativeCall('openExternal', { url: link }).catch(() => { }); }}><ExternalLink />在浏览器打开链接</button></div>}
      <div className="announcement-actions">
        {urgent
          ? <button type="button" className="button primary" onClick={() => onClose('')}>知道了</button>
          : <>
            <button type="button" className="button" onClick={() => onClose('day')}>今日不再提醒</button>
            <button type="button" className="button" onClick={() => onClose('version')}>更新前不再提醒</button>
          </>}
      </div>
      {!urgent && remaining > 0 && <p className="announcement-count">{remaining} 秒后自动收起</p>}
    </div>
  </div>;
}

/** About-page switches for the two announcement channels plus a manual view. */
function AnnouncementSettings({ announcementsRef, notify }) {
  const [preferences, setPreferences] = useState(null);
  const [manual, setManual] = useState(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  useEffect(() => { const service = announcementsRef.current?.service; if (service) setPreferences(service.getPreferences()); }, [announcementsRef]);
  const toggle = key => {
    const service = announcementsRef.current?.service; if (!service || !preferences) return;
    const result = service.setPreferences({ [key]: !preferences[key] });
    if (result.success) { setPreferences(result.preferences); setError(''); } else setError(result.error);
  };
  const view = async () => {
    const service = announcementsRef.current?.service; if (!service) return;
    setBusy(true); setError('');
    try { const result = await service.manual(); setManual(result); if (result.error) setError(result.error); }
    catch (failure) { setError(errorText(failure)); }
    finally { setBusy(false); }
  };
  return <section className="about-section announcement-settings" aria-label="公告设置">
    <h2>公告</h2>
    {preferences && <div className="announcement-switches">
      <label><input type="checkbox" checked={preferences.normalEnabled} onChange={() => toggle('normalEnabled')} />普通公告（版本更新等说明）</label>
      <label><input type="checkbox" checked={preferences.emergencyEnabled} onChange={() => toggle('emergencyEnabled')} />紧急公告（服务异常等必要通知）</label>
    </div>}
    {error && <p className="text-error" role="alert">{error}</p>}
    <div className="about-links"><button className="button" disabled={busy} onClick={view}>{busy ? '正在读取…' : '查看当前公告'}</button></div>
    {manual?.announcement && <div className="announcement-manual">
      <p className="announcement-tag">{manual.announcement.urgent ? '紧急公告' : '公告'}</p>
      <p><strong>{manual.announcement.title}</strong></p>
      <p className="announcement-body">{manual.announcement.body}</p>
      <div className="about-links"><button className="button" onClick={() => setManual(null)}>收起</button></div>
    </div>}
  </section>;
}

const SESSION_KEY = 'hongguo.session.v1';
const SOURCES_ENTRY_KEY = 'hongguo.sourcesEntry.v1';
const TVBOX_ENTRY_KEY = 'hongguo.tvboxEntry.v1';
const readSourcesEntryEnabled = () => {
  try { return localStorage.getItem(SOURCES_ENTRY_KEY) === 'true'; } catch { return false; }
};
const readTvboxEntryEnabled = () => {
  try { return localStorage.getItem(TVBOX_ENTRY_KEY) === 'true'; } catch { return false; }
};
// MainActivity appends restore=1 when the system recreated the activity after a
// background process death; only that path reopens the last browsing session.
const PROCESS_RESTORED = typeof window !== 'undefined' && /(?:^|[?&])restore=1(?:&|$)/.test(window.location.search || '');
const readSession = () => {
  try {
    const saved = JSON.parse(localStorage.getItem(SESSION_KEY) || 'null');
    if (!saved || typeof saved !== 'object') return null;
    const tab = NAV.some(entry => entry.id === saved.tab) ? saved.tab : 'discover';
    const id = String(saved.detail?.seriesId || '');
    const seriesId = /^[1-9][0-9]{0,29}$/.test(id) && !isRetiredSeriesId(id) ? id : null;
    return { tab, detail: seriesId ? { seriesId, title: String(saved.detail.title || '') } : null };
  } catch { return null; }
};

export default function App() {
  const restored = PROCESS_RESTORED ? readSession() : null;
  const [tab, setTab] = useState(() => restored?.tab || 'discover');
  const [detail, setDetail] = useState(null);
  const androidPackage = typeof __HONGGUO_PACKAGED_ANDROID__ !== 'undefined' && __HONGGUO_PACKAGED_ANDROID__;
  const juguoApi = androidPackage || typeof window === 'undefined' ? undefined : window.JuguoDesktop;
  const juguoSettings = useJuguoSettings(juguoApi);
  const juguoEnabled = !!juguoApi && juguoSettings.enabled;
  const polishUi = !juguoApi;
  const [info, setInfo] = useState({ isTv: false, version: '' });
  const [infoError, setInfoError] = useState('');
  const androidSourcesApi = getAndroidSourcesApi(info);
  const sourcesApi = androidSourcesApi;
  const [sourcesEntryEnabled, setSourcesEntryEnabled] = useState(readSourcesEntryEnabled);
  const toggleSourcesEntry = useCallback((next) => {
    const enabled = typeof next === 'boolean' ? next : !sourcesEntryEnabled;
    setSourcesEntryEnabled(enabled);
    try { localStorage.setItem(SOURCES_ENTRY_KEY, String(enabled)); } catch { }
    if (!enabled) setTab(current => current === 'sources' ? 'discover' : current);
  }, [sourcesEntryEnabled]);
  const tvboxSupported = hasAndroidTvBox();
  const [tvboxEntryEnabled, setTvboxEntryEnabled] = useState(readTvboxEntryEnabled);
  const toggleTvboxEntry = useCallback((next) => {
    const enabled = typeof next === 'boolean' ? next : !tvboxEntryEnabled;
    setTvboxEntryEnabled(enabled);
    try { localStorage.setItem(TVBOX_ENTRY_KEY, String(enabled)); } catch { }
    if (!enabled) setTab(current => current === 'tvbox' ? 'discover' : current);
  }, [tvboxEntryEnabled]);
  const sourceEntry = useRef(null);
  const restoreSourceEntry = useRef(false);
  const closeSources = useCallback(() => { restoreSourceEntry.current = true; setTab('discover'); }, []);
  const sourcesSupported = !!sourcesApi;
  const mobileSourcesShortcut = sourcesSupported && !info.isTv && sourcesEntryEnabled;
  const tvSourcesNav = sourcesSupported && !!info.isTv && sourcesEntryEnabled;
  const [library, setLibrary] = useState(EMPTY_LIBRARY);
  const [libraryBusy, setLibraryBusy] = useState(true);
  const [libraryError, setLibraryError] = useState('');
  const [notice, setNotice] = useState('');
  const [accountFocus, setAccountFocus] = useState(0);
  const content = useRef(null);
  const lastDetailFocus = useRef(null);
  const libraryReadEpoch = useRef(0);
  const libraryOwner = useRef(null);
  const accountTransition = useRef(false);
  const previousScroll = useRef(0);
  const noticeTimer = useRef(null);
  const bootLiveRedirected = useRef(false);
  const loadInfo = useCallback(async () => {
    try {
      const result = await nativeCall('getInfo');
      setInfo(result);
      setInfoError('');
      if (result?.iptvBootToLive && !PROCESS_RESTORED && !bootLiveRedirected.current) {
        bootLiveRedirected.current = true;
        setTab(cur => (cur === 'discover' ? 'iptv' : cur));
      }
    } catch (error) { setInfoError(errorText(error)); }
  }, []);
  const loadLibrary = useCallback(async () => { if (accountTransition.current) return; const epoch = ++libraryReadEpoch.current; setLibraryBusy(true); setLibraryError(''); try { const result = await nativeCall('getLibrary'); if (epoch !== libraryReadEpoch.current) return; if (typeof result.owner === "string") libraryOwner.current = result.owner; setLibrary({ favorites: result.favorites || [], history: result.history || [], projection: result.projection || null, owner: result.owner }); setLibraryError(''); } catch (error) { if (epoch === libraryReadEpoch.current) setLibraryError(errorText(error)); } finally { if (epoch === libraryReadEpoch.current) setLibraryBusy(false); } }, []);
  const replaceLibrary = useCallback(value => { libraryReadEpoch.current++; setLibrary(value); setLibraryBusy(false); }, []);
  const notify = useCallback((text) => {
    if (!text) return;
    setNotice(text);
    clearTimeout(noticeTimer.current);
    noticeTimer.current = setTimeout(() => setNotice(''), 2200);
  }, []);
  const [announcement, setAnnouncement] = useState(null);
  const announcements = useRef(null);
  // Remote announcements: startup check plus a five-minute emergency watch, once the
  // version is known. Failures never surface; only validated announcements render.
  useEffect(() => {
    if (!info.version) return undefined;
    if (!announcements.current || announcements.current.version !== info.version) {
      try { announcements.current = { version: info.version, service: createAnnouncements((method, params, timeout) => nativeCall(method, params, timeout), info.version) }; }
      catch { return undefined; }
    }
    const service = announcements.current.service;
    let stopped = false;
    const check = () => service.check().then(result => { if (!stopped && result?.announcement) setAnnouncement(result.announcement); }).catch(() => { });
    check();
    const timer = setInterval(() => { if (document.visibilityState !== 'hidden') check(); }, 5 * 60 * 1000);
    return () => { stopped = true; clearInterval(timer); };
  }, [info.version]);
  useEffect(() => {
    loadInfo(); loadLibrary();
    const refresh = event => { const owner = event?.detail?.owner; if (typeof owner === 'string' && owner !== libraryOwner.current) { libraryOwner.current = owner; libraryReadEpoch.current++; setLibrary({ ...EMPTY_LIBRARY }); setLibraryError(''); } loadLibrary(); };
    const changing = () => { accountTransition.current = true; libraryReadEpoch.current++; libraryOwner.current = null; setLibrary({ ...EMPTY_LIBRARY }); setLibraryBusy(true); setLibraryError(''); };
    const settled = () => { accountTransition.current = false; loadLibrary(); };
    window.addEventListener('androidresume', refresh);
    window.addEventListener('androidaccountchanged', refresh);
    window.addEventListener('androidaccountchanging', changing);
    window.addEventListener('androidaccountsettled', settled);
    return () => {
      libraryReadEpoch.current++;
      window.removeEventListener('androidresume', refresh);
      window.removeEventListener('androidaccountchanged', refresh);
      window.removeEventListener('androidaccountchanging', changing);
      window.removeEventListener('androidaccountsettled', settled);
      clearTimeout(noticeTimer.current);
    };
  }, [loadInfo, loadLibrary]);
  useEffect(() => { document.documentElement.dataset.tv = String(!!info.isTv); }, [info.isTv]);
  useTvNavigation(!!info.isTv);
  const closeDetail = useCallback(() => { setDetail(null); setTimeout(() => lastDetailFocus.current?.isConnected && lastDetailFocus.current.focus(), 0); }, []);
  const openDetail = (series, vid) => {
    if (isRetiredSeriesId(series?.seriesId)) { notify('原黄果来源已移除，观看记录仍保留。'); return; }
    lastDetailFocus.current = document.activeElement;
    previousScroll.current = content.current?.scrollTop || 0;
    setDetail({ seed: series, initialVid: vid });
  };
  const navigate = (id) => {
    if (id === 'juguo' && !juguoEnabled) return;
    previousScroll.current = 0; setDetail(null); setTab(id);
  };
  // Keep the browsing position so a background process death can reopen it.
  useEffect(() => {
    const seed = detail?.seed || null;
    const seriesId = seed && /^[1-9][0-9]{0,29}$/.test(String(seed.seriesId || '')) ? String(seed.seriesId) : null;
    try { localStorage.setItem(SESSION_KEY, JSON.stringify({ tab, detail: seriesId ? { seriesId, title: String(seed.title || '') } : null, at: Date.now() })); } catch { }
  }, [tab, detail]);
  useEffect(() => { if (restored?.detail) openDetail(restored.detail); }, []);
  useEffect(() => { if (tab === 'juguo' && !juguoEnabled) setTab('discover'); }, [tab, juguoEnabled]);
  useEffect(() => { if (tab === 'sources' && !sourcesEntryEnabled) setTab('discover'); }, [tab, sourcesEntryEnabled]);
  useEffect(() => { if (tab === 'tvbox' && (!tvboxSupported || !tvboxEntryEnabled)) setTab('discover'); }, [tab, tvboxSupported, tvboxEntryEnabled]);
  const closeAnnouncement = mode => {
    const current = announcement;
    setAnnouncement(null);
    if (!current || !announcements.current?.service) return;
    // An urgent dialog is marked seen even when the store write fails; the service
    // reports that, not the UI. Normal dialogs silence by day or by version.
    const result = current.urgent ? announcements.current.service.acknowledge(current.id)
      : ['day', 'version'].includes(mode) ? announcements.current.service.dismiss(mode) : { success: true };
    if (!result.success) notify(result.error);
  };
  useEffect(() => { if (content.current) content.current.scrollTop = 0; }, [tab]);
  useEffect(() => {
    if (tab === 'discover' && restoreSourceEntry.current) {
      restoreSourceEntry.current = false;
      sourceEntry.current?.focus();
    }
  }, [tab]);
  useEffect(() => { if (content.current) content.current.scrollTop = detail ? 0 : previousScroll.current; if (detail) content.current?.querySelector('.back-button')?.focus(); }, [detail?.seed?.seriesId]);
  useEffect(() => {
    const back = () => {
      if (info.isTv && isTvEditing(document.activeElement)) {
        exitTvEditMode(document.activeElement, dir => nativeCall(dir === 'show' ? 'showKeyboard' : 'hideKeyboard').catch(() => {}));
        return true;
      }
      if (!window.dispatchEvent(new CustomEvent('tvdialogback', { cancelable: true }))) return true;
      if (!window.dispatchEvent(new CustomEvent('androiddownloadback', { cancelable: true }))) return true;
      if (tab === 'iptv' && !window.dispatchEvent(new CustomEvent('iptvback', { cancelable: true }))) return true;
      if (tab === 'tvbox' && !window.dispatchEvent(new CustomEvent('tvboxback', { cancelable: true }))) return true;
      if (tab === 'juguo' && !window.dispatchEvent(new CustomEvent('juguoback', { cancelable: true }))) return true;
      if (tab === 'sources' && !window.dispatchEvent(new CustomEvent('desktopsourcesback', { cancelable: true }))) return true;
      if (detail) { closeDetail(); return true; }
      if (tab === 'sources' && androidSourcesApi && !info.isTv) { closeSources(); return true; }
      if (tab !== 'discover') { setTab('discover'); return true; }
      return false;
    };
    window.__androidBack = back;
    // A share link resolves to a series id natively; only an exact numeric id may open a detail.
    window.__androidOpenSeries = (seriesId, titleText = '') => { const id = String(seriesId || ''); if (/^\d{1,30}$/.test(id)) openDetail({ seriesId: id, title: String(titleText || '') }); };
    window.__androidSearchPush = (raw) => {
      let msg = raw;
      if (typeof raw === 'string') { try { msg = JSON.parse(raw); } catch { return; } }
      const kw = String(msg?.keyword || '').trim().slice(0, 100);
      if (!kw) return;
      const target = msg?.target === 'hongguo' ? 'hongguo' : 'tvbox';
      setDetail(null);
      if (target === 'tvbox' && tvboxSupported) {
        if (!tvboxEntryEnabled) toggleTvboxEntry(true);
        window.__pendingTvBoxSearch = { keyword: kw, ts: Date.now() };
        setTab('tvbox');
        window.dispatchEvent(new CustomEvent('tvboxpushsearch', { detail: { keyword: kw } }));
      } else {
        window.__pendingHongguoSearch = { keyword: kw, ts: Date.now() };
        setTab('search');
        window.dispatchEvent(new CustomEvent('hongguopushsearch', { detail: { keyword: kw } }));
      }
    };
    const keydown = (event) => {
      if (event.key !== 'Escape' && event.key !== 'Backspace') return;
      if (event.target?.matches('input,textarea') && (!info.isTv || isTvEditing(event.target))) return;
      if (back()) event.preventDefault();
    };
    document.addEventListener('keydown', keydown);
    return () => {
      document.removeEventListener('keydown', keydown);
      if (window.__androidBack === back) delete window.__androidBack;
      if (window.__androidOpenSeries) delete window.__androidOpenSeries;
      if (window.__androidSearchPush) delete window.__androidSearchPush;
    };
  }, [detail, tab, closeDetail, closeSources, androidSourcesApi, info.isTv, notify, tvboxSupported, tvboxEntryEnabled, toggleTvboxEntry]);
  const phoneHideBottomSearch = !info.isTv && tvboxSupported && tvboxEntryEnabled;
  const navBase = phoneHideBottomSearch ? NAV.filter(item => item.id !== 'search') : NAV;
  const navWithTvbox = (tvboxSupported && tvboxEntryEnabled) ? [...navBase.slice(0, 2), { id: 'tvbox', label: 'TVBox', shortLabel: 'TVBox', Icon: Radio }, ...navBase.slice(2)] : navBase;
  const baseNav = tvSourcesNav ? [...navWithTvbox.slice(0, 3), { id: 'sources', label: '影视来源', Icon: Film }, ...navWithTvbox.slice(3)] : navWithTvbox;
  const navItems = juguoEnabled ? [...baseNav.slice(0, 1), { id: 'juguo', label: '剧果', Icon: Film }, ...baseNav.slice(1)] : baseNav;
  return <div className={`android-app ${info.isTv ? 'tv-layout' : 'phone-layout'}${polishUi ? ' android-ui-polish' : ''}`}>
    <nav className="app-nav" aria-label="主要导航"><div className="nav-brand"><span><Play size={21} /></span><strong>红果短剧</strong></div><div className="nav-items">{navItems.map(({ id, label, shortLabel, Icon }) => <button key={id} aria-current={!detail && tab === id ? 'page' : undefined} onClick={() => navigate(id)}><Icon size={info.isTv ? 22 : 20} /><span>{!info.isTv && shortLabel ? shortLabel : label === '我的追剧' ? <><span className="nav-word">我的</span><span className="nav-word">追剧</span></> : label}</span></button>)}</div>{info.isTv && <p className="nav-version">v{info.version || '—'}</p>}</nav>
    <div className="content-shell"><div className="phone-brand"><span><Play size={18} /></span><strong>红果短剧</strong>{(!polishUi || (phoneHideBottomSearch ? tab !== 'search' : !detail && tab !== 'discover' && tab !== 'search')) && <button className="brand-search" type="button" aria-label="搜索短剧" onClick={() => navigate('search')}><Search size={20} /></button>}</div>{infoError && <div className="environment-error" role="alert"><span>{infoError}</span><button onClick={loadInfo}>重试连接</button></div>}<main ref={content} className={`main-content${detail ? ' detail-open' : ''}`} id="main-content" data-page={detail ? 'detail' : tab}>
      {detail && <SeasonDetails key={detail.seed.seriesId} {...detail} library={library} onBack={closeDetail} onLibrary={replaceLibrary} notify={notify} isTv={!!info.isTv} polishUi={polishUi} />}
      <div className="page-slot" hidden={!!detail}>
        {tab === 'discover' && <Discover onOpen={openDetail} library={library} onSearch={() => navigate('search')} onUpdates={() => navigate('about')} onSources={mobileSourcesShortcut ? () => navigate('sources') : undefined} sourceEntry={sourceEntry} polishUi={polishUi} />}
        {tab === 'iptv' && <IptvPage isTv={!!info.isTv} notify={notify} />}
        {tab === 'tvbox' && tvboxSupported && tvboxEntryEnabled && <TvBoxPage isTv={!!info.isTv} notify={notify} />}
        {tab === 'sources' && sourcesApi && sourcesEntryEnabled && <>{mobileSourcesShortcut && <button type="button" className="back-button source-discover-back" autoFocus onClick={closeSources}><ChevronRight />返回发现</button>}<SourcesDesktop api={sourcesApi} PosterGrid={PosterGrid} Status={Status} onOpenHongguo={openDetail} onOpenNativeHongguo={() => navigate('discover')} sourceButtons={!!androidSourcesApi} isTv={!!info.isTv} /></>}
        {tab === 'juguo' && juguoEnabled && <JuguoPage api={juguoApi} PosterGrid={PosterGrid} Status={Status} />}
        {tab === 'search' && <SearchPage onOpen={openDetail} isTv={!!info.isTv} library={library} onOpenLanCompanion={info.isTv && tvboxSupported ? () => navigate('about') : null} />}
        {tab === 'library' && <Library library={library} error={libraryError} busy={libraryBusy} onRetry={loadLibrary} onOpen={openDetail} onAccount={() => { navigate('about'); setAccountFocus(value => value + 1); }} onLibrary={replaceLibrary} notify={notify} />}
        {tab === 'downloads' && !detail && <Downloads notify={notify} />}
        {tab === 'about' && <About info={info} notify={notify} accountFocus={accountFocus} announcementsRef={announcements} juguoSettings={juguoApi && juguoSettings} sourcesSettings={sourcesSupported ? { enabled: sourcesEntryEnabled, onToggle: toggleSourcesEntry, onOpen: () => navigate('sources') } : null} tvboxSettings={tvboxSupported ? { enabled: tvboxEntryEnabled, onToggle: toggleTvboxEntry, onOpen: () => navigate('tvbox') } : null} />}
      </div>
    </main></div>{notice && <div className="toast" role="status">{notice}</div>}
    {announcement && <AnnouncementDialog announcement={announcement} onClose={closeAnnouncement} />}
  </div>;
}
