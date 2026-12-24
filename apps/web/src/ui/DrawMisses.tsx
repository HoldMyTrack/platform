import type { ToolSession } from '../draw/useDrawTool.ts';
import { transient, type Miss } from '../draw/drawing.ts';
import type { MessageKey } from '../i18n/en.ts';
import { t } from '../i18n/index.ts';

const MISS: Record<Miss, MessageKey> = {
  no_path: 'draw.miss.no_path',
  too_long: 'draw.miss.too_long',
  unavailable: 'draw.miss.unavailable',
  limited: 'draw.miss.limited',
};

/** Why legs that should follow paths are straight, with Try again where it can help. */
export function DrawMisses({ missed, tools }: { missed: readonly Miss[]; tools: ToolSession }) {
  return (
    <div className="draw-misses">
      {missed.map((miss) => <p key={miss}>{(miss === 'too_long' && tools.tooLong) || t(MISS[miss])}</p>)}
      {missed.some(transient) && (
        <button type="button" className="draw-tools__retry" onClick={tools.retryPaths}>{t('draw.retry_paths')}</button>
      )}
    </div>
  );
}
