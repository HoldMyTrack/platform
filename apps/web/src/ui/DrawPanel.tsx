import { useState, type ChangeEvent } from 'react';
import { Flag, Footprints, Info, X } from 'lucide-react';
import type { DrawSession, OnPlanSaved } from '../draw/useDraw.ts';
import type { DrawForm } from '../draw/drafts.ts';
import { drawingMeters, straightLegs, triable } from '../draw/drawing.ts';
import { missText } from '../draw/missText.ts';
import { FIRST_DAY, saveBlocker } from '../draw/saving.ts';
import { MAX_TRACK_NAME_LEN, MAX_TRACK_TYPE_LEN } from '../limits.ts';
import { ConfirmDialog } from './ConfirmDialog.tsx';
import { PathStatus } from './PathStatus.tsx';
import { DrawSteps, DrawTools, KindChoice } from './DrawTools.tsx';
import { TrackTypePicker } from './TrackTypePicker.tsx';
import { useAccountTypes } from './useAccountTypes.ts';
import { formatDistance } from './format.ts';
import { useUnitSystem } from './units.ts';
import { t, tn } from '../i18n/index.ts';

interface DrawPanelProps {
  session: DrawSession;
  /** The account's today: the latest day a journey can be on. */
  today: string;
  /** The demo draws but can't save: Sign up to save takes Save's place, and the draft waits for the new account. */
  isDemo: boolean;
  /** A plan was saved and Draw has closed: the page shows it on the Plans tab. */
  onPlanSaved: OnPlanSaved;
}

/**
 * Draw's panel, in place of the Tracks panel while Draw is open (useDraw.ts): whether it is a
 * journey made or a route to take, what is known of it before it is drawn, its length, the tools
 * that shape it (DrawTools.tsx), and Save. After a track a new drawing starts on the same day and
 * type; after a plan Draw closes. A saved plan opened again stays a plan.
 */
