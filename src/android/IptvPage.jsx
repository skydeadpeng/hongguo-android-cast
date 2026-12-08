import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { Tv, Search, RefreshCw, Plus, Star, ChevronRight, Folder, Trash2, Edit3, Play, Zap, Settings, Check, X } from '../components/icons.jsx';
import { hasAndroidIptv, iptvCall, subscribeAutoProgress } from './iptv-bridge.mjs';
import TvSelect from './TvSelect.jsx';
import './iptv.css';

const PAGE_STEP = 120;
let iptvAutoPlayDoneInSession = false;
const PALETTE = ['#d9534f', '#2f7ed8', '#2a9d8f', '#d97706', '#7c5cbf', '#0f766e', '#c2410c', '#3b82f6'];
const ISP_OPTIONS = [
  { value: '', label: '自动识别' },
  { value: 'telecom', label: '电信' },
  { value: 'unicom', label: '联通' },
  { value: 'mobile', label: '移动' },
  { value: 'broadcast', label: '广电' },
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
  const [showManualImport, setShowManualImport] = useState(() => !isTv);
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
  const [provinceOnlyDraft, setProvinceOnlyDraft] = useState(true);
  const [epgEnabledDraft, setEpgEnabledDraft] = useState(true);
  const [epgUrlDraft, setEpgUrlDraft] = useState('');
  const [epgMap, setEpgMap] = useState({});
  const [autoPlayLastDraft, setAutoPlayLastDraft] = useState(false);
  const [bootToLiveDraft, setBootToLiveDraft] = useState(false);
  const [loudnessBoostDraft, setLoudnessBoostDraft] = useState(false);
  const [provinceLoading, setProvinceLoading] = useState(false);
  const [manageMode, setManageMode] = useState(false);
  const [selectedIds, setSelectedIds] = useState(() => new Set());
  const [confirmDeleteGroup, setConfirmDeleteGroup] = useState('');
  const [trashOpen, setTrashOpen] = useState(false);
  const [trashTab, setTrashTab] = useState('channels');
  const [trashQuery, setTrashQuery] = useState('');
  const [trashGroup, setTrashGroup] = useState('__all__');
  const [lineModal, setLineModal] = useState(null);
  const mounted = useRef(true);
  const searchInputRef = useRef(null);
  const lineModalTriggerRef = useRef(null);
  const lineModalCloseRef = useRef(null);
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
      setProvinceOnlyDraft(next?.autoConfig?.provinceOnly ?? true);
      setError('');
      const hasSubs = Array.isArray(next?.subscriptions) && next.subscriptions.length > 0;
      if (!hasSubs && !next?.bootstrapped && !autoSeedAttempted.current) {
        autoSeedAttempted.current = true;
        runStarterSeed(false);
      } else if (!silent && (next?.autoPlayLast || next?.bootToLive) && !iptvAutoPlayDoneInSession) {
        if (next?.lastWatched?.sourceId && next?.lastWatched?.channelId) {
          const subExists = hasSubs && next.subscriptions.some(s => s.id === next.lastWatched.sourceId);
          if (subExists) {
            iptvAutoPlayDoneInSession = true;
            iptvCall('playChannel', {
              sourceId: next.lastWatched.sourceId,
              channelId: next.lastWatched.channelId,
              group: next.lastWatched.group || '__all__',
              lineIndex: Number.isFinite(Number(next.lastWatched.lineIndex)) ? Number(next.lastWatched.lineIndex) : -1,
            }, 10000).catch(() => {});
          }
        } else if (next?.bootToLive && next?.activeSourceId && Array.isArray(next?.channels) && next.channels.length > 0) {
          iptvAutoPlayDoneInSession = true;
          iptvCall('playChannel', {
            sourceId: next.activeSourceId,
            channelId: next.channels[0].id,
            group: '__all__',
            lineIndex: -1,
          }, 10000).catch(() => {});
        }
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

  const closeLineModal = useCallback(() => {
    setLineModal(null);
    requestAnimationFrame(() => {
      if (lineModalTriggerRef.current?.isConnected) {
        lineModalTriggerRef.current.focus();
      }
    });
  }, []);

  useEffect(() => {
    if (!lineModal) return undefined;
    const focusTimer = requestAnimationFrame(() => {
      if (lineModalCloseRef.current?.isConnected) lineModalCloseRef.current.focus();
    });
    const onDialogBack = (event) => {
      event.preventDefault();
      closeLineModal();
    };
    const onKeyDown = (event) => {
      if (event.key === 'Escape' || event.key === 'GoBack' || event.key === 'BrowserBack') {
        event.preventDefault();
        event.stopPropagation();
        closeLineModal();
      }
    };
    window.addEventListener('tvdialogback', onDialogBack);
    document.addEventListener('keydown', onKeyDown, true);
    return () => {
      cancelAnimationFrame(focusTimer);
      window.removeEventListener('tvdialogback', onDialogBack);
      document.removeEventListener('keydown', onKeyDown, true);
    };
  }, [lineModal, closeLineModal]);

  useEffect(() => {
    const onBack = (event) => {
      if (lineModal) { closeLineModal(); event.preventDefault(); return; }
      if (renamingId) { setRenamingId(''); event.preventDefault(); return; }
      if (autoConfigOpen) { setAutoConfigOpen(false); event.preventDefault(); return; }
      if (managerOpen) { setManagerOpen(false); event.preventDefault(); return; }
      if (trashOpen) { setTrashOpen(false); setTrashQuery(''); setTrashGroup('__all__'); event.preventDefault(); return; }
      if (manageMode) { setManageMode(false); setSelectedIds(new Set()); setConfirmDeleteGroup(''); event.preventDefault(); return; }
      if (searchOpen) { setSearchOpen(false); setQuery(''); event.preventDefault(); return; }
    };
    window.addEventListener('iptvback', onBack);
    return () => window.removeEventListener('iptvback', onBack);
  }, [lineModal, closeLineModal, managerOpen, autoConfigOpen, trashOpen, manageMode, searchOpen, renamingId]);

  useEffect(() => {
    if (searchOpen) setTimeout(() => searchInputRef.current?.focus(), 0);
  }, [searchOpen]);

  const subscriptions = state?.subscriptions || [];
  const activeSourceId = state?.activeSourceId || '';
  const activeSub = useMemo(() => subscriptions.find(s => s.id === activeSourceId) || null, [subscriptions, activeSourceId]);
  const channels = state?.channels || [];
  const groups = state?.groups || [];
  const hiddenChannels = state?.hiddenChannels || [];
  const hiddenCount = hiddenChannels.length;
  const blockedLines = state?.blockedLines || [];
  const blockedLineCount = blockedLines.length;
  const totalTrashCount = hiddenCount + blockedLineCount;
  const favSet = useMemo(() => new Set((state?.favorites || []).map(v => String(v).trim().toLowerCase())), [state?.favorites]);
  const recent = state?.recent || [];
  const lastWatched = state?.lastWatched || null;
  const autoConfig = state?.autoConfig || {};
  const autoSources = autoConfig.sources || [];
  const provinces = autoConfig.provinces || [];
  const provinceIsps = autoConfig.provinceIsps || {};
  const autoRunning = Boolean(autoJob?.running);

  useEffect(() => { setLimit(PAGE_STEP); }, [group, query, activeSourceId]);
  useEffect(() => {
    setManageMode(false);
    setSelectedIds(new Set());
    setConfirmDeleteGroup('');
    setTrashOpen(false);
    setTrashQuery('');
    setTrashGroup('__all__');
    setLineModal(null);
  }, [activeSourceId]);
  useEffect(() => { setConfirmDeleteGroup(''); }, [group, query, manageMode]);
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

  const validSelectedIds = useMemo(() => {
    if (!selectedIds.size) return [];
    const out = [];
    for (const id of selectedIds) {
      if (channelById.has(id)) out.push(id);
    }
    return out;
  }, [selectedIds, channelById]);

  const hiddenGroups = useMemo(() => {
    const set = new Set();
    for (const ch of hiddenChannels) {
      if (ch.group) set.add(ch.group);
    }
    return [...set];
  }, [hiddenChannels]);

  useEffect(() => {
    if (trashGroup !== '__all__' && !hiddenGroups.includes(trashGroup)) {
      setTrashGroup('__all__');
    }
  }, [hiddenGroups, trashGroup]);

  const filteredHiddenChannels = useMemo(() => {
    const needle = trashQuery.trim().toLowerCase();
    return hiddenChannels.filter(ch => {
      if (trashGroup !== '__all__' && ch.group !== trashGroup) return false;
      if (!needle) return true;
      return ch.name.toLowerCase().includes(needle) || (ch.group || '').toLowerCase().includes(needle);
    });
  }, [hiddenChannels, trashGroup, trashQuery]);

  const filteredBlockedLines = useMemo(() => {
    const needle = trashQuery.trim().toLowerCase();
    if (!needle) return blockedLines;
    return blockedLines.filter(line => (
      (line.channelName || '').toLowerCase().includes(needle)
      || (line.label || '').toLowerCase().includes(needle)
      || (line.host || '').toLowerCase().includes(needle)
      || (line.url || '').toLowerCase().includes(needle)
    ));
  }, [blockedLines, trashQuery]);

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

  useEffect(() => {
    if (!hasAndroidIptv() || state?.epgEnabled === false || !activeSourceId || !visibleChannels.length) return;
    let cancelled = false;
    const sample = visibleChannels.slice(0, 60).map(ch => ({ id: ch.id, name: ch.name, tvgId: ch.tvgId || '' }));
    const timer = setTimeout(() => {
      iptvCall('getChannelEpgBatch', { sourceId: activeSourceId, channels: sample }, 15000)
        .then(res => {
          if (cancelled || !mounted.current) return;
          const items = res && typeof res.items === 'object' ? res.items : null;
          if (items && Object.keys(items).length) {
            setEpgMap(prev => ({ ...prev, ...items }));
          }
        })
        .catch(() => {});
    }, 280);
    return () => { cancelled = true; clearTimeout(timer); };
  }, [activeSourceId, state?.epgEnabled, state?.epgUrl, visibleChannels]);

  const openChannel = async (sourceId, channelId, groupName, lineIndex = -1) => {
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
    } catch (err) {
      notify(err?.message || '收藏更新失败');
    }
  };

  const toggleSelectChannel = (channelId) => {
    setSelectedIds(prev => {
      const next = new Set(prev);
      if (next.has(channelId)) next.delete(channelId);
      else next.add(channelId);
      return next;
    });
  };

  const toggleSelectCurrent = () => {
    if (!filteredChannels.length) return;
    const allSelected = filteredChannels.every(ch => selectedIds.has(ch.id));
    setSelectedIds(prev => {
      const next = new Set(prev);
      if (allSelected) {
        for (const ch of filteredChannels) next.delete(ch.id);
      } else {
        for (const ch of filteredChannels) next.add(ch.id);
      }
      return next;
    });
  };

  const handleHideChannels = async (channelIds, label) => {
    if (!activeSourceId || !channelIds.length || working) return;
    setWorking(true);
    try {
      const next = await iptvCall('hideChannels', { sourceId: activeSourceId, channelIds }, 15000);
      if (!mounted.current) return;
      setState(next);
      setSelectedIds(prev => {
        const out = new Set(prev);
        for (const id of channelIds) out.delete(id);
        return out;
      });
      setConfirmDeleteGroup('');
      notify(label || `已删除 ${channelIds.length} 个频道，可在「已删」中恢复`);
    } catch (err) {
      if (mounted.current) notify(err?.message || '删除频道失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleHideGroup = async (groupName, count) => {
    if (!activeSourceId || !groupName || working) return;
    if (confirmDeleteGroup !== groupName) {
      setConfirmDeleteGroup(groupName);
      return;
    }
    setWorking(true);
    try {
      const next = await iptvCall('hideChannels', { sourceId: activeSourceId, group: groupName }, 15000);
      if (!mounted.current) return;
      setState(next);
      setSelectedIds(new Set());
      setConfirmDeleteGroup('');
      notify(`已删除「${groupName}」整组（${count} 个频道），可在「已删」中恢复`);
    } catch (err) {
      if (mounted.current) notify(err?.message || '删除分组失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleRestoreChannels = async (channelIds, label) => {
    if (!activeSourceId || !channelIds.length || working) return;
    setWorking(true);
    try {
      const next = await iptvCall('restoreChannels', { sourceId: activeSourceId, channelIds }, 15000);
      if (!mounted.current) return;
      setState(next);
      if (!(next?.hiddenChannels?.length) && !(next?.blockedLines?.length)) {
        setTrashOpen(false);
        setTrashQuery('');
        setTrashGroup('__all__');
      } else if (!(next?.hiddenChannels?.length) && (next?.blockedLines?.length)) {
        setTrashTab('lines');
      }
      notify(label || `已恢复 ${channelIds.length} 个频道`);
    } catch (err) {
      if (mounted.current) notify(err?.message || '恢复频道失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleRestoreAll = async () => {
    if (!activeSourceId || working) return;
    setWorking(true);
    try {
      const next = await iptvCall('restoreChannels', { sourceId: activeSourceId, all: true }, 15000);
      if (!mounted.current) return;
      setState(next);
      if (!(next?.blockedLines?.length)) {
        setTrashOpen(false);
        setTrashQuery('');
        setTrashGroup('__all__');
      } else {
        setTrashTab('lines');
      }
      notify('已恢复当前源的全部已删频道');
    } catch (err) {
      if (mounted.current) notify(err?.message || '恢复全部频道失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const openLineModal = async (ch, playGroup, triggerEl) => {
    if (!activeSourceId || !ch?.id) return;
    lineModalTriggerRef.current = triggerEl || document.activeElement;
    setLineModal({
      channelId: ch.id,
      name: ch.name,
      group: ch.group || '',
      playGroup: playGroup || '__all__',
      loading: true,
      error: '',
      lines: [],
    });
    try {
      const res = await iptvCall('getChannelLines', { sourceId: activeSourceId, channelId: ch.id }, 15000);
      if (!mounted.current) return;
      setLineModal(prev => (prev && prev.channelId === ch.id
        ? { ...prev, loading: false, error: '', lines: Array.isArray(res?.lines) ? res.lines : [] }
        : prev));
    } catch (err) {
      if (!mounted.current) return;
      setLineModal(prev => (prev && prev.channelId === ch.id
        ? { ...prev, loading: false, error: err?.message || '读取频道线路失败' }
        : prev));
    }
  };

  const handleBlockLine = async (line) => {
    if (!activeSourceId || !line?.url || working || !lineModal) return;
    const chId = lineModal.channelId;
    const chName = lineModal.name;
    setWorking(true);
    try {
      const next = await iptvCall('blockLines', {
        sourceId: activeSourceId,
        urls: [line.url],
        channelName: chName,
        label: line.label || '',
      }, 15000);
      if (!mounted.current) return;
      setState(next);
      const remaining = (lineModal.lines || [])
        .filter(item => item.url !== line.url)
        .map((item, idx) => ({ ...item, index: idx }));
      if (remaining.length === 0) {
        closeLineModal();
        notify(`已删除「${chName}」最后一条线路并隐藏该频道，可在「已删 → 已删线路」中恢复`);
      } else {
        setLineModal(prev => (prev && prev.channelId === chId ? { ...prev, lines: remaining } : prev));
        notify(`已删除污染线路（剩余 ${remaining.length} 条），刷新后仍保持屏蔽`);
      }
    } catch (err) {
      if (mounted.current) notify(err?.message || '删除线路失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleRestoreLines = async (urls, label) => {
    if (!urls.length || working) return;
    setWorking(true);
    try {
      const next = await iptvCall('restoreLines', { urls }, 15000);
      if (!mounted.current) return;
      setState(next);
      if (!(next?.hiddenChannels?.length) && !(next?.blockedLines?.length)) {
        setTrashOpen(false);
        setTrashQuery('');
        setTrashGroup('__all__');
      } else if (!(next?.blockedLines?.length) && (next?.hiddenChannels?.length)) {
        setTrashTab('channels');
      }
      notify(label || `已恢复 ${urls.length} 条线路`);
    } catch (err) {
      if (mounted.current) notify(err?.message || '恢复线路失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleRestoreAllLines = async () => {
    if (working || !blockedLineCount) return;
    setWorking(true);
    try {
      const next = await iptvCall('restoreLines', { all: true }, 15000);
      if (!mounted.current) return;
      setState(next);
      if (!(next?.hiddenChannels?.length)) {
        setTrashOpen(false);
        setTrashQuery('');
        setTrashGroup('__all__');
      } else {
        setTrashTab('channels');
      }
      notify('已恢复全部已删线路');
    } catch (err) {
      if (mounted.current) notify(err?.message || '恢复全部线路失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleStartAuto = async (forceReprobe = false) => {
    if (autoRunning) return;
    try {
      const res = await iptvCall('startAutoFetch', { forceReprobe }, 10000);
      if (!mounted.current) return;
      if (res?.autoJob) setAutoJob(res.autoJob);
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
      if (mounted.current) setState(next);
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
      if (mounted.current) { setState(next); setRenamingId(''); }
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
      if (mounted.current) setState(next);
    } catch (err) {
      notify(err?.message || '删除订阅失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleGeoChange = async (nextProvince, nextIsp, nextProvinceOnly = provinceOnlyDraft) => {
    setGeoProvinceDraft(nextProvince);
    setGeoIspDraft(nextIsp);
    setProvinceOnlyDraft(nextProvinceOnly);
    try {
      const next = await iptvCall('saveGeoOverride', { province: nextProvince, isp: nextIsp, provinceOnly: nextProvinceOnly }, 10000);
      if (mounted.current) {
        setState(next);
        setProvinceOnlyDraft(next?.autoConfig?.provinceOnly ?? true);
      }
    } catch (err) {
      notify(err?.message || '归属设置保存失败');
    }
  };

  const handleLoadProvinceDirect = async () => {
    if (!geoProvinceDraft || !geoIspDraft || working || provinceLoading || autoRunning) return;
    const ispLabel = ISP_OPTIONS.find(o => o.value === geoIspDraft)?.label || geoIspDraft;
    setProvinceLoading(true);
    try {
      const next = await iptvCall('loadProvinceDirect', { province: geoProvinceDraft, isp: geoIspDraft }, 40000);
      if (!mounted.current) return;
      setState(next);
      setAutoJob(next?.autoJob || null);
      setProvinceOnlyDraft(next?.autoConfig?.provinceOnly ?? true);
      setGroup('__all__');
      setManagerOpen(false);
      notify(`已切换 ${geoProvinceDraft}${ispLabel} IPTV · ${next?.channels?.length || 0} 台`);
    } catch (err) {
      if (mounted.current) notify(err?.message || '省级 IPTV 加载失败');
    } finally {
      if (mounted.current) setProvinceLoading(false);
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
      notify('至少保留 1 个自动源');
      return;
    }
    setWorking(true);
    try {
      const next = await iptvCall('saveAutoSources', { sources: remaining }, 10000);
      if (mounted.current) setState(next);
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
      if (mounted.current) setState(next);
    } catch (err) {
      notify(err?.message || '恢复默认清单失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  useEffect(() => {
    setEpgEnabledDraft(state?.epgEnabled !== false);
    setEpgUrlDraft(state?.epgUrl || '');
    setAutoPlayLastDraft(state?.autoPlayLast === true);
    setBootToLiveDraft(state?.bootToLive === true);
    setLoudnessBoostDraft(state?.loudnessBoost === true);
  }, [state?.epgEnabled, state?.epgUrl, state?.autoPlayLast, state?.bootToLive, state?.loudnessBoost]);

  const handleSavePlaybackPrefs = async (patch, noticeMsg) => {
    if (working) return;
    setWorking(true);
    try {
      const payload = {
        autoPlayLast: patch.autoPlayLast !== undefined ? !!patch.autoPlayLast : !!autoPlayLastDraft,
        bootToLive: patch.bootToLive !== undefined ? !!patch.bootToLive : !!bootToLiveDraft,
        loudnessBoost: patch.loudnessBoost !== undefined ? !!patch.loudnessBoost : !!loudnessBoostDraft,
      };
      const next = await iptvCall('savePlaybackPrefs', payload, 10000);
      if (mounted.current) {
        setState(next);
        if (noticeMsg) notify(noticeMsg);
      }
    } catch (err) {
      notify(err?.message || '直播偏好保存失败');
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  const handleSaveEpg = async (nextEnabled = epgEnabledDraft, nextUrl = epgUrlDraft) => {
    if (working) return;
    setWorking(true);
    try {
      const next = await iptvCall('saveEpgConfig', { enabled: !!nextEnabled, url: String(nextUrl || '').trim() }, 10000);
      if (mounted.current) {
        setState(next);
        setEpgMap({});
        notify(nextEnabled ? '电子节目单（EPG）配置已保存' : '已关闭电子节目单（EPG）');
      }
    } catch (err) {
      notify(err?.message || 'EPG 保存失败');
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
    const registryMeta = autoConfig.registryMeta || {};
    const hasLockedProvince = Boolean(geoProvinceDraft && geoIspDraft);
    const lockedIspLabel = ISP_OPTIONS.find(o => o.value === geoIspDraft)?.label || geoIspDraft;
    const lockedLabel = hasLockedProvince
      ? `${geoProvinceDraft}/${lockedIspLabel}${provinceOnlyDraft ? ' · 仅省源' : ''}`
      : '自动识别';
    const showPublicPool = !hasLockedProvince || !provinceOnlyDraft;
    const availIsps = geoProvinceDraft && Array.isArray(provinceIsps[geoProvinceDraft]) ? provinceIsps[geoProvinceDraft] : null;
    const provinceUnavailable = Boolean(geoProvinceDraft && availIsps && availIsps.length === 0);
    const ispFallbackMode = Boolean(hasLockedProvince && availIsps && availIsps.length > 0 && !availIsps.includes(geoIspDraft));
    const availIspLabels = availIsps ? availIsps.map(v => ISP_OPTIONS.find(o => o.value === v)?.label || v).join('/') : '';
    const pickProvinceIsp = (nextProvince) => {
      if (!nextProvince) return '';
      const list = Array.isArray(provinceIsps[nextProvince]) ? provinceIsps[nextProvince] : [];
      if (geoIspDraft && list.includes(geoIspDraft)) return geoIspDraft;
      if (list.length > 0) return list[0];
      return geoIspDraft || 'telecom';
    };
    return (
      <div className="iptv-manager">
        <div className="iptv-manager-head">
          <button type="button" className="back-button" style={{ margin: 0 }} onClick={() => setManagerOpen(false)}>
            <ChevronRight />返回直播
          </button>
          <h2>订阅源管理</h2>
        </div>

        <section className="iptv-auto-card" aria-label="省级 IPTV 与智能测速">
          <div className="iptv-auto-head">
            <div className="iptv-auto-title-wrap">
              <Zap size={18} />
              <h3>{hasLockedProvince ? '省级 IPTV（直连秒开）' : '省级 IPTV / 智能测速'}</h3>
            </div>
            <span className="iptv-auto-tag">{lockedLabel}</span>
          </div>

          <div className="iptv-geo-block">
            <div className="iptv-geo-row">
              <TvSelect
                isTv={isTv}
                ariaLabel="归属省份"
                title="选择归属省份"
                columns="grid"
                value={geoProvinceDraft}
                disabled={working || provinceLoading || autoRunning}
                onChange={nextProv => handleGeoChange(nextProv, pickProvinceIsp(nextProv), provinceOnlyDraft)}
                options={[
                  {
                    value: '',
                    label: '自动检测（使用公开源）',
                    optionLabel: '省份：自动检测（使用公开源）',
                    triggerLabel: '省份：自动检测（使用公开源）',
                    pinned: true,
                  },
                  ...provinces.map(p => {
                    const list = provinceIsps[p];
                    const missing = Array.isArray(list) && list.length === 0;
                    return {
                      value: p,
                      label: p,
                      note: missing ? '暂未收录' : '',
                      muted: missing,
                      optionLabel: missing ? `${p}（暂未收录）` : p,
                      triggerLabel: missing ? `省份：${p}（暂未收录）` : `省份：${p}`,
                    };
                  }),
                ]}
              />
              <TvSelect
                isTv={isTv}
                ariaLabel="运营商"
                title="选择运营商"
                columns="list"
                value={geoIspDraft}
                disabled={working || provinceLoading || autoRunning || !geoProvinceDraft}
                onChange={nextIsp => handleGeoChange(nextIsp ? geoProvinceDraft : '', nextIsp, provinceOnlyDraft)}
                options={ISP_OPTIONS.map(o => {
                  const isFallback = Boolean(o.value && availIsps && availIsps.length > 0 && !availIsps.includes(o.value));
                  const optionLabel = !o.value ? '运营商：自动' : isFallback ? `运营商：${o.label}（同省兜底）` : `运营商：${o.label}`;
                  return {
                    value: o.value,
                    label: o.value ? o.label : '自动识别',
                    note: isFallback ? '同省兜底' : '',
                    muted: isFallback,
                    optionLabel,
                    triggerLabel: optionLabel,
                  };
                })}
              />
            </div>
            <p className="iptv-auto-desc">
              {provinceUnavailable
                ? `项目仓库暂未收录 ${geoProvinceDraft} 的省级单播源，可改用智能测速或下方手动导入。`
                : hasLockedProvince
                  ? (ispFallbackMode
                    ? `仓库暂未单独收录 ${geoProvinceDraft}${lockedIspLabel}，将直接拉取 ${geoProvinceDraft}同省单播（${availIspLabels}）${provinceOnlyDraft ? '，不混入其他公开源。' : `，并在测速时合并下方 ${autoSources.length} 个公开源。`}`
                    : (provinceOnlyDraft
                      ? `已选 ${geoProvinceDraft}${lockedIspLabel}：直接从项目仓库拉取该省纯单播 IPTV，不混入其他公开源，并自动移除多余默认公开列表。`
                      : `已选 ${geoProvinceDraft}${lockedIspLabel}（叠加公开源模式）：测速时会合并下方 ${autoSources.length} 个公开源。`))
                  : '选择你所在的省份和运营商即可直接从仓库拉取本省 IPTV（省去杂乱公开源）；不选则使用公开源智能测速。'}
            </p>
          </div>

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
              当前状态：{autoConfig.lastSummary}{autoConfig.lastRunAt ? ` · ${formatTime(autoConfig.lastRunAt)}` : ''}
            </p>
          ) : null}

          <div className="iptv-auto-actions">
            {autoRunning ? (
              <button type="button" className="button danger" onClick={handleCancelAuto}>停止测速</button>
            ) : hasLockedProvince ? (
              <>
                <button type="button" className="button primary" disabled={working || seeding || provinceLoading || provinceUnavailable} onClick={handleLoadProvinceDirect}>
                  <Tv size={15} />{provinceLoading ? '加载中…' : `直接加载 ${geoProvinceDraft}${lockedIspLabel} IPTV`}
                </button>
                <button type="button" className="button" disabled={working || seeding || provinceLoading} onClick={() => handleStartAuto(false)}>
                  <Zap size={14} />{provinceOnlyDraft ? '仅测速本省源' : '测速精选'}
                </button>
                <button
                  type="button"
                  role="switch"
                  aria-checked={provinceOnlyDraft}
                  className={`button iptv-toggle-pill${provinceOnlyDraft ? ' on' : ''}`}
                  disabled={working || provinceLoading}
                  onClick={() => handleGeoChange(geoProvinceDraft, geoIspDraft, !provinceOnlyDraft)}
                >
                  {provinceOnlyDraft ? '✓ 仅用本省源' : '已叠加公开源'}
                </button>
              </>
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
                <button type="button" className="button" disabled={working || seeding} onClick={() => runStarterSeed(true)}>
                  {seeding ? '正在恢复…' : '恢复默认公开源'}
                </button>
              </>
            )}
            {showPublicPool && (
              <button type="button" className="button" aria-expanded={autoConfigOpen} onClick={() => setAutoConfigOpen(v => !v)}>
                <Settings size={14} />{autoConfigOpen ? '收起公开源' : `公开源清单 (${autoSources.length})`}
              </button>
            )}
          </div>

          {showPublicPool && autoConfigOpen && (
            <div className="iptv-auto-config">
              <div className="iptv-pool-block">
                <div className="iptv-config-head">
                  <span className="iptv-config-label">自动测速公开源清单（{autoSources.length}）</span>
                  {autoConfig.isCustomSources && (
                    <button type="button" className="iptv-link-btn" disabled={working} onClick={handleResetPool}>恢复默认 4 源</button>
                  )}
                </div>
                <p className="iptv-form-hint">
                  {registryMeta.isRemote
                    ? `云端已同步全国 ${registryMeta.provinceCount || 0} 省纯单播源库（${registryMeta.playlistCount || 0} 份清单，仅 HTTP/HLS，已自动剔除组播）。`
                    : '选择省份后默认仅使用本省源；此处公开源仅在自动检测或关闭「仅用本省源」时参与测速。'}
                </p>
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
          <div className="iptv-auto-head">
            <span className="iptv-config-label">手动导入 M3U / TXT</span>
            <button type="button" className="button" onClick={() => setShowManualImport(v => !v)}>
              {showManualImport ? '收起' : '展开导入'}
            </button>
          </div>
          {showManualImport && <>
            <div className="iptv-import-tabs" role="group" aria-label="导入方式">
              <button type="button" aria-pressed={importTab === 'url'} onClick={() => setImportTab('url')}>订阅链接</button>
              <button type="button" aria-pressed={importTab === 'text'} onClick={() => setImportTab('text')}>粘贴内容</button>
              <button type="button" aria-pressed={importTab === 'file'} onClick={() => setImportTab('file')}>本地文件</button>
            </div>

            {importTab === 'url' && (
              <form className="iptv-form" onSubmit={handleAddUrl}>
                <label>
                  订阅链接
                  <input type="url" required placeholder={isTv ? '按确认键输入 https://...' : 'https://example.com/live.m3u'} value={urlInput} onChange={e => setUrlInput(e.target.value)} disabled={working} />
                </label>
                <label>
                  名称（选填）
                  <input type="text" maxLength={40} placeholder="留空自动命名" value={nameInput} onChange={e => setNameInput(e.target.value)} disabled={working} />
                </label>
                <div className="iptv-form-actions">
                  <button type="submit" className="button primary" disabled={working || !urlInput.trim()}>{working ? '拉取中…' : '导入订阅'}</button>
                </div>
              </form>
            )}

            {importTab === 'text' && (
              <form className="iptv-form" onSubmit={handleAddText}>
                <label>
                  名称（选填）
                  <input type="text" maxLength={40} placeholder="留空自动命名" value={nameInput} onChange={e => setNameInput(e.target.value)} disabled={working} />
                </label>
                <label>
                  M3U / TXT 内容
                  <textarea required placeholder={"#EXTM3U\n#EXTINF:-1,CCTV-1\nhttp://..."} value={textInput} onChange={e => setTextInput(e.target.value)} disabled={working} />
                </label>
                <div className="iptv-form-actions">
                  <button type="submit" className="button primary" disabled={working || !textInput.trim()}>{working ? '解析中…' : '解析并导入'}</button>
                </div>
              </form>
            )}

            {importTab === 'file' && (
              <div className="iptv-form">
                <label>
                  名称（选填）
                  <input type="text" maxLength={40} placeholder="留空使用文件名" value={nameInput} onChange={e => setNameInput(e.target.value)} disabled={working} />
                </label>
                <div className="iptv-form-actions">
                  <button type="button" className="button primary" disabled={working} onClick={handlePickFile}>
                    <Folder size={17} />{working ? '读取中…' : '选择本地 M3U / TXT 文件'}
                  </button>
                </div>
              </div>
            )}
          </>}
        </section>

        <section className="iptv-import-box" aria-label="直播播放与电子节目单 EPG 设置">
          <div className="playback-setting" style={{ paddingTop: 0 }}>
            <div>
              <h2 style={{ fontSize: '0.98rem' }}>启动应用直进电视直播（长辈模式）</h2>
              <p>每次打开本应用时，直接进入直播并全屏播放上次观看的频道；按返回键仍可正常回到首页追短剧。</p>
            </div>
            <button
              type="button"
              className="setting-switch"
              role="switch"
              aria-checked={!!bootToLiveDraft}
              disabled={working}
              onClick={() => {
                const nextVal = !bootToLiveDraft;
                setBootToLiveDraft(nextVal);
                handleSavePlaybackPrefs({ bootToLive: nextVal }, nextVal ? '已开启：启动应用直进电视直播' : '已关闭：启动应用直进电视直播');
              }}
            >{bootToLiveDraft ? '开启' : '关闭'}</button>
          </div>
          <div className="playback-setting">
            <div>
              <h2 style={{ fontSize: '0.98rem' }}>进直播自动续播上次频道</h2>
              <p>每次启动应用首次切换到「直播」页时，自动全屏直达上次观看的频道。</p>
            </div>
            <button
              type="button"
              className="setting-switch"
              role="switch"
              aria-checked={!!autoPlayLastDraft}
              disabled={working}
              onClick={() => {
                const nextVal = !autoPlayLastDraft;
                setAutoPlayLastDraft(nextVal);
                handleSavePlaybackPrefs({ autoPlayLast: nextVal }, nextVal ? '已开启：进直播自动续播上次频道' : '已关闭：进直播自动续播上次频道');
              }}
            >{autoPlayLastDraft ? '开启' : '关闭'}</button>
          </div>
          <div className="playback-setting">
            <div>
              <h2 style={{ fontSize: '0.98rem' }}>直播音量均衡增强（+6 dB）</h2>
              <p>放大偏小声直播源的语音响度，缓解不同电视台换台时音量忽大忽小（播放器底栏亦可随时开关）。</p>
            </div>
            <button
              type="button"
              className="setting-switch"
              role="switch"
              aria-checked={!!loudnessBoostDraft}
              disabled={working}
              onClick={() => {
                const nextVal = !loudnessBoostDraft;
                setLoudnessBoostDraft(nextVal);
                handleSavePlaybackPrefs({ loudnessBoost: nextVal }, nextVal ? '已开启：直播音量均衡增强' : '已关闭：直播音量均衡增强');
              }}
            >{loudnessBoostDraft ? '开启' : '关闭'}</button>
          </div>
          <div className="playback-setting" style={{ borderBottom: 0 }}>
            <div>
              <h2 style={{ fontSize: '0.98rem' }}>电子节目单（EPG）与回看</h2>
              <p>播台时自动显示正在播出与今日节目单；支持标准 M3U 回看标签的频道可直接点击已播节目回看。</p>
            </div>
            <button
              type="button"
              className="setting-switch"
              role="switch"
              aria-checked={!!epgEnabledDraft}
              disabled={working}
              onClick={() => {
                const nextVal = !epgEnabledDraft;
                setEpgEnabledDraft(nextVal);
                handleSaveEpg(nextVal, epgUrlDraft);
              }}
            >{epgEnabledDraft ? '开启' : '关闭'}</button>
          </div>
          {epgEnabledDraft && (
            <div className="iptv-form-grid" style={{ marginTop: 8 }}>
              {Array.isArray(state?.epgPresets) && state.epgPresets.length > 0 && (
                <div className="iptv-field">
                  <span>内置免费 EPG 源（一键切换，全程 HTTPS 免费直连）</span>
                  <div className="filter-chips" role="group" aria-label="内置免费 EPG 源" style={{ marginTop: 4, flexWrap: 'wrap' }}>
                    {state.epgPresets.map(preset => {
                      const active = (state?.epgUrl || '') === (preset.url || '');
                      return (
                        <button
                          key={preset.id}
                          type="button"
                          aria-pressed={active}
                          disabled={working}
                          title={preset.note || preset.name}
                          onClick={() => {
                            setEpgUrlDraft(preset.url || '');
                            handleSaveEpg(true, preset.url || '');
                          }}
                        >{preset.name}</button>
                      );
                    })}
                  </div>
                </div>
              )}
              <label className="iptv-field">
                <span>自定义 EPG 地址（可选，支持 XMLTV .xml/.xml.gz 或 DIYP 接口）</span>
                <input
                  type="url"
                  value={epgUrlDraft}
                  onChange={e => setEpgUrlDraft(e.target.value)}
                  placeholder="留空自动使用免费智能多源（112114 + 老张 51zmt）"
                />
              </label>
              <div className="iptv-form-actions">
                <button type="button" className="button primary" disabled={working} onClick={() => handleSaveEpg(epgEnabledDraft, epgUrlDraft)}>保存 EPG 地址</button>
                {!!epgUrlDraft && <button type="button" className="button" disabled={working} onClick={() => { setEpgUrlDraft(''); handleSaveEpg(epgEnabledDraft, ''); }}>恢复免费默认</button>}
              </div>
            </div>
          )}
        </section>

        {!!subscriptions.length && (
          <section className="iptv-sub-list" aria-label="已保存订阅">
            {subscriptions.map(sub => {
              const isActive = sub.id === activeSourceId;
              const isRenaming = renamingId === sub.id;
              const kindLabel = sub.kind === 'province' ? '省级 IPTV' : sub.kind === 'auto' ? '智能测速' : sub.kind === 'url' ? '在线订阅' : sub.kind === 'file' ? '本地文件' : '文本导入';
              return (
                <article key={sub.id} className={`iptv-sub-row${isActive ? ' active' : ''}`}>
                  <div className="iptv-sub-top">
                    <span className="iptv-sub-title">{sub.name}</span>
                    {isActive && <span className="iptv-sub-badge">当前使用</span>}
                  </div>
                  <p className="iptv-sub-meta">
                    {sub.channelCount} 个频道 · {sub.groupCount} 个分组{sub.hiddenCount > 0 ? ` · 已删 ${sub.hiddenCount}` : ''} · {kindLabel}
                    {sub.updatedAt ? ` · 更新于 ${formatTime(sub.updatedAt)}` : ''}
                  </p>
                  {isRenaming ? (
                    <div className="iptv-rename-row">
                      <input type="text" maxLength={40} aria-label="订阅名称" placeholder="输入新的订阅名称" value={renameText} onChange={e => setRenameText(e.target.value)} autoFocus />
                      <button type="button" className="button primary" disabled={working} onClick={() => handleRenameSubmit(sub.id)}>保存</button>
                      <button type="button" className="button" onClick={() => setRenamingId('')}>取消</button>
                    </div>
                  ) : (
                    <div className="iptv-sub-actions">
                      {!isActive && <button type="button" className="button primary" disabled={working} onClick={() => handleSelectSource(sub.id)}>切换使用</button>}
                      {(sub.kind === 'url' || sub.kind === 'auto' || sub.kind === 'province') && (
                        <button type="button" className="button" disabled={working || provinceLoading || (sub.kind === 'auto' && autoRunning)} onClick={() => handleRefresh(sub)}>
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

  if (trashOpen) {
    const activeTrashTab = trashTab === 'lines' ? 'lines' : 'channels';
    const canRestoreFilteredChannels = filteredHiddenChannels.length > 0 && filteredHiddenChannels.length < hiddenCount;
    const canRestoreFilteredLines = filteredBlockedLines.length > 0 && filteredBlockedLines.length < blockedLineCount;
    return (
      <div className="iptv-manager">
        <div className="iptv-manager-head">
          <button type="button" className="back-button" style={{ margin: 0 }} onClick={() => { setTrashOpen(false); setTrashQuery(''); setTrashGroup('__all__'); }}>
            <ChevronRight />返回直播
          </button>
          <h2>已删频道与线路 ({totalTrashCount})</h2>
        </div>

        <div className="iptv-import-tabs" role="group" aria-label="回收站分类">
          <button type="button" aria-pressed={activeTrashTab === 'channels'} onClick={() => { setTrashTab('channels'); setTrashQuery(''); }}>
            已删频道 ({hiddenCount})
          </button>
          <button type="button" aria-pressed={activeTrashTab === 'lines'} onClick={() => { setTrashTab('lines'); setTrashQuery(''); }}>
            已删线路 ({blockedLineCount})
          </button>
        </div>

        {activeTrashTab === 'channels' ? (
          <>
            <section className="iptv-trash-banner">
              <p className="iptv-auto-desc">
                已从「{activeSub?.name || '当前订阅'}」删除的电视台在刷新或重新测速后仍会自动隐藏，随时可点击恢复。
              </p>
              <div className="iptv-manage-actions">
                {canRestoreFilteredChannels && (
                  <button type="button" className="button" disabled={working} onClick={() => handleRestoreChannels(filteredHiddenChannels.map(c => c.id), `已恢复 ${filteredHiddenChannels.length} 个频道`)}>
                    恢复当前筛选 ({filteredHiddenChannels.length})
                  </button>
                )}
                <button type="button" className="button primary" disabled={working || !hiddenCount} onClick={handleRestoreAll}>
                  全部恢复 ({hiddenCount})
                </button>
              </div>
            </section>

            {hiddenCount > 8 && (
              <div className="iptv-search-bar">
                <input type="search" value={trashQuery} onChange={e => setTrashQuery(e.target.value)} placeholder={isTv ? '按确认键筛选已删频道' : '筛选已删频道或分组'} aria-label="筛选已删除频道" />
                {trashQuery && <button type="button" className="iptv-search-clear" onClick={() => setTrashQuery('')}>清除</button>}
              </div>
            )}

            {hiddenGroups.length > 1 && !trashQuery && (
              <div className="category-tabs iptv-groups" role="group" aria-label="已删频道分组">
                <button type="button" aria-pressed={trashGroup === '__all__'} onClick={() => setTrashGroup('__all__')}>全部 ({hiddenCount})</button>
                {hiddenGroups.map(g => (
                  <button key={g} type="button" aria-pressed={trashGroup === g} onClick={() => setTrashGroup(g)}>{g}</button>
                ))}
              </div>
            )}

            {!filteredHiddenChannels.length ? (
              <div className="state-panel">
                <Tv size={26} />
                <h2>{trashQuery ? '没有匹配的已删频道' : '暂无已删除的频道'}</h2>
                <p>{trashQuery ? '换个关键词试试。' : '当前订阅的所有频道均已显示。'}</p>
              </div>
            ) : (
              <div className="iptv-grid" role="list" aria-label="已删除频道列表">
                {filteredHiddenChannels.map(ch => (
                  <div key={ch.id} className="iptv-card iptv-trash-card">
                    <ChannelLogo logo={ch.logo} name={ch.name} />
                    <span className="iptv-card-body">
                      <span className="iptv-card-name">{ch.name}</span>
                      <span className="iptv-card-meta">{ch.group || '直播'}{ch.lineCount > 1 ? ` · ${ch.lineCount} 线路` : ''}</span>
                    </span>
                    <button
                      type="button"
                      className="iptv-restore-btn"
                      disabled={working}
                      aria-label={`恢复 ${ch.name}`}
                      onClick={() => handleRestoreChannels([ch.id], `已恢复「${ch.name}」`)}
                    >
                      恢复
                    </button>
                  </div>
                ))}
              </div>
            )}
          </>
        ) : (
          <>
            <section className="iptv-trash-banner">
              <p className="iptv-auto-desc">
                已删除的污染线路会在所有直播订阅、刷新与智能测速中全局屏蔽，随时可点击单条或全部恢复。
              </p>
              <div className="iptv-manage-actions">
                {canRestoreFilteredLines && (
                  <button type="button" className="button" disabled={working} onClick={() => handleRestoreLines(filteredBlockedLines.map(l => l.url), `已恢复 ${filteredBlockedLines.length} 条线路`)}>
                    恢复当前筛选 ({filteredBlockedLines.length})
                  </button>
                )}
                <button type="button" className="button primary" disabled={working || !blockedLineCount} onClick={handleRestoreAllLines}>
                  全部恢复 ({blockedLineCount})
                </button>
              </div>
            </section>

            {blockedLineCount > 6 && (
              <div className="iptv-search-bar">
                <input type="search" value={trashQuery} onChange={e => setTrashQuery(e.target.value)} placeholder={isTv ? '按确认键筛选已删线路' : '筛选台名、域名或地址'} aria-label="筛选已删除线路" />
                {trashQuery && <button type="button" className="iptv-search-clear" onClick={() => setTrashQuery('')}>清除</button>}
              </div>
            )}

            {!filteredBlockedLines.length ? (
              <div className="state-panel">
                <Tv size={26} />
                <h2>{trashQuery ? '没有匹配的已删线路' : '暂无已删除的污染线路'}</h2>
                <p>{trashQuery ? '换个关键词试试。' : '可在播放器「删此线 / 线路」或频道管理中删除污染线路。'}</p>
              </div>
            ) : (
              <div className="iptv-blocked-list" role="list" aria-label="已删除线路列表">
                {filteredBlockedLines.map(line => (
                  <div key={line.url} className="iptv-line-row">
                    <span className="iptv-line-info">
                      <span className="iptv-line-title">
                        <strong>{line.channelName || '直播线路'}</strong>
                        {line.label && <span className="iptv-line-tag">{line.label}</span>}
                        {line.blockedAt > 0 && <span className="iptv-line-time">{formatTime(line.blockedAt)}</span>}
                      </span>
                      <span className="iptv-line-url" title={line.url}>{line.url}</span>
                    </span>
                    <button
                      type="button"
                      className="iptv-restore-btn"
                      disabled={working}
                      aria-label={`恢复 ${line.channelName || ''} 线路`}
                      onClick={() => handleRestoreLines([line.url], `已恢复「${line.channelName || '该'}」线路`)}
                    >
                      恢复
                    </button>
                  </div>
                ))}
              </div>
            )}
          </>
        )}
      </div>
    );
  }

  const isRealGroup = !query && group !== '__all__' && group !== '__fav__' && group !== '__recent__';
  const allCurrentSelected = filteredChannels.length > 0 && filteredChannels.every(ch => selectedIds.has(ch.id));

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
              <h2>正在加载默认直播源…</h2>
              <p>首次进入需几秒拉取频道列表。</p>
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
              <p>{seedError || '一键加载默认源，或启动智能测速精选高清线路。'}</p>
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
              {activeSub?.kind === 'province' && (
                <button type="button" className="iptv-icon-btn" disabled={working || provinceLoading || autoRunning} aria-label="测速过滤失效频道" title="测速过滤失效频道" onClick={() => handleStartAuto(false)}>
                  <Zap size={17} />{isTv && <span>测速</span>}
                </button>
              )}
              {(activeSub?.kind === 'url' || activeSub?.kind === 'auto' || activeSub?.kind === 'province') && (
                <button type="button" className="iptv-icon-btn" disabled={working || provinceLoading || (activeSub?.kind === 'auto' && autoRunning)} aria-label="刷新当前订阅" onClick={() => handleRefresh(activeSub)}>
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
              <input ref={searchInputRef} type="search" value={query} onChange={e => setQuery(e.target.value)} placeholder={isTv ? '按确认键输入频道名' : '搜索频道或分组'} aria-label="搜索直播频道" />
              {query && <button type="button" className="iptv-search-clear" onClick={() => setQuery('')}>清除</button>}
            </div>
          )}

          {lastWatched && !query && !manageMode && (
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
            <span className="iptv-count-text">
              {query ? `匹配「${query}」共 ${filteredChannels.length} 个频道` : group === '__fav__' ? `收藏频道 · ${filteredChannels.length} 个` : group === '__recent__' ? `最近常看 · ${filteredChannels.length} 个` : `${group === '__all__' ? '全部频道' : group} · ${filteredChannels.length} 个`}
              {activeSub?.updatedAt > 0 ? ` · 更新 ${formatTime(activeSub.updatedAt)}` : ''}
            </span>
            <div className="iptv-count-actions">
              {totalTrashCount > 0 && (
                <button
                  type="button"
                  className="iptv-mini-btn"
                  onClick={() => {
                    setManageMode(false);
                    setSelectedIds(new Set());
                    setConfirmDeleteGroup('');
                    setTrashTab(hiddenCount === 0 && blockedLineCount > 0 ? 'lines' : 'channels');
                    setTrashOpen(true);
                  }}
                >
                  已删 ({totalTrashCount})
                </button>
              )}
              {(channels.length > 0 || manageMode) && (
                <button
                  type="button"
                  className={`iptv-mini-btn${manageMode ? ' active' : ''}`}
                  aria-pressed={manageMode}
                  onClick={() => {
                    setManageMode(v => {
                      if (v) { setSelectedIds(new Set()); setConfirmDeleteGroup(''); }
                      return !v;
                    });
                  }}
                >
                  {manageMode ? <><Check size={14} />完成</> : <><Trash2 size={14} />管理删除</>}
                </button>
              )}
            </div>
          </div>

          {manageMode && (
            <div className="iptv-manage-bar" role="region" aria-label="管理频道与线路">
              <p className="iptv-manage-hint">
                {validSelectedIds.length > 0
                  ? `已选择 ${validSelectedIds.length} 个频道（删除后刷新源仍会保持隐藏）`
                  : '点卡片可多选删除整台，点「管理线路」可单独查看并删除污染线路，点「删台」直接删单台；刷新后仍保持屏蔽。'}
              </p>
              <div className="iptv-manage-actions">
                {filteredChannels.length > 0 && (
                  <button type="button" className="button" disabled={working} onClick={toggleSelectCurrent}>
                    {allCurrentSelected ? '取消全选' : `全选当前 (${filteredChannels.length})`}
                  </button>
                )}
                {isRealGroup && filteredChannels.length > 0 && (
                  <button
                    type="button"
                    className={`button danger${confirmDeleteGroup === group ? ' confirm' : ''}`}
                    disabled={working}
                    onClick={() => handleHideGroup(group, filteredChannels.length)}
                  >
                    <Trash2 size={14} />
                    {confirmDeleteGroup === group ? `确认删「${group}」整组？` : `删「${group}」整组 (${filteredChannels.length})`}
                  </button>
                )}
                <button
                  type="button"
                  className="button danger"
                  disabled={working || validSelectedIds.length === 0}
                  onClick={() => handleHideChannels(validSelectedIds)}
                >
                  <Trash2 size={14} />删除所选{validSelectedIds.length > 0 ? ` (${validSelectedIds.length})` : ''}
                </button>
                <button
                  type="button"
                  className="button"
                  onClick={() => { setManageMode(false); setSelectedIds(new Set()); setConfirmDeleteGroup(''); }}
                >
                  完成
                </button>
              </div>
            </div>
          )}

          {!filteredChannels.length ? (
            <div className="state-panel">
              <Tv size={26} />
              <h2>
                {query ? '没有匹配的频道' : group === '__fav__' ? '还没有收藏频道' : (channels.length === 0 && totalTrashCount > 0) ? '当前订阅的频道或线路已全部删除' : '该分组暂无频道'}
              </h2>
              <p>
                {query ? '换个关键词试试，例如 CCTV 或 卫视。' : group === '__fav__' ? '点频道卡片右侧的星标即可收藏常看电视频道。' : (channels.length === 0 && totalTrashCount > 0) ? `当前已删 ${hiddenCount} 个频道、${blockedLineCount} 条线路，可随时查看或一键恢复。` : '可切换到其他分组或刷新订阅源。'}
              </p>
              {channels.length === 0 && totalTrashCount > 0 && (
                <div className="iptv-empty-actions" style={{ maxWidth: 360 }}>
                  <button type="button" className="button primary" disabled={working} onClick={() => { setTrashTab(hiddenCount === 0 && blockedLineCount > 0 ? 'lines' : 'channels'); setTrashOpen(true); }}>
                    查看已删 ({totalTrashCount})
                  </button>
                  {hiddenCount > 0 && (
                    <button type="button" className="button" disabled={working} onClick={handleRestoreAll}>
                      恢复全部频道
                    </button>
                  )}
                  {blockedLineCount > 0 && (
                    <button type="button" className="button" disabled={working} onClick={handleRestoreAllLines}>
                      恢复全部线路
                    </button>
                  )}
                </div>
              )}
            </div>
          ) : (
            <>
              <div className="iptv-grid" role="list" aria-label="频道列表">
                {visibleChannels.map(ch => {
                  const isFav = favSet.has(ch.name.trim().toLowerCase());
                  const isSelected = manageMode && selectedIds.has(ch.id);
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
                      className={`iptv-card${manageMode ? ' managing' : ''}${isSelected ? ' selected' : ''}`}
                      aria-pressed={manageMode ? isSelected : undefined}
                      aria-label={manageMode ? `${isSelected ? '取消选择' : '选择删除'} ${ch.name}` : `播放 ${ch.name}`}
                      onClick={e => {
                        if (e.target.closest('.iptv-fav-btn, .iptv-del-btn, .iptv-lines-btn')) return;
                        if (manageMode) toggleSelectChannel(ch.id);
                        else openChannel(activeSourceId, ch.id, playGroup, 0);
                      }}
                      onKeyDown={e => {
                        if ((e.key !== 'Enter' && e.key !== ' ') || e.target.closest('.iptv-fav-btn, .iptv-del-btn, .iptv-lines-btn')) return;
                        e.preventDefault();
                        if (manageMode) toggleSelectChannel(ch.id);
                        else openChannel(activeSourceId, ch.id, playGroup, 0);
                      }}
                    >
                      {manageMode && (
                        <span className={`iptv-check${isSelected ? ' checked' : ''}`} aria-hidden="true">
                          {isSelected && <Check size={12} strokeWidth={2.5} />}
                        </span>
                      )}
                      <ChannelLogo logo={ch.logo} name={ch.name} />
                      <span className="iptv-card-body">
                        <span className="iptv-card-name">{ch.name}</span>
                        <span className="iptv-card-meta">{metaText}</span>
                        {state?.epgEnabled !== false && epgMap[ch.id]?.title && (
                          <span className="iptv-card-epg">
                            <span className="iptv-card-epg-text">正在播：{epgMap[ch.id].title}</span>
                            {epgMap[ch.id].progressPct > 0 && (
                              <span className="iptv-card-epg-track" aria-hidden="true">
                                <span className="iptv-card-epg-fill" style={{ width: `${Math.min(100, Math.max(0, epgMap[ch.id].progressPct))}%` }} />
                              </span>
                            )}
                          </span>
                        )}
                      </span>
                      {manageMode ? (
                        <span className="iptv-card-tools">
                          <button
                            type="button"
                            className="iptv-lines-btn"
                            disabled={working}
                            aria-label={`管理 ${ch.name} 线路`}
                            title={`查看或删除 ${ch.name} 线路`}
                            onClick={e => { e.stopPropagation(); openLineModal(ch, playGroup, e.currentTarget); }}
                          >
                            管理线路{ch.lineCount > 1 ? ` (${ch.lineCount})` : ''}
                          </button>
                          <button
                            type="button"
                            className="iptv-del-btn"
                            disabled={working}
                            aria-label={`删除 ${ch.name}`}
                            title={`删除 ${ch.name}`}
                            onClick={e => { e.stopPropagation(); handleHideChannels([ch.id], `已删除「${ch.name}」`); }}
                          >
                            <Trash2 size={14} />删台
                          </button>
                        </span>
                      ) : (
                        <button type="button" className="iptv-fav-btn" aria-pressed={isFav} aria-label={isFav ? `取消收藏 ${ch.name}` : `收藏 ${ch.name}`} onClick={e => toggleFav(e, ch)}>
                          <Star size={15} />
                        </button>
                      )}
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

      {lineModal && typeof document !== 'undefined' && createPortal(
        <div
          className="tv-select-backdrop"
          role="dialog"
          aria-modal="true"
          aria-label={`${lineModal.name} 线路管理`}
          onClick={e => {
            e.stopPropagation();
            if (e.target === e.currentTarget) closeLineModal();
          }}
        >
          <div className="tv-select-dialog wide iptv-line-dialog">
            <header className="tv-select-head">
              <h2>{lineModal.name} · 线路管理{!lineModal.loading && !lineModal.error ? `（${lineModal.lines.length} 条）` : ''}</h2>
              <button
                ref={lineModalCloseRef}
                type="button"
                className="tv-select-close"
                aria-label="关闭"
                onClick={closeLineModal}
              >
                <X size={18} />关闭
              </button>
            </header>
            <p className="iptv-auto-desc" style={{ margin: 0 }}>
              删除污染线路后将跨订阅全局屏蔽（刷新与智能测速均不再恢复），随时可在「已删 → 已删线路」中恢复。
            </p>
            <div className="tv-select-body">
              {lineModal.loading ? (
                <p className="iptv-auto-desc">正在读取频道线路…</p>
              ) : lineModal.error ? (
                <p className="text-error" role="alert">{lineModal.error}</p>
              ) : !lineModal.lines.length ? (
                <p className="iptv-auto-desc">当前频道已无可用线路。</p>
              ) : (
                <div className="iptv-blocked-list" role="list" aria-label="频道线路列表">
                  {lineModal.lines.map((line, idx) => (
                    <div key={`${line.url}-${idx}`} className="iptv-line-row">
                      <span className="iptv-line-info">
                        <span className="iptv-line-title">
                          <strong>线路 {idx + 1}</strong>
                          {line.label && <span className="iptv-line-tag">{line.label}</span>}
                        </span>
                        <span className="iptv-line-url" title={line.url}>{line.host || line.url}</span>
                      </span>
                      <span className="iptv-line-actions">
                        <button
                          type="button"
                          className="button"
                          disabled={working}
                          onClick={() => {
                            const targetChId = lineModal.channelId;
                            const targetGroup = lineModal.playGroup;
                            closeLineModal();
                            openChannel(activeSourceId, targetChId, targetGroup, idx);
                          }}
                        >
                          <Play size={14} />试播
                        </button>
                        <button
                          type="button"
                          className="button danger"
                          disabled={working}
                          aria-label={`删除线路 ${idx + 1}`}
                          onClick={() => handleBlockLine(line)}
                        >
                          <Trash2 size={14} />删除
                        </button>
                      </span>
                    </div>
                  ))}
                </div>
              )}
            </div>
            {isTv && <p className="tv-select-hint">方向键选择 · 确认键试播或删除 · 返回键关闭</p>}
          </div>
        </div>,
        document.body
      )}
    </div>
  );
}
