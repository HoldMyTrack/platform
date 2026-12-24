import type { Dispatch } from 'react';
import { ArrowLeftRight, Bike, Crop, Link, MapPinPlus, MapPinX, Move, Redo2, Road, Route, Spline, Trash2, Trees, Undo2, Unlink, type LucideIcon } from 'lucide-react';
import { DRAW_TOOLS, isDrawTool, isRangeTool, POINT_TOOLS, RANGE_TOOLS, rangeStep, type DrawTool } from '../draw/drawTools.ts';
import { PATH_KINDS } from '../draw/pathKinds.ts';
import type { ToolSession } from '../draw/useDrawTool.ts';
import { metersTo, pathAsks, type DrawAction, type Drawing, type DrawState } from '../draw/drawing.ts';
import type { MessageKey } from '../i18n/en.ts';
import { t } from '../i18n/index.ts';
import { formatDistance } from './format.ts';
import { useUnitSystem } from './units.ts';

// Edit route's icons and names (RouteEditor.tsx), and two for drawing.
const TOOL: Record<DrawTool, { icon: LucideIcon; name: MessageKey; about: MessageKey }> = {
  paths: { icon: Route, name: 'draw.mode_paths', about: 'draw.about.paths' },
  freehand: { icon: Spline, name: 'draw.mode_freehand', about: 'draw.about.freehand' },
  chop: { icon: Crop, name: 'edit_route.chop', about: 'edit_route.about.chop' },
  bridge: { icon: Link, name: 'edit_route.bridge', about: 'edit_route.about.bridge' },
  break: { icon: Unlink, name: 'edit_route.break', about: 'edit_route.about.break' },
  add: { icon: MapPinPlus, name: 'edit_route.add_point', about: 'draw.about.add' },
  move: { icon: Move, name: 'edit_route.move_point', about: 'draw.about.move' },
  delete: { icon: MapPinX, name: 'edit_route.delete_point', about: 'draw.about.delete' },
};

// By the server's id (pathserver.Kinds); a kind this build doesn't know gets the plain one.
const KIND_ICON: Record<string, LucideIcon> = { trails: Trees, bike: Bike, roads: Road };

interface DrawToolsProps {
  state: DrawState;
  dispatch: Dispatch<DrawAction>;
  tools: ToolSession;
}

/**
 * Draw's tools, in its panel (DrawPanel.tsx): every tool with its name, and right under the picked
 * one's row its description, a section's knobs and Apply. The others work on the map alone
 * (drawTools.ts).
 */
export function DrawTools({ state, dispatch, tools }: DrawToolsProps) {
  const { drawing } = state;
  const { tool, knobs, outcome } = tools;
  const n = drawing.points.length;
  const shown = tools.preview ?? drawing;
  const finding = pathAsks(shown).length > 0;
  const kinds = <PathKinds value={state.nextKind} onChange={(kind) => dispatch({ type: 'kind', kind })} />;

  const card = (
    <div className="draw-tools__card">
      <p className="draw-tools__about">{t(TOOL[tool].about)}</p>

      {n >= 2 && isRangeTool(tool) && (
        <SectionKnobs drawing={drawing} a={Math.min(knobs.a, knobs.b)} b={Math.max(knobs.a, knobs.b)} onChange={(a, b) => tools.setKnobs({ a, b })} />
      )}
      {tool === 'bridge' && (
        <div className="draw-tools__join">
          <span className="draw-tools__label">{t('draw.join')}</span>
          <div className="draw-tools__segmented" role="radiogroup" aria-label={t('draw.join')}>
            <Choice icon={Spline} label={t('draw.join_straight')} checked={tools.join === 'freehand'} onClick={() => tools.setJoin('freehand')} />
            <Choice icon={Route} label={t('draw.join_paths')} checked={tools.join === 'paths'} onClick={() => tools.setJoin('paths')} />
          </div>
          {tools.join === 'paths' && kinds}
        </div>
      )}

      {finding && <p className="draw-tools__reason" role="status">{t('draw.finding_paths')}</p>}
      {outcome && (
        <div className="draw-tools__apply">
          {'reason' in outcome && <p className="draw-tools__reason" role="status">{t(outcome.reason)}</p>}
          <button type="button" className="draw-panel__primary draw-panel__primary--wide" disabled={!('action' in outcome)} onClick={tools.apply}>
            {t('edit_route.apply')}
          </button>
          {tools.preview && (
            <button type="button" className="draw-tools__cancel" onClick={tools.cancel}>{t('common.cancel')}</button>
          )}
        </div>
      )}
    </div>
  );
  const row = (list: readonly DrawTool[]) => (
    <>
      <div className="draw-tools__list">
        {list.map((id) => {
          const Icon = TOOL[id].icon;
          return (
            <button key={id} type="button" className="draw-tools__tool" aria-pressed={tool === id} disabled={n === 0 && !isDrawTool(id)} onClick={() => tools.pick(id)}>
              <Icon size={16} aria-hidden="true" />
              {t(TOOL[id].name)}
            </button>
          );
        })}
      </div>
      {tool === 'paths' && list.includes(tool) && kinds}
      {list.includes(tool) && card}
    </>
  );

  return (
    <>
      <fieldset className="draw-group">
        <legend className="draw-group__title">{t('draw.group.draw')}</legend>
        {row(DRAW_TOOLS)}
      </fieldset>
      <fieldset className="draw-group">
        <legend className="draw-group__title">{t('draw.group.edit')}</legend>
        {row(POINT_TOOLS)}
        {row(RANGE_TOOLS)}
      </fieldset>
    </>
  );
}

