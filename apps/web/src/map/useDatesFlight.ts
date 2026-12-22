import { useEffect, type Dispatch } from 'react';
import type { Map as MapLibreMap } from 'maplibre-gl';
import { datesQuery } from './trackQuery.ts';
import { flyToBBox, onPersonMove, unionBBox } from './bbox.ts';
import { viewArea } from './useAreaList.ts';
import { listArea } from '../api.ts';
import { fitBoxes, framed } from './cameraRules.ts';
import type { MapSessionEvent } from './session.ts';
import type { DateFilter } from '../ui/dateFilter.ts';

/** Tags each Dates flight, so its own `moveend` is told from another's. A newer flight's `stop()`
 *  ends the older one early, mid-way: that one's `moveend` is dropped, and only the newest loads
 *  the area. The listener outlives the effect, which re-runs as soon as the flight is consumed. */
const DATES_FLIGHT = 'datesFlight';
let flights = 0;

/** The ids of the tracks a Dates flight frames, on its events. */
const FRAMED_IDS = 'framedIds';

/** Whether the event is of a Dates flight that frames the track. A Private one is left out of it. */
export function datesFlightFrames(event: object, id: string): boolean {
  return ((event as Record<string, unknown>)[FRAMED_IDS] as string[] | undefined)?.includes(id) ?? false;
}

/**
 * Setting Dates moves the camera once onto what they match, wherever it is (docs/SPEC.md
 * FR-5.12): asked for without an area, since the area holds only what's in view. The list then
 * follows the camera's new view. Nothing matched leaves the camera, and so does the person moving
 * the map before the answer, when the request [flyYields] (session.ts). A move asked for before the
 * request, as Find my location still looking is, gives way to it instead.
 */
export function useDatesFlight(map: MapLibreMap | null, dispatch: Dispatch<MapSessionEvent>, state: { flyRequest: boolean; flyYields: boolean; tripId: string | null; dates: DateFilter }): void {
  const { flyRequest, flyYields, tripId, dates } = state;
  useEffect(() => {
    if (!map || !flyRequest || tripId !== null) return;
    const controller = new AbortController();
    const askedAt = performance.now();
    let flight = 0;
    const onMoveEnd = (event: object) => {
      if ((event as Record<string, unknown>)[DATES_FLIGHT] !== flight) return;
      map.off('moveend', onMoveEnd);
      if (flight === flights) dispatch({ type: 'areaLoaded', area: viewArea(map) });
    };
    const stopListening = onPersonMove(map, (began) => {
      if (!flyYields || began < askedAt || controller.signal.aborted) return;
      // Aborted here, not by the effect's cleanup: an answer could land before the next render.
      controller.abort();
      dispatch({ type: 'flyConsumed' });
    });
    listArea(datesQuery(dates), controller.signal)
      .then(({ tracks }) => {
        if (controller.signal.aborted) return;
        const bounds = unionBBox(fitBoxes(tracks));
        if (!bounds) return;
        flight = ++flights;
        map.on('moveend', onMoveEnd);
        flyToBBox(map, bounds, { [DATES_FLIGHT]: flight, [FRAMED_IDS]: tracks.filter(framed).map((t) => t.id) });
      })
      .catch(() => {
        // The camera stays; the list still shows Dates over the area in view.
      })
      // Consumed once answered: consuming first would re-run this effect and abort the request.
      .finally(() => {
        stopListening();
        if (!controller.signal.aborted) dispatch({ type: 'flyConsumed' });
      });
    return () => controller.abort();
  }, [map, flyRequest, flyYields, tripId, dates, dispatch]);
}
