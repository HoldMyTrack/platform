import type { GeoJSONSource, Map as MapLibreMap, MapMouseEvent, MapTouchEvent } from 'maplibre-gl';
import type { RoutePoint } from '../api.ts';
import { stretchRuns } from '../ui/editRouteOps.ts';
import type { TouchDrawing } from '../draw/editing.ts';
import type { Drawing } from '../ui/routeTools.ts';
import { CROSS_IMAGE, DELETED, ensureCrossImage } from './crossImage.ts';
import { overlayInPlace } from './overlayOrder.ts';

/**
 * The route being edited (EditRouteMap.tsx, IMPLEMENTATION.md §4.7.7), drawn client-side from its
 * full-resolution points, since the tracks layer has only the simplified line: the line kept, what
 * the tool in hand would take in red and what it would put there, a split's second part in a color
 * of its own, every point, and the knobs. What follows the pointer is drawn from a second source
 * with a few points over it: re-sending a five-hour track at 1 Hz to the worker on every pointer
 * move dropped a drag to a few frames a second on a throttled CPU.
 */
const ROUTE_EDIT_SOURCE_ID = 'route-edit';
const CASING_LAYER_ID = 'route-edit-casing';
const LINE_LAYER_ID = 'route-edit-line';
const REMOVED_LAYER_ID = 'route-edit-removed';
const ROUTE_EDIT_POINTS_LAYER_ID = 'route-edit-points';
const KNOBS_LAYER_ID = 'route-edit-knobs';
const TOUCH_SOURCE_ID = 'route-edit-touch';
const TOUCH_REMOVED_LAYER_ID = 'route-edit-touch-removed';
const TOUCH_ADDED_LAYER_ID = 'route-edit-touch-added';
const TOUCH_POINT_LAYER_ID = 'route-edit-touch-point';
const TOUCH_CROSS_LAYER_ID = 'route-edit-touch-cross';

const ACCENT = '#b07e2e'; // the tracks' own line, tracksGroup.ts
const SECOND = '#2b6cb0';
const INK = '#202b25';

// A little wider than tracks.ts's CLICK_TOLERANCE_PX — a 3px dot is a smaller target than a line.
const CLICK_TOLERANCE_PX = 5;
const TOUCH_TOLERANCE_PX = 18;

type Role = 'kept' | 'second' | 'removed' | 'added' | 'point' | 'knob' | 'cross';

interface Feature {
  type: 'Feature';
  properties: { role: Role; t?: number; removed?: boolean; active?: boolean };
  geometry: { type: 'LineString'; coordinates: number[][] } | { type: 'Point'; coordinates: number[] };
}

const EMPTY: { type: 'FeatureCollection'; features: Feature[] } = { type: 'FeatureCollection', features: [] };

const role = (r: Role) => ['==', ['get', 'role'], r] as never;
const ROUND = { 'line-cap': 'round', 'line-join': 'round' } as const;

/** Adds the source and layers if missing — idempotent for the same styledata reason every
 *  other overlay here is (a theme swap's setStyle discards custom layers and images). */
