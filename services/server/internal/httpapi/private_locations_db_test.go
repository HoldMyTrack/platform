package httpapi

import (
	"context"
	"encoding/json"
	"fmt"
	"math"
	"net/http"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
)

// northGPX is a walk due north along lon, eleven fixes a minute and about 111 m apart, from
// lat 50.000 to 50.010.
func northGPX(lon float64) []byte {
	var b strings.Builder
	b.WriteString(`<?xml version="1.0"?><gpx><trk><trkseg>`)
	for i := 0; i <= 10; i++ {
		fmt.Fprintf(&b, `<trkpt lat="%.4f" lon="%.4f"><time>2026-05-01T10:%02d:00Z</time></trkpt>`, 50+float64(i)*0.001, lon, i)
	}
	b.WriteString(`</trkseg></trk></gpx>`)
	return []byte(b.String())
}

// ingestNorth uploads northGPX(lon) as name and ingests it, returning the track's id.
func (d *dbTest) ingestNorth(as account, name string, lon float64) string {
	d.t.Helper()
	if resp := d.uploadFile(as, name, northGPX(lon)); resp.Status != "enqueued" {
		d.t.Fatalf("upload %s: %q", name, resp.Status)
	}
	res, err := ingest.Process(context.Background(), d.pool, d.srv.store, d.latestIngestJob(as))
	if err != nil || !res.Persisted {
		d.t.Fatalf("ingest %s: %+v, %v", name, res, err)
	}
	return res.TrackID
}

// reprivacyJobs returns the account's pending reprivacy jobs, oldest first.
func (d *dbTest) reprivacyJobs(as account) []ingest.ReprivacyJob {
	d.t.Helper()
	rows, err := d.pool.Query(context.Background(),
		`SELECT payload FROM jobs WHERE user_id = $1 AND kind = 'reprivacy' AND state = 'pending' ORDER BY id`, as.id)
	if err != nil {
		d.t.Fatal(err)
	}
	defer rows.Close()
	var jobs []ingest.ReprivacyJob
	for rows.Next() {
		var payload []byte
		if err := rows.Scan(&payload); err != nil {
			d.t.Fatal(err)
		}
		var j ingest.ReprivacyJob
		if err := json.Unmarshal(payload, &j); err != nil {
			d.t.Fatal(err)
		}
		jobs = append(jobs, j)
	}
	return jobs
}

// runReprivacyJob runs the account's one pending reprivacy job as the worker would, returning
// the tracks it reprocessed.
func (d *dbTest) runReprivacyJob(as account) []string {
	d.t.Helper()
	ctx := context.Background()
	var id int64
	var payload []byte
	if err := d.pool.QueryRow(ctx,
		`SELECT id, payload FROM jobs WHERE user_id = $1 AND kind = 'reprivacy' AND state = 'pending'`, as.id).Scan(&id, &payload); err != nil {
		d.t.Fatalf("one pending reprivacy job: %v", err)
	}
	var j ingest.ReprivacyJob
	if err := json.Unmarshal(payload, &j); err != nil {
		d.t.Fatal(err)
	}
	if err := ingest.ProcessReprivacy(ctx, d.pool, d.srv.store, id, j); err != nil {
		d.t.Fatal(err)
	}
	if _, err := d.pool.Exec(ctx, `UPDATE jobs SET state = 'done' WHERE id = $1`, id); err != nil {
		d.t.Fatal(err)
	}
	return j.TrackIDs
}

func (d *dbTest) track(as account, id string) trackRow {
	d.t.Helper()
	for _, a := range d.listTracks(as) {
		if a.ID == id {
			return a
		}
	}
	d.t.Fatalf("track %s not listed", id)
	return trackRow{}
}

// nearestM is how close the track's stored trajectory comes to (lon, lat), in metres.
func (d *dbTest) nearestM(id string, lon, lat float64) float64 {
	d.t.Helper()
	var m float64
	if err := d.pool.QueryRow(context.Background(), `
		SELECT ST_Distance(trajectory::geography, ST_SetSRID(ST_MakePoint($2, $3), 4326)::geography)
		FROM tracks WHERE id = $1`, id, lon, lat).Scan(&m); err != nil {
		d.t.Fatal(err)
	}
	return m
}

