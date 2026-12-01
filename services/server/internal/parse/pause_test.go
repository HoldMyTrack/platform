package parse

import (
	"bytes"
	"encoding/binary"
	"strings"
	"testing"
)

func breaks(points []Point) []bool {
	out := make([]bool, len(points))
	for i, p := range points {
		out[i] = p.Break
	}
	return out
}

func sameBools(a, b []bool) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

// Each <trkseg> after the first, in time order, starts a stretch.
func TestGPXSegmentsAreStretches(t *testing.T) {
	const gpx = `<gpx><trk>
<trkseg><trkpt lat="1" lon="1"><time>2026-01-01T12:10:00Z</time></trkpt><trkpt lat="1.1" lon="1"><time>2026-01-01T12:11:00Z</time></trkpt></trkseg>
<trkseg><trkpt lat="0" lon="0"><time>2026-01-01T12:00:00Z</time></trkpt><trkpt lat="0.1" lon="0"><time>2026-01-01T12:01:00Z</time></trkpt></trkseg>
</trk></gpx>`
	act, err := ParseGPX(strings.NewReader(gpx))
	if err != nil {
		t.Fatal(err)
	}
	if got := breaks(act.Points); !sameBools(got, []bool{false, false, true, false}) {
		t.Errorf("breaks %v, want the later segment, read second, to start a stretch", got)
	}
	if act.Points[2].Lat != 1 {
		t.Errorf("points out of time order: %+v", act.Points)
	}
}

// A second <Track> in one <Lap> is a pause; a new <Lap> isn't.
func TestTCXTracksInALapAreStretches(t *testing.T) {
	pt := func(lat string) string {
		return `<Trackpoint><Time>2026-01-01T12:00:00Z</Time><Position><LatitudeDegrees>` + lat + `</LatitudeDegrees><LongitudeDegrees>0</LongitudeDegrees></Position></Trackpoint>`
	}
	tcx := `<TrainingCenterDatabase><Activities><Activity Sport="Biking">
<Lap><Track>` + pt("0") + pt("0.1") + `</Track><Track>` + pt("1") + `</Track></Lap>
<Lap><Track>` + pt("1.1") + `</Track></Lap>
</Activity></Activities></TrainingCenterDatabase>`
	act, err := parseTCX(strings.NewReader(tcx), 0)
	if err != nil {
		t.Fatal(err)
	}
	if got := breaks(act.Points); !sameBools(got, []bool{false, false, true, false}) {
		t.Errorf("breaks %v, want only the second Track of the first Lap", got)
	}
}

// The first record after a timer stop starts a stretch, and so does the first after it starts
// again.
func TestFITTimerStopIsAStretch(t *testing.T) {
	var data bytes.Buffer
	// record: local type 0, lat, lon, timestamp.
	data.WriteByte(0x40)
	data.Write([]byte{0x00, 0x00})
	binary.Write(&data, binary.LittleEndian, uint16(20))
	data.WriteByte(3)
	data.Write([]byte{0x00, 4, 0x85, 0x01, 4, 0x85, 0xFD, 4, 0x86})
	// event: local type 1, event(0, 1 byte), event_type(1, 1 byte).
	data.WriteByte(0x41)
	data.Write([]byte{0x00, 0x00})
	binary.Write(&data, binary.LittleEndian, uint16(21))
	data.WriteByte(2)
	data.Write([]byte{0x00, 1, 0x00, 0x01, 1, 0x00})
	record := func(lat int32, ts uint32) {
		data.WriteByte(0x00)
		binary.Write(&data, binary.LittleEndian, lat)
		binary.Write(&data, binary.LittleEndian, int32(0))
		binary.Write(&data, binary.LittleEndian, ts)
	}
	event := func(kind byte) { data.Write([]byte{0x01, fitEventTimer, kind}) }
	event(fitEventStart)
	record(0, 1000)
	record(1000, 1001)
	event(fitEventStopAll)
	record(250000, 1500) // recorded while stopped
	event(fitEventStart)
	record(500000, 2000)
	event(3) // a marker, not a stop
	record(501000, 2001)
	body := data.Bytes()
	var hdr bytes.Buffer
	hdr.WriteByte(12)
	hdr.WriteByte(0x10)
	binary.Write(&hdr, binary.LittleEndian, uint16(100))
	binary.Write(&hdr, binary.LittleEndian, uint32(len(body)))
	hdr.WriteString(".FIT")

	act, err := parseFIT(bytes.NewReader(append(hdr.Bytes(), body...)), 0)
	if err != nil {
		t.Fatal(err)
	}
	if got := breaks(act.Points); !sameBools(got, []bool{false, false, true, true, false}) {
		t.Errorf("breaks %v, want the records after the stop and after the restart", got)
	}
}

// A synced track's stretches mark their first points; an index outside the points is ignored.
func TestJSONStretches(t *testing.T) {
	act, err := ParseJSON(strings.NewReader(`{"track_type":"ride","stretches":[0,2,9,-1],"points":[` +
		`{"lat":0,"lon":0,"time":"2026-01-01T12:00:00Z"},{"lat":0.1,"lon":0,"time":"2026-01-01T12:01:00Z"},` +
		`{"lat":1,"lon":0,"time":"2026-01-01T13:00:00Z"},{"lat":1.1,"lon":0,"time":"2026-01-01T13:01:00Z"}]}`))
	if err != nil {
		t.Fatal(err)
	}
	if got := breaks(act.Points); !sameBools(got, []bool{false, false, true, false}) {
		t.Errorf("breaks %v", got)
	}
}
