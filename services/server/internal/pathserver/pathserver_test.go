package pathserver

import (
	"bytes"
	"context"
	"fmt"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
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

func TestProfile(t *testing.T) {
	for typ, want := range map[string]string{
		"walking": "hiking-mountain", "trail_running": "hiking-mountain", "": "hiking-mountain", "unknown": "hiking-mountain",
		"strength_training": "hiking-mountain", "snowshoeing": "hiking-mountain", "horseback_riding": "hiking-mountain",
		"bus": "car-vario", "roller_skiing": "trekking",
		"train": "", "tram": "", "subway": "", "ferry": "", "flying": "", "kayaking": "", "cross_country_skiing": "",
		"ice_skating": "", "stand_up_paddleboarding": "", "Swimming": "",
		"cycling": "trekking", "Solowheel": "trekking", "e_scooter": "trekking",
		"driving": "car-vario", "motorcycling": "car-vario",
	} {
		if got := Profile(typ); got != want {
			t.Errorf("Profile(%q) = %q, want %q", typ, got, want)
		}
	}
}

// The types on water, snow, ice, rails or in the air that the FIT parser, the catalog and the
// phones name, none of which follows a path, and names close to theirs that do.
func TestProfileOffPaths(t *testing.T) {
	for _, typ := range []string{
		"swimming", "swimming_open_water", "lap_swimming", "open_water", "rowing", "indoor_rowing", "paddling", "boating", "motor_boating",
		"motorboat", "sailing", "kayaking", "rafting", "whitewater", "surfing", "windsurfing", "kitesurfing", "kiteboarding",
		"wakeboarding", "water_skiing", "stand_up_paddleboarding", "single_gas_diving", "gauge_diving", "apnea_diving",
		"apnea_hunting", "scuba_diving", "cross_country_skiing", "alpine_skiing", "skate_skiing", "indoor_skiing", "snowboarding",
		"snowmobiling", "ice_skating", "IceSkate", "flying", "hang_gliding", "paragliding", "sky_diving", "wingsuit", "jumpmaster",
		"rc_drone", "train", "tram", "subway", "metro", "railway", "ferry", "cable_car",
	} {
		if got := Profile(typ); got != "" {
			t.Errorf("Profile(%q) = %q, want none", typ, got)
		}
	}
	for _, typ := range []string{
		"trail", "training", "flexibility_training", "waterfall_walk", "service_walk", "inline_skating", "skateboarding", "roller_skiing",
		"downhill", "street", "track", "driving", "motocross", "mountaineering", "snowshoeing", "business_trip",
	} {
		if Profile(typ) == "" {
			t.Errorf("Profile(%q) is none", typ)
		}
	}
}

func TestLegFound(t *testing.T) {
	var asked url.Values
	s, _ := brouter(t, func(w http.ResponseWriter, r *http.Request) {
		asked = r.URL.Query()
		_, _ = w.Write([]byte(park))
	})
	path, result := s.Leg(context.Background(), from, to, "cycling", false)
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
		path, result := s.Leg(context.Background(), from, to, "walking", false)
		if result != tc.want || path != nil {
			t.Errorf("%s: got %v %v, want %v", tc.name, result, path, tc.want)
		}
		if (logged.Len() > 0) != (tc.want == Unavailable) {
			t.Errorf("%s: logged %q", tc.name, logged)
		}
	}
}

func TestLegServerDown(t *testing.T) {
	s, logged := brouter(t, nil)
	s.baseURL = "http://127.0.0.1:1"
	if _, result := s.Leg(context.Background(), from, to, "walking", false); result != Unavailable {
		t.Errorf("got %v", result)
	}
	if logged.Len() == 0 || strings.Contains(logged.String(), "41.5") || strings.Contains(logged.String(), "lonlats") {
		t.Errorf("logged %q", logged)
	}
	if _, result := New("", slog.Default()).Leg(context.Background(), from, to, "walking", false); result != Unavailable {
		t.Errorf("off: got %v", result)
	}
}

func TestLegAcrossTheAntimeridian(t *testing.T) {
	s, _ := brouter(t, func(http.ResponseWriter, *http.Request) { t.Error("asked") })
	if _, result := s.Leg(context.Background(), Point{-17, 179.99}, Point{-17, -179.99}, "walking", false); result != NoPath {
		t.Errorf("got %v", result)
	}
}

func TestTooLong(t *testing.T) {
	if TooLong(Point{0, 0}, Point{0.44, 0}, "walking") || !TooLong(Point{0, 0}, Point{0.46, 0}, "walking") {
		t.Error("the limit isn't between 48 and 52 km")
	}
	if TooLong(Point{0, 0}, Point{3, 0}, "train") {
		t.Error("a type that follows no path has no longest leg")
	}
}

func TestLegOffPaths(t *testing.T) {
	s, _ := brouter(t, func(http.ResponseWriter, *http.Request) { t.Error("asked") })
	if _, result := s.Leg(context.Background(), from, to, "train", false); result != NoPath {
		t.Errorf("got %v", result)
	}
}

// BRouter never has more than its slots at once, the demo one of them, and a slot stays taken
// while BRouter works for a caller that has gone.
func TestSlots(t *testing.T) {
	started, finish := make(chan string, 10), make(chan struct{})
	s, _ := brouter(t, func(w http.ResponseWriter, r *http.Request) {
		started <- r.URL.Query().Get("profile")
		<-finish
		_, _ = w.Write([]byte(park))
	})
	s.slotWait = 50 * time.Millisecond
	results := make(chan Result, 2)
	leg := func(ctx context.Context, typ string, demo bool) {
		_, r := s.Leg(ctx, from, to, typ, demo)
		results <- r
	}
	ctx, leave := context.WithCancel(context.Background())
	go leg(ctx, "walking", true)
	<-started
	leave()
	if _, r := s.Leg(context.Background(), from, to, "walking", true); r != Unavailable {
		t.Errorf("a second demo leg: %v", r)
	}
	go leg(context.Background(), "driving", false)
	<-started
	if _, r := s.Leg(context.Background(), from, to, "walking", false); r != Unavailable {
		t.Errorf("past the slots: %v", r)
	}
	close(finish)
	for range 2 {
		if r := <-results; r != Found {
			t.Errorf("a leg that held a slot: %v", r)
		}
	}
	if _, r := s.Leg(context.Background(), from, to, "walking", true); r != Found {
		t.Errorf("once they're free: %v", r)
	}
	if len(started) != 1 {
		t.Error(fmt.Sprint("asked ", len(started), " times after the first two, want 1"))
	}
}
