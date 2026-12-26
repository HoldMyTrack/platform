import { test } from 'node:test';
import assert from 'node:assert/strict';
// Plain .mjs, like the other unit tests: Node strips the types from the imported .ts module.
import { missText } from '../src/draw/missText.ts';
import { askKey, drawingMeters, drawReducer, straightLegs, initialDrawState, legLine, legMeters, pathAsks, snapOf, triable, withAnswers, withSnaps } from '../src/draw/drawing.ts';
import { unionBBox } from '../src/map/bbox.ts';
import { arcNorthwest, circleAround, haversineM, pixelsToMeters } from '../src/geo.ts';
import { drawPointAt } from '../src/map/drawLayer.ts';
import { draftReadable } from '../src/draw/draftView.ts';
import { drawnTrackBody, planBody, saveBlocker } from '../src/draw/saving.ts';
import { draftFit, DEMO_ACCOUNT, draftKey, draftOrder, EMPTY_FORM, parseDraft, serializeDraft } from '../src/draw/drafts.ts';

const A = { lng: 12.49, lat: 41.9 };
const B = { lng: 12.491, lat: 41.9 };
const C = { lng: 12.492, lat: 41.9 };
const D = { lng: 12.493, lat: 41.9 };

const run = (actions, state = initialDrawState) => actions.reduce(drawReducer, state);
const add = (point) => ({ type: 'add', point });
const freehand = { type: 'mode', mode: 'freehand' };
const paths = { type: 'mode', mode: 'paths' };
const modes = (s) => s.drawing.legs.map((leg) => leg.mode);
const leg = (mode, path = null, miss = null) => (mode === 'paths' ? { mode, kind: 'trails', path, miss } : { mode });

test('the first point has no leg; each later one adds a leg in the mode picked then', () => {
  const s = run([add(A), add(B), freehand, add(C), paths, add(D)]);
  assert.deepEqual(s.drawing.points, [A, B, C, D]);
  assert.deepEqual(modes(s), ['paths', 'freehand', 'paths']);
  assert.equal(straightLegs(s.drawing), 1);
});

test('switching the mode changes no leg already drawn and is not undone', () => {
  const s = run([add(A), add(B), freehand]);
  assert.deepEqual(modes(s), ['paths']);
  assert.equal(s.past.length, 2);
  assert.equal(run([{ type: 'undo' }], s).nextMode, 'freehand');
});

test('a point inserted on a leg splits it into two of its mode', () => {
  const s = run([add(A), freehand, add(C), paths, add(D), { type: 'insert', pos: 0.5 }]);
  assert.equal(s.drawing.points.length, 4);
  assert.ok(legMeters(s.drawing.points[1], B) < 0.01);
  assert.deepEqual(modes(s), ['freehand', 'freehand', 'paths']);
  assert.equal(run([{ type: 'insert', pos: 3 }], s), s);
});

test("removing a middle point joins its two legs, keeping the arriving one's mode", () => {
  const s = run([add(A), freehand, add(B), paths, add(C), add(D), { type: 'remove', index: 1 }]);
  assert.deepEqual(s.drawing.points, [A, C, D]);
  assert.deepEqual(modes(s), ['freehand', 'paths']);
});

test('removing an end drops its leg; one point left has none', () => {
  const s = run([add(A), add(B), freehand, add(C)]);
  assert.deepEqual(modes(run([{ type: 'remove', index: 0 }], s)), ['freehand']);
  assert.deepEqual(run([{ type: 'remove', index: 0 }], s).drawing.points, [B, C]);
  assert.deepEqual(modes(run([{ type: 'remove', index: 2 }], s)), ['paths']);
  assert.deepEqual(modes(run([add(A), add(B), { type: 'remove', index: 0 }])), []);
});

test('reverse turns the points and legs around', () => {
  const s = run([add(A), freehand, add(B), paths, add(C), { type: 'reverse' }]);
  assert.deepEqual(s.drawing.points, [C, B, A]);
  assert.deepEqual(modes(s), ['paths', 'freehand']);
});

test('a type change is a step of its own that Undo takes back', () => {
  let s = run([add(A), add(B), { type: 'retype', trackType: 'ride' }]);
  assert.equal(s.drawing.trackType, 'ride');
  s = run([{ type: 'undo' }], s);
  assert.equal(s.drawing.trackType, 'walk');
  assert.deepEqual(s.drawing.points, [A, B]);
  assert.equal(run([{ type: 'retype', trackType: ' walk ' }], s), s);
  assert.equal(run([{ type: 'retype', trackType: '' }], s), s);
});

