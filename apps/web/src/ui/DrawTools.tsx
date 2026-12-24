import type { Dispatch } from 'react';
import { ArrowLeftRight, Bike, MapPinPlus, MapPinX, Move, Redo2, Road, Route, Spline, Trash2, Trees, Undo2, type LucideIcon } from 'lucide-react';
import { DRAW_TOOLS, isDrawTool, POINT_TOOLS, type DrawTool } from '../draw/drawTools.ts';
import { PATH_KINDS } from '../draw/pathKinds.ts';
import type { ToolSession } from '../draw/useDrawTool.ts';
import { pathAsks, type DrawAction, type DrawState } from '../draw/drawing.ts';
import type { MessageKey } from '../i18n/en.ts';
import { t } from '../i18n/index.ts';

// Edit route's icons and names (RouteEditor.tsx), and two for drawing.
const TOOL: Record<DrawTool, { icon: LucideIcon; name: MessageKey; about: MessageKey }> = {
  paths: { icon: Route, name: 'draw.mode_paths', about: 'draw.about.paths' },
  freehand: { icon: Spline, name: 'draw.mode_freehand', about: 'draw.about.freehand' },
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
 * one's row its description. They work on the map (drawTools.ts).
 */
export function DrawTools({ state, dispatch, tools }: DrawToolsProps) {
  const { drawing } = state;
  const { tool } = tools;
  const n = drawing.points.length;
  const finding = pathAsks(drawing).length > 0;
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
      {tool === 'paths' && list.includes(tool) && <PathKinds value={state.nextKind} onChange={(kind) => dispatch({ type: 'kind', kind })} />}
      {list.includes(tool) && (
        <div className="draw-tools__card">
          <p className="draw-tools__about">{t(TOOL[tool].about)}</p>
          {finding && <p className="draw-tools__reason" role="status">{t('draw.finding_paths')}</p>}
        </div>
      )}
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
      </fieldset>
    </>
  );
}

/** The kind of path the next leg follows, whatever the track's type. */
function PathKinds({ value, onChange }: { value: string; onChange: (kind: string) => void }) {
  return (
    <div className="draw-tools__segmented" role="radiogroup" aria-label={t('draw.kind')}>
      {PATH_KINDS.map(({ id, label }) => (
        <KindChoice key={id} icon={KIND_ICON[id] ?? Route} label={label} checked={id === value} onClick={() => onChange(id)} />
      ))}
    </div>
  );
}

function KindChoice({ icon: Icon, label, checked, onClick }: { icon: LucideIcon; label: string; checked: boolean; onClick: () => void }) {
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
