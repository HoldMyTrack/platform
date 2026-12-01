import type { GeoJSONSource, Map as MapLibreMap, MapMouseEvent, MapTouchEvent } from 'maplibre-gl';
import type { RoutePoint } from '../api.ts';
import { stretchRuns } from '../ui/editRouteOps.ts';
import type { Drawing } from '../ui/routeTools.ts';
import { overlayInPlace } from './overlayOrder.ts';

/**
 * The Edit route overlay (IMPLEMENTATION.md §4.7.7): one GeoJSON source drawing the track
 * being edited, built client-side from its full-resolution points — the shared MVT tracks
 * layer only has the simplified geometry, and is hidden entirely while editing anyway. It shows
 * what Apply would do (routeTools.ts `toolDrawing`): the line kept, what goes dimmed and dashed,
 * what Apply adds in a colour of its own, every recorded point, the knobs, a point Apply puts
 * somewhere new and one it deletes. A split's second part takes the added colour too. A point
 * being dragged is drawn from a second, three-point source over them: re-sending a five-hour
 * track at 1 Hz to the worker on every pointer move dropped the drag to a few frames a second
 * on a throttled CPU.
 */
const ROUTE_EDIT_SOURCE_ID = 'route-edit';
const LINE_LAYER_ID = 'route-edit-line';
const ADDED_LAYER_ID = 'route-edit-added';
const REMOVED_LAYER_ID = 'route-edit-removed';
const ROUTE_EDIT_POINTS_LAYER_ID = 'route-edit-points';
const KNOBS_LAYER_ID = 'route-edit-knobs';
const GHOST_LAYER_ID = 'route-edit-ghost';
const CROSS_LAYER_ID = 'route-edit-cross';
const DRAG_SOURCE_ID = 'route-edit-drag';
const DRAG_LINE_LAYER_ID = 'route-edit-drag-line';
const DRAG_POINT_LAYER_ID = 'route-edit-drag-point';
const CROSS_IMAGE = 'route-edit-cross';

const ACCENT = '#b07e2e'; // the tracks' own line, tracksGroup.ts
const ADDED = '#2b6cb0';
const DELETED = '#c53030';

// A little wider than tracks.ts's CLICK_TOLERANCE_PX — a 3px dot is a smaller target than a line.
const CLICK_TOLERANCE_PX = 5;

