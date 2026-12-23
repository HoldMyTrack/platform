package httpapi

import (
	"context"
	"net/http"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
)

// activeImport is one row of the header's Upload menu (IMPLEMENTATION.md §4.0): an import
// still being processed — a single uploaded file, or every job one request enqueued together
// (a phone sync's tracks, ingest.Job.Batch), with how many of them have finished. A row leaves
// the list once all of its jobs have.
type activeImport struct {
	Title       string    `json:"title"`
	Source      string    `json:"source"`
	Done        int64     `json:"done"`
	Total       int64     `json:"total"`
	SubmittedAt time.Time `json:"submitted_at"`
}

// importFailure is an import that failed and hasn't been dismissed (jobs.seen_at). App
// versions before Android 0.55.0 and iOS 0.47.0 list it with its reason until dismissed
// (POST /v2/uploads/seen); the web and later apps have it as a notification (notifications.go).
type importFailure struct {
	ID         int64     `json:"id"`
	Title      string    `json:"title"`
	Reason     string    `json:"reason"`
	FinishedAt time.Time `json:"finished_at"`
}

type activeImportsResponse struct {
	Imports []activeImport `json:"imports"`
	// How many imports failed unseen; Failures lists the newest maxListedFailures of them.
	UnseenFailures int64           `json:"unseen_failures"`
	Failures       []importFailure `json:"failures"`
}

// maxListedFailures bounds the failures one response lists: an ingest fails only on our side
// (IMPLEMENTATION.md §4.1), so more than a few at once is an outage. The rest come up as the
// listed ones are dismissed.
const maxListedFailures = 20

// activeImportsQuery groups the account's ingest jobs by batch and source, since a phone sync can
// send from two — a job with no batch is a group of its own — and keeps the groups that still have a pending job. The title is the job's file
// name; a phone sync has none worth showing (its source_detail is a platform id), so
// importTitle names it after its source instead.
const activeImportsQuery = `
WITH grouped AS (
  SELECT (COALESCE(NULLIF(payload->>'batch', ''), id::text), payload->>'source') AS grp, payload, state, created_at
  FROM jobs
  WHERE kind = 'ingest' AND user_id = $1
)
SELECT MIN(payload->>'source'),
       COALESCE(MIN(payload->>'source_detail'), ''),
       COUNT(*) FILTER (WHERE state <> 'pending'),
       COUNT(*),
       MIN(created_at)
FROM grouped
WHERE grp IN (SELECT grp FROM grouped WHERE state = 'pending')
GROUP BY grp
ORDER BY MIN(created_at) DESC`

const unseenImportFailuresQuery = `
SELECT COUNT(*) FROM jobs
WHERE kind = 'ingest' AND user_id = $1 AND state = 'failed' AND seen_at IS NULL`

const unseenImportFailuresListQuery = `
SELECT id, payload->>'source', COALESCE(payload->>'source_detail', ''), error_code, finished_at
FROM jobs
WHERE kind = 'ingest' AND user_id = $1 AND state = 'failed' AND seen_at IS NULL
ORDER BY finished_at DESC, id DESC
LIMIT $2`

// importTitle is what an import is called in the Upload menu: an uploaded file's name, or, for a
// phone sync, its source, since the job's own file name there is a platform id never meant to be
// read.
func importTitle(l *i18n.Localizer, source, filename string) string {
	switch {
	case source == "upload":
		return filename
	default:
		return sourceLabel(l, source)
	}
}

// sourceLabel names where a synced or drawn track came from, such as "Health Connect".
func sourceLabel(l *i18n.Localizer, source string) string {
	switch source {
	case "healthconnect", "healthkit", "recorded", drawnSource:
		return l.T("imports.source." + source)
	default:
		return source
	}
}

