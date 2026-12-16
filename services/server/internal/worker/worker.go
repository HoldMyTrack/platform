package worker

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"runtime/debug"
	"slices"
	"sync"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/HoldMyTrack/platform/services/server/internal/budget"
	"github.com/HoldMyTrack/platform/services/server/internal/fog"
	"github.com/HoldMyTrack/platform/services/server/internal/imagery"
	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
	"github.com/HoldMyTrack/platform/services/server/internal/metrics"
	"github.com/HoldMyTrack/platform/services/server/internal/stats"
	"github.com/HoldMyTrack/platform/services/server/internal/storage"
	"github.com/HoldMyTrack/platform/services/server/internal/tripcopy"
)

const pollInterval = 500 * time.Millisecond

// claimLease is how long a claimed job stays out of other claims. A job keeps state =
// 'pending' while it runs (the handlers that show progress count on that), so locked_at is
// what marks it taken: a fresh one excludes the row, a stale one means the worker that took
// it died mid-run (killed, out of memory) and the job is up for grabs again. Far longer than
// any job should run, so a slow one isn't handed to a second worker while the first is busy.
const claimLease = 30 * time.Minute

// maxCrashes bounds how many runs of a job may end with the worker dying: claims counted in
// jobs.attempts that no retry (jobs.retries) or release (jobs.releases) accounts for. A job that kills its
// worker every time it runs (a file that panics a parser below the recover, or exhausts
// memory) is failed on its next claim instead of being handed out first again on every
// restart, stalling the queue for every account behind it.
var maxCrashes = 3

// accountPurgeInterval is how long a deleted account's data can outlast the request that
// deleted it (account_purge.go), plus however long a job of its takes to finish.
const accountPurgeInterval = time.Minute

type job struct {
	id      int64
	kind    string
	userID  string // "" for a job no account owns
	payload []byte
	// token is the claim's attempts, which every write the claim makes names: once another loop
	// claims the job, they match nothing.
	token int
}

// exportSweepInterval is how often expired exports are removed (export_job.go).
const exportSweepInterval = time.Hour

// statsInterval is how often the worker checks whether yesterday's statistics snapshot is
// still owed (internal/stats). Hourly, so a worker that was down at midnight takes it soon
// after it's back, and a run that failed is retried within the hour.
const statsInterval = time.Hour

// Run polls until ctx is cancelled. Each job is claimed in its own short transaction (FOR
// UPDATE SKIP LOCKED, then locked_at stamped), run outside it, and marked done/failed after.
// The fresh locked_at, not the row lock, is what keeps a second worker process off a job
// that is still running (claimLease).
//
// Jobs run in three lanes, each fair across accounts on its own (claimQuery). Long jobs have a
// loop of their own: building an export takes minutes, and nobody's single upload or phone
// sync should wait behind it. Renders (render_fog) run as `renderConcurrency` loops: a big
// import's renders take minutes each, and a new upload shouldn't wait behind them either. The
// main lane runs everything else as `concurrency` loops side by side. n tells an export's
// owner when it's ready (export_job.go). The periodic sweeps (runSweeps) have a goroutine of
// their own, so a busy queue never holds them back. A deleted account's jobs are never
// claimed: its purge drops them within accountPurgeInterval.
//
// The daily R2 budget (internal/budget) holds back lanes as the day's spend nears it
// (lanePaused): their jobs stay pending and run once the day turns.
func Run(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, log *slog.Logger, n *Notifier, gate *budget.Gate, watch *imagery.Watch, concurrency, renderConcurrency int) error {
	notifier = n
	var lanes sync.WaitGroup
	defer lanes.Wait() // a long job cut off by shutdown is released before Run returns
	lanes.Add(1)
	go func() {
		defer lanes.Done()
		t := time.NewTicker(longPollInterval)
		defer t.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-t.C:
				if lanePaused(laneLong, gate.Stage(ctx)) {
					continue
				}
				if _, err := claimAndRun(ctx, pool, store, log, laneLong); err != nil {
					log.Error("export job processing error", "err", err)
				}
			}
		}
	}()

	lanes.Add(1)
	go func() {
		defer lanes.Done()
		runSweeps(ctx, pool, store, watch, log)
	}()

	for range concurrency {
		lanes.Add(1)
		go func() {
			defer lanes.Done()
			runLane(ctx, pool, store, log, gate, laneMain)
		}()
	}
	for range renderConcurrency {
		lanes.Add(1)
		go func() {
			defer lanes.Done()
			runLane(ctx, pool, store, log, gate, laneRender)
		}()
	}
	<-ctx.Done()
	return nil
}

