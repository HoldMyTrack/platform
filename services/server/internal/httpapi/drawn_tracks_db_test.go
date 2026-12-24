package httpapi

// Covers docs/SPEC.md FR-3.8 (drawn tracks).

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
	"github.com/HoldMyTrack/platform/services/server/internal/parse"
	"github.com/HoldMyTrack/platform/services/server/internal/trackinfo"
)

func drawnBody(id, endTime string) map[string]any {
	type m = map[string]any
	body := m{
		"external_id": id, "date": "2009-07-04", "start_time": "07:00", "track_type": "walking", "name": "Old walk",
		"points": []m{{"lat": 50, "lon": 10}, {"lat": 50, "lon": 10.02}, {"lat": 50, "lon": 10.03}, {"lat": 50, "lon": 10.04}},
		"legs": []m{
			{"mode": "paths", "path": [][]float64{{10, 50}, {10.01, 50.001}, {10.02, 50}}},
			{"mode": "gap"},
			{"mode": "freehand"},
		},
	}
	if endTime != "" {
		body["end_time"] = endTime
	}
	return body
}

// draw saves a drawing and ingests it.
func (d *dbTest) draw(as account, id, endTime string) string {
	d.t.Helper()
	var resp drawnTrackResponse
	d.decode(d.do(as, http.MethodPost, "/v2/tracks/drawn", drawnBody(id, endTime)), http.StatusAccepted, &resp)
	if resp.Status != "enqueued" || resp.ExternalID != id {
		d.t.Fatalf("save: %+v", resp)
	}
	res, err := ingest.Process(context.Background(), d.pool, d.srv.store, d.latestIngestJob(as))
	if err != nil || !res.Persisted {
		d.t.Fatalf("ingest: %+v, %v", res, err)
	}
	return res.TrackID
}

// times is a track's stored flags and times.
func (d *dbTest) times(id string) (drawn, estimated bool, duration, moving *int) {
	d.t.Helper()
	if err := d.pool.QueryRow(context.Background(),
		`SELECT drawn, end_estimated, duration_seconds, moving_seconds FROM tracks WHERE id = $1`, id,
	).Scan(&drawn, &estimated, &duration, &moving); err != nil {
		d.t.Fatal(err)
	}
	return drawn, estimated, duration, moving
}

func (d *dbTest) infoLabels(as account, ids ...string) map[string]string {
	d.t.Helper()
	var info trackinfo.Info
	d.decode(d.do(as, http.MethodPost, "/v2/tracks/info", map[string]any{"track_ids": ids}), http.StatusOK, &info)
	out := map[string]string{}
	for _, l := range info.Lines {
		out[l.Label] = l.Value
	}
	return out
}

func TestDrawnTrackHidesItsTimes(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	guessed := d.draw(me, "guessed", "")
	typed := d.draw(me, "typed", "09:00")

	if drawn, est, duration, moving := d.times(guessed); !drawn || !est || duration != nil || moving != nil {
		t.Errorf("no end typed: drawn %v, estimated %v, duration %v, moving %v", drawn, est, duration, moving)
	}
	if drawn, est, duration, moving := d.times(typed); !drawn || est || duration == nil || *duration != 7200 || moving != nil {
		t.Errorf("end typed: drawn %v, estimated %v, duration %v, moving %v", drawn, est, duration, moving)
	}
	if m := d.infoLabels(me, guessed); m["Date"] != "Jul 4, 2009" || m["Start"] != "" || m["Distance"] == "" || m["End"] != "" || m["Elapsed time"] != "" || m["Pace"] != "" {
		t.Errorf("Info with no end typed: %v", m)
	}
	if m := d.infoLabels(me, typed); m["End"] == "" || m["Elapsed time"] == "" || m["Pace"] != "" || m["Moving time"] != "" {
		t.Errorf("Info with the end typed: %v", m)
	}

	// Its name, local start and distance are like any track's; the gap adds no distance.
	for _, row := range d.listTracks(me) {
		local := row.StartedAt.In(mustZone(t, row.Timezone)).Format("2006-01-02 15:04")
		if row.MovingSeconds != nil || row.Name == nil || *row.Name != "Old walk" || local != "2009-07-04 07:00" || row.RouteEdit != "" {
			t.Errorf("row %+v, local start %s", row, local)
		}
		if row.DateOnly != (row.ID == guessed) {
			t.Errorf("row %s: date only %v", row.ID, row.DateOnly)
		}
		if row.DistanceMeters == nil || *row.DistanceMeters < 2100 || *row.DistanceMeters > 2250 {
			t.Errorf("distance %v, want about 2.15 km", row.DistanceMeters)
		}
	}
	var metrics routeMetricsResponse
	d.decode(d.do(me, http.MethodGet, "/v2/tracks/"+typed+"/route-metrics", nil), http.StatusOK, &metrics)
	if len(metrics.Bands) != 0 || len(metrics.Stretches) != 2 || len(metrics.Points) < 4 {
		t.Errorf("route metrics %+v", metrics)
	}
	for _, p := range metrics.Points {
		if p.SpeedMps != 0 {
			t.Errorf("a speed on a drawn track: %+v", p)
		}
	}
}

