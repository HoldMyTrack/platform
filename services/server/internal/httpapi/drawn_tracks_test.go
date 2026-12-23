package httpapi

import (
	"encoding/json"
	"errors"
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/parse"
)

func TestDrawnSpan(t *testing.T) {
	ny, err := time.LoadLocation("America/New_York")
	if err != nil {
		t.Fatal(err)
	}
	at := func(y int, m time.Month, d, h, min int) time.Time { return time.Date(y, m, d, h, min, 0, 0, ny) }
	for name, tc := range map[string]struct {
		date, start, end   string
		wantStart, wantEnd time.Time
	}{
		"no times":            {"2009-07-04", "", "", at(2009, 7, 4, 0, 0), time.Time{}},
		"both":                {"2009-07-04", "07:30", "10:00", at(2009, 7, 4, 7, 30), at(2009, 7, 4, 10, 0)},
		"end alone":           {"2009-07-04", "", "10:00", at(2009, 7, 4, 0, 0), at(2009, 7, 4, 10, 0)},
		"past midnight":       {"2009-07-04", "22:00", "01:15", at(2009, 7, 4, 22, 0), at(2009, 7, 5, 1, 15)},
		"the same time":       {"2009-07-04", "08:00", "08:00", at(2009, 7, 4, 8, 0), at(2009, 7, 5, 8, 0)},
		"over a clock change": {"2026-03-08", "01:00", "04:00", at(2026, 3, 8, 1, 0), at(2026, 3, 8, 4, 0)},
	} {
		start, end, err := drawnSpan(tc.date, tc.start, tc.end, ny)
		if err != nil || !start.Equal(tc.wantStart) || !end.Equal(tc.wantEnd) {
			t.Errorf("%s: %v to %v, %v; want %v to %v", name, start, end, err, tc.wantStart, tc.wantEnd)
		}
	}
	for _, bad := range [][3]string{{"", "", ""}, {"04.07.2009", "", ""}, {"2009-02-30", "", ""}, {"2009-07-04", "7:30", ""}, {"2009-07-04", "25:00", ""}, {"2009-07-04", "07:30", "9:00"}} {
		if _, _, err := drawnSpan(bad[0], bad[1], bad[2], ny); err == nil {
			t.Errorf("%v: no error", bad)
		}
	}
	// A time the clocks skip still ends after it starts.
	if start, end, err := drawnSpan("2026-03-08", "01:59", "02:10", ny); err != nil || !end.After(start) {
		t.Errorf("into the skipped hour: %v to %v, %v", start, end, err)
	}
}

// A time the clocks skip is the moment they went forward, never the day before; the drawing's own
// JSON keeps an old zone's odd offset to the second.
func TestDrawnSpanInAwkwardZones(t *testing.T) {
	for _, tc := range []struct{ zone, date, start, want string }{
		{"America/Sao_Paulo", "2009-10-18", "", "2009-10-18 01:00:00"},
		{"America/Santiago", "2012-09-02", "", "2012-09-02 01:00:00"},
		{"America/Havana", "2010-03-14", "", "2010-03-14 01:00:00"},
		{"America/New_York", "2026-03-08", "02:30", "2026-03-08 03:00:00"},
		{"Europe/Berlin", "2026-03-29", "02:30", "2026-03-29 03:00:00"},
		{"America/Bogota", "1910-05-05", "", "1910-05-05 00:00:00"},
		{"Africa/Monrovia", "1960-05-05", "07:00", "1960-05-05 07:00:00"},
	} {
		loc, err := time.LoadLocation(tc.zone)
		if err != nil {
			t.Fatal(err)
		}
		start, _, err := drawnSpan(tc.date, tc.start, "", loc)
		if err != nil {
			t.Errorf("%s: %v", tc.zone, err)
			continue
		}
		data, err := json.Marshal(parse.Drawing{StartedAt: start.UTC()})
		if err != nil {
			t.Fatal(err)
		}
		var kept parse.Drawing
		if err := json.Unmarshal(data, &kept); err != nil {
			t.Fatal(err)
		}
		if got := kept.StartedAt.In(loc).Format("2006-01-02 15:04:05"); got != tc.want {
			t.Errorf("%s: %s %q starts at %s, want %s", tc.zone, tc.date, tc.start, got, tc.want)
		}
	}
}