// runLane is one of Run's main-lane or render-lane loops: claim and run the lane's jobs until
// the queue has nothing this loop may take (claimQuery: one job per account at a time), then
// wait for the next tick.
func runLane(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, log *slog.Logger, gate *budget.Gate, l lane) {
	ticker := time.NewTicker(pollInterval)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			for !lanePaused(l, gate.Stage(ctx)) {
				processed, err := claimAndRun(ctx, pool, store, log, l)
				if err != nil {
					log.Error("job processing error", "err", err)
					break
				}
				if !processed {
					break // nothing claimable; wait for the next tick
				}
			}
		}
	}
}

// runSweeps runs the periodic sweeps until ctx is cancelled. It has a goroutine of its own
// rather than a case in Run's job loop: that loop drains the whole queue before it selects
// again, so a queue that never empties (a big import) would hold back a deleted account's
// purge and the daily sweeps for as long as it lasts.
func runSweeps(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, watch *imagery.Watch, log *slog.Logger) {
	accountTicker := time.NewTicker(accountPurgeInterval)
	defer accountTicker.Stop()
	exportSweepTicker := time.NewTicker(exportSweepInterval)
	defer exportSweepTicker.Stop()
	statsTicker := time.NewTicker(statsInterval)
	defer statsTicker.Stop()
	jobHistoryTicker := time.NewTicker(jobHistoryInterval)
	defer jobHistoryTicker.Stop()
	authTicker := time.NewTicker(authSweepInterval)
	defer authTicker.Stop()
	imageryTicker := time.NewTicker(imagery.CheckInterval)
	defer imageryTicker.Stop()

	// A ticker's first tick is a whole interval away, so the daily sweeps also run once at
	// start: a worker restarted more often than daily (every deploy) would otherwise never
	// reach them.
	if err := sweepExports(ctx, pool, store, log); err != nil {
		log.Error("export sweep error", "err", err)
	}
	takeStats(ctx, pool, log)
	if err := sweepJobHistory(ctx, pool, log); err != nil {
		log.Error("job history sweep error", "err", err)
	}
	if err := sweepNotifications(ctx, pool); err != nil {
		log.Error("notification sweep error", "err", err)
	}
	sweepAuth(ctx, pool, log)
	watch.Check(ctx, time.Now())

	for {
		select {
		case <-ctx.Done():
			return
		case <-accountTicker.C:
			if err := purgeDeletedAccounts(ctx, pool, store, log); err != nil {
				log.Error("account purge error", "err", err)
			}
		case <-exportSweepTicker.C:
			if err := sweepExports(ctx, pool, store, log); err != nil {
				log.Error("export sweep error", "err", err)
			}
		case <-statsTicker.C:
			takeStats(ctx, pool, log)
		case <-jobHistoryTicker.C:
			if err := sweepJobHistory(ctx, pool, log); err != nil {
				log.Error("job history sweep error", "err", err)
			}
			if err := sweepNotifications(ctx, pool); err != nil {
				log.Error("notification sweep error", "err", err)
			}
		case <-authTicker.C:
			sweepAuth(ctx, pool, log)
		case <-imageryTicker.C:
			watch.Check(ctx, time.Now())
		}
	}
}

// sweepAuth runs the daily account sweeps: expired sign-in rows, and accounts never verified.
func sweepAuth(ctx context.Context, pool *pgxpool.Pool, log *slog.Logger) {
	if err := sweepExpiredAuth(ctx, pool, log); err != nil {
		log.Error("auth sweep error", "err", err)
	}
	if err := closeUnverifiedAccounts(ctx, pool, log); err != nil {
		log.Error("unverified account sweep error", "err", err)
	}
}

