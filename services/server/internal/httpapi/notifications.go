package httpapi

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"

	"github.com/HoldMyTrack/platform/services/server/internal/export"
	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
)

// The header's bell (docs/SPEC.md FR-9.7, IMPLEMENTATION.md §4.36): what finished for the account.
// An "import" is one pick of files or one phone sync. Its jobs hold its outcome, so nothing is
// written as they finish: a read announces what has finished since the last one (announceQuery).
// A "route_edit" is written announced by the job that ends it (ingest.EditOutcome), and a
// "private_location" is announced by the job's runs (ingest.LocationOutcome). A "data_download" is
// written announced as its archive gets ready or fails (export.Outcome), and a "trip_copy" as
// another account sends it (sendTripSQL).

// Every kind but "import": a route edit or split, a change to a Private location, a data download,
// and a Trip copy received.
const (
	kindRouteEdit       = "route_edit"
	kindPrivateLocation = "private_location"
	kindDataDownload    = "data_download"
	kindTripCopy        = "trip_copy"
)

const (
	// notificationPage is how many notifications one response lists.
	notificationPage = 20
	// notificationDays is how long one is listed; the worker's sweepNotifications deletes it then.
	notificationDays = 30
	// importQuiet is how long after its last sign of progress an import that can't be seen to
	// end is announced all the same: a closed tab never sends the rest, and a job can stay in
	// retries for hours.
	importQuiet = 3 * time.Minute
	// passingFor is how long a notification that isn't listed is sent, for the pop-up: longer
	// than a hidden tab or a slow page goes without reading.
	passingFor = 10 * time.Minute
	// maxPickRemaining bounds a pick's `remaining`; the clients send at most 20 files at a time.
	maxPickRemaining = 100
)

// pick is one choice of files, sent one request each: the id its client gave it, and how many of
// its files are still to come after this one. An empty batch is a request on its own.
type pick struct {
	batch     string
	remaining int
}

var batchPattern = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)

// parsePick reads an upload's optional `batch` and `remaining` fields.
func parsePick(batch, remaining string) (p pick, ok bool) {
	if batch != "" && !batchPattern.MatchString(batch) {
		return pick{}, false
	}
	p.batch = batch
	if remaining != "" {
		n, err := strconv.Atoi(remaining)
		if err != nil || n < 0 || n > maxPickRemaining || batch == "" {
			return pick{}, false
		}
		p.remaining = n
	}
	return p, true
}

// importOutcome is a file that never became a job, in notifications.outcomes: a refused one with
// its ingest.FailureCode, or, with no Code, a duplicate of the track ExternalID names.
type importOutcome struct {
	Title      string `json:"title"`
	Code       string `json:"code,omitempty"`
	ExternalID string `json:"external_id,omitempty"`
}

// touchImport finds or makes p's notification, adds outcomes to it and returns its id.
func touchImport(ctx context.Context, db ingest.Querier, userID string, p pick, outcomes ...importOutcome) (int64, error) {
	if p.batch == "" {
		p.batch = newBatchID()
	}
	added, err := json.Marshal(append([]importOutcome{}, outcomes...))
	if err != nil {
		return 0, err
	}
	rows, err := db.Query(ctx, `
		INSERT INTO notifications AS n (user_id, kind, batch, remaining, outcomes)
		VALUES ($1, 'import', NULLIF($2, ''), $3, $4::jsonb)
		ON CONFLICT (user_id, batch) DO UPDATE
		SET remaining = EXCLUDED.remaining, outcomes = n.outcomes || EXCLUDED.outcomes,
		    touched_at = NOW(), settled_at = NULL
		RETURNING id`, userID, p.batch, p.remaining, string(added))
	if err != nil {
		return 0, fmt.Errorf("notification: %w", err)
	}
	id, err := pgx.CollectExactlyOneRow(rows, pgx.RowTo[int64])
	if err != nil {
		return 0, fmt.Errorf("notification: %w", err)
	}
	return id, nil
}

type uploadBatchRequest struct {
	Batch string `json:"batch"`
	Done  bool   `json:"done"`
}

