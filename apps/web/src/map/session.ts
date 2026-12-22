/**
 * The map's cross-feature state and the rules between its parts, as a reducer: which tracks
 * the list and the tracks show (the area and the Dates filter, or a Trip), the selection over
 * them, the mode, and whether the camera moves onto what's shown next. Features read it and change
 * it only through events; side effects (flights, the URL) stay with them. The apps' `MapSession`s
 * run the same cases, `testdata/client-rules`'s `webSession` and `panelState`.
 */
import type { Track, BBox } from '../api.ts';
import { passesFilters, type DistanceRange } from '../ui/trackFacets.ts';
import { ALL_TIME, type DateFilter } from '../ui/dateFilter.ts';
import type { MapMode } from './mapMode.ts';
import { toggled, toggledVisibility, toolbarTarget, withoutIds } from './selection.ts';

export interface Selection {
  /** The checkbox group the toolbar acts on. */
  checked: Set<string>;
  /** The one track a row's text or its track focused: bolded and flown to. */
  focused: string | null;
  /** Tracks hidden from the map. */
  hidden: Set<string>;
  excludedTypes: Set<string>;
  distanceFilter: DistanceRange | null;
}

interface MapSession {
  /** The Dates filter (FR-5.12); all time until set. */
  dates: DateFilter;
  /** The map view the list was last asked about (FR-5.11); null until the opening view settles. */
  area: BBox | null;
  /** The open Trip: the list and tracks are its tracks, [dates] and [area] kept for when it closes. */
  tripId: string | null;
  /** The camera moves onto what's shown next: a Trip's list, or what Dates matches. */
  flyRequest: boolean;
  /** The track a Library link opened, focused once the list holds it; [moved] when the person has
   *  moved the map since its day was flown to, so the focus leaves the camera. */
  arriving: { id: string; moved: boolean } | null;
  selection: Selection;
  mode: MapMode;
  /** The checked group and focus as Normal mode left them, restored on the way back. */
  modeSnapshot: { checked: Set<string>; focused: string | null } | null;
}

export type MapSessionEvent =
  /** Dates changed (dateFilter.ts's setDateFilter). The selection stays, as on any reload; the
   *  list then drops what left it (`listLoaded`). [fly] moves the camera onto the matches once. */
  | { type: 'datesSet'; dates: DateFilter; fly: boolean }
  /** The list is asked about this view: a move of the map from zoom 4 (FR-5.11), the opening view, Dates' flight's end, or a Trip closed. */
  | { type: 'areaLoaded'; area: BBox }
  /** "View on map" for a track not listed: Dates on its own day, and the camera onto it. */
  | { type: 'dayViewed'; id: string; day: string }
  | { type: 'tripEntered'; id: string }
  | { type: 'tripExited' }
  /** The camera has moved for the requested list. */
  | { type: 'flyConsumed' }
  /** The person moved the map (bbox.ts's `onPersonMove`). */
  | { type: 'personMoved' }
  | { type: 'modeChanged'; mode: MapMode }
  | { type: 'checkToggled'; id: string }
  | { type: 'checkedSet'; ids: Iterable<string> }
  | { type: 'focused'; id: string | null }
  /** The toolbar's Show/Hide over its target. */
  | { type: 'visibilityToggled' }
  /** A filter changed; a checked row among [tracks] (the range's) that it now hides is unchecked. */
  | { type: 'typeToggled'; trackType: string; tracks: readonly Track[] }
  | { type: 'distanceSet'; filter: DistanceRange | null; tracks: readonly Track[] }
  | { type: 'filtersReset' }
  /** A list was read for the area or Trip shown: a row it no longer has leaves the selection. */
  | { type: 'listLoaded'; ids: Iterable<string> }
  /** Tracks left the account (deleted, or taken out of the open Trip): their ids leave the selection. */
  | { type: 'tracksRemoved'; ids: Iterable<string>; unfocusOnly?: boolean };

export function emptySelection(): Selection {
  return { checked: new Set(), focused: null, hidden: new Set(), excludedTypes: new Set(), distanceFilter: null };
}

export function initialSession(tripId: string | null): MapSession {
  return { dates: ALL_TIME, area: null, tripId, flyRequest: false, arriving: null, selection: emptySelection(), mode: 'normal', modeSnapshot: null };
}

/** The snapshot Fog holds, emptied: a Trip opened or closed there clears what Normal set aside. */
function emptySnapshot(snapshot: MapSession['modeSnapshot']): MapSession['modeSnapshot'] {
  return snapshot && { checked: new Set(), focused: null };
}

/** Two boxes the same to about a metre: a view the list was already asked about. */
function sameArea(a: BBox | null, b: BBox): boolean {
  return a !== null && a.every((v, i) => Math.abs(v - (b[i] ?? NaN)) < 1e-5);
}

/** `checked` without the rows the filters hide; the same set when they hide none of it. */
function checksPassing(checked: Set<string>, tracks: readonly Track[], excludedTypes: ReadonlySet<string>, distanceFilter: DistanceRange | null): Set<string> {
  const filtered = new Set(tracks.filter((a) => checked.has(a.id) && !passesFilters(a, excludedTypes, distanceFilter)).map((a) => a.id));
  return withoutIds(checked, filtered) as Set<string>;
}

