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
 * The route tools (IMPLEMENTATION.md §4.7.7): which knobs each one takes, where its knob
 * goes, and what Apply would do — pure functions, no React. Their cases are
 * `testdata/client-rules/edit-route-{step,nearest,tap-knob,tool}.json`, which Android and iOS run
 * too.
 *
 * A knob's position counts points along `visible`, so a stationary stretch isn't squashed into
 * a pixel. The range tools take two knobs on points; Split, Move point and Delete point take one
 * on a point; Add point takes one anywhere along the line, `i + f` being a fraction `f` of the
 * way from point `i` to the next.
 */
export type RouteTool = 'chop' | 'bridge' | 'break' | 'split' | 'add' | 'move' | 'delete';

export const ROUTE_TOOLS: readonly RouteTool[] = ['chop', 'bridge', 'break', 'split', 'add', 'move', 'delete'];

/** Whether the tool takes two knobs, a section between them. */
export function isRangeTool(tool: RouteTool | null): tool is 'chop' | 'bridge' | 'break' {
  return tool === 'chop' || tool === 'bridge' || tool === 'break';
}

/** Whether the tool's knob moves smoothly along the line, not from point to point. */
export function isSmooth(tool: RouteTool | null): boolean {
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
  | 'bridge_gap'
  | 'on_point'
  | 'no_room'
  | 'move_drag';

export interface ToolState {
  tool: RouteTool;
  visible: readonly RoutePoint[];
  starts: readonly number[];
  /** Add point: the time of every point recorded, removed or not, none of which it takes. */
  recorded?: readonly number[];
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
      // A removed point's gap moves to the next point kept, so the ends would stay apart.
      if (starts.some((st) => st > lo && st <= hi)) return { reason: 'bridge_gap' };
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
      const f = s.at - seg;
      // A knob on a recorded point would stack the new point on it.
      if (!s.place && (f <= 0 || f >= 1)) return { reason: 'on_point' };
      const [lon, lat] = s.place ?? along(a, b, f);
      return out(addBetween(a, b, lon, lat, s.recorded), 'no_room');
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
        else d.dimmed.push(lo);
        if (s.tool === 'bridge') d.added.push([lonLat(lo), lonLat(hi)]);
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

/** A point tool's knob by the timestamp of the point at or before it and the fraction past
 *  that point, so an edit that shifts indices (Undo, Reset, a deleted point) leaves it where
 *  it was, or on the next point when its own is gone. `n` counts the points before it with the
 *  same timestamp: files timed to the second repeat one. */
export interface PointKnob {
  t: number;
  n: number;
  f: number;
}

export function knobToTime(visible: readonly RoutePoint[], pos: number): PointKnob {
  const last = visible.length - 1;
  const i = Math.min(last, Math.max(0, Math.floor(pos)));
  const t = visible[i]![2];
  let n = 0;
  while (visible[i - n - 1]?.[2] === t) n++;
  return { t, n, f: Math.min(1, Math.max(0, pos - i)) };
}

/** Where ‹ or › moves a section's knob at point `i`: past every point sharing its timestamp, which
 *  an edit can't tell apart. */
export function stepMoment(visible: readonly RoutePoint[], i: number, dir: -1 | 1, min: number, max: number): number {
  let to = i;
  while (to + dir >= min && to + dir <= max) {
    to += dir;
    if (visible[to]![2] !== visible[i]![2]) break;
  }
  return to;
}

/** The knob's position in `visible`: on the first point at or after its time, the fraction
 *  kept only while that point is its own. */
export function knobFromTime(visible: readonly RoutePoint[], k: PointKnob): number {
  const last = visible.length - 1;
  const found = visible.findIndex((p) => p[2] >= k.t);
  let i = found < 0 ? last : found;
  for (let n = 0; n < k.n && visible[i + 1]?.[2] === k.t; n++) i++;
  return Math.min(last, i + (visible[i]![2] === k.t ? k.f : 0));
}

/** Where a tool's one knob sits for `pos`, the middle of the track when it hasn't been moved:
 *  on a point, or for a smooth knob inside a segment (the middle of the one starting or else
 *  ending there), so Add point never starts on a recorded point. */
export function placeKnob(visible: readonly RoutePoint[], starts: readonly number[], smooth: boolean, pos: number | null): number {
  const last = visible.length - 1;
  const at = Math.min(last, Math.max(0, pos ?? last / 2));
  if (!smooth) return Math.round(at);
  if (!Number.isInteger(at)) return at;
  if (isSegment(visible, starts, at)) return at + 0.5;
  if (isSegment(visible, starts, at - 1)) return at - 0.5;
  return at;
}

/** The readout's distance and time at a knob: a point's own, or for a knob inside a segment
 *  the share of the way between its ends. `seg` is the point it sits on or after. */
export function knobReadout(visible: readonly RoutePoint[], distances: readonly number[], pos: number): { seg: number; distance: number; time: number } {
  const last = visible.length - 1;
  const seg = Math.min(Math.max(0, last - 1), Math.floor(pos));
  const f = pos - seg;
  if (f <= 0 || last === 0) return { seg, distance: distances[seg]!, time: visible[seg]![2] };
  return {
    seg,
    distance: distances[seg]! + (distances[seg + 1]! - distances[seg]!) * f,
    time: visible[seg]![2] + (visible[seg + 1]![2] - visible[seg]![2]) * f,
  };
}
