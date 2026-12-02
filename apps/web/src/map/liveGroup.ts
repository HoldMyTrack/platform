import { ROLE_METADATA, type GroupPart } from './mapLayers.ts';

/**
 * A recording under way in the apps (apps/docs/SPEC.md FR-5.1) as the layers document's `live`
 * group: a GeoJSON source the app fills from the phone with a line per stretch so far and a
 * point at its latest position. The web records nothing, so its source stays empty. Over every mode and every
 * label, in a color no other line uses: red alone is the fastest pace band (bandsGroup.ts), so a
 * white casing sets it apart.
 */

// Ids no released app uses for its own live line (Android's live-track, iOS's recording-live),
// so a build from before this group draws only its own.
export const LIVE_SOURCE = 'live-recording';

const CASING_LAYER_ID = 'live-recording-casing';
const LINE_LAYER_ID = 'live-recording-line';
const POSITION_LAYER_ID = 'live-recording-position';

const LIVE_COLOR = '#e53935'; // the apps' record button
const CASING_COLOR = '#ffffff';
const LINE_WIDTH = 4;
// 1.5 px of casing showing on each side of the line.
const CASING_WIDTH = LINE_WIDTH + 3;
const POSITION_RADIUS = 6;

const isLine = ['==', ['geometry-type'], 'LineString'];
const isPoint = ['==', ['geometry-type'], 'Point'];

export function liveGroup(): GroupPart {
  return {
    group: {
      id: 'live',
      placement: 'top',
      sources: { [LIVE_SOURCE]: { type: 'geojson' } },
      layers: [
        {
          id: CASING_LAYER_ID,
          type: 'line',
          source: LIVE_SOURCE,
          filter: isLine as never,
          metadata: { [ROLE_METADATA]: 'live-casing' },
          layout: { 'line-cap': 'round', 'line-join': 'round' },
          paint: { 'line-color': CASING_COLOR, 'line-width': CASING_WIDTH },
        },
        {
          id: LINE_LAYER_ID,
          type: 'line',
          source: LIVE_SOURCE,
          filter: isLine as never,
          metadata: { [ROLE_METADATA]: 'live' },
          layout: { 'line-cap': 'round', 'line-join': 'round' },
          paint: { 'line-color': LIVE_COLOR, 'line-width': LINE_WIDTH },
        },
        {
          id: POSITION_LAYER_ID,
          type: 'circle',
          source: LIVE_SOURCE,
          filter: isPoint as never,
          paint: { 'circle-color': LIVE_COLOR, 'circle-radius': POSITION_RADIUS, 'circle-stroke-color': CASING_COLOR, 'circle-stroke-width': 2 },
        },
      ],
    },
    // The same in every mode, over imagery too: the casing reads on any ground.
    view: () => ({ layout: {}, paint: {} }),
  };
}