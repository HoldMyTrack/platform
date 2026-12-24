import { haversineM } from '../geo.ts';

/**
 * A track being drawn (Draw, `SPEC.md` FR-3.9): its points, the leg between each two and its type,
 * with the undo and redo stacks. Pure values in, values out; DrawMap.tsx and DrawPanel.tsx only
 * render it and send it actions.
 *
 * Leg `i` joins point `i` to point `i + 1`. A leg takes the mode picked when its end point was
 * added, and a Follow paths leg the kind of path picked, so switching either changes the next leg only.
 *
 * A Follow paths leg waits for its path until the server answers (useLegPaths.ts, `withAnswers`).
 * It then holds the path itself, so Undo brings the old one back without asking again.
 */

export type LegMode = 'paths' | 'freehand';

export interface LngLat {
  lng: number;
  lat: number;
}

/** A path's positions, `[lon, lat]` as the server sends them. */
export type Path = readonly (readonly [number, number])[];

/** Why a Follow paths leg has no path, and is drawn and saved straight: none joins its points, they
 *  are too far apart, or the path server is off, busy or out of this hour's asks. */
export type Miss = 'no_path' | 'too_long' | 'unavailable' | 'limited';

/** A Follow paths leg with neither `path` nor `miss` is waiting. A gap is what Break leaves: no
 *  part of the route (ADR-0050). */
export type Leg = PathsLeg | { mode: 'freehand' } | { mode: 'gap' };

/** `kind` is the server's name for what it follows (pathKinds.ts). */
export type PathsLeg = { mode: 'paths'; kind: string; path: Path | null; miss: Miss | null };

const waiting = (kind: string): Leg => ({ mode: 'paths', kind, path: null, miss: null });
const FREEHAND: Leg = { mode: 'freehand' };
const GAP: Leg = { mode: 'gap' };
const newLeg = (mode: LegMode, kind: string): Leg => (mode === 'paths' ? waiting(kind) : FREEHAND);
/** The leg to be looked up again, or as it is when it follows no paths. */
const again = (leg: Leg): Leg => (leg.mode === 'paths' ? waiting(leg.kind) : leg);

export interface Drawing {
  points: readonly LngLat[];
  /** One per leg: `legs.length` is `max(points.length - 1, 0)`. */
  legs: readonly Leg[];
  trackType: string;
}

export interface DrawState {
  drawing: Drawing;
  /** The mode the next added point's leg takes. */
  nextMode: LegMode;
  /** The kind of path it follows then. */
  nextKind: string;
  past: readonly Drawing[];
  future: readonly Drawing[];
}

export type DrawAction =
  | { type: 'add'; point: LngLat }
  /** A point at `pos` on the line, `i + f` being a fraction `f` of the way along leg `i`; both
   *  halves keep the leg's mode, and its path. */
  | { type: 'insert'; pos: number }
  | { type: 'move'; index: number; point: LngLat }
  | { type: 'remove'; index: number }
  | { type: 'reverse' }
  /** Keep the points from `from` to `to`, as Chop does. */
  | { type: 'chop'; from: number; to: number }
  /** Remove the points between `from` and `to` and join them with one leg, straight or along paths, as Bridge does. */
  | { type: 'bridge'; from: number; to: number; join: LegMode }
  /** Remove the points between `from` and `to` and leave a gap, as Break does. */
  | { type: 'break'; from: number; to: number }
  | { type: 'clear' }
  | { type: 'retype'; trackType: string }
  /** A tool's preview applied as it was shown (useDrawTool.ts). */
  | { type: 'apply'; drawing: Drawing }
  /** What the server said about the waiting legs. Not a step: Undo skips it. */
  | { type: 'answers'; answers: Answers }
  /** Ask again for the legs the server couldn't look up. Not a step either. */
  | { type: 'retry' }
  | { type: 'undo' }
  | { type: 'redo' }
  | { type: 'mode'; mode: LegMode }
  | { type: 'kind'; kind: string }
  /** An empty drawing of `trackType` with nothing to undo: Draw closing, or a new drawing after Save. */
  | { type: 'reset'; trackType?: string }
  /** A draft brought back (drafts.ts), with nothing to undo. */
  | { type: 'restore'; drawing: Drawing; nextMode: LegMode; nextKind: string };

export const DEFAULT_TRACK_TYPE = 'walk';
/** The first the server offers. */
const DEFAULT_KIND = 'trails';

export const initialDrawState: DrawState = {
  drawing: { points: [], legs: [], trackType: DEFAULT_TRACK_TYPE },
  nextMode: 'paths',
  nextKind: DEFAULT_KIND,
  past: [],
  future: [],
};

