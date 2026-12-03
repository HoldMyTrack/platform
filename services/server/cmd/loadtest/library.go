package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	mrand "math/rand"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// The Library page (SPEC.md FR-17): GET /v2/tracks?page= with its sorts and filters, and
// GET /v2/tracks/gpx of a page's tracks.

var librarySorts = []string{"started_desc", "started_asc", "added_desc", "added_asc", "distance_desc", "distance_asc", "moving_desc", "moving_asc"}

// libPageSize is the server's trackPageSize, the rows a page holds and the most tracks one
// GPX download takes.
const libPageSize = 100

// libState is what one person's Library shows: the page, the sort and the filters.
type libState struct {
	page       int
	sort       string
	q          string
	typ        string
	minD, maxD float64 // meters; both zero is no Distance filter
	from, to   string
}

// libSeen is what the last response told the person: how many tracks pass, the filters'
// bounds, and words from the rows' names to search for.
type libSeen struct {
	total int
	minD  float64
	maxD  float64
	first string
	last  string
	types []string
	words []string
}

// libStep is the person's next move: mostly the next page, otherwise a new sort or one filter
// set from what the page offers, or every filter cleared. Every move but paging starts again
// at page 1, as the web does. It returns the move's name, the report's row for it.
func libStep(s libState, seen libSeen, r *mrand.Rand) (string, libState) {
	n := r.Intn(100)
	if n < 35 {
		if s.page*libPageSize < seen.total {
			s.page++
		} else {
			s.page = 1
		}
		return "library-page", s
	}
	s.page = 1
	switch {
	case n < 50:
		s.sort = librarySorts[r.Intn(len(librarySorts))]
		return "library-sort", s
	case n < 65:
		s.q = "a"
		if len(seen.words) > 0 {
			s.q = seen.words[r.Intn(len(seen.words))]
		}
		return "library-search", s
	case n < 75 && seen.maxD > seen.minD:
		a := seen.minD + r.Float64()*(seen.maxD-seen.minD)
		b := seen.minD + r.Float64()*(seen.maxD-seen.minD)
		s.minD, s.maxD = min(a, b), max(a, b)
		return "library-distance", s
	case n < 85 && seen.first != "" && seen.last != "":
		s.from, s.to = dateBetween(seen.first, seen.last, r), dateBetween(seen.first, seen.last, r)
		if s.from > s.to {
			s.from, s.to = s.to, s.from
		}
		return "library-dates", s
	case n < 95 && len(seen.types) > 0:
		s.typ = seen.types[r.Intn(len(seen.types))]
		return "library-type", s
	default:
		return "library-clear", libState{page: 1, sort: s.sort}
	}
}

// dateBetween is a random day from first to last, both YYYY-MM-DD.
func dateBetween(first, last string, r *mrand.Rand) string {
	a, err1 := time.Parse(time.DateOnly, first)
	b, err2 := time.Parse(time.DateOnly, last)
	if err1 != nil || err2 != nil || !b.After(a) {
		return first
	}
	days := int(b.Sub(a).Hours()/24) + 1
	return a.AddDate(0, 0, r.Intn(days)).Format(time.DateOnly)
}

// libQuery is the query string apps/web/src/api.ts's listTrackPage sends for s.
func libQuery(s libState) string {
	v := url.Values{"page": {fmt.Sprint(s.page)}, "sort": {s.sort}}
	if s.q != "" {
		v.Set("q", s.q)
	}
	if s.typ != "" {
		v.Set("types", s.typ)
	}
	if s.maxD > 0 {
		v.Set("min_distance", fmt.Sprintf("%.0f", s.minD))
		v.Set("max_distance", fmt.Sprintf("%.0f", s.maxD))
	}
	if s.from != "" {
		v.Set("from", s.from)
		v.Set("to", s.to)
	}
	return v.Encode()
}

// libRow is the part of a TrackRow the scenarios read.
type libRow struct {
	ID        string `json:"id"`
	Name      string `json:"name"`
	RouteEdit string `json:"route_edit"`
}

type libPage struct {
	Tracks []libRow `json:"tracks"`
	Total  int      `json:"total"`
	Bounds struct {
		MinDistance *float64 `json:"min_distance_meters"`
		MaxDistance *float64 `json:"max_distance_meters"`
		FirstDate   *string  `json:"first_date"`
		LastDate    *string  `json:"last_date"`
		Types       []struct {
			Type string `json:"type"`
		} `json:"types"`
	} `json:"bounds"`
}

