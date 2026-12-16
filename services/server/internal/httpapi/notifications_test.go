package httpapi

// Covers docs/SPEC.md FR-9.7 (the bell's list, counter and read state).

import (
	"bytes"
	"context"
	"fmt"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
)

func TestParsePick(t *testing.T) {
	for _, c := range []struct {
		batch, remaining string
		want             pick
		ok               bool
	}{
		{"", "", pick{}, true},
		{"a1-B_2", "", pick{batch: "a1-B_2"}, true},
		{"a", "19", pick{batch: "a", remaining: 19}, true},
		{"a b", "0", pick{}, false},
		{"a", "-1", pick{}, false},
		{"a", "101", pick{}, false},
		{"a", "x", pick{}, false},
		{"", "2", pick{}, false}, // a count of nothing
	} {
		got, ok := parsePick(c.batch, c.remaining)
		if ok != c.ok || (ok && got != c.want) {
			t.Errorf("parsePick(%q, %q) = %+v, %v; want %+v, %v", c.batch, c.remaining, got, ok, c.want, c.ok)
		}
	}
}

func TestParseCursor(t *testing.T) {
	for _, bad := range []string{"x", "1", "1-x", "-1-2", "99999999999999999999-1"} {
		if _, _, ok := parseCursor(bad); ok {
			t.Errorf("parseCursor(%q) accepted", bad)
		}
	}
	if at, id, ok := parseCursor("1700000000123456-42"); !ok || id != 42 || at.UnixMicro() != 1700000000123456 {
		t.Errorf("parseCursor: %v %d %v", at, id, ok)
	}
}

func TestDescribeImport(t *testing.T) {
	added := importFile{Source: "upload", Title: "a.gpx", State: "added", Track: "t1", Day: "2026-05-01"}
	dup := importFile{Source: "upload", Title: "b.gpx", State: "duplicate", Track: "t2"}
	failed := importFile{Source: "upload", Title: "c.gpx", State: "failed", Code: "no_timestamps"}
	synced := importFile{Source: "healthconnect", Title: "x.json", State: "added", Track: "t3"}
	gone := importFile{Source: "upload", Title: "d.gpx", State: "added"}
	for _, c := range []struct {
		name   string
		files  []importFile
		text   string
		target string
		items  int
	}{
		{"one file", []importFile{added}, "a.gpx added", "track", 0},
		{"one duplicate", []importFile{dup}, "b.gpx was already uploaded", "track", 0},
		{"one failure", []importFile{failed}, "c.gpx couldn't be added", "", 1},
		{"one, deleted since", []importFile{gone}, "d.gpx added", "", 0},
		{"a mixed pick", []importFile{added, added, dup, failed}, "2 tracks added, 1 already uploaded, 1 failed", "library", 2},
		{"none added", []importFile{dup, failed}, "1 already uploaded, 1 failed", "", 2},
		{"still running", []importFile{added, {Source: "upload", State: "pending"}}, "1 track added, 1 still processing", "library", 0},
		{"one synced track", []importFile{synced}, "Health Connect: 1 track added", "track", 0},
		{"a sync of two sources", []importFile{synced, {Source: "recorded", State: "added"}}, "2 tracks added", "library", 0},
	} {
		n := notification{}
		describeImport(i18n.Get("en"), &n, c.files)
		target := ""
		if n.Target != nil {
			target = n.Target.Kind
		}
		if n.Text != c.text || target != c.target || len(n.Items) != c.items {
			t.Errorf("%s: %q, target %q, %d items; want %q, %q, %d", c.name, n.Text, target, len(n.Items), c.text, c.target, c.items)
		}
		for _, item := range n.Items {
			if (item.Title == "") != (len(c.files) == 1) {
				t.Errorf("%s: an item titled %q", c.name, item.Title)
			}
		}
	}
}

// uploadPicked uploads one file of a pick, with remaining files still to come.
func (d *dbTest) uploadPicked(as account, name, data, batch string, remaining int) *httptest.ResponseRecorder {
	d.t.Helper()
	var body bytes.Buffer
	mw := multipart.NewWriter(&body)
	mw.WriteField("batch", batch)
	mw.WriteField("remaining", fmt.Sprint(remaining))
	part, _ := mw.CreateFormFile("file", name)
	part.Write([]byte(data))
	mw.Close()
	return d.send(as, http.MethodPost, "/v2/tracks/upload", mw.FormDataContentType(), body.Bytes())
}

func (d *dbTest) notifications(as account, query string) notificationsResponse {
	d.t.Helper()
	var resp notificationsResponse
	d.decode(d.do(as, "GET", "/v2/notifications"+query, nil), http.StatusOK, &resp)
	return resp
}

