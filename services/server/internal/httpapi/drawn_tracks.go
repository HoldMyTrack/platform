package httpapi

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/HoldMyTrack/platform/services/server/internal/geo"
	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
	"github.com/HoldMyTrack/platform/services/server/internal/parse"
	"github.com/HoldMyTrack/platform/services/server/internal/zoneinfo"
)

// drawnSource is tracks.source for a track drawn on the map (docs/SPEC.md FR-3.8).
const drawnSource = "drawn"

// drawnTracksPerHour bounds `POST /v2/tracks/drawn` per account: each track takes a person
// minutes to draw.
const drawnTracksPerHour = 100

const (
	// maxDrawnPoints bounds the points placed, and maxDrawnRoutePoints those and the paths
	// between them: about 1,000 km along paths. The shortest span, ingest.MinDrawnSpan, has a
	// millisecond for each (parse.Drawing).
	maxDrawnPoints      = 10_000
	maxDrawnRoutePoints = 50_000
	// maxDrawnBodyBytes holds maxDrawnRoutePoints as JSON with room to spare.
	maxDrawnBodyBytes = 6 << 20
)

// firstDrawnYear is the earliest year a drawing can be dated.
const firstDrawnYear = 1900

type drawnTrackRequest struct {
	// ExternalID is the client's own id for the drawing, so a request sent again is the same track.
	ExternalID string `json:"external_id"`
	// Date, StartTime and EndTime are local where the drawing starts, "2009-07-04" and "07:30".
	Date      string        `json:"date"`
	StartTime string        `json:"start_time,omitempty"`
	EndTime   string        `json:"end_time,omitempty"`
	TrackType string        `json:"track_type"`
	Name      string        `json:"name,omitempty"`
	Points    []pathPoint   `json:"points"`
	Legs      []drawnLegReq `json:"legs"`
}

type drawnLegReq struct {
	Mode parse.LegMode `json:"mode"`
	Path [][]float64   `json:"path,omitempty"`
}

type drawnTrackResponse struct {
	Status     string `json:"status"` // "enqueued" | "already_processed"
	ExternalID string `json:"external_id"`
}

var errTooManyDrawnPoints = errors.New("too many points")

// drawingOf is the request's points and legs, checked; the error is for whoever writes the client,
// except errTooManyDrawnPoints.
func (r drawnTrackRequest) drawingOf() (points []parse.DrawnPoint, legs []parse.DrawnLeg, err error) {
	if len(r.Points) < 2 || len(r.Legs) != len(r.Points)-1 {
		return nil, nil, errors.New("points must hold 2 or more, and legs one fewer")
	}
	total := len(r.Points)
	for _, leg := range r.Legs {
		total += len(leg.Path)
	}
	if len(r.Points) > maxDrawnPoints || total > maxDrawnRoutePoints {
		return nil, nil, errTooManyDrawnPoints
	}
	for i, p := range r.Points {
		at, ok := p.point()
		if !ok {
			return nil, nil, fmt.Errorf("points[%d] must have a lat from -90 to 90 and a lon from -180 to 180", i)
		}
		points = append(points, parse.DrawnPoint{Lat: at.Lat, Lon: at.Lon})
	}
	for i, leg := range r.Legs {
		out := parse.DrawnLeg{Mode: leg.Mode}
		switch leg.Mode {
		case parse.LegPaths:
			if len(leg.Path) < 2 {
				return nil, nil, fmt.Errorf("legs[%d] follows paths, so it needs a path of 2 positions or more", i)
			}
		case parse.LegFreehand, parse.LegGap:
			if len(leg.Path) > 0 {
				return nil, nil, fmt.Errorf("legs[%d] can't have a path", i)
			}
		default:
			return nil, nil, fmt.Errorf(`legs[%d] has an invalid mode, want "paths", "freehand" or "gap"`, i)
		}
		for _, c := range leg.Path {
			if len(c) != 2 {
				return nil, nil, fmt.Errorf("legs[%d] has a position that isn't [lon, lat]", i)
			}
			if _, ok := (pathPoint{Lat: &c[1], Lon: &c[0]}).point(); !ok {
				return nil, nil, fmt.Errorf("legs[%d] has a position off the map", i)
			}
			out.Path = append(out.Path, [2]float64{c[0], c[1]})
		}
		legs = append(legs, out)
	}
	return points, legs, nil
}

