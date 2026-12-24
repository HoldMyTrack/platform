import { useCallback, useEffect, useReducer, useState, type Dispatch, type SetStateAction } from 'react';
import { isPlainClick } from '../ui/tour/tourRules.ts';
import { leaveForSignIn, saveDrawnTrack, sessionEnded } from '../api.ts';
import { claimDraft, dropDraft, storeDraft } from './draftStore.ts';
import { DELETED_ACCOUNT_KEY, DEMO_ACCOUNT, EMPTY_FORM, type DrawForm } from './drafts.ts';
import { drawReducer, initialDrawState, type DrawAction, type DrawState } from './drawing.ts';
import { drawnTrackBody } from './saving.ts';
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
  /** Where Save stands: the drawing holds still while it's `sending`, and `saved` lasts until the
   *  next drawing has a point. */
  saving: SaveState;
  save: () => void;
  /** Closes, throwing the drawing and its draft away; DrawPanel asks first when it has points. */
  close: () => void;
}

export type SaveState = { stage: 'idle' } | { stage: 'sending' } | { stage: 'saved' } | { stage: 'failed'; message: string };

const IDLE: SaveState = { stage: 'idle' };

// The header hides Draw at this width and below (header.css), and `/?draw` opens the plain map there.
const PHONE_WIDTH = '(max-width: 768px)';
const SHOW_TRACKS_KEY = 'hmt_draw_show_tracks';

/**
 * Whether Draw is open, the drawing and its form. It opens from the header's Draw link
 * (`[data-draw-start]`, templates/header.html): a plain click on the map page opens it in place,
 * and every other page follows the link to `/?draw` (`requested`). While open, the link is marked
 * as the page, the drawing is kept as this tab's draft (drafts.ts) and leaving the page with points asks
 * first, except in the demo.
 */
export function useDraw({ requested, blocked, isDemo }: { requested: boolean; blocked: boolean; isDemo: boolean }): DrawSession {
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

  useEffect(() => {
    const onClick = (event: MouseEvent) => {
      const link = (event.target as Element | null)?.closest?.('[data-draw-start]');
      if (!link || !isPlainClick(event)) return;
      event.preventDefault();
      if (!blocked && !onPhone()) setOpen(true);
    };
    document.addEventListener('click', onClick);
    return () => document.removeEventListener('click', onClick);
  }, [blocked]);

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
    void claimDraft(account, closing.signal).then((claim) => {
      if (!claim) return;
      if (closing.signal.aborted) return claim.release();
      release = claim.release;
      setKept(claim.key);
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
  }, [open, account, snaps]);

  useEffect(() => {
    if (open && kept) storeDraft(kept, { drawing: state.drawing, nextMode: state.nextMode, nextKind: state.nextKind, form, snaps: snaps.current, at: Date.now() });
  }, [open, kept, state.drawing, state.nextMode, state.nextKind, form, snaps]);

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
  const hasPoints = state.drawing.points.length > 0;
  const warnOnLeave = hasPoints && account !== DEMO_ACCOUNT;
  useEffect(() => {
    if (!open || !warnOnLeave) return;
    // On the way to sign-in there is nothing to stay for: no request is answered, and the draft waits.
    const onLeave = (event: BeforeUnloadEvent) => {
      if (!sessionEnded()) event.preventDefault();
    };
    window.addEventListener('beforeunload', onLeave);
    return () => window.removeEventListener('beforeunload', onLeave);
  }, [open, warnOnLeave]);

  const save = () => {
    if (saving.stage === 'sending') return;
    setSaving({ stage: 'sending' });
    saveDrawnTrack(drawnTrackBody(state.drawing, form)).then(
      () => {
        setSaving({ stage: 'saved' });
        setRestored(false);
        setForm({ ...EMPTY_FORM, date: form.date });
        dispatch({ type: 'reset', trackType: state.drawing.trackType });
        tools.pick('paths');
        window.dispatchEvent(new Event('hmt:import-sent'));
      },
      (err: unknown) => setSaving({ stage: 'failed', message: err instanceof Error ? err.message : String(err) }),
    );
  };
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
    dispatch({ type: 'reset' });
    setSaving(IDLE);
  }, [kept]);

  return { open, state, dispatch, tools, form, setForm, showTracks, setShowTracks, restored, saving, save, close };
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
