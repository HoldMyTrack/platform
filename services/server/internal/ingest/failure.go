package ingest

import (
	"errors"
	"io"

	"github.com/HoldMyTrack/platform/services/server/internal/parse"
)

// The failure codes an ingest job can end with, stored in jobs.error_code beside last_error's
// English diagnostic. The worker writes a job's failure long before anyone reads it, and not
// knowing in which language, so it stores a code; the handlers that list jobs render
// "ingest_error.<code>" from the catalog in the reader's language (IMPLEMENTATION.md §4.21).
// Every code but FailInternal is the person's file rather than a fault here: a request refuses
// such a file with the same code's message (Check), so the worker stores one only for a job no
// request checked (Job.Checked).
const (
	FailUnsupportedFormat = "unsupported_format"
	FailUnreadableFile    = "unreadable_file"
	FailNoTrack           = "no_track"
	FailTooFewPoints      = "too_few_points"
	FailNoTimestamps      = "no_timestamps"
	FailTooLarge          = "too_large"
	FailTooManyPoints     = "too_many_points"
	FailTypeTooLong       = "type_too_long"
	FailImplausible       = "implausible"
	FailBefore1970        = "before_1970"
	FailNoMovement        = "no_movement"
	FailInternal          = "internal"
)

// errTooFewPoints fails a track with fewer than 2 timed points: nothing to draw a line with.
var errTooFewPoints = errors.New("fewer than 2 points recorded")

// parseError marks a failure of the file's own parser, so FailureCode can tell a file it
// couldn't read from a failure further along the pipeline, which is ours.
type parseError struct{ err error }

func (e parseError) Error() string { return "ingest: parse: " + e.err.Error() }
func (e parseError) Unwrap() error { return e.err }

// FailureCode classifies a failed ingest's error as one of the Fail* codes. The specific
// causes are checked before parseError, which also wraps parse.ErrNoPoints and
// parse.ErrUnsupportedFormat.
func FailureCode(err error) string {
	var pe parseError
	switch {
	case errors.Is(err, parse.ErrUnsupportedFormat):
		return FailUnsupportedFormat
	case errors.Is(err, parse.ErrNoPoints):
		return FailNoTrack
	case errors.Is(err, errNoTimestamps):
		return FailNoTimestamps
	case errors.Is(err, errTooFewPoints):
		return FailTooFewPoints
	case errors.Is(err, errTooManyTiles):
		return FailTooLarge
	case errors.Is(err, parse.ErrTooManyPoints):
		return FailTooManyPoints
	case errors.Is(err, ErrTypeTooLong):
		return FailTypeTooLong
	case errors.Is(err, errImplausible):
		return FailImplausible
	case errors.Is(err, errBefore1970):
		return FailBefore1970
	case errors.Is(err, errNoMovement):
		return FailNoMovement
	case errors.As(err, &pe):
		return FailUnreadableFile
	default:
		return FailInternal
	}
}

// objectReader passes an object's bytes to a parser and keeps the error reading the object
// itself, if any, which tells a storage failure from a file its parser couldn't read.
type objectReader struct {
	r   io.Reader
	err error
}

func (o *objectReader) Read(p []byte) (int, error) {
	n, err := o.r.Read(p)
	if err != nil && !errors.Is(err, io.EOF) {
		o.err = err
	}
	return n, err
}
