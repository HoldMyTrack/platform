import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ALL_TIME, inDates } from '../src/ui/dateFilter.ts';
import { formatStarted } from '../src/ui/format.ts';

test("Dates match a track by its own local day, both ends included", () => {
  const evening = { startedLocal: '2026-10-01T21:30:00' };
  assert.equal(inDates(evening, ALL_TIME), true);
  assert.equal(inDates(evening, { after: '2026-10-01', before: '2026-10-01' }), true);
  assert.equal(inDates(evening, { after: '2026-10-02', before: null }), false);
  assert.equal(inDates(evening, { after: null, before: '2026-09-30' }), false);
});

test("an old track shows and is dated by the server's local start, not the browser's zone data", () => {
  // Midnight in Oslo, 1965: Intl's Europe/Oslo says 3 July, 11 PM.
  const old = { startedLocal: '1965-07-04T00:00:00' };
  assert.equal(inDates(old, { after: '1965-07-04', before: '1965-07-04' }), true);
  assert.match(formatStarted(old.startedLocal), /^Jul 4, 1965, 12:00\sAM$/);
  assert.match(formatStarted('0812-06-24T09:05:00'), /^Jun 24, 812, 09:05\sAM$/);
});
