package ingest

// Covers docs/SPEC.md FR-5.7 (Edit track).

import (
	"encoding/json"
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/parse"
)

// editFixture is ten points one second apart, walking north.
func editFixture() ([]parse.Point, []int64) {
	t0 := time.Date(2026, 9, 1, 8, 0, 0, 0, time.UTC)
	points := make([]parse.Point, 10)
	ms := make([]int64, 10)
	for i := range points {
		points[i] = pt(52.0+float64(i)*0.0001, 13.0, t0.Add(time.Duration(i)*time.Second))
		ms[i] = points[i].Time.UnixMilli()
	}
	return points, ms
}

func survivors(points []parse.Point, t0 int64) []int {
	out := make([]int, len(points))
	for i, p := range points {
		out[i] = int((p.Time.UnixMilli() - t0) / 1000)
	}
	return out
}

func equalInts(a, b []int) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

func TestRouteEditApply(t *testing.T) {
	points, ms := editFixture()

	cases := []struct {
		name string
		edit RouteEdit
		want []int
	}{
		{"empty keeps everything", RouteEdit{}, []int{0, 1, 2, 3, 4, 5, 6, 7, 8, 9}},
		{"chop keeps the range inclusive", RouteEdit{Keep: &[2]int64{ms[2], ms[7]}}, []int{2, 3, 4, 5, 6, 7}},
		// A Cut between knobs on points 3 and 7 removes 4..6 and keeps both knob points.
		{"cut removes the inner range", RouteEdit{Remove: [][2]int64{{ms[4], ms[6]}}}, []int{0, 1, 2, 3, 7, 8, 9}},
		{"drop removes single points", RouteEdit{Drop: []int64{ms[0], ms[5]}}, []int{1, 2, 3, 4, 6, 7, 8, 9}},
		{"all three combine", RouteEdit{
			Keep:   &[2]int64{ms[1], ms[8]},
			Remove: [][2]int64{{ms[3], ms[4]}},
			Drop:   []int64{ms[7]},
		}, []int{1, 2, 5, 6, 8}},
	}
	for _, c := range cases {
		got := survivors(c.edit.Apply(points), ms[0])
		if !equalInts(got, c.want) {
			t.Errorf("%s: got %v, want %v", c.name, got, c.want)
		}
	}
}

// The spec addresses points by time, so a different Private location clip — which removes a
// different number of points off each end — must leave the edit meaning the same points.
func TestRouteEditSurvivesDifferentTrim(t *testing.T) {
	points, ms := editFixture()
	edit := RouteEdit{Remove: [][2]int64{{ms[4], ms[5]}}}

	full := survivors(edit.Apply(points), ms[0])
	trimmed := survivors(edit.Apply(points[2:8]), ms[0])
	if !equalInts(full, []int{0, 1, 2, 3, 6, 7, 8, 9}) {
		t.Fatalf("untrimmed: got %v", full)
	}
	if !equalInts(trimmed, []int{2, 3, 6, 7}) {
		t.Errorf("trimmed: got %v, want the same cut applied to what's left", trimmed)
	}
}

// A stray fix outside a Private location keeps ClipEnds from trimming the points after it that
// are back inside; deleting that fix must let the location hide them.
func TestRouteEditApplyClippedReclipsNewEnds(t *testing.T) {
	points := line(41.4, -81.7, 201, 5) // 1 km north, 5 m apart
	zone := Zone{Lat: 41.4, Lon: -81.7, RadiusM: 175}
	stray := points[0]
	stray.Lon += 0.01 // ~830 m east, well outside
	points[0] = stray

	clipped := ClipEnds(points, []Zone{zone})
	if clipped[0] != stray || clipped[1] != points[1] {
		t.Fatal("fixture: the stray fix should stop ClipEnds from trimming the start")
	}
	got := RouteEdit{Drop: []int64{stray.Time.UnixMilli()}}.ApplyClipped(clipped, []Zone{zone})
	if want := expectedStart(points[1:], zone, 's'); got[0] != want {
		t.Errorf("first point %+v, want %+v as a fresh clip would cut it", got[0], want)
	}
	for _, p := range got {
		if zone.contains(p) {
			t.Fatalf("point %+v inside the Private location survived the edit", p)
		}
	}

	// An edit that doesn't touch an already-clipped end leaves it where it was.
	again := RouteEdit{Drop: []int64{points[150].Time.UnixMilli()}}.ApplyClipped(got, []Zone{zone})
	if again[0] != got[0] || len(again) != len(got)-1 {
		t.Errorf("re-clipping moved an end already clipped")
	}
}

