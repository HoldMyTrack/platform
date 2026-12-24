import type { LngLatBoundsLike, Map as MapLibreMap } from 'maplibre-gl';
import type { BBox } from '../api.ts';

/**
 * Flying the map to a track's bounds.
 *
 * The bounds come from `GET /v2/tracks`'s per-row `bbox` (§4.7) rather than from the
 * rendered tiles: a track outside the current viewport isn't in any loaded tile, so asking
 * the map where it is would only ever work for tracks already on screen.
 */

/**
 * Never zoom past this, however small the box. A short track — or one clipped to almost
 * nothing by a Private location — has near-zero extent, and fitBounds on a degenerate box
 * happily zooms to MapLibre's z22 maximum, where the overzoomed z14 basemap has nothing left
 * to place the track against. z18 is still readable street-level detail.
 */
const MAX_FLY_ZOOM = 18;

/**
 * The share of the map container the fitted bounds should span along its tighter axis — the
 * rest is split evenly as padding on each side, which also keeps the track clear of the
 * docked header and the map's own controls.
 */
export const FLY_FILL = 0.75;

/** Long enough to read as a flight rather than a cut, short enough not to feel slow. */
const FLY_DURATION_MS = 900;

/**
 * The smallest box containing all of them, or null if there were none. Longitude goes the
 * shorter way round, as each track's own bbox does (IMPLEMENTATION.md §4.7): New Zealand
 * and Hawaii make a box across the Pacific, east past 180, not one across every other
 * longitude. The box starts at some box's west edge, so each is tried as the start, every box
 * moved to begin at or after it; the narrowest wins. A group's few hundred boxes at most keep
 * that quadratic search cheap.
 */
export function unionBBox(boxes: readonly BBox[]): BBox | null {
  if (boxes.length === 0) return null;
  const south = Math.min(...boxes.map((b) => b[1]));
  const north = Math.max(...boxes.map((b) => b[3]));
  // Each box's west within −180…180, its width kept: east may pass 180.
  const arcs = boxes.map((b) => {
    const shift = 360 * Math.floor((b[0] + 180) / 360);
    return [b[0] - shift, b[2] - shift] as const;
  });
  let best: [number, number] = [-180, 180];
  for (const [start] of arcs) {
    let end = start;
    for (const [west, east] of arcs) end = Math.max(end, west < start ? east + 360 : east);
    if (end - start < best[1] - best[0]) best = [start, end];
  }
  return [best[0], south, best[1], north];
}

/** Marks a camera move the app made, not the user: the list doesn't follow it (useAreaList.ts). */
export const APP_FLIGHT = 'appFlight';

/** On an app flight the person asked for (a focused row, Focus on map): the list doesn't follow it,
 *  and it's still their move (`personMove`). */
export const ASKED_FLIGHT = 'askedFlight';

/** A camera move the person made: by hand, Find my location (MapLibre's own tag), or a flight tagged
 *  `{ [APP_FLIGHT]: false }`, as a picked place's is, or `ASKED_FLIGHT`. It cancels the opening view
 *  (useOpeningView.ts) and Dates' flight (useDatesFlight.ts). */
export function personMove(event: object): boolean {
  const e = event as Record<string, unknown>;
  return Boolean(e.originalEvent) || e[APP_FLIGHT] === false || e[ASKED_FLIGHT] === true || e.geolocateSource === true;
}

/** How long after a wheel is handled an untagged move is still its own: MapLibre waits 40 ms for a
 *  second tick, then a frame, which a busy page draws late. */
const WHEEL_MOVE_MS = 1000;

/** When Find my location was last pressed: its flight waits for the browser to find the position. */
let locateAskedAt = -Infinity;
export function locateAsked(): void {
  locateAskedAt = performance.now();
}

/** Wheels closer together than this are one scroll, a trackpad's coasting included. */
const SCROLL_GAP_MS = 200;

/** More than the drift of a zoom held at its limit. */
const ZOOM_CHANGE = 1e-6;

type MovingMap = Pick<MapLibreMap, 'on' | 'off' | 'getZoom' | 'isMoving'>;

/** An event of a flight, not of a gesture, which can stay open across it. */
const ofFlight = (event: object) => APP_FLIGHT in event || 'geolocateSource' in event;

/** Calls [onMove] when the person moves the map, with the time its gesture began, or Find my location
 *  was pressed (on `performance.now()`'s clock); returns the way to stop. A move already under way, a flick
 *  still gliding included, isn't a new one. Traps in MapLibre's events:
 *  - a lone wheel tick's move starts without its DOM event, so an untagged move right after a wheel counts;
 *  - a wheel at the zoom's limit starts a move too, so a scroll counts only once the zoom has changed;
 *  - a wheel's move stays open for some 400 ms, and a new scroll or a drag joins it with no `movestart`
 *    of its own, so every `move` is checked;
 *  - a gesture stays open across a flight that starts in it, so a flight's events leave its state alone. */
