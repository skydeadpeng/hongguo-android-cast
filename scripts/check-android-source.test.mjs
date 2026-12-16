import test from 'node:test';
import assert from 'node:assert/strict';
import { resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
const sourceRoot = resolve(process.env.ANDROID_SOURCE_ROOT || fileURLToPath(new URL('..', import.meta.url)));
const { CATEGORIES, SITE_ORIGIN, extractRouterData, parseCatalog, parseSearch, parseDetail, parsePlayback, createSource, completeDetail } =
  await import(pathToFileURL(resolve(sourceRoot, 'src/android/source.mjs')).href);

const sid = '1234567890123456789', vid = '2345678901234567890';
const card = (overrides = {}) => ({ series_id: sid, series_name: ' 测试短剧 ', series_cover: 'https://cdn.example.net/cover.jpg', series_intro: ' 简介 ', episode_cnt: 80, tags: ['都市', '都市', 1, ' 逆袭 '], episode_right_text: ' 全80集 ', ...overrides });
const html = loaderData => `<script>window._ROUTER_DATA = ${JSON.stringify({ loaderData })};</script>`;
const catalog = (overrides = {}) => html({ category: { isSuccess: true, categoryRoute: { contentType: 'real-drama' }, recommendList: [card()], pagination: { pageNum: 1, totalPages: 8, total: 80 }, ...overrides } });
const search = (overrides = {}) => html({ 'search_(keyword)/page': { searchList: [{ video_data: { ...card(), series_title: ' 搜索结果 ', category_list: [{ name: ' 都市 ' }, { name: '都市' }, {}, null], vid_list: ['999'] } }], total: 22, ...overrides } });
const detail = (overrides = {}, data = {}, key = 'player_(series_id)/page') => html({ [key]: { seriesDetail: card({ vid_list: [vid, '3456789012345678901'], accessible_episode_cnt: 1, ...overrides }), ...data } });
const playerData = (overrides = {}) => ({ isSuccess: true, series_id: sid, vid, seriesDetail: { series_id: sid }, publicVideoSeo: { available: true, seriesId: sid, itemId: vid }, ...overrides });
const video = (overrides = {}) => ({ '@type': 'VideoObject', url: `${SITE_ORIGIN}/player/${sid}/${vid}`, contentUrl: 'https://media.example.net/v.mp4?Range=0-100&token=a%20b&x=1', ...overrides });
const playback = (data = playerData(), objects = [video()], key = 'player_(series_id)/(vid)/page') => html({ [key]: data }) + objects.map(object => `<script type="application/ld+json">${JSON.stringify(object)}</script>`).join('');
const throwsCode = (fn, code) => assert.throws(fn, error => error instanceof Error && error.code === code && /[\u4e00-\u9fff]/.test(error.message));

// All page fixtures are generated here; no real page, media or credentials are stored.
test('exports three immutable phone/TV catalog categories', () => {
  assert.deepEqual(CATEGORIES.map(item => item.id), ['real-drama', 'comic-drama', 'ai-drama']);
  assert.deepEqual(CATEGORIES.map(item => item.label), ['真人剧', '漫剧', 'AI剧']);
  assert(Object.isFrozen(CATEGORIES)); assert(Object.isFrozen(CATEGORIES[0]));
});
test('balanced JSON scanner handles braces, nested arrays and escaped quotes/backslashes', () => {
  const object = { nested: [{ title: 'a } { \\ " 嵌套', inner: { x: 1 } }] };
  assert.deepEqual(extractRouterData(`before<script>_ROUTER_DATA = ${JSON.stringify(object)}; globalThis.__executed=true;</script>`), object);
  assert.equal(globalThis.__executed, undefined);
});
test('scanner rejects empty, non-string, oversized, missing, truncated and JavaScript object payloads', () => {
  for (const value of ['', ' ', null, {}, 'x'.repeat(8 * 1024 * 1024 + 1), '<html/>', '_ROUTER_DATA={"x":{', '_ROUTER_DATA={"x":"unfinished', '_ROUTER_DATA={x:1}', '_ROUTER_DATA={"x":undefined}']) {
    throwsCode(() => extractRouterData(value), 'SOURCE_INVALID');
  }
});
test('catalog maps public metadata and pagination', () => {
  assert.deepEqual(parseCatalog(catalog()), { items: [{ seriesId: sid, title: '测试短剧', coverUrl: 'https://cdn.example.net/cover.jpg', description: '简介', episodeCount: 80, tags: ['都市', '逆袭'], episodeLabel: '全80集' }], page: 1, totalPages: 8, total: 80 });
});
test('catalog selects requested category rather than first unrelated model', () => {
  const page = html({ wrong: { categoryRoute: { contentType: 'real-drama' }, recommendList: [card()] }, correct: { categoryRoute: { contentType: 'ai-drama' }, recommendList: [], pagination: { pageNum: 3 } } });
  assert.deepEqual(parseCatalog(page, { category: 'ai-drama', page: 2 }), { items: [], page: 3, totalPages: 0, total: 0 });
});
test('catalog deduplicates IDs, rejects incomplete cards and defaults optional fields', () => {
  const page = catalog({ recommendList: [card(), card(), null, {}, card({ series_id: 123 }), card({ series_name: '' }), card({ series_id: '../x' }), card({ series_id: '345678', series_cover: 1, series_intro: null, episode_cnt: -1, tags: undefined, episode_right_text: null })], pagination: undefined });
  const result = parseCatalog(page, { page: 2 });
  assert.equal(result.items.length, 2); assert.equal(result.items[1].coverUrl, ''); assert.deepEqual(result.items[1].tags, []);
  assert.equal(result.items[1].description, ''); assert.equal(result.items[1].episodeCount, 0); assert.equal(result.items[1].episodeLabel, ''); assert.equal(result.page, 2);
});
test('catalog rejects missing/rejected category models and invalid options', () => {
  for (const value of [html({}), catalog({ isSuccess: false }), catalog({ recommendList: null })]) throwsCode(() => parseCatalog(value), 'SOURCE_INVALID');
  for (const options of [{ category: 'comic' }, { category: '../x' }, { page: 0 }, { page: '1' }, { page: NaN }]) throwsCode(() => parseCatalog(catalog(), options), 'INVALID_INPUT');
});
test('search preserves total episode count and does not turn preview vids into a full episode list', () => {
  const result = parseSearch(search()); assert.equal(result.total, 22);
  assert.equal(result.items[0].episodeCount, 80); assert.equal(result.items[0].title, '搜索结果');
  assert.deepEqual(result.items[0].tags, ['都市']); assert.equal('episodes' in result.items[0], false);
});
test('search reads the official totalCount field before legacy pagination totals', () => {
  assert.equal(parseSearch(search({ totalCount: 51 })).total, 51);
  assert.equal(parseSearch(search({ totalCount: '52', total: undefined })).total, 52);
  assert.equal(parseSearch(search({ totalCount: 0, searchList: [] })).total, 0);
});
test('search rejects invalid model and deduplicates/defaults optional data', () => {
  for (const value of [html({}), search({ isSuccess: false }), search({ searchList: {} })]) throwsCode(() => parseSearch(value), 'SOURCE_INVALID');
  const result = parseSearch(search({ total: undefined, searchList: [{ video_data: { series_id: sid, series_title: '剧' } }, { video_data: { series_id: sid, series_title: '重复' } }, {}, null, { video_data: { series_id: '333333', series_title: '' } }] }));
  assert.equal(result.total, 1); assert.deepEqual(result.items[0].tags, []);
  assert.equal(parseSearch(search({ total: undefined, pagination: { total: 5 } })).total, 5);
});
test('detail returns full ordered list with directory availability hints', () => {
  const result = parseDetail(detail(), sid);
  assert.equal(result.seriesId, sid); assert.equal(result.episodeCount, 80);
  assert.equal(result.accessibleEpisodeCount, 1);
  assert.deepEqual(result.episodes, [{ vid, index: 1, webAvailable: true, availability: 'available' }, { vid: '3456789012345678901', index: 2, webAvailable: false, availability: 'unknown' }]);
});
test('a three-episode preview count leaves later full-directory episodes unknown, not locked', () => {
  const result = parseDetail(detail({ vid_list: ['1001', '1002', '1003', '1004', '1005'], accessible_episode_cnt: 3 }), sid);
  assert.equal(result.episodes.length, 5);
  assert.deepEqual(result.episodes.map(episode => episode.availability), ['available', 'available', 'available', 'unknown', 'unknown']);
  assert.equal(result.episodes[3].webAvailable, false);
  assert.equal(result.episodes.some(episode => 'locked' in episode || episode.availability === 'unavailable'), false);
});
test('detail accepts either official player loader key without changing identity checks', () => {
  assert.equal(parseDetail(detail({}, { series_id: sid, vid }, 'player_(series_id)/(vid)/page'), sid).seriesId, sid);
  throwsCode(() => parseDetail(detail({}, { series_id: '333333' }, 'player_(series_id)/(vid)/page'), sid), 'IDENTITY_MISMATCH');
});
test('detail keeps original episode indexes while deduplicating/filtering invalid vids', () => {
  const result = parseDetail(detail({ vid_list: [vid, vid, null, 123, 'bad', '333333'], accessible_episode_cnt: 8 }), sid);
  assert.deepEqual(result.episodes.map(item => item.index), [1, 6]); assert.equal(result.accessibleEpisodeCount, 2);
  assert.equal(parseDetail(detail({ accessible_episode_cnt: undefined }), sid).accessibleEpisodeCount, 0);
});
test('detail rejects wrong/missing identities, rejected business status or missing required fields', () => {
  for (const value of [html({}), detail({ series_id: '333333' }), detail({}, { series_id: '333333' }), detail({}, { isSuccess: false })]) throwsCode(() => parseDetail(value, sid), 'IDENTITY_MISMATCH');
  for (const value of [detail({ series_name: '' }), detail({ vid_list: null })]) throwsCode(() => parseDetail(value, sid), 'SOURCE_INVALID');
  for (const id of ['', 'a', '1'.repeat(31), 123, null]) throwsCode(() => parseDetail(detail(), id), 'INVALID_INPUT');
});
test('playback binds current identity and removes only Range without rewriting signed query', () => {
  assert.deepEqual(parsePlayback(playback(), sid, vid), { url: 'https://media.example.net/v.mp4?token=a%20b&x=1', seriesId: sid, vid });
  assert.equal(parsePlayback(playback(playerData(), [video({ '@id': `${SITE_ORIGIN}/player/${sid}/${vid}`, contentUrl: 'https://cdn.example.net/a?x=1&amp;range=x&amp;Y=two#part' })]), sid, vid).url, 'https://cdn.example.net/a?x=1&Y=two');
});
test('playback accepts either official loader key only with exact per-item evidence', () => {
  assert.equal(parsePlayback(playback(playerData(), [video()], 'player_(series_id)/page'), sid, vid).vid, vid);
  throwsCode(() => parsePlayback(playback(playerData({ vid: '333333' }), [video()], 'player_(series_id)/page'), sid, vid), 'IDENTITY_MISMATCH');
});
test('a fourth episode can be publicly verified despite a directory preview count of three', () => {
  const fourthVid = '1004';
  const data = playerData({ vid: fourthVid, seriesDetail: { series_id: sid, accessible_episode_cnt: 3, vid_list: ['1001', '1002', '1003', fourthVid] }, publicVideoSeo: { available: true, seriesId: sid, itemId: fourthVid } });
  const object = video({ url: `${SITE_ORIGIN}/player/${sid}/${fourthVid}` });
  assert.equal(parsePlayback(playback(data, [object]), sid, fourthVid).vid, fourthVid);
  throwsCode(() => parsePlayback(playback({ ...data, publicVideoSeo: { available: false, seriesId: sid, itemId: fourthVid } }, [object]), sid, fourthVid), 'EPISODE_UNAVAILABLE');
});
test('playback rejects each independent identity mismatch', () => {
  for (const data of [null, playerData({ isSuccess: false }), playerData({ series_id: '333333' }), playerData({ vid: '333333' }), playerData({ seriesDetail: {} }), playerData({ publicVideoSeo: undefined }), playerData({ publicVideoSeo: { available: true, seriesId: '333333', itemId: vid } }), playerData({ publicVideoSeo: { available: true, seriesId: sid, itemId: '333333' } })]) throwsCode(() => parsePlayback(playback(data), sid, vid), 'IDENTITY_MISMATCH');
});
test('unavailable public episodes return a distinct state, never an app-interface fallback', () => {
  for (const available of [false, null, undefined]) throwsCode(() => parsePlayback(playback(playerData({ publicVideoSeo: { available, seriesId: sid, itemId: vid } })), sid, vid), 'EPISODE_UNAVAILABLE');
});
test('recommended video, foreign/relative player URL and wrong @id never become current playback', () => {
  for (const overrides of [{ url: `${SITE_ORIGIN}/player/333333/${vid}` }, { url: 'https://foreign.example.net/player/' + sid + '/' + vid }, { url: '/player/' + sid + '/' + vid }, { url: 'https://a:b@hongguoduanju.com/player/' + sid + '/' + vid }, { '@id': `${SITE_ORIGIN}/player/${sid}/333333` }, { '@type': 'Article' }, { url: null }]) throwsCode(() => parsePlayback(playback(playerData(), [video(overrides)]), sid, vid), 'NO_PLAYABLE_URL');
});
test('legacy canonical CDN playback still requires independent first-episode evidence', () => {
  const canonical = video({ url: `${SITE_ORIGIN}/player/${sid}`, '@id': `${SITE_ORIGIN}/player/${sid}#video` });
  const data = playerData({ seriesDetail: { series_id: sid, vid_list: [vid, '333333'] } });
  assert.equal(parsePlayback(playback(data, [canonical]), sid, vid).vid, vid);
  for (const seriesDetail of [{ series_id: sid }, { series_id: sid, vid_list: [] }, { series_id: sid, vid_list: ['333333', vid] }, { series_id: sid, vid_list: [Number(vid)] }]) {
    throwsCode(() => parsePlayback(playback(playerData({ seriesDetail }), [canonical]), sid, vid), 'NO_PLAYABLE_URL');
  }
  throwsCode(() => parsePlayback(playback(playerData({ seriesDetail: { series_id: '333333', vid_list: [vid] } }), [canonical]), sid, vid), 'IDENTITY_MISMATCH');
  for (const overrides of [{ url: `${SITE_ORIGIN}/player/333333` }, { '@id': `${SITE_ORIGIN}/player/333333#video` }, { url: `${SITE_ORIGIN}/player/${sid}?vid=333333` }]) {
    throwsCode(() => parsePlayback(playback(data, [{ ...canonical, ...overrides }]), sid, vid), 'NO_PLAYABLE_URL');
  }
});
const canonicalMedia = (overrides = {}) => video({
  url: `${SITE_ORIGIN}/player/${sid}`, '@id': `${SITE_ORIGIN}/player/${sid}#video`,
  contentUrl: `${SITE_ORIGIN}/video/public/${vid}/play.mp4?token=a%2Fb&Range=0-100&x=1`, ...overrides,
});
const laterPlayer = () => playerData({ seriesDetail: { series_id: sid, vid_list: ['111111', vid], accessible_episode_cnt: 1 } });
test('canonical later episode binds official media VID without a preview-count gate', () => {
  for (const key of ['player_(series_id)/(vid)/page', 'player_(series_id)/page']) {
    assert.deepEqual(parsePlayback(playback(laterPlayer(), [canonicalMedia()], key), sid, vid), {
      seriesId: sid, vid, url: `${SITE_ORIGIN}/video/public/${vid}/play.mp4?token=a%2Fb&x=1`,
    });
  }
});
test('canonical media identity works for first, later and missing vid_list with exact router/SEO evidence', () => {
  for (const vid_list of [[vid, '111111'], ['111111', vid], [], undefined]) {
    const data = playerData({ seriesDetail: { series_id: sid, vid_list } });
    assert.equal(parsePlayback(playback(data, [canonicalMedia()]), sid, vid).vid, vid);
  }
});
test('canonical media permits exact @id with fragment and preserves signed media query', () => {
  for (const id of [undefined, `${SITE_ORIGIN}/player/${sid}#video`, `${SITE_ORIGIN}/player/${sid}/${vid}#video`]) {
    assert.equal(parsePlayback(playback(laterPlayer(), [canonicalMedia({ '@id': id,
      contentUrl: `${SITE_ORIGIN}:443/video/public/${vid}/play.mp4?token=a%2fb+Z&amp;%52ange=0&amp;x=%2520#media`,
    })]), sid, vid).url, `${SITE_ORIGIN}/video/public/${vid}/play.mp4?token=a%2fb+Z&x=%2520`);
  }
});
test('canonical media rejects each changed router/SEO identity and unavailable episode', () => {
  for (const data of [playerData({ series_id: '111111' }), playerData({ vid: '111111' }),
    playerData({ seriesDetail: { series_id: '111111' } }),
    playerData({ publicVideoSeo: { seriesId: '111111', itemId: vid, available: true } }),
    playerData({ publicVideoSeo: { seriesId: sid, itemId: '111111', available: true } })]) {
    throwsCode(() => parsePlayback(playback(data, [canonicalMedia()]), sid, vid), 'IDENTITY_MISMATCH');
  }
  for (const available of [false, undefined, null, 1, 'true']) {
    throwsCode(() => parsePlayback(playback(playerData({ publicVideoSeo: { seriesId: sid, itemId: vid, available } }), [canonicalMedia()]), sid, vid), 'EPISODE_UNAVAILABLE');
  }
});
test('canonical later media rejects foreign, malformed and non-matching public episode paths', () => {
  for (const contentUrl of [`${SITE_ORIGIN}/video/public/111111/play.mp4`, `${SITE_ORIGIN}/video/public/${vid}0/play.mp4`,
    `${SITE_ORIGIN}/video/public/${vid}`, `${SITE_ORIGIN}/video/public/${vid}%2Fplay.mp4`, `${SITE_ORIGIN}/video/public/${vid}/../111111/play.mp4`,
    `${SITE_ORIGIN}/other/${vid}/play.mp4`, `https://cdn.example.net/video/public/${vid}/play.mp4`,
    `http://hongguoduanju.com/video/public/${vid}/play.mp4`, `https://user:pass@hongguoduanju.com/video/public/${vid}/play.mp4`,
    `${SITE_ORIGIN}:8443/video/public/${vid}/play.mp4`, `${SITE_ORIGIN}/video/public/${vid}/a b`,
    `${SITE_ORIGIN}/video/public/${vid}/a\\b`, `${SITE_ORIGIN}/video/public/${vid}/a?%zz=1`, null, 123]) {
    throwsCode(() => parsePlayback(playback(laterPlayer(), [canonicalMedia({ contentUrl })]), sid, vid), 'NO_PLAYABLE_URL');
  }
});
test('canonical later media rejects wrong SID, wrong @id and ambiguous canonical query', () => {
  for (const overrides of [{ url: `${SITE_ORIGIN}/player/111111` }, { url: `${SITE_ORIGIN}/player/${sid}?vid=111111` },
    { url: `/player/${sid}` }, { url: `http://hongguoduanju.com/player/${sid}` }, { url: `https://user:pass@hongguoduanju.com/player/${sid}` },
    { '@id': `${SITE_ORIGIN}/player/111111#video` }, { '@id': `${SITE_ORIGIN}/player/${sid}/111111#video` },
    { '@id': `${SITE_ORIGIN}/player/${sid}?vid=111111#video` }]) {
    throwsCode(() => parsePlayback(playback(laterPlayer(), [canonicalMedia(overrides)]), sid, vid), 'NO_PLAYABLE_URL');
  }
});
test('same-series recommended canonical media never replaces requested current episode', () => {
  const recommended = canonicalMedia({ contentUrl: `${SITE_ORIGIN}/video/public/111111/play.mp4` });
  throwsCode(() => parsePlayback(playback(laterPlayer(), [recommended]), sid, vid), 'NO_PLAYABLE_URL');
  assert.equal(parsePlayback(playback(laterPlayer(), [{ '@graph': [recommended, canonicalMedia()] }]), sid, vid).url,
    `${SITE_ORIGIN}/video/public/${vid}/play.mp4?token=a%2Fb&x=1`);
});
test('explicit wrong official media VID cannot use legacy first-episode compatibility', () => {
  const first = playerData({ seriesDetail: { series_id: sid, vid_list: [vid, '111111'] } });
  for (const url of [`${SITE_ORIGIN}/player/${sid}`, `${SITE_ORIGIN}/player/${sid}/${vid}`]) {
    throwsCode(() => parsePlayback(playback(first, [canonicalMedia({ url, contentUrl: `${SITE_ORIGIN}/video/public/111111/play.mp4` })]), sid, vid), 'NO_PLAYABLE_URL');
  }
  assert.equal(parsePlayback(playback(first, [video({ url: `${SITE_ORIGIN}/player/${sid}` })]), sid, vid).url, 'https://media.example.net/v.mp4?token=a%20b&x=1');
});
test('canonical webpage resolution does not trigger App fallback when new matching media is present', async () => {
  const requested = []; let fallbackCalls = 0;
  const source = createSource(async url => { requested.push(url); return playback(laterPlayer(), [canonicalMedia()]); },
    { fallback: async () => { fallbackCalls++; throw new Error('unexpected App fallback'); } });
  assert.equal((await source.playback(sid, vid)).vid, vid);
  assert.equal(fallbackCalls, 0);
  assert.deepEqual(requested, [`${SITE_ORIGIN}/player/${sid}/${vid}`]);
});
test('playback accepts matching VideoObjects in JSON-LD arrays and @graph only', () => {
  const page = playback(playerData(), [{ '@graph': [null, { '@type': 'Article' }, [video()]] }]);
  assert.equal(parsePlayback(page, sid, vid).vid, vid);
});
test('playback skips invalid JSON-LD/non-LD scripts and reports absent media clearly', () => {
  const page = playback(playerData(), []) + '<script type="text/javascript">ignored</script><script type="application/ld+json">bad JSON</script>';
  throwsCode(() => parsePlayback(page, sid, vid), 'NO_PLAYABLE_URL');
  throwsCode(() => parsePlayback(playback(playerData(), [video({ contentUrl: null })]), sid, vid), 'INVALID_MEDIA_URL');
  throwsCode(() => parsePlayback(playback(), sid, 'invalid'), 'INVALID_INPUT');
});
test('media rejects non-HTTPS, local/reserved names, literals, credentials, malformed or unbounded URLs', () => {
  for (const contentUrl of ['http://cdn.example.net/a', 'file:///x', 'javascript:alert(1)', 'https://localhost/a', 'https://a.local/a', 'https://a.internal/a', 'https://a.lan/a', 'https://a.home/a', 'https://a.test/a', 'https://a.invalid/a', 'https://a.example/a', 'https://a.onion/a', 'https://127.0.0.1/a', 'https://0x7f000001/a', 'https://[::1]/a', 'https://8.8.8.8/a', 'https://user:pass@cdn.example.net/a', 'https://cdn.example.net:1234/a', 'https://-bad.example.net/a', 'https://cdn.example.net/a b', 'https://cdn.example.net/a\\b', 'https://cdn.example.net/a?%zz=1', 'https://cdn.example.net/' + 'x'.repeat(16_384), 'not-a-url']) {
    throwsCode(() => parsePlayback(playback(playerData(), [video({ contentUrl })]), sid, vid), 'INVALID_MEDIA_URL');
  }
});
test('invalid cover links are omitted, not requested', () => {
  assert.equal(parseCatalog(catalog({ recommendList: [card({ series_cover: 'http://localhost/x' })] })).items[0].coverUrl, '');
});
test('createSource validates adapter and paths before sending any HTTP request', () => {
  for (const request of [undefined, {}, 'fetch']) throwsCode(() => createSource(request), 'INVALID_INPUT');
  let calls = 0; const source = createSource(() => { calls++; return catalog(); });
  for (const action of [() => source.catalog('comic'), () => source.catalog('real-drama', -1), () => source.search(' '), () => source.search(null), () => source.search('x'.repeat(101)), () => source.detail('../'), () => source.playback(sid, 123)]) throwsCode(action, 'INVALID_INPUT');
  assert.equal(calls, 0); assert(Object.isFrozen(source));
});
test('createSource uses independent official HTTPS paths and encodes Unicode/search delimiters', async () => {
  const urls = [];
  const source = createSource(async url => { urls.push(url); return url.includes('/category/') ? catalog() : url.includes('/search/') ? search() : url.endsWith(`/${vid}`) ? playback() : detail(); });
  await source.catalog(); await source.catalog('real-drama', 2); await source.search(' 短剧 /?& '); await source.detail(sid); await source.playback(sid, vid);
  assert.deepEqual(urls, [`${SITE_ORIGIN}/category/real-drama`, `${SITE_ORIGIN}/category/real-drama?page=2`, `${SITE_ORIGIN}/search/${encodeURIComponent('短剧 /?&')}`, `${SITE_ORIGIN}/player/${sid}`, `${SITE_ORIGIN}/detail?series_id=${sid}`, `${SITE_ORIGIN}/player/${sid}/${vid}`]);
});
test('createSource resolves an unknown directory episode on demand without a count gate', async () => {
  const fourthVid = '1004', urls = [];
  const source = createSource(async url => {
    urls.push(url);
    if (url.endsWith(`/${fourthVid}`)) return playback(playerData({ vid: fourthVid, publicVideoSeo: { available: true, seriesId: sid, itemId: fourthVid } }), [video({ url: `${SITE_ORIGIN}/player/${sid}/${fourthVid}` })]);
    return detail({ vid_list: ['1001', '1002', '1003', fourthVid], accessible_episode_cnt: 3 });
  });
  assert.equal((await source.detail(sid)).episodes[3].availability, 'unknown');
  assert.equal((await source.playback(sid, fourthVid)).vid, fourthVid);
  assert.deepEqual(urls, [`${SITE_ORIGIN}/player/${sid}`, `${SITE_ORIGIN}/detail?series_id=${sid}`, `${SITE_ORIGIN}/player/${sid}/${fourthVid}`]);
});
test('concurrent identical requests share one operation, success is cached and expires', async () => {
  let calls = 0; const source = createSource(async () => { calls++; return catalog(); });
  const [a, b] = await Promise.all([source.catalog(), source.catalog()]);
  assert.strictEqual(a, b); assert.strictEqual(await source.catalog(), a); assert.equal(calls, 1);
  const now = Date.now;
  try { Date.now = () => now() + 31_000; await source.catalog(); } finally { Date.now = now; }
  assert.equal(calls, 2);
});
test('request errors and invalid HTML are not cached, immediate retry succeeds', async () => {
  let calls = 0;
  const source = createSource(async () => { calls++; if (calls === 1) throw new Error('网络失败'); return calls === 2 ? '' : catalog(); });
  await assert.rejects(source.catalog(), /网络失败/); await assert.rejects(source.catalog(), /来源页面为空/);
  assert.equal((await source.catalog()).items.length, 1); assert.equal(calls, 3);
});
test('cache is bounded to 64 successful pages', async () => {
  let calls = 0; const source = createSource(async () => { calls++; return catalog(); });
  for (let page = 1; page <= 65; page++) await source.catalog('real-drama', page);
  await source.catalog(); assert.equal(calls, 66);
});

// 2026-11-27: the official page lists only its accessible episodes, by obfuscated token (upstream #217).
const tokens = ['v1_5DC8VBWf14_jqPcnhiSPfJ6fiGI', 'v1_2VMvyadqPpt6G-ZZqkmCa18eFHw', 'v1_q8HExAwWPUBqpvQw_DdZQ9vFYP0'];
const tokenPage = (overrides = {}, data = {}, key = 'player_(series_id)/page') =>
  detail({ vid_list: tokens, accessible_episode_cnt: 3, episode_cnt: 71, ...overrides }, data, key);
const appRows = count => ({ seriesId: sid, title: ' App 标题 ', coverUrl: 'https://cdn.example.net/app.jpg', description: 'App 简介', episodeLabel: '全71集', source: 'app',
  episodes: Array.from({ length: count }, (_, i) => ({ vid: `90000000000000000${String(i + 1).padStart(2, '0')}`, index: i + 1, webAvailable: true, availability: 'available' })) });
test('token page is an incomplete preview: no numeric episode, its accessible tokens in order', () => {
  const page = parseDetail(tokenPage(), sid);
  assert.equal(page.complete, false); assert.equal(page.episodes.length, 0); assert.equal(page.episodeCount, 71);
  assert.deepEqual(page.webIds, tokens); assert.equal(page.title, '测试短剧'); assert.equal(page.accessibleEpisodeCount, 0);
  assert.deepEqual(parseDetail(tokenPage({}, { isSuccess: true }, 'detail_page'), sid).webIds, tokens, 'detail route serves the same preview');
  assert.deepEqual(parseDetail(tokenPage({ vid_list: [...tokens, tokens[0], 'v1_x'] }), sid).webIds, tokens, 'duplicates and malformed tokens are dropped');
  assert.deepEqual(parseDetail(tokenPage({ vid_list: tokens, accessible_episode_cnt: 2 }), sid).webIds, tokens.slice(0, 2), 'only accessible tokens are web episodes');
  throwsCode(() => parseDetail(tokenPage({ series_id: '333333' }), sid), 'IDENTITY_MISMATCH');
  // A page that lists only the accessible prefix of a longer series, numerically, is a preview too.
  const numeric = parseDetail(detail({ vid_list: ['1001', '1002', '1003'], accessible_episode_cnt: 3, episode_cnt: 71 }), sid);
  assert.equal(numeric.complete, false); assert.deepEqual(numeric.webIds, ['1001', '1002', '1003']); assert.equal(numeric.episodes.length, 3);
  for (const full of [detail(), detail({ vid_list: ['1001', '1002', '1003', '1004', '1005'], accessible_episode_cnt: 3 })].map(page => parseDetail(page, sid))) {
    assert.equal('complete' in full, false); assert.equal('webIds' in full, false); assert.equal(full.episodeCount, 80);
  }
});
test('a preview is completed by the App list; its web ids bind to the leading episodes', async () => {
  const calls = [];
  const source = createSource(async url => { calls.push(`page ${url}`); return tokenPage(); }, { appDetail: async params => { calls.push(params); return appRows(71); } });
  const item = await source.detail(sid);
  assert.equal(item.episodes.length, 71); assert.equal(item.episodeCount, 71); assert.equal(item.accessibleEpisodeCount, 3);
  assert.deepEqual(item.episodes.slice(0, 4).map(episode => episode.webAvailable), [true, true, true, false]);
  assert.equal(item.episodes[70].index, 71); assert.equal(item.episodes[70].availability, 'unknown');
  assert.equal(item.title, '测试短剧'); assert.equal(item.coverUrl, 'https://cdn.example.net/cover.jpg'); assert.deepEqual(item.tags, ['都市', '逆袭']);
  assert.equal('complete' in item, false); assert.equal('webIds' in item, false); assert.equal('source' in item, false);
  const appCalls = calls.filter(call => typeof call === 'object');
  assert.deepEqual(appCalls, [{ seriesId: sid, webIds: tokens }]);
  assert.equal(calls.filter(call => typeof call === 'string').length, 2, 'both page routes race once');
  assert.strictEqual(await source.detail(sid), item); assert.equal(calls.length, 3, 'the completed detail is cached');
});
test('without an App list a token page fails clearly, a numeric preview stays usable', async () => {
  const bare = createSource(async () => tokenPage());
  await assert.rejects(bare.detail(sid), error => error.code === 'DETAIL_UNAVAILABLE' && /分集/.test(error.message));
  let asked = 0;
  const failing = createSource(async () => tokenPage(), { appDetail: async () => { asked++; throw Object.assign(new Error('分集接口未返回数据，请稍后重试'), { code: 'EMPTY_RESPONSE' }); } });
  await assert.rejects(failing.detail(sid), /分集接口未返回数据/); assert.equal(asked, 1);
  const numeric = createSource(async () => detail({ vid_list: ['1001', '1002', '1003'], accessible_episode_cnt: 3, episode_cnt: 71 }),
    { appDetail: async () => { throw new Error('分集接口未返回数据'); } });
  const kept = await numeric.detail(sid);
  assert.equal(kept.episodes.length, 3); assert.equal(kept.episodes[0].vid, '1001'); assert.equal(kept.episodeCount, 71); assert.equal('complete' in kept, false);
});
test('App list must match the series and hold unique numeric episodes', async () => {
  throwsCode(() => createSource(async () => tokenPage(), { appDetail: 'fetch' }), 'INVALID_INPUT');
  for (const app of [null, { ...appRows(3), seriesId: '333333' }, { ...appRows(3), episodes: [] }, { ...appRows(3), episodes: [{ vid: tokens[0] }] },
    { ...appRows(2), episodes: [{ vid: '1001' }, { vid: '1001' }] }, appRows(2001), { ...appRows(2), episodes: null }]) {
    const source = createSource(async () => tokenPage(), { appDetail: async () => app });
    await assert.rejects(source.detail(sid), error => error.code === 'DETAIL_UNAVAILABLE');
  }
  const page = parseDetail(tokenPage(), sid);
  const merged = completeDetail(page, { seriesId: sid, title: 'App 标题', coverUrl: 'https://cdn.example.net/app.jpg', episodes: appRows(2).episodes }, sid);
  assert.equal(merged.title, '测试短剧'); assert.equal(merged.coverUrl, 'https://cdn.example.net/cover.jpg'); assert.equal(merged.episodes.length, 2);
  assert.equal(completeDetail({ ...page, title: '', coverUrl: '' }, { seriesId: sid, title: 'App 标题', coverUrl: 'http://127.0.0.1/x', episodes: appRows(1).episodes }, sid).title, 'App 标题');
});
test('when official web detail lacks _ROUTER_DATA, detail and auto playback fall back to App cleanly', async () => {
  const challengeHtml = '<html><head><meta charset="UTF-8"/></head><body></body><script>window._$jsvmprt=1;</script></html>';
  const bare = createSource(async () => challengeHtml);
  await assert.rejects(bare.detail(sid), error => error.code === 'DETAIL_UNAVAILABLE');

  const webCalls = [];
  const appCalls = [];
  let playFallbackCalls = 0;
  const otherSid = '7717682679008742424';
  const source = createSource(
    async url => { webCalls.push(url); return challengeHtml; },
    {
      appDetail: async params => {
        appCalls.push(params);
        return {
          ...appRows(12),
          seriesId: params.seriesId,
          tags: ['奇幻', '冒险', '奇幻'],
          multiSeason: true,
          seasonIndex: 4,
        };
      },
      fallback: async (requestedVid, opts) => {
        playFallbackCalls++;
        return { url: 'https://cdn.example.net/app-1080p.mp4', vid: requestedVid, seriesId: opts.seriesId, source: 'app', quality: '1080p', width: 1080, height: 1920 };
      },
    }
  );
  const first = await source.detail(sid);
  assert.equal(first.seriesId, sid);
  assert.equal(first.title, 'App 标题');
  assert.equal(first.coverUrl, 'https://cdn.example.net/app.jpg');
  assert.equal(first.description, 'App 简介');
  assert.equal(first.episodeLabel, '全71集');
  assert.deepEqual(first.tags, ['奇幻', '冒险']);
  assert.equal(first.multiSeason, true);
  assert.equal(first.seasonIndex, 4);
  assert.equal(first.episodes.length, 12);
  assert.equal(first.accessibleEpisodeCount, 0);
  assert.equal(first.episodes[0].webAvailable, false);
  assert.deepEqual(appCalls, [{ seriesId: sid, webIds: [] }]);
  assert.equal(webCalls.length, 2, 'initial detail probed both web routes once');

  // Subsequent series detail & auto playback skip dead web routes during the penalty window.
  const second = await source.detail(otherSid);
  assert.equal(second.seriesId, otherSid);
  assert.equal(webCalls.length, 2, 'second series detail went straight to App without dead web probes');
  const played = await source.playback(sid, first.episodes[0].vid, { quality: 'auto' });
  assert.equal(played.source, 'app');
  assert.equal(playFallbackCalls, 1);
  assert.equal(webCalls.length, 2, 'auto playback skipped dead web routes during penalty window');
});
