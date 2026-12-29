import { useEffect, useRef, type Dispatch, type ReactNode } from 'react';
import type { Map as MapLibreMap, MapMouseEvent, MapTouchEvent } from 'maplibre-gl';
import { isDrawTool, nearestOnLine, type DrawTool } from '../draw/drawTools.ts';
import { draftReadable } from '../draw/draftView.ts';
import type { ToolSession } from '../draw/useDrawTool.ts';
import { pathAsks, pointAt, shortWay, type DrawAction, type Drawing, type DrawState, type LngLat } from '../draw/drawing.ts';
import { PATH_KINDS } from '../draw/pathKinds.ts';
import { removeDrawTracks, showDrawTracks } from '../map/drawTracks.ts';
import { drawPointAt, ensureDrawLayer, removeDrawLayer, setDrawData, type DrawLayerData } from '../map/drawLayer.ts';
import { addReachLabel } from '../map/reachLabel.ts';
import { addWaitingLegs } from '../map/waitingLegs.ts';
import { APP_FLIGHT, flyToBBox, unionBBox } from '../map/bbox.ts';
import { pixelsToMeters } from '../geo.ts';
import { TEXT_FIELDS, undoKey } from './undoKeys.ts';
import { PlaceSearch } from './PlaceSearch.tsx';
import type { MessageKey } from '../i18n/en.ts';
import { t } from '../i18n/index.ts';

interface DrawMapProps {
  map: MapLibreMap;
  state: DrawState;
  dispatch: Dispatch<DrawAction>;
  tools: ToolSession;
  isDemo: boolean;
  /** The drawing is a draft brought back, or a saved plan opened (useDraw.ts). */
  restored: boolean;
  /** A route to take, not a journey made. */
  plan: boolean;
  /** Save is sending the drawing, which holds still. */
  locked: boolean;
  /** Layers and Satellite, after the search as on the map. */
  layers: ReactNode;
  showTracks: boolean;
  satellite: boolean;
}

const HINT: Record<DrawTool, MessageKey> = {
  paths: 'draw.hint.draw',
  freehand: 'draw.hint.draw',
  add: 'draw.hint.add',
  move: 'draw.hint.move',
  delete: 'draw.hint.delete',
};

/** How far from a road a click still means it, on screen. The server keeps it within its bounds. */
const SNAP_PX = 24;

/** To about 0.1 m, as the server's paths are. */
const rounded = (degrees: number) => Math.round(degrees * 1e6) / 1e6;

/**
 * Draw's side of the map (useDraw.ts). A click adds a leg at the end, adds a point on the line or
 * deletes one, by the tool, and Move point's point is dragged. The map shows what a drag, or a click
 * on the point to delete, would leave over the drawing as it is. Cmd/Ctrl+Z and Shift+Cmd/Ctrl+Z undo and redo outside the text
 * fields. The place search, Layers and Satellite are where the map has them; the account's tracks lie faded under the drawing (drawTracks.ts).
 */
