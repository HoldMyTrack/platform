import type { UnitSystem } from './units.ts';
import { lang, t } from '../i18n/index.ts';
import { typeLabel } from './trackTypes.ts';
import { distanceBandParts, distanceParts, durationParts, totalDistanceParts, type DistanceParts } from './formatParts.ts';
import { trackTimeZone } from './timeZone.ts';

/**
 * Display formatting for real track rows and totals. Kept apart from api.ts so the
 * transport layer stays about the wire shape and nothing else, and apart from units.ts so
 * this stays plain, React-free presentation logic — `system` is just a parameter here, not
 * something this file resolves for itself.
 *
 * Every metric the backend serves is nullable (IMPLEMENTATION.md §3.3), so
 * each of these takes `number | null` and renders an em dash rather than a fabricated zero.
 *
 * Every distance formatter below takes a `UnitSystem` (units.ts) and returns
 * the **full string including its own unit suffix** ("12.3 km" / "7.6 mi") — never a bare
 * number a caller appends a hardcoded "km"/"m" to. That hardcoded-suffix pattern is exactly
 * what let the map's own ScaleControl drift to a hardcoded, wrong default for so long
 * unnoticed (see useMapInstance.ts) — a formatter that owns its own suffix can't drift that
 * way, since there's nowhere else for the unit to be decided.
 *
 * What each number formatter decides is formatParts.ts, shared with Android; this file writes it
 * in the language. services/server/internal/web/format.go ports these for the server-rendered
 * pages, so a change here changes there too.
 */

const EM_DASH = '—';

const METERS_PER_FOOT = 0.3048;

export function unitLabel(system: UnitSystem): string {
  return system === 'imperial' ? t('unit.mi') : t('unit.km');
}

/** The short meters/feet unit — for a caller that needs just the label
 *  (PrivateLocationsPanel.tsx's radius readout, a number shown beside a slider). */
export function elevationUnitLabel(system: UnitSystem): string {
  return system === 'imperial' ? t('unit.ft') : t('unit.m');
}

/** Bare numeric conversion, not a formatter — no rounding, no unit suffix. For a meters value
 *  a caller rounds and labels itself (PrivateLocationsPanel.tsx's radius), unlike every
 *  formatter below, which only ever produces a final display string. */
export function metersToFeet(meters: number): number {
  return meters / METERS_PER_FOOT;
}

/**
 * A track's start, from its `startedLocal` (IMPLEMENTATION.md §4.30): a row's fallback primary
 * line for a track with no name set (TracksPanel.tsx prefers `track.name` when present — §4.7).
 * The full datetime, not a bare date, since it's carrying the whole "when" on its own. Read and
 * written as UTC, so it shows exactly the clock time given.
 */
export function formatStarted(local: string): string {
  return dateAndTime(`${local}Z`, 'UTC');
}

/** A photo's capture time, in `timeZone`, its track's. */
export function formatTakenAt(iso: string, timeZone: string): string {
  return dateAndTime(iso, trackTimeZone(timeZone));
}

function dateAndTime(iso: string, zone: string | undefined): string {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return cached(`started|${zone ?? ''}`, () =>
    new Intl.DateTimeFormat(lang, { day: 'numeric', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit', ...(zone !== undefined && { timeZone: zone }) }),
  ).format(d);
}

/**
 * Formatters by what they format: setting one up is slow (`toLocaleString` with options builds a
 * new one on every call), and a list of 1,000 rows formats a date and two numbers in each, again
 * on every reload of the area.
 */
const formatters = new Map<string, Intl.DateTimeFormat | Intl.NumberFormat>();
function cached<F extends Intl.DateTimeFormat | Intl.NumberFormat>(key: string, make: () => F): F {
  let f = formatters.get(key) as F | undefined;
  if (f === undefined) {
    f = make();
    formatters.set(key, f);
  }
  return f;
}

/** The time of day of `ms` (epoch milliseconds) in `timeZone`, a track's own: the times of
 *  its points and photos in the Edit window. */
export function formatClockTime(ms: number, timeZone: string): string {
  const zone = trackTimeZone(timeZone);
  return cached(`clock|${zone ?? ''}`, () => new Intl.DateTimeFormat(lang, { hour: '2-digit', minute: '2-digit', ...(zone !== undefined && { timeZone: zone }) })).format(ms);
}

/** `distanceValue` returns just the number (no unit suffix) — for the one place
 *  (DistanceFilter.tsx's range-slider readout) that wants a single shared suffix at the end
 *  of a range ("5 – 20 km") rather than one per value. Every other caller wants
 *  `formatDistance`, which includes its own suffix. */
export function distanceValue(meters: number, system: UnitSystem): string {
  return written(distanceParts(meters, system));
}

/** An end of the Distance filter's band, the number alone (distanceBandParts). */
export function distanceBandValue(meters: number, system: UnitSystem): string {
  return written(distanceBandParts(meters, system));
}

function written(parts: DistanceParts): string {
  const { minDecimals, maxDecimals, grouping } = parts;
  return cached(`number|${minDecimals}|${maxDecimals}|${grouping}`, () =>
    new Intl.NumberFormat(lang, { minimumFractionDigits: minDecimals, maximumFractionDigits: maxDecimals, useGrouping: grouping }),
  ).format(parts.value);
}

function withUnit(parts: DistanceParts): string {
  return `${written(parts)} ${t(`unit.${parts.unit}`)}`;
}

export function formatDistance(meters: number | null, system: UnitSystem): string {
  if (meters === null) return EM_DASH;
  return withUnit(distanceParts(meters, system));
}

/** "3h 52m" / "43m" / "20s". */
export function formatDuration(seconds: number | null): string {
  if (seconds === null) return EM_DASH;
  const parts = durationParts(seconds);
  switch (parts.key) {
    case 'duration.hm':
      return t(parts.key, parts.args);
    case 'duration.m':
      return t(parts.key, parts.args);
    case 'duration.s':
      return t(parts.key, parts.args);
  }
}

/**
 * A total distance, rounded for a one-line stats display: the Tracks panel's footer and
 * Library's. A total is never null; a sum over no tracks is 0.
 *
 * Distance keeps one decimal below 10 (km or mi): rounding a real but small history to a
 * flat "0 km" reads as broken, where "0.5 km" reads as a short one.
 */
export function formatTotalDistance(meters: number, system: UnitSystem): string {
  return withUnit(totalDistanceParts(meters, system));
}

/** "Jun 3, 2026" in the page's language — the Dates filter's labels (TrackFilters.tsx). Takes
 *  a YYYY-MM-DD day, read as UTC so the label is exactly that calendar day in every browser time
 *  zone. */
export function formatShortDate(date: string): string {
  return new Date(`${date}T00:00:00Z`).toLocaleDateString(lang, { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' });
}

/** "Jun 3", or "Jun 3, 2025" outside `today`'s year: a filter button's value, kept short so the
 *  filter row fits one line. */
export function formatFilterDate(date: string, today: string): string {
  const sameYear = date.slice(0, 4) === today.slice(0, 4);
  return new Date(`${date}T00:00:00Z`).toLocaleDateString(lang, { day: 'numeric', month: 'short', ...(!sameYear && { year: 'numeric' }), timeZone: 'UTC' });
}

/** An `track_type`'s name, as the server gave it (trackTypes.ts). */
export function formatTrackType(trackType: string): string {
  return typeLabel(trackType);
}
