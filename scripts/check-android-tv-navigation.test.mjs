import test from 'node:test';
import assert from 'node:assert/strict';
import { pickSpatialCandidate, pickInitialControl } from '../src/android/tv-navigation.mjs';
import {
  TV_GRID_SELECTORS,
  isTextInputControl,
  guardTextInput,
  enterTvEditMode,
  exitTvEditMode,
  isTvEditing,
  decideTvInputKeyAction,
  normalizeTvKey,
  isPrintableTypingKey,
  extractInputPromptConfig,
  applyInputValue,
  submitParentForm,
} from '../src/android/tv-input-guard.mjs';

// Geometry mirrors the tv-layout: 208px sidebar, five poster columns, 44px-wide
// category chips above the grid. element/boundary are opaque references; the
// module only compares identity.
// Sidebar entries live outside the horizontal grids: closest(grid) is null.
const nav = (name, top) => ({ element: name, kind: 'nav', nav: true, boundary: null, rect: rect(16, top, 176, 60) });
const poster = (row, col, boundary = GRID) => ({ element: `p${row}${col}`, kind: 'poster', poster: true, boundary, rect: rect(250 + col * 200, 180 + row * 330, 160, 240) });
const chip = (name, col) => ({ element: name, kind: 'chip', boundary: CHIPS, rect: rect(250 + col * 120, 90, 100, 44) });
function rect(left, top, width, height) { return { left, top, width, height }; }
const NAV = {}, GRID = {}, CHIPS = {};

const page = [
  nav('发现', 40), nav('搜索', 116), nav('影视来源', 192), nav('追剧', 268), nav('下载', 344), nav('关于', 420),
  { element: 'search', kind: 'input', rect: rect(250, 24, 520, 56) },
  chip('真人剧', 0), chip('漫剧', 1), chip('AI剧', 2),
  poster(0, 0), poster(0, 1), poster(0, 2), poster(0, 3), poster(0, 4),
  poster(1, 0), poster(1, 1), poster(1, 2), poster(1, 3), poster(1, 4),
];

test('poster grid moves within the row and stops at the edge instead of leaving the grid', () => {
  const at = name => page.find(control => control.element === name);
  assert.equal(pickSpatialCandidate(page, at('p11'), 'ArrowRight')?.element, 'p12');
  assert.equal(pickSpatialCandidate(page, at('p11'), 'ArrowLeft')?.element, 'p10');
  // Right edge stops; the left edge deliberately enters the sidebar (below).
  assert.equal(pickSpatialCandidate(page, at('p04'), 'ArrowRight'), null);
});

test('left edge of a grid deliberately enters the sidebar, nearest menu item first', () => {
  const at = name => page.find(control => control.element === name);
  // 0.12.70 made the menu unreachable from content: left/right stayed inside
  // the boundary and vertical keys excluded nav. The first column falls back
  // to the nav rail; mid-grid lefts never do.
  assert.equal(pickSpatialCandidate(page, at('p00'), 'ArrowLeft')?.element, '追剧');
  assert.equal(pickSpatialCandidate(page, at('p10'), 'ArrowLeft')?.element, '关于');
  assert.equal(pickSpatialCandidate(page, at('真人剧'), 'ArrowLeft')?.element, '搜索');
});

test('vertical moves stay spatial and cross containers as before', () => {
  const at = name => page.find(control => control.element === name);
  assert.equal(pickSpatialCandidate(page, at('p02'), 'ArrowDown')?.element, 'p12');
  assert.equal(pickSpatialCandidate(page, at('p12'), 'ArrowUp')?.element, 'p02');
  // Chips sit above the first poster row: down from a chip enters the grid
  // (漫剧's center is nearest column 0 of the row below).
  assert.equal(pickSpatialCandidate(page, at('漫剧'), 'ArrowDown')?.element, 'p00');
});

test('category chips move inside their own strip and stop at both ends', () => {
  const at = name => page.find(control => control.element === name);
  assert.equal(pickSpatialCandidate(page, at('真人剧'), 'ArrowRight')?.element, '漫剧');
  assert.equal(pickSpatialCandidate(page, at('漫剧'), 'ArrowLeft')?.element, '真人剧');
  // Left edge of the strip enters the sidebar (deliberate menu access).
  assert.equal(pickSpatialCandidate(page, at('真人剧'), 'ArrowLeft')?.element, '搜索');
  assert.equal(pickSpatialCandidate(page, at('AI剧'), 'ArrowRight'), null);
});

