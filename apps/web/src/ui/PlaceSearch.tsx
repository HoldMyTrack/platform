import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import type { Map as MapLibreMap } from 'maplibre-gl';
import { MapPin, Search, X } from 'lucide-react';
import { searchPlaces, type Place, type PlaceSearchResult } from '../api.ts';
import { APP_FLIGHT, flyToBBox } from '../map/bbox.ts';
import { keepsPin, placeBox, reusesOutcome, searchText, viewParam } from '../map/placeSearch.ts';
import { setSearchedPlace } from '../map/searchedPlace.ts';
import { t, tn } from '../i18n/index.ts';
import { useDismiss } from './useDismiss.ts';

/** Where the last search stands, with the text it asked for. */
type Answer = { q: string } & ({ state: 'loading' } | { state: 'done'; result: PlaceSearchResult } | { state: 'failed'; message: string });

/**
 * The map's place search (SPEC.md FR-4.15), first in its top-left row. It asks only when the
 * person submits, never as they type, as Nominatim's usage policy requires. Picking a place flies
 * there as a move of the person's own, so the list follows it, and pins it (searchedPlaceGroup.ts)
 * while the box still says the search it was picked from: any edit that changes that takes it away.
 */
export function PlaceSearch({ map }: { map: MapLibreMap }) {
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
  useDismiss(root, open, setOpen);
  // The box goes empty with the controls (Edit takes their place), and the pin with it.
  useEffect(
    () => () => {
      request.current?.abort();
      setSearchedPlace(map, null);
    },
    [map],
  );
  // The answer belongs to the text it asked for: once the box says something else, it goes
  // unseen until that is asked, or the text is back.
  const current = answer !== null && answer.q === searchText(text) ? answer : null;
  const shown = open && current !== null;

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
            // Emptied by hand or by the browser's own Escape on a search box: the answer goes too.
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
            // With the results open, Escape closes them and keeps the text.
            if (e.key === 'Escape' && shown) {
              e.preventDefault();
              setOpen(false);
            }
          }}
          onFocus={() => current !== null && setOpen(true)}
          data-testid="place-search-input"
        />
        {text !== '' && (
          <button type="button" className="place-search__clear" onClick={clearByButton} aria-label={t('place_search.clear')} data-testid="place-search-clear">
            <X size={16} aria-hidden="true" />
          </button>
        )}
      </form>
      <div id={resultsId}>{shown && <Results answer={current} onPick={pick} />}</div>
      <p className="place-search__announce" role="status">
        {shown ? announcement(current) : ''}
      </p>
    </div>
  );
}

/** What a screen reader hears as the answer changes; a failure is the results' own alert. */
function announcement(answer: Answer): string {
  if (answer.state === 'loading') return t('place_search.searching');
  if (answer.state === 'failed') return '';
  const n = answer.result.places.length;
  return n === 0 ? t('place_search.none') : tn('place_search.found', n);
}

function Results({ answer, onPick }: { answer: Answer; onPick: (place: Place) => void }) {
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
        {source === 'outlines' ? t('place_search.outlines') : t('place_search.by_nominatim')} ·{' '}
        <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noreferrer">
          {t('place_search.osm_contributors')}
        </a>
      </p>
    </div>
  );
}