func (d *dbTest) exec(sql string, args ...any) {
	d.t.Helper()
	if _, err := d.pool.Exec(context.Background(), sql, args...); err != nil {
		d.t.Fatal(err)
	}
}

// endJobs ends the account's pending jobs as the worker would.
func (d *dbTest) endJobs(as account, state string) {
	d.t.Helper()
	d.exec(`UPDATE jobs SET state = $2::text, finished_at = NOW(), error_code = CASE WHEN $2::text = 'failed' THEN 'internal' END
		WHERE user_id = $1 AND state = 'pending'`, as.id, state)
}

// A pick of three, a track, a refused file and a duplicate, is one notification, made once its
// last file has come and its job has ended; opening the list clears the counter and reading it
// clears the rest.
func TestPickIsOneNotification(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	other := d.newAccount(false)

	if rec := d.uploadPicked(me, "ride.gpx", resumeGPX, "p1", 2); rec.Code != http.StatusAccepted {
		t.Fatalf("upload: %d %s", rec.Code, rec.Body)
	}
	res, err := ingest.Process(context.Background(), d.pool, d.srv.store, d.latestIngestJob(me))
	if err != nil {
		t.Fatal(err)
	}
	d.endJobs(me, "done")
	if got := d.notifications(me, ""); len(got.Notifications) != 0 {
		t.Fatalf("announced with two files to come: %+v", got)
	}
	if rec := d.uploadPicked(me, "broken.gpx", "<gpx", "p1", 1); rec.Code != http.StatusUnprocessableEntity {
		t.Fatalf("broken file: %d", rec.Code)
	}
	if rec := d.uploadPicked(me, "again.gpx", resumeGPX, "p1", 0); rec.Code != http.StatusOK {
		t.Fatalf("duplicate: %d", rec.Code)
	}

	got := d.notifications(me, "")
	if len(got.Notifications) != 1 || got.Unseen != 1 || !got.UnreadFailure {
		t.Fatalf("after the pick: %+v", got)
	}
	n := got.Notifications[0]
	if n.Text != "1 track added, 1 already uploaded, 1 failed" || !n.Failed || n.Read || !n.New || len(n.Items) != 2 {
		t.Errorf("notification %+v", n)
	}
	for _, item := range n.Items {
		if item.Status == "duplicate" && (item.Target == nil || item.Target.ID != res.TrackID || item.Target.Day != "2026-05-01") {
			t.Errorf("duplicate's track: %+v, want %s", item.Target, res.TrackID)
		}
	}
	if got := d.notifications(other, ""); len(got.Notifications) != 0 || got.Unseen != 0 {
		t.Errorf("another account sees %+v", got)
	}

	if rec := d.do(me, "POST", "/v2/notifications/seen", nil); rec.Code != http.StatusNoContent {
		t.Fatalf("seen: %d", rec.Code)
	}
	if got := d.notifications(me, ""); got.Unseen != 0 || !got.UnreadFailure || got.Notifications[0].Read {
		t.Errorf("after opening the list: %+v", got)
	}
	d.do(other, "POST", "/v2/notifications/read", map[string]any{"id": n.ID})
	if got := d.notifications(me, ""); got.Notifications[0].Read {
		t.Error("another account marked it read")
	}
	if rec := d.do(me, "POST", "/v2/notifications/read", map[string]any{"id": n.ID}); rec.Code != http.StatusNoContent {
		t.Fatalf("read: %d", rec.Code)
	}
	if got := d.notifications(me, ""); got.UnreadFailure || !got.Notifications[0].Read {
		t.Errorf("after reading: %+v", got)
	}
}

