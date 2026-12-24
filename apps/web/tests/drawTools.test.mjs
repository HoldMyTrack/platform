import { test } from 'node:test';
import assert from 'node:assert/strict';
// Plain .mjs, like the other unit tests: Node strips the types from the imported .ts module.
import { clampKnobs, defaultKnobs, nearestOnLine, placeKnobs, toolOutcome } from '../src/draw/drawTools.ts';
import { drawingMeters, metersTo, pointAt } from '../src/draw/drawing.ts';

const A = { lng: 12.49, lat: 41.9 };
const B = { lng: 12.491, lat: 41.9 };
const C = { lng: 12.492, lat: 41.9 };
const D = { lng: 12.493, lat: 41.9 };
const leg = (mode) => (mode === 'paths' ? { mode, kind: 'trails', path: null, miss: null } : { mode });
const drawing = (legs = ['paths', 'paths', 'paths']) => ({ points: [A, B, C, D], legs: legs.map(leg), trackType: 'walk' });
const knobs = (a, b = 0) => ({ a, b });
const paths = { mode: 'paths', kind: 'trails' };
const straight = { mode: 'freehand', kind: 'trails' };

test("a section's knobs start at both ends, Break's around the middle", () => {
  assert.deepEqual(defaultKnobs('chop', 4), knobs(0, 3));
  assert.deepEqual(defaultKnobs('chop', 0), knobs(0, 0));
  assert.deepEqual(defaultKnobs('break', 2), knobs(0.3, 0.7), 'all of it can not go');
  assert.deepEqual(defaultKnobs('break', 61), knobs(20, 40));
  assert.deepEqual(clampKnobs(knobs(5, 3), 3), knobs(2, 2));
});

test('a click moves the nearer knob along the line', () => {
  const nearC = { lng: 12.49205, lat: 41.9001 };
  assert.deepEqual(placeKnobs(knobs(0, 3), drawing(), nearC), knobs(0, 2));
  assert.deepEqual(placeKnobs(knobs(0, 3), drawing(), A), knobs(0, 3));
  const mid = { lng: 12.4905, lat: 41.9002 };
  assert.ok(Math.abs(nearestOnLine(drawing(), mid) - 0.5) < 1e-6);
  assert.ok(Math.abs(nearestOnLine(drawing(['gap', 'paths', 'paths']), mid) - 1) < 1e-6, 'a gap is no line');
  assert.deepEqual(pointAt(drawing(), 1), B);
  assert.ok(Math.abs(pointAt(drawing(), 0.5).lng - 12.4905) < 1e-9);
});

test('each tool applies, or says why not, as Edit route does', () => {
  assert.deepEqual(toolOutcome('chop', drawing(), knobs(3, 1), paths), { action: { type: 'chop', from: 1, to: 3 } });
  assert.deepEqual(toolOutcome('chop', drawing(), knobs(0, 3), paths), { reason: 'edit_route.reason.whole_track' });
  assert.deepEqual(toolOutcome('break', drawing(), knobs(2, 2), paths), { reason: 'edit_route.reason.knobs_together' });
  assert.deepEqual(toolOutcome('bridge', drawing(), knobs(0, 1), paths), { reason: 'draw.reason.already_joined' });
  assert.ok('action' in toolOutcome('bridge', drawing(), knobs(0, 1), { ...paths, kind: 'roads' }), 'along another kind');
  assert.deepEqual(toolOutcome('bridge', drawing(), knobs(0, 2), straight), { action: { type: 'bridge', from: 0, to: 2, join: 'freehand' } });
  assert.deepEqual(toolOutcome('break', drawing(['gap', 'paths', 'paths']), knobs(0, 1), paths), { reason: 'edit_route.reason.already_gap' });
  assert.deepEqual(toolOutcome('chop', { points: [A], legs: [], trackType: 'walk' }, knobs(0), paths), { reason: 'draw.reason.draw_first' });
});

test('no tool leaves the drawing without a line', () => {
  const three = { points: [A, B, C], legs: ['paths', 'paths'].map(leg), trackType: 'walk' };
  assert.deepEqual(toolOutcome('break', three, knobs(0, 2), paths), { reason: 'draw.reason.whole_route' });
  const parted = { points: [A, B, C], legs: ['gap', 'paths'].map(leg), trackType: 'walk' };
  assert.deepEqual(toolOutcome('chop', parted, knobs(0, 1), paths), { reason: 'edit_route.reason.no_line' });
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

test('a section can start and end between points, which get points of their own', () => {
  const modes = (o) => o.action.drawing.legs.map((l) => l.mode);
  const lngs = (o) => o.action.drawing.points.map((p) => Number(p.lng.toFixed(4)));
  const two = { points: [A, B], legs: [leg('freehand')], trackType: 'walk' };
  const broken = toolOutcome('break', two, knobs(0.7, 0.3), paths);
  assert.deepEqual(modes(broken), ['freehand', 'gap', 'freehand']);
  assert.deepEqual(lngs(broken), [12.49, 12.4903, 12.4907, 12.491]);
  const chopped = toolOutcome('chop', drawing(), knobs(0.5, 2), paths);
  assert.deepEqual(lngs(chopped), [12.4905, 12.491, 12.492]);
  const bridged = toolOutcome('bridge', drawing(['freehand', 'freehand', 'freehand']), knobs(0.5, 2.5), paths);
  assert.deepEqual(modes(bridged), ['freehand', 'paths', 'freehand']);
  assert.deepEqual(lngs(bridged), [12.49, 12.4905, 12.4925, 12.493]);
  assert.deepEqual(toolOutcome('bridge', two, knobs(0.3, 0.7), straight), { reason: 'draw.reason.already_joined' });
  assert.deepEqual(toolOutcome('break', drawing(['gap', 'paths', 'paths']), knobs(0.5, 2), paths), { reason: 'edit_route.reason.gap' });
  assert.deepEqual(modes(toolOutcome('break', drawing(['gap', 'freehand', 'freehand']), knobs(1.5, 3), paths)), ['gap', 'freehand', 'gap']);
});

test('how far along a knob is leaves gaps out', () => {
  const d = drawing(['freehand', 'gap', 'freehand']);
  assert.ok(Math.abs(metersTo(d, 3) - drawingMeters(d)) < 1e-6);
  assert.equal(metersTo(d, 1.5), metersTo(d, 2));
  assert.ok(Math.abs(metersTo(d, 0.5) - drawingMeters(d) / 4) < 0.01);
});
