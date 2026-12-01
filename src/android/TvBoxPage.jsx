import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { ChevronRight, Film, Heart, Play, RefreshCw, Search, Settings, Tv } from '../components/icons.jsx';
import { hasAndroidTvBox, subscribeTvBoxEvents, tvboxCall } from './tvbox-bridge.mjs';
import './tvbox.css';

const ENGINE_LABELS = {
  maccms_json: '采集',
  maccms_xml: 'XML',
  remote_api: '云API',
  rule: '规则',
  js: 'JS',
  jar: 'Jar',
  builtin: '内置',
  other: '其他',
};

const PAN_PROVIDERS = [
  { key: 'quark', label: '夸克网盘 Cookie', placeholder: '粘贴夸克网盘完整 Cookie（4K 原画）', quickLogin: true, quickHint: '手机验证码 / 扫码登录自动提取' },
  { key: 'uc', label: 'UC 网盘 Cookie', placeholder: '粘贴 UC 网盘完整 Cookie', quickLogin: true, quickHint: '手机验证码 / 扫码登录自动提取' },
  { key: 'ali', label: '阿里云盘 Token', placeholder: '粘贴阿里云盘 Refresh Token', quickLogin: true, quickHint: '网页登录自动提取 Refresh Token' },
  { key: 'pan115', label: '115 网盘 Cookie', placeholder: '粘贴 115 网盘 Cookie', quickLogin: true, quickHint: '网页 / 扫码登录自动提取 UID/CID/SEID' },
  { key: 'baidu', label: '百度网盘 Cookie', placeholder: '粘贴百度网盘 Cookie', quickLogin: true, quickHint: '网页登录自动提取 BDUSS' },
  { key: 'pikpak', label: 'PikPak Token', placeholder: '粘贴 PikPak 凭证', quickLogin: false, quickHint: '手动粘贴或局域网推送' },
];