// takeStats takes yesterday's statistics snapshot if it's still owed.
func takeStats(ctx context.Context, pool *pgxpool.Pool, log *slog.Logger) {
	day, n, err := stats.TakeDue(ctx, pool, time.Now())
	if err != nil {
		log.Error("stats snapshot error", "err", err)
		return
	}
	if n > 0 {
		log.Info("stats snapshot taken", "day", day.Format(time.DateOnly), "values", n)
	}
}

// lanePaused reports whether the budget's stage holds l's jobs back: renders at the first stage,
// since a Fog render can wait a day and is the most requests a job makes; exports
// with everything else that adds, since building one reads every original and writes the
// archive. The main lane runs on: an ingest or an edit already accepted is finished.
func lanePaused(l lane, s budget.Stage) bool {
	switch {
	case slices.Equal(l.kinds, renderKinds) && !l.rest:
		return s >= budget.RendersPaused
	case slices.Equal(l.kinds, longKinds) && !l.rest:
		return s >= budget.AddingPaused
	}
	return false
}

// lane is one of the queues Run claims from: the job kinds it takes, or, for the main lane,
// every kind the other lanes don't.
type lane struct {
	kinds []string
	rest  bool
}

// longKinds and renderKinds are the long and render lanes' kinds; the main lane takes the rest.
var (
	longKinds   = []string{"export"}
	renderKinds = []string{"render_fog"}
	laneLong    = lane{kinds: longKinds}
	laneRender  = lane{kinds: renderKinds}
	laneMain    = lane{kinds: append(append([]string{}, longKinds...), renderKinds...), rest: true}
)

// heartbeat refreshes a long job's claim: a big account's export or a big archive can take
// longer than claimLease, and a job that looked abandoned would be claimed and run a second
// time.
const heartbeat = 5 * time.Minute

// keepClaimed refreshes j's locked_at every heartbeat until the returned stop is called, while
// j's claim holds it.
func keepClaimed(ctx context.Context, pool *pgxpool.Pool, log *slog.Logger, j job) (stop func()) {
	hctx, cancel := context.WithCancel(ctx)
	go func() {
		t := time.NewTicker(heartbeat)
		defer t.Stop()
		for {
			select {
			case <-hctx.Done():
				return
			case <-t.C:
				if _, err := pool.Exec(hctx, `UPDATE jobs SET locked_at = NOW() WHERE id = $1 AND attempts = $2`, j.id, j.token); err != nil && hctx.Err() == nil {
					log.Error("job heartbeat failed", "job_id", j.id, "err", err)
				}
			}
		}
	}()
	return cancel
}

