package httpapi

import (
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/pathserver"
)

// A leg of a drawing (docs/SPEC.md FR-5.13): the path server's answer, for an account and for
// the demo, the points and kind checked, the longest leg and the per-account limit.
func TestPathLegs(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	type m = map[string]any
	at := func(lat, lon float64) m { return m{"lat": lat, "lon": lon} }
	from, to := at(41.5085, -81.6125), at(41.5120, -81.6075)
	ask := m{"from": from, "to": to, "kind": "trails"}

	var res pathLegResponse
	d.decode(d.do(me, http.MethodPost, "/v2/path-legs", ask), http.StatusOK, &res)
	if res.Result != pathserver.Unavailable || res.Path == nil || len(res.Path) != 0 {
		t.Errorf("with no path server: %+v", res)
	}

	brouter := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte(`{"features":[{"geometry":{"coordinates":[[-81.6124,41.5085,206],[-81.6075,41.5119,207]]}}]}`))
	}))
	defer brouter.Close()
	d.srv.SetPathServer(brouter.URL)
	for _, demo := range []bool{false, true} {
		res = pathLegResponse{}
		d.decode(d.do(d.newAccount(demo), http.MethodPost, "/v2/path-legs", ask), http.StatusOK, &res)
		if res.Result != pathserver.Found || len(res.Path) != 2 || res.Path[1] != [2]float64{-81.6075, 41.5119} {
			t.Errorf("demo %v: %+v", demo, res)
		}
	}

	for name, bad := range map[string]m{
		"no from":       {"to": to, "kind": "trails"},
		"no lon":        {"from": m{"lat": 41.5}, "to": to, "kind": "trails"},
		"lat past 90":   {"from": at(91, 0), "to": to, "kind": "trails"},
		"lon past 180":  {"from": from, "to": at(41, 181), "kind": "trails"},
		"no kind":       {"from": from, "to": to},
		"unknown kind":  {"from": from, "to": to, "kind": "rail"},
		"unknown field": {"from": from, "to": to, "kind": "trails", "profile": "rail"},
		"too long":      {"from": from, "to": at(42.5, -81.6), "kind": "trails"},
	} {
		if rec := d.do(me, http.MethodPost, "/v2/path-legs", bad); rec.Code != http.StatusBadRequest {
			t.Errorf("%s: status %d, want 400", name, rec.Code)
		}
	}

	// The same leg along roads isn't, so it is asked for.
	d.decode(d.do(me, http.MethodPost, "/v2/path-legs", m{"from": from, "to": at(42.5, -81.6), "kind": "roads"}), http.StatusOK, &res)

	d.srv.pathLegLimiter = newFixedWindowLimiter(1, time.Hour)
	d.decode(d.do(me, http.MethodPost, "/v2/path-legs", ask), http.StatusOK, &res)
	if rec := d.do(me, http.MethodPost, "/v2/path-legs", ask); rec.Code != http.StatusTooManyRequests {
		t.Errorf("past the limit: status %d, want 429", rec.Code)
	}
}
