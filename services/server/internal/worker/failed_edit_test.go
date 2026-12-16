package worker

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
	"github.com/HoldMyTrack/platform/services/server/internal/storage"
	"github.com/HoldMyTrack/platform/services/server/internal/storage/storagetest"
)

// An edit that never got to clean up after itself, abandoned or panicked, doesn't leave its
// track Pending, and the bell has its failure (docs/SPEC.md FR-5.7, FR-9.7).
func TestDeadRouteEditGivesItsTrackBack(t *testing.T) {
	for _, c := range []struct {
		name     string
		attempts int
	}{{"abandoned", maxCrashes}, {"panicked", 0}} {
		t.Run(c.name, func(t *testing.T) {
			pool, userID := testPool(t)
			ctx := context.Background()
			srv := httptest.NewServer(storagetest.New())
			t.Cleanup(srv.Close)
			store, err := storage.New(srv.URL, "test", "test", "test")
			if err != nil {
				t.Fatal(err)
			}
			was := jobRunner
			jobRunner = func(context.Context, *pgxpool.Pool, *storage.Store, *slog.Logger, job) error { panic("boom") }
			t.Cleanup(func() { jobRunner = was })
			var trackID string
			if err := pool.QueryRow(ctx, `
				INSERT INTO tracks (user_id, source, external_id, track_type, started_at, timezone, edit_pending)
				VALUES ($1, 'upload', 'dead-edit', 'run', NOW(), 'UTC', true) RETURNING id::text`, userID).Scan(&trackID); err != nil {
				t.Fatal(err)
			}
			// Drawn without the track by the job's first render, which cleared the dirty flag.
			if _, err := pool.Exec(ctx, `INSERT INTO track_tile_masks (track_id, zoom, tile_x, tile_y) VALUES ($1, $2, 8000, 6000)`, trackID, ingest.FogZoom); err != nil {
				t.Fatal(err)
			}
			if _, err := pool.Exec(ctx, `INSERT INTO fog_tiles (user_id, zoom, tile_x, tile_y, dirty) VALUES ($1, $2, 8000, 6000, false)`, userID, ingest.FogZoom); err != nil {
				t.Fatal(err)
			}
			stale := time.Now().Add(-2 * claimLease)
			id := insertJobOfKind(t, pool, userID, "edit_route", fmt.Sprintf(`{"user_id":%q,"track_id":%q,"edit":null}`, userID, trackID), "2000-01-01T00:00:00Z", c.attempts, &stale)
			if _, err := claimAndRunOne(ctx, pool, store, slog.New(slog.DiscardHandler)); err != nil {
				t.Fatal(err)
			}
			if r := readJob(t, pool, id); r.state != "failed" {
				t.Fatalf("job %+v, want failed", r)
			}
			var pending bool
			var failures int
			if err := pool.QueryRow(ctx, `
				SELECT edit_pending, (SELECT count(*) FROM notifications WHERE user_id = $2 AND kind = 'route_edit' AND listed AND failures = 1)
				FROM tracks WHERE id = $1`, trackID, userID).Scan(&pending, &failures); err != nil {
				t.Fatal(err)
			}
			if pending || failures != 1 {
				t.Errorf("pending %v, %d failures in the bell; want false, 1", pending, failures)
			}
			// Rendered here, with no render lane running, and the queued stand-in dropped.
			var dirty bool
			var gen, renders int
			if err := pool.QueryRow(ctx, `
				SELECT dirty, dirty_gen, (SELECT count(*) FROM jobs WHERE user_id = $1 AND kind = 'render_fog')
				FROM fog_tiles WHERE user_id = $1 AND zoom = $2`, userID, ingest.FogZoom).Scan(&dirty, &gen, &renders); err != nil {
				t.Fatal(err)
			}
			if dirty || gen == 0 || renders != 0 {
				t.Errorf("tile dirty %v (generation %d), %d renders queued; want drawn again, none left", dirty, gen, renders)
			}
		})
	}
}

// The bell says the previous route was kept only when a job's first run failed before writing
// anything: an earlier run, cut off, may have written the new one.
func TestFailedEditSaysTheRouteWasKeptOnlyWhenKnown(t *testing.T) {
	for attempts, want := range map[int]bool{0: true, 1: false} {
		pool, userID := testPool(t)
		ctx := context.Background()
		was := jobRunner
		jobRunner = func(context.Context, *pgxpool.Pool, *storage.Store, *slog.Logger, job) error {
			return errors.New("boom")
		}
		t.Cleanup(func() { jobRunner = was })
		var trackID string
		if err := pool.QueryRow(ctx, `
			INSERT INTO tracks (user_id, source, external_id, track_type, started_at, timezone, edit_pending)
			VALUES ($1, 'upload', 'kept-edit', 'run', NOW(), 'UTC', true) RETURNING id::text`, userID).Scan(&trackID); err != nil {
			t.Fatal(err)
		}
		insertJobOfKind(t, pool, userID, "edit_route", fmt.Sprintf(`{"user_id":%q,"track_id":%q,"edit":null}`, userID, trackID), "2000-01-01T00:00:00Z", attempts, nil)
		if _, err := claimAndRunOne(ctx, pool, nil, slog.New(slog.DiscardHandler)); err != nil {
			t.Fatal(err)
		}
		var kept bool
		if err := pool.QueryRow(ctx, `SELECT (outcomes->0->>'kept')::boolean FROM notifications WHERE user_id = $1`, userID).Scan(&kept); err != nil {
			t.Fatal(err)
		}
		if kept != want {
			t.Errorf("after %d earlier runs: kept %v, want %v", attempts, kept, want)
		}
	}
}

// An edit whose track can't be given back is still marked failed, or it would be claimed forever.
func TestUnsettleableEditIsStillFailed(t *testing.T) {
	pool, userID := testPool(t)
	stale := time.Now().Add(-2 * claimLease)
	id := insertJobOfKind(t, pool, userID, "edit_route", fmt.Sprintf(`{"user_id":%q,"track_id":"not a uuid"}`, userID), "2000-01-01T00:00:00Z", maxCrashes, &stale)
	if _, err := claimAndRunOne(context.Background(), pool, nil, slog.New(slog.DiscardHandler)); err != nil {
		t.Fatal(err)
	}
	if r := readJob(t, pool, id); r.state != "failed" {
		t.Errorf("job %+v, want failed", r)
	}
}
