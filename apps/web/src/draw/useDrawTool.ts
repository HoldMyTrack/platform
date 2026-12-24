import { useRef, useState, type Dispatch, type RefObject } from 'react';
import { clampKnobs, defaultKnobs, isDrawTool, toolOutcome, type DrawTool, type Knobs, type ToolOutcome } from './drawTools.ts';
import { drawReducer, type DrawAction, type DrawState, type LegMode, type LngLat } from './drawing.ts';
import { useLegPaths } from './useLegPaths.ts';

export interface ToolSession {
  tool: DrawTool;
  /** Kept on the drawing as it changes. */
  knobs: Knobs;
  /** Bridge's join. */
  join: LegMode;
  /** Where Move point's point was let go, until Apply. */
  moveTo: LngLat | null;
  /** What Apply would do, or why it can't; null for a Draw tool, which has no Apply. */
  outcome: ToolOutcome | null;
  /** The drawing as Apply would leave it, shown on the map before it's applied. */
  preview: DrawState['drawing'] | null;
  pick: (tool: DrawTool) => void;
  setKnobs: (knobs: Knobs) => void;
  setJoin: (join: LegMode) => void;
  setMoveTo: (at: LngLat | null) => void;
  apply: () => void;
  /** Drops the change shown, back to drawing. */
  cancel: () => void;
  /** The server's words on a leg too long to follow paths, its limit included. */
  tooLong: string | null;
  /** How far off a road a click may be, which DrawMap sets from the map's zoom. */
  snapMeters: RefObject<() => number>;
  /** Asks again for the paths that couldn't be looked up. */
  retryPaths: () => void;
}

/**
 * The tool picked in Draw and its knobs (drawTools.ts). A Draw tool is also the drawing's next
 * leg mode, so picking one sets it.
 */
export function useDrawTool(state: DrawState, dispatch: Dispatch<DrawAction>): ToolSession {
  const [tool, setTool] = useState<DrawTool>(state.nextMode);
  const [rawKnobs, setKnobs] = useState<Knobs>({ a: 0, b: 0 });
  const [join, setJoin] = useState<LegMode>('freehand');
  /** Just applied: the next change is shown once the person asks for one, or Save would wait for a
   *  change nobody made. */
  const [applied, setApplied] = useState(false);
  const [moveTo, setMoveTo] = useState<LngLat | null>(null);

  const count = state.drawing.points.length;
  // Closing, Start over and Undo can all leave nothing to change: a click then starts the drawing.
  if (count === 0 && !isDrawTool(tool)) setTool(state.nextMode);
  // A point dragged but not applied belongs to the drawing it was dragged on. An answer about a
  // path adds no step, so it doesn't drop the drag.
  const step = state.past.length;
  const [dragStep, setDragStep] = useState(step);
  if (dragStep !== step) {
    setDragStep(step);
    setMoveTo(null);
  }
  const knobs = clampKnobs(rawKnobs, count);
  // A Draw tool follows the drawing's mode, which Undo, a restored draft and Start over can change.
  const current: DrawTool = isDrawTool(tool) ? state.nextMode : tool;
  const outcome = isDrawTool(current) ? null : applied ? { reason: 'draw.reason.applied' as const } : toolOutcome(current, state.drawing, knobs, join, moveTo);
  const snapMeters = useRef(() => 0);
  const { preview, tooLong, retry } = useLegPaths(state, dispatch, outcome && 'action' in outcome ? drawReducer(state, outcome.action).drawing : null, snapMeters);

  const pick = (next: DrawTool) => {
    setTool(next);
    setApplied(false);
    if (isDrawTool(next)) dispatch({ type: 'mode', mode: next });
    setKnobs(defaultKnobs(next, count));
    setMoveTo(null);
  };

  const apply = () => {
    if (!preview) return;
    dispatch({ type: 'apply', drawing: preview });
    setKnobs(defaultKnobs(current, preview.points.length));
    setMoveTo(null);
    setApplied(true);
  };

  /** `set`, as the person asking for another change. */
  const asking =
    <T,>(set: (value: T) => void) =>
    (value: T) => {
      setApplied(false);
      set(value);
    };

  return { tool: current, knobs, join, moveTo, outcome, preview, pick, setKnobs: asking(setKnobs), setJoin: asking(setJoin), setMoveTo: asking(setMoveTo), apply, cancel: () => pick(state.nextMode), tooLong, snapMeters, retryPaths: retry };
}
