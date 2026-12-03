package httpapi

import (
	"context"
	"testing"
	"time"
)

// The build tables count each app's accounts by build among those that used the app in the last
// 30 days, with the newest use, leaving deleted accounts out.
func TestAdminAppBuilds(t *testing.T) {
	d := newDBTest(t)
	ctx := context.Background()
	now := time.Now()
	set := func(query string, args ...any) {
		t.Helper()
		if _, err := d.pool.Exec(ctx, query, args...); err != nil {
			t.Fatal(err)
		}
	}
	// Builds no other test writes, since the counts are over every account.
	const recent, old, apple = 9_100_001, 9_100_000, 9_100_002
	a, b, c, gone, stale := d.newAccount(false), d.newAccount(false), d.newAccount(false), d.newAccount(false), d.newAccount(false)
	set(`UPDATE users SET android_seen_at = $2, android_build = $3 WHERE id = $1`, a.id, now.Add(-2*time.Hour), recent)
	set(`UPDATE users SET android_seen_at = $2, android_build = $3 WHERE id = $1`, b.id, now.Add(-26*time.Hour), recent)
	set(`UPDATE users SET android_seen_at = $2, android_build = $3, ios_seen_at = $2, ios_build = $4 WHERE id = $1`, c.id, now.Add(-29*24*time.Hour), old, apple)
	set(`UPDATE users SET android_seen_at = $2, android_build = $3, deleted_at = $2 WHERE id = $1`, gone.id, now, recent)
	set(`UPDATE users SET android_seen_at = $2, android_build = $3 WHERE id = $1`, stale.id, now.Add(-31*24*time.Hour), old)

	android, ios, err := d.srv.adminAppBuilds(ctx)
	if err != nil {
		t.Fatal(err)
	}
	find := func(builds []appBuild, n int) *appBuild {
		for i := range builds {
			if builds[i].build == n {
				return &builds[i]
			}
		}
		return nil
	}
	if got := find(android, recent); got == nil || got.accounts != 2 || got.lastSeen.Sub(now.Add(-2*time.Hour)).Abs() > time.Second {
		t.Errorf("android %d = %+v, want 2 accounts last seen 2 hours ago", recent, got)
	}
	if got := find(android, old); got == nil || got.accounts != 1 {
		t.Errorf("android %d = %+v, want 1 account, the one past 30 days left out", old, got)
	}
	if got := find(ios, apple); got == nil || got.accounts != 1 || find(android, apple) != nil {
		t.Errorf("ios %d = %+v, want 1 account, on iOS only", apple, got)
	}
}
