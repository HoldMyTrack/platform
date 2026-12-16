package httpapi

import (
	"context"
	"encoding/json"
	"fmt"

	"github.com/HoldMyTrack/platform/services/server/internal/export"
	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
)

// describe gives each notification its words, items and target, by its kind.
func (s *Server) describe(ctx context.Context, l *i18n.Localizer, userID string, list []notification, outcomes map[int64]json.RawMessage) error {
	var imports []notification
	files := map[int64][]importFile{}
	edits := map[int64]ingest.EditOutcome{}
	locations := map[int64]ingest.LocationOutcome{}
	downloads := map[int64]export.Outcome{}
	copies := map[int64]tripCopyOutcome{}
	announced := map[int64]announcementOutcome{}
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
		case kindAnnouncement:
			if announced[n.ID], err = onlyOutcome[announcementOutcome](outcomes[n.ID]); err != nil {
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
	announcements, err := s.announcementsByID(ctx, announced)
	if err != nil {
		return err
	}
	for i := range list {
		n := &list[i]
		switch n.Kind {
		case kindAnnouncement:
			describeAnnouncement(l, n, announcements[announced[n.ID].AnnouncementID])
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
