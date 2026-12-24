package ingest

import (
	"bytes"
	"errors"
	"fmt"
	"math"
	"runtime/debug"
	"time"
	"unicode/utf8"

	"github.com/HoldMyTrack/platform/services/server/internal/parse"
)

// MaxTrackTypeLen is tracks.track_type's VARCHAR(50).
const MaxTrackTypeLen = 50

// The largest values the tracks columns computeMetrics fills can hold: distance_meters is
// numeric(10,2), elevation_gain_m numeric(8,2), duration_seconds and moving_seconds integer.
const (
	maxDistanceM      = 99_999_999
	maxElevationGainM = 999_999
	maxDurationS      = math.MaxInt32
)

// ErrTypeTooLong is a file whose own type is longer than MaxTrackTypeLen.
var ErrTypeTooLong = fmt.Errorf("the track type is longer than %d characters", MaxTrackTypeLen)

// errImplausible is a recording whose distance, climb or duration no column can hold: a
// corrupt elevation, GPS jumps back and forth, or a stray point decades away.
var errImplausible = errors.New("the distance, climb or duration is beyond any real track")

// earliestStart is when the first track there can be starts (IMPLEMENTATION.md §4.30).
var earliestStart = time.Unix(0, 0)

// errBefore1970 is a recording or drawing that starts before earliestStart.
var errBefore1970 = errors.New("the track starts before 1970")

// errNoMovement is a recording whose points together cover less than parse.MinLineM.
var errNoMovement = fmt.Errorf("the track covers less than %d meter", parse.MinLineM)

// CheckFile parses a file as ingest will and runs Check on it. A request runs it before
// accepting the file (SPEC.md FR-3.1); its errors classify with FailureCode. A parser that
// panics on the file has failed to read it: the file is refused as unreadable, with the panic
// in the error for the log.
func CheckFile(filename string, data []byte) (err error) {
	defer func() {
		if r := recover(); r != nil {
			err = parseError{fmt.Errorf("parser panicked: %v\n%s", r, debug.Stack())}
		}
	}()
	act, err := parse.ByExtensionUpTo(filename, bytes.NewReader(data), parse.MaxPoints)
	if err != nil {
		return parseError{err}
	}
	return Check(act)
}

// Check fails a parsed recording that ingest would fail on for its own sake, so nothing
// accepted fails later except on our side (IMPLEMENTATION.md §4.1). It checks the points before
// Private locations: clipping keeps a stretch of them, so it can only shrink the tiles and
// metrics checked here.
//
// Movement is checked here and not in checkRecorded, which Process runs on a Trip's copies: a
// motionless track saved before this rule would fail the copy of its whole Trip. It is measured
// over the gaps too: a logger that writes each point as its own segment has no line but went
// somewhere.
func Check(act parse.Track) error {
	points, err := recordedPoints(act.Points)
	if err != nil {
		return err
	}
	if err := checkRecorded(act.TrackType, points); err != nil {
		return err
	}
	if parse.Meters(points) < parse.MinLineM {
		return errNoMovement
	}
	return nil
}

// recordedPoints keeps the points every reader can use (keepValid, keepTimed), and fails with
// fewer than 2.
func recordedPoints(points []parse.Point) ([]parse.Point, error) {
	points, err := keepTimed(keepValid(points))
	if err != nil {
		return nil, err
	}
	if len(points) < 2 {
		return nil, fmt.Errorf("ingest: %w (%d)", errTooFewPoints, len(points))
	}
	return points, nil
}

// checkRecorded is Check after recordedPoints, but for movement.
func checkRecorded(trackType string, points []parse.Point) error {
	if utf8.RuneCountInString(trackType) > MaxTrackTypeLen {
		return ErrTypeTooLong
	}
	if points[0].Time.Before(earliestStart) {
		return errBefore1970
	}
	points = unwrapLons(points)
	if _, err := computeTouchedTiles(points, FogZoom); err != nil {
		return err
	}
	if !fitsColumns(computeMetrics(points)) {
		return errImplausible
	}
	return nil
}

// fitsColumns reports whether m fits the tracks columns it is stored in. A route edit only
// removes points, so it never grows past what the whole recording passed.
func fitsColumns(m metrics) bool {
	return m.distanceM <= maxDistanceM && m.elevationGainM <= maxElevationGainM &&
		m.durationS >= -maxDurationS && m.durationS <= maxDurationS
}
