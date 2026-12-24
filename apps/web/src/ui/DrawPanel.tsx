import { useState, type ChangeEvent } from 'react';
import { Info, X } from 'lucide-react';
import type { DrawSession } from '../draw/useDraw.ts';
import type { DrawForm } from '../draw/drafts.ts';
import { drawingMeters, misses, straightLegs, transient, type Miss } from '../draw/drawing.ts';
import { endsNextDay, FIRST_DAY, saveBlocker } from '../draw/saving.ts';
import { MAX_TRACK_NAME_LEN, MAX_TRACK_TYPE_LEN } from '../limits.ts';
import { ConfirmDialog } from './ConfirmDialog.tsx';
import { DrawTools } from './DrawTools.tsx';
import { TrackTypePicker } from './TrackTypePicker.tsx';
import type { TypeFacet } from './trackFacets.ts';
import { formatDistance } from './format.ts';
import { useUnitSystem } from './units.ts';
import type { MessageKey } from '../i18n/en.ts';
import { t, tn } from '../i18n/index.ts';

const MISS: Record<Miss, MessageKey> = {
  no_path: 'draw.miss.no_path',
  too_long: 'draw.miss.too_long',
  unavailable: 'draw.miss.unavailable',
  limited: 'draw.miss.limited',
};

interface DrawPanelProps {
  session: DrawSession;
  /** The account's types, for the Type picker, as the Edit window lists them. */
  facets: TypeFacet[];
  /** The account's today: the latest day a journey can be on. */
  today: string;
  /** The demo draws but can't save: Sign up to save takes Save's place, and the draft waits for the new account. */
  isDemo: boolean;
}

/**
 * Draw's panel, in place of the Tracks panel while Draw is open (useDraw.ts): the drawing's length,
 * the tools that shape it (DrawTools.tsx), when it was and what kind, and Save, after which a new
 * drawing starts on the same day and type.
 */
export function DrawPanel({ session, facets, today, isDemo }: DrawPanelProps) {
  const unitSystem = useUnitSystem();
  const { state, dispatch, form, setForm, restored, saving, close: discard } = session;
  const sending = saving.stage === 'sending';
  const [confirmClose, setConfirmClose] = useState(false);

  const { drawing } = state;
  const straight = straightLegs(drawing);
  const missed = misses(session.tools.preview ?? drawing);
  const blocker = saveBlocker(drawing, form, today, session.tools.preview !== null);
  const set = (field: keyof DrawForm) => (e: ChangeEvent<HTMLInputElement>) => setForm((f) => ({ ...f, [field]: e.target.value }));

  const close = () => (drawing.points.length > 0 ? setConfirmClose(true) : discard());
  const footnote = isDemo
    ? t('draw.demo_note')
    : saving.stage === 'failed'
      ? saving.message
      : saving.stage === 'saved' && drawing.points.length === 0
        ? t('draw.saved')
        : blocker && t(blocker);

  return (
    <aside className="draw-panel" aria-labelledby="draw-panel-title">
      <div className="draw-panel__head">
        <h2 id="draw-panel-title" className="draw-panel__title">{t('draw.title')}</h2>
        <button type="button" className="draw-panel__close" aria-label={t('draw.close')} title={t('draw.close')} disabled={sending} onClick={close}>
          <X size={18} aria-hidden="true" />
        </button>
      </div>

      <div className="draw-panel__body" inert={sending}>
        <p className="draw-panel__intro">{t('draw.intro')}</p>
        {restored && drawing.points.length > 0 && (
          <p className="draw-panel__note" role="status">
            <Info size={16} aria-hidden="true" />
            <span>{t('draw.restored')}</span>
          </p>
        )}

        <div className="draw-panel__stats">
          <span className="draw-panel__distance">{formatDistance(drawingMeters(drawing), unitSystem)}</span>
          <span className="draw-panel__counts">
            {tn('draw.points', drawing.points.length)}
            {straight > 0 && ` · ${tn('draw.straight_legs', straight)}`}
          </span>
        </div>

        {/* Beside the count of straight legs, not down by the tools: it is why they are straight. */}
        {missed.length > 0 && (
          <div className="draw-panel__note" role="status">
            <Info size={16} aria-hidden="true" />
            <div className="draw-panel__missed">
              {missed.map((miss) => <p key={miss}>{(miss === 'too_long' && session.tools.tooLong) || t(MISS[miss])}</p>)}
              {missed.some(transient) && (
                <button type="button" className="draw-tools__retry" onClick={session.tools.retryPaths}>{t('draw.retry_paths')}</button>
              )}
            </div>
          </div>
        )}

        <label className="draw-panel__switch">
          <input type="checkbox" checked={session.showTracks} onChange={(e) => session.setShowTracks(e.target.checked)} />
          <span>{t('draw.show_tracks')}</span>
        </label>

        <DrawTools state={state} dispatch={dispatch} tools={session.tools} />

        <h3 className="draw-panel__section">{t('draw.details_title')}</h3>
        <label className="draw-field">
          <span className="draw-field__label">{t('draw.date')}</span>
          <input type="date" className="draw-field__input" value={form.date} min={FIRST_DAY} max={today} onChange={set('date')} />
        </label>
        <div className="draw-field">
          <div className="draw-panel__row">
            <label className="draw-field">
              <span className="draw-field__label">{t('draw.time')}</span>
              <input type="time" className="draw-field__input" value={form.time} onChange={set('time')} />
            </label>
            <label className="draw-field">
              <span className="draw-field__label">{t('draw.end_time')}</span>
              <input type="time" className="draw-field__input" value={form.endTime} onChange={set('endTime')} />
            </label>
          </div>
          <span className="draw-field__hint">
            {t('draw.time_hint')}
            {endsNextDay(form.time, form.endTime) && ` ${t('draw.next_day')}`}
          </span>
        </div>

        <div className="draw-field">
          <span className="draw-field__label" id="draw-type-label">{t('draw.type')}</span>
          <TrackTypePicker
            value={drawing.trackType}
            onChange={(trackType) => dispatch({ type: 'retype', trackType })}
            known={facets}
            labelledBy="draw-type-label"
            maxLength={MAX_TRACK_TYPE_LEN}
          />
          <span className="draw-field__hint">{t('draw.type_hint')}</span>
        </div>

        <label className="draw-field">
          <span className="draw-field__label">{t('draw.name')}</span>
          <input className="draw-field__input" value={form.name} maxLength={MAX_TRACK_NAME_LEN} placeholder={t('draw.optional')} onChange={set('name')} />
        </label>

        <p className="draw-panel__note">
          <Info size={16} aria-hidden="true" />
          <span>{t('draw.no_pace')}</span>
        </p>
      </div>

      <div className="draw-panel__actions">
        {isDemo ? (
          <a className="draw-panel__primary draw-panel__primary--wide" href="/signup">
            {t('draw.sign_up_to_save')}
          </a>
        ) : (
          <button type="button" className="draw-panel__primary draw-panel__primary--wide" disabled={blocker !== null || sending} onClick={session.save}>
            {t(sending ? 'draw.saving' : 'draw.save')}
          </button>
        )}
      </div>
      {footnote && <p className={`draw-panel__footnote${saving.stage === 'failed' ? ' draw-panel__footnote--error' : ''}`} role="status">{footnote}</p>}

      {confirmClose && (
        <ConfirmDialog
          title={t('draw.discard_title')}
          message={t('draw.discard_message')}
          confirmLabel={t('draw.discard')}
          onConfirm={async () => discard()}
          onClose={() => setConfirmClose(false)}
        />
      )}
    </aside>
  );
}
