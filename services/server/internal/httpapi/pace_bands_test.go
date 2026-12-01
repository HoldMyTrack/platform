package httpapi

import (
	"encoding/json"
	"os"
	"reflect"
	"testing"
)

// TestPaceBands runs the cases Android runs too (testdata/pace-bands.json), reached from this
// package the way the web's shared cases are: Makefile's test-go mounts testdata at /testdata.
func TestPaceBands(t *testing.T) {
	b, err := os.ReadFile("../../../../testdata/pace-bands.json")
	if err != nil {
		t.Fatal(err)
	}
	var file struct {
		Cases []struct {
			Name  string `json:"name"`
			Input struct {
				Speeds    []float64 `json:"speeds"`
				Stretches []int     `json:"stretches"`
			} `json:"input"`
			Expected []paceBand `json:"expected"`
		} `json:"cases"`
	}
	if err := json.Unmarshal(b, &file); err != nil {
		t.Fatal(err)
	}
	if len(file.Cases) == 0 {
		t.Fatal("no cases")
	}
	for _, c := range file.Cases {
		starts := c.Input.Stretches
		if starts == nil {
			starts = []int{0}
		}
		if got := paceBandsInStretches(c.Input.Speeds, starts); !reflect.DeepEqual(got, c.Expected) {
			t.Errorf("%s: %v, want %v", c.Name, got, c.Expected)
		}
	}
}

// Bins span the whole route, and no run crosses the gap between two stretches.
func TestPaceBandsInStretches(t *testing.T) {
	// A slow stretch, then a fast one: each one's runs start at its own first point.
	speeds := []float64{1, 1, 1, 9, 9, 9}
	got := paceBandsInStretches(speeds, []int{0, 3})
	want := []paceBand{{0, 0, 2}, {4, 3, 5}}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("got %v, want %v", got, want)
	}
	// A one-point stretch has no run.
	got = paceBandsInStretches([]float64{1, 1, 5, 9, 9}, []int{0, 2, 3})
	want = []paceBand{{0, 0, 1}, {4, 3, 4}}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("one-point stretch: got %v, want %v", got, want)
	}
}

func TestStretchStartsAndSpeeds(t *testing.T) {
	starts := stretchStarts([]int32{1, 1, 1, 2, 2})
	if !reflect.DeepEqual(starts, []int{0, 3}) {
		t.Fatalf("starts = %v", starts)
	}
	if got := stretchStarts([]int32{}); len(got) != 0 {
		t.Errorf("no points: %v", got)
	}
	// The second stretch starts 1° away: its first point takes its second's speed, not the gap's.
	lats := []float64{0, 0.0001, 0.0002, 1, 1.0001}
	ms := []float64{0, 10, 20, 30, 40}
	speed := stretchSpeeds(make([]float64, 5), lats, ms, starts)
	if speed[3] != speed[4] || speed[3] > 2 {
		t.Errorf("speeds %v, want the second stretch's first point at its walking pace", speed)
	}
}