// Adding, moving, resizing and deleting a Private location reprocesses the tracks it
// touches, from their original uploads, against the account's locations as they are now
// (FR-7.1, IMPLEMENTATION.md §7): a track's hidden end follows the location and comes back
// once it leaves, and a track it covers entirely is hidden and then restored.
func TestPrivateLocationReprocessesTracks(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	walk := d.ingestNorth(me, "walk.gpx", 10.0)
	other := d.ingestNorth(me, "other.gpx", 11.0) // about 70 km east of walk

	distance := func(id string) float64 {
		t.Helper()
		a := d.track(me, id)
		if a.DistanceMeters == nil {
			return 0
		}
		return *a.DistanceMeters
	}
	full := d.track(me, walk)
	fullDistance := distance(walk)
	if full.BBox == nil || fullDistance < 1000 || math.Abs(distance(other)-fullDistance) > 1 {
		t.Fatalf("before any location: walk %+v, other %.0f m", full, distance(other))
	}
	const radiusM = 250
	whole := func(label, id string) {
		t.Helper()
		if got := distance(id); math.Abs(got-fullDistance) > 1 {
			t.Errorf("%s: distance %.0f m, want the whole %.0f", label, got, fullDistance)
		}
	}
	clippedBy := func(label, id string, lon, lat float64) {
		t.Helper()
		// The end is cut up to another radius past the edge (ingest.ClipEnds).
		if lost := fullDistance - distance(id); lost < radiusM-50 || lost > 2*radiusM+50 {
			t.Errorf("%s: %.0f m shorter than the whole %.0f, want %d–%d m", label, lost, fullDistance, radiusM, 2*radiusM)
		}
		if near := d.nearestM(id, lon, lat); near < radiusM-1 {
			t.Errorf("%s: track comes within %.0f m of the location, want at least %d", label, near, radiusM)
		}
	}
	move := func(id string, body map[string]any) {
		t.Helper()
		d.decode(d.do(me, "PATCH", "/v2/private-locations/"+id, body), http.StatusOK, nil)
	}

	// Add one at walk's start: only walk is queued and marked Pending, and once the job runs its
	// start is gone up to past the location's edge.
	var home privateLocation
	d.decode(d.do(me, "POST", "/v2/private-locations", map[string]any{"name": "Home", "lon": 10.0, "lat": 50.0, "radius_m": radiusM}), http.StatusCreated, &home)
	if jobs := d.reprivacyJobs(me); len(jobs) != 1 || !slices.Equal(jobs[0].TrackIDs, []string{walk}) {
		t.Fatalf("after create, jobs %+v, want one for walk only", jobs)
	}
	if !d.track(me, walk).Pending || d.track(me, other).Pending {
		t.Error("after create, want only walk Pending")
	}
	d.runReprivacyJob(me)
	if a := d.track(me, walk); a.Pending || a.Private {
		t.Errorf("after create's job: %+v, want shown and no longer Pending", a)
	}
	clippedBy("created", walk, 10.0, 50.0)
	whole("created, other", other)

	// Move it to other's end: the old circle's tracks are reprocessed as well as the new
	// one's, so walk gets its start back.
	move(home.ID, map[string]any{"name": "Home", "lon": 11.0, "lat": 50.01, "radius_m": radiusM})
	d.runReprivacyJob(me)
	whole("moved away", walk)
	clippedBy("moved to other", other, 11.0, 50.01)

	// A rename changes nothing on the map, so nothing is queued.
	move(home.ID, map[string]any{"name": "Flat", "lon": 11.0, "lat": 50.01, "radius_m": radiusM})
	if jobs := d.reprivacyJobs(me); len(jobs) != 0 {
		t.Errorf("after rename, jobs %+v, want none", jobs)
	}

	if got := d.hiddenBy(walk); got != "" {
		t.Errorf("clipped walk is listed under location %q, want none", got)
	}

	// Move and grow it over the whole of walk: walk is kept but hidden, with no track at all,
	// listed under the location with its circle's bbox.
	move(home.ID, map[string]any{"name": "Flat", "lon": 10.0, "lat": 50.005, "radius_m": 2000})
	d.runReprivacyJob(me)
	if a, want := d.track(me, walk), circleBBox(10.0, 50.005, 2000); !a.Private || !sameBBox(a.BBox, want) || a.Pending {
		t.Errorf("covered: %+v, want kept, Private, with the circle's bbox %v", a, want)
	}
	if got := d.hiddenBy(walk); got != home.ID {
		t.Errorf("covered walk is listed under location %q, want %s", got, home.ID)
	}
	whole("moved away, other", other)

	// Delete it: hidden walk has no track to find it by, and still comes back whole.
	if rec := d.do(me, "DELETE", "/v2/private-locations/"+home.ID, nil); rec.Code != http.StatusNoContent {
		t.Fatalf("delete: %d %s", rec.Code, rec.Body)
	}
	if a := d.track(me, walk); a.BBox != nil || !a.Pending {
		t.Errorf("location deleted, job waiting: %+v, want Pending with no bbox", a)
	}
	d.runReprivacyJob(me)
	restored := d.track(me, walk)
	if restored.Private || restored.Pending || !slices.Equal(restored.BBox, full.BBox) {
		t.Errorf("after delete: %+v, want walk back as it was (bbox %v)", restored, full.BBox)
	}
	whole("deleted", walk)
}

