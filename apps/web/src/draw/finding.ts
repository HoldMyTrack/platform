import { useEffect, useState } from 'react';
import type { MessageKey } from '../i18n/en.ts';

/** How long a lookup runs before it shows, so that a quick one doesn't flicker. */
const SHOW_AFTER_MS = 400;
/** How long one path takes before the wait is explained. */
const SLOW_AFTER_MS = 5000;

/** Paths being looked up for long enough to show. */
export interface Finding {
  left: number;
  /** The one looked up now is taking long. */
  slow: boolean;
}

/**
 * What to show of `left` paths being looked up, or null. The wait shows once `wait` has stayed the
 * same for a moment, and is slow once `path`, the one looked up now, has for longer; null is no wait.
 */
export function useFinding(left: number, wait: string | null, path: string | null): Finding | null {
  const shown = useLasted(wait, SHOW_AFTER_MS);
  const slow = useLasted(path, SLOW_AFTER_MS);
  return shown ? { left, slow } : null;
}

function useLasted(key: string | null, ms: number): boolean {
  const [lasted, setLasted] = useState<string | null>(null);
  useEffect(() => {
    if (key === null) return;
    const timer = window.setTimeout(() => setLasted(key), ms);
    return () => {
      window.clearTimeout(timer);
      setLasted(null);
    };
  }, [key, ms]);
  return key !== null && lasted === key;
}

export function findingText({ left, slow }: Finding): MessageKey {
  if (slow) return 'draw.finding_slow';
  return left > 1 ? 'draw.finding_left' : 'draw.finding_paths';
}
