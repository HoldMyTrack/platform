import type { DrawnTrackBody } from '../api.ts';
import type { MessageKey } from '../i18n/en.ts';
import { contentId } from './contentId.ts';
import type { DrawForm } from './drafts.ts';
import { hasLine, pathAsks, type Drawing } from './drawing.ts';

type SentPath = NonNullable<DrawnTrackBody['legs'][number]['path']>;

/** The first day a track can be on (`SPEC.md` FR-3.1). */
export const FIRST_DAY = '1970-01-01';

/** Why Save can't send the drawing yet, or null. `today` is the account's; `previewing`, that
 *  the map shows a change not applied, which Save would leave out. */
export function saveBlocker(d: Drawing, form: DrawForm, today: string, previewing: boolean): MessageKey | null {
  if (!hasLine(d)) return 'draw.save_needs_line';
  if (previewing) return 'draw.save_needs_apply';
  if (pathAsks(d).length > 0) return 'draw.finding_paths';
  if (form.date === '') return 'draw.save_needs_date';
  // A typed date gets past the field's own min and max.
  if (form.date < FIRST_DAY || form.date > today) return 'draw.save_date_range';
  return null;
}

/**
 * What Save sends. A Follow paths leg with no path goes as freehand, as it's drawn. The id is made
 * from the rest, so sending the same drawing again after a lost answer is the same track, and one
 * changed in between is a track of its own.
 */
export function drawnTrackBody(d: Drawing, form: DrawForm): DrawnTrackBody {
  const name = form.name.trim();
  const body = {
    date: form.date,
    track_type: d.trackType,
    ...(name && { name }),
    points: d.points.map((p) => ({ lat: p.lat, lon: p.lng })),
    legs: d.legs.map((leg): DrawnTrackBody['legs'][number] => {
      if (leg.mode !== 'paths') return { mode: leg.mode };
      if (!leg.path) return { mode: 'freehand' };
      return { mode: 'paths', path: leg.path.map(([lon, lat]) => [lon, lat]) as unknown as SentPath };
    }),
  };
  return { external_id: contentId(JSON.stringify(body)), ...body };
}
