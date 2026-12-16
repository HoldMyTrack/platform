package worker

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/HoldMyTrack/platform/services/server/internal/storage"
)

// A Private location job that failed before recording its run has its tracks queued again; one
// abandoned for killing its worker gives up on them and says so. Either way they stay Pending,
// and so off the map (docs/SPEC.md FR-7.1, FR-9.7).
func TestFailedReprivacyIsQueuedAgainOrGivenUpOn(t *testing.T) {
	for _, c := range []struct {
		name            string
		attempts        int
		run             func() error
		reruns, failure int
	}{
		{"failed", 0, func() error { return errors.New("boom") }, 1, 0},
		{"panicked", 0, func() error { panic("boom") }, 1, 0},
		{"abandoned", maxCrashes, nil, 0, 1},
	} {
		t.Run(c.name, func(t *testing.T) {
			pool, userID := testPool(t)
			ctx := context.Background()
			was := jobRunner
			jobRunner = func(context.Context, *pgxpool.Pool, *storage.Store, *slog.Logger, job) error { return c.run() }
			t.Cleanup(func() { jobRunner = was })
			var trackID string
			if err := pool.QueryRow(ctx, `
				INSERT INTO tracks (user_id, source, external_id, track_type, started_at, timezone, edit_pending)
				VALUES ($1, 'upload', 'dead-reprivacy', 'run', NOW(), 'UTC', true) RETURNING id::text`, userID).Scan(&trackID); err != nil {
				t.Fatal(err)
			}
			var notificationID int64
			if err := pool.QueryRow(ctx, `
				INSERT INTO notifications (user_id, kind, outcomes) VALUES ($1, 'private_location', '[{"location_id": "x", "tracks": 1, "runs": 0}]') RETURNING id`, userID).Scan(&notificationID); err != nil {
				t.Fatal(err)
			}
			stale := time.Now().Add(-2 * claimLease)
			id := insertJobOfKind(t, pool, userID, "reprivacy", fmt.Sprintf(`{"user_id":%q,"track_ids":[%q],"notification_id":%d}`, userID, trackID, notificationID), "2000-01-01T00:00:00Z", c.attempts, &stale)
			if _, err := claimAndRunOne(ctx, pool, nil, slog.New(slog.DiscardHandler)); err != nil {
				t.Fatal(err)
			}
			if r := readJob(t, pool, id); r.state != "failed" {
				t.Fatalf("job %+v, want failed", r)
			}
			var pending bool
			var reruns, failures int
			if err := pool.QueryRow(ctx, `
				SELECT edit_pending, (SELECT failures FROM notifications WHERE id = $3),
				  (SELECT count(*) FROM jobs WHERE user_id = $2 AND kind = 'reprivacy' AND state = 'pending'
				     AND payload->'track_ids' ? $1::text AND (payload->>'retry')::int = 1 AND (payload->>'notification_id')::bigint = $3)
				FROM tracks WHERE id::text = $1`, trackID, userID, notificationID).Scan(&pending, &failures, &reruns); err != nil {
				t.Fatal(err)
			}
			if !pending || reruns != c.reruns || failures != c.failure {
				t.Errorf("pending %v, %d reruns, %d failures; want true, %d, %d", pending, reruns, failures, c.reruns, c.failure)
			}
		})
	}
}
