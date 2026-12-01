import { test } from 'node:test';
import assert from 'node:assert/strict';
// Plain .mjs, like editRouteOps.test.mjs. The rules (step, nearest, tap knob, tool outcome) run
// from testdata/client-rules/edit-route-*.json in clientRules.test.mjs; this covers the drawing.
import { toolDrawing, toolOutcome } from '../src/ui/routeTools.ts';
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