// An import that can't be seen to end is announced once it has been quiet for importQuiet, if
// anything in it has ended. One that fails later is unread again; one that lands isn't.
func TestQuietImportIsAnnounced(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	ctx := context.Background()
	id, err := touchImport(ctx, d.pool, me.id, pick{batch: "q"})
	if err != nil {
		t.Fatal(err)
	}
	for _, f := range []string{"a.gpx", "b.gpx", "c.gpx"} {
		d.insertImportJob(me, "pending", "upload", f, "")
	}
	d.exec(`UPDATE jobs SET notification_id = $2 WHERE user_id = $1`, me.id, id)
	d.exec(`UPDATE notifications SET touched_at = NOW() - interval '10 minutes' WHERE id = $1`, id)
	if got := d.notifications(me, ""); len(got.Notifications) != 0 {
		t.Fatalf("announced with nothing to say: %+v", got)
	}
	end := func(file, state string) {
		d.exec(`UPDATE jobs SET state = $3, finished_at = NOW() WHERE user_id = $1 AND payload->>'source_detail' = $2`, me.id, file, state)
	}
	end("a.gpx", "done")
	if got := d.notifications(me, ""); len(got.Notifications) != 0 {
		t.Fatalf("announced while its files are landing: %+v", got)
	}
	d.exec(`UPDATE jobs SET finished_at = NOW() - interval '5 minutes' WHERE user_id = $1 AND state = 'done'`, me.id)
	if got := d.notifications(me, ""); len(got.Notifications) != 1 || got.Notifications[0].Text != "1 track added, 2 still processing" {
		t.Fatalf("after going quiet: %+v", got)
	}
	d.do(me, "POST", "/v2/notifications/read", map[string]any{})
	end("b.gpx", "done")
	if got := d.notifications(me, ""); !got.Notifications[0].Read || got.Notifications[0].Text != "2 tracks added, 1 still processing" {
		t.Errorf("after a late success: %+v", got)
	}
	end("c.gpx", "failed")
	if got := d.notifications(me, ""); got.Notifications[0].Read || got.Unseen != 1 || !got.UnreadFailure {
		t.Errorf("after a late failure: %+v", got)
	}
}

// Reading a notification dismisses its failures for the apps, and dismissing the last of its
// failures there reads it.
func TestNotificationAndAppAlertAgree(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	for _, batch := range []string{"one", "two"} {
		id, err := touchImport(context.Background(), d.pool, me.id, pick{batch: batch})
		if err != nil {
			t.Fatal(err)
		}
		d.insertImportJob(me, "failed", "upload", batch+".gpx", "")
		d.insertImportJob(me, "failed", "upload", batch+"-b.gpx", "")
		d.exec(`UPDATE jobs SET notification_id = $2 WHERE user_id = $1 AND notification_id IS NULL`, me.id, id)
		d.notifications(me, "") // announced one after the other
	}
	newest := d.notifications(me, "").Notifications[0]
	d.do(me, "POST", "/v2/notifications/read", map[string]any{"id": newest.ID})
	var active activeImportsResponse
	d.decode(d.do(me, "GET", "/v2/uploads/active", nil), http.StatusOK, &active)
	if active.UnseenFailures != 2 {
		t.Fatalf("the apps still list %+v, want the other's two", active.Failures)
	}
	for i, f := range active.Failures {
		d.do(me, "POST", "/v2/uploads/seen", map[string]any{"id": f.ID})
		if got := d.notifications(me, ""); got.UnreadFailure != (i == 0) {
			t.Errorf("after dismissing %d of 2: unread failure %v", i+1, got.UnreadFailure)
		}
	}
}

func TestNotificationPages(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	for i := range notificationPage + 3 {
		d.exec(`INSERT INTO notifications (user_id, kind, outcomes, ended_at, announced_at, settled_at)
			VALUES ($1, 'import', '[{"title":"x.gpx","external_id":"x"}]', NOW() - make_interval(mins => $2 / 2), NOW(), NOW())`, me.id, i)
	}
	d.exec(`INSERT INTO notifications (user_id, kind, created_at, ended_at, announced_at, settled_at) VALUES ($1, 'import', NOW() - interval '31 days', NOW(), NOW(), NOW())`, me.id)
	page := d.notifications(me, "")
	rest := d.notifications(me, "?before="+page.Next)
	seen := map[int64]bool{}
	for _, n := range append(page.Notifications, rest.Notifications...) {
		seen[n.ID] = true
	}
	if len(page.Notifications) != notificationPage || len(rest.Notifications) != 3 || rest.Next != "" || len(seen) != notificationPage+3 {
		t.Errorf("pages of %d and %d, next %q, %d distinct", len(page.Notifications), len(rest.Notifications), rest.Next, len(seen))
	}
	if rec := d.do(me, "GET", "/v2/notifications?before=x", nil); rec.Code != http.StatusBadRequest {
		t.Errorf("bad cursor: %d", rec.Code)
	}
}

