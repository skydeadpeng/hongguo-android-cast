/** Dedicated WebView RPC bridge for IPTV subscriptions, smart auto-source probing,
 *  favorites, SAF import, and live player launch. */
const pending = new Map();
const autoListeners = new Set();
let sequence = 0;

const METHODS = new Set([
  'getState', 'addUrl', 'addText', 'pickFile', 'refresh',
  'rename', 'remove', 'selectSource', 'toggleFavorite', 'playChannel',
  'hideChannels', 'restoreChannels', 'getChannelLines', 'blockLines', 'restoreLines',
  'saveEpgConfig', 'savePlaybackPrefs',
  'getChannelEpgBatch',
  'seedDefault', 'startAutoFetch', 'cancelAutoFetch',
  'saveAutoSources', 'resetAutoSources', 'saveGeoOverride', 'loadProvinceDirect',
]);

export function hasAndroidIptv() {
  return Boolean(globalThis.window?.AndroidIptv?.postMessage);
}

export function iptvCall(method, params = {}, timeoutMs = 30000) {
  if (!METHODS.has(method)) return Promise.reject(new Error('直播操作无效'));
  if (!hasAndroidIptv()) return Promise.reject(new Error('请在安卓客户端中使用直播功能'));
  const id = `iptv-${++sequence}`;
  return new Promise((resolve, reject) => {
    const timer = timeoutMs > 0 ? setTimeout(() => {
      pending.delete(id);
      reject(new Error('直播操作超时，请重试'));
    }, timeoutMs) : null;
    pending.set(id, { resolve, reject, timer });
    try {
      window.AndroidIptv.postMessage(JSON.stringify({ id, method, params }));
    } catch (error) {
      if (timer) clearTimeout(timer);
      pending.delete(id);
      reject(error);
    }
  });
}

export function acceptIptvResponse(message) {
  if (!message || typeof message.id !== 'string') return;
  const req = pending.get(message.id);
  if (!req) return;
  if (req.timer) clearTimeout(req.timer);
  pending.delete(message.id);
  if (message.error) req.reject(new Error(String(message.error)));
  else req.resolve(message.result);
}

export function subscribeAutoProgress(listener) {
  if (typeof listener !== 'function') return () => {};
  autoListeners.add(listener);
  return () => { autoListeners.delete(listener); };
}

export function acceptIptvAutoProgress(payload) {
  if (!payload || typeof payload !== 'object') return;
  for (const listener of [...autoListeners]) {
    try { listener(payload); } catch { /* ignore listener errors */ }
  }
}

if (typeof window !== 'undefined') {
  window.__androidIptvResponse = acceptIptvResponse;
  window.__androidIptvAutoProgress = acceptIptvAutoProgress;
}
