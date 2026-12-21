import { test } from 'node:test';
import assert from 'node:assert/strict';
// searchText, reusesOutcome and placeBox are shared rules: testdata/client-rules/place-*.json.
import { announcement, currentAnswer, viewParam } from '../src/map/placeSearch.ts';

test('the view goes as west,south,east,north', () => {
  assert.equal(viewParam(12.48, 41.88, 12.5, 41.9), '12.4800,41.8800,12.5000,41.9000');
});

const done = (q, n) => ({ q, state: 'done', result: { places: Array.from({ length: n }, () => ({})), source: 'nominatim' } });

test('an answer shows only while the box says what it asked for, space aside', () => {
  const answer = done('Berea', 1);
  assert.equal(currentAnswer(answer, ' Berea '), answer);
  assert.equal(currentAnswer(answer, 'Bere'), null);
  assert.equal(currentAnswer(null, 'Berea'), null);
});

test('a screen reader hears the search, none, or how many; a failure is its own alert', () => {
  assert.deepEqual(announcement({ q: 'x', state: 'loading' }), { key: 'searching' });
  assert.deepEqual(announcement(done('x', 0)), { key: 'none' });
  assert.deepEqual(announcement(done('x', 3)), { key: 'found', n: 3 });
  assert.equal(announcement({ q: 'x', state: 'failed', message: 'down' }), null);
});