type Change = Exclude<DrawAction, { type: 'mode' | 'kind' | 'undo' | 'redo' | 'reset' | 'restore' | 'answers' | 'retry' }>;

export function drawReducer(state: DrawState, action: DrawAction): DrawState {
  switch (action.type) {
    case 'mode':
      return { ...state, nextMode: action.mode };
    case 'kind':
      return { ...state, nextKind: action.kind };
    case 'reset': {
      const trackType = action.trackType ?? DEFAULT_TRACK_TYPE;
      return trackType === DEFAULT_TRACK_TYPE ? initialDrawState : { ...initialDrawState, drawing: { ...initialDrawState.drawing, trackType } };
    }
    case 'restore':
      return { drawing: retried(action.drawing), nextMode: action.nextMode, nextKind: action.nextKind, past: [], future: [] };
    case 'answers': {
      const answered = (d: Drawing) => withAnswers(d, action.answers);
      const [drawing, past, future] = [answered(state.drawing), mapped(state.past, answered), mapped(state.future, answered)];
      return drawing === state.drawing && past === state.past && future === state.future ? state : { ...state, drawing, past, future };
    }
    case 'retry': {
      const drawing = retried(state.drawing);
      return drawing === state.drawing ? state : { ...state, drawing };
    }
    case 'undo': {
      const previous = state.past[state.past.length - 1];
      if (!previous) return state;
      return { ...state, drawing: previous, past: state.past.slice(0, -1), future: [state.drawing, ...state.future] };
    }
    case 'redo': {
      const [next, ...rest] = state.future;
      if (!next) return state;
      return { ...state, drawing: next, past: [...state.past, state.drawing], future: rest };
    }
    default: {
      const next = changed(state.drawing, action, state);
      if (next === state.drawing) return state;
      return { ...state, drawing: next, past: [...state.past, state.drawing], future: [] };
    }
  }
}

/** `list` with `f` applied, or `list` itself when nothing changed. */
function mapped<T>(list: readonly T[], f: (item: T) => T): readonly T[] {
  const next = list.map(f);
  return next.some((item, i) => item !== list[i]) ? next : list;
}

const samePlace = (a: LngLat | undefined, b: LngLat | undefined) => a !== undefined && b !== undefined && a.lng === b.lng && a.lat === b.lat;

function changed(d: Drawing, action: Change, { nextMode, nextKind }: Pick<DrawState, 'nextMode' | 'nextKind'>): Drawing {
  switch (action.type) {
    case 'add':
      if (samePlace(d.points[d.points.length - 1], action.point)) return d;
      return { ...d, points: [...d.points, action.point], legs: d.points.length === 0 ? [] : [...d.legs, newLeg(nextMode, nextKind)] };
    case 'insert':
      return inserted(d, action.pos);
    case 'move': {
      if (!d.points[action.index]) return d;
      return {
        ...d,
        points: d.points.map((p, i) => (i === action.index ? action.point : p)),
        legs: d.legs.map((leg, i) => (i === action.index || i === action.index - 1 ? again(leg) : leg)),
      };
    }
    case 'remove':
      return removed(d, action.index);
    case 'reverse':
      if (d.points.length < 2) return d;
      return {
        ...d,
        points: [...d.points].reverse(),
        legs: [...d.legs].reverse().map((leg) => (leg.mode === 'paths' && leg.path ? { ...leg, path: [...leg.path].reverse() } : leg)),
      };
    case 'apply':
      return action.drawing;
    case 'chop': {
      const { from, to } = action;
      if (!(from >= 0 && to < d.points.length && to > from) || (from === 0 && to === d.points.length - 1)) return d;
      return { ...d, points: d.points.slice(from, to + 1), legs: d.legs.slice(from, to) };
    }
    case 'bridge':
      return joined(d, action.from, action.to, newLeg(action.join, nextKind));
    case 'break':
      return joined(d, action.from, action.to, GAP);
    case 'clear':
      return d.points.length === 0 ? d : { ...d, points: [], legs: [] };
    case 'retype': {
      const trackType = action.trackType.trim();
      return trackType === '' || trackType === d.trackType ? d : { ...d, trackType };
    }
  }
}

/** Whether two legs join their points the same way. */
export function sameWay(a: Leg, b: { mode: Leg['mode']; kind?: string }): boolean {
  return a.mode === b.mode && (a.mode !== 'paths' || a.kind === b.kind);
}

/** The points between `from` and `to` removed, one leg of `leg` joining them. */
function joined(d: Drawing, from: number, to: number, leg: Leg): Drawing {
  if (!(from >= 0 && to < d.points.length && to > from)) return d;
  if (to === from + 1 && sameWay(d.legs[from]!, leg)) return d;
  return {
    ...d,
    points: [...d.points.slice(0, from + 1), ...d.points.slice(to)],
    legs: [...d.legs.slice(0, from), leg, ...d.legs.slice(to)],
  };
}

