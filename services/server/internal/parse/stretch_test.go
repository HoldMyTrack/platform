package parse

import (
	"testing"
	"time"
)

func stretchPoints(breaks ...bool) []Point {
	t0 := time.Date(2026, 9, 1, 8, 0, 0, 0, time.UTC)
	points := make([]Point, len(breaks))
	for i, b := range breaks {
		points[i] = Point{Lat: float64(i), Time: t0.Add(time.Duration(i) * time.Second), Break: b}
	}
	return points
}

func lens(stretches [][]Point) []int {
	out := make([]int, len(stretches))
	for i, s := range stretches {
		out[i] = len(s)
	}
	return out
}

func TestStretches(t *testing.T) {
	for _, c := range []struct {
		name   string
		breaks []bool
		want   []int
	}{
		{"none", nil, []int{}},
		{"one stretch", []bool{false, false, false}, []int{3}},
		{"a Break on the first point means nothing", []bool{true, false}, []int{2}},
		{"two", []bool{false, false, true, false}, []int{2, 2}},
		{"a one-point stretch", []bool{false, true, true, false}, []int{1, 1, 2}},
	} {
		if got := lens(Stretches(stretchPoints(c.breaks...))); !equalInts(got, c.want) {
			t.Errorf("%s: stretch lengths %v, want %v", c.name, got, c.want)
		}
	}
}

// Deleting the first point after a pause leaves the pause before the next point kept.
func TestFilterCarriesBreak(t *testing.T) {
	points := stretchPoints(false, false, true, false, false)
	kept := Filter(points, func(p *Point) bool { return p.Lat != 2 })
	if got := lens(Stretches(kept)); !equalInts(got, []int{2, 2}) {
		t.Fatalf("stretch lengths %v, want [2 2]", got)
	}
	if !kept[2].Break || kept[2].Lat != 3 {
		t.Errorf("point %v, want the one after the dropped Break to carry it", kept[2])
	}
	// The whole second stretch gone: the carried Break has nothing to land on.
	kept = Filter(points, func(p *Point) bool { return p.Lat < 2 })
	if got := lens(Stretches(kept)); !equalInts(got, []int{2}) {
		t.Errorf("stretch lengths %v, want [2]", got)
	}
	if points[2].Lat != 2 || !points[2].Break {
		t.Error("Filter changed its input")
	}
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

func TestHasLine(t *testing.T) {
	at := func(m float64, brk bool) Point { return Point{Lat: m / 111195, Break: brk} }
	for name, tc := range map[string]struct {
		points []Point
		want   bool
	}{
		"nothing":                   {nil, false},
		"one point":                 {[]Point{at(0, false)}, false},
		"one place twice":           {[]Point{at(0, false), at(0, false)}, false},
		"under a meter":             {[]Point{at(0, false), at(0.9, false)}, false},
		"over a meter":              {[]Point{at(0, false), at(1.1, false)}, true},
		"over a meter, there, back": {[]Point{at(0, false), at(0.6, false), at(0, false)}, true},
		"a gap between two points":  {[]Point{at(0, false), at(500, true)}, false},
		"short stretches":           {[]Point{at(0, false), at(0.6, false), at(500, true), at(500.6, false)}, false},
	} {
		if got := HasLine(tc.points); got != tc.want {
			t.Errorf("%s: %v", name, got)
		}
	}
}
