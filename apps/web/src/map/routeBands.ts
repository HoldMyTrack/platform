import type { GeoJSONSource, Map as MapLibreMap } from 'maplibre-gl';
import type { TrackRouteMetrics } from '../api.ts';
import { stretchRuns } from '../ui/editRouteOps.ts';

/**
 * Fills the layers document's `route-bands` source (bandsGroup.ts) with the focused track's
 * pace bands: one line per run the server worked out (`GET /v2/tracks/{id}/route-metrics`), each
 * with its `band` index for the layer to color. Neighbouring runs share their boundary point, so
 * the pieces join without a gap. Then the route, a line per stretch, for the group's direction
 * arrows: none crosses a gap (ADR-0050).
 */
const BAND_SOURCE_ID = 'route-bands';

const EMPTY = { type: 'FeatureCollection' as const, features: [] };

/** The source's data for `metrics`: a line per band run, then the route in recording order. */
export function bandsData(metrics: TrackRouteMetrics): GeoJSON.FeatureCollection<GeoJSON.LineString> {
  const line = (points: TrackRouteMetrics['points'], properties: Record<string, unknown>) => ({
    type: 'Feature' as const,
    properties,
    geometry: { type: 'LineString' as const, coordinates: points.map((p): [number, number] => [p.lon, p.lat]) },
  });
  const runs = metrics.bands.map(({ band, start, end }) => line(metrics.points.slice(start, end + 1), { band }));
  const route = stretchRuns(metrics.stretches, 0, metrics.points.length - 1)
    .filter(([a, b]) => b > a)
    .map(([a, b]) => line(metrics.points.slice(a, b + 1), { route: true }));
  return { type: 'FeatureCollection', features: [...runs, ...route] };
}

export function setRouteBands(map: MapLibreMap, metrics: TrackRouteMetrics): void {
  const source = map.getSource(BAND_SOURCE_ID) as GeoJSONSource | undefined;
  if (!source) return;
  source.setData(bandsData(metrics));
}

/** Called whenever the selection leaves exactly one track. */
export function clearRouteBands(map: MapLibreMap): void {
  (map.getSource(BAND_SOURCE_ID) as GeoJSONSource | undefined)?.setData(EMPTY);
}
