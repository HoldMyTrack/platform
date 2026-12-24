package httpapi

// Covers docs/SPEC.md FR-3.1, FR-3.3 and FR-3.6 (upload refusals, duplicates, sync ids).

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"slices"
	"strings"
	"sync"
	"testing"

	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
)

const resumeGPX = `<?xml version="1.0"?>
<gpx><trk><trkseg>
<trkpt lat="50.0000" lon="10.0000"><time>2026-05-01T10:00:00Z</time></trkpt>
<trkpt lat="50.0010" lon="10.0010"><time>2026-05-01T10:01:00Z</time></trkpt>
<trkpt lat="50.0020" lon="10.0020"><time>2026-05-01T10:02:00Z</time></trkpt>
</trkseg></trk></gpx>`

// uploadRaw posts one file to the upload endpoint as the given account.
func (d *dbTest) uploadRaw(as account, name string, data []byte) *httptest.ResponseRecorder {
	d.t.Helper()
	var body bytes.Buffer
	mw := multipart.NewWriter(&body)
	part, _ := mw.CreateFormFile("file", name)
	part.Write(data)
	mw.Close()
	return d.send(as, http.MethodPost, "/v2/tracks/upload", mw.FormDataContentType(), body.Bytes())
}

func (d *dbTest) uploadFile(as account, name string, data []byte) uploadResponse {
	d.t.Helper()
	rec := d.uploadRaw(as, name, data)
	var resp uploadResponse
	if rec.Code != http.StatusOK && rec.Code != http.StatusAccepted {
		d.t.Fatalf("upload: status %d: %s", rec.Code, rec.Body.String())
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &resp); err != nil {
		d.t.Fatal(err)
	}
	return resp
}

// latestIngestJob is the account's newest ingest job as the worker takes it: with its inline
// raw payload moved to storage (ingest.PromoteRaw), ready for ingest.Process.
func (d *dbTest) latestIngestJob(as account) ingest.Job {
	d.t.Helper()
	var id int64
	var payload []byte
	if err := d.pool.QueryRow(context.Background(),
		`SELECT id, payload FROM jobs WHERE user_id = $1 AND kind = 'ingest' ORDER BY id DESC LIMIT 1`, as.id).Scan(&id, &payload); err != nil {
		d.t.Fatal(err)
	}
	var j ingest.Job
	if err := json.Unmarshal(payload, &j); err != nil {
		d.t.Fatal(err)
	}
	if err := ingest.PromoteRaw(context.Background(), d.pool, d.srv.store, id, j.RawPayloadKey); err != nil {
		d.t.Fatal(err)
	}
	return j
}

// An ingest cut off after its track row commits isn't "already processed": uploading the
// file again enqueues it, and the job finishes what the first one didn't.
func TestInterruptedIngestResumes(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	ctx := context.Background()

	if resp := d.uploadFile(me, "ride.gpx", []byte(resumeGPX)); resp.Status != "enqueued" {
		t.Fatalf("first upload: %q", resp.Status)
	}
	res, err := ingest.Process(ctx, d.pool, d.srv.store, d.latestIngestJob(me))
	if err != nil || !res.Persisted {
		t.Fatalf("first ingest: %+v, %v", res, err)
	}
	if resp := d.uploadFile(me, "ride.gpx", []byte(resumeGPX)); resp.Status != "already_processed" {
		t.Fatalf("repeat of a finished ingest: %q", resp.Status)
	}

	// The state a worker killed right after the insert leaves behind.
	for _, q := range []string{
		`UPDATE tracks SET ingest_complete = false WHERE id = $1`,
		`DELETE FROM track_tile_masks WHERE track_id = $1`,
	} {
		if _, err := d.pool.Exec(ctx, q, res.TrackID); err != nil {
			t.Fatal(err)
		}
	}

	if resp := d.uploadFile(me, "ride.gpx", []byte(resumeGPX)); resp.Status != "enqueued" {
		t.Fatalf("re-upload of an unfinished ingest: %q", resp.Status)
	}
	res2, err := ingest.Process(ctx, d.pool, d.srv.store, d.latestIngestJob(me))
	if err != nil || !res2.Persisted || res2.TrackID != res.TrackID {
		t.Fatalf("resumed ingest: %+v, %v", res2, err)
	}
	var complete bool
	var masks int
	if err := d.pool.QueryRow(ctx, `
		SELECT a.ingest_complete,
		       (SELECT count(*) FROM track_tile_masks WHERE track_id = a.id)
		FROM tracks a WHERE a.id = $1`, res.TrackID).Scan(&complete, &masks); err != nil {
		t.Fatal(err)
	}
	if !complete || masks == 0 {
		t.Fatalf("after resume: complete %v, masks %d", complete, masks)
	}
}