test('undo and redo walk the changes; a new change drops what redo had', () => {
  let s = run([add(A), add(B), { type: 'move', index: 1, point: C }]);
  s = run([{ type: 'undo' }], s);
  assert.deepEqual(s.drawing.points, [A, B]);
  s = run([{ type: 'redo' }], s);
  assert.deepEqual(s.drawing.points, [A, C]);
  s = run([{ type: 'undo' }, add(D)], s);
  assert.deepEqual(s.drawing.points, [A, B, D]);
  assert.equal(run([{ type: 'redo' }], s), s);
});

test('an action that changes nothing leaves the state and the stacks alone', () => {
  const s = run([add(A)]);
  for (const action of [{ type: 'remove', index: 4 }, { type: 'move', index: 3, point: B }, { type: 'reverse' }, { type: 'redo' }]) {
    assert.equal(drawReducer(s, action), s, action.type);
  }
  assert.equal(drawReducer(initialDrawState, { type: 'clear' }), initialDrawState);
  assert.equal(drawReducer(initialDrawState, { type: 'undo' }), initialDrawState);
});

test('Clear keeps the type; reset starts fresh, with the type given', () => {
  const s = run([add(A), add(B), { type: 'retype', trackType: 'ride' }, { type: 'clear' }]);
  assert.deepEqual(s.drawing, { points: [], legs: [], trackType: 'ride' });
  assert.equal(s.past.length, 4);
  const fresh = run([{ type: 'reset', trackType: 'ride' }], s);
  assert.equal(fresh.drawing.trackType, 'ride');
  assert.equal(fresh.past.length, 0);
  assert.equal(run([{ type: 'reset' }], s), initialDrawState);
});

test('restore brings a drawing back with nothing to undo', () => {
  const drawing = { points: [A, B], legs: [leg('freehand')], trackType: 'hike' };
  const s = run([add(C), { type: 'restore', drawing, nextMode: 'freehand', nextKind: 'roads' }]);
  assert.deepEqual(s, { drawing, nextMode: 'freehand', nextKind: 'roads', past: [], future: [] });
});

test('the length adds the legs; a thousandth of a degree east at 41.9° N is about 83 m', () => {
  assert.ok(Math.abs(legMeters(A, B) - 82.8) < 0.5);
  const s = run([add(A), add(B), add(C)]);
  assert.ok(Math.abs(drawingMeters(s.drawing) - 2 * legMeters(A, B)) < 0.01);
  assert.equal(drawingMeters(run([add(A)]).drawing), 0);
});

const TODAY = '2026-12-23';
const form = (fields) => ({ ...EMPTY_FORM, date: '2010-05-03', ...fields });

test('Save needs a line, every path found and a day from 1970 to today', () => {
  const two = run([freehand, add(A), add(B)]).drawing;
  assert.equal(saveBlocker(two, form(), TODAY), null);
  assert.equal(saveBlocker(run([add(A)]).drawing, form(), TODAY), 'draw.save_needs_line');
  assert.equal(saveBlocker(run([add(A), add(B)]).drawing, form(), TODAY), 'draw.finding_paths');
  assert.equal(saveBlocker(two, form({ date: '' }), TODAY), 'draw.save_needs_date');
  assert.equal(saveBlocker(two, form({ date: '1969-12-31' }), TODAY), 'draw.save_date_range');
  assert.equal(saveBlocker(two, form({ date: '2026-12-24' }), TODAY), 'draw.save_date_range');
});

test('what Save sends: paths as found, a leg without one as freehand, only the times typed', () => {
  const path = [[12.49, 41.9], [12.491, 41.9]];
  const d = { points: [A, B, C, D], legs: [leg('paths', path), leg('paths', null, 'no_path'), leg('freehand')], trackType: 'hike' };
  const { external_id, ...body } = drawnTrackBody(d, form({ name: ' Old walk ' }));
  assert.match(external_id, /^[A-Za-z0-9_-]{1,64}$/);
  assert.deepEqual(body, {
    date: '2010-05-03',
    track_type: 'hike',
    name: 'Old walk',
    points: [A, B, C, D].map((p) => ({ lat: p.lat, lon: p.lng })),
    legs: [{ mode: 'paths', path }, { mode: 'freehand' }, { mode: 'freehand' }],
  });
  assert.equal(drawnTrackBody(d, form({ name: 'Old walk' })).external_id, external_id, 'the same drawing sent again');
  assert.notEqual(drawnTrackBody(d, form({ name: 'Old walk', date: '2010-05-04' })).external_id, external_id);
});