// A track ingested entirely inside a Private location is listed under it from the start.
func TestIngestHiddenTrackListedUnderItsLocation(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	var home privateLocation
	d.decode(d.do(me, "POST", "/v2/private-locations", map[string]any{"name": "Home", "lon": 10.0, "lat": 50.005, "radius_m": 2000}), http.StatusCreated, &home)
	walk := d.ingestNorth(me, "walk.gpx", 10.0)
	if got := d.hiddenBy(walk); got != home.ID {
		t.Errorf("listed under %q, want %s", got, home.ID)
	}
	if a, want := d.track(me, walk), circleBBox(10.0, 50.005, 2000); !a.Private || !sameBBox(a.BBox, want) {
		t.Errorf("row %+v, want Private with the circle's bbox %v", a, want)
	}
}

// hiddenBy is the location a track is listed under while it has no route, "" for none.
func (d *dbTest) hiddenBy(trackID string) string {
	d.t.Helper()
	var id *string
	if err := d.pool.QueryRow(context.Background(), `SELECT hidden_by::text FROM tracks WHERE id = $1`, trackID).Scan(&id); err != nil {
		d.t.Fatal(err)
	}
	if id == nil {
		return ""
	}
	return *id
}

// circleBBox is the bbox of the circle at lon, lat with radiusM, as a row hidden by it carries it.
func circleBBox(lon, lat float64, radiusM int) []float64 {
	dy := float64(radiusM) / 111195
	dx := dy / math.Cos(lat*math.Pi/180)
	return []float64{lon - dx, lat - dy, lon + dx, lat + dy}
}

// sameBBox reports whether two bboxes agree to well under a metre.
func sameBBox(a, b []float64) bool {
	if len(a) != 4 || len(b) != 4 {
		return false
	}
	for i := range a {
		if math.Abs(a[i]-b[i]) > 1e-7 {
			return false
		}
	}
	return true
}

func TestListPrivateLocations(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	var none []privateLocation
	d.decode(d.do(me, "GET", "/v2/private-locations", nil), http.StatusOK, &none)
	if len(none) != 0 {
		t.Fatalf("new account has %d, want none", len(none))
	}
	d.decode(d.do(me, "POST", "/v2/private-locations", map[string]any{"name": "Home", "lon": 10.0, "lat": 50.0, "radius_m": 200}), http.StatusCreated, nil)
	d.decode(d.do(me, "POST", "/v2/private-locations", map[string]any{"name": "Cabin", "lon": 11.0, "lat": 50.0, "radius_m": 200}), http.StatusCreated, nil)
	var got []privateLocation
	d.decode(d.do(me, "GET", "/v2/private-locations", nil), http.StatusOK, &got)
	if len(got) != 2 || got[0].Name != "Cabin" || got[1].Name != "Home" {
		t.Fatalf("got %+v, want Cabin then Home, newest first", got)
	}
}