// A sync is one notification named after its source, and a sync of nothing new makes none.
func TestSyncNotification(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	body := map[string]any{"source": "healthconnect", "tracks": []any{map[string]any{
		"external_id": "hc-1", "track_type": "walking", "points": []any{
			map[string]any{"lat": 50.0, "lon": 10.0, "time": "2026-05-01T10:00:00Z"},
			map[string]any{"lat": 50.001, "lon": 10.001, "time": "2026-05-01T10:01:00Z"},
		},
	}}}
	sync := func() {
		if rec := d.do(me, "POST", "/v2/sync/tracks", body); rec.Code != http.StatusOK {
			t.Fatalf("sync: %d %s", rec.Code, rec.Body)
		}
	}
	sync()
	if _, err := ingest.Process(context.Background(), d.pool, d.srv.store, d.latestIngestJob(me)); err != nil {
		t.Fatal(err)
	}
	d.endJobs(me, "done")
	sync()
	got := d.notifications(me, "")
	if len(got.Notifications) != 1 || got.Notifications[0].Text != "Health Connect: 1 track added" || got.Notifications[0].Target == nil {
		t.Errorf("notifications %+v", got)
	}
}

// A sync sent in several requests under one batch is one notification, announced once the last has
// come, also when that one adds nothing: its track is here already, or rejected.
func TestSyncInSeveralRequests(t *testing.T) {
	for _, last := range []string{"new", "known", "rejected"} {
		t.Run(last, func(t *testing.T) {
			d := newDBTestWithS3(t, newMemS3())
			me := d.newAccount(false)
			add := func(id string, remaining int) {
				t.Helper()
				d.syncTrack(me, id, "s1", remaining)
				if _, err := ingest.Process(context.Background(), d.pool, d.srv.store, d.latestIngestJob(me)); err != nil {
					t.Fatal(err)
				}
				d.endJobs(me, "done")
			}
			add("r1", 2)
			add("r2", 1)
			if got := d.notifications(me, ""); len(got.Notifications) != 0 {
				t.Fatalf("announced with a track to come: %+v", got)
			}
			want := "2 tracks added"
			switch last {
			case "new":
				add("r3", 0)
				want = "3 tracks added"
			case "known":
				d.syncTrack(me, "r1", "s1", 0)
			case "rejected":
				d.syncTrack(me, "no spaces", "s1", 0)
			}
			got := d.notifications(me, "")
			if len(got.Notifications) != 1 || !strings.HasSuffix(got.Notifications[0].Text, ": "+want) {
				t.Errorf("notifications %+v, want one of %q", got, want)
			}
		})
	}
}

// syncTrack sends one recording under batch.
func (d *dbTest) syncTrack(as account, id, batch string, remaining int) syncTracksResponse {
	d.t.Helper()
	var resp syncTracksResponse
	d.decode(d.do(as, "POST", "/v2/sync/tracks", map[string]any{
		"source": "recorded", "batch": batch, "remaining": remaining,
		"tracks": []any{map[string]any{"external_id": id, "track_type": "walking", "points": []any{
			map[string]any{"lat": 50.0, "lon": 10.0, "time": "2026-05-01T10:00:00Z"},
			map[string]any{"lat": 50.001, "lon": 10.001, "time": "2026-05-01T10:01:00Z"},
		}}},
	}), http.StatusOK, &resp)
	return resp
}

// A request sent again because its answer was lost is answered as the first was, and its track
// counts once. One that failed is taken again.
func TestSyncRequestSentAgain(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	for range 2 {
		if got := d.syncTrack(me, "r1", "s1", 0).Results; len(got) != 1 || got[0].Status != "enqueued" || got[0].ExternalID != "r1" {
			t.Fatalf("results %+v", got)
		}
	}
	d.endJobs(me, "failed")
	if got := d.notifications(me, ""); len(got.Notifications) != 1 || len(got.Notifications[0].Items) != 1 {
		t.Fatalf("sent twice: %+v", got)
	}
	d.syncTrack(me, "r1", "s1", 0)
	d.endJobs(me, "done")
	if got := d.notifications(me, ""); !strings.HasSuffix(got.Notifications[0].Text, ": 1 track added, 1 failed") {
		t.Errorf("after the failure was sent again: %+v", got)
	}
}

