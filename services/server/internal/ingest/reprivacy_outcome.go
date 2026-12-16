package ingest

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"slices"

	"github.com/jackc/pgx/v5"
)

// LocationOutcome is how a Private location change went over the tracks it reached, the one entry
// of its notification's outcomes (docs/IMPLEMENTATION.md §4.36). The location's name isn't copied:
// deleting a location takes its name with it.
type LocationOutcome struct {
	LocationID string `json:"location_id"`
	Deleted    bool   `json:"deleted"`
	Tracks     int    `json:"tracks"`
	// Waiting is how many of them a rerun is still to come for.
	Waiting int `json:"waiting"`
	// Failed is the ones no rerun is left for, which stay Pending; Code is set with them.
	Failed []string `json:"failed,omitempty"`
	Code   string   `json:"code,omitempty"`
	// Runs is how many runs have been recorded (ReprivacyJob.Retry counts them from 0).
	Runs int `json:"runs"`
}

// LocationChange is what was changed, for its notification.
type LocationChange struct {
	ID      string
	Deleted bool
}

// recordRun takes in the run numbered retry, which failed on the given tracks, and reports
// whether the change is to be announced: when some track has been through, or again when tracks
// are given up on.
func (o *LocationOutcome) recordRun(retry int, failed []string, rerun, announced bool) bool {
	o.Runs = retry + 1
	if rerun {
		o.Waiting = len(failed)
		return !announced && o.Waiting < o.Tracks
	}
	o.Waiting = 0
	if len(failed) > 0 {
		o.Failed, o.Code = failed, FailInternal
		return true
	}
	return !announced
}

// insertLocationNotification makes the change's notification, unannounced until a run ends.
func insertLocationNotification(ctx context.Context, tx pgx.Tx, userID string, change LocationChange, tracks int) (int64, error) {
	outcomes, err := json.Marshal([]LocationOutcome{{LocationID: change.ID, Deleted: change.Deleted, Tracks: tracks}})
	if err != nil {
		return 0, err
	}
	var id int64
	if err := tx.QueryRow(ctx, `INSERT INTO notifications (user_id, kind, outcomes) VALUES ($1, 'private_location', $2) RETURNING id`,
		userID, outcomes).Scan(&id); err != nil {
		return 0, fmt.Errorf("notification: %w", err)
	}
	return id, nil
}

// readLocationOutcome reads the job's notification, locked when query says so. ok is false when
// it has none: the job was queued before they existed, or it was swept.
func readLocationOutcome(ctx context.Context, db Querier, job ReprivacyJob, lock string) (o LocationOutcome, announced, ok bool, err error) {
	if job.NotificationID == 0 {
		return o, false, false, nil
	}
	rows, err := db.Query(ctx, `SELECT outcomes->0, announced_at IS NOT NULL FROM notifications WHERE id = $1 AND user_id = $2 `+lock, job.NotificationID, job.UserID)
	if err != nil {
		return o, false, false, err
	}
	var raw []byte
	_, err = pgx.CollectExactlyOneRow(rows, func(row pgx.CollectableRow) (struct{}, error) {
		return struct{}{}, row.Scan(&raw, &announced)
	})
	if errors.Is(err, pgx.ErrNoRows) {
		return o, false, false, nil
	}
	if err != nil {
		return o, false, false, err
	}
	return o, announced, true, json.Unmarshal(raw, &o)
}

// reprivacyRecorded reports whether this run of the job has recorded what it did.
func reprivacyRecorded(ctx context.Context, db Querier, job ReprivacyJob) (bool, error) {
	o, _, ok, err := readLocationOutcome(ctx, db, job, "")
	return ok && o.Runs > job.Retry, err
}

// lockLocationNotifications locks what ending a run may write, its own notification and those with
// failures it may resolve, in the order the bell's reads lock them.
func lockLocationNotifications(ctx context.Context, tx pgx.Tx, job ReprivacyJob) error {
	_, err := tx.Exec(ctx, `
		SELECT id FROM notifications
		WHERE user_id = $1 AND kind = 'private_location' AND (id = $2 OR failures > 0)
		ORDER BY id FOR UPDATE`, job.UserID, job.NotificationID)
	return err
}

