import type { LngLatBoundsLike, Map as MapLibreMap } from 'maplibre-gl';
import type { BBox } from '../api.ts';

/**
 * Flying the map to a track's bounds.
 *
 * The bounds come from `GET /v2/tracks`'s per-row `bbox` (§4.7) rather than from the
 * rendered tiles: a track outside the current viewport isn't in any loaded tile, so asking
 * the map where it is would only ever work for tracks already on screen.
 */

/**
 * Never zoom past this, however small the box. A short track — or one clipped to almost
 * nothing by a Private location — has near-zero extent, and fitBounds on a degenerate box
 * happily zooms to MapLibre's z22 maximum, where the overzoomed z14 basemap has nothing left
 * to place the track against. z18 is still readable street-level detail.
 */
const MAX_FLY_ZOOM = 18;

/**
 * The share of the map container the fitted bounds should span along its tighter axis — the
 * rest is split evenly as padding on each side, which also keeps the track clear of the
 * docked header and the map's own controls.
 */
export const FLY_FILL = 0.75;

/** Long enough to read as a flight rather than a cut, short enough not to feel slow. */
const FLY_DURATION_MS = 900;

/**
 * The smallest box containing all of them, or null if there were none. Longitude goes the
 * shorter way round, as each track's own bbox does (IMPLEMENTATION.md §4.7): New Zealand
 * and Hawaii make a box across the Pacific, east past 180, not one across every other
 * longitude. The box starts at some box's west edge, so each is tried as the start, every box
 * moved to begin at or after it; the narrowest wins. A group's few hundred boxes at most keep
 * that quadratic search cheap.
 */
export function unionBBox(boxes: readonly BBox[]): BBox | null {
  if (boxes.length === 0) return null;
  const south = Math.min(...boxes.map((b) => b[1]));
  const north = Math.max(...boxes.map((b) => b[3]));
  // Each box's west within −180…180, its width kept: east may pass 180.
  const arcs = boxes.map((b) => {
    const shift = 360 * Math.floor((b[0] + 180) / 360);
    return [b[0] - shift, b[2] - shift] as const;
  });
  let best: [number, number] = [-180, 180];
  for (const [start] of arcs) {
    let end = start;
    for (const [west, east] of arcs) end = Math.max(end, west < start ? east + 360 : east);
    if (end - start < best[1] - best[0]) best = [start, end];
  }
  return [best[0], south, best[1], north];
}

/** Marks a camera move the app made, not the user: the list doesn't follow it (useAreaList.ts). */
export const APP_FLIGHT = 'appFlight';

/** A camera move the person made: by hand, or a flight tagged `{ [APP_FLIGHT]: false }`, as
 *  a picked place's is. The list follows it, and it cancels the opening view (useOpeningView.ts). */
export function personMove(event: object): boolean {
  const e = event as Record<string, unknown>;
  return Boolean(e.originalEvent) || e[APP_FLIGHT] === false;
}

/** Calls [onMove] when the person starts moving the map; returns the way to stop. MapLibre starts a
 *  lone wheel tick's move without its DOM event, so an untagged move after a wheel counts too; a
 *  wheel that moves nothing, as at the zoom's limit, doesn't. */
export function onPersonMove(map: Pick<MapLibreMap, 'on' | 'off'>, onMove: () => void): () => void {
  let wheeled = false;
  const onWheel = () => {
    wheeled = true;
  };
  const onMoveStart = (event: object) => {
    if (personMove(event) || (wheeled && !(APP_FLIGHT in event))) onMove();
  };
  map.on('wheel', onWheel);
  map.on('movestart', onMoveStart);
  return () => {
    map.off('wheel', onWheel);
    map.off('movestart', onMoveStart);
  };
}

/** `tag` rides on the flight's events, so a listener can tell its own `moveend` from another's.
 *  `{ [APP_FLIGHT]: false }` makes it the person's move (`personMove`). */
export function flyToBBox(map: MapLibreMap, bbox: BBox, tag: Record<string, unknown> = {}): void {
  const bounds: LngLatBoundsLike = [
    [bbox[0], bbox[1]],
    [bbox[2], bbox[3]],
  ];
  const { clientWidth, clientHeight } = map.getContainer();
  const x = (clientWidth * (1 - FLY_FILL)) / 2;
  const y = (clientHeight * (1 - FLY_FILL)) / 2;
  const padding = { top: y, bottom: y, left: x, right: x };
  map.fitBounds(bounds, { padding, maxZoom: MAX_FLY_ZOOM, duration: FLY_DURATION_MS }, { [APP_FLIGHT]: true, ...tag });
}
