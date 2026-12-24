import { useCallback, useEffect, useRef, useState, type Dispatch } from 'react';
import type { Map as MapLibreMap } from 'maplibre-gl';
import { APP_FLIGHT } from './bbox.ts';
import { areaLoad, listFollows } from './areaLoad.ts';
import type { MapSessionEvent } from './session.ts';
import type { BBox } from '../api.ts';

/** How long the map has to settle before the list follows it, so a pan in steps asks once. */
const SETTLE_MS = 300;

/** The visible map as the list's `bbox`, to about a metre so a redraw asks nothing new. */
export function viewArea(map: MapLibreMap): BBox {
  const b = map.getBounds();
  const round = (v: number) => Math.round(v * 1e5) / 1e5;
  return [round(b.getWest()), round(b.getSouth()), round(b.getEast()), round(b.getNorth())];
}

/** Where the camera is, to tell a move from the map changing size alone. */
function cameraAt(map: MapLibreMap): string {
  const { lng, lat } = map.getCenter();
  return [lng.toFixed(6), lat.toFixed(6), map.getZoom().toFixed(4), map.getBearing().toFixed(2), map.getPitch().toFixed(2)].join(' ');
}

/**
 * The list follows the map (docs/SPEC.md FR-5.11): from zoom 4 every move reloads it once the map
 * settles. The app's own flights (APP_FLIGHT: focusing a row, Focus on map, a Trip) leave the list
 * as it is, or clicking a row would shrink the list to that row's track; the opening view and
 * Dates' flight ask for their area themselves. Closing a Trip asks about wherever the map is then,
 * or where its flight ends if the camera is still framing the Trip: a mid-flight view can hold
 * none of what the user was looking at, and the rest of the flight wouldn't reload the list.
 * `area` is the view the list was last asked about.
 * Returns the map's zoom as of its last move.
 */
export function useAreaList(map: MapLibreMap | null, dispatch: Dispatch<MapSessionEvent>, tripId: string | null, area: BBox | null): number {
  const [zoom, setZoom] = useState(() => map?.getZoom() ?? 0);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);

  const listed = useRef(area);
  listed.current = area;
  // The camera is where the app flew it, and the list hasn't been asked about that view since.
  const flown = useRef(false);
  useEffect(() => {
    flown.current = false;
  }, [area]);

  const loadHere = useCallback(() => {
    flown.current = false;
    if (map) dispatch({ type: 'areaLoaded', area: viewArea(map) });
  }, [map, dispatch]);

  useEffect(() => {
    if (!map) return;
    setZoom(map.getZoom());
    let camera = cameraAt(map);
    const onMoveEnd = (event: object) => {
      setZoom(map.getZoom());
      const flight = (event as Record<string, unknown>)[APP_FLIGHT] === true;
      const now = cameraAt(map);
      const cameraMoved = now !== camera;
      camera = now;
      if (flight || cameraMoved) flown.current = flight;
      if (!listFollows({ cameraMoved, byApp: flown.current }, viewArea(map), listed.current)) return;
      if (timer.current !== null) clearTimeout(timer.current);
      if (areaLoad(map.getZoom(), 0, null).load === 'auto') timer.current = setTimeout(loadHere, SETTLE_MS);
    };
    map.on('moveend', onMoveEnd);
    return () => {
      map.off('moveend', onMoveEnd);
      if (timer.current !== null) clearTimeout(timer.current);
    };
  }, [map, loadHere]);

  const tripRef = useRef(tripId);
  useEffect(() => {
    const closed = tripRef.current !== null && tripId === null;
    tripRef.current = tripId;
    if (!closed || !map) return;
    if (!map.isMoving()) {
      loadHere();
      return;
    }
    map.once('moveend', loadHere);
    return () => {
      map.off('moveend', loadHere);
    };
  }, [tripId, map, loadHere]);

  return zoom;
}
