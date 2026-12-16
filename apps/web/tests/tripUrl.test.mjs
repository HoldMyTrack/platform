import { test } from 'node:test';
import assert from 'node:assert/strict';
import { initialPanelTab, initialSheetOpen, tripParam, urlWithTrip } from '../src/map/tripUrl.ts';

test('the Trip is read from the query', () => {
  assert.equal(tripParam('?trip=abc&x=1'), 'abc');
  assert.equal(tripParam('?trip='), null);
  assert.equal(tripParam(''), null);
});

test('setting and removing the Trip keeps the hash and other parameters', () => {
  const location = { pathname: '/', search: '?x=1', hash: '#12/59.4/24.7' };
  assert.equal(urlWithTrip(location, 's1'), '/?x=1&trip=s1#12/59.4/24.7');
  assert.equal(urlWithTrip({ ...location, search: '?trip=s1' }, null), '/#12/59.4/24.7');
});

const none = { trips: false, private: false };
const trips = { trips: true, private: false };
const privacy = { trips: false, private: true };

test('the panel opens on the tab the link names, an arriving track first', () => {
  assert.equal(initialPanelTab('?trip=s1', true, privacy), 'tracks');
  assert.equal(initialPanelTab('?trip=s1', false, privacy), 'trips');
  assert.equal(initialPanelTab('', false, trips), 'trips');
  assert.equal(initialPanelTab('', false, privacy), 'private');
  assert.equal(initialPanelTab('', false, none), 'tracks');
});

test('a phone opens the panel on a link to a tab, and leaves the map in view for a track or a Trip', () => {
  assert.equal(initialSheetOpen('', false, trips), true);
  assert.equal(initialSheetOpen('', false, privacy), true);
  assert.equal(initialSheetOpen('', true, trips), false);
  assert.equal(initialSheetOpen('?trip=s1', false, trips), false);
  assert.equal(initialSheetOpen('', false, none), false);
});
