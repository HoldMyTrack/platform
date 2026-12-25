import { test } from 'node:test';
import assert from 'node:assert/strict';
import { findingText } from '../src/draw/finding.ts';
import { between } from '../src/map/waitingLegs.ts';

test('the wait says how many paths are left, and a slow one why', () => {
  assert.equal(findingText({ left: 1, slow: false }), 'draw.finding_paths');
  assert.equal(findingText({ left: 3, slow: false }), 'draw.finding_left');
  assert.equal(findingText({ left: 3, slow: true }), 'draw.finding_slow');
});

test("a waiting leg's line stops short of its points, and isn't drawn between two that touch", () => {
  assert.deepEqual(between({ x: 0, y: 0 }, { x: 30, y: 40 }, 10), [{ x: 6, y: 8 }, { x: 24, y: 32 }]);
  assert.equal(between({ x: 0, y: 0 }, { x: 0, y: 20 }, 10), null);
  assert.equal(between({ x: 5, y: 5 }, { x: 5, y: 5 }, 10), null);
});