const formatTime = (ms) => {
  const s = Math.max(0, Math.floor((Number(ms) || 0) / 1000));
  const m = Math.floor(s / 60);
  return `${m}:${String(s % 60).padStart(2, '0')}`;
};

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
  const [searchFilterSite, setSearchFilterSite] = useState('');
  const [searchBusy, setSearchBusy] = useState(false);

  // Config / LAN / Pan forms
  const [urlName, setUrlName] = useState('');
  const [urlInput, setUrlInput] = useState('');
  const [jsonName, setJsonName] = useState('');
  const [jsonInput, setJsonInput] = useState('');
  const [showJsonPaste, setShowJsonPaste] = useState(false);
  const [configBusy, setConfigBusy] = useState(false);
  const [importingPresetId, setImportingPresetId] = useState('');
  const [lanStatus, setLanStatus] = useState({ running: false, url: '', qrDataUrl: '' });
  const [panDraft, setPanDraft] = useState({});
  const [uaInput, setUaInput] = useState('');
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
      }
    });
    const onResume = () => { refreshState(); };
    window.addEventListener('androidresume', onResume);
    return () => {
      unsub();
      window.removeEventListener('androidresume', onResume);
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
    setDetail(null);
    setPanel('');
    setSearchMode(mode);
    setSearchFilterSite('');
    setSearchBusy(true);
    setSearchResults([]);
    setSearchSiteStats([]);
    try {
      if (mode === 'all') {
        const res = await tvboxCall('searchAll', { keyword: q }, 60000);
        if (!mounted.current) return;
        setSearchResults(Array.isArray(res?.list) ? res.list : []);
        setSearchSiteStats(Array.isArray(res?.sites) ? res.sites : []);
      } else {
        if (!activeSite?.key) { notify?.('请先选择站源'); return; }
        const res = await tvboxCall('search', { siteKey: activeSite.key, keyword: q, page: '1' }, 30000);
        if (!mounted.current) return;
        setSearchResults(Array.isArray(res?.list) ? res.list : []);
      }
    } catch (err) {
      if (mounted.current) notify?.(err?.message || '搜索失败');
    } finally {
      if (mounted.current) setSearchBusy(false);
    }
  }, [keyword, activeSite?.key, notify]);

  // Back button hierarchical unwinding for Android & TV remote
  useEffect(() => {
    const onBack = (event) => {
      if (jarConfirmOpen) { setJarConfirmOpen(false); event.preventDefault(); return; }
      if (actionModal) { setActionModal(null); event.preventDefault(); return; }
      if (panel) { setPanel(''); event.preventDefault(); return; }
      if (detail) { setDetail(null); event.preventDefault(); return; }
      if (searchMode) { setSearchMode(''); event.preventDefault(); return; }
    };
    window.addEventListener('tvboxback', onBack);
    return () => window.removeEventListener('tvboxback', onBack);
  }, [jarConfirmOpen, actionModal, panel, detail, searchMode]);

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
        notify?.(val ? '网盘凭证已保存' : '已清除该网盘凭证');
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
      if (mounted.current) { setState(next); notify?.('已关闭远程 Jar 爬虫加载'); }
    } catch (err) {
      notify?.(err?.message || '设置失败');
    }
  };

  const confirmEnableJar = async () => {
    setJarConfirmOpen(false);
    try {
      const next = await tvboxCall('setAllowJar', { allow: true });
      if (mounted.current) { setState(next); notify?.('已开启远程 Jar 爬虫加载'); }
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
          <h3>热门 TVBox 源（一键导入）</h3>
          <span className="tvbox-subtle">含免 Jar 开箱源、多仓聚合与网盘 4K 热门仓</span>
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
      <header className="tvbox-header">
        <div className="tvbox-header-title">
          <h1>TVBox</h1>
          {activeConfig && (
            <span className="tvbox-chip">
              {activeConfig.name}{state.activeRepoName ? ` · ${state.activeRepoName}` : ''}
            </span>
          )}
        </div>
        <div className="tvbox-header-actions">
          {hasConfigs && (
            <button type="button" className="button" onClick={() => setPanel(p => p === 'sites' ? '' : 'sites')}>
              <Film size={16} />{activeSite ? activeSite.name : '选站源'} ({sites.length})
            </button>
          )}
          <button type="button" className="button" onClick={() => setPanel(p => p === 'favorites' ? '' : 'favorites')}>
            <Heart size={16} />收藏 ({(state?.favorites || []).length})
          </button>
          <button type="button" className="button" onClick={() => { setPanel(p => p === 'config' ? '' : 'config'); setConfigTab('repos'); }}>
            <Settings size={16} />配置与网盘
          </button>
        </div>
      </header>

      {/* Jar security confirmation dialog */}
      {jarConfirmOpen && (
        <section className="tvbox-section-box" role="dialog" aria-label="开启远程 Jar 安全确认">
          <h2>确认开启远程 Jar 爬虫？</h2>
          <div className="tvbox-warn">
            远程 Jar（spider）包含第三方编译的动态代码，用于在主流公开仓中解析影视站点和网盘 4K 链接。
            本应用已将 TVBox 数据与红果账号/云同步完全隔离；但仍请仅使用你信任的订阅接口。
          </div>
          <div className="tvbox-header-actions">
            <button type="button" className="button primary" onClick={confirmEnableJar}>我已知晓，确认开启</button>
            <button type="button" className="button" onClick={() => setJarConfirmOpen(false)}>暂不开启</button>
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
                <strong>请使用对应网盘 App 扫码</strong>
                <p>扫码完成后返回或刷新站点即可生效，也可在「配置与网盘」中直接填写 Cookie。</p>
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
            <button type="button" className={`tvbox-chip${configTab === 'lan' ? ' active' : ''}`} onClick={() => { setConfigTab('lan'); startLanPush(); }}>扫码推源</button>
            <button type="button" className={`tvbox-chip${configTab === 'pan' ? ' active' : ''}`} onClick={() => setConfigTab('pan')}>网盘 4K 凭证</button>
            <button type="button" className={`tvbox-chip${configTab === 'security' ? ' active' : ''}`} onClick={() => setConfigTab('security')}>安全与解析</button>
          </div>

          {configTab === 'repos' && (
            <>
              {renderPresetsGrid()}

              <form className="tvbox-form" onSubmit={submitUrl}>
                <label>
                  配置名称（可选）
                  <input value={urlName} onChange={e => setUrlName(e.target.value)} placeholder="例如：常用多仓 / 自建采集" />
                </label>
                <label>
                  单仓 / 多仓接口地址（支持注释 JSON、加密/图片伪装配置）
                  <input value={urlInput} onChange={e => setUrlInput(e.target.value)} placeholder="https://..." />
                </label>
                <div className="tvbox-header-actions">
                  <button type="submit" className="button primary" disabled={configBusy}>{configBusy ? '加载中…' : '添加并加载'}</button>
                  <button type="button" className="button" disabled={configBusy} onClick={pickFile}>选择本地 JSON</button>
                  {lives.length > 0 && (
                    <button type="button" className="button" disabled={configBusy} onClick={syncLives}>
                      <Tv size={16} />一键同步 {lives.length} 个直播源到「直播」页
                    </button>
                  )}
                </div>
              </form>

              {(state?.repos || []).length > 0 && (
                <div>
                  <h3>当前多仓子线路（点击切换）</h3>
                  <div className="tvbox-chips">
                    {state.repos.map((r, i) => (
                      <button key={r.url + i} type="button"
                        className={`tvbox-chip${state.activeRepoUrl === r.url ? ' active' : ''}`}
                        disabled={configBusy}
                        onClick={async () => {
                          setConfigBusy(true);
                          try {
                            const next = await tvboxCall('switchRepo', { configId: state.activeConfigId, repoUrl: r.url }, 45000);
                            if (mounted.current) { setState(next); notify?.(`已切换子仓：${r.name}`); }
                          } catch (err) { notify?.(err?.message || '切换子仓失败'); }
                          finally { if (mounted.current) setConfigBusy(false); }
                        }}>{r.name}</button>
                    ))}
                  </div>
                </div>
              )}

              {(state?.configs || []).length > 0 && (
                <div className="tvbox-form">
                  <h3>已保存的配置源</h3>
                  {state.configs.map(cfg => (
                    <div key={cfg.id} className={`tvbox-config-row${cfg.id === state.activeConfigId ? ' active' : ''}`}>
                      <div className="tvbox-config-info">
                        <strong>{cfg.name}{cfg.isMulti ? ' · 多仓' : ''}</strong>
                        <span>{cfg.siteCount || 0} 站源 · {cfg.liveCount || 0} 直播{cfg.url ? ` · ${cfg.url}` : ''}</span>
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
                            try { setState(await tvboxCall('refreshConfig', { configId: cfg.id }, 45000)); notify?.('配置已刷新'); }
                            catch (err) { notify?.(err?.message || '刷新失败'); }
                            finally { if (mounted.current) setConfigBusy(false); }
                          }}>刷新</button>
                        )}
                        <button type="button" className="button" onClick={async () => {
                          try { setState(await tvboxCall('removeConfig', { configId: cfg.id })); notify?.('已删除配置'); } catch (err) { notify?.(err?.message); }
                        }}>删除</button>
                      </div>
                    </div>
                  ))}
                </div>
              )}

              <div>
                <button type="button" className="button" onClick={() => setShowJsonPaste(v => !v)}>
                  {showJsonPaste ? '收起 JSON 粘贴' : '粘贴原始 JSON 配置'}
                </button>
                {showJsonPaste && (
                  <form className="tvbox-form" onSubmit={submitJson} style={{ marginTop: 8 }}>
                    <input value={jsonName} onChange={e => setJsonName(e.target.value)} placeholder="配置名称（可选）" />
                    <textarea value={jsonInput} onChange={e => setJsonInput(e.target.value)} placeholder='粘贴单仓或多仓 JSON 内容，例如 {"sites":[...]}' />
                    <button type="submit" className="button" disabled={configBusy}>解析并保存</button>
                  </form>
                )}
              </div>
            </>
          )}

          {configTab === 'lan' && (
            <div className="tvbox-form">
              <p>用手机与当前设备连接同一 Wi-Fi，扫码即可在手机浏览器中便捷推送单仓/多仓 URL、网盘 Cookie 或单条直链播放：</p>
              {lanStatus.running ? (
                <div className="tvbox-qr-box">
                  {lanStatus.qrDataUrl && <img src={lanStatus.qrDataUrl} alt="扫码推送配置" />}
                  <div style={{ flex: 1, minWidth: 200 }}>
                    <strong>推送地址已就绪</strong>
                    <p style={{ wordBreak: 'break-all' }}>{lanStatus.url}</p>
                    <button type="button" className="button" onClick={stopLanPush}>停止推送服务</button>
                  </div>
                </div>
              ) : (
                <button type="button" className="button primary" onClick={startLanPush}>启动局域网扫码推送</button>
              )}
            </div>
          )}

          {configTab === 'pan' && (
            <div className="tvbox-form">
              <div className="tvbox-tip-box">
                <strong>手机最快获取方法：</strong>直接点下方网盘的 <b>「快捷登录获取」</b>，在内置官方 HTTPS 页面用验证码 / 账号登录（或点顶栏「电脑版/扫码」切换扫码登录），<b>登录成功后会自动提取并保存 Cookie / Refresh Token</b>，无需电脑抓包。
                {isTv ? ' 电视端更建议点上方「扫码推源」，用手机推送长 Cookie。' : ''}
                {' '}凭证仅保存在隔离目录 <code>files/tvbox/pan/</code>，绝不上传或混入红果账号。
              </div>
              {PAN_PROVIDERS.map(p => {
                const info = state?.pan?.[p.key];
                return (
                  <div key={p.key} className="tvbox-config-row">
                    <div className="tvbox-config-info">
                      <strong>{p.label} {info?.configured ? '· 已配置' : '· 未配置'}</strong>
                      <span>{info?.preview ? info.preview : p.quickHint}</span>
                      <input
                        style={{ marginTop: 6 }}
                        value={panDraft[p.key] ?? ''}
                        onChange={e => setPanDraft(prev => ({ ...prev, [p.key]: e.target.value }))}
                        placeholder={p.placeholder}
                      />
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
                        disabled={configBusy || (!info?.configured && !(panDraft[p.key] ?? '').trim())}
                        onClick={() => savePan(p.key)}
                      >
                        {(panDraft[p.key] ?? '').trim() ? '保存' : (info?.configured ? '清除' : '保存')}
                      </button>
                    </div>
                  </div>
                );
              })}
            </div>
          )}

          {configTab === 'security' && (
            <div className="tvbox-form">
              <div className="playback-setting">
                <div>
                  <strong>允许运行远程 Jar 爬虫（spider）</strong>
                  <p>默认关闭。主流公开仓（含网盘 4K 源）依赖动态加载远程 .jar 爬虫；标准采集源（type 0/1/4）、XBPQ 规则源与 QuickJS 源无需此开关。</p>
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
                <label>
                  默认官源解析接口（parses）
                  <select
                    value={state?.activeParseName || ''}
                    onChange={async e => {
                      try { setState(await tvboxCall('selectParse', { parseName: e.target.value })); } catch {}
                    }}
                  >
                    <option value="">自动匹配解析</option>
                    {parses.map((p, i) => <option key={p.name + i} value={p.name}>{p.name} ({p.type === 1 ? 'JSON' : '嗅探'})</option>)}
                  </select>
                </label>
              )}

              <label>
                拉取配置 User-Agent（默认 okhttp/3.15）
                <input value={uaInput} onChange={e => setUaInput(e.target.value)} />
              </label>
              <div className="tvbox-header-actions">
                <button type="button" className="button" onClick={async () => {
                  try { setState(await tvboxCall('setConfigUa', { ua: uaInput })); notify?.('已更新配置 UA'); } catch (err) { notify?.(err?.message); }
                }}>保存 UA</button>
                <button type="button" className="button" onClick={async () => {
                  try {
                    const res = await tvboxCall('clearCaches');
                    notify?.(`已清理 Jar/JS 缓存（${Math.round((res?.clearedBytes || 0) / 1024)} KB）`);
                  } catch (err) { notify?.(err?.message); }
                }}>清理 Jar / JS 缓存</button>
              </div>
            </div>
          )}
        </section>
      )}

      {/* Site switcher panel */}
      {panel === 'sites' && (
        <section className="tvbox-section-box">
          <div className="tvbox-header">
            <h2>选择站源（共 {sites.length} 个）</h2>
            <button type="button" className="button" onClick={() => setPanel('')}>关闭</button>
          </div>
          {!state?.allowJar && sites.some(s => s.engineKind === 'jar') && (
            <div className="tvbox-warn">
              当前配置包含远程 Jar 站源（标注 Jar）。如需使用它们，请先在「配置与网盘 → 安全与解析」中开启「允许运行远程 Jar 爬虫」。
            </div>
          )}
          <div className="tvbox-site-grid">
            {sites.map(s => (
              <button
                key={s.key}
                type="button"
                className={`tvbox-site-item${activeSite?.key === s.key ? ' active' : ''}`}
                onClick={async () => {
                  setPanel('');
                  setSearchMode('');
                  setDetail(null);
                  try { setState(await tvboxCall('selectSite', { siteKey: s.key })); } catch {}
                }}
              >
                <span>{s.name}</span>
                <span className="tvbox-badge">{ENGINE_LABELS[s.engineKind] || s.engineKind}</span>
              </button>
            ))}
          </div>
        </section>
      )}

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
              <h2>尚未添加 TVBox 订阅源</h2>
              <p>下方已内置多条实测可用的热门 TVBox 单仓 / 多仓与免 Jar 采集仓，点「一键导入」即可使用；也支持自定义 URL、本机 JSON 或手机扫码推源。</p>
              <div className="tvbox-header-actions">
                <button type="button" className="button primary" onClick={() => { setPanel('config'); setConfigTab('repos'); }}>手动输入地址</button>
                <button type="button" className="button" onClick={() => { setPanel('config'); setConfigTab('lan'); startLanPush(); }}>手机扫码推源</button>
                <button type="button" className="button" onClick={pickFile}>导入本地文件</button>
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
                  placeholder={`搜片名（支持当前站 ${activeSite?.name || ''} 或跨站聚合）`}
                />
                <button type="button" className="button" disabled={searchBusy} onClick={() => runSearch('single')}>搜本站</button>
                <button type="submit" className="button primary" disabled={searchBusy}>{searchBusy ? '搜索中…' : '全站搜'}</button>
              </form>
              {searchMode && (
                <button type="button" className="button" onClick={() => setSearchMode('')}>退出搜索</button>
              )}
            </div>

            {/* Continue watching strip */}
            {!searchMode && (state?.history || []).length > 0 && (
              <div>
                <div className="tvbox-header" style={{ marginBottom: 6 }}>
                  <strong>继续观看（TVBox 独立记录）</strong>
                  <button type="button" className="tvbox-chip" onClick={async () => {
                    try { setState(await tvboxCall('clearHistory')); notify?.('已清空 TVBox 观看历史'); } catch {}
                  }}>清空</button>
                </div>
                <div className="tvbox-history-strip">
                  {state.history.slice(0, 12).map(h => (
                    <button key={h.id} type="button" className="tvbox-history-card" onClick={() => openVodDetail(h)}>
                      <strong>{h.vodName}</strong>
                      <span>{h.epName} · {formatTime(h.positionMs)}</span>
                      <span>{h.siteName}</span>
                    </button>
                  ))}
                </div>
              </div>
            )}

            {/* Search results view */}
            {searchMode ? (
              <section>
                {searchSiteStats.length > 0 && (
                  <div className="tvbox-chips">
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
                {searchBusy ? (
                  <p>正在并发搜索站点…</p>
                ) : visibleSearchResults.length === 0 ? (
                  <div className="tvbox-empty"><p>未找到与「{keyword}」匹配的影片，可切换配置仓或检查是否需要开启远程 Jar 开关。</p></div>
                ) : (
                  <div className="tvbox-grid">
                    {visibleSearchResults.map((item, idx) => (
                      <PosterCard key={`${item.siteKey}_${item.vod_id}_${idx}`} item={item} showSite={searchMode === 'all'} onOpen={openVodDetail} />
                    ))}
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
