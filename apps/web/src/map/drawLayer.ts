import type { GeoJSONSource, Map as MapLibreMap, PointLike } from 'maplibre-gl';
import { styleReady } from './styleReady.ts';
import { CROSS_IMAGE, DELETED, ensureCrossImage } from './crossImage.ts';
import { arcNorthwest, circleAround, pixelsToMeters } from '../geo.ts';
import { legLine, type Drawing, type Leg, type LngLat } from '../draw/drawing.ts';

/**
 * The track being drawn (DrawMap.tsx), on one GeoJSON source over everything else: each leg, a
 * Follow paths leg solid, one drawn straight dashed and one waiting for its path faint, its
 * points with the first filled, and a ring where a point is added or dragged. While a point is dragged or
 * about to be deleted, the drawing as it is lies in red under the one it would leave, so what shows of it is what goes. Idempotent like routeEdit.ts's layers, since a theme swap's
 * setStyle discards custom layers.
 */
const SOURCE_ID = 'draw';
const CASING_LAYER_ID = 'draw-casing';
const PATHS_LAYER_ID = 'draw-paths';
const FREEHAND_LAYER_ID = 'draw-freehand';
const WAITING_LAYER_ID = 'draw-waiting';
const POINTS_LAYER_ID = 'draw-points';
const BEFORE_CASING_LAYER_ID = 'draw-before-casing';
const BEFORE_LAYER_ID = 'draw-before';
const CROSS_LAYER_ID = 'draw-cross';
const RING_LAYER_ID = 'draw-ring';
const REACH_LAYER_ID = 'draw-reach';
const REACH_LABEL_ID = 'draw-reach-label';

const REACH_LABEL_SIZE = 11;
/** More than a letter takes on average, so the label always fits its arc. */
const REACH_LETTER_PX = 8;

const ACCENT = '#b07e2e'; // the tracks' own line, tracksGroup.ts
const ACCENT_STRONG = '#8f661e';
const INK = '#202b25';

type Role = 'paths' | 'freehand' | 'waiting' | 'point' | 'before' | 'ring' | 'cross' | 'reach';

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
  // A source of its own, whose tiles reach a whole tile past their edges: one cutting the arc in two would drop the label.
  if (!map.getSource(REACH_LABEL_ID)) map.addSource(REACH_LABEL_ID, { type: 'geojson', data: { type: 'FeatureCollection', features: [] }, buffer: 512, tolerance: 0 });
  add({
    id: REACH_LABEL_ID,
    type: 'symbol',
    source: REACH_LABEL_ID,
    layout: {
      'symbol-placement': 'line-center',
      'text-field': ['get', 'label'],
      'text-font': ['Noto Sans Medium'],
      'text-size': REACH_LABEL_SIZE,
      'text-offset': [0, -0.9],
      'text-max-angle': 60,
      'text-allow-overlap': true,
      'text-ignore-placement': true,
    },
    paint: { 'text-color': ACCENT_STRONG, 'text-halo-color': '#fff', 'text-halo-width': 1.5 },
  });
  add({ id: BEFORE_CASING_LAYER_ID, type: 'line', source: SOURCE_ID, filter: role('before'), layout: ROUND, paint: { 'line-color': '#fff', 'line-width': 7, 'line-opacity': 0.85 } });
  add({ id: BEFORE_LAYER_ID, type: 'line', source: SOURCE_ID, filter: role('before'), layout: ROUND, paint: { 'line-color': DELETED, 'line-width': 3, 'line-dasharray': [1.5, 2] } });
  add({ id: CASING_LAYER_ID, type: 'line', source: SOURCE_ID, filter: ['any', role('paths'), role('freehand')] as never, layout: ROUND, paint: { 'line-color': '#fff', 'line-width': 8 } });
  add({ id: PATHS_LAYER_ID, type: 'line', source: SOURCE_ID, filter: role('paths'), layout: ROUND, paint: { 'line-color': ACCENT, 'line-width': 4.5 } });
  add({ id: FREEHAND_LAYER_ID, type: 'line', source: SOURCE_ID, filter: role('freehand'), layout: ROUND, paint: { 'line-color': ACCENT, 'line-width': 4.5, 'line-dasharray': [2, 1.5] } });
  add({ id: WAITING_LAYER_ID, type: 'line', source: SOURCE_ID, filter: role('waiting'), layout: ROUND, paint: { 'line-color': ACCENT, 'line-width': 3, 'line-opacity': 0.55, 'line-dasharray': [0.1, 2] } });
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
    id: RING_LAYER_ID,
    type: 'circle',
    source: SOURCE_ID,
    filter: role('ring'),
    paint: { 'circle-radius': 9, 'circle-color': 'rgba(0,0,0,0)', 'circle-stroke-color': INK, 'circle-stroke-width': 3 },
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