// A single file over maxUploadBytes is refused, not silently cut off at the limit.
func TestOversizedFileUploadIsRefused(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	var body bytes.Buffer
	mw := multipart.NewWriter(&body)
	part, _ := mw.CreateFormFile("file", "huge.gpx")
	part.Write(make([]byte, maxUploadBytes+1))
	mw.Close()
	if rec := d.send(me, http.MethodPost, "/v2/tracks/upload", mw.FormDataContentType(), body.Bytes()); rec.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("status %d, want 413", rec.Code)
	}
}

// Past the hourly limit an account's uploads are refused before their body is read; another
// account's still go through.
func TestUploadsPastTheHourlyLimitAreRefused(t *testing.T) {
	d := newDBTest(t)
	d.srv.SetUploadsPerHour(2)
	me, other := d.newAccount(false), d.newAccount(false)
	for i := range 2 {
		if rec := d.uploadRaw(me, "notes.txt", []byte("x")); rec.Code != http.StatusUnsupportedMediaType {
			t.Fatalf("upload %d: status %d, want 415", i+1, rec.Code)
		}
	}
	rec := d.uploadRaw(me, "ride.gpx", []byte(resumeGPX))
	if rec.Code != http.StatusTooManyRequests {
		t.Fatalf("third upload: status %d, want 429", rec.Code)
	}
	if !strings.Contains(rec.Body.String(), "at most 2") {
		t.Fatalf("third upload: body %q, want the limit named", rec.Body.String())
	}
	if rec := d.uploadRaw(other, "notes.txt", []byte("x")); rec.Code != http.StatusUnsupportedMediaType {
		t.Fatalf("another account: status %d, want 415", rec.Code)
	}
}

// A job's status is its owner's to read: another account asking after the same file (the
// same external_id, its SHA-256) learns nothing.
func TestTrackStatusIsPerAccount(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me, other := d.newAccount(false), d.newAccount(false)
	resp := d.uploadFile(me, "ride.gpx", []byte(resumeGPX))

	var mine, theirs statusResponse
	d.decode(d.do(me, http.MethodGet, "/v2/uploads/"+resp.ExternalID, nil), http.StatusOK, &mine)
	d.decode(d.do(other, http.MethodGet, "/v2/uploads/"+resp.ExternalID, nil), http.StatusOK, &theirs)
	if mine.Status != "processing" || theirs.Status != "unknown" {
		t.Fatalf("owner sees %q, another account %q; want processing, unknown", mine.Status, theirs.Status)
	}
}

// A synced track's external_id becomes part of an object key and of two VARCHAR(255)
// columns, so one that could nest the key or overflow them is rejected up front.
func TestSyncRejectsAnUnsafeExternalID(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	points := []map[string]any{
		{"lat": 50.0, "lon": 10.0, "time": "2026-05-01T10:00:00Z"},
		{"lat": 50.001, "lon": 10.001, "time": "2026-05-01T10:01:00Z"},
	}
	ids := []string{"../other", "a/b", strings.Repeat("x", 201), "3f2c9a1e-7b4d-4e8a-9c1f-2b6d8e0a4c57"}
	var acts []map[string]any
	for _, id := range ids {
		acts = append(acts, map[string]any{"external_id": id, "track_type": "walk", "points": points})
	}
	var resp syncTracksResponse
	d.decode(d.do(me, http.MethodPost, "/v2/sync/tracks", map[string]any{"source": "healthconnect", "tracks": acts}), http.StatusOK, &resp)
	want := []string{"rejected", "rejected", "rejected", "enqueued"}
	for i, r := range resp.Results {
		if r.Status != want[i] {
			t.Errorf("%.20q: %s (%s), want %s", ids[i], r.Status, r.Error, want[i])
		}
	}
}

