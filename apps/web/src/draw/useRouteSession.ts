import { useEffect, useMemo, useReducer, useRef, useState, type RefObject } from 'react';
import { getTrackRoutePoints, type RouteEdit, type RoutePoint, type Track } from '../api.ts';
import type { MessageKey } from '../i18n/en.ts';
import { applyEditStretched, cumulativeDistances, foldEdit, isEmptyEdit, splitPoint } from '../ui/editRouteOps.ts';
import { isRangeTool, knobFromTime, knobToTime, isSmooth, nearestKnob, placeKnob, stepKnob, stepMoment, tapKnob, type PointKnob } from '../ui/routeTools.ts';
import { popUp } from '../ui/popUp.ts';
import { t } from '../i18n/index.ts';
import { transient, type LegMode, type PathAsk } from './drawing.ts';
import {
  hasRoute,
  isPointTool,
  NO_STEPS,
  pathEnds,
  plainPreview,
  pointOutcome,
  sectionOutcome,
  stepsReducer,
  takenTimes,
  type EditedRoute,
  type EditTool,
  type Preview,
  type TouchedPoint,
} from './editing.ts';
import { useFinding, type Finding } from './finding.ts';
import { PATH_KINDS } from './pathKinds.ts';
import { useBridgePath } from './useBridgePath.ts';

/** What Save sends for the route: the whole edit, null when the steps undo every one the track had,
 *  and the moment to split at, if any. */
export interface RouteChange {
  edit: RouteEdit | null;
  splitAt: number | null;
}

export interface RouteSession {
  track: Track;
  route: EditedRoute;
  /** Metres walked up to each of the route's points. */
  distances: number[];
  /** Null while nothing has been done, which leaves the route alone. */
  change: RouteChange | null;
  splitAt: number | null;
  /** The route has an edit Reset would take off. */
  resettable: boolean;
  canUndo: boolean;
  canRedo: boolean;
  undo: () => void;
  redo: () => void;
  reset: () => void;

  /** Null with none in hand, when the map does nothing to the route. */
  tool: EditTool | null;

  /** The section's ends, and the place on the line of the one knob Split and a point's tools have:
   *  for Move point, the point picked to be dragged. */
  lo: number;
  hi: number;
  at: number;
  activeKnob: 'lo' | 'hi';
  setKnob: (which: 'lo' | 'hi', index: number) => void;
  setActiveKnob: (which: 'lo' | 'hi') => void;
  setAt: (pos: number) => void;
  stepBy: (dir: -1 | 1) => void;
  /** A click on the map, which brings a knob there. */
  tap: (lon: number, lat: number) => void;

  join: LegMode;
  setJoin: (join: LegMode) => void;
  kind: string;
  setKind: (kind: string) => void;
  /** Asks again for a path that couldn't be looked up; null when that wouldn't help. */
  retryPath: (() => void) | null;
  /** The path being looked up between Bridge's knobs, and what to show of the wait. */
  waiting: PathAsk | null;
  finding: Finding | null;
  /** How far off a road a knob may be, which EditRouteMap sets from the map's zoom. */
  snapMeters: RefObject<() => number>;

  preview: Preview;
  /** Why Apply can't run; null when it can, and for Move point, which has none. */
  reason: MessageKey | null;
  apply: () => void;

  touched: TouchedPoint | null;
  touch: (at: TouchedPoint | null) => void;
  /** Does what a point's tool does there, or pops up why it can't. */
  act: (at: TouchedPoint) => boolean;
}

/** A section's ends by their points' moments, so an edit that shifts every later index leaves them
 *  on the same points. Null is that end of the route. */
interface Knobs {
  lo: number | null;
  hi: number | null;
}

const ENDS: Knobs = { lo: null, hi: null };

interface Loaded {
  points: RoutePoint[];
  starts: number[];
  base: RouteEdit | null;
}

const NOTHING: Loaded = { points: [], starts: [0], base: null };

