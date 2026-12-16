package worker

import (
	"context"
	"encoding/json"
	"errors"
	"log/slog"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/HoldMyTrack/platform/services/server/internal/export"
	"github.com/HoldMyTrack/platform/services/server/internal/fog"
	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
	"github.com/HoldMyTrack/platform/services/server/internal/storage"
)

// failJob is recordOutcome's exec for marking j failed, with settleFailed in the same
// transaction.
func failJob(pool *pgxpool.Pool, log *slog.Logger, j job, cause error) execFunc {
	return func(ctx context.Context, sql string, args ...any) (pgconn.CommandTag, error) {
		tx, err := pool.Begin(ctx)
		if err != nil {
			return pgconn.CommandTag{}, err
		}
		defer tx.Rollback(ctx) //nolint:errcheck // no-op once committed
		tag, err := tx.Exec(ctx, sql, args...)
		if err != nil {
			return tag, err
		}
		if tag.RowsAffected() > 0 { // else the claim is another loop's, and so are its tracks
			if err := settleFailed(ctx, tx, log, j, cause); err != nil {
				return tag, err
			}
		}
		return tag, tx.Commit(ctx)
	}
}

// settleFailed sees to what a failed or abandoned job leaves behind, in tx, which marks the job
// failed: that job is never claimed again, so nothing else would. An edit_route's track, left
// Pending, is given back (ingest.FailRouteEdit), a reprivacy's are queued again or given up on
// (ingest.FailReprivacy), and an export's owner is told (export.Notify). cause is nil for an
// abandoned job.
//
// It returns only an error worth trying again (passing). Any other is logged and undone alone, so
// a job that can't be settled is still marked failed rather than claimed forever.
func settleFailed(ctx context.Context, tx pgx.Tx, log *slog.Logger, j job, cause error) error {
	var settle func(pgx.Tx) error
	switch j.kind {
	case "edit_route":
		if errors.As(cause, new(panicError)) {
			cause = nil // how far it got isn't known
		}
		settle = func(tx pgx.Tx) error {
			var ej ingest.EditJob
			if err := json.Unmarshal(j.payload, &ej); err != nil {
				return err
			}
			return ingest.FailRouteEdit(ctx, tx, j.id, ej, cause)
		}
	case "reprivacy":
		settle = func(tx pgx.Tx) error {
			var rj ingest.ReprivacyJob
			if err := json.Unmarshal(j.payload, &rj); err != nil {
				return err
			}
			return ingest.FailReprivacy(ctx, tx, rj, cause)
		}
	case "export":
		settle = func(tx pgx.Tx) error {
			var ej ExportJob
			if err := json.Unmarshal(j.payload, &ej); err != nil {
				return err
			}
			return export.Notify(ctx, tx, export.Outcome{ExportID: ej.ExportID, Code: export.FailInternal})
		}
	default:
		return nil
	}
	err := pgx.BeginFunc(ctx, tx, settle) // a savepoint
	if err != nil && !passing(err) {
		log.Error("failed job not settled", "job_id", j.id, "kind", j.kind, "err", err)
		return nil
	}
	return err
}

// renderFailedEdit brings a failed edit's track back in Fog, here in the main lane, which the
// daily budget never pauses. Cut off or failed, it leaves the render settleFailed queued.
func renderFailedEdit(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, log *slog.Logger, j job) {
	if j.kind != "edit_route" {
		return
	}
	defer func() {
		if r := recover(); r != nil {
			log.Error("failed edit's fog not rendered", "job_id", j.id, "panic", r)
		}
	}()
	var ej ingest.EditJob
	if err := json.Unmarshal(j.payload, &ej); err != nil {
		return
	}
	err := fog.RenderUser(ctx, pool, store, ej.UserID)
	if err == nil {
		err = ingest.DropFailedEditRender(ctx, pool, j.id, ej)
	}
	if err != nil {
		log.Warn("failed edit's fog left to its queued render", "job_id", j.id, "err", err)
	}
}
