package ingest

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"slices"
	"sort"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/HoldMyTrack/platform/services/server/internal/fog"
	"github.com/HoldMyTrack/platform/services/server/internal/geo"
	"github.com/HoldMyTrack/platform/services/server/internal/parse"
	"github.com/HoldMyTrack/platform/services/server/internal/storage"
)

// RouteEdit is a user's edit to a track's recorded points (IMPLEMENTATION.md §4.7.7),
// stored in tracks.route_edit and replayed on top of the parsed, privacy-clipped points
// every time the track is processed. Every value is a point timestamp in unix
// milliseconds, never a point index: indices shift whenever a Private location changes,
// timestamps don't.
//
// Add puts a point at each of its timestamps, at that entry's [lon, lat] — Add point, for a
// sparse track whose line cuts corners — among the recorded ones in time order. Its elevation
// is that of the recorded points around it at its time, when both have one, passing over those
// Remove and Drop take out: a stretch replaced because its fixes were wrong has wrong elevations.
//
// A point then survives when it lies inside Keep (inclusive; nil keeps everything), outside
// every Remove range (inclusive), strictly outside every Break range, and its timestamp isn't
// in Drop. Chop narrows Keep, Bridge adds a Remove range spanning the points strictly between
// its two ends (so the ends themselves survive and are joined), Break adds its two ends, whose
// points survive with a gap between them (ADR-0050), and Delete point adds to Drop. A
// surviving point whose timestamp is in Move takes that entry's [lon, lat] in place of its
// position — a Move point drag, for the outliers a sparse track (a point every few minutes) is
// full of; its elevation and time stay as they were. Points sharing one timestamp are kept,
// removed or moved together — see EditableTimestamps for the one ordering the spec relies on.
type RouteEdit struct {
	Keep   *[2]int64            `json:"keep,omitempty"`
	Remove [][2]int64           `json:"remove,omitempty"`
	Break  [][2]int64           `json:"break,omitempty"`
	Drop   []int64              `json:"drop,omitempty"`
	Move   map[int64][2]float64 `json:"move,omitempty"`
	Add    map[int64][2]float64 `json:"add,omitempty"`
}

// IsEmpty reports whether the edit changes nothing — stored as NULL, not as an empty object.
func (e RouteEdit) IsEmpty() bool {
	return e.Keep == nil && len(e.Remove) == 0 && len(e.Break) == 0 && len(e.Drop) == 0 &&
		len(e.Move) == 0 && len(e.Add) == 0
}

// Entries is how many ranges, points and positions the edit names, which a request bounds.
func (e RouteEdit) Entries() int {
	return len(e.Remove) + len(e.Break) + len(e.Drop) + len(e.Move) + len(e.Add)
}

// Validate rejects a malformed spec — a range whose start is after its end. It says nothing
// about whether enough points survive; only Apply against the real points can tell that.
func (e RouteEdit) Validate() error {
	if e.Keep != nil && e.Keep[0] > e.Keep[1] {
		return errors.New("keep range starts after it ends")
	}
	for _, r := range e.Remove {
		if r[0] > r[1] {
			return errors.New("remove range starts after it ends")
		}
	}
	for _, r := range e.Break {
		if r[0] >= r[1] {
			return errors.New("break range doesn't end after it starts")
		}
	}
	// A longitude past ±180 is a point on the track's own side of the antimeridian, as the
	// stored track has it (unwrapLons): one world copy either way.
	onMap := func(c [2]float64) bool { return c[0] >= -540 && c[0] <= 540 && c[1] >= -90 && c[1] <= 90 }
	for _, c := range e.Move {
		if !onMap(c) {
			return errors.New("moved point is off the map")
		}
	}
	for _, c := range e.Add {
		if !onMap(c) {
			return errors.New("added point is off the map")
		}
	}
	return nil
}

