import { useEffect, useRef, useState } from 'react';
import {
  AttributionControl,
  GeolocateControl,
  Map as MapLibreMap,
  NavigationControl,
  ScaleControl,
} from 'maplibre-gl';
import { locateAsked } from './bbox.ts';
import { registerPmtilesProtocol } from './protocol.ts';
import { configureMapLibreWorker } from './worker.ts';
import { BASEMAP_SOURCE, buildStyle, SATELLITE_SOURCE, type Flavor } from './style.ts';
import { basemapStatus, type BasemapStatus } from './basemapStatus.ts';
import { satelliteStatus, type SatelliteStatus } from './satelliteStatus.ts';
import { globeMinZoom } from './globe.ts';
import { basemapOrigin, satelliteSource, ZOOM_LEVELS_TO_OVERSCALE } from './config.ts';
import { withApiCredentials } from './requestCredentials.ts';
import type { ViewState } from './viewState.ts';
import { API_BASE_URL } from '../api.ts';
import { lang, t } from '../i18n/index.ts';

/** MapLibre's Find my location, noting when it was pressed (bbox.ts's `onPersonMove`). */
class LocateControl extends GeolocateControl {
  override trigger(): boolean {
    locateAsked();
    return super.trigger();
  }
}

/**
 * Owns one MapLibre Map's lifecycle for one container element.
 *
 * The awkward part this contains is React 19 StrictMode, which mounts effects,
 * tears them down, and mounts them again to surface exactly this kind of bug. A
 * WebGL map is expensive and holds a canvas, so the cleanup has to genuinely
 * `remove()` it, and the async "map is ready" path has to notice it was cancelled
 * rather than calling setState against a dead instance.
 *
 * `initialView` and `initialFlavor` are read once, on purpose: later changes to
 * either must move the camera or swap the style, never rebuild the map.
 */
interface UseMapInstanceOptions {
  container: React.RefObject<HTMLDivElement | null>;
  initialView: ViewState;
  initialFlavor: Flavor;
  /** Whether satellite imagery (FR-4.10) is on at first paint, read once like initialFlavor,
   *  so a saved choice doesn't flash the vector map first. */
  initialSatellite: boolean;
  /** Whether Satellite is on now: its imagery's wait (satelliteStatus.ts) counts only then. */
  satellite: boolean;
  /** ScaleControl's own unit — the one piece of map chrome that reads a distance number
   *  directly, so it has to track the account's Country setting (units.ts) the same way
   *  every other distance display in the app now does. Read on every render (not captured
   *  once like initialView/initialFlavor above) via the effect below, since Country can
   *  change at any time after the map is already up. */
  scaleUnit: 'metric' | 'imperial';
}

interface MapInstance {
  /** Set once MapLibre's `load` fires, which a basemap request that never answers holds back. */
  map: MapLibreMap | null;
  basemap: BasemapStatus;
  /** Whether satellite imagery is loading on this device (satelliteStatus.ts). */
  imagery: SatelliteStatus;
}

