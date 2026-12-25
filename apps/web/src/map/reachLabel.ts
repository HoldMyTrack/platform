import type { Map as MapLibreMap } from 'maplibre-gl';
import { arcNorthwest } from '../geo.ts';

/** How far the next leg can follow paths: a dotted circle around where it starts, and what it says. */
export interface Reach {
  from: { lng: number; lat: number };
  meters: number;
  label: string;
}

const SVG = 'http://www.w3.org/2000/svg';
const PATH_ID = 'draw-reach-arc';

/**
 * The circle's label, once along its northwest, wherever that quarter is long enough for it. SVG
 * over the map, moved with it: as a symbol layer's text on a line it came and went with the zoom,
 * since MapLibre leaves out one whose line its tiles cut badly.
 */
export function addReachLabel(map: MapLibreMap): { set: (reach: Reach | null) => void; remove: () => void } {
  const svg = document.createElementNS(SVG, 'svg');
  svg.setAttribute('class', 'draw-reach-label');
  const arc = svg.appendChild(document.createElementNS(SVG, 'path'));
  arc.id = PATH_ID;
  const text = svg.appendChild(document.createElementNS(SVG, 'text'));
  text.setAttribute('dy', '-6');
  const along = text.appendChild(document.createElementNS(SVG, 'textPath'));
  along.setAttribute('href', `#${PATH_ID}`);
  along.setAttribute('startOffset', '50%');
  // On a path, a text's length counts only the letters that fit, so a straight copy is measured.
  const straight = svg.appendChild(document.createElementNS(SVG, 'text'));
  straight.style.visibility = 'hidden';
  // Under the map's markers and popups, which come after the canvas.
  map.getCanvas().after(svg);

  let reach: Reach | null = null;
  const place = () => {
    svg.style.display = reach ? '' : 'none';
    if (!reach) return;
    const { from, meters, label } = reach;
    // On the copy of the world in view.
    const turn = 360 * Math.round((map.getCenter().lng - from.lng) / 360);
    const points = arcNorthwest(from.lng + turn, from.lat, meters).map((at) => map.project(at));
    arc.setAttribute('d', `M${points.map((p) => `${p.x.toFixed(1)} ${p.y.toFixed(1)}`).join('L')}`);
    if (along.textContent !== label) along.textContent = straight.textContent = label;
    text.style.display = straight.getComputedTextLength() > arc.getTotalLength() ? 'none' : '';
  };
  map.on('move', place);
  map.on('resize', place);
  return {
    set: (next) => {
      reach = next;
      place();
    },
    remove: () => {
      map.off('move', place);
      map.off('resize', place);
      svg.remove();
    },
  };
}
