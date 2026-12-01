import type { RoutePoint } from '../api.ts';
import {
  addBetween,
  applyEditStretched,
  breakOp,
  bridgeOp,
  chopOp,
  hasLine,
  moveOp,
  segmentNearest,
  type EditOp,
} from './editRouteOps.ts';

/**
 * The Route tab's tools (IMPLEMENTATION.md §4.7.7): which knobs each one takes, where its knob
 * goes, and what Apply would do — pure functions, no React. Android and iOS run the same cases,
 * `testdata/client-rules/edit-route-{step,nearest,tap-knob,tool}.json`.
 *
 * A knob's position counts points along `visible`, so a stationary stretch isn't squashed into
 * a pixel. The range tools take two knobs on points; Split, Move point and Delete point take one
 * on a point; Add point takes one anywhere along the line, `i + f` being a fraction `f` of the
 * way from point `i` to the next.
 */
export type RouteTool = 'chop' | 'bridge' | 'break' | 'split' | 'add' | 'move' | 'delete';

export const ROUTE_TOOLS: readonly RouteTool[] = ['chop', 'bridge', 'break', 'split', 'add', 'move', 'delete'];

/** Whether the tool takes two knobs, a section between them. */
export function isRangeTool(tool: RouteTool): tool is 'chop' | 'bridge' | 'break' {
  return tool === 'chop' || tool === 'bridge' || tool === 'break';
}

/** Whether the tool's knob moves smoothly along the line, not from point to point. */
export function isSmooth(tool: RouteTool): boolean {
  return tool === 'add';
}

/** Whether a segment runs from point `i` to the next, in one stretch (ADR-0050). */
function isSegment(visible: readonly RoutePoint[], starts: readonly number[], i: number): boolean {
  return i >= 0 && i + 1 < visible.length && !starts.includes(i + 1);
}

/**
 * Where ‹ (`dir` -1) or › (+1) moves a knob at `pos`, kept within `min`…`max`: the next point,
 * or for a smooth knob the middle of the next segment. A knob with nowhere to go stays.
 */
export function stepKnob(
  visible: readonly RoutePoint[],
  starts: readonly number[],
  smooth: boolean,
  pos: number,
  dir: -1 | 1,
  min = 0,
  max = visible.length - 1,
): number {
  if (!smooth) return Math.min(max, Math.max(min, Math.round(pos) + dir));
  let best: number | null = null;
  for (let i = 0; i + 1 < visible.length; i++) {
    const mid = i + 0.5;
    if (!isSegment(visible, starts, i) || mid < min || mid > max) continue;
    if (dir > 0 ? mid > pos + 1e-9 && (best === null || mid < best) : mid < pos - 1e-9 && (best === null || mid > best)) best = mid;
  }
  return best ?? pos;
}

/**
 * Where a tap at `lon`/`lat` puts a knob: the nearest point, or for a smooth knob the nearest
 * place on a segment, measured flat with longitude scaled by the cosine of the latitude. The
 * first wins a tie. A smooth knob with no segment to sit on takes the nearest point.
 */
export function nearestKnob(visible: readonly RoutePoint[], starts: readonly number[], smooth: boolean, lon: number, lat: number): number {
  if (smooth) {
    let best: { pos: number; d: number } | null = null;
    for (let i = 0; i + 1 < visible.length; i++) {
      if (!isSegment(visible, starts, i)) continue;
      const { f, d } = segmentNearest(visible[i]!, visible[i + 1]!, lon, lat);
      if (!best || d < best.d) best = { pos: i + f, d };
    }
    if (best) return best.pos;
  }
  const k = Math.cos((lat * Math.PI) / 180);
  let best = { i: 0, d: Infinity };
  visible.forEach(([plon, plat], i) => {
    const d = ((plon - lon) * k) ** 2 + (plat - lat) ** 2;
    if (d < best.d) best = { i, d };
  });
  return best.i;
}

/** Which of two knobs a tap on point `index` moves: the nearer one, so they never cross; the
 *  start knob on a tie or at it, the end knob past it. */
export function tapKnob(lo: number, hi: number, index: number): 'lo' | 'hi' {
  if (index <= lo) return 'lo';
  if (index >= hi) return 'hi';
  return index - lo <= hi - index ? 'lo' : 'hi';
}

/** Why Apply can't run the tool as its knobs stand. */
export type ToolReason =
  | 'knobs_together'
  | 'whole_track'
  | 'already_gap'
  | 'no_line'
  | 'split_used'
  | 'split_made'
  | 'split_end'
  | 'gap'
  | 'no_room'
  | 'move_drag';

export interface ToolState {
  tool: RouteTool;
  visible: readonly RoutePoint[];
  starts: readonly number[];
  /** The two knobs of a range tool, as indices into `visible`, `lo` <= `hi`. */
  lo: number;
  hi: number;
  /** The one knob of a point tool. */
  at: number;
  /** Add point: where on the map it was tapped, in place of the knob's place on the line. */
  place: [number, number] | null;
  /** Move point: where its point was dragged to. */
  moveTo: [number, number] | null;
  /** The point the session already splits at, if it does: one split per session, and the
   *  other edits wait for it to be undone, since they would apply to both parts. */
  splitAt: number | null;
}

/** The op Apply commits, or why it can't. */
export type ToolOutcome = { op: EditOp } | { reason: ToolReason };

