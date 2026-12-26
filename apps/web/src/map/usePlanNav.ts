import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { Map as MapLibreMap } from 'maplibre-gl';
import type { DrawSession, OnPlanSaved } from '../draw/useDraw.ts';
import { PATH_KINDS } from '../draw/pathKinds.ts';
import { drawingOf, planBox, planFeatures } from '../plans/planRules.ts';
import { getPlan, type Plan } from '../plans/plansApi.ts';
import { usePlans } from '../plans/usePlans.ts';
import { t } from '../i18n/index.ts';
import type { PanelTab } from '../ui/TracksPanel.tsx';
import { APP_FLIGHT, flyToBBox } from './bbox.ts';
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
  /** Opens a plan in Draw, focused; rejects with why it can't be. */
  onEdit: (id: string) => Promise<void>;
  onDeleted: (id: string) => void;
}

interface PlanNavInputs {
  tab: PanelTab;
  /** The map is free for them: Normal mode, with neither Draw nor the editing panel open. */
  free: boolean;
  openPlan: DrawSession['openPlan'];
  forgetPlan: DrawSession['forgetPlan'];
  openNewPlan: DrawSession['openNewPlan'];
  focusedTrackId: string | null;
  clearTrackFocus: () => void;
}

/** The Plans tab and its plans on the map, drawn over the tracks while it is the tab in view. One
 *  thing is focused at a time, a plan or a track. */
export function usePlanNav(map: MapLibreMap | null, inputs: PlanNavInputs): { panel: PlansPanel; saved: OnPlanSaved } {
  const { tab, free, openPlan, forgetPlan, openNewPlan, focusedTrackId, clearTrackFocus } = inputs;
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
      if (map && box) flyToBBox(map, box, { [APP_FLIGHT]: false });
    },
    [map, plans, clearTrackFocus],
  );
  const onClearFocus = useCallback(() => setFocusedId(null), []);
  // Counts the times the plans left view, so a plan read for Edit isn't opened over another tab or
  // the editing panel, which Draw closes only by asking.
  const left = useRef(0);
  useEffect(
    () => () => {
      left.current += 1;
    },
    [shown],
  );
  const onEdit = useCallback(
    async (id: string) => {
      const asked = left.current;
      const { plan, drawing } = await getPlan(id);
      if (left.current !== asked) return;
      const opened = drawingOf(plan.trackType, drawing, PATH_KINDS[0]?.id ?? 'trails');
      if (!opened) throw new Error(t('plans.has_gap'));
      // Its row's pencil works unfocused, and Draw moves the map only when none of the line is in view.
      if (id !== focusedId) onFocus(id);
      openPlan({ id, name: plan.name, savedAt: plan.savedAt, drawing: opened });
    },
    [openPlan, focusedId, onFocus],
  );
  const saved = useCallback(
    (plan: Plan, openedId: string | null) => {
      put(plan, openedId);
      clearTrackFocus();
      setFocusedId(plan.id);
    },
    [put, clearTrackFocus],
  );

  const onDeleted = useCallback(
    (id: string) => {
      remove(id);
      forgetPlan(id);
    },
    [remove, forgetPlan],
  );

  const panel = useMemo<PlansPanel>(
    () => ({ plans, ready, error, focusedId, onFocus, onClearFocus, onDraw: openNewPlan, onEdit, onDeleted }),
    [plans, ready, error, focusedId, onFocus, onClearFocus, openNewPlan, onEdit, onDeleted],
  );
  return { panel, saved };
}
