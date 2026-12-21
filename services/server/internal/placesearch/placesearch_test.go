package placesearch

// Covers docs/SPEC.md FR-4.15 (place search).

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestNormalize(t *testing.T) {
	for _, tc := range []struct {
		in, want string
		ok       bool
	}{
		{"  Berlin  ", "Berlin", true},
		{"12   Main\tStreet", "12 Main Street", true},
		{"   ", "", false},
		{strings.Repeat("я", MaxTextLen), strings.Repeat("я", MaxTextLen), true},
		{strings.Repeat("я", MaxTextLen+1), "", false},
		{"a\x00b", "", false},
		{"Main\x07Street", "", false},
		{"\xffBerlin", "", false},
	} {
		if got, ok := Normalize(tc.in); got != tc.want || ok != tc.ok {
			t.Errorf("Normalize(%q) = %q, %v; want %q, %v", tc.in, got, ok, tc.want, tc.ok)
		}
	}
}

func TestParseView(t *testing.T) {
	v, err := ParseView("13.4012,52.5101,13.4291,52.5299")
	if err != nil || *v != (BBox{13.4, 52.51, 13.43, 52.53}) {
		t.Fatalf("rounded outward: %v, %v", v, err)
	}
	if v, err := ParseView("-0.001,-0.001,0.001,0.001"); err != nil || *v != (BBox{-0.01, -0.01, 0.01, 0.01}) {
		t.Fatalf("around zero: %v, %v", v, err)
	}
	if v, err := ParseView("-346.6,52.51,-346.57,52.53"); err != nil || *v != (BBox{13.4, 52.51, 13.43, 52.53}) {
		t.Fatalf("panned once around the world: %v, %v", v, err)
	}
	if v, err := ParseView("179.995,89.6,180,89.995"); err != nil || *v != (BBox{179.99, 89.6, 180, 90}) {
		t.Fatalf("clamped: %v, %v", v, err)
	}
	// Nominatim would read these as the box outside the view, so they go as none.
	for _, across := range []string{"179.9,-17,-179.9,-16.9", "179.9,-17,180.1,-16.9", "-180.1,-17,-179.9,-16.9", "-180,89.8,180,89.9", "-200,89.8,200,89.9"} {
		if v, err := ParseView(across); v != nil || err != nil {
			t.Errorf("ParseView(%q) = %v, %v; want no view", across, v, err)
		}
	}
	// Up to MaxViewKm each way, in km wherever it is: Nominatim drops places outside a larger view.
	for _, near := range []string{
		"-81.45,40.5,-80.95,40.9", // Ohio: 42 by 44 km
		"24.6,60,25.32,60.3",      // Helsinki: 0.72° of longitude is 40 km
	} {
		if v, err := ParseView(near); err != nil || v == nil {
			t.Errorf("ParseView(%q) = %v, %v; want a view", near, v, err)
		}
	}
	for _, wide := range []string{
		"-81.2,40.3,-80.2,40.6", // Ohio: 84 km wide
		"-81.2,40.4,-81,40.86",  // 51 km tall
		"24.6,60,25.55,60.3",    // Helsinki: 0.95° of longitude is 53 km
		"-10,36,30,60",          // Europe
	} {
		if v, err := ParseView(wide); v != nil || err != nil {
			t.Errorf("ParseView(%q) = %v, %v; want no view", wide, v, err)
		}
	}
	for _, flat := range []string{"10,50,11,50", "10,50,10,51"} {
		if v, err := ParseView(flat); v != nil || err != nil {
			t.Errorf("a map with no height or width, %q: %v, %v; want no view", flat, v, err)
		}
	}
	if v, err := ParseView(""); v != nil || err != nil {
		t.Fatalf("empty: %v, %v", v, err)
	}
	for _, bad := range []string{"1,2,3", "a,1,2,3", "0,10,1,5", "0,-91,1,1", "1e9,0,2e9,1", "NaN,0,1,1"} {
		if _, err := ParseView(bad); err == nil {
			t.Errorf("ParseView(%q) accepted", bad)
		}
	}
	if got := (BBox{13.4, 52.51, 13.43, 52.53}).String(); got != "13.4,52.51,13.43,52.53" {
		t.Errorf("String = %q", got)
	}
}

func TestReserve(t *testing.T) {
	now := time.Unix(1000, 0)
	next, wait, ok := reserve(time.Time{}, now, time.Second, 3*time.Second)
	if !ok || wait != 0 || !next.Equal(now.Add(time.Second)) {
		t.Fatalf("idle: %v %v %v", next, wait, ok)
	}
	next, wait, ok = reserve(next, now, time.Second, 3*time.Second)
	if !ok || wait != time.Second || !next.Equal(now.Add(2*time.Second)) {
		t.Fatalf("one ahead: %v %v %v", next, wait, ok)
	}
	if _, _, ok := reserve(now.Add(4*time.Second), now, time.Second, 3*time.Second); ok {
		t.Fatal("a wait past maxWait was taken")
	}
}

