import { afterEach, test } from 'node:test';
import assert from 'node:assert/strict';
// Plain .mjs, like the other unit tests: Node strips the types from the imported .ts module.
import { onRouteEditPointDrag } from '../src/map/routeEdit.ts';

/** A map of one pixel to the degree with the picked point at 13, 52, and what the drag reported. */
function setUp(lon = 13) {
  globalThis.document = new EventTarget();
  globalThis.window = new EventTarget();
  const handlers = {};
  const [moved, ended, prevented] = [[], [], []];
  const place = (x, y) => ({ lng: x, lat: y });
  const map = {
    getCanvas: () => ({ style: {} }),
    project: ([x, y]) => ({ x, y }),
    unproject: ([x, y]) => place(x, y),
    dragPan: { enable() {}, disable() {} },
    on: (type, handler) => (handlers[type] = handler),
    off() {},
  };
  const stop = onRouteEditPointDrag(map, { picked: () => ({ t: 7, lon, lat: 52 }), onMove: (...args) => moved.push(args), onEnd: (...args) => ended.push(args) });
  const event = (x, y) => ({ point: { x, y }, lngLat: place(x, y), preventDefault: () => prevented.push('pan'), originalEvent: { preventDefault: () => prevented.push('click') } });
  const fingers = (n, x, y) => ({ ...event(x, y), points: Array(n).fill({ x, y }) });
  const lift = (e) => {
    document.dispatchEvent(new Event('pointerup'));
    handlers.touchend(e);
  };
  return { handlers, moved, ended, prevented, stop, event, fingers, lift };
}

afterEach(() => {
  delete globalThis.document;
  delete globalThis.window;
});

test('the picked point goes as far as the pointer does, once', () => {
  const { handlers, moved, ended, event } = setUp();
  handlers.mousedown(event(15, 50));
  handlers.mousemove(event(35, 60));
  document.dispatchEvent(new Event('pointerup'));
  handlers.mouseup();
  assert.deepEqual(moved, [[7, 33, 62]]);
  assert.deepEqual(ended, [[7, [33, 62]]]);
});

test("a point past 180° is dropped on the track's own side", () => {
  const { handlers, ended, event } = setUp(181);
  // Another copy of the world is under the pointer.
  handlers.mousedown(event(-179, 52));
  handlers.mousemove(event(-174, 60));
  handlers.mouseup();
  assert.deepEqual(ended, [[7, [186, 60]]]);
});

test('a slip while clicking moves nothing', () => {
  const { handlers, moved, ended, prevented, event, fingers, lift } = setUp();
  handlers.mousedown(event(13, 52));
  handlers.mousemove(event(15, 53));
  handlers.mouseup();
  handlers.touchstart(fingers(1, 13, 52));
  handlers.touchmove(fingers(1, 18, 57));
  lift(fingers(0, 18, 57));
  assert.deepEqual([moved, ended], [[], []]);
  assert.ok(!prevented.includes('click'), 'and is a click still');
});

test('a press away from the picked point is left to the map', () => {
  const { handlers, moved, ended, prevented, event } = setUp();
  handlers.mousedown(event(30, 52));
  handlers.mousemove(event(60, 60));
  handlers.mouseup();
  assert.deepEqual([moved, ended, prevented], [[], [], []]);
});

test('a finger takes hold from further off, and its drag is no click', () => {
  const { handlers, ended, prevented, fingers, lift } = setUp();
  handlers.touchstart(fingers(1, 30, 52));
  handlers.touchmove(fingers(1, 30, 72));
  lift(fingers(0, 30, 72));
  assert.deepEqual(ended, [[7, [13, 72]]]);
  assert.deepEqual(prevented, ['pan', 'click']);
});

test('an interrupted drag moves nothing', () => {
  const interruptions = {
    'the window loses focus': () => window.dispatchEvent(new Event('blur')),
    'the touch is cancelled': () => document.dispatchEvent(new Event('pointercancel')),
    'a second finger comes down': ({ handlers, fingers }) => handlers.touchstart(fingers(2, 13, 52)),
    'the tool is put away': ({ stop }) => stop(),
  };
  for (const [name, interrupt] of Object.entries(interruptions)) {
    const drag = setUp();
    drag.handlers.touchstart(drag.fingers(1, 13, 52));
    drag.handlers.touchmove(drag.fingers(1, 40, 70));
    interrupt(drag);
    document.dispatchEvent(new Event('pointerup'));
    assert.deepEqual(drag.ended, [[7, null]], name);
  }
});