// handleActiveUploads serves `GET /v2/uploads/active`: the imports still being processed, and
// the failures the account hasn't seen yet.
func (s *Server) handleActiveUploads(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	userID := userIDFromContext(ctx)
	l := i18n.Get(requestLang(r))

	rows, err := s.pool.Query(ctx, activeImportsQuery, userID)
	if err != nil {
		s.log.Error("active imports query failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	defer rows.Close()
	resp := activeImportsResponse{Imports: make([]activeImport, 0), Failures: make([]importFailure, 0)}
	for rows.Next() {
		var a activeImport
		var filename string
		if err := rows.Scan(&a.Source, &filename, &a.Done, &a.Total, &a.SubmittedAt); err != nil {
			s.log.Error("active imports scan failed", "err", err)
			writeAPIError(w, "internal error", http.StatusInternalServerError)
			return
		}
		a.Title = importTitle(l, a.Source, filename)
		resp.Imports = append(resp.Imports, a)
	}
	if err := rows.Err(); err != nil {
		s.log.Error("active imports read failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	// The demo account can't dismiss a failure (every write is refused), so it lists none.
	if authInfoFromContext(ctx).isDemo {
		w.Header().Set("Cache-Control", "no-store")
		writeJSON(w, http.StatusOK, resp)
		return
	}
	if err := s.pool.QueryRow(ctx, unseenImportFailuresQuery, userID).Scan(&resp.UnseenFailures); err != nil {
		s.log.Error("unseen import failures query failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	if resp.Failures, err = s.unseenFailures(r, l, userID); err != nil {
		s.log.Error("unseen import failures list failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	writeJSON(w, http.StatusOK, resp)
}

// unseenFailures is the newest maxListedFailures failed imports the account hasn't seen, each
// with its reason in l's language. A failure stored without a code (a job abandoned before
// codes existed) reads as ours, never as last_error's English diagnostic.
func (s *Server) unseenFailures(r *http.Request, l *i18n.Localizer, userID string) ([]importFailure, error) {
	rows, err := s.pool.Query(r.Context(), unseenImportFailuresListQuery, userID, maxListedFailures)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]importFailure, 0)
	for rows.Next() {
		var f importFailure
		var source, filename string
		var code *string
		if err := rows.Scan(&f.ID, &source, &filename, &code, &f.FinishedAt); err != nil {
			return nil, err
		}
		if code == nil {
			internal := ingest.FailInternal
			code = &internal
		}
		f.Title = importTitle(l, source, filename)
		f.Reason = jobErrorMessage(l, code, nil)
		out = append(out, f)
	}
	return out, rows.Err()
}

type uploadsSeenRequest struct {
	ID int64 `json:"id"`
}

// handleUploadsSeen serves `POST /v2/uploads/seen`: one failure was dismissed. Only that one: a
// failure not shown yet stays listed. An id that isn't one of the account's failed imports
// changes nothing. Once every failure of a notification is dismissed the notification is read;
// one not announced yet is left to announceQuery.
func (s *Server) handleUploadsSeen(w http.ResponseWriter, r *http.Request) {
	var req uploadsSeenRequest
	if err := decodeJSON(r.Body, &req); err != nil {
		writeAPIError(w, bodyError(err, "invalid request body"), http.StatusBadRequest)
		return
	}
	if err := s.dismissFailure(r.Context(), userIDFromContext(r.Context()), req.ID); err != nil {
		s.log.Error("mark import seen failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// dismissFailure locks the notification before its job, the order every writer of both keeps, and
// before it looks at either: an announcement under way is then waited for, not missed.
func (s *Server) dismissFailure(ctx context.Context, userID string, jobID int64) error {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op if already committed
	if _, err := tx.Exec(ctx, `
		SELECT 1 FROM notifications
		WHERE id = (SELECT notification_id FROM jobs WHERE id = $1 AND user_id = $2) FOR UPDATE`, jobID, userID); err != nil {
		return err
	}
	if _, err := tx.Exec(ctx, `
		WITH dismissed AS (
			UPDATE jobs SET seen_at = NOW()
			WHERE id = $1 AND user_id = $2 AND kind = 'ingest' AND state = 'failed' AND seen_at IS NULL
			RETURNING notification_id
		)
		UPDATE notifications n SET read_at = NOW() FROM dismissed d
		WHERE n.id = d.notification_id AND n.announced_at IS NOT NULL AND n.read_at IS NULL
		  AND NOT jsonb_path_exists(n.outcomes, '$[*].code') AND NOT EXISTS (
			SELECT 1 FROM jobs j
			WHERE j.notification_id = n.id AND j.id <> $1 AND j.state = 'failed' AND j.seen_at IS NULL)`,
		jobID, userID); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

// newBatchID names one request's jobs as a batch (ingest.Job.Batch). An empty id — random bytes
// unavailable — only means those jobs show as separate rows in the Upload menu.
func newBatchID() string {
	id, err := randomToken()
	if err != nil {
		return ""
	}
	return id
}

// jobErrorMessage is what a failed ingest job shows a person: its error_code's catalog message
// in the reader's language (ingest.FailureCode, IMPLEMENTATION.md §4.21). A failure with no code
// shows last_error as it is; the worker gives every failed ingest job a
// code, so that fallback is only a guard.
func jobErrorMessage(l *i18n.Localizer, errorCode, lastError *string) string {
	if errorCode != nil {
		return l.T("ingest_error." + *errorCode)
	}
	if lastError != nil {
		return *lastError
	}
	return ""
}
