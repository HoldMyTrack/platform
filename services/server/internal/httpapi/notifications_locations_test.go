package httpapi

// Covers docs/SPEC.md FR-9.7 for Private location changes (FR-7.1).

import (
	"context"
	"errors"
	"net/http"
	"testing"

	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
)

func TestDescribeLocationChange(t *testing.T) {
	titles := map[string]string{"a": "Ridge"}
	for _, c := range []struct {
		name, location string
		o              ingest.LocationOutcome
		text           string
		items          int
	}{
		{"named", "Home", ingest.LocationOutcome{Tracks: 143}, "Private location “Home”: 143 tracks checked", 0},
		{"unnamed, or gone since", "", ingest.LocationOutcome{Tracks: 1}, "Private location saved: 1 track checked", 0},
		{"deleted", "", ingest.LocationOutcome{Tracks: 2, Deleted: true}, "Private location deleted: 2 tracks checked", 0},
		{"some waiting", "Home", ingest.LocationOutcome{Tracks: 3, Waiting: 1}, "Private location “Home”: 2 tracks checked, 1 still processing", 0},
		{"some failed, one deleted since", "Home", ingest.LocationOutcome{Tracks: 3, Failed: []string{"a", "gone"}}, "Private location “Home”: 1 track checked, 2 failed", 1},
	} {
		n := notification{}
		describeLocationChange(i18n.Get("en"), &n, c.o, c.location, titles)
		if n.Text != c.text || len(n.Items) != c.items || n.Target == nil || n.Target.Kind != "private_locations" {
			t.Errorf("%s: %q, %d items, target %+v; want %q, %d", c.name, n.Text, len(n.Items), n.Target, c.text, c.items)
		}
	}
}

// One change is one notification however many tracks it reaches, made when they have been
// through it. Its name is the location's own, and goes with it.
func TestPrivateLocationChangeNotifies(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me, other := d.newAccount(false), d.newAccount(false)

	var far privateLocation
	d.decode(d.do(me, "POST", "/v2/private-locations", map[string]any{"name": "Far", "lon": 40.0, "lat": 10.0, "radius_m": 200}), http.StatusCreated, &far)
	d.ingestNorth(me, "a.gpx", 10.0)
	d.ingestNorth(me, "b.gpx", 10.001)
	d.exec(`DELETE FROM notifications WHERE user_id = $1 AND kind = 'import'`, me.id)

	body := map[string]any{"name": "Home", "lon": 10.0005, "lat": 50.0, "radius_m": 250}
	var home privateLocation
	d.decode(d.do(me, "POST", "/v2/private-locations", body), http.StatusCreated, &home)
	if got := d.notifications(me, ""); len(got.Notifications) != 0 {
		t.Fatalf("announced before the tracks went through, or for a change that reached none: %+v", got)
	}
	d.runReprivacyJob(me)
	got := d.notifications(me, "")
	if len(got.Notifications) != 1 || got.Unseen != 1 || got.UnreadFailure || got.Notifications[0].Text != "Private location “Home”: 2 tracks checked" {
		t.Fatalf("after the change: %+v", got)
	}

	// A rename reaches no track, and the notification follows it.
	body["name"] = "Cabin"
	d.decode(d.do(me, "PATCH", "/v2/private-locations/"+home.ID, body), http.StatusOK, nil)
	if got := d.notifications(me, ""); len(got.Notifications) != 1 || got.Notifications[0].Text != "Private location “Cabin”: 2 tracks checked" {
		t.Errorf("after a rename: %+v", got.Notifications)
	}

	if rec := d.do(me, "DELETE", "/v2/private-locations/"+home.ID, nil); rec.Code != http.StatusNoContent {
		t.Fatalf("delete: %d", rec.Code)
	}
	d.runReprivacyJob(me)
	got = d.notifications(me, "")
	if len(got.Notifications) != 2 || got.Notifications[0].Text != "Private location deleted: 2 tracks checked" ||
		got.Notifications[1].Text != "Private location saved: 2 tracks checked" {
		t.Errorf("after the delete: %+v", got.Notifications)
	}
	if got := d.notifications(other, ""); len(got.Notifications) != 0 {
		t.Errorf("another account sees %+v", got)
	}
}

