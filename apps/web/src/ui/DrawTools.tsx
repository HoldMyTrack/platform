import type { Dispatch } from 'react';
import { ArrowLeftRight, Crop, Link, MapPinPlus, MapPinX, Move, Redo2, Route, Spline, Split, Trash2, Undo2, Unlink, type LucideIcon } from 'lucide-react';
import { DRAW_TOOL_GROUPS, isDrawTool, isRangeTool, rangeStep, type DrawTool } from '../draw/drawTools.ts';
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
  add: { icon: MapPinPlus, name: 'edit_route.add_point', about: 'edit_route.about.add' },
  move: { icon: Move, name: 'edit_route.move_point', about: 'draw.about.move' },
  delete: { icon: MapPinX, name: 'edit_route.delete_point', about: 'edit_route.about.delete' },
  split: { icon: Split, name: 'edit_route.split', about: 'edit_route.about.split' },
};

const GROUP: Record<(typeof DRAW_TOOL_GROUPS)[number]['group'], MessageKey> = {
  draw: 'draw.group.draw',
  section: 'draw.group.section',
  point: 'draw.group.point',
};

interface DrawToolsProps {
  state: DrawState;
  tools: ToolSession;
}

/**
 * Draw's tools, in its panel (DrawPanel.tsx): every tool with its name, the picked one's
 * description, knobs and Apply. A Draw tool has no Apply: its
 * clicks on the map add legs.
 */
export function DrawTools({ state, tools }: DrawToolsProps) {
  const { drawing } = state;
  const { tool, knobs, outcome } = tools;
  const n = drawing.points.length;
  const last = Math.max(n - 1, 0);
  const shown = tools.preview ?? drawing;
  const finding = pathAsks(shown).length > 0;
  const pointOf = (i: number) => t('edit_route.point_of', { i: String(i + 1), n: String(n) });

  return (
    <section className="draw-tools" aria-labelledby="draw-tools-title">
      <h3 id="draw-tools-title" className="draw-panel__section">{t('draw.tools_title')}</h3>

      {DRAW_TOOL_GROUPS.map(({ group, tools: list }) => (
        <div key={group} className="draw-tools__group" role="group" aria-label={t(GROUP[group])}>
          <span className="draw-tools__group-label">{t(GROUP[group])}</span>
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
        </div>
      ))}

      <div className="draw-tools__card">
        <p className="draw-tools__about">{t(TOOL[tool].about)}</p>

        {!isDrawTool(tool) && n >= 2 && isRangeTool(tool) && (
          <SectionKnobs drawing={drawing} a={Math.min(knobs.a, knobs.b)} b={Math.max(knobs.a, knobs.b)} onChange={(a, b) => tools.setKnobs({ a, b })} />
        )}
        {tool === 'add' && n >= 2 && (
          <Knob
            label={t('edit_route.knob')}
            value={knobs.a}
            max={last}
            step={0.01}
            text={t('edit_route.between_points', { a: String(Math.floor(knobs.a) + 1), b: String(Math.min(Math.floor(knobs.a) + 2, n)) })}
            onChange={(a) => tools.setKnobs({ ...knobs, a })}
          />
        )}
        {(tool === 'delete' || tool === 'split') && n >= 2 && (
          <Knob label={t('edit_route.knob')} value={knobs.a} max={last} step={1} text={pointOf(knobs.a)} onChange={(a) => tools.setKnobs({ ...knobs, a })} />
        )}

        {tool === 'bridge' && (
          <div className="draw-tools__join" role="radiogroup" aria-label={t('draw.join')}>
            <span className="draw-tools__group-label">{t('draw.join')}</span>
            <div className="draw-tools__segmented">
              <button type="button" role="radio" aria-checked={tools.join === 'freehand'} onClick={() => tools.setJoin('freehand')}>{t('draw.join_straight')}</button>
              <button type="button" role="radio" aria-checked={tools.join === 'paths'} onClick={() => tools.setJoin('paths')}>{t('draw.join_paths')}</button>
            </div>
          </div>
        )}

        {finding && <p className="draw-tools__reason" role="status">{t('draw.finding_paths')}</p>}
        {outcome && (
          <div className="draw-tools__apply">
            {/* Move point's description says it already. */}
            {'reason' in outcome && outcome.reason !== 'edit_route.reason.move_drag' && <p className="draw-tools__reason" role="status">{t(outcome.reason)}</p>}
            <button type="button" className="draw-panel__primary draw-panel__primary--wide" disabled={!('action' in outcome)} onClick={tools.apply}>
              {t('edit_route.apply')}
            </button>
            {tools.preview && (
              <button type="button" className="draw-tools__cancel" onClick={tools.cancel}>{t('common.cancel')}</button>
            )}
          </div>
        )}
      </div>
    </section>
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
        <span className="draw-tools__group-label">{t('draw.section')}</span>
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

function Knob({ label, value, max, step, text, onChange }: { label: string; value: number; max: number; step: number; text: string; onChange: (v: number) => void }) {
  return (
    <div className="draw-tools__knob">
      <span className="draw-tools__knob-head" aria-hidden="true">
        <span className="draw-tools__group-label">{label}</span>
        <span className="draw-tools__knob-value">{text}</span>
      </span>
      <input type="range" aria-label={label} aria-valuetext={text} min={0} max={max} step={step} value={value} onChange={(e) => onChange(Number(e.target.value))} />
    </div>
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
