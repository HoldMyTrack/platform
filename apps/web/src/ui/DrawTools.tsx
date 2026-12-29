import type { Dispatch } from 'react';
import { ArrowLeftRight, Bike, MapPinPlus, MapPinX, Move, Redo2, Road, Route, Slash, Trash2, Trees, Undo2, type LucideIcon } from 'lucide-react';
import { isDrawTool, POINT_TOOLS } from '../draw/drawTools.ts';
import { joinChoices, joinOf, sameJoin, type Join } from '../draw/joins.ts';
import { PATH_KINDS } from '../draw/pathKinds.ts';
import type { ToolSession } from '../draw/useDrawTool.ts';
import type { DrawAction, DrawState } from '../draw/drawing.ts';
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

// By the server's id (pathserver.Kinds); a kind this build doesn't know gets the plain one.
const KIND_ICON: Record<string, LucideIcon> = { trails: Trees, bike: Bike, roads: Road };

interface DrawToolsProps {
  state: DrawState;
  dispatch: Dispatch<DrawAction>;
  tools: ToolSession;
}

/**
 * Draw's tools, in its panel (DrawPanel.tsx): how the next point is joined, with what the picked
 * one does under it, and a point's tools. They work on the map (drawTools.ts). With a point's tool
 * in hand no join is pressed, and picking one goes back to drawing.
 */
export function DrawTools({ state, dispatch, tools }: DrawToolsProps) {
  const { drawing } = state;
  const { tool } = tools;
  const pickJoin = (join: Join) => {
    if (join.mode === 'paths') dispatch({ type: 'kind', kind: join.kind });
    tools.pick(join.mode);
  };

  return (
    <>
      <fieldset className="draw-group">
        <legend className="draw-group__title">{t('draw.group.draw')}</legend>
        <JoinRow label={t('draw.join')} value={isDrawTool(tool) ? joinOf(tool, state.nextKind) : null} onPick={pickJoin} />
        {isDrawTool(tool) && <p className="draw-group__about">{t(tool === 'paths' ? 'draw.about.paths' : 'draw.about.freehand')}</p>}
      </fieldset>
      <fieldset className="draw-group">
        <legend className="draw-group__title">{t('draw.group.edit')}</legend>
        <ToolList tools={POINT_TOOLS} looks={POINT_TOOL} value={tool} onPick={tools.pick} disabled={drawing.points.length === 0} />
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
  disabled?: boolean;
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
            disabled={disabled}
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

interface JoinRowProps {
  /** What is being joined, for a screen reader. */
  label: string;
  /** Null presses none. */
  value: Join | null;
  onPick: (join: Join) => void;
  disabled?: boolean;
}

/** How points are joined, whatever the track's type: Draw's next leg, and Bridge's section. */
export function JoinRow({ label, value, onPick, disabled = false }: JoinRowProps) {
  return (
    <div className="draw-tools__segmented" role="radiogroup" aria-label={label}>
      {joinChoices(PATH_KINDS).map((join) => {
        const kind = join.mode === 'paths' ? PATH_KINDS.find(({ id }) => id === join.kind) : undefined;
        return (
          <Choice
            key={kind ? `kind-${kind.id}` : 'straight'}
            icon={kind ? (KIND_ICON[kind.id] ?? Route) : Slash}
            label={kind ? kind.label : t('draw.join_straight')}
            checked={sameJoin(value, join)}
            disabled={disabled}
            onClick={() => onPick(join)}
          />
        );
      })}
    </div>
  );
}

export function Choice({ icon: Icon, label, checked, disabled, onClick }: { icon: LucideIcon; label: string; checked: boolean; disabled?: boolean; onClick: () => void }) {
  return (
    <button type="button" role="radio" aria-checked={checked} disabled={disabled} onClick={onClick}>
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
