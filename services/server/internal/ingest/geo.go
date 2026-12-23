package ingest

import "github.com/HoldMyTrack/platform/services/server/internal/parse"

// HaversineM is parse.HaversineM, the one distance every metric is measured with.
func HaversineM(lat1, lon1, lat2, lon2 float64) float64 {
	return parse.HaversineM(lat1, lon1, lat2, lon2)
}
