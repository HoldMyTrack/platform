import { apiFetch, errorMessageFromResponse, getJson, jsonBody, SAVE_TIMEOUT_MS, type RequestJson, type Schema } from '../api.ts';
import { deleteDone } from '../apiError.ts';
import { attachmentName } from '../attachmentName.ts';
import { t } from '../i18n/index.ts';

/** `/v2/plans`: routes drawn before the journey (`SPEC.md` FR-18). */

export interface Plan {
  id: string;
  name: string;
  trackType: string;
  distanceMeters: number;
  /** The server's `updated_at`, only ever compared as it came. */
  savedAt: string;
  /** The lines to draw, `[lon, lat]` positions per stretch, longitudes running on past ±180. */
  route: readonly (readonly (readonly [number, number])[])[];
}

/** What a plan was drawn as, to open it again. */
export type PlanDrawing = Pick<Schema<'PlanWithDrawing'>, 'points' | 'legs'>;

export type PlanBody = RequestJson<'/plans', 'post'>;

function toPlan(b: Schema<'Plan'>): Plan {
  return { id: b.id, name: b.name, trackType: b.track_type, distanceMeters: b.distance_meters, savedAt: b.updated_at, route: b.route as unknown as Plan['route'] };
}

/** `GET /v2/plans`, newest first. */
export async function listPlans(signal?: AbortSignal): Promise<Plan[]> {
  return (await getJson<Schema<'Plan'>[]>('/plans', signal)).map(toPlan);
}

/** `GET /v2/plans/{id}`. */
export async function getPlan(id: string): Promise<{ plan: Plan; drawing: PlanDrawing }> {
  const body = await getJson<Schema<'PlanWithDrawing'>>(`/plans/${encodeURIComponent(id)}`, undefined, () => new Error(t('plans.gone')));
  return { plan: toPlan(body), drawing: { points: body.points, legs: body.legs } };
}

/** The saved plan a drawing changes, and the version it was opened at: null to save over any. */
export interface PlanBase {
  id: string;
  savedAt: string | null;
}

/** Saves a drawing over the plan `base`, or as a new one for null; one deleted meanwhile is made
 *  anew, so what was drawn isn't lost. Saves nothing and answers 'changed' when the plan was saved
 *  after `base`. Throws with the server's reason. */
export async function savePlan(base: PlanBase | null, plan: PlanBody): Promise<Plan | 'changed'> {
  const { external_id, ...change } = plan;
  if (base) {
    const body = { ...change, ...(base.savedAt !== null && { base_updated_at: base.savedAt }) };
    const res = await send(`/plans/${encodeURIComponent(base.id)}`, 'PATCH', jsonBody<'/plans/{id}', 'patch'>(body));
    if (res.status === 412) return 'changed';
    if (res.status !== 404) return planFrom(res);
  }
  return planFrom(await send('/plans', 'POST', jsonBody<'/plans', 'post'>({ external_id, ...change })));
}

async function send(path: string, method: 'POST' | 'PATCH', body: string): Promise<Response> {
  try {
    return await apiFetch(path, { method, headers: { 'Content-Type': 'application/json' }, body, signal: AbortSignal.timeout(SAVE_TIMEOUT_MS) });
  } catch {
    throw new Error(t('common.network_error'));
  }
}

async function planFrom(res: Response): Promise<Plan> {
  if (!res.ok) throw new Error(await errorMessageFromResponse(res, t('common.request_failed', { status: res.status })));
  return toPlan((await res.json()) as Schema<'Plan'>);
}

/** `DELETE /v2/plans/{id}`. */
export async function deletePlan(id: string): Promise<void> {
  const res = await apiFetch(`/plans/${encodeURIComponent(id)}`, { method: 'DELETE' });
  if (!deleteDone(res.status)) throw new Error(await errorMessageFromResponse(res, t('common.request_failed', { status: res.status })));
}

/** `GET /v2/plans/{id}/gpx`, with the name the server gives the file. */
export async function downloadPlanGpx(id: string): Promise<{ blob: Blob; name: string }> {
  const res = await apiFetch(`/plans/${encodeURIComponent(id)}/gpx`);
  if (res.status === 404) throw new Error(t('plans.gone'));
  if (!res.ok) throw new Error(await errorMessageFromResponse(res, t('common.request_failed', { status: res.status })));
  return { blob: await res.blob(), name: attachmentName(res.headers.get('Content-Disposition')) };
}