func mustZone(t *testing.T, name string) *time.Location {
	t.Helper()
	loc, err := time.LoadLocation(name)
	if err != nil {
		t.Fatal(err)
	}
	return loc
}

// A drawing can go back to 1970, and all time starts at the account's first track.
func TestDrawnTrackFrom1970(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	body := drawnBody("first-day", "")
	body["date"] = "1970-01-01"
	delete(body, "start_time")
	d.decode(d.do(me, http.MethodPost, "/v2/tracks/drawn", body), http.StatusAccepted, nil)
	if res, err := ingest.Process(context.Background(), d.pool, d.srv.store, d.latestIngestJob(me)); err != nil || !res.Persisted {
		t.Fatalf("ingest %+v, %v", res, err)
	}
	var hist trackHistogramResponse
	d.decode(d.do(me, http.MethodGet, "/v2/tracks/histogram?all=true", nil), http.StatusOK, &hist)
	if len(hist.Buckets) != 1 || hist.Buckets[0].Date != "1970-01-01" || hist.From != "1970-01-01" || hist.Earliest != "1970-01-01" {
		t.Errorf("all time: %+v", hist)
	}
}

// Trips and Trends count a drawn track and its distance, and only recorded time.
func TestDrawnTrackAddsNoTime(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	drawn := d.draw(me, "typed", "09:00")
	moving := 1500
	recorded := d.newTrack(me, testTrack{trackType: "walking", distanceMeters: 3000, durationSecs: 1800, movingSeconds: &moving,
		startedAt: time.Date(2009, 7, 5, 9, 0, 0, 0, time.UTC)})
	var created trip
	d.decode(d.do(me, http.MethodPost, "/v2/trips", map[string]any{"name": "Old days", "track_ids": []string{drawn, recorded}}), http.StatusCreated, &created)
	if st := created.Stats; st.Count != 2 || st.MovingSeconds != 1500 || st.ElapsedSeconds != 1800 || st.DistanceMeters < 5000 {
		t.Errorf("Trip totals %+v", st)
	}
	periods, err := d.srv.trackTrends(context.Background(), me.id, "month", time.Date(2009, 7, 1, 0, 0, 0, 0, time.UTC), time.Date(2009, 8, 1, 0, 0, 0, 0, time.UTC))
	if err != nil || len(periods) != 1 || periods[0].Count != 2 || periods[0].MovingSeconds != 1500 {
		t.Errorf("Trends %+v, %v", periods, err)
	}
}

// A drawing saved again is the same track, and its original is what was drawn.
func TestDrawnTrackIsKeptAsDrawn(t *testing.T) {
	s3 := newMemS3()
	d := newDBTestWithS3(t, s3)
	me := d.newAccount(false)
	d.draw(me, "one", "")
	var resp drawnTrackResponse
	d.decode(d.do(me, http.MethodPost, "/v2/tracks/drawn", drawnBody("one", "")), http.StatusOK, &resp)
	if resp.Status != "already_processed" || len(d.listTracks(me)) != 1 {
		t.Errorf("saved again: %+v, %d tracks", resp, len(d.listTracks(me)))
	}
	obj, err := d.srv.store.Get(context.Background(), "raw/"+me.id+"/drawn/one"+parse.DrawingExt)
	if err != nil {
		t.Fatal(err)
	}
	defer obj.Close()
	var kept parse.Drawing
	if err := json.NewDecoder(obj).Decode(&kept); err != nil {
		t.Fatal(err)
	}
	if len(kept.Points) != 4 || len(kept.Legs) != 3 || kept.Legs[0].Mode != parse.LegPaths || len(kept.Legs[0].Path) != 3 ||
		kept.Legs[1].Mode != parse.LegGap || kept.Legs[2].Mode != parse.LegFreehand || !kept.EndEstimated {
		t.Errorf("kept %+v", kept)
	}
}