/** A section's two knobs on one line, as Edit route has them (RouteEditor.tsx, trackControls.css). */
function SectionKnobs({ drawing, a, b, onChange }: { drawing: Drawing; a: number; b: number; onChange: (a: number, b: number) => void }) {
  const units = useUnitSystem();
  const last = drawing.points.length - 1;
  const step = rangeStep(drawing.points.length);
  const at = (pos: number) => formatDistance(metersTo(drawing, pos), units);
  const knob = (label: string, value: number, side: string, set: (v: number) => void) => (
    <input
      type="range"
      className={`track-filters__range ${side}`}
      aria-label={label}
      aria-valuetext={at(value)}
      min={0}
      max={last}
      step={step}
      value={value}
      onChange={(e) => set(Number(e.target.value))}
    />
  );
  return (
    <div className="draw-tools__knob">
      <span className="draw-tools__knob-head" aria-hidden="true">
        <span className="draw-tools__label">{t('draw.section')}</span>
        <span className="draw-tools__knob-value">{at(a)} – {at(b)}</span>
      </span>
      <div className="track-filters__track-wrap">
        <div className="track-filters__track" />
        <div className="track-filters__fill" style={{ left: `${(a / last) * 100}%`, right: `${100 - (b / last) * 100}%` }} />
        {/* Together at the far end, only the first can move: it goes on top. */}
        {knob(t('edit_route.range_start'), a, a > last / 2 ? 'draw-tools__knob-top' : '', (v) => onChange(Math.min(v, b), b))}
        {knob(t('edit_route.range_end'), b, '', (v) => onChange(a, Math.max(v, a)))}
      </div>
    </div>
  );
}

/** The kind of path the next leg follows, whatever the track's type. */
function PathKinds({ value, onChange }: { value: string; onChange: (kind: string) => void }) {
  return (
    <div className="draw-tools__segmented" role="radiogroup" aria-label={t('draw.kind')}>
      {PATH_KINDS.map(({ id, label }) => (
        <Choice key={id} icon={KIND_ICON[id] ?? Route} label={label} checked={id === value} onClick={() => onChange(id)} />
      ))}
    </div>
  );
}

function Choice({ icon: Icon, label, checked, onClick }: { icon: LucideIcon; label: string; checked: boolean; onClick: () => void }) {
  return (
    <button type="button" role="radio" aria-checked={checked} onClick={onClick}>
      <Icon size={16} aria-hidden="true" />
      {label}
    </button>
  );
}

/** What acts on the whole route, beside Save at the panel's foot, so it is in reach wherever the
 *  panel is scrolled. */
export function DrawSteps({ state, dispatch, disabled }: { state: DrawState; dispatch: Dispatch<DrawAction>; disabled: boolean }) {
  const { drawing, past, future } = state;
  const n = drawing.points.length;
  return (
    <div className="draw-steps" role="group" aria-label={t('draw.group.route')}>
      <Step icon={Undo2} label={t('draw.undo')} disabled={disabled || past.length === 0} onClick={() => dispatch({ type: 'undo' })} />
      <Step icon={Redo2} label={t('draw.redo')} disabled={disabled || future.length === 0} onClick={() => dispatch({ type: 'redo' })} />
      <Step icon={ArrowLeftRight} label={t('draw.reverse')} disabled={disabled || n < 2} onClick={() => dispatch({ type: 'reverse' })} />
      <Step icon={Trash2} label={t('draw.clear')} disabled={disabled || n === 0} danger onClick={() => dispatch({ type: 'clear' })} />
    </div>
  );
}

function Step({ icon: Icon, label, disabled, danger, onClick }: { icon: LucideIcon; label: string; disabled: boolean; danger?: boolean; onClick: () => void }) {
  return (
    <button type="button" className={`draw-steps__step${danger ? ' draw-steps__step--danger' : ''}`} disabled={disabled} onClick={onClick}>
      <Icon size={16} aria-hidden="true" />
      {label}
    </button>
  );
}