func TestRouteEditValidate(t *testing.T) {
	if err := (RouteEdit{Keep: &[2]int64{5, 1}}).Validate(); err == nil {
		t.Error("backwards keep range must be rejected")
	}
	if err := (RouteEdit{Remove: [][2]int64{{9, 3}}}).Validate(); err == nil {
		t.Error("backwards remove range must be rejected")
	}
	if err := (RouteEdit{Keep: &[2]int64{1, 1}, Remove: [][2]int64{{2, 2}}}).Validate(); err != nil {
		t.Errorf("single-instant ranges are valid: %v", err)
	}
	if err := (RouteEdit{Move: map[int64][2]float64{1: {541, 0}}}).Validate(); err == nil {
		t.Error("a point moved off the map must be rejected")
	}
	if err := (RouteEdit{Move: map[int64][2]float64{1: {0, 91}}}).Validate(); err == nil {
		t.Error("a point moved past the pole must be rejected")
	}
	if err := (RouteEdit{Move: map[int64][2]float64{1: {180.5, 0}}}).Validate(); err != nil {
		t.Errorf("a point moved on a track continuing past 180 is valid: %v", err)
	}
	if err := (RouteEdit{Move: map[int64][2]float64{1: {-180, 90}}}).Validate(); err != nil {
		t.Errorf("a point moved to the map's edge is valid: %v", err)
	}
}

// A moved point keeps its time and elevation and takes the new position; a move of a point the
// rest of the edit removes changes nothing, and a move alone is not an empty edit.
func TestRouteEditMove(t *testing.T) {
	points, ms := editFixture()
	elev := float32(120)
	points[4].Elevation = &elev
	edit := RouteEdit{Drop: []int64{ms[2]}, Move: map[int64][2]float64{ms[4]: {13.5, 52.5}, ms[2]: {14, 53}}}
	got := edit.Apply(points)
	if !equalInts(survivors(got, ms[0]), []int{0, 1, 3, 4, 5, 6, 7, 8, 9}) {
		t.Fatalf("move must not change which points survive: %v", survivors(got, ms[0]))
	}
	moved := got[3]
	if moved.Lon != 13.5 || moved.Lat != 52.5 || moved.Elevation == nil || *moved.Elevation != 120 || moved.Time.UnixMilli() != ms[4] {
		t.Errorf("moved point: %+v", moved)
	}
	if points[4].Lon != 13.0 {
		t.Error("Apply must not move the caller's points")
	}
	if (RouteEdit{Move: map[int64][2]float64{ms[1]: {13, 52}}}).IsEmpty() {
		t.Error("a move alone is an edit")
	}
}

// An empty spec round-trips as {} and reads back as empty — the handler stores NULL for it.
func TestRouteEditJSON(t *testing.T) {
	b, err := json.Marshal(RouteEdit{})
	if err != nil || string(b) != "{}" {
		t.Fatalf("empty edit marshals to %s (%v)", b, err)
	}
	var e RouteEdit
	if err := json.Unmarshal([]byte(`{"keep":[1,2],"remove":[[3,4]],"drop":[5]}`), &e); err != nil {
		t.Fatal(err)
	}
	if e.Keep == nil || e.Keep[1] != 2 || len(e.Remove) != 1 || e.Drop[0] != 5 {
		t.Errorf("unexpected decode: %+v", e)
	}
	// Move is keyed by timestamp, which JSON can only carry as an object key string.
	if err := json.Unmarshal([]byte(`{"move":{"1725177600000":[13.5,52.5]}}`), &e); err != nil {
		t.Fatal(err)
	}
	if c, ok := e.Move[1725177600000]; !ok || c != [2]float64{13.5, 52.5} {
		t.Errorf("unexpected move decode: %+v", e.Move)
	}
}

func TestEditableTimestamps(t *testing.T) {
	points, _ := editFixture()
	if err := EditableTimestamps(points); err != nil {
		t.Errorf("a forward-running track must be editable: %v", err)
	}

	repeated := append([]parse.Point(nil), points...)
	repeated[4].Time = repeated[3].Time
	if err := EditableTimestamps(repeated); err != nil {
		t.Errorf("repeated timestamps are tolerated: %v", err)
	}

	backwards := append([]parse.Point(nil), points...)
	backwards[4].Time = backwards[2].Time.Add(-time.Second)
	if err := EditableTimestamps(backwards); err == nil {
		t.Error("a clock running backwards must not be editable")
	}

	untimed := make([]parse.Point, 5)
	if err := EditableTimestamps(untimed); err == nil {
		t.Error("a track with no timestamps must not be editable")
	}
}

