package ingest

import (
	"context"
	"encoding/json"
	"fmt"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/HoldMyTrack/platform/services/server/internal/fog"
	"github.com/HoldMyTrack/platform/services/server/internal/storage"
)

// ReprivacyJob is the `reprivacy` job's payload (IMPLEMENTATION.md §7): the tracks one
// Private location change may have affected, to be reprocessed against the account's
// current set of locations.
type ReprivacyJob struct {
	UserID   string   `json:"user_id"`
	TrackIDs []string `json:"track_ids"`
	// Retry is how many runs before this one failed on these tracks (reprivacyRetryDelays).
	Retry int `json:"retry,omitempty"`
	// NotificationID is the change's notification, which each run is recorded in.
	NotificationID int64 `json:"notification_id,omitempty"`
}

// reprivacyRetryDelays are the waits before each rerun of the tracks a `reprivacy` run
// failed on. They stay Pending, and so off the map, until a run succeeds: their stored
// geometry was clipped without the new location. Once these run out they stay Pending.
var reprivacyRetryDelays = []time.Duration{time.Minute, 5 * time.Minute, 30 * time.Minute, 2 * time.Hour, 12 * time.Hour}

// zoneMarginM widens the affected-set search past where a clipped end can lie: the stored
// trajectory is simplified (a few metres of tolerance).
const zoneMarginM = 25

// AffectedTracks returns the tracks of userID whose display trajectory comes near
// enough a circle that a location placed, or previously placed, there could clip them. Run
// inside the caller's transaction, after the privacy_zones change itself.
//
// An end lies up to a radius past the edge it left through (clipStart), and that radius is
// the largest of the locations the last hidden point lay in. On its own, a circle's ends lie
// within twice its radius. Overlapping locations clip as one shape: an end can leave through
// another location's edge, a radius further on. So the search covers the cluster of the
// account's locations that overlap the circle, directly or through each other: within each
// one's radius plus the cluster's largest radius (plus zoneMarginM) of its center.
func AffectedTracks(ctx context.Context, tx pgx.Tx, userID string, lat, lon float64, radiusM int) ([]string, error) {
	rows, err := tx.Query(ctx, `
		WITH RECURSIVE circle AS (
			SELECT ST_SetSRID(ST_MakePoint($3, $2), 4326)::geography AS center
		), cluster(id) AS (
			SELECT z.id FROM privacy_zones z, circle c
			WHERE z.user_id = $1 AND ST_DWithin(z.center, c.center, z.radius_m + $4)
			UNION
			SELECT z.id FROM cluster k
			JOIN privacy_zones kz ON kz.id = k.id
			JOIN privacy_zones z ON z.user_id = $1 AND ST_DWithin(z.center, kz.center, z.radius_m + kz.radius_m)
		), zones AS (
			SELECT z.center, z.radius_m FROM privacy_zones z JOIN cluster USING (id)
			UNION ALL
			SELECT center, $4 FROM circle
		), reach AS (
			SELECT max(radius_m) AS r FROM zones
		)
		SELECT a.id FROM tracks a, reach
		WHERE a.user_id = $1 AND a.raw_payload_key IS NOT NULL
		  AND a.trajectory IS NOT NULL
		  AND EXISTS (
			SELECT 1 FROM zones z
			WHERE ST_DWithin(a.trajectory::geography, z.center, z.radius_m + reach.r + $5)
		  )
	`, userID, lat, lon, radiusM, zoneMarginM)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, pgx.RowTo[string])
}

// AffectedUnseenTracks is AffectedTracks for the tracks a location change can bring back but
// whose trajectory doesn't say so: those entirely inside Private locations, which have none, and
// every drawn one. A drawn straight leg can be kilometers long, and one that starts inside a
// location is cut back to its far point (clipStart), beyond where AffectedTracks looks. There are
// few of either, and reprocessing one the change doesn't touch changes nothing.
func AffectedUnseenTracks(ctx context.Context, tx pgx.Tx, userID string) ([]string, error) {
	rows, err := tx.Query(ctx, `
		SELECT id FROM tracks
		WHERE user_id = $1 AND raw_payload_key IS NOT NULL
		  AND (trajectory IS NULL OR drawn)
	`, userID)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, pgx.RowTo[string])
}