test('sidebar left/right: right leaves into main content, left has nowhere to go', () => {
  const at = name => page.find(control => control.element === name);
  // The sidebar is a vertical list, not a horizontal grid: right must keep the
  // global spatial move so the user can leave the sidebar into the content.
  assert.equal(pickSpatialCandidate(page, at('发现'), 'ArrowRight')?.element, '真人剧');
  assert.equal(pickSpatialCandidate(page, at('下载'), 'ArrowRight')?.element, 'p00');
  assert.equal(pickSpatialCandidate(page, at('发现'), 'ArrowLeft'), null);
  assert.equal(pickSpatialCandidate(page, at('发现'), 'ArrowDown')?.element, '搜索');
});

test('controls outside any grid keep the global spatial fallback', () => {
  const lone = [...page, { element: 'retry', kind: 'button', rect: rect(250, 2600, 160, 54) }];
  const retry = lone.at(-1);
  assert.equal(pickSpatialCandidate(lone, retry, 'ArrowUp')?.element, 'p10');
  // No boundary: left is still a global spatial move (the sidebar is to the left).
  assert.notEqual(pickSpatialCandidate(lone, retry, 'ArrowLeft'), null);
});

test('the first press after focus loss lands on main content, never the sidebar', () => {
  // Poster grid first: that is where browsing starts on a TV.
  assert.equal(pickInitialControl(page)?.element, 'p00');
  // Without posters the first main-content control wins over the sidebar.
  const noPosters = page.filter(item => item.kind !== 'poster');
  assert.equal(pickInitialControl(noPosters)?.element, 'search');
  // Total fallback when nothing but sidebar controls exist.
  assert.equal(pickInitialControl(page.filter(item => item.kind === 'nav'))?.element, '发现');
});

test('non-direction keys and unknown focus are inert', () => {
  assert.equal(pickSpatialCandidate(page, poster(0, 0), 'Enter'), null);
  assert.equal(pickSpatialCandidate(page, { element: 'x', rect: rect(0, 0, 1, 1) }, 'ArrowRight'), null);
});

// A sparse middle row (partial row or a between-sections action) must never be
// skipped: vertical moves follow the visual row order, nearest row first, then
// nearest column inside that row.
const sparse = [
  nav('发现', 40), nav('搜索', 116), nav('影视来源', 192), nav('追剧', 268), nav('下载', 344), nav('关于', 420),
  { element: 'search', kind: 'input', rect: rect(250, 24, 520, 56) },
  chip('真人剧', 0), chip('漫剧', 1), chip('AI剧', 2),
  poster(0, 0), poster(0, 1), poster(0, 2), poster(0, 3), poster(0, 4),
  poster(1, 0), poster(1, 1), // partial middle row: only columns 0-1 exist
  { element: 'homeNext', kind: 'button', rect: rect(250, 770, 160, 54) },
  poster(2, 0), poster(2, 1), poster(2, 2), poster(2, 3), poster(2, 4),
];

test('vertical down lands in the nearest visual row, never skips a sparse row', () => {
  const at = name => sparse.find(control => control.element === name);
  // Row 1 only has columns 0-1: down from p02 must land in row 1 (p11),
  // not jump to the same column two rows down (p22).
  assert.equal(pickSpatialCandidate(sparse, at('p02'), 'ArrowDown')?.element, 'p11');
  // Row 1 still wins from a column that row 1 covers directly.
  assert.equal(pickSpatialCandidate(sparse, at('p00'), 'ArrowDown')?.element, 'p10');
});

test('vertical down reaches the between-sections action before the next section', () => {
  const at = name => sparse.find(control => control.element === name);
  // 换一批 sits between row 1 and row 2: down from p11 must take it first.
  assert.equal(pickSpatialCandidate(sparse, at('p11'), 'ArrowDown')?.element, 'homeNext');
});

