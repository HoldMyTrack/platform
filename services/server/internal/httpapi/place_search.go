package httpapi

import (
	"net/http"

	"github.com/HoldMyTrack/platform/services/server/internal/metrics"
	"github.com/HoldMyTrack/platform/services/server/internal/placesearch"
)

// placeSearchesPerHour bounds `GET /v2/places/search` per account. A client searches only when
// the person submits, a few dozen times in a long session at most; every account shares
// Nominatim's one request a second, so one account mustn't hold the queue.
const placeSearchesPerHour = 120

type placeSearchResponse struct {
	Places []placesearch.Place `json:"places"`
	// Source is "outlines" when only countries, regions and cities could be searched, so a
	// client can say why an address isn't found.
	Source placesearch.Source `json:"source"`
}

// SetPlaceSearch points the map's search at Nominatim's baseURL, naming the service to it as
// userAgent. Without it, the outlines answer every search.
func (s *Server) SetPlaceSearch(baseURL, userAgent string) {
	s.placeSearch = placesearch.New(placesearch.Config{
		BaseURL: baseURL, UserAgent: userAgent, Outlines: placesearch.DB{Pool: s.pool}, Log: s.log,
	})
}

// handlePlaceSearch serves `GET /v2/places/search?q=…&bbox=west,south,east,north` (docs/SPEC.md
// FR-4.15, IMPLEMENTATION.md §4.37): places and addresses matching q, those near the map's view
// in bbox first, named in the request's language.
func (s *Server) handlePlaceSearch(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	text, ok := placesearch.Normalize(q.Get("q"))
	if !ok {
		writeAPIError(w, "q must be 1 to 200 characters of text, with no control characters", http.StatusBadRequest)
		return
	}
	view, err := placesearch.ParseView(q.Get("bbox"))
	if err != nil {
		writeAPIError(w, "bbox must be west,south,east,north in degrees, south < north", http.StatusBadRequest)
		return
	}
	if limited(w, r, s.placeSearchLimiter, "error.place_search_rate_limit") {
		return
	}
	res, err := s.placeSearch.Search(r.Context(), placesearch.Query{
		Text: text, Lang: requestLang(r), View: view, OutlinesOnly: authInfoFromContext(r.Context()).isDemo,
	})
	if err != nil {
		if clientGone(w, r) {
			return
		}
		s.log.Error("place search failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	source := string(res.Source)
	if res.Cached {
		source = "cache"
	}
	metrics.PlaceSearches.WithLabelValues(source).Inc()
	writeJSON(w, http.StatusOK, placeSearchResponse{Places: res.Places, Source: res.Source})
}