// EnqueueReprivacy marks every given track Pending — the same flag, and the same track
// list badge, as a route edit (§4.7.7) — and enqueues one `reprivacy` job for all of them,
// inside the caller's transaction so a location is never saved without its reprocessing on
// the way. Unlike EnqueueRouteEdit it doesn't skip a track already pending: an edit in
// flight was clipped with the old locations, and this job, queued behind it, fixes that.
// Their tiles are marked dirty too, so the job's first render drops them from Fog
// (markPendingTilesDirty).
//
// It makes the change's notification too. A change that reaches no track has neither.
func EnqueueReprivacy(ctx context.Context, tx pgx.Tx, userID string, change LocationChange, trackIDs []string) error {
	if len(trackIDs) == 0 {
		return nil
	}
	if _, err := tx.Exec(ctx, `
		UPDATE tracks SET edit_pending = true WHERE user_id = $1 AND id = ANY($2::uuid[])
	`, userID, trackIDs); err != nil {
		return err
	}
	if err := markPendingTilesDirty(ctx, tx, userID, trackIDs); err != nil {
		return err
	}
	// Pending drops them from the tracks tiles now, not at the job's first render.
	if err := fog.BumpMapVersion(ctx, tx, userID); err != nil {
		return err
	}
	job := ReprivacyJob{UserID: userID, TrackIDs: trackIDs}
	var err error
	if job.NotificationID, err = insertLocationNotification(ctx, tx, userID, change, len(trackIDs)); err != nil {
		return err
	}
	payload, err := json.Marshal(job)
	if err != nil {
		return err
	}
	_, err = tx.Exec(ctx, `INSERT INTO jobs (kind, user_id, payload) VALUES ('reprivacy', $1, $2)`, job.UserID, payload)
	return err
}

