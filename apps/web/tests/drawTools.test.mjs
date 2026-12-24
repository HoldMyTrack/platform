import { test } from 'node:test';
import assert from 'node:assert/strict';
// Plain .mjs, like the other unit tests: Node strips the types from the imported .ts module.
import { clampKnobs, defaultKnobs, nearestOnLine, nearestPoint, placeKnobs, toolOutcome } from '../src/draw/drawTools.ts';
import { pointAt } from '../src/draw/drawing.ts';

const A = { lng: 12.49, lat: 41.9 };
const B = { lng: 12.491, lat: 41.9 };
const C = { lng: 12.492, lat: 41.9 };
const D = { lng: 12.493, lat: 41.9 };
const leg = (mode) => (mode === 'paths' ? { mode, path: null, miss: null } : { mode });
const drawing = (legs = ['paths', 'paths', 'paths']) => ({ points: [A, B, C, D], legs: legs.map(leg), trackType: 'walk' });
const knobs = (a, b = 0) => ({ a, b });

test('knobs start at both ends, mid last leg for Add point, on the last point otherwise', () => {
  assert.deepEqual(defaultKnobs('chop', 4), knobs(0, 3));
  assert.deepEqual(defaultKnobs('add', 4), knobs(2.5));
  assert.deepEqual(defaultKnobs('delete', 4), knobs(3));
  assert.deepEqual(defaultKnobs('chop', 0), knobs(0, 0));
  assert.deepEqual(clampKnobs(knobs(5, 3), 3), knobs(2, 2));
});

test('a click moves the nearer range knob, a point knob or the Add point knob along the line', () => {
  const nearC = { lng: 12.4921, lat: 41.9001 };
  assert.equal(nearestPoint(drawing().points, nearC), 2);
  assert.deepEqual(placeKnobs('chop', knobs(0, 3), drawing(), nearC), knobs(0, 2));
  assert.deepEqual(placeKnobs('chop', knobs(0, 3), drawing(), A), knobs(0, 3));
  assert.deepEqual(placeKnobs('delete', knobs(3), drawing(), nearC), knobs(2));
  const mid = { lng: 12.4905, lat: 41.9002 };
  assert.ok(Math.abs(nearestOnLine(drawing(), mid) - 0.5) < 1e-6);
  assert.ok(Math.abs(nearestOnLine(drawing(['gap', 'paths', 'paths']), mid) - 1) < 1e-6, 'a gap is no line');
  assert.deepEqual(pointAt(drawing(), 1), B);
  assert.ok(Math.abs(pointAt(drawing(), 0.5).lng - 12.4905) < 1e-9);
});

test('each tool applies, or says why not, as Edit route does', () => {
  assert.deepEqual(toolOutcome('chop', drawing(), knobs(3, 1), 'paths', null), { action: { type: 'chop', from: 1, to: 3 } });
  assert.deepEqual(toolOutcome('chop', drawing(), knobs(0, 3), 'paths', null), { reason: 'edit_route.reason.whole_track' });
  assert.deepEqual(toolOutcome('break', drawing(), knobs(2, 2), 'paths', null), { reason: 'edit_route.reason.knobs_together' });
  assert.deepEqual(toolOutcome('bridge', drawing(), knobs(0, 1), 'paths', null), { reason: 'draw.reason.already_joined' });
  assert.deepEqual(toolOutcome('bridge', drawing(), knobs(0, 2), 'freehand', null), { action: { type: 'bridge', from: 0, to: 2, join: 'freehand' } });
  assert.deepEqual(toolOutcome('break', drawing(['gap', 'paths', 'paths']), knobs(0, 1), 'paths', null), { reason: 'edit_route.reason.already_gap' });
  assert.deepEqual(toolOutcome('add', drawing(), knobs(1), 'paths', null), { reason: 'edit_route.reason.on_point' });
  assert.deepEqual(toolOutcome('add', drawing(['gap', 'paths', 'paths']), knobs(0.5), 'paths', null), { reason: 'edit_route.reason.gap' });
  assert.deepEqual(toolOutcome('add', drawing(), knobs(1.5), 'paths', null), { action: { type: 'insert', pos: 1.5 } });
  assert.deepEqual(toolOutcome('move', drawing(), knobs(2), 'paths', null), { reason: 'edit_route.reason.move_drag' });
  assert.deepEqual(toolOutcome('move', drawing(), knobs(2), 'paths', A), { action: { type: 'move', index: 2, point: A } });
  assert.deepEqual(toolOutcome('delete', { points: [A, B], legs: [leg('paths')], trackType: 'walk' }, knobs(1), 'paths', null), { reason: 'edit_route.reason.no_line' });
  assert.deepEqual(toolOutcome('split', drawing(), knobs(1), 'paths', null), { reason: 'draw.reason.split_saved' });
  assert.deepEqual(toolOutcome('chop', { points: [A], legs: [], trackType: 'walk' }, knobs(0), 'paths', null), { reason: 'draw.reason.draw_first' });
});

test('no tool leaves the drawing without a line', () => {
  const three = { points: [A, B, C], legs: ['paths', 'paths'].map(leg), trackType: 'walk' };
  assert.deepEqual(toolOutcome('break', three, knobs(0, 2), 'paths', null), { reason: 'edit_route.reason.no_line' });
  const split = { points: [A, B, C], legs: ['gap', 'paths'].map(leg), trackType: 'walk' };
  assert.deepEqual(toolOutcome('delete', split, knobs(2), 'paths', null), { reason: 'edit_route.reason.no_line' }, 'A, a gap, B');
  assert.equal(toolOutcome('delete', split, knobs(0), 'paths', null).action.index, 0, 'B - C is a line');
});

test('on a leg along a path, a click and the Add point knob follow the path', () => {
  // North from A, east, and back south to B.
  const path = [[12.49, 41.9], [12.49, 41.901], [12.491, 41.901], [12.491, 41.9]];
  const d = { points: [A, B], legs: [{ mode: 'paths', path, miss: null }], trackType: 'walk' };
  const top = { lng: 12.4905, lat: 41.901 };
  assert.ok(Math.abs(nearestOnLine(d, { lng: 12.4905, lat: 41.9012 }) - 0.5) < 1e-6);
  const mid = pointAt(d, 0.5);
  assert.ok(Math.abs(mid.lng - top.lng) < 1e-9 && Math.abs(mid.lat - top.lat) < 1e-9);
});
