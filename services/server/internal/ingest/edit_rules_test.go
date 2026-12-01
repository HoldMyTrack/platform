package ingest

import (
	"encoding/json"
	"os"
	"reflect"
	"testing"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/parse"
)

// The clients' editor draws what RouteEdit.Apply will store, so the server runs the clients'
// cases for it too (testdata/client-rules/edit-route-apply.json and edit-route-stretches.json).
func TestRouteEditMatchesTheClients(t *testing.T) {
	type input struct {
		Points    [][3]float64 `json:"points"`
		Stretches []int        `json:"stretches"`
		Edit      RouteEdit    `json:"edit"`
	}
	run := func(file string, check func(name string, in input, expected json.RawMessage)) {
		b, err := os.ReadFile("../../../../testdata/client-rules/" + file)
		if err != nil {
			t.Fatal(err)
		}
		var f struct {
			Cases []struct {
				Name     string
				Input    input
				Expected json.RawMessage
			} `json:"cases"`
			Generated []struct {
				Name     string
				Input    input
				Expected json.RawMessage
			} `json:"generated"`
		}
		if err := json.Unmarshal(b, &f); err != nil {
			t.Fatal(err)
		}
		for _, c := range append(f.Cases, f.Generated...) {
			check(file+": "+c.Name, c.Input, c.Expected)
		}
	}
	apply := func(in input) []parse.Point {
		starts := map[int]bool{}
		for _, s := range in.Stretches {
			starts[s] = true
		}
		points := make([]parse.Point, len(in.Points))
		for i, p := range in.Points {
			points[i] = parse.Point{Lon: p[0], Lat: p[1], Time: time.UnixMilli(int64(p[2])).UTC(), Break: i > 0 && starts[i]}
		}
		return in.Edit.Apply(points)
	}
	run("edit-route-apply.json", func(name string, in input, expected json.RawMessage) {
		var want [][3]float64
		if err := json.Unmarshal(expected, &want); err != nil {
			t.Fatal(err)
		}
		got := [][3]float64{}
		for _, p := range apply(in) {
			got = append(got, [3]float64{p.Lon, p.Lat, float64(p.Time.UnixMilli())})
		}
		if len(want) == 0 && len(got) == 0 {
			return
		}
		if !reflect.DeepEqual(got, want) {
			t.Errorf("%s: %v, want %v", name, got, want)
		}
	})
	run("edit-route-stretches.json", func(name string, in input, expected json.RawMessage) {
		var want []int
		if err := json.Unmarshal(expected, &want); err != nil {
			t.Fatal(err)
		}
		got := []int{0}
		for i, p := range apply(in) {
			if i > 0 && p.Break {
				got = append(got, i)
			}
		}
		if !reflect.DeepEqual(got, want) {
			t.Errorf("%s: %v, want %v", name, got, want)
		}
	})
}
