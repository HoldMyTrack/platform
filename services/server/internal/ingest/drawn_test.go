package ingest

import (
	"math"
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/parse"
)

func TestEstimatedEnd(t *testing.T) {
	start := time.Date(2009, 7, 4, 0, 0, 0, 0, time.UTC)
	if got := EstimatedEnd(start, 9000, "walking"); !got.Equal(start.Add(2 * time.Hour)) {
		t.Errorf("9 km on foot ends at %v", got)
	}
	if walk, drive := EstimatedEnd(start, 9000, "walking"), EstimatedEnd(start, 9000, "driving"); !drive.Before(walk) {
		t.Errorf("a drive takes until %v, a walk %v", drive, walk)
	}
	if got := EstimatedEnd(start, 1, "walking"); !got.Equal(start.Add(MinDrawnSpan)) {
		t.Errorf("1 m ends at %v", got)
	}
}

// drawnLine is a drawing of n points in a line, about 72 m apart, from 07:00 to 09:00, with a gap
// before the point at brk.
func drawnLine(n, brk int) parse.Track {
	d := parse.Drawing{TrackType: "walking", StartedAt: time.Date(2009, 7, 4, 7, 0, 0, 0, time.UTC)}
	d.EndedAt = d.StartedAt.Add(2 * time.Hour)
	for i := range n {
		d.Points = append(d.Points, parse.DrawnPoint{Lat: 50, Lon: 10 + float64(i)*0.001})
		if i > 0 {
			leg := parse.DrawnLeg{Mode: parse.LegFreehand}
			if i == brk {
				leg.Mode = parse.LegGap
			}
			d.Legs = append(d.Legs, leg)
		}
	}
	return d.Track()
}

func TestDrawnTimesOf(t *testing.T) {
	act := drawnLine(10, 0)
	all := act.Points
	at := func(i int) int64 { return all[i].Time.UnixMilli() }
	guessed, noStart := act, act
	guessed.EndEstimated, noStart.StartAssumed = true, true
	for name, tc := range map[string]struct {
		act           parse.Track
		whole         bool
		edit          *RouteEdit
		end, duration bool
	}{
		"both typed":             {act, true, nil, true, true},
		"an empty edit":          {act, true, &RouteEdit{}, true, true},
		"a point deleted inside": {act, true, &RouteEdit{Drop: []int64{at(4)}}, true, true},
		"start chopped":          {act, true, &RouteEdit{Keep: &[2]int64{at(3), at(9)}}, false, false},
		"end chopped":            {act, true, &RouteEdit{Keep: &[2]int64{at(0), at(6)}}, false, false},
		"end moved":              {act, true, &RouteEdit{Move: map[int64][2]float64{at(9): {10.009, 51}}}, false, false},
		"last leg broken off":    {act, true, &RouteEdit{Break: [][2]int64{{at(8), at(9)}}}, false, false},
		"first leg broken off":   {act, true, &RouteEdit{Break: [][2]int64{{at(0), at(1)}}}, false, false},
		"a break inside":         {act, true, &RouteEdit{Break: [][2]int64{{at(4), at(5)}}}, true, true},
		"split":                  {act, false, nil, false, false},
		"no end typed":           {guessed, true, nil, false, false},
		"no start typed":         {noStart, true, nil, true, false},
	} {
		got := drawnTimesOf(tc.act, tc.whole, tc.edit)
		if !got.start.Equal(all[0].Time) || got.end.IsZero() == tc.end || (got.durationS != nil) != tc.duration {
			t.Errorf("%s: %+v", name, got)
		}
		if got.durationS != nil && *got.durationS != 7200 {
			t.Errorf("%s: %d s", name, *got.durationS)
		}
	}
}

