import type { RouteEdit, RoutePoint } from '../api.ts';
import type { MessageKey } from '../i18n/en.ts';
import { applyEditStretched, editEntries, foldEdit, MAX_EDIT_ENTRIES, moveOp, type EditOp } from '../ui/editRouteOps.ts';
import { along, toolDrawing, toolOutcome, type Drawing as ToolDrawing, type RouteTool, type ToolState } from '../ui/routeTools.ts';
import { legMeters, shortWay, type LegMode, type LngLat, type Miss, type Path, type PathAnswer } from './drawing.ts';

/**
 * Editing a saved track's route with the drawing tool (`SPEC.md` FR-5.7): the steps with Undo and
 * Redo, and what each tool would do. Pure values in, values out; useRouteSession.ts holds them.
 *
 * A step is one or more of editRouteOps.ts's ops, taken back together. The tools for a section and
 * Split take knobs and wait for Apply; a point's act at once, as in Draw. Add point and Delete
 * point have a knob and Apply as well: recorded points can be too close together to click between
 * or tell apart on the map.
 */
export type SectionTool = 'chop' | 'bridge' | 'break' | 'split';
export type PointTool = 'add' | 'move' | 'delete';

export const SECTION_TOOLS: readonly SectionTool[] = ['chop', 'bridge', 'break', 'split'];
export const EDIT_POINT_TOOLS: readonly PointTool[] = ['add', 'move', 'delete'];

export function isPointTool(tool: RouteTool): tool is PointTool {
  return tool === 'add' || tool === 'move' || tool === 'delete';
}

/** The point tools with a knob; a point is moved by dragging it on the map. */
export function hasPointKnob(tool: RouteTool): tool is 'add' | 'delete' {
  return tool === 'add' || tool === 'delete';
}

export type Step = readonly EditOp[];

export interface Steps {
  done: readonly Step[];
  undone: readonly Step[];
}

export type StepsAction = { type: 'step'; ops: Step } | { type: 'undo' } | { type: 'redo' };

export const NO_STEPS: Steps = { done: [], undone: [] };

export function stepsReducer(state: Steps, action: StepsAction): Steps {
  switch (action.type) {
    case 'step':
      return { done: [...state.done, action.ops], undone: [] };
    case 'undo': {
      const last = state.done[state.done.length - 1];
      return last ? { done: state.done.slice(0, -1), undone: [last, ...state.undone] } : state;
    }
    case 'redo': {
      const [next, ...rest] = state.undone;
      return next ? { done: [...state.done, next], undone: rest } : state;
    }
  }
}

/** Every moment a new point can't take: a recorded one's, removed or not, and any the edit names. */
export function takenTimes(points: readonly RoutePoint[], edit: RouteEdit): Set<number> {
  const taken = new Set(points.map((p) => p[2]));
  for (const t of edit.drop ?? []) taken.add(t);
  for (const t of [...Object.keys(edit.move ?? {}), ...Object.keys(edit.add ?? {})]) taken.add(Number(t));
  return taken;
}

const round = (degrees: number) => Math.round(degrees * 1e6) / 1e6;
const lngLat = (p: RoutePoint): LngLat => ({ lng: p[0], lat: p[1] });

/**
 * Points along `line` from `a` to `b`, each timed between the two by its share of the way, on a
 * millisecond nothing in `taken` has. Null when the two haven't that many free between them.
 */
export function threadBetween(a: RoutePoint, b: RoutePoint, line: Path, taken: ReadonlySet<number>): RoutePoint[] | null {
  // Longitudes on the track's own side of the antimeridian, which may run past 180.
  const places = line.map(([lon, lat]): LngLat => ({ lng: round(a[0] + shortWay(lon - a[0])), lat: round(lat) }));
  const stops = [lngLat(a), ...places, lngLat(b)];
  const upTo = [0];
  for (let i = 1; i < stops.length; i++) upTo.push(upTo[i - 1]! + legMeters(stops[i - 1]!, stops[i]!));
  const total = upTo[upTo.length - 1]!;

  const times: number[] = [];
  let after = a[2];
  places.forEach((_, i) => {
    const share = total > 0 ? upTo[i + 1]! / total : (i + 1) / (places.length + 1);
    let t = Math.max(after + 1, Math.round(a[2] + share * (b[2] - a[2])));
    while (taken.has(t)) t++;
    times.push(t);
    after = t;
  });
  let before = b[2];
  for (let i = times.length - 1; i >= 0; i--) {
    if (times[i]! >= before) {
      let t = before - 1;
      while (taken.has(t)) t--;
      times[i] = t;
    }
    before = times[i]!;
  }
  if (before <= a[2]) return null;
  return places.map((p, i) => [p.lng, p.lat, times[i]!]);
}

