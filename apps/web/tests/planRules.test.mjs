// Covers docs/SPEC.md FR-18.2: what the map draws of a plan, and a saved one as a drawing.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { drawingOf, planBox, planFeatures, withSavedPlan } from '../src/plans/planRules.ts';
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