test('a plan saves without a date, and not without a name', () => {
  const two = run([freehand, add(A), add(B)]).drawing;
  const plan = (fields) => form({ saveAs: 'plan', date: '', name: 'Lake loop', ...fields });
  assert.equal(saveBlocker(two, plan(), TODAY), null);
  assert.equal(saveBlocker(two, plan({ name: '  ' }), TODAY), 'draw.plan_needs_name');
  assert.equal(saveBlocker(run([add(A)]).drawing, plan(), TODAY), 'draw.plan_needs_line');
  assert.equal(saveBlocker(run([add(A), add(B)]).drawing, plan(), TODAY), 'draw.finding_paths');
  const { external_id, ...body } = planBody(two, plan({ name: ' Lake loop ', date: '2010-05-03' }));
  assert.deepEqual(body, { name: 'Lake loop', track_type: 'walk', points: [{ lat: A.lat, lon: A.lng }, { lat: B.lat, lon: B.lng }], legs: [{ mode: 'freehand' }] });
  assert.match(external_id, /^[0-9a-f]+$/);
});

const draft = (points, legs) => ({ drawing: { points, legs: legs.map((l) => (typeof l === 'string' ? leg(l) : l)), trackType: 'walk' }, nextMode: 'paths', nextKind: 'roads', form: { ...EMPTY_FORM, date: '2010-05-03' }, snaps: withSnaps(new Map(), points, 250), at: 5 });

test('a tab gets its last draft back, then the newest of the account, then the demo one', () => {
  const at = (account, id, when) => ({ key: draftKey(account, id), at: when });
  const stored = [at(DEMO_ACCOUNT, 'd', 9), at('a', 'old', 1), at('a', 'new', 3), at('a', 'mid', 2), at('b', 'x', 8), at('ab', 'y', 8), { key: 'hmt_draw_show_tracks', at: 9 }];
  const ids = (account, last) => draftOrder(account, stored, last).map((key) => key.split(':').at(-1));
  assert.deepEqual(ids('a', null), ['new', 'mid', 'old', 'd']);
  assert.deepEqual(ids('a', draftKey('a', 'old')), ['old', 'new', 'mid', 'd']);
  assert.deepEqual(ids('a', draftKey('b', 'x')), ['new', 'mid', 'old', 'd'], "another account's stays out");
  assert.deepEqual(ids(DEMO_ACCOUNT, null), ['d']);
});

test('Draw opened for a plan gets no other draft, nor one from before the plan was saved again', () => {
  const of = (fields) => ({ ...draft([A, B], ['freehand']), form: { ...EMPTY_FORM, ...fields } });
  const track = of({});
  const fresh = of({ saveAs: 'plan' });
  const change = of({ saveAs: 'plan', planId: 'p1', planSavedAt: 'v1' });
  const fits = (wanted) => [track, fresh, change].map((d) => draftFit(d, wanted));
  assert.deepEqual(fits({ for: 'any' }), ['fits', 'fits', 'fits']);
  assert.deepEqual(fits({ for: 'newPlan' }), ['other', 'fits', 'other']);
  assert.deepEqual(fits({ for: 'plan', id: 'p1', savedAt: 'v1' }), ['other', 'other', 'fits']);
  assert.deepEqual(fits({ for: 'plan', id: 'p1', savedAt: 'v2' }), ['other', 'other', 'outdated']);
  assert.deepEqual(fits({ for: 'plan', id: 'p2', savedAt: 'v1' }), ['other', 'other', 'other']);
});

