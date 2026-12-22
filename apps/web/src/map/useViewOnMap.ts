import { useCallback, useEffect, useRef, type Dispatch } from 'react';
import type { Map as MapLibreMap } from 'maplibre-gl';
import { onPersonMoveAfterFlight } from './bbox.ts';
import { linkDropped, linkFlies } from './cameraRules.ts';
import { datesFlightFrames } from './useDatesFlight.ts';
import type { MapMode } from './mapMode.ts';
import type { MapSessionEvent } from './session.ts';
import type { Track } from '../api.ts';
import type { DateFilter } from '../ui/dateFilter.ts';

/**
 * A Library row's link (`/?track=&day=`), once, on arrival. Normal mode first,
 * since only it focuses. A track already listed is focused at once; else Dates becomes its
 * day, the camera moves onto that day's tracks (useDatesFlight.ts), and the focus waits until the
 * list holds it. The day is the track's local day, as the server reads a bare from/to
 * (IMPLEMENTATION.md §4.30); a UTC day would miss an evening track west of Greenwich.
 *
 * The person moving the map after that flight starts keeps the camera: the track is then focused where
 * the map is (cameraRules.ts's `linkFlies`). A move before it doesn't count, nor does any when no flight
 * framed the track (a Private track, a failed request, Dates cleared first), since the map hasn't been
 * to it yet. Setting other Dates or focusing another track drops the link (`linkDropped`).
 */
export function useViewOnMap(
  map: MapLibreMap | null,
  target: { id: string; day: string } | null,
  state: { mode: MapMode; tracks: readonly Track[]; dates: DateFilter; flyRequest: boolean; focused: string | null },
  dispatch: Dispatch<MapSessionEvent>,
  focus: (id: string) => void,
): void {
  const { mode, tracks, dates, flyRequest, focused } = state;
  const pendingFocusRef = useRef<{ id: string; day: string; dayShown: boolean; flown: boolean; moved: boolean; stopListening: () => void } | null>(null);
  const view = useCallback(
    (m: MapLibreMap, trackId: string, day: string) => {
      if (mode !== 'normal') dispatch({ type: 'modeChanged', mode: 'normal' });
      if (tracks.some((a) => a.id === trackId)) {
        focus(trackId);
        return;
      }
      const pending = { id: trackId, day, dayShown: false, flown: false, moved: false, stopListening: () => {} };
      pending.stopListening = onPersonMoveAfterFlight(
        m,
        (event) => datesFlightFrames(event, trackId),
        () => (pending.moved = true),
        () => (pending.flown = true),
      );
      pendingFocusRef.current = pending;
      dispatch({ type: 'dayViewed', day });
    },
    [mode, dispatch, tracks, focus],
  );
  const arrivedRef = useRef(false);
  useEffect(() => {
    if (target === null || arrivedRef.current || !map) return;
    arrivedRef.current = true;
    view(map, target.id, target.day);
  }, [target, view, map]);
  useEffect(() => {
    const pending = pendingFocusRef.current;
    if (pending === null || !map) return;
    const datesKept = dates.after === pending.day && dates.before === pending.day;
    if (datesKept) pending.dayShown = true;
    const dropped = linkDropped(pending, { datesKept, flyRequest, focused });
    if (!dropped && !tracks.some((a) => a.id === pending.id)) return;
    pendingFocusRef.current = null;
    pending.stopListening();
    if (dropped) return;
    if (linkFlies(pending, datesKept)) focus(pending.id);
    else dispatch({ type: 'focused', id: pending.id });
  }, [map, tracks, dates, flyRequest, focused, dispatch, focus]);
}
