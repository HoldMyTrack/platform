import type { RouteEdit, RoutePoint } from '../api.ts';
import { haversineM } from '../geo.ts';

/**
 * The Edit route session's history (§4.7.7) — pure functions, no React. Android's
 * `EditRouteOps.kt` runs the same cases, `testdata/client-rules/edit-route-*.json`.
 *
 * A session is the edit the track already had when the editor opened (`base`) plus a stack of
 * ops committed since. What the map shows is always a replay of the whole stack on top of the
 * original points, never a mutated copy: Undo pops one op, Cancel drops the stack, and Apply
 * folds it into the one `RouteEdit` the server stores. Every op addresses points by timestamp,
 * the same way the server's spec does, so the fold is just collecting them.
 */
export type EditOp =
  /** Keep only the points from one timestamp to another (inclusive) — the Chop button. */
  | { kind: 'chop'; keep: [number, number] }
  /** Remove the points between two knobs and join the knob points — the Bridge button. */
  | { kind: 'bridge'; remove: [number, number] }
  /** Remove the points between two knobs and leave a gap between the knob points, the later
   *  one starting a stretch (ADR-0050) — the Break button. */
  | { kind: 'break'; ends: [number, number] }
  /** Remove one point — a click in Delete point mode. */
  | { kind: 'drop'; t: number }
  /** Put one point somewhere else — a drag in Move point mode. */
  | { kind: 'move'; t: number; to: [number, number] }
  /** Put a new point at `at`, at time `t` between its neighbours' — a click in Add point mode. */
  | { kind: 'add'; t: number; at: [number, number] }
  /** Discard every earlier edit, including the one saved before this session. */
  | { kind: 'reset' }
  /** Split the track in two at one point (§4.7.8) — the Split button. Not part of the
   *  edit: Save sends it beside the folded edit, which then applies to both pieces. */
  | { kind: 'split'; t: number };

/** Folds `base` and the op stack into one edit. Never returns empty arrays — an unedited
 *  track folds to `{}`. Moving or deleting an added point changes its `add` entry. */
export function foldEdit(base: RouteEdit | null, ops: readonly EditOp[]): RouteEdit {
  let keep = base?.keep ? ([...base.keep] as [number, number]) : undefined;
  let remove = base?.remove ? base.remove.map((r) => [...r] as [number, number]) : [];
  let breaks = base?.break ? base.break.map((r) => [...r] as [number, number]) : [];
  let drop = base?.drop ? [...base.drop] : [];
  let move: Record<string, [number, number]> = { ...base?.move };
  let add: Record<string, [number, number]> = { ...base?.add };
  for (const op of ops) {
    switch (op.kind) {
      case 'reset':
        keep = undefined;
        remove = [];
        breaks = [];
        drop = [];
        move = {};
        add = {};
        break;
      case 'chop':
        keep = keep ? [Math.max(keep[0], op.keep[0]), Math.min(keep[1], op.keep[1])] : op.keep;
        break;
      case 'bridge':
        remove.push(op.remove);
        break;
      case 'break':
        breaks.push(op.ends);
        break;
      case 'drop':
        if (String(op.t) in add) delete add[String(op.t)];
        else drop.push(op.t);
        break;
      case 'move':
        // A point dragged twice ends where it was dropped last.
        if (String(op.t) in add) add[String(op.t)] = op.to;
        else move[String(op.t)] = op.to;
        break;
      case 'add':
        add[String(op.t)] = op.at;
        break;
      case 'split':
        break;
    }
  }
  return {
    ...(keep ? { keep } : {}),
    ...(remove.length > 0 ? { remove } : {}),
    ...(breaks.length > 0 ? { break: breaks } : {}),
    ...(drop.length > 0 ? { drop } : {}),
    ...(Object.keys(move).length > 0 ? { move } : {}),
    ...(Object.keys(add).length > 0 ? { add } : {}),
  };
}

export function isEmptyEdit(edit: RouteEdit): boolean {
  return (
    !edit.keep &&
    !edit.remove?.length &&
    !edit.break?.length &&
    !edit.drop?.length &&
    Object.keys(edit.move ?? {}).length === 0 &&
    Object.keys(edit.add ?? {}).length === 0
  );
}

/** Points and where each stretch starts in them, 0 first (ADR-0050). */
export interface Stretched {
  points: RoutePoint[];
  starts: number[];
}

/** The points that survive `edit`, in order, moved where it moves them — the same as the
 *  server's `RouteEdit.Apply`, so what the editor shows is exactly what Apply will produce. */
export function applyEdit(points: readonly RoutePoint[], edit: RouteEdit): RoutePoint[] {
  return applyEditStretched(points, [0], edit).points;
}