function threadOp(a: RoutePoint, points: RoutePoint[], b: RoutePoint, recorded: readonly RoutePoint[]): EditOp {
  const [from, to] = [a[2], b[2]];
  return { kind: 'thread', between: [from, to], points, recorded: recorded.flatMap((p) => (p[2] > from && p[2] < to ? [p[2]] : [])) };
}

/** How far a path's point may be from the line without it and be left out, in meters: every point
 *  kept counts toward the edit's size, and this is finer than GPS. */
const PATH_DETAIL_M = 2;

/** `line` without the points that don't bend it by more than `tolerance` meters (Douglas–Peucker);
 *  its ends stay. */
export function thinned(line: Path, tolerance: number): Path {
  const first = line[0];
  if (!first || line.length < 3) return line;
  const perDegree = (Math.PI / 180) * 6_371_000;
  const k = Math.cos((first[1] * Math.PI) / 180);
  const flat = line.map(([lon, lat]) => [shortWay(lon - first[0]) * k * perDegree, (lat - first[1]) * perDegree] as const);
  const keep = new Set([0, line.length - 1]);
  const spans: [number, number][] = [[0, line.length - 1]];
  for (let span = spans.pop(); span; span = spans.pop()) {
    const [a, b] = span;
    const [ax, ay] = flat[a]!;
    const [dx, dy] = [flat[b]![0] - ax, flat[b]![1] - ay];
    const len = dx * dx + dy * dy;
    let far = { i: -1, d: tolerance };
    for (let i = a + 1; i < b; i++) {
      const [x, y] = [flat[i]![0] - ax, flat[i]![1] - ay];
      const f = len > 0 ? Math.min(1, Math.max(0, (x * dx + y * dy) / len)) : 0;
      const d = Math.hypot(x - f * dx, y - f * dy);
      if (d > far.d) far = { i, d };
    }
    if (far.i < 0) continue;
    keep.add(far.i);
    spans.push([a, far.i], [far.i, b]);
  }
  return line.filter((_, i) => keep.has(i));
}

/** What the tools work on: the track as recorded, and as the steps so far leave it. */
export interface EditedRoute {
  recorded: readonly RoutePoint[];
  visible: RoutePoint[];
  starts: number[];
  taken: ReadonlySet<number>;
  /** The edit that leaves it so. */
  edit: RouteEdit;
}

/** Whether there is a line left to edit: a section kept earlier may since have come inside a
 *  Private location, which leaves the edit nothing to show. */
export function hasRoute({ visible }: EditedRoute): boolean {
  return visible.length > 1;
}

/** Whether `ops` would grow the edit past what the server takes. */
function tooLarge({ edit }: EditedRoute, ops: Step): boolean {
  const entries = editEntries(foldEdit(edit, ops));
  return entries > MAX_EDIT_ENTRIES && entries > editEntries(edit);
}

/** The new point at `pos` on the line, `i + f` being a fraction `f` of the way from point `i`. */
function onLine({ recorded, visible, starts, taken }: EditedRoute, pos: number): { op: EditOp; t: number } | { reason: MessageKey } {
  const i = Math.floor(pos);
  const [a, b] = [visible[i], visible[i + 1]];
  if (!a || !b || starts.includes(i + 1)) return { reason: 'edit_route.reason.gap' };
  const added = threadBetween(a, b, [along(a, b, pos - i)], taken);
  return added ? { op: threadOp(a, added, b, recorded), t: added[0]![2] } : { reason: 'edit_route.reason.no_room' };
}

/** A split this near a point is made at it, or a part could begin with next to nothing. */
const AT_POINT_M = 1;

function nearPoint(visible: readonly RoutePoint[], pos: number): number {
  const i = Math.floor(pos);
  const [a, b] = [visible[i], visible[i + 1]];
  if (!a || !b) return pos;
  const meters = legMeters(lngLat(a), lngLat(b));
  if ((pos - i) * meters < AT_POINT_M) return i;
  return (i + 1 - pos) * meters < AT_POINT_M ? i + 1 : pos;
}

