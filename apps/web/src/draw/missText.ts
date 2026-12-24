import type { MessageKey } from '../i18n/en.ts';
import type { Miss } from './drawing.ts';

const TEXT: Record<Miss, MessageKey> = {
  no_path: 'draw.miss.no_path',
  too_long: 'draw.miss.too_long',
  unavailable: 'draw.miss.unavailable',
  limited: 'draw.miss.limited',
};

/** Why a leg that should follow paths is straight. `added` is one a click has added, which ran past
 *  the circle around the last point when it is too long; other legs have no circle to name. */
export function missText(miss: Miss, added = false): MessageKey {
  return miss === 'too_long' && added ? 'draw.miss.outside_circle' : TEXT[miss];
}
