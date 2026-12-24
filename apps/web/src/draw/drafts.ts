import { contentId } from './contentId.ts';
import type { Drawing, Leg, LegMode, LngLat, Miss } from './drawing.ts';

/**
 * An unsaved drawing kept in the browser (useDraw.ts), so a reload, a crash or a sign-up doesn't
 * lose it: one per account, kept until Save or Discard. The demo's carries over to the first
 * real account that opens Draw in the same browser without a draft of its own, which is how a
 * drawing made in the demo survives Sign up to save.
 */

export interface DrawForm {
  date: string;
  time: string;
  endTime: string;
  name: string;
}

export interface Draft {
  drawing: Drawing;
  nextMode: LegMode;
  form: DrawForm;
}

export const EMPTY_FORM: DrawForm = { date: '', time: '', endTime: '', name: '' };

const PREFIX = 'hmt_draw_draft:';
export const DEMO_ACCOUNT = 'demo';

/** The account's email is hashed: a shared computer's storage shouldn't list who drew there. */
export function draftKey(account: string): string {
  return PREFIX + (account === DEMO_ACCOUNT ? account : contentId(account.trim().toLowerCase()));
}

/** Whether there is anything worth keeping: a point. */
export function worthKeeping(draft: Draft): boolean {
  return draft.drawing.points.length > 0;
}

/** Which stored draft an account opening Draw gets back: its own, else the demo's (which the
 *  caller then removes). The demo itself never takes another's. */
export function draftToRestore(account: string, own: Draft | null, demo: Draft | null): { draft: Draft; fromDemo: boolean } | null {
  if (own) return { draft: own, fromDemo: false };
  if (account !== DEMO_ACCOUNT && demo) return { draft: demo, fromDemo: true };
  return null;
}

export function serializeDraft(draft: Draft): string {
  return JSON.stringify({ v: 1, ...draft });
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
  if (typeof trackType !== 'string' || !isMode(raw.nextMode)) return null;
  const { date, time, endTime, name } = raw.form;
  if (![date, time, endTime, name].every((v) => typeof v === 'string')) return null;
  return {
    drawing: { points, legs, trackType },
    nextMode: raw.nextMode,
    form: { date, time, endTime, name } as DrawForm,
  };
}

function isRecord(v: unknown): v is Record<string, unknown> {
  return typeof v === 'object' && v !== null && !Array.isArray(v);
}

function isMode(v: unknown): v is LegMode {
  return v === 'paths' || v === 'freehand';
}

function isLeg(v: unknown): v is Leg {
  if (!isRecord(v)) return false;
  if (v.mode !== 'paths') return v.mode === 'freehand' || v.mode === 'gap';
  return (v.miss === null || MISSES.includes(v.miss as Miss)) && (v.path === null || (Array.isArray(v.path) && v.path.length >= 2 && v.path.every(isPosition)));
}

const MISSES: readonly Miss[] = ['no_path', 'too_long', 'unavailable', 'limited'];

function isPosition(v: unknown): boolean {
  return Array.isArray(v) && v.length === 2 && isLngLat({ lng: v[0], lat: v[1] });
}

function isLngLat(v: unknown): v is LngLat {
  return isRecord(v) && typeof v.lng === 'number' && typeof v.lat === 'number' && Math.abs(v.lat) <= 90 && Math.abs(v.lng) <= 180;
}
