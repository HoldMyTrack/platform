import { afterEach, test } from 'node:test';
import assert from 'node:assert/strict';
// Plain .mjs, like the other unit tests: Node strips the types from the imported .ts module.
import { onRouteEditPointDrag } from '../src/map/routeEdit.ts';

/** A map with one point under every pointer, and what the drag reported. */
function dragged() {
  globalThis.document = new EventTarget();
  globalThis.window = new EventTarget();
  const handlers = {};
  const ended = [];
  const map = {
    getCanvas: () => ({ style: {} }),
    getLayer: () => ({}),
    project: () => ({ x: 0, y: 0 }),
    queryRenderedFeatures: () => [{ properties: { t: 7 }, geometry: { type: 'Point', coordinates: [13, 52] } }],
    dragPan: { enable() {}, disable() {} },
    on: (type, ...rest) => (handlers[type] = rest.at(-1)),
    off() {},
  };
  const stop = onRouteEditPointDrag(map, { onMove() {}, onEnd: (...args) => ended.push(args) });
  const event = (fingers) => ({ point: { x: 0, y: 0 }, points: Array(fingers).fill({ x: 0, y: 0 }), lngLat: { wrap: () => ({ lng: 14, lat: 53 }) }, preventDefault() {} });
  handlers.touchstart(event(1));
  handlers.touchmove(event(1));
  return { handlers, ended, stop, event };
}

afterEach(() => {
  delete globalThis.document;
  delete globalThis.window;
});

test('a point let go is moved there, once', () => {
  const { handlers, ended } = dragged();
  document.dispatchEvent(new Event('pointerup'));
  handlers.touchend();
  assert.deepEqual(ended, [[7, [14, 53]]]);
});

test('an interrupted drag moves nothing', () => {
  const interruptions = {
    'the window loses focus': () => window.dispatchEvent(new Event('blur')),
    'the touch is cancelled': () => document.dispatchEvent(new Event('pointercancel')),
    'a second finger comes down': ({ handlers, event }) => handlers.touchstart(event(2)),
    'the tool is put away': ({ stop }) => stop(),
  };
  for (const [name, interrupt] of Object.entries(interruptions)) {
    const drag = dragged();
    interrupt(drag);
    document.dispatchEvent(new Event('pointerup'));
    assert.deepEqual(drag.ended, [[7, null]], name);
  }
});
