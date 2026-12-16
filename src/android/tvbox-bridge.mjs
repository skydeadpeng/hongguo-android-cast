/** Dedicated WebView RPC bridge for the Android TVBox subsystem ("AndroidTvBox"). */
const pending = new Map();
const eventListeners = new Set();
let sequence = 0;

const METHODS = new Set([
  'getState', 'addConfigUrl', 'addConfigText', 'addPreset', 'pickConfigFile',
  'switchRepo', 'refreshConfig', 'selectConfig', 'removeConfig', 'resetConfigs',
  'selectSite', 'selectParse', 'setAllowJar', 'setConfigUa', 'setDanmakuApi',
  'syncLivesToIptv', 'savePanCredentials', 'openPanLogin', 'clearCaches',
  'toggleFavorite', 'recordHistory', 'removeHistory', 'clearHistory',
  'startLanPush', 'stopLanPush', 'getLanPushStatus', 'probeSites',
  'saveWebDavConfig', 'testWebDav', 'webDavUpload', 'webDavRestore', 'webDavCheckUpdate', 'webDavMergeSync',
  'home', 'category', 'detail', 'search', 'searchAll', 'searchAllStream', 'cancelSearchAll', 'play', 'siteAction', 'openPlayer',
]);

export function hasAndroidTvBox() {
  return Boolean(globalThis.window?.AndroidTvBox?.postMessage);
}

export function tvboxCall(method, params = {}, timeoutMs = 45000) {
  if (!METHODS.has(method)) return Promise.reject(new Error('TVBox 操作无效'));
  if (!hasAndroidTvBox()) return Promise.reject(new Error('请在安卓手机或 TV 客户端中使用 TVBox 功能'));
  const id = `tvb-${++sequence}`;
  return new Promise((resolve, reject) => {
    const timer = timeoutMs > 0 ? setTimeout(() => {
      pending.delete(id);
      reject(new Error('TVBox 请求超时，请重试'));
    }, timeoutMs) : null;
    pending.set(id, { resolve, reject, timer });
    try {
      window.AndroidTvBox.postMessage(JSON.stringify({ id, method, params }));
    } catch (error) {
      if (timer) clearTimeout(timer);
      pending.delete(id);
      reject(error);
    }
  });
}

export function acceptTvBoxReply(raw) {
  let msg = raw;
  if (typeof raw === 'string') {
    try { msg = JSON.parse(raw); } catch { return; }
  }
  if (!msg || typeof msg.id !== 'string') return;
  const req = pending.get(msg.id);
  if (!req) return;
  if (req.timer) clearTimeout(req.timer);
  pending.delete(msg.id);
  if (msg.error) req.reject(new Error(String(msg.error)));
  else req.resolve(msg.result);
}

export function subscribeTvBoxEvents(listener) {
  if (typeof listener !== 'function') return () => {};
  eventListeners.add(listener);
  return () => { eventListeners.delete(listener); };
}

export function acceptTvBoxEvent(raw) {
  let msg = raw;
  if (typeof raw === 'string') {
    try { msg = JSON.parse(raw); } catch { return; }
  }
  if (!msg || typeof msg !== 'object') return;
  for (const listener of [...eventListeners]) {
    try { listener(msg); } catch { /* ignore listener errors */ }
  }
}

if (typeof window !== 'undefined') {
  window.__androidTvBoxReply = acceptTvBoxReply;
  window.__androidTvBoxEvent = acceptTvBoxEvent;
}
