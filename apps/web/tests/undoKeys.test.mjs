import { test } from 'node:test';
import assert from 'node:assert/strict';
import { undoKey } from '../src/ui/undoKeys.ts';

const press = (key, code, mods = { ctrlKey: true }) => undoKey({ metaKey: false, ctrlKey: false, shiftKey: false, key, code, ...mods });

test('Cmd or Ctrl with Z undoes, and with Shift redoes', () => {
  assert.equal(press('z', 'KeyZ'), 'undo');
  assert.equal(press('z', 'KeyZ', { metaKey: true }), 'undo');
  assert.equal(press('Z', 'KeyZ', { ctrlKey: true, shiftKey: true }), 'redo');
  assert.equal(press('z', 'KeyZ', {}), null);
  assert.equal(press('x', 'KeyX'), null);
});

test('a Russian layout goes by the key, a German one by the letter', () => {
  assert.equal(press('я', 'KeyZ'), 'undo');
  assert.equal(press('Я', 'KeyZ', { ctrlKey: true, shiftKey: true }), 'redo');
  assert.equal(press('ч', 'KeyX'), null);
  assert.equal(press('z', 'KeyY'), 'undo');
  assert.equal(press('y', 'KeyZ'), null);
});
