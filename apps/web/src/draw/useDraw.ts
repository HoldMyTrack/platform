import { useCallback, useEffect, useReducer, useState, type Dispatch, type SetStateAction } from 'react';
import { isPlainClick } from '../ui/tour/tourRules.ts';
import { saveDrawnTrack } from '../api.ts';
import { DEMO_ACCOUNT, draftKey, draftToRestore, EMPTY_FORM, parseDraft, serializeDraft, worthKeeping, type DrawForm } from './drafts.ts';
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
 * as the page, the drawing is kept as a draft (drafts.ts) and leaving the page with points asks
 * first, except in the demo.
 */
export function useDraw({ requested, blocked, isDemo }: { requested: boolean; blocked: boolean; isDemo: boolean }): DrawSession {
  // Whose draft it is.
  const [account] = useState(() => (isDemo ? DEMO_ACCOUNT : (document.querySelector('[data-draw-account]')?.getAttribute('data-draw-account') ?? '')));
  const [open, setOpen] = useState(() => requested && !onPhone());
  const [state, dispatch] = useReducer(drawReducer, initialDrawState);
  const tools = useDrawTool(state, dispatch);
  const [form, setForm] = useState<DrawForm>(EMPTY_FORM);
  const [restored, setRestored] = useState(false);
  const [showTracks, setShowTracksState] = useState(() => readStored(SHOW_TRACKS_KEY) !== 'off');
  const setShowTracks = useCallback((shown: boolean) => {
    setShowTracksState(shown);
    writeStored(SHOW_TRACKS_KEY, shown ? 'on' : 'off');
  }, []);
  // Nothing is written until the stored draft is in the state, or opening would erase it.
  const [loaded, setLoaded] = useState(false);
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
    if (!open || loaded) return;
    setLoaded(true);
    const pick = draftToRestore(account, parseDraft(readStored(draftKey(account))), parseDraft(readStored(draftKey(DEMO_ACCOUNT))));
    if (!pick) return;
    if (pick.fromDemo) removeStored(draftKey(DEMO_ACCOUNT));
    dispatch({ type: 'restore', drawing: pick.draft.drawing, nextMode: pick.draft.nextMode });
    setForm(pick.draft.form);
    setRestored(true);
  }, [open, loaded, account]);

  useEffect(() => {
    if (!open || !loaded) return;
    const draft = { drawing: state.drawing, nextMode: state.nextMode, form };
    if (worthKeeping(draft)) writeStored(draftKey(account), serializeDraft(draft));
    else removeStored(draftKey(account));
  }, [open, loaded, account, state.drawing, state.nextMode, form]);

  // Not in the demo: its draft waits for the account signed up next, which Sign up to save leaves for.
  const hasPoints = state.drawing.points.length > 0;
  const warnOnLeave = hasPoints && account !== DEMO_ACCOUNT;
  useEffect(() => {
    if (!open || !warnOnLeave) return;
    const onLeave = (event: BeforeUnloadEvent) => event.preventDefault();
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
    removeStored(draftKey(account));
    setOpen(false);
    setRestored(false);
    setForm(EMPTY_FORM);
    dispatch({ type: 'reset' });
    setSaving(IDLE);
    setLoaded(false);
  }, [account]);

  return { open, state, dispatch, tools, form, setForm, showTracks, setShowTracks, restored, saving, save, close };
}

function onPhone(): boolean {
  return window.matchMedia(PHONE_WIDTH).matches;
}

// Storage can be full, or refused in a private window: a draft is a convenience, never an error.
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

function removeStored(key: string): void {
  try {
    window.localStorage.removeItem(key);
  } catch {
    // Nothing to remove.
  }
}
