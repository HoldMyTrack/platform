import type { LegMode } from './drawing.ts';
import type { PathKind } from './pathKinds.ts';

/** How two points are joined: along one kind of path, or by a straight line. */
export type Join = { mode: 'paths'; kind: string } | { mode: 'freehand' };

/** The joining row's choices, in order: every kind the server offers, then the straight line. */
export function joinChoices(kinds: readonly PathKind[]): Join[] {
  return [...kinds.map(({ id }): Join => ({ mode: 'paths', kind: id })), { mode: 'freehand' }];
}

/** The join a mode and a kind make: a straight line follows no kind. */
export function joinOf(mode: LegMode, kind: string): Join {
  return mode === 'paths' ? { mode, kind } : { mode };
}

export function sameJoin(a: Join | null, b: Join): boolean {
  return a !== null && a.mode === b.mode && (a.mode !== 'paths' || b.mode !== 'paths' || a.kind === b.kind);
}
