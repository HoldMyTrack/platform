import assert from 'node:assert/strict';
import { test } from 'node:test';
import { initialDrawState } from '../src/draw/drawing.ts';
import { EMPTY_FORM } from '../src/draw/drafts.ts';
import { saveBlocker } from '../src/draw/saving.ts';
import { blockerField, sectionSummary, toggledSection } from '../src/ui/panelSections.ts';

test('a section opens in the place of the one open, and closes at a second click', () => {
  assert.equal(toggledSection('route', 'track'), 'track');
  assert.equal(toggledSection('track', 'track'), null);
  assert.equal(toggledSection(null, 'photos'), 'photos');
});

test('Save points at a field only when that field is what it waits for', () => {
  const line = { ...initialDrawState.drawing, points: [{ lng: 12, lat: 41 }, { lng: 12.1, lat: 41 }], legs: [{ mode: 'freehand' }] };
  const field = (drawing, form) => blockerField(saveBlocker(drawing, { ...EMPTY_FORM, ...form }, '2026-12-29'));
  assert.equal(field(line, {}), 'date');
  assert.equal(field(line, { date: '2027-01-01' }), 'date', 'a day to come');
  assert.equal(field(line, { saveAs: 'plan' }), 'name');
  assert.equal(field(initialDrawState.drawing, {}), null, 'the line is missing too');
  assert.equal(field(line, { date: '2026-05-03' }), null);
});

test('a closed section says what is in it, without what is empty', () => {
  assert.equal(sectionSummary(['Walk', ' River loop ']), 'Walk · River loop');
  assert.equal(sectionSummary(['Walk', '  ']), 'Walk');
  assert.equal(sectionSummary([]), '');
});
