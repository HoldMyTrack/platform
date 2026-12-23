package httpapi

// Covers docs/SPEC.md FR-3.8 (drawn tracks).

import (
	"context"
	"encoding/json"
	"net/http"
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
	if m := d.infoLabels(me, guessed); m["Start"] == "" || m["Distance"] == "" || m["End"] != "" || m["Elapsed time"] != "" || m["Pace"] != "" {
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

// Private locations, a route edit with a split, and a Trip copy leave a drawn track drawn.
func TestDrawnTrackStaysDrawn(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	ctx := context.Background()
	d.privateLocation(me, 10, 50, 200)
	guessed, typed := d.draw(me, "guessed", ""), d.draw(me, "typed", "09:00")

	var clipped bool
	if err := d.pool.QueryRow(ctx, `SELECT ST_DWithin(ST_StartPoint(ST_GeometryN(trajectory, 1))::geography, ST_MakePoint(10, 50)::geography, 200)
		FROM tracks WHERE id = $1`, typed).Scan(&clipped); err != nil || clipped {
		t.Errorf("starts inside the Private location: %v, %v", clipped, err)
	}

	var middle int64
	if err := d.pool.QueryRow(ctx, `SELECT (ST_M(ST_StartPoint(ST_GeometryN(trajectory, 2))) * 1000)::bigint FROM tracks WHERE id = $1`, typed).Scan(&middle); err != nil {
		t.Fatal(err)
	}
	for _, id := range []string{guessed, typed} {
		job := ingest.EditJob{UserID: me.id, TrackID: id}
		var at *int64
		if id == typed {
			at = &middle
		}
		if ok, err := ingest.EnqueueRouteEdit(ctx, d.pool, job, at); err != nil || !ok {
			t.Fatalf("enqueue edit: %v, %v", ok, err)
		}
		var jobID int64
		var payload []byte
		if err := d.pool.QueryRow(ctx, `SELECT id, payload FROM jobs WHERE user_id = $1 AND kind = 'edit_route' ORDER BY id DESC LIMIT 1`, me.id).Scan(&jobID, &payload); err != nil {
			t.Fatal(err)
		}
		if err := json.Unmarshal(payload, &job); err != nil {
			t.Fatal(err)
		}
		if err := ingest.ProcessRouteEdit(ctx, d.pool, d.srv.store, jobID, job); err != nil {
			t.Fatalf("edit: %v", err)
		}
	}
	rows := d.listTracks(me)
	if len(rows) != 3 {
		t.Fatalf("%d tracks, want the two and a split piece", len(rows))
	}
	var ids []string
	for _, row := range rows {
		ids = append(ids, row.ID)
		drawn, est, duration, moving := d.times(row.ID)
		if !drawn || moving != nil || est != (duration == nil) || est != (row.ID == guessed) {
			t.Errorf("track %s after the edit: drawn %v, estimated %v, duration %v, moving %v", row.ID, drawn, est, duration, moving)
		}
	}

	them := d.newAccount(false)
	var created trip
	d.decode(d.do(me, http.MethodPost, "/v2/trips", map[string]any{"name": "Old days", "track_ids": ids}), http.StatusCreated, &created)
	d.sendAndAccept(me, them, created.ID)
	copies, estimated := d.listTracks(them), 0
	for _, row := range copies {
		drawn, est, duration, moving := d.times(row.ID)
		if !drawn || moving != nil || est != (duration == nil) {
			t.Errorf("copy: drawn %v, estimated %v, duration %v, moving %v", drawn, est, duration, moving)
		}
		if est {
			estimated++
		}
	}
	if len(copies) != 3 || estimated != 1 {
		t.Errorf("%d copies, %d with a guessed end", len(copies), estimated)
	}
}

func TestDrawnTrackRefusals(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	type m = map[string]any
	point := m{"lat": 50, "lon": 10}
	for name, tc := range map[string]struct {
		change m
		status int
		code   string
	}{
		"tomorrow":        {m{"date": time.Now().AddDate(0, 0, 2).Format("2006-01-02")}, http.StatusBadRequest, "drawn_date"},
		"too long ago":    {m{"date": "1899-01-01"}, http.StatusBadRequest, "drawn_date"},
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