func TestSplitDisplayName(t *testing.T) {
	for _, tc := range []struct{ name, display, wantName, wantDetail string }{
		{"Berlin", "Berlin, Deutschland", "Berlin", "Deutschland"},
		{"", "12, Main Street, Springfield, USA", "12 Main Street", "Springfield, USA"},
		{"", "Main Street, Springfield", "Main Street", "Springfield"},
		{"Café", "Café Blau, 3, Hauptstraße", "Café", "Café Blau, 3, Hauptstraße"},
		{"", "12", "12", ""},
	} {
		if n, d := splitDisplayName(tc.name, tc.display); n != tc.wantName || d != tc.wantDetail {
			t.Errorf("splitDisplayName(%q, %q) = %q, %q", tc.name, tc.display, n, d)
		}
	}
}

func TestParseNominatim(t *testing.T) {
	places, err := parseNominatim([]byte(`[
		{"lat":"52.5170365","lon":"13.3888599","boundingbox":["52.3382448","52.6755087","13.0883450","13.7611609"],"display_name":"Berlin, Deutschland","name":"Berlin"},
		{"lat":"x","lon":"1","display_name":"broken"},
		{"lat":"1","lon":"2","display_name":"7, Some Road","name":""}
	]`))
	if err != nil || len(places) != 2 {
		t.Fatalf("%v, %+v", err, places)
	}
	want := Place{Name: "Berlin", Detail: "Deutschland", Lat: 52.5170365, Lon: 13.3888599, BBox: [4]float64{13.0883450, 52.3382448, 13.7611609, 52.6755087}}
	if places[0] != want {
		t.Errorf("berlin %+v", places[0])
	}
	if places[1].BBox != [4]float64{2, 1, 2, 1} || places[1].Name != "7 Some Road" {
		t.Errorf("no bounding box %+v", places[1])
	}
	// Fiji: Nominatim's box runs from -180 to 180; the outline's shifted box doesn't.
	fiji, err := parseNominatim([]byte(`[{"lat":"-17.7","lon":"178.0","boundingbox":["-21.9","-12.3","-180.0","180.0"],"display_name":"Fiji","name":"Fiji",
		"geojson":{"type":"MultiPolygon","coordinates":[[[[177.0,-18.0],[179.9,-18.0],[179.9,-16.0],[177.0,-18.0]]],[[[-180.0,-17.0],[-178.5,-17.0],[-178.5,-16.0],[-180.0,-17.0]]]]}}]`))
	if err != nil || len(fiji) != 1 || fiji[0].BBox != [4]float64{177, -21.9, -178.5, -12.3} {
		t.Errorf("across the antimeridian: %+v %v", fiji, err)
	}
	// Antarctica's outline goes all the way round, so its box stays the world's.
	ant, _ := parseNominatim([]byte(`[{"lat":"-80","lon":"0","boundingbox":["-90","-60","-180","180"],"display_name":"Antarctica","name":"Antarctica",
		"geojson":{"type":"Polygon","coordinates":[[[-180,-60],[-90,-65],[-0.5,-63],[0,-62],[90,-66],[179.9,-60],[-180,-60]]]}}]`))
	if len(ant) != 1 || ant[0].BBox != [4]float64{-180, -90, 180, -60} {
		t.Errorf("around the world: %+v", ant)
	}
	if _, err := parseNominatim([]byte(`{"error":"x"}`)); err == nil {
		t.Error("an object parsed")
	}
}

func TestCache(t *testing.T) {
	now := time.Unix(0, 0)
	c := newCache(2, time.Hour, func() time.Time { return now })
	c.put("a", []Place{{Name: "A"}}, now)
	c.put("b", []Place{{Name: "B"}}, now)
	if _, ok := c.get("a", now); !ok {
		t.Fatal("a missing")
	}
	c.put("c", nil, now) // a is the oldest
	if _, ok := c.get("a", now); ok {
		t.Error("a kept past the size")
	}
	if _, ok := c.get("b", now.Add(time.Hour)); ok {
		t.Error("b kept past its ttl")
	}
}

