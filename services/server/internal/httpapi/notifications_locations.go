package httpapi

import (
	"context"
	"fmt"
	"strings"

	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
)

// maxFailedListed is how many of a change's failed tracks are named; the text counts them all.
const maxFailedListed = 20

// changedLocations is the present name of each changed location that still exists, and the title
// of each track one failed on that does, both by id.
func (s *Server) changedLocations(ctx context.Context, l *i18n.Localizer, userID string, changes map[int64]ingest.LocationOutcome) (names, failed map[string]string, err error) {
	names, failed = map[string]string{}, map[string]string{}
	if len(changes) == 0 {
		return names, failed, nil
	}
	var locationIDs, trackIDs []string
	for _, o := range changes {
		locationIDs = append(locationIDs, o.LocationID)
		trackIDs = append(trackIDs, o.Failed...)
	}
	rows, err := s.pool.Query(ctx, `
		SELECT true, id::text, COALESCE(name, ''), '', '' FROM privacy_zones WHERE user_id = $1 AND id::text = ANY($2)
		UNION ALL
		SELECT false, id::text, COALESCE(name, ''), track_type, `+localStartedAt+`::date::text FROM tracks WHERE user_id = $1 AND id::text = ANY($3)`,
		userID, locationIDs, trackIDs)
	if err != nil {
		return nil, nil, fmt.Errorf("changed locations: %w", err)
	}
	defer rows.Close()
	for rows.Next() {
		var location bool
		var id, name, trackType, day string
		if err := rows.Scan(&location, &id, &name, &trackType, &day); err != nil {
			return nil, nil, fmt.Errorf("changed locations: %w", err)
		}
		if location {
			names[id] = name
		} else {
			failed[id] = trackTitle(l, name, trackType, day)
		}
	}
	return names, failed, rows.Err()
}

// describeLocationChange fills n's words, items and target. name is the location's present one,
// empty when it has none or is gone, and tracks the titles of failed tracks that still exist.
func describeLocationChange(l *i18n.Localizer, n *notification, o ingest.LocationOutcome, name string, tracks map[string]string) {
	var parts []string
	if checked := o.Tracks - o.Waiting - len(o.Failed); checked > 0 {
		parts = append(parts, l.N("notification.private_location.checked", int64(checked)))
	}
	if o.Waiting > 0 {
		parts = append(parts, l.N("notification.import.pending", int64(o.Waiting)))
	}
	if len(o.Failed) > 0 {
		parts = append(parts, l.N("notification.import.failed", int64(len(o.Failed))))
	}
	what := "saved"
	switch {
	case o.Deleted:
		what = "deleted"
	case name != "":
		what = "named"
	}
	n.Text = l.T("notification.private_location."+what, "name", name, "text", strings.Join(parts, ", "))
	n.Target = &notificationTarget{Kind: "private_locations"}
	for _, id := range o.Failed {
		if title, ok := tracks[id]; ok && len(n.Items) < maxFailedListed {
			n.Items = append(n.Items, notificationItem{Title: title, Status: "failed", Text: l.T("notification.private_location.stays_off")})
		}
	}
}
