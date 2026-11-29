import { useCallback, useMemo } from 'react';
import type { TypeFacet } from './trackFacets.ts';
import { formatTrackType } from './format.ts';
import { SearchPicker, type PickerOption } from './SearchPicker.tsx';
import { canAddType, typeKeywords, typeOptions } from './pickerSearch.ts';
import { t } from '../i18n/index.ts';

interface TrackTypePickerProps {
  /** The raw `track_type` value, e.g. "dog_walk" or "Solowheel". */
  value: string;
  onChange: (type: string) => void;
  /** Every type already in this account's loaded tracks, with how many use it — the
   *  same facets the Tracks panel's Type dropdown is built from (trackFacets.ts). */
  known: TypeFacet[];
  labelledBy: string;
  maxLength: number;
  /** What the closed picker shows while `value` is `''` — a mixed group's "Mixed types". */
  emptyLabel?: string;
}

function typeOption(type: string, count: number): PickerOption {
  return {
    value: type,
    label: formatTrackType(type) || type,
    detail: count > 0 ? String(count) : '',
    keywords: typeKeywords(type),
  };
}

/**
 * The Edit window's Type field (EditTrackWindow.tsx) — the same picker as Settings' Country and
 * Timezone (search-picker.js there), over this account's existing types (formatted, with how many tracks use each),
 * but open-ended: track_type is free-form (§4.7), not a controlled vocabulary, so any
 * search text that doesn't exactly match an existing type offers itself as a last "Add …" row
 * and saves exactly as typed. A value that isn't among the loaded types (just added, or
 * carried by a track whose type no other loaded track shares) still appears in the
 * list, so the current choice is always there to see.
 */
export function TrackTypePicker({ value, onChange, known, labelledBy, maxLength, emptyLabel }: TrackTypePickerProps) {
  const options = useMemo(() => typeOptions(value, known).map((f) => typeOption(f.type, f.count)), [known, value]);

  const createOption = useCallback(
    (text: string): PickerOption | null =>
      canAddType(text, maxLength) ? { value: text, label: t('picker.add_type', { type: text }), detail: t('picker.new'), keywords: [] } : null,
    [maxLength],
  );

  return (
    <SearchPicker
      options={options}
      value={value}
      onChange={onChange}
      labelledBy={labelledBy}
      searchLabel={t('picker.search_type')}
      noMatches={(query) => t('picker.no_type_matches', { query })}
      placeholder={t('picker.search_type')}
      {...(emptyLabel !== undefined && { emptyLabel })}
      createOption={createOption}
    />
  );
}