test('vertical up retraces through the between-sections action in reverse', () => {
  const at = name => sparse.find(control => control.element === name);
  // Back up from row 2: 换一批 first, then out of row 1 to row 0.
  assert.equal(pickSpatialCandidate(sparse, at('p21'), 'ArrowUp')?.element, 'homeNext');
  assert.equal(pickSpatialCandidate(sparse, at('p11'), 'ArrowUp')?.element, 'p01');
});

test('TV 4-column sources directory navigates rows, columns, toolbar and left sidebar cleanly', () => {
  const SOURCES = {};
  const srcCard = (row, col) => ({
    element: `s${row}${col}`,
    kind: 'chip',
    boundary: SOURCES,
    rect: rect(250 + col * 240, 160 + row * 80, 224, 66),
  });
  const sourcesPage = [
    nav('发现', 40), nav('搜索', 116), nav('影视来源', 192), nav('追剧', 268), nav('下载', 344), nav('关于', 420),
    { element: 'manage', kind: 'button', boundary: null, rect: rect(1020, 84, 140, 54) },
    srcCard(0, 0), srcCard(0, 1), srcCard(0, 2), srcCard(0, 3),
    srcCard(1, 0), srcCard(1, 1), srcCard(1, 2), srcCard(1, 3),
  ];
  const at = name => sourcesPage.find(control => control.element === name);
  assert.equal(pickSpatialCandidate(sourcesPage, at('s01'), 'ArrowRight')?.element, 's02');
  assert.equal(pickSpatialCandidate(sourcesPage, at('s03'), 'ArrowRight'), null);
  assert.equal(pickSpatialCandidate(sourcesPage, at('s00'), 'ArrowLeft')?.element, '影视来源');
  assert.equal(pickSpatialCandidate(sourcesPage, at('s01'), 'ArrowDown')?.element, 's11');
  assert.equal(pickSpatialCandidate(sourcesPage, at('s02'), 'ArrowUp')?.element, 'manage');
  assert.equal(pickSpatialCandidate(sourcesPage, at('manage'), 'ArrowDown')?.element, 's03');
  assert.equal(pickSpatialCandidate(sourcesPage, at('影视来源'), 'ArrowRight')?.element, 's00');
});

function fakeInput(tagName = 'INPUT', type = 'text', value = '') {
  const attrs = new Map();
  return {
    tagName,
    type,
    value,
    readOnly: false,
    disabled: false,
    focused: false,
    selectionRange: null,
    getAttribute: (k) => attrs.get(k) ?? null,
    setAttribute: (k, v) => attrs.set(k, String(v)),
    removeAttribute: (k) => attrs.delete(k),
    focus() { this.focused = true; },
    setSelectionRange(a, b) { this.selectionRange = [a, b]; },
  };
}

test('TV input guard keeps text inputs readOnly while browsing and unlocks only in explicit edit mode', () => {
  const inp = fakeInput('INPUT', 'search', '庆余年');
  const cb = fakeInput('INPUT', 'checkbox');
  assert.equal(isTextInputControl(inp), true);
  assert.equal(isTextInputControl(cb), false);
  assert.equal(guardTextInput(inp), true);
  assert.equal(inp.readOnly, true);
  assert.equal(isTvEditing(inp), false);

  const kb = [];
  assert.equal(enterTvEditMode(inp, (d) => kb.push(d)), true);
  assert.equal(inp.readOnly, false);
  assert.equal(isTvEditing(inp), true);
  assert.deepEqual(inp.selectionRange, [3, 3]);
  assert.deepEqual(kb, ['show']);

  assert.equal(exitTvEditMode(inp, (d) => kb.push(d)), true);
  assert.equal(inp.readOnly, true);
  assert.equal(isTvEditing(inp), false);
  assert.deepEqual(kb, ['show', 'hide']);
});

test('TV input key decision never traps D-pad Up/Down/Left/Right when not editing', () => {
  for (const key of ['ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight']) {
    assert.equal(decideTvInputKeyAction({ tagName: 'INPUT', type: 'search', key, isEditing: false }), 'navigate');
    assert.equal(decideTvInputKeyAction({ tagName: 'TEXTAREA', key, isEditing: false }), 'navigate');
  }
  assert.equal(decideTvInputKeyAction({ tagName: 'INPUT', type: 'text', key: 'Enter', isEditing: false }), 'enter_edit');
  assert.equal(decideTvInputKeyAction({ tagName: 'TEXTAREA', key: 'Enter', isEditing: false }), 'enter_edit');
});

