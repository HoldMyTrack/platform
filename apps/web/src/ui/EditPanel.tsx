import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import type { Map as MapLibreMap } from 'maplibre-gl';
import { X } from 'lucide-react';
import { useRoutePoints, useRouteSession } from '../draw/useRouteSession.ts';
import { EditRouteMap } from './EditRouteMap.tsx';
import { EditRouteSteps, EditRouteTools } from './EditRouteTools.tsx';
import { PlaceSearch } from './PlaceSearch.tsx';
import { useWindowFocus } from './useWindowFocus.ts';
import { onTabListKeyDown } from './tabKeys.ts';
import { deletePhoto, saveTrackRouteEdit, SplitHidesPartError, updateTrack, updatePhoto, uploadPhoto, type Track, type TrackDetail, type Photo } from '../api.ts';
import type { PhotoMarkerOverlay } from '../map/photos.ts';
import { draftIsEmpty, draftSize, EMPTY_DRAFT, isoSeconds, type PhotoDraft } from './photoDraft.ts';
import { fieldWrites, saveProblem, type TrackFields } from './editSave.ts';
import { MAX_TRACK_DESCRIPTION_LEN, MAX_TRACK_NAME_LEN, MAX_TRACK_TYPE_LEN } from '../limits.ts';
import { TrackTypePicker } from './TrackTypePicker.tsx';
import { useAccountTypes } from './useAccountTypes.ts';
import { ConfirmDialog } from './ConfirmDialog.tsx';
import { formatStartedAt } from './format.ts';
import { PhotosTab } from './PhotosTab.tsx';
import { t, tn } from '../i18n/index.ts';

export type EditTab = 'track' | 'route' | 'photos';

/**
 * Editing saved tracks (`SPEC.md` FR-5.5, FR-5.7, FR-15; IMPLEMENTATION.md §4.7.7): Draw's panel
 * over the toolbar's target, in place of the Tracks panel, with one Save for its three tabs.
 *
 *  - **Track**: type, name and description. Several tracks take a type alone, and the other two
 *    fields say why they are off.
 *  - **Route**: Draw's tools on one track's route (EditRouteTools.tsx, EditRouteMap.tsx), nothing
 *    added past its ends. Opening it the first time asks for the points and has MapView hide the
 *    other tracks and fly to this one; the session then lasts until the panel closes.
 *  - **Photos**: PhotosTab.tsx, over one track. Its changes are a draft kept here (photoDraft.ts).
 *
 * Save writes the fields, then the photos, then the route, each only if it changed. When one fails
 * after others landed, the panel stays with the error and a retry writes the rest; `onClose` still
 * reports what was written. Closing and Escape ask first when anything isn't saved, and all three
 * wait while picked photos are being prepared.
 */
interface EditPanelProps {
  map: MapLibreMap;
  /** At least one — the checked group, whatever its size. */
  tracks: TrackDetail[];
  /** Why the Route tab is disabled, or null when `tracks` is one editable track. */
  routeUnavailable: string | null;
  onStartRoute: (track: Track) => void;
  /** Why the Photos tab is disabled, or null when `tracks` is one track with a track. */
  photosUnavailable: string | null;
  /** The single track's saved photos — MapView owns them, since they're also its markers —
   *  and where to report how the draft changes the markers. */
  photos: {
    photos: readonly Photo[];
    error: string | null;
    /** Reads the saved photos again: a Save that stops partway has taken what landed out of the draft. */
    reload: () => void;
    onOverlay: (overlay: PhotoMarkerOverlay | null) => void;
  };
  isDemo: boolean;
  /** Layers and Satellite, beside the place search as on the map. */
  layers: ReactNode;
  /** "Show my tracks", as Draw has it. */
  showTracks: boolean;
  setShowTracks: (shown: boolean) => void;
  satellite: boolean;
  /** The tab showing changed — MapView hides the photo markers on the Route tab. */
  onTabChange: (tab: EditTab) => void;
  /** `saved`: something was written, so the list reloads. `routeApplied`: a route edit was sent, so the row now reads
   *  Pending until its reprocess lands. */
  onClose: (result: EditResult) => void;
}

