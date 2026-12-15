package worker

import (
	"context"
	"log/slog"
	"testing"
)

// Finished jobs go 30 days after they finish; a recent one and a pending one, however old, stay.
func TestSweepJobHistoryRemovesOldFinishedJobs(t *testing.T) {
	pool, userID := testPool(t)
	ctx := context.Background()
	job := func(state, finishedAgo, createdAgo string) int64 {
		t.Helper()
		var id int64
		if err := pool.QueryRow(ctx, `
			INSERT INTO jobs (kind, user_id, payload, state, finished_at, created_at)
			VALUES ('test_unknown', $1, '{}', $2, NOW() - $3::interval, NOW() - $4::interval) RETURNING id`,
			userID, state, finishedAgo, createdAgo).Scan(&id); err != nil {
			t.Fatalf("insert job: %v", err)
		}
		return id
	}
	oldDone := job("done", "31 days", "31 days")
	oldFailed := job("failed", "40 days", "40 days")
	recent := job("done", "29 days", "200 days")
	pending := job("pending", "0", "200 days")
	if _, err := pool.Exec(ctx, `UPDATE jobs SET finished_at = NULL WHERE id = $1`, pending); err != nil {
		t.Fatal(err)
	}

	if err := sweepJobHistory(ctx, pool, slog.New(slog.DiscardHandler)); err != nil {
		t.Fatal(err)
	}
	for id, want := range map[int64]bool{oldDone: false, oldFailed: false, recent: true, pending: true} {
		var exists bool
		if err := pool.QueryRow(ctx, `SELECT EXISTS (SELECT 1 FROM jobs WHERE id = $1)`, id).Scan(&exists); err != nil {
			t.Fatal(err)
		}
		if exists != want {
			t.Errorf("job %d kept = %v, want %v", id, exists, want)
		}
	}
}

// A notification goes 30 days after it was made, and its jobs stay until their own time.
func TestSweepNotifications(t *testing.T) {
	pool, userID := testPool(t)
	ctx := context.Background()
	if _, err := pool.Exec(ctx, `
		WITH n AS (
			INSERT INTO notifications (user_id, kind, batch, created_at)
			VALUES ($1, 'import', 'old', NOW() - interval '31 days'), ($1, 'import', 'recent', NOW() - interval '29 days')
			RETURNING id
		)
		INSERT INTO jobs (kind, user_id, payload, state, finished_at, notification_id)
		SELECT 'test_unknown', $1, '{}', 'done', NOW(), id FROM n`, userID); err != nil {
		t.Fatal(err)
	}
	if err := sweepNotifications(ctx, pool); err != nil {
		t.Fatal(err)
	}
	var left string
	var jobs int
	if err := pool.QueryRow(ctx, `
		SELECT (SELECT string_agg(batch, ' ') FROM notifications WHERE user_id = $1), (SELECT count(*) FROM jobs WHERE user_id = $1)`,
		userID).Scan(&left, &jobs); err != nil {
		t.Fatal(err)
	}
	if left != "recent" || jobs != 2 {
		t.Errorf("left %q and %d jobs, want recent and 2", left, jobs)
	}
}