export function toolOutcome(s: ToolState): ToolOutcome {
  const { tool, visible, starts, lo, hi } = s;
  const last = visible.length - 1;
  if (s.splitAt !== null) return { reason: tool === 'split' ? 'split_used' : 'split_made' };
  const out = (op: EditOp | null, reason: ToolReason): ToolOutcome => (op ? { op } : { reason });
  const i = Math.min(last, Math.max(0, Math.round(s.at)));
  switch (tool) {
    case 'chop':
      if (hi <= lo) return { reason: 'knobs_together' };
      return out(chopOp(visible, lo, hi), 'whole_track');
    case 'bridge':
      return out(bridgeOp(visible, lo, hi), 'knobs_together');
    case 'break':
      if (hi <= lo) return { reason: 'knobs_together' };
      if (hi === lo + 1 && starts.includes(hi)) return { reason: 'already_gap' };
      return out(breakOp(visible, starts, lo, hi), 'no_line');
    case 'split':
      if (i < 1 || i > last - 1) return { reason: 'split_end' };
      return { op: { kind: 'split', t: visible[i]![2] } };
    case 'delete': {
      const t = visible[i]![2];
      return out(hasLine(applyEditStretched(visible, starts, { drop: [t] })) ? { kind: 'drop', t } : null, 'no_line');
    }
    case 'move':
      return s.moveTo ? { op: moveOp(visible[i]![2], s.moveTo[0], s.moveTo[1]) } : { reason: 'move_drag' };
    case 'add': {
      const seg = Math.min(Math.max(0, last - 1), Math.max(0, Math.floor(s.at)));
      if (!isSegment(visible, starts, seg)) return { reason: 'gap' };
      const a = visible[seg]!;
      const b = visible[seg + 1]!;
      const [lon, lat] = s.place ?? along(a, b, s.at - seg);
      return out(addBetween(a, b, lon, lat), 'no_room');
    }
  }
}

/** The place a fraction `f` of the way from `a` to `b`. */
export function along(a: RoutePoint, b: RoutePoint, f: number): [number, number] {
  return [a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f];
}

/** What the map shows of a tool: the result of Apply, drawn over the route as it stands. */
export interface Drawing {
  /** Points Apply removes, as inclusive index ranges; every segment touching one is dimmed. */
  removed: [number, number][];
  /** Further segments dimmed, by their first point: one Add point bends away from. */
  dimmed: number[];
  /** From this point on, the line is the split's second part. */
  second: number | null;
  /** Lines Apply adds, as lon/lat. */
  added: number[][][];
  knobs: { i: number; active: boolean }[];
  /** A point Apply puts somewhere new. */
  ghost: [number, number] | null;
  /** A point Apply deletes. */
  cross: number | null;
}

/** The map's drawing for a tool's state and what Apply would do; `active` is the range knob
 *  ‹ and › move. A split already made is drawn whichever tool is chosen. */
export function toolDrawing(s: ToolState, outcome: ToolOutcome, active: 'lo' | 'hi'): Drawing {
  const { visible, starts, lo, hi } = s;
  const last = visible.length - 1;
  const d: Drawing = { removed: [], dimmed: [], second: null, added: [], knobs: [], ghost: null, cross: null };
  const lonLat = (i: number) => [visible[i]![0], visible[i]![1]];
  if (s.splitAt !== null) {
    const i = visible.findIndex((p) => p[2] === s.splitAt);
    if (i >= 0) {
      d.second = i;
      d.knobs.push({ i, active: false });
    }
    return d;
  }
  const op = 'op' in outcome ? outcome.op : null;
  const i = Math.min(last, Math.max(0, Math.round(s.at)));
  switch (s.tool) {
    case 'chop':
    case 'bridge':
    case 'break':
      d.knobs = lo === hi ? [{ i: lo, active: true }] : [{ i: lo, active: active === 'lo' }, { i: hi, active: active === 'hi' }];
      if (!op) break;
      if (s.tool === 'chop') {
        if (lo > 0) d.removed.push([0, lo - 1]);
        if (hi < last) d.removed.push([hi + 1, last]);
      } else {
        if (hi - lo >= 2) d.removed.push([lo + 1, hi - 1]);
        // Bridge joins the knob points, unless a gap already lies between them.
        if (s.tool === 'bridge' && !starts.some((st) => st > lo && st <= hi)) d.added.push([lonLat(lo), lonLat(hi)]);
      }
      break;
    case 'split':
      d.knobs.push({ i, active: true });
      if (op) d.second = i;
      break;
    case 'delete':
      d.knobs.push({ i, active: true });
      if (!op) break;
      d.cross = i;
      d.removed.push([i, i]);
      if (isSegment(visible, starts, i - 1) && isSegment(visible, starts, i)) d.added.push([lonLat(i - 1), lonLat(i + 1)]);
      break;
    case 'move':
      d.knobs.push({ i, active: true });
      if (!s.moveTo) break;
      d.removed.push([i, i]);
      d.ghost = s.moveTo;
      d.added.push([...(starts.includes(i) || i === 0 ? [] : [lonLat(i - 1)]), [...s.moveTo], ...(i === last || starts.includes(i + 1) ? [] : [lonLat(i + 1)])]);
      break;
    case 'add': {
      if (!op || op.kind !== 'add') break;
      const seg = Math.min(last - 1, Math.max(0, Math.floor(s.at)));
      d.ghost = op.at;
      if (s.place) {
        d.dimmed.push(seg);
        d.added.push([lonLat(seg), [...op.at], lonLat(seg + 1)]);
      }
      break;
    }
  }
  return d;
}
