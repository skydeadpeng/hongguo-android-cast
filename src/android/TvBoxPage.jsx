import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { ChevronRight, Film, Heart, Play, RefreshCw, Search, Settings, Tv } from '../components/icons.jsx';
import { hasAndroidTvBox, subscribeTvBoxEvents, tvboxCall } from './tvbox-bridge.mjs';
import TvSelect from './TvSelect.jsx';
import './tvbox.css';

const ENGINE_LABELS = {
  maccms_json: '采集',
  maccms_xml: 'XML',
  remote_api: '云API',
  rule: '规则',
  js: 'JS',
  jar: 'Jar',
  webdav: '云盘',
  builtin: '内置',
  other: '其他',
};

const PAN_PROVIDERS = [
  { key: 'quark', label: '夸克网盘', placeholder: '粘贴夸克 Cookie', quickLogin: true, quickHint: '官方扫码 / 存码打开夸克 App' },
  { key: 'uc', label: 'UC 网盘', placeholder: '粘贴 UC Cookie', quickLogin: true, quickHint: '官方扫码 / 存码打开 UC 浏览器' },
  { key: 'ali', label: '阿里云盘', placeholder: '粘贴 Refresh Token', quickLogin: true, quickHint: '官方扫码 / 存码打开阿里云盘 App' },
  { key: 'pan115', label: '115 网盘', placeholder: '粘贴 115 Cookie', quickLogin: true, quickHint: '官方扫码 / 存码打开 115 App' },
  { key: 'baidu', label: '百度网盘', placeholder: '粘贴百度 Cookie', quickLogin: true, quickHint: '官方扫码 / 存码打开百度网盘 App' },
  { key: 'pikpak', label: 'PikPak', placeholder: '粘贴 PikPak Token', quickLogin: false, quickHint: '手动粘贴或扫码推送' },
];

const formatTime = (ms) => {
  const s = Math.max(0, Math.floor((Number(ms) || 0) / 1000));
  const m = Math.floor(s / 60);
  return `${m}:${String(s % 60).padStart(2, '0')}`;
};

