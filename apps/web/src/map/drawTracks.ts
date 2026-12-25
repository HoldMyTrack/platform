import type { FilterSpecification, Map as MapLibreMap } from 'maplibre-gl';
import { beneathBasemapLabels, setHiddenGroups } from './applyLayers.ts';
import { TRACKS_MIN_ZOOM } from './config.ts';
import { styleReady } from './styleReady.ts';
import { SATELLITE_TRACK_COLOR, TRACK_COLOR, TRACKS_LAYER_ID, TRACKS_SOURCE_LAYER } from './tracksGroup.ts';

/**
 * The account's tracks while one is drawn (DrawMap.tsx) or its route edited (EditRouteMap.tsx):
 * every line thin and faded under it, or none when "Show my tracks" is off, with nothing focused
 * or clickable.
 *
 * The tracks' own layers and the pace bands step aside whole, and one
 * layer over the same source stands in for them. Restyling the tracks' own would never settle:
 * the layers document puts its look back on every `styledata`, which each change fires again.
 */
const LAYER_ID = 'draw-tracks';

/** The tracks' own color, thinner and faded: a grey reads as one more of the map's roads. */
function drawTrackPaint(satellite: boolean): Record<string, unknown> {
  return { 'line-color': satellite ? SATELLITE_TRACK_COLOR : TRACK_COLOR, 'line-opacity': satellite ? 0.75 : 0.65, 'line-width': 2 };
}

/** Idempotent, and sets only what differs: it runs on every `styledata`. `except` is the track being
 *  edited, whose old route would show under the new one. */
export function showDrawTracks(map: MapLibreMap, shown: boolean, satellite: boolean, except: string | null = null): void {
  setHiddenGroups(map, 'draw', ['tracks', 'route-bands']);
  if (!styleReady(map)) return;
  if (!shown) {
    if (map.getLayer(LAYER_ID)) map.removeLayer(LAYER_ID);
    return;
  }
  // The tracks' own filter leaves out the hidden ones and those past the list's cap.
  if (!map.getSource('tracks') || !map.getLayer(TRACKS_LAYER_ID)) return;
  const own = map.getFilter(TRACKS_LAYER_ID) ?? null;
  const filter = except === null ? own : (['all', ['!=', ['get', 'id'], except], ...(own ? [own] : [])] as FilterSpecification);
  const paint = drawTrackPaint(satellite);
  if (!map.getLayer(LAYER_ID)) {
    map.addLayer(
      {
        id: LAYER_ID,
        type: 'line',
        source: 'tracks',
        'source-layer': TRACKS_SOURCE_LAYER,
        minzoom: TRACKS_MIN_ZOOM,
        layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint,
        ...(filter && { filter }),
      },
      beneathBasemapLabels(map),
    );
    return;
  }
  if (JSON.stringify(map.getFilter(LAYER_ID) ?? null) !== JSON.stringify(filter)) map.setFilter(LAYER_ID, filter);
  for (const [prop, value] of Object.entries(paint)) {
    if (map.getPaintProperty(LAYER_ID, prop as never) !== value) map.setPaintProperty(LAYER_ID, prop as never, value as never);
  }
}

/** Gives the tracks their own layers back. */
export function removeDrawTracks(map: MapLibreMap): void {
  if (styleReady(map) && map.getLayer(LAYER_ID)) map.removeLayer(LAYER_ID);
  setHiddenGroups(map, 'draw', []);
}
