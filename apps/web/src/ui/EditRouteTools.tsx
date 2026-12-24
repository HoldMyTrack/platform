import { ChevronLeft, ChevronRight, Crop, Link, Redo2, RotateCcw, Split, Undo2, Unlink } from 'lucide-react';
import { EDIT_POINT_TOOLS, hasRoute, isPointTool, SECTION_TOOLS } from '../draw/editing.ts';
import type { RouteSession } from '../draw/useRouteSession.ts';
import { t, tn } from '../i18n/index.ts';
import { PathKinds, POINT_TOOL, Step, ToolList, type ToolLook } from './DrawTools.tsx';
import { distanceValue, formatClockTime, formatDistance, unitLabel } from './format.ts';
import { isRangeTool, isSmooth, knobReadout } from './routeTools.ts';
import { useUnitSystem } from './units.ts';

const SECTION_TOOL: Record<(typeof SECTION_TOOLS)[number], ToolLook> = {
  chop: { icon: Crop, name: 'edit_route.chop' },
  bridge: { icon: Link, name: 'edit_route.bridge' },
  break: { icon: Unlink, name: 'edit_route.break' },
  split: { icon: Split, name: 'edit_route.split' },
};

const ABOUT = {
  chop: 'edit_route.about.chop',
  bridge: 'edit_route.about.bridge',
  break: 'edit_route.about.break',
  split: 'edit_route.about.split',
} as const;

/**
 * The panel's side of editing a saved route (useRouteSession.ts), as DrawTools.tsx is of drawing
 * one: the tools for a section with their knobs and Apply, and a point's, which work on the map and
 * by a knob: Move point's has no Apply, since it picks the point to drag there.
 */
export function EditRouteTools({ session, busy }: { session: RouteSession; busy: boolean }) {
  const system = useUnitSystem();
  const { tool, pick, route, distances, splitAt, track } = session;
  const last = route.visible.length - 1;

  if (!hasRoute(route)) {
    return (
      <p className="draw-group__about" role="status" data-testid="edit-route-empty">
        {t('edit_route.nothing_left')}
      </p>
    );
  }
  return (
    <>
      <div className="draw-panel__stats">
        <span className="draw-panel__distance">{formatDistance(distances[last] ?? 0, system)}</span>
        <span className="draw-panel__counts">{tn('draw.points', route.visible.length)}</span>
      </div>

      <fieldset className="draw-group" role="group">
        <legend className="draw-group__title">{t('edit_route.group.section')}</legend>
        <ToolList tools={SECTION_TOOLS} looks={SECTION_TOOL} value={tool} onPick={pick} disabled={busy} testId="edit-route-tool" />
        {!isPointTool(tool) && (
          <>
            <p className="draw-group__about">{t(ABOUT[tool])}</p>
            {tool === 'bridge' && <BridgeJoin session={session} disabled={busy || splitAt !== null} />}
            <KnobsAndApply session={session} busy={busy} />
          </>
        )}
      </fieldset>

      <fieldset className="draw-group" role="group">
        <legend className="draw-group__title">{t('edit_route.group.point')}</legend>
        <ToolList tools={EDIT_POINT_TOOLS} looks={POINT_TOOL} value={tool} onPick={pick} disabled={busy || splitAt !== null} testId="edit-route-tool" />
        {tool === 'move' && splitAt === null && <Knobs session={session} disabled={busy} />}
        {(tool === 'add' || tool === 'delete') && splitAt === null && <KnobsAndApply session={session} busy={busy} />}
      </fieldset>

      {splitAt !== null && (
        <p className="draw-panel__note" role="status" data-testid="edit-route-split-note">
          <Split size={16} aria-hidden="true" />
          <span>{t('edit_route.split_note', { time: formatClockTime(splitAt, track.timezone) })}</span>
        </p>
      )}
    </>
  );
}

/** The tool's knobs, Apply, and why it can't run. */
function KnobsAndApply({ session, busy }: { session: RouteSession; busy: boolean }) {
  const { splitAt, reason } = session;
  return (
    <>
      <Knobs session={session} disabled={busy || splitAt !== null} />
      <button type="button" className="draw-panel__primary" disabled={busy || reason !== null} aria-describedby={reason ? 'edit-route-reason' : undefined} onClick={session.apply} data-testid="edit-route-apply">
        {t('edit_route.apply')}
      </button>
      {reason && (
        <p id="edit-route-reason" className="draw-group__about" role="status" data-testid="edit-route-reason">
          {t(reason)}
          {session.retryPath && (
            <>
              {' '}
              <button type="button" className="draw-tools__retry" onClick={session.retryPath}>
                {t('draw.retry_paths')}
              </button>
            </>
          )}
        </p>
      )}
    </>
  );
}

