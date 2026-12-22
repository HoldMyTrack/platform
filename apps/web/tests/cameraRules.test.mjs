import { test } from 'node:test';
import assert from 'node:assert/strict';
import { listQuery, tracksQuery } from '../src/map/trackQuery.ts';
import { firstListFit, linkDropped, linkFlies } from '../src/map/cameraRules.ts';

const track = (id, startedAt, { bbox = [0, 0, 1, 1], pending = false } = {}) => ({ id, startedAt, bbox, pending });
const older = track('older', '2026-09-01T08:00:00Z');
const newer = track('newer', '2026-09-03T08:00:00Z');

test("inside a Trip the first list fits all of it, Pending left out", () => {
  const pending = track('pending', '2026-09-05T08:00:00Z', { pending: true });
  assert.deepEqual(firstListFit([older, newer, pending], 's', false), [older, newer]);
});

test('a Trip with nothing drawn waits', () => {
  assert.equal(firstListFit([track('x', '2026-09-01T00:00:00Z', { bbox: null })], 's', false), null);
});

test('without a Trip, or with a view in the URL, the list moves no camera', () => {
  assert.deepEqual(firstListFit([older, newer], null, false), []);
  assert.deepEqual(firstListFit([older, newer], 's', true), []);
});

test('the list is the open Trip, else the area under Dates; the tracks never take the area', () => {
  const dates = { after: '2026-09-01', before: null };
  const area = [8, 47, 9, 48];
  assert.deepEqual(listQuery('s', dates, area), { trip: { trip: 's' } });
  assert.deepEqual(listQuery(null, dates, area), { area: { from: '2026-09-01', bbox: area } });
  assert.equal(listQuery(null, dates, null), null);
  assert.deepEqual(tracksQuery(null, { after: null, before: '2026-09-02' }), { to: '2026-09-02' });
  assert.deepEqual(tracksQuery(null, { after: null, before: null }), {});
  assert.deepEqual(tracksQuery('s', dates), { trip: 's' });
});

test("a Library link's camera goes to its track unless the person has moved on", () => {
  assert.equal(linkFlies({ flown: true, moved: false }, true), true, 'the flight landed');
  assert.equal(linkFlies({ flown: false, moved: false }, true), true, 'nothing flew');
  assert.equal(linkFlies({ flown: false, moved: false }, false), true, 'Dates cleared before the flight');
  assert.equal(linkFlies({ flown: true, moved: false }, false), false, 'Dates cleared after it');
  assert.equal(linkFlies({ flown: true, moved: true }, true), false, 'the map moved after it');
});

test('a Library link is dropped once the person goes on to other Dates or another track', () => {
  const link = { id: 'a', dayShown: true };
  const still = { datesKept: true, flyRequest: true, focused: null };
  assert.equal(linkDropped(link, still), false, "the link's own flight, or a click on the empty map");
  assert.equal(linkDropped(link, { ...still, datesKept: false }), true, 'other Dates');
  assert.equal(linkDropped({ ...link, dayShown: false }, { ...still, datesKept: false }), false, 'set while the map was loading');
  assert.equal(linkDropped(link, { ...still, datesKept: false, flyRequest: false }), false, 'Dates cleared');
  assert.equal(linkDropped(link, { ...still, focused: 'b' }), true, 'another track');
  assert.equal(linkDropped(link, { ...still, focused: 'a' }), false);
});
