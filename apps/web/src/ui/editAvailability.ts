/** Why the editing panel's route tools or photos can't be used for its one track, as a message key,
 *  or null: the server's answer (`GET /v2/tracks/{id}`'s `route_edit` and `photos`). With several
 *  tracks the panel has neither. */
import type { TrackDetail } from '../api.ts';
import type { MessageKey } from '../i18n/en.ts';

const TRACK_EDIT_MESSAGES: Record<NonNullable<TrackDetail['routeEdit']>, MessageKey> = {
  pending: 'tracks.edit_route_processing',
  private: 'tracks.private_title',
  no_original: 'tracks.edit_route_no_original',
  bad_times: 'tracks.edit_route_bad_times',
};

/** The route tools edit a track the server allows (FR-5.7). */
export function editRouteBlocker(track: Pick<TrackDetail, 'routeEdit'> | null): MessageKey | null {
  const reason = track?.routeEdit;
  return reason ? (TRACK_EDIT_MESSAGES[reason] ?? null) : null;
}

/** Photos need a route to sit on (FR-15.1). */
export function editPhotosBlocker(track: Pick<TrackDetail, 'photos'> | null): MessageKey | null {
  return track?.photos === 'private' ? 'tracks.private_title' : null;
}