/** How far the next leg can follow paths: a dotted circle around where it starts, and what it says. */
export interface Reach {
  from: LngLat;
  meters: number;
  label: string;
}

const legFeatures = (drawing: Drawing, before: boolean): Feature[] =>
  drawing.legs.map((leg, i) => ({ type: 'Feature', properties: { role: before ? 'before' : legRole(leg) }, geometry: { type: 'LineString', coordinates: legLine(drawing, i).map(at) } }));

function legRole(leg: Leg): Role {
  if (leg.mode !== 'paths' || leg.miss) return 'freehand';
  return leg.path ? 'paths' : 'waiting';
}

export function setDrawData(map: MapLibreMap, { drawing, before, ring, deleted, reach }: DrawLayerData): void {
  if (!styleReady(map)) return;
  const source = map.getSource(SOURCE_ID) as GeoJSONSource | undefined;
  if (!source) return;
  const features: Feature[] = [...(before ? legFeatures(before, true) : []), ...legFeatures(drawing, false)];
  if (reach) features.push({ type: 'Feature', properties: { role: 'reach' }, geometry: { type: 'LineString', coordinates: circleAround(reach.from.lng, reach.from.lat, reach.meters) } });
  if (deleted) features.push({ type: 'Feature', properties: { role: 'cross' }, geometry: { type: 'Point', coordinates: at(deleted) } });
  if (ring) features.push({ type: 'Feature', properties: { role: 'ring' }, geometry: { type: 'Point', coordinates: at(ring) } });
  // With one to be deleted the points stay as they are, so the pointer still finds it by its index.
  const { points } = deleted && before ? before : drawing;
  points.forEach((p, index) => features.push({ type: 'Feature', properties: { role: 'point', index, first: index === 0 }, geometry: { type: 'Point', coordinates: at(p) } }));
  source.setData({ type: 'FeatureCollection', features } as never);
  setReachLabel(map, reach);
}

/** Puts the circle's label along its northwest, on an arc as long as the label is at this zoom, so
 *  it is there once; not at all while the circle is too small for it. */
export function setReachLabel(map: MapLibreMap, reach: Reach | null): void {
  if (!styleReady(map)) return;
  const source = map.getSource(REACH_LABEL_ID) as GeoJSONSource | undefined;
  if (!source) return;
  const arc = reach && arcNorthwest(reach.from.lng, reach.from.lat, reach.meters, pixelsToMeters(reach.label.length * REACH_LETTER_PX, reach.from.lat, map.getZoom()));
  const features = arc ? [{ type: 'Feature', properties: { label: reach.label }, geometry: { type: 'LineString', coordinates: arc } }] : [];
  source.setData({ type: 'FeatureCollection', features } as never);
}

const HIT_PX = 8;
const TOUCH_HIT_PX = 18;

/** The index of the drawn point nearest a screen position, within a few pixels, or null: of two that
 *  touch, the renderer lists the one drawn on top first. */
export function drawPointAt(map: MapLibreMap, x: number, y: number, touch = false): number | null {
  if (!map.getLayer(POINTS_LAYER_ID)) return null;
  const reach = touch ? TOUCH_HIT_PX : HIT_PX;
  const box: [PointLike, PointLike] = [
    [x - reach, y - reach],
    [x + reach, y + reach],
  ];
  let best: { index: number; d: number } | null = null;
  for (const { properties, geometry } of map.queryRenderedFeatures(box, { layers: [POINTS_LAYER_ID] })) {
    const index: unknown = properties?.index;
    if (typeof index !== 'number' || geometry.type !== 'Point') continue;
    const p = map.project(geometry.coordinates as [number, number]);
    const d = (p.x - x) ** 2 + (p.y - y) ** 2;
    if (!best || d < best.d) best = { index, d };
  }
  return best?.index ?? null;
}

export function removeDrawLayer(map: MapLibreMap): void {
  if (!styleReady(map)) return;
  for (const id of [CROSS_LAYER_ID, RING_LAYER_ID, POINTS_LAYER_ID, WAITING_LAYER_ID, FREEHAND_LAYER_ID, PATHS_LAYER_ID, CASING_LAYER_ID, BEFORE_LAYER_ID, BEFORE_CASING_LAYER_ID, REACH_LABEL_ID, REACH_LAYER_ID]) {
    if (map.getLayer(id)) map.removeLayer(id);
  }
  for (const id of [SOURCE_ID, REACH_LABEL_ID]) if (map.getSource(id)) map.removeSource(id);
}