// claimQuery picks the lane's next job, fairly across accounts. $2 is the lane's kinds and $3
// whether the lane takes those kinds ($3 false) or every other kind (the main lane, $3 true).
//
//   - One job per account per lane at a time. An account with a job of this lane already
//     claimed (busy) waits, which keeps its own jobs of the lane in order (an ingest, then an
//     edit) and stops one account's import from taking every worker. Its job on another lane
//     can run beside it: a render beside an ingest or an edit, which dirty_gen and
//     edit_pending make safe (IMPLEMENTATION.md §4.1).
//   - Of each other account, only its next job (runnable, by run_after then id) is a
//     candidate, and the candidates go in order of when their account was last served (its
//     latest claim on this lane, idx_jobs_user_locked), never-served first. A new user's single
//     upload therefore goes ahead of the thousandth file of someone else's import, instead of
//     after it.
//   - A deleted account's jobs are never claimed: its purge drops them (account_purge.go).
//
// The outer query repeats the claimability checks on jobs itself, not only in the CTE: under
// READ COMMITTED, FOR UPDATE re-checks just those conditions against a row another worker
// claimed and committed after this statement's snapshot, so they are what keeps two workers
// off the same job. SKIP LOCKED then moves on to the next candidate, another account's.
const claimQuery = `
	WITH busy AS (
		SELECT DISTINCT user_id FROM jobs
		WHERE state = 'pending' AND user_id IS NOT NULL
		  AND locked_at >= NOW() - make_interval(secs => $1)
		  AND (kind = ANY($2)) = NOT $3
	),
	heads AS (
		SELECT DISTINCT ON (j.user_id) j.id, j.user_id, j.run_after
		FROM jobs j
		WHERE j.state = 'pending' AND j.run_after <= NOW()
		  AND (j.locked_at IS NULL OR j.locked_at < NOW() - make_interval(secs => $1))
		  AND (j.kind = ANY($2)) = NOT $3
		  AND (j.user_id IS NULL OR j.user_id NOT IN (SELECT user_id FROM busy))
		  AND NOT EXISTS (SELECT 1 FROM users u WHERE u.id = j.user_id AND u.deleted_at IS NOT NULL)
		ORDER BY j.user_id, j.run_after, j.id
	),
	ranked AS (
		SELECT h.id, h.run_after,
			(SELECT max(s.locked_at) FROM jobs s
			 WHERE s.user_id = h.user_id AND (s.kind = ANY($2)) = NOT $3) AS served
		FROM heads h
	)
	SELECT j.id, j.kind, COALESCE(j.user_id::text, ''), j.payload, j.attempts - j.retries - j.releases, j.retries
	FROM jobs j JOIN ranked r ON r.id = j.id
	WHERE j.state = 'pending'
	  AND (j.locked_at IS NULL OR j.locked_at < NOW() - make_interval(secs => $1))
	ORDER BY r.served NULLS FIRST, r.run_after, r.id
	FOR UPDATE OF j SKIP LOCKED
	LIMIT 1`

