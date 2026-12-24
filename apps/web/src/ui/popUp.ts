import { t } from '../i18n/index.ts';

/** Shows `text` as the header's notifications pop up (static/notifications.js): it goes by itself
 *  after a few seconds, and the bell doesn't list it. */
export function popUp(text: string): void {
  window.dispatchEvent(new CustomEvent('hmt:pop-up', { detail: { text, close: t('common.close') } }));
}
