package httpapi

// Covers docs/SPEC.md FR-5.9 (splitting).

import (
	"context"
	"encoding/json"
	"net/http"
	"strconv"
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
)

// Six points a minute apart, 10:00 to 10:05.
const splitGPX = `<?xml version="1.0"?>
<gpx><trk><trkseg>
<trkpt lat="50.0000" lon="10.0000"><time>2026-05-01T10:00:00Z</time></trkpt>
<trkpt lat="50.0010" lon="10.0010"><time>2026-05-01T10:01:00Z</time></trkpt>
<trkpt lat="50.0020" lon="10.0020"><time>2026-05-01T10:02:00Z</time></trkpt>
<trkpt lat="50.0030" lon="10.0030"><time>2026-05-01T10:03:00Z</time></trkpt>
<trkpt lat="50.0040" lon="10.0040"><time>2026-05-01T10:04:00Z</time></trkpt>
<trkpt lat="50.0050" lon="10.0050"><time>2026-05-01T10:05:00Z</time></trkpt>
</trkseg></trk></gpx>`

// runEditJob runs the account's newest edit_route job as the worker would.
func (d *dbTest) runEditJob(as account) {
	d.t.Helper()
	var id int64
	var payload []byte
	if err := d.pool.QueryRow(context.Background(),
		`SELECT id, payload FROM jobs WHERE user_id = $1 AND kind = 'edit_route' ORDER BY id DESC LIMIT 1`, as.id).Scan(&id, &payload); err != nil {
		d.t.Fatal(err)
	}
	var j ingest.EditJob
	if err := json.Unmarshal(payload, &j); err != nil {
		d.t.Fatal(err)
	}
	if err := ingest.ProcessRouteEdit(context.Background(), d.pool, d.srv.store, id, j); err != nil {
		d.t.Fatal(err)
	}
}

func (d *dbTest) listTracks(as account) []trackRow {
	d.t.Helper()
	var resp tracksResponse
	d.decode(d.do(as, "GET", "/v2/tracks", nil), http.StatusOK, &resp)
	return resp.Tracks
}

// Split one track in two (§4.7.8): each piece is a full track with its own numbers and
// track, and the original file still counts as imported.
func TestSplit(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	ctx := context.Background()

	if resp := d.uploadFile(me, "day.gpx", []byte(splitGPX)); resp.Status != "enqueued" {
		t.Fatalf("upload: %q", resp.Status)
	}
	res, err := ingest.Process(ctx, d.pool, d.srv.store, d.latestIngestJob(me))
	if err != nil || !res.Persisted {
		t.Fatalf("ingest: %+v, %v", res, err)
	}
	orig := res.TrackID
	var tripID string
	if err := d.pool.QueryRow(ctx, `INSERT INTO trips (user_id, name) VALUES ($1, 'Trip') RETURNING id`, me.id).Scan(&tripID); err != nil {
		t.Fatal(err)
	}
	if _, err := d.pool.Exec(ctx, `INSERT INTO trip_tracks (trip_id, track_id) VALUES ($1, $2)`, tripID, orig); err != nil {
		t.Fatal(err)
	}

	at := func(min int) int64 { return time.Date(2026, 5, 1, 10, min, 0, 0, time.UTC).UnixMilli() }
	editPath := "/v2/tracks/" + orig + "/route-edit"

	// One point on a side isn't a track.
	for _, m := range []int{0, 5} {
		if rec := d.do(me, "POST", editPath, map[string]any{"edit": nil, "split_at": at(m)}); rec.Code != http.StatusBadRequest {
			t.Errorf("split at 10:0%d: %d, want 400", m, rec.Code)
		}
	}
	// A Chop saved with the split applies to both pieces.
	chop := map[string]any{"keep": []int64{at(0), at(4)}}
	if rec := d.do(me, "POST", editPath, map[string]any{"edit": chop, "split_at": at(2)}); rec.Code != http.StatusAccepted {
		t.Fatalf("split: %d %s", rec.Code, rec.Body.String())
	}
	list := d.listTracks(me)
	if len(list) != 2 || !list[0].Pending || !list[1].Pending {
		t.Fatalf("after split: %+v, want two Pending pieces", list)
	}
	d.runEditJob(me)

	list = d.listTracks(me)
	if len(list) != 2 {
		t.Fatalf("after the job: %d tracks", len(list))
	}
	second, first := list[0], list[1] // newest first
	if first.ID != orig || second.ID == orig {
		t.Fatalf("pieces %s, %s: the original should keep the earlier part", first.ID, second.ID)
	}
	var sizes []int64
	if err := d.pool.QueryRow(ctx, `SELECT array_agg(raw_bytes) FROM tracks WHERE id = ANY($1)`,
		[]string{first.ID, second.ID}).Scan(&sizes); err != nil {
		t.Fatal(err)
	}
	if len(sizes) != 2 || sizes[0] != int64(len(splitGPX)) || sizes[1] != sizes[0] {
		t.Errorf("pieces' raw_bytes %v, want both %d: they share the original", sizes, len(splitGPX))
	}
	for _, c := range []struct {
		row      trackRow
		start    int
		duration int32
	}{{first, 0, 120}, {second, 2, 120}} {
		if c.row.Pending || c.row.Split == nil || c.row.Split.Group != orig ||
			!c.row.StartedAt.Equal(time.UnixMilli(at(c.start))) ||
			c.row.DurationSeconds == nil || *c.row.DurationSeconds != c.duration ||
			len(c.row.Trips) != 1 {
			t.Errorf("piece %+v, want starting 10:0%d, %ds, in the Trip", c.row, c.start, c.duration)
		}
	}
	if *first.Split.To != at(2) || first.Split.From != nil || *second.Split.From != at(2) || second.Split.To != nil {
		t.Errorf("ranges %+v / %+v, want meeting at 10:02", first.Split, second.Split)
	}

	// The editor opens on the piece's own points: 10:02 to 10:05, the Chop still in its spec.
	var pts routePointsResponse
	d.decode(d.do(me, "GET", "/v2/tracks/"+second.ID+"/route-points", nil), http.StatusOK, &pts)
	if len(pts.Points) != 4 || int64(pts.Points[0][2]) != at(2) || pts.Edit == nil || pts.Edit.Keep == nil {
		t.Errorf("second piece's points %v edit %+v", pts.Points, pts.Edit)
	}

	// The file is still the one already imported.
	if resp := d.uploadFile(me, "day.gpx", []byte(splitGPX)); resp.Status != "already_processed" {
		t.Errorf("re-upload after a split: %q", resp.Status)
	}

}