// editRoute runs a route edit's job to its end, split at a point's time when at isn't nil.
func (d *dbTest) editRoute(as account, id string, edit *ingest.RouteEdit, at *int64) {
	d.t.Helper()
	ctx := context.Background()
	job := ingest.EditJob{UserID: as.id, TrackID: id, Edit: edit}
	if ok, err := ingest.EnqueueRouteEdit(ctx, d.pool, job, at); err != nil || !ok {
		d.t.Fatalf("enqueue edit: %v, %v", ok, err)
	}
	var jobID int64
	var payload []byte
	if err := d.pool.QueryRow(ctx, `SELECT id, payload FROM jobs WHERE user_id = $1 AND kind = 'edit_route' ORDER BY id DESC LIMIT 1`, as.id).Scan(&jobID, &payload); err != nil {
		d.t.Fatal(err)
	}
	if err := json.Unmarshal(payload, &job); err != nil {
		d.t.Fatal(err)
	}
	if err := ingest.ProcessRouteEdit(ctx, d.pool, d.srv.store, jobID, job); err != nil {
		d.t.Fatalf("edit: %v", err)
	}
}

// secondStretch is the moment id's second stretch starts, unix milliseconds.
func (d *dbTest) secondStretch(id string) int64 {
	d.t.Helper()
	obj, err := ingest.DisplayedTrack(context.Background(), d.pool, d.srv.store, id)
	if err != nil {
		d.t.Fatal(err)
	}
	for i, p := range obj.Points {
		if i > 0 && p.Break {
			return p.Time.UnixMilli()
		}
	}
	d.t.Fatal("one stretch")
	return 0
}

// A split leaves neither part's end known, so both show the date alone and start when the drawing does. A
// reset brings the typed end back.
func TestDrawnTrackCutHidesItsEnd(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	chopped, split := d.draw(me, "chopped", "09:00"), d.draw(me, "split", "09:00")

	points, err := ingest.DisplayedPoints(context.Background(), d.pool, d.srv.store, chopped)
	if err != nil {
		t.Fatal(err)
	}
	d.editRoute(me, chopped, &ingest.RouteEdit{Drop: []int64{points[0].Time.UnixMilli()}}, nil)
	if _, est, duration, _ := d.times(chopped); !est || duration != nil {
		t.Errorf("first point deleted: estimated %v, duration %v", est, duration)
	}
	if m := d.infoLabels(me, chopped); m["Date"] != "Jul 4, 2009" || m["Start"] != "" || m["End"] != "" || m["Elapsed time"] != "" {
		t.Errorf("Info after the cut: %v", m)
	}
	d.editRoute(me, chopped, nil, nil)
	if _, est, duration, _ := d.times(chopped); est || duration == nil || *duration != 7200 {
		t.Errorf("reset: estimated %v, duration %v", est, duration)
	}

	at := d.secondStretch(split)
	d.editRoute(me, split, nil, &at)
	rows := d.listTracks(me)
	if len(rows) != 3 {
		t.Fatalf("%d tracks, want two and a split part", len(rows))
	}
	for _, row := range rows {
		if row.ID == chopped {
			continue
		}
		drawn, est, duration, moving := d.times(row.ID)
		local := row.StartedAt.In(mustZone(t, row.Timezone)).Format("15:04:05")
		if !drawn || !est || duration != nil || moving != nil || local != "07:00:00" {
			t.Errorf("part %s: drawn %v, estimated %v, duration %v, moving %v, start %s", row.ID, drawn, est, duration, moving, local)
		}
	}
}

