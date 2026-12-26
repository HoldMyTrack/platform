import { haversineM } from '../geo.ts';
import type { TrackKind } from '../ui/trackTypes.ts';
import type { Plan } from './plansApi.ts';

/** A plan as directions in a maps app (`SPEC.md` FR-18.2), which finds its own way through a few of
 *  its points. The apps' PlanRules do the same; testdata/client-rules' `plan-*` files hold them together. */

type Position = readonly [number, number];
export type TravelMode = 'walking' | 'bicycling' | 'driving';

/** How many points between a plan's ends its directions go through. Google Maps takes nine in a
 *  computer's browser, but three in a phone's. */
const POINTS_BETWEEN = 3;

/** `route`'s start, `between` points evenly along it and its end. */
export function planWaypoints(route: Plan['route'], between: number): Position[] {
  const first = route[0]?.[0];
  const last = route.at(-1)?.at(-1);
  if (!first || !last) return [];
  // Each stretch's own segments: none over a gap.
  const segments = route.flatMap((line) => line.slice(1).map((to, i) => ({ from: line[i]!, to, length: haversineM(line[i]![1], line[i]![0], to[1], to[0]) })));
  const total = segments.reduce((sum, s) => sum + s.length, 0);
  const at = (target: number): Position => {
    let passed = 0;
    for (const { from, to, length } of segments) {
      if (length > 0 && passed + length >= target) {
        const part = (target - passed) / length;
        return [from[0] + (to[0] - from[0]) * part, from[1] + (to[1] - from[1]) * part];
      }
      passed += length;
    }
    return last;
  };
  const middle = total > 0 ? Array.from({ length: between }, (_, i) => at((total * (i + 1)) / (between + 1))) : [];
  return [first, ...middle, last].map(([lon, lat]) => [wrapped(lon), lat]);
}

function wrapped(lon: number): number {
  return lon >= -180 && lon <= 180 ? lon : ((((lon + 180) % 360) + 360) % 360) - 180;
}

/** Google Maps' `travelmode` for a plan of `kind`, or null to leave it to the maps app. */
export function planTravelMode(kind: TrackKind): TravelMode | null {
  switch (kind) {
    case 'foot':
      return 'walking';
    case 'wheels':
    case 'solowheel':
    case 'e_scooter':
      return 'bicycling';
    case 'motor':
      return 'driving';
    case 'other':
      return null;
  }
}

const place = ([lon, lat]: Position, comma: string) => `${lat.toFixed(6)}${comma}${lon.toFixed(6)}`;

/** Google Maps' directions through `points` (developers.google.com/maps/documentation/urls). */
export function planGoogleUrl(points: readonly Position[], mode: TravelMode | null): string | null {
  if (points.length < 2) return null;
  const places = points.map((p) => place(p, '%2C'));
  const between = places.slice(1, -1);
  return (
    `https://www.google.com/maps/dir/?api=1&origin=${places[0]}&destination=${places.at(-1)}` +
    (between.length > 0 ? `&waypoints=${between.join('%7C')}` : '') +
    (mode ? `&travelmode=${mode}` : '')
  );
}

const APPLE_MODES: Record<TravelMode, string> = { walking: 'walking', bicycling: 'cycling', driving: 'driving' };

/** Apple Maps' directions through `points` (developer.apple.com/documentation/mapkit/unified-map-urls). */
export function planAppleUrl(points: readonly Position[], mode: TravelMode | null): string | null {
  if (points.length < 2) return null;
  const places = points.map((p) => place(p, ','));
  return (
    `https://maps.apple.com/directions?source=${places[0]}` +
    places.slice(1, -1).map((p) => `&waypoint=${p}`).join('') +
    `&destination=${places.at(-1)}` +
    (mode ? `&mode=${APPLE_MODES[mode]}` : '')
  );
}

export interface MapsLink {
  app: 'google' | 'apple';
  url: string;
  /** It goes through points between the plan's ends too. */
  through: boolean;
}

/** The maps apps a plan of `kind` opens in. In a browser Apple Maps takes points between only by
 *  car: with one, its server refuses directions on foot or by bicycle, and the page shows an error. */
export function mapsLinks(route: Plan['route'], kind: TrackKind): MapsLink[] {
  const mode = planTravelMode(kind);
  const appleThrough = mode === null || mode === 'driving';
  const google = planGoogleUrl(planWaypoints(route, POINTS_BETWEEN), mode);
  const apple = planAppleUrl(planWaypoints(route, appleThrough ? POINTS_BETWEEN : 0), mode);
  return [...(google ? [{ app: 'google' as const, url: google, through: true }] : []), ...(apple ? [{ app: 'apple' as const, url: apple, through: appleThrough }] : [])];
}