// ProcessReprivacy reprocesses a batch of tracks against the account's current Private
// locations. It renders twice, each time every dirty tile once — not one composite per
// track, which for a location at home would redo the same busy tiles hundreds of times:
// first before reprocessing, which drops the batch (Pending, and so left out of the render)
// from Fog; then after clearing Pending, which brings it back with its new masks.
// Pending therefore clears just before the second render; the client refreshes Fog
// off the coverage status (this job counts as rendering until it returns), not off the badge.
//
// A track that fails stays Pending: clearing the flag would put its old geometry, clipped
// without the new location, back on the map. A later job reruns it (reprivacyRetryDelays),
// queued in the transaction that clears the rest, and this job still fails, naming them. A run
// that fails before that transaction leaves every track Pending, for FailReprivacy. One handed
// back by a shutdown after it only renders.
func ProcessReprivacy(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, jobID int64, job ReprivacyJob) error {
	recorded, err := reprivacyRecorded(ctx, pool, job)
	if err != nil {
		return fmt.Errorf("reprivacy: %w", err)
	}
	if err := fog.RenderUser(ctx, pool, store, job.UserID); err != nil {
		return fmt.Errorf("reprivacy: render fog: %w", err)
	}
	if recorded {
		return nil
	}

	var done, failedIDs, failed []string
	for _, id := range job.TrackIDs {
		if err := reprocessTrack(ctx, pool, store, job.UserID, id, nil); err != nil {
			failedIDs = append(failedIDs, id)
			failed = append(failed, fmt.Sprintf("%s: %v", id, err))
			continue
		}
		done = append(done, id)
	}

	tx, err := pool.Begin(ctx)
	if err != nil {
		return fmt.Errorf("reprivacy: begin: %w", err)
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op once committed
	if err := lockLocationNotifications(ctx, tx, job); err != nil {
		return fmt.Errorf("reprivacy: %w", err)
	}
	if err := endReprivacyRun(ctx, tx, job, failedIDs, true); err != nil {
		return fmt.Errorf("reprivacy: %w", err)
	}
	// A later location change still queued for any of these will reprocess it again — leave
	// its badge on until that one lands.
	rows, err := tx.Query(ctx, `
		UPDATE tracks a SET edit_pending = false
		WHERE a.user_id = $1 AND a.id = ANY($2::uuid[])
		  AND NOT EXISTS (
			SELECT 1 FROM jobs j
			WHERE j.user_id = $1 AND j.kind = 'reprivacy' AND j.state = 'pending' AND j.id > $3
			  AND j.payload->'track_ids' ? a.id::text
		  )
		RETURNING a.id::text
	`, job.UserID, done, jobID)
	if err != nil {
		return fmt.Errorf("reprivacy: clear edit_pending: %w", err)
	}
	cleared, err := pgx.CollectRows(rows, pgx.RowTo[string])
	if err != nil {
		return fmt.Errorf("reprivacy: clear edit_pending: %w", err)
	}
	if err := resolveLocationFailures(ctx, tx, job.UserID, cleared); err != nil {
		return fmt.Errorf("reprivacy: %w", err)
	}
	if err := tx.Commit(ctx); err != nil {
		return fmt.Errorf("reprivacy: commit: %w", err)
	}
	if err := fog.RenderUser(ctx, pool, store, job.UserID); err != nil {
		return reprivacyRecordedError{fmt.Errorf("reprivacy: render fog: %w", err)}
	}

	if len(failed) > 0 {
		return reprivacyRecordedError{fmt.Errorf("reprivacy: %d of %d tracks failed: %s", len(failed), len(job.TrackIDs), strings.Join(failed, "; "))}
	}
	return nil
}

// enqueueReprivacyRetry queues the next rerun of ids after job failed on them, or none, reporting
// false, once reprivacyRetryDelays has run out, which leaves them Pending.
func enqueueReprivacyRetry(ctx context.Context, tx pgx.Tx, job ReprivacyJob, ids []string) (bool, error) {
	delay, ok := reprivacyRetryDelay(job.Retry)
	if !ok {
		return false, nil
	}
	payload, err := json.Marshal(ReprivacyJob{UserID: job.UserID, TrackIDs: ids, Retry: job.Retry + 1, NotificationID: job.NotificationID})
	if err != nil {
		return false, err
	}
	_, err = tx.Exec(ctx, `
		INSERT INTO jobs (kind, user_id, payload, run_after)
		VALUES ('reprivacy', $1, $2, NOW() + make_interval(secs => $3))
	`, job.UserID, payload, delay.Seconds())
	return err == nil, err
}

// reprivacyRetryDelay is the wait before the rerun that follows a failure of retry-th rerun
// (0 for the first run), and false once there are no reruns left.
func reprivacyRetryDelay(retry int) (time.Duration, bool) {
	if retry < 0 || retry >= len(reprivacyRetryDelays) {
		return 0, false
	}
	return reprivacyRetryDelays[retry], true
}

// markPendingTilesDirty flags every z14 tile the given tracks' current masks cover, inside
// the transaction that marks them Pending — so the reprocess job's first render leaves them out
// of Fog, and the tiles are already dirty however soon that job runs. The same upsert
// as MarkFogTilesDirty, fed straight from track_tile_masks rather than a tile list.
func markPendingTilesDirty(ctx context.Context, tx pgx.Tx, userID string, trackIDs []string) error {
	_, err := tx.Exec(ctx, `
		INSERT INTO fog_tiles (user_id, zoom, tile_x, tile_y, dirty)
		SELECT DISTINCT $1::uuid, m.zoom, m.tile_x, m.tile_y, true
		FROM track_tile_masks m
		WHERE m.track_id = ANY($2::uuid[]) AND m.zoom = $3
		ON CONFLICT (user_id, zoom, tile_x, tile_y) DO UPDATE SET dirty = true, dirty_gen = fog_tiles.dirty_gen + 1
	`, userID, trackIDs, FogZoom)
	return err
}
