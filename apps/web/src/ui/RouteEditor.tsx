import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { Map as MapLibreMap } from 'maplibre-gl';
import { ChevronLeft, ChevronRight, Crop, Link, MapPinPlus, MapPinX, Move, Split, Unlink, type LucideIcon } from 'lucide-react';
import { getTrackRoutePoints, type Track, type RouteEdit, type RoutePoint } from '../api.ts';
import { beneathBasemapLabels } from '../map/applyLayers.ts';
import {
  clearRouteDragAfterRedraw,
  clearRouteEdit,
  ensureRouteEditLayer,
  onRouteEditMapClick,
  onRouteEditPointDrag,
  setRouteDragData,
  setRouteEditData,
} from '../map/routeEdit.ts';
import { applyEditStretched, cumulativeDistances, dragPreview, foldEdit, isEmptyEdit, splitPoint, type EditOp } from './editRouteOps.ts';
import {
  isRangeTool,
  isSmooth,
  knobFromTime,
  knobReadout,
  knobToTime,
  nearestKnob,
  placeKnob,
  ROUTE_TOOLS,
  stepKnob,
  tapKnob,
  toolDrawing,
  toolOutcome,
  type Drawing,
  type PointKnob,
  type RouteTool,
  type ToolState,
} from './routeTools.ts';
import { distanceValue, formatClockTime, unitLabel } from './format.ts';
import { useUnitSystem } from './units.ts';
import type { MessageKey } from '../i18n/en.ts';
import { t, tn } from '../i18n/index.ts';

/**
 * The Edit window's Route tab (IMPLEMENTATION.md §4.7.7) — one track's recorded points,
 * edited on the map. MapView owns entering and leaving the session (hiding the other tracks,
 * flying to this one); EditTrackWindow owns saving it, alongside the Route tab's fields,
 * behind the window's shared Save/Cancel. This component owns the session itself.
 *
 * The session is `base` (the edit the track already had) plus a stack of ops (editRouteOps.ts).
 * Everything drawn is a replay of that stack over the original points: Undo pops one op,
 * Cancel throws the stack away, Save folds it into one edit and sends it. A tool is picked
 * first; its knobs, moved on the slider, by ‹ and › or by a tap on the map, are a live preview
 * of what Apply would do (routeTools.ts), and nothing is committed until Apply pushes an op.
 * A route is one or more stretches (ADR-0050), each drawn and measured on its own.
 *
 * Split (§4.7.8) is an op like the others, so Undo takes it back, but it isn't part of the
 * edit: it's reported beside it and Save sends both in one request. Once the session holds a
 * split, the other edits wait — Undo the split to make them — since the server would apply
 * them to both pieces alike.
 *
 * Stays mounted while the Route tab is showing, so switching tabs loses nothing; `active`
 * is false then, which turns off the map's taps and drags (one there would otherwise change a
 * point the user can't see being edited) and Cmd/Ctrl+Z (which belongs to the text fields).
 */
interface RouteEditorProps {
  map: MapLibreMap;
  track: Track;
  /** Whether the Route tab is the one showing. */
  active: boolean;
  /** A save is in flight — the editing controls wait for it. */
  busy: boolean;
  /** Reports the session on every change: null while nothing has been done (Save leaves the
   *  track alone), otherwise the edit Save sends — itself null when the ops undo every edit
   *  the track had, which clears it — and the point to split at, if Split was applied. */
  onChange: (pending: { edit: RouteEdit | null; splitAt: number | null } | null) => void;
}

interface Session {
  points: RoutePoint[];
  /** Where each stretch starts in `points`. */
  starts: number[];
  base: RouteEdit | null;
}

/** A range tool's knobs as point timestamps rather than indices, so an edit that shifts every
 *  later index leaves them on the same points. Null means "at that end". */
interface Knobs {
  lo: number | null;
  hi: number | null;
}

const ENDS: Knobs = { lo: null, hi: null };

