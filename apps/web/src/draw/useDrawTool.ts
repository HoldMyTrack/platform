import { useRef, useState, type Dispatch, type RefObject } from 'react';
import { isDrawTool, type DrawTool } from './drawTools.ts';
import { askKey, drawReducer, pathAsks, type DrawAction, type DrawState, type LngLat, type Snaps } from './drawing.ts';
import { useFinding, type Finding } from './finding.ts';
import { useLegPaths } from './useLegPaths.ts';

export interface ToolSession {
  tool: DrawTool;
  /** What a point's tool has under the pointer. */
  touched: Touched | null;
  /** The drawing as a click or letting go would leave it, shown on the map before that. */
  preview: DrawState['drawing'] | null;
  pick: (tool: DrawTool) => void;
  touch: (at: Touched | null) => void;
  /** How far off a road a click may be, which DrawMap sets from the map's zoom. */
  snapMeters: RefObject<() => number>;
  /** The same for each point placed, by the zoom it was placed at. */
  snaps: RefObject<Snaps>;
  /** Asks again for the paths that couldn't be looked up. */
  retryPaths: () => void;
  /** The drawing's own paths being looked up; a preview's come and go with the pointer. */
  finding: Finding | null;
}

/** The place along the line for Add point, else the index of the point that would be deleted or is
 *  dragged, `to` being where to. */
export interface Touched {
  at: number;
  to?: LngLat;
}

/**
 * The tool picked in Draw and what it has under the pointer (drawTools.ts). A Draw tool is also the
 * drawing's next leg mode, so picking one sets it.
 */
export function useDrawTool(state: DrawState, dispatch: Dispatch<DrawAction>): ToolSession {
  const [tool, setTool] = useState<DrawTool>(state.nextMode);
  const [touched, touch] = useState<Touched | null>(null);

  // Closing, Clear and Undo can all leave nothing to change: a click then starts the drawing.
  if (state.drawing.points.length === 0 && !isDrawTool(tool)) setTool(state.nextMode);
  // What is under the pointer belongs to the drawing it was found on. An answer about a path adds
  // no step, so it doesn't drop a drag.
  const step = state.past.length;
  const [touchedStep, setTouchedStep] = useState(step);
  if (touchedStep !== step) {
    setTouchedStep(step);
    touch(null);
  }
  // A Draw tool follows the drawing's mode, which Undo, a restored draft and Clear can change.
  const current: DrawTool = isDrawTool(tool) ? state.nextMode : tool;
  const action = touchAction(current, touched);
  const snapMeters = useRef(() => 0);
  const { preview, retry, snaps } = useLegPaths(state, dispatch, action && drawReducer(state, action).drawing, snapMeters);

  const asks = pathAsks(state.drawing);
  const finding = useFinding(asks.length, asks[0] ? 'drawing' : null, asks[0] ? askKey(asks[0]) : null);

  const pick = (next: DrawTool) => {
    setTool(next);
    if (isDrawTool(next)) dispatch({ type: 'mode', mode: next });
    touch(null);
  };

  return { tool: current, touched, preview, pick, touch, snapMeters, snaps, retryPaths: retry, finding };
}

/** What a click or letting go would do, for the map to show first. Add point changes no line. */
function touchAction(tool: DrawTool, touched: Touched | null): DrawAction | null {
  if (!touched) return null;
  if (tool === 'delete') return { type: 'remove', index: touched.at };
  if (tool === 'move' && touched.to) return { type: 'move', index: touched.at, point: touched.to };
  return null;
}
