import { useCallback, useEffect, useRef, type Dispatch } from 'react';
import type { Map as MapLibreMap } from 'maplibre-gl';
import { personMove } from './bbox.ts';
import type { MapMode } from './mapMode.ts';
import type { MapSessionEvent } from './session.ts';
import type { Track } from '../api.ts';

/**
 * A Library row's link (`/?track=&day=`), once, on arrival. Normal mode first,
 * since only it focuses. A track already listed is focused at once; else Dates becomes its
 * day, the camera moves onto that day's tracks (useDatesFlight.ts), and the focus waits until the
 * list holds it. The person moving the map meanwhile drops the focus, as it does the flight, or
 * the track would take the camera whenever a later pan listed it. The day is the track's local day, as the server reads a bare from/to
 * (IMPLEMENTATION.md §4.30); a UTC day would miss an evening track west of Greenwich.
 */
export function useViewOnMap(
  map: MapLibreMap | null,
  target: { id: string; day: string } | null,
  state: { mode: MapMode; tracks: readonly Track[] },
  dispatch: Dispatch<MapSessionEvent>,
  focus: (id: string) => void,
): void {
  const { mode, tracks } = state;
  const pendingFocusRef = useRef<string | null>(null);
  const view = useCallback(
    (trackId: string, day: string) => {
      if (mode !== 'normal') dispatch({ type: 'modeChanged', mode: 'normal' });
      if (tracks.some((a) => a.id === trackId)) {
        focus(trackId);
        return;
      }
      pendingFocusRef.current = trackId;
      dispatch({ type: 'dayViewed', day });
    },
    [mode, dispatch, tracks, focus],
  );
  useEffect(() => {
    if (!map) return;
    const onMoveStart = (event: object) => {
      if (personMove(event)) pendingFocusRef.current = null;
    };
    map.on('movestart', onMoveStart);
    return () => {
      map.off('movestart', onMoveStart);
    };
  }, [map]);
  const arrivedRef = useRef(false);
  useEffect(() => {
    if (target === null || arrivedRef.current || !map) return;
    arrivedRef.current = true;
    view(target.id, target.day);
  }, [target, view, map]);
  useEffect(() => {
    const pending = pendingFocusRef.current;
    if (pending === null || !map) return;
    if (tracks.some((a) => a.id === pending)) {
      pendingFocusRef.current = null;
      focus(pending);
    }
  }, [map, tracks, focus]);
}
