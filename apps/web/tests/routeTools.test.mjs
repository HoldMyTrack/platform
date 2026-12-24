import { test } from 'node:test';
import assert from 'node:assert/strict';
// Plain .mjs, like editRouteOps.test.mjs. The rules (step, nearest, tap knob, tool outcome) run
// from testdata/client-rules/edit-route-*.json in clientRules.test.mjs; this covers the drawing
// and where a point tool's knob sits.
import { knobFromTime, knobReadout, knobToTime, placeKnob, stepMoment, toolDrawing, toolOutcome } from '../src/ui/routeTools.ts';
import { editFeatures } from '../src/map/routeEdit.ts';

const T = 1788249600000;
const P = [0, 1, 2, 3, 4].map((i) => [13, 52 + i / 1000, T + i * 1000]);

const state = (over) => ({ tool: 'chop', visible: P, starts: [0], lo: 0, hi: 4, at: 2, place: null, moveTo: null, splitAt: null, ...over });
const draw = (over, active = 'lo') => {
  const s = state(over);
  return toolDrawing(s, toolOutcome(s), active);
};
const empty = { removed: [], dimmed: [], second: null, added: [], knobs: [], ghost: null, cross: null };

test('chop dims the track outside the knobs, the active knob marked', () => {
  assert.deepEqual(draw({ lo: 1, hi: 3 }, 'hi'), {
    ...empty,
    removed: [[0, 0], [4, 4]],
    knobs: [{ i: 1, active: false }, { i: 3, active: true }],
  });
});

test('a tool that cannot run shows its knobs and nothing removed', () => {
  assert.deepEqual(draw({ lo: 0, hi: 4 }), { ...empty, knobs: [{ i: 0, active: true }, { i: 4, active: false }] });
  assert.deepEqual(draw({ lo: 2, hi: 2 }), { ...empty, knobs: [{ i: 2, active: true }] });
});

test('bridge dims between the knobs and joins them; break leaves the gap', () => {
  assert.deepEqual(draw({ tool: 'bridge', lo: 1, hi: 3 }).added, [[[13, 52.001], [13, 52.003]]]);
  assert.deepEqual(draw({ tool: 'bridge', lo: 1, hi: 3 }).removed, [[2, 2]]);
  assert.deepEqual(draw({ tool: 'bridge', lo: 1, hi: 3, starts: [0, 2] }).added, [], 'no join across a gap');
  assert.deepEqual(draw({ tool: 'break', lo: 1, hi: 3 }).added, []);
  assert.deepEqual(draw({ tool: 'break', lo: 1, hi: 3 }).removed, [[2, 2]]);
  assert.deepEqual(draw({ tool: 'break', lo: 1, hi: 2 }).dimmed, [1], 'knobs on neighbours dim the segment between');
});

test('split tints the second part from the knob', () => {
  assert.deepEqual(draw({ tool: 'split', at: 2 }), { ...empty, second: 2, knobs: [{ i: 2, active: true }] });
  assert.equal(draw({ tool: 'split', at: 0 }).second, null);
});

test('a split made is drawn whichever tool is chosen', () => {
  assert.deepEqual(draw({ tool: 'delete', at: 1, splitAt: T + 3000 }), { ...empty, second: 3, knobs: [{ i: 3, active: false }] });
});

test('delete crosses the point and joins its neighbours, unless one is across a gap', () => {
  assert.deepEqual(draw({ tool: 'delete', at: 2 }), {
    ...empty,
    removed: [[2, 2]],
    added: [[[13, 52.001], [13, 52.003]]],
    knobs: [{ i: 2, active: true }],
    cross: 2,
  });
  assert.deepEqual(draw({ tool: 'delete', at: 2, starts: [0, 2] }).added, []);
});

test('move shows where the point goes once dragged', () => {
  assert.deepEqual(draw({ tool: 'move', at: 2 }), { ...empty, knobs: [{ i: 2, active: true }] });
  assert.deepEqual(draw({ tool: 'move', at: 2, moveTo: [13.001, 52.002] }), {
    ...empty,
    removed: [[2, 2]],
    added: [[[13, 52.001], [13.001, 52.002], [13, 52.003]]],
    knobs: [{ i: 2, active: true }],
    ghost: [13.001, 52.002],
  });
  assert.deepEqual(draw({ tool: 'move', at: 0, moveTo: [13.001, 52] }).added, [[[13.001, 52], [13, 52.001]]], 'the first point');
});