/** The track's points, asked for at each new `attempt`, 0 being not yet: opening them counts toward
 *  the account's hour. */
export function useRoutePoints(track: Track | null, attempt: number): { loaded: Loaded | null; error: string | null } {
  const [loaded, setLoaded] = useState<Loaded | null>(null);
  const [error, setError] = useState<string | null>(null);
  const id = attempt > 0 && track ? track.id : null;
  useEffect(() => {
    if (id === null) return;
    setError(null);
    const controller = new AbortController();
    getTrackRoutePoints(id, controller.signal)
      .then((res) => setLoaded({ points: res.points, starts: res.stretches, base: res.edit }))
      .catch((err: unknown) => {
        if (!controller.signal.aborted) setError(err instanceof Error ? err.message : String(err));
      });
    return () => controller.abort();
  }, [id, attempt]);
  return { loaded, error };
}

/**
 * Editing one saved track's route (`SPEC.md` FR-5.7, IMPLEMENTATION.md §4.7.7): the edit it had,
 * the steps since (editing.ts) and what `tool`, the one in hand, would do. What is drawn is always a replay of the steps
 * over the recorded points. A split is a step too, reported beside the edit; until it is undone the
 * other tools wait, since the server applies the edit to both parts alike. Null until the points
 * are there.
 */
