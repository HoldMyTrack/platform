package ingest

import (
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/fog"
	"github.com/HoldMyTrack/platform/services/server/internal/parse"
	"github.com/HoldMyTrack/platform/services/server/internal/tilemath"
)

// A ride with a train in the middle: across the Break only elapsed time counts (ADR-0050).
func TestMetricsAcrossABreak(t *testing.T) {
	t0 := time.Date(2026, 9, 1, 8, 0, 0, 0, time.UTC)
	elevation := func(m float32) *float32 { return &m }
	before := pt(52.0001, 13.0, t0.Add(5*time.Second))
	before.Elevation = elevation(100)
	// 20 minutes later and ~1.1 km on, which would read as moving.
	after := pt(52.0101, 13.0, t0.Add(20*time.Minute))
	after.Elevation = elevation(150)
	after.Break = true
	points := []parse.Point{pt(52.0, 13.0, t0), before, after, pt(52.0102, 13.0, t0.Add(20*time.Minute+5*time.Second))}

	m := computeMetrics(points)
	if m.durationS != 1205 {
		t.Errorf("duration = %d, want the full elapsed 1205 s", m.durationS)
	}
	if m.movingS != 10 {
		t.Errorf("moving = %d, want only the two 5 s segments", m.movingS)
	}
	if m.distanceM < 22 || m.distanceM > 23 {
		t.Errorf("distance = %.1f m, want the two segments alone (~22.2 m)", m.distanceM)
	}
	if m.elevationGainM != 0 {
		t.Errorf("elevation gain = %.1f m, want none across the gap", m.elevationGainM)
	}
	points[2].Break = false
	if joined := computeMetrics(points); joined.distanceM < 1000 || joined.movingS != 1205 {
		t.Errorf("joined: distance %.0f m, moving %d s", joined.distanceM, joined.movingS)
	}
}

// The gap between two stretches far apart covers no tile on the way.
func TestTouchedTilesSkipTheGap(t *testing.T) {
	t0 := time.Date(2026, 9, 1, 8, 0, 0, 0, time.UTC)
	far := pt(52.0, 14.0, t0.Add(time.Hour))
	far.Break = true
	points := []parse.Point{pt(52.0, 13.0, t0), pt(52.0001, 13.0, t0.Add(5*time.Second)), far, pt(52.0001, 14.0, t0.Add(time.Hour+5*time.Second))}
	gapped, err := computeTouchedTiles(points, FogZoom)
	if err != nil {
		t.Fatal(err)
	}
	points[2].Break = false
	joined, err := computeTouchedTiles(points, FogZoom)
	if err != nil {
		t.Fatal(err)
	}
	if len(gapped) > 8 || len(joined) < 28 {
		t.Errorf("tiles: %d with the gap, %d joined; want a handful, then the 68 km line's 28 columns and more", len(gapped), len(joined))
	}
}

// A one-point stretch still clears where it stands.
func TestTouchedTilesOfAOnePointStretch(t *testing.T) {
	t0 := time.Date(2026, 9, 1, 8, 0, 0, 0, time.UTC)
	lone := pt(52.0, 14.0, t0.Add(time.Hour))
	lone.Break = true
	back := pt(52.0, 13.0, t0.Add(2*time.Hour))
	back.Break = true
	tiles, err := computeTouchedTiles([]parse.Point{pt(52.0, 13.0, t0), pt(52.0001, 13.0, t0.Add(time.Second)), lone, back}, FogZoom)
	if err != nil {
		t.Fatal(err)
	}
	set := touchedTileSet(tiles)
	wx, wy := tilemath.WorldPixel(14.0, 52.0, FogZoom, fog.TileSize)
	if !set[[2]int{int(wx / fog.TileSize), int(wy / fog.TileSize)}] {
		t.Errorf("tiles %v miss the lone point's", tiles)
	}
}

// Removing the first point after a pause leaves the pause before the next one kept.
func TestRouteEditKeepsABreak(t *testing.T) {
	t0 := time.Date(2026, 9, 1, 8, 0, 0, 0, time.UTC)
	after := pt(52.01, 13.0, t0.Add(time.Hour))
	after.Break = true
	points := []parse.Point{pt(52.0, 13.0, t0), pt(52.0001, 13.0, t0.Add(time.Second)), after, pt(52.0101, 13.0, t0.Add(time.Hour+time.Second)), pt(52.0102, 13.0, t0.Add(time.Hour+2*time.Second))}
	edit := RouteEdit{Drop: []int64{after.Time.UnixMilli()}}
	kept := edit.Apply(points)
	if len(kept) != 4 || !kept[2].Break {
		t.Fatalf("kept %+v, want the Break on the point after the deleted one", kept)
	}
}
