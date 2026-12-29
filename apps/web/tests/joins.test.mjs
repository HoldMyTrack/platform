import assert from 'node:assert/strict';
import { test } from 'node:test';
import { joinChoices, joinOf, sameJoin } from '../src/draw/joins.ts';

const KINDS = [{ id: 'trails', label: 'Trails', max_km: 60 }, { id: 'canals', label: 'Canals', max_km: 30 }];

test('the row offers every kind the server names, then the straight line', () => {
  assert.deepEqual(joinChoices(KINDS), [{ mode: 'paths', kind: 'trails' }, { mode: 'paths', kind: 'canals' }, { mode: 'freehand' }]);
});

test('one choice is pressed for a mode and a kind, and none with another tool in hand', () => {
  const pressed = (value) => joinChoices(KINDS).map((join) => sameJoin(value, join));
  assert.deepEqual(pressed(joinOf('paths', 'canals')), [false, true, false]);
  assert.deepEqual(pressed(joinOf('freehand', 'canals')), [false, false, true], 'a kind picked before a straight line is not pressed');
  assert.deepEqual(pressed(null), [false, false, false]);
});
