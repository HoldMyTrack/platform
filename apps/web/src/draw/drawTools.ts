import { legLine, legMeters, lineMeters, shortWay, type Drawing, type LegMode, type LngLat } from './drawing.ts';

/**
 * Draw's tools (DrawPanel.tsx): two that draw, and three for one point, which a saved track has too
 * (`SPEC.md` FR-5.7, editing.ts).
 * One click or drag on the map is the whole change, so it is made at once. What changes a section or
 * makes two tracks of one waits until the track is saved. Pure functions, no React.
 */
export type DrawTool = LegMode | 'add' | 'move' | 'delete';

export const DRAW_TOOLS: readonly DrawTool[] = ['paths', 'freehand'];
export const POINT_TOOLS: readonly DrawTool[] = ['add', 'move', 'delete'];

export function isDrawTool(tool: DrawTool): tool is LegMode {
  return tool === 'paths' || tool === 'freehand';
}

// Flat distance, longitude scaled by the latitude's cosine, as routeTools.ts measures a tap.
function flat(a: LngLat, b: LngLat): number {
  const k = Math.cos((((a.lat + b.lat) / 2) * Math.PI) / 180);
  return Math.hypot(shortWay(a.lng - b.lng) * k, a.lat - b.lat);
}

/** The nearest place on the line, as a position `i + f`: a fraction `f` of the way along leg `i`, as
 *  in ui/routeTools.ts. */
export function nearestOnLine(d: Drawing, at: LngLat): number | null {
  const k = Math.cos((at.lat * Math.PI) / 180);
  let best: { leg: number; meters: number; dist: number } | null = null;
  for (let i = 0; i < d.legs.length; i++) {
    const line = legLine(d, i);
    let before = 0;
    for (let j = 1; j < line.length; j++) {
      const [p, q] = [line[j - 1]!, line[j]!];
      const dx = (q.lng - p.lng) * k;
      const dy = q.lat - p.lat;
      const len2 = dx * dx + dy * dy;
      const g = len2 === 0 ? 0 : Math.min(1, Math.max(0, (shortWay(at.lng - p.lng) * k * dx + (at.lat - p.lat) * dy) / len2));
      const dist = flat({ lng: p.lng + (q.lng - p.lng) * g, lat: p.lat + dy * g }, at);
      const step = legMeters(p, q);
      if (!best || dist < best.dist) best = { leg: i, meters: before + step * g, dist };
      before += step;
    }
  }
  if (!best) return null;
  const length = lineMeters(legLine(d, best.leg));
  return best.leg + (length === 0 ? 0 : Math.min(1, best.meters / length));
}