type Role = 'kept' | 'second' | 'removed' | 'added' | 'point' | 'knob' | 'ghost' | 'cross' | 'drag';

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
  if (!map.getSource(DRAG_SOURCE_ID)) {
    map.addSource(DRAG_SOURCE_ID, { type: 'geojson', data: EMPTY });
  }
  if (!map.hasImage(CROSS_IMAGE)) {
    const image = crossImage();
    if (image) map.addImage(CROSS_IMAGE, image, { pixelRatio: 2 });
  }
  const add = (layer: Parameters<MapLibreMap['addLayer']>[0]) => {
    if (!map.getLayer(layer.id)) map.addLayer(layer, beforeId);
  };
  add({
    id: REMOVED_LAYER_ID,
    type: 'line',
    source: ROUTE_EDIT_SOURCE_ID,
    filter: role('removed'),
    layout: ROUND,
    paint: { 'line-color': ACCENT, 'line-width': 3, 'line-opacity': 0.4, 'line-dasharray': [1.5, 1.5] },
  });
  add({
    id: LINE_LAYER_ID,
    type: 'line',
    source: ROUTE_EDIT_SOURCE_ID,
    filter: ['any', role('kept'), role('second')] as never,
    layout: ROUND,
    paint: { 'line-color': ['case', ['==', ['get', 'role'], 'second'], ADDED, ACCENT] as never, 'line-width': 4, 'line-opacity': 0.95 },
  });
  add({
    id: ADDED_LAYER_ID,
    type: 'line',
    source: ROUTE_EDIT_SOURCE_ID,
    filter: role('added'),
    layout: ROUND,
    paint: { 'line-color': ADDED, 'line-width': 4, 'line-opacity': 0.95 },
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
  add({
    id: GHOST_LAYER_ID,
    type: 'circle',
    source: ROUTE_EDIT_SOURCE_ID,
    filter: role('ghost'),
    paint: { 'circle-radius': 6, 'circle-color': '#ffffff', 'circle-opacity': 0.85, 'circle-stroke-color': ADDED, 'circle-stroke-width': 2.5 },
  });
  add({
    id: CROSS_LAYER_ID,
    type: 'symbol',
    source: ROUTE_EDIT_SOURCE_ID,
    filter: role('cross'),
    layout: { 'icon-image': CROSS_IMAGE, 'icon-allow-overlap': true, 'icon-ignore-placement': true },
  });
  add({
    id: DRAG_LINE_LAYER_ID,
    type: 'line',
    source: DRAG_SOURCE_ID,
    filter: ['==', ['geometry-type'], 'LineString'],
    layout: ROUND,
    paint: { 'line-color': ADDED, 'line-width': 4, 'line-opacity': 0.95 },
  });
  add({
    id: DRAG_POINT_LAYER_ID,
    type: 'circle',
    source: DRAG_SOURCE_ID,
    filter: ['==', ['geometry-type'], 'Point'],
    paint: { 'circle-radius': 6, 'circle-color': '#ffffff', 'circle-stroke-color': ADDED, 'circle-stroke-width': 2.5 },
  });
  // Back under the labels when a group added since has gone in above (overlayOrder.ts).
  const ids = [
    REMOVED_LAYER_ID,
    LINE_LAYER_ID,
    ADDED_LAYER_ID,
    ROUTE_EDIT_POINTS_LAYER_ID,
    KNOBS_LAYER_ID,
    GHOST_LAYER_ID,
    CROSS_LAYER_ID,
    DRAG_LINE_LAYER_ID,
    DRAG_POINT_LAYER_ID,
  ];
  if (!overlayInPlace(map.getLayersOrder(), ids, beforeId)) for (const id of ids) map.moveLayer(id, beforeId);
}

/** A ring with a cross in it, 2× for sharp screens: the point Delete point removes. */
function crossImage(): ImageData | null {
  const size = 36;
  const ctx = document.createElement('canvas').getContext('2d');
  if (!ctx) return null;
  ctx.canvas.width = size;
  ctx.canvas.height = size;
  ctx.fillStyle = '#ffffff';
  ctx.strokeStyle = DELETED;
  ctx.lineWidth = 4;
  ctx.lineCap = 'round';
  ctx.beginPath();
  ctx.arc(size / 2, size / 2, size / 2 - 3, 0, Math.PI * 2);
  ctx.fill();
  ctx.stroke();
  const r = size / 5;
  ctx.beginPath();
  ctx.moveTo(size / 2 - r, size / 2 - r);
  ctx.lineTo(size / 2 + r, size / 2 + r);
  ctx.moveTo(size / 2 + r, size / 2 - r);
  ctx.lineTo(size / 2 - r, size / 2 + r);
  ctx.stroke();
  return ctx.getImageData(0, 0, size, size);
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
  if (drawing.ghost) features.push({ type: 'Feature', properties: { role: 'ghost' }, geometry: { type: 'Point', coordinates: [...drawing.ghost] } });
  if (drawing.cross !== null && visible[drawing.cross]) {
    features.push({ type: 'Feature', properties: { role: 'cross' }, geometry: { type: 'Point', coordinates: lonLat(drawing.cross) } });
  }
  return features;
}

/** Redraws the overlay: `editFeatures` for these points and this drawing. */
export function setRouteEditData(map: MapLibreMap, visible: readonly RoutePoint[], starts: readonly number[], drawing: Drawing): void {
  const source = map.getSource(ROUTE_EDIT_SOURCE_ID) as GeoJSONSource | undefined;
  source?.setData({ type: 'FeatureCollection', features: editFeatures(visible, starts, drawing) });
}

/** Draws the point being dragged and its line to its neighbours (dragPreview), or nothing when
 *  `line` is empty. The point is the line's middle, or its only end at either end of the track. */
export function setRouteDragData(map: MapLibreMap, line: readonly number[][], dragged: readonly number[] | null): void {
  const source = map.getSource(DRAG_SOURCE_ID) as GeoJSONSource | undefined;
  if (!source) return;
  const features: Feature[] = [];
  if (line.length >= 2) features.push({ type: 'Feature', properties: { role: 'drag' }, geometry: { type: 'LineString', coordinates: line.map((c) => [...c]) } });
  if (dragged) features.push({ type: 'Feature', properties: { role: 'drag' }, geometry: { type: 'Point', coordinates: [...dragged] } });
  source.setData({ type: 'FeatureCollection', features });
}

/** Clears the drag's drawing once the whole track has been redrawn from the drop: the worker
 *  takes a moment over a long track, and clearing sooner shows the point back where it was. The
 *  source reports the new data ('content') while its old tiles are still the ones drawn, so this
 *  waits for the tiles loaded after it, or a few seconds at most. The returned function cancels it. */
export function clearRouteDragAfterRedraw(map: MapLibreMap): () => void {
  let updated = false;
  const done = () => {
    cancel();
    setRouteDragData(map, [], null);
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
  (map.getSource(DRAG_SOURCE_ID) as GeoJSONSource | undefined)?.setData(EMPTY);
}

/** The recorded point nearest `at`, within a few pixels, by its timestamp — not whichever the
 *  renderer happened to list first: points at 1 Hz sit a couple of pixels apart once zoomed out. */
function pointNear(map: MapLibreMap, at: { x: number; y: number }): number | null {
  if (!map.getLayer(ROUTE_EDIT_POINTS_LAYER_ID)) return null;
  const { x, y } = at;
  const hits = map.queryRenderedFeatures(
    [
      [x - CLICK_TOLERANCE_PX, y - CLICK_TOLERANCE_PX],
      [x + CLICK_TOLERANCE_PX, y + CLICK_TOLERANCE_PX],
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

/**
 * A click on the map while the Route tab shows: calls `onClick` with where it was, for the
 * chosen tool's knob to go to (routeTools.ts `nearestKnob`). Attached per session and detached
 * by the returned function — unlike the tracks layer's handlers, which live for the map's whole
 * life.
 */
export function onRouteEditMapClick(map: MapLibreMap, onClick: (lon: number, lat: number) => void): () => void {
  const click = (e: MapMouseEvent) => {
    const { lng, lat } = e.lngLat.wrap();
    onClick(lng, lat);
  };
  // A class, not the inline cursor Move point's drag sets and clears: under it, the crosshair.
  map.on('click', click);
  map.getCanvas().classList.add('route-edit-tap');
  return () => {
    map.off('click', click);
    map.getCanvas().classList.remove('route-edit-tap');
  };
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
 * Attached while Move point is the tool and detached by the returned function, which also
 * abandons a drag in progress — onEnd(t, null).
 */
export function onRouteEditPointDrag(map: MapLibreMap, drag: PointDrag): () => void {
  let dragging: { t: number; to: [number, number] | null } | null = null;
  const canvas = map.getCanvas();

  // As the Private locations handle's: the map's own mouseup/touchend fire only for a release
  // over the map, so the document's pointerup ends a drag too, as does the window losing focus.
  const end = () => {
    if (!dragging) return;
    const { t, to } = dragging;
    dragging = null;
    document.removeEventListener('pointerup', end);
    document.removeEventListener('pointercancel', end);
    window.removeEventListener('blur', end);
    map.dragPan.enable();
    canvas.style.cursor = '';
    drag.onEnd(t, to);
  };
  const start = (e: MapMouseEvent | MapTouchEvent) => {
    if ('points' in e && e.points.length !== 1) return;
    const t = pointNear(map, e.point);
    if (t === null) return;
    e.preventDefault();
    dragging = { t, to: null };
    document.addEventListener('pointerup', end);
    document.addEventListener('pointercancel', end);
    window.addEventListener('blur', end);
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
    if (dragging) dragging.to = null; // abandoned, not dropped
    end();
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
