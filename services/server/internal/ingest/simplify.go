package ingest

import (
	"context"
	"fmt"

	"github.com/jackc/pgx/v5/pgxpool"
)

// simplifyStretches asks Postgres to run ST_SimplifyPreserveTopology on each stretch (parts,
// one per point) and returns the surviving vertices' coordinates and stretches, in order. A
// stretch of one point has no line, so none of its points survive (trajectorySQL).
//
// Why this isn't just "simplify the LineStringM directly": PostGIS 3.6's
// ST_SimplifyPreserveTopology drops the M ordinate entirely — verified directly against
// this stack (`SELECT GeometryType(ST_SimplifyPreserveTopology(<a LineStringM>, tol))`
// returns plain LINESTRING, not LINESTRING M), not assumed from documentation. Simplifying
// 2D-only and reattaching M afterward (matchSimplifiedTimes, below) works because
// Douglas-Peucker-style simplification only *selects a subset* of the original vertices —
// it never moves or interpolates them — so every surviving (lon, lat) exactly matches one
// of the original points.
func simplifyStretches(ctx context.Context, pool *pgxpool.Pool, lons, lats []float64, parts []int32, toleranceDeg float64) (simpLons, simpLats []float64, simpParts []int32, err error) {
	err = pool.QueryRow(ctx, `
		SELECT
			array_agg(ST_X(pt.geom) ORDER BY s.part, pt.path),
			array_agg(ST_Y(pt.geom) ORDER BY s.part, pt.path),
			array_agg(s.part ORDER BY s.part, pt.path)
		FROM (
			SELECT part, ST_SimplifyPreserveTopology(
				ST_SetSRID(ST_MakeLine(ST_MakePoint(lon, lat) ORDER BY ord), 4326), $4
			) AS line
			FROM unnest($1::float8[], $2::float8[], $3::int[]) WITH ORDINALITY AS p(lon, lat, part, ord)
			GROUP BY part HAVING count(*) >= 2
		) s
		CROSS JOIN LATERAL ST_DumpPoints(s.line) AS pt
	`, lons, lats, parts, toleranceDeg).Scan(&simpLons, &simpLats, &simpParts)
	if err != nil {
		return nil, nil, nil, fmt.Errorf("ingest: simplify: %w", err)
	}
	return simpLons, simpLats, simpParts, nil
}

// matchSimplifiedTimes walks both point lists in order, advancing a cursor into the
// original list to find each simplified point's source — never re-scanning from the start,
// so tracks that pass through the same coordinate twice still match the correct (earlier)
// occurrence for the first simplified point and don't get stuck reusing it for the second.
func matchSimplifiedTimes(origLons, origLats, origTs, simpLons, simpLats []float64) []float64 {
	simpTs := make([]float64, len(simpLons))
	cursor := 0
	for i := range simpLons {
		for cursor < len(origLons) && (origLons[cursor] != simpLons[i] || origLats[cursor] != simpLats[i]) {
			cursor++
		}
		if cursor >= len(origLons) {
			// Shouldn't happen given ST_SimplifyPreserveTopology's subset guarantee; fall
			// back to the last known timestamp rather than panic on a malformed match.
			if i > 0 {
				simpTs[i] = simpTs[i-1]
			}
			continue
		}
		simpTs[i] = origTs[cursor]
		cursor++
	}
	return simpTs
}
