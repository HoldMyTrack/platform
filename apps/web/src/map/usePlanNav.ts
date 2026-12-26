import { useCallback, useEffect, useMemo, useState } from 'react';
import type { Map as MapLibreMap } from 'maplibre-gl';
import type { DrawSession } from '../draw/useDraw.ts';
import { PATH_KINDS } from '../draw/pathKinds.ts';
import { drawingOf, planBox, planFeatures } from '../plans/planRules.ts';
import { getPlan, type Plan } from '../plans/plansApi.ts';
import { usePlans } from '../plans/usePlans.ts';
import { t } from '../i18n/index.ts';
import type { PanelTab } from '../ui/TracksPanel.tsx';
import { ASKED_FLIGHT, flyToBBox } from './bbox.ts';
import { setFocusedPlan, setPlans } from './plansLayer.ts';

/** What the Plans tab needs of the map page (PlansTab.tsx). */
export interface PlansPanel {
  plans: readonly Plan[];
  ready: boolean;
  error: string | null;
  focusedId: string | null;
  /** Focuses a plan and flies to it. */
  onFocus: (id: string) => void;
  onClearFocus: () => void;
  /** Opens Draw on a new plan. */
  onDraw: () => void;
  /** Opens a plan in Draw; rejects with why it can't be. */
  onEdit: (id: string) => Promise<void>;
  onDeleted: (id: string) => void;
}

interface PlanNavInputs {
  tab: PanelTab;
  /** The map is free for them: Normal mode, with neither Draw nor the editing panel open. */
  free: boolean;
  openPlan: DrawSession['openPlan'];
  openNewPlan: DrawSession['openNewPlan'];
  focusedTrackId: string | null;
  clearTrackFocus: () => void;
}

/** The Plans tab and its plans on the map, drawn over the tracks while it is the tab in view. One
 *  thing is focused at a time, a plan or a track. */
export function usePlanNav(map: MapLibreMap | null, inputs: PlanNavInputs): { panel: PlansPanel; saved: (plan: Plan) => void } {
  const { tab, free, openPlan, openNewPlan, focusedTrackId, clearTrackFocus } = inputs;
  const { plans, ready, error, put, remove } = usePlans(tab === 'plans');
  const [focusedId, setFocusedId] = useState<string | null>(null);
  const shown = tab === 'plans' && free;

  const features = useMemo(() => planFeatures(plans), [plans]);
  useEffect(() => {
    if (map) setPlans(map, shown ? features : null);
  }, [map, shown, features]);
  useEffect(() => {
    if (map) setFocusedPlan(map, focusedId);
  }, [map, focusedId]);
  useEffect(() => {
    if (focusedTrackId !== null) setFocusedId(null);
  }, [focusedTrackId]);

  const onFocus = useCallback(
    (id: string) => {
      clearTrackFocus();
      setFocusedId(id);
      const plan = plans.find((p) => p.id === id);
      const box = plan && planBox(plan);
      if (map && box) flyToBBox(map, box, { [ASKED_FLIGHT]: true });
    },
    [map, plans, clearTrackFocus],
  );
  const onClearFocus = useCallback(() => setFocusedId(null), []);
  const onEdit = useCallback(
    async (id: string) => {
      const { plan, drawing } = await getPlan(id);
      const opened = drawingOf(plan.trackType, drawing, PATH_KINDS[0]?.id ?? 'trails');
      if (!opened) throw new Error(t('plans.has_gap'));
      openPlan({ id, name: plan.name, drawing: opened });
    },
    [openPlan],
  );
  const saved = useCallback(
    (plan: Plan) => {
      put(plan);
      clearTrackFocus();
      setFocusedId(plan.id);
    },
    [put, clearTrackFocus],
  );

  const panel = useMemo<PlansPanel>(
    () => ({ plans, ready, error, focusedId, onFocus, onClearFocus, onDraw: openNewPlan, onEdit, onDeleted: remove }),
    [plans, ready, error, focusedId, onFocus, onClearFocus, openNewPlan, onEdit, remove],
  );
  return { panel, saved };
}
