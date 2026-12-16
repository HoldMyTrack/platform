package httpapi

// Covers docs/SPEC.md FR-9.7 for data downloads (FR-1.13).

import (
	"context"
	"net/http"
	"testing"

	"github.com/jackc/pgx/v5"

	"github.com/HoldMyTrack/platform/services/server/internal/export"
)

func TestDataDownloadNotifies(t *testing.T) {
	d := newDBTest(t)
	ctx := context.Background()
	me, other := d.newAccount(false), d.newAccount(false)
	notify := func(o export.Outcome) {
		t.Helper()
		if err := pgx.BeginFunc(ctx, d.pool, func(tx pgx.Tx) error { return export.Notify(ctx, tx, o) }); err != nil {
			t.Fatal(err)
		}
	}
	add := func(sql string) (id string) {
		t.Helper()
		if err := d.pool.QueryRow(ctx, sql, me.id).Scan(&id); err != nil {
			t.Fatal(err)
		}
		return id
	}
	newest := func() notification {
		t.Helper()
		return d.notifications(me, "").Notifications[0]
	}

	d.exec(`UPDATE users SET timezone = 'UTC' WHERE id = $1`, me.id)
	ready := add(`INSERT INTO exports (user_id, lang, ready_at, expires_at, part_sizes) VALUES ($1, 'en', NOW(), '2099-03-08T12:00:00Z', '{1000000,2000000}') RETURNING id`)
	notify(export.Outcome{ExportID: ready})
	notify(export.Outcome{ExportID: ready})
	if got := d.notifications(me, ""); len(got.Notifications) != 1 || got.Unseen != 1 || got.UnreadFailure {
		t.Fatalf("ready: %+v", got)
	}
	if n := newest(); n.Kind != "data_download" || n.Text != "Your data is ready to download until Mar 8 (3 MB)" || n.Target == nil || *n.Target != (notificationTarget{Kind: "data_download"}) {
		t.Errorf("ready: %+v", n)
	}
	// The last day is the account's, and UTC's in a zone that isn't known.
	for _, c := range [][2]string{{"Pacific/Kiritimati", "Mar 9"}, {"Mars/Olympus", "Mar 8"}} {
		zone, day := c[0], c[1]
		d.exec(`UPDATE users SET timezone = $2 WHERE id = $1`, me.id, zone)
		if n := newest(); n.Text != "Your data is ready to download until "+day+" (3 MB)" {
			t.Errorf("in %s: %q", zone, n.Text)
		}
	}
	d.exec(`UPDATE exports SET expires_at = NOW() WHERE id = $1`, ready)
	if n := newest(); n.Text != "Your data download was ready and is no longer available" {
		t.Errorf("expired: %q", n.Text)
	}
	d.exec(`DELETE FROM exports WHERE id = $1`, ready)
	if n := newest(); n.Text != "Your data download was ready and is no longer available" {
		t.Errorf("swept: %q", n.Text)
	}

	failed := add(`INSERT INTO exports (user_id, lang) VALUES ($1, 'en') RETURNING id`)
	notify(export.Outcome{ExportID: failed, Code: export.FailInternal})
	if n := newest(); !n.Failed || n.Read || n.Text != "Your data download couldn't be prepared. You can ask for a new one in Settings." {
		t.Errorf("failed: %+v", n)
	}
	d.do(me, http.MethodPost, "/v2/notifications/read", map[string]any{})
	if got := d.notifications(me, ""); got.Unread != 0 || got.UnreadFailure {
		t.Errorf("after reading: %+v", got)
	}

	// Its job was only taken for dead: it got ready after all, which is news again, once.
	d.exec(`UPDATE exports SET ready_at = NOW(), expires_at = '2099-03-08T12:00:00Z', part_sizes = '{1000000}' WHERE id = $1`, failed)
	notify(export.Outcome{ExportID: failed})
	notify(export.Outcome{ExportID: failed, Code: export.FailInternal})
	if got := d.notifications(me, ""); len(got.Notifications) != 2 || got.Unread != 1 || got.UnreadFailure {
		t.Errorf("ready after a failure: %+v", got)
	}
	// One file can be fetched from the notification, while it can be at all.
	if n := newest(); n.Failed || n.Text != "Your data is ready to download until Mar 8 (1 MB)" || *n.Target != (notificationTarget{Kind: "data_download", ID: failed}) {
		t.Errorf("ready after a failure: %+v, %+v", n, n.Target)
	}
	d.exec(`UPDATE exports SET expires_at = NOW() WHERE id = $1`, failed)
	if n := newest(); n.Target.ID != "" {
		t.Errorf("expired, it still names %q", n.Target.ID)
	}
	if got := d.notifications(other, ""); len(got.Notifications) != 0 {
		t.Errorf("another account sees %+v", got)
	}
}
