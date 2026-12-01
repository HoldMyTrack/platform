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

// A written GPX must parse back to exactly the points it was written from, or a re-ingest
// would drift from what the owner sees.
func TestWriteGPXRoundTrip(t *testing.T) {
	ele := float32(187.4)
	t0 := time.Date(2026, 9, 26, 14, 3, 7, 250_000_000, time.UTC)
	points := []parse.Point{
		{Lat: 41.3213457891234, Lon: -81.6123456789012, Elevation: &ele, Time: t0},
		{Lat: 41.32141, Lon: -81.61229, Time: t0.Add(time.Second)},
	}
	var buf bytes.Buffer
	if err := WriteGPX(&buf, "hiking & walking", points); err != nil {
		t.Fatal(err)
	}
	act, err := parse.ParseGPX(&buf)
	if err != nil {
		t.Fatal(err)
	}
	if act.TrackType != "hiking & walking" {
		t.Errorf("type = %q", act.TrackType)
	}
	if !reflect.DeepEqual(act.Points, points) {
		t.Fatalf("got %+v, want %+v", act.Points, points)
	}
}

// Each stretch is a segment of its own, and reads back as one.
func TestWriteGPXSegmentPerStretch(t *testing.T) {
	t0 := time.Date(2026, 9, 26, 14, 0, 0, 0, time.UTC)
	points := []parse.Point{
		{Lat: 41, Lon: -81, Time: t0},
		{Lat: 41.001, Lon: -81, Time: t0.Add(time.Second)},
		{Lat: 42, Lon: -81, Time: t0.Add(time.Hour), Break: true},
		{Lat: 42.001, Lon: -81, Time: t0.Add(time.Hour + time.Second)},
	}
	var buf bytes.Buffer
	if err := WriteGPX(&buf, "cycling", points); err != nil {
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
