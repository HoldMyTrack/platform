import { useEffect, useRef, type Dispatch, type ReactNode } from 'react';
import type { Map as MapLibreMap, MapMouseEvent, MapTouchEvent } from 'maplibre-gl';
import { isDrawTool, isRangeTool, placeKnobs, type DrawTool } from '../draw/drawTools.ts';
import { draftReadable } from '../draw/draftView.ts';
import type { ToolSession } from '../draw/useDrawTool.ts';
import { newestMisses, pointAt, type DrawAction, type DrawState, type LngLat } from '../draw/drawing.ts';
import { removeDrawTracks, showDrawTracks } from '../map/drawTracks.ts';
import { drawPointAt, ensureDrawLayer, removeDrawLayer, setDrawData, type DrawLayerData } from '../map/drawLayer.ts';
import { APP_FLIGHT, flyToBBox, unionBBox } from '../map/bbox.ts';
import { pixelsToMeters } from '../geo.ts';
import { TEXT_FIELDS, undoKey } from './undoKeys.ts';
import { DrawMisses } from './DrawMisses.tsx';
import { PlaceSearch } from './PlaceSearch.tsx';
import type { MessageKey } from '../i18n/en.ts';
import { t } from '../i18n/index.ts';

interface DrawMapProps {
  map: MapLibreMap;
  state: DrawState;
  dispatch: Dispatch<DrawAction>;
  tools: ToolSession;
  isDemo: boolean;
  /** The drawing is a draft brought back (useDraw.ts). */
  restored: boolean;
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
  chop: 'draw.hint.section',
  bridge: 'draw.hint.section',
  break: 'draw.hint.section',
  add: 'draw.hint.add',
  move: 'draw.hint.move',
  delete: 'draw.hint.point',
  split: 'draw.hint.point',
};

/** The longest leg that can follow paths, which the server sets (web.AppPage's PathLegMaxKm). */
const MAX_LEG_M = Number(document.querySelector<HTMLMetaElement>('meta[name="path-leg-max-km"]')?.content ?? 0) * 1000;

/** How far from a road a click still means it, on screen. The server keeps it within its bounds. */
const SNAP_PX = 24;

/** To about 0.1 m, as the server's paths are. */
const rounded = (degrees: number) => Math.round(degrees * 1e6) / 1e6;

/**
 * Draw's side of the map (useDraw.ts). With a Draw tool, a click adds a leg at the end. With any
 * other, a click puts the tool's knob on the nearest point, or for Add point on the line, and Move
 * point's point is dragged; the map shows what Apply would do over the drawing as it is, and
 * nothing changes until Apply. Cmd/Ctrl+Z and Shift+Cmd/Ctrl+Z undo and redo outside the text
 * fields. The place search, Layers and Satellite are where the map has them; the account's tracks lie faded under the drawing (drawTracks.ts).
 */
export function DrawMap({ map, state, dispatch, tools, isDemo, restored, locked, layers, showTracks, satellite }: DrawMapProps) {
  const { drawing } = state;
  const { tool, knobs, preview } = tools;

  const knobPoints: LngLat[] = [];
  if (!isDrawTool(tool) && drawing.points.length >= 2) {
    if (tool === 'add' || isRangeTool(tool)) knobPoints.push(pointAt(drawing, knobs.a));
    else if (tool === 'move') {
      // The one dragged: until then every point can be.
      if (preview) knobPoints.push(preview.points[knobs.a]!);
    }
    else knobPoints.push(drawing.points[knobs.a]!);
    if (isRangeTool(tool)) knobPoints.push(pointAt(drawing, knobs.b));
  }
  const end = drawing.points[drawing.points.length - 1];
  const data: DrawLayerData = { drawing: preview ?? drawing, before: preview ? drawing : null, knobs: knobPoints, reach: tool === 'paths' && end && MAX_LEG_M > 0 ? { from: end, meters: MAX_LEG_M } : null };
  const missed = newestMisses(data.drawing);

  // The handlers read the latest values here, so a drag survives the re-renders it causes.
  const latest = useRef({ data, tool, knobs, drawing, tools, locked });
  useEffect(() => {
    latest.current = { data, tool, knobs, drawing, tools, locked };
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

  useEffect(() => {
    setDrawData(map, data);
    map.getCanvas().style.cursor = tool === 'move' ? '' : 'crosshair';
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
    let dragging = false;
    const lngLat = (e: MapMouseEvent | MapTouchEvent): LngLat => {
      const { lng, lat } = e.lngLat.wrap();
      return { lng: rounded(lng), lat: rounded(lat) };
    };

    const onDown = (e: MapMouseEvent | MapTouchEvent) => {
      if ('points' in e && e.points.length !== 1) return;
      const { tool, knobs, tools, locked } = latest.current;
      if (tool !== 'move' || locked) return;
      const index = drawPointAt(map, e.point.x, e.point.y, 'points' in e);
      if (index === null) return;
      e.preventDefault();
      map.dragPan.disable();
      // Pressed again, a point already dragged stays where it was let go.
      if (index !== knobs.a) {
        tools.setKnobs({ ...knobs, a: index });
        tools.setMoveTo(null);
      }
      dragging = true;
    };
    const onMove = (e: MapMouseEvent | MapTouchEvent) => {
      const { tool, tools } = latest.current;
      if (dragging) tools.setMoveTo(lngLat(e));
      else if (tool === 'move') map.getCanvas().style.cursor = drawPointAt(map, e.point.x, e.point.y) === null ? '' : 'grab';
    };
    const onUp = () => {
      if (!dragging) return;
      dragging = false;
      map.dragPan.enable();
    };
    const onClick = (e: MapMouseEvent) => {
      const { tool, knobs, drawing, tools, locked } = latest.current;
      // A double click's second one would add a point on the first.
      if (locked || e.originalEvent.detail > 1) return;
      if (isDrawTool(tool)) dispatch({ type: 'add', point: lngLat(e) });
      else if (tool !== 'move') tools.setKnobs(placeKnobs(tool, knobs, drawing, lngLat(e)));
    };

    map.on('mousedown', onDown);
    map.on('mousemove', onMove);
    map.on('touchstart', onDown);
    map.on('touchmove', onMove);
    // On the document: a drag can end outside the map.
    document.addEventListener('pointerup', onUp);
    document.addEventListener('pointercancel', onUp);
    window.addEventListener('blur', onUp);
    map.doubleClickZoom.disable();
    map.on('click', onClick);
    return () => {
      map.off('mousedown', onDown);
      map.off('mousemove', onMove);
      map.off('touchstart', onDown);
      map.off('touchmove', onMove);
      document.removeEventListener('pointerup', onUp);
      document.removeEventListener('pointercancel', onUp);
      window.removeEventListener('blur', onUp);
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

      {missed.length > 0 ? (
        <div className="draw-hint draw-hint--missed" role="status">
          <DrawMisses missed={missed} tools={tools} />
        </div>
      ) : (
        <p className="draw-hint">{drawing.points.length === 0 ? t('draw.hint_first') : t(HINT[tool])}</p>
      )}
    </>
  );
}
