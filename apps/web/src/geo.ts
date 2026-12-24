/** The mean Earth radius (IUGG), in metres: the one every distance on the client is measured with. */
export const EARTH_RADIUS_M = 6_371_008.8;

/** The great-circle distance between two points, in metres. */
export function haversineM(lat1: number, lon1: number, lat2: number, lon2: number): number {
  const rad = Math.PI / 180;
  const h = Math.sin(((lat2 - lat1) * rad) / 2) ** 2 + Math.cos(lat1 * rad) * Math.cos(lat2 * rad) * Math.sin(((lon2 - lon1) * rad) / 2) ** 2;
  return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(h)));
}

/** How far on the ground `px` screen pixels reach at a map zoom (MapLibre's 512 px tiles). */
export function pixelsToMeters(px: number, lat: number, zoom: number): number {
  return (px * 2 * Math.PI * EARTH_RADIUS_M * Math.cos((lat * Math.PI) / 180)) / (512 * 2 ** zoom);
}

/** A circle of `meters` on the ground around a place, as closed `[lng, lat]` positions. Its
 *  longitudes run on past ±180 rather than jump. */
export function circleAround(lng: number, lat: number, meters: number, sides = 128): [number, number][] {
  return Array.from({ length: sides + 1 }, (_, i) => placeAt(lng, lat, meters, ((i % sides) / sides) * 2 * Math.PI));
}

/** The part of that circle `length` meters long with its middle in the northwest, clockwise, for a
 *  label along it; null when that is more than a quarter of the circle. */
export function arcNorthwest(lng: number, lat: number, meters: number, length: number, sides = 32): [number, number][] | null {
  const angle = length / meters;
  if (angle > Math.PI / 2) return null;
  return Array.from({ length: sides + 1 }, (_, i) => placeAt(lng, lat, meters, -Math.PI / 4 + angle * (i / sides - 0.5)));
}

/** The place `meters` from another, `bearing` radians clockwise from north. */
function placeAt(lng: number, lat: number, meters: number, bearing: number): [number, number] {
  const rad = Math.PI / 180;
  const reach = meters / EARTH_RADIUS_M;
  const north = Math.asin(Math.sin(lat * rad) * Math.cos(reach) + Math.cos(lat * rad) * Math.sin(reach) * Math.cos(bearing));
  const east = Math.atan2(Math.sin(bearing) * Math.sin(reach) * Math.cos(lat * rad), Math.cos(reach) - Math.sin(lat * rad) * Math.sin(north));
  return [lng + east / rad, north / rad];
}
