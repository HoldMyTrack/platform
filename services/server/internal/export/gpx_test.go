package export

import (
	"bytes"
	"reflect"
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/parse"
)

func TestSlug(t *testing.T) {
	for in, want := range map[string]string{
		"Morning Run":         "Morning Run",
		"  Lake / Loop #2!  ": "Lake Loop 2",
		"Прогулка у озера":    "Прогулка у озера",
		"???":                 "Track",
		"":                    "Track",
	} {
		if got := Slug(in); got != want {
			t.Errorf("Slug(%q) = %q, want %q", in, got, want)
		}
	}
}

// A written GPX must parse back to its name, description, type and exactly the points it was written from, or a re-ingest
// would drift from what the owner sees.
func TestWriteGPXRoundTrip(t *testing.T) {
	ele := float32(187.4)
	t0 := time.Date(2026, 9, 26, 14, 3, 7, 250_000_000, time.UTC)
	points := []parse.Point{
		{Lat: 41.3213457891234, Lon: -81.6123456789012, Elevation: &ele, Time: t0},
		{Lat: 41.32141, Lon: -81.61229, Time: t0.Add(time.Second)},
	}
	var buf bytes.Buffer
	in := GPXTrack{Name: "Klippern <loop>", Description: "Snow & ice\nall day", Type: "hiking & walking", Points: points}
	if err := WriteGPX(&buf, in); err != nil {
		t.Fatal(err)
	}
	act, err := parse.ParseGPX(&buf)
	if err != nil {
		t.Fatal(err)
	}
	if act.Name != in.Name || act.Description != in.Description || act.TrackType != in.Type {
		t.Errorf("got %q, %q, %q", act.Name, act.Description, act.TrackType)
	}

	if !reflect.DeepEqual(act.Points, points) {
		t.Fatalf("got %+v, want %+v", act.Points, points)
	}
}

// Each stretch is a segment of its own, and reads back as one.
// A track with no name or description writes neither, so it reads back with none.
func TestWriteGPXWithoutNameOrDescription(t *testing.T) {
	t0 := time.Date(2026, 9, 26, 14, 0, 0, 0, time.UTC)
	var buf bytes.Buffer
	if err := WriteGPX(&buf, GPXTrack{Type: "walking", Points: []parse.Point{{Lat: 41, Lon: -81, Time: t0}}}); err != nil {
		t.Fatal(err)
	}
	if bytes.Contains(buf.Bytes(), []byte("<name>")) || bytes.Contains(buf.Bytes(), []byte("<desc>")) {
		t.Errorf("wrote an empty name or description:\n%s", buf.String())
	}
}

func TestWriteGPXSegmentPerStretch(t *testing.T) {
	t0 := time.Date(2026, 9, 26, 14, 0, 0, 0, time.UTC)
	points := []parse.Point{
		{Lat: 41, Lon: -81, Time: t0},
		{Lat: 41.001, Lon: -81, Time: t0.Add(time.Second)},
		{Lat: 42, Lon: -81, Time: t0.Add(time.Hour), Break: true},
		{Lat: 42.001, Lon: -81, Time: t0.Add(time.Hour + time.Second)},
	}
	var buf bytes.Buffer
	if err := WriteGPX(&buf, GPXTrack{Type: "cycling", Points: points}); err != nil {
		t.Fatal(err)
	}
	if n := bytes.Count(buf.Bytes(), []byte("<trkseg>")); n != 2 {
		t.Errorf("%d segments, want 2:\n%s", n, buf.String())
	}
	act, err := parse.ParseGPX(&buf)
	if err != nil {
		t.Fatal(err)
	}
	for i, p := range act.Points {
		if p.Break != (i == 2) {
			t.Errorf("point %d Break = %v", i, p.Break)
		}
	}
}

// A planned route has no times, and a made-up one would say somebody was there.
func TestWriteGPXWithoutTimes(t *testing.T) {
	var buf bytes.Buffer
	if err := WriteGPX(&buf, GPXTrack{Name: "Lake loop", Type: "hiking", Points: []parse.Point{{Lat: 41, Lon: -81}, {Lat: 41.001, Lon: -81}}}); err != nil {
		t.Fatal(err)
	}
	if bytes.Contains(buf.Bytes(), []byte("<time>")) || bytes.Count(buf.Bytes(), []byte("<trkpt ")) != 2 {
		t.Errorf("wrote:\n%s", buf.String())
	}
}

func TestUniqueNameIgnoresCase(t *testing.T) {
	taken := map[string]bool{}
	for _, c := range [][2]string{{"Lake loop", "Lake loop"}, {"Lake Loop", "Lake Loop 2"}, {"LAKE LOOP", "LAKE LOOP 3"}, {"Ridge", "Ridge"}} {
		if got := UniqueName(taken, c[0]); got != c[1] {
			t.Errorf("UniqueName(%q) = %q, want %q", c[0], got, c[1])
		}
	}
}
