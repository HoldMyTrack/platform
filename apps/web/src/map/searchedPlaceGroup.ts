import { type GroupPart } from './mapLayers.ts';

/**
 * The place picked from the place search (docs/SPEC.md FR-4.15) as the layers document's
 * `searched-place` group: a pin at the point the search returned, its tip on the point, over
 * every label in every mode, so an address or a small town among others is found at a glance.
 * The basemap writes a town's name centred on that point, so the pin stands over the name
 * without hiding it.
 *
 * The client fills the GeoJSON source with the picked point, or empties it, and draws the pin
 * image in the colors PIN_METADATA gives: the shape is the client's. Not IMAGES_METADATA, whose
 * entries the apps read as Spots badges.
 */

export const SEARCHED_PLACE_SOURCE = 'searched-place';
export const SEARCHED_PLACE_LAYER_ID = 'searched-place-pin';
export const PIN_IMAGE = 'searched-place-pin';
export const PIN_METADATA = 'holdmytrack:pin';

export interface PinColors {
  fill: string;
  ring: string;
}

const ACCENT = '#b07e2e'; // --fm-accent
const WHITE = '#ffffff';

export function searchedPlaceGroup(): GroupPart {
  const colors: PinColors = { fill: ACCENT, ring: WHITE };
  return {
    group: {
      id: 'searched-place',
      placement: 'top',
      sources: { [SEARCHED_PLACE_SOURCE]: { type: 'geojson' } },
      layers: [
        {
          id: SEARCHED_PLACE_LAYER_ID,
          type: 'symbol',
          source: SEARCHED_PLACE_SOURCE,
          metadata: { [PIN_METADATA]: colors },
          // The labels stay: the pin neither hides them nor gives way to them.
          layout: { 'icon-image': PIN_IMAGE, 'icon-anchor': 'bottom', 'icon-allow-overlap': true, 'icon-ignore-placement': true },
        },
      ],
    },
    // The same in every mode, over imagery too: the white ring reads on any ground.
    view: () => ({ layout: {}, paint: {} }),
  };
}