// drawnSpan is when a drawing starts and, with an end time, ends, on the clock in loc. No start is
// midnight. An end not later than the start is the next day's; no end is the zero time.
func drawnSpan(date, startTime, endTime string, loc *time.Location) (start, end time.Time, err error) {
	day, err := time.Parse(dateLayout, date)
	if err != nil {
		return time.Time{}, time.Time{}, errors.New(`invalid "date", want YYYY-MM-DD`)
	}
	if startTime == "" {
		startTime = "00:00"
	}
	if start, err = localMoment(day, startTime, loc); err != nil {
		return time.Time{}, time.Time{}, errors.New(`invalid "start_time", want HH:MM`)
	}
	if endTime == "" {
		return start, time.Time{}, nil
	}
	// Compared as typed: a clock change can put a later time on the clock earlier.
	if endTime <= startTime {
		day = day.AddDate(0, 0, 1)
	}
	if end, err = localMoment(day, endTime, loc); err != nil {
		return time.Time{}, time.Time{}, errors.New(`invalid "end_time", want HH:MM`)
	}
	if end.Sub(start) < ingest.MinDrawnSpan {
		end = start.Add(ingest.MinDrawnSpan)
	}
	return start, end, nil
}

// localMoment is hhmm on day's date in loc. A time the clocks skip, midnight in some zones, is the
// moment they went forward: Go may read it as one before the change, the day before.
func localMoment(day time.Time, hhmm string, loc *time.Location) (time.Time, error) {
	clock, err := time.Parse("15:04", hhmm)
	if err != nil || len(hhmm) != 5 { // Go reads "7:30" too, which sorts after "10:00"
		return time.Time{}, errors.New("want HH:MM")
	}
	want := time.Date(day.Year(), day.Month(), day.Day(), clock.Hour(), clock.Minute(), 0, 0, time.UTC)
	t := time.Date(day.Year(), day.Month(), day.Day(), clock.Hour(), clock.Minute(), 0, 0, loc)
	got := time.Date(t.Year(), t.Month(), t.Day(), t.Hour(), t.Minute(), 0, 0, time.UTC)
	from, to := t.ZoneBounds()
	switch {
	case got.Before(want):
		return to, nil
	case got.After(want):
		return from, nil
	}
	return t, nil
}

// drawnTimeError is the message key for a drawing dated outside firstDrawnYear to today, or
// starting or ending (zero for no end typed) after now; "" when its times are fine.
func drawnTimeError(date string, start, end, now time.Time) string {
	switch {
	case date < fmt.Sprintf("%d-01-01", firstDrawnYear), date > now.In(start.Location()).Format(dateLayout):
		return "error.drawn_date"
	case start.After(now):
		return "error.drawn_start_ahead"
	case end.After(now):
		return "error.drawn_end_ahead"
	}
	return ""
}

