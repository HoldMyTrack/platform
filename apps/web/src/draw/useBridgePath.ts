import { useEffect, useRef, useState } from 'react';
import { findPathLeg } from '../api.ts';
import { askKey, transient, type Answers, type PathAnswer, type PathAsk } from './drawing.ts';

/** How long the knobs rest before their path is asked for: a knob being dragged passes many places, and each ask counts toward the account's hour. */
const REST_MS = 400;

/**
 * The path between Bridge's knobs, null while it's looked up. One ask at a time, as the server
 * takes them (IMPLEMENTATION.md §4.38), and every answer is kept, so going back to a section asks
 * nothing. `retry` forgets those the server couldn't look up. `looking` is this path being waited
 * for, behind an earlier section's too, but not while the knobs rest; `asked` is the lookup now with
 * the server, by its key.
 */
export function useBridgePath(ask: PathAsk | null, snapMeters: () => number): { path: PathAnswer | null; looking: boolean; asked: string | null; retry: () => void } {
  const [answers, setAnswers] = useState<Answers>(new Map());
  const asking = useRef(false);
  const [asked, setAsked] = useState<string | null>(null);
  const latest = useRef({ ask, snapMeters });
  latest.current = { ask, snapMeters };
  const key = ask && askKey(ask);

  const [rested, setRested] = useState<string | null>(null);
  useEffect(() => {
    if (key === null) return;
    const timer = window.setTimeout(() => setRested(key), REST_MS);
    return () => window.clearTimeout(timer);
  }, [key]);

  useEffect(() => {
    const { ask, snapMeters } = latest.current;
    // The answer on its way runs this again.
    if (!ask || key !== rested || answers.has(askKey(ask)) || asking.current) return;
    asking.current = true;
    setAsked(askKey(ask));
    void findPathLeg(ask, snapMeters()).then((answer) => {
      asking.current = false;
      setAsked(null);
      setAnswers((known) => new Map(known).set(askKey(ask), answer));
    });
  }, [key, rested, answers]);

  const retry = () => setAnswers((known) => new Map([...known].filter(([, a]) => !('miss' in a && transient(a.miss)))));
  const path = key === null ? null : (answers.get(key) ?? null);
  return { path, looking: key !== null && path === null && (key === rested || asked !== null), asked, retry };
}
