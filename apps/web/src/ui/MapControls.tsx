import { useLayoutEffect, useRef, useState, type ReactNode, type RefObject } from 'react';
import type { Map as MapLibreMap } from 'maplibre-gl';
import type { MapMode } from '../map/mapMode.ts';
import type { Overlays } from '../map/overlays.ts';
import type { SpotCategory } from '../map/spots.ts';
import type { Flavor } from '../map/style.ts';
import type { Explored } from '../map/useCoverageRefresh.ts';
import { BasemapToggle } from './BasemapToggle.tsx';
import { MapModeToggle } from './MapModeToggle.tsx';
import { OverlaysMenu } from './OverlaysMenu.tsx';
import { PlacesMenu } from './PlacesMenu.tsx';
import { PlaceSearch } from './PlaceSearch.tsx';
import { ShowInArea } from './ShowInArea.tsx';
import { FogLevelMenu } from './FogLevelMenu.tsx';
import { lang, t } from '../i18n/index.ts';

interface MapControlsProps {
  map: MapLibreMap | null;
  isDemo: boolean;
  mode: MapMode;
  onModeChange: (mode: MapMode) => void;
  overlays: Overlays;
  onOverlaysChange: (next: Overlays) => void;
  flavor: Flavor;
  satelliteAvailable: boolean;
  /** Fog is being re-rendered: its notice shows under the toggles. */
  coverageRendering: boolean;
  /** The places of each Fog level explored, which Fog's level control counts. */
  explored: Explored | null;
  /** The basemap can't be reached (basemapStatus.ts): its notice shows under the toggles. */
  basemapUnreachable: boolean;
  /** Satellite is on and its imagery failed to load (satelliteStatus.ts): its notice shows under the toggles. */
  satelliteFailed: boolean;
  spotsShown: readonly SpotCategory[];
  /** The tour holds a menu open (docs/SPEC.md FR-4.14): Layers, Places or Fog's level. */
  layersOpen?: boolean;
  placesOpen?: boolean;
  fogLevelOpen?: boolean;
  /** How many the area holds when the list, and so the map, was cut at its limit (docs/SPEC.md FR-5.11). */
  capped: { shown: number; total: number } | null;
  /** Info (TrackInfoWindow.tsx), on a line of its own under the toggles and their notices. */
  info?: ReactNode;
}

/** The controls over the map's top edge: the place search, the mode toggle with Fog's level menu, Layers, Places,
 *  Satellite, their notices, and the pills under them: places' Show in this area, and the area's cap. */
export function MapControls({ map, isDemo, mode, onModeChange, overlays, onOverlaysChange, flavor, satelliteAvailable, coverageRendering, explored, basemapUnreachable, satelliteFailed, spotsShown, layersOpen = false, placesOpen = false, fogLevelOpen = false, capped, info }: MapControlsProps) {
  const row = useRef<HTMLDivElement>(null);
  const areaTop = useRowBottom(row);
  return (
    <>
      <div className="map-toggles">
        <div className="map-toggles__row" ref={row}>
          {map && <PlaceSearch map={map} isDemo={isDemo} />}
          <MapModeToggle mode={mode} onChange={onModeChange} fogMenu={map && <FogLevelMenu map={map} explored={explored} forceOpen={fogLevelOpen} />} />
          {/* Layers and places switch on and off over either mode. */}
          <OverlaysMenu overlays={overlays} onChange={onOverlaysChange} flavor={flavor} forceOpen={layersOpen} />
          <PlacesMenu overlays={overlays} onChange={onOverlaysChange} forceOpen={placesOpen} />
          {satelliteAvailable && <BasemapToggle satellite={overlays.satellite} onChange={(on) => onOverlaysChange({ ...overlays, satellite: on })} />}
        </div>
        {/* On lines of their own under the toggles, however many rows they wrap to. */}
        {basemapUnreachable && (
          <div className="coverage-notice" role="alert" data-testid="basemap-notice">
            <span className="coverage-notice__pill coverage-notice__pill--failed">{t('map.basemap_unreachable')}</span>
          </div>
        )}
        {satelliteFailed && (
          <div className="coverage-notice" role="alert" data-testid="satellite-notice">
            <span className="coverage-notice__pill coverage-notice__pill--failed">{t('map.satellite_failed')}</span>
          </div>
        )}
        {mode === 'fog' && coverageRendering && (
          <div className="coverage-notice" role="status" data-testid="coverage-notice">
            <span className="coverage-notice__pill">{t('map.coverage_updating')}</span>
          </div>
        )}
        {info && <div className="track-info-line">{info}</div>}
      </div>
      <div className="map-area" style={areaTop === null ? undefined : { top: areaTop }}>
        {map && <ShowInArea map={map} categories={spotsShown} />}
        {capped && (
          <span className="show-in-area__status show-in-area__status--capped" role="status" data-testid="area-capped">
            {t('area.capped', { shown: capped.shown.toLocaleString(lang), total: capped.total.toLocaleString(lang) })}
          </span>
        )}
      </div>
    </>
  );
}

/** How far below the map's top the area's pills go: under the controls' row, however many lines
 *  it wraps to on a narrow map. The notices and Info, under the row, draw over them. Null until
 *  measured, leaving the stylesheet's place. */
function useRowBottom(row: RefObject<HTMLDivElement | null>): number | null {
  const [bottom, setBottom] = useState<number | null>(null);
  useLayoutEffect(() => {
    const el = row.current;
    const toggles = el?.parentElement;
    if (!el || !toggles) return;
    // The toggles and the pills share their positioned parent, the map's.
    const measure = () => setBottom(toggles.offsetTop + el.offsetTop + el.offsetHeight + AREA_GAP);
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(el);
    return () => observer.disconnect();
  }, [row]);
  return bottom;
}

/** Between the controls' row and the pills under it. */
const AREA_GAP = 12;
