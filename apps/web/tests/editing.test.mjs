import { test } from 'node:test';
import assert from 'node:assert/strict';
// Plain .mjs, like the other unit tests: Node strips the types from the imported .ts module.
import { hasRoute, NO_STEPS, pathEnds, pointOutcome, sectionOutcome, stepsReducer, takenTimes, thinned, threadBetween, touchDrawing } from '../src/draw/editing.ts';
import { applyEditStretched, editEntries, foldEdit } from '../src/ui/editRouteOps.ts';

const T = 1788249600000;
const P = [0, 1, 2, 3, 4, 5].map((i) => [13, 52 + i / 1000, T + i * 1000]);

const routeAfter = (recorded, ops, starts = [0]) => {
  const edit = foldEdit(null, ops);
  const { points, starts: s } = applyEditStretched(recorded, starts, edit);
  return { recorded, visible: points, starts: s, taken: takenTimes(recorded, edit), edit };
};
const section = (over) => ({ tool: 'bridge', lo: 0, hi: 0, at: 0, active: 'lo', splitAt: null, join: 'freehand', path: null, ...over });
const path = (...places) => ({ path: places });

test('undo takes a whole step back, redo brings it again, and a new step drops what was undone', () => {
  const [a, b] = [[{ kind: 'drop', t: 1 }, { kind: 'drop', t: 2 }], [{ kind: 'reset' }]];
  let s = stepsReducer(stepsReducer(NO_STEPS, { type: 'step', ops: a }), { type: 'undo' });
  assert.deepEqual(s, { done: [], undone: [a] });
  assert.deepEqual(stepsReducer(s, { type: 'redo' }), { done: [a], undone: [] });
  s = stepsReducer(s, { type: 'step', ops: b });
  assert.deepEqual(s, { done: [b], undone: [] });
  assert.equal(stepsReducer(NO_STEPS, { type: 'undo' }), NO_STEPS);
  assert.equal(stepsReducer(NO_STEPS, { type: 'redo' }), NO_STEPS);
});

test('points along a line are timed by their share of the way, on moments nothing has', () => {
  const [a, b] = [P[0], P[4]];
  assert.deepEqual(threadBetween(a, b, [[13, 52.001], [13, 52.003]], new Set()), [[13, 52.001, T + 1000], [13, 52.003, T + 3000]]);
  assert.deepEqual(threadBetween(a, b, [[13, 52.001], [13, 52.003]], takenTimes(P, {})).map((p) => p[2]), [T + 1001, T + 3001]);
  // Three places at the end's own spot still come before it, each at a moment of its own.
  const late = threadBetween(a, b, [[13, 52.004], [13, 52.004], [13, 52.004]], new Set([T + 3998])).map((p) => p[2]);
  assert.deepEqual(late, [T + 3996, T + 3997, T + 3999]);
  assert.equal(threadBetween([13, 52, T], [13, 52.001, T + 3], [[13, 52], [13, 52], [13, 52]], new Set()), null);
});

test('a path across the antimeridian stays on the side the track runs on', () => {
  const [a, b] = [[179.999, 10, T], [180.001, 10, T + 1000]];
  assert.deepEqual(threadBetween(a, b, [[-179.9995, 10]], new Set())[0].slice(0, 2), [180.0005, 10]);
});

test('Bridge along paths replaces the section, and every bend of the path survives', () => {
  const route = routeAfter(P, []);
  const line = [[13.001, 52.001], [13.002, 52.002], [13.001, 52.003]];
  const out = sectionOutcome(route, section({ lo: 0, hi: 4, join: 'paths', path: path(...line) }));
  const after = routeAfter(P, out.ops);
  assert.deepEqual(after.visible.map((p) => [p[0], p[1]]), [[13, 52], ...line, [13, 52.004], [13, 52.005]]);
  assert.deepEqual(after.starts, [0]);
  assert.ok(after.visible.every((p, i) => i === 0 || p[2] > after.visible[i - 1][2]));
  assert.deepEqual(out.preview.drawing.removed, [[1, 3]]);
  assert.equal(out.preview.drawing.added[0].length, 5);

  // Between two neighbours there is nothing to remove.
  assert.deepEqual(sectionOutcome(route, section({ lo: 1, hi: 2, join: 'paths', path: path([13.001, 52.0015]) })).ops.map((o) => o.kind), ['thread']);
});

test('a section bridged twice, straight and then along a path, keeps the path', () => {
  const straight = [{ kind: 'bridge', remove: [P[1][2], P[4][2]] }];
  const route = routeAfter(P, straight);
  assert.equal(route.visible.length, 2);
  const { ops } = sectionOutcome(route, section({ lo: 0, hi: 1, join: 'paths', path: path([13.001, 52.001], [13.002, 52.0015], [13.001, 52.004]) }));
  const edit = foldEdit(null, [...straight, ...ops]);
  assert.equal(applyEditStretched(P, [0], edit).points.length, 5);
  assert.equal(edit.remove.flat().every((t) => P.some((p) => p[2] === t)), true);
  // Only where a recorded point lies between two of the path's is a range needed.
  assert.ok(edit.remove.length <= 4, `${edit.remove.length} ranges`);
});