// A Cut joins its ends like deleting each point inside it: the join counts toward distance,
// elevation gain and, when it reads as moving, moving time (#949).
func TestMetricsAfterCut(t *testing.T) {
	t0 := time.Date(2026, 9, 1, 8, 0, 0, 0, time.UTC)
	elevation := func(m float32) *float32 { return &m }
	before := pt(52.0001, 13.0, t0.Add(5*time.Second))
	before.Elevation = elevation(100)
	detour := pt(52.05, 13.0, t0.Add(10*time.Minute))
	after := pt(52.0101, 13.0, t0.Add(20*time.Minute))
	after.Elevation = elevation(150)
	points := []parse.Point{pt(52.0, 13.0, t0), before, detour, after}
	cut := RouteEdit{Remove: [][2]int64{{t0.Add(6 * time.Second).UnixMilli(), t0.Add(19 * time.Minute).UnixMilli()}}}

	kept := cut.Apply(points)
	if len(kept) != 3 {
		t.Fatalf("kept %d points, want the detour's removed", len(kept))
	}
	m := computeMetrics(kept)
	if m.distanceM < 1110 || m.distanceM > 1125 {
		t.Errorf("distance = %.1f m, want the walking plus the ~1.1 km join", m.distanceM)
	}
	if m.movingS != m.durationS || m.durationS != 1200 {
		t.Errorf("moving %d s of %d s, want all 1200 s: the join reads as moving", m.movingS, m.durationS)
	}
	if m.elevationGainM != 50 {
		t.Errorf("elevation gain = %.1f m, want the 50 m across the join", m.elevationGainM)
	}
}

// Moving time keeps the sub-second gaps of a millisecond-stamped recording: a 1 Hz walk whose
// fixes come a few milliseconds early or late moves for the whole hour, not half of it.
func TestMovingTimeKeepsSubSecondGaps(t *testing.T) {
	start := time.Date(2026, 9, 1, 8, 0, 0, 0, time.UTC)
	points := []parse.Point{pt(41.4, -81.7, start)}
	at := start
	for i := 1; i <= 3600; i++ {
		jitter := 998 * time.Millisecond
		if i%2 == 0 {
			jitter = 1002 * time.Millisecond
		}
		at = at.Add(jitter)
		points = append(points, pt(41.4+float64(i)*1.4/111195, -81.7, at)) // 1.4 m a fix
	}
	if m := computeMetrics(points); m.movingS != 3600 {
		t.Fatalf("moving %d s, want 3600", m.movingS)
	}
}

// Moving time is rounded where elapsed time is cut, so it never comes out longer than elapsed.
func TestMovingTimeNeverPastElapsed(t *testing.T) {
	start := time.Date(2026, 9, 1, 8, 0, 0, 0, time.UTC)
	points := []parse.Point{pt(41.4, -81.7, start), pt(41.4001, -81.7, start.Add(10600*time.Millisecond))}
	if m := computeMetrics(points); m.movingS > m.durationS {
		t.Fatalf("moving %d s past elapsed %d s", m.movingS, m.durationS)
	}
}

// A section bridged along paths: the new points are timed among the bad fixes they replace, and
// take the elevation of the good ones on either side of them all. A split at one of them does too,
// in both pieces.
func TestRouteEditAddPassesOverWhatIsTakenOut(t *testing.T) {
	points, at := editFixture()
	elevation := func(m float32) *float32 { return &m }
	for i := range points {
		points[i].Elevation = elevation(100)
	}
	for _, i := range []int{3, 4, 5} {
		points[i].Elevation = elevation(800)
	}
	mid := at[4] + 500
	edit := RouteEdit{
		Remove: [][2]int64{{at[3], at[3]}, {at[4], at[4]}},
		Drop:   []int64{at[5]},
		Add:    map[int64][2]float64{at[3] + 500: {13.001, 52.00035}, mid: {13.001, 52.00045}, at[5] + 500: {13.001, 52.00055}},
	}
	flat := func(name string, got []parse.Point, want int) {
		t.Helper()
		if len(got) != want {
			t.Errorf("%s: %d points, want %d", name, len(got), want)
		}
		for _, p := range got {
			if p.Elevation == nil || *p.Elevation != 100 {
				t.Errorf("%s: elevation %v at %v, want 100", name, p.Elevation, p.Time)
			}
		}
	}
	flat("whole", edit.Apply(points), len(points))
	for name, side := range map[string]SplitRange{"first": {To: &mid}, "second": {From: &mid}} {
		piece := edit.ForPiece(side)
		want := 5 // three recorded before the section, two new
		if side.From != nil {
			want = len(points) - 6 + 2
		}
		flat(name, piece.Apply(side.applyUnder(&piece, points, nil)), want)
	}
	// Chopped at a new point, it still has the recorded ones outside the Chop to go by.
	chop := RouteEdit{Keep: &[2]int64{mid, at[7]}, Add: map[int64][2]float64{mid: {13.001, 52.00045}}}
	if got := chop.Apply(points); got[0].Elevation == nil || *got[0].Elevation != 800 {
		t.Errorf("chopped at a new point: elevation %v, want 800", got[0].Elevation)
	}
}
