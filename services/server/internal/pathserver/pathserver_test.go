package pathserver

import (
	"bytes"
	"context"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/url"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/parse"
	"github.com/HoldMyTrack/platform/services/server/internal/tracktype"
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
// and other apps give, by what they follow.
func TestProfileOffPaths(t *testing.T) {
	off := `swimming swimming_open_water swimming_pool lap_swimming rowing indoor_rowing rowing_machine
		paddling boating sailing kayaking rafting whitewater surfing windsurfing kitesurfing wakeboarding water_skiing
		stand_up_paddleboarding open_water water_sports water_polo water_fitness scuba_diving single_gas_diving multi_gas_diving
		gauge_diving apnea_diving apnea_hunting cross_country_skiing alpine_skiing skate_skiing indoor_skiing skiing
		snowboarding snowmobiling snow_sports ice_skating ice_hockey flying hang_gliding paragliding sky_diving wingsuit
		jumpmaster rc_drone train tram subway ferry
		motor_boating motorboat kiteboarding cable_car railway light_rail metro sledding boat_ride train_ride flight
		AlpineSki NordicSki BackcountrySki WaterSki StandUpPaddling freediving IceSkate SnowSports TrainRide trainride FerryRide
		RowingMachine rowboat SkyDive skydive yachting parachuting snowkiting packrafting river_cruise resort backcountry swim_to_bike_transition`
	on := map[string]string{
		"hiking-mountain": `running treadmill running_treadmill street trail trail_running track walking walk casual_walking
			speed_walking hiking mountaineering snowshoeing horseback_riding equestrian rock_climbing hunting fishing
			golf training strength_training cardio_training flexibility_training core_training
			cross_training step_training unknown generic other_workout triathlon track_and_field transition navigate
			rail_trail iceland_hike skipping waterfall_walk service_walk snow_walk ferry_walk rail_trail_ride business_trip Evening
			TrailRun SnowShoeing snow_shoeing snow-shoeing FlyFishing fly_fishing cross_train CrossTrain
			mountain_climb horse_ride road_trip all fitness_equipment basketball soccer tennis american_football multisport tactical boxing
			floor_climbing spin elliptical stair_climbing warm_up match exercise challenge indoor_walking indoor_running yoga
			pilates track_me map virtual_activity obstacle badminton baseball boot_camp calisthenics cricket dancing
			exercise_class fencing football_american football_australian frisbee_disc guided_breathing gymnastics handball
			high_intensity_interval_training martial_arts racquetball rugby softball squash stair_climbing_machine stretching
			table_tennis volleyball weightlifting`,
		"trekking": `cycling road_cycling mountain_biking gravel_cycling e_biking e_bike_fitness e_bike_mountain bmx cyclocross
			hand_cycling track_cycling inline_skating skating wheelchair roller_skiing roller_hockey skateboarding Solowheel road Road
			mountain downhill recumbent commuting mixed_surface snow_biking fat_bike_snow iceland_bike_tour
			snowdonia_cycling mixed_surface_cycling Ride ride GravelRide gravelride gravel_ride VirtualRide MountainBikeRide EBikeRide
			biking biking_stationary indoor_cycling bike_to_run_transition
			run_to_bike_transition`,
		"car-vario": `driving motorcycling motocross bus BusRide moped truck taxi TaxiRide coach schoolbus school_bus atv`,
	}
	for _, typ := range strings.Fields(off) {
		if got := Profile(typ); got != "" {
			t.Errorf("Profile(%q) = %q, want none", typ, got)
		}
	}
	listed := map[string]bool{}
	for _, typ := range strings.Fields(off) {
		listed[typ] = true
	}
	for want, types := range on {
		for _, typ := range strings.Fields(types) {
			listed[typ] = true
			if got := Profile(typ); got != want {
				t.Errorf("Profile(%q) = %q, want %q", typ, got, want)
			}
		}
	}
	for _, typ := range slices.Concat(parse.FITTypes(), tracktype.Catalog) {
		if !listed[typ] {
			t.Errorf("%q has no expected profile here: add it to the list for what it follows", typ)
		}
	}
}

func TestLegFound(t *testing.T) {
	var asked url.Values
	s, _ := brouter(t, func(w http.ResponseWriter, r *http.Request) {
		asked = r.URL.Query()
		_, _ = w.Write([]byte(park))
	})
	path, result := s.Leg(context.Background(), Caller{Key: "me"}, from, to, "cycling", 0)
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
		path, result := s.Leg(context.Background(), Caller{Key: "me"}, from, to, "walking", 0)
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
	if _, result := s.Leg(context.Background(), Caller{Key: "me"}, from, to, "driving", 0); result != NoPath {
		t.Errorf("got %v", result)
	}
	if l := logged.String(); !strings.Contains(l, "level=WARN") || strings.Contains(l, "41.5") {
		t.Errorf("logged %q", l)
	}
}

func TestLegServerDown(t *testing.T) {
	s, logged := brouter(t, nil)
	s.baseURL = "http://127.0.0.1:1"
	if _, result := s.Leg(context.Background(), Caller{Key: "me"}, from, to, "walking", 0); result != Unavailable {
		t.Errorf("got %v", result)
	}
	if logged.Len() == 0 || strings.Contains(logged.String(), "41.5") || strings.Contains(logged.String(), "lonlats") {
		t.Errorf("logged %q", logged)
	}
	if _, result := New("", slog.Default()).Leg(context.Background(), Caller{Key: "me"}, from, to, "walking", 0); result != Unavailable {
		t.Errorf("off: got %v", result)
	}
}

func TestLegAcrossTheAntimeridian(t *testing.T) {
	s, _ := brouter(t, func(http.ResponseWriter, *http.Request) { t.Error("asked") })
	if _, result := s.Leg(context.Background(), Caller{Key: "me"}, Point{-17, 179.99}, Point{-17, -179.99}, "walking", 0); result != NoPath {
		t.Errorf("got %v", result)
	}
}

// BRouter fails on an index where its search for ways near a point reaches past -180°.
func TestLegAtTheWestEdge(t *testing.T) {
	s, logged := brouter(t, func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusBadRequest)
		_, _ = w.Write([]byte("Index -1 out of bounds for length 1024"))
	})
	if _, result := s.Leg(context.Background(), Caller{Key: "me"}, Point{66, -179.95}, Point{66.1, -179.9}, "walking", 0); result != NoPath || logged.Len() > 0 {
		t.Errorf("got %v, logged %q", result, logged)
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
	if _, result := s.Leg(context.Background(), Caller{Key: "me"}, from, to, "train", 0); result != NoPath {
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
		_, r := s.Leg(ctx, Caller{Key: account}, from, to, "walking", 0)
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
			if _, r := s.Leg(context.Background(), Caller{Key: "me"}, from, to, "walking", 0); r != Found {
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
		if _, r := s.Leg(context.Background(), c, from, to, "walking", 0); r != Found {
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