// seen folds a page into what the person knows. The bounds cover every track of the account,
// so they replace the earlier ones; the words add up.
func (p libPage) seen(prev libSeen) libSeen {
	s := libSeen{total: p.Total, words: prev.words}
	if p.Bounds.MinDistance != nil && p.Bounds.MaxDistance != nil {
		s.minD, s.maxD = *p.Bounds.MinDistance, *p.Bounds.MaxDistance
	}
	if p.Bounds.FirstDate != nil && p.Bounds.LastDate != nil {
		s.first, s.last = *p.Bounds.FirstDate, *p.Bounds.LastDate
	}
	for _, t := range p.Bounds.Types {
		s.types = append(s.types, t.Type)
	}
	for _, r := range p.Tracks {
		if w := strings.Fields(r.Name); len(w) > 0 && len(s.words) < 50 {
			s.words = append(s.words, strings.ToLower(w[0]))
		}
	}
	return s
}

// downloadable is the rows' ids Download takes: not Pending, not entirely inside Private
// locations, and with an original (apps/web/src/api.ts, LibraryTrack.blocked).
func downloadable(rows []libRow) []string {
	var ids []string
	for _, r := range rows {
		switch r.RouteEdit {
		case "pending", "private", "no_original":
		default:
			ids = append(ids, r.ID)
		}
	}
	return ids
}

// fetchPage asks for one Library page and records its latency under name.
func fetchPage(ctx context.Context, st *stats, tok, name string, s libState) (libPage, bool) {
	req, _ := http.NewRequestWithContext(ctx, "GET", *base+"/v2/tracks?"+libQuery(s), nil)
	req.Header.Set("Authorization", "Bearer "+tok)
	t := time.Now()
	resp, err := client.Do(req)
	var p libPage
	code := 0
	if err == nil {
		code = resp.StatusCode
		err = json.NewDecoder(resp.Body).Decode(&p)
		resp.Body.Close()
	}
	if ctx.Err() != nil {
		return p, false
	}
	st.add(name, code, time.Since(t), err)
	return p, err == nil && code == http.StatusOK
}

// library runs vus people in the Library for dur, each pausing 2-5 s between moves to read
// the page.
func library(vus int, dur time.Duration) {
	accts := people()
	st := newStats()
	ctx, cancel := context.WithTimeout(context.Background(), dur)
	defer cancel()
	var wg sync.WaitGroup
	var moves atomic.Int64
	for i := 0; i < vus; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			r := mrand.New(mrand.NewSource(int64(i) + time.Now().UnixNano()))
			tok := accts[i%len(accts)].Token
			time.Sleep(time.Duration(r.Intn(3000)) * time.Millisecond)
			s := libState{page: 1, sort: "started_desc"}
			var seen libSeen
			name := "library-open"
			for ctx.Err() == nil {
				if p, ok := fetchPage(ctx, st, tok, name, s); ok {
					seen = p.seen(seen)
				}
				moves.Add(1)
				time.Sleep(time.Duration(2000+r.Intn(3000)) * time.Millisecond)
				name, s = libStep(s, seen, r)
			}
		}(i)
	}
	report(st, &wg, func() string { return fmt.Sprintf("vus=%d moves=%d", vus, moves.Load()) })
	fmt.Printf("=== FINAL vus=%d dur=%s moves=%d\n", vus, dur, moves.Load())
	st.print()
}

// gpxDownloads has every load account download its newest downloadable tracks, one page's
// worth, all at once. The server takes 60 downloads an hour from an account
// (gpxDownloadsPerHour), with no setting to raise it, so a run makes one each.
func gpxDownloads() {
	st := newStats()
	var wg sync.WaitGroup
	for _, a := range people() {
		wg.Add(1)
		go func(a acct) {
			defer wg.Done()
			ctx := context.Background()
			p, ok := fetchPage(ctx, st, a.Token, "library-open", libState{page: 1, sort: "started_desc"})
			ids := downloadable(p.Tracks)
			if !ok || len(ids) == 0 {
				fmt.Println(a.Email, "no downloadable tracks")
				return
			}
			req, _ := http.NewRequest("GET", *base+"/v2/tracks/gpx?ids="+strings.Join(ids, ","), nil)
			req.Header.Set("Authorization", "Bearer "+a.Token)
			t := time.Now()
			resp, err := upload.Do(req)
			code, size := 0, int64(0)
			var msg []byte
			if err == nil {
				code = resp.StatusCode
				if code == http.StatusOK {
					size, err = io.Copy(io.Discard, resp.Body)
				} else {
					msg, _ = io.ReadAll(resp.Body)
				}
				resp.Body.Close()
			}
			d := time.Since(t)
			st.add("gpx", code, d, err)
			fmt.Printf("%s gpx %d tracks: %d in %s, %.1f MB err=%v %s\n", a.Email, len(ids), code, d.Round(time.Millisecond), float64(size)/1e6, err, trunc(string(msg), 200))
		}(a)
	}
	wg.Wait()
	st.print()
}