// A point deleted inside a route across the antimeridian moves neither end, in whichever world copy
// the ends come out.
func TestSameEndsAcrossTheAntimeridian(t *testing.T) {
	points := drawnLine(10, 0).Points
	for i := range points {
		points[i].Lon = 180.017 + float64(i)*0.001
	}
	edited := RouteEdit{Drop: []int64{points[4].Time.UnixMilli()}}.Apply(points)
	if edited[0].Lon > 0 {
		t.Fatalf("the edit left the first point at %v", edited[0].Lon)
	}
	if !sameEnds(points, edited) {
		t.Error("the ends count as moved")
	}
	edited[0].Lon += 0.0001
	if sameEnds(points, edited) {
		t.Error("a moved start counts as the same")
	}
}

// What leaves the account is timed as if the hidden part had never been drawn: two drawings that
// differ only in how much is hidden give the same times.
func TestDisplayedHidesHowMuchIsHidden(t *testing.T) {
	for _, estimated := range []bool{false, true} {
		var firsts []Displayed
		for _, hidden := range []int{0, 1, 5} {
			// The same last ten points, after more or fewer hidden ones.
			act := drawnLine(10+hidden, 0)
			act.EndEstimated = estimated
			points := act.Points[hidden:]
			for i := range points {
				points[i].Lon = 10 + float64(i)*0.001
			}
			times := drawnTimesOf(act, true, nil)
			firsts = append(firsts, newDisplayed(points, &times, act, "UTC"))
		}
		for _, d := range firsts[1:] {
			for i, p := range d.Points {
				if !p.Time.Equal(firsts[0].Points[i].Time) {
					t.Fatalf("estimated %v, point %d: %v, want %v as with nothing hidden", estimated, i, p.Time, firsts[0].Points[i].Time)
				}
			}
		}
	}
}

func TestDisplayedAt(t *testing.T) {
	act := drawnLine(10, 0)
	points := act.Points[4:]
	times := drawnTimesOf(act, true, nil)
	d := newDisplayed(points, &times, act, "UTC")
	halfway := points[1].Time.Add(points[2].Time.Sub(points[1].Time) / 2)
	want := d.Points[1].Time.Add(d.Points[2].Time.Sub(d.Points[1].Time) / 2)
	if got := d.At(halfway); math.Abs(got.Sub(want).Seconds()) > 0.01 {
		t.Errorf("halfway to the third point: %v, want %v", got, want)
	}
	if got := d.At(act.Points[0].Time); !got.Equal(d.Points[0].Time) {
		t.Errorf("a hidden moment: %v, want the visible start", got)
	}
	if got := d.At(act.Points[9].Time.Add(time.Hour)); !got.Equal(d.Points[5].Time) {
		t.Errorf("past the end: %v", got)
	}
	recorded := newDisplayed(points, nil, act, "UTC")
	if got := recorded.At(halfway); !got.Equal(halfway) || !recorded.Points[0].Time.Equal(points[0].Time) {
		t.Errorf("a recorded track's times changed")
	}
	if _, ok := recorded.Drawing("", "walking"); ok {
		t.Error("a recorded track came out as a drawing")
	}
}

// A copy's drawing reads back as the same points, stretches and times.
func TestDisplayedDrawing(t *testing.T) {
	act := drawnLine(10, 6)
	points := act.Points[2:]
	times := drawnTimesOf(act, true, nil)
	d := newDisplayed(points, &times, act, "UTC")
	drawing, ok := d.Drawing("Old walk", "hiking")
	if !ok || drawing.EndEstimated || len(drawing.Points) != 4 || len(drawing.Legs) != 3 || drawing.Legs[1].Mode != parse.LegGap {
		t.Fatalf("%v %+v", ok, drawing)
	}
	got := drawing.Track()
	if got.TrackType != "hiking" || len(got.Points) != len(d.Points) {
		t.Fatalf("%s, %d points, want %d", got.TrackType, len(got.Points), len(d.Points))
	}
	for i, p := range got.Points {
		if p != d.Points[i] {
			t.Errorf("point %d: %+v, want %+v", i, p, d.Points[i])
		}
	}
}
