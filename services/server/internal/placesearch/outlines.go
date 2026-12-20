package placesearch

import (
	"context"
	"fmt"
	"regexp"
	"strings"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

// DB searches the outlines of countries, regions and cities (IMPLEMENTATION.md §3.12, §3.13,
// §3.32) by the start of their name, in English or the search's language. An exact name comes
// first, then the larger level, then the larger place, so "Paris" is the French capital before
// a town in Texas.
type DB struct{ Pool *pgxpool.Pool }

// outlineCities bounds the cities ranked, exact names first, then the largest: a short prefix
// matches thousands.
const outlineCities = 200

// langKey matches an app language's code, the only text outlineSQL puts in its SQL.
var langKey = regexp.MustCompile(`^[a-z]{2,3}$`)

// nameMatch is the condition that alias's name, or its name in lang, starts with $1. The key is
// in the SQL itself, so the expression matches the cities' index for lang (0076): an OR with
// `names ->> $2` matches no index, and neither does a key English rows never have.
func nameMatch(alias, lang string) string {
	m := "lower(" + alias + ".name) LIKE $1"
	if lang != "en" && langKey.MatchString(lang) {
		m = "(" + m + " OR lower(" + alias + ".names ->> '" + lang + "') LIKE $1)"
	}
	return m
}

// exactMatch is whether alias's name, or its name in the search's language, is the search
// itself: a name either way can match, so either way can be exact. COALESCE keeps a missing
// translation false, not NULL, which DESC would sort first.
func exactMatch(alias string) string {
	return "(lower(" + alias + ".name) = $3 OR COALESCE(lower(" + alias + ".names ->> $2) = $3, false))"
}

// boxOf is the bounding box of the outline geom, simplified as far: across the antimeridian,
// where a plain box runs from -180 to 180, it is the narrower box of the outline shifted to
// longitudes 0 to 360. Only an outline wider than 180° is shifted, since shifting reads every
// vertex.
func boxOf(geom, far string) string {
	f := "COALESCE(" + far + ", " + geom + ")"
	shifted := "ST_ShiftLongitude(" + f + ")::box2d"
	return "(CASE WHEN ST_XMax(" + geom + "::box2d) - ST_XMin(" + geom + "::box2d) > 180" +
		" AND ST_XMax(" + shifted + ") - ST_XMin(" + shifted + ") < ST_XMax(" + geom + "::box2d) - ST_XMin(" + geom + "::box2d)" +
		" THEN " + shifted + " ELSE " + geom + "::box2d END)"
}

// areaOf is a box's size for ranking, in square degrees. ST_Area reads every vertex of
// thousands of detailed outlines, seconds for a short prefix.
func areaOf(box string) string {
	return "(ST_XMax(" + box + ") - ST_XMin(" + box + ")) * (ST_YMax(" + box + ") - ST_YMin(" + box + "))"
}

// outlineSQL is Search's query for lang. The point is on the simplified outline, geom_far,
// where there is one.
func outlineSQL(lang string) string {
	return `
		WITH m AS (
			SELECT 0 AS level, ` + exactMatch("c") + ` AS exact, COALESCE(c.names ->> $2, c.name) AS name, '' AS detail, c.geom, c.geom_far,
				` + boxOf("c.geom", "c.geom_far") + ` AS box
			FROM admin_countries c
			WHERE ` + nameMatch("c", lang) + `
			UNION ALL
			SELECT 1, ` + exactMatch("r") + `, COALESCE(r.names ->> $2, r.name), COALESCE(c.names ->> $2, c.name), r.geom, r.geom_far,
				` + boxOf("r.geom", "r.geom_far") + `
			FROM admin_regions r JOIN admin_countries c ON c.id = r.country_id
			WHERE ` + nameMatch("r", lang) + ` AND r.name <> c.name
			UNION ALL
			(SELECT 2, ` + exactMatch("ci") + `, COALESCE(ci.names ->> $2, ci.name),
				concat_ws(', ', COALESCE(r.names ->> $2, r.name), COALESCE(c.names ->> $2, c.name)), ci.geom, ci.geom_far,
				` + boxOf("ci.geom", "ci.geom_far") + `
			FROM admin_cities ci
			JOIN admin_countries c ON c.id = ci.country_id
			LEFT JOIN admin_regions r ON r.id = ci.region_id AND r.name <> c.name
			WHERE ci.kind = 'city' AND ` + nameMatch("ci", lang) + `
			ORDER BY ` + exactMatch("ci") + ` DESC, ` + areaOf(boxOf("ci.geom", "ci.geom_far")) + ` DESC
			LIMIT $5)
		)
		SELECT name, detail, ST_Y(p), ST_X(p), ST_XMin(box), ST_YMin(box), ST_XMax(box), ST_YMax(box)
		FROM (
			SELECT name, detail, box, ST_PointOnSurface(COALESCE(geom_far, geom)) AS p
			FROM (
				SELECT * FROM m
				ORDER BY exact DESC, level, ` + areaOf("box") + ` DESC
				LIMIT $4
			) top
		) ranked
	`
}

// wrapLon brings a shifted box's longitude, 0 to 360, back to -180 to 180.
func wrapLon(lon float64) float64 {
	if lon > 180 {
		return lon - 360
	}
	return lon
}

// Search implements Outlines. It runs as an unnamed statement, planned for each search's own
// prefix: a plan cached for any prefix can't use the name indexes.
func (d DB) Search(ctx context.Context, text, lang string, limit int) ([]Place, error) {
	lower := strings.ToLower(text)
	rows, err := d.Pool.Query(ctx, outlineSQL(lang), pgx.QueryExecModeExec, likePrefix(lower), lang, lower, limit, outlineCities)
	if err != nil {
		return nil, fmt.Errorf("outline search: %w", err)
	}
	defer rows.Close()
	places := []Place{}
	for rows.Next() {
		var p Place
		if err := rows.Scan(&p.Name, &p.Detail, &p.Lat, &p.Lon, &p.BBox[0], &p.BBox[1], &p.BBox[2], &p.BBox[3]); err != nil {
			return nil, fmt.Errorf("outline search: %w", err)
		}
		p.BBox[0], p.BBox[2] = wrapLon(p.BBox[0]), wrapLon(p.BBox[2])
		places = append(places, p)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("outline search: %w", err)
	}
	return places, nil
}

// likePrefix is a LIKE pattern matching what starts with s, its wildcards escaped.
func likePrefix(s string) string {
	return strings.NewReplacer(`\`, `\\`, `%`, `\%`, `_`, `\_`).Replace(s) + "%"
}
