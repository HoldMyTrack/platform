package httpapi

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/placesearch"
)

// The map's search (docs/SPEC.md FR-4.15): Nominatim's answer when it gives one, else the stored
// outlines by the start of their name, an exact name first, then country, region and city; the
// text and view checked, and the per-account limit.
func TestPlaceSearch(t *testing.T) {
	d := newDBTest(t)
	ctx := context.Background()
	stamp := time.Now().UnixNano()
	prefix := fmt.Sprintf("Qz%d", stamp)
	insert := func(sql string, args ...any) int {
		t.Helper()
		var id int
		if err := d.pool.QueryRow(ctx, sql+` RETURNING id`, args...).Scan(&id); err != nil {
			t.Fatal(err)
		}
		return id
	}
	box := func(x0, y0, x1, y1 float64) string {
		return fmt.Sprintf(`ST_Multi(ST_MakeEnvelope(%v, %v, %v, %v, 4326))`, x0, y0, x1, y1)
	}
	country := insert(`INSERT INTO admin_countries (code, name, geom) VALUES ($1, $2, `+box(-35, -45, -34, -44)+`)`,
		fmt.Sprintf("QZ%d", stamp), prefix+"land")
	region := insert(`INSERT INTO admin_regions (country_id, overture_id, name, geom) VALUES ($1, $2, $3, `+box(-35, -45, -34.5, -44)+`)`,
		country, "test-search-r-"+prefix, prefix+"shire")
	city := insert(`INSERT INTO admin_cities (overture_id, kind, country_id, region_id, name, names, geom)
		VALUES ($1, 'city', $2, $3, $4, $5, `+box(-34.9, -44.6, -34.7, -44.4)+`)`,
		"test-search-c-"+prefix, country, region, prefix+"burg", map[string]string{"ru": "Кюзбург" + prefix})
	standIn := insert(`INSERT INTO admin_cities (overture_id, kind, country_id, region_id, name, geom)
		VALUES ($1, 'region', $2, $3, $4, `+box(-35, -45, -34.95, -44)+`)`, "test-search-x-"+prefix, country, region, prefix+"shire")
	t.Cleanup(func() {
		ctx := context.Background()
		d.pool.Exec(ctx, `DELETE FROM admin_cities WHERE id = ANY($1)`, []int{city, standIn})
		d.pool.Exec(ctx, `DELETE FROM admin_regions WHERE id = $1`, region)
		d.pool.Exec(ctx, `DELETE FROM admin_countries WHERE id = $1`, country)
	})
	me := d.newAccount(false)
	search := func(q, bbox string) placeSearchResponse {
		t.Helper()
		v := url.Values{"q": {q}}
		if bbox != "" {
			v.Set("bbox", bbox)
		}
		var res placeSearchResponse
		d.decode(d.do(me, http.MethodGet, "/v2/places/search?"+v.Encode(), nil), http.StatusOK, &res)
		return res
	}

	res := search(" "+prefix+" ", "")
	if res.Source != placesearch.FromOutlines || len(res.Places) != 3 {
		t.Fatalf("outlines: %+v", res)
	}
	if got := [3]string{res.Places[0].Name, res.Places[1].Name, res.Places[2].Name}; got != [3]string{prefix + "land", prefix + "shire", prefix + "burg"} {
		t.Errorf("order %v, want country, region, city, the stand-in left out", got)
	}
	c := res.Places[2]
	if c.Detail != prefix+"shire, "+prefix+"land" || c.BBox != [4]float64{-34.9, -44.6, -34.7, -44.4} || c.Lat < -44.6 || c.Lat > -44.4 || c.Lon < -34.9 || c.Lon > -34.7 {
		t.Errorf("city %+v", c)
	}
	if res := search(prefix+"burg", ""); len(res.Places) != 1 || res.Places[0].Name != prefix+"burg" {
		t.Errorf("exact: %+v", res)
	}
	if res := search(prefix[:len(prefix)-1]+"_", ""); len(res.Places) != 0 {
		t.Errorf("_ matched as a wildcard: %+v", res)
	}
	ru, err := placesearch.DB{Pool: d.pool}.Search(ctx, "кюзбург"+prefix, "ru", 10)
	if err != nil || len(ru) != 1 || ru[0].Name != "Кюзбург"+prefix {
		t.Errorf("by its Russian name: %+v %v", ru, err)
	}

	// Exact by its English name for a Russian search, ahead of a larger city the name only starts.
	bigger := insert(`INSERT INTO admin_cities (overture_id, kind, country_id, region_id, name, geom)
		VALUES ($1, 'city', $2, $3, $4, `+box(-35, -45, -34.1, -44.1)+`)`, "test-search-b-"+prefix, country, region, prefix+"burgton")
	t.Cleanup(func() { d.pool.Exec(context.Background(), `DELETE FROM admin_cities WHERE id = $1`, bigger) })
	ru, err = placesearch.DB{Pool: d.pool}.Search(ctx, prefix+"burg", "ru", 10)
	if err != nil || len(ru) != 2 || ru[0].Name != "Кюзбург"+prefix {
		t.Errorf("exact by its English name in Russian: %+v %v", ru, err)
	}

	// A country across the antimeridian fits the map to its own longitudes, not the world's.
	atoll := insert(`INSERT INTO admin_countries (code, name, geom) VALUES ($1, $2,
		ST_Multi(ST_Collect(ST_MakeEnvelope(170, -45, 180, -44, 4326), ST_MakeEnvelope(-180, -45, -170, -44, 4326))))`,
		fmt.Sprintf("QA%d", stamp), prefix+"atoll")
	t.Cleanup(func() { d.pool.Exec(context.Background(), `DELETE FROM admin_countries WHERE id = $1`, atoll) })
	if res := search(prefix+"atoll", ""); len(res.Places) != 1 || res.Places[0].BBox != [4]float64{170, -45, -170, -44} {
		t.Errorf("across the antimeridian: %+v", res)
	}

	var asked url.Values
	nominatim := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		asked = r.URL.Query()
		_, _ = w.Write([]byte(`[{"lat":"52.5","lon":"13.4","boundingbox":["52.3","52.7","13.1","13.8"],"display_name":"Berlin, Deutschland","name":"Berlin"}]`))
	}))
	defer nominatim.Close()
	d.srv.SetPlaceSearch(nominatim.URL, "HoldMyTrack (+https://app.example)")
	res = search("Berlin", "13.4012,52.5101,13.4291,52.5299")
	if res.Source != placesearch.FromNominatim || len(res.Places) != 1 || res.Places[0].Detail != "Deutschland" || res.Places[0].BBox != [4]float64{13.1, 52.3, 13.8, 52.7} {
		t.Errorf("nominatim: %+v", res)
	}
	if asked.Get("viewbox") != "13.4,52.51,13.43,52.53" || asked.Get("accept-language") != "en" {
		t.Errorf("asked %v", asked)
	}
	// The demo searches the outlines alone, so it can't fill the queue every account shares.
	asked = nil
	var demoRes placeSearchResponse
	d.decode(d.do(d.newAccount(true), http.MethodGet, "/v2/places/search?q="+prefix+"burg", nil), http.StatusOK, &demoRes)
	if demoRes.Source != placesearch.FromOutlines || len(demoRes.Places) != 2 || asked != nil {
		t.Errorf("demo: %+v, nominatim asked %v", demoRes, asked)
	}

	for _, bad := range []string{"q=", "q=%20%20", "q=a%00b", "q=Berlin&bbox=1,2,3", "q=Berlin&bbox=0,10,1,5"} {
		if rec := d.do(me, http.MethodGet, "/v2/places/search?"+bad, nil); rec.Code != http.StatusBadRequest {
			t.Errorf("%s: status %d, want 400", bad, rec.Code)
		}
	}
	d.srv.placeSearchLimiter = newFixedWindowLimiter(1, time.Hour)
	search("Berlin", "")
	if rec := d.do(me, http.MethodGet, "/v2/places/search?q=Berlin", nil); rec.Code != http.StatusTooManyRequests {
		t.Errorf("past the limit: status %d, want 429", rec.Code)
	}
}
