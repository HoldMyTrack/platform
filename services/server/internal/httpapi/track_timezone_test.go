package httpapi

// Covers docs/SPEC.md FR-3.7 (a track's own timezone).

import (
	"context"
	"net/http"
	"slices"
	"testing"
	"time"
)

// Every day a track is grouped or filtered by is the local date where it was recorded
// (IMPLEMENTATION.md §4.30), not the account's, and its row names that zone: for an account on
// New York time, a run at 07:30 on 10 March in Tokyo (22:30 on the 9th in New York) is on the
// 10th everywhere.
func TestTracksGroupByTheirOwnTimezone(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	if _, err := d.pool.Exec(context.Background(), `UPDATE users SET timezone = 'America/New_York' WHERE id = $1`, me.id); err != nil {
		t.Fatal(err)
	}
	here := [2]float64{-81.60, 41.30}
	tokyo := d.newTrack(me, testTrack{trackType: "running", distanceMeters: 5000, durationSecs: 1800, at: &here,
		startedAt: time.Date(2026, 3, 9, 22, 30, 0, 0, time.UTC), timezone: "Asia/Tokyo"})
	// 23:30 on 9 March in New York, the account's own zone: the 10th in UTC, the 9th here.
	home := d.newTrack(me, testTrack{trackType: "walking", distanceMeters: 2000, durationSecs: 1200, at: &here,
		startedAt: time.Date(2026, 3, 10, 3, 30, 0, 0, time.UTC)})

	list := func(query string) []string {
		t.Helper()
		var resp tracksResponse
		d.decode(d.do(me, "GET", "/v2/tracks?"+query, nil), http.StatusOK, &resp)
		ids := []string{}
		for _, a := range resp.Tracks {
			ids = append(ids, a.ID)
		}
		return ids
	}
	for query, want := range map[string][]string{
		"from=2026-03-10&to=2026-03-10": {tokyo},
		"from=2026-03-09&to=2026-03-09": {home},
		"from=2026-03-09":               {home, tokyo},
		"to=2026-03-09":                 {home},
	} {
		if got := list(query); !slices.Equal(got, want) {
			t.Errorf("list ?%s = %v, want %v", query, got, want)
		}
	}

	// Each row names its zone, for a client to show its times in.
	for _, a := range d.listTracks(me) {
		if want := map[string]string{tokyo: "Asia/Tokyo", home: "America/New_York"}[a.ID]; a.Timezone != want {
			t.Errorf("track %s: timezone %q, want %q", a.ID, a.Timezone, want)
		}
	}

	var hist trackHistogramResponse
	d.decode(d.do(me, "GET", "/v2/tracks/histogram?from=2026-03-01&to=2026-03-31", nil), http.StatusOK, &hist)
	if len(hist.Buckets) != 2 || hist.Buckets[0].Date != "2026-03-09" || hist.Buckets[1].Date != "2026-03-10" || hist.Earliest != "2026-03-09" {
		t.Errorf("histogram %+v, want the 9th and the 10th, earliest the 9th", hist)
	}
	d.decode(d.do(me, "GET", "/v2/tracks/histogram?days=5&before=2026-03-10", nil), http.StatusOK, &hist)
	if len(hist.Buckets) != 1 || hist.Buckets[0].Date != "2026-03-09" {
		t.Errorf("days before the 10th %+v, want the 9th alone", hist.Buckets)
	}

	periods, err := d.srv.trackTrends(context.Background(), me.id, "week", time.Date(2026, 3, 1, 0, 0, 0, 0, time.UTC), time.Date(2026, 4, 1, 0, 0, 0, 0, time.UTC))
	if err != nil {
		t.Fatal(err)
	}
	// Monday the 9th's week holds both; the weeks of February 23 to March 30 are the window's.
	if len(periods) != 6 || periods[2].PeriodStart != "2026-03-09" || periods[2].Count != 2 {
		t.Errorf("trends %+v, want both in the week of the 9th", periods)
	}
}

// Every row says when its track started on the clock there, from the server's zone history: in 1965
// Oslo kept summer time and Berlin didn't, and a browser's data can give Oslo Berlin's clock.
func TestTrackRowsCarryTheirLocalStart(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	at := time.Date(1965, 7, 3, 22, 0, 0, 0, time.UTC)
	id := d.newTrack(me, testTrack{trackType: "walking", durationSecs: 3600, startedAt: at, timezone: "Europe/Oslo"})
	const want = "1965-07-04T00:00:00"

	if list := d.listTracks(me); len(list) != 1 || list[0].StartedLocal != want {
		t.Errorf("list %+v, want %s", list, want)
	}
	var one tracksResponse
	d.decode(d.do(me, http.MethodGet, "/v2/tracks/"+id, nil), http.StatusOK, &one)
	if len(one.Tracks) != 1 || one.Tracks[0].StartedLocal != want {
		t.Errorf("track %+v, want %s", one.Tracks, want)
	}
	var area areaResponse
	d.decode(d.do(me, http.MethodGet, "/v2/tracks/area?limit=10", nil), http.StatusOK, &area)
	if len(area.Tracks) != 1 || area.Tracks[0].StartedLocal != want {
		t.Errorf("area %+v, want %s", area.Tracks, want)
	}
	var overlaps overlapsResponse
	d.decode(d.do(me, http.MethodPost, "/v2/tracks/overlaps", map[string]any{"spans": []map[string]any{
		{"key": "copy", "start": at, "end": at.Add(time.Hour)},
	}}), http.StatusOK, &overlaps)
	if len(overlaps.Overlaps) != 1 || overlaps.Overlaps[0].StartedLocal != want {
		t.Errorf("overlaps %+v, want %s", overlaps.Overlaps, want)
	}
}
