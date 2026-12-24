import { test } from 'node:test';
import assert from 'node:assert/strict';
// Plain .mjs, like editTrackOps.test.mjs: Node strips the types from the imported .ts module itself.
import { APP_FLIGHT, ASKED_FLIGHT, locateAsked, nearAs, onPersonMove, onPersonMoveAfterFlight, personMove, unionBBox } from '../src/map/bbox.ts';

const round = (b) => b && b.map((v) => Math.round(v * 1000) / 1000);

test('a view is as near as a flight to the box only when it shows some of it from no farther out', () => {
  const track = [-81.75, 41.4, -81.65, 41.5];
  assert.equal(nearAs([-81.71, 41.44, -81.69, 41.46], track), true, 'zoomed in on part of it');
  assert.equal(nearAs([-81.76, 41.3, -81.64, 41.6], track), true, 'as a flight would show it');
  assert.equal(nearAs([-85, 38, -78, 45], track), false, 'a dot in a wide view');
  assert.equal(nearAs([-80.01, 41.44, -80, 41.46], track), false, 'beside it');
  assert.equal(nearAs([-81.71, 41.6, -81.69, 41.62], track), false, 'north of it');
  const across = [179.9, 51, 180.1, 51.1];
  assert.equal(nearAs([-180.02, 51, -179.98, 51.05], across), true, 'on another copy of the world');
});

test('boxes on one side of the antimeridian union as they always did', () => {
  assert.equal(unionBBox([]), null);
  assert.deepEqual(unionBBox([[-81.7, 41.4, -81.6, 41.5], [-1, 51, 1, 51.5]]), [-81.7, 41.4, 1, 51.5]);
});

test('boxes either side of it go the short way across the Pacific, east past 180', () => {
  // New Zealand and Hawaii.
  assert.deepEqual(round(unionBBox([[174.7, -41.3, 174.8, -41.2], [-157.9, 21.2, -157.8, 21.3]])), [174.7, -41.3, 202.2, 21.3]);
});

test('a crossing box from the server (east past 180) joins a neighbour on either side', () => {
  assert.deepEqual(round(unionBBox([[179.9, -17, 180.1, -16.9], [-178, -18, -177, -17.5]])), [179.9, -18, 183, -16.9]);
  assert.deepEqual(round(unionBBox([[179.9, -17, 180.1, -16.9], [178, -18, 179, -17.5]])), [178, -18, 180.1, -16.9]);
});

test('boxes all round the world give the whole world', () => {
  assert.deepEqual(unionBBox([[-180, 0, -60, 1], [-60, 0, 60, 1], [60, 0, 180, 1]]), [-180, 0, 180, 1]);
});

test("a move by hand or a flight tagged as the person's counts as theirs; the app's own flights do not", () => {
  assert.equal(personMove({ originalEvent: {} }), true);
  assert.equal(personMove({ [APP_FLIGHT]: false }), true);
  assert.equal(personMove({ [APP_FLIGHT]: true, [ASKED_FLIGHT]: true }), true, 'a focused row');
  assert.equal(personMove({ geolocateSource: true }), true, 'Find my location');
  assert.equal(personMove({ [APP_FLIGHT]: true }), false);
  assert.equal(personMove({}), false);
});

/** A map's events on a clock the test sets. */
function fakeMap(t) {
  const listeners = new Set();
  const clock = { now: 1000 };
  let zoom = 5;
  let moving = false;
  t.mock.method(performance, 'now', () => clock.now);
  const fire = (type, event) => [...listeners].filter((l) => l.type === type).forEach((l) => l.fn(event));
  return {
    map: {
      on: (type, fn) => listeners.add({ type, fn }),
      off: (type, fn) => listeners.forEach((l) => l.type === type && l.fn === fn && listeners.delete(l)),
      getZoom: () => zoom,
      isMoving: () => moving,
    },
    listeners,
    wait: (ms) => (clock.now += ms),
    /** [late]: how long the page was busy before it handled the wheel. */
    wheel: (late = 0) => fire('wheel', { originalEvent: { type: 'wheel', timeStamp: clock.now - late } }),
    zoomBy: (by) => (zoom += by),
    moveStart: (event = {}) => fire('movestart', event),
    move: (event = {}) => fire('move', event),
    moveEnd: (event = {}) => fire('moveend', event),
    setMoving: (is) => (moving = is),
  };
}

test("a lone wheel tick is the person's move once the map moves, and a wheel that moves nothing is not", (t) => {
  const { map, listeners, wait, wheel, zoomBy, moveStart, move, moveEnd } = fakeMap(t);
  let moves = 0;
  const stop = onPersonMove(map, () => moves++);
  moveStart();
  assert.equal(moves, 0, 'an untagged move with no wheel before it');
  wheel();
  assert.equal(moves, 0, 'the wheel alone');
  moveStart({ [APP_FLIGHT]: true });
  assert.equal(moves, 0, "the app's own flight after it");
  wait(60);
  zoomBy(0.1);
  moveStart();
  assert.equal(moves, 1);
  moveEnd();
  wait(1000);
  wheel();
  moveStart({ originalEvent: { type: 'wheel' } });
  zoomBy(1e-16);
  move({ originalEvent: { type: 'wheel' } });
  assert.equal(moves, 1, "a wheel at the zoom's limit, whose move changes nothing");
  zoomBy(0.1);
  move({ originalEvent: { type: 'wheel' } });
  move({ originalEvent: { type: 'wheel' } });
  assert.equal(moves, 2, 'the same scroll turned back from the limit');
  moveEnd();
  wheel();
  zoomBy(0.1);
  wait(2000);
  moveStart();
  assert.equal(moves, 2, 'an untagged move long after a wheel, as a resize is');
  stop();
  assert.equal(listeners.size, 0);
});