/** Why a section can't be joined along paths. */
const MISS: Record<Miss, MessageKey> = {
  no_path: 'edit_route.path.no_path',
  too_long: 'edit_route.path.too_long',
  unavailable: 'edit_route.path.unavailable',
  limited: 'edit_route.path.limited',
};

/** What the map draws: a route and what a tool would do to it. */
export interface Preview {
  points: readonly RoutePoint[];
  starts: readonly number[];
  drawing: ToolDrawing;
}

export interface SectionState {
  tool: SectionTool;
  lo: number;
  hi: number;
  /** Split's knob, anywhere along the line. */
  at: number;
  active: 'lo' | 'hi';
  splitAt: number | null;
  join: LegMode;
  /** Bridge's path between its knobs; null while it is looked up. */
  path: PathAnswer | null;
}

/** What Apply would do, or why it can't, and the map's preview of it. */
export type SectionOutcome = { preview: Preview } & ({ ops: Step } | { reason: MessageKey });

export function sectionOutcome(route: EditedRoute, s: SectionState): SectionOutcome {
  const outcome = sectionWork(route, s);
  return 'ops' in outcome && tooLarge(route, outcome.ops) ? { preview: outcome.preview, reason: 'edit_route.reason.too_large' } : outcome;
}

function sectionWork(route: EditedRoute, s: SectionState): SectionOutcome {
  const { visible, starts } = route;
  const base: ToolState = { tool: s.tool, visible, starts, lo: s.lo, hi: s.hi, at: s.at, place: null, moveTo: null, splitAt: s.splitAt };
  if (s.splitAt === null && s.tool === 'split') return splitOutcome(route, base, nearPoint(visible, s.at));
  const outcome = toolOutcome(base);
  const preview: Preview = { points: visible, starts, drawing: toolDrawing(base, outcome, s.active) };
  if (s.splitAt === null && s.tool === 'bridge' && s.join === 'paths') return pathOutcome(route, s, preview);
  return 'op' in outcome ? { preview, ops: [outcome.op] } : { preview, reason: `edit_route.reason.${outcome.reason}` };
}

function splitOutcome(route: EditedRoute, base: ToolState, at: number): SectionOutcome {
  const { visible, starts } = route;
  const made = Number.isInteger(at) ? null : onLine(route, at);
  if (made && 'op' in made) {
    // Drawn on the route with the new point in it.
    const next = applyEditStretched(visible, starts, { add: { [made.t]: placeOf(made.op) } });
    const i = next.points.findIndex((p) => p[2] === made.t);
    const drawing = toolDrawing({ ...base, visible: next.points, starts: next.starts, at: i }, { op: { kind: 'split', t: made.t } }, 'lo');
    return { preview: { ...next, drawing }, ops: [made.op, { kind: 'split', t: made.t }] };
  }
  const state = { ...base, at: Math.round(at) };
  const outcome = made ? { reason: 'gap' as const } : toolOutcome(state);
  const preview = { points: visible, starts, drawing: toolDrawing(state, outcome, 'lo') };
  if (made) return { preview, reason: made.reason };
  return 'op' in outcome ? { preview, ops: [outcome.op] } : { preview, reason: `edit_route.reason.${outcome.reason}` };
}

function placeOf(op: EditOp): [number, number] {
  const p = op.kind === 'thread' ? op.points[0]! : [0, 0];
  return [p[0]!, p[1]!];
}

/** The points a path between these knobs runs from and to: past any others recorded at a knob's own
 *  moment, which an edit can't tell from it, so they stay in the route with it. */
export function pathEnds(visible: readonly RoutePoint[], lo: number, hi: number): [number, number] {
  let [from, to] = [lo, hi];
  while (from + 1 < to && visible[from + 1]![2] === visible[lo]![2]) from++;
  while (to - 1 > from && visible[to - 1]![2] === visible[hi]![2]) to--;
  return [from, to];
}