export function useMapInstance({
  container,
  initialView,
  initialFlavor,
  initialSatellite,
  satellite,
  scaleUnit,
}: UseMapInstanceOptions): MapInstance {
  const [map, setMap] = useState<MapLibreMap | null>(null);
  const [basemap, setBasemap] = useState<BasemapStatus>('loading');
  const [imagery, setImagery] = useState<SatelliteStatus>('loading');
  const satelliteOn = useRef(satellite);
  satelliteOn.current = satellite;
  const scaleControlRef = useRef<ScaleControl | null>(null);

  // Captured once so the effect below can keep an empty dependency list without
  // lying about what it reads.
  const initial = useRef({ view: initialView, flavor: initialFlavor, satellite: initialSatellite });

  useEffect(() => {
    if (!container.current) return;

    // Both must precede construction: the style references pmtiles:// immediately,
    // and the worker URL is read when the Map spins up its workers.
    configureMapLibreWorker();
    registerPmtilesProtocol();

    let cancelled = false;
    const instance = new MapLibreMap({
      container: container.current,
      style: buildStyle({
        flavor: initial.current.flavor,
        origin: basemapOrigin(),
        satellite: satelliteSource(),
        satelliteOn: initial.current.satellite,
        lang,
        globe: true,
      }),
      center: [initial.current.view.longitude, initial.current.view.latitude],
      zoom: initial.current.view.zoom,
      // We render our own, positioned with the rest of the UI.
      attributionControl: false,
      zoomLevelsToOverscale: ZOOM_LEVELS_TO_OVERSCALE,
      // Zoomed out it's a globe (style.ts's GLOBE_MAX_ZOOM), never tilted.
      maxPitch: 0,
      // The session cookie for the API's own tiles, and nothing else (requestCredentials.ts).
      transformRequest: withApiCredentials(API_BASE_URL, window.location.href),
      // MapLibre's own controls' labels (zoom, locate, the scale bar's units) in the page's
      // language; keys MapLibre has but this app's controls never show stay its English.
      locale: {
        'Map.Title': t('maplibre.map'),
        'NavigationControl.ZoomIn': t('maplibre.zoom_in'),
        'NavigationControl.ZoomOut': t('maplibre.zoom_out'),
        'GeolocateControl.FindMyLocation': t('maplibre.find_location'),
        'GeolocateControl.LocationNotAvailable': t('maplibre.location_unavailable'),
        'AttributionControl.ToggleAttribution': t('maplibre.toggle_attribution'),
        'ScaleControl.Meters': t('unit.m'),
        'ScaleControl.Kilometers': t('unit.km'),
        'ScaleControl.Feet': t('unit.ft'),
        'ScaleControl.Miles': t('unit.mi'),
      },
    });

    instance.addControl(new NavigationControl({ showCompass: false }), 'top-right');
    // One-shot "find me", not continuous tracking: trackUserLocation stays false
    // deliberately, since a "follow me as I move" mode reads as live GPS tracking, which
    // `VISION.md` §1.1 draws a hard line against ("no start button, no live GPS").
    // This is a map-camera convenience only — a single browser geolocation lookup on click,
    // nothing persisted or sent to the backend; showUserLocation just marks the found point
    // with the usual blue dot so the fly-to has a visible target to confirm against.
    instance.addControl(
      new LocateControl({ positionOptions: { enableHighAccuracy: true }, trackUserLocation: false, showUserLocation: true }),
      'top-right',
    );
    // Seeded from whatever scaleUnit is at construction time; the effect below keeps it in
    // sync with every later change (a Settings-page Country save), via setUnit rather than
    // recreating the control.
    const scaleControl = new ScaleControl({ unit: scaleUnit });
    scaleControlRef.current = scaleControl;
    instance.addControl(scaleControl, 'bottom-left');
    instance.addControl(
      new AttributionControl({ compact: false }),
      'bottom-right',
    );

    // Out past the globe's floor it shrinks to a dot (globe.ts), so the floor follows the container.
    const holdGlobeFloor = () => {
      const el = instance.getContainer();
      instance.setMinZoom(globeMinZoom(el.clientWidth, el.clientHeight, instance.getVerticalFieldOfView()));
    };
    holdGlobeFloor();
    instance.on('resize', holdGlobeFloor);

    // Watched on the instance, not `map`: a stalled basemap keeps `load` from firing. Only time
    // with the page shown counts, since a hidden tab requests no tiles.
    let loaded = false;
    let failed = false;
    // The map is handed out on `load`, which a stalled basemap holds back for good. Once the
    // basemap is reported unreachable it's handed out anyway, as soon as the style is in, so the
    // list and the app's own layers, which need only the API, still come.
    let published = false;
    let styleIn = false;
    let unreachable = false;
    const publish = () => {
      if (published || cancelled) return;
      published = true;
      setMap(instance);
      // Handle for the headless verification run. Dev-only: the production bundle
      // should not hand a live WebGL map to anything that asks.
      if (import.meta.env.DEV) {
        (window as unknown as { __holdmytrack?: MapLibreMap }).__holdmytrack = instance;
      }
    };
    const publishIfUnreachable = () => {
      if (styleIn && unreachable) publish();
    };
    instance.once('style.load', () => {
      styleIn = true;
      publishIfUnreachable();
    });
    let waitedMs = 0;
    let shownSince = document.hidden ? null : performance.now();
    const reportBasemap = () => {
      const shown = shownSince === null ? 0 : performance.now() - shownSince;
      const status = basemapStatus(loaded, failed, waitedMs + shown);
      setBasemap(status);
      unreachable = status === 'unreachable';
      publishIfUnreachable();
      if (loaded) clearInterval(basemapTimer);
    };
    const basemapTimer = setInterval(reportBasemap, 1000);
    const onVisibility = () => {
      if (document.hidden && shownSince !== null) {
        waitedMs += performance.now() - shownSince;
        shownSince = null;
      } else if (!document.hidden && shownSince === null) {
        shownSince = performance.now();
      }
    };
    document.addEventListener('visibilitychange', onVisibility);
    instance.on('sourcedata', (e) => {
      if (loaded || e.sourceId !== BASEMAP_SOURCE || !e.tile) return;
      loaded = true;
      reportBasemap();
    });
    instance.on('error', (e) => {
      // The style tags a source's errors with its id; MapLibre's types leave it out.
      if (loaded || (e as { sourceId?: string }).sourceId !== BASEMAP_SOURCE) return;
      failed = true;
      reportBasemap();
    });

    // Satellite's imagery likewise, its wait counted only while Satellite is on and shown.
    let imageryLoaded = false;
    let imageryFailed = false;
    let imageryWaitedMs = 0;
    let imageryTick = performance.now();
    const reportImagery = () => {
      const now = performance.now();
      if (satelliteOn.current && !document.hidden) imageryWaitedMs += now - imageryTick;
      imageryTick = now;
      setImagery(satelliteStatus(imageryLoaded, imageryFailed, imageryWaitedMs));
    };
    // Only with imagery configured: without it no tile ever loads to stop the timer, which would
    // tick for the page's life.
    const imageryTimer = satelliteSource() === null
      ? undefined
      : setInterval(() => {
          reportImagery();
          if (imageryLoaded) clearInterval(imageryTimer);
        }, 1000);
    instance.on('sourcedata', (e) => {
      if (imageryLoaded || e.sourceId !== SATELLITE_SOURCE || !e.tile) return;
      imageryLoaded = true;
      reportImagery();
    });
    instance.on('error', (e) => {
      if (imageryLoaded || (e as { sourceId?: string }).sourceId !== SATELLITE_SOURCE) return;
      imageryFailed = true;
      reportImagery();
    });

    // MapLibre logs an error event only while nothing listens, and the two above do: everything
    // else, a layer the renderer refused or another source's tiles, would go unseen. The basemap's
    // and the imagery's own failures are told on the map instead.
    instance.on('error', (e) => {
      const sourceId = (e as { sourceId?: string }).sourceId;
      if (sourceId === BASEMAP_SOURCE || sourceId === SATELLITE_SOURCE) return;
      console.error('map:', e.error ?? e);
    });

    instance.once('load', publish);

    return () => {
      cancelled = true;
      clearInterval(basemapTimer);
      clearInterval(imageryTimer);
      document.removeEventListener('visibilitychange', onVisibility);
      setMap(null);
      setBasemap('loading');
      setImagery('loading');
      instance.remove();
    };
  }, [container]);

  // Separate from the mount effect above on purpose: scaleUnit can change at any point after
  // the map already exists (a Settings-page Country save), and ScaleControl's own setUnit is
  // exactly the update path MapLibre provides for it — no need to tear down and recreate the
  // control, or the whole map, just to change which unit its label reads in.
  useEffect(() => {
    scaleControlRef.current?.setUnit(scaleUnit);
  }, [scaleUnit]);

  return { map, basemap, imagery };
}
