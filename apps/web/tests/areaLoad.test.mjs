import { test } from 'node:test';
import assert from 'node:assert/strict';
// Plain .mjs, like the other unit tests: Node strips the types from the imported .ts module.
import { listFollows } from '../src/map/areaLoad.ts';

const LISTED = [10, 50, 12, 52];
const resized = { cameraMoved: false, byApp: false };

test('the list follows a move the person makes, and not the app’s own', () => {
  assert.equal(listFollows({ cameraMoved: true, byApp: false }, [10.5, 50.5, 11, 51], LISTED), true);
  assert.equal(listFollows({ cameraMoved: true, byApp: true }, [20, 50, 21, 51], LISTED), false);
});

test('a map changing size alone keeps its list, unless that uncovers more than was listed', () => {
  assert.equal(listFollows(resized, [10, 51, 12, 52], LISTED), false, 'a sheet opens');
  assert.equal(listFollows(resized, LISTED, LISTED), false, 'and closes');
  assert.equal(listFollows(resized, [10, 49, 12, 52], LISTED), true, 'closes after a move made over it');
  assert.equal(listFollows(resized, [10, 50, 13, 52], LISTED), true, 'a wider window');
  assert.equal(listFollows({ cameraMoved: false, byApp: true }, [9, 49, 13, 53], LISTED), false, 'where the app flew it');
  assert.equal(listFollows(resized, LISTED, null), true, 'nothing listed yet');
});