export function useRouteSession(track: Track | null, loaded: Loaded | null, tool: EditTool | null): RouteSession | null {
  const { points, starts, base } = loaded ?? NOTHING;
  const [steps, dispatch] = useReducer(stepsReducer, NO_STEPS);
  const [knobs, setKnobs] = useState<Knobs>(ENDS);
  const [activeKnob, setActiveKnob] = useState<'lo' | 'hi'>('lo');
  const [oneKnob, setOneKnob] = useState<PointKnob | null>(null);
  const [touched, touch] = useState<TouchedPoint | null>(null);
  useEffect(() => touch(null), [tool]);
  const [join, setJoin] = useState<LegMode>('freehand');
  const [kind, setKind] = useState(PATH_KINDS[0]?.id ?? 'trails');
  const snapMeters = useRef(() => 0);

  const ops = useMemo(() => steps.done.flat(), [steps.done]);
  const edit = useMemo(() => foldEdit(base, ops), [base, ops]);
  const route = useMemo<EditedRoute>(() => {
    const after = applyEditStretched(points, starts, edit);
    return { recorded: points, visible: after.points, starts: after.starts, taken: takenTimes(points, edit), edit };
  }, [points, starts, edit]);
  const { visible } = route;
  const distances = useMemo(() => cumulativeDistances(visible, route.starts), [visible, route.starts]);
  const splitAt = useMemo(() => splitPoint(ops), [ops]);
  const change = useMemo(() => (ops.length === 0 ? null : { edit: isEmptyEdit(edit) ? null : edit, splitAt }), [ops, edit, splitAt]);

  const last = visible.length - 1;
  const lo = knobs.lo === null ? 0 : Math.max(0, visible.findIndex((p) => p[2] >= knobs.lo!));
  const pastHi = knobs.hi === null ? -1 : visible.findIndex((p) => p[2] > knobs.hi!);
  const hi = Math.max(lo, pastHi < 0 ? last : pastHi - 1);
  const pos = oneKnob && last >= 0 ? knobFromTime(visible, oneKnob) : null;
  const at = isPointTool(tool) ? placeKnob(visible, route.starts, isSmooth(tool), pos) : (pos ?? last / 2);

  const [from, to] = pathEnds(visible, lo, hi).map((i) => visible[i]);
  const ask: PathAsk | null =
    tool === 'bridge' && join === 'paths' && splitAt === null && from && to && hi > lo && !route.starts.some((s) => s > lo && s <= hi)
      ? { from: placeOf(from), to: placeOf(to), kind }
      : null;
  const { path, asked, retry } = useBridgePath(ask, () => snapMeters.current());
  const waiting = path === null ? ask : null;
  // From when the server is asked: the knobs' rest before that is no wait.
  const lookup = waiting && asked;
  const finding = useFinding(1, lookup, lookup);

  const outcome = useMemo(
    () => (tool === null || isPointTool(tool) || !hasRoute(route) ? null : sectionOutcome(route, { tool, lo, hi, at, active: activeKnob, splitAt, join, path })),
    [route, tool, lo, hi, at, activeKnob, splitAt, join, path],
  );
  // What Apply does at a point tool's knob.
  const atKnob = useMemo(() => (isPointTool(tool) && splitAt === null && hasRoute(route) ? pointOutcome(tool, route, { at }) : null), [route, tool, at, splitAt]);
  const toApply = outcome ?? atKnob;
  const preview = useMemo(() => outcome?.preview ?? plainPreview(route, splitAt), [outcome, route, splitAt]);

  const settle = () => {
    setKnobs(ENDS);
    setActiveKnob('lo');
    touch(null);
  };

  const setKnob = (which: 'lo' | 'hi', index: number) => {
    const moment = visible[index]?.[2];
    if (moment === undefined) return;
    setKnobs((k) => ({ ...k, [which]: moment }));
    setActiveKnob(which);
  };
  const setAt = (pos: number) => setOneKnob(knobToTime(visible, pos));

  if (!track || !loaded) return null;
  return {
    track,
    route,
    distances,
    change,
    splitAt,
    resettable: !isEmptyEdit(edit) && splitAt === null,
    canUndo: steps.done.length > 0,
    canRedo: steps.undone.length > 0,
    undo: () => {
      dispatch({ type: 'undo' });
      settle();
    },
    redo: () => {
      dispatch({ type: 'redo' });
      settle();
    },
    reset: () => {
      dispatch({ type: 'step', ops: [{ kind: 'reset' }] });
      settle();
    },
    tool,
    lo,
    hi,
    at,
    activeKnob,
    setKnob,
    setActiveKnob,
    setAt,
    stepBy: (dir) => {
      if (isPointTool(tool)) setAt(stepKnob(visible, route.starts, isSmooth(tool), at, dir));
      else if (tool === 'split') setAt(Math.min(last, Math.max(0, dir > 0 ? Math.floor(at) + 1 : Math.ceil(at) - 1)));
      else if (activeKnob === 'lo') setKnob('lo', stepMoment(visible, lo, dir, 0, hi));
      else setKnob('hi', stepMoment(visible, hi, dir, lo, last));
    },
    tap: (lon, lat) => {
      if (tool === 'split' || isPointTool(tool)) setAt(nearestKnob(visible, route.starts, tool === 'split' || isSmooth(tool), lon, lat));
      else if (isRangeTool(tool)) {
        const i = nearestKnob(visible, route.starts, false, lon, lat);
        setKnob(tapKnob(lo, hi, i), i);
      }
    },
    join,
    setJoin,
    kind,
    setKind,
    retryPath: path && 'miss' in path && transient(path.miss) ? retry : null,
    waiting,
    finding,
    snapMeters,
    preview,
    reason: toApply && 'reason' in toApply ? toApply.reason : null,
    apply: () => {
      if (!toApply || !('ops' in toApply)) return;
      dispatch({ type: 'step', ops: toApply.ops });
      settle();
    },
    touched,
    touch,
    act: (place) => {
      if (!isPointTool(tool) || splitAt !== null) return false;
      const done = pointOutcome(tool, route, place);
      if (done && 'reason' in done) popUp(t(done.reason));
      if (!done || !('ops' in done)) return false;
      dispatch({ type: 'step', ops: done.ops });
      settle();
      return true;
    },
  };
}

const placeOf = (p: RoutePoint) => ({ lng: Math.abs(p[0]) <= 180 ? p[0] : p[0] - 360 * Math.round(p[0] / 360), lat: p[1] });
