import { useCallback, useEffect, useReducer, useRef, useState, type Dispatch, type SetStateAction } from 'react';
import { isPlainClick } from '../ui/tour/tourRules.ts';
import { popUp } from '../ui/popUp.ts';
import { t } from '../i18n/index.ts';
import { useLeaveWarning } from '../ui/useLeaveWarning.ts';
import { leaveForSignIn, saveDrawnTrack } from '../api.ts';
import { savePlan, type Plan } from '../plans/plansApi.ts';
import { claimDraft, dropDraft, dropPlanDrafts, storeDraft } from './draftStore.ts';
import { DELETED_ACCOUNT_KEY, DEMO_ACCOUNT, EMPTY_FORM, type DraftWanted, type DrawForm } from './drafts.ts';
import { drawReducer, initialDrawState, withSnaps, type DrawAction, type Drawing, type DrawState } from './drawing.ts';
import { drawnTrackBody, planBody } from './saving.ts';
import { useDrawTool, type ToolSession } from './useDrawTool.ts';

export interface DrawSession {
  open: boolean;
  state: DrawState;
  dispatch: Dispatch<DrawAction>;
  tools: ToolSession;
  form: DrawForm;
  setForm: Dispatch<SetStateAction<DrawForm>>;
  /** "Show my tracks": the account's tracks faded under the drawing, or hidden. */
  showTracks: boolean;
  setShowTracks: (shown: boolean) => void;
  /** A draft was brought back when Draw opened, from this account or the demo. */
  restored: boolean;
  /** Where Save stands: `changed` is a plan saved somewhere else since it was opened, and nothing saved over it. The drawing holds still while it's `sending`, and `saved` lasts until the
   *  next drawing has a point. */
  saving: SaveState;
  /** A saved track leaves Draw open for the next one; a saved plan closes it and goes to
   *  `onPlanSaved` with the id it was opened by, which a plan deleted meanwhile doesn't keep. After `changed`, `over` says what
   *  to do with the plan saved meanwhile. */
  save: (onPlanSaved: OnPlanSaved, over?: 'replace' | 'keep') => void;
  /** Something would be lost by closing: points drawn, or a saved plan changed. */
  unsaved: boolean;
  /** Closes, throwing the drawing and its draft away; DrawPanel asks first when `unsaved`. */
  close: () => void;
  /** Opens a saved plan to change it, with the change left unsaved in it if there is one. */
  openPlan: (plan: OpenedPlan) => void;
  /** A plan was deleted: its drafts go too. */
  forgetPlan: (id: string) => void;
  /** Opens as the header's Draw does, for a new plan: of the drafts, only one of a new plan comes back. */
  openNewPlan: () => void;
}

export type OnPlanSaved = (plan: Plan, openedId: string | null) => void;

interface OpenedPlan {
  id: string;
  name: string;
  savedAt: string;
  drawing: Drawing;
}

export type SaveState = { stage: 'idle' } | { stage: 'sending' } | { stage: 'saved' } | { stage: 'failed'; message: string } | { stage: 'changed' };

const IDLE: SaveState = { stage: 'idle' };
const ANY_DRAFT: DraftWanted = { for: 'any' };
/** The least the server takes (path-legs.yaml). */
const LEAST_SNAP_M = 250;

// The header hides Draw at this width and below (header.css), and `/?draw` opens the plain map there.
const PHONE_WIDTH = '(max-width: 768px)';
const SHOW_TRACKS_KEY = 'hmt_draw_show_tracks';

/**
 * Whether Draw is open, the drawing and its form. It opens from the header's Draw link
 * (`[data-draw-start]`, templates/header.html): a plain click on the map page opens it in place,
 * and every other page follows the link to `/?draw` (`requested`). Over the editing panel it goes through
 * `leaveEditor`, which opens it once the panel has closed. While open, the link is marked
 * as the page, the drawing is kept as this tab's draft (drafts.ts) and leaving the page with points asks
 * first, except in the demo.
 */