// A fault in queuing is the request's failure, never a verdict on its tracks: a rejected one
// waits on the phone until the user sends it again.
func TestSyncAnswers500WhenTheTracksCantBeQueued(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	ctx := context.Background()
	exec := func(sql string) {
		t.Helper()
		if _, err := d.pool.Exec(ctx, sql); err != nil {
			t.Fatal(err)
		}
	}
	// Named for this run's account, so a killed run leaves nothing a later one trips on.
	fn := "refuse_jobs_" + strings.ReplaceAll(me.id, "-", "")
	exec(`CREATE FUNCTION ` + fn + `() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'refused'; END $$`)
	t.Cleanup(func() { exec(`DROP FUNCTION IF EXISTS ` + fn + `() CASCADE`) })
	exec(`CREATE TRIGGER ` + fn + ` BEFORE INSERT ON jobs FOR EACH ROW WHEN (NEW.user_id = '` + me.id + `') EXECUTE FUNCTION ` + fn + `()`)
	body := map[string]any{"source": "recorded", "tracks": []map[string]any{{
		"external_id": "r1", "track_type": "walk", "points": []map[string]any{
			{"lat": 50.0, "lon": 10.0, "time": "2026-05-01T10:00:00Z"},
			{"lat": 50.001, "lon": 10.001, "time": "2026-05-01T10:01:00Z"},
		},
	}}}
	rec := d.do(me, http.MethodPost, "/v2/sync/tracks", body)
	if rec.Code != http.StatusInternalServerError || strings.Contains(rec.Body.String(), "rejected") {
		t.Fatalf("%d %s, want 500 with no result", rec.Code, rec.Body)
	}
	exec(`DROP FUNCTION ` + fn + `() CASCADE`)
	var resp syncTracksResponse
	d.decode(d.do(me, http.MethodPost, "/v2/sync/tracks", body), http.StatusOK, &resp)
	if resp.Results[0].Status != "enqueued" {
		t.Errorf("sent again: %+v, want enqueued", resp.Results[0])
	}
}

// A track route given an id that isn't a UUID answers 404, not the 500 Postgres's refusal
// to parse it used to become.
func TestTrackRoutesRefuseMalformedIDs(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	for _, tc := range []struct{ method, path string }{
		{http.MethodPatch, "/v2/tracks/not-a-uuid"},
		{http.MethodDelete, "/v2/tracks/not-a-uuid"},
		{http.MethodGet, "/v2/tracks/not-a-uuid/route-metrics"},
		{http.MethodGet, "/v2/tracks/not-a-uuid/route-points"},
		{http.MethodPost, "/v2/tracks/not-a-uuid/route-edit"},
	} {
		if rec := d.do(me, tc.method, tc.path, map[string]any{}); rec.Code != http.StatusNotFound {
			t.Errorf("%s %s: %d, want 404", tc.method, tc.path, rec.Code)
		}
	}
}

// Coordinates that aren't a tile are a 400, not ST_TileEnvelope's error surfacing as a 500.
func TestTileRoutesRefuseOutOfRangeCoordinates(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	for _, path := range []string{
		"/tiles/v1/tracks/-1/0/0.mvt", "/tiles/v1/tracks/2/4/0.mvt", "/tiles/v1/tracks/2/0/-1.mvt",
		"/tiles/v1/tracks/40/0/0.mvt", "/tiles/v1/fog-vector/3/8/0.mvt",
	} {
		if rec := d.do(me, http.MethodGet, path, nil); rec.Code != http.StatusBadRequest {
			t.Errorf("%s: %d, want 400", path, rec.Code)
		}
	}
	if rec := d.do(me, http.MethodGet, "/tiles/v1/tracks/2/3/3.mvt", nil); rec.Code != http.StatusOK {
		t.Errorf("a real tile: %d, want 200", rec.Code)
	}
}

