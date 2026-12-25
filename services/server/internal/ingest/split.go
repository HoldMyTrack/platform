package ingest

import (
	"context"
	"errors"
	"fmt"
	"maps"
	"slices"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/HoldMyTrack/platform/services/server/internal/parse"
	"github.com/HoldMyTrack/platform/services/server/internal/storage"
)

// SplitRange is the stretch of the recorded points one piece of a split track covers
// (IMPLEMENTATION.md §4.7.8): tracks.split_from and split_to, unix milliseconds, both ends
// inclusive, so the two pieces either side of a split share the point it was made at, placed on
// the line when none was recorded there. A nil end is that end of the recording; a track never
// split has both nil.
type SplitRange struct {
	From *int64
	To   *int64
}

// IsWhole reports whether the range covers the whole recording.
func (r SplitRange) IsWhole() bool { return r.From == nil && r.To == nil }

// contains reports whether a point timestamp lies inside the range.
func (r SplitRange) contains(t int64) bool {
	return (r.From == nil || t >= *r.From) && (r.To == nil || t <= *r.To)
}

// within is e with the added points outside r, which belong to the other piece, left out. Both
// pieces of a split start with the same edit, and RouteEdit.Apply puts every Add point among
// whatever points it is given.
func (e RouteEdit) within(r SplitRange) RouteEdit {
	if r.IsWhole() || len(e.Add) == 0 {
		return e
	}
	add := make(map[int64][2]float64, len(e.Add))
	for t, c := range e.Add {
		if r.contains(t) {
			add[t] = c
		}
	}
	e.Add = add
	return e
}

// ForPiece is e as it applies to the piece r covers, points being the piece's own (applyUnder).
// An added point the track was split at becomes a move of the point narrowing put there. Where a
// Private location hid that one, judged by the recorded line and not the place added, it stays an
// added point, or the piece would stop short of the split. So this follows the zones, and a
// track's stored edit is within's.
func (e RouteEdit) ForPiece(r SplitRange, points []parse.Point) RouteEdit {
	e = e.within(r)
	for _, end := range []*int64{r.From, r.To} {
		if end == nil {
			continue
		}
		t := *end
		c, added := e.Add[t]
		if !added || !slices.ContainsFunc(points, func(p parse.Point) bool { return p.Time.UnixMilli() == t }) {
			continue
		}
		e.Add, e.Move = maps.Clone(e.Add), maps.Clone(e.Move)
		delete(e.Add, t)
		if e.Move == nil {
			e.Move = map[int64][2]float64{}
		}
		e.Move[t] = c
	}
	return e
}

// Apply returns the points inside the range, with its ends clipped against zones again. The
// points come in clipped already, but a split made inside a Private location — at home,
// between a ride there and a walk from there — leaves a new end inside it, the same way an
// edit's Chop can (RouteEdit.ApplyClipped). An end between two recorded points gets a point on
// the line there, or a split halfway along a leg would leave the leg in neither piece.
func (r SplitRange) Apply(points []parse.Point, zones []Zone) []parse.Point {
	return r.applyUnder(nil, points, zones)
}

// applyUnder is Apply for a piece that e, if any, is then applied to: a point put at an end takes
// its elevation as one e adds would, from the points e leaves on either side, which may be in the
// other piece.
func (r SplitRange) applyUnder(e *RouteEdit, points []parse.Point, zones []Zone) []parse.Point {
	if r.IsWhole() {
		return points
	}
	left := points
	if e != nil {
		left = e.notTakenOut(points)
	}
	out := make([]parse.Point, 0, len(points)+2)
	if r.From != nil {
		out = appendBetween(out, points, left, *r.From)
	}
	for _, p := range points {
		if r.contains(p.Time.UnixMilli()) {
			out = append(out, p)
		}
	}
	if r.To != nil {
		out = appendBetween(out, points, left, *r.To)
	}
	return ClipEnds(out, zones)
}

// appendBetween appends the place on the line of points at t, unless a point is there, it is past
// either end, or it falls in a gap. Its elevation is from left.
func appendBetween(out, points, left []parse.Point, t int64) []parse.Point {
	i := slices.IndexFunc(points, func(p parse.Point) bool { return p.Time.UnixMilli() >= t })
	if i <= 0 || points[i].Time.UnixMilli() == t || points[i].Break {
		return out
	}
	a, b := points[i-1], points[i]
	p := parse.Point{Time: time.UnixMilli(t).UTC()}
	f := float64(p.Time.Sub(a.Time)) / float64(b.Time.Sub(a.Time))
	p.Lon, p.Lat = a.Lon+(b.Lon-a.Lon)*f, a.Lat+(b.Lat-a.Lat)*f
	p.Elevation = elevationAmong(left, p.Time)
	return append(out, p)
}