/** The ends lose their one leg; a point between two legs joins them into one that keeps the
 *  mode of the leg arriving at it, or a gap if either is one. */
function removed(d: Drawing, index: number): Drawing {
  if (!d.points[index]) return d;
  const points = d.points.filter((_, i) => i !== index);
  if (points.length < 2) return { ...d, points, legs: [] };
  const last = index === d.points.length - 1;
  if (index === 0 || last) return { ...d, points, legs: last ? d.legs.slice(0, -1) : d.legs.slice(1) };
  const arriving = d.legs[index - 1]!;
  const gap = arriving.mode === 'gap' || d.legs[index]!.mode === 'gap';
  const legs = [...d.legs.slice(0, index - 1), gap ? GAP : again(arriving), ...d.legs.slice(index + 1)];
  return { ...d, points, legs };
}

const lngLat = ([lng, lat]: readonly [number, number]): LngLat => ({ lng, lat });
const position = (p: LngLat): readonly [number, number] => [p.lng, p.lat];

/** The great-circle distance between two points, in metres. */
export function legMeters(a: LngLat, b: LngLat): number {
  return haversineM(a.lat, a.lng, b.lat, b.lng);
}

/** Leg `i`'s line from point to point, through its path if it has one. The server draws the same:
 *  a path may start and end some way from the points. Across the antimeridian longitudes run on
 *  past 180, so the line goes the short way (`SPEC.md` FR-4.1). */
export function legLine(d: Drawing, i: number): LngLat[] {
  const leg = d.legs[i]!;
  const line = [d.points[i]!, ...(leg.mode === 'paths' && leg.path ? leg.path.map(lngLat) : []), d.points[i + 1]!];
  let previous = line[0]!.lng;
  return line.map((p) => {
    const lng = previous + shortWay(p.lng - previous);
    previous = lng;
    return lng === p.lng ? p : { lng, lat: p.lat };
  });
}

/** A difference of longitudes, the short way around. */
export function shortWay(degrees: number): number {
  return Math.abs(degrees) <= 180 ? degrees : degrees - 360 * Math.round(degrees / 360);
}

const wrapped = (p: LngLat): LngLat => (Math.abs(p.lng) <= 180 ? p : { lng: shortWay(p.lng), lat: p.lat });

export function lineMeters(line: readonly LngLat[]): number {
  let total = 0;
  for (let i = 1; i < line.length; i++) total += legMeters(line[i - 1]!, line[i]!);
  return total;
}

/** The place a fraction `f` of the way along `line`, and how many of its positions come before it. */
function placeAlong(line: readonly LngLat[], f: number): { at: LngLat; before: number } {
  let left = lineMeters(line) * f;
  for (let i = 1; i < line.length; i++) {
    const [a, b] = [line[i - 1]!, line[i]!];
    const step = legMeters(a, b);
    if (left < step) {
      const g = left / step;
      return { at: { lng: a.lng + (b.lng - a.lng) * g, lat: a.lat + (b.lat - a.lat) * g }, before: i };
    }
    left -= step;
  }
  return { at: line[line.length - 1]!, before: line.length };
}

/** The place at `pos`, `i + f` being a fraction `f` of the way along leg `i`. */
export function pointAt(d: Drawing, pos: number): LngLat {
  const i = Math.min(Math.floor(pos), d.points.length - 1);
  return pos === i || i >= d.legs.length ? d.points[i]! : wrapped(placeAlong(legLine(d, i), pos - i).at);
}

function inserted(d: Drawing, pos: number): Drawing {
  const i = Math.floor(pos);
  const leg = d.legs[i];
  if (!leg || leg.mode === 'gap' || pos === i) return d;
  const line = legLine(d, i);
  const { at: place, before } = placeAlong(line, pos - i);
  const at = wrapped(place);
  // Half of a leg with no path may have one: two points too far apart are what a point between is for.
  let halves: [Leg, Leg] = [again(leg), again(leg)];
  if (leg.mode === 'paths' && leg.path) {
    const [first, second] = [line.slice(0, before), line.slice(before)];
    halves = [{ ...leg, path: [...first, at].map(wrapped).map(position) }, { ...leg, path: [at, ...second].map(wrapped).map(position) }];
  }
  return {
    ...d,
    points: [...d.points.slice(0, i + 1), at, ...d.points.slice(i + 1)],
    legs: [...d.legs.slice(0, i), ...halves, ...d.legs.slice(i + 1)],
  };
}