// Creates racing each other still stop at the limit: each counts under a per-account lock.
func TestPrivateLocationLimitHoldsUnderConcurrency(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	var wg sync.WaitGroup
	for i := 0; i < maxPrivateLocations+10; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			d.do(me, http.MethodPost, "/v2/private-locations", map[string]any{"lat": 10 + float64(i)*0.01, "lon": 20, "radius_m": 200})
		}(i)
	}
	wg.Wait()
	var n int
	if err := d.pool.QueryRow(context.Background(), `SELECT count(*) FROM privacy_zones WHERE user_id = $1`, me.id).Scan(&n); err != nil {
		t.Fatal(err)
	}
	if n != maxPrivateLocations {
		t.Fatalf("%d locations, want %d", n, maxPrivateLocations)
	}
}

// A .zip is refused with a message of its own: archives aren't imported (ADR-0039).
func TestZipUploadIsRefused(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	rec := d.uploadRaw(me, "export.zip", []byte("PK\x03\x04"))
	if rec.Code != http.StatusUnsupportedMediaType || !strings.Contains(rec.Body.String(), "can't be imported") {
		t.Errorf("status %d, %q; want 415 with the archive message", rec.Code, rec.Body.String())
	}
	var jobs int
	if err := d.pool.QueryRow(context.Background(), `SELECT count(*) FROM jobs WHERE user_id = $1`, me.id).Scan(&jobs); err != nil || jobs != 0 {
		t.Errorf("%d jobs (%v), want none", jobs, err)
	}
}

// Ingest drops a point no place on Earth has before it reaches the stored track: one
// latitude past the pole otherwise ended up in the trajectory, the tile index and the stats.
func TestIngestDropsImpossiblePoints(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	gpx := strings.Replace(resumeGPX, `<trkpt lat="50.0010" lon="10.0010">`, `<trkpt lat="95" lon="10.0010">`, 1)
	d.uploadFile(me, "pole.gpx", []byte(gpx))
	res, err := ingest.Process(context.Background(), d.pool, d.srv.store, d.latestIngestJob(me))
	if err != nil {
		t.Fatal(err)
	}
	var points int
	var maxLat float64
	if err := d.pool.QueryRow(context.Background(), `
		SELECT ST_NPoints(a.trajectory), ST_YMax(a.trajectory)
		FROM tracks a WHERE a.id = $1`, res.TrackID).Scan(&points, &maxLat); err != nil {
		t.Fatal(err)
	}
	if points != 2 || maxLat > 90 {
		t.Fatalf("%d points, max latitude %v; want the 2 real points", points, maxLat)
	}
}

// Google Maps Timeline import is gone (ADR-0039): the sync endpoint refuses its source.
func TestSyncRefusesTimelineSource(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	body := map[string]any{"source": "timeline", "tracks": []map[string]any{{
		"external_id": "seg-1777629600-1777630200",
		"track_type":  "driving",
		"points": []map[string]any{
			{"lat": 50.0, "lon": 10.0, "time": "2026-05-01T10:00:00Z"},
			{"lat": 50.01, "lon": 10.01, "time": "2026-05-01T10:05:00Z"},
		},
	}}}
	if code := d.do(me, http.MethodPost, "/v2/sync/tracks", body).Code; code != http.StatusBadRequest {
		t.Errorf("status %d, want 400", code)
	}
}