export interface EditResult {
  saved: boolean;
  routeApplied: boolean;
  /** Photos were uploaded, changed or deleted, so MapView refetches them. */
  photosSaved: boolean;
}

export function EditPanel({
  map,
  tracks,
  routeUnavailable,
  onStartRoute,
  photosUnavailable,
  photos,
  isDemo,
  layers,
  showTracks,
  setShowTracks,
  satellite,
  onTabChange,
  onClose,
}: EditPanelProps) {
  const single = tracks.length === 1 ? tracks[0]! : null;
  const [tab, setTab] = useState<EditTab>('track');
  const [routeStarted, setRouteStarted] = useState(false);
  const [photosStarted, setPhotosStarted] = useState(false);
  const [photoDraft, setPhotoDraft] = useState<PhotoDraft>(EMPTY_DRAFT);
  const [photoProgress, setPhotoProgress] = useState<{ done: number; total: number } | null>(null);
  const [confirmDiscard, setConfirmDiscard] = useState(false);
  // Any photo write landed — a later failure or Cancel still has to report it.
  const photosSaved = useRef(false);
  // New photos' local thumbnails are object URLs; whatever's left unsaved goes with the window.
  const draftRef = useRef(photoDraft);
  draftRef.current = photoDraft;
  useEffect(() => () => draftRef.current.added.forEach((p) => URL.revokeObjectURL(p.thumbSrc)), []);
  // A change to the photos answers whatever Save last refused about them — but not mid-Save,
  // when the draft shrinks as each write lands.
  useEffect(() => {
    if (!saving) setError(null);
  }, [photoDraft]);
  // A group whose tracks share one type starts on it; a mixed group starts empty ("Mixed
  // types"), and stays that way unless a type is picked — empty keeps each track's own type.
  const mixedTypes = tracks.some((a) => a.trackType !== tracks[0]!.trackType);
  const [trackType, setTrackType] = useState(mixedTypes ? '' : tracks[0]!.trackType);
  // The Type picker lists every type the account uses, not only the area's (FR-5.5). Until they
  // arrive, or when the read fails, it lists the current type and still takes a new one.
  const knownTypes = useAccountTypes();
  const [name, setName] = useState(single?.name ?? '');
  const [description, setDescription] = useState(single?.description ?? '');
  const { loaded: routePoints, error: routeError } = useRoutePoints(single, routeStarted);
  const session = useRouteSession(single, routePoints);
  const routePending = session?.change ?? null;
  const [saving, setSaving] = useState(false);
  // A split that would leave a part inside a Private location (FR-5.9): the server's
  // explanation, asked about before saving again with allowHidden.
  const [hiddenSplitWarning, setHiddenSplitWarning] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  // Photos still being prepared (PhotosTab's Add): Save would leave the rest of the batch
  // behind, and Cancel would drop it without asking.
  const [preparing, setPreparing] = useState(false);
  // Each track's fields as an earlier Save in this window wrote them — what the server holds
  // now, where the `tracks` prop still has what the window opened with. A retry after a later
  // failure compares against these, and a Cancel still reports them so the list picks them up.
  const written = useRef(new Map<string, TrackFields>());
  // Tracks whose last write failed: the server may have taken it (editSave.ts).
  const unsure = useRef(new Set<string>());

  // Another edit answers what Save last refused.
  useEffect(() => setError(null), [routePending]);

  const cancel = useCallback(() => {
    onClose({ saved: written.current.size > 0 || unsure.current.size > 0, routeApplied: false, photosSaved: photosSaved.current });
  }, [onClose]);

  // Anything Cancel would throw away: a field edit, a route edit, a photo change.
  const unsaved =
    !draftIsEmpty(photoDraft) ||
    routePending !== null ||
    fieldWrites(tracks, single !== null, trackType, name, description, written.current, unsure.current).length > 0;
  const askToClose = () => (unsaved ? setConfirmDiscard(true) : cancel());
  const unsavedRef = useRef(unsaved);
  unsavedRef.current = unsaved;

  useEffect(() => {
    if (saving || preparing) return;
    const onKeyDown = (event: KeyboardEvent) => {
      // Not an Escape meant for a dialog of its own, such as the discard confirmation below.
      if ((event.target as Element | null)?.closest?.('dialog')) return;
      if (event.key !== 'Escape' || event.defaultPrevented) return;
      // Escape is a reflex, and an edit can be a lot of typing, chopping or sliding: ask first.
      // preventDefault, or the browser's own Escape handling closes the confirmation the moment
      // it opens — it's the topmost dialog by the time this key's default action runs.
      if (unsavedRef.current) {
        event.preventDefault();
        setConfirmDiscard(true);
      } else cancel();
    };
    document.addEventListener('keydown', onKeyDown);
    return () => document.removeEventListener('keydown', onKeyDown);
  }, [saving, preparing, cancel]);

  // Leaving the page would lose what isn't saved, or cut a save short, so the browser asks first.
  const atRisk = saving || unsaved;
  useEffect(() => {
    if (!atRisk) return;
    const onBeforeUnload = (event: BeforeUnloadEvent) => {
      event.preventDefault();
      event.returnValue = '';
    };
    window.addEventListener('beforeunload', onBeforeUnload);
    return () => window.removeEventListener('beforeunload', onBeforeUnload);
  }, [atRisk]);

  function openTab(next: EditTab) {
    setTab(next);
    onTabChange(next);
    if (next === 'photos') setPhotosStarted(true);
    if (next === 'route' && !routeStarted && single) {
      setRouteStarted(true);
      onStartRoute(single);
    }
  }

  async function save() {
    // Nothing is written until every tab's input passes (editSave.ts).
    const problem = saveProblem({ trackType, name, description, mixedTypes, photoDraft });
    if (problem) {
      setError(t(problem.key, problem.vars));
      openTab(problem.tab);
      return;
    }
    setSaving(true);
    setError(null);
    try {
      // Sequential, not Promise.all, matching TracksPanel.tsx's own group delete: a
      // hand-checked group is a handful of rows, not bulk-import scale. Each write is recorded
      // as it lands, so a failure partway leaves the rest for a retry.
      for (const { id, fields } of fieldWrites(tracks, single !== null, trackType, name, description, written.current, unsure.current)) {
        unsure.current.add(id);
        await updateTrack(id, fields);
        unsure.current.delete(id);
        written.current.set(id, fields);
      }
      if (single && !draftIsEmpty(photoDraft)) await savePhotos(single.id, photoDraft);
      if (single && routePending) {
        await saveTrackRouteEdit(single.id, routePending.edit, routePending.splitAt);
        onClose({ saved: true, routeApplied: true, photosSaved: photosSaved.current });
        return;
      }
      onClose({ saved: written.current.size > 0 || unsure.current.size > 0, routeApplied: false, photosSaved: photosSaved.current });
    } catch (err) {
      if (photosSaved.current) photos.reload();
      if (err instanceof SplitHidesPartError) {
        // Everything before the track is written; the question is about the split alone.
        setHiddenSplitWarning(err.message);
        setSaving(false);
        setPhotoProgress(null);
        return;
      }
      setError(err instanceof Error ? err.message : t('edit.save_failed'));
      setSaving(false);
      setPhotoProgress(null);
    }
  }

  // Writes the photo draft, one request at a time: uploads (each at the place it settled on),
  // then moves and captions, then deletes. Each write that lands leaves the draft, so a retry
  // after a failure picks up where it stopped.
  async function savePhotos(trackId: string, draft: PhotoDraft) {
    const total = draftSize(draft);
    let done = 0;
    const step = () => setPhotoProgress({ done: ++done, total });
    setPhotoProgress({ done, total });
    for (const photo of draft.added) {
      await uploadPhoto(trackId, photo.prepared, isoSeconds(photo.routeAt!), photo.caption.trim() || undefined);
      photosSaved.current = true;
      URL.revokeObjectURL(photo.thumbSrc);
      setPhotoDraft((d) => ({ ...d, added: d.added.filter((p) => p.key !== photo.key) }));
      step();
    }
    for (const [id, change] of Object.entries(draft.changed)) {
      if (draft.deleted.includes(id)) continue;
      await updatePhoto(id, {
        caption: change.caption?.trim(),
        routeAt: change.routeAt === undefined ? undefined : isoSeconds(change.routeAt),
      });
      photosSaved.current = true;
      setPhotoDraft((d) => {
        const changed = { ...d.changed };
        delete changed[id];
        return { ...d, changed };
      });
      step();
    }
    for (const id of draft.deleted) {
      await deletePhoto(id);
      photosSaved.current = true;
      setPhotoDraft((d) => {
        const changed = { ...d.changed };
        delete changed[id];
        return { ...d, changed, deleted: d.deleted.filter((x) => x !== id) };
      });
      step();
    }
  }

  const panelRef = useRef<HTMLElement>(null);
  useWindowFocus(panelRef);
  // .map-root, where the map's own controls sit while nothing is edited.
  const mapRoot = map.getContainer().parentElement;

  const namedFieldsDisabledReason = single ? undefined : t('edit.multi_reason');
  // As Save would leave them.
  const photoCount = photos.photos.length - photoDraft.deleted.length + photoDraft.added.length;

  return (
    <>
      <aside ref={panelRef} tabIndex={-1} className="draw-panel edit-panel" aria-labelledby="edit-panel-title" data-testid="edit-panel">
        <div className="draw-panel__head">
          <div className="edit-panel__heading">
            <h2 id="edit-panel-title" className="draw-panel__title">{single ? t('edit.title_one') : tn('edit.title_many', tracks.length)}</h2>
            <span className="edit-panel__subtitle">
              {single ? single.name?.trim() || formatStartedAt(single.startedAt, single.timezone, single.dateOnly) : t('edit.multi_subtitle')}
            </span>
          </div>
          <button type="button" className="draw-panel__close" aria-label={t('draw.close')} title={t('draw.close')} disabled={saving || preparing} onClick={askToClose}>
            <X size={18} aria-hidden="true" />
          </button>
        </div>

        <div className="edit-panel__tabs" role="tablist" aria-label={t('edit.title_one')}>
          <button
            type="button"
            role="tab"
            onKeyDown={onTabListKeyDown}
            className="edit-panel__tab"
            aria-selected={tab === 'track'}
            tabIndex={tab === 'track' ? 0 : -1}
            onClick={() => openTab('track')}
            data-testid="edit-tab-track"
          >
            {t('edit.tab_track')}
          </button>
          <button
            type="button"
            role="tab"
            onKeyDown={onTabListKeyDown}
            className="edit-panel__tab"
            aria-selected={tab === 'route'}
            tabIndex={tab === 'route' ? 0 : -1}
            disabled={routeUnavailable !== null}
            title={routeUnavailable ?? undefined}
            onClick={() => openTab('route')}
            data-testid="edit-tab-route"
          >
            {t('edit.tab_route')}
            {routePending && <span className="edit-panel__tab-dot" aria-hidden="true" />}
          </button>
          <button
            type="button"
            role="tab"
            onKeyDown={onTabListKeyDown}
            className="edit-panel__tab"
            aria-selected={tab === 'photos'}
            tabIndex={tab === 'photos' ? 0 : -1}
            disabled={photosUnavailable !== null}
            title={photosUnavailable ?? undefined}
            onClick={() => openTab('photos')}
            data-testid="edit-tab-photos"
          >
            {t('photos.tab')}
            {photosUnavailable === null && photoCount > 0 && <span className="edit-panel__tab-count">{photoCount}</span>}
            {!draftIsEmpty(photoDraft) && <span className="edit-panel__tab-dot" aria-hidden="true" />}
          </button>
        </div>

        <div className="draw-panel__body" role="tabpanel" hidden={tab !== 'track'} inert={saving}>
          {/* A <div>, not a <label> like the fields below: a label wrapping the picker would
              forward every click inside its popover (search box included) to the trigger. */}
          <div className="settings-page__section">
            <span className="settings-page__label" id="edit-track-type-label">
              {t('tracks.type')}
            </span>
            <TrackTypePicker
              value={trackType}
              onChange={setTrackType}
              known={knownTypes}
              labelledBy="edit-track-type-label"
              maxLength={MAX_TRACK_TYPE_LEN}
              emptyLabel={t('edit.type_mixed')}
            />
          </div>

          <label className="settings-page__section" title={namedFieldsDisabledReason}>
            <span className="settings-page__label">{t('edit.name')}</span>
            <input
              className="settings-page__input"
              type="text"
              value={name}
              onChange={(e) => setName(e.target.value)}
              maxLength={MAX_TRACK_NAME_LEN}
              placeholder={t('edit.name_placeholder')}
              disabled={!single}
            />
          </label>

          <label className="settings-page__section" title={namedFieldsDisabledReason}>
            <span className="settings-page__label">{t('edit.description')}</span>
            <textarea
              className="settings-page__input edit-panel__description"
              value={description}
              onChange={(e) => setDescription(e.target.value)}
              maxLength={MAX_TRACK_DESCRIPTION_LEN}
              placeholder={t('edit.description_placeholder')}
              rows={4}
              disabled={!single}
            />
          </label>
        </div>

        {routeStarted && single && (
          <div className="draw-panel__body" role="tabpanel" hidden={tab !== 'route'} inert={saving}>
            {session ? (
              <>
                <EditRouteTools session={session} busy={saving} />
                <label className="draw-panel__switch">
                  <input type="checkbox" checked={showTracks} onChange={(e) => setShowTracks(e.target.checked)} />
                  <span>{t('draw.show_tracks')}</span>
                </label>
              </>
            ) : routeError ? (
              <p className="edit-route__error">{routeError}</p>
            ) : (
              <p className="draw-group__about" role="status">{t('edit_route.loading')}</p>
            )}
          </div>
        )}

        {photosStarted && single && photosUnavailable === null && (
          <div className="draw-panel__body" role="tabpanel" hidden={tab !== 'photos'}>
            <PhotosTab
              track={single}
              photos={photos.photos}
              error={photos.error}
              draft={photoDraft}
              setDraft={setPhotoDraft}
              active={tab === 'photos'}
              busy={saving}
              onPreparingChange={setPreparing}
              onOverlay={photos.onOverlay}
            />
          </div>
        )}

        {session && tab === 'route' && <EditRouteSteps session={session} disabled={saving} />}
        <div className="draw-panel__actions">
          <button type="button" className="draw-panel__primary draw-panel__primary--wide" disabled={saving || preparing} onClick={() => void save()} data-testid="edit-save">
            {saving && photoProgress
              ? t('photos.saving_n', { n: Math.min(photoProgress.done + 1, photoProgress.total), total: photoProgress.total })
              : saving
                ? t('common.saving')
                : t('common.save')}
          </button>
        </div>
        {error && <p className="draw-panel__footnote draw-panel__footnote--error" role="alert">{error}</p>}
        {confirmDiscard && (
          <ConfirmDialog
            title={t('edit.discard_title')}
            message={t('edit.discard_message')}
            confirmLabel={t('edit.discard')}
            cancelLabel={t('edit.keep_editing')}
            onConfirm={async () => cancel()}
            onClose={() => setConfirmDiscard(false)}
          />
        )}
        {hiddenSplitWarning !== null && single && routePending && (
          <ConfirmDialog
            title={t('edit_route.split_hidden_title')}
            message={hiddenSplitWarning}
            confirmLabel={t('edit_route.split_hidden_confirm')}
            busyLabel={t('common.saving')}
            onConfirm={async () => {
              await saveTrackRouteEdit(single.id, routePending.edit, routePending.splitAt, true);
              onClose({ saved: true, routeApplied: true, photosSaved: photosSaved.current });
            }}
            onClose={() => setHiddenSplitWarning(null)}
          />
        )}
      </aside>
      {mapRoot &&
        createPortal(
          <>
            {session && <EditRouteMap map={map} session={session} active={tab === 'route'} locked={saving} showTracks={showTracks} satellite={satellite} />}
            <div className="map-toggles">
              <div className="map-toggles__row">
                <PlaceSearch map={map} isDemo={isDemo} />
                {layers}
              </div>
            </div>
          </>,
          mapRoot,
        )}
    </>
  );
}
