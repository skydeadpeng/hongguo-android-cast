import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Tv, Search, RefreshCw, Plus, Star, ChevronRight, Folder, Trash2, Edit3, Play, Zap, Settings } from '../components/icons.jsx';
import { hasAndroidIptv, iptvCall, subscribeAutoProgress } from './iptv-bridge.mjs';
import './iptv.css';

const PAGE_STEP = 120;
const PALETTE = ['#d9534f', '#2f7ed8', '#2a9d8f', '#d97706', '#7c5cbf', '#0f766e', '#c2410c', '#3b82f6'];
const ISP_OPTIONS = [
  { value: '', label: '自动识别' },
  { value: 'telecom', label: '电信' },
  { value: 'unicom', label: '联通' },
  { value: 'mobile', label: '移动' },
];

function monogramOf(name) {
  const clean = String(name || '').trim();
  if (!clean) return 'TV';
  const cctv = clean.match(/^CCTV[\s-]*([0-9]{1,2}\+?|[A-Za-z0-9]{1,3})/i);
  if (cctv) return 'C' + cctv[1].toUpperCase().slice(0, 2);
  const letters = clean.replace(/[\s\-_[\]()（）]+/g, '');
  if (/^[A-Za-z0-9]+/.test(letters)) return letters.slice(0, 3).toUpperCase();
  return letters.slice(0, 2);
}

function colorFor(name) {
  let hash = 0;
  const text = String(name || '');
  for (let i = 0; i < text.length; i++) hash = ((hash << 5) - hash + text.charCodeAt(i)) | 0;
  return PALETTE[Math.abs(hash) % PALETTE.length];
}

