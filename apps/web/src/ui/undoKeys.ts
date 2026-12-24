type UndoKeyEvent = Pick<KeyboardEvent, 'metaKey' | 'ctrlKey' | 'shiftKey' | 'key' | 'code'>;

/**
 * What a key press asks an editor for: Cmd/Ctrl+Z undoes, with Shift it redoes. `key` is the
 * letter the layout types, so a layout with no Latin letters (Russian, on Windows and Linux) goes
 * by where Z is instead; a Latin one keeps its own Z (a German keyboard's is elsewhere).
 */
export function undoKey(event: UndoKeyEvent): 'undo' | 'redo' | null {
  if (!event.metaKey && !event.ctrlKey) return null;
  const latin = /^[a-z]$/i.test(event.key);
  if (latin ? event.key.toLowerCase() !== 'z' : event.code !== 'KeyZ') return null;
  return event.shiftKey ? 'redo' : 'undo';
}

/** The fields whose own undo the keys belong to. A slider or a checkbox keeps the focus after a
 *  click and has none. */
export const TEXT_FIELDS = 'input:not([type="range"], [type="checkbox"], [type="radio"]), textarea, select, [contenteditable="true"]';
