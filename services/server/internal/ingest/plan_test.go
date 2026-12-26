package ingest

import (
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/parse"
)

func TestSimplifyInChunksKeepsWithinTolerance(t *testing.T) {
	// Straight, with a corner off the chunks' edges, over several chunks.
	const n, corner = 3*planChunk + 7, planChunk + 123
	var points []parse.Point
	for i := range n {
		p := parse.Point{Lon: float64(i) * 1e-4}
		if i > corner {
			p = parse.Point{Lon: corner * 1e-4, Lat: float64(i-corner) * 1e-4}
		}
		points = append(points, p)
	}
	out := simplifyInChunks(points, simplifyToleranceDeg)
	if out[0] != points[0] || out[len(out)-1] != points[n-1] {
		t.Error("an end moved")
	}
	if len(out) > 6 { // both ends, the corner and the chunks' edges
		t.Errorf("%d points left of two straight lines", len(out))
	}
	for _, p := range points {
		near := false
		for i := 1; i < len(out) && !near; i++ {
			near = degreesFromSegment(p, out[i-1], out[i]) <= simplifyToleranceDeg
		}
		if !near {
			t.Fatalf("%+v is off the simplified line", p)
		}
	}
}

// The largest drawing, in the shape Douglas–Peucker is slowest on: whole, it takes minutes.
func TestPlanRouteOfAZigzagIsQuick(t *testing.T) {
	d := parse.Drawing{}
	for i := range 50_000 {
		d.Points = append(d.Points, parse.DrawnPoint{Lon: float64(i) * 1e-3, Lat: float64(i%2) * (1 + float64(i)*1e-5)})
		if i > 0 {
			d.Legs = append(d.Legs, parse.DrawnLeg{Mode: parse.LegFreehand})
		}
	}
	start := time.Now()
	lons, _, _, _ := PlanRoute(d)
	if took := time.Since(start); took > 5*time.Second {
		t.Errorf("took %s", took)
	}
	if len(lons) != len(d.Points) {
		t.Errorf("%d points, want every corner", len(lons))
	}
}

func TestPlanRouteLeavesOutAPointAlone(t *testing.T) {
	d := parse.Drawing{
		Points: []parse.DrawnPoint{{Lon: 10}, {Lon: 10.01}, {Lon: 10.02}},
		Legs:   []parse.DrawnLeg{{Mode: parse.LegFreehand}, {Mode: parse.LegGap}},
	}
	if lons, _, _, _ := PlanRoute(d); len(lons) != 2 {
		t.Errorf("route %v, want the first two points", lons)
	}
}