/** One leg's way, as the server is asked for it. */
export interface PathAsk {
  from: LngLat;
  to: LngLat;
  kind: string;
}

export type PathAnswer = { path: Path } | { miss: Miss };

/** The server's answers, by `askKey`. */
export type Answers = ReadonlyMap<string, PathAnswer>;

export function askKey({ from, to, kind }: PathAsk): string {
  return `${from.lng},${from.lat}|${to.lng},${to.lat}|${kind}`;
}

const waits = (leg: Leg | undefined): leg is PathsLeg => leg?.mode === 'paths' && !leg.path && !leg.miss;

/** What to ask for the waiting legs, in the drawing's order. */
export function pathAsks(d: Drawing): PathAsk[] {
  return d.legs.flatMap((leg, i) => (waits(leg) ? [{ from: d.points[i]!, to: d.points[i + 1]!, kind: leg.kind }] : []));
}

/**
 * The waiting legs with what `answers` has for them. A point placed for a path goes onto it, or
 * every point beside a path would be a spur out and back: an end of a found path moves its point
 * unless the point's other leg is a line already drawn. The next leg is then asked for from there.
 */
export function withAnswers(d: Drawing, answers: Answers): Drawing {
  if (!d.legs.some(waits)) return d;
  const points = [...d.points];
  const legs = [...d.legs];
  legs.forEach((leg, i) => {
    if (!waits(leg)) return;
    const answer = answers.get(askKey({ from: points[i]!, to: points[i + 1]!, kind: leg.kind }));
    if (!answer) return;
    if ('miss' in answer) {
      legs[i] = { ...leg, miss: answer.miss };
      return;
    }
    legs[i] = { ...leg, path: answer.path };
    if (i === 0 || legs[i - 1]!.mode === 'gap') points[i] = lngLat(answer.path[0]!);
    if (i === legs.length - 1 || legs[i + 1]!.mode === 'gap' || waits(legs[i + 1])) points[i + 1] = lngLat(answer.path[answer.path.length - 1]!);
  });
  return legs.some((leg, i) => leg !== d.legs[i]) ? { ...d, points, legs } : d;
}

/** Whether asking again may find a path. */
export function transient(miss: Miss): boolean {
  return miss === 'unavailable' || miss === 'limited';
}

function retried(d: Drawing): Drawing {
  const legs = mapped(d.legs, (leg) => (leg.mode === 'paths' && leg.miss && transient(leg.miss) ? again(leg) : leg));
  return legs === d.legs ? d : { ...d, legs };
}

/** The drawing's length in metres; a gap adds nothing. */
export function drawingMeters(d: Drawing): number {
  let total = 0;
  d.legs.forEach((leg, i) => {
    if (leg.mode !== 'gap') total += lineMeters(legLine(d, i));
  });
  return total;
}

/** How far along the drawing `pos` is, in metres, as `pointAt` reads it. */
export function metersTo(d: Drawing, pos: number): number {
  let total = 0;
  d.legs.forEach((leg, i) => {
    if (leg.mode !== 'gap' && pos > i) total += lineMeters(legLine(d, i)) * Math.min(pos - i, 1);
  });
  return total;
}

/** How many of its legs are straight lines: drawn so, or for want of a path. */
export function straightLegs(d: Drawing): number {
  return d.legs.filter((leg) => leg.mode === 'freehand' || (leg.mode === 'paths' && leg.miss)).length;
}

/** Why legs of it have no path where asking again may find one, each reason once. */
export function triable(d: Drawing): Miss[] {
  return [...new Set(d.legs.flatMap((leg) => (leg.mode === 'paths' && leg.miss && transient(leg.miss) ? [leg.miss] : [])))];
}

/** How far off a road each point may be, in metres, by its place. */
export type Snaps = ReadonlyMap<string, number>;

const placeKey = (p: LngLat) => `${p.lng},${p.lat}`;

/** `known` for the points still there, and `meters`, the map's as it is, for the new ones: what a
 *  click meant goes by the zoom it was made at, and its leg may be asked for after another. */
export function withSnaps(known: Snaps, points: readonly LngLat[], meters: number): Snaps {
  return new Map(points.map((p) => [placeKey(p), known.get(placeKey(p)) || meters]));
}

/** The snap to ask for a leg with: its looser end's. */
export function snapOf(ask: PathAsk, snaps: Snaps): number {
  return Math.max(snaps.get(placeKey(ask.from)) ?? 0, snaps.get(placeKey(ask.to)) ?? 0);
}

/** Whether some leg is a line, not a gap: a track needs one part with two points. */
export function hasLine(d: Drawing): boolean {
  return d.legs.some((leg) => leg.mode !== 'gap');
}
