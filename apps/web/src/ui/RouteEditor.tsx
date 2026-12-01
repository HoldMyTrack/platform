import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { Map as MapLibreMap } from 'maplibre-gl';
import { getTrackRoutePoints, type Track, type RouteEdit, type RoutePoint } from '../api.ts';
import { beneathBasemapLabels } from '../map/applyLayers.ts';
import {
  clearRouteDragAfterRedraw,
  clearRouteEdit,
  ensureRouteEditLayer,
  onRouteEditMapClick,
  onRouteEditPointClick,
  onRouteEditPointDrag,
  setRouteDragData,
  setRouteEditData,
  type EditPreview,
} from '../map/routeEdit.ts';
import {
  addOp,
  applyEditStretched,
  breakOp,
  bridgeOp,
  chopOp,
  cumulativeDistances,
  dragPreview,
  foldEdit,
  hasLine,
  isEmptyEdit,
  moveOp,
  splitIndex,
  splitPoint,
  type EditOp,
} from './editRouteOps.ts';
import { distanceValue, formatClockTime, unitLabel } from './format.ts';
import { useUnitSystem } from './units.ts';
import { t, tn } from '../i18n/index.ts';

/**
 * The Edit window's Route tab (IMPLEMENTATION.md §4.7.7) — one track's recorded points,
 * edited on the map. MapView owns entering and leaving the session (hiding the other tracks,
 * flying to this one); EditTrackWindow owns saving it, alongside the Route tab's fields,
 * behind the window's shared Save/Cancel. This component owns the session itself.
 *
 * The session is `base` (the edit the track already had) plus a stack of ops (editRouteOps.ts).
 * Everything drawn is a replay of that stack over the original points: Undo pops one op,
 * Cancel throws the stack away, Save folds it into one edit and sends it. The knobs are a live
 * preview only — nothing is committed until a tool pushes an op, and every op resets the knobs
 * to the new track's ends. The range tools (Chop, Bridge, Break) act between the knobs; the
 * point tools act at one knob (Split) or a point on the map (Add, Move and Delete point).
 * A route is one or more stretches (ADR-0050), each drawn and measured on its own.
 *
 * Split (§4.7.8) is an op like the others, so Undo takes it back, but it isn't part of the
 * edit: it's reported beside it and Save sends both in one request. Once the session holds a
 * split, the other edits wait — Undo the split to make them — since the server would apply
 * them to both pieces alike.
 *
 * Stays mounted while the Route tab is showing, so switching tabs loses nothing; `active`
 * is false then, which turns off the map's point tools (a map click or drag there would
 * otherwise change a point the user can't see being edited) and Cmd/Ctrl+Z (which belongs to
 * the text fields).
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
   *  the track had, which clears it — and the point to split at, if Split was pressed. */
  onChange: (pending: { edit: RouteEdit | null; splitAt: number | null } | null) => void;
}

interface Session {
  points: RoutePoint[];
  /** Where each stretch starts in `points`. */
  starts: number[];
  base: RouteEdit | null;
}

/** Knobs as point timestamps rather than indices, so a Delete point click that shifts every
 *  later index leaves the knobs on the same points. Null means "at that end". */
interface Knobs {
  lo: number | null;
  hi: number | null;
}

const ENDS: Knobs = { lo: null, hi: null };

/** Which map gesture edits points: a click adds or deletes one, or a drag moves one. */
type PointMode = 'add' | 'delete' | 'move' | null;

/** A Move point drag in progress: the point at `t` drawn under the pointer. */
interface Dragging {
  t: number;
  lon: number;
  lat: number;
}

