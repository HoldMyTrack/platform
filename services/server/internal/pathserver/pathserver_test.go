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

func TestProfile(t *testing.T) {
	for typ, want := range map[string]string{
		"walking": "hiking-mountain", "trail_running": "hiking-mountain", "": "hiking-mountain", "unknown": "hiking-mountain",
		"strength_training": "hiking-mountain", "snowshoeing": "hiking-mountain", "horseback_riding": "hiking-mountain",
		"bus": "car-vario", "roller_skiing": "trekking",
		"train": "", "tram": "", "subway": "", "ferry": "", "flying": "", "kayaking": "", "cross_country_skiing": "",
		"ice_skating": "", "stand_up_paddleboarding": "", "Swimming": "",
		"cycling": "trekking", "Solowheel": "trekking", "e_scooter": "trekking",
		"driving": "car-vario", "motorcycling": "car-vario", "car_ride": "car-vario", "CarRide": "car-vario",
		"carride": "car-vario", "BusRide": "car-vario", "busride": "car-vario", "minibus": "car-vario",
		"walk_to_bus": "hiking-mountain", "bus_stop_walk": "hiking-mountain",
	} {
		if got := Profile(typ); got != want {
			t.Errorf("Profile(%q) = %q, want %q", typ, got, want)
		}
	}
}

// The types the FIT parser, the catalog and the two apps' health reads name, and names people
// and other apps give, by whether they follow paths.
func TestProfileOffPaths(t *testing.T) {
	off := `swimming swimming_open_water swimming_pool lap_swimming rowing indoor_rowing rowing_machine
		paddling boating sailing kayaking rafting whitewater surfing windsurfing kitesurfing wakeboarding water_skiing
		stand_up_paddleboarding open_water water_sports water_polo water_fitness scuba_diving single_gas_diving multi_gas_diving
		gauge_diving apnea_diving apnea_hunting cross_country_skiing alpine_skiing skate_skiing indoor_skiing skiing
		snowboarding snowmobiling snow_sports ice_skating ice_hockey flying hang_gliding paragliding sky_diving wingsuit
		jumpmaster rc_drone train tram subway ferry
		motor_boating motorboat kiteboarding cable_car railway light_rail metro sledding boat_ride train_ride flight
		AlpineSki NordicSki BackcountrySki WaterSki StandUpPaddling freediving IceSkate SnowSports TrainRide trainride FerryRide
		RowingMachine rowboat SkyDive skydive yachting parachuting snowkiting packrafting river_cruise`
	on := `running treadmill running_treadmill street trail trail_running track walking walk casual_walking speed_walking
		hiking mountaineering backcountry snowshoeing horseback_riding equestrian rock_climbing hunting fishing golf
		cycling road_cycling mountain_biking gravel_cycling e_biking e_bike_fitness e_bike_mountain bmx cyclocross hand_cycling
		track_cycling downhill inline_skating skating wheelchair driving motorcycling motocross bus commuting mixed_surface
		training strength_training cardio_training flexibility_training core_training cross_training step_training unknown generic
		other_workout triathlon track_and_field transition navigate roller_skiing roller_hockey
		rail_trail_ride rail_trail iceland_hike skipping waterfall_walk service_walk snow_walk ferry_walk
		skateboarding Solowheel business_trip Evening TrailRun BusRide`
	for _, typ := range strings.Fields(off) {
		if got := Profile(typ); got != "" {
			t.Errorf("Profile(%q) = %q, want none", typ, got)
		}
	}
	for _, typ := range strings.Fields(on) {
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
	path, result := s.Leg(context.Background(), "me", from, to, "cycling")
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
		path, result := s.Leg(context.Background(), "me", from, to, "walking")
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
	if _, result := s.Leg(context.Background(), "me", from, to, "walking"); result != Unavailable {
		t.Errorf("got %v", result)
	}
	if logged.Len() == 0 || strings.Contains(logged.String(), "41.5") || strings.Contains(logged.String(), "lonlats") {
		t.Errorf("logged %q", logged)
	}
	if _, result := New("", slog.Default()).Leg(context.Background(), "me", from, to, "walking"); result != Unavailable {
		t.Errorf("off: got %v", result)
	}
}

func TestLegAcrossTheAntimeridian(t *testing.T) {
	s, _ := brouter(t, func(http.ResponseWriter, *http.Request) { t.Error("asked") })
	if _, result := s.Leg(context.Background(), "me", Point{-17, 179.99}, Point{-17, -179.99}, "walking"); result != NoPath {
		t.Errorf("got %v", result)
	}
}

func TestTooLong(t *testing.T) {
	if TooLong(Point{0, 0}, Point{0.26, 0}, "walking") || !TooLong(Point{0, 0}, Point{0.28, 0}, "walking") {
		t.Error("the limit isn't between 28 and 32 km")
	}
	if TooLong(Point{0, 0}, Point{3, 0}, "train") {
		t.Error("a type that follows no path has no longest leg")
	}
}

func TestLegOffPaths(t *testing.T) {
	s, _ := brouter(t, func(http.ResponseWriter, *http.Request) { t.Error("asked") })
	if _, result := s.Leg(context.Background(), "me", from, to, "train"); result != NoPath {
		t.Errorf("got %v", result)
	}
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
		_, r := s.Leg(ctx, account, from, to, "walking")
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
	if n := len(s.accounts.turns); n != 0 {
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
			if _, r := s.Leg(context.Background(), "me", from, to, "walking"); r != Found {
				t.Errorf("got %v", r)
			}
		})
	}
	wg.Wait()
	if most.Load() != 1 {
		t.Errorf("%d of one account's legs at once", most.Load())
	}
}