test('TV input editing mode allows Left/Right cursor editing, Escape exits edit, single-line Up/Down navigates', () => {
  assert.equal(decideTvInputKeyAction({ tagName: 'INPUT', type: 'search', key: 'ArrowLeft', isEditing: true }), 'passthrough');
  assert.equal(decideTvInputKeyAction({ tagName: 'INPUT', type: 'search', key: 'ArrowRight', isEditing: true }), 'passthrough');
  assert.equal(decideTvInputKeyAction({ tagName: 'INPUT', type: 'search', key: 'ArrowUp', isEditing: true }), 'navigate');
  assert.equal(decideTvInputKeyAction({ tagName: 'INPUT', type: 'search', key: 'ArrowDown', isEditing: true }), 'navigate');
  assert.equal(decideTvInputKeyAction({ tagName: 'INPUT', type: 'search', key: 'Enter', isEditing: true }), 'submit_and_exit');
  assert.equal(decideTvInputKeyAction({ tagName: 'INPUT', type: 'search', key: 'Escape', isEditing: true }), 'exit_edit');
});

test('TV textarea editing allows mid-text vertical travel and escapes cleanly at start/end boundaries', () => {
  assert.equal(decideTvInputKeyAction({ tagName: 'TEXTAREA', key: 'ArrowUp', isEditing: true, selectionStart: 10, selectionEnd: 10, valueLength: 30 }), 'passthrough');
  assert.equal(decideTvInputKeyAction({ tagName: 'TEXTAREA', key: 'ArrowUp', isEditing: true, selectionStart: 0, selectionEnd: 0, valueLength: 30 }), 'navigate');
  assert.equal(decideTvInputKeyAction({ tagName: 'TEXTAREA', key: 'ArrowDown', isEditing: true, selectionStart: 10, selectionEnd: 10, valueLength: 30 }), 'passthrough');
  assert.equal(decideTvInputKeyAction({ tagName: 'TEXTAREA', key: 'ArrowDown', isEditing: true, selectionStart: 30, selectionEnd: 30, valueLength: 30 }), 'navigate');
  assert.equal(decideTvInputKeyAction({ tagName: 'TEXTAREA', key: 'Escape', isEditing: true }), 'exit_edit');
});

test('TV search row navigates horizontally between input, buttons and left sidebar cleanly', () => {
  assert.match(TV_GRID_SELECTORS, /\.tvbox-search-form/);
  assert.match(TV_GRID_SELECTORS, /\.search-controls/);
  const SEARCH_ROW = {};
  const rowPage = [
    nav('发现', 40), nav('直播', 116), nav('TVBox', 192),
    { element: 'searchInput', kind: 'input', boundary: SEARCH_ROW, rect: rect(250, 120, 420, 54) },
    { element: 'searchSite', kind: 'button', boundary: SEARCH_ROW, rect: rect(680, 120, 110, 54) },
    { element: 'searchAll', kind: 'button', boundary: SEARCH_ROW, rect: rect(800, 120, 110, 54) },
    poster(0, 0), poster(0, 1),
  ];
  const at = name => rowPage.find(c => c.element === name);
  assert.equal(pickSpatialCandidate(rowPage, at('searchInput'), 'ArrowRight')?.element, 'searchSite');
  assert.equal(pickSpatialCandidate(rowPage, at('searchSite'), 'ArrowRight')?.element, 'searchAll');
  assert.equal(pickSpatialCandidate(rowPage, at('searchAll'), 'ArrowRight'), null);
  assert.equal(pickSpatialCandidate(rowPage, at('searchInput'), 'ArrowLeft')?.element, '直播');
  // Wide search bar's center (x=460) lands on the directly aligned poster column p01 (x=530) and retraces back up.
  assert.equal(pickSpatialCandidate(rowPage, at('searchInput'), 'ArrowDown')?.element, 'p01');
  assert.equal(pickSpatialCandidate(rowPage, at('p01'), 'ArrowUp')?.element, 'searchInput');
});

