import { useCallback, useEffect, useState } from 'react';
import { describeTypes } from '../api.ts';
import { undescribedTypes } from '../ui/trackTypes.ts';
import { withSavedPlan } from './planRules.ts';
import { listPlans, type Plan } from './plansApi.ts';

export interface PlansState {
  /** Newest first. */
  plans: readonly Plan[];
  /** A list has been read. */
  ready: boolean;
  error: string | null;
  /** Puts a saved plan in the list in hand (withSavedPlan). */
  put: (plan: Plan, openedId: string | null) => void;
  remove: (id: string) => void;
}

/** Reader for `GET /v2/plans`, read each time the Plans tab opens (`enabled`), and again
 *  after a change here: an answer still on its way was read before it, and would undo it. */
export function usePlans(enabled: boolean): PlansState {
  const [plans, setPlans] = useState<readonly Plan[]>([]);
  const [ready, setReady] = useState(false);
  const [round, setRound] = useState(0);
  const [error, setError] = useState<string | null>(null);
  // Only to draw the rows again once their types are described.
  const [, setDescribed] = useState(0);

  useEffect(() => {
    if (!enabled) return;
    const controller = new AbortController();
    listPlans(controller.signal)
      .then((list) => {
        if (controller.signal.aborted) return;
        setPlans(list);
        setError(null);
        setReady(true);
        // A plan's type may be on no track in view, and its kind picks the row's icon and the way of
        // travel of its directions. Unread, both keep their fallbacks.
        const missing = undescribedTypes(list.map((p) => p.trackType));
        if (missing.length > 0) describeTypes(missing, controller.signal).then(() => setDescribed((n) => n + 1), () => {});
      })
      .catch((err: unknown) => {
        if (!controller.signal.aborted) setError(err instanceof Error ? err.message : String(err));
      });
    return () => controller.abort();
  }, [enabled, round]);

  const put = useCallback((plan: Plan, openedId: string | null) => {
    setPlans((list) => withSavedPlan(list, plan, openedId));
    setRound((n) => n + 1);
  }, []);
  const remove = useCallback((id: string) => {
    setPlans((list) => list.filter((p) => p.id !== id));
    setRound((n) => n + 1);
  }, []);
  return { plans, ready, error, put, remove };
}
