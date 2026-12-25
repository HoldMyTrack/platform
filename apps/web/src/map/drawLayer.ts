import type { GeoJSONSource, Map as MapLibreMap } from 'maplibre-gl';
import { styleReady } from './styleReady.ts';
import { CROSS_IMAGE, DELETED, ensureCrossImage } from './crossImage.ts';
import { RING_OUTLINE_PAINT, RING_PAINT } from './ring.ts';
import type { Reach } from './reachLabel.ts';
import { circleAround, haversineM } from '../geo.ts';
import { legLine, shortWay, type Drawing, type Leg, type LngLat } from '../draw/drawing.ts';

/**
 * The track being drawn (DrawMap.tsx), on one GeoJSON source over everything else: each leg, a
 * Follow paths leg solid, one drawn straight dashed, one waiting for its path left to waitingLegs.ts, its
 * points with the first filled, and a ring where a point is added or dragged. While a point is dragged or
 * about to be deleted, the drawing as it is lies in red under the one it would leave, so what shows of it is what goes. Idempotent like routeEdit.ts's layers, since a theme swap's
 * setStyle discards custom layers.
 */
const SOURCE_ID = 'draw';
const CASING_LAYER_ID = 'draw-casing';
const PATHS_LAYER_ID = 'draw-paths';
const FREEHAND_LAYER_ID = 'draw-freehand';
const POINTS_LAYER_ID = 'draw-points';
const BEFORE_CASING_LAYER_ID = 'draw-before-casing';
const BEFORE_LAYER_ID = 'draw-before';
const CROSS_LAYER_ID = 'draw-cross';
const RING_OUTLINE_LAYER_ID = 'draw-ring-outline';
const RING_LAYER_ID = 'draw-ring';
const REACH_LAYER_ID = 'draw-reach';

const ACCENT = '#b07e2e'; // the tracks' own line, tracksGroup.ts
const ACCENT_STRONG = '#8f661e';

type Role = 'paths' | 'freehand' | 'point' | 'before' | 'ring' | 'cross' | 'reach';

interface Feature {
  type: 'Feature';
  properties: { role: Role; index?: number; first?: boolean };
  geometry: { type: 'LineString'; coordinates: number[][] } | { type: 'Point'; coordinates: number[] };
}

const role = (r: Role) => ['==', ['get', 'role'], r] as never;
const ROUND = { 'line-cap': 'round', 'line-join': 'round' } as const;
const at = (p: LngLat) => [p.lng, p.lat];

export function ensureDrawLayer(map: MapLibreMap): void {
  if (!styleReady(map)) return;
  if (!map.getSource(SOURCE_ID)) map.addSource(SOURCE_ID, { type: 'geojson', data: { type: 'FeatureCollection', features: [] } });
  ensureCrossImage(map);
  const add = (layer: Parameters<MapLibreMap['addLayer']>[0]) => {
    if (!map.getLayer(layer.id)) map.addLayer(layer);
  };
  add({ id: REACH_LAYER_ID, type: 'line', source: SOURCE_ID, filter: role('reach'), layout: ROUND, paint: { 'line-color': ACCENT, 'line-width': 2.5, 'line-dasharray': [0.1, 2.5] } });
  add({ id: BEFORE_CASING_LAYER_ID, type: 'line', source: SOURCE_ID, filter: role('before'), layout: ROUND, paint: { 'line-color': '#fff', 'line-width': 7, 'line-opacity': 0.85 } });
  add({ id: BEFORE_LAYER_ID, type: 'line', source: SOURCE_ID, filter: role('before'), layout: ROUND, paint: { 'line-color': DELETED, 'line-width': 3, 'line-dasharray': [1.5, 2] } });
  add({ id: CASING_LAYER_ID, type: 'line', source: SOURCE_ID, filter: ['any', role('paths'), role('freehand')] as never, layout: ROUND, paint: { 'line-color': '#fff', 'line-width': 8 } });
  add({ id: PATHS_LAYER_ID, type: 'line', source: SOURCE_ID, filter: role('paths'), layout: ROUND, paint: { 'line-color': ACCENT, 'line-width': 4.5 } });
  add({ id: FREEHAND_LAYER_ID, type: 'line', source: SOURCE_ID, filter: role('freehand'), layout: ROUND, paint: { 'line-color': ACCENT, 'line-width': 4.5, 'line-dasharray': [2, 1.5] } });
  add({
    id: POINTS_LAYER_ID,
    type: 'circle',
    source: SOURCE_ID,
    filter: role('point'),
    paint: {
      'circle-radius': ['case', ['get', 'first'], 7, 6] as never,
      'circle-color': ['case', ['get', 'first'], ACCENT_STRONG, '#fff'] as never,
      'circle-stroke-color': ACCENT_STRONG,
      'circle-stroke-width': 3,
    },
  });
  add({
    id: RING_OUTLINE_LAYER_ID,
    type: 'circle',
    source: SOURCE_ID,
    filter: role('ring'),
    paint: RING_OUTLINE_PAINT,
  });
  add({
    id: RING_LAYER_ID,
    type: 'circle',
    source: SOURCE_ID,
    filter: role('ring'),
    paint: RING_PAINT,
  });
  add({ id: CROSS_LAYER_ID, type: 'symbol', source: SOURCE_ID, filter: role('cross'), layout: { 'icon-image': CROSS_IMAGE, 'icon-allow-overlap': true, 'icon-ignore-placement': true } });
}