export function DrawPanel({ session, today, isDemo, onPlanSaved }: DrawPanelProps) {
  const unitSystem = useUnitSystem();
  const knownTypes = useAccountTypes();
  const { state, dispatch, form, setForm, restored, saving, close: discard } = session;
  const sending = saving.stage === 'sending';
  const [confirmClose, setConfirmClose] = useState(false);

  const { drawing } = state;
  const plan = form.saveAs === 'plan';
  const editing = form.planId !== null;
  const straight = straightLegs(drawing);
  const missed = triable(drawing);
  const blocker = saveBlocker(drawing, form, today);
  const set = (field: keyof DrawForm) => (e: ChangeEvent<HTMLInputElement>) => setForm((f) => ({ ...f, [field]: e.target.value }));

  const close = () => (session.unsaved ? setConfirmClose(true) : discard());
  const footnote = isDemo
    ? t('draw.demo_note')
    : saving.stage === 'changed'
      ? t('draw.changed')
      : saving.stage === 'failed'
        ? saving.message
        : saving.stage === 'saved' && drawing.points.length === 0
          ? t('draw.saved')
          : // PathStatus says it, once it has taken a moment.
            blocker && blocker !== 'draw.finding_paths' && t(blocker);

  return (
    <aside className="draw-panel" aria-labelledby="draw-panel-title">
      <div className="draw-panel__head">
        <div className="draw-panel__heading">
          <h2 id="draw-panel-title" className="draw-panel__title">{t(editing ? 'draw.title_edit_plan' : plan ? 'draw.title_plan' : 'draw.title')}</h2>
          <PathStatus finding={session.tools.finding} />
        </div>
        <button type="button" className="draw-panel__close" aria-label={t('draw.close')} title={t('draw.close')} disabled={sending} onClick={close}>
          <X size={18} aria-hidden="true" />
        </button>
      </div>

      <div className="draw-panel__body" inert={sending}>
        {restored && (
          <p className="draw-panel__note" role="status">
            <Info size={16} aria-hidden="true" />
            <span>{t('draw.restored')}</span>
          </p>
        )}

        {!editing && (
          <div className="draw-field">
            <span className="draw-field__label" id="draw-save-as-label">{t('draw.save_as')}</span>
            <div className="draw-tools__segmented" role="radiogroup" aria-labelledby="draw-save-as-label">
              <KindChoice icon={Footprints} label={t('draw.save_as.track')} checked={!plan} onClick={() => setForm((f) => ({ ...f, saveAs: 'track' }))} />
              <KindChoice icon={Flag} label={t('draw.save_as.plan')} checked={plan} onClick={() => setForm((f) => ({ ...f, saveAs: 'plan' }))} />
            </div>
          </div>
        )}

        <fieldset className="draw-group">
          <legend className="draw-group__title">{t(plan ? 'draw.group.plan' : 'draw.group.track')}</legend>
          <label className="draw-field">
            <span className="draw-field__label">{t('draw.name')}</span>
            <input className="draw-field__input" value={form.name} maxLength={MAX_TRACK_NAME_LEN} placeholder={plan ? '' : t('draw.optional')} onChange={set('name')} />
          </label>
          {!plan && (
            <label className="draw-field">
              <span className="draw-field__label">{t('draw.date')}</span>
              <input type="date" className="draw-field__input" value={form.date} min={FIRST_DAY} max={today} onChange={set('date')} />
            </label>
          )}
          <div className="draw-field">
            <span className="draw-field__label" id="draw-type-label">{t('draw.type')}</span>
            <TrackTypePicker
              value={drawing.trackType}
              onChange={(trackType) => dispatch({ type: 'retype', trackType })}
              known={knownTypes}
              labelledBy="draw-type-label"
              maxLength={MAX_TRACK_TYPE_LEN}
            />
          </div>

          <p className="draw-group__about">{t(plan ? 'draw.about_plan' : 'draw.no_pace')}</p>
        </fieldset>

        <div className="draw-panel__stats">
          <span className="draw-panel__distance">{formatDistance(drawingMeters(drawing), unitSystem)}</span>
          <span className="draw-panel__counts">
            {tn('draw.points', drawing.points.length)}
            {straight > 0 && ` · ${tn('draw.straight_legs', straight)}`}
          </span>
        </div>

        {/* The other reasons only pop up (useLegPaths.ts): nothing here would help with them. */}
        {missed.length > 0 && (
          <div className="draw-panel__note">
            <Info size={16} aria-hidden="true" />
            <div className="draw-misses">
              {missed.map((miss) => <p key={miss}>{t(missText(miss))}</p>)}
              <button type="button" className="draw-tools__retry" onClick={session.tools.retryPaths}>{t('draw.retry_paths')}</button>
            </div>
          </div>
        )}

        <label className="draw-panel__switch">
          <input type="checkbox" checked={session.showTracks} onChange={(e) => session.setShowTracks(e.target.checked)} />
          <span>{t('draw.show_tracks')}</span>
        </label>

        <DrawTools state={state} dispatch={dispatch} tools={session.tools} />
      </div>

      <DrawSteps state={state} dispatch={dispatch} disabled={sending} />
      <div className="draw-panel__actions">
        {isDemo ? (
          <a className="draw-panel__primary draw-panel__primary--wide" href="/signup">
            {t('draw.sign_up_to_save')}
          </a>
        ) : saving.stage === 'changed' ? (
          <>
            <button type="button" className="draw-panel__primary draw-panel__primary--wide" disabled={blocker !== null} onClick={() => session.save(onPlanSaved, 'keep')}>
              {t('draw.save_as_new')}
            </button>
            <button type="button" className="draw-panel__secondary" disabled={blocker !== null} onClick={() => session.save(onPlanSaved, 'replace')}>
              {t('draw.save_over')}
            </button>
          </>
        ) : (
          <button type="button" className="draw-panel__primary draw-panel__primary--wide" disabled={blocker !== null || sending} onClick={() => session.save(onPlanSaved)}>
            {t(sending ? 'draw.saving' : 'draw.save')}
          </button>
        )}
      </div>
      {footnote && <p className={`draw-panel__footnote${saving.stage === 'failed' ? ' draw-panel__footnote--error' : ''}`} role="status">{footnote}</p>}

      {confirmClose && (
        <ConfirmDialog
          title={t(editing ? 'draw.discard_changes_title' : 'draw.discard_title')}
          message={t(editing ? 'draw.discard_changes_message' : 'draw.discard_message')}
          confirmLabel={t('draw.discard')}
          onConfirm={async () => discard()}
          onClose={() => setConfirmClose(false)}
        />
      )}
    </aside>
  );
}