// A sync request answers without touching object storage: each new track's job carries its
// raw payload inline, already-ingested ones are found in one query, and the worker's
// PromoteRaw moves the bytes to the raw key and clears them from the row.
func TestSyncEnqueuesRawPayloadsInline(t *testing.T) {
	s3 := newMemS3()
	d := newDBTestWithS3(t, s3)
	me := d.newAccount(false)
	ctx := context.Background()
	points := []map[string]any{
		{"lat": 50.0, "lon": 10.0, "time": "2026-05-01T10:00:00Z"},
		{"lat": 50.001, "lon": 10.001, "time": "2026-05-01T10:01:00Z"},
		{"lat": 50.002, "lon": 10.002, "time": "2026-05-01T10:02:00Z"},
	}
	sync := func(ids ...string) []syncTrackResult {
		var acts []map[string]any
		for _, id := range ids {
			acts = append(acts, map[string]any{"external_id": id, "track_type": "walk", "points": points})
		}
		var resp syncTracksResponse
		d.decode(d.do(me, http.MethodPost, "/v2/sync/tracks", map[string]any{"source": "healthconnect", "tracks": acts}), http.StatusOK, &resp)
		return resp.Results
	}

	got := sync("first-walk", "../bad", "second-walk")
	for i, want := range []string{"enqueued", "rejected", "enqueued"} {
		if got[i].Status != want {
			t.Errorf("result %d: %s, want %s", i, got[i].Status, want)
		}
	}
	key := "raw/" + me.id + "/healthconnect/second-walk.json"
	if s3.Has(key) {
		t.Fatal("the request wrote the raw payload to storage")
	}
	var inline int
	if err := d.pool.QueryRow(ctx, `SELECT count(*) FROM jobs WHERE user_id = $1 AND raw IS NOT NULL`, me.id).Scan(&inline); err != nil || inline != 2 {
		t.Fatalf("jobs with an inline payload: %d, %v", inline, err)
	}

	res, err := ingest.Process(ctx, d.pool, d.srv.store, d.latestIngestJob(me))
	if err != nil || !res.Persisted {
		t.Fatalf("ingest: %+v, %v", res, err)
	}
	if !s3.Has(key) {
		t.Fatal("PromoteRaw didn't write the raw payload")
	}
	obj, err := d.srv.store.Get(ctx, key)
	if err != nil {
		t.Fatal(err)
	}
	stored, err := io.ReadAll(obj)
	obj.Close()
	if err != nil {
		t.Fatal(err)
	}
	var rawBytes *int64
	if err := d.pool.QueryRow(ctx, `SELECT raw_bytes FROM tracks WHERE id = $1`, res.TrackID).Scan(&rawBytes); err != nil {
		t.Fatal(err)
	}
	if rawBytes == nil || *rawBytes != int64(len(stored)) {
		t.Errorf("raw_bytes %v, want the object's %d", rawBytes, len(stored))
	}
	var cleared bool
	if err := d.pool.QueryRow(ctx, `SELECT raw IS NULL FROM jobs WHERE user_id = $1 AND payload->>'external_id' = 'second-walk'`, me.id).Scan(&cleared); err != nil || !cleared {
		t.Fatalf("raw cleared: %v, %v", cleared, err)
	}

	got = sync("second-walk", "third-walk")
	for i, want := range []string{"already_processed", "enqueued"} {
		if got[i].Status != want {
			t.Errorf("repeat result %d: %s, want %s", i, got[i].Status, want)
		}
	}
}

