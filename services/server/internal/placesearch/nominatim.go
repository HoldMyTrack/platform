package placesearch

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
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
	}
	if q.View != nil {
		v.Set("viewbox", q.View.String())
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, baseURL+"/search?"+v.Encode(), nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", userAgent)
	res, err := client.Do(req)
	if err != nil {
		// A *url.Error quotes the request's URL, the search text with it, and this error is
		// logged: keep only what went wrong.
		if ue, ok := errors.AsType[*url.Error](err); ok {
			err = ue.Err
		}
		return nil, fmt.Errorf("nominatim: %w", err)
	}
	defer res.Body.Close()
	body, err := io.ReadAll(io.LimitReader(res.Body, 1<<20))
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

type nominatimPlace struct {
	Lat         string   `json:"lat"`
	Lon         string   `json:"lon"`
	BoundingBox []string `json:"boundingbox"`
	DisplayName string   `json:"display_name"`
	Name        string   `json:"name"`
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