test('normalizeTvKey maps Android TV DPAD_CENTER / Back variants and ignores IME composition', () => {
  assert.equal(normalizeTvKey({ key: 'Unidentified', keyCode: 23 }), 'Enter');
  assert.equal(normalizeTvKey({ key: 'Accept', keyCode: 0 }), 'Enter');
  assert.equal(normalizeTvKey({ key: 'Select', keyCode: 0 }), 'Enter');
  assert.equal(normalizeTvKey({ key: 'GoBack', keyCode: 0 }), 'Escape');
  assert.equal(normalizeTvKey({ key: 'BrowserBack', keyCode: 0 }), 'Escape');
  assert.equal(normalizeTvKey({ key: 'Enter', isComposing: true }), '');
  assert.equal(normalizeTvKey({ key: 'Enter', keyCode: 229 }), '');
  assert.equal(isPrintableTypingKey({ key: 'a' }), true);
  assert.equal(isPrintableTypingKey({ key: 'Backspace' }), true);
  assert.equal(isPrintableTypingKey({ key: ' ' }), false);
  assert.equal(isPrintableTypingKey({ key: 'ArrowLeft' }), false);
  assert.equal(isPrintableTypingKey({ key: 'c', ctrlKey: true }), false);
  assert.equal(isPrintableTypingKey({ key: 'a', isComposing: true }), false);
});

test('extractInputPromptConfig builds accurate native prompt metadata for search, multi-field forms, password and textarea', () => {
  const searchEl = fakeInput('INPUT', 'search', '庆余年');
  searchEl.placeholder = '按确认键输入剧名';
  searchEl.maxLength = 100;
  searchEl.setAttribute('aria-label', '搜索短剧名称');
  searchEl.form = { querySelectorAll: () => [searchEl] };
  const searchCfg = extractInputPromptConfig(searchEl);
  assert.equal(searchCfg.title, '搜索短剧名称');
  assert.equal(searchCfg.placeholder, '剧名');
  assert.equal(searchCfg.inputType, 'search');
  assert.equal(searchCfg.submitLabel, '搜索');
  assert.equal(searchCfg.shouldAutoSubmit, true);
  assert.equal(searchCfg.maxLength, 100);

  const urlEl = fakeInput('INPUT', 'url', 'https://example.com/a.m3u');
  const nameEl = fakeInput('INPUT', 'text', '');
  urlEl.placeholder = '按确认键输入 https://...';
  urlEl.form = { querySelectorAll: () => [urlEl, nameEl] };
  const multiCfg = extractInputPromptConfig(urlEl);
  assert.equal(multiCfg.inputType, 'url');
  assert.equal(multiCfg.submitLabel, '确定');
  assert.equal(multiCfg.shouldAutoSubmit, false);

  const pwEl = fakeInput('INPUT', 'password', '');
  pwEl.placeholder = '应用密码 / Token';
  const pwCfg = extractInputPromptConfig(pwEl);
  assert.equal(pwCfg.inputType, 'password');
  assert.equal(pwCfg.title, '应用密码 / Token');
  assert.equal(pwCfg.shouldAutoSubmit, false);

  const taEl = fakeInput('TEXTAREA', '', '#EXTM3U');
  taEl.placeholder = '粘贴 M3U 内容';
  taEl.form = { querySelectorAll: () => [taEl] };
  const taCfg = extractInputPromptConfig(taEl);
  assert.equal(taCfg.inputType, 'multiline');
  assert.equal(taCfg.submitLabel, '确定');
  assert.equal(taCfg.shouldAutoSubmit, false);
});

test('applyInputValue updates guarded readOnly input, dispatches input+change, and preserves guard state', () => {
  const events = [];
  const inp = fakeInput('INPUT', 'search', '');
  inp.dispatchEvent = (ev) => events.push(ev.type);
  guardTextInput(inp);
  assert.equal(inp.readOnly, true);

  assert.equal(applyInputValue(inp, '广东卫视'), true);
  assert.equal(inp.value, '广东卫视');
  assert.equal(inp.readOnly, true);
  assert.deepEqual(events, ['input', 'change']);

  let clicked = false;
  inp.form = { querySelector: () => ({ click() { clicked = true; } }) };
  assert.equal(submitParentForm(inp), true);
  assert.equal(clicked, true);
});

