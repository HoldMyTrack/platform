import type { MessageKey } from '../i18n/en.ts';
import { drawReducer, hasLine, legLine, legMeters, lineMeters, shortWay, type DrawAction, type Drawing, type LegMode, type LngLat } from './drawing.ts';

/**
 * Draw's tools (DrawPanel.tsx): Edit route's (`SPEC.md` FR-5.7, ui/routeTools.ts) on the points
 * the user placed, plus two that draw. A Draw tool adds a leg at the end with each click on the
 * map, at once; every other tool takes knobs, shows on the map what it would do and waits for
 * Apply. Pure functions, no React.
 *
 * A knob is a point's index; Add point's and a section's are positions along the line, `i + f`
 * being a fraction `f` of the way along leg `i`, as in routeTools.ts. A section's end between two
 * points gets a point of its own, so a drawing of two points can still be broken in the middle.
 */
export type DrawTool = 'paths' | 'freehand' | 'chop' | 'bridge' | 'break' | 'add' | 'move' | 'delete' | 'split';

export const DRAW_TOOL_GROUPS: readonly { group: 'draw' | 'section' | 'point'; tools: readonly DrawTool[] }[] = [
  { group: 'draw', tools: ['paths', 'freehand'] },
  { group: 'section', tools: ['chop', 'bridge', 'break'] },
  { group: 'point', tools: ['add', 'move', 'delete', 'split'] },
];

export function isDrawTool(tool: DrawTool): tool is LegMode {
  return tool === 'paths' || tool === 'freehand';
}

export function isRangeTool(tool: DrawTool): tool is 'chop' | 'bridge' | 'break' {
  return tool === 'chop' || tool === 'bridge' || tool === 'break';
}

export interface Knobs {
  a: number;
  /** The section's other end, for a range tool. */
  b: number;
}

/** The step of a section's knobs: a tenth of a leg, or whole points once legs are a few pixels wide. */
export function rangeStep(pointCount: number): number {
  return pointCount <= 20 ? 0.1 : 1;
}

/** Where a tool's knobs start: a range tool's at both ends, but Break's around the middle third,
 *  since all of the route can't go; Add point's in the middle of the last leg, a point tool's on the
 *  last point. */
