import type { Dispatch } from 'react';
import { ArrowLeftRight, Bike, MapPinPlus, MapPinX, Move, Redo2, Road, Route, Spline, Trash2, Trees, Undo2, type LucideIcon } from 'lucide-react';
import { DRAW_TOOLS, isDrawTool, POINT_TOOLS, type DrawTool } from '../draw/drawTools.ts';
import { PATH_KINDS } from '../draw/pathKinds.ts';
import type { ToolSession } from '../draw/useDrawTool.ts';
import { pathAsks, type DrawAction, type DrawState } from '../draw/drawing.ts';
import type { MessageKey } from '../i18n/en.ts';
import { t } from '../i18n/index.ts';

export interface ToolLook {
  icon: LucideIcon;
  name: MessageKey;
}

/** A point's tools, while drawing and on a saved track (EditRouteTools.tsx). The hint over the map
 *  says all there is to them. */
export const POINT_TOOL: Record<'add' | 'move' | 'delete', ToolLook> = {
  add: { icon: MapPinPlus, name: 'edit_route.add_point' },
  move: { icon: Move, name: 'edit_route.move_point' },
  delete: { icon: MapPinX, name: 'edit_route.delete_point' },
};

const TOOL: Record<DrawTool, ToolLook & { about?: MessageKey }> = {
  paths: { icon: Route, name: 'draw.mode_paths', about: 'draw.about.paths' },
  freehand: { icon: Spline, name: 'draw.mode_freehand', about: 'draw.about.freehand' },
  ...POINT_TOOL,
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
 * one's row what it does. They work on the map (drawTools.ts).
 */
export function DrawTools({ state, dispatch, tools }: DrawToolsProps) {
  const { drawing } = state;
  const { tool } = tools;
  const n = drawing.points.length;
  const { about } = TOOL[tool];
  const finding = pathAsks(drawing).length > 0;
  const row = (list: readonly DrawTool[]) => (
    <>
      <ToolList tools={list} looks={TOOL} value={tool} onPick={tools.pick} disabled={(id) => n === 0 && !isDrawTool(id)} />
      {tool === 'paths' && list.includes(tool) && <PathKinds value={state.nextKind} onChange={(kind) => dispatch({ type: 'kind', kind })} />}
      {list.includes(tool) && about && <p className="draw-group__about">{t(about)}</p>}
      {list.includes(tool) && finding && <p className="draw-group__about" role="status">{t('draw.finding_paths')}</p>}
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

interface ToolListProps<T extends string> {
  tools: readonly T[];
  looks: Record<T, ToolLook>;
  /** The tool in hand, which may be another list's, or none. */
  value: string | null;
  onPick: (tool: T) => void;
  disabled?: boolean | ((tool: T) => boolean);
  /** Each button's test id, before its tool's name. */
  testId?: string;
}

/** Tools in a row, each with its name, the one in hand pressed. */
export function ToolList<T extends string>({ tools, looks, value, onPick, disabled = false, testId }: ToolListProps<T>) {
  return (
    <div className="draw-tools__list">
      {tools.map((id) => {
        const { icon: Icon, name } = looks[id];
        return (
          <button
            key={id}
            type="button"
            className="draw-tools__tool"
            aria-pressed={value === id}
            disabled={typeof disabled === 'function' ? disabled(id) : disabled}
            onClick={() => onPick(id)}
            data-testid={testId && `${testId}-${id}`}
          >
            <Icon size={16} aria-hidden="true" />
            {t(name)}
          </button>
        );
      })}
    </div>
  );
}

/** The kind of path to follow, whatever the track's type. */
export function PathKinds({ value, onChange }: { value: string; onChange: (kind: string) => void }) {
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

export function Step({ icon: Icon, label, title, disabled, danger, onClick }: { icon: LucideIcon; label: string; title?: string; disabled: boolean; danger?: boolean; onClick: () => void }) {
  return (
    <button type="button" title={title} className={`draw-steps__step${danger ? ' draw-steps__step--danger' : ''}`} disabled={disabled} onClick={onClick}>
      <Icon size={16} aria-hidden="true" />
      {label}
    </button>
  );
}
