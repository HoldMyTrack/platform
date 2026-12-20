// Package placesearch finds places and addresses for the map's search (IMPLEMENTATION.md §4.37,
// docs/SPEC.md FR-4.15). Each search goes to the OpenStreetMap Foundation's Nominatim, whose
// usage policy (operations.osmfoundation.org/policies/nominatim) allows at most one request a
// second from the whole service, asks for its answers to be cached and forbids search as you
// type: a client searches only when the person submits. The server sends the text and the map's
// view, never the person's address or account. While Nominatim refuses us, is slow or is busy
// with another search, the outlines of countries, regions and cities already in the database
// answer instead.
package placesearch

import (
	"context"
	"errors"
	"log/slog"
	"net/http"
	"sync"
	"time"
)

// Place is one answer: what to call it, where it lies, and the box to fit the map to.
type Place struct {
	Name string `json:"name"`
	// Detail is where it is: the rest of its address, or the region and country holding it.
	Detail string  `json:"detail"`
	Lat    float64 `json:"lat"`
	Lon    float64 `json:"lon"`
	// BBox is west, south, east, north; west is greater than east for a place across the
	// antimeridian.
	BBox [4]float64 `json:"bbox"`
}

// Source says which answered a search.
type Source string

const (
	FromNominatim Source = "nominatim"
	FromOutlines  Source = "outlines"
)

// Query is one search: Text as Normalize returns it, Lang an app language, and View the map's
// view, rounded by ParseView, or nil.
type Query struct {
	Text string
	Lang string
	View *BBox
	// OutlinesOnly keeps the search off Nominatim: the demo's, whose per-address limit would
	// let a script holding many addresses fill the queue every account shares.
	OutlinesOnly bool
}

// Result is the places found, best first, and which source found them.
type Result struct {
	Places []Place
	Source Source
	// Cached is an answer Nominatim gave earlier.
	Cached bool
}

// Outlines searches the stored outlines (outlines.go's DB): the fallback.
type Outlines interface {
	Search(ctx context.Context, text, lang string, limit int) ([]Place, error)
}

// MaxResults is how many places a search returns.
const MaxResults = 10

const (
	// minGap is Nominatim's one request a second, with a margin for clocks and latency.
	minGap = 1100 * time.Millisecond
	// maxWait is how long a search waits for its turn before the outlines answer it.
	maxWait = 3 * time.Second
	// requestTimeout bounds one request to Nominatim.
	requestTimeout = 5 * time.Second
	// blockedFor is how long the outlines answer every search after Nominatim refuses one, so a
	// block or a rate warning isn't met with more requests.
	blockedFor = time.Hour
	cacheTTL   = 24 * time.Hour
	cacheSize  = 5000
)

// Config is where Nominatim is and how the service names itself to it.
type Config struct {
	// BaseURL is Nominatim's, without a trailing slash; empty, the outlines answer every search.
	BaseURL string
	// UserAgent names the service and its site, as the usage policy requires.
	UserAgent string
	Client    *http.Client
	Outlines  Outlines
	Log       *slog.Logger
}

// Service searches; one per process, since the once-a-second pace and the cache are its own.
// The API runs in one process (IMPLEMENTATION.md §5.8), so the pace holds for the whole service.
type Service struct {
	cfg   Config
	now   func() time.Time
	sleep func(ctx context.Context, d time.Duration) error

	mu           sync.Mutex
	next         time.Time
	blockedUntil time.Time
	cache        *cache
}

// New returns a Service for cfg.
func New(cfg Config) *Service {
	if cfg.Client == nil {
		cfg.Client = &http.Client{Timeout: requestTimeout}
	}
	if cfg.Log == nil {
		cfg.Log = slog.New(slog.DiscardHandler)
	}
	s := &Service{cfg: cfg, now: time.Now, sleep: sleepCtx}
	s.cache = newCache(cacheSize, cacheTTL, func() time.Time { return s.now() })
	return s
}

// Search answers q from the cache, Nominatim or the outlines, in that order, or from the
// outlines alone for OutlinesOnly. Only the outlines failing is an error.
func (s *Service) Search(ctx context.Context, q Query) (Result, error) {
	if q.OutlinesOnly {
		return s.fromOutlines(ctx, q)
	}
	key := cacheKey(q)
	if places, ok := s.cache.get(key, s.now()); ok {
		return Result{Places: places, Source: FromNominatim, Cached: true}, nil
	}
	if places, ok := s.fromNominatim(ctx, q); ok {
		s.cache.put(key, places, s.now())
		return Result{Places: places, Source: FromNominatim}, nil
	}
	if err := ctx.Err(); err != nil {
		return Result{}, err
	}
	return s.fromOutlines(ctx, q)
}

func (s *Service) fromOutlines(ctx context.Context, q Query) (Result, error) {
	places, err := s.cfg.Outlines.Search(ctx, q.Text, q.Lang, MaxResults)
	if err != nil {
		return Result{}, err
	}
	return Result{Places: places, Source: FromOutlines}, nil
}

// fromNominatim asks Nominatim once its turn comes, reporting false when it isn't asked or
// doesn't answer.
func (s *Service) fromNominatim(ctx context.Context, q Query) ([]Place, bool) {
	if s.cfg.BaseURL == "" {
		return nil, false
	}
	s.mu.Lock()
	now := s.now()
	if now.Before(s.blockedUntil) {
		s.mu.Unlock()
		return nil, false
	}
	next, wait, ok := reserve(s.next, now, minGap, maxWait)
	if ok {
		s.next = next
	}
	s.mu.Unlock()
	if !ok || s.sleep(ctx, wait) != nil {
		return nil, false
	}
	// A search ahead of this one may have been refused while it waited.
	s.mu.Lock()
	blocked := s.now().Before(s.blockedUntil)
	s.mu.Unlock()
	if blocked {
		return nil, false
	}
	reqCtx, cancel := context.WithTimeout(ctx, requestTimeout)
	defer cancel()
	places, err := fetch(reqCtx, s.cfg.Client, s.cfg.BaseURL, s.cfg.UserAgent, q)
	switch {
	case err == nil:
		return places, true
	case errors.Is(err, errRefused):
		s.mu.Lock()
		s.blockedUntil = s.now().Add(blockedFor)
		s.mu.Unlock()
		s.cfg.Log.Warn("place search refused by Nominatim, using outlines", "err", err, "for", blockedFor.String())
	case ctx.Err() == nil:
		s.cfg.Log.Warn("place search failed at Nominatim, using outlines", "err", err)
	}
	return nil, false
}

// reserve is the pacer: given the earliest time the next request may go and the time now, it
// returns when the one after may go and how long this one waits, or false when that wait is
// longer than maxWait.
func reserve(next, now time.Time, gap, maxWait time.Duration) (time.Time, time.Duration, bool) {
	at := next
	if at.Before(now) {
		at = now
	}
	wait := at.Sub(now)
	if wait > maxWait {
		return next, 0, false
	}
	return at.Add(gap), wait, true
}

func sleepCtx(ctx context.Context, d time.Duration) error {
	if d <= 0 {
		return ctx.Err()
	}
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-t.C:
		return nil
	}
}
