import { useEffect, useMemo, useRef } from 'react';
import type { Map as MapLibreMap, MapMouseEvent } from 'maplibre-gl';
import type { RoutePoint } from '../api.ts';
import { shortWay } from '../draw/drawing.ts';
import { hasRoute, isPointTool, touchDrawing, type EditTool } from '../draw/editing.ts';
import type { RouteSession } from '../draw/useRouteSession.ts';
import { pixelsToMeters } from '../geo.ts';
import type { MessageKey } from '../i18n/en.ts';
import { t } from '../i18n/index.ts';
import { beneathBasemapLabels } from '../map/applyLayers.ts';
import { removeDrawTracks, showDrawTracks } from '../map/drawTracks.ts';
import {
  clearRouteEdit,
  ensureRouteEditLayer,
  onRouteEditPointDrag,
  pointNear,
  setRouteEditData,
  setRouteTouch,
  setTouchAfterRedraw,
} from '../map/routeEdit.ts';
import { addWaitingLegs } from '../map/waitingLegs.ts';
import { along, nearestKnob } from './routeTools.ts';
import { popUp } from './popUp.ts';
import { TEXT_FIELDS, undoKey } from './undoKeys.ts';

interface EditRouteMapProps {
  map: MapLibreMap;
  session: RouteSession;
  /** A save is in flight, and the route holds still. */
  locked: boolean;
  showTracks: boolean;
  satellite: boolean;
}

const HINT: Record<EditTool, MessageKey> = {
  chop: 'edit_route.tap_range',
  bridge: 'edit_route.tap_range',
  break: 'edit_route.tap_range',
  split: 'edit_route.tap_split',
  add: 'draw.hint.add',
  move: 'edit_route.hint.move',
  delete: 'draw.hint.delete',
};

/** How near the line a click has to be to add a point on it, as in Draw. */
const LINE_HIT_PX = 14;
/** How far from a road a section's end still means it, on screen, as in Draw. */
const SNAP_PX = 24;

/**
 * The map while a saved track's route is edited (useRouteSession.ts), as DrawMap.tsx is while one
 * is drawn: the route, what the tool in hand would do to it, the clicks and drags that do it, and
 * the account's other tracks faded under it. What follows the pointer is drawn from a small source
 * of its own, since the whole route is too much to send again on every move (map/routeEdit.ts).
 */
