// Package pathserver finds the way along mapped paths between two points, for drawing a track
// (docs/SPEC.md FR-5.13, IMPLEMENTATION.md §4.38). BRouter, in its own container on our own copy
// of its map data, does the routing; this package says which kinds of path it offers, keeps it to the requests
// it can hold, and turns away an answer that starts or ends somewhere else.
package pathserver

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"math"
	"net/http"
	"net/url"
	"slices"
	"strings"
	"sync"
	"time"

	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
)

const (
	// longLegKm is the straight line past which a leg takes the long slot: BRouter's time grows
	// with it, and two long drives at once would hold every slot for as long as they take.
	longLegKm = 30
	// minSnapM and maxSnapM bound how far from a point asked for its path may start or end; the
	// caller says how far in between, since a click on a map of a whole county is a few pixels,
	// and hundreds of meters, off the road meant. BRouter looks for the nearest way up to 60 km
	// off, so a point in a lake is answered with a street on its shore.
	minSnapM = 250
	maxSnapM = 1500
	// slots is how many legs BRouter works on at once, one under its MAXTHREADS in both compose
	// files. At that number it stops the oldest unfinished, so the rest wait here; the one to
	// spare is for a leg it has answered and not yet counted as finished.
	slots = 2
	// slotWait is how long a leg waits for its turn.
	slotWait = 5 * time.Second
	// requestTimeout is over BRouter's own maxRunningTime (20 s), so a leg that takes too long
	// ends there and its slot isn't handed on while its thread still runs.
	requestTimeout = 22 * time.Second
)

// Point is a position in degrees.
type Point struct {
	Lat float64
	Lon float64
}

// Result says how a leg was answered.
type Result string

const (
	Found Result = "found"
	// NoPath is no mapped path joining the two points.
	NoPath Result = "no_path"
	// Unavailable is the path server off, busy or failing: asking again later may find one.
	Unavailable Result = "unavailable"
)

// Service asks one BRouter.
type Service struct {
	baseURL string
	client  *http.Client
	log     *slog.Logger
	slots   chan struct{}
	// demoSlots keeps the demo's visitors together to one slot: they are told apart by address,
	// and a script can hold many.
	demoSlots chan struct{}
	// longSlot is the one that legs over longLegKm take turns at, leaving the other to short ones.
	longSlot chan struct{}
	// turns holds each caller to one leg at a time, so none takes every slot.
	turns    callerTurns
	slotWait time.Duration
}

// Caller is who a leg is for.
type Caller struct {
	// Key tells callers apart: an account, or a demo visitor's address.
	Key  string
	Demo bool
}

// New is a Service on the BRouter at baseURL, or one that answers Unavailable when it is empty.
func New(baseURL string, log *slog.Logger) *Service {
	return &Service{
		baseURL:   baseURL,
		client:    &http.Client{Timeout: requestTimeout},
		log:       log,
		slots:     make(chan struct{}, slots),
		demoSlots: make(chan struct{}, 1),
		longSlot:  make(chan struct{}, 1),
		turns:     callerTurns{turns: map[string]*turn{}},
		slotWait:  slotWait,
	}
}

// Kind is a kind of path a leg can follow. It is the drawing's own choice, apart from the track's
// type: a walk can go along a road.
type Kind struct {
	// ID is what a client sends; its name is the message "path_kind.<ID>".
	ID string
	// MaxLegKm is the longest leg in a straight line. A drive keeps to main roads, which BRouter
	// finds fast from afar: on one laptop CPU 225 km took about 1 s and 495 km 4 s, while 60 km
	// on foot or by bike took over 2.
	MaxLegKm int
	// profile is the BRouter profile that looks for it.
	profile string
}

// Kinds are the kinds on offer, the one Draw starts with first. Of BRouter's bike profiles
// "trekking" keeps most to bike paths: "gravel" and "fastbike" leave them for shorter roads.
var Kinds = []Kind{
	{ID: "trails", MaxLegKm: 30, profile: "hiking-mountain"},
	{ID: "bike", MaxLegKm: 30, profile: "trekking"},
	{ID: "roads", MaxLegKm: 200, profile: "car-vario"},
}

