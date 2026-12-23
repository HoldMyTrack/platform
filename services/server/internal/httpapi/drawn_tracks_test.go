package httpapi

import (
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

func TestEstimatedEnd(t *testing.T) {
	start := time.Date(2009, 7, 4, 0, 0, 0, 0, time.UTC)
	if got := estimatedEnd(start, 9000, "walking"); !got.Equal(start.Add(2 * time.Hour)) {
		t.Errorf("9 km on foot ends at %v", got)
	}
	if walk, drive := estimatedEnd(start, 9000, "walking"), estimatedEnd(start, 9000, "driving"); !drive.Before(walk) {
		t.Errorf("a drive takes until %v, a walk %v", drive, walk)
	}
	if got := estimatedEnd(start, 1, "walking"); !got.Equal(start.Add(minDrawnSpan)) {
		t.Errorf("1 m ends at %v", got)
	}
}

func TestDrawnDateAllowed(t *testing.T) {
	now := time.Date(2026, 12, 23, 12, 0, 0, 0, time.UTC)
	for _, tc := range []struct {
		start time.Time
		want  bool
	}{
		{now, true},
		{now.Add(time.Minute), false},
		{time.Date(1900, 1, 1, 0, 0, 0, 0, time.UTC), true},
		{time.Date(1899, 12, 31, 0, 0, 0, 0, time.UTC), false},
	} {
		if got := drawnDateAllowed(tc.start, now); got != tc.want {
			t.Errorf("%v: %v", tc.start, got)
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
