import test from 'node:test';
import assert from 'node:assert/strict';
import {
  HOT_SUGGESTIONS_TTL_MS,
  buildSearchSuggestions,
  normalizeHotRankItems,
  readHotRankSuggestions,
  rememberHotRankSuggestions,
  resetHotRankSuggestionsForTest,
} from '../src/android/search-suggestions.mjs';

const SAMPLE_HOT = {
  items: [
    { series_id: '740001', title: '家里家外', rank: 1, heat: '985万', tags: ['年代', '温情'] },
    { series_id: '740002', title: '好一个乖乖女', rank: 2, heat: '920万', tags: ['都市', '甜宠'] },
    { series_id: '740003', title: '重生后我成了首富', rank: 3, heat: '860万', tags: ['重生', '逆袭'] },
    { series_id: '740004', title: '家里家外', rank: 4, heat: '800万', tags: ['重复项应去重'] },
  ],
};

test('idle search displays deduplicated hot-rank drama chips with rank and heat badges', () => {
  const normalized = normalizeHotRankItems(SAMPLE_HOT);
  assert.equal(normalized.length, 3);
  const idle = buildSearchSuggestions({ keyword: '', submittedQuery: '', hotItems: normalized });
  assert.equal(idle.mode, 'hot');
  assert.equal(idle.items.length, 3);
  assert.equal(idle.items[0].title, '家里家外');
  assert.equal(idle.items[0].rank, 1);
  assert.equal(idle.items[0].badge, '985万');
});

test('realtime typing ranks prefix, subsequence, tag, and history/library matches', () => {
  const hot = normalizeHotRankItems(SAMPLE_HOT);
  // Subsequence match: "乖女" -> "好一个乖乖女"
  const subseq = buildSearchSuggestions({
    keyword: '乖女',
    submittedQuery: '',
    hotItems: hot,
    historyKeywords: ['霸道总裁'],
  });
  assert.equal(subseq.mode, 'realtime');
  assert.equal(subseq.items[0].title, '好一个乖乖女');

  // Tag match: "甜宠" -> "好一个乖乖女" with matched tag badge
  const byTag = buildSearchSuggestions({
    keyword: '甜宠',
    submittedQuery: '',
    hotItems: hot,
  });
  assert.equal(byTag.mode, 'realtime');
  assert.equal(byTag.items[0].title, '好一个乖乖女');
  assert.equal(byTag.items[0].badge, '甜宠');

  // History + library prefix boost
  const boosted = buildSearchSuggestions({
    keyword: '重生',
    submittedQuery: '',
    hotItems: hot,
    historyKeywords: ['重生之巅'],
    libraryItems: [{ seriesId: '740999', title: '重生小医仙' }],
  });
  assert.equal(boosted.mode, 'realtime');
  assert.deepEqual(
    boosted.items.map(i => i.title),
    ['重生之巅', '重生后我成了首富', '重生小医仙']
  );

  // Once submittedQuery equals keyword, hide live suggestions so results take center stage
  const afterSubmit = buildSearchSuggestions({
    keyword: '家里家外',
    submittedQuery: '家里家外',
    hotItems: hot,
  });
  assert.equal(afterSubmit.mode, 'none');
  assert.equal(afterSubmit.items.length, 0);
});

test('hot-rank memory cache honors 10-minute TTL', () => {
  resetHotRankSuggestionsForTest();
  assert.equal(readHotRankSuggestions(1000).length, 0);
  rememberHotRankSuggestions(SAMPLE_HOT, 1000);
  assert.equal(readHotRankSuggestions(1000 + HOT_SUGGESTIONS_TTL_MS - 1).length, 3);
  assert.equal(readHotRankSuggestions(1000 + HOT_SUGGESTIONS_TTL_MS + 1).length, 0);
  resetHotRankSuggestionsForTest();
});