// Apply returns the points that survive the edit, with the added ones, in time order. A
// removed point's Break moves to the next one kept (parse.Filter), and the first point kept
// at or after a Break range's end starts a stretch.
func (e RouteEdit) Apply(points []parse.Point) []parse.Point {
	if e.IsEmpty() {
		return points
	}
	points = e.withAdded(points)
	drop := make(map[int64]struct{}, len(e.Drop))
	for _, t := range e.Drop {
		drop[t] = struct{}{}
	}
	broken := make([]bool, len(e.Break))
	out := parse.Filter(points, func(p *parse.Point) bool {
		t := p.Time.UnixMilli()
		if e.Keep != nil && (t < e.Keep[0] || t > e.Keep[1]) {
			return false
		}
		if _, ok := drop[t]; ok {
			return false
		}
		for _, r := range e.Remove {
			if t >= r[0] && t <= r[1] {
				return false
			}
		}
		for _, r := range e.Break {
			if t > r[0] && t < r[1] {
				return false
			}
		}
		for i, r := range e.Break {
			if !broken[i] && t >= r[1] {
				broken[i], p.Break = true, true
			}
		}
		if c, ok := e.Move[t]; ok {
			p.Lon, p.Lat = c[0], c[1]
		}
		return true
	})
	// A moved or added point comes in whichever world copy it was dropped on.
	return unwrapLons(out)
}

// withAdded is points with Add's points among them in time order, after any recorded at the
// same moment. It starts no stretch.
func (e RouteEdit) withAdded(points []parse.Point) []parse.Point {
	if len(e.Add) == 0 {
		return points
	}
	times := make([]int64, 0, len(e.Add))
	for t := range e.Add {
		times = append(times, t)
	}
	slices.Sort(times)
	out := make([]parse.Point, 0, len(points)+len(times))
	left := e.notTakenOut(points)
	i := 0
	for _, t := range times {
		for i < len(points) && points[i].Time.UnixMilli() <= t {
			out = append(out, points[i])
			i++
		}
		c := e.Add[t]
		p := parse.Point{Lon: c[0], Lat: c[1], Time: time.UnixMilli(t).UTC()}
		p.Elevation = elevationAmong(left, p.Time)
		out = append(out, p)
	}
	return append(out, points[i:]...)
}

// notTakenOut is points without those Remove or Drop names, which a new point's elevation
// can't come from. What Keep and Break leave out was recorded well, so it stays.
func (e RouteEdit) notTakenOut(points []parse.Point) []parse.Point {
	if len(e.Remove) == 0 && len(e.Drop) == 0 {
		return points
	}
	drop := make(map[int64]struct{}, len(e.Drop))
	for _, t := range e.Drop {
		drop[t] = struct{}{}
	}
	return slices.DeleteFunc(slices.Clone(points), func(p parse.Point) bool {
		t := p.Time.UnixMilli()
		if _, ok := drop[t]; ok {
			return true
		}
		return slices.ContainsFunc(e.Remove, func(r [2]int64) bool { return t >= r[0] && t <= r[1] })
	})
}

// elevationAmong is the elevation at t between the points of points, in time order, on either
// side of it; nil past their ends.
func elevationAmong(points []parse.Point, t time.Time) *float32 {
	i := sort.Search(len(points), func(i int) bool { return points[i].Time.UnixMilli() > t.UnixMilli() })
	if i == 0 || i == len(points) {
		return nil
	}
	return elevationAt(points[i-1], points[i], t)
}

// elevationAt is the elevation between a and b at t, linear in time; nil unless both have one.
func elevationAt(a, b parse.Point, t time.Time) *float32 {
	if a.Elevation == nil || b.Elevation == nil {
		return nil
	}
	span := b.Time.Sub(a.Time)
	if span <= 0 {
		return a.Elevation
	}
	f := float32(t.Sub(a.Time)) / float32(span)
	v := *a.Elevation + f*(*b.Elevation-*a.Elevation)
	return &v
}

// ApplyClipped applies the edit to points already clipped against zones, then clips the
// result's ends again. ClipEnds trims only the run of points inside a zone at each end, so an
// edit that removes the first or last point outside one — a stray GPS fix before leaving home,
// a Chop of the track's end — leaves the new end inside it, and those points would otherwise
// be shown. Clipping an unedited end again changes nothing: it already lies outside every zone.
func (e RouteEdit) ApplyClipped(points []parse.Point, zones []Zone) []parse.Point {
	return ClipEnds(e.Apply(points), zones)
}