export function ensureRouteEditLayer(map: MapLibreMap, beforeId: string | undefined): void {
  if (!map.getSource(ROUTE_EDIT_SOURCE_ID)) {
    map.addSource(ROUTE_EDIT_SOURCE_ID, { type: 'geojson', data: EMPTY });
  }
  if (!map.getSource(TOUCH_SOURCE_ID)) {
    map.addSource(TOUCH_SOURCE_ID, { type: 'geojson', data: EMPTY });
  }
  ensureCrossImage(map);
  const add = (layer: Parameters<MapLibreMap['addLayer']>[0]) => {
    if (!map.getLayer(layer.id)) map.addLayer(layer, beforeId);
  };
  const drawn = ['any', role('kept'), role('second'), role('added')] as never;
  const removedPaint = { 'line-color': DELETED, 'line-width': 3, 'line-dasharray': [1.5, 2] };
  add({ id: REMOVED_LAYER_ID, type: 'line', source: ROUTE_EDIT_SOURCE_ID, filter: role('removed'), layout: ROUND, paint: removedPaint });
  add({ id: CASING_LAYER_ID, type: 'line', source: ROUTE_EDIT_SOURCE_ID, filter: drawn, layout: ROUND, paint: { 'line-color': '#fff', 'line-width': 7 } });
  add({
    id: LINE_LAYER_ID,
    type: 'line',
    source: ROUTE_EDIT_SOURCE_ID,
    filter: drawn,
    layout: ROUND,
    paint: { 'line-color': ['case', ['==', ['get', 'role'], 'second'], SECOND, ACCENT] as never, 'line-width': 4 },
  });
  add({
    id: ROUTE_EDIT_POINTS_LAYER_ID,
    type: 'circle',
    source: ROUTE_EDIT_SOURCE_ID,
    filter: role('point'),
    paint: {
      'circle-radius': ['interpolate', ['linear'], ['zoom'], 12, 1.5, 16, 3, 19, 5],
      'circle-color': '#ffffff',
      'circle-stroke-color': ACCENT,
      'circle-stroke-width': 1.2,
      // Points Apply removes fade with the line under them.
      'circle-opacity': ['case', ['boolean', ['get', 'removed'], false], 0.4, 1],
      'circle-stroke-opacity': ['case', ['boolean', ['get', 'removed'], false], 0.4, 1],
    },
  });
  add({
    id: KNOBS_LAYER_ID,
    type: 'circle',
    source: ROUTE_EDIT_SOURCE_ID,
    filter: role('knob'),
    paint: {
      // The knob ‹ and › move is the larger one.
      'circle-radius': ['case', ['boolean', ['get', 'active'], false], 8, 6],
      'circle-color': ACCENT,
      'circle-stroke-color': '#ffffff',
      'circle-stroke-width': 2.5,
    },
  });
  add({ id: TOUCH_REMOVED_LAYER_ID, type: 'line', source: TOUCH_SOURCE_ID, filter: role('removed'), layout: ROUND, paint: removedPaint });
  add({ id: TOUCH_ADDED_LAYER_ID, type: 'line', source: TOUCH_SOURCE_ID, filter: role('added'), layout: ROUND, paint: { 'line-color': ACCENT, 'line-width': 4 } });
  add({
    id: TOUCH_POINT_LAYER_ID,
    type: 'circle',
    source: TOUCH_SOURCE_ID,
    filter: role('point'),
    paint: { 'circle-radius': 9, 'circle-color': 'rgba(0,0,0,0)', 'circle-stroke-color': INK, 'circle-stroke-width': 3 },
  });
  add({
    id: TOUCH_CROSS_LAYER_ID,
    type: 'symbol',
    source: TOUCH_SOURCE_ID,
    filter: role('cross'),
    layout: { 'icon-image': CROSS_IMAGE, 'icon-allow-overlap': true, 'icon-ignore-placement': true },
  });
  // Back under the labels when a group added since has gone in above (overlayOrder.ts).
  const ids = [
    REMOVED_LAYER_ID,
    CASING_LAYER_ID,
    LINE_LAYER_ID,
    ROUTE_EDIT_POINTS_LAYER_ID,
    KNOBS_LAYER_ID,
    TOUCH_REMOVED_LAYER_ID,
    TOUCH_ADDED_LAYER_ID,
    TOUCH_POINT_LAYER_ID,
    TOUCH_CROSS_LAYER_ID,
  ];
  if (!overlayInPlace(map.getLayersOrder(), ids, beforeId)) for (const id of ids) map.moveLayer(id, beforeId);
}

/**
 * The overlay's features for the visible points, where each stretch starts in them, and the
 * tool's drawing. No line crosses from one stretch to the next (ADR-0050): a run of segments
 * with the same role is one line.
 */