// KindByID is the kind a client named, and false for none.
func KindByID(id string) (Kind, bool) {
	i := slices.IndexFunc(Kinds, func(k Kind) bool { return k.ID == id })
	if i < 0 {
		return Kind{}, false
	}
	return Kinds[i], true
}

// TooLong reports whether the leg is over the kind's MaxLegKm.
func (k Kind) TooLong(from, to Point) bool {
	return meters(from, to) > float64(k.MaxLegKm)*1000
}

// Leg is the path from one point to the other of kind for caller, as [lon, lat] pairs, empty
// unless Found.
func (s *Service) Leg(ctx context.Context, caller Caller, from, to Point, kind Kind, snapM float64) ([][2]float64, Result) {
	if s.baseURL == "" {
		return nil, Unavailable
	}
	// BRouter doesn't route across the antimeridian.
	if math.Abs(from.Lon-to.Lon) > 180 {
		return nil, NoPath
	}
	release, ok := s.acquire(ctx, caller, meters(from, to) > longLegKm*1000)
	if !ok {
		return nil, Unavailable
	}
	defer release()
	// BRouter works on after its caller hangs up, so the slot is held until it answers.
	path, err := s.fetch(context.WithoutCancel(ctx), from, to, kind.profile)
	if errors.Is(err, errTooSlow) {
		s.log.Warn("path server ran out of time on a leg", "err", err)
		return nil, NoPath
	}
	if errors.Is(err, errNoPath) || pastWestEdge(err, from, to) {
		return nil, NoPath
	}
	if err != nil {
		s.log.Error("path server failed", "err", err)
		return nil, Unavailable
	}
	if !joins(path, from, to, snapM) {
		return nil, NoPath
	}
	return path, Found
}

// acquire takes caller's turn, the demo's slot for a demo visitor, the long slot for a long leg, and
// then a slot, waiting up to slotWait for all of them.
func (s *Service) acquire(ctx context.Context, caller Caller, long bool) (release func(), ok bool) {
	ctx, cancel := context.WithTimeout(ctx, s.slotWait)
	defer cancel()
	release, ok = s.turns.take(ctx, caller.Key)
	if !ok {
		return nil, false
	}
	var queues []chan struct{}
	if caller.Demo {
		queues = append(queues, s.demoSlots)
	}
	if long {
		queues = append(queues, s.longSlot)
	}
	queues = append(queues, s.slots)
	for _, q := range queues {
		before := release
		select {
		case q <- struct{}{}:
			release = func() { <-q; before() }
		case <-ctx.Done():
			before()
			return nil, false
		}
	}
	return release, true
}

// callerTurns lets one leg at a time through per caller, keeping only the callers that have one
// now.
type callerTurns struct {
	mu    sync.Mutex
	turns map[string]*turn
}

type turn struct {
	taken chan struct{}
	// legs is how many hold or wait for it.
	legs int
}

func (a *callerTurns) take(ctx context.Context, key string) (done func(), ok bool) {
	a.mu.Lock()
	t := a.turns[key]
	if t == nil {
		t = &turn{taken: make(chan struct{}, 1)}
		a.turns[key] = t
	}
	t.legs++
	a.mu.Unlock()
	leave := func() {
		a.mu.Lock()
		defer a.mu.Unlock()
		if t.legs--; t.legs == 0 {
			delete(a.turns, key)
		}
	}
	select {
	case t.taken <- struct{}{}:
		return func() { <-t.taken; leave() }, true
	case <-ctx.Done():
		leave()
		return nil, false
	}
}

// errNoPath is BRouter finding no way between the points.
var errNoPath = errors.New("no path")

// errTooSlow is BRouter reaching its maxRunningTime. Within a kind's MaxLegKm that is mostly two places no
// road joins, such as an island with a network of its own, which it searches in full: asking again
// would only take another slot for as long.
var errTooSlow = errors.New("search ran out of time")

