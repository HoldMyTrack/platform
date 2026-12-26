import { draftKey, draftOrder, isDraft, parseDraft, serializeDraft, worthKeeping, DEMO_ACCOUNT, type Draft } from './drafts.ts';

/**
 * Drafts in local storage, and which tab has which (drafts.ts). A tab holds a Web Lock named by
 * its draft's key while Draw is open, so another tab passes that draft over. The browser frees the
 * lock with the tab, crashed or not, so what a lost tab held can be claimed again.
 */

export interface DraftClaim {
  key: string;
  /** What was stored, or null for a new drawing. */
  draft: Draft | null;
  release: () => void;
}

/** The draft this tab had last, which a reload brings back over a newer one. */
const TAB_KEY = 'hmt_draw_tab';

// One claim at a time, each after the last release: a claim made as the tab lets go of a draft
// (React's strict mode opens twice) would find it still held and start empty.
let turn: Promise<unknown> = Promise.resolve();

/** The draft for a tab opening Draw, held until released; null once `signal` aborts. With
 *  `planId` the tab opens on that saved plan: only a draft of it is brought back, and the others wait. */
export function claimDraft(account: string, signal: AbortSignal, planId: string | null = null): Promise<DraftClaim | null> {
  const claim = turn.then(() => takeDraft(account, signal, planId));
  turn = claim.catch(() => {});
  return claim;
}

async function takeDraft(account: string, signal: AbortSignal, planId: string | null): Promise<DraftClaim | null> {
  const wanted = (key: string): Draft | null => {
    const draft = parseDraft(read('localStorage', key));
    return draft && (planId === null || draft.form.planId === planId) ? draft : null;
  };
  const stored = draftKeys().flatMap((key) => {
    const draft = wanted(key);
    return draft ? [{ key, at: draft.at }] : [];
  });
  for (const key of draftOrder(account, stored, read('sessionStorage', TAB_KEY))) {
    const free = await lock(key);
    if (!free) continue;
    // Read under the lock: the tab that had it may have saved or changed it since.
    const draft = signal.aborted ? null : wanted(key);
    if (draft && (account === DEMO_ACCOUNT || !isDraft(DEMO_ACCOUNT, key))) return claimed(key, draft, free);
    if (draft) {
      const claim = await newDraft(account, draft);
      storeDraft(claim.key, draft);
      remove(key);
      await free();
      return claim;
    }
    await free();
    if (signal.aborted) return null;
  }
  return signal.aborted ? null : newDraft(account, null);
}

async function newDraft(account: string, draft: Draft | null): Promise<DraftClaim> {
  const key = draftKey(account, `${Date.now().toString(36)}${Math.random().toString(36).slice(2, 10)}`);
  return claimed(key, draft, (await lock(key)) ?? noLock);
}

function claimed(key: string, draft: Draft | null, free: Free): DraftClaim {
  write('sessionStorage', TAB_KEY, key);
  return {
    key,
    draft,
    release: () => {
      const freed = free();
      turn = turn.then(() => freed);
    },
  };
}

/** Keeps the draft, or drops it once there is nothing drawn. */
export function storeDraft(key: string, draft: Draft): void {
  if (worthKeeping(draft)) write('localStorage', key, serializeDraft(draft));
  else remove(key);
}

export function dropDraft(key: string): void {
  remove(key);
}

/** Drops every draft of a plan just saved or deleted but one open in another tab: brought back
 *  later, an older one would be saved over the plan. */
export function dropPlanDrafts(account: string, planId: string): void {
  const dropped = turn.then(async () => {
    for (const key of draftKeys()) {
      if (!isDraft(account, key) || parseDraft(read('localStorage', key))?.form.planId !== planId) continue;
      const free = await lock(key);
      if (!free) continue;
      remove(key);
      await free();
    }
  });
  turn = dropped.catch(() => {});
}

type Free = () => Promise<void>;
const noLock: Free = () => Promise.resolve();

/** Null when another tab holds it. Without Web Locks (a page not on HTTPS) every draft is free. */
function lock(key: string): Promise<Free | null> {
  if (!('locks' in navigator)) return Promise.resolve(noLock);
  return new Promise((resolve) => {
    let letGo = () => {};
    const held = new Promise<void>((done) => {
      letGo = done;
    });
    const freed: Promise<unknown> = navigator.locks.request(key, { ifAvailable: true }, (got) => {
      if (!got) return resolve(null);
      resolve(async () => {
        letGo();
        await freed;
      });
      return held;
    });
    freed.catch(() => resolve(noLock));
  });
}

function draftKeys(): string[] {
  try {
    return Object.keys(window.localStorage);
  } catch {
    return [];
  }
}

// Storage can be full, or refused in a private window: a draft is a convenience, never an error.
type Area = 'localStorage' | 'sessionStorage';

function read(area: Area, key: string): string | null {
  try {
    return window[area].getItem(key);
  } catch {
    return null;
  }
}

function write(area: Area, key: string, value: string): void {
  try {
    window[area].setItem(key, value);
  } catch {
    // Kept in memory only.
  }
}

function remove(key: string): void {
  try {
    window.localStorage.removeItem(key);
  } catch {
    // Nothing to remove.
  }
}
