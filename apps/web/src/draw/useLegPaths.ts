import { useEffect, useRef, useState, type Dispatch, type RefObject } from 'react';
import { findPathLeg } from '../api.ts';
import { popUp } from '../ui/popUp.ts';
import { t } from '../i18n/index.ts';
import { missText } from './missText.ts';
import { askKey, pathAsks, snapOf, transient, withAnswers, withSnaps, type Answers, type DrawAction, type Drawing, type DrawState, type PathAnswer, type Snaps } from './drawing.ts';

/** How long a preview rests before its path is asked for: a point being dragged passes many places, and each ask counts toward the account's hour. */
const PREVIEW_REST_MS = 400;

/**
 * Finds the paths of the Follow paths legs waiting for one, the drawing's before the preview's.
 * One at a time, since the server works on one leg per account and turns away one that waits
 * (IMPLEMENTATION.md §4.38). An answer goes to every drawing waiting for it, Undo's included. A
 * server that can't look paths up now is asked no more until Try again: every waiting leg gets
 * its refusal.
 *
 * `snapMeters` is how far off a road a click may be at the map's zoom. A leg left straight says why
 * in a pop-up.
 *
 * Returns the preview with the paths found for it, Try again, and the points' own snaps, which a draft keeps.
 */
export function useLegPaths(state: DrawState, dispatch: Dispatch<DrawAction>, preview: Drawing | null, snapMeters: RefObject<() => number>): { preview: Drawing | null; retry: () => void; snaps: RefObject<Snaps> } {
  const [answers, setAnswers] = useState<Answers>(new Map());
  const [round, setRound] = useState(0);
  const asking = useRef(false);

  useEffect(() => dispatch({ type: 'answers', answers }), [dispatch, answers, state]);

  const drawing = withAnswers(state.drawing, answers);
  const shown = preview && withAnswers(preview, answers);
  const drawn = pathAsks(drawing)[0] ?? null;
  const previewed = shown ? (pathAsks(shown)[0] ?? null) : null;
  const previewKey = previewed && askKey(previewed);

  const [rested, setRested] = useState<string | null>(null);
  useEffect(() => {
    if (previewKey === null) return;
    const timer = window.setTimeout(() => setRested(previewKey), PREVIEW_REST_MS);
    return () => window.clearTimeout(timer);
  }, [previewKey]);

  const ask = drawn ?? (previewKey === rested ? previewed : null);
  const key = ask && askKey(ask);

  const snaps = useRef<Snaps>(new Map());
  const placed = drawing.points;
  const previewPoints = shown?.points;
  useEffect(() => {
    snaps.current = withSnaps(snaps.current, [...placed, ...(previewPoints ?? [])], snapMeters.current());
  }, [placed, previewPoints, snapMeters]);

  const latest = useRef({ ask, drawing, shown });
  latest.current = { ask, drawing, shown };

  useEffect(() => {
    const { ask } = latest.current;
    if (asking.current || !ask) return;
    asking.current = true;
    void findPathLeg(ask, snapOf(ask, snaps.current)).then((answer) => {
      asking.current = false;
      const { drawing, shown } = latest.current;
      const wanted = (d: Drawing | null) => d !== null && pathAsks(d).some((a) => askKey(a) === askKey(ask));
      // Undone or closed meanwhile, the leg is nobody's question any more.
      if ('miss' in answer && (wanted(drawing) || wanted(shown))) {
        popUp(t(missText(answer.miss, shown === null && ask.to === drawing.points[drawing.points.length - 1])));
      }
      setAnswers((known) => {
        const next = new Map<string, PathAnswer>(known).set(askKey(ask), answer);
        if ('miss' in answer && transient(answer.miss)) {
          for (const waiting of [...pathAsks(drawing), ...(shown ? pathAsks(shown) : [])]) next.set(askKey(waiting), answer);
        }
        return next;
      });
      setRound((n) => n + 1);
    });
  }, [key, round]);

  const retry = () => {
    setAnswers((known) => new Map([...known].filter(([, answer]) => !('miss' in answer && transient(answer.miss)))));
    dispatch({ type: 'retry' });
  };

  return { preview: shown, retry, snaps };
}
