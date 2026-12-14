package parse

import (
	"strings"
	"testing"
	"unicode/utf8"
)

const namePoints = `<trkseg>
<trkpt lat="50.0" lon="10.0"><time>2024-05-01T10:00:00Z</time></trkpt>
<trkpt lat="50.001" lon="10.0"><time>2024-05-01T10:01:00Z</time></trkpt>
</trkseg>`

// A file's own name and description: the track's, else the file's <metadata>'s, never a
// waypoint's, a point's or an author's.
func TestParseGPXNameAndDescription(t *testing.T) {
	for _, c := range []struct {
		about, gpx, name, desc string
	}{
		{"none", `<gpx><trk>` + namePoints + `</trk></gpx>`, "", ""},
		{"komoot: both, the same", `<gpx><metadata><name>Klippern</name></metadata><trk><name>Klippern</name>` + namePoints + `</trk></gpx>`, "Klippern", ""},
		{"the track's over the file's", `<gpx><metadata><name>Export</name><desc>All of it</desc></metadata><trk><name>Klippern</name><desc>Snowshoes</desc>` + namePoints + `</trk></gpx>`, "Klippern", "Snowshoes"},
		{"the file's when the track has none", `<gpx><metadata><name>Klippern</name><desc>On snowshoes</desc></metadata><trk>` + namePoints + `</trk></gpx>`, "Klippern", "On snowshoes"},
		{"a blank track name falls back", `<gpx><metadata><name>Klippern</name></metadata><trk><name>  </name>` + namePoints + `</trk></gpx>`, "Klippern", ""},
		{"the first track's", `<gpx><trk><name>Up</name>` + namePoints + `</trk><trk><name>Down</name>` + namePoints + `</trk></gpx>`, "Up", ""},
		{"not an author's, a waypoint's or a point's", `<gpx><metadata><author><name>Someone</name></author></metadata><wpt lat="50" lon="10"><name>Top</name><desc>Cairn</desc></wpt><trk><trkseg>
<trkpt lat="50.0" lon="10.0"><name>p1</name><time>2024-05-01T10:00:00Z</time></trkpt>
<trkpt lat="50.001" lon="10.0"><time>2024-05-01T10:01:00Z</time></trkpt>
</trkseg></trk></gpx>`, "", ""},
		{"a name on one line, a description as written", "<gpx><trk><name>\n  Klippern\n  loop </name><desc>\n Line one\nLine two \n</desc>" + namePoints + `</trk></gpx>`, "Klippern loop", "Line one\nLine two"},
		{"CDATA and entities", `<gpx><trk><name><![CDATA[Fish & Chips]]></name><desc>A &amp; B</desc>` + namePoints + `</trk></gpx>`, "Fish & Chips", "A & B"},
		{"a route's for a file read from its route", `<gpx><metadata><name>File</name></metadata><rte><name>Ridge</name><rtept lat="1" lon="2"><time>2026-01-01T12:00:00Z</time></rtept><rtept lat="1.1" lon="2.1"><time>2026-01-01T12:00:10Z</time></rtept></rte></gpx>`, "Ridge", ""},
		{"not a route's when the track is read", `<gpx><rte><name>Plan</name><rtept lat="1" lon="2"/></rte><trk>` + namePoints + `</trk></gpx>`, "", ""},
	} {
		act, err := ParseGPX(strings.NewReader(c.gpx))
		if err != nil {
			t.Errorf("%s: %v", c.about, err)
			continue
		}
		if act.Name != c.name || act.Description != c.desc {
			t.Errorf("%s: got %q, %q, want %q, %q", c.about, act.Name, act.Description, c.name, c.desc)
		}
	}
}

// A name or description past the bound a person typing one is held to is cut there, not
// refused: the track is still worth having.
func TestParseGPXCutsALongNameAndDescription(t *testing.T) {
	for _, long := range []string{strings.Repeat("é", MaxDescriptionLen+10), strings.Repeat("a ", 4<<20)} {
		act, err := ParseGPX(strings.NewReader(`<gpx><trk><name>` + long + `</name><desc>` + long + `</desc>` + namePoints + `</trk></gpx>`))
		if err != nil {
			t.Fatal(err)
		}
		// Less a space the cut left at its end.
		if n := len([]rune(act.Name)); n != MaxNameLen && n != MaxNameLen-1 {
			t.Errorf("name is %d runes, want %d", n, MaxNameLen)
		}
		if n := len([]rune(act.Description)); n != MaxDescriptionLen && n != MaxDescriptionLen-1 {
			t.Errorf("description is %d runes, want %d", n, MaxDescriptionLen)
		}
	}
}

// A name or description of a file's whole size costs what the decoder's own copy of the text does, not
// many times the file: cut before it is split or converted to runes.
func TestParseGPXLongNameAllocations(t *testing.T) {
	gpx := `<gpx><trk><desc>` + strings.Repeat("a ", 4<<20) + `</desc>` + namePoints + `</trk></gpx>`
	allocs := testing.Benchmark(func(b *testing.B) {
		for range b.N {
			if _, err := ParseGPX(strings.NewReader(gpx)); err != nil {
				b.Fatal(err)
			}
		}
	}).AllocedBytesPerOp()
	if allocs > 3*int64(len(gpx)) {
		t.Errorf("%d bytes allocated for a %d-byte file, want under three times it", allocs, len(gpx))
	}
}

// Text cut at the byte cap partway through a character keeps no broken byte, which the
// database would refuse: under the rune bound once the whitespace goes, it is never re-cut.
func TestParseGPXCapKeepsWholeCharacters(t *testing.T) {
	for pad := range 4 {
		long := strings.Repeat(" ", maxTextBytes-MaxNameLen*2-pad) + strings.Repeat("日", MaxNameLen)
		act, err := ParseGPX(strings.NewReader(`<gpx><trk><name>` + long + `</name><desc>` + long + `</desc>` + namePoints + `</trk></gpx>`))
		if err != nil {
			t.Fatal(err)
		}
		if !utf8.ValidString(act.Name) || !utf8.ValidString(act.Description) {
			t.Errorf("pad %d: %q, %q", pad, act.Name, act.Description)
		}
	}
}