export function editFeatures(visible: readonly RoutePoint[], starts: readonly number[], drawing: Drawing): Feature[] {
  const removed = (i: number) => drawing.removed.some(([a, b]) => i >= a && i <= b);
  const dimmed = new Set(drawing.dimmed);
  const segRole = (j: number): Role =>
    removed(j) || removed(j + 1) || dimmed.has(j) ? 'removed' : drawing.second !== null && j >= drawing.second ? 'second' : 'kept';
  const lonLat = (i: number) => [visible[i]![0], visible[i]![1]];
  const features: Feature[] = [];
  const line = (r: Role, coordinates: number[][]) => {
    if (coordinates.length >= 2) features.push({ type: 'Feature', properties: { role: r }, geometry: { type: 'LineString', coordinates } });
  };
  for (const [a, b] of stretchRuns(starts, 0, visible.length - 1)) {
    let from = a;
    for (let j = a; j < b; j++) {
      if (j + 1 === b || segRole(j + 1) !== segRole(j)) {
        line(segRole(j), visible.slice(from, j + 2).map(([lon, lat]) => [lon, lat]));
        from = j + 1;
      }
    }
  }
  for (const c of drawing.added) line('added', c);
  visible.forEach(([lon, lat, t], i) => {
    features.push({ type: 'Feature', properties: { role: 'point', t, removed: removed(i) }, geometry: { type: 'Point', coordinates: [lon, lat] } });
  });
  for (const { i, active } of drawing.knobs) {
    if (visible[i]) features.push({ type: 'Feature', properties: { role: 'knob', active }, geometry: { type: 'Point', coordinates: lonLat(i) } });
  }
  return features;
}

/** Redraws the overlay: `editFeatures` for these points and this drawing. */
export function setRouteEditData(map: MapLibreMap, visible: readonly RoutePoint[], starts: readonly number[], drawing: Drawing): void {
  const source = map.getSource(ROUTE_EDIT_SOURCE_ID) as GeoJSONSource | undefined;
  source?.setData({ type: 'FeatureCollection', features: editFeatures(visible, starts, drawing) });
}

/** Draws what the point under the pointer is about to do (editing.ts `touchDrawing`), or nothing. */
export function setRouteTouch(map: MapLibreMap, touch: TouchDrawing | null): void {
  const source = map.getSource(TOUCH_SOURCE_ID) as GeoJSONSource | undefined;
  if (!source) return;
  const features: Feature[] = [];
  const line = (r: Role) => (coordinates: number[][]) => void features.push({ type: 'Feature', properties: { role: r }, geometry: { type: 'LineString', coordinates } });
  const point = (r: Role, coordinates: number[]) => features.push({ type: 'Feature', properties: { role: r }, geometry: { type: 'Point', coordinates } });
  touch?.removed.forEach(line('removed'));
  touch?.added.forEach(line('added'));
  if (touch?.point) point('point', touch.point);
  if (touch?.cross) point('cross', touch.cross);
  source.setData({ type: 'FeatureCollection', features });
}

/** Puts `touch` in the pointer's drawing's place once the whole route has been redrawn with what it did: the worker
 *  takes a moment over a long track, and doing it sooner shows the route as it was. The
 *  source reports the new data ('content') while its old tiles are still the ones drawn, so this
 *  waits for the tiles loaded after it, or a few seconds at most. The returned function cancels it. */
export function setTouchAfterRedraw(map: MapLibreMap, touch: TouchDrawing | null): () => void {
  let updated = false;
  const done = () => {
    cancel();
    setRouteTouch(map, touch);
  };
  const onData = (e: { sourceId?: string; sourceDataType?: string; isSourceLoaded?: boolean }) => {
    if (e.sourceId !== ROUTE_EDIT_SOURCE_ID) return;
    if (e.sourceDataType === 'content') updated = true;
    else if (updated && e.isSourceLoaded) done();
  };
  const timer = setTimeout(done, 3000);
  const cancel = () => {
    clearTimeout(timer);
    map.off('sourcedata', onData);
  };
  map.on('sourcedata', onData);
  return cancel;
}

export function clearRouteEdit(map: MapLibreMap): void {
  (map.getSource(ROUTE_EDIT_SOURCE_ID) as GeoJSONSource | undefined)?.setData(EMPTY);
  (map.getSource(TOUCH_SOURCE_ID) as GeoJSONSource | undefined)?.setData(EMPTY);
}

/** The route's point nearest `at`, within a few pixels, by its timestamp — not whichever the
 *  renderer happened to list first: points at 1 Hz sit a couple of pixels apart once zoomed out. */