// The web splits anywhere on the line by adding a point there first. A track of two points has no
// recorded one to share, so each part keeps a line only if the added point is an end of both, and
// stays one when either part's own edits are taken off.
func TestSplitBetweenTwoPoints(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	const gpx = `<?xml version="1.0"?>
<gpx><trk><trkseg>
<trkpt lat="50.0000" lon="10.0000"><time>2026-05-01T10:00:00Z</time></trkpt>
<trkpt lat="50.0100" lon="10.0000"><time>2026-05-01T10:10:00Z</time></trkpt>
</trkseg></trk></gpx>`
	if resp := d.uploadFile(me, "leg.gpx", []byte(gpx)); resp.Status != "enqueued" {
		t.Fatalf("upload: %q", resp.Status)
	}
	if res, err := ingest.Process(context.Background(), d.pool, d.srv.store, d.latestIngestJob(me)); err != nil || !res.Persisted {
		t.Fatalf("ingest: %+v, %v", res, err)
	}
	at := time.Date(2026, 5, 1, 10, 4, 0, 0, time.UTC).UnixMilli()
	edit := map[string]any{"add": map[string]any{strconv.FormatInt(at, 10): []float64{10, 50.004}}}
	path := "/v2/tracks/" + d.listTracks(me)[0].ID + "/route-edit"
	if rec := d.do(me, "POST", path, map[string]any{"edit": edit, "split_at": at}); rec.Code != http.StatusAccepted {
		t.Fatalf("split: %d %s", rec.Code, rec.Body.String())
	}
	d.runEditJob(me)

	check := func(when string) {
		t.Helper()
		list := d.listTracks(me)
		if len(list) != 2 {
			t.Fatalf("%s: %d tracks, want two parts", when, len(list))
		}
		for i, want := range []int32{360, 240} { // newest first
			if list[i].Pending || list[i].DurationSeconds == nil || *list[i].DurationSeconds != want {
				t.Errorf("%s: part %d is %+v, want %ds", when, i, list[i], want)
			}
			var pts routePointsResponse
			d.decode(d.do(me, "GET", "/v2/tracks/"+list[i].ID+"/route-points", nil), http.StatusOK, &pts)
			if len(pts.Points) != 2 {
				t.Errorf("%s: part %d opens on %v, want two points", when, i, pts.Points)
			}
		}
	}
	check("split")

	for _, row := range d.listTracks(me) {
		if rec := d.do(me, "POST", "/v2/tracks/"+row.ID+"/route-edit", map[string]any{"edit": nil}); rec.Code != http.StatusAccepted {
			t.Fatalf("reset: %d %s", rec.Code, rec.Body.String())
		}
		d.runEditJob(me)
	}
	check("reset")
}

