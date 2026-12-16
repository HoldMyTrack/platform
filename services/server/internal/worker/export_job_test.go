package worker

// Covers docs/SPEC.md FR-1.13 (download your data).

import (
	"context"
	"errors"
	"log/slog"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/HoldMyTrack/platform/services/server/internal/export"
	"github.com/HoldMyTrack/platform/services/server/internal/storage"
	"github.com/HoldMyTrack/platform/services/server/internal/storage/storagetest"
)

type sentMail struct {
	mu                sync.Mutex
	to, subject, body string
}

func (m *sentMail) Send(_ context.Context, to, subject, body string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.to, m.subject, m.body = to, subject, body
	return nil
}

func TestExportJobBuildsMarksReadyAndEmails(t *testing.T) {
	pool, userID := testPool(t)
	ctx := context.Background()
	s3 := storagetest.New()
	srv := httptest.NewServer(s3)
	t.Cleanup(srv.Close)
	store, err := storage.New(srv.URL, "test", "test", "test")
	if err != nil {
		t.Fatal(err)
	}
	mail := &sentMail{}
	notifier = &Notifier{Mailer: mail, BaseURL: "https://app.example/"}
	t.Cleanup(func() { notifier = nil })

	var exportID string
	if err := pool.QueryRow(ctx, `INSERT INTO exports (user_id, lang) VALUES ($1, 'en') RETURNING id`, userID).Scan(&exportID); err != nil {
		t.Fatal(err)
	}
	job := insertJobOfKind(t, pool, userID, "export", `{"export_id":"`+exportID+`"}`, "2000-01-01", 0, nil)
	log := slog.New(slog.DiscardHandler)

	// The main lane leaves it alone; the export lane takes it.
	if processed, err := claimAndRun(ctx, pool, store, log, laneMain); err != nil || readJob(t, pool, job).state != "pending" {
		t.Fatalf("main lane: processed %v, err %v, state %q", processed, err, readJob(t, pool, job).state)
	}
	if processed, err := claimAndRun(ctx, pool, store, log, laneLong); err != nil || !processed {
		t.Fatalf("export lane: processed %v, err %v", processed, err)
	}
	if got := readJob(t, pool, job); got.state != "done" {
		t.Fatalf("job %+v", got)
	}
	var parts int
	pool.QueryRow(ctx, `SELECT cardinality(part_sizes) FROM exports WHERE id = $1 AND ready_at IS NOT NULL AND expires_at > NOW()`, exportID).Scan(&parts)
	if parts != 1 || !s3.Has(export.PartKey(userID, exportID, 1)) {
		t.Fatalf("export not ready: %d parts", parts)
	}
	if !strings.HasPrefix(mail.to, "worker-test-") || !strings.Contains(mail.body, "https://app.example/settings#download-data") || !strings.Contains(mail.body, "1 zip archive") {
		t.Errorf("email to %q: %s", mail.to, mail.body)
	}

	bell := func() (n, failures int) {
		if err := pool.QueryRow(ctx, `SELECT count(*), COALESCE(sum(failures), 0) FROM notifications WHERE user_id = $1 AND kind = 'data_download' AND announced_at IS NOT NULL`, userID).Scan(&n, &failures); err != nil {
			t.Fatal(err)
		}
		return n, failures
	}
	if n, failures := bell(); n != 1 || failures != 0 {
		t.Errorf("%d in the bell, %d failures; want it ready", n, failures)
	}
	// One whose worker died after it was ready hasn't failed.
	stale := time.Now().Add(-2 * claimLease)
	died := insertJobOfKind(t, pool, userID, "export", `{"export_id":"`+exportID+`"}`, "2000-01-01", maxCrashes, &stale)
	if _, err := claimAndRun(ctx, pool, store, log, laneLong); err != nil || readJob(t, pool, died).state != "failed" {
		t.Fatalf("abandoned: %v, %+v", err, readJob(t, pool, died))
	}
	if n, failures := bell(); n != 1 || failures != 0 {
		t.Errorf("after its job died: %d in the bell, %d failures", n, failures)
	}

	// Once expired, the sweep removes its part and its row.
	if _, err := pool.Exec(ctx, `UPDATE exports SET expires_at = NOW() - interval '1 minute' WHERE id = $1`, exportID); err != nil {
		t.Fatal(err)
	}
	if err := sweepExports(ctx, pool, store, log); err != nil {
		t.Fatal(err)
	}
	var rows int
	pool.QueryRow(ctx, `SELECT count(*) FROM exports WHERE id = $1`, exportID).Scan(&rows)
	if rows != 0 || s3.Has(export.PartKey(userID, exportID, 1)) {
		t.Errorf("after the sweep: %d rows, part stored %v", rows, s3.Has(export.PartKey(userID, exportID, 1)))
	}
}