// Tracks that come after their sync was announced announce it again, unread, once they have ended,
// also when its failures were dismissed before.
func TestLateTracksAreUnreadAgain(t *testing.T) {
	for _, first := range []string{"done", "failed"} {
		t.Run(first, func(t *testing.T) {
			d := newDBTest(t)
			me := d.newAccount(false)
			d.syncTrack(me, "r1", "s1", 1)
			d.endJobs(me, first)
			d.exec(`UPDATE notifications SET touched_at = NOW() - interval '5 minutes' WHERE user_id = $1`, me.id)
			d.exec(`UPDATE jobs SET finished_at = NOW() - interval '5 minutes' WHERE user_id = $1`, me.id)
			was := d.notifications(me, "")
			if len(was.Notifications) != 1 {
				t.Fatalf("not announced once quiet: %+v", was)
			}
			d.do(me, "POST", "/v2/notifications/seen", nil)
			d.do(me, "POST", "/v2/notifications/read", map[string]any{})

			d.syncTrack(me, "r2", "s1", 0)
			if got := d.notifications(me, ""); !got.Notifications[0].Read {
				t.Errorf("unread before the late track ended: %+v", got)
			}
			d.endJobs(me, "done")
			got := d.notifications(me, "")
			if n := got.Notifications[0]; n.Read || !n.New || got.Unseen != 1 || !n.AnnouncedAt.After(was.Notifications[0].AnnouncedAt) {
				t.Errorf("after the late track: %+v", got)
			}
			d.do(me, "POST", "/v2/notifications/read", map[string]any{})
			if got := d.notifications(me, ""); !got.Notifications[0].Read {
				t.Errorf("announced a third time: %+v", got)
			}
		})
	}
}

// A late track is announced when it has ended, whatever was announced while it was pending: a failure
// beside it is at once, and a long wait in the queue isn't.
func TestLateTrackPendingIsNotAnnounced(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	old := func() {
		d.exec(`UPDATE notifications SET touched_at = NOW() - interval '5 minutes' WHERE user_id = $1`, me.id)
		d.exec(`UPDATE jobs SET finished_at = NOW() - interval '5 minutes' WHERE user_id = $1 AND state <> 'pending'`, me.id)
	}
	unread := func(when string, want bool) {
		t.Helper()
		got := d.notifications(me, "")
		if len(got.Notifications) != 1 || got.Notifications[0].Read == want {
			t.Fatalf("%s: %+v, want unread %v", when, got, want)
		}
		d.do(me, "POST", "/v2/notifications/read", map[string]any{})
	}
	d.syncTrack(me, "r1", "s1", 2)
	d.endJobs(me, "done")
	old()
	unread("announced once quiet", true)

	d.syncTrack(me, "r2", "s1", 1)
	d.syncTrack(me, "r3", "s1", 0)
	old()
	unread("both waiting in the queue", false)
	d.exec(`UPDATE jobs SET state = 'failed', finished_at = NOW() WHERE user_id = $1 AND payload->>'external_id' = 'r2'`, me.id)
	unread("one failed", true)
	old()
	unread("the other still waiting", false)
	d.endJobs(me, "done")
	unread("the other added", true)
	unread("read since", false)
}

// A request committed after the ones sent since doesn't make the sync wait for them again.
func TestRemainingOnlyGoesDown(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	d.syncTrack(me, "r1", "s1", 2)
	d.syncTrack(me, "r3", "s1", 0)
	d.syncTrack(me, "r2", "s1", 1)
	d.endJobs(me, "done")
	if got := d.notifications(me, ""); len(got.Notifications) != 1 || !strings.HasSuffix(got.Notifications[0].Text, ": 3 tracks added") {
		t.Errorf("notifications %+v", got)
	}
}

func TestSyncPick(t *testing.T) {
	for _, c := range []struct {
		batch     string
		remaining int
		ok        bool
	}{
		{"", 0, true},
		{"a1-B_2", 0, true},
		{"a", maxSyncRemaining, true},
		{"a", maxSyncRemaining + 1, false},
		{"a", -1, false},
		{"a b", 0, false},
		{"", 2, false}, // a count of nothing
	} {
		p, ok := syncTracksRequest{Batch: c.batch, Remaining: c.remaining}.pick()
		if ok != c.ok {
			t.Errorf("pick of %q, %d: ok %v", c.batch, c.remaining, ok)
		}
		if ok && (p.batch == "" || c.batch != "" && p != pick{batch: c.batch, remaining: c.remaining}) {
			t.Errorf("pick of %q, %d: %+v", c.batch, c.remaining, p)
		}
	}
}

func TestNotificationRequestsRefused(t *testing.T) {
	d := newDBTest(t)
	me, demo := d.newAccount(false), d.newAccount(true)
	if rec := d.do(me, "POST", "/v2/notifications/read", map[string]any{"id": "x"}); rec.Code != http.StatusBadRequest {
		t.Errorf("read with a string id: %d", rec.Code)
	}
	if rec := d.uploadPicked(me, "a.gpx", resumeGPX, "no spaces", 0); rec.Code != http.StatusBadRequest {
		t.Errorf("bad batch: %d", rec.Code)
	}
	for _, c := range [][2]string{{"GET", "/v2/notifications"}, {"POST", "/v2/notifications/seen"}, {"POST", "/v2/notifications/read"}, {"POST", "/v2/uploads/batch"}} {
		var body any
		if c[1] == "/v2/notifications/read" {
			body = map[string]any{}
		}
		if c[1] == "/v2/uploads/batch" {
			body = map[string]any{"batch": "b"}
		}
		if rec := d.do(demo, c[0], c[1], body); rec.Code != http.StatusForbidden {
			t.Errorf("demo %s %s: %d, want 403", c[0], c[1], rec.Code)
		}
		if rec := d.do(account{}, c[0], c[1], body); rec.Code != http.StatusUnauthorized {
			t.Errorf("signed out %s %s: %d, want 401", c[0], c[1], rec.Code)
		}
	}
}