export function DrawMap({ map, state, dispatch, tools, isDemo, restored, plan, locked, layers, showTracks, satellite }: DrawMapProps) {
  const { drawing } = state;
  const { tool, touched, preview } = tools;

  const ring = tool === 'add' && touched ? pointAt(drawing, touched.at) : tool === 'move' && touched?.to ? touched.to : null;
  const deleted = tool === 'delete' && touched ? (drawing.points[touched.at] ?? null) : null;
  const end = drawing.points[drawing.points.length - 1];
  const kind = PATH_KINDS.find((k) => k.id === state.nextKind);
  const data: DrawLayerData = { drawing: preview ?? drawing, before: preview ? drawing : null, ring, deleted, reach: tool === 'paths' && end && kind ? { from: end, meters: kind.max_km * 1000, label: t('draw.reach', { kind: kind.label }) } : null };

  const step = state.past.length;
  // The handlers read the latest values here, so a drag survives the re-renders it causes.
  const latest = useRef({ data, tool, drawing, tools, locked, step });
  useEffect(() => {
    latest.current = { data, tool, drawing, tools, locked, step };
  });

  useEffect(() => {
    const draw = () => {
      ensureDrawLayer(map);
      setDrawData(map, latest.current.data);
    };
    draw();
    map.on('styledata', draw);
    return () => {
      map.off('styledata', draw);
      removeDrawLayer(map);
      map.getCanvas().style.cursor = '';
    };
  }, [map]);

  const reachLabel = useRef<ReturnType<typeof addReachLabel> | null>(null);
  useEffect(() => {
    const label = addReachLabel(map);
    reachLabel.current = label;
    return () => label.remove();
  }, [map]);

  const waitingLegs = useRef<ReturnType<typeof addWaitingLegs> | null>(null);
  useEffect(() => {
    const legs = addWaitingLegs(map);
    waitingLegs.current = legs;
    return () => legs.remove();
  }, [map]);

  useEffect(() => {
    setDrawData(map, data);
    reachLabel.current?.set(data.reach);
    waitingLegs.current?.set(pathAsks(data.drawing).map(({ from, to }) => [from, to]), tools.finding !== null);
    if (tool !== 'move') map.getCanvas().style.cursor = tool === 'delete' && touched ? 'pointer' : 'crosshair';
  });

  useEffect(() => {
    const show = () => showDrawTracks(map, showTracks, satellite);
    show();
    map.on('styledata', show);
    return () => void map.off('styledata', show);
  }, [map, showTracks, satellite]);
  useEffect(() => () => removeDrawTracks(map), [map]);

  const { snapMeters } = tools;
  useEffect(() => {
    snapMeters.current = () => Math.round(pixelsToMeters(SNAP_PX, map.getCenter().lat, map.getZoom()));
  }, [map, snapMeters]);

  // A drawing brought back somewhere else on the map, or too small to see on it. The person's own
  // move, so the opening view gives way to it (bbox.ts).
  useEffect(() => {
    if (!restored) return;
    const { drawing } = latest.current;
    const box = unionBBox(drawing.points.map((p) => [p.lng, p.lat, p.lng, p.lat]));
    const view = map.getBounds();
    if (box && !draftReadable(drawing, box, [view.getWest(), view.getSouth(), view.getEast(), view.getNorth()], map.getZoom())) flyToBBox(map, box, { [APP_FLIGHT]: false });
  }, [map, restored]);

  useEffect(() => {
    // `step` is the drawing's when the drag began: after an undo its point can be another one's index.
    let drag: { at: number; step: number; to?: LngLat } | null = null;
    const lngLat = (e: MapMouseEvent | MapTouchEvent): LngLat => {
      const { lng, lat } = e.lngLat.wrap();
      return { lng: rounded(lng), lat: rounded(lat) };
    };
    /** What a point's tool would take where the pointer is. */
    const under = (tool: DrawTool, drawing: Drawing, e: MapMouseEvent): number | null => {
      const point = drawPointAt(map, drawing.points, e);
      if (tool === 'delete') return point;
      return tool === 'add' && point === null ? linePlaceAt(map, drawing, e) : null;
    };

    const onDown = (e: MapMouseEvent | MapTouchEvent) => {
      // A second finger ends the drag: the map gives the place between the two.
      if ('points' in e && e.points.length !== 1) return endDrag(false);
      const { tool, drawing, locked, step } = latest.current;
      if (tool !== 'move' || locked) return;
      const at = drawPointAt(map, drawing.points, e, 'points' in e);
      if (at === null) return;
      e.preventDefault();
      map.dragPan.disable();
      drag = { at, step };
    };
    const onMove = (e: MapMouseEvent | MapTouchEvent) => {
      const { tool, drawing, tools, locked, step } = latest.current;
      if (drag && drag.step !== step) endDrag(false);
      if (drag) {
        drag.to = lngLat(e);
        tools.touch({ at: drag.at, to: drag.to });
      } else if (tool === 'move') {
        map.getCanvas().style.cursor = drawPointAt(map, drawing.points, e) === null ? '' : 'grab';
      } else if (!('points' in e) && !locked) {
        const at = under(tool, drawing, e);
        if (at !== (tools.touched?.at ?? null)) tools.touch(at === null ? null : { at });
      }
    };
    const onOut = () => {
      if (!drag && latest.current.tools.touched) latest.current.tools.touch(null);
    };
    const endDrag = (done: boolean) => {
      if (!drag) return;
      const { at, to, step } = drag;
      drag = null;
      map.dragPan.enable();
      if (done && to && step === latest.current.step) dispatch({ type: 'move', index: at, point: to });
      else latest.current.tools.touch(null);
    };
    const onUp = () => endDrag(true);
    const onLost = () => endDrag(false);
    const onClick = (e: MapMouseEvent) => {
      const { tool, drawing, locked } = latest.current;
      // A double click's second one would add a point on the first.
      if (locked || e.originalEvent.detail > 1) return;
      if (isDrawTool(tool)) dispatch({ type: 'add', point: lngLat(e) });
      else {
        const at = under(tool, drawing, e);
        if (at !== null) dispatch(tool === 'delete' ? { type: 'remove', index: at } : { type: 'insert', pos: at });
      }
    };

    map.on('mousedown', onDown);
    map.on('mousemove', onMove);
    map.on('mouseout', onOut);
    map.on('touchstart', onDown);
    map.on('touchmove', onMove);
    // On the document: a drag can end outside the map.
    document.addEventListener('pointerup', onUp);
    document.addEventListener('pointercancel', onLost);
    window.addEventListener('blur', onLost);
    map.doubleClickZoom.disable();
    map.on('click', onClick);
    return () => {
      map.off('mousedown', onDown);
      map.off('mousemove', onMove);
      map.off('mouseout', onOut);
      map.off('touchstart', onDown);
      map.off('touchmove', onMove);
      document.removeEventListener('pointerup', onUp);
      document.removeEventListener('pointercancel', onLost);
      window.removeEventListener('blur', onLost);
      map.doubleClickZoom.enable();
      map.off('click', onClick);
      map.dragPan.enable();
    };
  }, [map, dispatch]);

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      const step = undoKey(event);
      if (!step) return;
      const target = event.target as HTMLElement | null;
      if (target?.closest(TEXT_FIELDS)) return;
      event.preventDefault();
      if (!latest.current.locked) dispatch({ type: step });
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [dispatch]);

  return (
    <>
      <div className="map-toggles">
        <div className="map-toggles__row">
          <PlaceSearch map={map} isDemo={isDemo} />
          {layers}
        </div>
      </div>

      <p className="draw-hint">{drawing.points.length === 0 ? t(plan ? 'draw.hint_first_plan' : 'draw.hint_first') : t(HINT[tool])}</p>
    </>
  );
}

/** How near the line a click has to be to add a point on it. */
const LINE_HIT_PX = 14;

/** The place on the drawing's line under the pointer, or null where there is none. */
function linePlaceAt(map: MapLibreMap, drawing: Drawing, e: MapMouseEvent): number | null {
  const pos = nearestOnLine(drawing, e.lngLat.wrap());
  if (pos === null || Number.isInteger(pos)) return null;
  const at = pointAt(drawing, pos);
  // On the copy of the world the pointer is over.
  const on = map.project([e.lngLat.lng + shortWay(at.lng - e.lngLat.lng), at.lat]);
  return Math.hypot(on.x - e.point.x, on.y - e.point.y) <= LINE_HIT_PX ? pos : null;
}