// Nothing outlives the ttl, even when nobody searches for it again.
func TestCacheSweeps(t *testing.T) {
	now := time.Unix(0, 0)
	c := newCache(100, time.Hour, func() time.Time { return now })
	c.put("home address", nil, now)
	c.put("later", nil, now.Add(50*time.Minute))
	c.put("again", nil, now.Add(55*time.Minute))
	c.put("again", nil, now.Add(65*time.Minute)) // refreshed: still the newest
	if _, ok := c.get("other", now.Add(time.Hour)); ok || len(c.items) != 2 {
		t.Fatalf("after an hour %d entries, want the two newer", len(c.items))
	}
	if _, ok := c.items["home address"]; ok {
		t.Fatal("an expired search kept")
	}
	if _, ok := c.get("again", now.Add(110*time.Minute)); !ok || len(c.items) != 1 {
		t.Fatalf("refreshed entry lost, or the expired one kept: %d", len(c.items))
	}
}

// With no search coming at all, the timer drops each entry when it expires.
func TestCacheExpiresUnasked(t *testing.T) {
	c := newCache(100, 20*time.Millisecond, time.Now)
	c.put("home address", nil, time.Now())
	deadline := time.Now().Add(2 * time.Second)
	for {
		c.mu.Lock()
		n, pending := len(c.items), c.timer != nil
		c.mu.Unlock()
		if n == 0 && !pending {
			return
		}
		if time.Now().After(deadline) {
			t.Fatalf("%d entries, timer pending %v, long after the ttl", n, pending)
		}
		time.Sleep(5 * time.Millisecond)
	}
}

func TestWrapLon(t *testing.T) {
	if wrapLon(190.9) != 190.9-360 || wrapLon(19.6) != 19.6 || wrapLon(-170) != -170 {
		t.Fatal(wrapLon(190.9), wrapLon(19.6))
	}
}

type fakeOutlines struct{ calls atomic.Int32 }

func (f *fakeOutlines) Search(_ context.Context, text, lang string, limit int) ([]Place, error) {
	f.calls.Add(1)
	return []Place{{Name: "outline " + text + " " + lang}}, nil
}

func newTestService(t *testing.T, h http.HandlerFunc) (*Service, *fakeOutlines, *time.Time) {
	t.Helper()
	ts := httptest.NewServer(h)
	t.Cleanup(ts.Close)
	out := &fakeOutlines{}
	s := New(Config{BaseURL: ts.URL, UserAgent: "HoldMyTrack (+https://app.example)", Outlines: out})
	now := time.Unix(1_000_000, 0)
	s.now = func() time.Time { return now }
	s.sleep = func(context.Context, time.Duration) error { return nil }
	return s, out, &now
}

func TestSearch(t *testing.T) {
	var calls atomic.Int32
	s, out, _ := newTestService(t, func(w http.ResponseWriter, r *http.Request) {
		calls.Add(1)
		q := r.URL.Query()
		if r.Header.Get("User-Agent") != "HoldMyTrack (+https://app.example)" || q.Get("q") != "Berlin" || q.Get("accept-language") != "ru" ||
			q.Get("viewbox") != "13.4,52.51,13.43,52.53" || q.Get("format") != "jsonv2" || q.Get("bounded") != "" ||
			q.Get("polygon_geojson") != "1" || q.Get("polygon_threshold") != "0.1" {
			t.Errorf("request %s %v", r.URL, r.Header)
		}
		if r.Header.Get("X-Forwarded-For") != "" || r.Header.Get("Cookie") != "" {
			t.Error("the person's address or session sent on")
		}
		_, _ = w.Write([]byte(`[{"lat":"52.5","lon":"13.4","display_name":"Берлин, Германия","name":"Берлин"}]`))
	})
	q := Query{Text: "Berlin", Lang: "ru", View: &BBox{13.4, 52.51, 13.43, 52.53}}
	res, err := s.Search(context.Background(), q)
	if err != nil || res.Source != FromNominatim || res.Cached || len(res.Places) != 1 || res.Places[0].Name != "Берлин" {
		t.Fatalf("%+v %v", res, err)
	}
	q.Text = "berlin" // the cache ignores case
	if res, err := s.Search(context.Background(), q); err != nil || !res.Cached || res.Places[0].Name != "Берлин" {
		t.Fatalf("cached %+v %v", res, err)
	}
	if calls.Load() != 1 || out.calls.Load() != 0 {
		t.Fatalf("nominatim %d, outlines %d", calls.Load(), out.calls.Load())
	}
}

