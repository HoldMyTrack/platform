import type { DrawnTrackBody } from '../api.ts';
import type { PlanBody } from '../plans/plansApi.ts';
import type { MessageKey } from '../i18n/en.ts';
import { contentId } from './contentId.ts';
import type { DrawForm } from './drafts.ts';
import { pathAsks, type Drawing } from './drawing.ts';

type SentPath = NonNullable<DrawnTrackBody['legs'][number]['path']>;

/** The first day a track can be on (`SPEC.md` FR-3.1). */
export const FIRST_DAY = '1970-01-01';

/** Why Save can't send the drawing yet, or null. `today` is the account's. */
export function saveBlocker(d: Drawing, form: DrawForm, today: string): MessageKey | null {
  if (form.saveAs === 'plan') {
    if (d.points.length < 2) return 'draw.plan_needs_line';
    if (form.name.trim() === '') return 'draw.plan_needs_name';
    return pathAsks(d).length > 0 ? 'draw.finding_paths' : null;
  }
  if (d.points.length < 2) return 'draw.save_needs_line';
  if (form.date === '') return 'draw.save_needs_date';
  // A typed date gets past the field's own min and max.
  if (form.date < FIRST_DAY || form.date > today) return 'draw.save_date_range';
  // Last: it passes by itself, and what the person has to do stays said meanwhile.
  if (pathAsks(d).length > 0) return 'draw.finding_paths';
  return null;
}

/** The line as Save sends it. A Follow paths leg with no path goes as freehand, as it's drawn. */
function lineBody(d: Drawing): Pick<DrawnTrackBody, 'points' | 'legs'> {
  return {
    points: d.points.map((p) => ({ lat: p.lat, lon: p.lng })),
    legs: d.legs.map((leg): DrawnTrackBody['legs'][number] => {
      if (leg.mode !== 'paths' || !leg.path) return { mode: 'freehand' };
      return { mode: 'paths', path: leg.path.map(([lon, lat]) => [lon, lat]) as unknown as SentPath };
    }),
  };
}

/** What Save sends for a plan, its id made as a track's is. */
export function planBody(d: Drawing, form: DrawForm): PlanBody {
  const body = { name: form.name.trim(), track_type: d.trackType, ...lineBody(d) };
  return { external_id: contentId(JSON.stringify(body)), ...body };
}

/**
 * What Save sends for a track. The id is made from the rest, so sending the same drawing again after
 * a lost answer is the same track, and one changed in between is a track of its own.
 */
export function drawnTrackBody(d: Drawing, form: DrawForm): DrawnTrackBody {
  const name = form.name.trim();
  const body = {
    date: form.date,
    track_type: d.trackType,
    ...(name && { name }),
    ...lineBody(d),
  };
  return { external_id: contentId(JSON.stringify(body)), ...body };
}