export function useDraw({ requested, leaveEditor, isDemo }: { requested: boolean; leaveEditor: ((then: () => void) => void) | null; isDemo: boolean }): DrawSession {
  // Whose draft it is.
  const [account] = useState(() => (isDemo ? DEMO_ACCOUNT : (document.querySelector('[data-draw-account]')?.getAttribute('data-draw-account') ?? '')));
  const [open, setOpen] = useState(() => requested && !onPhone());
  const [state, dispatch] = useReducer(drawReducer, initialDrawState);
  const tools = useDrawTool(state, dispatch);
  const { snaps } = tools;
  const [form, setForm] = useState<DrawForm>(EMPTY_FORM);
  const [restored, setRestored] = useState(false);
  const [showTracks, setShowTracksState] = useState(() => readStored(SHOW_TRACKS_KEY) !== 'off');
  const setShowTracks = useCallback((shown: boolean) => {
    setShowTracksState(shown);
    writeStored(SHOW_TRACKS_KEY, shown ? 'on' : 'off');
  }, []);
  // The draft this tab holds. Nothing is written until it is in the state, or opening would erase it.
  const [kept, setKept] = useState<string | null>(null);
  const [saving, setSaving] = useState<SaveState>(IDLE);
  // The saved plan as it was opened from the Plans tab.
  const [opened, setOpened] = useState<OpenedPlan | null>(null);
  const [wanted, setWanted] = useState<DraftWanted>(ANY_DRAFT);

  const hasPoints = state.drawing.points.length > 0;
  const unsaved = opened && !restored ? state.drawing !== opened.drawing || form.name !== opened.name : hasPoints || form.planId !== null;

  useEffect(() => {
    const onClick = (event: MouseEvent) => {
      const link = (event.target as Element | null)?.closest?.('[data-draw-start]');
      if (!link || !isPlainClick(event)) return;
      event.preventDefault();
      if (onPhone()) return;
      if (leaveEditor) leaveEditor(() => setOpen(true));
      else setOpen(true);
    };
    document.addEventListener('click', onClick);
    return () => document.removeEventListener('click', onClick);
  }, [leaveEditor]);

  useEffect(() => {
    const link = document.querySelector('[data-draw-start]');
    if (!link || !open) return;
    link.setAttribute('aria-current', 'page');
    return () => link.removeAttribute('aria-current');
  }, [open]);

  useEffect(() => {
    if (!open) return;
    const closing = new AbortController();
    let release: (() => void) | undefined;
    void claimDraft(account, closing.signal, wanted).then((claim) => {
      if (!claim) return;
      if (closing.signal.aborted) return claim.release();
      release = claim.release;
      setKept(claim.key);
      if (claim.outdated) popUp(t('draw.outdated'));
      if (!claim.draft) return;
      snaps.current = claim.draft.snaps;
      dispatch({ type: 'restore', drawing: claim.draft.drawing, nextMode: claim.draft.nextMode, nextKind: claim.draft.nextKind });
      setForm(claim.draft.form);
      setRestored(true);
    });
    return () => {
      closing.abort();
      release?.();
      setKept(null);
    };
  }, [open, account, snaps, wanted]);

  useEffect(() => {
    if (!open || !kept) return;
    // Not a plan opened and left as it was: there is nothing to bring back.
    if (!unsaved) dropDraft(kept);
    else storeDraft(kept, { drawing: state.drawing, nextMode: state.nextMode, nextKind: state.nextKind, form, snaps: snaps.current, at: Date.now() });
  }, [open, kept, unsaved, state.drawing, state.nextMode, state.nextKind, form, snaps]);

  // The account deleted in another tab: this one's drawing goes too, before a change stores it again.
  useEffect(() => {
    const onStorage = (event: StorageEvent) => {
      if (event.key !== DELETED_ACCOUNT_KEY || event.newValue !== account) return;
      if (kept) dropDraft(kept);
      setKept(null);
      leaveForSignIn();
    };
    window.addEventListener('storage', onStorage);
    return () => window.removeEventListener('storage', onStorage);
  }, [account, kept]);

  // Not in the demo: its draft waits for the account signed up next, which Sign up to save leaves for.
  useLeaveWarning(open && unsaved && account !== DEMO_ACCOUNT);

  const save = (onPlanSaved: OnPlanSaved, over?: 'replace' | 'keep') => {
    if (saving.stage === 'sending') return;
    setSaving({ stage: 'sending' });
    const failed = (err: unknown) => setSaving({ stage: 'failed', message: err instanceof Error ? err.message : String(err) });
    if (form.saveAs === 'plan') {
      const base = form.planId === null || over === 'keep' ? null : { id: form.planId, savedAt: over === 'replace' ? null : form.planSavedAt };
      savePlan(base, planBody(state.drawing, form)).then((plan) => {
        if (plan === 'changed') return setSaving({ stage: 'changed' });
        close();
        if (form.planId !== null) dropPlanDrafts(account, form.planId);
        onPlanSaved(plan, base?.id ?? null);
      }, failed);
      return;
    }
    saveDrawnTrack(drawnTrackBody(state.drawing, form)).then(
      () => {
        setSaving({ stage: 'saved' });
        setRestored(false);
        setForm({ ...EMPTY_FORM, date: form.date });
        dispatch({ type: 'reset', trackType: state.drawing.trackType });
        tools.pick('paths');
        window.dispatchEvent(new Event('hmt:import-sent'));
      },
      failed,
    );
  };
  // Cleared, a drawing brought back is gone: the next one is new.
  useEffect(() => {
    if (!hasPoints) setRestored(false);
  }, [hasPoints]);
  // A message about the last Save goes once the drawing it was about has changed.
  useEffect(() => {
    if (hasPoints) setSaving((s) => (s.stage === 'saved' ? IDLE : s));
  }, [hasPoints]);
  useEffect(() => setSaving((s) => (s.stage === 'failed' ? IDLE : s)), [state.drawing, form]);

  const close = useCallback(() => {
    if (kept) dropDraft(kept);
    setOpen(false);
    setRestored(false);
    setForm(EMPTY_FORM);
    setOpened(null);
    setWanted(ANY_DRAFT);
    dispatch({ type: 'reset' });
    setSaving(IDLE);
  }, [kept]);

  const openRef = useRef(open);
  openRef.current = open;
  const openPlan = useCallback((plan: OpenedPlan) => {
    // Draw can have been opened from the header while the plan was being read.
    if (openRef.current || onPhone()) return;
    // Not the map's snap: it is still where it was, maybe far out, before Draw flies to the plan.
    snaps.current = withSnaps(new Map(), plan.drawing.points, LEAST_SNAP_M);
    dispatch({ type: 'restore', drawing: plan.drawing, nextMode: initialDrawState.nextMode, nextKind: initialDrawState.nextKind });
    setForm({ ...EMPTY_FORM, saveAs: 'plan', planId: plan.id, planSavedAt: plan.savedAt, name: plan.name });
    setOpened(plan);
    setWanted({ for: 'plan', id: plan.id, savedAt: plan.savedAt });
    setOpen(true);
  }, [snaps]);
  const forgetPlan = useCallback((id: string) => dropPlanDrafts(account, id), [account]);
  const openNewPlan = useCallback(() => {
    if (openRef.current || onPhone()) return;
    setForm({ ...EMPTY_FORM, saveAs: 'plan' });
    setWanted({ for: 'newPlan' });
    setOpen(true);
  }, []);

  return { open, state, dispatch, tools, form, setForm, showTracks, setShowTracks, restored, saving, save, unsaved, close, openPlan, forgetPlan, openNewPlan };
}

function onPhone(): boolean {
  return window.matchMedia(PHONE_WIDTH).matches;
}

// Storage can be refused in a private window: "Show my tracks" then starts on.
function readStored(key: string): string | null {
  try {
    return window.localStorage.getItem(key);
  } catch {
    return null;
  }
}

function writeStored(key: string, value: string): void {
  try {
    window.localStorage.setItem(key, value);
  } catch {
    // Kept in memory only.
  }
}