// `POST /v2/sync/known` answers which of a phone's sessions the account has: ingested or still
// queued, and no longer once the track is deleted. Only the asker's own, only that source.
func TestSyncKnownAnswersWhatTheAccountHas(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	other := d.newAccount(false)
	ctx := context.Background()
	points := []map[string]any{
		{"lat": 50.0, "lon": 10.0, "time": "2026-05-01T10:00:00Z"},
		{"lat": 50.001, "lon": 10.001, "time": "2026-05-01T10:01:00Z"},
	}
	sync := func(as account, source string, ids ...string) {
		var acts []map[string]any
		for _, id := range ids {
			acts = append(acts, map[string]any{"external_id": id, "track_type": "walk", "points": points})
		}
		d.decode(d.do(as, http.MethodPost, "/v2/sync/tracks", map[string]any{"source": source, "tracks": acts}), http.StatusOK, nil)
	}
	ask := func(ids ...string) syncKnownResponse {
		var resp syncKnownResponse
		d.decode(d.do(me, http.MethodPost, "/v2/sync/known", map[string]any{"source": "healthconnect", "external_ids": ids}), http.StatusOK, &resp)
		slices.Sort(resp.Known)
		slices.Sort(resp.Processing)
		return resp
	}
	known := func(ids ...string) []string { return ask(ids...).Known }

	sync(me, "healthconnect", "ingested")
	job := d.latestIngestJob(me)
	res, err := ingest.Process(ctx, d.pool, d.srv.store, job)
	if err != nil || !res.Persisted {
		t.Fatalf("ingest: %+v, %v", res, err)
	}
	if _, err := d.pool.Exec(ctx, `UPDATE jobs SET state = 'done' WHERE user_id = $1`, me.id); err != nil {
		t.Fatal(err)
	}
	sync(me, "healthconnect", "queued")
	sync(me, "recorded", "other-source")
	sync(other, "healthconnect", "someone-elses")

	got := ask("ingested", "queued", "other-source", "someone-elses", "never-sent")
	if want := []string{"ingested", "queued"}; !slices.Equal(got.Known, want) {
		t.Fatalf("known: %v, want %v", got.Known, want)
	}
	// Only the job still waiting is on its way: the ingested one has landed.
	if want := []string{"queued"}; !slices.Equal(got.Processing, want) {
		t.Fatalf("processing: %v, want %v", got.Processing, want)
	}

	// A job that failed before making a row is neither: the phone offers it again.
	sync(me, "healthconnect", "failing")
	if _, err := d.pool.Exec(ctx, `UPDATE jobs SET state = 'failed' WHERE user_id = $1 AND payload->>'external_id' = 'failing'`, me.id); err != nil {
		t.Fatal(err)
	}
	if got := ask("failing"); len(got.Known) != 0 || len(got.Processing) != 0 {
		t.Fatalf("failed job: %+v, want neither known nor processing", got)
	}

	if rec := d.do(me, http.MethodDelete, "/v2/tracks/"+res.TrackID, nil); rec.Code != http.StatusNoContent && rec.Code != http.StatusOK {
		t.Fatalf("delete: %d %s", rec.Code, rec.Body.String())
	}
	if got, want := known("ingested", "queued"), []string{"queued"}; !slices.Equal(got, want) {
		t.Errorf("after delete: %v, want %v", got, want)
	}

	for _, body := range []map[string]any{
		{"source": "strava", "external_ids": []string{"x"}},
		{"source": "healthconnect", "external_ids": []string{"../x"}},
	} {
		if rec := d.do(me, http.MethodPost, "/v2/sync/known", body); rec.Code != http.StatusBadRequest {
			t.Errorf("%v: %d, want 400", body, rec.Code)
		}
	}
	demo := d.newAccount(true)
	if rec := d.do(demo, http.MethodPost, "/v2/sync/known", map[string]any{"source": "healthconnect", "external_ids": []string{"x"}}); rec.Code != http.StatusForbidden {
		t.Errorf("demo: %d, want 403", rec.Code)
	}
}

