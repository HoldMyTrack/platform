package httpapi

import (
	"net"
	"net/http"
	"net/netip"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// rateLimitsOff lets every fixedWindowLimiter through, the per-account and per-address limits
// alike, for local development only: config's RATE_LIMITS=off, refused for an APP_BASE_URL
// that isn't local. The R2 budget (internal/budget) is a cost cap, not one of these.
var rateLimitsOff atomic.Bool

// SetRateLimitsOff turns every per-account and per-address request limit off, or back on.
func SetRateLimitsOff(off bool) { rateLimitsOff.Store(off) }

// defaultTilesPerMinute is how many tile requests one account may make in a minute, across
// every /tiles/v1 layer. A pan fetches dozens at once and a high-resolution map export
// (apps/web/src/map/exportMap.ts) many more in one burst, failing outright on a single refused
// tile, so this sits far above any person's use: it stops a script that ignores the clients'
// per-version tile cache (§4.2.6), each Fog tile of which is an R2 read.
// TILES_PER_MINUTE overrides it, for a load test's target.
const defaultTilesPerMinute = 1200

// syncRequestsPerHour bounds `POST /v2/sync/tracks` per account. A batch carries up to
// maxSyncBatchTracks, so a first sync of a long Health Connect history still brings in
// thousands an hour; the upload limit (defaultUploadsPerHour) doesn't reach this path.
const syncRequestsPerHour = 60

// syncTracksPerHour bounds the tracks `POST /v2/sync/tracks` takes from one account
// in an hour, beside syncRequestsPerHour's count of requests: at 100 a batch, that one alone
// would take 6,000 an hour. A phone lists three months of Health Connect sessions and its own
// recordings, a few hundred at most, so this only slows an account syncing, deleting and
// syncing again, which costs a render each time and stores nothing (IMPLEMENTATION.md §5.7).
const syncTracksPerHour = 1000

// googleNoncesPerHour bounds `POST /v2/auth/google/nonce` per address: it needs no session and
// stores a row each time, and a person asks for one per Google sign-in.
const googleNoncesPerHour = 30

// defaultSignupsPerHour bounds the accounts one address creates with an email and password in
// an hour. Each sends a verification email to whatever address was typed, and every
// per-account limit counts one account. Only an account created counts, so a mistyped
// password or a taken address costs nothing; Google, Facebook and Apple sign-in, whose
// providers gate account creation themselves, aren't counted. SIGNUPS_PER_HOUR overrides it, for a load
// test creating its accounts.
const defaultSignupsPerHour = 5

// routePointsPerHour bounds `GET /v2/tracks/{id}/route-points` per account: each request
// reads an original upload from object storage and parses it, and a person opens the track
// editor a few times an hour at most.
const routePointsPerHour = 120

// gpxDownloadsPerHour bounds `GET /v2/tracks/gpx` and `GET /v2/plans/{id}/gpx` together, per account: each request parses up to
// maxGPXPoints of originals, and a person downloads a handful of times in a sitting.
const gpxDownloadsPerHour = 60

// statsCardsPerHour bounds `POST /v2/tracks/stats-card` per account. A client asks again
// after each pause in changing the frame's size, theme or checked set, a few dozen times in one
// export at most; each is a query and a PNG drawn in memory.
const statsCardsPerHour = 600

// trackInfosPerHour bounds `POST /v2/tracks/info` per account. A person opens Info a few times
// a minute at most; each reads up to 10,000 rows.
const trackInfosPerHour = 600

// rateKey is who a per-account limit counts a request against: the account, or for the demo
// account, which every visitor shares (DemoCustomerUserID), the visitor's address, so one
// heavy visitor doesn't use up everyone else's demo.
func rateKey(info authInfo, ip string) string {
	if info.isDemo {
		return "ip:" + ip
	}
	return info.userID
}

// limited reports whether l refuses r, answering the 429 itself when it does, with msgKey's
// message naming the limit as {max}.
func limited(w http.ResponseWriter, r *http.Request, l *fixedWindowLimiter, msgKey string) bool {
	if l.allow(rateKey(authInfoFromContext(r.Context()), rateLimitAddress(r))) {
		return false
	}
	httpErrorT(w, r, http.StatusTooManyRequests, msgKey, "max", l.limit)
	return true
}

// tile registers one /tiles/v1 layer: signed in and verified, and inside the account's tile
// limit. A refused tile is only a gap the map fills on its next pan, so it carries a
// Retry-After rather than a message anyone sees.
func (s *Server) tile(path string, h http.HandlerFunc) {
	s.mux.HandleFunc(tileRoute("GET", path), s.requireVerified(func(w http.ResponseWriter, r *http.Request) {
		if !s.tileLimiter.allow(rateKey(authInfoFromContext(r.Context()), rateLimitAddress(r))) {
			w.Header().Set("Retry-After", "60")
			httpErrorT(w, r, http.StatusTooManyRequests, "error.tile_rate_limit")
			return
		}
		h(w, r)
	}))
}

// SetSignupsPerHour replaces the per-address signup limit (defaultSignupsPerHour), starting
// every address's count afresh.
func (s *Server) SetSignupsPerHour(n int) {
	s.signupLimiter = newFixedWindowLimiter(n, time.Hour)
}

// SetTilesPerMinute replaces the per-account tile limit (defaultTilesPerMinute), starting
// every account's count afresh.
func (s *Server) SetTilesPerMinute(n int) {
	s.tileLimiter = newFixedWindowLimiter(n, time.Minute)
}

type fixedWindowLimiter struct {
	mu        sync.Mutex
	limit     int
	window    time.Duration
	counts    map[string]*windowCount
	lastSweep time.Time
}

type windowCount struct {
	count      int
	windowFrom time.Time
}

func newFixedWindowLimiter(limit int, window time.Duration) *fixedWindowLimiter {
	return &fixedWindowLimiter{limit: limit, window: window, counts: make(map[string]*windowCount)}
}

// allow counts one request against key and reports whether it is within the limit.
func (l *fixedWindowLimiter) allow(key string) bool {
	if rateLimitsOff.Load() {
		return true
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	c := l.current(key)
	if c.count >= l.limit {
		return false
	}
	c.count++
	return true
}

// full reports whether key's window has no room left, counting nothing: a cheap refusal before
// slow work whose own allow comes after it.
func (l *fixedWindowLimiter) full(key string) bool {
	if rateLimitsOff.Load() {
		return false
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.current(key).count >= l.limit
}

// allowN is allow for n at once: it counts all n and reports true when they fit in what's left
// of key's window, and counts nothing and reports false when they don't.
func (l *fixedWindowLimiter) allowN(key string, n int) bool {
	if rateLimitsOff.Load() {
		return true
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	c := l.current(key)
	if c.count+n > l.limit {
		return false
	}
	c.count += n
	return true
}

// refund takes back one count allow made, for an attempt that turned out not to be what the
// limit counts (a sign-in that succeeded, a signup that made no account).
func (l *fixedWindowLimiter) refund(key string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if c := l.current(key); c.count > 0 {
		c.count--
	}
}

// current is key's count in its live window, starting a fresh one if it has none or its window
// has passed. Stale entries are swept at most once a window, so the map stays bounded by recent
// callers without every call walking it: the tiles limiter is hit by every tile of every
// account, under this one lock. The caller holds mu.
func (l *fixedWindowLimiter) current(key string) *windowCount {
	now := time.Now()
	if now.Sub(l.lastSweep) > l.window {
		for k, c := range l.counts {
			if now.Sub(c.windowFrom) > l.window {
				delete(l.counts, k)
			}
		}
		l.lastSweep = now
	}
	c, ok := l.counts[key]
	if !ok || now.Sub(c.windowFrom) > l.window {
		c = &windowCount{windowFrom: now}
		l.counts[key] = c
	}
	return c
}

// rateLimitAddress is the caller a per-address limit counts (rateLimitKey of clientIP).
func rateLimitAddress(r *http.Request) string {
	return rateLimitKey(clientIP(r))
}

// rateLimitKey is the key a per-address limit counts ip under: an IPv4 address as it is, an
// IPv6 one as its /64, the block one connection is usually given, so stepping through
// addresses inside it doesn't start a fresh count. An IPv4-mapped IPv6 address counts as its
// IPv4 address; anything unparsable is its own key.
func rateLimitKey(ip string) string {
	addr, err := netip.ParseAddr(ip)
	if err != nil {
		return ip
	}
	addr = addr.Unmap().WithZone("")
	if addr.Is4() {
		return addr.String()
	}
	block, err := addr.Prefix(64)
	if err != nil {
		return ip
	}
	return block.String()
}

// clientIP is the caller's address, which rateLimitAddress turns into a limit's key. In
// production every request arrives through Caddy (apps/web/docker/Caddyfile; api publishes no
// port), so RemoteAddr is Caddy's container address for every visitor, and a limit keyed on it
// would be one limit shared by the whole site. Caddy, trusting no proxy ahead of it, discards
// any X-Forwarded-For a client sends and sets its own, the address it was connected from; the
// last entry is taken, so a proxy that appends instead would still be read correctly. The
// header is believed only from a private or loopback peer — the proxy on the container
// network; a caller reaching this server directly gets its own RemoteAddr and can't claim a
// different one.
func clientIP(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	peer := net.ParseIP(host)
	if peer == nil || !(peer.IsPrivate() || peer.IsLoopback()) {
		return host
	}
	values := r.Header.Values("X-Forwarded-For")
	if len(values) == 0 {
		return host
	}
	last := values[len(values)-1]
	if i := strings.LastIndex(last, ","); i >= 0 {
		last = last[i+1:]
	}
	if ip := net.ParseIP(strings.TrimSpace(last)); ip != nil {
		return ip.String()
	}
	return host
}
