package httpapi

// Covers docs/SPEC.md FR-18 (plans).

import (
	"context"
	"encoding/json"
	"encoding/xml"
	"fmt"
	"math"
	"net/http"
	"strings"
	"sync"
	"testing"
	"time"
)

// planBody is drawnBody's drawing as a plan: two stretches, about 2.15 km, with a gap between.
func planBody(id, name string) map[string]any {
	d := drawnBody(id, "")
	return map[string]any{"external_id": id, "name": name, "track_type": "hiking", "points": d["points"], "legs": d["legs"]}
}

func (d *dbTest) savePlan(as account, id, name string) plan {
	d.t.Helper()
	var p plan
	d.decode(d.do(as, http.MethodPost, "/v2/plans", planBody(id, name)), http.StatusCreated, &p)
	return p
}

func (d *dbTest) listPlans(as account) []plan {
	d.t.Helper()
	var out []plan
	d.decode(d.do(as, http.MethodGet, "/v2/plans", nil), http.StatusOK, &out)
	return out
}

func (d *dbTest) status(as account, method, path string, body any, want int) {
	d.t.Helper()
	if rec := d.do(as, method, path, body); rec.Code != want {
		d.t.Errorf("%s %s: %d, want %d: %s", method, path, rec.Code, want, rec.Body)
	}
}

func planRouteOf(t *testing.T, p plan) [][][2]float64 {
	t.Helper()
	var route [][][2]float64
	if err := json.Unmarshal(p.Route, &route); err != nil {
		t.Fatal(err)
	}
	return route
}

func TestPlanSavedListedChangedAndDeleted(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	if got := d.listPlans(me); len(got) != 0 {
		t.Fatalf("plans before any: %+v", got)
	}
	first := d.savePlan(me, "one", "  Lake loop ")
	second := d.savePlan(me, "two", "Ridge")
	if first.Name != "Lake loop" || first.TrackType != "hiking" {
		t.Errorf("saved %+v", first)
	}
	if first.DistanceMeters < 2100 || first.DistanceMeters > 2250 {
		t.Errorf("distance %v, want about 2.15 km without the gap", first.DistanceMeters)
	}
	if route := planRouteOf(t, first); len(route) != 2 || len(route[0]) != 3 || len(route[1]) != 2 {
		t.Errorf("route %v, want a line per stretch", route)
	}
	if got := d.listPlans(me); len(got) != 2 || got[0].ID != second.ID || got[1].ID != first.ID {
		t.Errorf("list %+v, want newest first", got)
	}

	// The drawing comes back as drawn, each leg's mode and path included.
	var opened planDetail
	d.decode(d.do(me, http.MethodGet, "/v2/plans/"+first.ID, nil), http.StatusOK, &opened)
	if len(opened.Points) != 4 || len(opened.Legs) != 3 || opened.Legs[0].Mode != "paths" || len(opened.Legs[0].Path) != 3 || opened.Legs[1].Mode != "gap" {
		t.Errorf("drawing %+v", opened.planDrawing)
	}

	// A new name leaves the drawing, a new drawing the name.
	var renamed, redrawn plan
	d.decode(d.do(me, http.MethodPatch, "/v2/plans/"+first.ID, map[string]any{"name": "Lake", "track_type": "running"}), http.StatusOK, &renamed)
	if renamed.Name != "Lake" || renamed.TrackType != "running" || renamed.DistanceMeters != first.DistanceMeters || !renamed.UpdatedAt.After(first.UpdatedAt) {
		t.Errorf("renamed %+v", renamed)
	}
	line := map[string]any{"points": []any{map[string]any{"lat": 0, "lon": 10}, map[string]any{"lat": 0, "lon": 10.01}}, "legs": []any{map[string]any{"mode": "freehand"}}}
	d.decode(d.do(me, http.MethodPatch, "/v2/plans/"+first.ID, line), http.StatusOK, &redrawn)
	if redrawn.Name != "Lake" || math.Abs(redrawn.DistanceMeters-1112) > 2 || len(planRouteOf(t, redrawn)) != 1 {
		t.Errorf("redrawn %+v", redrawn)
	}

	d.status(me, http.MethodDelete, "/v2/plans/"+first.ID, nil, http.StatusNoContent)
	d.status(me, http.MethodDelete, "/v2/plans/"+first.ID, nil, http.StatusNotFound)
	if got := d.listPlans(me); len(got) != 1 || got[0].ID != second.ID {
		t.Errorf("after the delete: %+v", got)
	}
}