// A build that fails says so once it won't be tried again, not at each retry.
func TestFailedExportNotifies(t *testing.T) {
	pool, userID := testPool(t)
	ctx := context.Background()
	was := jobRunner
	jobRunner = func(context.Context, *pgxpool.Pool, *storage.Store, *slog.Logger, job) error {
		return errors.New("boom")
	}
	t.Cleanup(func() { jobRunner = was })
	var exportID string
	if err := pool.QueryRow(ctx, `INSERT INTO exports (user_id, lang) VALUES ($1, 'en') RETURNING id`, userID).Scan(&exportID); err != nil {
		t.Fatal(err)
	}
	id := insertJobOfKind(t, pool, userID, "export", `{"export_id":"`+exportID+`"}`, "2000-01-01", 0, nil)
	for run := 0; run <= len(retryDelays); run++ {
		var told int
		if err := pool.QueryRow(ctx, `SELECT count(*) FROM notifications WHERE user_id = $1`, userID).Scan(&told); err != nil || told != 0 {
			t.Fatalf("told before run %d (%v)", run, err)
		}
		if _, err := pool.Exec(ctx, `UPDATE jobs SET run_after = '2000-01-01' WHERE id = $1`, id); err != nil {
			t.Fatal(err)
		}
		if _, err := claimAndRun(ctx, pool, nil, slog.New(slog.DiscardHandler), laneLong); err != nil {
			t.Fatal(err)
		}
	}
	var failures int
	if err := pool.QueryRow(ctx, `SELECT failures FROM notifications WHERE user_id = $1 AND kind = 'data_download'`, userID).Scan(&failures); err != nil || failures != 1 || readJob(t, pool, id).state != "failed" {
		t.Errorf("after the last run: %d failures (%v), job %+v", failures, err, readJob(t, pool, id))
	}
}

// A build that outlived its job's claim is dropped when a newer request has replaced it.
func TestReplacedExportIsNotOpened(t *testing.T) {
	pool, userID := testPool(t)
	ctx := context.Background()
	s3 := storagetest.New()
	srv := httptest.NewServer(s3)
	t.Cleanup(srv.Close)
	store, err := storage.New(srv.URL, "test", "test", "test")
	if err != nil {
		t.Fatal(err)
	}
	mail := &sentMail{}
	notifier = &Notifier{Mailer: mail, BaseURL: "https://app.example/"}
	t.Cleanup(func() { notifier = nil })
	request := func(ago string) (id string) {
		t.Helper()
		if err := pool.QueryRow(ctx, `INSERT INTO exports (user_id, lang, requested_at) VALUES ($1, 'en', NOW() - $2::interval) RETURNING id`, userID, ago).Scan(&id); err != nil {
			t.Fatal(err)
		}
		return id
	}
	old, newer := request("1 hour"), request("1 minute")
	log := slog.New(slog.DiscardHandler)
	run := func(id string) {
		t.Helper()
		if err := runExport(ctx, pool, store, log, job{kind: "export", payload: []byte(`{"export_id":"` + id + `"}`)}); err != nil {
			t.Fatal(err)
		}
	}
	state := func() (open, told int, counted bool) {
		t.Helper()
		if err := pool.QueryRow(ctx, `
			SELECT (SELECT count(*) FROM exports WHERE user_id = u.id AND ready_at IS NOT NULL AND expires_at > NOW()),
			       (SELECT count(*) FROM notifications WHERE user_id = u.id), last_export_ready_at IS NOT NULL
			FROM users u WHERE id = $1`, userID).Scan(&open, &told, &counted); err != nil {
			t.Fatal(err)
		}
		return open, told, counted
	}

	run(old)
	if open, told, counted := state(); open != 0 || told != 0 || counted || mail.to != "" {
		t.Errorf("the replaced one: %d open, %d told, counted %v, email to %q", open, told, counted, mail.to)
	}
	if err := sweepExports(ctx, pool, store, log); err != nil {
		t.Fatal(err)
	}
	if s3.Has(export.PartKey(userID, old, 1)) {
		t.Error("the replaced one's archive is still stored after the sweep")
	}
	run(newer)
	if open, told, counted := state(); open != 1 || told != 1 || !counted || mail.to == "" {
		t.Errorf("the newer one: %d open, %d told, counted %v, email to %q", open, told, counted, mail.to)
	}
}
