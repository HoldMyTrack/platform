import type { Feature, FeatureCollection } from 'geojson';
import type { BBox } from '../api.ts';
import type { Drawing, Leg, Path } from '../draw/drawing.ts';
import type { Plan, PlanDrawing } from './plansApi.ts';

/** Plans as values: what the map draws of them, where they lie, and one as a drawing Draw can edit. */

/** The `plans` source's content: each plan's lines, and the ends of its route, all by its id. */
export function planFeatures(plans: readonly Plan[]): FeatureCollection {
  return {
    type: 'FeatureCollection',
    features: plans.flatMap(({ id, route }): Feature[] => {
      const first = route[0]?.[0];
      const last = route[route.length - 1]?.at(-1);
      if (!first || !last) return [];
      const end = (which: 'start' | 'finish', at: readonly [number, number]): Feature => ({ type: 'Feature', properties: { id, end: which }, geometry: { type: 'Point', coordinates: [...at] } });
      return [
        { type: 'Feature', properties: { id }, geometry: { type: 'MultiLineString', coordinates: route.map((line) => line.map((p) => [...p])) } },
        // The start last, so it is on top where a loop ends at it.
        end('finish', last),
        end('start', first),
      ];
    }),
  };
}

/** The list with a saved plan in its place, or first when it's new. `openedId` is the plan it was
 *  opened as: one deleted meanwhile was saved as a new plan, and its row goes. */
export function withSavedPlan(plans: readonly Plan[], saved: Plan, openedId: string | null): readonly Plan[] {
  const left = plans.filter((p) => p.id === saved.id || p.id !== openedId);
  return left.some((p) => p.id === saved.id) ? left.map((p) => (p.id === saved.id ? saved : p)) : [saved, ...left];
}

/** The box around a plan's route, east past 180 across the antimeridian as a track's is. */
export function planBox(plan: Plan): BBox | null {
  let box: BBox | null = null;
  for (const line of plan.route) {
    for (const [lon, lat] of line) {
      box = box ? [Math.min(box[0], lon), Math.min(box[1], lat), Math.max(box[2], lon), Math.max(box[3], lat)] : [lon, lat, lon, lat];
    }
  }
  return box;
}

/**
 * A saved plan as a drawing, or null for one with a gap, which Draw has no leg for: opened, it
 * would come back joined. The server keeps no kind of path, so the legs along paths get `kind`,
 * which matters once an end of one is moved.
 */
export function drawingOf(trackType: string, { points, legs }: PlanDrawing, kind: string): Drawing | null {
  if (legs.some((leg) => leg.mode === 'gap')) return null;
  return {
    trackType,
    points: points.map((p) => ({ lng: p.lon, lat: p.lat })),
    legs: legs.map((leg): Leg => (leg.mode === 'paths' && leg.path ? { mode: 'paths', kind, path: leg.path as unknown as Path, miss: null } : { mode: 'freehand' })),
  };
}