// The file holds the drawing itself, its paths included, a segment per stretch and no times.
func TestPlanChangeFromAnOlderVersion(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	opened := d.savePlan(me, "one", "Lake loop")
	path := "/v2/plans/" + opened.ID
	change := func(name string, base any) map[string]any {
		return map[string]any{"name": name, "base_updated_at": base}
	}

	var saved plan
	d.decode(d.do(me, http.MethodPatch, path, change("Lake", opened.UpdatedAt)), http.StatusOK, &saved)
	d.status(me, http.MethodPatch, path, change("Stale", opened.UpdatedAt), http.StatusPreconditionFailed)
	if got := d.listPlans(me); got[0].Name != "Lake" || !got[0].UpdatedAt.Equal(saved.UpdatedAt) {
		t.Errorf("after a stale change: %+v", got)
	}
	d.status(me, http.MethodPatch, path, change("Ridge", saved.UpdatedAt), http.StatusOK)
	d.status(me, http.MethodPatch, path, map[string]any{"name": "Without a version"}, http.StatusOK)
	d.status(me, http.MethodPatch, path, change("Nonsense", "yesterday"), http.StatusBadRequest)
	d.status(me, http.MethodDelete, path, nil, http.StatusNoContent)
	d.status(me, http.MethodPatch, path, change("Gone", saved.UpdatedAt), http.StatusNotFound)
}

func TestPlanGPX(t *testing.T) {
	d := newDBTest(t)
	me, other := d.newAccount(false), d.newAccount(false)
	d.privateLocation(me, 10, 50, 500)
	p := d.savePlan(me, "one", "Lake & loop")
	rec := d.do(me, http.MethodGet, "/v2/plans/"+p.ID+"/gpx", nil)
	if rec.Code != http.StatusOK || rec.Header().Get("Content-Type") != "application/gpx+xml" {
		t.Fatalf("%d %v: %s", rec.Code, rec.Header(), rec.Body)
	}
	if got := rec.Header().Get("Content-Disposition"); !strings.Contains(got, "Lake loop.gpx") {
		t.Errorf("named %q", got)
	}
	var file struct {
		Name     string `xml:"trk>name"`
		Type     string `xml:"trk>type"`
		Segments []struct {
			Points []struct {
				Lat  float64 `xml:"lat,attr"`
				Lon  float64 `xml:"lon,attr"`
				Time *string `xml:"time"`
			} `xml:"trkpt"`
		} `xml:"trk>trkseg"`
	}
	if err := xml.Unmarshal(rec.Body.Bytes(), &file); err != nil {
		t.Fatal(err)
	}
	if file.Name != "Lake & loop" || file.Type != "hiking" || len(file.Segments) != 2 {
		t.Fatalf("file %+v", file)
	}
	if first := file.Segments[0].Points[0]; first.Lat != 50 || first.Lon != 10 || first.Time != nil {
		t.Errorf("starts with %+v, want the first point drawn, untimed", first)
	}

	d.status(other, http.MethodGet, "/v2/plans/"+p.ID+"/gpx", nil, http.StatusNotFound)
	d.status(account{}, http.MethodGet, "/v2/plans/"+p.ID+"/gpx", nil, http.StatusUnauthorized)
	d.status(me, http.MethodGet, "/v2/plans/nope/gpx", nil, http.StatusNotFound)
	d.srv.gpxLimiter = newFixedWindowLimiter(0, time.Hour)
	d.status(me, http.MethodGet, "/v2/plans/"+p.ID+"/gpx", nil, http.StatusTooManyRequests)
}

