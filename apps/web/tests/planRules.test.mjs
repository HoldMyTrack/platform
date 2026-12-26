// Covers docs/SPEC.md FR-18.2: what the map draws of a plan, its links to maps apps, and a saved one as a drawing.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { drawingOf, planBox, planFeatures, withSavedPlan } from '../src/plans/planRules.ts';
import { mapsLinks } from '../src/plans/planDirections.ts';
import { rememberTypeKinds, undescribedTypes } from '../src/ui/trackTypes.ts';
import { planBody } from '../src/draw/saving.ts';
import { EMPTY_FORM } from '../src/draw/drafts.ts';

const plan = { id: 'p1', name: 'Lake loop', trackType: 'hiking', distanceMeters: 10, route: [[[179.9, -17], [180.2, -17.1]], [[180.3, -17], [180.4, -16.9]]] };

test('a plan is drawn as its lines and the two ends of its route', () => {
  const { features } = planFeatures([plan, { ...plan, id: 'empty', route: [] }]);
  assert.deepEqual(features.map((f) => [f.properties.id, f.properties.end, f.geometry.type]), [['p1', undefined, 'MultiLineString'], ['p1', 'finish', 'Point'], ['p1', 'start', 'Point']]);
  assert.deepEqual(features[0].geometry.coordinates, plan.route);
  assert.deepEqual([features[1].geometry.coordinates, features[2].geometry.coordinates], [[180.4, -16.9], [179.9, -17]]);
});

test('a saved plan takes its own place, or the first, and the row of one deleted meanwhile goes', () => {
  const [a, b, c] = ['a', 'b', 'c'].map((id) => ({ ...plan, id }));
  const ids = (list) => list.map((p) => p.id);
  const renamed = { ...b, name: 'New' };
  assert.deepEqual(withSavedPlan([a, b], renamed, 'b'), [a, renamed]);
  assert.deepEqual(ids(withSavedPlan([a, b], c, null)), ['c', 'a', 'b']);
  assert.deepEqual(ids(withSavedPlan([a, b], c, 'b')), ['c', 'a']);
});

test("a plan's box covers every stretch, on over the antimeridian", () => {
  assert.deepEqual(planBox(plan), [179.9, -17.1, 180.4, -16.9]);
  assert.equal(planBox({ ...plan, route: [] }), null);
});

test('a saved plan opens as it was drawn and saves the same again', () => {
  const saved = {
    points: [{ lat: 41, lon: 12 }, { lat: 41.1, lon: 12 }, { lat: 41.2, lon: 12 }],
    legs: [{ mode: 'paths', path: [[12, 41], [12.01, 41.05], [12, 41.1]] }, { mode: 'freehand' }],
  };
  const drawing = drawingOf('hiking', saved, 'trails');
  assert.deepEqual(drawing.legs[0], { mode: 'paths', kind: 'trails', path: saved.legs[0].path, miss: null });
  const { points, legs, track_type } = planBody(drawing, { ...EMPTY_FORM, saveAs: 'plan', name: 'Lake loop' });
  assert.deepEqual({ points, legs, track_type }, { ...saved, track_type: 'hiking' });
});

test('a plan with a gap has no drawing, which would join it', () => {
  assert.equal(drawingOf('hiking', { points: [{ lat: 0, lon: 0 }, { lat: 1, lon: 0 }], legs: [{ mode: 'gap' }] }, 'trails'), null);
});

test('Apple Maps gets the points between only by car, or the page it opens shows no route', () => {
  const route = [[[12.5, 41], [12.5, 42]]];
  const [google, apple] = mapsLinks(route, 'motor');
  assert.deepEqual([google.app, google.through, apple.app, apple.through], ['google', true, 'apple', true]);
  assert.match(google.url, /&waypoints=41\.250000%2C12\.500000%7C41\.500000%2C12\.500000%7C41\.750000%2C12\.500000&travelmode=driving$/);
  assert.equal(apple.url, 'https://maps.apple.com/directions?source=41.000000,12.500000&waypoint=41.250000,12.500000&waypoint=41.500000,12.500000&waypoint=41.750000,12.500000&destination=42.000000,12.500000&mode=driving');
  assert.equal(mapsLinks(route, 'other')[1].url, 'https://maps.apple.com/directions?source=41.000000,12.500000&destination=42.000000,12.500000');
  for (const [kind, mode] of [['foot', 'walking'], ['wheels', 'cycling']]) {
    const link = mapsLinks(route, kind)[1];
    assert.equal(link.url, `https://maps.apple.com/directions?source=41.000000,12.500000&destination=42.000000,12.500000&mode=${mode}`);
    assert.equal(link.through, false);
  }
  assert.deepEqual(mapsLinks([], 'foot'), []);
});

test('a loop is left out of Apple Maps where it takes only the two ends', () => {
  const apps = (route, kind) => mapsLinks(route, kind).map((l) => l.app);
  const loop = [[[12.5, 41], [12.6, 41.1], [12.501, 41]]];
  assert.deepEqual(apps(loop, 'foot'), ['google']);
  assert.deepEqual(apps(loop, 'other'), ['google']);
  assert.deepEqual(apps(loop, 'motor'), ['google', 'apple']);
});

test('a type is asked about once, until a response has said its kind', () => {
  rememberTypeKinds([['known', 'foot']]);
  assert.deepEqual(undescribedTypes(['known', 'new', 'new']), ['new']);
});
