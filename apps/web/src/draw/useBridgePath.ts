import { useEffect, useRef, useState } from 'react';
import { findPathLeg } from '../api.ts';
import { askKey, transient, type Answers, type PathAnswer, type PathAsk } from './drawing.ts';

/** How long the knobs rest before their path is asked for: a knob being dragged passes many places, and each ask counts toward the account's hour. */
const REST_MS = 400;

/**
 * The path between Bridge's knobs, null while it's looked up. One ask at a time, as the server
 * takes them (IMPLEMENTATION.md §4.38), and every answer is kept, so going back to a section asks
 * nothing. `retry` forgets those the server couldn't look up. `asked` is the lookup now with the
 * server, by its key: an earlier section's while this one waits behind it, null while the knobs rest.
 */
export function useBridgePath(ask: PathAsk | null, snapMeters: () => number): { path: PathAnswer | null; asked: string | null; retry: () => void } {
  const [answers, setAnswers] = useState<Answers>(new Map());
  const asking = useRef(false);
  const [asked, setAsked] = useState<string | null>(null);
  const latest = useRef({ ask, snapMeters });
  latest.current = { ask, snapMeters };
  const key = ask && askKey(ask);

  useEffect(() => {
    if (key === null || answers.has(key)) return;
    const timer = window.setTimeout(() => {
      const { ask, snapMeters } = latest.current;
      // The answer on its way runs this again.
      if (asking.current || !ask) return;
      asking.current = true;
      setAsked(askKey(ask));
      void findPathLeg(ask, snapMeters()).then((answer) => {
        asking.current = false;
        setAsked(null);
        setAnswers((known) => new Map(known).set(askKey(ask), answer));
      });
    }, REST_MS);
    return () => window.clearTimeout(timer);
  }, [key, answers]);

  const retry = () => setAnswers((known) => new Map([...known].filter(([, a]) => !('miss' in a && transient(a.miss)))));
  return { path: key === null ? null : (answers.get(key) ?? null), asked, retry };
}