export function EditRouteMap({ map, session, locked, showTracks, satellite }: EditRouteMapProps) {
  const { tool, preview, route, touched } = session;
  const held = locked || session.splitAt !== null || !hasRoute(route);
  // Clicks and drags are the route's only with a tool in hand.
  const active = tool !== null;

  // The handlers read the latest values here, so a drag survives the re-renders it causes.
  const latest = useRef(session);
  latest.current = session;

  useEffect(() => {
    const draw = () => {
      ensureRouteEditLayer(map, beneathBasemapLabels(map));
      setRouteEditData(map, preview.points, preview.starts, preview.drawing);
    };
    draw();
    map.on('styledata', draw);
    return () => void map.off('styledata', draw);
  }, [map, preview]);

  const waitingLegs = useRef<ReturnType<typeof addWaitingLegs> | null>(null);
  useEffect(() => {
    const legs = addWaitingLegs(map);
    waitingLegs.current = legs;
    return () => legs.remove();
  }, [map]);
  useEffect(() => {
    const { waiting, finding } = session;
    waitingLegs.current?.set(waiting ? [[waiting.from, waiting.to]] : [], finding !== null);
  });

  // With nothing under the pointer, a tool shows what Apply would do at its knob, or the point Move point has picked.
  const { at } = session;
  const touch = useMemo(() => {
    if (!isPointTool(tool)) return null;
    const place = touched ?? (active && !held ? { at } : null);
    return place && touchDrawing(tool, route, place);
  }, [tool, route, touched, active, held, at]);
  const pendingTouch = useRef<(() => void) | null>(null);
  // The route the last of these drawings was over: one over a new route waits until that is drawn.
  const touchedRoute = useRef(route);
  useEffect(() => {
    pendingTouch.current?.();
    pendingTouch.current = null;
    const draw = () => setRouteTouch(map, touch);
    if (touchedRoute.current === route) draw();
    else pendingTouch.current = setTouchAfterRedraw(map, touch);
    touchedRoute.current = route;
    // A theme swap mid-drag adds the source again, empty.
    map.on('styledata', draw);
    return () => void map.off('styledata', draw);
  }, [map, route, touch]);

  useEffect(
    () => () => {
      pendingTouch.current?.();
      clearRouteEdit(map);
    },
    [map],
  );

  useEffect(() => {
    const show = () => showDrawTracks(map, showTracks, satellite, latest.current.track.id);
    show();
    map.on('styledata', show);
    return () => void map.off('styledata', show);
  }, [map, showTracks, satellite]);
  useEffect(() => () => removeDrawTracks(map), [map]);

  const { snapMeters } = session;
  useEffect(() => {
    snapMeters.current = () => Math.round(pixelsToMeters(SNAP_PX, map.getCenter().lat, map.getZoom()));
  }, [map, snapMeters]);

  useEffect(() => {
    if (!active || held) return;
    const canvas = map.getCanvas();
    /** What a point's tool would take where the pointer is: nothing for Add point beside a
     *  point, where one could be meant for either side of it. */
    const under = (e: MapMouseEvent): number | null | 'crowded' => {
      const { tool, route } = latest.current;
      const near = pointNear(map, e.point, e.originalEvent instanceof PointerEvent && e.originalEvent.pointerType === 'touch');
      const index = near === null ? -1 : route.visible.findIndex((p) => p[2] === near);
      if (tool === 'delete') return index < 0 ? null : index;
      return index < 0 ? linePlaceAt(map, latest.current, e) : 'crowded';
    };
    const onMove = (e: MapMouseEvent) => {
      const { tool, touched, touch } = latest.current;
      if (tool === 'move' || !isPointTool(tool)) return;
      const found = under(e);
      const at = found === 'crowded' ? null : found;
      canvas.style.cursor = tool === 'delete' && at !== null ? 'pointer' : 'crosshair';
      if (at !== (touched?.at ?? null)) touch(at === null ? null : { at });
    };
    const onOut = () => {
      const { tool, touched, touch } = latest.current;
      if (tool !== 'move' && touched) touch(null);
    };
    const onClick = (e: MapMouseEvent) => {
      const { tool, tap, act } = latest.current;
      // A double click's second one would act on what the first left; Move point's only picks.
      if (tool !== 'move' && e.originalEvent.detail > 1) return;
      const at = isPointTool(tool) && tool !== 'move' ? under(e) : null;
      if (typeof at === 'number') {
        act({ at });
        return;
      }
      if (at === 'crowded') popUp(t('edit_route.too_crowded'));
      // Any other click brings the knob near: for Move point it picks the point to drag.
      tap(onTrackSide(latest.current.route.visible, e.lngLat.lng), e.lngLat.lat);
    };
    canvas.style.cursor = 'crosshair';
    map.doubleClickZoom.disable();
    map.on('mousemove', onMove);
    map.on('mouseout', onOut);
    map.on('click', onClick);
    return () => {
      canvas.style.cursor = '';
      map.doubleClickZoom.enable();
      map.off('mousemove', onMove);
      map.off('mouseout', onOut);
      map.off('click', onClick);
    };
  }, [map, active, held, tool]);

  // Its deps stay fixed through a drag, since attaching it again gives up one in progress.
  useEffect(() => {
    if (!active || held || tool !== 'move') return;
    const indexOf = (moment: number) => {
      const { route, at } = latest.current;
      // The one picked, of several sharing its moment.
      return route.visible[at]?.[2] === moment ? at : route.visible.findIndex((p) => p[2] === moment);
    };
    return onRouteEditPointDrag(map, {
      picked: () => {
        const p = latest.current.route.visible[latest.current.at];
        return p ? { t: p[2], lon: p[0], lat: p[1] } : null;
      },
      onMove: (moment, lon, lat) => latest.current.touch({ at: indexOf(moment), to: [lon, lat] }),
      onEnd: (moment, to) => {
        const at = indexOf(moment);
        if (!to || at < 0 || !latest.current.act({ at, to })) latest.current.touch(null);
      },
    });
  }, [map, active, held, tool]);

  useEffect(() => {
    if (locked) return;
    const onKey = (event: KeyboardEvent) => {
      const step = undoKey(event);
      if (!step || (event.target as HTMLElement | null)?.closest(TEXT_FIELDS)) return;
      event.preventDefault();
      const { canUndo, canRedo, undo, redo } = latest.current;
      if (step === 'undo' && canUndo) undo();
      if (step === 'redo' && canRedo) redo();
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [locked]);

  if (tool === null || held) return null;
  return <p className="draw-hint">{t(HINT[tool])}</p>;
}

/** `lng` on the turn of the world the track runs on, which may pass 180. */
function onTrackSide(visible: readonly RoutePoint[], lng: number): number {
  const first = visible[0]![0];
  return first + shortWay(lng - first);
}

/** The place on the route's line under the pointer, or null where there is none. */
function linePlaceAt(map: MapLibreMap, { route: { visible, starts } }: RouteSession, e: MapMouseEvent): number | null {
  const { lng, lat } = e.lngLat;
  const pos = nearestKnob(visible, starts, true, onTrackSide(visible, lng), lat);
  if (Number.isInteger(pos)) return null;
  const i = Math.floor(pos);
  const [lon, onLat] = along(visible[i]!, visible[i + 1]!, pos - i);
  const on = map.project([lng + shortWay(lon - lng), onLat]);
  return Math.hypot(on.x - e.point.x, on.y - e.point.y) <= LINE_HIT_PX ? pos : null;
}