// A Private location over the place a route was cut doesn't bring the typed end back.
func TestDrawnTrackCutUnderAPrivateLocation(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	type m = map[string]any
	body := drawnBody("cut", "09:00")
	body["points"] = []m{{"lat": 50, "lon": 10}, {"lat": 50, "lon": 10.01}, {"lat": 50, "lon": 10.02}, {"lat": 50, "lon": 10.03}, {"lat": 50, "lon": 10.031}}
	body["legs"] = []m{{"mode": "freehand"}, {"mode": "freehand"}, {"mode": "freehand"}, {"mode": "freehand"}}
	d.decode(d.do(me, http.MethodPost, "/v2/tracks/drawn", body), http.StatusAccepted, nil)
	res, err := ingest.Process(context.Background(), d.pool, d.srv.store, d.latestIngestJob(me))
	if err != nil {
		t.Fatal(err)
	}
	points, err := ingest.DisplayedPoints(context.Background(), d.pool, d.srv.store, res.TrackID)
	if err != nil {
		t.Fatal(err)
	}
	cut := &ingest.RouteEdit{Drop: []int64{points[len(points)-1].Time.UnixMilli()}}
	check := func(when string) {
		t.Helper()
		d.editRoute(me, res.TrackID, cut, nil)
		if _, est, duration, _ := d.times(res.TrackID); !est || duration != nil {
			t.Errorf("%s: estimated %v, duration %v", when, est, duration)
		}
		shown, err := ingest.DisplayedTrack(context.Background(), d.pool, d.srv.store, res.TrackID)
		if err != nil {
			t.Fatal(err)
		}
		if drawing, ok := shown.Drawing("", "walking"); !ok || !drawing.EndEstimated {
			t.Errorf("%s: a copy has the typed end: %v, %+v", when, ok, drawing)
		}
	}
	check("cut")
	d.privateLocation(me, 10.031, 50, 200)
	check("cut, then covered")
}

// Nothing that leaves the account says how much of a drawn track a Private location hides: a
// copy and a download run from the drawing's own start to its end over the visible route alone.
func TestDrawnTrackKeepsWhatIsHiddenSecret(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me, them := d.newAccount(false), d.newAccount(false)
	ctx := context.Background()
	d.privateLocation(me, 10, 50, 200)
	guessed, typed := d.draw(me, "guessed", ""), d.draw(me, "typed", "09:00")
	start := time.Date(2009, 7, 4, 7, 0, 0, 0, mustZone(t, d.listTracks(me)[0].Timezone))

	// The owner still sees the times they typed.
	if m := d.infoLabels(me, typed); m["Start"] != "Jul 4, 2009, 7:00 AM" || m["End"] != "Jul 4, 2009, 9:00 AM" || m["Elapsed time"] != "2h 0m" {
		t.Errorf("the owner's Info: %v", m)
	}
	// Placed by its position, on the last leg.
	var photo photoJSON
	d.decode(d.uploadPhoto(me, testJPEG(t, 40, 30), testJPEG(t, 8, 6), map[string]string{
		"track_id": typed, "taken_at": start.Add(time.Minute).Format(time.RFC3339), "lon": "10.035", "lat": "50",
	}), http.StatusCreated, &photo)
	if photo.Lon == nil || *photo.Lon < 10.0349 || *photo.Lon > 10.0351 {
		t.Errorf("photo at %v, want where its position says, not its time", photo.Lon)
	}

	for _, id := range []string{guessed, typed} {
		points, err := ingest.DisplayedPoints(ctx, d.pool, d.srv.store, id)
		if err != nil {
			t.Fatal(err)
		}
		if points[0].Lon <= 10 || !points[0].Time.Equal(start) {
			t.Errorf("download starts at %v, %v; want the drawing's start at a clipped point", points[0].Time, points[0].Lon)
		}
	}

	var created trip
	d.decode(d.do(me, http.MethodPost, "/v2/trips", map[string]any{"name": "Old days", "track_ids": []string{guessed, typed}}), http.StatusCreated, &created)
	d.sendAndAccept(me, them, created.ID)
	copies, estimated := d.listTracks(them), 0
	for _, row := range copies {
		drawn, est, duration, moving := d.times(row.ID)
		var first time.Time
		if err := d.pool.QueryRow(ctx, `SELECT to_timestamp(ST_M(ST_StartPoint(ST_GeometryN(trajectory, 1)))) FROM tracks WHERE id = $1`, row.ID).Scan(&first); err != nil {
			t.Fatal(err)
		}
		if !drawn || moving != nil || est != (duration == nil) || !first.Equal(start) || !row.StartedAt.Equal(start) {
			t.Errorf("copy: drawn %v, estimated %v, duration %v, moving %v, starts %v on the route and %v in the list", drawn, est, duration, moving, first, row.StartedAt)
		}
		if est {
			estimated++
			continue
		}
		var got struct {
			Photos []photoJSON `json:"photos"`
		}
		d.decode(d.do(them, http.MethodGet, "/v2/photos?track="+row.ID, nil), http.StatusOK, &got)
		if len(got.Photos) != 1 || got.Photos[0].Lon == nil || *got.Photos[0].Lon < 10.0349 || *got.Photos[0].Lon > 10.0351 {
			t.Errorf("the copy's photos %+v, want it in the same place", got.Photos)
		}
	}
	if len(copies) != 2 || estimated != 1 {
		t.Errorf("%d copies, %d with a guessed end", len(copies), estimated)
	}
}