/** Whether Bridge joins its section straight or along paths, and along which kind. */
function BridgeJoin({ session: { join, setJoin, kind, setKind }, disabled }: { session: RouteSession; disabled: boolean }) {
  const choice = (value: typeof join, label: string) => (
    <button type="button" role="radio" aria-checked={join === value} disabled={disabled} onClick={() => setJoin(value)}>
      {label}
    </button>
  );
  return (
    <>
      <div className="draw-tools__segmented" role="radiogroup" aria-label={t('edit_route.join')}>
        {choice('freehand', t('edit_route.join_straight'))}
        {choice('paths', t('edit_route.join_paths'))}
      </div>
      {join === 'paths' && <PathKinds value={kind} onChange={setKind} />}
    </>
  );
}

/** The section's two knobs, or the one knob on the line, on a slider that counts points: over
 *  distance, a stop of many points would be squashed into a pixel. */
function Knobs({ session, disabled }: { session: RouteSession; disabled: boolean }) {
  const system = useUnitSystem();
  const { tool, route: { visible }, distances, lo, hi, at, activeKnob, setKnob, setActiveKnob, setAt, stepBy, track } = session;
  const last = visible.length - 1;
  const range = isRangeTool(tool);
  const unit = unitLabel(system);
  const clock = (ms: number) => formatClockTime(ms, track.timezone);
  const knob = knobReadout(visible, distances, at);
  const place = Number.isInteger(at) ? t('edit_route.point_of', { i: at + 1, n: visible.length }) : t('edit_route.between_points', { a: knob.seg + 1, b: knob.seg + 2 });
  const readout = range
    ? `${distanceValue(distances[lo]!, system)} – ${distanceValue(distances[hi]!, system)} ${unit} · ${clock(visible[lo]![2])}–${clock(visible[hi]![2])} · ${tn('edit_route.points', hi - lo + 1)}`
    : `${distanceValue(knob.distance, system)} ${unit} · ${clock(knob.time)} · ${place}`;

  const step = (dir: -1 | 1) => {
    const Icon = dir < 0 ? ChevronLeft : ChevronRight;
    const label = t(dir < 0 ? 'edit_route.prev_point' : 'edit_route.next_point');
    return (
      <button type="button" className="edit-route__step" aria-label={label} title={label} disabled={disabled} onClick={() => stepBy(dir)}>
        <Icon size={16} aria-hidden="true" />
      </button>
    );
  };
  const end = (which: 'lo' | 'hi') => (
    <input
      type="range"
      className={`track-filters__range track-filters__range--${which === 'lo' ? 'min' : 'max'}${activeKnob === which ? ' edit-route__knob--active' : ''}`}
      aria-label={t(which === 'lo' ? 'edit_route.range_start' : 'edit_route.range_end')}
      min={0}
      max={last}
      value={which === 'lo' ? lo : hi}
      disabled={disabled}
      onFocus={() => setActiveKnob(which)}
      onChange={(e) => setKnob(which, which === 'lo' ? Math.min(Number(e.target.value), hi) : Math.max(Number(e.target.value), lo))}
    />
  );

  return (
    <div>
      <span className="track-filters__readout" data-testid="edit-route-readout">{readout}</span>
      <div className="edit-route__slider">
        {step(-1)}
        <div className="track-filters__track-wrap">
          <div className="track-filters__track" />
          {range ? (
            <>
              <div className="track-filters__fill" style={{ left: `${(lo / last) * 100}%`, right: `${100 - (hi / last) * 100}%` }} />
              {end('lo')}
              {end('hi')}
            </>
          ) : (
            <input
              type="range"
              className="track-filters__range edit-route__knob--active"
              aria-label={t('edit_route.knob')}
              min={0}
              max={last}
              step={tool === 'split' || isSmooth(tool) ? 'any' : 1}
              value={at}
              disabled={disabled}
              onChange={(e) => setAt(Number(e.target.value))}
            />
          )}
        </div>
        {step(1)}
      </div>
    </div>
  );
}

/** What acts on the whole route, at the panel's foot as in Draw. */
export function EditRouteSteps({ session, disabled }: { session: RouteSession; disabled: boolean }) {
  return (
    <div className="draw-steps" role="group" aria-label={t('draw.group.route')}>
      <Step icon={Undo2} label={t('draw.undo')} disabled={disabled || !session.canUndo} onClick={session.undo} />
      <Step icon={Redo2} label={t('draw.redo')} disabled={disabled || !session.canRedo} onClick={session.redo} />
      <Step icon={RotateCcw} label={t('edit_route.reset')} title={t('edit_route.reset_title')} disabled={disabled || !session.resettable} onClick={session.reset} />
    </div>
  );
}