// importOf makes a notification with a pending job per file.
func (d *dbTest) importOf(as account, batch string, files ...string) int64 {
	d.t.Helper()
	id, err := touchImport(context.Background(), d.pool, as.id, pick{batch: batch})
	if err != nil {
		d.t.Fatal(err)
	}
	for _, f := range files {
		d.insertImportJob(as, "pending", "upload", f, "")
	}
	d.exec(`UPDATE jobs SET notification_id = $2 WHERE user_id = $1 AND notification_id IS NULL`, as.id, id)
	return id
}

func (d *dbTest) endFile(as account, file, state string) {
	d.t.Helper()
	d.exec(`UPDATE jobs SET state = $3, finished_at = NOW() WHERE user_id = $1 AND payload->>'source_detail' = $2`, as.id, file, state)
}

// A failure dismissed in an app before the notification is announced doesn't hide a later one;
// when all were dismissed, the notification comes read.
func TestDismissedBeforeAnnounced(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	dismiss := func(file string) {
		var id int64
		if err := d.pool.QueryRow(context.Background(), `SELECT id FROM jobs WHERE user_id = $1 AND payload->>'source_detail' = $2`, me.id, file).Scan(&id); err != nil {
			t.Fatal(err)
		}
		d.do(me, "POST", "/v2/uploads/seen", map[string]any{"id": id})
	}
	d.importOf(me, "p", "a.gpx", "b.gpx")
	d.endFile(me, "a.gpx", "failed")
	dismiss("a.gpx")
	d.endFile(me, "b.gpx", "failed")
	if got := d.notifications(me, ""); got.Unseen != 1 || !got.UnreadFailure {
		t.Errorf("with one failure not dismissed: %+v", got)
	}
	d.importOf(me, "q", "c.gpx")
	d.endFile(me, "c.gpx", "failed")
	dismiss("c.gpx")
	if got := d.notifications(me, ""); len(got.Notifications) != 2 || got.Unseen != 1 {
		t.Errorf("with every failure dismissed: %+v", got)
	}
}

// A file refused, or a failure whose finished_at is older than the announcement, makes an
// announced notification unread again.
func TestLateFailuresAreUnreadAgain(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	id := d.importOf(me, "p", "a.gpx", "b.gpx")
	d.endFile(me, "a.gpx", "done")
	d.exec(`UPDATE notifications SET remaining = 1, touched_at = NOW() - interval '5 minutes' WHERE id = $1`, id)
	d.exec(`UPDATE jobs SET finished_at = NOW() - interval '5 minutes' WHERE user_id = $1 AND state = 'done'`, me.id)
	readAll := func(want string) {
		t.Helper()
		got := d.notifications(me, "")
		if len(got.Notifications) != 1 || got.Unseen != 1 || got.Notifications[0].Text != want {
			t.Fatalf("got %+v, want %q unread", got, want)
		}
		d.do(me, "POST", "/v2/notifications/read", map[string]any{})
	}
	readAll("1 track added, 1 still processing")
	if rec := d.uploadPicked(me, "broken.gpx", "<gpx", "p", 0); rec.Code != http.StatusUnprocessableEntity {
		t.Fatalf("broken file: %d", rec.Code)
	}
	readAll("1 track added, 1 failed, 1 still processing")
	d.exec(`UPDATE jobs SET state = 'failed', finished_at = NOW() - interval '1 minute' WHERE user_id = $1 AND state = 'pending'`, me.id)
	readAll("1 track added, 2 failed")
}

