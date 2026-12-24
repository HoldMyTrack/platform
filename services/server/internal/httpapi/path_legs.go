package httpapi

import (
	"net/http"

	"github.com/HoldMyTrack/platform/services/server/internal/metrics"
	"github.com/HoldMyTrack/platform/services/server/internal/pathserver"
)

// pathLegsPerHour bounds `POST /v2/path-legs` per account. Each point added to a drawing is a
// leg, and changing its type asks for every leg again, so a long drawing retyped a few times
// fits; every account shares BRouter's few slots.
const pathLegsPerHour = 1000

type pathPoint struct {
	Lat *float64 `json:"lat"`
	Lon *float64 `json:"lon"`
}

type pathLegRequest struct {
	From      pathPoint `json:"from"`
	To        pathPoint `json:"to"`
	TrackType string    `json:"track_type"`
	// SnapM is how far from the points the path may start and end, in meters.
	SnapM float64 `json:"snap_m"`
}

type pathLegResponse struct {
	Result pathserver.Result `json:"result"`
	// Path is [lon, lat] pairs, empty unless Result is found.
	Path [][2]float64 `json:"path"`
}

// SetPathServer points drawing along paths at the BRouter at baseURL. Without it every leg is
// answered as unavailable.
func (s *Server) SetPathServer(baseURL string) {
	s.pathServer = pathserver.New(baseURL, s.log)
}

// handlePathLeg serves `POST /v2/path-legs` (docs/SPEC.md FR-5.13, IMPLEMENTATION.md §4.38): one
// leg of a drawing along mapped paths. A POST, so the points stay out of URLs and what logs them.
func (s *Server) handlePathLeg(w http.ResponseWriter, r *http.Request) {
	var req pathLegRequest
	if err := decodeJSON(r.Body, &req); err != nil {
		writeAPIError(w, bodyError(err, "invalid request body"), http.StatusBadRequest)
		return
	}
	from, okFrom := req.From.point()
	to, okTo := req.To.point()
	if !okFrom || !okTo {
		writeAPIError(w, "from and to must each have a lat from -90 to 90 and a lon from -180 to 180", http.StatusBadRequest)
		return
	}
	if n := len([]rune(req.TrackType)); n < 1 || n > maxTrackTypeLen {
		writeAPIError(w, "track_type must be 1 to 50 characters", http.StatusBadRequest)
		return
	}
	if pathserver.TooLong(from, to, req.TrackType) {
		httpErrorT(w, r, http.StatusBadRequest, "error.path_leg_too_long", "km", pathserver.MaxLegKm, "miles", pathserver.MaxLegKm*1000/1609)
		return
	}
	if limited(w, r, s.pathLegLimiter, "error.path_leg_rate_limit") {
		return
	}
	info := authInfoFromContext(r.Context())
	caller := pathserver.Caller{Key: rateKey(info, rateLimitAddress(r)), Demo: info.isDemo}
	path, result := s.pathServer.Leg(r.Context(), caller, from, to, req.TrackType, req.SnapM)
	if clientGone(w, r) {
		return
	}
	metrics.PathLegs.WithLabelValues(string(result)).Inc()
	if path == nil {
		path = [][2]float64{}
	}
	w.Header().Set("Cache-Control", "no-store")
	writeJSON(w, http.StatusOK, pathLegResponse{Result: result, Path: path})
}

// point is p's position, and false when either coordinate is missing or out of range.
func (p pathPoint) point() (pathserver.Point, bool) {
	if p.Lat == nil || p.Lon == nil || !(*p.Lat >= -90 && *p.Lat <= 90) || !(*p.Lon >= -180 && *p.Lon <= 180) {
		return pathserver.Point{}, false
	}
	return pathserver.Point{Lat: *p.Lat, Lon: *p.Lon}, true
}
