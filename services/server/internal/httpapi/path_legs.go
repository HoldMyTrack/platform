package httpapi

import (
	"net/http"

	"github.com/HoldMyTrack/platform/services/server/internal/metrics"
	"github.com/HoldMyTrack/platform/services/server/internal/pathserver"
)

// pathLegsPerHour bounds `POST /v2/path-legs` per account. Each point added to a drawing is a
// leg, and moving one asks for two again, so a long drawing reshaped as it goes fits; every account shares BRouter's few slots.
const pathLegsPerHour = 1000

type pathPoint struct {
	Lat *float64 `json:"lat"`
	Lon *float64 `json:"lon"`
}

type pathLegRequest struct {
	From pathPoint `json:"from"`
	To   pathPoint `json:"to"`
	// Kind is a pathserver.Kinds id.
	Kind string `json:"kind"`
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
	kind, ok := pathserver.KindByID(req.Kind)
	if !ok {
		writeAPIError(w, "unknown kind of path", http.StatusBadRequest)
		return
	}
	if pathserver.TooLong(from, to) {
		httpErrorT(w, r, http.StatusBadRequest, "error.path_leg_too_long", "km", pathserver.MaxLegKm, "miles", pathserver.MaxLegKm*1000/1609)
		return
	}
	if limited(w, r, s.pathLegLimiter, "error.path_leg_rate_limit") {
		return
	}
	info := authInfoFromContext(r.Context())
	caller := pathserver.Caller{Key: rateKey(info, rateLimitAddress(r)), Demo: info.isDemo}
	path, result := s.pathServer.Leg(r.Context(), caller, from, to, kind, req.SnapM)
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