func claimAndRun(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, log *slog.Logger, l lane) (bool, error) {
	tx, err := pool.Begin(ctx)
	if err != nil {
		return false, fmt.Errorf("worker: begin: %w", err)
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op if already committed

	var j job
	var crashes, retries int
	err = tx.QueryRow(ctx, claimQuery, claimLease.Seconds(), l.kinds, l.rest).Scan(&j.id, &j.kind, &j.userID, &j.payload, &crashes, &retries)
	if errors.Is(err, pgx.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, fmt.Errorf("worker: claim: %w", err)
	}

	if crashes >= maxCrashes {
		// That many earlier claims ended without the job being marked done, failed or retried:
		// the worker running it died each time.
		log.Error("job abandoned", "job_id", j.id, "kind", j.kind, "crashes", crashes)
		if _, err := tx.Exec(ctx, `
			UPDATE jobs SET state = 'failed', last_error = $2, error_code = $3, finished_at = NOW()
			WHERE id = $1
		`, j.id, fmt.Sprintf("worker stopped while running this job %d times", crashes), failureCode(j.kind, nil)); err != nil {
			return false, fmt.Errorf("worker: mark abandoned: %w", err)
		}
		if err := settleFailedEdit(ctx, tx, log, j, nil); err != nil {
			return false, fmt.Errorf("worker: settle abandoned: %w", err)
		}
		if err := tx.Commit(ctx); err != nil {
			return false, fmt.Errorf("worker: commit abandoned: %w", err)
		}
		finished(j.kind, "failed", failureCode(j.kind, nil))
		discardFailedRaw(ctx, pool, store, log, j)
		renderFailedEdit(ctx, pool, store, log, j)
		return true, nil
	}

	if err := tx.QueryRow(ctx, `UPDATE jobs SET locked_at = NOW(), attempts = attempts + 1 WHERE id = $1 RETURNING attempts`, j.id).Scan(&j.token); err != nil {
		return false, fmt.Errorf("worker: mark locked: %w", err)
	}
	if err := tx.Commit(ctx); err != nil {
		return false, fmt.Errorf("worker: commit claim: %w", err)
	}

	start := time.Now()
	runErr := runJobSafely(ctx, pool, store, log, j)
	metrics.JobDuration.WithLabelValues(j.kind).Observe(time.Since(start).Seconds())

	// The rest records the outcome (recordOutcome), past a shutdown too: a job that finished as
	// SIGTERM arrived is still done, and one cut off by it is still owed a release.
	wctx := context.WithoutCancel(ctx)
	record := func(what, sql string, args ...any) (bool, error) {
		return recordOutcome(ctx, pool.Exec, log, j.id, what, sql, append([]any{j.id, j.token}, args...)...)
	}

	// The worker is shutting down (a deploy, SIGTERM): the job didn't fail, it was cut off.
	// Hand it back for the next start rather than failing it or leaving it locked for a whole
	// lease.
	if runErr != nil && ctx.Err() != nil {
		if _, err := record("release on shutdown", `
			UPDATE jobs SET locked_at = NULL, releases = releases + 1
			WHERE id = $1 AND attempts = $2 AND state = 'pending'
		`); err != nil {
			return true, err
		}
		return true, nil
	}

	// Something passing (a database or storage error): run it again later, still pending, its
	// bytes and state kept (retryable).
	if delay, ok := retryDelay(j.kind, retries); runErr != nil && ok && retryable(j.kind, runErr) {
		log.Warn("job failed, will retry", "job_id", j.id, "kind", j.kind, "retry", retries+1, "in", delay, "err", runErr)
		if _, err := record("schedule retry", `
			UPDATE jobs SET locked_at = NULL, last_error = $3, run_after = NOW() + make_interval(secs => $4),
				retries = retries + 1
			WHERE id = $1 AND attempts = $2 AND state = 'pending'
		`, runErr.Error(), delay.Seconds()); err != nil {
			return true, err
		}
		return true, nil
	}

	if runErr != nil {
		log.Error("job failed", "job_id", j.id, "kind", j.kind, "err", runErr)
		code := failureCode(j.kind, runErr)
		owned, err := recordOutcome(ctx, failJob(pool, log, j, runErr), log, j.id, "mark failed", `
			UPDATE jobs SET state = 'failed', last_error = $3, error_code = $4, finished_at = NOW()
			WHERE id = $1 AND attempts = $2
		`, j.id, j.token, runErr.Error(), code)
		if err != nil {
			return true, err
		}
		if owned {
			finished(j.kind, "failed", code)
			discardFailedRaw(wctx, pool, store, log, j)
			renderFailedEdit(ctx, pool, store, log, j)
		}
		return true, nil // the queue made progress even though this job failed
	}

	owned, err := record("mark done", `UPDATE jobs SET state = 'done', finished_at = NOW() WHERE id = $1 AND attempts = $2`)
	if err != nil {
		return true, err
	}
	if owned {
		log.Info("job done", "job_id", j.id, "kind", j.kind)
		finished(j.kind, "done", nil)
	}
	return true, nil
}

// outcomeBackoff is recordOutcome's wait between tries: the first, doubling up to the second.
var outcomeBackoff = [2]time.Duration{time.Second, 30 * time.Second}

// outcomeGrace is how long recordOutcome keeps trying once the worker is stopping: long enough
// to ride out a blip, short of the container's stop timeout.
var outcomeGrace = 5 * time.Second

// execFunc is pgxpool.Pool's Exec, which recordOutcome takes so a test can fail it.
type execFunc func(ctx context.Context, sql string, args ...any) (pgconn.CommandTag, error)

// recordOutcome runs one of a run's outcome writes until it reaches the database. A run whose
// outcome is lost reads as a worker that died with it (maxCrashes), and during an outage the
// write fails for the same reason the job did, so a write failing on something passing is tried
// again: until it gets through, or for outcomeGrace once ctx ends. Any other failure is
// returned. The write names the claim's token: owned is false when it matched nothing, the
// claim being no longer held (another loop claimed the job, or its account was purged).
func recordOutcome(ctx context.Context, exec execFunc, log *slog.Logger, jobID int64, what, sql string, args ...any) (owned bool, err error) {
	wctx := context.WithoutCancel(ctx)
	stopping := ctx.Done() // nil once the grace has started
	wait := outcomeBackoff[0]
	for {
		if stopping != nil && ctx.Err() != nil {
			var cancel context.CancelFunc
			wctx, cancel = context.WithTimeout(context.WithoutCancel(ctx), outcomeGrace)
			defer cancel()
			stopping = nil
		}
		tag, err := exec(wctx, sql, args...)
		if err == nil {
			if tag.RowsAffected() == 0 {
				log.Warn("job outcome not recorded: claim no longer held", "job_id", jobID, "what", what)
			}
			return tag.RowsAffected() > 0, nil
		}
		if !passing(err) || wctx.Err() != nil {
			return false, fmt.Errorf("worker: %s: %w", what, err)
		}
		log.Warn("job outcome not recorded, trying again", "job_id", jobID, "what", what, "in", wait, "err", err)
		select {
		case <-time.After(wait):
		case <-stopping: // the grace starts with the next try
		case <-wctx.Done(): // the grace ran out: the next try fails at once
		}
		wait = min(2*wait, outcomeBackoff[1])
	}
}

// discardFailedRaw drops a failed or abandoned ingest's original (ingest.DiscardRaw); a job of
// another kind has none. A job cut off by a shutdown never gets here: it is handed back with
// its bytes.
func discardFailedRaw(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, log *slog.Logger, j job) {
	if j.kind != "ingest" || j.userID == "" {
		return
	}
	// Cleanup after a failure the job already reported: whatever goes wrong here is logged, and
	// never takes the worker down.
	defer func() {
		if r := recover(); r != nil {
			log.Error("failed ingest's original not discarded", "job_id", j.id, "panic", r)
		}
	}()
	var ij ingest.Job
	if err := json.Unmarshal(j.payload, &ij); err != nil {
		return
	}
	if err := ingest.DiscardRaw(ctx, pool, store, j.id, j.userID, ij.RawPayloadKey); err != nil {
		log.Error("failed ingest's original not discarded", "job_id", j.id, "err", err)
	}
}

// failJob is recordOutcome's exec for marking j failed, with settleFailedEdit in the same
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
		if tag.RowsAffected() > 0 { // else the claim is another loop's, and so is its track
			if err := settleFailedEdit(ctx, tx, log, j, cause); err != nil {
				return tag, err
			}
		}
		return tag, tx.Commit(ctx)
	}
}

