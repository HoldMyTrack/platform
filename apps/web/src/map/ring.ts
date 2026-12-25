import type { CircleLayerSpecification } from 'maplibre-gl';

const RADIUS = 9;
const DARK = 3;
const OUTLINE = 3;

/** The ring around the point in hand while drawing or editing a route: dark, with a white one just
 *  outside it drawn from a layer below, so it shows on a light map, a dark one and satellite. */
export const RING_PAINT: NonNullable<CircleLayerSpecification['paint']> = {
  'circle-radius': RADIUS,
  'circle-color': 'rgba(0,0,0,0)',
  'circle-stroke-color': '#202b25',
  'circle-stroke-width': DARK,
};

export const RING_OUTLINE_PAINT: NonNullable<CircleLayerSpecification['paint']> = {
  ...RING_PAINT,
  'circle-stroke-color': '#ffffff',
  'circle-stroke-width': DARK + OUTLINE,
};
