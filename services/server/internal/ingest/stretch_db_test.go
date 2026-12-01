package ingest

import (
	"context"
	"os"
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/db"
	"github.com/HoldMyTrack/platform/services/server/internal/parse"
)

// The stored route is one line per stretch, each simplified on its own, and a one-point
// stretch has none. Reads TEST_DATABASE_URL and skips without it.
func TestTrajectoryOfStretches(t *testing.T) {
	url := os.Getenv("TEST_DATABASE_URL")
	if url == "" {
		t.Skip("TEST_DATABASE_URL not set")
	}
	ctx := context.Background()
	pool, err := db.Open(ctx, url, 0)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()

	t0 := time.Date(2026, 9, 1, 8, 0, 0, 0, time.UTC)
	at := func(lat, lon float64, s int, brk bool) parse.Point {
		p := pt(lat, lon, t0.Add(time.Duration(s)*time.Second))
		p.Break = brk
		return p
	}
	// A straight walk whose middle point simplification drops, a one-point stretch, then a
	// second walk.
	points := []parse.Point{
		at(52.0, 13.0, 0, false), at(52.0005, 13.0, 10, false), at(52.001, 13.0, 20, false),
		at(52.5, 13.5, 600, true),
		at(53.0, 14.0, 1200, true), at(53.001, 14.0, 1210, false),
	}
	pp, err := prepareTrack(ctx, pool, points)
	if err != nil {
		t.Fatal(err)
	}
	var text string
	if err := pool.QueryRow(ctx, `SELECT ST_AsText(`+trajectorySQL("$1", "$2", "$3", "$4")+`)`,
		pp.simpLons, pp.simpLats, pp.simpTs, pp.simpParts).Scan(&text); err != nil {
		t.Fatal(err)
	}
	want := "MULTILINESTRING M ((13 52 1788249600,13 52.001 1788249620),(14 53 1788250800,14 53.001 1788250810))"
	if text != want {
		t.Errorf("trajectory\n%s\nwant\n%s", text, want)
	}

	// Nothing but one-point stretches draws nothing.
	var none *string
	if err := pool.QueryRow(ctx, `SELECT ST_AsText(`+trajectorySQL("$1", "$2", "$3", "$4")+`)`,
		[]float64{13, 14}, []float64{52, 53}, []float64{0, 60}, []int32{0, 1}).Scan(&none); err != nil {
		t.Fatal(err)
	}
	if none != nil {
		t.Errorf("trajectory %s, want NULL", *none)
	}
}