test('add puts a ghost on the line, or bends the segment to a tapped place', () => {
  assert.deepEqual(draw({ tool: 'add', at: 1.5 }), { ...empty, ghost: [13, 52.0015] });
  assert.deepEqual(draw({ tool: 'add', at: 1.5, place: [13.001, 52.0015] }), {
    ...empty,
    dimmed: [1],
    added: [[[13, 52.001], [13.001, 52.0015], [13, 52.002]]],
    ghost: [13.001, 52.0015],
  });
});

test('editFeatures draws a line per run of one role, and none across a gap', () => {
  const lines = (features) =>
    features.filter((f) => f.geometry.type === 'LineString').map((f) => [f.properties.role, f.geometry.coordinates.length]);
  assert.deepEqual(lines(editFeatures(P, [0], { ...empty, removed: [[0, 0], [4, 4]] })), [
    ['removed', 2],
    ['kept', 3],
    ['removed', 2],
  ]);
  assert.deepEqual(lines(editFeatures(P, [0, 2], { ...empty, second: 3 })), [
    ['kept', 2],
    ['kept', 2],
    ['second', 2],
  ]);
  assert.deepEqual(lines(editFeatures(P, [0], { ...empty, dimmed: [1], added: [[[0, 0], [1, 1]]] })), [
    ['kept', 2],
    ['removed', 2],
    ['kept', 3],
    ['added', 2],
  ]);
});

test('editFeatures marks the points Apply removes', () => {
  const removed = editFeatures(P, [0], { ...empty, removed: [[2, 3]] })
    .filter((f) => f.properties.role === 'point')
    .map((f) => f.properties.removed);
  assert.deepEqual(removed, [false, false, true, true, false]);
});

test('a point knob keeps its point through an edit that shifts indices', () => {
  const k = knobToTime(P, 2);
  assert.deepEqual(k, { t: T + 2000, n: 0, f: 0 });
  assert.equal(knobFromTime(P.slice(1), k), 1, 'a point before it gone');
  assert.equal(knobFromTime([P[0], P[1], P[3], P[4]], k), 2, 'its own point gone: the next one');
  assert.equal(knobFromTime(P.slice(0, 2), k), 1, 'every later point gone: the last');
  assert.equal(knobFromTime(P, knobToTime(P, 1.25)), 1.25, 'a smooth knob keeps its fraction');
  assert.equal(knobFromTime([P[0], P[1], P[3]], knobToTime(P, 2.5)), 2, 'but not on another point');
});

test('a knob tells points sharing a timestamp apart, and a section steps past them', () => {
  const twins = [1000, 2000, 2000, 3000, 4000].map((t, i) => [13, 52 + i / 1000, t]);
  for (const pos of [1, 1.5, 2, 2.5, 3]) assert.equal(knobFromTime(twins, knobToTime(twins, pos)), pos);
  assert.equal(knobFromTime(twins.slice(0, 2), knobToTime(twins, 2)), 1, 'the other one gone');
  assert.equal(stepMoment(twins, 1, 1, 0, 4), 3);
  assert.equal(stepMoment(twins, 2, -1, 0, 4), 0);
  assert.equal(stepMoment(twins, 3, 1, 0, 3), 3, 'at its limit');
});

test('placeKnob starts in the middle, on a point, or inside a segment for Add point', () => {
  assert.equal(placeKnob(P, [0], false, null), 2);
  assert.equal(placeKnob(P, [0], false, 2.6), 3);
  assert.equal(placeKnob(P, [0], true, null), 2.5);
  assert.equal(placeKnob(P, [0], true, 1.25), 1.25);
  assert.equal(placeKnob(P, [0], true, 4), 3.5, 'the last point: the segment ending there');
  assert.equal(placeKnob(P, [0, 3], true, 2), 1.5, 'before a gap: the segment ending there');
  assert.equal(placeKnob(P, [0, 1, 2, 3, 4], true, 2), 2, 'no segment: stays');
});

test('knobReadout gives a point its own distance and time, and a share between two', () => {
  const distances = [0, 100, 200, 300, 400];
  assert.deepEqual(knobReadout(P, distances, 2), { seg: 2, distance: 200, time: T + 2000 });
  assert.deepEqual(knobReadout(P, distances, 1.25), { seg: 1, distance: 125, time: T + 1250 });
  assert.deepEqual(knobReadout(P, distances, 4), { seg: 3, distance: 400, time: T + 4000 }, 'the last point');
});
