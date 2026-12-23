// Package pathserver finds the way along mapped paths between two points, for drawing a track
// (docs/SPEC.md FR-5.13, IMPLEMENTATION.md §4.38). BRouter, in its own container on our own copy
// of its map data, does the routing; this package picks its profile, keeps it to the requests
// it can hold, and turns away an answer that starts or ends somewhere else.
package pathserver

import (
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
	"time"
	"unicode"

	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
	"github.com/HoldMyTrack/platform/services/server/internal/tracktype"
)

const (
	// MaxLegKm is the longest leg in a straight line: BRouter's time grows with it, to about 4 s
	// at 45 km with two at once on one CPU.
	MaxLegKm = 50
	// maxSnapM is how far from a point asked for its path may start or end. BRouter looks for the
	// nearest way up to 60 km off, so a point in a lake is answered with a street on its shore.
	maxSnapM = 250
	// slots is how many legs BRouter works on at once, its MAXTHREADS in both compose files. One
	// more and it stops the oldest unfinished, so the rest wait here.
	slots = 2
	// slotWait is how long a leg waits for its turn.
	slotWait = 5 * time.Second
	// requestTimeout is over BRouter's own maxRunningTime (10 s), so a leg that takes too long
	// ends there and its slot isn't handed on while its thread still runs.
	requestTimeout = 12 * time.Second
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
	// demoSlots keeps the demo to one slot: its limit counts per address, so a script holding
	// many addresses could otherwise take every slot.
	demoSlots chan struct{}
	slotWait  time.Duration
}

// New is a Service on the BRouter at baseURL, or one that answers Unavailable when it is empty.
func New(baseURL string, log *slog.Logger) *Service {
	return &Service{
		baseURL:   baseURL,
		client:    &http.Client{Timeout: requestTimeout},
		log:       log,
		slots:     make(chan struct{}, slots),
		demoSlots: make(chan struct{}, 1),
		slotWait:  slotWait,
	}
}

// The types that move on rails, cables, water, snow, ice or in the air follow no path or road.
// Types are free text and often run together ("AlpineSki"), so a word that means one of these
// wherever it stands is a stem; one that also sits inside other words ("ice" in "service",
// "surf" in "mixed_surface") counts only whole; and one that can name where a walk or ride goes
// ("rail" in "rail_trail_ride") only when no word of onPathStems is there too.
var (
	offPathStems = []string{
		"paddl", "kayak", "canoe", "sail", "swim", "diving", "scuba", "snorkel", "surfing", "windsurf", "kitesurf",
		"kiteboard", "wakeboard", "whitewater", "watersport", "boating", "skiing", "skitour", "snowboard", "snowmobil",
		"snowsport", "iceskat", "glid", "flying", "wingsuit", "wingfoil", "helicopter", "aircraft", "airplane", "balloon",
		"subway", "monorail", "funicular",
	}
	offPathWords = []string{
		"surf", "sup", "dive", "raft", "rafting", "rowing", "rower", "indoorrowing", "motorboat", "speedboat", "apnea",
		"kite", "kiting", "sled", "sledding", "sledging", "tobogganing", "luge", "jumpmaster", "drone", "cable", "gondola",
	}
	placeWords  = []string{"rail", "railway", "train", "tram", "metro", "ferry", "boat", "water", "snow", "ice", "plane", "flight", "fly"}
	onPathStems = []string{"walk", "hik", "trail", "trek", "run", "jog", "cycl", "bik"}
)

// Profile is the BRouter profile a track type's legs follow: a car's roads, a bus's too, a
// bike's for anything on wheels, and the paths open on foot for the rest, an untyped track
// among them. It is empty for a type that follows none (offPath), which comes before the kind,
// since "motor_boating" and "cable_car" carry a car's words.
func Profile(trackType string) string {
	t := strings.ToLower(trackType)
	words := strings.FieldsFunc(t, func(r rune) bool { return !unicode.IsLetter(r) && !unicode.IsDigit(r) })
	if offPath(t, words) {
		return ""
	}
	switch tracktype.KindOf(trackType) {
	case tracktype.Motor:
		return "car-vario"
	case tracktype.Wheels, tracktype.Solowheel, tracktype.EScooter:
		return "trekking"
	}
	if slices.Contains(words, "bus") {
		return "car-vario"
	}
	return "hiking-mountain"
}