// Tracks a run fails on are counted as still processing, and make the notification an unread
// failure only when no rerun is left.
func TestPrivateLocationTrackGivenUpOn(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	ctx := context.Background()
	me := d.newAccount(false)
	d.ingestNorth(me, "ok.gpx", 10.0)
	broken := d.ingestNorth(me, "broken.gpx", 10.001)
	d.exec(`DELETE FROM notifications WHERE user_id = $1`, me.id)
	d.exec(`UPDATE tracks SET name = 'Ridge' WHERE id = $1`, broken)
	d.decode(d.do(me, "POST", "/v2/private-locations", map[string]any{"name": "Home", "lon": 10.0005, "lat": 50.0, "radius_m": 250}), http.StatusCreated, nil)
	var rawKey string
	if err := d.pool.QueryRow(ctx, `SELECT raw_payload_key FROM tracks WHERE id = $1`, broken).Scan(&rawKey); err != nil {
		t.Fatal(err)
	}
	d.exec(`UPDATE tracks SET raw_payload_key = 'raw/missing.gpx' WHERE id = $1`, broken)

	for run := 0; ; run++ {
		jobs := d.reprivacyJobs(me)
		if len(jobs) == 0 {
			if run < 2 {
				t.Fatalf("%d runs, want reruns", run)
			}
			break
		}
		if err := ingest.ProcessReprivacy(ctx, d.pool, d.srv.store, 0, jobs[0]); err == nil {
			t.Fatal("a run over a missing original: want an error")
		}
		d.exec(`UPDATE jobs SET state = 'failed' WHERE user_id = $1 AND kind = 'reprivacy' AND (payload->>'retry' IS NULL AND $2 = 0 OR (payload->>'retry')::int = $2)`, me.id, run)
		if run == 0 {
			got := d.notifications(me, "")
			if len(got.Notifications) != 1 || got.UnreadFailure || got.Notifications[0].Text != "Private location “Home”: 1 track checked, 1 still processing" {
				t.Fatalf("after the first run: %+v", got)
			}
			d.do(me, http.MethodPost, "/v2/notifications/read", map[string]any{})
		}
	}
	got := d.notifications(me, "")
	if len(got.Notifications) != 1 || !got.UnreadFailure || got.Unseen != 1 {
		t.Fatalf("after the last run: %+v", got)
	}
	n := got.Notifications[0]
	if n.Text != "Private location “Home”: 1 track checked, 1 failed" || len(n.Items) != 1 || n.Items[0].Title != "Ridge" {
		t.Errorf("after the last run: %+v", n)
	}
	if !d.track(me, broken).Pending {
		t.Error("the track given up on is back on the map, unclipped")
	}

	// The same run told again, by a worker that took the job for dead, changes nothing.
	first := ingest.ReprivacyJob{UserID: me.id, TrackIDs: []string{broken}, NotificationID: n.ID}
	tx, err := d.pool.Begin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op once committed
	if err := ingest.FailReprivacy(ctx, tx, first, errors.New("boom")); err != nil {
		t.Fatal(err)
	}
	if err := tx.Commit(ctx); err != nil {
		t.Fatal(err)
	}
	if jobs := d.reprivacyJobs(me); len(jobs) != 0 {
		t.Errorf("a recorded run queued again: %+v", jobs)
	}

	// A later change brings the track back, so the older notification stops calling it failed.
	d.exec(`UPDATE tracks SET raw_payload_key = $2 WHERE id = $1`, broken, rawKey)
	d.decode(d.do(me, "POST", "/v2/private-locations", map[string]any{"name": "Yard", "lon": 10.0005, "lat": 50.0, "radius_m": 300}), http.StatusCreated, nil)
	d.runReprivacyJob(me)
	if d.track(me, broken).Pending {
		t.Fatal("the later change left the track Pending")
	}
	got = d.notifications(me, "")
	if len(got.Notifications) != 2 || got.UnreadFailure {
		t.Fatalf("after a later change: %+v", got)
	}
	if n := got.Notifications[1]; n.Failed || len(n.Items) != 0 || n.Text != "Private location “Home”: 2 tracks checked" {
		t.Errorf("the older notification: %+v", n)
	}

	// Nor does an older change's last rerun raise a failure for a track that is back.
	late := ingest.ReprivacyJob{UserID: me.id, TrackIDs: []string{broken}, NotificationID: got.Notifications[0].ID, Retry: 99}
	tx, err = d.pool.Begin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op once committed
	if err := ingest.FailReprivacy(ctx, tx, late, errors.New("boom")); err != nil {
		t.Fatal(err)
	}
	if err := tx.Commit(ctx); err != nil {
		t.Fatal(err)
	}
	if got := d.notifications(me, ""); got.UnreadFailure {
		t.Errorf("a failure for a track on the map: %+v", got)
	}
}