/**
 * `applyEdit` with the stretches: `starts` are where they start in `points`, and the result's
 * are where they start in what survives. As on the server, a removed point's gap moves to the
 * next point kept, the first point kept at or after a Break's later end starts a stretch, and an
 * added point goes after any at its moment and starts none.
 */
export function applyEditStretched(points: readonly RoutePoint[], starts: readonly number[], edit: RouteEdit): Stretched {
  const startSet = new Set(starts);
  let marked = points.map((p, i): [RoutePoint, boolean] => [p, i > 0 && startSet.has(i)]);
  const add = Object.entries(edit.add ?? {})
    .map(([t, at]): [number, [number, number]] => [Number(t), at as [number, number]])
    .sort((a, b) => a[0] - b[0]);
  if (add.length > 0) {
    const withAdded: [RoutePoint, boolean][] = [];
    let i = 0;
    for (const [t, at] of add) {
      while (i < marked.length && marked[i]![0][2] <= t) withAdded.push(marked[i++]!);
      withAdded.push([[at[0], at[1], t], false]);
    }
    marked = [...withAdded, ...marked.slice(i)];
  }
  const drop = new Set(edit.drop ?? []);
  const remove = edit.remove ?? [];
  const breaks = edit.break ?? [];
  const broken = breaks.map(() => false);
  const move = edit.move ?? {};
  const out: RoutePoint[] = [];
  const outStarts = [0];
  let carry = false;
  for (const [p, starting] of marked) {
    const t = p[2];
    const gone =
      (edit.keep && (t < edit.keep[0] || t > edit.keep[1])) ||
      drop.has(t) ||
      remove.some(([a, b]) => t >= a && t <= b) ||
      breaks.some(([a, b]) => t > a && t < b);
    if (gone) {
      carry ||= starting;
      continue;
    }
    let starts = starting || carry;
    carry = false;
    breaks.forEach(([, b], i) => {
      if (!broken[i] && t >= b) {
        broken[i] = true;
        starts = true;
      }
    });
    if (starts && out.length > 0) outStarts.push(out.length);
    const to = move[String(t)];
    out.push(to ? [to[0], to[1], t] : p);
  }
  return { points: out, starts: outStarts };
}

/** Each stretch's [first, last] index within points `from` to `to`, inclusive, so a line
 *  drawn over them never crosses a gap. */
export function stretchRuns(starts: readonly number[], from: number, to: number): [number, number][] {
  const runs: [number, number][] = [];
  let a = from;
  for (const s of starts) {
    if (s > from && s <= to) {
      runs.push([a, s - 1]);
      a = s;
    }
  }
  if (a <= to) runs.push([a, to]);
  return runs;
}

/** The op a Move point drag commits: the point at `t` dropped at `lon`/`lat`, rounded to the
 *  1e-6° (~0.1 m) the server sends points in. */
export function moveOp(t: number, lon: number, lat: number): EditOp {
  const round = (v: number) => Math.round(v * 1e6) / 1e6;
  return { kind: 'move', t, to: [round(lon), round(lat)] };
}

/** The dragged point, `visible[i]`, moved to `lon`/`lat`, with the line to its neighbours in
 *  its stretch: what a drag redraws, in place of all of `visible`. Empty for an index not in it. */
export function dragPreview(visible: readonly RoutePoint[], starts: readonly number[], i: number, lon: number, lat: number): number[][] {
  if (i < 0 || i >= visible.length) return [];
  const around = (j: number) => {
    const p = visible[j];
    return p ? [[p[0], p[1]]] : [];
  };
  const before = starts.includes(i) ? [] : around(i - 1);
  const after = starts.includes(i + 1) ? [] : around(i + 1);
  return [...before, [lon, lat], ...after];
}

/** The op a Chop press commits for knobs on `visible[lo]` and `visible[hi]`, or null when the
 *  knobs sit on both ends and there's nothing to chop. */
export function chopOp(visible: readonly RoutePoint[], lo: number, hi: number): EditOp | null {
  if (lo <= 0 && hi >= visible.length - 1) return null;
  if (hi - lo < 1) return null; // a track needs two points to stay a track
  return { kind: 'chop', keep: [visible[lo]![2], visible[hi]![2]] };
}

/** The op a Bridge press commits: removes every point strictly between the knobs, so the two
 *  knob points survive and are joined. Null when there's nothing between them. */
export function bridgeOp(visible: readonly RoutePoint[], lo: number, hi: number): EditOp | null {
  if (hi - lo < 2) return null;
  return { kind: 'bridge', remove: [visible[lo + 1]![2], visible[hi - 1]![2]] };
}