// A plan is no track: nothing that reads tracks sees it, and no job is queued for it.
func TestPlanIsNoTrack(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	d.savePlan(me, "one", "Lake loop")
	if tracks := d.listTracks(me); len(tracks) != 0 {
		t.Errorf("tracks: %+v", tracks)
	}
	var rows int
	if err := d.pool.QueryRow(context.Background(),
		`SELECT (SELECT count(*) FROM jobs WHERE user_id = $1) + (SELECT count(*) FROM fog_tiles WHERE user_id = $1)`, me.id).Scan(&rows); err != nil {
		t.Fatal(err)
	}
	if rows != 0 {
		t.Errorf("%d jobs and Fog tiles for a plan", rows)
	}
}

// A Private location leaves a plan whole.
func TestPlanIgnoresPrivateLocations(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	d.privateLocation(me, 10, 50, 500)
	if route := planRouteOf(t, d.savePlan(me, "one", "From home")); route[0][0] != [2]float64{10, 50} {
		t.Errorf("starts at %v, want the point drawn", route[0][0])
	}
}

func TestPlanSentAgain(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	first := d.savePlan(me, "one", "Lake loop")
	var again plan
	d.decode(d.do(me, http.MethodPost, "/v2/plans", planBody("one", "Lake loop")), http.StatusOK, &again)
	if again.ID != first.ID {
		t.Errorf("sent again: plan %s, want %s", again.ID, first.ID)
	}
	// Changed since, the plan no longer answers for that save.
	d.status(me, http.MethodPatch, "/v2/plans/"+first.ID, map[string]any{"name": "Lake"}, http.StatusOK)
	if p := d.savePlan(me, "one", "Lake loop"); p.ID == first.ID {
		t.Error("a new save answered with the plan changed since")
	}
}

func TestPlanAcrossTheAntimeridian(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	body := planBody("one", "Fiji")
	body["points"] = []any{map[string]any{"lat": 0, "lon": 179.99}, map[string]any{"lat": 0, "lon": -179.99}}
	body["legs"] = []any{map[string]any{"mode": "freehand"}}
	var p plan
	d.decode(d.do(me, http.MethodPost, "/v2/plans", body), http.StatusCreated, &p)
	if route := planRouteOf(t, p); route[0][1][0] != 180.01 || math.Abs(p.DistanceMeters-2224) > 5 {
		t.Errorf("route %v, %v m", route, p.DistanceMeters)
	}
}

func TestPlanRefusals(t *testing.T) {
	d := newDBTest(t)
	me, other, demo := d.newAccount(false), d.newAccount(false), d.newAccount(true)
	p := d.savePlan(me, "one", "Lake loop")

	for name, change := range map[string]func(map[string]any){
		"no name":       func(b map[string]any) { b["name"] = "  " },
		"long name":     func(b map[string]any) { b["name"] = strings.Repeat("a", maxTrackNameLen+1) },
		"NUL in name":   func(b map[string]any) { b["name"] = "a\x00b" },
		"no type":       func(b map[string]any) { b["track_type"] = "" },
		"bad id":        func(b map[string]any) { b["external_id"] = "a b" },
		"no points":     func(b map[string]any) { delete(b, "points") },
		"unknown field": func(b map[string]any) { b["date"] = "2026-05-01" },
		"nothing to see": func(b map[string]any) {
			b["legs"] = []any{map[string]any{"mode": "gap"}, map[string]any{"mode": "gap"}, map[string]any{"mode": "gap"}}
		},
	} {
		body := planBody("refused", "Refused")
		change(body)
		if rec := d.do(me, http.MethodPost, "/v2/plans", body); rec.Code != http.StatusBadRequest {
			t.Errorf("%s: %d %s", name, rec.Code, rec.Body)
		}
	}
	path := "/v2/plans/" + p.ID
	d.status(me, http.MethodPatch, path, map[string]any{"name": " "}, http.StatusBadRequest)
	d.status(me, http.MethodPatch, path, map[string]any{"points": planBody("x", "x")["points"]}, http.StatusBadRequest)
	d.status(me, http.MethodGet, "/v2/plans/nope", nil, http.StatusNotFound)

	// Another account's plan isn't there, whatever is asked of it.
	d.status(other, http.MethodGet, path, nil, http.StatusNotFound)
	d.status(other, http.MethodPatch, path, map[string]any{"name": "Mine"}, http.StatusNotFound)
	d.status(other, http.MethodDelete, path, nil, http.StatusNotFound)
	if got := d.listPlans(other); len(got) != 0 {
		t.Errorf("another account lists %+v", got)
	}

	// The demo reads, and saves nothing.
	if got := d.listPlans(demo); len(got) != 0 {
		t.Errorf("the demo lists %+v", got)
	}
	d.status(demo, http.MethodPost, "/v2/plans", planBody("demo", "Demo"), http.StatusForbidden)
	d.status(demo, http.MethodPatch, path, map[string]any{"name": "Demo"}, http.StatusForbidden)
	d.status(demo, http.MethodDelete, path, nil, http.StatusForbidden)

	nobody := account{}
	d.status(nobody, http.MethodGet, "/v2/plans", nil, http.StatusUnauthorized)
	d.status(nobody, http.MethodPost, "/v2/plans", planBody("a", "a"), http.StatusUnauthorized)
	d.status(nobody, http.MethodGet, path, nil, http.StatusUnauthorized)
	d.status(nobody, http.MethodPatch, path, map[string]any{"name": "a"}, http.StatusUnauthorized)
	d.status(nobody, http.MethodDelete, path, nil, http.StatusUnauthorized)

	unverified := d.newAccount(false)
	if _, err := d.pool.Exec(context.Background(), `UPDATE users SET email_verified = false WHERE id = $1`, unverified.id); err != nil {
		t.Fatal(err)
	}
	d.status(unverified, http.MethodGet, "/v2/plans", nil, http.StatusForbidden)
	d.status(unverified, http.MethodGet, path, nil, http.StatusForbidden)

	d.srv.planLimiter = newFixedWindowLimiter(0, time.Hour)
	d.status(me, http.MethodPost, "/v2/plans", planBody("late", "Late"), http.StatusTooManyRequests)
	d.status(me, http.MethodPatch, path, map[string]any{"name": "Late"}, http.StatusTooManyRequests)
}