// ErrNotEditable is why a track can't be edited at all: the spec addresses points by
// timestamp, which only works when timestamps run forward. A planned route with no times, or
// a file whose clock jumps backwards, has no way to say "the points from here to there."
var ErrNotEditable = errors.New("this track's points have no usable timestamps, so it can't be edited")

// EditableTimestamps checks the one property RouteEdit relies on: timestamps never decrease
// and the track spans some time at all. Repeated timestamps are tolerated — those points are
// simply edited together.
func EditableTimestamps(points []parse.Point) error {
	if len(points) < 2 || !points[len(points)-1].Time.After(points[0].Time) {
		return ErrNotEditable
	}
	for i := 1; i < len(points); i++ {
		if points[i].Time.Before(points[i-1].Time) {
			return ErrNotEditable
		}
	}
	return nil
}

// EditJob is the `edit_route` job's payload. Edit is the complete new spec, not a delta —
// nil means "reset to the original track". SplitID is the piece a split saved with the edit
// just inserted (§4.7.8), reprocessed with the same spec in the same job.
type EditJob struct {
	UserID  string     `json:"user_id"`
	TrackID string     `json:"track_id"`
	Edit    *RouteEdit `json:"edit"`
	SplitID string     `json:"split_id,omitempty"`
}

// trackIDs is every track the job reprocesses.
func (j EditJob) trackIDs() []string {
	if j.SplitID == "" {
		return []string{j.TrackID}
	}
	return []string{j.TrackID, j.SplitID}
}

// ProcessRouteEdit reprocesses one track with a new edit spec: the same parse → clip →
// metrics → simplify → masks pipeline as Process, ending in an UPDATE of the existing row
// instead of an INSERT. An applied edit is recorded as Pending clears, so a client that sees the
// badge go finds the notification there. On an error the track is still Pending: the caller gives
// it back with FailRouteEdit, in the transaction that marks the job failed.
//
// A job handed back by a shutdown after its edit was recorded doesn't edit again: the track may
// be Pending for a newer edit.
func ProcessRouteEdit(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, jobID int64, job EditJob) error {
	recorded, err := editRecorded(ctx, pool, jobID, job)
	if err != nil {
		return fmt.Errorf("edit: %w", err)
	}
	if recorded {
		// What the shutdown may have cut off.
		if err := fog.RenderUser(ctx, pool, store, job.UserID); err != nil {
			return fmt.Errorf("edit: render fog: %w", err)
		}
		return nil
	}
	edit := job.Edit
	if edit == nil {
		edit = &RouteEdit{} // reset: an explicitly empty spec, not "keep the stored one"
	}
	// Rendered here, in the job, rather than enqueued as `render_fog` jobs the way ingest does
	// it, so each pass is done before the step after it. A `render_fog` job an earlier upload
	// left can still run in its own lane beside this one; RenderUser runs one account's passes
	// one at a time, so the two never race over the same dirty flags. First, with the track
	// Pending (EnqueueRouteEdit dirtied its tiles), so it drops out of Fog while it's
	// reprocessed.
	if err := fog.RenderUser(ctx, pool, store, job.UserID); err != nil {
		return fmt.Errorf("edit: render fog: %w", err)
	}
	var prepared []*reprocess
	for _, id := range job.trackIDs() {
		r, err := prepareReprocess(ctx, pool, store, job.UserID, id, edit)
		if err != nil {
			return fmt.Errorf("edit: %w", err)
		}
		if r != nil {
			prepared = append(prepared, r)
		}
	}
	for i, r := range prepared {
		if err := r.apply(ctx, pool); err != nil {
			if i > 0 {
				err = routeSavedError{err} // an earlier piece's
			}
			return fmt.Errorf("edit: %w", err)
		}
	}
	if err := finishRouteEdit(ctx, pool, jobID, job); err != nil {
		return fmt.Errorf("edit: %w", routeSavedError{err})
	}
	// Then again once Pending is cleared, which brings it back with its new masks. The badge
	// clears a moment before these tiles land, so the client refreshes Fog off the
	// coverage status — this job counts as rendering until it returns — not off the badge.
	// RenderUser only renders dirty tiles, so each pass costs what one `render_fog` would.
	if err := fog.RenderUser(ctx, pool, store, job.UserID); err != nil {
		return fmt.Errorf("edit: render fog: %w", err)
	}
	return nil
}

