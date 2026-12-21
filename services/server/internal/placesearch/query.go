package placesearch

import (
	"errors"
	"fmt"
	"math"
	"strconv"
	"strings"
	"unicode"
	"unicode/utf8"
)

// MaxTextLen is the longest search text, in characters: a full postal address fits.
const MaxTextLen = 200

// viewSteps is how many steps ParseView rounds a degree of view to: a hundredth is about 1 km
// of latitude, so Nominatim never learns the view more exactly, and nearby views share a cache
// entry.
const viewSteps = 100

// Normalize trims text and collapses its runs of whitespace, reporting false for text that is
// empty, longer than MaxTextLen, not UTF-8, or holding a control character, which no name has
// and Postgres refuses (NUL) in a text parameter.
func Normalize(text string) (string, bool) {
	if !utf8.ValidString(text) {
		return "", false
	}
	t := strings.Join(strings.Fields(text), " ")
	if t == "" || utf8.RuneCountInString(t) > MaxTextLen || strings.ContainsFunc(t, unicode.IsControl) {
		return "", false
	}
	return t, true
}

// MaxViewKm is the widest and tallest view sent, the width taken at the view's middle latitude.
// Nominatim favours places in a larger viewbox to the point of dropping those outside it, so
// over a region or a country, Lisbon in Portugal or Hanoi would go unfound. A limit in degrees
// would shrink toward the poles with the degrees of longitude.
const MaxViewKm = 50

// kmPerDegree is a degree of latitude, and of longitude at the equator.
const kmPerDegree = 111.2

// BBox is west, south, east, north, in degrees, west less than east.
type BBox [4]float64

// ParseView reads a view as "west,south,east,north" and rounds it outward to a viewSteps step.
// Longitudes may run past ±180, as a map's bounds do after panning around the world. Empty is
// no view, and so is a view wider or taller than MaxViewKm, one with no height or width, as a
// map not yet laid out has, and one across the antimeridian (west greater than east, or past
// ±180 once wrapped): Nominatim takes a viewbox's corners in either order, so it would favour
// everywhere outside the view.
func ParseView(s string) (*BBox, error) {
	if s == "" {
		return nil, nil
	}
	parts := strings.Split(s, ",")
	if len(parts) != 4 {
		return nil, errors.New("view needs west,south,east,north")
	}
	var b BBox
	for i, p := range parts {
		v, err := strconv.ParseFloat(strings.TrimSpace(p), 64)
		if err != nil || math.IsNaN(v) || math.IsInf(v, 0) {
			return nil, fmt.Errorf("view %q isn't a number", p)
		}
		b[i] = v
	}
	w, south, e, n := b[0], b[1], b[2], b[3]
	if south < -90 || n > 90 || south > n || math.Abs(w) > 1e6 || math.Abs(e) > 1e6 {
		return nil, errors.New("view out of range")
	}
	if south == n || e <= w || e-w >= 360 {
		return nil, nil
	}
	midLat := (south + n) / 2 * math.Pi / 180
	if (n-south)*kmPerDegree > MaxViewKm || (e-w)*kmPerDegree*math.Cos(midLat) > MaxViewKm {
		return nil, nil
	}
	span := e - w
	w = math.Mod(math.Mod(w+180, 360)+360, 360) - 180
	if e = w + span; e > 180 {
		return nil, nil
	}
	r := BBox{
		math.Max(-180, floorTo(w)), math.Max(-90, floorTo(south)),
		math.Min(180, ceilTo(e)), math.Min(90, ceilTo(n)),
	}
	return &r, nil
}

// floorTo and ceilTo round to a step, first dropping the float error a wrap leaves (13.4 as
// 13.400000000000034), which would otherwise widen the view by a whole step.
func floorTo(v float64) float64 { return math.Floor(steps(v)) / viewSteps }
func ceilTo(v float64) float64  { return math.Ceil(steps(v)) / viewSteps }
func steps(v float64) float64   { return math.Round(v*viewSteps*1e6) / 1e6 }

// cacheKey is what makes two searches the same: the text, any case, its language and its view.
func cacheKey(q Query) string {
	view := ""
	if q.View != nil {
		view = q.View.String()
	}
	return strings.ToLower(q.Text) + "\x00" + q.Lang + "\x00" + view
}

// String is the box as Nominatim's viewbox takes it: two opposite corners, x then y.
func (b BBox) String() string {
	f := func(v float64) string { return strconv.FormatFloat(v, 'f', -1, 64) }
	return f(b[0]) + "," + f(b[1]) + "," + f(b[2]) + "," + f(b[3])
}