func TestSearchRefused(t *testing.T) {
	var calls atomic.Int32
	s, out, now := newTestService(t, func(w http.ResponseWriter, r *http.Request) {
		calls.Add(1)
		w.WriteHeader(http.StatusTooManyRequests)
	})
	for i := range 3 {
		res, err := s.Search(context.Background(), Query{Text: "Paris", Lang: "en"})
		if err != nil || res.Source != FromOutlines || res.Places[0].Name != "outline Paris en" {
			t.Fatalf("search %d: %+v %v", i, res, err)
		}
	}
	if calls.Load() != 1 || out.calls.Load() != 3 {
		t.Fatalf("after a refusal Nominatim was asked %d times, outlines %d", calls.Load(), out.calls.Load())
	}
	*now = now.Add(blockedFor)
	_, _ = s.Search(context.Background(), Query{Text: "Paris", Lang: "en"})
	if calls.Load() != 2 {
		t.Fatalf("not asked again after %v", blockedFor)
	}
}

func TestSearchFailedOrBusy(t *testing.T) {
	s, out, _ := newTestService(t, func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusInternalServerError)
	})
	if res, _ := s.Search(context.Background(), Query{Text: "Rome", Lang: "en"}); res.Source != FromOutlines {
		t.Fatalf("a 500: %+v", res)
	}
	if res, _ := s.Search(context.Background(), Query{Text: "Rome", Lang: "en"}); res.Source != FromOutlines {
		t.Fatalf("a failure was cached: %+v", res)
	}
	// Searches queued past maxWait go to the outlines without waiting.
	s.next = s.now().Add(maxWait + time.Second)
	if res, _ := s.Search(context.Background(), Query{Text: "Oslo", Lang: "en"}); res.Source != FromOutlines {
		t.Fatalf("busy: %+v", res)
	}
	if out.calls.Load() != 3 {
		t.Fatalf("outlines %d", out.calls.Load())
	}
	off := New(Config{Outlines: out})
	if res, _ := off.Search(context.Background(), Query{Text: "Oslo", Lang: "en"}); res.Source != FromOutlines {
		t.Fatalf("without Nominatim: %+v", res)
	}
}

type failingTransport struct{}

func (failingTransport) RoundTrip(*http.Request) (*http.Response, error) {
	return nil, context.DeadlineExceeded
}

// A failed request's error is logged, so it must not quote the URL and the search in it.
func TestFetchErrorLeavesOutTheSearch(t *testing.T) {
	_, err := fetch(context.Background(), &http.Client{Transport: failingTransport{}}, "https://nominatim.example", "ua",
		Query{Text: "12 Elm Street", Lang: "en", View: &BBox{1, 2, 3, 4}})
	if err == nil || strings.Contains(err.Error(), "Elm") || strings.Contains(err.Error(), "viewbox") || strings.Contains(err.Error(), "nominatim.example") {
		t.Fatalf("error %v", err)
	} // The same for a base URL that fails before anything is sent.
	_, err = fetch(context.Background(), http.DefaultClient, "https://nominatim.example/%zz", "ua", Query{Text: "12 Elm Street", Lang: "en"})
	if err == nil || strings.Contains(err.Error(), "Elm") || strings.Contains(err.Error(), "nominatim.example") {
		t.Fatalf("request error %v", err)
	}
}

// The demo's searches never reach Nominatim or its cache.
func TestSearchOutlinesOnly(t *testing.T) {
	var calls atomic.Int32
	s, out, _ := newTestService(t, func(w http.ResponseWriter, r *http.Request) {
		calls.Add(1)
		_, _ = w.Write([]byte(`[]`))
	})
	_, _ = s.Search(context.Background(), Query{Text: "Lima", Lang: "en"}) // cached now
	res, err := s.Search(context.Background(), Query{Text: "Lima", Lang: "en", OutlinesOnly: true})
	if err != nil || res.Source != FromOutlines || res.Cached || calls.Load() != 1 || out.calls.Load() != 1 {
		t.Fatalf("%+v %v, nominatim %d, outlines %d", res, err, calls.Load(), out.calls.Load())
	}
}

// A search queued behind one Nominatim refuses doesn't follow it there.
func TestSearchBlockedWhileWaiting(t *testing.T) {
	var calls atomic.Int32
	s, out, _ := newTestService(t, func(w http.ResponseWriter, r *http.Request) { calls.Add(1) })
	s.sleep = func(context.Context, time.Duration) error {
		s.mu.Lock()
		s.blockedUntil = s.now().Add(blockedFor) // the search ahead was refused meanwhile
		s.mu.Unlock()
		return nil
	}
	if res, _ := s.Search(context.Background(), Query{Text: "Lima", Lang: "en"}); res.Source != FromOutlines || calls.Load() != 0 || out.calls.Load() != 1 {
		t.Fatalf("%+v, nominatim %d, outlines %d", res, calls.Load(), out.calls.Load())
	}
}
