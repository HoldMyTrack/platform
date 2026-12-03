package main

import (
	mrand "math/rand"
	"net/url"
	"slices"
	"testing"
)

func TestLibQuery(t *testing.T) {
	for _, c := range []struct {
		s    libState
		want url.Values
	}{
		{libState{page: 1, sort: "started_desc"}, url.Values{"page": {"1"}, "sort": {"started_desc"}}},
		{
			libState{page: 3, sort: "distance_asc", q: "ride", typ: "cycling", minD: 1000.4, maxD: 25000.6, from: "2026-01-01", to: "2026-03-31"},
			url.Values{"page": {"3"}, "sort": {"distance_asc"}, "q": {"ride"}, "types": {"cycling"},
				"min_distance": {"1000"}, "max_distance": {"25001"}, "from": {"2026-01-01"}, "to": {"2026-03-31"}},
		},
		// A Distance filter from 0 m still sends both ends.
		{libState{page: 1, sort: "added_asc", maxD: 500}, url.Values{"page": {"1"}, "sort": {"added_asc"}, "min_distance": {"0"}, "max_distance": {"500"}}},
	} {
		got, err := url.ParseQuery(libQuery(c.s))
		if err != nil || got.Encode() != c.want.Encode() {
			t.Errorf("libQuery(%+v) = %v, want %v", c.s, got, c.want)
		}
	}
}

// Every move keeps the state one the server takes: a page within the results or page 1, a
// known sort, and filters inside the bounds the page reported.
func TestLibStepStaysInBounds(t *testing.T) {
	seen := libSeen{total: 250, minD: 100, maxD: 90000, first: "2024-02-10", last: "2026-11-30", types: []string{"cycling", "hiking"}, words: []string{"morning"}}
	r := mrand.New(mrand.NewSource(1))
	s := libState{page: 1, sort: "started_desc"}
	moves := map[string]int{}
	for range 5000 {
		var name string
		name, s = libStep(s, seen, r)
		moves[name]++
		if s.page < 1 || s.page > 3 {
			t.Fatalf("%s: page %d of 250 tracks", name, s.page)
		}
		if name != "library-page" && s.page != 1 {
			t.Fatalf("%s left page %d", name, s.page)
		}
		if !slices.Contains(librarySorts, s.sort) {
			t.Fatalf("%s: sort %q", name, s.sort)
		}
		if s.maxD != 0 && (s.minD < seen.minD || s.maxD > seen.maxD || s.minD > s.maxD) {
			t.Fatalf("%s: distance %v-%v", name, s.minD, s.maxD)
		}
		if s.from != "" && (s.from < seen.first || s.to > seen.last || s.from > s.to) {
			t.Fatalf("%s: dates %s-%s", name, s.from, s.to)
		}
	}
	for _, m := range []string{"library-page", "library-sort", "library-search", "library-distance", "library-dates", "library-type", "library-clear"} {
		if moves[m] == 0 {
			t.Errorf("never made %s in 5000 moves", m)
		}
	}
}

// With nothing to filter by, a move that needs bounds falls through to clearing.
func TestLibStepWithoutBounds(t *testing.T) {
	r := mrand.New(mrand.NewSource(2))
	s := libState{page: 1, sort: "started_desc"}
	for range 2000 {
		var name string
		name, s = libStep(s, libSeen{}, r)
		switch name {
		case "library-distance", "library-dates", "library-type":
			t.Fatalf("%s without bounds", name)
		}
		if s.page != 1 {
			t.Fatalf("%s: page %d with no tracks", name, s.page)
		}
	}
}

func TestDateBetween(t *testing.T) {
	r := mrand.New(mrand.NewSource(3))
	for range 500 {
		if d := dateBetween("2026-02-27", "2026-03-02", r); d < "2026-02-27" || d > "2026-03-02" {
			t.Fatalf("dateBetween = %s", d)
		}
	}
	if d := dateBetween("2026-05-01", "2026-05-01", r); d != "2026-05-01" {
		t.Errorf("one day: %s", d)
	}
}

func TestDownloadable(t *testing.T) {
	rows := []libRow{{ID: "a"}, {ID: "b", RouteEdit: "pending"}, {ID: "c", RouteEdit: "private"}, {ID: "d", RouteEdit: "no_original"}, {ID: "e", RouteEdit: "bad_times"}}
	if got := downloadable(rows); !slices.Equal(got, []string{"a", "e"}) {
		t.Errorf("downloadable = %v, want [a e]: bad_times blocks only the route editor", got)
	}
}

func TestPageSeen(t *testing.T) {
	lo, hi, first, last := 10.0, 200.0, "2025-01-01", "2026-01-01"
	var p libPage
	p.Total = 7
	p.Bounds.MinDistance, p.Bounds.MaxDistance = &lo, &hi
	p.Bounds.FirstDate, p.Bounds.LastDate = &first, &last
	p.Bounds.Types = []struct {
		Type string `json:"type"`
	}{{"hiking"}}
	p.Tracks = []libRow{{Name: "Evening Walk"}, {Name: ""}}
	s := p.seen(libSeen{words: []string{"morning"}})
	if s.total != 7 || s.minD != lo || s.maxD != hi || s.first != first || s.last != last || !slices.Equal(s.types, []string{"hiking"}) {
		t.Errorf("seen = %+v", s)
	}
	if !slices.Equal(s.words, []string{"morning", "evening"}) {
		t.Errorf("words = %v, want the earlier ones and the first word of each named row", s.words)
	}
}