// A page that says it is still sending keeps its pick from being announced, and one that says it
// is done gets it announced at once. Another account's word changes nothing.
func TestUploadBatch(t *testing.T) {
	d := newDBTest(t)
	me, other := d.newAccount(false), d.newAccount(false)
	id := d.importOf(me, "p", "a.gpx")
	d.endFile(me, "a.gpx", "done")
	d.exec(`UPDATE notifications SET remaining = 3, touched_at = NOW() - interval '5 minutes' WHERE id = $1`, id)
	d.exec(`UPDATE jobs SET finished_at = NOW() - interval '5 minutes' WHERE user_id = $1`, me.id)
	tell := func(as account, body map[string]any) int {
		return d.do(as, "POST", "/v2/uploads/batch", body).Code
	}
	if code := tell(me, map[string]any{"batch": "p"}); code != http.StatusNoContent {
		t.Fatalf("still sending: %d", code)
	}
	tell(other, map[string]any{"batch": "p", "done": true})
	if got := d.notifications(me, ""); len(got.Notifications) != 0 {
		t.Fatalf("announced while sending: %+v", got)
	}
	tell(me, map[string]any{"batch": "p", "done": true})
	if got := d.notifications(me, ""); len(got.Notifications) != 1 {
		t.Errorf("not announced once done: %+v", got)
	}
	if code := tell(me, map[string]any{"batch": "no spaces"}); code != http.StatusBadRequest {
		t.Errorf("bad batch: %d", code)
	}
}

// The same file twice in one pick, both taken before the first was ingested, is one track.
func TestSameFileTwiceInAPick(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	d.importOf(me, "p", "ride.gpx", "ride.gpx") // insertImportJob's external id is the file name
	d.endJobs(me, "done")
	if got := d.notifications(me, ""); len(got.Notifications) != 1 || got.Notifications[0].Text != "1 track added, 1 already uploaded" {
		t.Errorf("notifications %+v", got)
	}
}

// Read days later, a notification still says when its import ended.
func TestNotificationTimeIsTheImports(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	id := d.importOf(me, "p", "a.gpx")
	d.endJobs(me, "done")
	d.exec(`UPDATE notifications SET touched_at = NOW() - interval '3 days' WHERE id = $1`, id)
	d.exec(`UPDATE jobs SET finished_at = NOW() - interval '2 days' WHERE user_id = $1`, me.id)
	n := d.notifications(me, "").Notifications[0]
	if ago := time.Since(n.At); ago < 47*time.Hour || ago > 49*time.Hour || time.Since(n.AnnouncedAt) > time.Hour {
		t.Errorf("at %v, announced %v; want two days ago and now", n.At, n.AnnouncedAt)
	}
}

// Reads at once announce once: none of them moves announced_at again.
func TestReadsAtOnceAnnounceOnce(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	d.importOf(me, "p", "a.gpx")
	d.endJobs(me, "done")
	var wg sync.WaitGroup
	times := make([]time.Time, 8)
	for i := range times {
		wg.Add(1)
		go func() {
			defer wg.Done()
			resp, err := d.srv.listNotifications(context.Background(), i18n.Get("en"), me.id, nil, 0)
			if err == nil && len(resp.Notifications) == 1 {
				times[i] = resp.Notifications[0].AnnouncedAt
			}
		}()
	}
	wg.Wait()
	for _, at := range times {
		if at.IsZero() || !at.Equal(times[0]) {
			t.Fatalf("announced at %v", times)
		}
	}
}

// Imports the previous release took have no notification: those running or failed undismissed get
// one each, once.
func TestAdoptImports(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	d.insertImportJob(me, "failed", "upload", "failed.gpx", "")
	d.insertImportJob(me, "pending", "upload", "running.gpx", "")
	d.insertImportJob(me, "done", "upload", "done.gpx", "")
	d.insertImportJob(me, "failed", "upload", "dismissed.gpx", "")
	d.exec(`UPDATE jobs SET seen_at = NOW() WHERE user_id = $1 AND payload->>'source_detail' = 'dismissed.gpx'`, me.id)
	for range 2 {
		if err := d.srv.AdoptImports(context.Background()); err != nil {
			t.Fatal(err)
		}
	}
	if got := d.notifications(me, ""); len(got.Notifications) != 1 || got.Notifications[0].Text != "failed.gpx couldn't be added" {
		t.Errorf("before the running one ends: %+v", got)
	}
	d.endJobs(me, "failed")
	if got := d.notifications(me, ""); len(got.Notifications) != 2 {
		t.Errorf("after it: %+v", got)
	}
}