// An end typed with no start shows the date alone: nobody said when it began.
func TestDrawnTrackWithOnlyAnEnd(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	body := drawnBody("end", "10:00")
	delete(body, "start_time")
	d.decode(d.do(me, http.MethodPost, "/v2/tracks/drawn", body), http.StatusAccepted, nil)
	res, err := ingest.Process(context.Background(), d.pool, d.srv.store, d.latestIngestJob(me))
	if err != nil {
		t.Fatal(err)
	}
	if m := d.infoLabels(me, res.TrackID); m["Date"] != "Jul 4, 2009" || m["End"] != "" || m["Elapsed time"] != "" {
		t.Errorf("Info: %v", m)
	}
}

func TestDrawnTrackRefusals(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	type m = map[string]any
	point := m{"lat": 50, "lon": 10}
	hourAgo := time.Now().UTC().Add(-time.Hour) // the test database has no zones, so UTC is local
	for name, tc := range map[string]struct {
		change m
		status int
		code   string
	}{
		"tomorrow":        {m{"date": time.Now().AddDate(0, 0, 2).Format("2006-01-02")}, http.StatusBadRequest, "drawn_date"},
		"the zero year":   {m{"date": "0001-01-01"}, http.StatusBadRequest, "invalid_request"},
		"before 1970":     {m{"date": "1969-12-31"}, http.StatusUnprocessableEntity, "before_1970"},
		"a future end":    {m{"date": hourAgo.Format("2006-01-02"), "start_time": hourAgo.Format("15:04"), "end_time": hourAgo.Add(2 * time.Hour).Format("15:04")}, http.StatusBadRequest, "drawn_end_ahead"},
		"no type":         {m{"track_type": " "}, http.StatusBadRequest, "track_type_required"},
		"a bad id":        {m{"external_id": "../x"}, http.StatusBadRequest, "invalid_request"},
		"a missing leg":   {m{"legs": []m{{"mode": "freehand"}}}, http.StatusBadRequest, "invalid_request"},
		"nothing but gap": {m{"points": []m{point, {"lat": 51, "lon": 10}}, "legs": []m{{"mode": "gap"}}}, http.StatusBadRequest, "drawn_no_line"},
		"one place twice": {m{"points": []m{point, point}, "legs": []m{{"mode": "freehand"}}}, http.StatusBadRequest, "drawn_no_line"},
	} {
		body := drawnBody("bad", "")
		for k, v := range tc.change {
			body[k] = v
		}
		rec := d.do(me, http.MethodPost, "/v2/tracks/drawn", body)
		var e apiErrorBody
		if err := json.Unmarshal(rec.Body.Bytes(), &e); err != nil || rec.Code != tc.status || e.Error != tc.code {
			t.Errorf("%s: %d %s, want %d %s", name, rec.Code, rec.Body, tc.status, tc.code)
		}
		if e.Error == "drawn_date" && e.Message != "Choose today's date or an earlier one." {
			t.Errorf("%s: %q", name, e.Message)
		}
	}
	// A zigzag from pole to pole crosses more map squares than a track may.
	zigzag, legs := []m{}, []m{}
	for i := range 40 {
		zigzag = append(zigzag, m{"lat": 80 - 160*(i%2), "lon": i})
		if i > 0 {
			legs = append(legs, m{"mode": "freehand"})
		}
	}
	body := drawnBody("huge", "")
	body["points"], body["legs"] = zigzag, legs
	if rec := d.do(me, http.MethodPost, "/v2/tracks/drawn", body); rec.Code != http.StatusUnprocessableEntity {
		t.Errorf("a zigzag over the world: %d %s", rec.Code, rec.Body)
	}
	if rec := d.do(d.newAccount(true), http.MethodPost, "/v2/tracks/drawn", drawnBody("demo", "")); rec.Code != http.StatusForbidden {
		t.Errorf("the demo: %d", rec.Code)
	}
	d.srv.drawnTrackLimiter = newFixedWindowLimiter(0, time.Hour)
	if rec := d.do(me, http.MethodPost, "/v2/tracks/drawn", drawnBody("late", "")); rec.Code != http.StatusTooManyRequests {
		t.Errorf("past the limit: %d", rec.Code)
	}
}

