import { useCallback, useEffect, useRef, type Dispatch } from 'react';
import type { Map as MapLibreMap } from 'maplibre-gl';
import type { MapMode } from './mapMode.ts';
import type { MapSessionEvent } from './session.ts';
import type { Track } from '../api.ts';

/**
 * A Library row's link (`/?track=&day=`), once, on arrival. Normal mode first,
 * since only it focuses. A track already listed is focused at once; else Dates becomes its
 * day, the camera moves onto that day's tracks (useDatesFlight.ts), and the focus waits until the
 * list holds it (session.ts's `arriving`), leaving the camera if the person has moved it since.
 * The day is the track's local day, as the server reads a bare from/to (IMPLEMENTATION.md §4.30);
 * a UTC day would miss an evening track west of Greenwich.
 */
export function useViewOnMap(
  map: MapLibreMap | null,
  target: { id: string; day: string } | null,
  state: { mode: MapMode; tracks: readonly Track[]; arriving: { id: string; moved: boolean } | null },
  dispatch: Dispatch<MapSessionEvent>,
  focus: (id: string) => void,
): void {
  const { mode, tracks, arriving } = state;
  const view = useCallback(
    (trackId: string, day: string) => {
      if (mode !== 'normal') dispatch({ type: 'modeChanged', mode: 'normal' });
      if (tracks.some((a) => a.id === trackId)) {
        focus(trackId);
        return;
      }
      dispatch({ type: 'dayViewed', id: trackId, day });
    },
    [mode, dispatch, tracks, focus],
  );
  const arrivedRef = useRef(false);
  useEffect(() => {
    if (target === null || arrivedRef.current || !map) return;
    arrivedRef.current = true;
    view(target.id, target.day);
  }, [target, view, map]);
  useEffect(() => {
    if (arriving === null || !map || !tracks.some((a) => a.id === arriving.id)) return;
    if (arriving.moved) dispatch({ type: 'focused', id: arriving.id });
    else focus(arriving.id);
  }, [map, tracks, arriving, dispatch, focus]);
}
