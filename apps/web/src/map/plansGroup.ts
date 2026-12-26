import type { LayerSpecification } from 'maplibre-gl';
import type { MapMode } from './mapMode.ts';
import { VARS_METADATA, type GroupPart } from './mapLayers.ts';

/**
 * The account's plans (docs/SPEC.md FR-18) as the layers document's `plans` group: a GeoJSON
 * source the client fills from `GET /v2/plans`, only while it shows them, over the tracks. Each is
 * a feature with its `id`, and a point at either end of its route with `end` besides. Dashed ink on
 * a white line, which no track or path is; over the dark map and imagery white on ink, where dark
 * dashes would sink into the ground and the filled end look like the hollow one. The focused one, bound as `focusedPlan`, is wider and shows its ends, the start filled.
 */

export const PLANS_SOURCE = 'plans';
export const PLANS_LINE_LAYER_ID = 'plans-line';
const FOCUSED_CASING_LAYER_ID = 'plans-focused-casing';
const FOCUSED_LAYER_ID = 'plans-focused';
const CASING_LAYER_ID = 'plans-casing';
const ENDS_LAYER_ID = 'plans-ends';

const INK = '#202b25'; // --fm-ink
const WHITE = '#ffffff';
const LINE_WIDTH = 2.5;
const FOCUSED_WIDTH = 4.5;
/** Of the casing showing on both sides together. */
const CASING = 3;
const DASH = ['literal', [2.5, 1.5]];

const isLine = ['!', ['has', 'end']];
const isFocused = ['==', ['get', 'id'], ['var', 'focusedPlan']];
// A function: mapLayers.ts imports this module, so its constants aren't set while this one loads.
const focusedVars = () => ({ [VARS_METADATA]: { filter: ['focusedPlan'] } });

function line(id: string, focused: boolean, paint: Record<string, unknown>): LayerSpecification {
  return {
    id,
    type: 'line',
    source: PLANS_SOURCE,
    filter: focused ? ['all', isLine, isFocused] : isLine,
    // Butt caps: round ones would close the dash's gaps.
    layout: { 'line-cap': 'butt', 'line-join': 'round' },
    paint,
    ...(focused && { metadata: focusedVars() }),
  } as unknown as LayerSpecification;
}

function colors(ink: string, ground: string): Record<string, Record<string, unknown>> {
  return {
    [CASING_LAYER_ID]: { 'line-color': ground },
    [PLANS_LINE_LAYER_ID]: { 'line-color': ink },
    [FOCUSED_CASING_LAYER_ID]: { 'line-color': ground },
    [FOCUSED_LAYER_ID]: { 'line-color': ink },
    [ENDS_LAYER_ID]: { 'circle-color': ['match', ['get', 'end'], 'start', ink, ground], 'circle-stroke-color': ['match', ['get', 'end'], 'start', ground, ink] },
  };
}

export function plansGroup(): GroupPart {
  const layers = [
    line(CASING_LAYER_ID, false, { 'line-width': LINE_WIDTH + CASING }),
    line(PLANS_LINE_LAYER_ID, false, { 'line-width': LINE_WIDTH, 'line-dasharray': DASH }),
    line(FOCUSED_CASING_LAYER_ID, true, { 'line-width': FOCUSED_WIDTH + CASING }),
    line(FOCUSED_LAYER_ID, true, { 'line-width': FOCUSED_WIDTH, 'line-dasharray': DASH }),
    {
      id: ENDS_LAYER_ID,
      type: 'circle',
      source: PLANS_SOURCE,
      filter: ['all', ['has', 'end'], isFocused],
      metadata: focusedVars(),
      paint: { 'circle-radius': 6, 'circle-stroke-width': 2.5 },
    } as unknown as LayerSpecification,
  ];
  return {
    group: { id: 'plans', placement: 'beneath-labels', sources: { [PLANS_SOURCE]: { type: 'geojson' } }, layers },
    // As the tracks, not over Fog.
    view: (mode: MapMode, dark: boolean) => ({
      layout: Object.fromEntries(layers.map(({ id }) => [id, { visibility: mode === 'normal' ? 'visible' : 'none' }])),
      paint: colors(dark ? WHITE : INK, dark ? INK : WHITE),
    }),
    vars: { focusedPlan: null },
  };
}
