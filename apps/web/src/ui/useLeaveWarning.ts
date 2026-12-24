import { useEffect } from 'react';
import { sessionEnded } from '../api.ts';

/** While `atRisk`, has the browser ask before the page is left. Not on the way to sign-in, where
 *  there is nothing to stay for: no request is answered any more. */
export function useLeaveWarning(atRisk: boolean): void {
  useEffect(() => {
    if (!atRisk) return;
    const onLeave = (event: BeforeUnloadEvent) => {
      if (sessionEnded()) return;
      event.preventDefault();
      event.returnValue = '';
    };
    window.addEventListener('beforeunload', onLeave);
    return () => window.removeEventListener('beforeunload', onLeave);
  }, [atRisk]);
}