test('a draft reads back as written; anything else reads as none', () => {
  const d = draft([A, B], ['freehand']);
  assert.deepEqual(parseDraft(serializeDraft(d)), d);
  const routed = draft([A, B, C], [leg('paths', [[12.49, 41.9], [12.491, 41.9]]), leg('paths', null, 'no_path')]);
  assert.deepEqual(parseDraft(serializeDraft(routed)), routed);
  assert.equal(parseDraft(serializeDraft(draft([A, B], [leg('paths', [[12.49, 'x']])]))), null);
  const plan = { ...d, form: { ...d.form, saveAs: 'plan', planId: 'p1', planSavedAt: '2026-12-01T00:00:00Z', name: 'Lake loop' } };
  assert.deepEqual(parseDraft(serializeDraft(plan)), plan);
  assert.deepEqual(parseDraft(serializeDraft({ ...d, form: { date: '2010-05-03', name: '' } })), d, 'one from before plans is a track');
  assert.equal(parseDraft(serializeDraft({ ...d, form: { ...d.form, saveAs: 'trip' } })), null);
  assert.equal(parseDraft(null), null);
  assert.equal(parseDraft('not json'), null);
  assert.equal(parseDraft(JSON.stringify({ ...d, v: 2 })), null);
  assert.equal(parseDraft(serializeDraft(draft([A, B], []))), null, 'a leg missing');
  assert.equal(parseDraft(serializeDraft(draft([{ lng: 200, lat: 0 }], []))), null, 'off the globe');
  assert.equal(parseDraft(serializeDraft({ ...d, nextMode: 'car' })), null);
  assert.equal(parseDraft(serializeDraft({ ...d, snaps: new Map([['a', 'x']]) })), null);
  assert.equal(parseDraft(serializeDraft({ ...d, nextKind: undefined })), null);
  assert.equal(parseDraft(serializeDraft(draft([A, B], [{ mode: 'gap' }]))), null);
});

// A path from a little north of each point to a little north of the next.
const off = (p) => ({ lng: p.lng, lat: p.lat + 0.0001 });
const along = (a, b) => [[a.lng, a.lat], [(a.lng + b.lng) / 2, a.lat + 0.001], [b.lng, b.lat]];
const answers = (...entries) => new Map(entries.map(([from, to, answer, kind = 'trails']) => [askKey({ from, to, kind }), answer]));
const found = (a, b) => ({ path: along(a, b) });

test('a found path moves the points placed for it onto the path, and the next leg is asked for from there', () => {
  let s = run([add(A), add(B), add(C)]);
  assert.deepEqual(pathAsks(s.drawing), [{ from: A, to: B, kind: 'trails' }, { from: B, to: C, kind: 'trails' }]);
  s = run([{ type: 'answers', answers: answers([A, B, found(off(A), off(B))]) }], s);
  assert.deepEqual(s.drawing.points, [off(A), off(B), C]);
  assert.deepEqual(pathAsks(s.drawing), [{ from: off(B), to: C, kind: 'trails' }]);
  assert.equal(s.past.length, 3, 'an answer is no step');
  assert.ok(drawingMeters(s.drawing) > legMeters(A, B) + legMeters(B, C), 'the path is longer than the straight line');
});

test('a point another drawn leg ends at stays where it is', () => {
  const s = run([freehand, add(A), add(B), paths, add(C)]);
  const d = withAnswers(s.drawing, answers([B, C, found(off(B), off(C))]));
  assert.deepEqual(d.points, [A, B, off(C)]);
});

test("a change of type asks for no path again, since the kind of path is the drawing's own", () => {
  const walked = run([add(A), add(B), { type: 'answers', answers: answers([A, B, found(A, B)]) }]);
  const ridden = run([{ type: 'retype', trackType: 'ride' }], walked);
  assert.equal(ridden.drawing.legs, walked.drawing.legs);
  assert.equal(run([{ type: 'undo' }], ridden).drawing, walked.drawing);
});

test('a leg keeps the kind of path picked when it was drawn', () => {
  const kind = (k) => ({ type: 'kind', kind: k });
  const s = run([add(A), add(B), kind('roads'), add(C)]);
  const kinds = (d) => pathAsks(d).map((a) => a.kind);
  assert.deepEqual(kinds(s.drawing), ['trails', 'roads']);
  assert.deepEqual(kinds(run([kind('bike'), { type: 'move', index: 1, point: off(B) }], s).drawing), ['trails', 'roads']);
  assert.equal(run([{ type: 'reset', trackType: 'ride' }], s).nextKind, 'trails');
});

test('an answer reaches the drawings Undo and Redo go back to', () => {
  const s = run([add(A), add(B), add(C), { type: 'answers', answers: answers([A, B, found(A, B)]) }, { type: 'undo' }]);
  assert.deepEqual(pathAsks(s.drawing), []);
  assert.equal(run([{ type: 'answers', answers: answers([A, B, found(A, B)]) }], s), s, 'nothing left to fill');
});

