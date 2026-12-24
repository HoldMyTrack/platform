import { test } from 'node:test';
import assert from 'node:assert/strict';
// Plain .mjs, like the other unit tests: Node strips the types from the imported .ts module.
import { nearestOnLine } from '../src/draw/drawTools.ts';
import { pointAt } from '../src/draw/drawing.ts';

const A = { lng: 12.49, lat: 41.9 };
const B = { lng: 12.491, lat: 41.9 };
const C = { lng: 12.492, lat: 41.9 };

test('a click finds the nearest place along the line', () => {
  const d = { points: [A, B, C], legs: [{ mode: 'freehand' }, { mode: 'freehand' }], trackType: 'walk' };
  assert.ok(Math.abs(nearestOnLine(d, { lng: 12.4905, lat: 41.9002 }) - 0.5) < 1e-6);
  assert.equal(nearestOnLine(d, { lng: 12.4925, lat: 41.9001 }), 2);
  assert.equal(nearestOnLine({ ...d, points: [A], legs: [] }, B), null);
  assert.deepEqual(pointAt(d, 1), B);
  assert.ok(Math.abs(pointAt(d, 0.5).lng - 12.4905) < 1e-9);
});

test('on a leg along a path, a click follows the path', () => {
  // North from A, east, and back south to B.
  const path = [[12.49, 41.9], [12.49, 41.901], [12.491, 41.901], [12.491, 41.9]];
  const d = { points: [A, B], legs: [{ mode: 'paths', kind: 'trails', path, miss: null }], trackType: 'walk' };
  const top = { lng: 12.4905, lat: 41.901 };
  assert.ok(Math.abs(nearestOnLine(d, { lng: 12.4905, lat: 41.9012 }) - 0.5) < 1e-6);
  const mid = pointAt(d, 0.5);
  assert.ok(Math.abs(mid.lng - top.lng) < 1e-9 && Math.abs(mid.lat - top.lat) < 1e-9);
});
