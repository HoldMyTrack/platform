package pathserver

import (
	"bytes"
	"context"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

var (
	from = Point{Lat: 41.5085, Lon: -81.6125}
	to   = Point{Lat: 41.5120, Lon: -81.6075}
)

const park = `{"type":"FeatureCollection","features":[{"geometry":{"type":"LineString","coordinates":[[-81.612423,41.508453,206.0],[-81.61,41.51,207],[-81.607481,41.511996,207.0]]}}]}`

func brouter(t *testing.T, h http.HandlerFunc) (*Service, *bytes.Buffer) {
	t.Helper()
	srv := httptest.NewServer(h)
	t.Cleanup(srv.Close)
	var logged bytes.Buffer
	return New(srv.URL, slog.New(slog.NewTextHandler(&logged, nil))), &logged
}

func TestKinds(t *testing.T) {
	for _, k := range Kinds {
		if got, ok := KindByID(k.ID); !ok || got != k || k.profile == "" {
			t.Errorf("KindByID(%q) = %v, %v", k.ID, got, ok)
		}
	}
	if _, ok := KindByID("rail"); ok {
		t.Error("a kind not on offer")
	}
}

func TestLegFound(t *testing.T) {
	var asked url.Values
	s, _ := brouter(t, func(w http.ResponseWriter, r *http.Request) {
		asked = r.URL.Query()
		_, _ = w.Write([]byte(park))
	})
	path, result := s.Leg(context.Background(), Caller{Key: "me"}, from, to, Kinds[1], 0)
	if result != Found || len(path) != 3 || path[0] != [2]float64{-81.612423, 41.508453} {
		t.Fatalf("got %v %v", result, path)
	}
	if asked.Get("lonlats") != "-81.612500,41.508500|-81.607500,41.512000" || asked.Get("profile") != "trekking" {
		t.Errorf("asked %v", asked)
	}
}

// Every answer that isn't a path between the points, by what BRouter said; a failure is logged
// without the points.
func TestLegNotFound(t *testing.T) {
	line := func(coords string) string {
		return `{"features":[{"geometry":{"coordinates":[` + coords + `]}}]}`
	}
	for _, tc := range []struct {
		name   string
		status int
		body   string
		want   Result
	}{
		{"open sea, no file", 400, "datafile W80_N40.rd5 not found\n", NoPath},
		{"no way near", 400, "from-position not mapped in existing datafile", NoPath},
		{"an island", 400, "target island detected for section 0", NoPath},
		{"no track", 400, "no track found at pass=0", NoPath},
		{"starts kilometers off", 200, line("[-81.594,41.5625,190],[-81.607481,41.511996,207]"), NoPath},
		{"ends kilometers off", 200, line("[-81.612423,41.508453,206],[-81.5935,41.563,189]"), NoPath},
		{"both nearest one spot", 200, `{"features":[{"properties":{"track-length": "0"},"geometry":{"type":"LineString"
			"coordinates":[]}}]}`, NoPath},
		{"an index error away from the edge", 400, "Index -1 out of bounds for length 1024", Unavailable},
		{"one point", 200, line("[-81.612423,41.508453,206]"), NoPath},
		{"too slow", 400, "operation killed by thread-priority-watchdog after 2 seconds", Unavailable},
		{"unreadable data", 400, "error reading datafile W85_N40.rd5: java.io.IOException", Unavailable},
		{"no data installed", 400, "segment directory /data/segments4 does not exist", Unavailable},
		{"broken", 500, "", Unavailable},
		{"not GeoJSON", 200, "<html>", Unavailable},
		{"no feature", 200, `{"features":[]}`, Unavailable},
		{"half a position", 200, line("[1]"), Unavailable},
	} {
		s, logged := brouter(t, func(w http.ResponseWriter, _ *http.Request) {
			w.WriteHeader(tc.status)
			_, _ = w.Write([]byte(tc.body))
		})
		path, result := s.Leg(context.Background(), Caller{Key: "me"}, from, to, Kinds[0], 0)
		if result != tc.want || path != nil {
			t.Errorf("%s: got %v %v, want %v", tc.name, result, path, tc.want)
		}
		if (logged.Len() > 0) != (tc.want == Unavailable) {
			t.Errorf("%s: logged %q", tc.name, logged)
		}
	}
}

// A search that runs out of time is no path, so it isn't asked for again, and is logged, without
// the points, in case it is the server that is slow.
func TestLegOutOfTime(t *testing.T) {
	s, logged := brouter(t, func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusBadRequest)
		_, _ = w.Write([]byte("pass0 timeout after 10 seconds\n"))
	})
	if _, result := s.Leg(context.Background(), Caller{Key: "me"}, from, to, Kinds[2], 0); result != NoPath {
		t.Errorf("got %v", result)
	}
	if l := logged.String(); !strings.Contains(l, "level=WARN") || strings.Contains(l, "41.5") {
		t.Errorf("logged %q", l)
	}
}