// handleUploadBatch serves `POST /v2/uploads/batch`, what a page says about its pick between
// files: that it is still sending, so a slow file doesn't make the pick look abandoned
// (importQuiet), or that nothing more will come, after a last file that was turned away or lost.
func (s *Server) handleUploadBatch(w http.ResponseWriter, r *http.Request) {
	var req uploadBatchRequest
	if err := decodeJSON(r.Body, &req); err != nil {
		writeAPIError(w, bodyError(err, "invalid request body"), http.StatusBadRequest)
		return
	}
	if !batchPattern.MatchString(req.Batch) {
		writeAPIError(w, `invalid "batch"`, http.StatusBadRequest)
		return
	}
	if _, err := s.pool.Exec(r.Context(), `
		UPDATE notifications SET touched_at = NOW(), remaining = CASE WHEN $3 THEN 0 ELSE remaining END
		WHERE user_id = $1 AND batch = $2 AND settled_at IS NULL`,
		userIDFromContext(r.Context()), req.Batch, req.Done); err != nil {
		s.log.Error("upload batch update failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// enqueueNotified is ingest.EnqueueRaw with the jobs under p's notification, in one transaction.
// When every item is here already there is no job and no notification.
func (s *Server) enqueueNotified(ctx context.Context, userID string, p pick, items []ingest.RawItem) ([]ingest.Enqueued, error) {
	if len(items) == 0 {
		return []ingest.Enqueued{}, nil
	}
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return nil, err
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op if already committed
	id, err := touchImport(ctx, tx, userID, p)
	if err != nil {
		return nil, err
	}
	for i := range items {
		items[i].NotificationID = id
	}
	res, err := ingest.EnqueueRaw(ctx, tx, userID, items)
	if err != nil {
		return nil, err
	}
	for _, e := range res {
		if !e.AlreadyProcessed {
			return res, tx.Commit(ctx)
		}
	}
	return res, nil
}

// recordOutcome adds a file that won't become a job to its pick's notification. When it can't, it
// answers 500 and reports false: the Upload menu leaves a 200 and a 422 to the bell, so either
// without a notification would be a file that vanished.
func (s *Server) recordOutcome(w http.ResponseWriter, r *http.Request, p pick, o importOutcome) bool {
	// Postgres's text can't hold a NUL.
	o.Title = strings.ReplaceAll(o.Title, "\x00", "")
	if _, err := touchImport(r.Context(), s.pool, userIDFromContext(r.Context()), p, o); err != nil {
		s.log.Error("import outcome not recorded", "err", err)
		httpErrorT(w, r, http.StatusInternalServerError, "error.internal")
		return false
	}
	return true
}

// announceQuery brings an account's unsettled notifications up to date; announce locks them first.
// One is settled once its jobs have all ended and no file is still to come, and announced then.
// One quiet for importQuiet is announced with the rest still processing, if anything in it has
// ended; it isn't settled while a job is pending. More failures than it was last announced with
// announce it again, unread, counted rather than dated: a job's finished_at is when its
// transaction began, which can be before an announcement that didn't see it. One whose failures
// were all dismissed in an app already comes read.
const announceQuery = `
WITH state AS (
  SELECT n.id, n.remaining = 0 AS sent, n.announced_at IS NULL AS fresh, n.failures AS known,
         n.outcomes <> '[]' OR count(j.id) FILTER (WHERE j.state <> 'pending') > 0 AS ended,
         count(j.id) FILTER (WHERE j.state = 'pending') > 0 AS busy,
         refused.n + count(j.id) FILTER (WHERE j.state = 'failed') AS failures,
         refused.n + count(j.id) FILTER (WHERE j.state = 'failed' AND j.seen_at IS NULL) AS undismissed,
         GREATEST(n.touched_at, max(j.finished_at)) AS last
  FROM notifications n
  CROSS JOIN LATERAL (SELECT count(*) AS n FROM jsonb_array_elements(n.outcomes) o WHERE o ? 'code') refused
  LEFT JOIN jobs j ON j.notification_id = n.id
  WHERE n.id = ANY($1)
  GROUP BY n.id, refused.n
), due AS (
  SELECT *, NOT busy AND (sent OR quiet) AS settles, fresh OR failures > known AS announces
  FROM (SELECT *, last < NOW() - make_interval(secs => $2) AS quiet FROM state) s
  WHERE ended
)
UPDATE notifications n SET
  failures = d.failures,
  settled_at = CASE WHEN d.settles THEN NOW() END,
  announced_at = CASE WHEN d.announces THEN NOW() ELSE n.announced_at END,
  ended_at = CASE WHEN d.announces THEN d.last ELSE n.ended_at END,
  read_at = CASE WHEN NOT d.announces THEN n.read_at WHEN d.failures > 0 AND d.undismissed = 0 THEN NOW() END
FROM due d
WHERE n.id = d.id AND (d.settles OR (d.fresh AND d.quiet) OR (NOT d.fresh AND d.announces))`

// announce runs announceQuery on the account's unsettled imports. They are locked before
// the query takes its snapshot, so two reads at once announce once, and a file arriving
// (touchImport) is either seen whole or waits and unsettles the notification again.
func (s *Server) announce(ctx context.Context, userID string) error {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op if already committed
	rows, err := tx.Query(ctx, `SELECT id FROM notifications WHERE user_id = $1 AND kind = 'import' AND settled_at IS NULL ORDER BY id FOR UPDATE`, userID)
	if err != nil {
		return err
	}
	ids, err := pgx.CollectRows(rows, pgx.RowTo[int64])
	if err != nil || len(ids) == 0 {
		return err
	}
	if _, err := tx.Exec(ctx, announceQuery, ids, importQuiet.Seconds()); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

// AdoptImports gives each import without a notification one of its own, if it is still running or
// failed undismissed. `serve` runs it as it starts: until then the previous release, which makes
// none, was taking files, and its failures would show nowhere on the web.
func (s *Server) AdoptImports(ctx context.Context) error {
	_, err := s.pool.Exec(ctx, `
		WITH orphans AS (
			SELECT id, user_id, 'job-' || id AS batch, created_at FROM jobs
			WHERE kind = 'ingest' AND user_id IS NOT NULL AND notification_id IS NULL
			  AND (state = 'pending' OR (state = 'failed' AND seen_at IS NULL))
		), made AS (
			INSERT INTO notifications (user_id, kind, batch, created_at, touched_at)
			SELECT user_id, 'import', batch, created_at, created_at FROM orphans
			RETURNING id, batch
		)
		UPDATE jobs j SET notification_id = made.id
		FROM orphans JOIN made ON made.batch = orphans.batch
		WHERE j.id = orphans.id`)
	return err
}

// notificationTarget is what a notification opens, as a kind and an id rather than an address, so
// each client opens its own screen. "track" carries the track's id and local day, "library" is
// Library by date added, "private_locations" the Privacy tab, "data_download"
// where Settings has the account's data download, "trips" the Trips tab, with its inbox.
type notificationTarget struct {
	Kind string `json:"kind"`
	ID   string `json:"id,omitempty"`
	Day  string `json:"day,omitempty"`
}

// notificationItem is one file or synced track worth naming: a failed one with its reason, or a
// duplicate with the track it repeats, when that still exists.
type notificationItem struct {
	Title  string              `json:"title"`
	Status string              `json:"status"` // "failed" | "duplicate"
	Text   string              `json:"text"`
	Target *notificationTarget `json:"target,omitempty"`
}

type notification struct {
	ID   int64  `json:"id"`
	Kind string `json:"kind"`
	// At is when its last file ended, AnnouncedAt when the account could first read it: much
	// later for a sync nobody had the site open for.
	At          time.Time `json:"at"`
	AnnouncedAt time.Time `json:"announced_at"`
	Text        string    `json:"text"`
	Failed      bool      `json:"failed"`
	Read        bool      `json:"read"`
	// New is announced since the list was last opened, what Unseen counts.
	New    bool                `json:"new"`
	Target *notificationTarget `json:"target,omitempty"`
	Items  []notificationItem  `json:"items"`
}

type notificationsResponse struct {
	Unseen        int64 `json:"unseen"`
	Unread        int64 `json:"unread"`
	UnreadFailure bool  `json:"unread_failure"`
	// Latest is the newest announcement this read knows of, for POST /notifications/read's through.
	Latest        *time.Time     `json:"latest,omitempty"`
	Notifications []notification `json:"notifications"`
	// Next is the `before` of the next page, absent on the last.
	Next string `json:"next,omitempty"`
	// Passing is what only pops up, newest first: neither listed nor counted.
	Passing []notification `json:"passing"`
}

const notificationCountsQuery = `
SELECT count(*) FILTER (WHERE n.read_at IS NULL AND n.announced_at > COALESCE(u.notifications_seen_at, '-infinity')),
       count(*) FILTER (WHERE n.read_at IS NULL),
       COALESCE(bool_or(n.failures > 0 AND n.read_at IS NULL), false), max(n.announced_at)
FROM notifications n JOIN users u ON u.id = n.user_id
WHERE n.user_id = $1 AND n.listed AND n.announced_at IS NOT NULL AND n.created_at > NOW() - make_interval(days => $2)`

const notificationColumns = `
SELECT n.id, n.kind, n.ended_at, n.announced_at, n.failures > 0, n.read_at IS NOT NULL,
       n.read_at IS NULL AND n.announced_at > COALESCE(u.notifications_seen_at, '-infinity'), n.outcomes
FROM notifications n JOIN users u ON u.id = n.user_id
`

const notificationPassingQuery = notificationColumns + `
WHERE n.user_id = $1 AND NOT n.listed AND n.announced_at > NOW() - make_interval(secs => $2)
ORDER BY n.ended_at DESC, n.id DESC
LIMIT $3`

const notificationListQuery = notificationColumns + `
WHERE n.user_id = $1 AND n.listed AND n.announced_at IS NOT NULL AND n.created_at > NOW() - make_interval(days => $2)
  AND ($3::timestamptz IS NULL OR (n.ended_at, n.id) < ($3, $4::bigint))
ORDER BY n.ended_at DESC, n.id DESC
LIMIT $5`

// handleListNotifications serves `GET /v2/notifications`: the counter, and a page of the list,
// newest first.
func (s *Server) handleListNotifications(w http.ResponseWriter, r *http.Request) {
	before, beforeID, ok := parseCursor(r.URL.Query().Get("before"))
	if !ok {
		writeAPIError(w, `invalid "before"`, http.StatusBadRequest)
		return
	}
	resp, err := s.listNotifications(r.Context(), i18n.Get(requestLang(r)), userIDFromContext(r.Context()), before, beforeID)
	if err != nil {
		if clientGone(w, r) {
			return
		}
		s.log.Error("list notifications failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	writeJSON(w, http.StatusOK, resp)
}

// parseCursor reads a page's cursor: the last row's ended_at, in microseconds as Postgres
// keeps it, and its id.
func parseCursor(v string) (at *time.Time, id int64, ok bool) {
	if v == "" {
		return nil, 0, true
	}
	micros, rest, found := strings.Cut(v, "-")
	m, err := strconv.ParseInt(micros, 10, 64)
	id, err2 := strconv.ParseInt(rest, 10, 64)
	if !found || err != nil || err2 != nil || m < 0 || m > 1e16 {
		return nil, 0, false
	}
	t := time.UnixMicro(m)
	return &t, id, true
}

func cursorAfter(n notification) string {
	return fmt.Sprintf("%d-%d", n.At.UnixMicro(), n.ID)
}

func (s *Server) listNotifications(ctx context.Context, l *i18n.Localizer, userID string, before *time.Time, beforeID int64) (notificationsResponse, error) {
	resp := notificationsResponse{Notifications: []notification{}, Passing: []notification{}}
	if err := s.announce(ctx, userID); err != nil {
		return resp, fmt.Errorf("announce: %w", err)
	}
	if err := s.pool.QueryRow(ctx, notificationCountsQuery, userID, notificationDays).Scan(&resp.Unseen, &resp.Unread, &resp.UnreadFailure, &resp.Latest); err != nil {
		return resp, fmt.Errorf("count: %w", err)
	}
	outcomes := map[int64]json.RawMessage{}
	var err error
	// One more than a page, to know whether there is another.
	if resp.Notifications, err = s.readNotifications(ctx, outcomes, notificationListQuery, userID, notificationDays, before, beforeID, notificationPage+1); err != nil {
		return resp, fmt.Errorf("list: %w", err)
	}
	if len(resp.Notifications) > notificationPage {
		resp.Notifications = resp.Notifications[:notificationPage]
		resp.Next = cursorAfter(resp.Notifications[notificationPage-1])
	}
	if before == nil {
		if resp.Passing, err = s.readNotifications(ctx, outcomes, notificationPassingQuery, userID, passingFor.Seconds(), notificationPage); err != nil {
			return resp, fmt.Errorf("passing: %w", err)
		}
	}
	for _, listed := range [][]notification{resp.Notifications, resp.Passing} {
		if err := s.describe(ctx, l, userID, listed, outcomes); err != nil {
			return resp, err
		}
	}
	return resp, nil
}

// readNotifications runs a query over notificationColumns, putting each row's outcomes in
// outcomes by its id.
func (s *Server) readNotifications(ctx context.Context, outcomes map[int64]json.RawMessage, query string, args ...any) ([]notification, error) {
	list := []notification{}
	rows, err := s.pool.Query(ctx, query, args...)
	if err != nil {
		return list, err
	}
	defer rows.Close()
	for rows.Next() {
		n := notification{Items: []notificationItem{}}
		var o []byte
		if err := rows.Scan(&n.ID, &n.Kind, &n.At, &n.AnnouncedAt, &n.Failed, &n.Read, &n.New, &o); err != nil {
			return list, err
		}
		list = append(list, n)
		outcomes[n.ID] = o
	}
	return list, rows.Err()
}

// describe gives each notification its words, items and target, by its kind.
func (s *Server) describe(ctx context.Context, l *i18n.Localizer, userID string, list []notification, outcomes map[int64]json.RawMessage) error {
	var imports []notification
	files := map[int64][]importFile{}
	edits := map[int64]ingest.EditOutcome{}
	locations := map[int64]ingest.LocationOutcome{}
	downloads := map[int64]export.Outcome{}
	copies := map[int64]tripCopyOutcome{}
	for _, n := range list {
		var err error
		switch n.Kind {
		case kindRouteEdit:
			if edits[n.ID], err = onlyOutcome[ingest.EditOutcome](outcomes[n.ID]); err != nil {
				return fmt.Errorf("notification %d: %w", n.ID, err)
			}
		case kindPrivateLocation:
			if locations[n.ID], err = onlyOutcome[ingest.LocationOutcome](outcomes[n.ID]); err != nil {
				return fmt.Errorf("notification %d: %w", n.ID, err)
			}
		case kindDataDownload:
			if downloads[n.ID], err = onlyOutcome[export.Outcome](outcomes[n.ID]); err != nil {
				return fmt.Errorf("notification %d: %w", n.ID, err)
			}
		case kindTripCopy:
			if copies[n.ID], err = onlyOutcome[tripCopyOutcome](outcomes[n.ID]); err != nil {
				return fmt.Errorf("notification %d: %w", n.ID, err)
			}
		default:
			var refused []importOutcome
			if err := json.Unmarshal(outcomes[n.ID], &refused); err != nil {
				return fmt.Errorf("notification %d: %w", n.ID, err)
			}
			for _, o := range refused {
				files[n.ID] = append(files[n.ID], o.file())
			}
			imports = append(imports, n)
		}
	}
	if len(imports) > 0 {
		if err := s.readImportFiles(ctx, userID, imports, files); err != nil {
			return err
		}
	}
	days, err := s.editedTrackDays(ctx, userID, edits)
	if err != nil {
		return err
	}
	names, failed, err := s.changedLocations(ctx, l, userID, locations)
	if err != nil {
		return err
	}
	open, err := s.openDownloads(ctx, userID, downloads)
	if err != nil {
		return err
	}
	waiting, err := s.waitingCopies(ctx, userID, copies)
	if err != nil {
		return err
	}
	for i := range list {
		n := &list[i]
		switch n.Kind {
		case kindTripCopy:
			o := copies[n.ID]
			describeTripCopy(l, n, o, waiting[o.SendID])
		case kindDataDownload:
			o := downloads[n.ID]
			describeDownload(l, n, o, open[o.ExportID])
		case kindRouteEdit:
			e := edits[n.ID]
			day, exists := days[e.TrackID]
			describeRouteEdit(l, n, e, day, exists)
		case kindPrivateLocation:
			o := locations[n.ID]
			describeLocationChange(l, n, o, names[o.LocationID], failed)
		default:
			describeImport(l, n, files[n.ID])
		}
	}
	return nil
}

// onlyOutcome reads the outcomes of a kind that has one.
func onlyOutcome[T any](outcomes json.RawMessage) (T, error) {
	var o []T
	err := json.Unmarshal(outcomes, &o)
	if err == nil && len(o) != 1 {
		err = fmt.Errorf("%d outcomes, want 1", len(o))
	}
	if err != nil {
		var none T
		return none, err
	}
	return o[0], nil
}

// handleNotificationsSeen serves `POST /v2/notifications/seen`: the list was opened, so the
// counter starts again. Each notification stays unread.
func (s *Server) handleNotificationsSeen(w http.ResponseWriter, r *http.Request) {
	if _, err := s.pool.Exec(r.Context(), `UPDATE users SET notifications_seen_at = NOW() WHERE id = $1`, userIDFromContext(r.Context())); err != nil {
		s.log.Error("mark notifications seen failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

type notificationsReadRequest struct {
	ID *int64 `json:"id"`
	// Through is the newest announcement the person was shown.
	Through *time.Time `json:"through"`
}

// handleNotificationsRead serves `POST /v2/notifications/read`: one notification was read, or
// without an id, every one announced. Its failed imports are dismissed with it (jobs.seen_at), so
// the apps don't raise them again. One with a failure the person hasn't been shown, announced
// after Through or not announced yet, stays unread. An id that isn't the account's changes nothing.
func (s *Server) handleNotificationsRead(w http.ResponseWriter, r *http.Request) {
	var req notificationsReadRequest
	if err := decodeJSON(r.Body, &req); err != nil {
		writeAPIError(w, bodyError(err, "invalid request body"), http.StatusBadRequest)
		return
	}
	if err := s.markRead(r.Context(), userIDFromContext(r.Context()), req); err != nil {
		s.log.Error("mark notifications read failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// markRead locks the notifications first, in announce's order, so the two can't hold what the
// other waits for.
func (s *Server) markRead(ctx context.Context, userID string, req notificationsReadRequest) error {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op if already committed
	rows, err := tx.Query(ctx, `
		SELECT id FROM notifications
		WHERE user_id = $1 AND announced_at IS NOT NULL AND read_at IS NULL AND ($2::bigint IS NULL OR id = $2)
		  AND ($3::timestamptz IS NULL OR announced_at <= $3) AND created_at > NOW() - make_interval(days => $4)
		ORDER BY id FOR UPDATE`, userID, req.ID, req.Through, notificationDays)
	if err != nil {
		return err
	}
	ids, err := pgx.CollectRows(rows, pgx.RowTo[int64])
	if err != nil || len(ids) == 0 {
		return err
	}
	if _, err := tx.Exec(ctx, `
		WITH read AS (
			UPDATE notifications n SET read_at = NOW()
			WHERE id = ANY($1)
			  AND failures = (SELECT count(*) FROM jsonb_array_elements(n.outcomes) o WHERE o ? 'code')
			               + (SELECT count(*) FROM jobs f WHERE f.notification_id = n.id AND f.state = 'failed')
			RETURNING id
		)
		UPDATE jobs j SET seen_at = NOW() FROM read
		WHERE j.notification_id = read.id AND j.state = 'failed' AND j.seen_at IS NULL`, ids); err != nil {
		return err
	}
	return tx.Commit(ctx)
}