func TestDrawnTimeError(t *testing.T) {
	now := time.Date(2026, 12, 23, 12, 0, 0, 0, time.UTC)
	hour := func(h int) time.Time { return time.Date(2026, 12, 23, h, 0, 0, 0, time.UTC) }
	for _, tc := range []struct {
		date       string
		start, end time.Time
		want       string
	}{
		{"2026-12-23", hour(12), time.Time{}, ""},
		{"2026-12-23", hour(9), hour(11), ""},
		{"2026-12-23", hour(19), time.Time{}, "error.drawn_start_ahead"},
		{"2026-12-23", hour(9), hour(23), "error.drawn_end_ahead"},
		{"2026-12-24", hour(24), time.Time{}, "error.drawn_date"},
		{"1900-01-01", time.Date(1900, 1, 1, 0, 0, 0, 0, time.UTC), time.Time{}, ""},
		{"1899-12-31", time.Date(1899, 12, 31, 0, 0, 0, 0, time.UTC), time.Time{}, "error.drawn_date"},
	} {
		if got := drawnTimeError(tc.date, tc.start, tc.end, now); got != tc.want {
			t.Errorf("%s, %v to %v: %q, want %q", tc.date, tc.start, tc.end, got, tc.want)
		}
	}
}

func TestDrawingOf(t *testing.T) {
	p := func(lat, lon float64) pathPoint { return pathPoint{Lat: &lat, Lon: &lon} }
	two := []pathPoint{p(50, 10), p(50, 10.1)}
	path := [][]float64{{10, 50}, {10.1, 50}}
	good := drawnTrackRequest{Points: two, Legs: []drawnLegReq{{Mode: parse.LegPaths, Path: path}}}
	points, legs, err := good.drawingOf()
	if err != nil || len(points) != 2 || len(legs) != 1 || legs[0].Path[1] != [2]float64{10.1, 50} {
		t.Errorf("%v %v %v", points, legs, err)
	}
	for name, bad := range map[string]drawnTrackRequest{
		"one point":           {Points: two[:1]},
		"no legs":             {Points: two},
		"no lon":              {Points: []pathPoint{two[0], {Lat: two[0].Lat}}, Legs: []drawnLegReq{{Mode: parse.LegFreehand}}},
		"unknown mode":        {Points: two, Legs: []drawnLegReq{{Mode: "rail"}}},
		"paths with no path":  {Points: two, Legs: []drawnLegReq{{Mode: parse.LegPaths}}},
		"freehand with one":   {Points: two, Legs: []drawnLegReq{{Mode: parse.LegFreehand, Path: path}}},
		"gap with one":        {Points: two, Legs: []drawnLegReq{{Mode: parse.LegGap, Path: path}}},
		"a path off the map":  {Points: two, Legs: []drawnLegReq{{Mode: parse.LegPaths, Path: [][]float64{{10, 50}, {10, 95}}}}},
		"a position of three": {Points: two, Legs: []drawnLegReq{{Mode: parse.LegPaths, Path: [][]float64{{10, 50}, {10, 50, 3}}}}},
	} {
		if _, _, err := bad.drawingOf(); err == nil || errors.Is(err, errTooManyDrawnPoints) {
			t.Errorf("%s: %v", name, err)
		}
	}
	long := drawnTrackRequest{Points: two, Legs: []drawnLegReq{{Mode: parse.LegPaths, Path: make([][]float64, maxDrawnRoutePoints)}}}
	if _, _, err := long.drawingOf(); !errors.Is(err, errTooManyDrawnPoints) {
		t.Errorf("too long a path: %v", err)
	}
}
