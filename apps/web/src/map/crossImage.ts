import type { Map as MapLibreMap } from 'maplibre-gl';

/** What a route editor deletes, on the map. */
export const DELETED = '#c53030';
export const CROSS_IMAGE = 'route-edit-cross';

/** Adds the image of a point being deleted if missing: a theme swap's setStyle discards it. */
export function ensureCrossImage(map: MapLibreMap): void {
  if (map.hasImage(CROSS_IMAGE)) return;
  const image = crossImage();
  if (image) map.addImage(CROSS_IMAGE, image, { pixelRatio: 2 });
}

/** A ring with a cross in it, 2× for sharp screens: the point Delete point removes. */
function crossImage(): ImageData | null {
  const size = 36;
  const ctx = document.createElement('canvas').getContext('2d');
  if (!ctx) return null;
  ctx.canvas.width = size;
  ctx.canvas.height = size;
  ctx.fillStyle = '#ffffff';
  ctx.strokeStyle = DELETED;
  ctx.lineWidth = 4;
  ctx.lineCap = 'round';
  ctx.beginPath();
  ctx.arc(size / 2, size / 2, size / 2 - 3, 0, Math.PI * 2);
  ctx.fill();
  ctx.stroke();
  const r = size / 5;
  ctx.beginPath();
  ctx.moveTo(size / 2 - r, size / 2 - r);
  ctx.lineTo(size / 2 + r, size / 2 + r);
  ctx.moveTo(size / 2 + r, size / 2 - r);
  ctx.lineTo(size / 2 - r, size / 2 + r);
  ctx.stroke();
  return ctx.getImageData(0, 0, size, size);
}