export function onPersonMove(map: MovingMap, onMove: (began: number) => void): () => void {
  const underWay = map.isMoving();
  let scroll = { began: -Infinity, last: underWay ? performance.now() : -Infinity, zoom: map.getZoom(), counted: false };
  let wheelHandledAt = -Infinity;
  /** What the move under way holds: a lone tick, whose events don't say so, and a gesture by hand already counted. */
  let loneTick = false;
  let handCounted = underWay;
  const onWheel = ({ originalEvent }: { originalEvent: { timeStamp: number } }) => {
    const at = originalEvent.timeStamp;
    scroll = at - scroll.last > SCROLL_GAP_MS ? { began: at, last: at, zoom: map.getZoom(), counted: false } : { ...scroll, last: at };
    wheelHandledAt = performance.now();
  };
  const check = (event: object) => {
    if (ofFlight(event)) return;
    const { originalEvent } = event as { originalEvent?: { type: string } };
    if (originalEvent && originalEvent.type !== 'wheel') {
      if (handCounted) return;
      handCounted = true;
      onMove(performance.now());
    } else if ((loneTick || originalEvent) && !scroll.counted && Math.abs(map.getZoom() - scroll.zoom) >= ZOOM_CHANGE) {
      scroll = { ...scroll, counted: true };
      onMove(scroll.began);
    }
  };
  const onMoveStart = (event: object) => {
    const { originalEvent, geolocateSource } = event as { originalEvent?: object; geolocateSource?: boolean };
    if (ofFlight(event)) {
      if (personMove(event)) onMove(geolocateSource ? locateAskedAt : performance.now());
      return;
    }
    loneTick = !originalEvent && performance.now() - wheelHandledAt <= WHEEL_MOVE_MS;
    handCounted = false;
    check(event);
  };
  const onMoveEnd = (event: object) => {
    if (ofFlight(event)) return;
    loneTick = false;
    handCounted = false;
  };
  map.on('wheel', onWheel);
  map.on('movestart', onMoveStart);
  map.on('move', check);
  map.on('moveend', onMoveEnd);
  return () => {
    map.off('wheel', onWheel);
    map.off('movestart', onMoveStart);
    map.off('move', check);
    map.off('moveend', onMoveEnd);
  };
}

/** Calls [onFlight] when a flight [isFlight] picks starts, and [onMove] when the person moves the map after
 *  it; returns the way to stop. A scroll begun before the flight and still coasting is not a new move. */
export function onPersonMoveAfterFlight(map: MovingMap, isFlight: (event: object) => boolean, onMove: () => void, onFlight: () => void = () => {}): () => void {
  let flownAt = Infinity;
  const onMoveStart = (event: object) => {
    if (!isFlight(event)) return;
    flownAt = performance.now();
    onFlight();
  };
  map.on('movestart', onMoveStart);
  const stopListening = onPersonMove(map, (began) => {
    if (began > flownAt) onMove();
  });
  return () => {
    map.off('movestart', onMoveStart);
    stopListening();
  };
}

/** Whether `view`, the map's bounds, shows some of `bbox` from as near as flying to it would. */
export function nearAs(view: BBox, bbox: BBox): boolean {
  const [west, south, east, north] = bbox;
  const [width, height] = [view[2] - view[0], view[3] - view[1]];
  // On the copy of the world in view.
  const turn = 360 * Math.round((view[0] + view[2] - west - east) / 720);
  const apart = west + turn > view[2] || east + turn < view[0] || south > view[3] || north < view[1];
  return !apart && (width * FLY_FILL <= east - west || height * FLY_FILL <= north - south);
}

/** `tag` rides on the flight's events, so a listener can tell its own `moveend` from another's.
 *  `{ [APP_FLIGHT]: false }` makes it the person's move (`personMove`). */
export function flyToBBox(map: MapLibreMap, bbox: BBox, tag: Record<string, unknown> = {}): void {
  const bounds: LngLatBoundsLike = [
    [bbox[0], bbox[1]],
    [bbox[2], bbox[3]],
  ];
  const { clientWidth, clientHeight } = map.getContainer();
  const x = (clientWidth * (1 - FLY_FILL)) / 2;
  const y = (clientHeight * (1 - FLY_FILL)) / 2;
  const padding = { top: y, bottom: y, left: x, right: x };
  map.fitBounds(bounds, { padding, maxZoom: MAX_FLY_ZOOM, duration: FLY_DURATION_MS }, { [APP_FLIGHT]: true, ...tag });
}
