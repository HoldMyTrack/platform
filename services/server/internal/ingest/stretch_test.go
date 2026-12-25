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

// Break removes what lies strictly between its ends, and the later end starts a stretch.
func TestRouteEditBreak(t *testing.T) {
	t0 := time.Date(2026, 9, 1, 8, 0, 0, 0, time.UTC)
	points := make([]parse.Point, 6)
	for i := range points {
		points[i] = pt(52+float64(i)*0.0001, 13.0, t0.Add(time.Duration(i)*time.Second))
	}
	ms := func(i int) int64 { return points[i].Time.UnixMilli() }
	kept := RouteEdit{Break: [][2]int64{{ms(1), ms(4)}}}.Apply(points)
	if len(kept) != 4 || kept[1].Time != points[1].Time || kept[2].Time != points[4].Time {
		t.Fatalf("kept %+v, want points 0, 1, 4, 5", kept)
	}
	if got := lens(parse.Stretches(kept)); len(got) != 2 || got[0] != 2 || got[1] != 2 {
		t.Errorf("stretches %v, want [2 2]", got)
	}
	// Knobs on neighbours remove nothing and still break.
	kept = RouteEdit{Break: [][2]int64{{ms(2), ms(3)}}}.Apply(points)
	if len(kept) != 6 || !kept[3].Break {
		t.Errorf("neighbouring knobs: %+v, want all six with a gap before point 3", kept)
	}
	// Its later end deleted, the next point starts the stretch.
	kept = RouteEdit{Break: [][2]int64{{ms(1), ms(3)}}, Drop: []int64{ms(3)}}.Apply(points)
	if len(kept) != 4 || !kept[2].Break || kept[2].Time != points[4].Time {
		t.Errorf("end deleted: %+v, want the gap before point 4", kept)
	}
	if err := (RouteEdit{Break: [][2]int64{{ms(2), ms(2)}}}).Validate(); err == nil {
		t.Error("a break on one point must be refused")
	}
}

// An added point lands in time order, at its neighbours' elevation for its moment.
func TestRouteEditAdd(t *testing.T) {
	t0 := time.Date(2026, 9, 1, 8, 0, 0, 0, time.UTC)
	elevation := func(m float32) *float32 { return &m }
	a, b := pt(52.0, 13.0, t0), pt(52.001, 13.0, t0.Add(10*time.Second))
	a.Elevation, b.Elevation = elevation(100), elevation(120)
	c := pt(52.002, 13.0, t0.Add(20*time.Second))
	added := t0.Add(5 * time.Second).UnixMilli()
	kept := RouteEdit{Add: map[int64][2]float64{added: {13.001, 52.0005}}}.Apply([]parse.Point{a, b, c})
	if len(kept) != 4 || kept[1].Time.UnixMilli() != added || kept[1].Lon != 13.001 {
		t.Fatalf("kept %+v, want the added point second", kept)
	}
	if kept[1].Elevation == nil || *kept[1].Elevation != 110 {
		t.Errorf("elevation %v, want 110 halfway between", kept[1].Elevation)
	}
	// Past the last point it has one neighbour, so no elevation.
	late := t0.Add(30 * time.Second).UnixMilli()
	kept = RouteEdit{Add: map[int64][2]float64{late: {13, 52.003}}}.Apply([]parse.Point{a, b, c})
	if len(kept) != 4 || kept[3].Elevation != nil {
		t.Errorf("kept %+v, want it last with no elevation", kept)
	}
	// It moves and deletes like any other.
	kept = RouteEdit{Add: map[int64][2]float64{added: {13.001, 52.0005}}, Drop: []int64{added}}.Apply([]parse.Point{a, b, c})
	if len(kept) != 3 {
		t.Errorf("deleted: %d points, want 3", len(kept))
	}
	if err := (RouteEdit{Add: map[int64][2]float64{added: {600, 0}}}).Validate(); err == nil {
		t.Error("an added point off the map must be refused")
	}
}

func lens(stretches [][]parse.Point) []int {
	out := make([]int, len(stretches))
	for i, s := range stretches {
		out[i] = len(s)
	}
	return out
}

// A split piece takes only the points added inside its own range: the other piece's would
// otherwise join it at an end.
func TestRouteEditForPiece(t *testing.T) {
	t0 := time.Date(2026, 9, 1, 8, 0, 0, 0, time.UTC)
	points := make([]parse.Point, 6)
	for i := range points {
		points[i] = pt(52+float64(i)*0.0001, 13.0, t0.Add(time.Duration(i)*10*time.Second))
	}
	at := points[3].Time.UnixMilli()
	early, late := points[1].Time.UnixMilli()+5000, points[4].Time.UnixMilli()+5000
	edit := RouteEdit{Add: map[int64][2]float64{early: {13.001, 52.0001}, late: {13.001, 52.0004}}}
	for _, c := range []struct {
		side SplitRange
		want int64
	}{{SplitRange{To: &at}, early}, {SplitRange{From: &at}, late}} {
		own := c.side.Apply(points, nil)
		kept := edit.ForPiece(c.side, own).Apply(own)
		if len(kept) != len(own)+1 {
			t.Fatalf("piece %+v kept %d points, want its %d and its own added one", c.side, len(kept), len(own))
		}
		found := false
		for _, p := range kept {
			found = found || p.Time.UnixMilli() == c.want
		}
		if !found {
			t.Errorf("piece %+v lost its added point", c.side)
		}
	}
	if len(edit.Add) != 2 {
		t.Error("ForPiece must not change the edit it is called on")
	}
}