// A full account can't save a drawing, and a fault of ours queues nothing, so it can be sent again.
func TestDrawnTrackNotQueued(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	full := d.newAccount(false)
	d.fillToLimit(full, maxTracksPerAccount)
	if rec := d.do(full, http.MethodPost, "/v2/tracks/drawn", drawnBody("one", "")); rec.Code != http.StatusConflict {
		t.Errorf("at the track limit: %d %s", rec.Code, rec.Body)
	}

	me := d.newAccount(false)
	d.exec(`DROP FUNCTION IF EXISTS refuse_drawn_job() CASCADE`) // left by a run that was killed
	d.exec(`CREATE FUNCTION refuse_drawn_job() RETURNS trigger LANGUAGE plpgsql AS $$
		BEGIN IF NEW.payload->>'source' = 'drawn' THEN RAISE EXCEPTION 'refused by the test'; END IF; RETURN NEW; END $$`)
	t.Cleanup(func() { d.exec(`DROP FUNCTION IF EXISTS refuse_drawn_job() CASCADE`) })
	d.exec(`CREATE TRIGGER refuse_drawn_job BEFORE INSERT ON jobs FOR EACH ROW EXECUTE FUNCTION refuse_drawn_job()`)
	if rec := d.do(me, http.MethodPost, "/v2/tracks/drawn", drawnBody("one", "")); rec.Code != http.StatusInternalServerError {
		t.Errorf("a failed enqueue: %d %s", rec.Code, rec.Body)
	}
	d.exec(`DROP FUNCTION refuse_drawn_job() CASCADE`)
	d.draw(me, "one", "")
}

// A split part has the drawing's start and hides its end before its job has run, or if it fails.
func TestDrawnSplitPartBeforeItsJob(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	id := d.draw(me, "split", "09:00")
	at := d.secondStretch(id)
	if ok, err := ingest.EnqueueRouteEdit(context.Background(), d.pool, ingest.EditJob{UserID: me.id, TrackID: id}, &at); err != nil || !ok {
		t.Fatalf("enqueue: %v, %v", ok, err)
	}
	rows := d.listTracks(me)
	if len(rows) != 2 || !rows[0].StartedAt.Equal(rows[1].StartedAt) {
		t.Fatalf("rows %+v, want two with one start", rows)
	}
	for _, row := range rows {
		if row.ID == id {
			continue
		}
		if drawn, est, duration, _ := d.times(row.ID); !drawn || !est || duration != nil {
			t.Errorf("the new part: drawn %v, estimated %v, duration %v", drawn, est, duration)
		}
	}
}

// The typed times are read in the zone they were typed in, wherever a part or a copy starts. The
// test database has no zones, so a lookup gives the account's: changing that stands in for a
// route that crosses into another.
func TestDrawnTrackKeepsItsZone(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me, them := d.newAccount(false), d.newAccount(false)
	id := d.draw(me, "drive", "")
	zone := d.listTracks(me)[0].Timezone
	d.exec(`UPDATE users SET timezone = 'America/Chicago' WHERE id = ANY($1::uuid[])`, []string{me.id, them.id})
	at := d.secondStretch(id)
	d.editRoute(me, id, nil, &at)
	var ids []string
	for _, row := range d.listTracks(me) {
		ids = append(ids, row.ID)
	}
	var created trip
	d.decode(d.do(me, http.MethodPost, "/v2/trips", map[string]any{"name": "Old days", "track_ids": ids}), http.StatusCreated, &created)
	d.sendAndAccept(me, them, created.ID)
	for name, as := range map[string]account{"part": me, "copy": them} {
		rows := d.listTracks(as)
		if len(rows) != 2 {
			t.Errorf("%s: %d tracks", name, len(rows))
		}
		for _, row := range rows {
			if row.Timezone != zone || row.StartedAt.In(mustZone(t, row.Timezone)).Format("2006-01-02 15:04") != "2009-07-04 07:00" {
				t.Errorf("%s: starts %v in %s, want 07:00 in %s", name, row.StartedAt, row.Timezone, zone)
			}
		}
	}
}