export interface DrawLayerData {
  drawing: Drawing;
  /** The drawing as it is, while `drawing` shows what a drag or a click would leave. */
  before: Drawing | null;
  /** Where a point is about to be added, or is dragged. */
  ring: LngLat | null;
  /** The point a click would delete. */
  deleted: LngLat | null;
  reach: Reach | null;
}

const legFeatures = (drawing: Drawing, before: boolean): Feature[] =>
  drawing.legs.flatMap((leg, i): Feature[] => {
    const role = before ? 'before' : legRole(leg);
    return role ? [{ type: 'Feature', properties: { role }, geometry: { type: 'LineString', coordinates: legLine(drawing, i).map(at) } }] : [];
  });

function legRole(leg: Leg): Role | null {
  if (leg.mode !== 'paths' || leg.miss) return 'freehand';
  return leg.path ? 'paths' : null;
}

export function setDrawData(map: MapLibreMap, { drawing, before, ring, deleted, reach }: DrawLayerData): void {
  if (!styleReady(map)) return;
  const source = map.getSource(SOURCE_ID) as GeoJSONSource | undefined;
  if (!source) return;
  const features: Feature[] = [...(before ? legFeatures(before, true) : []), ...legFeatures(drawing, false)];
  if (reach) features.push({ type: 'Feature', properties: { role: 'reach' }, geometry: { type: 'LineString', coordinates: circleAround(reach.from.lng, reach.from.lat, reach.meters) } });
  if (deleted) features.push({ type: 'Feature', properties: { role: 'cross' }, geometry: { type: 'Point', coordinates: at(deleted) } });
  if (ring) features.push({ type: 'Feature', properties: { role: 'ring' }, geometry: { type: 'Point', coordinates: at(ring) } });
  // With one to be deleted the points stay as they are, under its cross.
  const { points } = deleted && before ? before : drawing;
  points.forEach((p, index) => features.push({ type: 'Feature', properties: { role: 'point', index, first: index === 0 }, geometry: { type: 'Point', coordinates: at(p) } }));
  source.setData({ type: 'FeatureCollection', features } as never);
}

/** How far from a point's middle a press still takes it: a drawn point is about 9 px in radius. */
const HIT_PX = 17;
const TOUCH_HIT_PX = 27;

/** The index of the drawing's point nearest the pointer, within a few pixels, or null; of two in one place, the
 *  one drawn on top. Found in the drawing, not among the rendered features: the map renders a
 *  change a moment after it is made, later on a slow computer, and a press before that would miss. */
export function drawPointAt(map: MapLibreMap, points: readonly LngLat[], { point, lngLat }: { point: { x: number; y: number }; lngLat: LngLat }, touch = false): number | null {
  let best: { index: number; d: number } | null = null;
  for (let index = points.length - 1; index >= 0; index--) {
    const p = points[index]!;
    // On the copy of the world the pointer is over.
    const place: [number, number] = [lngLat.lng + shortWay(p.lng - lngLat.lng), p.lat];
    const on = map.project(place);
    const d = Math.hypot(on.x - point.x, on.y - point.y);
    if (d <= (touch ? TOUCH_HIT_PX : HIT_PX) && (!best || d < best.d) && facing(map, place, on)) best = { index, d };
  }
  return best?.index ?? null;
}

/** Whether a place is on the globe's near side: one behind it is projected too, onto a spot that is another place. */
function facing(map: MapLibreMap, [lng, lat]: [number, number], on: { x: number; y: number }): boolean {
  const seen = map.unproject([on.x, on.y]);
  return haversineM(lat, lng, seen.lat, seen.lng) < 1_000_000;
}

export function removeDrawLayer(map: MapLibreMap): void {
  if (!styleReady(map)) return;
  for (const id of [CROSS_LAYER_ID, RING_LAYER_ID, RING_OUTLINE_LAYER_ID, POINTS_LAYER_ID, FREEHAND_LAYER_ID, PATHS_LAYER_ID, CASING_LAYER_ID, BEFORE_LAYER_ID, BEFORE_CASING_LAYER_ID, REACH_LAYER_ID]) {
    if (map.getLayer(id)) map.removeLayer(id);
  }
  if (map.getSource(SOURCE_ID)) map.removeSource(SOURCE_ID);
}