const ICONS: Record<RouteTool, LucideIcon> = {
  chop: Crop,
  bridge: Link,
  break: Unlink,
  split: Split,
  add: MapPinPlus,
  move: Move,
  delete: MapPinX,
};

const LABELS: Record<RouteTool, MessageKey> = {
  chop: 'edit_route.chop',
  bridge: 'edit_route.bridge',
  break: 'edit_route.break',
  split: 'edit_route.split',
  add: 'edit_route.add_point',
  move: 'edit_route.move_point',
  delete: 'edit_route.delete_point',
};

export function RouteEditor({ map, track, active, busy, onChange }: RouteEditorProps) {
  const system = useUnitSystem();
  const [session, setSession] = useState<Session | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [ops, setOps] = useState<EditOp[]>([]);
  const [tool, setTool] = useState<RouteTool>('chop');
  const [knobs, setKnobs] = useState<Knobs>(ENDS);
  const [activeKnob, setActiveKnob] = useState<'lo' | 'hi'>('lo');
  /** The point tools' one knob; null puts it in the middle of the track. */
  const [pointKnob, setPointKnob] = useState<PointKnob | null>(null);
  const [place, setPlace] = useState<[number, number] | null>(null);
  /** Move point: the point dragged, by timestamp, and where it was let go. */
  const [moved, setMoved] = useState<{ t: number; to: [number, number] } | null>(null);
  const [dragging, setDragging] = useState<{ t: number; lon: number; lat: number } | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    getTrackRoutePoints(track.id, controller.signal)
      .then((res) => setSession({ points: res.points, starts: res.stretches, base: res.edit }))
      .catch((err: unknown) => {
        if (!controller.signal.aborted) setLoadError(err instanceof Error ? err.message : String(err));
      });
    return () => controller.abort();
  }, [track.id]);

  const edit = useMemo(() => (session ? foldEdit(session.base, ops) : {}), [session, ops]);
  const stretched = useMemo(
    () => (session ? applyEditStretched(session.points, session.starts, edit) : { points: [], starts: [0] }),
    [session, edit],
  );
  const visible = stretched.points;
  const starts = stretched.starts;
  const distances = useMemo(() => cumulativeDistances(visible, starts), [visible, starts]);
  const last = visible.length - 1;

  const splitAt = useMemo(() => splitPoint(ops), [ops]);
  useEffect(() => {
    onChange(ops.length === 0 ? null : { edit: isEmptyEdit(edit) ? null : edit, splitAt });
  }, [ops.length, edit, splitAt, onChange]);

  // Timestamps back to indices into what's visible now: the first point at or after lo, the
  // last at or before hi.
  const lo = knobs.lo === null ? 0 : Math.max(0, visible.findIndex(([, , t]) => t >= knobs.lo!));
  const hiFound = knobs.hi === null ? last : findLastIndex(visible, ([, , t]) => t <= knobs.hi!);
  const hi = Math.max(lo, hiFound < 0 ? last : hiFound);
  const smooth = isSmooth(tool);
  const range = isRangeTool(tool);
  const movedIndex = moved ? visible.findIndex((p) => p[2] === moved.t) : -1;
  const at =
    movedIndex >= 0 ? movedIndex : placeKnob(visible, starts, smooth, pointKnob && visible.length > 0 ? knobFromTime(visible, pointKnob) : null);
  // With a split made, every other edit waits for it to be undone: the knobs too.
  const locked = busy || splitAt !== null;
  const moveTo = movedIndex >= 0 ? moved!.to : null;

  const state: ToolState = { tool, visible, starts, lo, hi, at, place, moveTo, splitAt };
  const outcome = toolOutcome(state);
  const drawing = toolDrawing(state, outcome, activeKnob);

  /** Puts the point tools' knob somewhere new, which drops a tapped place or a dragged point. */
  const moveAt = useCallback(
    (pos: number) => {
      if (visible.length > 0) setPointKnob(knobToTime(visible, pos));
      setPlace(null);
      setMoved(null);
    },
    [visible],
  );
  const setKnob = useCallback(
    (which: 'lo' | 'hi', i: number) => {
      const t = visible[i]?.[2];
      if (t === undefined) return;
      setKnobs((k) => ({ ...k, [which]: t }));
      setActiveKnob(which);
    },
    [visible],
  );

  const pick = (next: RouteTool) => {
    setTool(next);
    setPlace(null);
    setMoved(null);
  };

  const apply = () => {
    if (!('op' in outcome)) return;
    setOps((prev) => [...prev, outcome.op]);
    if (range) {
      setKnobs(ENDS);
      setActiveKnob('lo');
    } else {
      setPointKnob(knobToTime(visible, at));
    }
    setPlace(null);
    setMoved(null);
  };

  const undo = useCallback(() => {
    setOps((prev) => prev.slice(0, -1));
    setKnobs(ENDS);
    setPlace(null);
    setMoved(null);
  }, []);

  const step = (dir: -1 | 1) => {
    if (range) {
      const which = activeKnob;
      const pos = which === 'lo' ? lo : hi;
      setKnob(which, stepKnob(visible, starts, false, pos, dir, which === 'lo' ? 0 : lo, which === 'lo' ? hi : last));
    } else {
      moveAt(stepKnob(visible, starts, smooth, at, dir));
    }
  };

  // Cmd/Ctrl+Z steps back one op, the same as the Undo button — the one shortcut an editor
  // is expected to have. Only while this tab shows: on the Track tab it's the text fields'.
  useEffect(() => {
    if (!active || busy) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if ((event.metaKey || event.ctrlKey) && !event.shiftKey && event.key.toLowerCase() === 'z' && ops.length > 0) {
        event.preventDefault();
        undo();
      }
    };
    document.addEventListener('keydown', onKeyDown);
    return () => document.removeEventListener('keydown', onKeyDown);
  }, [active, busy, ops.length, undo]);

  // Draw, and redraw after a theme swap discards custom layers (styledata) — this overlay is
  // owned here, not by useMapLayers' reattach, since it only exists during a session.
  const drawingKey = JSON.stringify(drawing);
  useEffect(() => {
    const draw = () => {
      ensureRouteEditLayer(map, beneathBasemapLabels(map));
      if (visible.length > 0) setRouteEditData(map, visible, starts, JSON.parse(drawingKey) as Drawing);
    };
    draw();
    map.on('styledata', draw);
    return () => {
      map.off('styledata', draw);
    };
  }, [map, visible, starts, drawingKey]);
  // A point being dragged is drawn where the pointer is, with the line to its neighbours, from
  // the drag's own small source: the whole track is redrawn once, when it's let go. Its index is
  // found once per drag, not on every pointer move.
  const dragT = dragging?.t ?? null;
  const dragIndex = useMemo(() => (dragT === null ? -1 : visible.findIndex((p) => p[2] === dragT)), [visible, dragT]);
  const pendingDragClear = useRef<(() => void) | null>(null);
  const lastDragEnd = useRef(-Infinity);
  useEffect(() => {
    if (!dragging) return;
    pendingDragClear.current?.();
    pendingDragClear.current = null;
    const draw = () => setRouteDragData(map, dragPreview(visible, starts, dragIndex, dragging.lon, dragging.lat), [dragging.lon, dragging.lat]);
    draw();
    // A theme swap mid-drag re-adds the drag's source empty (ensureRouteEditLayer, above).
    map.on('styledata', draw);
    return () => {
      map.off('styledata', draw);
    };
  }, [map, visible, starts, dragIndex, dragging]);
  useEffect(
    () => () => {
      pendingDragClear.current?.();
      clearRouteEdit(map);
    },
    [map],
  );

  // A tap on the map moves a knob to the nearest point, or for Add point to the nearest place
  // on the line, the point then going where the tap was.
  useEffect(() => {
    if (!active || locked || visible.length < 2) return;
    return onRouteEditMapClick(map, (lon, lat) => {
      // The click MapLibre fires after a drag that moved less than its click tolerance.
      if (performance.now() - lastDragEnd.current < 500) return;
      if (range) {
        const i = nearestKnob(visible, starts, false, lon, lat);
        setKnob(tapKnob(lo, hi, i), i);
      } else {
        moveAt(nearestKnob(visible, starts, smooth, lon, lat));
        if (smooth) setPlace([lon, lat]);
      }
    });
  }, [map, active, locked, visible, starts, range, smooth, lo, hi, setKnob, moveAt]);

  // Move point: a point pressed follows the pointer, and where it's let go is where Apply moves
  // it. Its deps stay fixed through a drag, since re-attaching abandons one in progress.
  useEffect(() => {
    if (!active || locked || tool !== 'move') return;
    return onRouteEditPointDrag(map, {
      onMove: (t, lon, lat) => setDragging({ t, lon, lat }),
      onEnd: (t, to) => {
        setDragging(null);
        if (!to) {
          // Abandoned or let go unmoved: nothing is redrawn to wait for.
          setRouteDragData(map, [], null);
          return;
        }
        lastDragEnd.current = performance.now();
        setPlace(null);
        setMoved({ t, to });
        pendingDragClear.current?.();
        pendingDragClear.current = clearRouteDragAfterRedraw(map);
      },
    });
  }, [map, active, locked, tool]);

  const unit = unitLabel(system);

  if (loadError) return <p className="edit-route__error">{loadError}</p>;
  if (!session) return <p className="edit-route__note">{t('edit_route.loading')}</p>;
  if (visible.length < 2) return null;

  const { seg, distance: distanceAt, time: timeAt } = knobReadout(visible, distances, at);
  const readout = range
    ? `${distanceValue(distances[lo]!, system)} – ${distanceValue(distances[hi]!, system)} ${unit} · ${formatClockTime(visible[lo]![2], track.timezone)}–${formatClockTime(visible[hi]![2], track.timezone)} · ${tn('edit_route.points', hi - lo + 1)}`
    : `${distanceValue(distanceAt, system)} ${unit} · ${formatClockTime(timeAt, track.timezone)} · ${
        smooth ? t('edit_route.between_points', { a: seg + 1, b: seg + 2 }) : t('edit_route.point_of', { i: at + 1, n: visible.length })
      }`;
  const reason = 'reason' in outcome ? outcome.reason : null;
  const stepLabel = (dir: -1 | 1) =>
    t(smooth ? (dir < 0 ? 'edit_route.prev_segment' : 'edit_route.next_segment') : dir < 0 ? 'edit_route.prev_point' : 'edit_route.next_point');
  const stepButton = (dir: -1 | 1) => {
    const Icon = dir < 0 ? ChevronLeft : ChevronRight;
    return (
      <button type="button" className="edit-route__step" aria-label={stepLabel(dir)} title={stepLabel(dir)} disabled={locked} onClick={() => step(dir)}>
        <Icon size={16} aria-hidden="true" />
      </button>
    );
  };

  return (
    <>
      <div className="edit-route__tools" role="group" aria-label={t('edit_route.tools')}>
        {ROUTE_TOOLS.map((each) => {
          const Icon = ICONS[each];
          return (
            <button
              key={each}
              type="button"
              className="edit-route__tool"
              aria-pressed={tool === each}
              disabled={busy}
              onClick={() => pick(each)}
              data-testid={`edit-route-tool-${each}`}
            >
              <Icon size={16} aria-hidden="true" />
              {t(LABELS[each])}
            </button>
          );
        })}
      </div>

      <div className="track-filters__section">
        <p className="edit-route__about">{t(`edit_route.about.${tool}`)}</p>
        <span className="track-filters__readout" data-testid="edit-route-readout">
          {readout}
        </span>
        <div className="edit-route__slider">
          {stepButton(-1)}
          <div className="track-filters__track-wrap">
            <div className="track-filters__track" />
            {range && (
              <div className="track-filters__fill" style={{ left: `${(lo / last) * 100}%`, right: `${100 - (hi / last) * 100}%` }} />
            )}
            {/* Point index, not distance: a stationary stretch (the mall, the sofa) is many
                points over almost no distance, and a distance axis would squash exactly the
                part being cut into a single pixel. */}
            {range ? (
              <>
                <input
                  type="range"
                  className={`track-filters__range track-filters__range--min${activeKnob === 'lo' ? ' edit-route__knob--active' : ''}`}
                  aria-label={t('edit_route.range_start')}
                  min={0}
                  max={last}
                  value={lo}
                  disabled={locked}
                  onFocus={() => setActiveKnob('lo')}
                  onChange={(e) => setKnob('lo', Math.min(Number(e.target.value), hi))}
                />
                <input
                  type="range"
                  className={`track-filters__range track-filters__range--max${activeKnob === 'hi' ? ' edit-route__knob--active' : ''}`}
                  aria-label={t('edit_route.range_end')}
                  min={0}
                  max={last}
                  value={hi}
                  disabled={locked}
                  onFocus={() => setActiveKnob('hi')}
                  onChange={(e) => setKnob('hi', Math.max(Number(e.target.value), lo))}
                />
              </>
            ) : (
              <input
                type="range"
                className="track-filters__range edit-route__knob--active"
                aria-label={t('edit_route.knob')}
                min={0}
                max={last}
                step={smooth ? 'any' : 1}
                value={at}
                disabled={locked}
                onChange={(e) => moveAt(Number(e.target.value))}
              />
            )}
          </div>
          {stepButton(1)}
        </div>
        <div className="track-filters__bounds">
          <span>
            {distanceValue(0, system)} {unit}
          </span>
          <span>{tn('edit_route.points', visible.length)}</span>
          <span>
            {distanceValue(distances[last]!, system)} {unit}
          </span>
        </div>
        {tool !== 'add' && <p className="edit-route__note">{t(range ? 'edit_route.tap_range' : 'edit_route.tap_point')}</p>}
      </div>

      <div className="edit-route__row">
        <button
          type="button"
          className="edit-route__btn edit-route__btn--primary"
          disabled={busy || reason !== null}
          aria-describedby={reason ? 'edit-route-reason' : undefined}
          onClick={apply}
          data-testid="edit-route-apply"
        >
          {t('edit_route.apply')}
        </button>
        {reason && (
          <span id="edit-route-reason" className="edit-route__reason" data-testid="edit-route-reason">
            {t(`edit_route.reason.${reason}`)}
          </span>
        )}
      </div>

      <div className="edit-route__row">
        <span className="edit-route__spacer" aria-hidden="true" />
        <button type="button" className="edit-route__btn" disabled={ops.length === 0 || busy} onClick={undo} title={t('edit_route.undo_title')}>
          {t('edit_route.undo')}
        </button>
        {session !== null && !isEmptyEdit(edit) && splitAt === null && (
          <button
            type="button"
            className="edit-route__btn edit-route__btn--quiet"
            disabled={busy}
            onClick={() => {
              setOps((prev) => [...prev, { kind: 'reset' }]);
              setKnobs(ENDS);
              setPlace(null);
              setMoved(null);
            }}
            title={t('edit_route.reset_title')}
          >
            {t('edit_route.reset')}
          </button>
        )}
      </div>
      {splitAt !== null && (
        <p className="edit-route__note" data-testid="edit-route-split-note">
          {t('edit_route.split_note', { time: formatClockTime(splitAt, track.timezone) })}
        </p>
      )}
    </>
  );
}

function findLastIndex<T>(items: readonly T[], pred: (item: T) => boolean): number {
  for (let i = items.length - 1; i >= 0; i--) if (pred(items[i]!)) return i;
  return -1;
}
