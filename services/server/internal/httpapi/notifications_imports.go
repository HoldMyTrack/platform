package httpapi

import (
	"context"
	"fmt"
	"slices"
	"strings"

	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
)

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
// named, and its item doesn't name it again: one uploaded before needs none, as the row opens its
// track. Anything else is counted, a phone sync after its source unless it had several.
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
		if files[0].State == "failed" {
			n.Items[0].Title = ""
		} else {
			n.Items, n.Target = []notificationItem{}, files[0].target()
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
	mixed := slices.ContainsFunc(files, func(f importFile) bool { return f.Source != files[0].Source })
	if len(files) > 0 && files[0].Source != "upload" && !mixed {
		n.Text = l.T("notification.import.from", "source", sourceLabel(l, files[0].Source), "text", n.Text)
	}
	switch {
	case len(files) == 1:
		n.Target = files[0].target()
	case counts["added"] > 0:
		n.Target = &notificationTarget{Kind: "library"}
	}
}