function formatTime(ms) {
  const value = Number(ms);
  if (!Number.isFinite(value) || value <= 0) return '';
  const d = new Date(value);
  const pad = n => String(n).padStart(2, '0');
  return `${d.getMonth() + 1}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

function progressPercent(job) {
  if (!job || !job.running) return 0;
  const total = Number(job.total) || 0;
  const done = Number(job.done) || 0;
  if (total <= 0) return 12;
  return Math.max(4, Math.min(100, Math.round((done / total) * 100)));
}

function ChannelLogo({ logo, name }) {
  const [loaded, setLoaded] = useState(false);
  const [failed, setFailed] = useState(false);
  useEffect(() => { setLoaded(false); setFailed(false); }, [logo]);
  const showImg = Boolean(logo && logo.startsWith('https://') && !failed);
  return (
    <span className="iptv-logo" aria-hidden="true">
      <span className="iptv-monogram" style={{ background: colorFor(name) }}>{monogramOf(name)}</span>
      {showImg && (
        <img
          src={logo}
          alt=""
          loading="lazy"
          className={loaded ? 'loaded' : ''}
          onLoad={() => setLoaded(true)}
          onError={() => setFailed(true)}
        />
      )}
    </span>
  );
}

export default function IptvPage({ isTv, notify }) {
  const supported = hasAndroidIptv();
  const [state, setState] = useState(null);
  const [busy, setBusy] = useState(true);
  const [seeding, setSeeding] = useState(false);
  const [seedError, setSeedError] = useState('');
  const [error, setError] = useState('');
  const [group, setGroup] = useState('__all__');
  const [searchOpen, setSearchOpen] = useState(false);
  const [query, setQuery] = useState('');
  const [limit, setLimit] = useState(PAGE_STEP);
  const [managerOpen, setManagerOpen] = useState(false);
  const [importTab, setImportTab] = useState('url');
  const [urlInput, setUrlInput] = useState('');
  const [nameInput, setNameInput] = useState('');
  const [textInput, setTextInput] = useState('');
  const [working, setWorking] = useState(false);
  const [renamingId, setRenamingId] = useState('');
  const [renameText, setRenameText] = useState('');
  const [autoJob, setAutoJob] = useState(null);
  const [autoConfigOpen, setAutoConfigOpen] = useState(false);
  const [poolNameInput, setPoolNameInput] = useState('');
  const [poolUrlInput, setPoolUrlInput] = useState('');
  const [geoProvinceDraft, setGeoProvinceDraft] = useState('');
  const [geoIspDraft, setGeoIspDraft] = useState('');
  const mounted = useRef(true);
  const searchInputRef = useRef(null);
  const autoSeedAttempted = useRef(false);

  const runStarterSeed = useCallback(async (force = false) => {
    if (!supported) return;
    setSeeding(true);
    setSeedError('');
    try {
      const next = await iptvCall('seedDefault', { force }, 35000);
      if (!mounted.current) return;
      setState(next);
      setAutoJob(next?.autoJob || null);
      if (force) {
        setGroup('__all__');
        setManagerOpen(false);
        notify(`已恢复默认精选直播源 · ${next?.channels?.length || 0} 台`);
      }
    } catch (err) {
      if (!mounted.current) return;
      const msg = err?.message || '默认直播源拉取失败，请检查网络或切换智能测速';
      setSeedError(msg);
      if (force) notify(msg);
    } finally {
      if (mounted.current) setSeeding(false);
    }
  }, [supported, notify]);

  const loadState = useCallback(async (silent = false) => {
    if (!supported) { setBusy(false); return; }
    if (!silent) setBusy(true);
    try {
      const next = await iptvCall('getState', {}, 15000);
      if (!mounted.current) return;
      setState(next);
      setAutoJob(next?.autoJob || null);
      setGeoProvinceDraft(next?.autoConfig?.geoProvince || '');
      setGeoIspDraft(next?.autoConfig?.geoIsp || '');
      setError('');
      const hasSubs = Array.isArray(next?.subscriptions) && next.subscriptions.length > 0;
      if (!hasSubs && !next?.bootstrapped && !autoSeedAttempted.current) {
        autoSeedAttempted.current = true;
        runStarterSeed(false);
      }
    } catch (err) {
      if (mounted.current) setError(err?.message || '直播数据读取失败');
    } finally {
      if (mounted.current) setBusy(false);
    }
  }, [supported, runStarterSeed]);

  useEffect(() => {
    mounted.current = true;
    loadState();
    const onResume = () => loadState(true);
    window.addEventListener('androidresume', onResume);
    const unsubAuto = subscribeAutoProgress((payload) => {
      if (!mounted.current) return;
      setAutoJob(payload);
      if (payload.completed) {
        loadState(true);
        if (payload.phase === 'done' && payload.detail) notify(`智能精选完成：${payload.detail}`);
        else if (payload.phase === 'error' && payload.error) notify(payload.error);
        else if (payload.phase === 'cancelled') notify('已停止智能测速');
      }
    });
    return () => {
      mounted.current = false;
      window.removeEventListener('androidresume', onResume);
      unsubAuto();
    };
  }, [loadState, notify]);

  useEffect(() => {
    const onBack = (event) => {
      if (renamingId) { setRenamingId(''); event.preventDefault(); return; }
      if (autoConfigOpen) { setAutoConfigOpen(false); event.preventDefault(); return; }
      if (managerOpen) { setManagerOpen(false); event.preventDefault(); return; }
      if (searchOpen) { setSearchOpen(false); setQuery(''); event.preventDefault(); return; }
    };
    window.addEventListener('iptvback', onBack);
    return () => window.removeEventListener('iptvback', onBack);
  }, [managerOpen, autoConfigOpen, searchOpen, renamingId]);

  useEffect(() => {
    if (searchOpen) setTimeout(() => searchInputRef.current?.focus(), 0);
  }, [searchOpen]);

  const subscriptions = state?.subscriptions || [];
  const activeSourceId = state?.activeSourceId || '';
  const activeSub = useMemo(() => subscriptions.find(s => s.id === activeSourceId) || null, [subscriptions, activeSourceId]);
  const channels = state?.channels || [];
  const groups = state?.groups || [];
  const favSet = useMemo(() => new Set((state?.favorites || []).map(v => String(v).trim().toLowerCase())), [state?.favorites]);
  const recent = state?.recent || [];
  const lastWatched = state?.lastWatched || null;
  const autoConfig = state?.autoConfig || {};
  const autoSources = autoConfig.sources || [];
  const provinces = autoConfig.provinces || [];
  const autoRunning = Boolean(autoJob?.running);

  useEffect(() => { setLimit(PAGE_STEP); }, [group, query, activeSourceId]);
  useEffect(() => {
    if (group !== '__all__' && group !== '__fav__' && group !== '__recent__' && !groups.includes(group)) {
      setGroup('__all__');
    }
  }, [groups, group]);

  const channelById = useMemo(() => {
    const map = new Map();
    for (const ch of channels) map.set(ch.id, ch);
    return map;
  }, [channels]);

  const filteredChannels = useMemo(() => {
    const needle = query.trim().toLowerCase();
    let list;
    if (needle) {
      list = channels.filter(ch => ch.name.toLowerCase().includes(needle) || ch.group.toLowerCase().includes(needle));
    } else if (group === '__fav__') {
      list = channels.filter(ch => favSet.has(ch.name.trim().toLowerCase()));
    } else if (group === '__recent__') {
      list = recent
        .filter(r => r.sourceId === activeSourceId)
        .map(r => channelById.get(r.channelId))
        .filter(Boolean);
    } else if (group === '__all__') {
      list = channels;
    } else {
      list = channels.filter(ch => ch.group === group);
    }
    return list;
  }, [channels, group, query, favSet, recent, activeSourceId, channelById]);

  const favCount = useMemo(() => channels.filter(ch => favSet.has(ch.name.trim().toLowerCase())).length, [channels, favSet]);
  const visibleChannels = useMemo(() => filteredChannels.slice(0, limit), [filteredChannels, limit]);

  const openChannel = async (sourceId, channelId, groupName, lineIndex = 0) => {
    try {
      await iptvCall('playChannel', { sourceId, channelId, group: groupName, lineIndex }, 10000);
    } catch (err) {
      notify(err?.message || '无法打开直播播放器');
    }
  };

  const toggleFav = async (event, channel) => {
    event.stopPropagation();
    try {
      const res = await iptvCall('toggleFavorite', { name: channel.name }, 10000);
      if (mounted.current && res?.state) setState(res.state);
      notify(res?.favorite ? `已收藏「${channel.name}」` : `已取消收藏「${channel.name}」`);
    } catch (err) {
      notify(err?.message || '收藏更新失败');
    }
  };

  const handleStartAuto = async (forceReprobe = false) => {
    if (autoRunning) return;
    try {
      const res = await iptvCall('startAutoFetch', { forceReprobe }, 10000);
      if (!mounted.current) return;
      if (res?.autoJob) setAutoJob(res.autoJob);
      notify(forceReprobe ? '已开始全量重新测速精选' : '已启动智能测速精选（后台运行，可继续看台）');
    } catch (err) {
      notify(err?.message || '启动智能测速失败');
    }
  };

  const handleCancelAuto = async () => {
    try {
      const res = await iptvCall('cancelAutoFetch', {}, 10000);
      if (mounted.current && res?.autoJob) setAutoJob(res.autoJob);
    } catch (err) {
      notify(err?.message || '停止测速失败');
    }
  };

  const handleRefresh = async (sub) => {
    if (!sub || working) return;
    if (sub.kind === 'auto') {
      handleStartAuto(false);
      return;
    }
    setWorking(true);
    try {
      const next = await iptvCall('refresh', { sourceId: sub.id }, 35000);
      if (mounted.current) { setState(next); notify('直播订阅已更新'); }
    } catch (err) {
      notify(err?.message || '刷新失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleAddUrl = async (event) => {
    event.preventDefault();
    const url = urlInput.trim();
    if (!url || working) return;
    setWorking(true);
    try {
      const next = await iptvCall('addUrl', { name: nameInput.trim(), url }, 35000);
      if (mounted.current) {
        setState(next);
        setUrlInput(''); setNameInput('');
        setGroup('__all__');
        setManagerOpen(false);
        notify(`已导入 ${next?.channels?.length || 0} 个频道`);
      }
    } catch (err) {
      notify(err?.message || '订阅链接导入失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleAddText = async (event) => {
    event.preventDefault();
    const content = textInput.trim();
    if (!content || working) return;
    setWorking(true);
    try {
      const next = await iptvCall('addText', { name: nameInput.trim(), content }, 30000);
      if (mounted.current) {
        setState(next);
        setTextInput(''); setNameInput('');
        setGroup('__all__');
        setManagerOpen(false);
        notify(`已解析并导入 ${next?.channels?.length || 0} 个频道`);
      }
    } catch (err) {
      notify(err?.message || '内容解析失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handlePickFile = async () => {
    if (working) return;
    setWorking(true);
    try {
      const res = await iptvCall('pickFile', { name: nameInput.trim() }, 0);
      if (!mounted.current) return;
      if (res?.cancelled) return;
      setState(res);
      setNameInput('');
      setGroup('__all__');
      setManagerOpen(false);
      notify(`已导入本地文件 · ${res?.channels?.length || 0} 个频道`);
    } catch (err) {
      notify(err?.message || '本地文件导入失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleSelectSource = async (sourceId) => {
    if (working) return;
    setWorking(true);
    try {
      const next = await iptvCall('selectSource', { sourceId }, 15000);
      if (mounted.current) { setState(next); setGroup('__all__'); setManagerOpen(false); }
    } catch (err) {
      notify(err?.message || '切换订阅失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleRenameSubmit = async (sourceId) => {
    const clean = renameText.trim();
    if (!clean || working) return;
    setWorking(true);
    try {
      const next = await iptvCall('rename', { sourceId, name: clean }, 10000);
      if (mounted.current) { setState(next); setRenamingId(''); notify('订阅名称已更新'); }
    } catch (err) {
      notify(err?.message || '重命名失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleRemove = async (sub) => {
    if (working) return;
    setWorking(true);
    try {
      const next = await iptvCall('remove', { sourceId: sub.id }, 10000);
      if (mounted.current) { setState(next); notify(`已删除订阅「${sub.name}」`); }
    } catch (err) {
      notify(err?.message || '删除订阅失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleGeoChange = async (nextProvince, nextIsp) => {
    setGeoProvinceDraft(nextProvince);
    setGeoIspDraft(nextIsp);
    try {
      const next = await iptvCall('saveGeoOverride', { province: nextProvince, isp: nextIsp }, 10000);
      if (mounted.current) {
        setState(next);
        if (nextProvince && nextIsp) {
          const ispLabel = ISP_OPTIONS.find(o => o.value === nextIsp)?.label || nextIsp;
          notify(`已锁定归属：${nextProvince} / ${ispLabel}`);
        } else if (!nextProvince && !nextIsp) {
          notify('已切回自动识别归属');
        }
      }
    } catch (err) {
      notify(err?.message || '归属设置保存失败');
    }
  };

  const handleAddPoolSource = async (event) => {
    event.preventDefault();
    const url = poolUrlInput.trim();
    if (!url || working) return;
    setWorking(true);
    try {
      const updated = [...autoSources, { name: poolNameInput.trim(), url }];
      const next = await iptvCall('saveAutoSources', { sources: updated }, 10000);
      if (mounted.current) {
        setState(next);
        setPoolNameInput('');
        setPoolUrlInput('');
        notify('已加入自动测速清单');
      }
    } catch (err) {
      notify(err?.message || '添加失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleRemovePoolSource = async (targetUrl) => {
    if (working) return;
    const remaining = autoSources.filter(s => s.url !== targetUrl);
    if (!remaining.length) {
      notify('至少保留 1 个自动源，或点「恢复默认 4 源」');
      return;
    }
    setWorking(true);
    try {
      const next = await iptvCall('saveAutoSources', { sources: remaining }, 10000);
      if (mounted.current) { setState(next); notify('已从自动源清单移除'); }
    } catch (err) {
      notify(err?.message || '移除失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleResetPool = async () => {
    if (working) return;
    setWorking(true);
    try {
      const next = await iptvCall('resetAutoSources', {}, 10000);
      if (mounted.current) { setState(next); notify('已恢复默认 4 个公开自动源'); }
    } catch (err) {
      notify(err?.message || '恢复默认清单失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  if (!supported) {
    return (
      <div className="iptv-empty">
        <span className="iptv-empty-icon"><Tv size={26} /></span>
        <h2>电视直播（IPTV）</h2>
        <p>请在 Android 手机或 Android TV 客户端中使用直播功能。</p>
      </div>
    );
  }

  if (managerOpen) {
    const pct = progressPercent(autoJob);
    const lockedLabel = autoConfig.geoProvince && autoConfig.geoIsp
      ? `${autoConfig.geoProvince}/${ISP_OPTIONS.find(o => o.value === autoConfig.geoIsp)?.label || autoConfig.geoIsp}`
      : '自动识别';
    return (
      <div className="iptv-manager">
        <div className="iptv-manager-head">
          <button type="button" className="back-button" style={{ margin: 0 }} onClick={() => setManagerOpen(false)}>
            <ChevronRight />返回直播
          </button>
          <h2>订阅源管理</h2>
        </div>

        <section className="iptv-auto-card" aria-label="默认源与智能测速">
          <div className="iptv-auto-head">
            <div className="iptv-auto-title-wrap">
              <Zap size={18} />
              <h3>智能测速精选</h3>
            </div>
            <span className="iptv-auto-tag">归属：{lockedLabel}</span>
          </div>
          <p className="iptv-auto-desc">
            聚合 {autoSources.length} 个公开源与 6 省运营商单播源，客户端测速剔除失效/IPv6 线路，同名频道按延迟保留最快 5 条线路（24h 缓存）。
          </p>

          {autoRunning ? (
            <div className="iptv-auto-progress" role="status">
              <div className="iptv-auto-progress-row">
                <span>{autoJob?.detail || '正在智能测速…'}</span>
                <span>{pct}%</span>
              </div>
              <div className="iptv-progress-track"><div className="iptv-progress-fill" style={{ width: `${pct}%` }} /></div>
            </div>
          ) : autoConfig.lastSummary ? (
            <p className="iptv-auto-summary">
              上次精选：{autoConfig.lastSummary}{autoConfig.lastRunAt ? ` · ${formatTime(autoConfig.lastRunAt)}` : ''}
            </p>
          ) : null}

          <div className="iptv-auto-actions">
            {autoRunning ? (
              <button type="button" className="button danger" onClick={handleCancelAuto}>停止测速</button>
            ) : (
              <>
                <button type="button" className="button primary" disabled={working || seeding} onClick={() => handleStartAuto(false)}>
                  <Zap size={15} />开始智能精选
                </button>
                {autoConfig.lastRunAt > 0 && (
                  <button type="button" className="button" disabled={working || seeding} onClick={() => handleStartAuto(true)}>
                    <RefreshCw size={14} />强制重测
                  </button>
                )}
              </>
            )}
            <button type="button" className="button" disabled={working || seeding} onClick={() => runStarterSeed(true)}>
              {seeding ? '正在恢复…' : '恢复默认精选源'}
            </button>
            <button type="button" className="button" aria-expanded={autoConfigOpen} onClick={() => setAutoConfigOpen(v => !v)}>
              <Settings size={14} />{autoConfigOpen ? '收起配置' : '归属与源清单'}
            </button>
          </div>

          {autoConfigOpen && (
            <div className="iptv-auto-config">
              <div className="iptv-geo-block">
                <div className="iptv-config-label">归属省运营商源（挂代理易误判时可手动锁定）</div>
                <div className="iptv-geo-row">
                  <select aria-label="归属省份" value={geoProvinceDraft} onChange={e => handleGeoChange(e.target.value, e.target.value ? (geoIspDraft || 'unicom') : '')}>
                    <option value="">省份：自动检测</option>
                    {provinces.map(p => <option key={p} value={p}>{p}</option>)}
                  </select>
                  <select aria-label="运营商" value={geoIspDraft} onChange={e => handleGeoChange(e.target.value ? geoProvinceDraft : '', e.target.value)}>
                    {ISP_OPTIONS.map(o => <option key={o.value} value={o.value}>{o.value ? `运营商：${o.label}` : '运营商：自动'}</option>)}
                  </select>
                </div>
                <p className="iptv-form-hint">已收录江苏、北京、山东、四川、新疆、贵州 HTTP 单播/OTT 源；不适用当前网络的线路会被测速自动淘汰。</p>
              </div>

              <div className="iptv-pool-block">
                <div className="iptv-config-head">
                  <span className="iptv-config-label">自动测速公开源清单（{autoSources.length}）</span>
                  {autoConfig.isCustomSources && (
                    <button type="button" className="iptv-link-btn" disabled={working} onClick={handleResetPool}>恢复默认 4 源</button>
                  )}
                </div>
                <div className="iptv-pool-list">
                  {autoSources.map(src => (
                    <div key={src.url} className="iptv-pool-row">
                      <span className="iptv-pool-info">
                        <strong>{src.name}</strong>
                        <span>{src.url}</span>
                      </span>
                      <button type="button" className="button danger" disabled={working || autoSources.length <= 1} onClick={() => handleRemovePoolSource(src.url)}>移除</button>
                    </div>
                  ))}
                </div>
                <form className="iptv-pool-add" onSubmit={handleAddPoolSource}>
                  <input type="text" maxLength={32} placeholder="名称（选填）" value={poolNameInput} onChange={e => setPoolNameInput(e.target.value)} disabled={working} />
                  <input type="url" required placeholder="https://.../playlist.m3u" value={poolUrlInput} onChange={e => setPoolUrlInput(e.target.value)} disabled={working} />
                  <button type="submit" className="button" disabled={working || !poolUrlInput.trim()}>加入</button>
                </form>
              </div>
            </div>
          )}
        </section>

        <section className="iptv-import-box" aria-label="手动导入直播源">
          <div className="iptv-import-tabs" role="group" aria-label="导入方式">
            <button type="button" aria-pressed={importTab === 'url'} onClick={() => setImportTab('url')}>M3U 订阅链接</button>
            <button type="button" aria-pressed={importTab === 'text'} onClick={() => setImportTab('text')}>粘贴内容</button>
            <button type="button" aria-pressed={importTab === 'file'} onClick={() => setImportTab('file')}>本地文件</button>
          </div>

          {importTab === 'url' && (
            <form className="iptv-form" onSubmit={handleAddUrl}>
              <label>
                订阅链接（支持 M3U / M3U8 / TXT，GitHub 源自动走镜像加速）
                <input type="url" required placeholder="https://example.com/live.m3u" value={urlInput} onChange={e => setUrlInput(e.target.value)} disabled={working} />
              </label>
              <label>
                订阅名称（选填）
                <input type="text" maxLength={40} placeholder="例如：家庭 IPTV / 央视卫视" value={nameInput} onChange={e => setNameInput(e.target.value)} disabled={working} />
              </label>
              <p className="iptv-form-hint">同名频道会自动聚合为多条线路，支持 http/https、IPv6 及内网 udpxy 直播源。</p>
              <div className="iptv-form-actions">
                <button type="submit" className="button primary" disabled={working || !urlInput.trim()}>{working ? '正在拉取解析…' : '导入订阅'}</button>
              </div>
            </form>
          )}

          {importTab === 'text' && (
            <form className="iptv-form" onSubmit={handleAddText}>
              <label>
                订阅名称（选填）
                <input type="text" maxLength={40} placeholder="例如：自建频道表" value={nameInput} onChange={e => setNameInput(e.target.value)} disabled={working} />
              </label>
              <label>
                粘贴 M3U 或 TXT 频道内容
                <textarea required placeholder={"#EXTM3U\n#EXTINF:-1 group-title=\"央视\",CCTV-1\nhttp://..."} value={textInput} onChange={e => setTextInput(e.target.value)} disabled={working} />
              </label>
              <div className="iptv-form-actions">
                <button type="submit" className="button primary" disabled={working || !textInput.trim()}>{working ? '正在解析…' : '解析并导入'}</button>
              </div>
            </form>
          )}

          {importTab === 'file' && (
            <div className="iptv-form">
              <label>
                订阅名称（选填，留空默认取文件名）
                <input type="text" maxLength={40} placeholder="留空自动使用文件名" value={nameInput} onChange={e => setNameInput(e.target.value)} disabled={working} />
              </label>
              <p className="iptv-form-hint">通过系统文件选择器读取本机 .m3u / .m3u8 / .txt 文件（最大 4 MB），无需额外存储权限。</p>
              <div className="iptv-form-actions">
                <button type="button" className="button primary" disabled={working} onClick={handlePickFile}>
                  <Folder size={17} />{working ? '正在读取…' : '选择本地 M3U / TXT 文件'}
                </button>
              </div>
            </div>
          )}
        </section>

        {!!subscriptions.length && (
          <section className="iptv-sub-list" aria-label="已保存订阅">
            {subscriptions.map(sub => {
              const isActive = sub.id === activeSourceId;
              const isRenaming = renamingId === sub.id;
              const kindLabel = sub.kind === 'auto' ? '智能测速' : sub.kind === 'url' ? '在线订阅' : sub.kind === 'file' ? '本地文件' : '文本导入';
              return (
                <article key={sub.id} className={`iptv-sub-row${isActive ? ' active' : ''}`}>
                  <div className="iptv-sub-top">
                    <span className="iptv-sub-title">{sub.name}</span>
                    {isActive && <span className="iptv-sub-badge">当前使用</span>}
                  </div>
                  <p className="iptv-sub-meta">
                    {sub.channelCount} 个频道 · {sub.groupCount} 个分组 · {kindLabel}
                    {sub.updatedAt ? ` · 更新于 ${formatTime(sub.updatedAt)}` : ''}
                  </p>
                  {isRenaming ? (
                    <div className="iptv-rename-row">
                      <input type="text" maxLength={40} value={renameText} onChange={e => setRenameText(e.target.value)} autoFocus />
                      <button type="button" className="button primary" disabled={working} onClick={() => handleRenameSubmit(sub.id)}>保存</button>
                      <button type="button" className="button" onClick={() => setRenamingId('')}>取消</button>
                    </div>
                  ) : (
                    <div className="iptv-sub-actions">
                      {!isActive && <button type="button" className="button primary" disabled={working} onClick={() => handleSelectSource(sub.id)}>切换使用</button>}
                      {(sub.kind === 'url' || sub.kind === 'auto') && (
                        <button type="button" className="button" disabled={working || (sub.kind === 'auto' && autoRunning)} onClick={() => handleRefresh(sub)}>
                          <RefreshCw size={15} />{sub.kind === 'auto' ? '重新测速' : '刷新'}
                        </button>
                      )}
                      <button type="button" className="button" disabled={working} onClick={() => { setRenamingId(sub.id); setRenameText(sub.name); }}><Edit3 size={15} />重命名</button>
                      <button type="button" className="button danger" disabled={working} onClick={() => handleRemove(sub)}><Trash2 size={15} />删除</button>
                    </div>
                  )}
                </article>
              );
            })}
          </section>
        )}
      </div>
    );
  }

  return (
    <div className="iptv-page">
      <h1 className="visually-hidden">电视直播</h1>

      {busy && !state ? (
        <div className="state-panel" role="status"><Tv size={28} /><h2>正在读取直播频道…</h2></div>
      ) : error && !subscriptions.length ? (
        <div className="state-panel error-state" role="alert">
          <h2>直播数据读取失败</h2>
          <p>{error}</p>
          <button type="button" className="button" onClick={() => loadState()}><RefreshCw size={16} />重试</button>
        </div>
      ) : !subscriptions.length ? (
        <div className="iptv-empty">
          <span className="iptv-empty-icon"><Tv size={28} /></span>
          {seeding ? (
            <>
              <h2>正在加载默认精选直播源…</h2>
              <p>首次进入正在拉取 vbskycn 精选频道表，几秒后即可直接观看；也可以手动导入你自己的 M3U 订阅。</p>
              <div className="iptv-empty-actions">
                <button type="button" className="button" onClick={() => { setImportTab('url'); setManagerOpen(true); }}>
                  手动导入订阅
                </button>
              </div>
            </>
          ) : autoRunning ? (
            <>
              <h2>正在智能测速筛选频道…</h2>
              <p>{autoJob?.detail || '正在拉取公开源与归属省源并测速…'}</p>
              <div className="iptv-progress-track" style={{ width: '100%' }}>
                <div className="iptv-progress-fill" style={{ width: `${progressPercent(autoJob)}%` }} />
              </div>
              <div className="iptv-empty-actions">
                <button type="button" className="button danger" onClick={handleCancelAuto}>停止测速</button>
                <button type="button" className="button" onClick={() => setManagerOpen(true)}>源管理</button>
              </div>
            </>
          ) : (
            <>
              <h2>{seedError ? '默认直播源暂未加载成功' : '开始使用电视直播'}</h2>
              <p>{seedError || `一键加载默认精选源，或启用智能测速聚合 4 个公开源与 6 省运营商源；支持本机播放、遥控器换台${isTv ? '' : '及手机 DLNA / 浏览器投屏'}。`}</p>
              <div className="iptv-empty-actions">
                <button type="button" className="button primary" onClick={() => runStarterSeed(true)}>
                  <RefreshCw size={16} />加载默认精选源
                </button>
                <button type="button" className="button" onClick={() => handleStartAuto(false)}>
                  <Zap size={16} />智能测速精选
                </button>
                <button type="button" className="button" onClick={() => { setImportTab('url'); setManagerOpen(true); }}>
                  <Plus size={16} />自定义订阅
                </button>
              </div>
            </>
          )}
        </div>
      ) : (
        <>
          <div className="iptv-topbar">
            <button type="button" className="iptv-source-pill" onClick={() => setManagerOpen(true)} aria-label="切换或管理直播订阅源">
              <Tv size={17} />
              <span className="iptv-source-pill-name">{activeSub?.name || '直播订阅'}</span>
              <span className="iptv-source-pill-meta">{channels.length} 台 ▾</span>
            </button>
            <div className="iptv-top-actions">
              <button type="button" className="iptv-icon-btn" aria-pressed={searchOpen} aria-label="搜索频道" onClick={() => { setSearchOpen(v => !v); if (searchOpen) setQuery(''); }}>
                <Search size={17} />{isTv && <span>搜索</span>}
              </button>
              {(activeSub?.kind === 'url' || activeSub?.kind === 'auto') && (
                <button type="button" className="iptv-icon-btn" disabled={working || (activeSub?.kind === 'auto' && autoRunning)} aria-label="刷新当前订阅" onClick={() => handleRefresh(activeSub)}>
                  <RefreshCw size={17} />{isTv && <span>刷新</span>}
                </button>
              )}
              <button type="button" className="iptv-icon-btn primary" onClick={() => { setImportTab('url'); setManagerOpen(true); }}>
                <Plus size={16} /><span>订阅</span>
              </button>
            </div>
          </div>

          {autoRunning && (
            <div className="iptv-progress-banner" role="status">
              <div className="iptv-progress-banner-body">
                <div className="iptv-progress-banner-text">
                  <Zap size={14} />
                  <span>{autoJob?.detail || '正在后台智能测速…'}</span>
                </div>
                <div className="iptv-progress-track"><div className="iptv-progress-fill" style={{ width: `${progressPercent(autoJob)}%` }} /></div>
              </div>
              <button type="button" className="iptv-progress-stop" onClick={handleCancelAuto}>停止</button>
            </div>
          )}

          {searchOpen && (
            <div className="iptv-search-bar">
              <input ref={searchInputRef} type="search" value={query} onChange={e => setQuery(e.target.value)} placeholder="输入频道名或分组，如 CCTV / 卫视…" aria-label="搜索直播频道" />
              {query && <button type="button" className="iptv-search-clear" onClick={() => setQuery('')}>清除</button>}
            </div>
          )}

          {lastWatched && !query && (
            <button type="button" className="iptv-resume" onClick={() => openChannel(lastWatched.sourceId, lastWatched.channelId, lastWatched.group || '__all__', lastWatched.lineIndex || 0)}>
              <span className="iptv-resume-dot" aria-hidden="true" />
              <span className="iptv-resume-body">
                <span className="iptv-resume-title">继续看上次 · {lastWatched.name}</span>
                <span className="iptv-resume-sub">{lastWatched.group || '直播'}{lastWatched.lineCount > 1 ? ` · 线路 ${(lastWatched.lineIndex || 0) + 1}/${lastWatched.lineCount}` : ''}</span>
              </span>
              <span className="iptv-resume-go"><Play size={14} /></span>
            </button>
          )}

          {!query && (
            <div className="category-tabs iptv-groups" role="group" aria-label="频道分组">
              <button type="button" aria-pressed={group === '__fav__'} onClick={() => setGroup('__fav__')}>收藏{favCount > 0 ? ` (${favCount})` : ''}</button>
              {recent.some(r => r.sourceId === activeSourceId) && (
                <button type="button" aria-pressed={group === '__recent__'} onClick={() => setGroup('__recent__')}>常看</button>
              )}
              <button type="button" aria-pressed={group === '__all__'} onClick={() => setGroup('__all__')}>全部 ({channels.length})</button>
              {groups.map(g => (
                <button key={g} type="button" aria-pressed={group === g} onClick={() => setGroup(g)}>{g}</button>
              ))}
            </div>
          )}

          <div className="iptv-count-bar">
            <span>{query ? `匹配「${query}」共 ${filteredChannels.length} 个频道` : group === '__fav__' ? `收藏频道 · ${filteredChannels.length} 个` : group === '__recent__' ? `最近常看 · ${filteredChannels.length} 个` : `${group === '__all__' ? '全部频道' : group} · ${filteredChannels.length} 个`}</span>
            {activeSub?.updatedAt > 0 && <span>更新 {formatTime(activeSub.updatedAt)}</span>}
          </div>

          {!filteredChannels.length ? (
            <div className="state-panel">
              <Tv size={26} />
              <h2>{query ? '没有匹配的频道' : group === '__fav__' ? '还没有收藏频道' : '该分组暂无频道'}</h2>
              <p>{query ? '换个关键词试试，例如 CCTV 或 卫视。' : group === '__fav__' ? '点频道卡片右侧的星标即可收藏常看电视频道。' : '可切换到其他分组或刷新订阅源。'}</p>
            </div>
          ) : (
            <>
              <div className="iptv-grid" role="list" aria-label="频道列表">
                {visibleChannels.map(ch => {
                  const isFav = favSet.has(ch.name.trim().toLowerCase());
                  const showGroup = query || group === '__all__' || group === '__fav__' || group === '__recent__';
                  const playGroup = (query || group === '__all__' || group === '__fav__' || group === '__recent__') ? group : ch.group;
                  const metaParts = [];
                  if (showGroup && ch.group) metaParts.push(ch.group);
                  if (ch.lineCount > 1) metaParts.push(`${ch.lineCount} 线路`);
                  const metaText = metaParts.join(' · ') || '直播';
                  return (
                    <div
                      key={ch.id}
                      role="button"
                      tabIndex={0}
                      className="iptv-card"
                      aria-label={`播放 ${ch.name}`}
                      onClick={e => { if (e.target.closest('.iptv-fav-btn')) return; openChannel(activeSourceId, ch.id, playGroup, 0); }}
                      onKeyDown={e => { if ((e.key !== 'Enter' && e.key !== ' ') || e.target.closest('.iptv-fav-btn')) return; e.preventDefault(); openChannel(activeSourceId, ch.id, playGroup, 0); }}
                    >
                      <ChannelLogo logo={ch.logo} name={ch.name} />
                      <span className="iptv-card-body">
                        <span className="iptv-card-name">{ch.name}</span>
                        <span className="iptv-card-meta">{metaText}</span>
                      </span>
                      <button type="button" className="iptv-fav-btn" aria-pressed={isFav} aria-label={isFav ? `取消收藏 ${ch.name}` : `收藏 ${ch.name}`} onClick={e => toggleFav(e, ch)}>
                        <Star size={15} />
                      </button>
                    </div>
                  );
                })}
              </div>

              {filteredChannels.length > visibleChannels.length && (
                <div className="iptv-more">
                  <button type="button" className="button" onClick={() => setLimit(v => v + PAGE_STEP)}>
                    加载更多频道（剩余 {filteredChannels.length - visibleChannels.length} 个）
                  </button>
                </div>
              )}
            </>
          )}
        </>
      )}
    </div>
  );
}