// A file or synced track that can't become a track is refused when sent, with its reason, and
// leaves no job: anything accepted becomes a track.
func TestTracksThatCantBecomeOneAreRefusedWhenSent(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	ctx := context.Background()

	planned := `<gpx><trk><trkseg><trkpt lat="50" lon="10"/><trkpt lat="50.01" lon="10.01"/></trkseg></trk></gpx>`
	old := `<gpx><trk><trkseg><trkpt lat="50" lon="10"><time>1965-07-04T08:00:00Z</time></trkpt><trkpt lat="50.01" lon="10.01"><time>1965-07-04T09:00:00Z</time></trkpt></trkseg></trk></gpx>`
	still := `<gpx><trk><trkseg><trkpt lat="50" lon="10"><time>2026-05-01T08:00:00Z</time></trkpt><trkpt lat="50" lon="10"><time>2026-05-01T09:00:00Z</time></trkpt></trkseg></trk></gpx>`
	longType := strings.Replace(resumeGPX, "<trk>", "<trk><type>"+strings.Repeat("a", 51)+"</type>", 1)
	for _, c := range []struct{ name, file, code, message string }{
		{"planned.gpx", planned, "no_timestamps", "no timestamps"},
		{"old.gpx", old, "before_1970", "before 1970"},
		{"still.gpx", still, "no_movement", "no movement"},
		{"typed.gpx", longType, "track_type_too_long", "50 characters"},
	} {
		rec := d.uploadRaw(me, c.name, []byte(c.file))
		var body apiErrorBody
		if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
			t.Fatal(err)
		}
		if rec.Code != http.StatusUnprocessableEntity || body.Error != c.code || !strings.Contains(body.Message, c.message) {
			t.Errorf("%s: %d %+v, want 422 %s", c.name, rec.Code, body, c.code)
		}
	}

	ele := func(m float64) map[string]any {
		return map[string]any{"lat": 50.0, "lon": 10.0, "time": "2026-05-01T10:00:00Z", "elevation_m": m}
	}
	corrupt := []map[string]any{ele(0), {"lat": 50.001, "lon": 10.001, "time": "2026-05-01T10:01:00Z", "elevation_m": 1e7}}
	var resp syncTracksResponse
	d.decode(d.do(me, http.MethodPost, "/v2/sync/tracks", map[string]any{"source": "recorded", "tracks": []map[string]any{
		{"external_id": "corrupt", "track_type": "walk", "points": corrupt},
	}}), http.StatusOK, &resp)
	if r := resp.Results[0]; r.Status != "rejected" || !strings.Contains(r.Error, "beyond any real one") {
		t.Errorf("synced track with a corrupt elevation: %+v, want rejected as implausible", r)
	}
	stillPoints := []map[string]any{ele(0), {"lat": 50.0, "lon": 10.0, "time": "2026-05-01T10:01:00Z"}}
	d.decode(d.do(me, http.MethodPost, "/v2/sync/tracks", map[string]any{"source": "recorded", "tracks": []map[string]any{
		{"external_id": "still", "track_type": "walk", "points": stillPoints},
	}}), http.StatusOK, &resp)
	if r := resp.Results[0]; r.Status != "rejected" || !strings.Contains(r.Error, "no movement") {
		t.Errorf("synced track that never moves: %+v, want rejected", r)
	}
	// Sent again after it was saved, before the rule: already here, not refused.
	if _, err := d.pool.Exec(ctx, `
		INSERT INTO tracks (user_id, source, external_id, track_type, started_at, timezone, ingest_complete)
		VALUES ($1, 'recorded', 'still', 'walk', '2026-05-01T10:00:00Z', 'UTC', true)`, me.id); err != nil {
		t.Fatal(err)
	}
	d.decode(d.do(me, http.MethodPost, "/v2/sync/tracks", map[string]any{"source": "recorded", "tracks": []map[string]any{
		{"external_id": "still", "track_type": "walk", "points": stillPoints},
	}}), http.StatusOK, &resp)
	if r := resp.Results[0]; r.Status != "already_processed" {
		t.Errorf("a saved track that never moves, sent again: %+v, want already_processed", r)
	}
	walk := []map[string]any{ele(0), {"lat": 50.001, "lon": 10.001, "time": "2026-05-01T10:01:00Z"}}
	d.decode(d.do(me, http.MethodPost, "/v2/sync/tracks", map[string]any{"source": "recorded", "tracks": []map[string]any{
		{"external_id": "nul", "track_type": "walk", "name": "a\u0000b", "points": walk},
	}}), http.StatusOK, &resp)
	if r := resp.Results[0]; r.Status != "rejected" || !strings.Contains(r.Error, "NUL") {
		t.Errorf("synced track named with a NUL: %+v, want rejected", r)
	}

	// Past the uploads waiting to be checked, one more is refused as busy, and isn't counted
	// against the account's hourly uploads.
	d.srv.SetUploadsPerHour(1)
	waits := d.srv.fileWaits
	d.srv.fileWaits = make(chan struct{})
	if rec := d.uploadRaw(me, "ride.gpx", []byte(resumeGPX)); rec.Code != http.StatusTooManyRequests || !strings.Contains(rec.Body.String(), "upload_busy") {
		t.Errorf("upload with no room to wait: %d %s, want 429 upload_busy", rec.Code, rec.Body.String())
	}
	d.srv.fileWaits = waits
	if rec := d.uploadRaw(me, "ride.gpx", []byte(resumeGPX)); rec.Code != http.StatusAccepted {
		t.Errorf("upload after a busy refusal: %d %s, want 202", rec.Code, rec.Body.String())
	}
	if _, err := d.pool.Exec(ctx, `DELETE FROM jobs WHERE user_id = $1`, me.id); err != nil {
		t.Fatal(err)
	}

	var jobs int
	if err := d.pool.QueryRow(ctx, `SELECT count(*) FROM jobs WHERE user_id = $1 AND kind = 'ingest'`, me.id).Scan(&jobs); err != nil {
		t.Fatal(err)
	}
	if jobs != 0 {
		t.Errorf("%d ingest jobs, want none", jobs)
	}
}
