import type { BBox, PlaceSearchResult } from '../api.ts';

/** A search's answer, with the text `q` it asked for. */
export type Answer = { q: string } & ({ state: 'loading' } | { state: 'done'; result: PlaceSearchResult } | { state: 'failed'; message: string });

/** The longest search the server takes, in characters (`services/server/api/paths/places.yaml`). */
const MAX_QUERY = 200;

/** What Go's `unicode.IsSpace` counts as space: the server's `strings.Fields` splits on these. */
const SPACE = /[\t\n\v\f\r \u0085\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000]+/;

/** What a submit sends, as the server reads it: each run of space one space, none at the ends,
 *  empty when there is nothing to send. Control characters, which the server refuses and no one
 *  sees in the box, are dropped; the box's `maxLength` keeps it within MAX_QUERY characters, and
 *  this cuts what got past it. */
export function searchText(input: string): string {
  // eslint-disable-next-line no-control-regex
  const visible = input.replace(/[\u0000-\u0008\u000e-\u001f\u007f-\u0084\u0086-\u009f]/g, '');
  const text = visible.split(SPACE).filter(Boolean).join(' ');
  return [...text].slice(0, MAX_QUERY).join('').trimEnd();
}

/** The map's view as the endpoint's `bbox`: west,south,east,north. The server rounds it outward
 *  and decides which views to ignore (IMPLEMENTATION.md §4.37), so this only shortens the numbers. */
export function viewParam(west: number, south: number, east: number, north: number): string {
  return [west, south, east, north].map((v) => v.toFixed(4)).join(',');
}

/** A found place's box as the camera fits it: a place across the antimeridian comes with west
 *  greater than east, and goes east past 180 instead, the way `flyToBBox` takes it. */
export function placeBox(bbox: readonly [number, number, number, number]): BBox {
  const [west, south, east, north] = bbox;
  return [west, south, east < west ? east + 360 : east, north];
}

/** Where a search stands: asked, answered from Nominatim or from the outlines, or failed. */
export type SearchOutcome = 'loading' | 'nominatim' | 'outlines' | 'failed';

/** Whether submitting the same search over the same view shows this outcome again instead of
 *  asking: held Enter repeats the submit, and each request takes one of Nominatim's slots. An
 *  answer from the outlines or a failure is asked again, since Nominatim may answer now; the
 *  server caches neither. */
export function reusesOutcome(outcome: SearchOutcome): boolean {
  return outcome === 'loading' || outcome === 'nominatim';
}

/** Which line says who answered, under the results. The demo never reaches Nominatim, so its line
 *  doesn't suggest that a later search finds more. */
export function creditLine(source: 'nominatim' | 'outlines', isDemo: boolean): 'nominatim' | 'outlines' | 'outlinesDemo' {
  return source === 'outlines' && isDemo ? 'outlinesDemo' : source;
}

/** Whether the box's `text` keeps the pin on the place picked from the search for `pickedFor`:
 *  only while it still says that search, as the search reads it, so any edit that changes what
 *  it asks for, emptying it included, takes the pin away. */
export function keepsPin(pickedFor: string | null, text: string): boolean {
  return pickedFor !== null && searchText(text) === pickedFor;
}

/** The answer shown under the box's `text`: only the one for what it says, as the search reads
 *  it, so an edit hides an answer until that is asked, or the text is back. */
export function currentAnswer(answer: Answer | null, text: string): Answer | null {
  return answer !== null && answer.q === searchText(text) ? answer : null;
}

/** What a screen reader hears for an answer, as a key and count to word; null for a failure,
 *  which the results announce as an alert of their own. */
export function announcement(answer: Answer): { key: 'searching' | 'none' } | { key: 'found'; n: number } | null {
  if (answer.state === 'loading') return { key: 'searching' };
  if (answer.state === 'failed') return null;
  const n = answer.result.places.length;
  return n === 0 ? { key: 'none' } : { key: 'found', n };
}
