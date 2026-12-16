package ingest

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/HoldMyTrack/platform/services/server/internal/fog"
)

// FailEditTooShort is a route edit that leaves less than a line. Translated like the Fail*
// codes, but no import fails with it.
const FailEditTooShort = "edit_too_short"

// EditOutcome is how a route edit or split ended, the one entry of its notification's outcomes
// (docs/IMPLEMENTATION.md §4.36). The track's words are copied, since it may be deleted later.
// Code is empty when the edit was applied.
type EditOutcome struct {
	TrackID string `json:"track_id"`
	Split   bool   `json:"split"`
	Name    string `json:"name"`
	Type    string `json:"type"`
	Day     string `json:"day"`
	Code    string `json:"code"`
	// Kept is whether a failed edit is known to have left the previous route in place.
	Kept bool `json:"kept"`
}

// routeSavedError is a failure once the new route was, or may have been, written: the track has
// it, perhaps without its coverage.
type routeSavedError struct{ error }

func (e routeSavedError) Unwrap() error { return e.error }

// routeKept reports whether a failed edit left the previous route. A nil cause, of a job that
// died, says nothing about how far it got.
func routeKept(cause error) bool {
	return cause != nil && !errors.As(cause, new(routeSavedError))
}

func editFailureCode(cause error) string {
	switch {
	case cause == nil:
		return FailInternal
	case errors.Is(cause, errFewPointsAfterEdit):
		return FailEditTooShort
	}
	return FailureCode(cause)
}

// editBatch names the notification of one edit job. The colon keeps it apart from a client's own
// batch ids, which can't hold one.
func editBatch(jobID int64) string { return fmt.Sprintf("edit:%d", jobID) }

// notifyEdit records how the edit ended, once per job. An applied edit only pops up: it isn't
// listed, and comes read. A track deleted meanwhile gets no notification.
func notifyEdit(ctx context.Context, tx pgx.Tx, jobID int64, job EditJob, code string, kept bool) error {
	_, err := tx.Exec(ctx, `
		INSERT INTO notifications (user_id, kind, batch, listed, outcomes, failures, ended_at, announced_at, settled_at, read_at)
		SELECT user_id, 'route_edit', $3, $5::text <> '',
		       jsonb_build_array(jsonb_strip_nulls(jsonb_build_object(
		         'track_id', id, 'split', $4::boolean, 'name', name, 'type', track_type,
		         'day', (started_at AT TIME ZONE timezone)::date, 'code', NULLIF($5, ''), 'kept', $6::boolean))),
		       CASE WHEN $5 = '' THEN 0 ELSE 1 END, at, at, at, CASE WHEN $5 = '' THEN at END
		FROM tracks, clock_timestamp() AS at
		WHERE id = $1 AND user_id = $2
		ON CONFLICT (user_id, batch) DO NOTHING
	`, job.TrackID, job.UserID, editBatch(jobID), job.SplitID != "", code, kept)
	if err != nil {
		return fmt.Errorf("notify: %w", err)
	}
	return nil
}

// editRecorded reports whether the job has recorded how its edit ended.
func editRecorded(ctx context.Context, db Querier, jobID int64, job EditJob) (bool, error) {
	rows, err := db.Query(ctx, `SELECT EXISTS (SELECT 1 FROM notifications WHERE user_id = $1 AND batch = $2)`, job.UserID, editBatch(jobID))
	if err != nil {
		return false, err
	}
	return pgx.CollectExactlyOneRow(rows, pgx.RowTo[bool])
}

// clearEditPending takes the job's tracks out of Pending, except one a queued Private location
// change will reprocess: its route isn't clipped for that location yet, so it stays off the map
// until that job lands.
func clearEditPending(ctx context.Context, tx pgx.Tx, job EditJob) error {
	rows, err := tx.Query(ctx, `
		UPDATE tracks a SET edit_pending = false
		WHERE a.id = ANY($1::uuid[]) AND a.user_id = $2
		  AND NOT EXISTS (
			SELECT 1 FROM jobs j
			WHERE j.user_id = $2 AND j.kind = 'reprivacy' AND j.state = 'pending'
			  AND j.payload->'track_ids' ? a.id::text
		  )
		RETURNING a.id::text
	`, job.trackIDs(), job.UserID)
	if err != nil {
		return fmt.Errorf("clear edit_pending: %w", err)
	}
	cleared, err := pgx.CollectRows(rows, pgx.RowTo[string])
	if err != nil {
		return fmt.Errorf("clear edit_pending: %w", err)
	}
	return resolveLocationFailures(ctx, tx, job.UserID, cleared)
}

// FailRouteEdit gives a failed edit's tracks back, Pending cleared and back in Fog, and says so
// in the bell. It runs in the transaction that marks the job failed: that job is never claimed
// again, so nothing else would clear Pending. cause is nil for a job that died. An edit recorded
// already was applied and only its last render failed, so it only has its Fog rendered.
func FailRouteEdit(ctx context.Context, tx pgx.Tx, jobID int64, job EditJob, cause error) error {
	recorded, err := editRecorded(ctx, tx, jobID, job)
	if err != nil {
		return err
	}
	if !recorded {
		if err := clearEditPending(ctx, tx, job); err != nil {
			return err
		}
		// The job's first render drew these tiles without the track and cleared their dirty flags.
		if err := markPendingTilesDirty(ctx, tx, job.UserID, job.trackIDs()); err != nil {
			return err
		}
		if err := fog.BumpMapVersion(ctx, tx, job.UserID); err != nil {
			return err
		}
		// A run before this one, cut off by a shutdown or a crash, may have written the route.
		var firstRun bool
		if err := tx.QueryRow(ctx, `SELECT COALESCE((SELECT attempts <= 1 FROM jobs WHERE id = $1), false)`, jobID).Scan(&firstRun); err != nil {
			return err
		}
		if err := notifyEdit(ctx, tx, jobID, job, editFailureCode(cause), firstRun && routeKept(cause)); err != nil {
			return err
		}
	}
	// The caller renders once this commits. The job keeps the coverage status busy until then, and
	// stands in if that fails. Alone it isn't enough: the render lane can be paused for the rest of
	// the day (internal/budget). Not EnqueueRenderFog, whose waiting job could read the dirty flags
	// before this commits.
	payload, err := json.Marshal(RenderFogJob{UserID: job.UserID, FailedEdit: jobID})
	if err != nil {
		return err
	}
	_, err = tx.Exec(ctx, `INSERT INTO jobs (kind, user_id, payload) VALUES ('render_fog', $1, $2)`, job.UserID, payload)
	return err
}

// DropFailedEditRender removes the render FailRouteEdit queued for the job, unless the render lane
// has it already.
func DropFailedEditRender(ctx context.Context, pool *pgxpool.Pool, jobID int64, job EditJob) error {
	_, err := pool.Exec(ctx, `
		DELETE FROM jobs
		WHERE user_id = $1 AND kind = 'render_fog' AND state = 'pending' AND locked_at IS NULL
		  AND payload->'failed_edit' = to_jsonb($2::bigint)`, job.UserID, jobID)
	return err
}
