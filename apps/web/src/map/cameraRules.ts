/** Where the camera goes when a Trip's list or a Library link's track lands (FR-13.6), as plain values. */
import type { BBox, Track } from '../api.ts';

type Framable = Pick<Track, 'bbox' | 'pending' | 'private'>;

/** Whether a fit over several tracks frames this one (SPEC.md FR-5.8): not Pending, and not
 *  Private, whose bbox is its location's circle, which only focusing that row flies to. */
export function framed<T extends Framable>(track: T): track is T & { bbox: BBox } {
  return track.bbox !== null && !track.pending && !track.private;
}

/** The boxes a fit over several tracks frames, in the tracks' order (the `fitBoxes` rule). */
export function fitBoxes(tracks: readonly Framable[]): BBox[] {
  return tracks.filter(framed).map((a) => a.bbox);
}

/** The boxes Show on map frames (the `selectionBoxes` rule): one track's own, a Private one's
 *  circle included; several, fitBoxes's, so a circle never joins other tracks' routes. */
export function selectionBoxes(tracks: readonly Framable[]): BBox[] {
  if (tracks.length === 1) return tracks[0]!.bbox === null ? [] : [tracks[0]!.bbox];
  return fitBoxes(tracks);
}

/**
 * A Trip's first loaded list fits all of it, a trip; a URL view (`#…`) keeps the camera. Returns
 * null to wait for a later list (a Trip with nothing drawn yet), else the tracks to fit,
 * empty for none. Without a Trip the opening view is openingView.ts's.
 */
export function firstListFit(tracks: readonly Track[], tripId: string | null, urlView: boolean): Track[] | null {
  if (tripId === null || urlView) return [];
  const drawn = tracks.filter(framed);
  return drawn.length === 0 ? null : drawn;
}

/** Whether a Library link's camera goes to its track once it's listed. It stays when the person moved
 *  the map after the flight that framed the track ([flown]), or cleared Dates after it. With no such
 *  flight the map hasn't been to the track, so it goes. */
export function linkFlies(link: { flown: boolean; moved: boolean }, datesKept: boolean): boolean {
  return !link.moved && (datesKept || !link.flown);
}

/** Whether the person has gone on to something else before the link's track was listed: focused another
 *  track, or set other Dates, about to fly. Dates set before the link's day was shown, while the map was
 *  loading, are the ones it replaced; a focus cleared by a click on the map picks nothing else. */
export function linkDropped(link: { id: string; dayShown: boolean }, state: { datesKept: boolean; flyRequest: boolean; focused: string | null }): boolean {
  const otherDates = link.dayShown && !state.datesKept && state.flyRequest;
  return otherDates || (state.focused !== null && state.focused !== link.id);
}
