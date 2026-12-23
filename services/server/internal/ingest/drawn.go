package ingest

import (
	"context"
	"math"
	"sort"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/HoldMyTrack/platform/services/server/internal/parse"
	"github.com/HoldMyTrack/platform/services/server/internal/storage"
	"github.com/HoldMyTrack/platform/services/server/internal/tracktype"
)

// MinDrawnSpan is the shortest time a drawing runs over.
const MinDrawnSpan = time.Minute

// EstimatedEnd is when a journey of meters by trackType that began at start would be over.
func EstimatedEnd(start time.Time, meters float64, trackType string) time.Time {
	hours := meters / 1000 / tracktype.TypicalKmh(trackType)
	return start.Add(max(MinDrawnSpan, time.Duration(hours*float64(time.Hour)).Truncate(time.Second)))
}

// drawnTimes is what a drawn track shows of its times (ADR-0051). Its start is the drawing's,
// whatever was cut from the front: when the route got to the first point left is a guess.
type drawnTimes struct {
	start time.Time
	// end is the one typed; zero when none was, or when a split or a route edit moved an end of
	// the route, so the journey left may have ended at any time. Private locations hide part of
	// the route and leave the typed end true.
	end time.Time
	// durationS is nil unless both the start and the end were typed.
	durationS *int
}

// drawnTimesOf works out act's times. whole is a track no split narrowed; edit is its route edit,
// nil for none. Whether the edit moved an end is read from the route as drawn: on the one Private
// locations leave, a cut they cover would look like no change.
func drawnTimesOf(act parse.Track, whole bool, edit *RouteEdit) drawnTimes {
	first, last := act.Points[0].Time, act.Points[len(act.Points)-1].Time
	t := drawnTimes{start: first}
	if act.EndEstimated || !whole || (edit != nil && !sameEnds(act.Points, edit.Apply(act.Points))) {
		return t
	}
	t.end = last
	if !act.StartAssumed {
		secs := int(last.Sub(first).Seconds())
		t.durationS = &secs
	}
	return t
}

// sameEnds reports whether the route of b starts and ends at a's first and last points, where they were: a
// route edit that moves a point keeps its time. Whole turns of the world between two longitudes
// are no move: an edit brings the first point left back into −180…180 (unwrapLons).
func sameEnds(a, b []parse.Point) bool {
	a, b = withoutLoneEnds(a), withoutLoneEnds(b)
	if len(a) == 0 || len(b) == 0 {
		return false
	}
	same := func(p, q parse.Point) bool {
		return p.Time.Equal(q.Time) && p.Lat == q.Lat && math.Abs(math.Remainder(p.Lon-q.Lon, 360)) < 1e-9
	}
	return same(a[0], b[0]) && same(a[len(a)-1], b[len(b)-1])
}

// withoutLoneEnds is points without the one-point stretches at either end, which draw nothing: a
// Break on the last leg keeps the last point, and the route ends before it.
func withoutLoneEnds(points []parse.Point) []parse.Point {
	for len(points) == 1 || len(points) > 1 && points[1].Break {
		points = points[1:]
	}
	for n := len(points); n > 0 && points[n-1].Break; n = len(points) {
		points = points[:n-1]
	}
	return points
}

// Displayed is a track as it leaves the account: in a download, a Trip copy or an export.
type Displayed struct {
	// Points are the full-resolution points the displayed trajectory was simplified from, nil when
	// nothing is left to show. A drawn track's are timed afresh over the visible route. Its stored
	// times all run at one pace from a start anyone can read, so the first visible one would give
	// away how much of the route a Private location hides.
	Points []parse.Point
	// RawPoints is how many points the whole original holds (tracks.raw_points).
	RawPoints int

	drawn                      bool
	startAssumed, endEstimated bool
	timezone                   string
	stored                     []parse.Point // Points with their stored times
}

// newDisplayed is points as they leave the account; times are nil for a recorded track.
func newDisplayed(points []parse.Point, times *drawnTimes, act parse.Track, timezone string) Displayed {
	d := Displayed{Points: points, RawPoints: len(act.Points)}
	if times == nil || points == nil {
		return d
	}
	d.drawn, d.startAssumed, d.endEstimated, d.timezone = true, act.StartAssumed, times.end.IsZero(), timezone
	end := times.end
	if d.endEstimated {
		end = EstimatedEnd(times.start, parse.Meters(points), act.TrackType)
	}
	d.stored, d.Points = points, parse.SpreadTimes(points, times.start, end)
	return d
}

// At is the moment in Points of a moment of the stored track, such as a photo's: the same place
// on the route. A moment outside the visible route is its nearest end's.
func (d Displayed) At(t time.Time) time.Time {
	if !d.drawn {
		return t
	}
	n := len(d.stored)
	i := sort.Search(n, func(i int) bool { return !d.stored[i].Time.Before(t) })
	switch {
	case i == 0:
		return d.Points[0].Time
	case i == n:
		return d.Points[n-1].Time
	}
	a, b := d.stored[i-1].Time, d.stored[i].Time
	na, nb := d.Points[i-1].Time, d.Points[i].Time
	share := float64(t.Sub(a)) / float64(b.Sub(a))
	return na.Add(time.Duration(share * float64(nb.Sub(na))))
}

// Drawing is a drawn track's visible route as a drawing of its own, the original of a Trip copy:
// a path for each stretch, with a gap between two. False for a recorded track.
func (d Displayed) Drawing(name, trackType string) (parse.Drawing, bool) {
	if !d.drawn {
		return parse.Drawing{}, false
	}
	out := parse.Drawing{
		TrackType: trackType, Name: name, Timezone: d.timezone,
		StartedAt: d.Points[0].Time.UTC(), EndedAt: d.Points[len(d.Points)-1].Time.UTC(),
		StartAssumed: d.startAssumed, EndEstimated: d.endEstimated,
	}
	place := func(p parse.Point) {
		out.Points = append(out.Points, parse.DrawnPoint{Lat: p.Lat, Lon: parse.WrapLon(p.Lon)})
	}
	for from := 0; from < len(d.Points); {
		to := from + 1
		for to < len(d.Points) && !d.Points[to].Break {
			to++
		}
		if from > 0 {
			out.Legs = append(out.Legs, parse.DrawnLeg{Mode: parse.LegGap})
		}
		place(d.Points[from])
		if to-from > 1 {
			leg := parse.DrawnLeg{Mode: parse.LegPaths}
			for _, p := range d.Points[from:to] {
				leg.Path = append(leg.Path, [2]float64{parse.WrapLon(p.Lon), p.Lat})
			}
			out.Legs = append(out.Legs, leg)
			place(d.Points[to-1])
		}
		from = to
	}
	return out, true
}

// DisplayedPoints is DisplayedTrack's points.
func DisplayedPoints(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, trackID string) ([]parse.Point, error) {
	d, err := DisplayedTrack(ctx, pool, store, trackID)
	return d.Points, err
}
