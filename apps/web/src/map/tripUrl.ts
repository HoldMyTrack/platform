import type { PanelTab } from '../ui/TracksPanel.tsx';

/** The open Trip in the URL (FR-13.6), kept there so a refresh or a shared link returns to it. */

/** `?trip=<id>`, or null. */
export function tripParam(search: string): string | null {
  return new URLSearchParams(search).get('trip') || null;
}

/** The tab a link to the map named, `?tab=trips` or `?private-locations`, taken from the URL on
 *  arrival (App.tsx). */
export interface ArrivalTab {
  trips: boolean;
  private: boolean;
}

/** The panel's tab on mount: Tracks for an arriving track, Trips for `?trip=` or a link to it,
 *  Privacy for a link to it (FR-7.1). */
export function initialPanelTab(search: string, arrivingOnTrack: boolean, linked: ArrivalTab): PanelTab {
  if (arrivingOnTrack) return 'tracks';
  if (tripParam(search) !== null || linked.trips) return 'trips';
  return linked.private ? 'private' : 'tracks';
}

/** Whether a phone's panel opens with it: a link to a tab is to what it lists, a waiting Trip copy
 *  or the Private locations, while one to a track or a Trip is to its route on the map. */
export function initialSheetOpen(search: string, arrivingOnTrack: boolean, linked: ArrivalTab): boolean {
  return !arrivingOnTrack && tripParam(search) === null && (linked.trips || linked.private);
}

/** The URL with `?trip=` set, or removed for null; the hash and other parameters kept. */
export function urlWithTrip(location: { pathname: string; search: string; hash: string }, id: string | null): string {
  const params = new URLSearchParams(location.search);
  if (id === null) params.delete('trip');
  else params.set('trip', id);
  const qs = params.toString();
  return location.pathname + (qs ? `?${qs}` : '') + location.hash;
}

/** What opening or closing a Trip does to history: push, replace, or nothing (Back/Forward already moved it). */
export type TripNav = 'push' | 'replace' | 'none';
