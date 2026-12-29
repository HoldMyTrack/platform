import type { MessageKey } from '../i18n/en.ts';

/** The sections of Draw's and Edit's panels, of which at most one is open. */
export type PanelSectionId = 'track' | 'photos' | 'route';

/** What a click on a section's heading leaves open: that section in the other's place, or none when it was the open one. */
export function toggledSection(open: PanelSectionId | null, clicked: PanelSectionId): PanelSectionId | null {
  return open === clicked ? null : clicked;
}

/** The field of the Track section, closed in Draw at first, that `blocker` (draw/saving.ts) waits for; null when it waits for something else too. */
export function blockerField(blocker: MessageKey | null): 'name' | 'date' | null {
  switch (blocker) {
    case 'draw.plan_needs_name':
      return 'name';
    case 'draw.save_needs_date':
    case 'draw.save_date_range':
      return 'date';
    default:
      return null;
  }
}

/** What a closed section says is in it, leaving out what is empty. */
export function sectionSummary(parts: readonly string[]): string {
  return parts.map((part) => part.trim()).filter(Boolean).join(' · ');
}