// A long straight leg from home comes back when the Private location there is deleted, though
// what was left of the route is nowhere near it.
func TestDrawnTrackComesBackFromAPrivateLocation(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	d.privateLocation(me, 10, 50, 200)
	type m = map[string]any
	body := drawnBody("far", "")
	body["points"] = []m{{"lat": 50, "lon": 10}, {"lat": 50, "lon": 10.07}, {"lat": 50, "lon": 10.1}}
	body["legs"] = []m{{"mode": "freehand"}, {"mode": "freehand"}}
	d.decode(d.do(me, http.MethodPost, "/v2/tracks/drawn", body), http.StatusAccepted, nil)
	if _, err := ingest.Process(context.Background(), d.pool, d.srv.store, d.latestIngestJob(me)); err != nil {
		t.Fatal(err)
	}
	before := *d.listTracks(me)[0].DistanceMeters
	var location string
	if err := d.pool.QueryRow(context.Background(), `SELECT id::text FROM privacy_zones WHERE user_id = $1`, me.id).Scan(&location); err != nil {
		t.Fatal(err)
	}
	d.decode(d.do(me, http.MethodDelete, "/v2/private-locations/"+location, nil), http.StatusNoContent, nil)
	if ids := d.runReprivacyJob(me); len(ids) != 1 {
		t.Errorf("reprocessed %v, want the drawn track", ids)
	}
	if after := *d.listTracks(me)[0].DistanceMeters; before > 2500 || after < 7000 {
		t.Errorf("%.0f m clipped, %.0f m after the location went; want about 2.1 km, then 7.2 km", before, after)
	}
}

// Private locations leaving a point either side of a gap hide the track: it is listed under the
// location, copied and downloaded as nothing, and the same after a reprocess.
func TestDrawnTrackLeftWithNoLineIsHidden(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	ctx := context.Background()
	d.privateLocation(me, 10, 50, 200)
	type m = map[string]any
	body := drawnBody("gap", "")
	body["points"] = []m{{"lat": 50, "lon": 10}, {"lat": 50, "lon": 10.05}, {"lat": 50.05, "lon": 10.05}, {"lat": 50, "lon": 10}}
	body["legs"] = []m{{"mode": "freehand"}, {"mode": "gap"}, {"mode": "freehand"}}
	d.decode(d.do(me, http.MethodPost, "/v2/tracks/drawn", body), http.StatusAccepted, nil)
	res, err := ingest.Process(ctx, d.pool, d.srv.store, d.latestIngestJob(me))
	if err != nil {
		t.Fatal(err)
	}
	check := func(when string) {
		t.Helper()
		var noRoute, listed bool
		if err := d.pool.QueryRow(ctx, `SELECT trajectory IS NULL, hidden_by IS NOT NULL FROM tracks WHERE id = $1`, res.TrackID).Scan(&noRoute, &listed); err != nil {
			t.Fatal(err)
		}
		points, err := ingest.DisplayedPoints(ctx, d.pool, d.srv.store, res.TrackID)
		if err != nil || !noRoute || !listed || points != nil {
			t.Errorf("%s: no route %v, under its location %v, points given out %v, %v", when, noRoute, listed, points, err)
		}
	}
	check("saved")
	d.editRoute(me, res.TrackID, nil, nil)
	check("reprocessed")
}

