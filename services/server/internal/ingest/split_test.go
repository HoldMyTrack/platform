package ingest

// Covers docs/SPEC.md FR-5.9 (splitting).

import (
	"math"
	"slices"
	"testing"
	"time"
)

func ms(v int64) *int64 { return &v }

func TestSplitRangeApply(t *testing.T) {
	points, at := editFixture()
	got := SplitRange{From: ms(at[3]), To: ms(at[6])}.Apply(points, nil)
	if want := []int{3, 4, 5, 6}; !equalInts(survivors(got, at[0]), want) {
		t.Fatalf("piece kept %v, want %v", survivors(got, at[0]), want)
	}
	if got := (SplitRange{}).Apply(points, nil); len(got) != len(points) {
		t.Fatalf("whole range kept %d of %d points", len(got), len(points))
	}
	if got := (SplitRange{To: ms(at[1])}).Apply(points, nil); !equalInts(survivors(got, at[0]), []int{0, 1}) {
		t.Fatalf("open start kept %v", survivors(got, at[0]))
	}
}

// A split made inside a Private location leaves the new end there; Apply clips it off again.
func TestSplitRangeApplyClipsNewEnd(t *testing.T) {
	points, at := editFixture()
	// A zone around points 4–5 only: the original track's ends are outside it.
	zones := []Zone{{Lat: points[4].Lat + 0.00005, Lon: points[4].Lon, RadiusM: 8}}
	got := SplitRange{To: ms(at[5])}.Apply(points, zones)
	if last := got[len(got)-1]; zones[0].contains(last) || last.Time.UnixMilli() >= at[4] {
		t.Fatalf("piece still ends inside the zone, at +%dms", last.Time.UnixMilli()-at[0])
	}
}

func TestCheckSplit(t *testing.T) {
	points, at := editFixture()
	for _, c := range []struct {
		at int64
		ok bool
	}{
		{at[1], true}, {at[8], true}, {at[5], true},
		{at[0], false}, {at[9], false}, {at[0] + 500, true}, {at[0] + 20, false},
	} {
		if err := CheckSplit(points, nil, nil, c.at); (err == nil) != c.ok {
			t.Errorf("split at +%dms: err = %v, want ok=%v", c.at-at[0], err, c.ok)
		}
	}
	// The edit counts: with points 0–2 chopped away, point 4 leaves one side only 3 and 4.
	chop := &RouteEdit{Keep: &[2]int64{at[3], at[9]}}
	if err := CheckSplit(points, nil, chop, at[4]); err != nil {
		t.Errorf("split at 4 after a chop: %v", err)
	}
	if err := CheckSplit(points, nil, chop, at[3]); err != ErrSplitTooClose {
		t.Errorf("split at the chopped track's first point: %v, want ErrSplitTooClose", err)
	}
}

// A walk ending at home, inside a Private location, with one stray fix just outside it as its
// last point: the first clip keeps every point, since the track doesn't end inside. Once the
// stray fix is deleted, the saved track stops short of the circle — but the editor still shows
// the points inside, and a split among them would leave one part with nothing to show.
func TestCheckSplitInsidePrivateLocation(t *testing.T) {
	points, at := editFixture()
	stray := pt(points[0].Lat, points[0].Lon+0.001, points[9].Time.Add(time.Second))
	points = append(points, stray)
	zones := []Zone{{Lat: points[8].Lat, Lon: points[8].Lon, RadiusM: 30}} // points 6–9 inside
	dropStray := &RouteEdit{Drop: []int64{stray.Time.UnixMilli()}}
	if err := CheckSplit(points, zones, dropStray, at[7]); err != ErrSplitHidden {
		t.Errorf("split inside the location: %v, want ErrSplitHidden", err)
	}
	// Well before the location, the later part keeps the points up to a radius short of it.
	if err := CheckSplit(points, zones, dropStray, at[1]); err != nil {
		t.Errorf("split before the location: %v", err)
	}
	// Keeping the stray fix doesn't give the later part a track: one recorded point outside
	// is no line, and a line drawn to it from the circle would point at what the circle hides.
	if err := CheckSplit(points, zones, nil, at[7]); err != ErrSplitHidden {
		t.Errorf("split inside the location, stray fix kept: %v, want ErrSplitHidden", err)
	}
}