/** The op a Break press commits for knobs on `visible[lo]` and `visible[hi]`, whose stretches
 *  start at `starts`: removes every point strictly between them and leaves a gap. Null when it
 *  would change nothing, or leave no stretch of two points. */
export function breakOp(visible: readonly RoutePoint[], starts: readonly number[], lo: number, hi: number): EditOp | null {
  if (hi <= lo || (hi === lo + 1 && starts.includes(hi))) return null;
  const ends: [number, number] = [visible[lo]![2], visible[hi]![2]];
  const after = applyEditStretched(visible, starts, { break: [ends] });
  return hasLine(after) ? { kind: 'break', ends } : null;
}

/** Whether any stretch holds two points or more: whether there's a route to draw. */
export function hasLine({ points, starts }: Stretched): boolean {
  return stretchRuns(starts, 0, points.length - 1).some(([a, b]) => b > a);
}

/**
 * The op an Add point click at `lon`/`lat` commits: a point there, between the two neighbours
 * of the nearest segment in any stretch, at a time between theirs in proportion to its distance
 * from each, rounded to 1e-6° as a move is. Distance to a segment is measured flat, with
 * longitude scaled by the cosine of the latitude. Null when no segment has a millisecond free
 * between its ends.
 */
export function addOp(visible: readonly RoutePoint[], starts: readonly number[], lon: number, lat: number): EditOp | null {
  let best: { i: number; d: number } | null = null;
  for (let i = 0; i + 1 < visible.length; i++) {
    if (starts.includes(i + 1)) continue;
    const a = visible[i]!;
    const b = visible[i + 1]!;
    if (b[2] - a[2] < 2) continue;
    const d = segmentDistance(a, b, lon, lat);
    if (!best || d < best.d) best = { i, d };
  }
  if (!best) return null;
  const a = visible[best.i]!;
  const b = visible[best.i + 1]!;
  const round = (v: number) => Math.round(v * 1e6) / 1e6;
  const at: [number, number] = [round(lon), round(lat)];
  const da = haversineM(a[1], a[0], at[1], at[0]);
  const db = haversineM(at[1], at[0], b[1], b[0]);
  const f = da + db > 0 ? da / (da + db) : 0.5;
  const t = Math.min(b[2] - 1, Math.max(a[2] + 1, Math.round(a[2] + f * (b[2] - a[2]))));
  return { kind: 'add', t, at };
}

/** The flat squared distance from lon/lat to the segment a–b, longitude scaled by cos(lat). */
function segmentDistance(a: RoutePoint, b: RoutePoint, lon: number, lat: number): number {
  const k = Math.cos((lat * Math.PI) / 180);
  const ax = (a[0] - lon) * k;
  const ay = a[1] - lat;
  const bx = (b[0] - lon) * k;
  const by = b[1] - lat;
  const dx = bx - ax;
  const dy = by - ay;
  const len = dx * dx + dy * dy;
  const f = len > 0 ? Math.min(1, Math.max(0, -(ax * dx + ay * dy) / len)) : 0;
  const x = ax + f * dx;
  const y = ay + f * dy;
  return x * x + y * y;
}

/** The point the session splits the track at, or null — at most one split per session. */
export function splitPoint(ops: readonly EditOp[]): number | null {
  const op = ops.find((o) => o.kind === 'split');
  return op?.kind === 'split' ? op.t : null;
}

/** The index the Split button would split `visible` at: the one knob moved off its end, as
 *  long as it leaves two points on each side (the point itself counting on both). Null with
 *  both knobs at the ends, or both moved — a split is one point, not a range. */
export function splitIndex(visible: readonly RoutePoint[], lo: number, hi: number): number | null {
  const last = visible.length - 1;
  const at = lo > 0 && hi >= last ? lo : lo <= 0 && hi < last ? hi : null;
  return at !== null && at >= 1 && at <= last - 1 ? at : null;
}

/** Cumulative walked distance in metres at each point — the slider's readout. Nothing is
 *  walked across a gap, into a stretch starting at `starts`. */
export function cumulativeDistances(points: readonly RoutePoint[], starts: readonly number[] = [0]): number[] {
  const out = new Array<number>(points.length);
  const startSet = new Set(starts);
  let acc = 0;
  for (let i = 0; i < points.length; i++) {
    if (i > 0 && !startSet.has(i)) acc += pointDistanceM(points[i - 1]!, points[i]!);
    out[i] = acc;
  }
  return out;
}

function pointDistanceM(a: RoutePoint, b: RoutePoint): number {
  return haversineM(a[1], a[0], b[1], b[0]);
}