// finishRouteEdit clears Pending and records that the edit was applied, in one transaction.
func finishRouteEdit(ctx context.Context, pool *pgxpool.Pool, jobID int64, job EditJob) error {
	tx, err := pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op once committed
	if err := clearEditPending(ctx, tx, job); err != nil {
		return err
	}
	if err := notifyEdit(ctx, tx, jobID, job, "", false); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

// ErrTrackNotFound is a track that doesn't exist, or no longer does.
var ErrTrackNotFound = errors.New("track not found")

// ErrEditPending is a track whose route edit or Private location change is still being
// applied: its stored trajectory and edit may disagree until the job lands.
var ErrEditPending = errors.New("an edit or Private location change is still being applied")

// DisplayedTrack is a track as its owner sees it: parsed from the raw payload, clipped against
// the owner's current Private locations, with the stored route edit applied, narrowed to its piece
// of a split (§4.7.8). Everything that leaves the account is written from it, so it must never
// carry what the owner's zones and edits removed.
func DisplayedTrack(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, trackID string) (Displayed, error) {
	var userID, sourceDetail, timezone string
	var rawKey *string
	var storedEdit []byte
	var editPending bool
	var rng SplitRange
	err := pool.QueryRow(ctx, `
		SELECT user_id, COALESCE(source_detail, ''), raw_payload_key, route_edit, edit_pending,
		       split_from, split_to, timezone
		FROM tracks WHERE id = $1
	`, trackID).Scan(&userID, &sourceDetail, &rawKey, &storedEdit, &editPending, &rng.From, &rng.To, &timezone)
	if errors.Is(err, pgx.ErrNoRows) {
		return Displayed{}, ErrTrackNotFound
	}
	if err != nil {
		return Displayed{}, err
	}
	if rawKey == nil {
		return Displayed{}, errors.New("no raw payload stored")
	}
	if editPending {
		return Displayed{}, ErrEditPending
	}
	act, points, zones, err := loadClippedPoints(ctx, pool, store, userID, sourceDetail, *rawKey)
	if err != nil {
		return Displayed{}, err
	}
	var edit *RouteEdit
	if storedEdit != nil && points != nil {
		edit = &RouteEdit{}
		if err := json.Unmarshal(storedEdit, edit); err != nil {
			return Displayed{RawPoints: len(act.Points)}, fmt.Errorf("stored track edit unreadable: %w", err)
		}
	}
	if points = rng.applyUnder(edit, points, zones); len(points) < 2 {
		points, edit = nil, nil // this piece lies entirely inside Private locations
	}
	if edit != nil {
		points = edit.ForPiece(rng, points).ApplyClipped(points, zones)
	}
	if leftHidden(rng.Apply(act.Points, nil), points) {
		points = nil
	}
	var times *drawnTimes
	if act.Drawn {
		t := drawnTimesOf(act, rng.IsWhole(), edit)
		times = &t
	}
	return newDisplayed(points, times, act, timezone), nil
}

// errFewPointsAfterEdit is a user's edit leaving less than a line — rejected, unlike a Private
// location hiding the whole track, which is a valid outcome (the track just has no geometry).
var errFewPointsAfterEdit = errors.New("the edit leaves less than 1 meter of route")

// reprocessTrack re-derives one track from its raw payload: parse, clip against the
// account's current Private locations, apply a route edit, then update metrics, trajectory,
// masks and regions, and mark every tile it touched before or after dirty. A piece of
// a split (§4.7.8) is narrowed to its range before the edit is applied. It neither
// renders those tiles nor clears edit_pending — its callers decide when (§4.7.7's edit_route
// does both straight away; a `reprivacy` job once for the whole batch).
//
// edit == nil replays the track's stored route_edit unchanged; otherwise edit replaces it
// (empty meaning reset). A track deleted meanwhile is skipped without error.
func reprocessTrack(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, userID, trackID string, edit *RouteEdit) error {
	r, err := prepareReprocess(ctx, pool, store, userID, trackID, edit)
	if err != nil || r == nil {
		return err
	}
	return r.apply(ctx, pool)
}

// reprocess is one track's reprocess worked out and checked, the tile limit included, with
// nothing written yet (prepareReprocess). A job over several tracks prepares them all
// before applying any, so one refused piece of a split leaves the others as they were.
type reprocess struct {
	userID, trackID    string
	points             []parse.Point
	pp                 preparedTrack
	startedAt          time.Time
	durationS          *int
	endEstimated       bool
	timezone           string // a drawing's own, else empty
	editJSON           []byte
	userEdit           bool
	zonePoint          parse.Point
	hiddenBy           string
	recStart, recEnd   *time.Time
	editable           bool
	oldTiles, newTiles [][2]int
}

// prepareReprocess works out trackID's reprocess without writing anything; nil when the
// track was deleted meanwhile.
func prepareReprocess(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, userID, trackID string, edit *RouteEdit) (*reprocess, error) {
	var sourceDetail string
	var rawKey *string
	var storedEdit []byte
	var rng SplitRange
	err := pool.QueryRow(ctx, `
		SELECT COALESCE(source_detail, ''), raw_payload_key, route_edit, split_from, split_to
		FROM tracks WHERE id = $1 AND user_id = $2
	`, trackID, userID).Scan(&sourceDetail, &rawKey, &storedEdit, &rng.From, &rng.To)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil // deleted while the job was queued: nothing left to reprocess
	}
	if err != nil {
		return nil, fmt.Errorf("load track: %w", err)
	}
	if rawKey == nil {
		return nil, errors.New("track has no raw payload to reprocess")
	}

	userEdit := edit != nil
	if !userEdit && storedEdit != nil {
		edit = &RouteEdit{}
		if err := json.Unmarshal(storedEdit, edit); err != nil {
			return nil, fmt.Errorf("stored track edit unreadable: %w", err)
		}
	}
	if edit != nil {
		own := edit.within(rng)
		edit = &own
	}

	// Clipped with the account's current Private locations — the same points the editor's own
	// list was built from (handleTrackRoutePoints), so what the user saw is what's processed.
	act, points, zones, err := loadClippedPoints(ctx, pool, store, userID, sourceDetail, *rawKey)
	if err != nil {
		return nil, err
	}
	if points != nil {
		// Counted on the piece's own points with no second Private location clip: an edit
		// leaving less than a line is the user's mistake, while one whose remaining points all
		// lie inside Private locations just hides the track, as those locations would on their
		// own — including a split piece that starts inside one (§4.7.8).
		if userEdit && edit != nil && !edit.IsEmpty() {
			own := rng.applyUnder(edit, points, nil)
			if !parse.HasLine(edit.ForPiece(rng, own).Apply(own)) {
				return nil, errFewPointsAfterEdit
			}
		}
		if points = rng.applyUnder(edit, points, zones); len(points) < 2 {
			points = nil // this piece lies entirely inside Private locations
		}
	}
	// The points the editor would get (handleTrackRoutePoints), before the edit.
	editable := EditableTimestamps(points) == nil
	var editJSON []byte
	if edit != nil && !edit.IsEmpty() {
		if points != nil {
			points = edit.ForPiece(rng, points).ApplyClipped(points, zones)
		}
		if editJSON, err = json.Marshal(edit); err != nil {
			return nil, err
		}
	}
	piece := rng.Apply(act.Points, nil)
	if leftHidden(piece, points) {
		points = nil // hidden by Private locations, or by a stored edit on top of them
	}

	startedAt := act.Points[0].Time
	if rng.From != nil {
		startedAt = time.UnixMilli(*rng.From)
	}
	// The zone is the piece's first recorded point's, before Private locations and the edit,
	// as ingest looks it up (§4.30): a split piece starts somewhere else, an edit doesn't.
	// A drawing brings its own.
	zonePoint := act.Points[0]
	if len(piece) > 0 {
		zonePoint = piece[0]
	}
	// Listed under the location holding the piece's first hidden point (§7).
	var hiddenBy string
	if points == nil {
		hiddenBy = HiddenBy(piece, zones)
	}
	// The overlap hint's span, from the same points: a split piece covers its own stretch,
	// while Private locations and the edit leave it as recorded (§4.6).
	recStart, recEnd := recordedSpan(act.Points, rng)
	var pp preparedTrack
	if points != nil {
		if pp, err = prepareTrack(ctx, pool, points); err != nil {
			return nil, err
		}
		startedAt = points[0].Time
	}
	durationS := &pp.m.durationS
	if act.Drawn {
		times := drawnTimesOf(act, rng.IsWhole(), edit)
		startedAt, durationS = times.start, times.durationS
		act.EndEstimated = times.end.IsZero()
	}
	oldTiles, err := TrackTiles(ctx, pool, trackID)
	if err != nil {
		return nil, fmt.Errorf("read old tiles: %w", err)
	}
	// Before anything is written, as Process checks it: a track past the tile limit leaves the
	// track as it was.
	var newTiles [][2]int
	if points != nil {
		if newTiles, err = computeTouchedTiles(points, FogZoom); err != nil {
			return nil, err
		}
	}

	return &reprocess{
		userID: userID, trackID: trackID, points: points, pp: pp, startedAt: startedAt,
		editJSON: editJSON, userEdit: userEdit, zonePoint: zonePoint, hiddenBy: hiddenBy, recStart: recStart,
		recEnd: recEnd, durationS: durationS, endEstimated: act.EndEstimated, timezone: act.Timezone, editable: editable, oldTiles: oldTiles, newTiles: newTiles,
	}, nil
}

