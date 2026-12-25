import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import type { Map as MapLibreMap } from 'maplibre-gl';
import { MapPin, Search, X } from 'lucide-react';
import { searchPlaces, type Place } from '../api.ts';
import { APP_FLIGHT, flyToBBox } from '../map/bbox.ts';
import { announcement, creditLine, currentAnswer, keepsPin, placeBox, reusesOutcome, searchText, viewParam, type Answer } from '../map/placeSearch.ts';
import { setSearchedPlace } from '../map/searchedPlace.ts';
import { t, tn } from '../i18n/index.ts';
import { useDismiss } from './useDismiss.ts';

/** Where the last search stands, with the text it asked for. */

/**
 * The map's place search (SPEC.md FR-4.15), first in its top-left row. It asks only when the
 * person submits, never as they type, as Nominatim's usage policy requires. Picking a place flies
 * there as a move of the person's own, so the list follows it, and pins it (searchedPlaceGroup.ts)
 * while the box still says the search it was picked from: any edit that changes that takes it away.
 */
export function PlaceSearch({ map, isDemo }: { map: MapLibreMap; isDemo: boolean }) {
  const [text, setText] = useState('');
  const [answer, setAnswer] = useState<Answer | null>(null);
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const input = useRef<HTMLInputElement>(null);
  const resultsId = useId();
  const request = useRef<AbortController | null>(null);
  /** The view and text of the request in flight or last answered. */
  const asked = useRef<string | null>(null);
  /** The search the pinned place was picked from, or null with no pin. */
  const pinnedFor = useRef<string | null>(null);
  // The box goes empty with the controls (Edit takes their place), and the pin with it.
  useEffect(
    () => () => {
      request.current?.abort();
      setSearchedPlace(map, null);
    },
    [map],
  );
  const current = currentAnswer(answer, text);
  const shown = open && current !== null;
  useDismiss(root, shown, setOpen);

  const submit = (event: FormEvent) => {
    event.preventDefault();
    const q = searchText(text);
    if (q === '') return;
    const b = map.getBounds();
    const bbox = viewParam(b.getWest(), b.getSouth(), b.getEast(), b.getNorth());
    const key = `${bbox} ${q}`;
    setOpen(true);
    if (key === asked.current) return;
    asked.current = key;
    request.current?.abort();
    const controller = new AbortController();
    request.current = controller;
    setAnswer({ q, state: 'loading' });
    searchPlaces(q, bbox, controller.signal)
      .then((result) => {
        if (!reusesOutcome(result.source)) asked.current = null;
        setAnswer({ q, state: 'done', result });
      })
      .catch((err: unknown) => {
        if (controller.signal.aborted) return;
        if (!reusesOutcome('failed')) asked.current = null;
        setAnswer({ q, state: 'failed', message: err instanceof Error ? err.message : String(err) });
      });
  };

  const unpin = () => {
    pinnedFor.current = null;
    setSearchedPlace(map, null);
  };

  const pick = (place: Place) => {
    // The result that held the focus goes with the list: the box takes it back first, since its
    // focus opens the list.
    input.current?.focus();
    setOpen(false);
    pinnedFor.current = current?.q ?? null;
    setSearchedPlace(map, place);
    flyToBBox(map, placeBox(place.bbox), { [APP_FLIGHT]: false });
  };

  const clear = () => {
    request.current?.abort();
    asked.current = null;
    unpin();
    setText('');
    setAnswer(null);
    setOpen(false);
  };

  // The ✕ that held the focus is gone with the text: the box takes it, ready for the next search.
  const clearByButton = () => {
    clear();
    input.current?.focus();
  };

  return (
    <div className="place-search" ref={root} data-testid="place-search">
      <form className="place-search__box" role="search" onSubmit={submit}>
        <Search size={16} className="place-search__icon" aria-hidden="true" />
        <input
          ref={input}
          className="place-search__input"
          type="search"
          enterKeyHint="search"
          value={text}
          placeholder={t('place_search.placeholder')}
          aria-label={t('place_search.label')}
          aria-controls={resultsId}
          maxLength={200}
          onChange={(e) => {
            // Emptied by hand: the answer goes too.
            if (e.target.value === '') clear();
            else {
              if (pinnedFor.current !== null && !keepsPin(pinnedFor.current, e.target.value)) unpin();
              setText(e.target.value);
            }
          }}
          onKeyDown={(e) => {
            // A held Enter searches once: its repeats would each ask again after an answer from
            // the outlines, and use up the hour's searches.
            if (e.key === 'Enter' && e.repeat) {
              e.preventDefault();
              return;
            }
            // With the results open, Escape closes them and keeps the text; the next one empties
            // the box. Either is marked handled, or the editing panel would close on it too.
            if (e.key === 'Escape' && (shown || text !== '')) {
              e.preventDefault();
              if (shown) setOpen(false);
              else clear();
            }
          }}
          // A click too: after a pick the box keeps the focus with the list closed.
          onFocus={() => current !== null && setOpen(true)}
          onClick={() => current !== null && setOpen(true)}
          data-testid="place-search-input"
        />
        {text !== '' && (
          <button type="button" className="place-search__clear" onClick={clearByButton} aria-label={t('place_search.clear')} data-testid="place-search-clear">
            <X size={16} aria-hidden="true" />
          </button>
        )}
      </form>
      <div id={resultsId}>{shown && <Results answer={current} isDemo={isDemo} onPick={pick} />}</div>
      <p className="place-search__announce" role="status">
        {shown ? spoken(current) : ''}
      </p>
    </div>
  );
}

function spoken(answer: Answer): string {
  const said = announcement(answer);
  if (said === null) return '';
  if (said.key === 'found') return tn('place_search.found', said.n);
  return t(`place_search.${said.key}`);
}

const CREDIT = { nominatim: 'place_search.by_nominatim', outlines: 'place_search.outlines', outlinesDemo: 'place_search.outlines_demo' } as const;

function Results({ answer, isDemo, onPick }: { answer: Answer; isDemo: boolean; onPick: (place: Place) => void }) {
  if (answer.state === 'loading') {
    return (
      <div className="place-search__results" data-testid="place-search-results">
        <p className="place-search__note">{t('place_search.searching')}</p>
      </div>
    );
  }
  if (answer.state === 'failed') {
    return (
      <div className="place-search__results" role="alert" data-testid="place-search-results">
        <p className="place-search__note place-search__note--failed">{answer.message}</p>
      </div>
    );
  }
  const { places, source } = answer.result;
  return (
    <div className="place-search__results" data-testid="place-search-results">
      {places.length === 0 ? (
        <p className="place-search__note">{t('place_search.none')}</p>
      ) : (
        <ul className="place-search__list">
          {places.map((place, i) => (
            <li key={`${i}-${place.lat},${place.lon}`}>
              <button type="button" className="place-search__place" onClick={() => onPick(place)} data-testid="place-search-place">
                <MapPin size={16} className="place-search__pin" aria-hidden="true" />
                <span className="place-search__text">
                  <span className="place-search__name">{place.name}</span>
                  {place.detail !== '' && <span className="place-search__detail">{place.detail}</span>}
                </span>
              </button>
            </li>
          ))}
        </ul>
      )}
      {/* Both answers are OpenStreetMap data, so both carry its credit. */}
      <p className="place-search__source" data-testid="place-search-source">
        {t(CREDIT[creditLine(source, isDemo)])} ·{' '}
        <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noreferrer">
          {t('place_search.osm_contributors')}
        </a>
      </p>
    </div>
  );
}
