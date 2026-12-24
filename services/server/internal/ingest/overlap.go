package ingest

import (
	"context"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
)

// Overlapping tracks — IMPLEMENTATION.md §4.6.
//
// Nothing is matched or hidden on ingest (ADR-0039): the same ride from two sources is two
// tracks if the user ticks both. What's here is the hint that says so before they do.
//
// Two tracks overlap when their time ranges overlap by at least overlapMinShare of the
// *longer* one's duration. One person is not on two rides at once, so the stretch of time an
// track covers is the one thing every copy of it agrees on. Type and distance are not
// compared: sources disagree on both for the same ride. Measuring against the longer duration
// keeps back-to-back recordings with a few seconds of clock skew, a ten-minute walk inside a
// two-hour hike and a day hike inside a multi-day log apart.
const overlapMinShare = 0.8

// overlapStartSlack bounds how far apart two overlapping starts can be, as a fraction of the
// candidate's duration D, so the lookup is a plain range scan on `(user_id, started_at)`. An
// overlap needs ≥ f·max, and overlap ≤ max − |Δstart|, so |Δstart| ≤ (1−f)·max; and since
// min ≥ f·max, max ≤ D/f. Together: |Δstart| ≤ (1−f)/f · D.
const overlapStartSlack = (1 - overlapMinShare) / overlapMinShare

// StartedLocalSQL is a track's start as the clock read where it was recorded, with no offset
// ("1965-07-04T00:00:00"), as every client gets it (IMPLEMENTATION.md §4.30).
const StartedLocalSQL = `to_char(started_at AT TIME ZONE timezone, 'YYYY-MM-DD"T"HH24:MI:SS')`

// Span is one candidate's time range, named by the caller's own key.
type Span struct {
	Key   string
	Start time.Time
	End   time.Time
}

// Overlap is the track a Span overlaps the most.
type Overlap struct {
	Key       string
	TrackID   string
	Name      string
	TrackType string
	StartedAt time.Time
	// StartedLocal is StartedLocalSQL.
	StartedLocal string
	Timezone     *string
}

// Overlaps answers, for each span, the account's track it overlaps the most, if any,
// each track taken as recorded (recordedSpan). A span with no duration overlaps nothing.
func Overlaps(ctx context.Context, pool *pgxpool.Pool, userID string, spans []Span) ([]Overlap, error) {
	keys := make([]string, 0, len(spans))
	starts := make([]time.Time, 0, len(spans))
	ends := make([]time.Time, 0, len(spans))
	for _, s := range spans {
		if !s.End.After(s.Start) {
			continue
		}
		keys = append(keys, s.Key)
		starts = append(starts, s.Start)
		ends = append(ends, s.End)
	}
	if len(keys) == 0 {
		return nil, nil
	}
	rows, err := pool.Query(ctx, `
		WITH span AS (
			SELECT key, s, e, extract(epoch FROM e - s)::float8 AS secs
			FROM unnest($2::text[], $3::timestamptz[], $4::timestamptz[]) AS t(key, s, e)
		)
		SELECT DISTINCT ON (span.key) span.key, a.id::text, COALESCE(a.name, ''), a.track_type, a.started_at, `+StartedLocalSQL+`, a.timezone
		FROM span
		JOIN tracks a ON a.user_id = $1
		  AND COALESCE(a.recorded_started_at, a.started_at)
		      BETWEEN span.s - make_interval(secs => span.secs * $5::float8)
		          AND span.s + make_interval(secs => span.secs * $5::float8)
		-- As recorded, before Private locations and track edits; a row stored before those
		-- columns existed falls back to its clipped track.
		CROSS JOIN LATERAL (
			SELECT COALESCE(a.recorded_started_at, a.started_at) AS s,
			       COALESCE(a.recorded_ended_at, a.started_at + make_interval(secs => a.duration_seconds)) AS e
		) rec
		CROSS JOIN LATERAL (
			SELECT extract(epoch FROM least(rec.e, span.e) - greatest(rec.s, span.s))::float8 AS secs,
			       extract(epoch FROM rec.e - rec.s)::float8 AS dur
		) shared
		-- The overlap covers overlapMinShare of the longer of the two (overlap_test.go's overlapMatches).
		WHERE shared.dur > 0
		  AND shared.secs >= $6::float8 * greatest(shared.dur, span.secs)
		ORDER BY span.key, shared.secs DESC, a.started_at, a.id
	`, userID, keys, starts, ends, overlapStartSlack, overlapMinShare)
	if err != nil {
		return nil, fmt.Errorf("ingest: overlaps: %w", err)
	}
	defer rows.Close()
	var out []Overlap
	for rows.Next() {
		var o Overlap
		if err := rows.Scan(&o.Key, &o.TrackID, &o.Name, &o.TrackType, &o.StartedAt, &o.StartedLocal, &o.Timezone); err != nil {
			return nil, fmt.Errorf("ingest: scan overlap: %w", err)
		}
		out = append(out, o)
	}
	return out, rows.Err()
}