test('what an earlier Bridge removed stays removed around a new point, added points included', () => {
  const add = { kind: 'thread', between: [P[1][2], P[2][2]], points: [[13.002, 52.0015, T + 1500]], recorded: [] };
  const bridged = [add, { kind: 'bridge', remove: [P[1][2], P[4][2]] }];
  const route = routeAfter(P, bridged);
  assert.equal(route.visible.length, 2);
  const line = [[13.001, 52.0002], [13.001, 52.0048]];
  const { ops } = sectionOutcome(route, section({ lo: 0, hi: 1, join: 'paths', path: path(...line) }));
  assert.deepEqual(routeAfter(P, [...bridged, ...ops]).visible.map((p) => p[0]), [13, 13.001, 13.001, 13]);
});

test("points recorded at a knob's own moment stay, in the preview as after Apply", () => {
  const twins = [P[0], P[1], [13.0001, 52.0011, P[1][2]], P[2], P[3], [13.0001, 52.0041, P[4][2]], P[4], P[5]];
  const route = routeAfter(twins, []);
  assert.deepEqual(pathEnds(twins, 1, 6), [2, 5]);
  assert.deepEqual(pathEnds(twins, 1, 2), [1, 2]);
  assert.deepEqual(pathEnds([], 0, 0), [0, 0]);
  const out = sectionOutcome(route, section({ lo: 1, hi: 6, join: 'paths', path: path([13.002, 52.002]) }));
  const [[from, to]] = out.preview.drawing.removed;
  const seen = [...twins.slice(0, from), ...out.ops[0].points, ...twins.slice(to + 1)];
  assert.deepEqual(routeAfter(twins, out.ops).visible, seen);
  assert.equal(sectionOutcome(route, section({ lo: 1, hi: 2, join: 'paths', path: path([13.002, 52.002]) })).reason, 'edit_route.path.no_room');
});

test('a section bridged along paths again leaves nothing of the path before', () => {
  const along = (lon) => (route) => sectionOutcome(route, section({ lo: 0, hi: route.visible.length - 1, join: 'paths', path: path([lon, 52.001], [lon + 0.001, 52.002], [lon, 52.004]) })).ops;
  const once = along(13.001)(routeAfter(P, []));
  const twice = [...once, ...along(13.005)(routeAfter(P, once))];
  const fresh = foldEdit(null, along(13.005)(routeAfter(P, [])));
  const again = foldEdit(null, twice);
  assert.equal(Object.keys(again.add).length, 3);
  assert.equal(editEntries(again), editEntries(fresh));
  assert.deepEqual(routeAfter(P, twice).visible.map((p) => p[0]), [13, 13.005, 13.006, 13.005, 13]);
});

test('a new point on a bridged line drops the edits that were under it', () => {
  const before = [{ kind: 'move', t: P[2][2], to: [14, 53] }, { kind: 'drop', t: P[3][2] }, { kind: 'bridge', remove: [P[1][2], P[4][2]] }];
  const edit = foldEdit(null, [...before, ...pointOutcome('add', routeAfter(P, before), { at: 0.5 }).ops]);
  assert.deepEqual([edit.move, edit.drop, edit.remove], [undefined, undefined, [[P[1][2], P[2][2]], [P[3][2], P[4][2]]]]);
});

test("a path loses the points that don't bend it", () => {
  const line = Array.from({ length: 200 }, (_, i) => [13 + i / 10_000, 52 + (i === 100 ? 0.001 : 0)]);
  assert.deepEqual(thinned(line, 2), [line[0], line[99], line[100], line[101], line[199]]);
  assert.deepEqual(thinned([[13, 52], [13.00001, 52], [13, 52]], 2), [[13, 52], [13, 52]], 'a loop smaller than that');
  assert.deepEqual(thinned([[179.999, 0], [180, 0], [-179.999, 0]], 2), [[179.999, 0], [-179.999, 0]], 'across the antimeridian');
  assert.deepEqual(thinned([[13, 52]], 2), [[13, 52]]);
  assert.deepEqual(thinned([], 2), []);
});

test("an edit the server would refuse as too large can't be applied, and one that shrinks it can", () => {
  const recorded = Array.from({ length: 12_000 }, (_, i) => [13, 52 + i / 100_000, T + i * 1000]);
  const drops = Array.from({ length: 10_000 }, (_, i) => ({ kind: 'drop', t: recorded[i + 1][2] }));
  const full = routeAfter(recorded, drops);
  assert.equal(pointOutcome('delete', full, { at: 5 }).reason, 'edit_route.reason.too_large');
  assert.equal(sectionOutcome(full, section({ lo: 3, hi: 9 })).reason, 'edit_route.reason.too_large');
  assert.ok(pointOutcome('delete', routeAfter(recorded, drops.slice(1)), { at: 5 }).ops);
  assert.ok(sectionOutcome(full, section({ tool: 'chop', lo: 3, hi: 9 })).ops);
  assert.ok(pointOutcome('add', full, { at: 0.5 }).ops, 'its range stands for the points deleted there');
});