// apply writes a prepared reprocess: the row and its place matches in one transaction, then
// the masks, the matches and the dirty tiles. An error from the row's commit on is a routeSavedError.
func (r *reprocess) apply(ctx context.Context, pool *pgxpool.Pool) error {
	if err := r.applyRow(ctx, pool); err != nil {
		return err
	}
	if err := r.applyCoverage(ctx, pool); err != nil {
		return routeSavedError{err}
	}
	return nil
}

func (r *reprocess) applyRow(ctx context.Context, pool *pgxpool.Pool) error {
	trackID, userID, pp, m := r.trackID, r.userID, r.pp, r.pp.m
	startedAt, editJSON, userEdit, zonePoint := r.startedAt, r.editJSON, r.userEdit, r.zonePoint
	recStart, recEnd, editable := r.recStart, r.recEnd, r.editable
	hiddenBy := r.hiddenBy
	tx, err := pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op once committed

	// started_at moves with a Chop — the track now starts where its first kept point does — except
	// a drawn track's, whose times drawnTimesOf decides.
	// route_edit is only rewritten by a user's edit; a reprivacy pass leaves it as stored.
	// hidden_by is NULL when its location was deleted since the clip, which that deletion's own
	// job reruns.
	if _, err := tx.Exec(ctx, `
		UPDATE tracks SET
			distance_meters = $3, duration_seconds = $4,
			moving_seconds = CASE WHEN NOT drawn THEN $5::int END, end_estimated = $20,
			elevation_gain_m = $6, started_at = $7,
			trajectory = `+trajectorySQL("$8", "$9", "$10", "$19")+`,
			route_edit = CASE WHEN $12 THEN $11::jsonb ELSE route_edit END,
			timezone = COALESCE(NULLIF($21, ''), `+geo.TimezoneAtSQL("$13::float8", "$14::float8", "$2")+`),
			recorded_started_at = $15, recorded_ended_at = $16,
			editable_times = $17,
			hidden_by = (SELECT id FROM privacy_zones WHERE id = NULLIF($18, '')::uuid AND user_id = $2)
		WHERE id = $1 AND user_id = $2
	`, trackID, userID,
		m.distanceM, r.durationS, m.movingS, m.elevationGainM, startedAt,
		pp.simpLons, pp.simpLats, pp.simpTs,
		editJSON, userEdit,
		zonePoint.Lon, zonePoint.Lat,
		recStart, recEnd,
		editable, hiddenBy, pp.simpParts, r.endEstimated, r.timezone,
	); err != nil {
		return fmt.Errorf("update track: %w", err)
	}
	// The places' matches are insert-only (geo.MatchTrack), so a reprocess that removed the
	// only part of a track inside some place has to clear the old matches first.
	if _, err := tx.Exec(ctx, `DELETE FROM track_country WHERE track_id = $1`, trackID); err != nil {
		return err
	}
	if _, err := tx.Exec(ctx, `DELETE FROM track_region WHERE track_id = $1`, trackID); err != nil {
		return err
	}
	if _, err := tx.Exec(ctx, `DELETE FROM track_county WHERE track_id = $1`, trackID); err != nil {
		return err
	}
	if _, err := tx.Exec(ctx, `DELETE FROM track_city WHERE track_id = $1`, trackID); err != nil {
		return err
	}
	if err := tx.Commit(ctx); err != nil {
		return routeSavedError{err} // Postgres may have committed it all the same
	}
	return nil
}