// noPathMessages are the parts of BRouter's plain-text errors that mean there is no way: no map
// data there (open sea has no file), no way near a point, or two that don't connect. Any other
// error is a failure.
var noPathMessages = []string{"datafile", "not mapped in existing datafile", "island detected", "no track found"}

// pastWestEdge reports whether err is BRouter looking for ways west of -180°, where its grid ends:
// an index error, which means a failure anywhere else.
func pastWestEdge(err error, from, to Point) bool {
	return err != nil && min(from.Lon, to.Lon) < -179 && strings.Contains(err.Error(), "Index -1 out of bounds")
}

// fetch asks BRouter for one leg.
func (s *Service) fetch(ctx context.Context, from, to Point, profile string) ([][2]float64, error) {
	v := url.Values{
		"lonlats":        {fmt.Sprintf("%.6f,%.6f|%.6f,%.6f", from.Lon, from.Lat, to.Lon, to.Lat)},
		"profile":        {profile},
		"alternativeidx": {"0"},
		"format":         {"geojson"},
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, s.baseURL+"/brouter?"+v.Encode(), nil)
	if err != nil {
		return nil, withoutURL(err)
	}
	res, err := s.client.Do(req)
	if err != nil {
		return nil, withoutURL(err)
	}
	defer res.Body.Close()
	body, err := io.ReadAll(io.LimitReader(res.Body, 8<<20))
	if err != nil {
		return nil, err
	}
	if res.StatusCode != http.StatusOK {
		return nil, brouterError(res.StatusCode, string(body))
	}
	// Two points nearest the same spot get an empty line, in JSON that lacks a comma.
	if bytes.Contains(body, []byte(`"track-length": "0"`)) {
		return nil, errNoPath
	}
	return parsePath(body)
}

// brouterError is errNoPath when BRouter's message says so, else the failure it describes.
func brouterError(status int, message string) error {
	message = strings.TrimSpace(message)
	if status == http.StatusBadRequest && !strings.HasPrefix(message, "error reading datafile") {
		for _, m := range noPathMessages {
			if strings.Contains(message, m) {
				return errNoPath
			}
		}
		if strings.HasPrefix(message, "pass") && strings.Contains(message, " timeout after ") {
			return errTooSlow
		}
	}
	if len(message) > 200 {
		message = message[:200]
	}
	return fmt.Errorf("HTTP %d: %s", status, message)
}

// withoutURL is err without the URL a *url.Error quotes, the points with it: the error is
// logged, and only what went wrong may be.
func withoutURL(err error) error {
	if ue, ok := errors.AsType[*url.Error](err); ok {
		return ue.Err
	}
	return err
}

// parsePath reads the line in BRouter's GeoJSON, leaving out its elevations.
func parsePath(body []byte) ([][2]float64, error) {
	var doc struct {
		Features []struct {
			Geometry struct {
				Coordinates [][]float64 `json:"coordinates"`
			} `json:"geometry"`
		} `json:"features"`
	}
	if err := json.Unmarshal(body, &doc); err != nil {
		return nil, fmt.Errorf("answer: %w", err)
	}
	if len(doc.Features) == 0 {
		return nil, errors.New("answer: no route in it")
	}
	coords := doc.Features[0].Geometry.Coordinates
	path := make([][2]float64, 0, len(coords))
	for _, c := range coords {
		if len(c) < 2 {
			return nil, errors.New("answer: a position without two coordinates")
		}
		path = append(path, [2]float64{c[0], c[1]})
	}
	return path, nil
}

// joins reports whether path is a line from near from to near to, each within snapM kept to its
// bounds.
func joins(path [][2]float64, from, to Point, snapM float64) bool {
	if len(path) < 2 {
		return false
	}
	snapM = min(max(snapM, minSnapM), maxSnapM)
	first, last := path[0], path[len(path)-1]
	return meters(from, Point{Lat: first[1], Lon: first[0]}) <= snapM &&
		meters(to, Point{Lat: last[1], Lon: last[0]}) <= snapM
}

func meters(a, b Point) float64 { return ingest.HaversineM(a.Lat, a.Lon, b.Lat, b.Lon) }
