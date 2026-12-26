import { useEffect } from 'react';
import type { Map as MapLibreMap } from 'maplibre-gl';
import { setHiddenTracks, setHoveredTrack, setSelectedTracks, setTrackInteractivityHandlers } from './tracks.ts';

interface SelectionLayerInputs {
  /** The tracks drawn bold (selection.ts's boldTracks). */
  boldIds: readonly string[];
  hoveredId: string | null;
  mapHiddenIds: ReadonlySet<string>;
  /** The editing panel is open: its group and focus must stay, and a track session's clicks aim at points. */
  editOpen: boolean;
  onFocus: (id: string) => void;
  onHover: (id: string | null) => void;
  onClickAway: () => void;
  onPlan: (id: string) => void;
}

/**
 * The selection on the tracks layer: the checked and focused tracks are bold, the hovered one is
 * previewed, and hidden, filtered and Pending tracks aren't drawn. A click on a
 * track focuses it as a row click does; a click away clears the focus and keeps the checked group.
 * While the editing panel is open the handlers go quiet.
 */
export function useSelectionLayers(map: MapLibreMap | null, inputs: SelectionLayerInputs): void {
  const { boldIds, hoveredId, mapHiddenIds, editOpen, onFocus, onHover, onClickAway, onPlan } = inputs;
  useEffect(() => {
    setTrackInteractivityHandlers(
      editOpen ? { onSelect: () => {}, onHover: () => {}, onClickAway: () => {}, onPlan: () => {} } : { onSelect: onFocus, onHover, onClickAway, onPlan },
    );
  }, [onFocus, onHover, onClickAway, onPlan, editOpen]);

  useEffect(() => {
    if (map) setSelectedTracks(map, boldIds);
  }, [map, boldIds]);

  useEffect(() => {
    if (map) setHoveredTrack(map, hoveredId);
  }, [map, hoveredId]);

  useEffect(() => {
    if (map) setHiddenTracks(map, [...mapHiddenIds]);
  }, [map, mapHiddenIds]);
}
