package httpapi

import (
	"context"
	"fmt"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/export"
	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
	"github.com/HoldMyTrack/platform/services/server/internal/web"
	"github.com/HoldMyTrack/platform/services/server/internal/zoneinfo"
)

// openDownload is a data download that can still be fetched: its size in all, how many files it
// is, and the last day it can, in the account's timezone.
type openDownload struct {
	size  int64
	parts int
	until string
}

// openDownloads is each of the downloads that is still open, by its id. One that expired, or that
// a newer request ended, isn't.
func (s *Server) openDownloads(ctx context.Context, userID string, downloads map[int64]export.Outcome) (map[string]*openDownload, error) {
	open := map[string]*openDownload{}
	if len(downloads) == 0 {
		return open, nil
	}
	ids := make([]string, 0, len(downloads))
	for _, o := range downloads {
		ids = append(ids, o.ExportID)
	}
	rows, err := s.pool.Query(ctx, `
		SELECT e.id::text, (SELECT COALESCE(sum(size), 0) FROM unnest(e.part_sizes) AS size)::bigint, COALESCE(cardinality(e.part_sizes), 0),
		       e.expires_at, u.timezone
		FROM exports e JOIN users u ON u.id = e.user_id
		WHERE e.user_id = $1 AND e.id = ANY($2::uuid[]) AND e.ready_at IS NOT NULL AND e.expires_at > NOW()`, userID, ids)
	if err != nil {
		return nil, fmt.Errorf("open downloads: %w", err)
	}
	defer rows.Close()
	for rows.Next() {
		var id, timezone string
		var expires time.Time
		var d openDownload
		if err := rows.Scan(&id, &d.size, &d.parts, &expires, &timezone); err != nil {
			return nil, fmt.Errorf("open downloads: %w", err)
		}
		// Not in SQL, which fails on a zone Postgres doesn't have.
		d.until = expires.In(zoneinfo.LoadOr(timezone, time.UTC)).Format("2006-01-02")
		open[id] = &d
	}
	return open, rows.Err()
}

// describeDownload fills n's words and target, which names the download when it is one file, to be
// fetched from the notification. open is nil once the download can't be fetched.
func describeDownload(l *i18n.Localizer, n *notification, o export.Outcome, open *openDownload) {
	n.Target = &notificationTarget{Kind: "data_download"}
	switch {
	case o.Code != "":
		n.Text = l.T("notification.data_download.failed")
	case open == nil:
		n.Text = l.T("notification.data_download.expired")
	default:
		n.Text = l.T("notification.data_download.ready", "size", web.FormatBytes(l, open.size), "date", web.ShortDate(l, open.until))
		if open.parts == 1 {
			n.Target.ID = o.ExportID
		}
	}
}