// handleDrawnTrack serves `POST /v2/tracks/drawn` (docs/SPEC.md FR-3.8): it checks the drawing and
// enqueues it as an `ingest` job with the drawing as its original (parse.Drawing), like any upload.
// The start's zone is looked up here, since the times typed mean nothing without it.
func (s *Server) handleDrawnTrack(w http.ResponseWriter, r *http.Request) {
	if limited(w, r, s.drawnTrackLimiter, "error.drawn_track_rate_limit") {
		return
	}
	r.Body = http.MaxBytesReader(w, r.Body, maxDrawnBodyBytes)
	var req drawnTrackRequest
	if err := decodeJSON(r.Body, &req); err != nil {
		writeAPIError(w, bodyError(err, "invalid request body"), http.StatusBadRequest)
		return
	}
	// It names the drawing's notification too, so a request sent again adds none.
	if !batchPattern.MatchString(req.ExternalID) {
		writeAPIError(w, `invalid "external_id", want 1 to 64 letters, digits, "_" or "-"`, http.StatusBadRequest)
		return
	}
	req.TrackType, req.Name = strings.TrimSpace(req.TrackType), strings.TrimSpace(req.Name)
	switch {
	case req.TrackType == "":
		httpErrorT(w, r, http.StatusBadRequest, "error.track_type_required")
		return
	case utf8.RuneCountInString(req.TrackType) > maxTrackTypeLen:
		httpErrorT(w, r, http.StatusBadRequest, "error.track_type_too_long", "max", maxTrackTypeLen)
		return
	case utf8.RuneCountInString(req.Name) > maxTrackNameLen:
		httpErrorT(w, r, http.StatusBadRequest, "error.track_name_too_long", "max", maxTrackNameLen)
		return
	case strings.ContainsRune(req.TrackType+req.Name, 0): // Postgres's text can't hold it
		httpErrorT(w, r, http.StatusBadRequest, "error.sync_text_nul")
		return
	}
	points, legs, err := req.drawingOf()
	if errors.Is(err, errTooManyDrawnPoints) {
		httpErrorT(w, r, http.StatusBadRequest, "error.drawn_too_many_points")
		return
	}
	if err != nil {
		writeAPIError(w, err.Error(), http.StatusBadRequest)
		return
	}

	ctx := r.Context()
	userID := userIDFromContext(ctx)
	fail := func(what string, err error) {
		if clientGone(w, r) {
			return
		}
		s.log.Error("drawn track: "+what+" failed", "err", err)
		httpErrorT(w, r, http.StatusInternalServerError, "error.internal")
	}
	done, err := ingest.Processed(ctx, s.pool, userID, drawnSource, req.ExternalID)
	if err != nil {
		fail("dedupe check", err)
		return
	}
	if done {
		writeJSON(w, http.StatusOK, drawnTrackResponse{Status: "already_processed", ExternalID: req.ExternalID})
		return
	}
	var zone string
	if err := s.pool.QueryRow(ctx, `SELECT `+geo.TimezoneAtSQL("$1::float8", "$2::float8", "$3"),
		points[0].Lon, points[0].Lat, userID).Scan(&zone); err != nil {
		fail("timezone lookup", err)
		return
	}
	d := parse.Drawing{TrackType: req.TrackType, Name: req.Name, Timezone: zone, Points: points, Legs: legs}
	d.StartAssumed = req.StartTime == ""
	start, end, err := drawnSpan(req.Date, req.StartTime, req.EndTime, zoneinfo.LoadOr(zone, time.UTC))
	if err != nil {
		writeAPIError(w, err.Error(), http.StatusBadRequest)
		return
	}
	if key := drawnTimeError(req.Date, start, end, time.Now()); key != "" {
		// As text: a number would read "1,900".
		httpErrorT(w, r, http.StatusBadRequest, key, "year", strconv.Itoa(firstDrawnYear))
		return
	}
	if end.IsZero() {
		end, d.EndEstimated = ingest.EstimatedEnd(start, d.Meters(), d.TrackType), true
	}
	// UTC, since JSON drops the seconds of an old zone's offset (Bogotá's was -04:56:16).
	d.StartedAt, d.EndedAt = start.UTC(), end.UTC()

	act := d.Track()
	if !parse.HasLine(act.Points) {
		httpErrorT(w, r, http.StatusBadRequest, "error.drawn_no_line")
		return
	}
	if err := ingest.Check(act); err != nil {
		code := s.refused(err, drawnSource)
		writeError(w, http.StatusUnprocessableEntity, refusalCode(err, code), refusalMessage(i18n.Get(requestLang(r)), err, code))
		return
	}
	data, err := json.Marshal(d)
	if err != nil {
		fail("marshal", err)
		return
	}
	if s.refuseOverLimit(w, r, userID, int64(len(data))) {
		return
	}
	res, err := s.enqueueNotified(ctx, userID, pick{batch: req.ExternalID}, []ingest.RawItem{{
		Source: drawnSource, Filename: req.ExternalID + parse.DrawingExt, Ext: parse.DrawingExt, Data: data, ExternalID: req.ExternalID,
	}})
	if err != nil {
		fail("enqueue", err)
		return
	}
	if res[0].AlreadyProcessed {
		writeJSON(w, http.StatusOK, drawnTrackResponse{Status: "already_processed", ExternalID: req.ExternalID})
		return
	}
	writeJSON(w, http.StatusAccepted, drawnTrackResponse{Status: "enqueued", ExternalID: req.ExternalID})
}
