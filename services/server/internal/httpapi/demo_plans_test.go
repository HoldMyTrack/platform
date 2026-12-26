package httpapi

import (
	"context"
	"io/fs"
	"net/http"
	"slices"
	"testing"
	"testing/fstest"
	"time"
)

// The shipped plans through the seed: listed newest first with their drawings, one row each after a
// second run, which also puts a changed one back.
func TestSeedDemoPlans(t *testing.T) {
	d := newDBTest(t)
	ctx := context.Background()
	acct := d.newAccount(false)
	fsys, err := fs.Sub(demoData, "demo_data")
	if err != nil {
		t.Fatal(err)
	}
	files, err := demoFiles(fsys)
	if err != nil {
		t.Fatal(err)
	}
	manifest, err := loadDemoManifest(fsys, files)
	if err != nil {
		t.Fatal(err)
	}
	want := slices.Clone(manifest.Plans)
	if len(want) == 0 {
		t.Fatal("the manifest has no plans")
	}
	slices.SortFunc(want, func(a, b demoManifestPlan) int { return b.CreatedAt.Compare(a.CreatedAt) })
	for run := 1; run <= 2; run++ {
		if err := seedDemoPlans(ctx, d.pool, fsys, acct.id, manifest.Plans); err != nil {
			t.Fatalf("seed run %d: %v", run, err)
		}
		got := d.listPlans(acct)
		if len(got) != len(want) {
			t.Fatalf("seed run %d: %d plans, want %d", run, len(got), len(want))
		}
		for i, p := range got {
			if p.Name != want[i].Name || p.TrackType != want[i].Type || !p.CreatedAt.Equal(want[i].CreatedAt) || p.DistanceMeters <= 0 || len(planRouteOf(t, p)) == 0 {
				t.Errorf("seed run %d: plan %d is %s, %s, %v, %v m; want %+v", run, i, p.Name, p.TrackType, p.CreatedAt, p.DistanceMeters, want[i])
			}
			d.status(acct, http.MethodGet, "/v2/plans/"+p.ID+"/gpx", nil, http.StatusOK)
		}
		if _, err := d.pool.Exec(ctx, `UPDATE plans SET name = 'Drifted' WHERE user_id = $1`, acct.id); err != nil {
			t.Fatal(err)
		}
	}
}

func TestCheckDemoPlans(t *testing.T) {
	fsys := fstest.MapFS{
		"plans/good.json": {Data: []byte(`{"points": [{"lat": 41, "lon": -81}, {"lat": 41.1, "lon": -81}], "legs": [{"mode": "freehand"}]}`)},
		"plans/gap.json":  {Data: []byte(`{"points": [{"lat": 41, "lon": -81}, {"lat": 41.1, "lon": -81}], "legs": [{"mode": "gap"}]}`)},
		"plans/legs.json": {Data: []byte(`{"points": [{"lat": 41, "lon": -81}, {"lat": 41.1, "lon": -81}], "legs": []}`)},
	}
	good := demoManifestPlan{File: "good.json", Name: "Lake loop", Type: "walking", CreatedAt: time.Date(2026, 5, 1, 0, 0, 0, 0, time.UTC)}
	if err := checkDemoPlans(fsys, []demoManifestPlan{good}); err != nil {
		t.Fatal(err)
	}
	with := func(change func(*demoManifestPlan)) []demoManifestPlan {
		p := good
		change(&p)
		return []demoManifestPlan{p}
	}
	for name, plans := range map[string][]demoManifestPlan{
		"a missing file":      with(func(p *demoManifestPlan) { p.File = "gone.json" }),
		"a drawing all gap":   with(func(p *demoManifestPlan) { p.File = "gap.json" }),
		"a leg short":         with(func(p *demoManifestPlan) { p.File = "legs.json" }),
		"no name":             with(func(p *demoManifestPlan) { p.Name = " " }),
		"no type":             with(func(p *demoManifestPlan) { p.Type = "" }),
		"no date":             with(func(p *demoManifestPlan) { p.CreatedAt = time.Time{} }),
		"a file listed twice": {good, good},
	} {
		if checkDemoPlans(fsys, plans) == nil {
			t.Errorf("want an error for %s", name)
		}
	}
}