func TestLegServerDown(t *testing.T) {
	s, logged := brouter(t, nil)
	s.baseURL = "http://127.0.0.1:1"
	if _, result := s.Leg(context.Background(), Caller{Key: "me"}, from, to, Kinds[0], 0); result != Unavailable {
		t.Errorf("got %v", result)
	}
	if logged.Len() == 0 || strings.Contains(logged.String(), "41.5") || strings.Contains(logged.String(), "lonlats") {
		t.Errorf("logged %q", logged)
	}
	if _, result := New("", slog.Default()).Leg(context.Background(), Caller{Key: "me"}, from, to, Kinds[0], 0); result != Unavailable {
		t.Errorf("off: got %v", result)
	}
}

func TestLegAcrossTheAntimeridian(t *testing.T) {
	s, _ := brouter(t, func(http.ResponseWriter, *http.Request) { t.Error("asked") })
	if _, result := s.Leg(context.Background(), Caller{Key: "me"}, Point{-17, 179.99}, Point{-17, -179.99}, Kinds[0], 0); result != NoPath {
		t.Errorf("got %v", result)
	}
}

// BRouter fails on an index where its search for ways near a point reaches past -180°.
func TestLegAtTheWestEdge(t *testing.T) {
	s, logged := brouter(t, func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusBadRequest)
		_, _ = w.Write([]byte("Index -1 out of bounds for length 1024"))
	})
	if _, result := s.Leg(context.Background(), Caller{Key: "me"}, Point{66, -179.95}, Point{66.1, -179.9}, Kinds[0], 0); result != NoPath || logged.Len() > 0 {
		t.Errorf("got %v, logged %q", result, logged)
	}
}

func TestTooLong(t *testing.T) {
	for id, km := range map[string]float64{"trails": 30, "bike": 30, "roads": 200} {
		kind, _ := KindByID(id)
		north := func(km float64) Point { return Point{Lat: km / 111.2} }
		if kind.TooLong(Point{}, north(km-1)) || !kind.TooLong(Point{}, north(km+1)) {
			t.Errorf("%s: the limit isn't %g km", id, km)
		}
	}
}

// One long leg at a time, whoever asks, so the other slot stays with the short ones.
func TestLongLegsShareASlot(t *testing.T) {
	started, finish := make(chan struct{}, 10), make(chan struct{})
	s, _ := brouter(t, func(w http.ResponseWriter, _ *http.Request) {
		started <- struct{}{}
		<-finish
		_, _ = w.Write([]byte(park))
	})
	s.slotWait = 50 * time.Millisecond
	roads := Kinds[2]
	far := Point{Lat: from.Lat + 1, Lon: from.Lon}
	done := make(chan Result, 2)
	go func() { _, r := s.Leg(context.Background(), Caller{Key: "a"}, from, far, roads, 0); done <- r }()
	<-started
	if _, r := s.Leg(context.Background(), Caller{Key: "b"}, from, far, roads, 0); r != Unavailable {
		t.Errorf("a second long leg: %v", r)
	}
	go func() { _, r := s.Leg(context.Background(), Caller{Key: "c"}, from, to, roads, 0); done <- r }()
	select {
	case <-started:
	case <-time.After(5 * time.Second):
		t.Error("a short leg had no slot beside a long one")
	}
	close(finish)
	<-done
	<-done
}