export function RouteEditor({ map, track, active, busy, onChange }: RouteEditorProps) {
  const system = useUnitSystem();
  const [session, setSession] = useState<Session | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [ops, setOps] = useState<EditOp[]>([]);
  const [knobs, setKnobs] = useState<Knobs>(ENDS);
  const [pointMode, setPointMode] = useState<PointMode>(null);
  const [dragging, setDragging] = useState<Dragging | null>(null);
  const [preview, setPreview] = useState<EditPreview>('chop');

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

  useEffect(() => {
    if (!active) setPointMode(null);
  }, [active]);

  // Timestamps back to indices into what's visible now: the first point at or after lo, the
  // last at or before hi.
  const lo = knobs.lo === null ? 0 : Math.max(0, visible.findIndex(([, , t]) => t >= knobs.lo!));
  const hiFound = knobs.hi === null ? last : findLastIndex(visible, ([, , t]) => t <= knobs.hi!);
  const hi = Math.max(lo, hiFound < 0 ? last : hiFound);

  const push = useCallback((op: EditOp | null) => {
    if (!op) return;
    setOps((prev) => [...prev, op]);
  }, []);

  const splitting = splitAt !== null;
  const chop = splitting ? null : chopOp(visible, lo, hi);
  const bridge = splitting ? null : bridgeOp(visible, lo, hi);
  const brk = splitting ? null : breakOp(visible, starts, lo, hi);
  const splitCandidate = splitting ? null : splitIndex(visible, lo, hi);
  const canReset = session !== null && !isEmptyEdit(edit) && !splitting;
  // What's drawn split: the split made, else the one Split would make while it's previewed.
  const splitShown = splitting
    ? visible.findIndex(([, , t]) => t === splitAt)
    : preview === 'split' ? splitCandidate : null;

  useEffect(() => {
    if (splitting) setPointMode(null);
  }, [splitting]);

  const undo = useCallback(() => {
    setOps((prev) => prev.slice(0, -1));
    setKnobs(ENDS);
  }, []);

  // Cmd/Ctrl+Z steps back one op, the same as the Undo button — the one shortcut an editor
  // is expected to have. Only while this tab shows: on the Route tab it's the text fields'.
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
  useEffect(() => {
    const draw = () => {
      ensureRouteEditLayer(map, beneathBasemapLabels(map));
      if (visible.length > 0) setRouteEditData(map, visible, starts, lo, hi, preview, splitShown !== null && splitShown >= 0 ? splitShown : null);
    };
    draw();
    map.on('styledata', draw);
    return () => {
      map.off('styledata', draw);
    };
  }, [map, visible, starts, lo, hi, preview, splitShown]);
  // A point being dragged is drawn where the pointer is, with the line to its neighbours, from
  // the drag's own small source: the whole track is redrawn once, when it's let go. Its index is
  // found once per drag, not on every pointer move.
  const dragT = dragging?.t ?? null;
  const dragIndex = useMemo(() => (dragT === null ? -1 : visible.findIndex((p) => p[2] === dragT)), [visible, dragT]);
  const pendingDragClear = useRef<(() => void) | null>(null);
  useEffect(() => {
    if (!dragging) return;
    pendingDragClear.current?.();
    pendingDragClear.current = null;
    const draw = () => setRouteDragData(map, dragPreview(visible, starts, dragIndex, dragging.lon, dragging.lat), [dragging.lon, dragging.lat]);
    draw();
    // A theme swap mid-drag re-adds the drag's source empty (ensureTrackEditLayer, above).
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

  // Delete point mode: a click on a point drops it, unless that leaves no stretch of two
  // points — a track needs a line to stay a track.
  useEffect(() => {
    if (pointMode !== 'delete' || busy) return;
    return onRouteEditPointClick(map, (t) => {
      if (hasLine(applyEditStretched(visible, starts, { drop: [t] }))) push({ kind: 'drop', t });
    });
  }, [map, pointMode, busy, visible, starts, push]);

  // Add point mode: a click on the map adds a point there, between the nearest segment's ends.
  useEffect(() => {
    if (pointMode !== 'add' || busy) return;
    return onRouteEditMapClick(map, (lon, lat) => push(addOp(visible, starts, lon, lat)));
  }, [map, pointMode, busy, visible, starts, push]);

  // Move point mode: a point pressed follows the pointer and is committed where it's let go.
  // Its deps stay fixed through a drag, since re-attaching abandons one in progress.
  useEffect(() => {
    if (pointMode !== 'move' || busy) return;
    return onRouteEditPointDrag(map, {
      onMove: (t, lon, lat) => setDragging({ t, lon, lat }),
      onEnd: (t, to) => {
        setDragging(null);
        if (!to) {
          // Abandoned or let go unmoved: nothing is redrawn to wait for.
          setRouteDragData(map, [], null);
          return;
        }
        push(moveOp(t, to[0], to[1]));
        pendingDragClear.current?.();
        pendingDragClear.current = clearRouteDragAfterRedraw(map);
      },
    });
  }, [map, pointMode, busy, push]);

  const unit = unitLabel(system);

  if (loadError) return <p className="edit-route__error">{loadError}</p>;
  if (!session) return <p className="edit-route__note">{t('edit_route.loading')}</p>;
  if (visible.length < 2) return null;

  return (
    <>
      <div className="track-filters__section">
        <div className="track-filters__head">
          <span className="track-filters__label">{t('edit_route.range')}</span>
          <span className="track-filters__readout" data-testid="edit-route-readout">
            {distanceValue(distances[lo]!, system)} – {distanceValue(distances[hi]!, system)} {unit} ·{' '}
            {formatClockTime(visible[lo]![2], track.timezone)}–{formatClockTime(visible[hi]![2], track.timezone)}
          </span>
        </div>
        <div className="track-filters__track-wrap">
          <div className="track-filters__track" />
          <div
            className="track-filters__fill"
            style={{ left: `${(lo / last) * 100}%`, right: `${100 - (hi / last) * 100}%` }}
          />
          {/* Point index, not distance: a stationary stretch (the mall, the sofa) is many
              points over almost no distance, and a distance axis would squash exactly the
              part being cut into a single pixel. */}
          <input
            type="range"
            className="track-filters__range track-filters__range--min"
            aria-label={t('edit_route.range_start')}
            min={0}
            max={last}
            value={lo}
            disabled={busy || splitting}
            onChange={(e) => setKnobs((k) => ({ ...k, lo: visible[Math.min(Number(e.target.value), hi)]![2] }))}
          />
          <input
            type="range"
            className="track-filters__range track-filters__range--max"
            aria-label={t('edit_route.range_end')}
            min={0}
            max={last}
            value={hi}
            disabled={busy || splitting}
            onChange={(e) => setKnobs((k) => ({ ...k, hi: visible[Math.max(Number(e.target.value), lo)]![2] }))}
          />
        </div>
        <div className="track-filters__bounds">
          <span>{distanceValue(0, system)} {unit}</span>
          <span>{tn('edit_route.points', visible.length)}</span>
          <span>
            {distanceValue(distances[last]!, system)} {unit}
          </span>
        </div>
      </div>

      <div className="edit-route__group" role="group" aria-label={t('edit_route.tools_range')}>
        <span className="edit-route__group-label">{t('edit_route.tools_range')}</span>
        <button
          type="button"
          className="edit-route__btn"
          disabled={!chop || busy}
          onClick={() => {
            push(chop);
            setKnobs(ENDS);
          }}
          onMouseEnter={() => setPreview('chop')}
          onFocus={() => setPreview('chop')}
          title={t('edit_route.chop_title')}
        >
          {t('edit_route.chop')}
        </button>
        {(['bridge', 'break'] as const).map((tool) => {
          const op = tool === 'bridge' ? bridge : brk;
          return (
            <button
              key={tool}
              type="button"
              className="edit-route__btn"
              disabled={!op || busy}
              onClick={() => {
                push(op);
                setKnobs(ENDS);
                // The pointer is still over this (now disabled) button, and a disabled button
                // may never see its mouseleave — don't leave its preview up over the ends.
                setPreview('chop');
              }}
              onMouseEnter={() => setPreview(tool)}
              onMouseLeave={() => setPreview('chop')}
              onFocus={() => setPreview(tool)}
              onBlur={() => setPreview('chop')}
              title={t(`edit_route.${tool}_title`)}
            >
              {t(`edit_route.${tool}`)}
            </button>
          );
        })}
      </div>

      <div className="edit-route__group" role="group" aria-label={t('edit_route.tools_point')}>
        <span className="edit-route__group-label">{t('edit_route.tools_point')}</span>
        <button
          type="button"
          className="edit-route__btn"
          disabled={splitCandidate === null || busy}
          onClick={() => {
            push({ kind: 'split', t: visible[splitCandidate!]![2] });
            setKnobs(ENDS);
            setPreview('chop');
          }}
          onMouseEnter={() => setPreview('split')}
          onMouseLeave={() => setPreview('chop')}
          onFocus={() => setPreview('split')}
          onBlur={() => setPreview('chop')}
          title={t('edit_route.split_title')}
        >
          {t('edit_route.split')}
        </button>
        {(['add', 'move', 'delete'] as const).map((mode) => (
          <button
            key={mode}
            type="button"
            className="edit-route__btn"
            aria-pressed={pointMode === mode}
            disabled={busy || splitting}
            onClick={() => setPointMode((current) => (current === mode ? null : mode))}
            title={t(`edit_route.${mode}_point_title`)}
          >
            {t(`edit_route.${mode}_point`)}
          </button>
        ))}
      </div>

      <div className="edit-route__row">
        <span className="edit-route__spacer" aria-hidden="true" />
        <button type="button" className="edit-route__btn" disabled={ops.length === 0 || busy} onClick={undo} title={t('edit_route.undo_title')}>
          {t('edit_route.undo')}
        </button>
        {canReset && (
          <button
            type="button"
            className="edit-route__btn edit-route__btn--quiet"
            disabled={busy}
            onClick={() => {
              push({ kind: 'reset' });
              setKnobs(ENDS);
            }}
            title={t('edit_route.reset_title')}
          >
            {t('edit_route.reset')}
          </button>
        )}
      </div>
      {splitting && (
        <p className="edit-route__note" data-testid="edit-route-split-note">
          {t('edit_route.split_note', { time: formatClockTime(splitAt, track.timezone) })}
        </p>
      )}
      {pointMode && <p className="edit-route__note">{t(`edit_route.${pointMode}_point_note`)}</p>}
    </>
  );
}

function findLastIndex<T>(items: readonly T[], pred: (item: T) => boolean): number {
  for (let i = items.length - 1; i >= 0; i--) if (pred(items[i]!)) return i;
  return -1;
}