// A track the reprocess fails on stays Pending, and so off the map with its old geometry,
// until a rerun queued after a delay succeeds; the rest of the batch comes back at once
// (IMPLEMENTATION.md §4.2.5). The waiting rerun doesn't count as rendering.
func TestPrivateLocationReprocessFailureKeepsTrackHidden(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	ctx := context.Background()
	me := d.newAccount(false)
	ok := d.ingestNorth(me, "ok.gpx", 10.0)
	broken := d.ingestNorth(me, "broken.gpx", 10.001)
	var rawKey string
	if err := d.pool.QueryRow(ctx, `SELECT raw_payload_key FROM tracks WHERE id = $1`, broken).Scan(&rawKey); err != nil {
		t.Fatal(err)
	}

	d.decode(d.do(me, "POST", "/v2/private-locations", map[string]any{"name": "Home", "lon": 10.0005, "lat": 50.0, "radius_m": 250}), http.StatusCreated, nil)
	if _, err := d.pool.Exec(ctx, `UPDATE tracks SET raw_payload_key = 'raw/missing.gpx' WHERE id = $1`, broken); err != nil {
		t.Fatal(err)
	}
	var jobID int64
	var payload []byte
	if err := d.pool.QueryRow(ctx,
		`SELECT id, payload FROM jobs WHERE user_id = $1 AND kind = 'reprivacy' AND state = 'pending'`, me.id).Scan(&jobID, &payload); err != nil {
		t.Fatal(err)
	}
	var j ingest.ReprivacyJob
	if err := json.Unmarshal(payload, &j); err != nil {
		t.Fatal(err)
	}
	if err := ingest.ProcessReprivacy(ctx, d.pool, d.srv.store, jobID, j); err == nil {
		t.Fatal("job with a missing original: want an error")
	}
	if _, err := d.pool.Exec(ctx, `UPDATE jobs SET state = 'failed' WHERE id = $1`, jobID); err != nil {
		t.Fatal(err)
	}

	if d.track(me, ok).Pending {
		t.Error("the track that reprocessed: still Pending")
	}
	if !d.track(me, broken).Pending {
		t.Error("the track that failed: no longer Pending, its old geometry back on the map")
	}
	jobs := d.reprivacyJobs(me)
	if len(jobs) != 1 || !slices.Equal(jobs[0].TrackIDs, []string{broken}) || jobs[0].Retry != 1 {
		t.Fatalf("after the failure, jobs %+v, want one rerun of the failed track", jobs)
	}
	var later bool
	if err := d.pool.QueryRow(ctx,
		`SELECT run_after > NOW() FROM jobs WHERE user_id = $1 AND kind = 'reprivacy' AND state = 'pending'`, me.id).Scan(&later); err != nil || !later {
		t.Errorf("rerun runs after a delay: %v, %v", later, err)
	}
	// The test ran the ingests and renders itself; only the rerun is left.
	if _, err := d.pool.Exec(ctx, `UPDATE jobs SET state = 'done' WHERE user_id = $1 AND kind <> 'reprivacy'`, me.id); err != nil {
		t.Fatal(err)
	}
	var status coverageStatusResponse
	d.decode(d.do(me, "GET", "/v2/coverage/status", nil), http.StatusOK, &status)
	if status.Rendering {
		t.Error("coverage status: rendering while only a delayed rerun waits")
	}

	if _, err := d.pool.Exec(ctx, `UPDATE tracks SET raw_payload_key = $2 WHERE id = $1`, broken, rawKey); err != nil {
		t.Fatal(err)
	}
	d.runReprivacyJob(me)
	if d.track(me, broken).Pending {
		t.Error("after a successful rerun: still Pending")
	}
	if near := d.nearestM(broken, 10.0005, 50.0); near < 249 {
		t.Errorf("after the rerun the track comes within %.0f m of the location", near)
	}
}

// The hidden count is the account's own tracks with no track, the rows the list marks
// private (FR-5.1), and none of another account's.
func TestHiddenTracksCount(t *testing.T) {
	d := newDBTest(t)
	me, other := d.newAccount(false), d.newAccount(false)
	at := [2]float64{-81.60, 41.30}
	d.newTrack(me, testTrack{trackType: "walking", at: &at})
	d.newTrack(me, testTrack{trackType: "walking"})
	d.newTrack(me, testTrack{trackType: "walking"})
	d.newTrack(other, testTrack{trackType: "walking"})

	var resp struct {
		Count int `json:"count"`
	}
	d.decode(d.do(me, "GET", "/v2/private-locations/hidden", nil), http.StatusOK, &resp)
	if resp.Count != 2 {
		t.Errorf("count %d, want 2", resp.Count)
	}
}