test('only a move begun after the flight counts, and a scroll still coasting is not one', (t) => {
  const { map, listeners, wait, wheel, zoomBy, moveStart } = fakeMap(t);
  const wheelMove = { originalEvent: { type: 'wheel' } };
  let moves = 0;
  const stop = onPersonMoveAfterFlight(map, (event) => 'flight' in event, () => moves++);
  moveStart({ originalEvent: { type: 'mousemove' } });
  assert.equal(moves, 0, 'a drag before the flight');
  wheel();
  wait(50);
  moveStart({ [APP_FLIGHT]: true, flight: 1 });
  for (let i = 0; i < 10; i++) {
    wait(50);
    wheel();
    zoomBy(0.1);
    moveStart(wheelMove);
  }
  assert.equal(moves, 0, 'the scroll coasting past the start of the flight');
  wait(500);
  wheel();
  zoomBy(0.1);
  moveStart(wheelMove);
  assert.equal(moves, 1, 'a new scroll');
  wait(500);
  moveStart({ originalEvent: { type: 'mousemove' } });
  assert.equal(moves, 2, 'a drag');
  stop();
  assert.equal(listeners.size, 0);
});

test("a wheel tick a busy page handles late is still the person's move", (t) => {
  const { map, wait, wheel, zoomBy, moveStart } = fakeMap(t);
  let moves = 0;
  onPersonMove(map, () => moves++);
  wheel(400);
  wait(350);
  zoomBy(0.1);
  moveStart();
  assert.equal(moves, 1);
});

// MapLibre keeps a wheel's move open for some 400 ms, and what joins it gets no movestart of its own.
test("a drag joining the move of a wheel at the zoom's limit is the person's, counted once", (t) => {
  const { map, wheel, moveStart, move } = fakeMap(t);
  let moves = 0;
  onPersonMove(map, () => moves++);
  wheel();
  moveStart({ originalEvent: { type: 'wheel' } });
  assert.equal(moves, 0);
  move({ originalEvent: { type: 'mousemove' } });
  move({ originalEvent: { type: 'mousemove' } });
  assert.equal(moves, 1);
});

test('a new scroll or a drag joining the move of a scroll begun before the flight counts', (t) => {
  const wheelMove = { originalEvent: { type: 'wheel' } };
  for (const joins of ['scroll', 'drag']) {
    const { map, wait, wheel, zoomBy, moveStart, move } = fakeMap(t);
    let moves = 0;
    onPersonMoveAfterFlight(map, (event) => 'flight' in event, () => moves++);
    wheel();
    wait(20);
    moveStart({ [APP_FLIGHT]: true, flight: 1 });
    wait(30);
    zoomBy(0.1);
    moveStart(wheelMove);
    assert.equal(moves, 0, 'the tick before the flight');
    wait(250);
    if (joins === 'scroll') wheel();
    zoomBy(0.1);
    move(joins === 'scroll' ? wheelMove : { originalEvent: { type: 'mousemove' } });
    assert.equal(moves, 1, joins);
    t.mock.restoreAll();
  }
});

test('Find my location counts from when it was pressed, not from when the position is found', (t) => {
  const { map, wait, moveStart } = fakeMap(t);
  const began = [];
  onPersonMove(map, (at) => began.push(at));
  locateAsked();
  wait(3000);
  moveStart({ geolocateSource: true });
  assert.deepEqual(began, [1000]);
});

test("a flight starting inside a wheel's open move doesn't hide the scrolls that follow it", (t) => {
  const { map, wait, wheel, zoomBy, moveStart, move, moveEnd } = fakeMap(t);
  const wheelMove = { originalEvent: { type: 'wheel' } };
  const flight = { [APP_FLIGHT]: true, flight: 1 };
  let moves = 0;
  onPersonMoveAfterFlight(map, (event) => 'flight' in event, () => moves++);
  wheel();
  zoomBy(0.1);
  moveStart(wheelMove);
  wait(100);
  moveStart(flight);
  zoomBy(1);
  move(flight);
  assert.equal(moves, 0, "the flight's own zoom");
  wait(150);
  wheel();
  moveEnd(flight);
  zoomBy(0.1);
  move(wheelMove);
  assert.equal(moves, 1);
});

test('a drag held as the flight starts is not a new move', (t) => {
  const { map, wait, moveStart, move, moveEnd } = fakeMap(t);
  const drag = { originalEvent: { type: 'mousemove' } };
  const flight = { [APP_FLIGHT]: true, flight: 1 };
  let moves = 0;
  onPersonMoveAfterFlight(map, (event) => 'flight' in event, () => moves++);
  moveStart(drag);
  wait(50);
  moveStart(flight);
  wait(50);
  moveEnd(flight);
  move(drag);
  assert.equal(moves, 0);
  moveEnd({ originalEvent: { type: 'mouseup' } });
  wait(50);
  moveStart(drag);
  assert.equal(moves, 1, 'the next drag');
});

test('a move already under way when listening starts is not a new one', (t) => {
  for (const type of ['mouseup', 'click', 'wheel']) {
    const { map, wait, wheel, zoomBy, setMoving, moveStart, move, moveEnd } = fakeMap(t);
    const began = [];
    setMoving(true);
    onPersonMove(map, (at) => at >= 1000 && began.push(at));
    wait(50);
    if (type === 'wheel') wheel();
    zoomBy(0.1);
    move({ originalEvent: { type } });
    assert.deepEqual(began, [], type);
    moveEnd({ originalEvent: { type } });
    setMoving(false);
    wait(500);
    moveStart({ originalEvent: { type: 'mousemove' } });
    assert.deepEqual(began, [1550], `a drag after the ${type}`);
    t.mock.restoreAll();
  }
});