func (r *reprocess) applyCoverage(ctx context.Context, pool *pgxpool.Pool) error {
	trackID, userID, points, oldTiles, newTiles := r.trackID, r.userID, r.points, r.oldTiles, r.newTiles
	// Masks: re-render every tile the new track touches (overwriting in place), then drop
	// the ones it no longer touches. Overwriting rather than clearing first means a tile the
	// track still crosses never goes through a moment with no mask for this track.
	if points != nil {
		if err := fog.RenderTrackMasks(ctx, pool, trackID, points, newTiles); err != nil {
			return fmt.Errorf("render track masks: %w", err)
		}
	}
	if err := fog.RemoveTrackMasks(ctx, pool, trackID, tilesNotIn(oldTiles, newTiles)); err != nil {
		return fmt.Errorf("remove stale masks: %w", err)
	}

	if points != nil {
		if err := geo.MatchTrack(ctx, pool, trackID); err != nil {
			return fmt.Errorf("match admin boundaries: %w", err)
		}
	}

	// Old ∪ new: a tile the reprocess cut the track out of needs recompositing just as much as
	// one it still crosses.
	if err := MarkFogTilesDirty(ctx, pool, userID, mergeTiles(oldTiles, newTiles)); err != nil {
		return fmt.Errorf("mark fog tiles dirty: %w", err)
	}
	return nil
}

