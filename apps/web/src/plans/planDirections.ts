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

const meters = (a: Position, b: Position) => haversineM(a[1], a[0], b[1], b[0]);

/** Each stretch's own segments: none over a gap. */
function segmentsOf(route: Plan['route']) {
  return route.flatMap((line) => line.slice(1).map((to, i) => ({ from: line[i]!, to, length: meters(line[i]!, to) })));
}

/** `route`'s start, `between` points evenly along it and its end. */
export function planWaypoints(route: Plan['route'], between: number): Position[] {
  const first = route[0]?.[0];
  const last = route.at(-1)?.at(-1);
  if (!first || !last) return [];
  const segments = segmentsOf(route);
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

export interface StartLink {
  app: 'google' | 'apple';
  url: string;
}

/** Google Maps' directions to `route`'s start. They name no origin, so they set out from where the
 *  person is, and no way of travel: a ride often starts with a drive to it. */
export function planStartGoogleUrl(route: Plan['route']): string | null {
  const [start] = planWaypoints(route, 0);
  return start ? `https://www.google.com/maps/dir/?api=1&destination=${place(start, '%2C')}` : null;
}

/** Apple Maps' directions to `route`'s start, as planStartGoogleUrl's. */
export function planStartAppleUrl(route: Plan['route']): string | null {
  const [start] = planWaypoints(route, 0);
  return start ? `https://maps.apple.com/directions?destination=${place(start, ',')}` : null;
}

/** Directions to `route`'s start in each maps app. */
export function planStartLinks(route: Plan['route']): StartLink[] {
  const google = planStartGoogleUrl(route);
  const apple = planStartAppleUrl(route);
  return google && apple ? [{ app: 'google', url: google }, { app: 'apple', url: apple }] : [];
}

export interface MapsLink extends StartLink {
  /** It goes through points between the plan's ends too. */
  through: boolean;
}

/** A plan whose ends are closer than this share of its length comes back to where it starts. */
const LOOP_SHARE = 0.1;

function isLoop(route: Plan['route']): boolean {
  const first = route[0]?.[0];
  const last = route.at(-1)?.at(-1);
  if (!first || !last) return false;
  const length = segmentsOf(route).reduce((sum, s) => sum + s.length, 0);
  return meters(first, last) < length * LOOP_SHARE;
}

/** The maps apps a plan of `kind` opens in, along its route. In a browser Apple Maps takes points between only by
 *  car: with one, its server refuses directions on foot or by bicycle, and the page shows an error.
 *  So it is left out for any other loop, whose two ends alone lead nowhere. */
export function mapsLinks(route: Plan['route'], kind: TrackKind): MapsLink[] {
  const mode = planTravelMode(kind);
  const links: MapsLink[] = [];
  const google = planGoogleUrl(planWaypoints(route, POINTS_BETWEEN), mode);
  if (google) links.push({ app: 'google', url: google, through: true });
  const through = mode === 'driving';
  const apple = through || !isLoop(route) ? planAppleUrl(planWaypoints(route, through ? POINTS_BETWEEN : 0), mode) : null;
  if (apple) links.push({ app: 'apple', url: apple, through });
  return links;
}