// Reading what was shown leaves a failure that wasn't: one that ended since the announcement, or
// was announced after the list the person had open.
func TestReadingLeavesAFailureNotShown(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	d.importOf(me, "p", "a.gpx", "b.gpx")
	d.endFile(me, "a.gpx", "done")
	d.exec(`UPDATE notifications SET touched_at = NOW() - interval '5 minutes' WHERE user_id = $1`, me.id)
	d.exec(`UPDATE jobs SET finished_at = NOW() - interval '5 minutes' WHERE user_id = $1 AND state = 'done'`, me.id)
	shown := d.notifications(me, "")
	if len(shown.Notifications) != 1 || shown.Latest == nil || shown.Unread != 1 {
		t.Fatalf("shown %+v", shown)
	}
	n := shown.Notifications[0]
	read := func(body map[string]any) {
		t.Helper()
		if rec := d.do(me, "POST", "/v2/notifications/read", body); rec.Code != http.StatusNoContent {
			t.Fatalf("read: %d", rec.Code)
		}
		if got := d.notifications(me, ""); got.Unread != 1 || got.Unseen != 1 || !got.UnreadFailure {
			t.Errorf("after reading %v: %+v", body, got)
		}
	}
	d.endFile(me, "b.gpx", "failed")
	read(map[string]any{"id": n.ID, "through": n.AnnouncedAt}) // not announced yet
	read(map[string]any{"id": n.ID, "through": n.AnnouncedAt}) // announced by the read above
	read(map[string]any{"through": shown.Latest})
	latest := d.notifications(me, "").Latest
	d.do(me, "POST", "/v2/notifications/read", map[string]any{"through": latest})
	if got := d.notifications(me, ""); got.Unread != 0 {
		t.Errorf("after reading it as shown: %+v", got)
	}
}

// A refusal or a duplicate the bell can't be given is a 500, which the Upload menu shows.
func TestOutcomeNotRecordedIsAnError(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	d.uploadFile(me, "ride.gpx", []byte(resumeGPX))
	if _, err := ingest.Process(context.Background(), d.pool, d.srv.store, d.latestIngestJob(me)); err != nil {
		t.Fatal(err)
	}
	d.exec(`CREATE FUNCTION refuse_notification() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'refused'; END $$`)
	t.Cleanup(func() { d.exec(`DROP FUNCTION refuse_notification() CASCADE`) })
	d.exec(`CREATE TRIGGER refuse_notification BEFORE INSERT ON notifications FOR EACH ROW WHEN (NEW.batch = 'refuse-me') EXECUTE FUNCTION refuse_notification()`)
	for name, data := range map[string]string{"broken.gpx": "<gpx", "again.gpx": resumeGPX} {
		if rec := d.uploadPicked(me, name, data, "refuse-me", 0); rec.Code != http.StatusInternalServerError {
			t.Errorf("%s: %d, want 500", name, rec.Code)
		}
	}
}

// A dismissal that meets an announcement under way waits for it, holding no job meanwhile (the
// other order could deadlock), and then reads the notification it announced.
func TestDismissalWaitsForTheAnnouncement(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	ctx := context.Background()
	id := d.importOf(me, "p", "a.gpx")
	d.endJobs(me, "failed")
	var job int64
	if err := d.pool.QueryRow(ctx, `SELECT id FROM jobs WHERE user_id = $1`, me.id).Scan(&job); err != nil {
		t.Fatal(err)
	}
	tx, err := d.pool.Begin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op once committed
	var pid int
	if err := tx.QueryRow(ctx, `SELECT pg_backend_pid() FROM notifications WHERE id = $1 FOR UPDATE`, id).Scan(&pid); err != nil {
		t.Fatal(err)
	}
	dismissed := make(chan error, 1)
	go func() { dismissed <- d.srv.dismissFailure(ctx, me.id, job) }()
	for deadline := time.Now().Add(10 * time.Second); ; time.Sleep(10 * time.Millisecond) {
		var waiting bool
		if err := d.pool.QueryRow(ctx, `SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE $1 = ANY(pg_blocking_pids(pid)))`, pid).Scan(&waiting); err != nil {
			t.Fatal(err)
		}
		if waiting {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("the dismissal didn't wait")
		}
	}
	if _, err := tx.Exec(ctx, `SELECT 1 FROM jobs WHERE id = $1 FOR UPDATE NOWAIT`, job); err != nil {
		t.Fatalf("the waiting dismissal holds the job: %v", err)
	}
	if _, err := tx.Exec(ctx, announceQuery, []int64{id}, importQuiet.Seconds()); err != nil {
		t.Fatal(err)
	}
	if err := tx.Commit(ctx); err != nil {
		t.Fatal(err)
	}
	if err := <-dismissed; err != nil {
		t.Fatal(err)
	}
	if got := d.notifications(me, ""); len(got.Notifications) != 1 || got.Unread != 0 || got.UnreadFailure {
		t.Errorf("after the dismissal: %+v", got)
	}
}