test('IPTV province TvSelect modal grid traps D-pad focus and moves cleanly between pinned auto and 5-column provinces', () => {
  assert.match(TV_GRID_SELECTORS, /\.iptv-geo-row/);
  assert.match(TV_GRID_SELECTORS, /\.tv-select-grid/);
  const GRID = {};
  const prov = (row, col, name) => ({
    element: name,
    boundary: GRID,
    nav: false,
    rect: rect(240 + col * 160, 260 + row * 62, 148, 50),
  });
  const modal = [
    { element: 'close', boundary: null, nav: false, rect: rect(940, 120, 96, 44) },
    { element: 'auto', boundary: null, nav: false, rect: rect(240, 190, 796, 50) },
    prov(0, 0, '北京'), prov(0, 1, '天津'), prov(0, 2, '河北'), prov(0, 3, '山西'), prov(0, 4, '内蒙古'),
    prov(1, 0, '辽宁'), prov(1, 1, '吉林'), prov(1, 2, '黑龙江'), prov(1, 3, '上海'), prov(1, 4, '江苏'),
  ];
  const at = name => modal.find(c => c.element === name);
  assert.equal(pickSpatialCandidate(modal, at('auto'), 'ArrowDown')?.element, '河北');
  assert.equal(pickSpatialCandidate(modal, at('河北'), 'ArrowUp')?.element, 'auto');
  assert.equal(pickSpatialCandidate(modal, at('auto'), 'ArrowUp')?.element, 'close');
  assert.equal(pickSpatialCandidate(modal, at('北京'), 'ArrowLeft'), null);
  assert.equal(pickSpatialCandidate(modal, at('北京'), 'ArrowRight')?.element, '天津');
  assert.equal(pickSpatialCandidate(modal, at('内蒙古'), 'ArrowRight'), null);
  assert.equal(pickSpatialCandidate(modal, at('北京'), 'ArrowDown')?.element, '辽宁');
  assert.equal(pickSpatialCandidate(modal, at('江苏'), 'ArrowUp')?.element, '内蒙古');
});

test('TV detail hero action row keeps play/cache/favorite side-by-side above episodes with clean D-pad edges', () => {
  assert.match(TV_GRID_SELECTORS, /\.tv-detail-actions/);
  const ACTIONS = {}, EPISODES = {};
  const detail = [
    nav('发现', 40), nav('直播', 116), nav('搜索', 192), nav('追剧', 268),
    { element: 'back', boundary: null, nav: false, rect: rect(240, 24, 92, 48) },
    { element: 'play', boundary: ACTIONS, nav: false, rect: rect(444, 174, 224, 52) },
    { element: 'cache', boundary: ACTIONS, nav: false, rect: rect(680, 174, 108, 52) },
    { element: 'fav', boundary: ACTIONS, nav: false, rect: rect(800, 174, 114, 52) },
    { element: 'ep1', boundary: EPISODES, nav: false, rect: rect(240, 356, 72, 58) },
    { element: 'ep2', boundary: EPISODES, nav: false, rect: rect(324, 356, 72, 58) },
    { element: 'ep3', boundary: EPISODES, nav: false, rect: rect(408, 356, 72, 58) },
    { element: 'ep4', boundary: EPISODES, nav: false, rect: rect(492, 356, 72, 58) },
  ];
  const at = name => detail.find(c => c.element === name);
  assert.equal(pickSpatialCandidate(detail, at('play'), 'ArrowRight')?.element, 'cache');
  assert.equal(pickSpatialCandidate(detail, at('cache'), 'ArrowRight')?.element, 'fav');
  assert.equal(pickSpatialCandidate(detail, at('fav'), 'ArrowRight'), null);
  assert.equal(pickSpatialCandidate(detail, at('fav'), 'ArrowLeft')?.element, 'cache');
  assert.equal(pickSpatialCandidate(detail, at('play'), 'ArrowLeft')?.element, '搜索');
  assert.equal(pickSpatialCandidate(detail, at('play'), 'ArrowUp')?.element, 'back');
  assert.equal(pickSpatialCandidate(detail, at('back'), 'ArrowDown')?.element, 'play');
  assert.equal(pickSpatialCandidate(detail, at('play'), 'ArrowDown')?.element, 'ep4');
  assert.equal(pickSpatialCandidate(detail, at('ep4'), 'ArrowUp')?.element, 'play');
});
