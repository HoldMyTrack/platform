package parse

import (
	"bytes"
	"encoding/json"
	"testing"
	"time"
)

var drawnStart = time.Date(2009, 7, 4, 7, 0, 0, 0, time.UTC)

func drawing(d time.Duration, points []DrawnPoint, legs ...DrawnLeg) Drawing {
	return Drawing{TrackType: "walking", Name: "Old walk", Timezone: "UTC", StartedAt: drawnStart, EndedAt: drawnStart.Add(d), Points: points, Legs: legs}
}

// A path's line is part of the route, a position repeating the one before it isn't, and a gap
// breaks it.
func TestDrawingRoute(t *testing.T) {
	d := drawing(time.Hour,
		[]DrawnPoint{{50, 10}, {50, 10.02}, {50, 10.03}, {50, 10.04}},
		DrawnLeg{Mode: LegPaths, Path: [][2]float64{{10, 50}, {10.01, 50.001}, {10.02, 50}}},
		DrawnLeg{Mode: LegGap},
		DrawnLeg{Mode: LegFreehand},
	)
	got := d.Track()
	want := []Point{{Lat: 50, Lon: 10}, {Lat: 50.001, Lon: 10.01}, {Lat: 50, Lon: 10.02}, {Lat: 50, Lon: 10.03, Break: true}, {Lat: 50, Lon: 10.04}}
	if len(got.Points) != len(want) {
		t.Fatalf("%d points, want %d: %+v", len(got.Points), len(want), got.Points)
	}
	for i, p := range got.Points {
		if p.Lat != want[i].Lat || p.Lon != want[i].Lon || p.Break != want[i].Break || p.Elevation != nil {
			t.Errorf("point %d: %+v, want %+v with no elevation", i, p, want[i])
		}
	}
	if !got.Drawn || got.EndEstimated || got.TrackType != "walking" || got.Name != "Old walk" {
		t.Errorf("track %+v", got)
	}
}

// The times run from the start to the end by distance: a third of the way there, a third of the
// time has gone.
func TestDrawingTimes(t *testing.T) {
	d := drawing(time.Hour, []DrawnPoint{{0, 0}, {0, 0.01}, {0, 0.03}}, DrawnLeg{Mode: LegFreehand}, DrawnLeg{Mode: LegFreehand})
	points := d.Track().Points
	if !points[0].Time.Equal(drawnStart) || !points[2].Time.Equal(drawnStart.Add(time.Hour)) {
		t.Errorf("runs %v to %v", points[0].Time, points[2].Time)
	}
	if off := points[1].Time.Sub(drawnStart.Add(20 * time.Minute)).Abs(); off > 2*time.Millisecond {
		t.Errorf("a third of the way at %v", points[1].Time)
	}
}

// Every point has a millisecond of its own, however close together the points are and even
// across a gap that goes nowhere, and the last still ends on time.
func TestDrawingTimesAreDistinct(t *testing.T) {
	points := []DrawnPoint{{50, 10}}
	var legs []DrawnLeg
	for i := 1; i < 1000; i++ {
		points = append(points, DrawnPoint{50, 10 + float64(i)*1e-9})
		legs = append(legs, DrawnLeg{Mode: LegFreehand})
	}
	points = append(points, points[len(points)-1], DrawnPoint{51, 10})
	legs = append(legs, DrawnLeg{Mode: LegGap}, DrawnLeg{Mode: LegFreehand})
	got := drawing(time.Minute, points, legs...).Track().Points
	if len(got) != len(points) {
		t.Fatalf("%d points, want %d", len(got), len(points))
	}
	for i := 1; i < len(got); i++ {
		if got[i].Time.UnixMilli() <= got[i-1].Time.UnixMilli() {
			t.Fatalf("point %d at %v, not after %v", i, got[i].Time, got[i-1].Time)
		}
	}
	if end := got[len(got)-1].Time; !end.Equal(drawnStart.Add(time.Minute)) {
		t.Errorf("ends at %v", end)
	}
}

func TestDrawingReadsBack(t *testing.T) {
	d := drawing(time.Hour, []DrawnPoint{{50, 10}, {50, 10.02}}, DrawnLeg{Mode: LegFreehand})
	d.EndEstimated = true
	data, err := json.Marshal(d)
	if err != nil {
		t.Fatal(err)
	}
	got, err := ByExtensionUpTo("a1"+DrawingExt, bytes.NewReader(data), MaxPoints)
	if err != nil {
		t.Fatal(err)
	}
	if !got.Drawn || !got.EndEstimated || len(got.Points) != 2 || !got.Points[1].Time.Equal(drawnStart.Add(time.Hour)) {
		t.Errorf("read back %+v", got)
	}
	if one := (Drawing{Points: []DrawnPoint{{1, 1}}}).Track(); len(one.Points) != 1 {
		t.Errorf("one point: %+v", one.Points)
	}
	if none := (Drawing{}).Track(); len(none.Points) != 0 {
		t.Errorf("no points: %+v", none.Points)
	}
}
