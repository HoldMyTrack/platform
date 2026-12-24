import { useRef, useState, type Dispatch, type RefObject } from 'react';
import { clampKnobs, defaultKnobs, isDrawTool, isRangeTool, toolOutcome, type DrawTool, type Knobs, type ToolOutcome } from './drawTools.ts';
import { drawReducer, type DrawAction, type DrawState, type LegMode, type LngLat } from './drawing.ts';
import { useLegPaths } from './useLegPaths.ts';

export interface ToolSession {
  tool: DrawTool;
  /** A section's, kept on the drawing as it changes. */
  knobs: Knobs;
  /** Bridge's join. */
  join: LegMode;
  /** What a point's tool has under the pointer. */
  touched: Touched | null;
  /** What Apply would do, or why it can't; null for a tool with no Apply. */
  outcome: ToolOutcome | null;
  /** The drawing as Apply, a click or letting go would leave it, shown on the map before that. */
  preview: DrawState['drawing'] | null;
  pick: (tool: DrawTool) => void;
  setKnobs: (knobs: Knobs) => void;
  setJoin: (join: LegMode) => void;
  touch: (at: Touched | null) => void;
  apply: () => void;
  /** Drops the change shown, back to drawing. */
  cancel: () => void;
  /** A change waits for Apply or Cancel. */
  pending: boolean;
  /** How far off a road a click may be, which DrawMap sets from the map's zoom. */
  snapMeters: RefObject<() => number>;
  /** Asks again for the paths that couldn't be looked up. */
  retryPaths: () => void;
}

/** The place along the line for Add point, else the index of the point that would be deleted or is
 *  dragged, `to` being where to. */
export interface Touched {
  at: number;
  to?: LngLat;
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
  const [touched, touch] = useState<Touched | null>(null);

  const count = state.drawing.points.length;
  // Closing, Start over and Undo can all leave nothing to change: a click then starts the drawing.
  if (count === 0 && !isDrawTool(tool)) setTool(state.nextMode);
  // What is under the pointer belongs to the drawing it was found on. An answer about a path adds
  // no step, so it doesn't drop a drag.
  const step = state.past.length;
  const [dragStep, setDragStep] = useState(step);
  if (dragStep !== step) {
    setDragStep(step);
    touch(null);
  }
  const knobs = clampKnobs(rawKnobs, count);
  // A Draw tool follows the drawing's mode, which Undo, a restored draft and Start over can change.
  const current: DrawTool = isDrawTool(tool) ? state.nextMode : tool;
  const outcome = !isRangeTool(current) ? null : applied ? { reason: 'draw.reason.applied' as const } : toolOutcome(current, state.drawing, knobs, { mode: join, kind: state.nextKind });
  const action = outcome ? ('action' in outcome ? outcome.action : null) : touchAction(current, touched);
  const snapMeters = useRef(() => 0);
  const { preview, retry } = useLegPaths(state, dispatch, action && drawReducer(state, action).drawing, snapMeters);

  const pick = (next: DrawTool) => {
    setTool(next);
    setApplied(false);
    if (isDrawTool(next)) dispatch({ type: 'mode', mode: next });
    setKnobs(defaultKnobs(next, count));
    touch(null);
  };

  const apply = () => {
    if (!preview) return;
    dispatch({ type: 'apply', drawing: preview });
    setKnobs(defaultKnobs(current, preview.points.length));
    setApplied(true);
  };

  /** `set`, as the person asking for another change. */
  const asking =
    <T,>(set: (value: T) => void) =>
    (value: T) => {
      setApplied(false);
      set(value);
    };

  return { tool: current, knobs, join, touched, outcome, preview, pick, setKnobs: asking(setKnobs), setJoin: asking(setJoin), touch, apply, pending: outcome !== null && 'action' in outcome, cancel: () => pick(state.nextMode), snapMeters, retryPaths: retry };
}

/** What a click or letting go would do, for the map to show first. Add point changes no line. */
function touchAction(tool: DrawTool, touched: Touched | null): DrawAction | null {
  if (!touched) return null;
  if (tool === 'delete') return { type: 'remove', index: touched.at };
  if (tool === 'move' && touched.to) return { type: 'move', index: touched.at, point: touched.to };
  return null;
}
