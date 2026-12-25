import type { BBox } from '../api.ts';
import { TRACKS_MIN_ZOOM } from './config.ts';

/**
 * Whether the list follows the map at `zoom` (docs/SPEC.md FR-5.11): from TRACKS_MIN_ZOOM, where
 * tracks are drawn, on every settled move; further out there's nothing on the map to list. And
 * whether the last area's list was cut at the limit, so the map draws only the listed tracks and
 * says so. `listed` and `total` are the last load's; `total` is null before one.
 */
export function areaLoad(zoom: number, listed: number, total: number | null): { load: 'auto' | 'none'; capped: boolean } {
  return { load: zoom >= TRACKS_MIN_ZOOM ? 'auto' : 'none', capped: total !== null && total > listed };
}

/**
 * Whether the list follows the map once it settles. A move of the camera counts, whoever made it but
 * the app. The map changing size alone, as when the editing panel or a sheet opens over it, doesn't:
 * a list read again for a smaller view would drop tracks, and what was Hidden or Checked with them.
 * It does when that uncovers map outside `listed`, the view last asked about, unless the camera is
 * where the app flew it, which left the list as it was.
 */
export function listFollows(settled: { cameraMoved: boolean; byApp: boolean }, view: BBox, listed: BBox | null): boolean {
  if (settled.byApp) return false;
  if (settled.cameraMoved || listed === null) return true;
  return view[0] < listed[0] || view[1] < listed[1] || view[2] > listed[2] || view[3] > listed[3];
}
