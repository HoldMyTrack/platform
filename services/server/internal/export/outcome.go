package export

import (
	"context"
	"fmt"

	"github.com/jackc/pgx/v5"
)

// FailInternal is the code of a failed Outcome: a build only ever fails on our side.
const FailInternal = "internal"

// Outcome is how a data download's build ended, the one entry of its notification's outcomes
// (docs/IMPLEMENTATION.md §4.36). Code is empty when it was ready. Its size and how long it lasts
// are read from its row, since a newer request ends it early.
type Outcome struct {
	ExportID string `json:"export_id"`
	Code     string `json:"code,omitempty"`
}

// Notify records the outcome of a build in the bell, once per download, in the transaction that
// makes it ready or marks its job failed. A failure of one that got ready is none, and one that gets
// ready after its job was taken for dead replaces the failure, unread again.
func Notify(ctx context.Context, tx pgx.Tx, o Outcome) error {
	_, err := tx.Exec(ctx, `
		INSERT INTO notifications (user_id, kind, batch, outcomes, failures, ended_at, announced_at, settled_at)
		SELECT e.user_id, 'data_download', 'export:' || e.id, $2, CASE WHEN $3 THEN 1 ELSE 0 END, at, at, at
		FROM exports e, clock_timestamp() AS at
		WHERE e.id = $1 AND (NOT $3 OR e.ready_at IS NULL)
		ON CONFLICT (user_id, batch) DO UPDATE SET
			outcomes = EXCLUDED.outcomes, failures = 0, ended_at = EXCLUDED.ended_at,
			announced_at = EXCLUDED.announced_at, settled_at = EXCLUDED.settled_at, read_at = NULL
		WHERE notifications.failures > 0 AND EXCLUDED.failures = 0`, o.ExportID, []Outcome{o}, o.Code != "")
	if err != nil {
		return fmt.Errorf("export notification: %w", err)
	}
	return nil
}