// tilesNotIn returns the tiles of a that are absent from b.
func tilesNotIn(a, b [][2]int) [][2]int {
	in := make(map[[2]int]struct{}, len(b))
	for _, t := range b {
		in[t] = struct{}{}
	}
	var out [][2]int
	for _, t := range a {
		if _, ok := in[t]; !ok {
			out = append(out, t)
		}
	}
	return out
}

// EnqueueRouteEdit marks the track pending (and its tiles dirty — markPendingTilesDirty) and
// enqueues its `edit_route` job in one transaction, so a track is never shown Pending
// without a job on its way, nor gets a job while already pending. Returns false when the
// track isn't this user's or already has an edit pending.
//
// splitAt, when set, also splits the track at that point timestamp (§4.7.8) in the same
// transaction — insertSplitPiece — and the job reprocesses both pieces with job.Edit.
// ErrSplitConflict when splitAt is outside the track's own range.
func EnqueueRouteEdit(ctx context.Context, pool *pgxpool.Pool, job EditJob, splitAt *int64) (bool, error) {
	tx, err := pool.Begin(ctx)
	if err != nil {
		return false, err
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op once committed

	tag, err := tx.Exec(ctx, `
		UPDATE tracks SET edit_pending = true
		WHERE id = $1 AND user_id = $2 AND NOT edit_pending
	`, job.TrackID, job.UserID)
	if err != nil {
		return false, err
	}
	if tag.RowsAffected() == 0 {
		return false, nil
	}
	if err := markPendingTilesDirty(ctx, tx, job.UserID, []string{job.TrackID}); err != nil {
		return false, err
	}
	if splitAt != nil {
		if job.SplitID, err = insertSplitPiece(ctx, tx, job.UserID, job.TrackID, *splitAt); err != nil {
			return false, err
		}
	}
	payload, err := json.Marshal(job)
	if err != nil {
		return false, err
	}
	// Pending drops the track from the tracks tiles now, not at the job's first render.
	if err := fog.BumpMapVersion(ctx, tx, job.UserID); err != nil {
		return false, err
	}
	if _, err := tx.Exec(ctx,
		`INSERT INTO jobs (kind, user_id, payload) VALUES ('edit_route', $1, $2)`,
		job.UserID, payload,
	); err != nil {
		return false, err
	}
	return true, tx.Commit(ctx)
}