// Overlapping locations clip as one shape, so an end can lie past where a small location's own
// radius reaches. Deleting it still reprocesses that track, which would otherwise stay
// clipped by a location that no longer exists.
func TestDeletingAnOverlappingLocationFindsEndsPastItsOwnReach(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	ctx := context.Background()
	me := d.newAccount(false)
	walk := d.ingestNorth(me, "walk.gpx", 10.0)
	north := func(m float64) float64 { return 50.0 + m/111195.0 }

	var big, small privateLocation
	d.decode(d.do(me, "POST", "/v2/private-locations", map[string]any{"name": "Home", "lon": 10.0, "lat": 50.0, "radius_m": 300}), http.StatusCreated, &big)
	d.decode(d.do(me, "POST", "/v2/private-locations", map[string]any{"name": "Yard", "lon": 10.0, "lat": north(290), "radius_m": 100}), http.StatusCreated, &small)
	// The track as the two clipped it: starting 690 m north, 400 m from the small one's center,
	// past the 225 m twice its own radius reaches.
	if _, err := d.pool.Exec(ctx, `
		UPDATE tracks SET trajectory = ST_Multi(ST_SetSRID(ST_MakeLine(ST_MakePointM(10.0, $2, 0), ST_MakePointM(10.0, $3, 1)), 4326))
		WHERE id = $1
	`, walk, north(690), north(2000)); err != nil {
		t.Fatal(err)
	}
	if _, err := d.pool.Exec(ctx, `DELETE FROM jobs WHERE user_id = $1 AND kind = 'reprivacy'`, me.id); err != nil {
		t.Fatal(err)
	}

	if rec := d.do(me, "DELETE", "/v2/private-locations/"+small.ID, nil); rec.Code != http.StatusNoContent {
		t.Fatalf("delete: %d %s", rec.Code, rec.Body)
	}
	if jobs := d.reprivacyJobs(me); len(jobs) != 1 || !slices.Contains(jobs[0].TrackIDs, walk) {
		t.Fatalf("after deleting the small location, jobs %+v, want one reprocessing walk", jobs)
	}
}

// A Private location saved while an upload is being ingested still clips it: the save waits
// for the change's lock, sees the locations changed since the clip, and clips again.
func TestLocationSavedDuringIngestStillClipsIt(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	ctx := context.Background()
	me := d.newAccount(false)
	if resp := d.uploadFile(me, "walk.gpx", northGPX(10.0)); resp.Status != "enqueued" {
		t.Fatalf("upload: %q", resp.Status)
	}
	job := d.latestIngestJob(me)

	// A location change in progress, holding the lock the save needs.
	tx, err := d.pool.Begin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer tx.Rollback(ctx)
	if err := ingest.LockZones(ctx, tx, me.id); err != nil {
		t.Fatal(err)
	}
	type outcome struct {
		res ingest.Result
		err error
	}
	done := make(chan outcome, 1)
	go func() {
		res, err := ingest.Process(ctx, d.pool, d.srv.store, job)
		done <- outcome{res, err}
	}()
	// Until the save waits on the lock: by then the track was clipped with no locations.
	for deadline := time.Now().Add(10 * time.Second); time.Now().Before(deadline); time.Sleep(20 * time.Millisecond) {
		var waiting bool
		if err := d.pool.QueryRow(ctx, `
			SELECT EXISTS (SELECT 1 FROM pg_stat_activity
			WHERE wait_event_type = 'Lock' AND query LIKE '%pg_advisory_xact_lock%' AND pid <> pg_backend_pid())
		`).Scan(&waiting); err != nil {
			t.Fatal(err)
		}
		if waiting {
			break
		}
	}
	if _, err := tx.Exec(ctx, `INSERT INTO privacy_zones (user_id, center, radius_m)
		VALUES ($1, ST_SetSRID(ST_MakePoint(10.0, 50.0), 4326)::geography, 250)`, me.id); err != nil {
		t.Fatal(err)
	}
	if err := tx.Commit(ctx); err != nil {
		t.Fatal(err)
	}

	got := <-done
	if got.err != nil || !got.res.Persisted {
		t.Fatalf("ingest: %+v, %v", got.res, got.err)
	}
	if near := d.nearestM(got.res.TrackID, 10.0, 50.0); near < 249 {
		t.Fatalf("the track comes within %.0f m of the location saved during its ingest, want at least 250", near)
	}
}