func TestPlanLimitHoldsUnderConcurrency(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	for i := 0; i < maxPlans-3; i++ {
		d.savePlan(me, fmt.Sprintf("plan-%d", i), "Plan")
	}
	var wg sync.WaitGroup
	codes := make([]int, 10)
	for i := range codes {
		wg.Add(1)
		go func() {
			defer wg.Done()
			codes[i] = d.do(me, http.MethodPost, "/v2/plans", planBody(fmt.Sprintf("last-%d", i), "Plan")).Code
		}()
	}
	wg.Wait()
	created := 0
	for _, c := range codes {
		if c == http.StatusCreated {
			created++
		} else if c != http.StatusConflict {
			t.Errorf("status %d", c)
		}
	}
	if created != 3 || len(d.listPlans(me)) != maxPlans {
		t.Errorf("%d saved past %d, want 3", created, maxPlans-3)
	}
}

// The account's plans are bounded together, saved and redrawn alike.
func TestPlansBoundedTogether(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	big, small := d.savePlan(me, "big", "Big"), d.savePlan(me, "small", "Small")
	fill := func(positions int) {
		t.Helper()
		if _, err := d.pool.Exec(context.Background(), `UPDATE plans SET positions = $2 WHERE id = $1`, big.ID, positions); err != nil {
			t.Fatal(err)
		}
	}
	// planBody's drawing is 7 positions: its 4 points and a path of 3.
	body := planBody("new", "New")
	redraw := map[string]any{"points": body["points"], "legs": body["legs"]}
	fill(maxPlanPositions - 7)
	d.status(me, http.MethodPost, "/v2/plans", body, http.StatusConflict)
	d.status(me, http.MethodPatch, "/v2/plans/"+small.ID, redraw, http.StatusOK) // its own old drawing doesn't count
	fill(maxPlanPositions - 6)
	d.status(me, http.MethodPatch, "/v2/plans/"+small.ID, redraw, http.StatusConflict)
	d.status(me, http.MethodPatch, "/v2/plans/"+small.ID, map[string]any{"name": "Renamed"}, http.StatusOK)
	d.status(me, http.MethodPatch, "/v2/plans/"+big.ID, redraw, http.StatusOK)
}