// settleFailedEdit gives a failed or abandoned edit_route's track back (ingest.FailRouteEdit), in
// tx, which marks the job failed. It returns only an error worth trying again (passing). Any
// other is logged and undone alone, so a job that can't be settled is still marked failed rather
// than claimed forever.
func settleFailedEdit(ctx context.Context, tx pgx.Tx, log *slog.Logger, j job, cause error) error {
	if j.kind != "edit_route" {
		return nil
	}
	if errors.As(cause, new(panicError)) {
		cause = nil // how far it got isn't known
	}
	err := func() error {
		var ej ingest.EditJob
		if err := json.Unmarshal(j.payload, &ej); err != nil {
			return err
		}
		sp, err := tx.Begin(ctx)
		if err != nil {
			return err
		}
		defer sp.Rollback(ctx) //nolint:errcheck // no-op once committed
		if err := ingest.FailRouteEdit(ctx, sp, j.id, ej, cause); err != nil {
			return err
		}
		return sp.Commit(ctx)
	}()
	if err != nil && !passing(err) {
		log.Error("failed edit's track not given back", "job_id", j.id, "err", err)
		return nil
	}
	return err
}

// renderFailedEdit brings a failed edit's track back in Fog, here in the main lane, which the
// daily budget never pauses. Cut off or failed, it leaves the render settleFailedEdit queued.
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

// finished counts a job in metrics.JobsFinished. A failure with no jobs.error_code (any kind
// but ingest) counts as "internal": only its codes can name the user's file.
func finished(kind, outcome string, code *string) {
	c := ""
	if outcome == "failed" {
		c = ingest.FailInternal
		if code != nil {
			c = *code
		}
	}
	metrics.JobsFinished.WithLabelValues(kind, outcome, c).Inc()
}

// failureCode is the error_code a failed job is stored with. Only an ingest's failure reaches a
// person (the upload history), so only it gets a code to be translated from; the other kinds'
// failures are for the logs. A nil err is a failure that isn't the file's own (the
// abandoned-job path), so FailInternal.
func failureCode(kind string, err error) *string {
	var c string
	switch {
	case kind != "ingest":
		return nil
	case err != nil:
		c = ingest.FailureCode(err)
	default:
		c = ingest.FailInternal
	}
	return &c
}

