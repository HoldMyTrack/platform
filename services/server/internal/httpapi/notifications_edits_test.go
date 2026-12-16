package httpapi

// Covers docs/SPEC.md FR-9.7 for route edits and splits (FR-5.7, FR-5.9).

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
)

func TestDescribeRouteEdit(t *testing.T) {
	named := ingest.EditOutcome{TrackID: "t1", Name: "Ridge", Type: "biking", Day: "2026-05-01"}
	with := func(e ingest.EditOutcome, change func(*ingest.EditOutcome)) ingest.EditOutcome {
		change(&e)
		return e
	}
	for _, c := range []struct {
		name         string
		e            ingest.EditOutcome
		exists       bool
		text, reason string
	}{
		{"saved", named, true, "Route edit saved: Ridge", ""},
		{"unnamed", with(named, func(e *ingest.EditOutcome) { e.Name = " " }), true, "Route edit saved: Biking, May 1, 2026", ""},
		{"split", with(named, func(e *ingest.EditOutcome) { e.Split = true }), true, "Track split: Ridge", ""},
		{"failed", with(named, func(e *ingest.EditOutcome) { e.Code, e.Kept = ingest.FailEditTooShort, true }), true,
			"Route edit couldn't be saved: Ridge", "The edit leaves no stretch of at least two points. The track keeps its previous route."},
		{"unfinished", with(named, func(e *ingest.EditOutcome) { e.Code = ingest.FailInternal }), true,
			"Route edit couldn't be finished: Ridge", "Something went wrong on our side while processing it."},
		{"split failed, deleted since", with(named, func(e *ingest.EditOutcome) { e.Split, e.Code = true, ingest.FailInternal }), false,
			"Split couldn't be finished: Ridge", "Something went wrong on our side while processing it."},
	} {
		n := notification{}
		describeRouteEdit(i18n.Get("en"), &n, c.e, "2026-05-02", c.exists)
		reason := ""
		if len(n.Items) > 0 {
			reason = n.Items[0].Text
		}
		if n.Text != c.text || reason != c.reason {
			t.Errorf("%s: %q, %q; want %q, %q", c.name, n.Text, reason, c.text, c.reason)
		}
		if (n.Target != nil) != c.exists || (c.exists && *n.Target != notificationTarget{Kind: "track", ID: "t1", Day: "2026-05-02"}) {
			t.Errorf("%s: target %+v", c.name, n.Target)
		}
	}
}