// BRouter never has more than its slots at once, an account never more than one of them, and a
// slot stays taken while BRouter works for a caller that has gone.
func TestSlots(t *testing.T) {
	started, finish := make(chan struct{}, 10), make(chan struct{})
	s, _ := brouter(t, func(w http.ResponseWriter, _ *http.Request) {
		started <- struct{}{}
		<-finish
		_, _ = w.Write([]byte(park))
	})
	s.slotWait = 50 * time.Millisecond
	results := make(chan Result, 2)
	leg := func(ctx context.Context, account string) Result {
		_, r := s.Leg(ctx, Caller{Key: account}, from, to, Kinds[0], 0)
		return r
	}
	ctx, leave := context.WithCancel(context.Background())
	go func() { results <- leg(ctx, "a") }()
	<-started
	leave()
	if r := leg(context.Background(), "a"); r != Unavailable {
		t.Errorf("an account's second leg: %v", r)
	}
	go func() { results <- leg(context.Background(), "b") }()
	<-started
	if r := leg(context.Background(), "c"); r != Unavailable {
		t.Errorf("past the slots: %v", r)
	}
	close(finish)
	for range 2 {
		if r := <-results; r != Found {
			t.Errorf("a leg that held a slot: %v", r)
		}
	}
	if r := leg(context.Background(), "a"); r != Found {
		t.Errorf("once they're free: %v", r)
	}
	if len(started) != 1 {
		t.Errorf("asked %d times after the first two, want 1", len(started))
	}
	if n := len(s.turns.turns); n != 0 {
		t.Errorf("%d accounts kept with no leg", n)
	}
}

// An account's legs sent together are answered one after another.
func TestLegsTakeTurns(t *testing.T) {
	var now, most atomic.Int32
	s, _ := brouter(t, func(w http.ResponseWriter, _ *http.Request) {
		if n := now.Add(1); n > most.Load() {
			most.Store(n)
		}
		time.Sleep(5 * time.Millisecond)
		now.Add(-1)
		_, _ = w.Write([]byte(park))
	})
	var wg sync.WaitGroup
	for range 8 {
		wg.Go(func() {
			if _, r := s.Leg(context.Background(), Caller{Key: "me"}, from, to, Kinds[0], 0); r != Found {
				t.Errorf("got %v", r)
			}
		})
	}
	wg.Wait()
	if most.Load() != 1 {
		t.Errorf("%d of one account's legs at once", most.Load())
	}
}

// Demo visitors take one slot between them and turns at it, so one with a queue of legs neither
// takes a signed-in account's slot nor keeps another visitor waiting for all of them.
func TestDemoVisitorsShareASlot(t *testing.T) {
	started, finish := make(chan struct{}, 10), make(chan struct{})
	s, _ := brouter(t, func(w http.ResponseWriter, _ *http.Request) {
		started <- struct{}{}
		<-finish
		_, _ = w.Write([]byte(park))
	})
	answered := make(chan string, 10)
	leg := func(c Caller) {
		if _, r := s.Leg(context.Background(), c, from, to, Kinds[0], 0); r != Found {
			t.Errorf("%s: %v", c.Key, r)
		}
		answered <- c.Key
	}
	queued := func(key string, legs int) {
		t.Helper()
		for range 500 {
			s.turns.mu.Lock()
			n := 0
			if q := s.turns.turns[key]; q != nil {
				n = q.legs
			}
			s.turns.mu.Unlock()
			if n == legs {
				time.Sleep(10 * time.Millisecond) // from its turn to the demo's slot
				return
			}
			time.Sleep(time.Millisecond)
		}
		t.Fatalf("%s never had %d legs", key, legs)
	}
	busy, other := Caller{Key: "ip:1", Demo: true}, Caller{Key: "ip:2", Demo: true}
	go leg(busy)
	<-started
	for range 3 {
		go leg(busy)
	}
	queued(busy.Key, 4)
	go leg(other)
	queued(other.Key, 1)
	go leg(Caller{Key: "account"})
	<-started // the second slot is the account's
	if len(started) != 0 {
		t.Error("the demo has more than one slot")
	}
	close(finish)
	place := 0
	for i := range 6 {
		if <-answered == other.Key {
			place = i
		}
	}
	if place > 3 {
		t.Errorf("the other visitor was answered %dth, after the busy one's queue", place+1)
	}
}

// How far off its path a point may be is the caller's to say, within bounds.
func TestJoinsWithin(t *testing.T) {
	// The path ends about 1,000 m north of to.
	from, to := Point{41.5, -81.6}, Point{41.6, -81.6}
	path := [][2]float64{{-81.6, 41.5}, {-81.6, 41.609}}
	for snapM, want := range map[float64]bool{0: false, 900: false, 1100: true, 1e9: true} {
		if got := joins(path, from, to, snapM); got != want {
			t.Errorf("within %g m: %v, want %v", snapM, got, want)
		}
	}
	if joins([][2]float64{{-81.6, 41.5}, {-81.6, 41.62}}, from, to, 1e9) {
		t.Error("a path ending 2 km off joins")
	}
	if !joins([][2]float64{{-81.6, 41.5}, {-81.6, 41.602}}, from, to, 0) {
		t.Error("a path ending 220 m off doesn't join")
	}
}
