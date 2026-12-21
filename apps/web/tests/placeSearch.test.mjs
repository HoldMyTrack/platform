import { test } from 'node:test';
import assert from 'node:assert/strict';
// searchText, reusesOutcome and placeBox are shared rules: testdata/client-rules/place-*.json.
import { viewParam } from '../src/map/placeSearch.ts';

test('the view goes as west,south,east,north', () => {
  assert.equal(viewParam(12.48, 41.88, 12.5, 41.9), '12.4800,41.8800,12.5000,41.9000');
});
