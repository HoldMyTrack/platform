package ingest

import (
	"fmt"

	"github.com/HoldMyTrack/platform/services/server/internal/parse"
)

// PlanRoute is a plan's route as columns for PlanRouteSQL, one entry per point, and its length in
// meters without its gaps. Its longitudes continue past ±180 as a track's do (unwrapLons).
func PlanRoute(d parse.Drawing) (lons, lats []float64, parts []int32, meters float64) {
	for i, stretch := range parse.Stretches(unwrapLons(d.Route())) {
		meters += parse.Meters(stretch)
		for _, p := range stretch {
			lons, lats, parts = append(lons, p.Lon), append(lats, p.Lat), append(parts, int32(i))
		}
	}
	return lons, lats, parts, meters
}

// PlanRouteSQL is the geometry of PlanRoute's columns, given as their parameters' names: a line per
// stretch, simplified as a track's trajectory is. A stretch of one point has no line.
func PlanRouteSQL(lons, lats, parts string) string {
	return fmt.Sprintf(`(SELECT ST_Multi(ST_Collect(line ORDER BY part)) FROM (
		SELECT part, ST_SimplifyPreserveTopology(ST_SetSRID(ST_MakeLine(ST_MakePoint(lon, lat) ORDER BY ord), 4326), %v) AS line
		FROM unnest(%s::float8[], %s::float8[], %s::int[]) WITH ORDINALITY AS p(lon, lat, part, ord)
		GROUP BY part HAVING count(*) >= 2) s)`, simplifyToleranceDeg, lons, lats, parts)
}
