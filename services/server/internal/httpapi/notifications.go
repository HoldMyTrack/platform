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

	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
)

// The header's bell (docs/SPEC.md FR-9.7, IMPLEMENTATION.md §4.36): what finished for the account.
// Its one kind is "import", one pick of files or one phone sync. An import's jobs hold its
// outcome, so nothing here is written as a job finishes: a read announces what has finished
// since the last one (announceQuery).

const (
	// notificationPage is how many notifications one response lists.
	notificationPage = 20
	// notificationDays is how long one is listed; the worker's sweepNotifications deletes it then.
	notificationDays = 30
	// importQuiet is how long after its last sign of progress an import that can't be seen to
	// end is announced all the same: a closed tab never sends the rest, and a job can stay in
	// retries for hours.
	importQuiet = 3 * time.Minute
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

// announce runs announceQuery on the account's unsettled notifications. They are locked before
// the query takes its snapshot, so two reads at once announce once, and a file arriving
// (touchImport) is either seen whole or waits and unsettles the notification again.
func (s *Server) announce(ctx context.Context, userID string) error {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op if already committed
	rows, err := tx.Query(ctx, `SELECT id FROM notifications WHERE user_id = $1 AND settled_at IS NULL ORDER BY id FOR UPDATE`, userID)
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
// Library by date added.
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
}

const notificationCountsQuery = `
SELECT count(*) FILTER (WHERE n.read_at IS NULL AND n.announced_at > COALESCE(u.notifications_seen_at, '-infinity')),
       count(*) FILTER (WHERE n.read_at IS NULL),
       COALESCE(bool_or(n.failures > 0 AND n.read_at IS NULL), false), max(n.announced_at)
FROM notifications n JOIN users u ON u.id = n.user_id
WHERE n.user_id = $1 AND n.announced_at IS NOT NULL AND n.created_at > NOW() - make_interval(days => $2)`

const notificationListQuery = `
SELECT n.id, n.kind, n.ended_at, n.announced_at, n.failures > 0, n.read_at IS NOT NULL,
       n.read_at IS NULL AND n.announced_at > COALESCE(u.notifications_seen_at, '-infinity'), n.outcomes
FROM notifications n JOIN users u ON u.id = n.user_id
WHERE n.user_id = $1 AND n.announced_at IS NOT NULL AND n.created_at > NOW() - make_interval(days => $2)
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
	resp := notificationsResponse{Notifications: []notification{}}
	if err := s.announce(ctx, userID); err != nil {
		return resp, fmt.Errorf("announce: %w", err)
	}
	if err := s.pool.QueryRow(ctx, notificationCountsQuery, userID, notificationDays).Scan(&resp.Unseen, &resp.Unread, &resp.UnreadFailure, &resp.Latest); err != nil {
		return resp, fmt.Errorf("count: %w", err)
	}
	// One more than a page, to know whether there is another.
	rows, err := s.pool.Query(ctx, notificationListQuery, userID, notificationDays, before, beforeID, notificationPage+1)
	if err != nil {
		return resp, fmt.Errorf("list: %w", err)
	}
	defer rows.Close()
	files := map[int64][]importFile{}
	for rows.Next() {
		n := notification{Items: []notificationItem{}}
		var outcomes []importOutcome
		if err := rows.Scan(&n.ID, &n.Kind, &n.At, &n.AnnouncedAt, &n.Failed, &n.Read, &n.New, &outcomes); err != nil {
			return resp, fmt.Errorf("list: %w", err)
		}
		resp.Notifications = append(resp.Notifications, n)
		for _, o := range outcomes {
			files[n.ID] = append(files[n.ID], o.file())
		}
	}
	if err := rows.Err(); err != nil {
		return resp, fmt.Errorf("list: %w", err)
	}
	if len(resp.Notifications) > notificationPage {
		resp.Notifications = resp.Notifications[:notificationPage]
		resp.Next = cursorAfter(resp.Notifications[notificationPage-1])
	}
	if err := s.readImportFiles(ctx, userID, resp.Notifications, files); err != nil {
		return resp, err
	}
	for i := range resp.Notifications {
		describeImport(l, &resp.Notifications[i], files[resp.Notifications[i].ID])
	}
	return resp, nil
}

// importFile is one file or synced track of an import and how it ended.
type importFile struct {
	Source, Title, ExternalID string
	// State is "added", "duplicate", "failed" or "pending".
	State string
	Code  string
	// Track and Day are its track and that track's local day, empty when it has none.
	Track, Day string
}

func (o importOutcome) file() importFile {
	f := importFile{Source: "upload", Title: o.Title, ExternalID: o.ExternalID, State: "duplicate", Code: o.Code}
	if o.Code != "" {
		f.State = "failed"
	}
	return f
}

// readImportFiles adds the jobs of the notifications listed to files, and every file's track.
func (s *Server) readImportFiles(ctx context.Context, userID string, listed []notification, files map[int64][]importFile) error {
	ids := make([]int64, len(listed))
	for i, n := range listed {
		ids[i] = n.ID
	}
	rows, err := s.pool.Query(ctx, `
		SELECT notification_id, payload->>'source', COALESCE(payload->>'source_detail', ''),
		       COALESCE(payload->>'external_id', ''), state, COALESCE(error_code, '')
		FROM jobs WHERE notification_id = ANY($1) ORDER BY id`, ids)
	if err != nil {
		return fmt.Errorf("import jobs: %w", err)
	}
	defer rows.Close()
	for rows.Next() {
		var id int64
		var f importFile
		if err := rows.Scan(&id, &f.Source, &f.Title, &f.ExternalID, &f.State, &f.Code); err != nil {
			return fmt.Errorf("import jobs: %w", err)
		}
		if f.State == "done" {
			f.State = "added"
		}
		files[id] = append(files[id], f)
	}
	if err := rows.Err(); err != nil {
		return fmt.Errorf("import jobs: %w", err)
	}

	var sources, externalIDs []string
	for _, id := range ids {
		for _, f := range files[id] {
			sources, externalIDs = append(sources, f.Source), append(externalIDs, f.ExternalID)
		}
	}
	rows, err = s.pool.Query(ctx, `
		SELECT a.source, a.external_id, a.id::text, COALESCE((`+localStartedAt+`)::date::text, '')
		FROM tracks a JOIN (SELECT DISTINCT * FROM unnest($2::text[], $3::text[]) AS t(source, external_id)) t
		  ON a.source = t.source AND a.external_id = t.external_id
		WHERE a.user_id = $1 AND a.ingest_complete`, userID, sources, externalIDs)
	if err != nil {
		return fmt.Errorf("import tracks: %w", err)
	}
	defer rows.Close()
	tracks := map[[2]string][2]string{}
	for rows.Next() {
		var key, track [2]string
		if err := rows.Scan(&key[0], &key[1], &track[0], &track[1]); err != nil {
			return fmt.Errorf("import tracks: %w", err)
		}
		tracks[key] = track
	}
	for _, id := range ids {
		added := map[[2]string]bool{}
		for i, f := range files[id] {
			// The same file picked twice, its first copy not ingested yet when the second came:
			// both jobs end done, over one track.
			if key := [2]string{f.Source, f.ExternalID}; f.State == "added" {
				if added[key] {
					files[id][i].State = "duplicate"
				}
				added[key] = true
			}
			track := tracks[[2]string{f.Source, f.ExternalID}]
			files[id][i].Track, files[id][i].Day = track[0], track[1]
		}
	}
	return rows.Err()
}

func (f importFile) target() *notificationTarget {
	if f.Track == "" {
		return nil
	}
	return &notificationTarget{Kind: "track", ID: f.Track, Day: f.Day}
}

// describeImport fills n's words, items and target from its files. A single uploaded file is
// named; anything else is counted, a phone sync after its source.
func describeImport(l *i18n.Localizer, n *notification, files []importFile) {
	counts := map[string]int64{}
	for _, f := range files {
		counts[f.State]++
		switch f.State {
		case "failed":
			// A failure stored without a code reads as ours, as in unseenFailures.
			if f.Code == "" {
				f.Code = ingest.FailInternal
			}
			n.Items = append(n.Items, notificationItem{
				Title: importTitle(l, f.Source, f.Title), Status: "failed", Text: l.T("ingest_error." + f.Code),
			})
		case "duplicate":
			n.Items = append(n.Items, notificationItem{
				Title: importTitle(l, f.Source, f.Title), Status: "duplicate", Text: l.T("notification.import.duplicate_item"), Target: f.target(),
			})
		}
	}
	if len(files) == 1 && files[0].Source == "upload" {
		n.Text = l.T("notification.import.file_"+files[0].State, "filename", files[0].Title)
		if files[0].State != "failed" {
			n.Target = files[0].target()
		}
		return
	}
	var parts []string
	for _, state := range []string{"added", "duplicate", "failed", "pending"} {
		if counts[state] > 0 {
			parts = append(parts, l.N("notification.import."+state, counts[state]))
		}
	}
	n.Text = strings.Join(parts, ", ")
	if len(files) > 0 && files[0].Source != "upload" {
		n.Text = l.T("notification.import.from", "source", sourceLabel(l, files[0].Source), "text", n.Text)
	}
	switch {
	case len(files) == 1:
		n.Target = files[0].target()
	case counts["added"] > 0:
		n.Target = &notificationTarget{Kind: "library"}
	}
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
