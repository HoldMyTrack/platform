import type { BBox } from '../api.ts';

/** From this zoom a street is readable, so a drawing in view is too, however short. */
const READABLE_ZOOM = 12;
/** The least of the view's width or height a drawing in view takes up to be readable further out. */
const READABLE_SHARE = 0.1;

/** Whether a drawing brought back can be seen where the map is; if not, the map flies to it. Each
 *  box is west, south, east, north, east of 180 across the antimeridian. */
export function draftReadable(drawing: BBox, view: BBox, zoom: number): boolean {
  const [west, south, east, north] = drawing;
  const across = [-360, 0, 360].some((turn) => west + turn < view[2] && east + turn > view[0]);
  if (!across || south >= view[3] || north <= view[1]) return false;
  return zoom >= READABLE_ZOOM || Math.max((east - west) / (view[2] - view[0]), (north - south) / (view[3] - view[1])) >= READABLE_SHARE;
}
