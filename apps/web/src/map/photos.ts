import { useEffect, useRef, useState } from 'react';
import { Marker, type Map as MapLibreMap } from 'maplibre-gl';
import { photoMarkerGroups, photoMarkerSize } from './photoClusters.ts';
import { photoMarkerCssVars } from './photoMarkerLook.ts';
import { t, tn } from '../i18n/index.ts';

/**
 * Photo markers (FR-15, IMPLEMENTATION.md §4.27): each photo of the selected track or the
 * open Trip, as its own thumbnail in a round frame, at its point on the track — or, where
 * several would overlap on screen, one marker for the group: its first photo, stacked, with a
 * count (photoClusters.ts). Groups are worked out again after every move of the map, so zooming
 * in splits them. Zoomed out the markers are small, and below the zoom tracks start at there are
 * none (photoMarkerSize).
 *
 * HTML markers rather than a symbol layer: there are tens of them, not thousands, and each shows
 * its own image (a symbol layer would need every thumbnail added to the style as an icon, and
 * added again after every `setStyle`). Markers live outside the style, so a theme's `setStyle`
 * leaves them alone and useMapLayers' reattach has nothing to do.
 */

export const PHOTO_MARKER_CLASS = 'photo-marker';

// The sizes index.css's .photo-marker rules read, from the module the export draws with.
for (const [name, value] of Object.entries(photoMarkerCssVars())) document.documentElement.style.setProperty(name, value);

/** One marker: a saved photo, or one being placed in the editing panel before it's uploaded. */
export interface PhotoMarkerItem {
  id: string;
  lon: number;
  lat: number;
  /** The thumbnail's full URL. */
  thumbSrc: string;
  caption: string | null;
}

/** How the editing panel's unsaved changes alter the markers: photos moved or added (`upserts`,
 *  replacing a saved one with the same id), photos to be deleted (`hidden`), and the one in hand
 *  (`activeId`, drawn larger). */
export interface PhotoMarkerOverlay {
  upserts: readonly PhotoMarkerItem[];
  hidden: readonly string[];
  activeId: string | null;
}

interface PhotoMarkerOptions {
  /** A marker was clicked: its photo, or its group's photos in route order. */
  onOpen: (ids: string[]) => void;
  /** The photo open in its popup, or in hand in the editing panel: its marker is drawn larger. */
  activeId?: string | null;
  /** A photo that always keeps a marker of its own, never grouped — the one being moved along
   *  the route in the editing panel, so the slider's preview stays in sight. */
  loneId?: string | null;
}

function markerElement(item: PhotoMarkerItem, ids: string[], onOpen: (ids: string[]) => void): HTMLElement {
  const el = document.createElement('button');
  el.type = 'button';
  el.className = ids.length > 1 ? `${PHOTO_MARKER_CLASS} ${PHOTO_MARKER_CLASS}--group` : PHOTO_MARKER_CLASS;
  el.dataset.photoId = item.id;
  if (ids.length === 1 && item.caption) el.title = item.caption;
  // Named here, its picture decoration: an uncaptioned photo was a bare "button", a group its count.
  el.setAttribute('aria-label', ids.length > 1 ? tn('photos.marker_group', ids.length) : item.caption ? t('photos.marker_captioned', { caption: item.caption }) : t('photos.marker'));
  const img = document.createElement('img');
  img.src = item.thumbSrc;
  img.alt = '';
  img.decoding = 'async';
  img.draggable = false;
  el.append(img);
  if (ids.length > 1) {
    const count = document.createElement('span');
    count.className = `${PHOTO_MARKER_CLASS}__count`;
    count.setAttribute('aria-hidden', 'true');
    count.textContent = String(ids.length);
    el.append(count);
  }
  el.addEventListener('click', (event) => {
    event.stopPropagation();
    onOpen(ids);
  });
  return el;
}

/** Keeps the markers on the map in step with `items` (in route order) and the zoom. */
export function usePhotoMarkers(
  map: MapLibreMap | null,
  items: readonly PhotoMarkerItem[],
  { onOpen, activeId = null, loneId = null }: PhotoMarkerOptions,
): void {
  // One marker per group, keyed by its photos' ids.
  const markers = useRef(new Map<string, { marker: Marker; item: PhotoMarkerItem; ids: string[] }>());
  // Read through a ref, so a new callback each render doesn't rebuild every marker.
  const onOpenRef = useRef(onOpen);
  onOpenRef.current = onOpen;

  // Bumped after every move of the map: what overlaps depends on the zoom (and a tilt or turn).
  const [moves, setMoves] = useState(0);
  useEffect(() => {
    if (!map) return;
    const onMoveEnd = () => setMoves((n) => n + 1);
    map.on('moveend', onMoveEnd);
    return () => {
      map.off('moveend', onMoveEnd);
    };
  }, [map]);

  useEffect(() => {
    if (!map) return;
    const size = photoMarkerSize(map.getZoom());
    const shown = size === 'hidden' ? [] : items;
    const byId = new Map(shown.map((item) => [item.id, item]));
    const grouped =
      size === 'hidden'
        ? []
        : photoMarkerGroups(
            shown.map((item) => {
              const p = map.project([item.lon, item.lat]);
              return { id: item.id, x: p.x, y: p.y };
            }),
            size,
            loneId,
          ).map((c) => c.ids);

    const current = markers.current;
    const wanted = new Map(grouped.map((ids) => [ids.join('|'), ids]));
    for (const [key, { marker }] of current) {
      if (!wanted.has(key)) {
        marker.remove();
        current.delete(key);
      }
    }
    for (const [key, ids] of wanted) {
      const item = byId.get(ids[0]!)!;
      const existing = current.get(key);
      if (existing && existing.item.thumbSrc === item.thumbSrc && existing.item.caption === item.caption) {
        existing.marker.setLngLat([item.lon, item.lat]);
        existing.marker.getElement().classList.toggle(`${PHOTO_MARKER_CLASS}--small`, size === 'small');
        existing.item = item;
        continue;
      }
      existing?.marker.remove();
      const element = markerElement(item, ids, (opened) => onOpenRef.current(opened));
      element.classList.toggle(`${PHOTO_MARKER_CLASS}--small`, size === 'small');
      const marker = new Marker({ element }).setLngLat([item.lon, item.lat]).addTo(map);
      current.set(key, { marker, item, ids });
    }
  }, [map, items, loneId, moves]);

  useEffect(() => {
    for (const { marker, ids } of markers.current.values()) {
      marker.getElement().classList.toggle(`${PHOTO_MARKER_CLASS}--active`, activeId !== null && ids.includes(activeId));
    }
  }, [activeId, items, loneId, moves]);

  // Gone with the map view itself.
  useEffect(() => {
    const current = markers.current;
    return () => {
      for (const { marker } of current.values()) marker.remove();
      current.clear();
    };
  }, [map]);
}