test('a leg with no path is drawn straight and says why; Try again asks only for what may be found', () => {
  let s = run([add(A), add(B), add(C), { type: 'answers', answers: answers([A, B, { miss: 'no_path' }], [B, C, { miss: 'unavailable' }]) }]);
  assert.deepEqual(triable(s.drawing), ['unavailable']);
  assert.equal(straightLegs(s.drawing), 2);
  assert.ok(Math.abs(drawingMeters(s.drawing) - legMeters(A, C)) < 0.01);
  s = run([{ type: 'retry' }], s);
  assert.deepEqual(pathAsks(s.drawing), [{ from: B, to: C, kind: 'trails' }]);
  assert.equal(run([{ type: 'retry' }], s), s);
});

test('moving and removing ask for the legs they change, and only those', () => {
  const s = run([add(A), add(B), add(C), add(D), { type: 'answers', answers: answers([A, B, found(A, B)], [B, C, found(B, C)], [C, D, found(C, D)]) }]);
  assert.deepEqual(pathAsks(s.drawing), []);
  const moved = run([{ type: 'move', index: 1, point: off(B) }], s);
  assert.deepEqual(pathAsks(moved.drawing).map((a) => [a.from, a.to]), [[A, off(B)], [off(B), C]]);
  assert.deepEqual(pathAsks(run([{ type: 'remove', index: 1 }], s).drawing).map((a) => [a.from, a.to]), [[A, C]]);
});

test('Reverse turns the paths around, and a point added on one splits it there', () => {
  const s = run([add(A), add(B), { type: 'answers', answers: answers([A, B, found(A, B)]) }]);
  const back = run([{ type: 'reverse' }], s);
  assert.deepEqual(back.drawing.legs[0].path, [...along(A, B)].reverse());
  const split = run([{ type: 'insert', pos: 0.25 }], s).drawing;
  assert.equal(split.points.length, 3);
  assert.deepEqual(pathAsks(split), []);
  assert.ok(split.legs.every((l) => l.path.length >= 2));
  assert.ok(Math.abs(drawingMeters(split) - drawingMeters(s.drawing)) < 0.01);
});

test('a point added on a leg with no path asks for both halves', () => {
  const s = run([add(A), add(C), { type: 'answers', answers: answers([A, C, { miss: 'too_long' }]) }, { type: 'insert', pos: 0.5 }]);
  assert.equal(pathAsks(s.drawing).length, 2);
  assert.deepEqual(triable(s.drawing), []);
});

test('a leg over the antimeridian goes the short way, and a point added there keeps its longitude in range', () => {
  const west = { lng: 179.9, lat: -17 };
  const east = { lng: -179.8, lat: -17 };
  const s = run([freehand, add(west), add(east)]);
  assert.deepEqual(legLine(s.drawing, 0).map((p) => Math.round(p.lng * 10) / 10), [179.9, 180.2]);
  const added = run([{ type: 'insert', pos: 0.9 }], s).drawing.points[1];
  assert.ok(added.lng < -179.8 && added.lng > -180, String(added.lng));
});

test('a drawing brought back is flown to unless it can be seen where the map is', () => {
  const at = (lng, lat) => ({ lng, lat });
  const readable = (points, view, zoom, modes = points.slice(1).map(() => 'freehand')) =>
    draftReadable({ points, legs: modes.map((m) => leg(m)), trackType: 'walk' }, unionBBox(points.map((p) => [p.lng, p.lat, p.lng, p.lat])), view, zoom);
  const walk = [at(12.48, 41.88), at(12.51, 41.9)];
  assert.equal(readable(walk, [-170, -80, 190, 80], 1.3), false, 'a speck on the world');
  assert.equal(readable(walk, [12.4, 41.8, 12.6, 42], 12), true);
  assert.equal(readable(walk, [12.45, 41.86, 12.55, 41.93], 11), true);
  assert.equal(readable(walk, [2.3, 48.8, 2.4, 48.9], 13), false, 'elsewhere');
  assert.equal(readable([at(179.9, -17), at(-179.8, -16.9)], [-180.3, -17.2, -179.5, -16.7], 11), true, 'over the antimeridian');
  const loop = [at(12.4, 41.8), at(12.6, 41.8), at(12.6, 42), at(12.4, 42), at(12.4, 41.8)];
  assert.equal(readable(loop, [12.49, 41.89, 12.51, 41.91], 15), false, 'inside a loop');
  assert.equal(readable(loop, [12.49, 41.79, 12.51, 41.81], 15), true, 'on a leg between its points');
  assert.equal(readable([at(12.5, 41.9)], [12.49, 41.89, 12.51, 41.91], 15), true, 'one point');
});

