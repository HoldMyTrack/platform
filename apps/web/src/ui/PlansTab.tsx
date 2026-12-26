import { useEffect, useRef, useState } from 'react';
import { Download, Pencil, Trash2 } from 'lucide-react';
import { deletePlan, downloadPlanGpx, type Plan } from '../plans/plansApi.ts';
import type { PlansPanel } from '../map/usePlanNav.ts';
import { ConfirmDialog } from './ConfirmDialog.tsx';
import { PlanOpenMenu } from './PlanOpenMenu.tsx';
import { formatDistance, formatTotalDistance, formatTrackType } from './format.ts';
import { centredScrollTop } from './listWindow.ts';
import { saveFile } from './saveFile.ts';
import { typeIcon } from './trackKindIcon.ts';
import { useUnitSystem } from './units.ts';
import { t, tn } from '../i18n/index.ts';

/**
 * The Tracks panel's Plans tab (`SPEC.md` FR-18.2): the routes drawn before the journey, newest
 * first, which the map draws over the tracks while the tab is open. A click on a row focuses its
 * plan, as a click on its line does; its actions are at its end, as on Trips and Privacy. Drawing
 * and editing are Draw's, which phones don't have, so its buttons are hidden there (index.css).
 * The demo account's Edit and Delete are off (`readOnly`), saying why.
 */
export function PlansTab({ panel, readOnly, onFocus }: { panel: PlansPanel; readOnly: boolean; onFocus: (id: string) => void }) {
  const { plans, ready, error, focusedId } = panel;
  const system = useUnitSystem();
  const [deleting, setDeleting] = useState<Plan | null>(null);
  const [busy, setBusy] = useState(false);
  // Why the last action couldn't be done, under the plan it was on.
  const [failed, setFailed] = useState<{ id: string; message: string } | null>(null);

  // A plan focused by its line may be out of view. Only the list scrolls, as in useListWindow.ts.
  const listRef = useRef<HTMLUListElement | null>(null);
  const listed = plans.some((p) => p.id === focusedId);
  useEffect(() => {
    const list = listRef.current;
    const row = listed ? list?.querySelector<HTMLElement>('.tracks-panel__row--current') : null;
    if (!list || !row) return;
    const top = row.getBoundingClientRect().top - list.getBoundingClientRect().top + list.scrollTop;
    list.scrollTo({ top: centredScrollTop(0, top, row.offsetHeight, list.clientHeight), behavior: 'smooth' });
  }, [focusedId, listed]);

  async function run(id: string, action: () => Promise<void>) {
    if (busy) return;
    setBusy(true);
    setFailed(null);
    try {
      await action();
    } catch (err) {
      setFailed({ id, message: err instanceof Error ? err.message : t('common.something_wrong') });
    } finally {
      setBusy(false);
    }
  }
  const download = async (id: string) => {
    const { blob, name } = await downloadPlanGpx(id);
    saveFile(blob, name);
  };

  return (
    <>
      <div className="plans-tab__head">
        <span className="plans-tab__summary" data-testid="plans-summary">
          {plans.length > 0 &&
            t('plans.summary', { plans: tn('plans.count', plans.length), distance: formatTotalDistance(plans.reduce((sum, p) => sum + p.distanceMeters, 0), system) })}
        </span>
        <button type="button" className="edit-route__btn edit-route__btn--primary plans-tab__draw" onClick={panel.onDraw}>
          {t('plans.draw')}
        </button>
      </div>
      <ul
        ref={listRef}
        className="tracks-panel__list"
        data-testid="plans-list"
        onClick={(e) => {
          if (e.target === e.currentTarget) panel.onClearFocus();
        }}
      >
        {plans.map((plan) => {
          const focused = plan.id === focusedId;
          const TypeIcon = typeIcon(plan.trackType);
          return (
            <li key={plan.id} data-plan-id={plan.id} className={`plans-tab__plan${focused ? ' tracks-panel__row--current' : ''}`}>
              <div className="plans-tab__row">
                <TypeIcon className="tracks-panel__type-icon" size={18} aria-hidden="true" />
                <button type="button" className="tracks-panel__text" aria-pressed={focused} title={plan.name} onClick={() => onFocus(plan.id)}>
                  <span className="tracks-panel__title">{plan.name}</span>
                  <span className="tracks-panel__meta">
                    {formatTrackType(plan.trackType)} · {formatDistance(plan.distanceMeters, system)}
                  </span>
                </button>
                <button
                  type="button"
                  className="tracks-panel__edit tracks-panel__row-action plans-tab__draw"
                  disabled={busy || readOnly}
                  aria-label={t('plans.edit_label', { name: plan.name })}
                  title={readOnly ? t('plans.demo_edit') : t('plans.edit_title')}
                  onClick={() => void run(plan.id, () => panel.onEdit(plan.id))}
                >
                  <Pencil size={14} />
                </button>
                <PlanOpenMenu plan={plan} />
                <button
                  type="button"
                  className="tracks-panel__download tracks-panel__row-action"
                  disabled={busy}
                  aria-label={t('plans.download_label', { name: plan.name })}
                  title={t('plans.download_title')}
                  onClick={() => void run(plan.id, () => download(plan.id))}
                >
                  <Download size={14} />
                </button>
                <button
                  type="button"
                  className="tracks-panel__delete tracks-panel__row-action"
                  disabled={busy || readOnly}
                  aria-label={t('plans.delete_label', { name: plan.name })}
                  title={readOnly ? t('plans.demo_delete') : t('common.delete')}
                  onClick={() => setDeleting(plan)}
                >
                  <Trash2 size={14} />
                </button>
              </div>
              {failed?.id === plan.id && (
                <p className="plans-tab__error" role="alert">
                  {failed.message}
                </p>
              )}
            </li>
          );
        })}
        {!ready && !error && plans.length === 0 && <li className="tracks-panel__note">{t('common.loading')}</li>}
        {error && <li className="tracks-panel__note tracks-panel__note--error">{error}</li>}
        {ready && !error && plans.length === 0 && <li className="tracks-panel__note">{t('plans.empty')}</li>}
      </ul>

      {deleting && (
        <ConfirmDialog
          title={t('plans.delete_title')}
          message={t('plans.delete_confirm', { name: deleting.name })}
          confirmLabel={t('common.delete')}
          busyLabel={t('common.deleting')}
          onConfirm={async () => {
            await deletePlan(deleting.id);
            panel.onDeleted(deleting.id);
          }}
          onClose={() => setDeleting(null)}
        />
      )}
    </>
  );
}