export function defaultKnobs(tool: DrawTool, pointCount: number): Knobs {
  const last = Math.max(pointCount - 1, 0);
  if (tool === 'break' && last > 0) {
    const stepped = (pos: number) => (rangeStep(pointCount) === 1 ? Math.round(pos) : Math.round(pos * 10) / 10);
    return { a: stepped(last / 3), b: stepped((last * 2) / 3) };
  }
  if (isRangeTool(tool)) return { a: 0, b: last };
  if (tool === 'add') return { a: Math.max(last - 0.5, 0), b: 0 };
  return { a: last, b: 0 };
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

/** The nearest point's index; the first wins a tie. */
export function nearestPoint(points: readonly LngLat[], at: LngLat): number {
  let best = 0;
  points.forEach((p, i) => {
    if (flat(p, at) < flat(points[best]!, at)) best = i;
  });
  return best;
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

/** Where a click on the map puts the knobs: a range tool moves the nearer knob to the nearest place
 *  on the line, Add point goes there too, a point tool to the nearest point. */
export function placeKnobs(tool: DrawTool, knobs: Knobs, d: Drawing, at: LngLat): Knobs {
  if (d.points.length === 0) return knobs;
  if (tool === 'add') {
    const pos = nearestOnLine(d, at);
    return pos === null ? knobs : { ...knobs, a: pos };
  }
  if (!isRangeTool(tool)) return { ...knobs, a: nearestPoint(d.points, at) };
  const place = nearestOnLine(d, at);
  if (place === null) return knobs;
  const pos = Math.abs(place - Math.round(place)) <= ON_POINT ? Math.round(place) : place;
  return Math.abs(pos - knobs.a) <= Math.abs(pos - knobs.b) ? { ...knobs, a: pos } : { ...knobs, b: pos };
}

export type ToolOutcome = { action: DrawAction } | { reason: MessageKey };

/**
 * What Apply would do with the knobs where they are, or why it can't. `join` is Bridge's choice;
 * `moveTo` is where Move point's point was dragged on the map. A Draw tool has no Apply.
 */
export function toolOutcome(tool: Exclude<DrawTool, LegMode>, d: Drawing, knobs: Knobs, join: LegMode, moveTo: LngLat | null): ToolOutcome {
  const outcome = rawOutcome(tool, d, knobs, join, moveTo);
  if (!('action' in outcome)) return outcome;
  const after = changed(d, outcome.action);
  return hasLine(after) ? outcome : { reason: 'edit_route.reason.no_line' };
}

const changed = (d: Drawing, action: DrawAction): Drawing => drawReducer({ drawing: d, nextMode: 'paths', past: [], future: [] }, action).drawing;

/** The drawing with a point at each end of a section, and which points they are; null where an end
 *  is in a gap. */
function withEnds(d: Drawing, from: number, to: number): { drawing: Drawing; from: number; to: number } | null {
  let drawing = d;
  let a = from;
  let b = to;
  if (!Number.isInteger(to)) {
    const leg = Math.floor(to);
    drawing = changed(drawing, { type: 'insert', pos: to });
    if (drawing === d) return null;
    // On the same leg, `from` is now that much further along its shorter first half.
    if (from > leg) a = leg + (from - leg) / (to - leg);
    b = leg + 1;
  }
  if (!Number.isInteger(a)) {
    const before = drawing;
    drawing = changed(drawing, { type: 'insert', pos: a });
    if (drawing === before) return null;
    a = Math.floor(a) + 1;
    b += 1;
  }
  return { drawing, from: a, to: b };
}

function rawOutcome(tool: Exclude<DrawTool, LegMode>, d: Drawing, knobs: Knobs, join: LegMode, moveTo: LngLat | null): ToolOutcome {
  const n = d.points.length;
  if (n < 2) return { reason: 'draw.reason.draw_first' };
  const from = Math.min(knobs.a, knobs.b);
  const to = Math.max(knobs.a, knobs.b);
  const between = !Number.isInteger(from) || !Number.isInteger(to);
  if (isRangeTool(tool) && between && from !== to) {
    const leg = Math.floor(from);
    if (tool === 'bridge' && to <= leg + 1 && d.legs[leg]!.mode === join) return { reason: 'draw.reason.already_joined' };
    const ends = withEnds(d, from, to);
    if (!ends) return { reason: 'edit_route.reason.gap' };
    const cut = { from: ends.from, to: ends.to };
    return { action: { type: 'apply', drawing: changed(ends.drawing, tool === 'bridge' ? { type: 'bridge', ...cut, join } : { type: tool, ...cut }) } };
  }
  switch (tool) {
    case 'chop':
      if (from === to) return { reason: 'edit_route.reason.knobs_together' };
      if (from === 0 && to === n - 1) return { reason: 'edit_route.reason.whole_track' };
      return { action: { type: 'chop', from, to } };
    case 'bridge':
      if (from === to) return { reason: 'edit_route.reason.knobs_together' };
      if (to === from + 1 && d.legs[from]!.mode === join) return { reason: 'draw.reason.already_joined' };
      return { action: { type: 'bridge', from, to, join } };
    case 'break':
      if (from === to) return { reason: 'edit_route.reason.knobs_together' };
      if (from === 0 && to === n - 1) return { reason: 'draw.reason.whole_route' };
      if (to === from + 1 && d.legs[from]!.mode === 'gap') return { reason: 'edit_route.reason.already_gap' };
      return { action: { type: 'break', from, to } };
    case 'add': {
      const leg = Math.floor(knobs.a);
      if (knobs.a === leg) return { reason: 'edit_route.reason.on_point' };
      if (d.legs[leg]?.mode === 'gap') return { reason: 'edit_route.reason.gap' };
      return { action: { type: 'insert', pos: knobs.a } };
    }
    case 'move':
      if (!moveTo) return { reason: 'edit_route.reason.move_drag' };
      return { action: { type: 'move', index: knobs.a, point: moveTo } };
    case 'delete':
      if (n <= 2) return { reason: 'edit_route.reason.no_line' };
      return { action: { type: 'remove', index: knobs.a } };
    case 'split':
      return { reason: 'draw.reason.split_saved' };
  }
}