test('the circle around a point is as far everywhere, over the antimeridian too', () => {
  for (const [lng, lat] of [[12.5, 41.9], [179.9, 65]]) {
    const ring = circleAround(lng, lat, 30_000);
    for (const [x, y] of ring) assert.ok(Math.abs(haversineM(lat, lng, y, x) - 30_000) < 1);
    assert.deepEqual(ring[0], ring.at(-1));
    for (let i = 1; i < ring.length; i++) assert.ok(Math.abs(ring[i][0] - ring[i - 1][0]) < 1);
  }
});

test("the label's arc is the circle's northwest quarter, left to right", () => {
  const [lng, lat] = [12.5, 41.9];
  const arc = arcNorthwest(lng, lat, 30_000);
  for (const [x, y] of arc) assert.ok(Math.abs(haversineM(lat, lng, y, x) - 30_000) < 1);
  const [west, north] = [arc[0], arc.at(-1)];
  assert.ok(west[0] < lng && Math.abs(west[1] - lat) < 0.002);
  assert.ok(north[1] > lat && Math.abs(north[0] - lng) < 1e-9);
});

test('a pixel covers less ground zoomed in and away from the equator', () => {
  assert.ok(Math.abs(pixelsToMeters(1, 0, 0) - 78_184) < 100);
  assert.ok(Math.abs(pixelsToMeters(24, 41.4, 10.8) - 790) < 15);
  assert.equal(pixelsToMeters(1, 60, 5).toFixed(3), (pixelsToMeters(1, 0, 5) / 2).toFixed(3));
});

test('a leg is asked for by the zoom its points were clicked at', () => {
  const ask = (from, to) => ({ from, to, kind: 'trails' });
  const zoomedOut = withSnaps(new Map(), [A, B], 900);
  const zoomedIn = withSnaps(zoomedOut, [A, B, C, D], 20);
  assert.equal(snapOf(ask(A, B), zoomedIn), 900);
  assert.equal(snapOf(ask(B, C), zoomedIn), 900);
  assert.equal(snapOf(ask(C, D), zoomedIn), 20);
  assert.equal(withSnaps(zoomedIn, [A], 5).size, 1);
});

test('a leg too long names the circle only where a click has just added it', () => {
  assert.equal(missText('too_long', true), 'draw.miss.outside_circle');
  assert.equal(missText('too_long'), 'draw.miss.too_long');
  assert.equal(missText('no_path', true), 'draw.miss.no_path');
});

test('a point is found where the drawing has it, before the map has rendered it', () => {
  // A flat map of 10 px a degree, which renders nothing.
  const map = { project: ([lng, lat]) => ({ x: lng * 10, y: -lat * 10 }), unproject: ([x, y]) => ({ lng: x / 10, lat: -y / 10 }), queryRenderedFeatures: () => [] };
  const at = (lng, lat) => ({ point: { x: lng * 10, y: -lat * 10 }, lngLat: { lng, lat } });
  const points = [{ lng: 0, lat: 0 }, { lng: 2, lat: 0 }, { lng: 40, lat: 0 }, { lng: 40, lat: 0 }, { lng: 179.9, lat: 0 }];
  assert.equal(drawPointAt(map, points, at(0.8, 0)), 0, 'the nearer of two in reach');
  assert.equal(drawPointAt(map, points, at(1.2, 0)), 1);
  assert.equal(drawPointAt(map, points, at(40, 0)), 3, 'of two in one place, the one on top');
  assert.equal(drawPointAt(map, points, at(42, 0)), null);
  assert.equal(drawPointAt(map, points, at(42, 0), true), 3, 'a finger reaches further');
  assert.equal(drawPointAt(map, points, at(-179.9, 0)), 4, 'across the antimeridian');
  // A place behind the globe is projected onto one in front of it.
  assert.equal(drawPointAt({ ...map, unproject: () => ({ lng: 100, lat: 0 }) }, points, at(0, 0)), null);
  assert.equal(drawPointAt(map, [], at(0, 0)), null);
});