export function pointNear(map: MapLibreMap, at: { x: number; y: number }, touch = false): number | null {
  if (!map.getLayer(ROUTE_EDIT_POINTS_LAYER_ID)) return null;
  const { x, y } = at;
  const reach = touch ? TOUCH_TOLERANCE_PX : CLICK_TOLERANCE_PX;
  const hits = map.queryRenderedFeatures(
    [
      [x - reach, y - reach],
      [x + reach, y + reach],
    ],
    { layers: [ROUTE_EDIT_POINTS_LAYER_ID] },
  );
  let best: { t: number; d: number } | null = null;
  for (const hit of hits) {
    const t = hit.properties?.t as number | undefined;
    if (t === undefined || hit.geometry.type !== 'Point') continue;
    const p = map.project(hit.geometry.coordinates as [number, number]);
    const d = (p.x - x) ** 2 + (p.y - y) ** 2;
    if (!best || d < best.d) best = { t, d };
  }
  return best?.t ?? null;
}

interface PointDrag {
  /** The point at `t` is under the pointer at `lon`/`lat` — a preview, nothing committed. */
  onMove: (t: number, lon: number, lat: number) => void;
  /** Let go: `to` is where it was dropped, null when it was pressed and let go unmoved. */
  onEnd: (t: number, to: [number, number] | null) => void;
}

/**
 * Move point's drag, by mouse or one finger: pressing a point takes the gesture from the
 * map's own pan (preventDefault, and dragPan off until let go — the Private locations handle's
 * drag, privateLocations.ts), moving reports each position, and letting go reports where.
 * Attached while Move point is the tool and detached by the returned function. That, a second
 * finger, a cancelled touch and the window losing focus abandon a drag in progress — onEnd(t, null).
 */
export function onRouteEditPointDrag(map: MapLibreMap, drag: PointDrag): () => void {
  let dragging: { t: number; to: [number, number] | null } | null = null;
  const canvas = map.getCanvas();

  // As the Private locations handle's: the map's own mouseup/touchend fire only for a release
  // over the map, so the document's pointerup ends a drag too.
  const end = () => {
    if (!dragging) return;
    const { t, to } = dragging;
    dragging = null;
    document.removeEventListener('pointerup', end);
    document.removeEventListener('pointercancel', abandon);
    window.removeEventListener('blur', abandon);
    map.dragPan.enable();
    canvas.style.cursor = '';
    drag.onEnd(t, to);
  };
  const abandon = () => {
    if (dragging) dragging.to = null;
    end();
  };
  const start = (e: MapMouseEvent | MapTouchEvent) => {
    if ('points' in e && e.points.length !== 1) return abandon();
    const t = pointNear(map, e.point, 'points' in e);
    if (t === null) return;
    e.preventDefault();
    dragging = { t, to: null };
    document.addEventListener('pointerup', end);
    document.addEventListener('pointercancel', abandon);
    window.addEventListener('blur', abandon);
    map.dragPan.disable();
    canvas.style.cursor = 'grabbing';
  };
  const move = (e: MapMouseEvent | MapTouchEvent) => {
    if (!dragging || ('points' in e && e.points.length !== 1)) return;
    const { lng, lat } = e.lngLat.wrap();
    dragging.to = [lng, lat];
    drag.onMove(dragging.t, lng, lat);
  };
  const hoverOn = () => {
    if (!dragging) canvas.style.cursor = 'grab';
  };
  const hoverOff = () => {
    if (!dragging) canvas.style.cursor = '';
  };

  map.on('mousedown', start);
  map.on('touchstart', start);
  map.on('mousemove', move);
  map.on('touchmove', move);
  map.on('mouseup', end);
  map.on('touchend', end);
  map.on('mouseenter', ROUTE_EDIT_POINTS_LAYER_ID, hoverOn);
  map.on('mouseleave', ROUTE_EDIT_POINTS_LAYER_ID, hoverOff);
  return () => {
    abandon();
    map.off('mousedown', start);
    map.off('touchstart', start);
    map.off('mousemove', move);
    map.off('touchmove', move);
    map.off('mouseup', end);
    map.off('touchend', end);
    map.off('mouseenter', ROUTE_EDIT_POINTS_LAYER_ID, hoverOn);
    map.off('mouseleave', ROUTE_EDIT_POINTS_LAYER_ID, hoverOff);
    canvas.style.cursor = '';
  };
}