// LoadPiecePoints is loadClippedPoints narrowed to one piece's range — the points the track
// editor shows and the split check counts — plus the zones they were clipped with. Nil points
// when the piece lies entirely inside Private locations.
func LoadPiecePoints(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, userID, sourceDetail, rawKey string, rng SplitRange) ([]parse.Point, []Zone, error) {
	_, points, zones, err := loadClippedPoints(ctx, pool, store, userID, sourceDetail, rawKey)
	if err != nil || points == nil {
		return nil, zones, err
	}
	if points = rng.Apply(points, zones); len(points) < 2 {
		return nil, zones, nil
	}
	return points, zones, nil
}

// ErrSplitTooClose is a split leaving one side with less than a line.
var ErrSplitTooClose = errors.New("a split needs at least 1 meter of route on each side")

// ErrSplitHidden is a split leaving one side entirely inside Private locations — a part saved
// with no track, as any track entirely inside them is (FR-7.1), which comes back when the
// location moves. Allowed once the user has been told. Reachable from the editor, whose preview
// shows the points a route edit's second clip (RouteEdit.ApplyClipped) hides: a walk home
// ending in a stray fix outside the circle, that fix deleted, keeps every point inside the
// circle on show there.
var ErrSplitHidden = errors.New("one side of the split lies inside a private location")

// CheckSplit reports whether splitting at the point timestamped at leaves both pieces a track.
// points are the piece's own clipped points, before the edit. A side with less than
// a line once the edit is applied is too close (ErrSplitTooClose); one that has them, but
// loses them when it's worked out the way reprocessTrack will — narrowed to its side of at
// (the point itself on both), clipped against zones, edit applied, clipped again — lies inside
// a Private location (ErrSplitHidden).
func CheckSplit(points []parse.Point, zones []Zone, edit *RouteEdit, at int64) error {
	for _, side := range []SplitRange{{To: &at}, {From: &at}} {
		plain := side.Apply(points, nil)
		p := side.Apply(points, zones)
		if edit != nil {
			plain = edit.ForPiece(side, plain).Apply(plain)
			if len(p) >= 2 {
				p = edit.ForPiece(side, p).ApplyClipped(p, zones)
			}
		}
		if !parse.HasLine(plain) {
			return ErrSplitTooClose
		}
		if !parse.HasLine(p) {
			return ErrSplitHidden
		}
	}
	return nil
}

// ErrSplitConflict is a split point outside the piece's current range.
var ErrSplitConflict = errors.New("this track can't be split there any more")

// insertSplitPiece is the split half of EnqueueRouteEdit: inside its transaction, with the
// track already flipped Pending, it narrows the track to the points up to at and inserts
// a new Pending row for the points from at on, returning the new row's id. The new row copies
// the track's type, name, description, raw payload and route edit, joins its Trips, and
// takes over the photos placed after at. Its external_id is the original's with a suffix, so
// re-importing the original still finds the original row and stays a no-op. A drawn track's
// piece has the times a reprocess gives it from the first (drawnTimesOf), in case that one fails.
func insertSplitPiece(ctx context.Context, tx pgx.Tx, userID, trackID string, at int64) (string, error) {
	var from, to *int64
	var rawKey *string
	if err := tx.QueryRow(ctx,
		`SELECT split_from, split_to, raw_payload_key FROM tracks WHERE id = $1 AND user_id = $2`,
		trackID, userID,
	).Scan(&from, &to, &rawKey); err != nil {
		return "", err
	}
	if rawKey == nil || (from != nil && at <= *from) || (to != nil && at >= *to) {
		return "", ErrSplitConflict
	}

	var pieceID string
	if err := tx.QueryRow(ctx, `
		INSERT INTO tracks (
			user_id, source, source_detail, external_id, track_type, started_at,
			raw_payload_key, raw_bytes, raw_points, name, description, route_edit, edit_pending,
			split_group, split_from, split_to, timezone, drawn, end_estimated
		)
		SELECT user_id, source, source_detail,
		       CASE WHEN external_id IS NULL THEN NULL
		            ELSE left(split_part(external_id, '#split:', 1), 200) || '#split:' || $3::bigint::text END,
		       track_type, CASE WHEN drawn THEN started_at ELSE to_timestamp($3::bigint / 1000.0) END, raw_payload_key, raw_bytes, raw_points, name, description,
		       route_edit, true, COALESCE(split_group, id), $3::bigint, split_to, timezone, drawn, drawn
		FROM tracks WHERE id = $1 AND user_id = $2
		RETURNING id
	`, trackID, userID, at).Scan(&pieceID); err != nil {
		return "", fmt.Errorf("insert split piece: %w", err)
	}
	if _, err := tx.Exec(ctx, `
		UPDATE tracks SET split_group = COALESCE(split_group, id), split_to = $2 WHERE id = $1
	`, trackID, at); err != nil {
		return "", err
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO trip_tracks (trip_id, track_id)
		SELECT trip_id, $2 FROM trip_tracks WHERE track_id = $1
	`, trackID, pieceID); err != nil {
		return "", err
	}
	if _, err := tx.Exec(ctx, `
		UPDATE track_photos SET track_id = $2
		WHERE track_id = $1 AND route_at > to_timestamp($3::bigint / 1000.0)
	`, trackID, pieceID, at); err != nil {
		return "", err
	}
	return pieceID, nil
}
