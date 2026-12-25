import type { Map as MapLibreMap } from 'maplibre-gl';
import { shortWay, type LngLat } from '../draw/drawing.ts';

export type WaitingLeg = readonly [from: LngLat, to: LngLat];

interface Pixel {
  x: number;
  y: number;
}

const SVG = 'http://www.w3.org/2000/svg';
/** Clear of the points at a leg's ends, on screen. */
const END_GAP_PX = 10;
/** Up and to the right of the point, out from under the pointer that placed it. */
const SPINNER_OFFSET_PX = 20;

/** The line between two places on screen, short of both by `gap`, or null when nothing is left. */
export function between(a: Pixel, b: Pixel, gap: number): [Pixel, Pixel] | null {
  const length = Math.hypot(b.x - a.x, b.y - a.y);
  if (length <= 2 * gap) return null;
  const [dx, dy] = [((b.x - a.x) / length) * gap, ((b.y - a.y) / length) * gap];
  return [
    { x: a.x + dx, y: a.y + dy },
    { x: b.x - dx, y: b.y - dy },
  ];
}

/**
 * The legs waiting for their paths: faint, then with dashes running from start to end and a spinner by the
 * last one's end once the wait is worth showing. SVG over the map, moved with it, as reachLabel.ts
 * is: a map layer's dashes move only by restyling it, and each step would fire `styledata` and
 * draw the map again.
 */
export function addWaitingLegs(map: MapLibreMap): { set: (legs: readonly WaitingLeg[], finding: boolean) => void; remove: () => void } {
  const el = (name: string, className: string, parent: Element) => {
    const node = document.createElementNS(SVG, name);
    node.setAttribute('class', className);
    return parent.appendChild(node);
  };
  const svg = document.createElementNS(SVG, 'svg');
  svg.setAttribute('class', 'draw-waiting');
  svg.setAttribute('aria-hidden', 'true');
  const lines = el('g', 'draw-waiting__legs', svg);
  const spinner = el('g', 'draw-waiting__spinner', svg);
  el('circle', 'draw-waiting__disc', spinner).setAttribute('r', '11');
  el('circle', 'draw-waiting__arc', spinner).setAttribute('r', '6');
  // Under the map's markers and popups, which come after the canvas.
  map.getCanvas().after(svg);

  let legs: readonly WaitingLeg[] = [];
  const place = () => {
    // Elements stay with their leg's place in the list, since a new one starts its dashes over.
    while (lines.childElementCount > legs.length) lines.lastElementChild!.remove();
    let end: Pixel | null = null;
    legs.forEach(([from, to], i) => {
      // On the copy of the world in view, the short way across the antimeridian.
      const lng = from.lng + 360 * Math.round((map.getCenter().lng - from.lng) / 360);
      const a = map.project([lng, from.lat]);
      end = map.project([lng + shortWay(to.lng - from.lng), to.lat]);
      const line = between(a, end, END_GAP_PX);
      const d = line ? `M${line.map((p) => `${p.x.toFixed(1)} ${p.y.toFixed(1)}`).join('L')}` : '';
      let leg = lines.children[i];
      if (!leg) {
        leg = el('g', 'draw-waiting__leg', lines);
        el('path', 'draw-waiting__casing', leg);
        el('path', 'draw-waiting__line', leg);
      }
      for (const path of leg.children) path.setAttribute('d', d);
    });
    const at = end as Pixel | null;
    if (at) spinner.setAttribute('transform', `translate(${(at.x + SPINNER_OFFSET_PX).toFixed(1)} ${(at.y - SPINNER_OFFSET_PX).toFixed(1)})`);
  };
  map.on('move', place);
  map.on('resize', place);
  return {
    set: (next, finding) => {
      legs = next;
      svg.classList.toggle('draw-waiting--shown', finding && legs.length > 0);
      place();
    },
    remove: () => {
      map.off('move', place);
      map.off('resize', place);
      svg.remove();
    },
  };
}