// failEdit settles a failed edit as the worker does.
func (d *dbTest) failEdit(id int64, job ingest.EditJob, cause error) {
	d.t.Helper()
	ctx := context.Background()
	tx, err := d.pool.Begin(ctx)
	if err != nil {
		d.t.Fatal(err)
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op once committed
	if err := ingest.FailRouteEdit(ctx, tx, id, job, cause); err != nil {
		d.t.Fatal(err)
	}
	if err := tx.Commit(ctx); err != nil {
		d.t.Fatal(err)
	}
}

// An applied edit only pops up; a failed one is listed, unread, until it is read.
func TestRouteEditNotifies(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	ctx := context.Background()
	me, other := d.newAccount(false), d.newAccount(false)
	d.uploadFile(me, "walk.gpx", []byte(splitGPX))
	res, err := ingest.Process(ctx, d.pool, d.srv.store, d.latestIngestJob(me))
	if err != nil {
		t.Fatal(err)
	}
	d.exec(`UPDATE tracks SET name = 'Ridge' WHERE id = $1`, res.TrackID)
	d.exec(`DELETE FROM notifications WHERE user_id = $1`, me.id)
	at := func(minute int) int64 { return time.Date(2026, 5, 1, 10, minute, 0, 0, time.UTC).UnixMilli() }
	save := func(body map[string]any) {
		t.Helper()
		d.decode(d.do(me, http.MethodPost, "/v2/tracks/"+res.TrackID+"/route-edit", body), http.StatusAccepted, nil)
	}

	save(map[string]any{"edit": map[string]any{"drop": []int64{at(1)}}})
	if got := d.notifications(me, ""); len(got.Passing) != 0 {
		t.Fatalf("announced before the job ran: %+v", got)
	}
	d.runEditJob(me)
	d.runEditJob(me) // a job run again, as after a shutdown, says it once
	got := d.notifications(me, "")
	if len(got.Notifications) != 0 || got.Unseen != 0 || got.Unread != 0 || len(got.Passing) != 1 {
		t.Fatalf("after an edit: %+v", got)
	}
	if n := got.Passing[0]; n.Kind != "route_edit" || n.Text != "Route edit saved: Ridge" || n.Failed || n.Target == nil || n.Target.ID != res.TrackID {
		t.Errorf("passing %+v", n)
	}
	d.exec(`UPDATE notifications SET announced_at = NOW() - interval '11 minutes' WHERE user_id = $1`, me.id)
	if got := d.notifications(me, ""); len(got.Passing) != 0 {
		t.Errorf("an old one still passing: %+v", got.Passing)
	}

	// One that dies with its worker: the track is given back, in Fog again, and the bell says so.
	save(map[string]any{"edit": nil})
	d.exec(`UPDATE fog_tiles SET dirty = false WHERE user_id = $1`, me.id)
	var id int64
	var payload []byte
	if err := d.pool.QueryRow(ctx, `SELECT id, payload FROM jobs WHERE user_id = $1 AND kind = 'edit_route' ORDER BY id DESC LIMIT 1`, me.id).Scan(&id, &payload); err != nil {
		t.Fatal(err)
	}
	var job ingest.EditJob
	if err := json.Unmarshal(payload, &job); err != nil {
		t.Fatal(err)
	}
	var before, after int64
	gen := `SELECT sum(dirty_gen)::bigint FROM fog_tiles WHERE user_id = $1 AND zoom = 14`
	if err := d.pool.QueryRow(ctx, gen, me.id).Scan(&before); err != nil {
		t.Fatal(err)
	}
	d.failEdit(id, job, errors.New("boom"))
	if err := d.pool.QueryRow(ctx, gen, me.id).Scan(&after); err != nil || after <= before {
		t.Errorf("its tiles weren't drawn again: %d, was %d (%v)", after, before, err)
	}
	var renders int
	if err := d.pool.QueryRow(ctx, `SELECT count(*) FROM jobs WHERE user_id = $1 AND kind = 'render_fog' AND state = 'pending'`, me.id).Scan(&renders); err != nil || renders == 0 {
		t.Errorf("no render queued, so the coverage status says nothing is coming (%v)", err)
	}
	pending := func() (p bool) {
		if err := d.pool.QueryRow(ctx, `SELECT edit_pending FROM tracks WHERE id = $1`, res.TrackID).Scan(&p); err != nil {
			t.Fatal(err)
		}
		return p
	}
	if pending() {
		t.Error("still Pending after the failure")
	}
	got = d.notifications(me, "")
	if len(got.Notifications) != 1 || got.Unseen != 1 || !got.UnreadFailure || len(got.Notifications[0].Items) != 1 {
		t.Fatalf("after a failure: %+v", got)
	}

	// The same failure told again leaves a newer edit Pending.
	save(map[string]any{"edit": nil})
	d.failEdit(id, job, nil)
	if !pending() {
		t.Error("an old failure cleared a newer edit's Pending")
	}
	// Nor does a recorded job run again, handed back by a shutdown.
	if err := ingest.ProcessRouteEdit(ctx, d.pool, d.srv.store, id, job); err != nil || !pending() {
		t.Errorf("a recorded edit ran again (%v)", err)
	}

	d.do(me, http.MethodPost, "/v2/notifications/read", map[string]any{"id": got.Notifications[0].ID})
	if got := d.notifications(me, ""); got.UnreadFailure || !got.Notifications[0].Read {
		t.Errorf("after reading: %+v", got)
	}
	if got := d.notifications(other, ""); len(got.Notifications)+len(got.Passing) != 0 {
		t.Errorf("another account sees %+v", got)
	}
}

// A failed edit leaves its track Pending while a Private location change is queued for it: its
// route isn't clipped for that location yet.
func TestFailedEditWaitsForAPrivateLocation(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	ctx := context.Background()
	me := d.newAccount(false)
	d.uploadFile(me, "walk.gpx", []byte(splitGPX))
	res, err := ingest.Process(ctx, d.pool, d.srv.store, d.latestIngestJob(me))
	if err != nil {
		t.Fatal(err)
	}
	d.decode(d.do(me, http.MethodPost, "/v2/tracks/"+res.TrackID+"/route-edit", map[string]any{"edit": nil}), http.StatusAccepted, nil)
	tx, err := d.pool.Begin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op once committed
	if err := ingest.EnqueueReprivacy(ctx, tx, ingest.ReprivacyJob{UserID: me.id, TrackIDs: []string{res.TrackID}}); err != nil {
		t.Fatal(err)
	}
	if err := tx.Commit(ctx); err != nil {
		t.Fatal(err)
	}
	d.failEdit(1, ingest.EditJob{UserID: me.id, TrackID: res.TrackID}, errors.New("boom"))
	var pending bool
	if err := d.pool.QueryRow(ctx, `SELECT edit_pending FROM tracks WHERE id = $1`, res.TrackID).Scan(&pending); err != nil || !pending {
		t.Errorf("the unclipped route is back on the map (%v)", err)
	}
	if got := d.notifications(me, ""); !got.UnreadFailure {
		t.Error("the failure isn't in the bell")
	}
}