test('an edit that leaves nothing to show has no route to work on', () => {
  assert.equal(hasRoute(routeAfter(P, [{ kind: 'chop', keep: [T - 9000, T - 5000] }])), false);
  assert.equal(hasRoute(routeAfter(P, [])), true);
});

test('Bridge along paths waits for the path, and says why there is none', () => {
  const route = routeAfter(P, []);
  const reason = (over, r = route) => sectionOutcome(r, section({ lo: 0, hi: 4, join: 'paths', ...over })).reason;
  assert.equal(reason({}), 'draw.finding_paths');
  assert.equal(reason({ path: { miss: 'no_path' } }), 'edit_route.path.no_path');
  assert.equal(reason({ hi: 0 }), 'edit_route.reason.knobs_together');
  assert.equal(reason({ path: path([13, 52.001]) }, routeAfter(P, [], [0, 3])), 'edit_route.reason.bridge_gap');
});

test('Split goes between two points, on a point added there', () => {
  const two = [P[0], [13, 52.01, T + 60_000]];
  const route = routeAfter(two, []);
  const out = sectionOutcome(route, section({ tool: 'split', at: 0.25 }));
  assert.deepEqual(out.ops.map((o) => o.kind), ['thread', 'split']);
  assert.equal(out.ops[1].t, out.ops[0].points[0][2]);
  assert.deepEqual(out.ops[0].points[0].slice(0, 2), [13, 52.0025]);
  assert.equal(out.preview.points.length, 3);
  assert.equal(out.preview.drawing.second, 1);
});

test('Split on a point, or within a meter of one, is made at it', () => {
  const route = routeAfter(P, []);
  assert.deepEqual(sectionOutcome(route, section({ tool: 'split', at: 2 })).ops, [{ kind: 'split', t: P[2][2] }]);
  assert.deepEqual(sectionOutcome(route, section({ tool: 'split', at: 2.001 })).ops, [{ kind: 'split', t: P[2][2] }]);
  assert.equal(sectionOutcome(route, section({ tool: 'split', at: 0.001 })).reason, 'edit_route.reason.split_end');
  assert.equal(sectionOutcome(routeAfter(P, [], [0, 3]), section({ tool: 'split', at: 2.5 })).reason, 'edit_route.reason.gap');
  assert.equal(sectionOutcome(route, section({ tool: 'split', at: 3, splitAt: P[2][2] })).reason, 'edit_route.reason.split_used');
});

test("a point's tools act at once", () => {
  const route = routeAfter(P, []);
  assert.equal(routeAfter(P, pointOutcome('add', route, { at: 1.5 }).ops).visible.length, 7);
  assert.equal(routeAfter(P, pointOutcome('delete', route, { at: 1 }).ops).visible.length, 5);
  assert.deepEqual(pointOutcome('move', route, { at: 1, to: [13.5, 52.5] }).ops, [{ kind: 'move', t: P[1][2], to: [13.5, 52.5] }]);
  assert.equal(pointOutcome('move', route, { at: 1 }), null);
  assert.equal(pointOutcome('delete', routeAfter(P.slice(0, 2), []), { at: 1 }).reason, 'edit_route.reason.no_line');
  assert.equal(pointOutcome('add', routeAfter(P, [], [0, 2]), { at: 1.5 }).reason, 'edit_route.reason.gap');
  // A bridged segment takes one too.
  const bridged = [{ kind: 'bridge', remove: [P[1][2], P[4][2]] }];
  const added = pointOutcome('add', routeAfter(P, bridged), { at: 0.5 });
  assert.equal(routeAfter(P, [...bridged, ...added.ops]).visible.length, 3);
});

test("a point's tools show what goes and what comes", () => {
  const route = routeAfter(P, [], [0, 3]);
  const at = (i) => [P[i][0], P[i][1]];
  assert.deepEqual(touchDrawing('delete', route, { at: 1 }), { removed: [[at(0), at(1), at(2)]], added: [[at(0), at(2)]], point: null, cross: at(1) });
  assert.deepEqual(touchDrawing('delete', route, { at: 2 }).added, [], 'no join across a gap');
  assert.deepEqual(touchDrawing('move', route, { at: 3, to: [14, 53] }), { removed: [[at(3), at(4)]], added: [[[14, 53], at(4)]], point: [14, 53], cross: null });
  assert.deepEqual(touchDrawing('move', route, { at: 3 }), { removed: [], added: [], point: at(3), cross: null }, 'picked, not dragged yet');
  assert.deepEqual(touchDrawing('add', route, { at: 0.5 }).point, [13, 52.0005]);
});
