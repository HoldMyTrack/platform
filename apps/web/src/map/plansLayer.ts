import type { GeoJSONSource, Map as MapLibreMap, Source } from 'maplibre-gl';
import type { FeatureCollection } from 'geojson';
import { setLayerVars } from './applyLayers.ts';
import { PLANS_LINE_LAYER_ID, PLANS_SOURCE } from './plansGroup.ts';
import { styleReady } from './styleReady.ts';

/** The plans shown (plansGroup.ts), on a live map. The export's own map is never given them: they
 *  aren't clipped by Private locations, and an image is for others to see (ADR-0052). */

const EMPTY: FeatureCollection = { type: 'FeatureCollection', features: [] };

/** Each map's plans, kept so a theme swap, which drops the GeoJSON, puts them back, and the source
 *  they were last given to: `styledata` fires often, and parsing every plan again each time is slow. */
const shown = new WeakMap<MapLibreMap, { data: FeatureCollection; given: Source | null }>();

/** Puts the plans on the map unless its source has them. Run on every `styledata`. */
export function ensurePlans(map: MapLibreMap): void {
  const plans = shown.get(map);
  if (!plans || !styleReady(map)) return;
  const source = map.getSource(PLANS_SOURCE) as GeoJSONSource | undefined;
  if (!source || plans.given === source) return;
  plans.given = source;
  source.setData(plans.data);
}

/** Draws `data` (planRules.ts), or nothing for null. */
export function setPlans(map: MapLibreMap, data: FeatureCollection | null): void {
  shown.set(map, { data: data ?? EMPTY, given: null });
  ensurePlans(map);
}

export function setFocusedPlan(map: MapLibreMap, id: string | null): void {
  setLayerVars(map, { focusedPlan: id });
}

/** The plan drawn in `box`, in screen pixels, the topmost first, or null. */
export function planAt(map: MapLibreMap, box: [[number, number], [number, number]]): string | null {
  if (!map.getLayer(PLANS_LINE_LAYER_ID)) return null;
  const id: unknown = map.queryRenderedFeatures(box, { layers: [PLANS_LINE_LAYER_ID] })[0]?.properties?.id;
  return typeof id === 'string' ? id : null;
}