// endReprivacyRun queues the rerun of the tracks a run failed on, if one is left and rerun allows
// it, and records the run, in the transaction that ends it. A failed track that isn't Pending any
// more is left out: a later change has clipped it, or it was deleted. A run recorded already, by
// another worker that took the job for dead, changes nothing.
func endReprivacyRun(ctx context.Context, tx pgx.Tx, job ReprivacyJob, failed []string, rerun bool) error {
	o, announced, ok, err := readLocationOutcome(ctx, tx, job, "FOR UPDATE")
	if err != nil || (ok && o.Runs > job.Retry) {
		return err
	}
	if len(failed) > 0 {
		rows, err := tx.Query(ctx, `SELECT id::text FROM tracks WHERE user_id = $1 AND id = ANY($2::uuid[]) AND edit_pending`, job.UserID, failed)
		if err != nil {
			return err
		}
		if failed, err = pgx.CollectRows(rows, pgx.RowTo[string]); err != nil {
			return err
		}
	}
	if len(failed) > 0 && rerun {
		if rerun, err = enqueueReprivacyRetry(ctx, tx, job, failed); err != nil {
			return fmt.Errorf("queue retry: %w", err)
		}
	}
	if !ok {
		return nil
	}
	announces := o.recordRun(job.Retry, failed, rerun && len(failed) > 0, announced)
	outcomes, err := json.Marshal([]LocationOutcome{o})
	if err != nil {
		return err
	}
	failures := 0
	if o.Code != "" {
		failures = 1
	}
	_, err = tx.Exec(ctx, `
		UPDATE notifications SET outcomes = $2, failures = $3,
			settled_at = CASE WHEN $4 THEN clock_timestamp() END,
			ended_at = CASE WHEN $5 THEN clock_timestamp() ELSE ended_at END,
			announced_at = CASE WHEN $5 THEN clock_timestamp() ELSE announced_at END,
			read_at = CASE WHEN $5 THEN NULL ELSE read_at END
		WHERE id = $1`, job.NotificationID, outcomes, failures, o.Waiting == 0, announces)
	return err
}

// resolveLocationFailures takes tracks that have left Pending out of the notifications that gave
// up on them: they are back on the map, clipped for the locations there are now.
func resolveLocationFailures(ctx context.Context, tx pgx.Tx, userID string, cleared []string) error {
	if len(cleared) == 0 {
		return nil
	}
	type given struct {
		id  int64
		raw []byte
	}
	rows, err := tx.Query(ctx, `
		SELECT id, outcomes->0 FROM notifications
		WHERE user_id = $1 AND kind = 'private_location' AND failures > 0 AND outcomes->0->'failed' ?| $2
		ORDER BY id FOR UPDATE`, userID, cleared)
	if err != nil {
		return err
	}
	list, err := pgx.CollectRows(rows, func(row pgx.CollectableRow) (g given, err error) {
		err = row.Scan(&g.id, &g.raw)
		return g, err
	})
	if err != nil {
		return err
	}
	for _, g := range list {
		var o LocationOutcome
		if err := json.Unmarshal(g.raw, &o); err != nil {
			return err
		}
		o.Failed = slices.DeleteFunc(o.Failed, func(id string) bool { return slices.Contains(cleared, id) })
		failures := 1
		if len(o.Failed) == 0 {
			o.Code, failures = "", 0
		}
		outcomes, err := json.Marshal([]LocationOutcome{o})
		if err != nil {
			return err
		}
		if _, err := tx.Exec(ctx, `UPDATE notifications SET outcomes = $2, failures = $3 WHERE id = $1`, g.id, outcomes, failures); err != nil {
			return err
		}
	}
	return nil
}

// reprivacyRecordedError is a failure after the run was recorded, its failed tracks' rerun queued.
type reprivacyRecordedError struct{ error }

func (e reprivacyRecordedError) Unwrap() error { return e.error }

// FailReprivacy ends a run that failed before it could record itself, its tracks all still
// Pending: they are queued again, or given up on when no rerun is left or the job was abandoned
// (a nil cause), having died too often already. It runs in the transaction that marks the job
// failed, since nothing would pick its tracks up after that.
func FailReprivacy(ctx context.Context, tx pgx.Tx, job ReprivacyJob, cause error) error {
	if errors.As(cause, new(reprivacyRecordedError)) {
		return nil
	}
	recorded, err := reprivacyRecorded(ctx, tx, job)
	if err != nil || recorded {
		return err
	}
	return endReprivacyRun(ctx, tx, job, job.TrackIDs, cause != nil)
}