// runJobSafely is runJob with a panic turned into the job's error. One malformed file must
// fail its own job, not take the worker process down with it — a crash would leave the job
// claimed and hand it straight back out on restart.
func runJobSafely(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, log *slog.Logger, j job) (err error) {
	defer func() {
		if r := recover(); r != nil {
			log.Error("job panicked", "job_id", j.id, "kind", j.kind, "panic", r, "stack", string(debug.Stack()))
			err = panicError{r}
		}
	}()
	return jobRunner(ctx, pool, store, log, j)
}

// runIngest moves an ingest job's bytes to its raw key and processes them. An already-processed
// duplicate is a success (idempotency).
func runIngest(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, jobID int64, ij ingest.Job) error {
	if err := ingest.PromoteRaw(ctx, pool, store, jobID, ij.RawPayloadKey); err != nil {
		return err
	}
	_, err := ingest.Process(ctx, pool, store, ij)
	return err
}

// jobRunner is runJob; a test swaps in a job that blocks until shutdown.
var jobRunner = runJob

func runJob(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, log *slog.Logger, j job) error {
	switch j.kind {
	case "ingest":
		var ij ingest.Job
		if err := json.Unmarshal(j.payload, &ij); err != nil {
			return fmt.Errorf("unmarshal ingest job: %w", err)
		}
		return runIngest(ctx, pool, store, j.id, ij)
	case "render_fog":
		var rj ingest.RenderFogJob
		if err := json.Unmarshal(j.payload, &rj); err != nil {
			return fmt.Errorf("unmarshal render_fog job: %w", err)
		}
		// A big account's first render can outlast claimLease.
		defer keepClaimed(ctx, pool, log, j)()
		return fog.RenderUser(ctx, pool, store, rj.UserID)
	case "edit_route":
		var ej ingest.EditJob
		if err := json.Unmarshal(j.payload, &ej); err != nil {
			return fmt.Errorf("unmarshal edit_route job: %w", err)
		}
		return ingest.ProcessRouteEdit(ctx, pool, store, j.id, ej)
	case "reprivacy":
		var rj ingest.ReprivacyJob
		if err := json.Unmarshal(j.payload, &rj); err != nil {
			return fmt.Errorf("unmarshal reprivacy job: %w", err)
		}
		return ingest.ProcessReprivacy(ctx, pool, store, j.id, rj)
	case "trip_copy":
		var sj tripcopy.Job
		if err := json.Unmarshal(j.payload, &sj); err != nil {
			return fmt.Errorf("unmarshal trip_copy job: %w", err)
		}
		return tripcopy.Process(ctx, pool, store, sj)
	case "export":
		return runExport(ctx, pool, store, log, j)
	case "count_points":
		var cj ingest.CountPointsJob
		if err := json.Unmarshal(j.payload, &cj); err != nil {
			return fmt.Errorf("unmarshal count_points job: %w", err)
		}
		// An account's every original is parsed, which can outlast claimLease.
		defer keepClaimed(ctx, pool, log, j)()
		return ingest.CountPoints(ctx, pool, store, cj)
	default:
		return fmt.Errorf("unhandled job kind %q", j.kind)
	}
}

// passing reports an error a later try may not meet: the connection to Postgres failing, or
// Postgres answering that it can't serve now (SQLSTATE class 08 connection, 40 transaction
// rollback, 53 resources, 57 shutting down or starting up, 58 system error). An error the client
// makes before sending, such as a value it can't encode, would repeat on every try.
func passing(err error) bool {
	var pe *pgconn.PgError
	if errors.As(err, &pe) {
		if len(pe.Code) < 2 {
			return false
		}
		switch pe.Code[:2] {
		case "08", "40", "53", "57", "58":
			return true
		}
		return false
	}
	var ne net.Error
	return pgconn.SafeToRetry(err) || pgconn.Timeout(err) || errors.As(err, &ne) ||
		errors.As(err, new(*pgconn.ConnectError)) || errors.Is(err, io.EOF) || errors.Is(err, io.ErrUnexpectedEOF)
}