// A split between two recorded points: both pieces meet at a point on the line, so a drawing of
// two points splits into two halves.
func TestSplitBetweenPoints(t *testing.T) {
	all, at := editFixture()
	points := all[:2]
	elev := func(v float32) *float32 { return &v }
	points[0].Elevation, points[1].Elevation = elev(100), elev(110)
	mid := at[0] + 500
	for _, side := range []SplitRange{{To: &mid}, {From: &mid}} {
		got := side.Apply(points, nil)
		if len(got) != 2 {
			t.Fatalf("piece %+v has %d points, want 2", side, len(got))
		}
		end := got[1]
		if side.From != nil {
			end = got[0]
		}
		if end.Time.UnixMilli() != mid || math.Abs(end.Lat-52.00005) > 1e-9 || end.Elevation == nil || *end.Elevation != 105 {
			t.Errorf("piece %+v meets the other at %+v", side, end)
		}
	}
	if err := CheckSplit(points, nil, nil, mid); err != nil {
		t.Errorf("split halfway along a leg: %v", err)
	}

	gap := slices.Clone(points)
	gap[1].Break = true
	if got := (SplitRange{To: &mid}).Apply(gap, nil); len(got) != 1 {
		t.Errorf("a split in a gap placed a point there: %d points", len(got))
	}
	early := at[0] - 500
	if got := (SplitRange{From: &early}).Apply(points, nil); len(got) != 2 {
		t.Errorf("a range starting before the track has %d points, want its 2", len(got))
	}
}

// A split at an added point: each piece has the point once, where it was added, and a reset
// piece ends on the line as recorded.
func TestSplitAtAnAddedPoint(t *testing.T) {
	points, at := editFixture()
	mid := at[4] + 500
	edit := RouteEdit{Add: map[int64][2]float64{mid: {13.001, 52.00045}}}
	for _, side := range []SplitRange{{To: &mid}, {From: &mid}} {
		own := side.Apply(points, nil)
		piece := edit.ForPiece(side, own)
		if len(piece.Add) != 0 || len(piece.Move) != 1 {
			t.Fatalf("piece %+v edit = %+v, want the added point moved to", side, piece)
		}
		got := piece.Apply(own)
		if len(got) != len(own) {
			t.Fatalf("piece %+v has %d points, want %d", side, len(got), len(own))
		}
		end := got[len(got)-1]
		if side.From != nil {
			end = got[0]
		}
		if end.Lon != 13.001 || end.Time.UnixMilli() != mid {
			t.Errorf("piece %+v ends at %+v, want the added point", side, end)
		}
	}
	if len(edit.Add) != 1 || edit.Move != nil {
		t.Error("ForPiece must not change the edit it is called on")
	}
}

// Fixes that drifted into a Private location, replaced by a path outside it, and a split at one
// of the path's points: each piece reaches the split, though the recorded line there is hidden,
// and nothing recorded inside comes back.
func TestSplitAtAnAddedPointOverHiddenFixes(t *testing.T) {
	points := line(52, 13, 31, 10)
	zones := []Zone{{Lat: points[15].Lat, Lon: 13, RadiusM: 45, Salt: "s"}} // points 11 to 19
	between := func(i int) int64 { return points[i].Time.UnixMilli() + 500 }
	mid := between(14)
	edit := RouteEdit{Add: map[int64][2]float64{}}
	for i := 11; i < 20; i++ {
		edit.Drop = append(edit.Drop, points[i].Time.UnixMilli())
	}
	for _, i := range []int{12, 14, 17} {
		edit.Add[between(i)] = [2]float64{13.0015, points[i].Lat}
	}
	for _, side := range []SplitRange{{To: &mid}, {From: &mid}} {
		own := side.applyUnder(&edit, points, zones)
		if len(own) < 2 || own[0].Time.UnixMilli() == mid || own[len(own)-1].Time.UnixMilli() == mid {
			t.Fatalf("piece %+v: the recorded end isn't hidden in %+v", side, own)
		}
		got := edit.ForPiece(side, own).ApplyClipped(own, zones)
		end, other := got[len(got)-1], got[0]
		if side.From != nil {
			end, other = other, end
		}
		if end.Time.UnixMilli() != mid || end.Lon != 13.0015 {
			t.Errorf("piece %+v ends at %+v, want the split's point", side, end)
		}
		if other.Lon != 13 {
			t.Errorf("piece %+v lost its recorded part: %+v", side, other)
		}
		for _, p := range got {
			if zones[0].contains(p) {
				t.Errorf("piece %+v shows %+v, inside the location", side, p)
			}
		}
	}
	if err := CheckSplit(points, zones, &edit, mid); err != nil {
		t.Errorf("split: %v", err)
	}
	// Added inside the location, the split's point is hidden like any other.
	edit.Add[mid] = [2]float64{13, points[15].Lat}
	own := SplitRange{To: &mid}.applyUnder(&edit, points, zones)
	for _, p := range edit.ForPiece(SplitRange{To: &mid}, own).ApplyClipped(own, zones) {
		if zones[0].contains(p) {
			t.Errorf("the piece shows %+v, inside the location", p)
		}
	}
}
