import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ALL_TIME, inDates } from '../src/ui/dateFilter.ts';

test("Dates match a track by its own local day, both ends included", () => {
  // 1 Oct, 21:30 in New York: already 2 Oct in UTC.
  const evening = { startedAt: '2026-10-02T01:30:00Z', timezone: 'America/New_York' };
  assert.equal(inDates(evening, ALL_TIME), true);
  assert.equal(inDates(evening, { after: '2026-10-01', before: '2026-10-01' }), true);
  assert.equal(inDates(evening, { after: '2026-10-02', before: null }), false);
  assert.equal(inDates(evening, { after: null, before: '2026-09-30' }), false);
});
