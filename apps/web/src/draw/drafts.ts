import type { Drawing, Leg, LegMode, LngLat, Miss, Snaps } from './drawing.ts';

/**
 * An unsaved drawing kept in the browser, so a reload, a crash or a sign-up doesn't lose it. Each
 * tab with Draw open has its own (draftStore.ts), kept until Save or Discard; one whose tab is gone
 * comes back the next time Draw opens. The demo's carries over to the first real account that opens
 * Draw in the same browser with none of its own to bring back, which is how a drawing made in the
 * demo survives Sign up to save.
 */

export interface DrawForm {
  /** What the drawing is saved as: a journey made, or a route to take (`SPEC.md` FR-18). */
  saveAs: 'track' | 'plan';
  /** The saved plan it changes, or null for a new one. */
  planId: string | null;
  /** That plan's `updated_at` when it was opened: a later one means it was saved since. */
  planSavedAt: string | null;
  /** A track's alone, kept while the drawing is to be a plan. */
  date: string;
  name: string;
}

export interface Draft {
  drawing: Drawing;
  nextMode: LegMode;
  nextKind: string;
  form: DrawForm;
  /** Of its points, for the legs still to be looked up when it comes back at another zoom. */
  snaps: Snaps;
  /** When it last changed, in ms. */
  at: number;
}

export const EMPTY_FORM: DrawForm = { saveAs: 'track', planId: null, planSavedAt: null, date: '', name: '' };

const PREFIX = 'hmt_draw_draft:';
export const DEMO_ACCOUNT = 'demo';

/** static/header.js sets this to a deleted account and removes it at once, which tells the other tabs. */
export const DELETED_ACCOUNT_KEY = 'hmt_deleted_account';

/** `account` is the header's `data-draw-account`, or the demo. static/header.js removes every
 *  draft of an account when it is deleted. */
export function draftKey(account: string, id: string): string {
  return `${PREFIX}${account}:${id}`;
}

export function isDraft(account: string, key: string): boolean {
  return key.startsWith(draftKey(account, ''));
}

/** Whether there is anything worth keeping: a point. */
export function worthKeeping(draft: Draft): boolean {
  return draft.drawing.points.length > 0;
}

/** The stored drafts an account opening Draw may get back, the first one no other tab has being the
 *  one: this tab's last, then the account's own, then the demo's, each newest first. */
export function draftOrder(account: string, stored: readonly { key: string; at: number }[], last: string | null): string[] {
  const rank = (key: string) => (key === last ? 0 : isDraft(account, key) ? 1 : 2);
  return stored
    .filter(({ key }) => isDraft(account, key) || isDraft(DEMO_ACCOUNT, key))
    .sort((a, b) => rank(a.key) - rank(b.key) || b.at - a.at)
    .map(({ key }) => key);
}

/** What Draw is opened for: from the header anything left unsaved, else a new plan or a saved one. */
export type DraftWanted = { for: 'any' } | { for: 'newPlan' } | { for: 'plan'; id: string; savedAt: string };

/** Whether a draft is one Draw was opened for. `outdated` is a change to a plan saved again since,
 *  which saving would undo. */
export function draftFit({ form }: Draft, wanted: DraftWanted): 'fits' | 'other' | 'outdated' {
  if (wanted.for === 'any') return 'fits';
  if (wanted.for === 'newPlan') return form.saveAs === 'plan' && form.planId === null ? 'fits' : 'other';
  if (form.planId !== wanted.id) return 'other';
  return form.planSavedAt === wanted.savedAt ? 'fits' : 'outdated';
}

export function serializeDraft(draft: Draft): string {
  return JSON.stringify({ v: 1, ...draft, snaps: [...draft.snaps] });
}

/** The stored text read back, or null for anything that isn't a whole draft of this version. */
export function parseDraft(text: string | null): Draft | null {
  if (text === null) return null;
  let raw: unknown;
  try {
    raw = JSON.parse(text);
  } catch {
    return null;
  }
  if (!isRecord(raw) || raw.v !== 1 || !isRecord(raw.drawing) || !isRecord(raw.form)) return null;
  const { points, legs, trackType } = raw.drawing;
  if (!Array.isArray(points) || !points.every(isLngLat)) return null;
  if (!Array.isArray(legs) || !legs.every(isLeg) || legs.length !== Math.max(points.length - 1, 0)) return null;
  if (typeof trackType !== 'string' || !isMode(raw.nextMode) || typeof raw.nextKind !== 'string' || typeof raw.at !== 'number') return null;
  if (!Array.isArray(raw.snaps) || !raw.snaps.every(isSnap)) return null;
  // A draft from before plans has only a date and a name.
  const { date, name, saveAs = 'track', planId = null, planSavedAt = null } = raw.form;
  if (![date, name].every((v) => typeof v === 'string')) return null;
  if ((saveAs !== 'track' && saveAs !== 'plan') || ![planId, planSavedAt].every((v) => v === null || typeof v === 'string')) return null;
  return {
    drawing: { points, legs, trackType },
    nextMode: raw.nextMode,
    nextKind: raw.nextKind,
    form: { saveAs, planId, planSavedAt, date, name } as DrawForm,
    snaps: new Map(raw.snaps),
    at: raw.at,
  };
}

function isRecord(v: unknown): v is Record<string, unknown> {
  return typeof v === 'object' && v !== null && !Array.isArray(v);
}

function isSnap(v: unknown): v is [string, number] {
  return Array.isArray(v) && v.length === 2 && typeof v[0] === 'string' && typeof v[1] === 'number';
}

function isMode(v: unknown): v is LegMode {
  return v === 'paths' || v === 'freehand';
}

function isLeg(v: unknown): v is Leg {
  if (!isRecord(v)) return false;
  if (v.mode !== 'paths') return v.mode === 'freehand';
  return typeof v.kind === 'string' && (v.miss === null || MISSES.includes(v.miss as Miss)) && (v.path === null || (Array.isArray(v.path) && v.path.length >= 2 && v.path.every(isPosition)));
}

const MISSES: readonly Miss[] = ['no_path', 'too_long', 'unavailable', 'limited'];

function isPosition(v: unknown): boolean {
  return Array.isArray(v) && v.length === 2 && isLngLat({ lng: v[0], lat: v[1] });
}

function isLngLat(v: unknown): v is LngLat {
  return isRecord(v) && typeof v.lng === 'number' && typeof v.lat === 'number' && Math.abs(v.lat) <= 90 && Math.abs(v.lng) <= 180;
}