const TVBOX_SEARCH_HISTORY_KEY = 'tvbox-search-history-v1';
const loadTvBoxSearchHistory = () => {
  try {
    const raw = localStorage.getItem(TVBOX_SEARCH_HISTORY_KEY);
    const parsed = raw ? JSON.parse(raw) : [];
    return Array.isArray(parsed) ? parsed.filter(x => typeof x === 'string' && x.trim()).slice(0, 12) : [];
  } catch { return []; }
};
const saveTvBoxSearchHistory = (list) => {
  try { localStorage.setItem(TVBOX_SEARCH_HISTORY_KEY, JSON.stringify(list.slice(0, 12))); } catch {}
};
const normalizeMergeTitle = (name) => String(name || '')
  .toLowerCase()
  .replace(/[\s\-_·•:：()（）\[\]【】《》'"“”‘’]+/g, '')
  .trim();

function PosterCard({ item, onOpen, showSite }) {
  const [imgBroken, setImgBroken] = useState(false);
  useEffect(() => { setImgBroken(false); }, [item?.vod_pic]);
  return (
    <button type="button" className="tvbox-card" onClick={() => onOpen(item)}>
      <div className="tvbox-poster-wrap">
        {item.vod_pic && !imgBroken
          ? <img src={item.vod_pic} alt="" loading="lazy" onError={() => setImgBroken(true)} />
          : <div className="tvbox-poster-fallback">{item.vod_name || '无封面'}</div>}
        {showSite && item.siteName && <span className="tvbox-site-tag">{item.siteName}</span>}
        {item.vod_remarks && <span className="tvbox-remark">{item.vod_remarks}</span>}
      </div>
      <span className="tvbox-card-title">{item.vod_name}</span>
    </button>
  );
}

export default function TvBoxPage({ isTv, notify }) {
  const [state, setState] = useState(null);
  const [busy, setBusy] = useState(true);
  const [error, setError] = useState('');

  // Navigation overlays
  const [panel, setPanel] = useState(''); // '' | 'config' | 'sites' | 'favorites' | 'history'
  const [configTab, setConfigTab] = useState('repos'); // 'repos' | 'lan' | 'pan' | 'security'
  const [detail, setDetail] = useState(null);
  const [detailBusy, setDetailBusy] = useState(false);
  const [detailError, setDetailError] = useState('');
  const [detailLineIdx, setDetailLineIdx] = useState(0);
  const [actionModal, setActionModal] = useState(null);

  // Browse state
  const [classes, setClasses] = useState([]);
  const [filtersMap, setFiltersMap] = useState({});
  const [activeTid, setActiveTid] = useState('');
  const [activeFilters, setActiveFilters] = useState({});
  const [items, setItems] = useState([]);
  const [page, setPage] = useState(1);
  const [pageCount, setPageCount] = useState(1);
  const [browseBusy, setBrowseBusy] = useState(false);
  const [browseError, setBrowseError] = useState('');

  // Search state
  const [keyword, setKeyword] = useState('');
  const [searchMode, setSearchMode] = useState(''); // '' | 'single' | 'all'
  const [searchResults, setSearchResults] = useState([]);
  const [searchSiteStats, setSearchSiteStats] = useState([]);
  const [searchProgress, setSearchProgress] = useState({ done: 0, total: 0 });
  const activeSearchIdRef = useRef('');
  const [searchFilterSite, setSearchFilterSite] = useState('');
  const [searchBusy, setSearchBusy] = useState(false);
  const [mergeSearchTitles, setMergeSearchTitles] = useState(true);
  const [mergedGroupPicker, setMergedGroupPicker] = useState(null);
  const [searchHistory, setSearchHistory] = useState(loadTvBoxSearchHistory);

  // Config / LAN / Pan forms
  const [urlName, setUrlName] = useState('');
  const [urlInput, setUrlInput] = useState('');
  const [jsonName, setJsonName] = useState('');
  const [jsonInput, setJsonInput] = useState('');
  const [showManualUrl, setShowManualUrl] = useState(() => !isTv);
  const [showJsonPaste, setShowJsonPaste] = useState(false);
  const [panManualKey, setPanManualKey] = useState('');
  const [showAdvancedSec, setShowAdvancedSec] = useState(() => !isTv);
  const [configBusy, setConfigBusy] = useState(false);
  const [probeBusy, setProbeBusy] = useState(false);
  const [onlyHealthySites, setOnlyHealthySites] = useState(false);
  const [importingPresetId, setImportingPresetId] = useState('');
  const [lanStatus, setLanStatus] = useState({ running: false, url: '', qrDataUrl: '' });
  const [panDraft, setPanDraft] = useState({});
  const [uaInput, setUaInput] = useState('');
  const [danmakuApiInput, setDanmakuApiInput] = useState('');
  const [wdUrl, setWdUrl] = useState('');
  const [wdMediaUrl, setWdMediaUrl] = useState('');
  const [wdMountMedia, setWdMountMedia] = useState(true);
  const [wdUser, setWdUser] = useState('');
  const [wdPass, setWdPass] = useState('');
  const [wdAutoSync, setWdAutoSync] = useState(false);
  const [wdBusy, setWdBusy] = useState(false);
  const [wdRemoteUpdate, setWdRemoteUpdate] = useState(null);
  const wdAutoCheckedRef = useRef(false);
  const [jarConfirmOpen, setJarConfirmOpen] = useState(false);

  const mounted = useRef(true);
  const browseEpoch = useRef(0);
  useEffect(() => { mounted.current = true; return () => { mounted.current = false; }; }, []);

  const refreshState = useCallback(async () => {
    if (!hasAndroidTvBox()) {
      setBusy(false);
      setError('当前环境不支持 Android TVBox 桥接，请在安卓客户端中打开。');
      return null;
    }
    setBusy(true);
    setError('');
    try {
      const s = await tvboxCall('getState');
      if (!mounted.current) return null;
      setState(s);
      setUaInput(s.configUa || 'okhttp/3.15');
      setDanmakuApiInput(s.danmakuApi || '');
      if (s?.webdav) {
        setWdUrl(s.webdav.url || '');
        setWdMediaUrl(s.webdav.mediaUrl || '');
        setWdMountMedia(s.webdav.mountMedia !== false);
        setWdUser(s.webdav.username || '');
        setWdAutoSync(!!s.webdav.autoSync);
      }
      return s;
    } catch (err) {
      if (mounted.current) setError(err?.message || '读取 TVBox 状态失败');
      return null;
    } finally {
      if (mounted.current) setBusy(false);
    }
  }, []);

  useEffect(() => {
    refreshState();
    const unsub = subscribeTvBoxEvents((ev) => {
      if (!mounted.current) return;
      if (ev.type === 'state' && ev.payload) {
        setState(ev.payload);
      } else if (ev.type === 'notice' && ev.payload?.text) {
        notify?.(ev.payload.text);
      } else if (ev.type === 'searchChunk' && ev.payload) {
        if (!activeSearchIdRef.current || ev.payload.searchId !== activeSearchIdRef.current) return;
        const chunkItems = Array.isArray(ev.payload.items) ? ev.payload.items : [];
        if (chunkItems.length) setSearchResults(prev => [...prev, ...chunkItems]);
        if (ev.payload.site) setSearchSiteStats(prev => [...prev, ev.payload.site]);
        setSearchProgress({
          done: Number(ev.payload.doneCount) || 0,
          total: Number(ev.payload.totalCount) || 0,
        });
      } else if (ev.type === 'searchDone' && ev.payload) {
        if (!activeSearchIdRef.current || ev.payload.searchId !== activeSearchIdRef.current) return;
        activeSearchIdRef.current = '';
        setSearchBusy(false);
        setSearchProgress(prev => ({
          done: Number(ev.payload.doneCount) || prev.done,
          total: Number(ev.payload.totalCount) || prev.total,
        }));
        if (ev.payload.error) notify?.(ev.payload.error);
      }
    });
    const onResume = () => { refreshState(); };
    window.addEventListener('androidresume', onResume);
    return () => {
      unsub();
      window.removeEventListener('androidresume', onResume);
      if (activeSearchIdRef.current) {
        activeSearchIdRef.current = '';
        tvboxCall('cancelSearchAll').catch(() => {});
      }
    };
  }, [refreshState, notify]);

  const activeSite = useMemo(() => {
    const sites = state?.sites || [];
    return sites.find(s => s.key === state?.activeSiteKey) || sites[0] || null;
  }, [state]);

  const loadSiteHome = useCallback(async (siteKey) => {
    if (!siteKey) {
      setClasses([]);
      setFiltersMap({});
      setItems([]);
      setActiveTid('');
      return;
    }
    const epoch = ++browseEpoch.current;
    setBrowseBusy(true);
    setBrowseError('');
    setClasses([]);
    setFiltersMap({});
    setItems([]);
    setActiveTid('');
    setActiveFilters({});
    setPage(1);
    try {
      const res = await tvboxCall('home', { siteKey }, 35000);
      if (!mounted.current || epoch !== browseEpoch.current) return;
      const cls = Array.isArray(res?.class) ? res.class : [];
      const flt = res?.filters && typeof res.filters === 'object' ? res.filters : {};
      const list = Array.isArray(res?.list) ? res.list : [];
      setClasses(cls);
      setFiltersMap(flt);
      setItems(list);
      setPage(1);
      setPageCount(Number(res?.pagecount) || 1);
      if (list.length === 0 && cls.length > 0) {
        // Automatically load first category if home returned categories only
        const firstTid = String(cls[0].type_id || '');
        if (firstTid) {
          setActiveTid(firstTid);
          const catRes = await tvboxCall('category', { siteKey, tid: firstTid, page: '1', filters: {} }, 35000);
          if (!mounted.current || epoch !== browseEpoch.current) return;
          setItems(Array.isArray(catRes?.list) ? catRes.list : []);
          setPage(Number(catRes?.page) || 1);
          setPageCount(Number(catRes?.pagecount) || 1);
        }
      }
    } catch (err) {
      if (mounted.current && epoch === browseEpoch.current) {
        setBrowseError(err?.message || '加载站源首页失败');
        setItems([]);
      }
    } finally {
      if (mounted.current && epoch === browseEpoch.current) setBrowseBusy(false);
    }
  }, []);

  useEffect(() => {
    setOnlyHealthySites(Boolean(state?.siteHealthSummary?.probed && (state?.siteHealthSummary?.ok || 0) > 0));
  }, [state?.activeConfigId]);

  useEffect(() => {
    if (activeSite?.key && !searchMode) {
      loadSiteHome(activeSite.key);
    } else if (!activeSite) {
      setClasses([]);
      setItems([]);
    }
  }, [activeSite?.key, state?.activeConfigId, state?.activeRepoUrl, state?.allowJar]);

  const loadCategory = useCallback(async (tid, nextPage = 1, nextFilters = {}, append = false) => {
    if (!activeSite?.key) return;
    const epoch = ++browseEpoch.current;
    setBrowseBusy(true);
    setBrowseError('');
    setActiveTid(tid);
    setActiveFilters(nextFilters);
    try {
      const res = await tvboxCall('category', {
        siteKey: activeSite.key,
        tid,
        page: String(nextPage),
        filters: nextFilters,
      }, 35000);
      if (!mounted.current || epoch !== browseEpoch.current) return;
      const list = Array.isArray(res?.list) ? res.list : [];
      setItems(prev => (append ? [...prev, ...list] : list));
      setPage(nextPage);
      setPageCount(Math.max(nextPage, Number(res?.pagecount) || (list.length >= 10 ? nextPage + 1 : nextPage)));
    } catch (err) {
      if (mounted.current && epoch === browseEpoch.current) setBrowseError(err?.message || '分类加载失败');
    } finally {
      if (mounted.current && epoch === browseEpoch.current) setBrowseBusy(false);
    }
  }, [activeSite?.key]);

  const openVodDetail = useCallback(async (card) => {
    const sKey = card.siteKey || activeSite?.key;
    const vodId = String(card.vod_id || card.vodId || '');
    if (!sKey || !vodId) return;
    // Handle TVBox Action cards (e.g. cloud-drive QR login / settings items)
    if (card.vod_tag === 'action' || vodId.startsWith('action:')) {
      try {
        const res = await tvboxCall('siteAction', { siteKey: sKey, action: vodId });
        setActionModal({ siteKey: sKey, title: card.vod_name || '站点操作', ...res });
      } catch (err) {
        notify?.(err?.message || '站点交互失败');
      }
      return;
    }
    setDetail({
      siteKey: sKey,
      siteName: card.siteName || activeSite?.name || sKey,
      vod_id: vodId,
      vod_name: card.vod_name || card.vodName || '',
      vod_pic: card.vod_pic || card.vodPic || '',
      vod_pic_raw: card.vod_pic_raw || card.vodPicRaw || '',
      lines: [],
    });
    setDetailLineIdx(0);
    setDetailError('');
    setDetailBusy(true);
    try {
      const res = await tvboxCall('detail', { siteKey: sKey, vodId }, 35000);
      if (!mounted.current) return;
      setDetail(res);
      // Restore previously watched line if present in TVBox history
      const hist = (state?.history || []).find(h => h.siteKey === sKey && h.vodId === vodId);
      if (hist?.flag && Array.isArray(res?.lines)) {
        const idx = res.lines.findIndex(l => l.flag === hist.flag);
        if (idx >= 0) setDetailLineIdx(idx);
      }
    } catch (err) {
      if (mounted.current) {
        const msg = err?.message || '读取详情失败';
        setDetailError(msg);
        notify?.(msg);
      }
    } finally {
      if (mounted.current) setDetailBusy(false);
    }
  }, [activeSite, state?.history, notify]);

  const playEpisode = useCallback(async (vod, lineIndex, epIndex, resumeMs = 0) => {
    if (!vod || !Array.isArray(vod.lines) || !vod.lines[lineIndex]) {
      notify?.('当前影片暂无可播线路');
      return;
    }
    try {
      await tvboxCall('openPlayer', {
        siteKey: vod.siteKey,
        siteName: vod.siteName || vod.siteKey,
        vodId: vod.vod_id,
        vodName: vod.vod_name,
        vodPic: vod.vod_pic_raw || vod.vod_pic || '',
        typeName: vod.type_name || '',
        vodYear: vod.vod_year || '',
        vodArea: vod.vod_area || '',
        vodRemarks: vod.vod_remarks || '',
        vodDirector: vod.vod_director || '',
        vodActor: vod.vod_actor || '',
        vodContent: vod.vod_content || '',
        lines: vod.lines,
        lineIndex,
        epIndex,
        resumeMs,
        parseName: state?.activeParseName || '',
      });
    } catch (err) {
      notify?.(err?.message || '无法打开播放器');
    }
  }, [state?.activeParseName, notify]);

  const runSearch = useCallback(async (mode, explicitKeyword) => {
    const q = String(explicitKeyword !== undefined ? explicitKeyword : keyword).trim();
    if (!q) { notify?.('请输入搜索关键词'); return; }
    setKeyword(q);
    setSearchHistory(prev => {
      const next = [q, ...prev.filter(x => x !== q)].slice(0, 12);
      saveTvBoxSearchHistory(next);
      return next;
    });
    setDetail(null);
    setMergedGroupPicker(null);
    setPanel('');
    setSearchMode(mode);
    setSearchFilterSite('');
    setSearchBusy(true);
    setSearchResults([]);
    setSearchSiteStats([]);
    setSearchProgress({ done: 0, total: 0 });
    try {
      if (mode === 'all') {
        const sid = `s-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`;
        activeSearchIdRef.current = sid;
        await tvboxCall('searchAllStream', { searchId: sid, keyword: q }, 15000);
        return;
      } else {
        activeSearchIdRef.current = '';
        if (!activeSite?.key) { notify?.('请先选择站源'); setSearchBusy(false); return; }
        const res = await tvboxCall('search', { siteKey: activeSite.key, keyword: q, page: '1' }, 30000);
        if (!mounted.current) return;
        setSearchResults(Array.isArray(res?.list) ? res.list : []);
        setSearchBusy(false);
      }
    } catch (err) {
      activeSearchIdRef.current = '';
      if (mounted.current) {
        setSearchBusy(false);
        notify?.(err?.message || '搜索失败');
      }
    }
  }, [keyword, activeSite?.key, notify]);

  const stopStreamingSearch = useCallback(() => {
    activeSearchIdRef.current = '';
    setSearchBusy(false);
    tvboxCall('cancelSearchAll').catch(() => {});
  }, []);

  // Back button hierarchical unwinding for Android & TV remote
  useEffect(() => {
    const onBack = (event) => {
      if (jarConfirmOpen) { setJarConfirmOpen(false); event.preventDefault(); return; }
      if (mergedGroupPicker) { setMergedGroupPicker(null); event.preventDefault(); return; }
      if (actionModal) { setActionModal(null); event.preventDefault(); return; }
      if (panel) { setPanel(''); event.preventDefault(); return; }
      if (detail) { setDetail(null); event.preventDefault(); return; }
      if (searchMode) { stopStreamingSearch(); setSearchMode(''); event.preventDefault(); return; }
    };
    window.addEventListener('tvboxback', onBack);
    return () => window.removeEventListener('tvboxback', onBack);
  }, [jarConfirmOpen, mergedGroupPicker, actionModal, panel, detail, searchMode, stopStreamingSearch]);

  // Config actions
  const submitUrl = async (e) => {
    e?.preventDefault();
    if (!urlInput.trim()) { notify?.('请输入单仓或多仓接口 URL'); return; }
    setConfigBusy(true);
    try {
      const next = await tvboxCall('addConfigUrl', { name: urlName.trim(), url: urlInput.trim() }, 45000);
      if (!mounted.current) return;
      setState(next);
      setUrlName('');
      setUrlInput('');
      setPanel('');
      notify?.('TVBox 配置已加载');
    } catch (err) {
      if (mounted.current) notify?.(err?.message || '配置加载失败');
    } finally {
      if (mounted.current) setConfigBusy(false);
    }
  };

  const submitJson = async (e) => {
    e?.preventDefault();
    if (!jsonInput.trim()) { notify?.('请粘贴 TVBox JSON 配置内容'); return; }
    setConfigBusy(true);
    try {
      const next = await tvboxCall('addConfigText', { name: jsonName.trim(), content: jsonInput }, 30000);
      if (!mounted.current) return;
      setState(next);
      setJsonName('');
      setJsonInput('');
      setPanel('');
      notify?.('自定义配置已保存并启用');
    } catch (err) {
      if (mounted.current) notify?.(err?.message || '配置解析失败');
    } finally {
      if (mounted.current) setConfigBusy(false);
    }
  };

  const pickFile = async () => {
    setConfigBusy(true);
    try {
      const res = await tvboxCall('pickConfigFile', { name: '' }, 120000);
      if (!mounted.current || res?.cancelled) return;
      setState(res);
      setPanel('');
      notify?.('本地配置文件已导入');
    } catch (err) {
      if (mounted.current) notify?.(err?.message || '导入失败');
    } finally {
      if (mounted.current) setConfigBusy(false);
    }
  };

  const importPreset = async (preset) => {
    if (!preset?.id || configBusy) return;
    setConfigBusy(true);
    setImportingPresetId(preset.id);
    try {
      const next = await tvboxCall('addPreset', { presetId: preset.id }, 55000);
      if (!mounted.current) return;
      setState(next);
      setPanel('');
      setDetail(null);
      setSearchMode('');
      if (preset.needsJar && !next?.allowJar) {
        notify?.(`已导入「${preset.name}」，该源需开启远程 Jar 爬虫`);
      } else {
        notify?.(`已导入并启用「${preset.name}」`);
      }
    } catch (err) {
      if (mounted.current) notify?.(err?.message || `导入「${preset.name}」失败，请尝试其他热门源`);
    } finally {
      if (mounted.current) {
        setConfigBusy(false);
        setImportingPresetId('');
      }
    }
  };

  const openQuickPanLogin = async (providerKey) => {
    try {
      await tvboxCall('openPanLogin', { provider: providerKey });
    } catch (err) {
      notify?.(err?.message || '无法打开网盘快捷登录页');
    }
  };

  const runProbeSites = async (closeSitesAfter = false) => {
    if (probeBusy) return;
    setProbeBusy(true);
    try {
      const res = await tvboxCall('probeSites', {}, 90000);
      if (!mounted.current) return;
      if (res?.state) setState(res.state);
      const ok = Number(res?.okCount) || 0;
      const dead = Number(res?.deadCount) || 0;
      const needJar = Number(res?.needJarCount) || 0;
      if (ok > 0) setOnlyHealthySites(true);
      if (closeSitesAfter && ok > 0) setPanel('');
      notify?.(ok > 0
        ? `测速完成：可用 ${ok} 个（已按速度排序），失效 ${dead} 个${needJar > 0 ? `，需开Jar ${needJar} 个` : ''}`
        : `未检测到可用站源（失效 ${dead} 个${needJar > 0 ? `，需开Jar ${needJar} 个` : ''}），建议切换「精选直连仓」或开启远程 Jar`);
    } catch (err) {
      if (mounted.current) notify?.(err?.message || '站源测速失败');
    } finally {
      if (mounted.current) setProbeBusy(false);
    }
  };

  const runSearchRef = useRef(runSearch);
  runSearchRef.current = runSearch;

  useEffect(() => {
    const consumePending = () => {
      const pending = window.__pendingTvBoxSearch;
      if (pending && pending.keyword && Date.now() - (pending.ts || 0) < 30000) {
        delete window.__pendingTvBoxSearch;
        runSearchRef.current('all', String(pending.keyword));
      }
    };
    consumePending();
    const onPush = (ev) => {
      const kw = ev?.detail?.keyword;
      if (kw) {
        delete window.__pendingTvBoxSearch;
        runSearchRef.current('all', String(kw));
      }
    };
    window.addEventListener('tvboxpushsearch', onPush);
    return () => window.removeEventListener('tvboxpushsearch', onPush);
  }, []);

  useEffect(() => {
    if (wdAutoCheckedRef.current || !state?.webdav?.autoSync || !state?.webdav?.url) return;
    wdAutoCheckedRef.current = true;
    tvboxCall('webDavCheckUpdate', {}, 15000)
      .then(info => {
        if (mounted.current && info?.hasNewerRemote) setWdRemoteUpdate(info);
      })
      .catch(() => {});
  }, [state?.webdav?.autoSync, state?.webdav?.url]);

  const saveWebDav = async (clearPassword = false, overrideAutoSync = undefined, overrideMountMedia = undefined) => {
    if (wdBusy) return;
    setWdBusy(true);
    const nextAuto = overrideAutoSync === undefined ? wdAutoSync : !!overrideAutoSync;
    const nextMount = overrideMountMedia === undefined ? wdMountMedia : !!overrideMountMedia;
    try {
      const next = await tvboxCall('saveWebDavConfig', {
        url: wdUrl.trim(),
        mediaUrl: wdMediaUrl.trim(),
        mountMedia: nextMount,
        username: wdUser.trim(),
        password: clearPassword ? '' : wdPass,
        clearPassword: !!clearPassword,
        autoSync: nextAuto,
      }, 15000);
      if (mounted.current) {
        setState(next);
        setWdAutoSync(!!next?.webdav?.autoSync);
        setWdMountMedia(next?.webdav?.mountMedia !== false);
        setWdPass('');
        notify?.(
          clearPassword ? '已清除 WebDAV 密码'
          : overrideAutoSync !== undefined ? (nextAuto ? '已开启自动双向增量同步（启动与退播自动合并回传）' : '已关闭自动双向同步')
          : overrideMountMedia !== undefined ? (nextMount ? '已挂载 WebDAV / Alist 云盘到 TVBox 站源列表' : '已关闭 WebDAV 云盘影视挂载')
          : 'WebDAV 配置已加密保存'
        );
      }
    } catch (err) {
      notify?.(err?.message || 'WebDAV 配置保存失败');
    } finally {
      if (mounted.current) setWdBusy(false);
    }
  };

  const testWebDav = async () => {
    if (wdBusy) return;
    setWdBusy(true);
    try {
      const res = await tvboxCall('testWebDav', {
        url: wdUrl.trim(),
        username: wdUser.trim(),
        password: wdPass,
      }, 20000);
      if (mounted.current) notify?.(res?.message || 'WebDAV 连接正常');
    } catch (err) {
      notify?.(err?.message || 'WebDAV 连接测试失败');
    } finally {
      if (mounted.current) setWdBusy(false);
    }
  };

  const uploadWebDav = async () => {
    if (wdBusy) return;
    setWdBusy(true);
    try {
      if (wdUrl.trim() !== (state?.webdav?.url || '') || wdUser.trim() !== (state?.webdav?.username || '') || wdPass) {
        await tvboxCall('saveWebDavConfig', { url: wdUrl.trim(), username: wdUser.trim(), password: wdPass, clearPassword: false }, 15000);
      }
      const res = await tvboxCall('webDavUpload', {}, 35000);
      if (mounted.current) {
        if (res?.state) setState(res.state);
        setWdPass('');
        notify?.(`云端备份上传成功（${Math.max(1, Math.round((res?.bytes || 0) / 1024))} KB）`);
      }
    } catch (err) {
      notify?.(err?.message || 'WebDAV 上传备份失败');
    } finally {
      if (mounted.current) setWdBusy(false);
    }
  };

  const mergeSyncWebDav = async () => {
    if (wdBusy) return;
    setWdBusy(true);
    try {
      if (wdUrl.trim() !== (state?.webdav?.url || '') || wdUser.trim() !== (state?.webdav?.username || '') || wdPass) {
        await tvboxCall('saveWebDavConfig', { url: wdUrl.trim(), username: wdUser.trim(), password: wdPass, clearPassword: false }, 15000);
      }
      const res = await tvboxCall('webDavMergeSync', {}, 45000);
      if (mounted.current) {
        if (res?.state) setState(res.state);
        setWdRemoteUpdate(null);
        setWdPass('');
        notify?.(res?.message || 'WebDAV 双向合并同步完成');
      }
    } catch (err) {
      notify?.(err?.message || 'WebDAV 双向同步失败');
    } finally {
      if (mounted.current) setWdBusy(false);
    }
  };

  const restoreWebDav = async () => {
    if (wdBusy) return;
    setWdBusy(true);
    try {
      if (wdUrl.trim() !== (state?.webdav?.url || '') || wdUser.trim() !== (state?.webdav?.username || '') || wdPass) {
        await tvboxCall('saveWebDavConfig', { url: wdUrl.trim(), username: wdUser.trim(), password: wdPass, clearPassword: false }, 15000);
      }
      const res = await tvboxCall('webDavRestore', {}, 45000);
      if (mounted.current) {
        if (res?.state) setState(res.state);
        setWdRemoteUpdate(null);
        setWdPass('');
        notify?.(res?.summary ? `WebDAV 还原完成：${res.summary}` : '已从 WebDAV 还原配置');
      }
    } catch (err) {
      notify?.(err?.message || 'WebDAV 还原备份失败');
    } finally {
      if (mounted.current) setWdBusy(false);
    }
  };

  const startLanPush = async () => {
    try {
      const st = await tvboxCall('startLanPush');
      if (mounted.current) setLanStatus(st);
    } catch (err) {
      notify?.(err?.message || '局域网推送服务启动失败');
    }
  };

  const stopLanPush = async () => {
    try {
      const st = await tvboxCall('stopLanPush');
      if (mounted.current) setLanStatus(st);
    } catch {}
  };

  const syncLives = async () => {
    setConfigBusy(true);
    try {
      const res = await tvboxCall('syncLivesToIptv', {}, 45000);
      notify?.(res?.message || '已同步直播源到「直播」页');
    } catch (err) {
      notify?.(err?.message || '直播同步失败');
    } finally {
      if (mounted.current) setConfigBusy(false);
    }
  };

  const savePan = async (providerKey) => {
    const val = (panDraft[providerKey] ?? '').trim();
    setConfigBusy(true);
    try {
      const next = await tvboxCall('savePanCredentials', { [providerKey]: val });
      if (mounted.current) {
        setState(next);
        setPanDraft(prev => ({ ...prev, [providerKey]: '' }));
        setPanManualKey('');
        notify?.(val ? '凭证已保存' : '已清除凭证');
      }
    } catch (err) {
      notify?.(err?.message || '保存失败');
    } finally {
      if (mounted.current) setConfigBusy(false);
    }
  };

  const toggleJarPermission = async (nextAllow) => {
    if (nextAllow) {
      setJarConfirmOpen(true);
      return;
    }
    try {
      const next = await tvboxCall('setAllowJar', { allow: false });
      if (mounted.current) setState(next);
    } catch (err) {
      notify?.(err?.message || '设置失败');
    }
  };

  const confirmEnableJar = async () => {
    setJarConfirmOpen(false);
    try {
      const next = await tvboxCall('setAllowJar', { allow: true });
      if (mounted.current) setState(next);
    } catch (err) {
      notify?.(err?.message || '开启失败');
    }
  };

  const toggleFav = async (vod) => {
    try {
      const next = await tvboxCall('toggleFavorite', {
        siteKey: vod.siteKey,
        siteName: vod.siteName || vod.siteKey,
        vodId: vod.vod_id,
        vodName: vod.vod_name,
        vodPic: vod.vod_pic_raw || vod.vod_pic || '',
        vodRemarks: vod.vod_remarks || '',
      });
      if (mounted.current) setState(next);
    } catch (err) {
      notify?.(err?.message || '收藏更新失败');
    }
  };

  const isFavorited = useMemo(() => {
    if (!detail) return false;
    const id = `${detail.siteKey}::${detail.vod_id}`;
    return (state?.favorites || []).some(f => f.id === id);
  }, [detail, state?.favorites]);

  const detailHistory = useMemo(() => {
    if (!detail) return null;
    const id = `${detail.siteKey}::${detail.vod_id}`;
    return (state?.history || []).find(h => h.id === id) || null;
  }, [detail, state?.history]);

  const detailHistoryLineIdx = useMemo(() => {
    if (!detail || !detailHistory || !Array.isArray(detail.lines) || detail.lines.length === 0) return -1;
    if (detailHistory.flag) {
      const idx = detail.lines.findIndex(l => l.flag === detailHistory.flag);
      if (idx >= 0) return idx;
    }
    return detailLineIdx;
  }, [detail, detailHistory, detailLineIdx]);

  const currentFilters = useMemo(() => {
    if (!activeTid || !filtersMap) return [];
    const list = filtersMap[activeTid];
    return Array.isArray(list) ? list : [];
  }, [activeTid, filtersMap]);

  const visibleSearchResults = useMemo(() => {
    if (!searchFilterSite) return searchResults;
    return searchResults.filter(r => r.siteKey === searchFilterSite);
  }, [searchResults, searchFilterSite]);

  const mergedSearchGroups = useMemo(() => {
    if (searchMode !== 'all' || searchFilterSite || !mergeSearchTitles) return null;
    const map = new Map();
    for (const item of visibleSearchResults) {
      const key = normalizeMergeTitle(item.vod_name) || `${item.siteKey}:${item.vod_id}`;
      let group = map.get(key);
      if (!group) {
        group = { key, primary: item, candidates: [item] };
        map.set(key, group);
      } else {
        if (!group.primary.vod_pic && item.vod_pic) group.primary = item;
        group.candidates.push(item);
      }
    }
    return [...map.values()].sort((a, b) => b.candidates.length - a.candidates.length);
  }, [searchMode, searchFilterSite, mergeSearchTitles, visibleSearchResults]);

  const importedPresetUrls = useMemo(() => {
    const set = new Set();
    for (const c of (state?.configs || [])) {
      if (c?.url) set.add(c.url);
      if (c?.presetId) set.add(`preset:${c.presetId}`);
    }
    return set;
  }, [state?.configs]);

  if (busy && !state) {
    return <div className="tvbox-page"><div className="state-panel"><p>正在加载 TVBox 订阅中心…</p></div></div>;
  }

  if (error && !state) {
    return (
      <div className="tvbox-page">
        <div className="state-panel error-state">
          <h2>TVBox 暂不可用</h2>
          <p>{error}</p>
          <button type="button" className="button" onClick={refreshState}>重试</button>
        </div>
      </div>
    );
  }

  const hasConfigs = (state?.configs || []).length > 0;
  const activeConfig = (state?.configs || []).find(c => c.id === state?.activeConfigId) || null;
  const sites = state?.sites || [];
  const lives = state?.lives || [];
  const parses = state?.parses || [];
  const presets = state?.presets || [];

  const renderPresetsGrid = () => (
    presets.length > 0 && (
      <div className="tvbox-presets-block">
        <div className="tvbox-header">
          <h3>热门 TVBox 源</h3>
        </div>
        <div className="tvbox-preset-grid">
          {presets.map(p => {
            const added = p.builtin ? importedPresetUrls.has(`preset:${p.id}`) : importedPresetUrls.has(p.url);
            const loadingThis = importingPresetId === p.id;
            return (
              <div key={p.id} className={`tvbox-preset-card${added ? ' added' : ''}`}>
                <div className="tvbox-preset-top">
                  <strong>{p.name}</strong>
                  <span className={`tvbox-preset-tag${p.needsJar ? ' jar' : ''}`}>{p.tag}</span>
                </div>
                <p className="tvbox-preset-desc">{p.desc}</p>
                <div className="tvbox-preset-foot">
                  <button
                    type="button"
                    className={`button${!added && p.builtin ? ' primary' : ''}`}
                    disabled={configBusy}
                    onClick={() => importPreset(p)}
                  >
                    {loadingThis ? '获取中…' : added ? '已导入 · 刷新' : '一键导入'}
                  </button>
                </div>
              </div>
            );
          })}
        </div>
      </div>
    )
  );

  return (
    <div className="tvbox-page">
      {/* Header */}
      <header className="tvbox-header tvbox-topbar">
        <div className="tvbox-header-title">
          <h1>TVBox</h1>
          {activeConfig && (
            <span className="tvbox-chip tvbox-config-pill">
              {activeConfig.name}{state.activeRepoName ? ` · ${state.activeRepoName}` : ''}
            </span>
          )}
        </div>
        <div className="tvbox-header-actions">
          {hasConfigs && (
            <button type="button" className="button tvbox-bar-btn" onClick={() => setPanel(p => p === 'sites' ? '' : 'sites')}>
              <Film size={15} /><span className="tvbox-btn-label">{activeSite ? activeSite.name : '站源'}</span>
              <span className="tvbox-btn-count">({sites.length})</span>
            </button>
          )}
          <button type="button" className="button tvbox-bar-btn" onClick={() => setPanel(p => p === 'favorites' ? '' : 'favorites')}>
            <Heart size={15} /><span>收藏</span>
            {(state?.favorites || []).length > 0 && <span className="tvbox-btn-count">({state.favorites.length})</span>}
          </button>
          <button type="button" className="button tvbox-bar-btn" onClick={() => { setPanel(p => p === 'config' ? '' : 'config'); setConfigTab('repos'); }}>
            <Settings size={15} /><span>配置与网盘</span>
          </button>
        </div>
      </header>

      {/* Non-intrusive WebDAV newer remote backup banner */}
      {wdRemoteUpdate?.hasNewerRemote && (
        <section className="tvbox-section-box" role="status" style={{ padding: '10px 14px' }}>
          <div className="tvbox-header">
            <span>
              云端 WebDAV 有更新的备份
              {wdRemoteUpdate.remoteModifiedMs > 0 ? `（${new Date(wdRemoteUpdate.remoteModifiedMs).toLocaleString('zh-CN', { hour12: false })}）` : ''}
            </span>
            <div className="tvbox-header-actions">
              <button type="button" className="button primary" disabled={wdBusy} onClick={restoreWebDav}>
                {wdBusy ? '还原中…' : '拉取还原'}
              </button>
              <button type="button" className="button" onClick={() => setWdRemoteUpdate(null)}>忽略</button>
            </div>
          </div>
        </section>
      )}

      {/* Jar security confirmation dialog */}
      {jarConfirmOpen && (
        <section className="tvbox-section-box" role="dialog" aria-label="开启远程 Jar 安全确认">
          <h2>开启远程 Jar 爬虫？</h2>
          <p className="tvbox-subtle">远程 Jar 含第三方动态代码，仅建议用于信任的订阅接口。数据与红果账号隔离。</p>
          <div className="tvbox-header-actions">
            <button type="button" className="button primary" onClick={confirmEnableJar}>确认开启</button>
            <button type="button" className="button" onClick={() => setJarConfirmOpen(false)}>取消</button>
          </div>
        </section>
      )}

      {/* Action modal (cloud-drive QR login / site config prompt) */}
      {actionModal && (
        <section className="tvbox-section-box" role="dialog" aria-label="站点交互">
          <div className="tvbox-header">
            <h2>{actionModal.title}</h2>
            <button type="button" className="button" onClick={() => setActionModal(null)}>关闭</button>
          </div>
          {actionModal.action?.msg && <p>{actionModal.action.msg}</p>}
          {(actionModal.qrDataUrl || actionModal.imageUrl) && (
            <div className="tvbox-qr-box">
              <img src={actionModal.qrDataUrl || actionModal.imageUrl} alt="二维码" />
              <div>
                <strong>使用对应网盘 App 扫码</strong>
                <p>完成后返回刷新即可生效。</p>
              </div>
            </div>
          )}
          {!actionModal.action && actionModal.raw && <p>{actionModal.raw}</p>}
        </section>
      )}

      {/* Config / Multi-Repo / LAN Push / Pan / Security Panel */}
      {panel === 'config' && (
        <section className="tvbox-section-box">
          <div className="tvbox-header">
            <h2>TVBox 配置与网盘中心</h2>
            <button type="button" className="button" onClick={() => setPanel('')}>完成</button>
          </div>
          <div className="tvbox-chips">
            <button type="button" className={`tvbox-chip${configTab === 'repos' ? ' active' : ''}`} onClick={() => setConfigTab('repos')}>接口与多仓</button>
            <button type="button" className={`tvbox-chip${configTab === 'lan' ? ' active' : ''}`} onClick={() => { setConfigTab('lan'); startLanPush(); }}>扫码伴侣与备份</button>
            <button type="button" className={`tvbox-chip${configTab === 'pan' ? ' active' : ''}`} onClick={() => setConfigTab('pan')}>网盘 4K 凭证</button>
            <button type="button" className={`tvbox-chip${configTab === 'security' ? ' active' : ''}`} onClick={() => setConfigTab('security')}>安全与解析</button>
          </div>

          {configTab === 'repos' && (
            <>
              {renderPresetsGrid()}

              {(state?.repos || []).length > 0 && (
                <div>
                  <h3>当前多仓子线路</h3>
                  <div className="tvbox-chips">
                    {state.repos.map((r, i) => (
                      <button key={r.url + i} type="button"
                        className={`tvbox-chip${state.activeRepoUrl === r.url ? ' active' : ''}`}
                        disabled={configBusy}
                        onClick={async () => {
                          setConfigBusy(true);
                          try {
                            const next = await tvboxCall('switchRepo', { configId: state.activeConfigId, repoUrl: r.url }, 45000);
                            if (mounted.current) setState(next);
                          } catch (err) { notify?.(err?.message || '切换子仓失败'); }
                          finally { if (mounted.current) setConfigBusy(false); }
                        }}>{r.name}</button>
                    ))}
                  </div>
                </div>
              )}

              {(state?.configs || []).length > 0 && (
                <div className="tvbox-list-stack">
                  <h3>已保存配置</h3>
                  {state.configs.map(cfg => (
                    <div key={cfg.id} className={`tvbox-config-row${cfg.id === state.activeConfigId ? ' active' : ''}`}>
                      <div className="tvbox-config-info">
                        <strong>{cfg.name}{cfg.isMulti ? ' · 多仓' : ''}</strong>
                        <span>{cfg.siteCount || 0} 站 · {cfg.liveCount || 0} 直播</span>
                      </div>
                      <div className="tvbox-header-actions">
                        {cfg.id !== state.activeConfigId && (
                          <button type="button" className="button" onClick={async () => {
                            try { setState(await tvboxCall('selectConfig', { configId: cfg.id })); } catch (err) { notify?.(err?.message); }
                          }}>启用</button>
                        )}
                        {cfg.url && (
                          <button type="button" className="button" disabled={configBusy} onClick={async () => {
                            setConfigBusy(true);
                            try { setState(await tvboxCall('refreshConfig', { configId: cfg.id }, 45000)); }
                            catch (err) { notify?.(err?.message || '刷新失败'); }
                            finally { if (mounted.current) setConfigBusy(false); }
                          }}>刷新</button>
                        )}
                        <button type="button" className="button" onClick={async () => {
                          try { setState(await tvboxCall('removeConfig', { configId: cfg.id })); } catch (err) { notify?.(err?.message); }
                        }}>删除</button>
                      </div>
                    </div>
                  ))}
                </div>
              )}

              <div className="tvbox-header-actions">
                {isTv && (
                  <button type="button" className="button primary" onClick={() => { setConfigTab('lan'); startLanPush(); }}>
                    手机扫码推源
                  </button>
                )}
                <button type="button" className="button" onClick={() => setShowManualUrl(v => !v)}>
                  {showManualUrl ? '收起手动输入' : '手动输入地址 / JSON'}
                </button>
                <button type="button" className="button" disabled={configBusy} onClick={pickFile}>本地 JSON</button>
                {lives.length > 0 && (
                  <button type="button" className="button" disabled={configBusy} onClick={syncLives}>
                    <Tv size={15} />同步 {lives.length} 个直播源
                  </button>
                )}
              </div>

              {showManualUrl && (
                <div className="tvbox-collapse">
                  <form className="tvbox-form" onSubmit={submitUrl}>
                    <label>
                      接口地址
                      <input value={urlInput} onChange={e => setUrlInput(e.target.value)} placeholder={isTv ? '按确认键输入 https://...' : 'https://...'} />
                    </label>
                    <label>
                      名称（选填）
                      <input value={urlName} onChange={e => setUrlName(e.target.value)} placeholder="留空自动命名" />
                    </label>
                    <div className="tvbox-header-actions">
                      <button type="submit" className="button primary" disabled={configBusy}>{configBusy ? '加载中…' : '添加并加载'}</button>
                      <button type="button" className="button" onClick={() => setShowJsonPaste(v => !v)}>
                        {showJsonPaste ? '收起 JSON' : '粘贴 JSON'}
                      </button>
                    </div>
                  </form>
                  {showJsonPaste && (
                    <form className="tvbox-form" onSubmit={submitJson} style={{ marginTop: 10 }}>
                      <input value={jsonName} onChange={e => setJsonName(e.target.value)} placeholder="名称（选填）" />
                      <textarea value={jsonInput} onChange={e => setJsonInput(e.target.value)} placeholder='{"sites":[...]}' />
                      <button type="submit" className="button" disabled={configBusy}>解析并保存</button>
                    </form>
                  )}
                </div>
              )}
            </>
          )}

          {configTab === 'lan' && (
            <div className="tvbox-list-stack">
              <p className="tvbox-subtle">同一 Wi-Fi 下手机/电脑扫码或打开链接，可推送搜索词（免电视遥控器输入）、TVBox 仓、IPTV 直播源、网盘凭证，或一键备份／还原整机配置。</p>
              {lanStatus.running ? (
                <div className="tvbox-qr-box">
                  {lanStatus.qrDataUrl && <img src={lanStatus.qrDataUrl} alt="扫码推送配置" />}
                  <div style={{ flex: 1, minWidth: 200 }}>
                    <strong>推送服务已就绪</strong>
                    <p style={{ wordBreak: 'break-all' }}>{lanStatus.url}</p>
                    <button type="button" className="button" onClick={stopLanPush}>停止服务</button>
                  </div>
                </div>
              ) : (
                <button type="button" className="button primary" onClick={startLanPush}>启动扫码推送</button>
              )}

              <div className="tvbox-config-row" style={{ flexDirection: 'column', alignItems: 'stretch', gap: 10, marginTop: 10 }}>
                <div className="tvbox-config-info">
                  <strong>WebDAV 跨端云备份同步与 Alist / NAS 影视直连（坚果云 / Alist / Nextcloud）</strong>
                  <span>
                    密码经系统 Keystore 加密存储；不仅支持跨端自动双向同步，还可作为内置「📂 WebDAV / Alist 云盘」站源直接浏览 4K 视频与同目录外挂字幕。
                    {state?.webdav?.lastSyncAt > 0 && ` 上次：${state.webdav.lastAction || '已同步'} · ${new Date(state.webdav.lastSyncAt).toLocaleString('zh-CN', { hour12: false })}`}
                  </span>
                </div>
                <div className="tvbox-form">
                  <input
                    type="url"
                    value={wdUrl}
                    onChange={e => setWdUrl(e.target.value)}
                    placeholder="HTTPS 备份目录地址，例如 https://dav.jianguoyun.com/dav/hongguo/"
                    disabled={wdBusy}
                  />
                  <input
                    type="url"
                    value={wdMediaUrl}
                    onChange={e => setWdMediaUrl(e.target.value)}
                    placeholder="影视直连目录（可选，留空复用上方目录；支持局域网 http://192.168.x.x:5244/dav/）"
                    disabled={wdBusy}
                  />
                  <input
                    type="text"
                    value={wdUser}
                    onChange={e => setWdUser(e.target.value)}
                    placeholder="用户名 / 邮箱（可选）"
                    disabled={wdBusy}
                  />
                  <input
                    type="password"
                    value={wdPass}
                    onChange={e => setWdPass(e.target.value)}
                    placeholder={state?.webdav?.hasPassword ? '已保存应用密码（留空保持不变）' : '应用密码 / Token'}
                    disabled={wdBusy}
                  />
                  <div className="tvbox-header-actions" style={{ flexWrap: 'wrap' }}>
                    <button type="button" className="button" disabled={wdBusy} onClick={() => saveWebDav(false)}>保存配置</button>
                    <button type="button" className="button" disabled={wdBusy || !wdUrl.trim()} onClick={testWebDav}>测试连接</button>
                    <button type="button" className="button primary" disabled={wdBusy || !wdUrl.trim()} onClick={mergeSyncWebDav}>
                      {wdBusy ? '同步中…' : '双向合并同步'}
                    </button>
                    <button type="button" className="button" disabled={wdBusy || !wdUrl.trim()} onClick={uploadWebDav}>上传备份</button>
                    <button type="button" className="button" disabled={wdBusy || !wdUrl.trim()} onClick={restoreWebDav}>从云端还原</button>
                    <button
                      type="button"
                      className={`button${wdAutoSync ? ' primary' : ''}`}
                      disabled={wdBusy || !wdUrl.trim()}
                      onClick={() => saveWebDav(false, !wdAutoSync)}
                    >
                      {wdAutoSync ? '自动双向同步：开' : '自动双向同步：关'}
                    </button>
                    <button
                      type="button"
                      className={`button${wdMountMedia ? ' primary' : ''}`}
                      disabled={wdBusy || (!wdUrl.trim() && !wdMediaUrl.trim())}
                      onClick={() => saveWebDav(false, undefined, !wdMountMedia)}
                    >
                      {wdMountMedia ? '云盘影视挂载：开' : '云盘影视挂载：关'}
                    </button>
                    {state?.webdav?.mounted && (
                      <button
                        type="button"
                        className="button primary"
                        disabled={wdBusy}
                        onClick={async () => {
                          setPanel('');
                          setSearchMode('');
                          setDetail(null);
                          try { setState(await tvboxCall('selectSite', { siteKey: state?.webdav?.siteKey || '__webdav__' })); } catch {}
                        }}
                      >
                        📂 浏览云盘影视
                      </button>
                    )}
                    {state?.webdav?.hasPassword && (
                      <button type="button" className="button" disabled={wdBusy} onClick={() => saveWebDav(true)}>清除密码</button>
                    )}
                  </div>
                </div>
              </div>
            </div>
          )}

          {configTab === 'pan' && (
            <div className="tvbox-list-stack">
              <div className="tvbox-header">
                <span className="tvbox-subtle">
                  {isTv ? '手机扫码认证或扫码推送长凭证，自动同步给各站源。' : '点「快捷登录获取」支持官方扫码、单手机存码打开 App 自动获取，或切网页登录。'}
                </span>
                {isTv && (
                  <button type="button" className="button primary" onClick={() => { setConfigTab('lan'); startLanPush(); }}>
                    手机扫码推送
                  </button>
                )}
              </div>
              {PAN_PROVIDERS.map(p => {
                const info = state?.pan?.[p.key];
                const manualOpen = panManualKey === p.key;
                return (
                  <div key={p.key} className="tvbox-config-row">
                    <div className="tvbox-config-info">
                      <strong>{p.label} · {info?.configured ? '已配置' : '未配置'}</strong>
                      <span>{info?.preview ? info.preview : p.quickHint}</span>
                    </div>
                    <div className="tvbox-header-actions">
                      {p.quickLogin && (
                        <button
                          type="button"
                          className="button primary"
                          disabled={configBusy}
                          onClick={() => openQuickPanLogin(p.key)}
                        >
                          {info?.configured ? '重新快捷登录' : '快捷登录获取'}
                        </button>
                      )}
                      <button
                        type="button"
                        className="button"
                        onClick={() => setPanManualKey(manualOpen ? '' : p.key)}
                      >
                        {manualOpen ? '收起' : '手动粘贴'}
                      </button>
                      {info?.configured && !manualOpen && (
                        <button type="button" className="button" disabled={configBusy} onClick={() => savePan(p.key)}>
                          清除
                        </button>
                      )}
                    </div>
                    {manualOpen && (
                      <div className="tvbox-pan-manual">
                        <input
                          value={panDraft[p.key] ?? ''}
                          onChange={e => setPanDraft(prev => ({ ...prev, [p.key]: e.target.value }))}
                          placeholder={p.placeholder}
                        />
                        <button
                          type="button"
                          className="button primary"
                          disabled={configBusy || !(panDraft[p.key] ?? '').trim()}
                          onClick={() => savePan(p.key)}
                        >
                          保存
                        </button>
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
          )}

          {configTab === 'security' && (
            <div className="tvbox-list-stack">
              <div className="playback-setting">
                <div>
                  <strong>允许远程 Jar 爬虫</strong>
                  <p>网盘 4K 等主流公开仓需开启。</p>
                </div>
                <button
                  type="button"
                  className="setting-switch"
                  role="switch"
                  aria-checked={!!state?.allowJar}
                  onClick={() => toggleJarPermission(!state?.allowJar)}
                >{state?.allowJar ? '开启' : '关闭'}</button>
              </div>

              {parses.length > 0 && (
                <label className="tvbox-field">
                  默认解析接口
                  <TvSelect
                    isTv={isTv}
                    ariaLabel="默认解析接口"
                    title="选择默认解析接口"
                    value={state?.activeParseName || ''}
                    onChange={async val => {
                      try { setState(await tvboxCall('selectParse', { parseName: val })); } catch {}
                    }}
                    options={[
                      { value: '', label: '自动匹配', pinned: parses.length > 6 },
                      ...parses.map(p => ({
                        value: p.name,
                        label: p.name,
                        note: p.type === 1 ? 'JSON' : '嗅探',
                        optionLabel: `${p.name} (${p.type === 1 ? 'JSON' : '嗅探'})`,
                        triggerLabel: `${p.name} (${p.type === 1 ? 'JSON' : '嗅探'})`,
                      })),
                    ]}
                  />
                </label>
              )}

              <div className="tvbox-header-actions">
                <button type="button" className="button" onClick={async () => {
                  try {
                    const res = await tvboxCall('clearCaches');
                    notify?.(`已清理 ${Math.round((res?.clearedBytes || 0) / 1024)} KB 缓存`);
                  } catch (err) { notify?.(err?.message); }
                }}>清理 Jar / JS 缓存</button>
                {(state?.configs || []).length > 0 && (
                  <button type="button" className="button" disabled={configBusy} onClick={async () => {
                    setConfigBusy(true);
                    try {
                      const next = await tvboxCall('resetConfigs');
                      if (mounted.current) { setState(next); setPanel(''); }
                      notify?.('已清空全部 TVBox 接口与缓存');
                    } catch (err) {
                      notify?.(err?.message || '重置失败');
                    } finally {
                      if (mounted.current) setConfigBusy(false);
                    }
                  }}>清空全部接口与缓存</button>
                )}
                <button type="button" className="button" onClick={() => setShowAdvancedSec(v => !v)}>
                  {showAdvancedSec ? '收起高级设置' : '高级设置'}
                </button>
              </div>

              {showAdvancedSec && (
                <div className="tvbox-collapse">
                  <label className="tvbox-field">
                    自定义弹幕接口（可选，支持 &#123;title&#125; / &#123;ep&#125; 占位符）
                    <input
                      value={danmakuApiInput}
                      onChange={e => setDanmakuApiInput(e.target.value)}
                      placeholder="例如 https://.../api/danmaku?title={title}&ep={ep}"
                    />
                  </label>
                  <div className="tvbox-header-actions" style={{ marginTop: 8, marginBottom: 12 }}>
                    <button type="button" className="button primary" onClick={async () => {
                      try { setState(await tvboxCall('setDanmakuApi', { url: danmakuApiInput })); notify?.('弹幕接口已保存'); } catch (err) { notify?.(err?.message); }
                    }}>保存弹幕接口</button>
                    {!!danmakuApiInput && (
                      <button type="button" className="button" onClick={async () => {
                        setDanmakuApiInput('');
                        try { setState(await tvboxCall('setDanmakuApi', { url: '' })); notify?.('已清除自定义弹幕接口'); } catch (err) { notify?.(err?.message); }
                      }}>清空</button>
                    )}
                  </div>
                  <label className="tvbox-field">
                    配置 User-Agent
                    <input value={uaInput} onChange={e => setUaInput(e.target.value)} />
                  </label>
                  <button type="button" className="button" style={{ marginTop: 8 }} onClick={async () => {
                    try { setState(await tvboxCall('setConfigUa', { ua: uaInput })); notify?.('UA 已保存'); } catch (err) { notify?.(err?.message); }
                  }}>保存 UA</button>
                </div>
              )}
            </div>
          )}
        </section>
      )}

      {/* Site switcher panel */}
      {panel === 'sites' && (() => {
        const healthSummary = state?.siteHealthSummary || {};
        const hasOk = (healthSummary.ok || 0) > 0;
        const displayedSites = (onlyHealthySites && hasOk)
          ? sites.filter(s => s.healthStatus === 'ok')
          : sites;
        return (
          <section className="tvbox-section-box">
            <div className="tvbox-header">
              <h2>
                选择站源（{healthSummary.probed ? `可用 ${healthSummary.ok || 0} / 共 ${sites.length}` : `共 ${sites.length} 个`}）
              </h2>
              <div className="tvbox-header-actions">
                <button
                  type="button"
                  className="button primary"
                  disabled={probeBusy || sites.length === 0}
                  onClick={() => runProbeSites(false)}
                >
                  {probeBusy ? '测速筛选中…' : '一键测速去失效'}
                </button>
                <button type="button" className="button" onClick={() => setPanel('')}>关闭</button>
              </div>
            </div>
            {healthSummary.probed && (
              <div className="tvbox-chips">
                <button
                  type="button"
                  className={`tvbox-chip${onlyHealthySites && hasOk ? ' active' : ''}`}
                  disabled={!hasOk}
                  onClick={() => setOnlyHealthySites(true)}
                >仅看可用 ({healthSummary.ok || 0})</button>
                <button
                  type="button"
                  className={`tvbox-chip${!onlyHealthySites || !hasOk ? ' active' : ''}`}
                  onClick={() => setOnlyHealthySites(false)}
                >全部站源 ({sites.length})</button>
              </div>
            )}
            {!state?.allowJar && sites.some(s => s.engineKind === 'jar') && (
              <div className="tvbox-warn">
                当前配置包含远程 Jar 站源（标注 Jar）。如需使用它们，请先在「配置与网盘 → 安全与解析」中开启「允许运行远程 Jar 爬虫」。
              </div>
            )}
            <div className="tvbox-site-grid">
              {displayedSites.map(s => {
                const isOk = s.healthStatus === 'ok';
                const isDead = s.healthStatus === 'dead';
                const isNeedJar = s.healthStatus === 'need_jar';
                const isSearchOnly = s.healthStatus === 'search_only';
                const badgeText = isOk
                  ? (s.latencyMs >= 1000 ? `${(s.latencyMs / 1000).toFixed(1)}s` : `${s.latencyMs}ms`)
                  : isDead ? (s.healthReason || '失效')
                  : isSearchOnly ? '仅搜索'
                  : isNeedJar ? '需开Jar'
                  : (ENGINE_LABELS[s.engineKind] || s.engineKind);
                const badgeCls = isOk ? 'tvbox-badge ok' : isDead ? 'tvbox-badge dead' : 'tvbox-badge';
                return (
                  <button
                    key={s.key}
                    type="button"
                    className={`tvbox-site-item${activeSite?.key === s.key ? ' active' : ''}${isDead ? ' dead' : ''}`}
                    onClick={async () => {
                      setPanel('');
                      setSearchMode('');
                      setDetail(null);
                      try { setState(await tvboxCall('selectSite', { siteKey: s.key })); } catch {}
                    }}
                  >
                    <span>{s.name}</span>
                    <span className={badgeCls}>{badgeText}</span>
                  </button>
                );
              })}
            </div>
          </section>
        );
      })()}

      {/* Favorites panel */}
      {panel === 'favorites' && (
        <section className="tvbox-section-box">
          <div className="tvbox-header">
            <h2>TVBox 收藏（{(state?.favorites || []).length}）</h2>
            <button type="button" className="button" onClick={() => setPanel('')}>返回</button>
          </div>
          {(state?.favorites || []).length === 0 ? (
            <p>还没有收藏任何 TVBox 影片。</p>
          ) : (
            <div className="tvbox-grid">
              {state.favorites.map(f => (
                <PosterCard
                  key={f.id}
                  item={{ siteKey: f.siteKey, siteName: f.siteName, vod_id: f.vodId, vod_name: f.vodName, vod_pic: f.vodPic, vod_pic_raw: f.vodPicRaw || '', vod_remarks: f.vodRemarks }}
                  showSite
                  onOpen={(c) => { setPanel(''); openVodDetail(c); }}
                />
              ))}
            </div>
          )}
        </section>
      )}

      {/* Detail view */}
      {!panel && detail && (
        <section className="tvbox-detail">
          <div className="tvbox-header">
            <button type="button" className="back-button" onClick={() => setDetail(null)}>
              <ChevronRight />返回列表
            </button>
            <div className="tvbox-header-actions">
              <button type="button" className="button" onClick={() => toggleFav(detail)}>
                <Heart size={16} />{isFavorited ? '已收藏' : '收藏'}
              </button>
              <button type="button" className="button" onClick={() => runSearch('all', detail.vod_name)}>
                <Search size={16} />同片换源搜
              </button>
            </div>
          </div>

          <div className="tvbox-detail-hero">
            <div className="tvbox-poster-wrap">
              {detail.vod_pic ? <img src={detail.vod_pic} alt="" /> : <div className="tvbox-poster-fallback">{detail.vod_name}</div>}
            </div>
            <div className="tvbox-detail-meta">
              <h2>{detail.vod_name}</h2>
              <p>{[detail.siteName, detail.type_name, detail.vod_year, detail.vod_area, detail.vod_remarks].filter(Boolean).join(' · ')}</p>
              {detail.vod_director && <p>导演：{detail.vod_director}</p>}
              {detail.vod_actor && <p>主演：{detail.vod_actor}</p>}
              {detail.vod_content && <p>{detail.vod_content}</p>}
              <div className="tvbox-detail-actions">
                {detailHistory && (detail.lines || []).length > 0 && detailHistoryLineIdx >= 0 && (
                  <button
                    type="button"
                    className="button primary"
                    onClick={() => playEpisode(detail, detailHistoryLineIdx, detailHistory.epIndex || 0, detailHistory.positionMs || 0)}
                  >
                    <Play size={16} />继续播放 {detailHistory.epName} ({formatTime(detailHistory.positionMs)})
                  </button>
                )}
                {(detail.lines || []).length > 0 && (
                  <button type="button" className="button" onClick={() => playEpisode(detail, detailLineIdx, 0, 0)}>
                    <Play size={16} />从头播放
                  </button>
                )}
              </div>
            </div>
          </div>

          {detailBusy ? (
            <p>正在获取播放线路与分集…</p>
          ) : detailError ? (
            <div className="state-inline error-state" role="alert">
              <p>{detailError}</p>
              <button type="button" className="button" onClick={() => openVodDetail(detail)}>
                <RefreshCw size={16} />重试
              </button>
            </div>
          ) : (detail.lines || []).length === 0 ? (
            <p>暂未解析到播放线路，可点击「同片换源搜」尝试其他站源。</p>
          ) : (
            <>
              <div className="tvbox-chips" aria-label="播放线路">
                {detail.lines.map((ln, idx) => (
                  <button
                    key={ln.flag + idx}
                    type="button"
                    className={`tvbox-chip${detailLineIdx === idx ? ' active' : ''}`}
                    onClick={() => setDetailLineIdx(idx)}
                  >{ln.flag} ({(ln.episodes || []).length})</button>
                ))}
              </div>
              <div className="tvbox-episodes" aria-label="分集列表">
                {(detail.lines[detailLineIdx]?.episodes || []).map((ep, idx) => (
                  <button
                    key={ep.name + idx}
                    type="button"
                    className={`tvbox-ep-btn${detailHistory?.epIndex === idx && detailHistory?.flag === detail.lines[detailLineIdx]?.flag ? ' active' : ''}`}
                    onClick={() => playEpisode(detail, detailLineIdx, idx, 0)}
                  >{ep.name}</button>
                ))}
              </div>
            </>
          )}
        </section>
      )}

      {/* Main empty onboarding / browse / search view */}
      {!panel && !detail && (
        !hasConfigs ? (
          <>
            <section className="tvbox-section-box tvbox-empty">
              <h2>尚未添加订阅源</h2>
              <p>选择下方热门源一键导入，或使用扫码推源。</p>
              <div className="tvbox-header-actions">
                <button type="button" className="button primary" onClick={() => { setPanel('config'); setConfigTab('lan'); startLanPush(); }}>手机扫码推源</button>
                <button type="button" className="button" onClick={() => { setPanel('config'); setConfigTab('repos'); setShowManualUrl(true); }}>手动输入地址</button>
                <button type="button" className="button" onClick={pickFile}>本地文件</button>
              </div>
            </section>
            {presets.length > 0 && (
              <section className="tvbox-section-box">
                {renderPresetsGrid()}
              </section>
            )}
          </>
        ) : (
          <>
            {/* Search & quick toolbar */}
            <div className="tvbox-toolbar">
              <form className="tvbox-search-form" onSubmit={e => { e.preventDefault(); runSearch('all'); }}>
                <input
                  value={keyword}
                  onChange={e => setKeyword(e.target.value)}
                  aria-label="搜索片名"
                  placeholder={isTv ? '按确认键输入片名' : '搜索片名'}
                />
                <button type="button" className="button" disabled={searchBusy} onClick={() => runSearch('single')}>搜本站</button>
                <button type="submit" className="button primary" disabled={searchBusy}>{searchBusy ? '搜索中…' : '全站搜'}</button>
              </form>
              {searchMode && (
                <button type="button" className="button" onClick={() => { stopStreamingSearch(); setSearchMode(''); }}>退出搜索</button>
              )}
            </div>

            {!searchMode && searchHistory.length > 0 && (
              <div className="tvbox-chips" aria-label="TVBox 搜索历史">
                {searchHistory.map(term => (
                  <button key={term} type="button" className="tvbox-chip" onClick={() => runSearch('all', term)}>
                    {term}
                  </button>
                ))}
                <button type="button" className="tvbox-chip" onClick={() => { setSearchHistory([]); saveTvBoxSearchHistory([]); }}>
                  清空历史
                </button>
              </div>
            )}

            {/* Continue watching strip */}
            {!searchMode && (state?.history || []).length > 0 && (
              <div>
                <div className="tvbox-header" style={{ marginBottom: 6 }}>
                  <strong>继续观看</strong>
                  <button type="button" className="tvbox-chip" onClick={async () => {
                    try { setState(await tvboxCall('clearHistory')); } catch {}
                  }}>清空</button>
                </div>
                <div className="tvbox-history-strip">
                  {state.history.slice(0, 12).map(h => (
                    <div key={h.id} className="tvbox-history-item">
                      <button type="button" className="tvbox-history-card" onClick={() => openVodDetail(h)}>
                        <strong>{h.vodName}</strong>
                        <span>{h.epName} · {formatTime(h.positionMs)}</span>
                        <span>{h.siteName}</span>
                      </button>
                      <button
                        type="button"
                        className="tvbox-history-del"
                        aria-label={`删除 ${h.vodName} 观看记录`}
                        title="删除此条记录"
                        onClick={async () => {
                          try { setState(await tvboxCall('removeHistory', { id: h.id })); } catch {}
                        }}
                      >×</button>
                    </div>
                  ))}
                </div>
              </div>
            )}

            {/* Search results view */}
            {searchMode ? (
              <section>
                {(searchSiteStats.length > 0 || searchMode === 'all') && (
                  <div className="tvbox-chips">
                    {searchMode === 'all' && !searchFilterSite && (
                      <button
                        type="button"
                        className={`tvbox-chip${mergeSearchTitles ? ' active' : ''}`}
                        onClick={() => setMergeSearchTitles(v => !v)}
                      >{mergeSearchTitles ? '✓ 同名合并' : '合并同名'}</button>
                    )}
                    <button type="button" className={`tvbox-chip${!searchFilterSite ? ' active' : ''}`} onClick={() => setSearchFilterSite('')}>
                      全部 ({searchResults.length})
                    </button>
                    {searchSiteStats.filter(s => s.count > 0).map(s => (
                      <button
                        key={s.siteKey}
                        type="button"
                        className={`tvbox-chip${searchFilterSite === s.siteKey ? ' active' : ''}`}
                        onClick={() => setSearchFilterSite(s.siteKey)}
                      >{s.siteName} ({s.count})</button>
                    ))}
                  </div>
                )}
                {searchBusy && (
                  <div className="tvbox-header" style={{ marginBottom: 8 }}>
                    <span>
                      {searchMode === 'all'
                        ? `正在流式搜索站源（${searchProgress.done}/${searchProgress.total || '…'}）· 已找到 ${searchResults.length} 条…`
                        : '正在搜索当前站点…'}
                    </span>
                    {searchMode === 'all' && (
                      <button type="button" className="tvbox-chip" onClick={stopStreamingSearch}>停止搜索</button>
                    )}
                  </div>
                )}
                {!searchBusy && visibleSearchResults.length === 0 ? (
                  <div className="tvbox-empty"><p>未找到与「{keyword}」匹配的影片，可切换配置仓或检查是否需要开启远程 Jar 开关。</p></div>
                ) : visibleSearchResults.length === 0 ? null : mergedSearchGroups ? (
                  <div className="tvbox-grid">
                    {mergedSearchGroups.map((group) => {
                      const multi = group.candidates.length > 1;
                      const cardItem = multi
                        ? { ...group.primary, siteName: `${group.candidates.length} 站源` }
                        : group.primary;
                      return (
                        <PosterCard
                          key={group.key}
                          item={cardItem}
                          showSite
                          onOpen={() => {
                            if (multi) setMergedGroupPicker(group);
                            else openVodDetail(group.primary);
                          }}
                        />
                      );
                    })}
                  </div>
                ) : (
                  <div className="tvbox-grid">
                    {visibleSearchResults.map((item, idx) => (
                      <PosterCard key={`${item.siteKey}_${item.vod_id}_${idx}`} item={item} showSite={searchMode === 'all'} onOpen={openVodDetail} />
                    ))}
                  </div>
                )}
                {mergedGroupPicker && (
                  <div className="tvbox-modal-backdrop" role="dialog" aria-modal="true" aria-label="选择站源">
                    <div className="tvbox-modal">
                      <h3>选择站源：《{mergedGroupPicker.primary.vod_name}》（共 {mergedGroupPicker.candidates.length} 个结果）</h3>
                      <div className="tvbox-list-stack" style={{ maxHeight: '55vh', overflowY: 'auto' }}>
                        {mergedGroupPicker.candidates.map((cand, idx) => (
                          <button
                            key={`${cand.siteKey}_${cand.vod_id}_${idx}`}
                            type="button"
                            className="button"
                            style={{ justifyContent: 'space-between', width: '100%' }}
                            onClick={() => {
                              setMergedGroupPicker(null);
                              openVodDetail(cand);
                            }}
                          >
                            <span>{cand.siteName || cand.siteKey}</span>
                            <span style={{ opacity: 0.75, fontSize: '0.85em' }}>{cand.vod_remarks || cand.vod_name}</span>
                          </button>
                        ))}
                      </div>
                      <div className="tvbox-header-actions" style={{ marginTop: 12 }}>
                        <button type="button" className="button" onClick={() => setMergedGroupPicker(null)}>取消</button>
                      </div>
                    </div>
                  </div>
                )}
              </section>
            ) : (
              <>
                {/* Category tabs */}
                {classes.length > 0 && (
                  <div className="tvbox-chips" aria-label="分类导航">
                    <button
                      type="button"
                      className={`tvbox-chip${activeTid === '' ? ' active' : ''}`}
                      onClick={() => loadSiteHome(activeSite?.key)}
                    >推荐</button>
                    {classes.map(c => (
                      <button
                        key={c.type_id}
                        type="button"
                        className={`tvbox-chip${activeTid === String(c.type_id) ? ' active' : ''}`}
                        onClick={() => loadCategory(String(c.type_id), 1, {}, false)}
                      >{c.type_name}</button>
                    ))}
                  </div>
                )}

                {/* Dynamic multi-dimensional filters */}
                {currentFilters.length > 0 && (
                  <div className="tvbox-form" aria-label="多维筛选">
                    {currentFilters.map(f => (
                      <div key={f.key} className="tvbox-filter-group tvbox-filters">
                        <span className="tvbox-filter-label">{f.name || f.key}</span>
                        {(f.value || []).map((opt, idx) => {
                          const selected = (activeFilters[f.key] || '') === String(opt.v ?? '');
                          return (
                            <button
                              key={`${f.key}_${idx}`}
                              type="button"
                              className={`tvbox-chip${selected ? ' active' : ''}`}
                              onClick={() => {
                                const nextF = { ...activeFilters, [f.key]: String(opt.v ?? '') };
                                loadCategory(activeTid, 1, nextF, false);
                              }}
                            >{opt.n}</button>
                          );
                        })}
                      </div>
                    ))}
                  </div>
                )}

                {browseError && (
                  <div className="tvbox-browse-error error-state" role="alert">
                    <p>{browseError}</p>
                    <div className="tvbox-header-actions">
                      {!state?.allowJar && activeSite?.engineKind === 'jar' && (
                        <button type="button" className="button primary" onClick={() => setJarConfirmOpen(true)}>
                          确认开启远程 Jar
                        </button>
                      )}
                      {sites.length > 1 && (
                        <button type="button" className="button primary" disabled={probeBusy} onClick={() => runProbeSites(true)}>
                          {probeBusy ? '测速换站中…' : '一键测速换可用站'}
                        </button>
                      )}
                      <button type="button" className="button" onClick={() => activeTid ? loadCategory(activeTid, page, activeFilters, false) : loadSiteHome(activeSite?.key)}>
                        <RefreshCw size={16} />重试
                      </button>
                    </div>
                  </div>
                )}

                {browseBusy && items.length === 0 ? (
                  <div className="tvbox-empty"><p>正在加载「{activeSite?.name}」内容…</p></div>
                ) : browseError ? null : items.length === 0 ? (
                  <div className="tvbox-empty">
                    <p>当前分类暂无内容，请切换分类或换一个站源。</p>
                  </div>
                ) : (
                  <>
                    <div className="tvbox-grid">
                      {items.map((item, idx) => (
                        <PosterCard key={`${item.vod_id}_${idx}`} item={item} showSite={false} onOpen={openVodDetail} />
                      ))}
                    </div>
                    {activeTid && page < pageCount && (
                      <div style={{ display: 'flex', justifyContent: 'center', marginTop: 12 }}>
                        <button
                          type="button"
                          className="button"
                          disabled={browseBusy}
                          onClick={() => loadCategory(activeTid, page + 1, activeFilters, true)}
                        >{browseBusy ? '加载中…' : `加载更多（第 ${page + 1} 页）`}</button>
                      </div>
                    )}
                  </>
                )}
              </>
            )}
          </>
        )
      )}
    </div>
  );
}