export function mapSessionReducer(state: MapSession, event: MapSessionEvent): MapSession {
  const select = (selection: Partial<Selection>): MapSession => ({ ...state, selection: { ...state.selection, ...selection } });
  switch (event.type) {
    case 'datesSet':
      return { ...state, dates: event.dates, flyRequest: event.fly && state.tripId === null, arriving: null };
    case 'areaLoaded':
      return sameArea(state.area, event.area) ? state : { ...state, area: event.area };
    case 'dayViewed':
      return {
        ...mapSessionReducer(state, { type: 'datesSet', dates: { after: event.day, before: event.day }, fly: true }),
        arriving: { id: event.id, moved: false },
      };
    case 'tripEntered':
      return { ...state, tripId: event.id, flyRequest: true, arriving: null, selection: emptySelection(), modeSnapshot: emptySnapshot(state.modeSnapshot) };
    case 'tripExited':
      // The list returns to the area and Dates; the camera stays.
      return { ...state, tripId: null, flyRequest: false, selection: emptySelection(), modeSnapshot: emptySnapshot(state.modeSnapshot) };
    case 'flyConsumed':
      return state.flyRequest ? { ...state, flyRequest: false } : state;
    case 'personMoved':
      // The move wins over Dates' flight still waiting for its answer. A Library link's goes on:
      // the person asked for that track, and the map waits for it on the world view.
      if (state.flyRequest) return state.tripId === null && state.arriving === null ? { ...state, flyRequest: false } : state;
      return state.arriving !== null && !state.arriving.moved ? { ...state, arriving: { ...state.arriving, moved: true } } : state;
    case 'modeChanged': {
      if (event.mode === state.mode) return state;
      // Fog can't select or focus: leaving Normal keeps the group and focus aside, and returning
      // restores them.
      if (state.mode === 'normal') {
        const { checked, focused } = state.selection;
        return { ...state, mode: event.mode, modeSnapshot: { checked, focused }, selection: { ...state.selection, checked: new Set(), focused: null } };
      }
      if (event.mode === 'normal' && state.modeSnapshot) {
        const { checked, focused } = state.modeSnapshot;
        return { ...state, mode: event.mode, modeSnapshot: null, selection: { ...state.selection, checked, focused } };
      }
      return { ...state, mode: event.mode, modeSnapshot: event.mode === 'normal' ? null : state.modeSnapshot };
    }
    case 'checkToggled':
      return select({ checked: toggled(state.selection.checked, event.id) });
    case 'checkedSet':
      return select({ checked: new Set(event.ids) });
    case 'focused':
      if (state.selection.focused === event.id && state.arriving === null) return state;
      return { ...select({ focused: event.id }), arriving: null };
    case 'visibilityToggled':
      return select({ hidden: toggledVisibility(state.selection.hidden, toolbarTarget(state.selection.checked, state.selection.focused)) });
    case 'typeToggled': {
      const excludedTypes = toggled(state.selection.excludedTypes, event.trackType);
      return select({ excludedTypes, checked: checksPassing(state.selection.checked, event.tracks, excludedTypes, state.selection.distanceFilter) });
    }
    case 'distanceSet':
      if (state.selection.distanceFilter === event.filter) return state;
      return select({ distanceFilter: event.filter, checked: checksPassing(state.selection.checked, event.tracks, state.selection.excludedTypes, event.filter) });
    case 'filtersReset':
      return select({ excludedTypes: new Set(), distanceFilter: null });
    case 'listLoaded': {
      const kept = new Set(event.ids);
      const { checked, focused, hidden } = state.selection;
      const set = state.modeSnapshot;
      const held = [...checked, ...hidden, ...(focused !== null ? [focused] : []), ...(set?.checked ?? []), ...(set?.focused != null ? [set.focused] : [])];
      const gone = new Set(held.filter((id) => !kept.has(id)));
      return gone.size === 0 ? state : mapSessionReducer(state, { type: 'tracksRemoved', ids: gone });
    }
    case 'tracksRemoved': {
      const ids = new Set(event.ids);
      const { checked, focused, hidden } = state.selection;
      const nextFocused = focused !== null && ids.has(focused) ? null : focused;
      if (event.unfocusOnly) return nextFocused === focused ? state : select({ focused: nextFocused });
      const nextChecked = withoutIds(checked, ids);
      const nextHidden = withoutIds(hidden, ids);
      const set = state.modeSnapshot;
      const nextSet = set && { checked: withoutIds(set.checked, ids) as Set<string>, focused: set.focused !== null && ids.has(set.focused) ? null : set.focused };
      const setChanged = set !== null && (nextSet!.checked !== set.checked || nextSet!.focused !== set.focused);
      if (nextFocused === focused && nextChecked === checked && nextHidden === hidden && !setChanged) return state;
      return {
        ...state,
        modeSnapshot: setChanged ? nextSet : set,
        selection: { ...state.selection, focused: nextFocused, checked: nextChecked as Set<string>, hidden: nextHidden as Set<string> },
      };
    }
  }
}
