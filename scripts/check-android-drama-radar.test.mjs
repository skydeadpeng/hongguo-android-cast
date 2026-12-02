import test from 'node:test';
import assert from 'node:assert/strict';
import {
  RADAR_SUBTABS,
  DEFAULT_RADAR_DASHBOARD_URL,
  formatRadarCount,
  normalizeRadarPayload,
  resolveBoardTrend,
} from '../src/android/drama-radar.mjs';

test('formatRadarCount formats wan/yi with optional sign', () => {
  assert.equal(formatRadarCount(397000, true), '+39.7万');
  assert.equal(formatRadarCount(-5677000, true), '-567.7万');
  assert.equal(formatRadarCount(125000000, false), '1.25亿');
  assert.equal(formatRadarCount(850, false), '850');
  assert.equal(formatRadarCount('bad'), '');
});

test('normalizeRadarPayload rejects invalid schemas and sanitizes valid payloads', () => {
  assert.equal(normalizeRadarPayload(null), null);
  assert.equal(normalizeRadarPayload({ schema: 2, date: '2026-12-02', lists: {} }), null);
  assert.equal(normalizeRadarPayload({ schema: 1, date: 'invalid', lists: {} }), null);

  const normalized = normalizeRadarPayload({
    schema: 1,
    date: '2026-12-02',
    prev_date: '2026-12-01',
    history_days: 51,
    dashboard_url: 'javascript:alert(1)',
    insights: [
      { kind: 'top', text: '热播榜第一：《测试剧》', series_id: '7711774188112972825' },
      { kind: 'bad', text: '   ' },
    ],
    rising_tags: [
      { tag: '异界', count: 14, momentum: 9.39 },
    ],
    lists: {
      potential: [
        {
          series_id: '7710256218245172248',
          title: '暴雨送救命心脏',
          cover: 'https://p3-novel.byteimg.com/novel-pic/abc~tplv-shrink:640:0.webp',
          episodes: 86,
          tags: ['都市', '奇幻脑洞', '直播', '多余'],
          heat: 56591294,
          heat_text: '5659.1万',
          rating: 8.7,
          score: 90,
          reasons: ['热播榜上升 37 位', '热度日增 +5.2%'],
          metric: '潜力 90',
        },
        {
          series_id: 'not-numeric',
          title: '非法ID应过滤',
        },
      ],
      fav: [],
      rank_up: [],
      heat_rate: [],
      new_entries: [],
      fav_7d: [],
    },
    board_trends: {
      '7710256218245172248': {
        boards: { hot: { r: 26, d: 37, st: 2 }, ai: { r: 8, b: 'new' } },
        rating: 8.7,
        d_fav: 132000,
        score: 90.0,
      },
    },
  });

  assert.ok(normalized);
  assert.equal(normalized.date, '2026-12-02');
  assert.equal(normalized.historyDays, 51);
  // Malicious dashboard_url falls back to the safe default.
  assert.equal(normalized.dashboardUrl, DEFAULT_RADAR_DASHBOARD_URL);
  assert.equal(normalized.insights.length, 1);
  assert.equal(normalized.risingTags[0].tag, '异界');
  assert.equal(normalized.risingTags[0].momentum, 9.4);
  assert.equal(normalized.lists.potential.length, 1);
  assert.equal(normalized.lists.potential[0].seriesId, '7710256218245172248');
  assert.equal(normalized.lists.potential[0].tags.length, 3);
  assert.equal(normalized.lists.potential[0].radarMetric, '潜力 90');
  assert.equal(normalized.lists.potential[0].radarTone, 'score');
  assert.equal(RADAR_SUBTABS.length, 6);

  const hotOverlay = resolveBoardTrend(normalized, 'hot-drama', '7710256218245172248');
  assert.deepEqual(
    { pill: hotOverlay.pill, tone: hotOverlay.tone, extra: hotOverlay.extra },
    { pill: '↑37', tone: 'up', extra: '8.7分 · 藏+13.2万' },
  );

  const aiOverlay = resolveBoardTrend(normalized, 'hot-ai-drama', '7710256218245172248');
  assert.equal(aiOverlay.pill, 'NEW');
  assert.equal(aiOverlay.tone, 'new');
  assert.equal(resolveBoardTrend(normalized, 'hot-drama', '999999'), null);
});
