package placesearch

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"unicode"
)

// errRefused is Nominatim turning the service away: blocked (403), over its rate (429), or
// over its bandwidth (509).
var errRefused = errors.New("refused")

// fetch asks Nominatim's /search for q, in q's language and biased to q's view without being
// bounded by it.
func fetch(ctx context.Context, client *http.Client, baseURL, userAgent string, q Query) ([]Place, error) {
	v := url.Values{
		"q":               {q.Text},
		"format":          {"jsonv2"},
		"limit":           {strconv.Itoa(MaxResults)},
		"accept-language": {q.Lang},
		// The outline, simplified to 0.1°, only to box a place across the antimeridian
		// (shiftedBox): Nominatim's own box for one runs from -180 to 180.
		"polygon_geojson":   {"1"},
		"polygon_threshold": {"0.1"},
	}
	if q.View != nil {
		v.Set("viewbox", q.View.String())
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, baseURL+"/search?"+v.Encode(), nil)
	if err != nil {
		return nil, fmt.Errorf("nominatim: %w", withoutURL(err))
	}
	req.Header.Set("User-Agent", userAgent)
	res, err := client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("nominatim: %w", withoutURL(err))
	}
	defer res.Body.Close()
	body, err := io.ReadAll(io.LimitReader(res.Body, 4<<20))
	if err != nil {
		return nil, fmt.Errorf("nominatim: %w", err)
	}
	switch res.StatusCode {
	case http.StatusOK:
	case http.StatusForbidden, http.StatusTooManyRequests, 509:
		return nil, fmt.Errorf("nominatim: HTTP %d: %w", res.StatusCode, errRefused)
	default:
		return nil, fmt.Errorf("nominatim: HTTP %d", res.StatusCode)
	}
	return parseNominatim(body)
}

// withoutURL is err without the URL a *url.Error quotes, the search text with it: the error is
// logged, and only what went wrong may be.
func withoutURL(err error) error {
	if ue, ok := errors.AsType[*url.Error](err); ok {
		return ue.Err
	}
	return err
}

type nominatimPlace struct {
	Lat         string          `json:"lat"`
	Lon         string          `json:"lon"`
	BoundingBox []string        `json:"boundingbox"`
	DisplayName string          `json:"display_name"`
	Name        string          `json:"name"`
	GeoJSON     json.RawMessage `json:"geojson"`
}

// parseNominatim reads a jsonv2 answer, leaving out any place whose position doesn't parse.
func parseNominatim(body []byte) ([]Place, error) {
	var raw []nominatimPlace
	if err := json.Unmarshal(body, &raw); err != nil {
		return nil, fmt.Errorf("nominatim: %w", err)
	}
	places := make([]Place, 0, len(raw))
	for _, p := range raw {
		lat, err1 := strconv.ParseFloat(p.Lat, 64)
		lon, err2 := strconv.ParseFloat(p.Lon, 64)
		if err1 != nil || err2 != nil {
			continue
		}
		bbox := [4]float64{lon, lat, lon, lat}
		if len(p.BoundingBox) == 4 {
			// Nominatim's order is south, north, west, east.
			var b [4]float64
			ok := true
			for i, s := range p.BoundingBox {
				v, err := strconv.ParseFloat(s, 64)
				if err != nil {
					ok = false
					break
				}
				b[i] = v
			}
			if ok {
				bbox = [4]float64{b[2], b[0], b[3], b[1]}
			}
			if bbox[2]-bbox[0] >= 359 {
				if shifted, ok := shiftedBox(p.GeoJSON); ok {
					bbox[0], bbox[2] = shifted[0], shifted[1]
				}
			}
		}
		name, detail := splitDisplayName(p.Name, p.DisplayName)
		places = append(places, Place{Name: name, Detail: detail, Lat: lat, Lon: lon, BBox: bbox})
	}
	return places, nil
}

// splitDisplayName divides Nominatim's display name, its parts joined by ", ", into the place's
// name and the rest. An address has no name, so its first part stands in, joined to the next
// when it is only a house number ("12", "Main Street" is "12 Main Street").
func splitDisplayName(name, display string) (string, string) {
	parts := strings.Split(display, ", ")
	if name != "" && parts[0] == name {
		return name, strings.Join(parts[1:], ", ")
	}
	if name != "" {
		return name, display
	}
	n := 1
	if len(parts) > 1 && !strings.ContainsFunc(parts[0], unicode.IsLetter) {
		n = 2
	}
	return strings.Join(parts[:n], " "), strings.Join(parts[n:], ", ")
}

// shiftedBox is the west and east of a place across the antimeridian, from its GeoJSON outline:
// the box of the outline shifted to longitudes 0 to 360, brought back to -180 to 180 so west is
// greater than east. It reports false when that box is no narrower, as for an outline around
// the whole world, or when there is no outline.
func shiftedBox(geojson json.RawMessage) ([2]float64, bool) {
	var g struct {
		Coordinates any `json:"coordinates"`
	}
	if len(geojson) == 0 || json.Unmarshal(geojson, &g) != nil {
		return [2]float64{}, false
	}
	west, east := math.Inf(1), math.Inf(-1)
	var walk func(any)
	walk = func(v any) {
		a, ok := v.([]any)
		if !ok {
			return
		}
		if len(a) >= 2 {
			if lon, ok := a[0].(float64); ok {
				if lon < 0 {
					lon += 360
				}
				west, east = math.Min(west, lon), math.Max(east, lon)
				return
			}
		}
		for _, c := range a {
			walk(c)
		}
	}
	walk(g.Coordinates)
	if math.IsInf(west, 0) || east-west >= 359 {
		return [2]float64{}, false
	}
	return [2]float64{wrapLon(west), wrapLon(east)}, true
}