// An edit leaving an out-and-back one place twice is refused, and the track stays as it was.
func TestRouteEditLeavingOnePlaceIsRefused(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	ctx := context.Background()
	me := d.newAccount(false)
	type m = map[string]any
	body := drawnBody("back", "")
	body["points"] = []m{{"lat": 50, "lon": 10}, {"lat": 50, "lon": 10.02}, {"lat": 50, "lon": 10}}
	body["legs"] = []m{{"mode": "freehand"}, {"mode": "freehand"}}
	d.decode(d.do(me, http.MethodPost, "/v2/tracks/drawn", body), http.StatusAccepted, nil)
	res, err := ingest.Process(ctx, d.pool, d.srv.store, d.latestIngestJob(me))
	if err != nil {
		t.Fatal(err)
	}
	points, err := ingest.DisplayedPoints(ctx, d.pool, d.srv.store, res.TrackID)
	if err != nil {
		t.Fatal(err)
	}
	job := ingest.EditJob{UserID: me.id, TrackID: res.TrackID, Edit: &ingest.RouteEdit{Drop: []int64{points[1].Time.UnixMilli()}}}
	if err := ingest.ProcessRouteEdit(ctx, d.pool, d.srv.store, 0, job); err == nil || !strings.Contains(err.Error(), "less than 1 meter") {
		t.Errorf("edit: %v", err)
	}
	if after := *d.listTracks(me)[0].DistanceMeters; after < 2000 {
		t.Errorf("%.0f m after a refused edit", after)
	}
}

// The demo export is GPX, which would bring a drawn track back as a recorded one.
func TestDemoExportRefusesADrawnTrack(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	id := d.draw(d.newAccount(false), "demo", "09:00")
	files, err := ExportDemoTracks(context.Background(), d.pool, d.srv.store, t.TempDir(), []string{id})
	if err == nil || !strings.Contains(err.Error(), "drawn") || len(files) != 0 {
		t.Errorf("wrote %v, error %v", files, err)
	}
}

// A recording whose segments each hold one point has no line and clears Fog where its points
// stand, saved and reprocessed; it isn't hidden.
func TestRecordingWithoutALineClearsFog(t *testing.T) {
	s3 := newMemS3()
	d := newDBTestWithS3(t, s3)
	ctx := context.Background()
	me := d.newAccount(false)
	var gpx strings.Builder
	gpx.WriteString(`<gpx version="1.1" creator="t" xmlns="http://www.topografix.com/GPX/1/1"><trk>`)
	for i := range 4 {
		fmt.Fprintf(&gpx, `<trkseg><trkpt lat="50" lon="%.3f"><time>2026-05-01T09:%02d:00Z</time></trkpt></trkseg>`, 10+float64(i)*0.03, i)
	}
	gpx.WriteString(`</trk></gpx>`)
	key := "raw/" + me.id + "/dots.gpx"
	s3.Put(key, []byte(gpx.String()))
	res, err := ingest.Process(ctx, d.pool, d.srv.store, ingest.Job{UserID: me.id, Source: "upload", SourceDetail: "dots.gpx", ExternalID: "dots", RawPayloadKey: key})
	if err != nil {
		t.Fatal(err)
	}
	check := func(when string) {
		t.Helper()
		tiles, err := ingest.TrackTiles(ctx, d.pool, res.TrackID)
		if err != nil || len(tiles) < 4 {
			t.Errorf("%s: Fog tiles %v, %v", when, tiles, err)
		}
		points, err := ingest.DisplayedPoints(ctx, d.pool, d.srv.store, res.TrackID)
		if err != nil || len(points) != 4 {
			t.Errorf("%s: %d points given out, %v", when, len(points), err)
		}
	}
	check("saved")
	d.editRoute(me, res.TrackID, nil, nil)
	check("reprocessed")
}

// A camera clock with no zone is read where the drawing is, not in whichever zone lands it on the
// made-up times.
func TestDrawnTrackReadsAPhotosClockInItsZone(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	id := d.draw(me, "walk", "09:00")
	zone := mustZone(t, d.listTracks(me)[0].Timezone)
	fields := map[string]any{"track_id": id, "taken_local": "2009-07-04T15:00:00"}
	if rec := d.do(me, http.MethodPost, "/v2/photos/place", fields); rec.Code != http.StatusUnprocessableEntity {
		t.Errorf("no position: %d %s, want the person asked", rec.Code, rec.Body)
	}
	fields["lon"], fields["lat"] = 10.035, 50
	var got placeResponse
	d.decode(d.do(me, http.MethodPost, "/v2/photos/place", fields), http.StatusOK, &got)
	if want := time.Date(2009, 7, 4, 15, 0, 0, 0, zone); got.TakenAt == nil || !got.TakenAt.Equal(want) {
		t.Errorf("taken at %v, want %v", got.TakenAt, want)
	}
}