// offPath reports whether the type t, in lower case and split into words, follows no path.
func offPath(t string, words []string) bool {
	in := func(stem string) bool { return strings.Contains(t, stem) }
	whole := func(w string) bool { return slices.Contains(words, w) }
	switch {
	case in("roller"): // roller skiing is on wheels
		return false
	case slices.ContainsFunc(offPathStems, in), slices.ContainsFunc(offPathWords, whole),
		slices.ContainsFunc(words, func(w string) bool { return strings.HasSuffix(w, "ski") }):
		return true
	default:
		return slices.ContainsFunc(placeWords, whole) && !slices.ContainsFunc(onPathStems, in)
	}
}

// TooLong reports whether the leg is over MaxLegKm, which binds only a type with a Profile.
func TooLong(from, to Point, trackType string) bool {
	return Profile(trackType) != "" && meters(from, to) > MaxLegKm*1000
}

// Leg is the path from one point to the other for trackType, as [lon, lat] pairs, empty unless
// Found.
func (s *Service) Leg(ctx context.Context, from, to Point, trackType string, demo bool) ([][2]float64, Result) {
	profile := Profile(trackType)
	if profile == "" {
		return nil, NoPath
	}
	if s.baseURL == "" {
		return nil, Unavailable
	}
	// BRouter doesn't route across the antimeridian.
	if math.Abs(from.Lon-to.Lon) > 180 {
		return nil, NoPath
	}
	release, ok := s.acquire(ctx, demo)
	if !ok {
		return nil, Unavailable
	}
	defer release()
	// BRouter works on after its caller hangs up, so the slot is held until it answers.
	path, err := s.fetch(context.WithoutCancel(ctx), from, to, profile)
	if errors.Is(err, errNoPath) {
		return nil, NoPath
	}
	if err != nil {
		s.log.Error("path server failed", "err", err)
		return nil, Unavailable
	}
	if !joins(path, from, to) {
		return nil, NoPath
	}
	return path, Found
}

// acquire takes a slot, the demo's own first, waiting up to slotWait for both.
func (s *Service) acquire(ctx context.Context, demo bool) (release func(), ok bool) {
	ctx, cancel := context.WithTimeout(ctx, s.slotWait)
	defer cancel()
	if demo {
		select {
		case s.demoSlots <- struct{}{}:
		case <-ctx.Done():
			return nil, false
		}
	}
	select {
	case s.slots <- struct{}{}:
		return func() {
			<-s.slots
			if demo {
				<-s.demoSlots
			}
		}, true
	case <-ctx.Done():
		if demo {
			<-s.demoSlots
		}
		return nil, false
	}
}

// errNoPath is BRouter finding no way between the points.
var errNoPath = errors.New("no path")

// noPathMessages are the parts of BRouter's plain-text errors that mean there is no way: no map
// data there (open sea has no file), no way near a point, or two that don't connect. Any other
// error is a failure.
var noPathMessages = []string{"datafile", "not mapped in existing datafile", "island detected", "no track found"}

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

// joins reports whether path is a line from near from to near to.
func joins(path [][2]float64, from, to Point) bool {
	if len(path) < 2 {
		return false
	}
	first, last := path[0], path[len(path)-1]
	return meters(from, Point{Lat: first[1], Lon: first[0]}) <= maxSnapM &&
		meters(to, Point{Lat: last[1], Lon: last[0]}) <= maxSnapM
}

func meters(a, b Point) float64 { return ingest.HaversineM(a.Lat, a.Lon, b.Lat, b.Lon) }
