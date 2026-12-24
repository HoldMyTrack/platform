import type { BBox } from '../api.ts';
import { legLine, type Drawing, type LngLat } from './drawing.ts';

/** From this zoom a street is readable, so a drawing in view is too, however short. */
const READABLE_ZOOM = 12;
/** The least of the view's width or height a drawing takes up to be readable further out. */
const READABLE_SHARE = 0.1;

/** Whether a drawing brought back can be seen where the map is; if not, the map flies to it. `box`
 *  is the drawing's; each box is west, south, east, north, east of 180 across the antimeridian. */
export function draftReadable(drawing: Drawing, box: BBox, view: BBox, zoom: number): boolean {
  if (zoom < READABLE_ZOOM && Math.max((box[2] - box[0]) / (view[2] - view[0]), (box[3] - box[1]) / (view[3] - view[1])) < READABLE_SHARE) return false;
  // Its line, not its box: inside a loop the box fills the view and nothing drawn is in it.
  const lines = [...drawing.points.map((p) => [p, p]), ...drawing.legs.flatMap((leg, i) => (leg.mode === 'gap' ? [] : [legLine(drawing, i)]))];
  return lines.some((line) => line.slice(1).some((to, i) => [-360, 0, 360].some((turn) => crosses(line[i]!, to, turn, view))));
}

/** Whether the segment, moved `turn` degrees east, has any part in the view: what is left of it
 *  after cutting it at each side. */
function crosses(from: LngLat, to: LngLat, turn: number, [west, south, east, north]: BBox): boolean {
  let start = 0;
  let end = 1;
  const x = from.lng + turn;
  const dx = to.lng - from.lng;
  const dy = to.lat - from.lat;
  for (const [step, room] of [[-dx, x - west], [dx, east - x], [-dy, from.lat - south], [dy, north - from.lat]] as const) {
    if (step === 0) {
      if (room < 0) return false;
    } else if (step < 0) start = Math.max(start, room / step);
    else end = Math.min(end, room / step);
  }
  return start <= end;
}
