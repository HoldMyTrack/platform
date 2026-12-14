package parse

import (
	"cmp"
	"encoding/xml"
	"fmt"
	"io"
	"slices"
	"strconv"
	"strings"
	"time"
)

// ParseGPX streams trkpt elements with a token-based decoder rather than xml.Unmarshal into
// a whole-document struct, so a large track never lives in memory as a parsed DOM either.
//
// The points are the track's, in time order, because ClipEnds trims Private locations from
// whichever points come first and last:
//   - A <wpt> is a place marked along the way, not part of the recorded line, so it is never
//     a point; read as one, a waypoint written ahead of the <trk> (where the schema puts it)
//     became the track's start and the real start went unclipped.
//   - Route points (<rtept>) are used only for a file with no track points at all.
//   - Each <trkseg> (or <rte>) is kept whole, and segments are put in order of their first
//     timestamp: a file listing the return leg before the outbound one would otherwise have
//     its start in the middle, where no clip reaches. Each segment after the first starts a
//     stretch (Point.Break): GPX starts a new one where recording stopped.
//   - A point whose lat or lon is missing or unreadable is skipped, not read as 0.
//
// Name and Description are the first <trk>'s that has one (the <rte>'s for a file read from
// its route points), else the file's <metadata>'s, the name on one line, cut to MaxNameLen
// and MaxDescriptionLen. Ingest stores them only when it inserts the track, so a re-parse of
// the original never overwrites what the person typed.
func ParseGPX(r io.Reader) (Track, error) { return parseGPX(r, 0) }

// parseGPX is ParseGPX refusing a file past maxPoints positioned points, 0 for no cap.
func parseGPX(r io.Reader, maxPoints int) (Track, error) {
	var total int // points of either kind kept so far, against maxPoints
	dec := xml.NewDecoder(r)
	act := Track{TrackType: "unknown"}

	var trkSegs, rteSegs [][]Point
	var cur *Point
	var curKind string  // "trkpt" or "rtept"
	var curValid bool   // cur had both a readable lat and lon
	var curField string // which child element of the current trkpt we're inside, if any
	var inType bool     // inside a <trk>'s or <rte>'s own <type>
	var open []string   // the elements the decoder is inside, innermost last
	// The text of a <name> or <desc> being read, at most maxTextBytes of it, and whose: "trk",
	// "rte" or "metadata".
	var text *strings.Builder
	var textOwner string
	names, descs := map[string]string{}, map[string]string{}

	for {
		tok, err := dec.Token()
		if err == io.EOF {
			break
		}
		if err != nil {
			return Track{}, fmt.Errorf("parse gpx: %w", err)
		}

		switch t := tok.(type) {
		case xml.StartElement:
			parent := ""
			if len(open) > 0 {
				parent = open[len(open)-1]
			}
			open = append(open, t.Name.Local)
			switch t.Name.Local {
			case "trkseg":
				trkSegs = append(trkSegs, nil)
			case "rte":
				rteSegs = append(rteSegs, nil)
			case "trkpt", "rtept":
				p := Point{}
				haveLat, haveLon := false, false
				for _, a := range t.Attr {
					var err error
					switch a.Name.Local {
					case "lat":
						p.Lat, err = strconv.ParseFloat(a.Value, 64)
						haveLat = err == nil
					case "lon":
						p.Lon, err = strconv.ParseFloat(a.Value, 64)
						haveLon = err == nil
					}
				}
				cur, curKind, curValid = &p, t.Name.Local, haveLat && haveLon
			case "ele", "time":
				// The decoder strips namespace prefixes (Name.Local), so no prefix matching
				// is needed. Extensions such as gpxtpx:hr are skipped: HoldMyTrack keeps no
				// heart rate (VISION.md §1.1).
				if cur != nil {
					curField = t.Name.Local
				}
			case "type":
				// The optional GPX track type ("Hiking", "Running", ...) — IMPLEMENTATION.md
				// §4.7: track_type is whatever the source reports, not a controlled
				// vocabulary. Only a <trk>'s or <rte>'s own: a <wpt> has a <type> too
				// ("Summit"), and extension schemas add per-point ones.
				inType = parent == "trk" || parent == "rte"
			case "name", "desc":
				if parent == "trk" || parent == "rte" || parent == "metadata" {
					text, textOwner = &strings.Builder{}, parent
				}
			}
		case xml.CharData:
			if text != nil {
				text.Write(t[:min(len(t), maxTextBytes-text.Len())])
				continue
			}
			if inType {
				if v := strings.TrimSpace(string(t)); v != "" {
					act.TrackType = strings.ToLower(v)
				}
				continue
			}
			if cur == nil || curField == "" {
				continue
			}
			text := string(t)
			switch curField {
			case "ele":
				if v, err := strconv.ParseFloat(strings.TrimSpace(text), 32); err == nil {
					f := float32(v)
					cur.Elevation = &f
				}
			case "time":
				if ts, ok := parseTime(text); ok {
					cur.Time = ts
				}
			}
		case xml.EndElement:
			if len(open) > 0 {
				open = open[:len(open)-1]
			}
			switch t.Name.Local {
			case "ele", "time":
				curField = ""
			case "type":
				inType = false
			case "name", "desc":
				if text != nil {
					found := names
					if t.Name.Local == "desc" {
						found = descs
					}
					// The first of its owner's kind with text counts: a second <trk> doesn't
					// rename the track.
					// The cap at maxTextBytes may have split a character; its bytes go.
					if v := strings.TrimSpace(strings.ToValidUTF8(text.String(), "")); v != "" && found[textOwner] == "" {
						found[textOwner] = v
					}
					text = nil
				}
			case "trkpt", "rtept":
				if cur != nil && curValid {
					segs := &trkSegs
					if curKind == "rtept" {
						segs = &rteSegs
					}
					// A point outside any <trkseg>/<rte> (not valid GPX, but cheap to accept)
					// starts a segment of its own.
					if len(*segs) == 0 {
						*segs = append(*segs, nil)
					}
					if total++; maxPoints > 0 && total > maxPoints {
						return Track{}, ErrTooManyPoints
					}
					last := len(*segs) - 1
					(*segs)[last] = append((*segs)[last], *cur)
				}
				cur = nil
			}
		}
	}

	segs, owner := trkSegs, "trk"
	if countPoints(segs) == 0 {
		segs, owner = rteSegs, "rte"
	}
	act.Name = cutRunes(strings.Join(strings.Fields(cmp.Or(names[owner], names["metadata"])), " "), MaxNameLen)
	act.Description = cutRunes(cmp.Or(descs[owner], descs["metadata"]), MaxDescriptionLen)
	act.Points = inTimeOrder(segs)
	if len(act.Points) == 0 {
		return Track{}, fmt.Errorf("parse gpx: %w", ErrNoPoints)
	}
	return act, nil
}

