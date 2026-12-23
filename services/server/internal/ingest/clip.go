package ingest

import (
	"context"
	"crypto/sha256"
	"encoding/binary"
	"fmt"
	"sort"
	"time"

	"github.com/jackc/pgx/v5"

	"github.com/HoldMyTrack/platform/services/server/internal/parse"
)

// Zone is one of an account's Private locations (privacy_zones, IMPLEMENTATION.md §3.7): a
// circle whose contents never leave ingest. Salt is its secret, random per location, that
// seeds how far past its edge a track's end is cut (trimSeed).
type Zone struct {
	ID       string
	Lat, Lon float64
	RadiusM  float64
	Salt     string
}

// LockZones takes the per-account lock every Private location change holds for its
// transaction. Ingest takes it to save a track, so the two see each other: a change
// committed first is in ingest's second read of the locations, and a track saved first is
// in the change's AffectedTracks.
func LockZones(ctx context.Context, tx pgx.Tx, userID string) error {
	_, err := tx.Exec(ctx, `SELECT pg_advisory_xact_lock(hashtext('privacy_zones:' || $1))`, userID)
	return err
}

func (z Zone) contains(p parse.Point) bool {
	return HaversineM(z.Lat, z.Lon, p.Lat, p.Lon) < z.RadiusM
}

func insideAny(zones []Zone, p parse.Point) bool {
	for _, z := range zones {
		if z.contains(p) {
			return true
		}
	}
	return false
}

