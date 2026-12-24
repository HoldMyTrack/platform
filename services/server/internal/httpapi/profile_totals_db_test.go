package httpapi

// Covers docs/SPEC.md FR-6 (the all-time cards).

import (
	"net/http"
	"strings"
	"testing"
	"time"
)

// Profile's all-time cards count what the apps' You tab does (`?all=true`): every track, one
// dated years ahead by a wrong clock included.
func TestProfileTotalsCountEveryTrack(t *testing.T) {
	d := newDBTest(t)
	me := d.newAccount(false)
	for _, year := range []int{1970, 2026, time.Now().Year() + 20} {
		d.newTrack(me, testTrack{trackType: "walking", distanceMeters: 1000, startedAt: time.Date(year, 5, 1, 10, 0, 0, 0, time.UTC)})
	}
	var hist trackHistogramResponse
	d.decode(d.do(me, http.MethodGet, "/v2/tracks/histogram?all=true", nil), http.StatusOK, &hist)
	if len(hist.Buckets) != 3 {
		t.Errorf("the You tab's days: %+v, want 3", hist.Buckets)
	}
	rec := d.do(me, http.MethodGet, "/profile", nil)
	if rec.Code != http.StatusOK {
		t.Fatalf("status %d", rec.Code)
	}
	if want := `Tracks</span><span class="activity-graph__card-value">3</span>`; !strings.Contains(rec.Body.String(), want) {
		t.Errorf("no %q on Profile", want)
	}
}