function pathOutcome({ recorded, visible, starts, taken }: EditedRoute, { lo: loKnob, hi: hiKnob, path }: SectionState, preview: Preview): SectionOutcome {
  const [lo, hi] = pathEnds(visible, loKnob, hiKnob);
  if (hi <= lo) return { preview, reason: 'edit_route.reason.knobs_together' };
  if (starts.some((s) => s > lo && s <= hi)) return { preview, reason: 'edit_route.path.gap' };
  const [a, b] = [visible[lo]!, visible[hi]!];
  const drawing: ToolDrawing = { ...preview.drawing, removed: hi - lo >= 2 ? [[lo + 1, hi - 1]] : [], dimmed: hi - lo === 1 ? [lo] : [], added: [] };
  const waiting = { ...preview, drawing };
  if (!path) return { preview: waiting, reason: 'draw.finding_paths' };
  if ('miss' in path) return { preview: waiting, reason: MISS[path.miss] };
  const added = threadBetween(a, b, thinned(path.path, PATH_DETAIL_M), taken);
  if (!added) return { preview: waiting, reason: 'edit_route.path.no_room' };
  const line = [a, ...added, b].map(([lon, lat]) => [lon, lat]);
  return { preview: { ...preview, drawing: { ...drawing, added: [line] } }, ops: [threadOp(a, added, b, recorded)] };
}

/** The route with a point's tool in hand, which shows no knobs; a split made is drawn all the same. */
export function plainPreview({ visible, starts }: EditedRoute, splitAt: number | null): Preview {
  const second = splitAt === null ? -1 : visible.findIndex((p) => p[2] === splitAt);
  return {
    points: visible,
    starts,
    drawing: { removed: [], dimmed: [], second: second < 0 ? null : second, added: [], knobs: second < 0 ? [] : [{ i: second, active: false }], ghost: null, cross: null },
  };
}

/** What a point's tool has under the pointer: a place on the line for Add point, else a point's
 *  index, with where Move point has dragged it. */
export interface TouchedPoint {
  at: number;
  to?: [number, number];
}

/** What a click, letting go, or Apply at the knob does. */
export function pointOutcome(tool: PointTool, route: EditedRoute, touched: TouchedPoint): { ops: Step } | { reason: MessageKey } | null {
  const outcome = pointWork(tool, route, touched);
  return outcome && 'ops' in outcome && tooLarge(route, outcome.ops) ? { reason: 'edit_route.reason.too_large' } : outcome;
}

function pointWork(tool: PointTool, route: EditedRoute, touched: TouchedPoint): { ops: Step } | { reason: MessageKey } | null {
  const { visible, starts } = route;
  if (tool === 'add') {
    const made = onLine(route, touched.at);
    return 'op' in made ? { ops: [made.op] } : made;
  }
  const point = visible[touched.at];
  if (!point) return null;
  if (tool === 'move') return touched.to ? { ops: [moveOp(point[2], ...touched.to)] } : null;
  const outcome = toolOutcome({ tool, visible, starts, lo: 0, hi: 0, at: touched.at, place: null, moveTo: null, splitAt: null });
  return 'op' in outcome ? { ops: [outcome.op] } : { reason: `edit_route.reason.${outcome.reason}` };
}

/** Lines and marks over the route while a point is under the pointer: what goes, what comes. */
export interface TouchDrawing {
  removed: number[][][];
  added: number[][][];
  point: [number, number] | null;
  cross: [number, number] | null;
}

export function touchDrawing(tool: PointTool, { visible, starts }: EditedRoute, { at, to }: TouchedPoint): TouchDrawing | null {
  const lonLat = (i: number): [number, number] => [visible[i]![0], visible[i]![1]];
  if (tool === 'add') {
    const i = Math.floor(at);
    if (!visible[i] || !visible[i + 1]) return null;
    return { removed: [], added: [], point: along(visible[i]!, visible[i + 1]!, at - i), cross: null };
  }
  if (!visible[at]) return null;
  const before = at > 0 && !starts.includes(at) ? [lonLat(at - 1)] : [];
  const after = at + 1 < visible.length && !starts.includes(at + 1) ? [lonLat(at + 1)] : [];
  const line = (c: number[][]) => (c.length > 1 ? [c] : []);
  const removed = line([...before, lonLat(at), ...after]);
  if (tool === 'delete') return { removed, added: line([...before, ...after]), point: null, cross: lonLat(at) };
  return to ? { removed, added: line([...before, to, ...after]), point: to, cross: null } : null;
}
