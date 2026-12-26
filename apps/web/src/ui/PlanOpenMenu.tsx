import { useEffect, useRef, useState } from 'react';
import { SquareArrowOutUpRight } from 'lucide-react';
import { mapsLinks, planStartLinks } from '../plans/planDirections.ts';
import type { Plan } from '../plans/plansApi.ts';
import { typeKind } from './trackTypes.ts';
import { useDismiss } from './useDismiss.ts';
import { t } from '../i18n/index.ts';

const APP_NAMES = { google: 'Google Maps', apple: 'Apple Maps' };

/** A plan's Open in… (`SPEC.md` FR-18.2): directions to its start, then along its route, in the maps
 *  apps that take them, each a link to a new tab, and its GPX file, which alone keeps the route as drawn. Its menu spans the row, as Add to trip's spans the toolbar. */
export function PlanOpenMenu({ plan, busy, onDownload }: { plan: Plan; busy: boolean; onDownload: () => void }) {
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  useDismiss(ref, open, setOpen);
  // Under the list's last rows it opens out of view.
  useEffect(() => {
    if (open) menuRef.current?.scrollIntoView({ block: 'nearest' });
  }, [open]);

  const label = t('plans.open_label', { name: plan.name });
  return (
    <div className="trip-menu" ref={ref}>
      <button
        type="button"
        className="tracks-panel__open-in tracks-panel__row-action"
        aria-haspopup="menu"
        aria-expanded={open}
        aria-label={label}
        title={t('plans.open_title')}
        onClick={() => setOpen((o) => !o)}
      >
        <SquareArrowOutUpRight size={14} />
      </button>
      {open && (
        <div ref={menuRef} className="trip-menu__panel plans-tab__open-menu" role="group" aria-label={label} data-testid="plan-open-menu">
          <div role="group" aria-label={t('plans.open_start')}>
            <p className="trip-menu__note">{t('plans.open_start')}</p>
            {planStartLinks(plan.route).map(({ app, url }) => (
              <a key={app} className="trip-menu__item plans-tab__open-link" href={url} target="_blank" rel="noopener noreferrer" onClick={() => setOpen(false)}>
                {APP_NAMES[app]}
              </a>
            ))}
          </div>
          <div className="trip-menu__divider" />
          <div role="group" aria-label={t('plans.open_directions')}>
            <p className="trip-menu__note">{t('plans.open_directions')}</p>
            {mapsLinks(plan.route, typeKind(plan.trackType)).map(({ app, url, through }) => (
              <a key={app} className="trip-menu__item plans-tab__open-link" href={url} target="_blank" rel="noopener noreferrer" onClick={() => setOpen(false)}>
                {APP_NAMES[app]}
                <span className="plans-tab__open-sub">{through ? t('plans.open_through') : t('plans.open_ends')}</span>
              </a>
            ))}
          </div>
          <div className="trip-menu__divider" />
          <div role="group" aria-label={t('plans.open_exact')}>
            <p className="trip-menu__note">{t('plans.open_exact')}</p>
            <button
              type="button"
              className="trip-menu__item plans-tab__open-link"
              disabled={busy}
              onClick={() => {
                setOpen(false);
                onDownload();
              }}
            >
              {t('plans.download')}
              <span className="plans-tab__open-sub">{t('plans.download_sub')}</span>
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
