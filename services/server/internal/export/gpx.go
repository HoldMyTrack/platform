package export

import (
	"fmt"
	"io"
	"regexp"
	"strconv"
	"strings"
	"time"

	"encoding/xml"

	"github.com/HoldMyTrack/platform/services/server/internal/parse"
)

// GPXTrack is what WriteGPX writes: a track's name and description, empty for none, its type
// and its points.
type GPXTrack struct {
	Name, Description, Type string
	Points                  []parse.Point
}

// WriteGPX writes t as a GPX 1.1 track, one segment per stretch (ADR-0050), with everything
// parse.ParseGPX reads back — name, description, type, and each point's position, elevation
// and time — and nothing else: no creator device, no author metadata. Coordinates and
// elevation keep their full precision, so a re-ingest derives the same metrics and
// trajectory. A plan's points have no times (ADR-0052), so none is written. The demo export (httpapi's ExportDemoTracks) and a user's archive (Build) both
// write their tracks with it.
func WriteGPX(w io.Writer, t GPXTrack) error {
	var b strings.Builder
	b.WriteString(`<?xml version="1.0" encoding="UTF-8"?>` + "\n")
	b.WriteString(`<gpx version="1.1" creator="HoldMyTrack" xmlns="http://www.topografix.com/GPX/1/1">` + "\n")
	b.WriteString("  <trk>\n")
	// GPX 1.1 orders a <trk>'s children name, desc, then type.
	for _, f := range []struct{ tag, v string }{{"name", t.Name}, {"desc", t.Description}, {"type", t.Type}} {
		if f.v == "" && f.tag != "type" {
			continue
		}
		b.WriteString("    <" + f.tag + ">")
		xml.EscapeText(&b, []byte(f.v))
		b.WriteString("</" + f.tag + ">\n")
	}
	b.WriteString("    <trkseg>\n")
	for i, p := range t.Points {
		if i > 0 && p.Break {
			b.WriteString("    </trkseg>\n    <trkseg>\n")
		}
		fmt.Fprintf(&b, `      <trkpt lat="%s" lon="%s">`,
			strconv.FormatFloat(p.Lat, 'f', -1, 64), strconv.FormatFloat(parse.WrapLon(p.Lon), 'f', -1, 64))
		if p.Elevation != nil {
			fmt.Fprintf(&b, "<ele>%s</ele>", strconv.FormatFloat(float64(*p.Elevation), 'f', -1, 32))
		}
		if !p.Time.IsZero() {
			fmt.Fprintf(&b, "<time>%s</time>", p.Time.UTC().Format(time.RFC3339Nano))
		}
		b.WriteString("</trkpt>\n")
	}
	b.WriteString("    </trkseg>\n  </trk>\n</gpx>\n")
	_, err := io.WriteString(w, b.String())
	return err
}

var slugUnsafe = regexp.MustCompile(`[^\p{L}\p{N}]+`)

// Slug keeps a name readable as a filename: letters and digits, everything else collapsed to
// single spaces, bounded in length.
func Slug(s string) string {
	s = strings.TrimSpace(slugUnsafe.ReplaceAllString(s, " "))
	if r := []rune(s); len(r) > 60 {
		s = strings.TrimSpace(string(r[:60]))
	}
	if s == "" {
		return "Track"
	}
	return s
}