// LoadZones reads an account's Private locations, in a fixed order so two reads compare.
// Called when a job runs, never when it's enqueued, so a location saved while an upload waits
// in the queue still applies to it.
func LoadZones(ctx context.Context, q Querier, userID string) ([]Zone, error) {
	rows, err := q.Query(ctx, `
		SELECT id::text, ST_Y(center::geometry), ST_X(center::geometry), radius_m, salt::text
		FROM privacy_zones WHERE user_id = $1
		ORDER BY salt
	`, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	var zones []Zone
	for rows.Next() {
		var z Zone
		var r int
		if err := rows.Scan(&z.ID, &z.Lat, &z.Lon, &r, &z.Salt); err != nil {
			return nil, err
		}
		z.RadiusM = float64(r)
		zones = append(zones, z)
	}
	return zones, rows.Err()
}

// HiddenBy is the Private location a track entirely inside them is listed under
// (tracks.hidden_by, IMPLEMENTATION.md §7): the one holding the first of points that lies in
// any, the first of them in zones' order where locations overlap. Empty when none does.
func HiddenBy(points []parse.Point, zones []Zone) string {
	for _, p := range points {
		for _, z := range zones {
			if z.contains(p) {
				return z.ID
			}
		}
	}
	return ""
}

// leftHidden reports whether points, what Private locations and a route edit left of whole, are
// nothing to show: fewer than two, or no line where whole had one, such as a point either side of
// a gap. A recording that never had a line, one that never moved or with each fix in a segment of
// its own, still clears Fog where it stands (computeTouchedTiles).
func leftHidden(whole, points []parse.Point) bool {
	return len(points) < 2 || !parse.HasLine(points) && parse.HasLine(whole)
}

// ClipEnds is §4.1 step 3: it drops the leading points that lie inside any zone and the
// trailing points likewise, and then a further stretch past the zone's edge (clipStart), so
// the visible ends don't trace the circle around the place it hides. A track that only passes
// *through* a zone mid-way is returned untouched there — splitting it needs a multi-part
// trajectory (docs/ROADMAP.md).
//
// Returns nil when fewer than two points would survive: the track lies entirely inside
// Private locations, or so close to one that the extra stretch takes the rest.
func ClipEnds(points []parse.Point, zones []Zone) []parse.Point {
	if len(zones) == 0 || len(points) < 2 {
		return points
	}

	out := clipStart(points, zones, 's')
	if len(out) >= 2 && insideAny(zones, out[len(out)-1]) {
		out = reversed(clipStart(reversed(out), zones, 'e'))
	}
	if len(out) < 2 {
		return nil
	}
	return out
}

// clipStart drops the leading run of points inside any zone, then walks on along the track
// from the zone's edge for a distance between 0 and the zone's radius, and starts the track at
// the first recorded point it reaches. Ends placed exactly on the edge would let three tracks
// fix the circle, and its center with it; spread over a band past the edge, and cut at real
// points rather than ones placed on a curve, they fit no circle.
//
// The distance is random but fixed for the end (trimFraction), so reprocessing the track
// gives the same track: a new draw each time would let the ends seen over several reprocesses
// average back to the edge. When the point reached lies more than a radius past the edge, the
// recorded point before it is the end instead, which keeps the end within twice the radius of
// the center, where AffectedTracks looks for it. When there is none, a sparse recording's
// first segment out, the end is that segment's far point: any point placed on the segment
// would lie on the line to the hidden one, so two such tracks would cross at it. Such an end
// can lie past where AffectedTracks looks, so removing the location may leave the
// track clipped further than it needs until it's next reprocessed, never less (a drawn track
// always is: AffectedUnseenTracks). An end that
// lands back inside a zone, on a track curving back in, starts over from where the track
// leaves it again.
func clipStart(points []parse.Point, zones []Zone, end byte) []parse.Point {
	first := 0
	for first < len(points) && insideAny(zones, points[first]) {
		first++
	}
	if first == len(points) {
		return nil
	}
	if first == 0 {
		return points
	}

	seed := trimSeed(zones, points[first-1], end)
	in, rest := points[first-1], points[first:]
	for step := 0; ; step++ {
		r := radiusAt(zones, in)
		d := trimFraction(seed, step) * r
		prev := boundaryCrossing(zones, rest[0], in)
		walked, seg := 0.0, 0.0
		i := 0
		for ; i < len(rest); i++ {
			seg = HaversineM(prev.Lat, prev.Lon, rest[i].Lat, rest[i].Lon)
			if walked+seg >= d {
				break
			}
			walked += seg
			prev = rest[i]
		}
		if i == len(rest) {
			return nil
		}

		out := rest[i:]
		if walked+seg > r && i > 0 {
			out = rest[i-1:]
		}
		if !insideAny(zones, out[0]) {
			return out
		}
		j := 1
		for j < len(out) && insideAny(zones, out[j]) {
			j++
		}
		if j == len(out) {
			return nil
		}
		in, rest = out[j-1], out[j:]
	}
}

// trimSeed is what an end's extra stretch is drawn from: the last hidden point (position and
// time, never shown) with the salts of the zones it lies in. The salts are what keep the draw
// secret. Anyone holding the visible track and this code could otherwise try candidate times
// for the hidden point, and each guess would give back a candidate edge.
func trimSeed(zones []Zone, p parse.Point, end byte) []byte {
	var salts []string
	for _, z := range zones {
		if z.contains(p) {
			salts = append(salts, z.Salt)
		}
	}
	sort.Strings(salts)
	h := sha256.New()
	for _, s := range salts {
		h.Write([]byte(s))
	}
	fmt.Fprintf(h, "|%d|%.7f|%.7f|%c", p.Time.UnixMilli(), p.Lat, p.Lon, end)
	return h.Sum(nil)
}

// trimFraction is the step'th draw from seed, uniform in [0, 1).
func trimFraction(seed []byte, step int) float64 {
	h := sha256.New()
	h.Write(seed)
	binary.Write(h, binary.BigEndian, int64(step))
	return float64(binary.BigEndian.Uint64(h.Sum(nil))>>11) / (1 << 53)
}

// radiusAt is the largest radius among the zones containing p.
func radiusAt(zones []Zone, p parse.Point) float64 {
	r := 0.0
	for _, z := range zones {
		if z.contains(p) && z.RadiusM > r {
			r = z.RadiusM
		}
	}
	return r
}

func reversed(points []parse.Point) []parse.Point {
	out := make([]parse.Point, len(points))
	for i, p := range points {
		out[len(points)-1-i] = p
	}
	return out
}

// boundaryCrossing finds the point on the segment from outside to inside where it first enters
// a zone: where clipStart starts measuring its extra stretch from. Bisection on the segment
// rather than a closed-form circle intersection: several overlapping zones make the boundary a
// union of arcs, and "inside any" is all bisection needs. 40 halvings takes even a 100 km
// segment below a millimetre.
func boundaryCrossing(zones []Zone, outside, inside parse.Point) parse.Point {
	lo, hi := 0.0, 1.0 // lo stays outside, hi stays inside
	for i := 0; i < 40; i++ {
		mid := (lo + hi) / 2
		if insideAny(zones, interpolatePoint(outside, inside, mid)) {
			hi = mid
		} else {
			lo = mid
		}
	}
	return interpolatePoint(outside, inside, lo)
}

// interpolatePoint linearly interpolates every field a clipped endpoint needs to stay a
// valid, orderable point in the trajectory — position and time unconditionally, elevation
// only when both sides have one (matching how a missing reading elsewhere in the pipeline is
// left nil rather than defaulted to zero).
func interpolatePoint(a, b parse.Point, t float64) parse.Point {
	p := parse.Point{
		Lat:  a.Lat + (b.Lat-a.Lat)*t,
		Lon:  a.Lon + (b.Lon-a.Lon)*t,
		Time: a.Time.Add(time.Duration(float64(b.Time.Sub(a.Time)) * t)),
	}
	if a.Elevation != nil && b.Elevation != nil {
		e := *a.Elevation + (*b.Elevation-*a.Elevation)*float32(t)
		p.Elevation = &e
	}
	return p
}
