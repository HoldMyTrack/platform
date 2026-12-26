package parse

import (
	"encoding/json"
	"fmt"
	"io"
	"math"
	"slices"
	"time"
)

// DrawingExt is a stored drawing's extension. No upload may have it: a drawing comes in through
// its own endpoint.
const DrawingExt = ".drawing"

// LegMode is how a drawing's leg goes from one point to the next.
type LegMode string

const (
	// LegPaths follows mapped paths, along DrawnLeg.Path.
	LegPaths LegMode = "paths"
	// LegFreehand is a straight line.
	LegFreehand LegMode = "freehand"
	// LegGap is what Break leaves: no part of the route (ADR-0050).
	LegGap LegMode = "gap"
)

// DrawnPoint is a point the person placed.
type DrawnPoint struct {
	Lat float64 `json:"lat"`
	Lon float64 `json:"lon"`
}

// DrawnLeg joins point i to point i + 1. Path is a LegPaths leg's line as [lon, lat] pairs, kept
// as it was drawn: the same leg asked for again after a map update may go another way.
type DrawnLeg struct {
	Mode LegMode      `json:"mode"`
	Path [][2]float64 `json:"path,omitempty"`
}

// Drawing is a drawn track's original (ADR-0051): what the person drew, and the span its points'
// times are spread over. Timezone is the first point's, the one StartedAt and EndedAt were typed in.
type Drawing struct {
	TrackType string    `json:"track_type"`
	Name      string    `json:"name,omitempty"`
	Timezone  string    `json:"timezone"`
	StartedAt time.Time `json:"started_at"`
	EndedAt   time.Time `json:"ended_at"`
	// StartAssumed is a StartedAt at midnight because no time was typed.
	StartAssumed bool `json:"start_assumed,omitempty"`
	// EndEstimated is an EndedAt worked out from a typical speed, not typed.
	EndEstimated bool         `json:"end_estimated"`
	Points       []DrawnPoint `json:"points"`
	Legs         []DrawnLeg   `json:"legs"`
}

func parseDrawing(r io.Reader) (Track, error) {
	var d Drawing
	if err := json.NewDecoder(r).Decode(&d); err != nil {
		return Track{}, fmt.Errorf("parse: decode drawing: %w", err)
	}
	return d.Track(), nil
}

// Track is the route the drawing makes, its points timed evenly by distance from StartedAt to
// EndedAt. A gap takes the time its straight line would.
func (d Drawing) Track() Track {
	points := d.Route()
	spreadTimes(points, d.StartedAt, d.EndedAt)
	return Track{TrackType: d.TrackType, Name: d.Name, Points: points, Drawn: true, StartAssumed: d.StartAssumed, EndEstimated: d.EndEstimated, Timezone: d.Timezone}
}

// Meters is the length spreadTimes shares the time out over, gaps included.
func (d Drawing) Meters() float64 { return Meters(d.Route()) }

// Meters is the length of points, gaps included.
func Meters(points []Point) float64 {
	var total float64
	for i := 1; i < len(points); i++ {
		total += metersBetween(points[i-1], points[i])
	}
	return total
}

// Route is the drawing's points and the paths between them, untimed. A path starts and ends at
// or near its leg's points, so a position repeating the one before it is left out.
func (d Drawing) Route() []Point {
	var out []Point
	add := func(lat, lon float64, brk bool) {
		if n := len(out); n > 0 && !brk && out[n-1].Lat == lat && out[n-1].Lon == lon {
			return
		}
		out = append(out, Point{Lat: lat, Lon: lon, Break: brk})
	}
	for i, p := range d.Points {
		add(p.Lat, p.Lon, i > 0 && i <= len(d.Legs) && d.Legs[i-1].Mode == LegGap)
		if i < len(d.Legs) && d.Legs[i].Mode == LegPaths {
			for _, c := range d.Legs[i].Path {
				add(c[1], c[0], false)
			}
		}
	}
	return out
}

// SpreadTimes is points timed evenly by distance from start to end, as a drawing's are.
func SpreadTimes(points []Point, start, end time.Time) []Point {
	out := slices.Clone(points)
	spreadTimes(out, start, end)
	return out
}

// spreadTimes times points from start to end by the distance covered. Each point is at least a
// millisecond after the one before: a route edit names a point by its millisecond, and two
// sharing one would be edited together (IMPLEMENTATION.md §4.7.7).
func spreadTimes(points []Point, start, end time.Time) {
	steps := int64(len(points) - 1)
	if steps < 0 {
		return
	}
	points[0].Time = start
	along := make([]float64, len(points))
	for i := 1; i < len(points); i++ {
		along[i] = along[i-1] + metersBetween(points[i-1], points[i])
	}
	total := along[len(along)-1]
	spare := float64(max(0, end.Sub(start).Milliseconds()-steps))
	for i := 1; i < len(points); i++ {
		share := float64(i) / float64(steps)
		if total > 0 {
			share = along[i] / total
		}
		points[i].Time = start.Add(time.Duration(int64(i)+int64(math.Floor(spare*share))) * time.Millisecond)
	}
}

func metersBetween(a, b Point) float64 { return HaversineM(a.Lat, a.Lon, b.Lat, b.Lon) }
