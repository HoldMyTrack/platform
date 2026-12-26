package ingest

import (
	"fmt"
	"math"

	"github.com/HoldMyTrack/platform/services/server/internal/parse"
)

// planChunk is how many points of a stretch are simplified at a time.
const planChunk = 500

// PlanRoute is a plan's route as columns for PlanRouteSQL, one entry per point, and its length in
// meters without its gaps. Its longitudes continue past ±180 as a track's do (unwrapLons), and it
// is simplified to a trajectory's tolerance. That is done here, not by PostGIS as for a track:
// a plan is saved in its request, and ST_SimplifyPreserveTopology takes minutes over a zigzag of
// 50,000 points and can't be interrupted, holding a database connection meanwhile.
func PlanRoute(d parse.Drawing) (lons, lats []float64, parts []int32, meters float64) {
	for i, stretch := range parse.Stretches(unwrapLons(d.Route())) {
		if len(stretch) < 2 {
			continue // a point alone has no line
		}
		meters += parse.Meters(stretch)
		for _, p := range simplifyInChunks(stretch, simplifyToleranceDeg) {
			lons, lats, parts = append(lons, p.Lon), append(lats, p.Lat), append(parts, int32(i))
		}
	}
	return lons, lats, parts, meters
}

// PlanRouteSQL is the geometry of PlanRoute's columns, given as their parameters' names: a line per
// stretch.
func PlanRouteSQL(lons, lats, parts string) string {
	return fmt.Sprintf(`(SELECT ST_Multi(ST_Collect(line ORDER BY part)) FROM (
		SELECT part, ST_SetSRID(ST_MakeLine(ST_MakePoint(lon, lat) ORDER BY ord), 4326) AS line
		FROM unnest(%s::float8[], %s::float8[], %s::int[]) WITH ORDINALITY AS p(lon, lat, part, ord)
		GROUP BY part) s)`, lons, lats, parts)
}

// simplifyInChunks is Douglas–Peucker over planChunk points at a time, keeping each chunk's ends,
// so its time grows with the points and not with their square.
func simplifyInChunks(points []parse.Point, tolerance float64) []parse.Point {
	keep := make([]bool, len(points))
	keep[0] = true
	for from := 0; from < len(points)-1; from += planChunk {
		to := min(from+planChunk, len(points)-1)
		keep[to] = true
		markKept(points, keep, from, to, tolerance)
	}
	var out []parse.Point
	for i, p := range points {
		if keep[i] {
			out = append(out, p)
		}
	}
	return out
}

// markKept marks the points between from and to, both kept, that the line needs to stay within
// tolerance of the original.
func markKept(points []parse.Point, keep []bool, from, to int, tolerance float64) {
	farthest, at := tolerance, -1
	for i := from + 1; i < to; i++ {
		if d := degreesFromSegment(points[i], points[from], points[to]); d > farthest {
			farthest, at = d, i
		}
	}
	if at < 0 {
		return
	}
	keep[at] = true
	markKept(points, keep, from, at, tolerance)
	markKept(points, keep, at, to, tolerance)
}

// degreesFromSegment is p's distance from the segment a–b in degrees, as PostGIS measures it.
func degreesFromSegment(p, a, b parse.Point) float64 {
	dx, dy := b.Lon-a.Lon, b.Lat-a.Lat
	along := 0.0
	if length2 := dx*dx + dy*dy; length2 > 0 {
		along = max(0, min(1, ((p.Lon-a.Lon)*dx+(p.Lat-a.Lat)*dy)/length2))
	}
	return math.Hypot(p.Lon-a.Lon-along*dx, p.Lat-a.Lat-along*dy)
}