// A walk ending inside a Private location with a stray fix outside it as its last point, the
// fix deleted: a split among the points inside leaves the later part with no track. The server
// says so first (422), then splits when told to go ahead, the part kept with no geometry.
func TestSplitIntoPrivateLocation(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	ctx := context.Background()
	const gpx = `<?xml version="1.0"?>
<gpx><trk><trkseg>
<trkpt lat="50.0000" lon="10.0000"><time>2026-05-01T10:00:00Z</time></trkpt>
<trkpt lat="50.0010" lon="10.0000"><time>2026-05-01T10:01:00Z</time></trkpt>
<trkpt lat="50.0020" lon="10.0000"><time>2026-05-01T10:02:00Z</time></trkpt>
<trkpt lat="50.0040" lon="10.0000"><time>2026-05-01T10:03:00Z</time></trkpt>
<trkpt lat="50.0045" lon="10.0000"><time>2026-05-01T10:04:00Z</time></trkpt>
<trkpt lat="50.0050" lon="10.0000"><time>2026-05-01T10:05:00Z</time></trkpt>
<trkpt lat="50.0100" lon="10.0000"><time>2026-05-01T10:06:00Z</time></trkpt>
</trkseg></trk></gpx>`
	// Home: 100 m around 50.0045, covering 10:03–10:05 but not the stray fix at 10:06.
	if _, err := d.pool.Exec(ctx, `INSERT INTO privacy_zones (user_id, center, radius_m)
		VALUES ($1, ST_SetSRID(ST_MakePoint(10.0, 50.0045), 4326)::geography, 100)`, me.id); err != nil {
		t.Fatal(err)
	}
	if resp := d.uploadFile(me, "home.gpx", []byte(gpx)); resp.Status != "enqueued" {
		t.Fatalf("upload: %q", resp.Status)
	}
	res, err := ingest.Process(ctx, d.pool, d.srv.store, d.latestIngestJob(me))
	if err != nil || !res.Persisted {
		t.Fatalf("ingest: %+v, %v", res, err)
	}
	at := func(min int) int64 { return time.Date(2026, 5, 1, 10, min, 0, 0, time.UTC).UnixMilli() }
	path := "/v2/tracks/" + res.TrackID + "/route-edit"
	dropStray := map[string]any{"drop": []int64{at(6)}}

	rec := d.do(me, "POST", path, map[string]any{"edit": dropStray, "split_at": at(4)})
	var body map[string]string
	d.decode(rec, http.StatusUnprocessableEntity, &body)
	if body["error"] != splitHidesPartCode || body["message"] == "" {
		t.Fatalf("hidden part: %v, want %s with a message", body, splitHidesPartCode)
	}
	if list := d.listTracks(me); len(list) != 1 || list[0].Pending {
		t.Fatalf("the warning changed something: %+v", list)
	}

	d.decode(d.do(me, "POST", path, map[string]any{"edit": dropStray, "split_at": at(4), "allow_hidden": true}), http.StatusAccepted, nil)
	d.runEditJob(me)
	list := d.listTracks(me)
	if len(list) != 2 {
		t.Fatalf("after split: %d tracks", len(list))
	}
	later, earlier := list[0], list[1]
	if later.Pending || !sameBBox(later.BBox, circleBBox(10.0, 50.0045, 100)) || !later.Private || (later.DistanceMeters != nil && *later.DistanceMeters != 0) {
		t.Errorf("later part %+v, want kept with no track, listed under Home", later)
	}
	if earlier.Pending || earlier.BBox == nil || earlier.Private {
		t.Errorf("earlier part %+v, want its track up to the location's edge", earlier)
	}
}

// Checking a split reads the original, so splits count against the editor's hourly limit.
func TestSplitCountsAgainstTheEditorsLimit(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	d.srv.routePointsLimiter = newFixedWindowLimiter(1, time.Hour)
	if resp := d.uploadFile(me, "day.gpx", []byte(splitGPX)); resp.Status != "enqueued" {
		t.Fatalf("upload: %q", resp.Status)
	}
	res, err := ingest.Process(context.Background(), d.pool, d.srv.store, d.latestIngestJob(me))
	if err != nil || !res.Persisted {
		t.Fatalf("ingest: %+v, %v", res, err)
	}
	path := "/v2/tracks/" + res.TrackID + "/route-edit"
	at := time.Date(2026, 5, 1, 10, 3, 0, 0, time.UTC).UnixMilli()
	if rec := d.do(me, http.MethodPost, path, map[string]any{"split_at": at + 1}); rec.Code == http.StatusTooManyRequests {
		t.Fatalf("first split: 429, want it checked")
	}
	if rec := d.do(me, http.MethodPost, path, map[string]any{"split_at": at + 2}); rec.Code != http.StatusTooManyRequests {
		t.Fatalf("second split in the hour with a limit of one: %d, want 429", rec.Code)
	}
}
