import type { MessageKey } from '../i18n/en.ts';
import { drawReducer, hasLine, legLine, legMeters, lineMeters, sameWay, shortWay, type DrawAction, type Drawing, type LegMode, type LngLat } from './drawing.ts';

/**
 * Draw's tools (DrawPanel.tsx): Edit route's (`SPEC.md` FR-5.7, ui/routeTools.ts) on the points
 * the user placed, less Split, which makes two tracks of one, plus two that draw. One click or drag
 * on the map is a whole change for a Draw tool and for a point's, so it is made at once; a
 * section's takes two knobs, so it shows on the map what it would do and waits for Apply. Pure
 * functions, no React.
 *
 * A place along the line is `i + f`, a fraction `f` of the way along leg `i`, as in routeTools.ts.
 * A section's end between two points gets a point of its own, so a drawing of two points can still
 * be broken in the middle.
 */
export type DrawTool = 'paths' | 'freehand' | 'chop' | 'bridge' | 'break' | 'add' | 'move' | 'delete';

export const DRAW_TOOL_GROUPS: readonly { group: 'draw' | 'section' | 'point'; tools: readonly DrawTool[] }[] = [
  { group: 'draw', tools: ['paths', 'freehand'] },
  { group: 'section', tools: ['chop', 'bridge', 'break'] },
  { group: 'point', tools: ['add', 'move', 'delete'] },
];

export function isDrawTool(tool: DrawTool): tool is LegMode {
  return tool === 'paths' || tool === 'freehand';
}

export type RangeTool = 'chop' | 'bridge' | 'break';

export function isRangeTool(tool: DrawTool): tool is RangeTool {
  return tool === 'chop' || tool === 'bridge' || tool === 'break';
}

/** A section's two ends, in either order. */
export interface Knobs {
  a: number;
  b: number;
}

/** The step of a section's knobs: a tenth of a leg, or whole points once legs are a few pixels wide. */
export function rangeStep(pointCount: number): number {
  return pointCount <= 20 ? 0.1 : 1;
}

/** Where a section's knobs start: at both ends, but Break's around the middle third, since all of
 *  the route can't go. */
export function defaultKnobs(tool: DrawTool, pointCount: number): Knobs {
  const last = Math.max(pointCount - 1, 0);
  if (tool === 'break' && last > 0) {
    const stepped = (pos: number) => (rangeStep(pointCount) === 1 ? Math.round(pos) : Math.round(pos * 10) / 10);
    return { a: stepped(last / 3), b: stepped((last * 2) / 3) };
  }
  return { a: 0, b: last };
}

/** Knobs kept on the drawing after it shrank. */
export function clampKnobs(knobs: Knobs, pointCount: number): Knobs {
  const last = Math.max(pointCount - 1, 0);
  return { a: Math.min(Math.max(knobs.a, 0), last), b: Math.min(Math.max(knobs.b, 0), last) };
}

// Flat distance, longitude scaled by the latitude's cosine, as routeTools.ts measures a tap.
function flat(a: LngLat, b: LngLat): number {
  const k = Math.cos((((a.lat + b.lat) / 2) * Math.PI) / 180);
  return Math.hypot(shortWay(a.lng - b.lng) * k, a.lat - b.lat);
}

/** The nearest place on a leg that isn't a gap, as a position `i + f`. */
export function nearestOnLine(d: Drawing, at: LngLat): number | null {
  const k = Math.cos((at.lat * Math.PI) / 180);
  let best: { leg: number; meters: number; dist: number } | null = null;
  for (let i = 0; i < d.legs.length; i++) {
    if (d.legs[i]!.mode === 'gap') continue;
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

/** How near a point, in parts of a leg, a click puts a section's knob on the point itself. */
const ON_POINT = 0.08;

/** A click on the map moves the nearer knob to the nearest place on the line. */
export function placeKnobs(knobs: Knobs, d: Drawing, at: LngLat): Knobs {
  const place = nearestOnLine(d, at);
  if (place === null) return knobs;
  const pos = Math.abs(place - Math.round(place)) <= ON_POINT ? Math.round(place) : place;
  return Math.abs(pos - knobs.a) <= Math.abs(pos - knobs.b) ? { ...knobs, a: pos } : { ...knobs, b: pos };
}

export type ToolOutcome = { action: DrawAction } | { reason: MessageKey };

/** How Bridge joins the ends: straight, or along a kind of path. */
export interface Join {
  mode: LegMode;
  kind: string;
}

/** What Apply would do with the knobs where they are, or why it can't. */
export function toolOutcome(tool: RangeTool, d: Drawing, knobs: Knobs, join: Join): ToolOutcome {
  const outcome = rawOutcome(tool, d, knobs, join);
  if (!('action' in outcome)) return outcome;
  return hasLine(changed(d, outcome.action, join.kind)) ? outcome : { reason: 'edit_route.reason.no_line' };
}

const changed = (d: Drawing, action: DrawAction, kind: string): Drawing => drawReducer({ drawing: d, nextMode: 'paths', nextKind: kind, past: [], future: [] }, action).drawing;

/** The drawing with a point at each end of a section, and which points they are; null where an end
 *  is in a gap. */
function withEnds(d: Drawing, from: number, to: number): { drawing: Drawing; from: number; to: number } | null {
  let drawing = d;
  let a = from;
  let b = to;
  if (!Number.isInteger(to)) {
    const leg = Math.floor(to);
    drawing = changed(drawing, { type: 'insert', pos: to }, '');
    if (drawing === d) return null;
    // On the same leg, `from` is now that much further along its shorter first half.
    if (from > leg) a = leg + (from - leg) / (to - leg);
    b = leg + 1;
  }
  if (!Number.isInteger(a)) {
    const before = drawing;
    drawing = changed(drawing, { type: 'insert', pos: a }, '');
    if (drawing === before) return null;
    a = Math.floor(a) + 1;
    b += 1;
  }
  return { drawing, from: a, to: b };
}

function rawOutcome(tool: RangeTool, d: Drawing, knobs: Knobs, join: Join): ToolOutcome {
  const n = d.points.length;
  if (n < 2) return { reason: 'draw.reason.draw_first' };
  const from = Math.min(knobs.a, knobs.b);
  const to = Math.max(knobs.a, knobs.b);
  if (from === to) return { reason: 'edit_route.reason.knobs_together' };
  if (from === 0 && to === n - 1 && tool !== 'bridge') return { reason: tool === 'chop' ? 'edit_route.reason.whole_track' : 'draw.reason.whole_route' };
  const leg = Math.floor(from);
  if (tool === 'bridge' && to <= leg + 1 && sameWay(d.legs[leg]!, join)) return { reason: 'draw.reason.already_joined' };
  const actionOf = (a: number, b: number): DrawAction => (tool === 'bridge' ? { type: 'bridge', from: a, to: b, join: join.mode } : { type: tool, from: a, to: b });
  if (Number.isInteger(from) && Number.isInteger(to)) {
    if (tool === 'break' && to === from + 1 && d.legs[from]!.mode === 'gap') return { reason: 'edit_route.reason.already_gap' };
    return { action: actionOf(from, to) };
  }
  const ends = withEnds(d, from, to);
  if (!ends) return { reason: 'edit_route.reason.gap' };
  return { action: { type: 'apply', drawing: changed(ends.drawing, actionOf(ends.from, ends.to), join.kind) } };
}
