package httpapi

import (
	"context"
	"fmt"
	"strings"

	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
	"github.com/HoldMyTrack/platform/services/server/internal/tracktype"
	"github.com/HoldMyTrack/platform/services/server/internal/web"
)

// editedTrackDays is the local day of each edited track that still exists, by its id.
func (s *Server) editedTrackDays(ctx context.Context, userID string, edits map[int64]ingest.EditOutcome) (map[string]string, error) {
	days := map[string]string{}
	if len(edits) == 0 {
		return days, nil
	}
	ids := make([]string, 0, len(edits))
	for _, e := range edits {
		ids = append(ids, e.TrackID)
	}
	rows, err := s.pool.Query(ctx, `SELECT id::text, `+localStartedAt+`::date::text FROM tracks WHERE user_id = $1 AND id = ANY($2::uuid[])`, userID, ids)
	if err != nil {
		return nil, fmt.Errorf("edited tracks: %w", err)
	}
	defer rows.Close()
	for rows.Next() {
		var id, day string
		if err := rows.Scan(&id, &day); err != nil {
			return nil, fmt.Errorf("edited tracks: %w", err)
		}
		days[id] = day
	}
	return days, rows.Err()
}

// trackTitle is a track's name, or its type and local day when it has none.
func trackTitle(l *i18n.Localizer, name, trackType, day string) string {
	if name = strings.TrimSpace(name); name != "" {
		return name
	}
	return tracktype.Label(trackType, l.Lang()) + ", " + web.ShortDateYear(l, day)
}

// describeRouteEdit fills n's words, items and target from how the edit ended. day is the
// track's present one, and exists whether it is still there to open.
func describeRouteEdit(l *i18n.Localizer, n *notification, e ingest.EditOutcome, day string, exists bool) {
	track := trackTitle(l, e.Name, e.Type, e.Day)
	// One that was applied only pops up, and leads nowhere: the person has just seen the track.
	if exists && e.Code != "" {
		n.Target = &notificationTarget{Kind: "track", ID: e.TrackID, Day: day}
	}
	what := "edit"
	if e.Split {
		what = "split"
	}
	if e.Code == "" {
		n.Text = l.T("notification.route_edit."+what+"_done", "track", track)
		return
	}
	// A split is never said to have left the route: its second part is in the list either way.
	kept := e.Kept && !e.Split
	if !kept && !e.Split {
		what = "edit_unfinished"
	} else {
		what += "_failed"
	}
	n.Text = l.T("notification.route_edit."+what, "track", track)
	reason := l.T("ingest_error." + e.Code)
	if kept {
		reason += " " + l.T("notification.route_edit.kept")
	}
	n.Items = append(n.Items, notificationItem{Title: track, Status: "failed", Text: reason, Target: n.Target})
}