// maxTextBytes bounds the text of a <name> or <desc> read before it is cut to MaxNameLen or
// MaxDescriptionLen runes: room for the longest description in 4-byte runes with as much
// whitespace again, and far less than a 16 MiB file of one name would cost.
const maxTextBytes = 2 * MaxDescriptionLen * 4

// cutRunes is s cut to at most n runes, without the whitespace the cut leaves at its end.
func cutRunes(s string, n int) string {
	if r := []rune(s); len(r) > n {
		return strings.TrimSpace(string(r[:n]))
	}
	return s
}

func countPoints(segs [][]Point) int {
	n := 0
	for _, s := range segs {
		n += len(s)
	}
	return n
}

// inTimeOrder concatenates segments ordered by their first timestamp, each kept in its own
// order and each after the first starting a stretch. A segment with no timestamp at all goes
// last; ingest drops its points anyway.
func inTimeOrder(segs [][]Point) []Point {
	first := func(seg []Point) time.Time {
		for _, p := range seg {
			if !p.Time.IsZero() {
				return p.Time
			}
		}
		return time.Time{}
	}
	slices.SortStableFunc(segs, func(a, b []Point) int {
		ta, tb := first(a), first(b)
		switch {
		case ta.IsZero() && tb.IsZero():
			return 0
		case ta.IsZero():
			return 1
		case tb.IsZero():
			return -1
		}
		return ta.Compare(tb)
	})
	var points []Point
	for _, s := range segs {
		if len(s) > 0 && len(points) > 0 {
			s[0].Break = true
		}
		points = append(points, s...)
	}
	return points
}
