import type { GeoJSONSource, Map as MapLibreMap } from 'maplibre-gl';
import type { FeatureCollection, Point } from 'geojson';
import { currentLayers } from './applyLayers.ts';
import { styleReady } from './styleReady.ts';
import { PIN_IMAGE, PIN_METADATA, SEARCHED_PLACE_SOURCE, type PinColors } from './searchedPlaceGroup.ts';

/** The pin on the place picked from the search (searchedPlaceGroup.ts), on a live map. */

const PIXEL_RATIO = 2;
const WIDTH = 28;
const HEIGHT = 36;

/** Each map's picked point, kept so a theme swap, which drops the GeoJSON, puts it back. */
const picked = new WeakMap<MapLibreMap, FeatureCollection<Point>>();

const EMPTY: FeatureCollection<Point> = { type: 'FeatureCollection', features: [] };

function pinColors(map: MapLibreMap): PinColors | null {
  const layer = currentLayers(map)?.groups.find((group) => group.id === 'searched-place')?.layers[0];
  return ((layer?.metadata as Record<string, unknown> | undefined)?.[PIN_METADATA] as PinColors | undefined) ?? null;
}

/** A teardrop, its tip at the bottom centre, ringed, with a hole in the ring's color. */
function drawPin({ fill, ring }: PinColors): ImageData {
  const canvas = document.createElement('canvas');
  canvas.width = WIDTH * PIXEL_RATIO;
  canvas.height = HEIGHT * PIXEL_RATIO;
  const ctx = canvas.getContext('2d')!;
  ctx.scale(PIXEL_RATIO, PIXEL_RATIO);
  const cx = WIDTH / 2;
  const cy = 12.5;
  const r = 10.5;
  ctx.beginPath();
  ctx.moveTo(cx, HEIGHT - 1.5);
  ctx.bezierCurveTo(cx - 3, HEIGHT - 9, cx - r, cy + 7, cx - r, cy);
  ctx.arc(cx, cy, r, Math.PI, 0);
  ctx.bezierCurveTo(cx + r, cy + 7, cx + 3, HEIGHT - 9, cx, HEIGHT - 1.5);
  ctx.closePath();
  ctx.shadowColor = 'rgba(0, 0, 0, 0.35)';
  ctx.shadowBlur = 2;
  ctx.shadowOffsetY = 1;
  ctx.fillStyle = fill;
  ctx.fill();
  ctx.shadowColor = 'transparent';
  ctx.lineWidth = 2;
  ctx.strokeStyle = ring;
  ctx.stroke();
  ctx.beginPath();
  ctx.arc(cx, cy, 4, 0, Math.PI * 2);
  ctx.fillStyle = ring;
  ctx.fill();
  return ctx.getImageData(0, 0, canvas.width, canvas.height);
}

/** Registers the pin image and puts the picked point back. Re-run on every `styledata`, since a
 *  theme swap drops the image and the GeoJSON with the layers. */
export function ensureSearchedPlace(map: MapLibreMap): void {
  // Not between a theme's styles, nor once the page's teardown has removed the map, before the
  // search box's cleanup runs; the next `styledata` puts the pin back.
  if (!styleReady(map)) return;
  const colors = pinColors(map);
  if (!colors) return;
  if (!map.hasImage(PIN_IMAGE)) map.addImage(PIN_IMAGE, drawPin(colors), { pixelRatio: PIXEL_RATIO });
  (map.getSource(SEARCHED_PLACE_SOURCE) as GeoJSONSource | undefined)?.setData(picked.get(map) ?? EMPTY);
}

/** Pins `point`, or takes the pin away with null. */
export function setSearchedPlace(map: MapLibreMap, point: { lon: number; lat: number } | null): void {
  picked.set(map, point ? { type: 'FeatureCollection', features: [{ type: 'Feature', geometry: { type: 'Point', coordinates: [point.lon, point.lat] }, properties: {} }] } : EMPTY);
  ensureSearchedPlace(map);
}
