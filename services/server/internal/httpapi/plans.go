package httpapi

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"mime"
	"net/http"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/jackc/pgx/v5"

	"github.com/HoldMyTrack/platform/services/server/internal/export"
	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
	"github.com/HoldMyTrack/platform/services/server/internal/parse"
)

// Plans (docs/SPEC.md FR-18, ADR-0052): routes drawn before the journey. A plan is saved in the
// request, with no job: nothing is worked out from it but its line and its length.

const (
	maxPlans = 100
	// maxPlanPositions bounds an account's plans together, points and paths, about 10,000 km along
	// paths: the list carries every plan's route.
	maxPlanPositions = 500_000
	// planSavesPerHour bounds `POST /v2/plans` and `PATCH /v2/plans/{id}` together, per account.
	planSavesPerHour = 200
)

type plan struct {
	ID             string  `json:"id"`
	Name           string  `json:"name"`
	TrackType      string  `json:"track_type"`
	DistanceMeters float64 `json:"distance_meters"`
	// Route is the lines to draw, [lon, lat] positions per stretch, simplified.
	Route     json.RawMessage `json:"route"`
	CreatedAt time.Time       `json:"created_at"`
	UpdatedAt time.Time       `json:"updated_at"`
}

// planDrawing is what plans.drawing holds: what the person drew, to open it again.
type planDrawing struct {
	Points []parse.DrawnPoint `json:"points"`
	Legs   []parse.DrawnLeg   `json:"legs"`
}

type planDetail struct {
	plan
	planDrawing
}

type createPlanRequest struct {
	// ExternalID is the client's own id for the save, so a request sent again is the same plan.
	ExternalID string        `json:"external_id"`
	Name       string        `json:"name"`
	TrackType  string        `json:"track_type"`
	Points     []pathPoint   `json:"points"`
	Legs       []drawnLegReq `json:"legs"`
}

// updatePlanRequest changes what it names. Points and Legs come together. BaseUpdatedAt is the
// updated_at of the plan it was made from: a plan changed since is left as it is.
type updatePlanRequest struct {
	Name          *string       `json:"name"`
	TrackType     *string       `json:"track_type"`
	Points        []pathPoint   `json:"points"`
	Legs          []drawnLegReq `json:"legs"`
	BaseUpdatedAt *time.Time    `json:"base_updated_at"`
}

var (
	errPlanNotFound = errors.New("plan not found")
	errTooManyPlans = accountFailure(http.StatusConflict, "error.plan_limit", "max", maxPlans)
	errPlanChanged  = accountFailure(http.StatusPreconditionFailed, "error.plan_changed")
	errPlansTooLong = accountFailure(http.StatusConflict, "error.plan_points_limit")
)

const planColumns = `id, name, track_type, distance_meters, ST_AsGeoJSON(route, 6)::json->'coordinates', created_at, updated_at`

func scanPlan(row pgx.CollectableRow) (plan, error) {
	var p plan
	err := row.Scan(&p.ID, &p.Name, &p.TrackType, &p.DistanceMeters, &p.Route, &p.CreatedAt, &p.UpdatedAt)
	return p, err
}

// planText trims a plan's name or type and refuses an empty or unusable one.
func planText(w http.ResponseWriter, r *http.Request, v *string, maxLen int, requiredKey, tooLongKey string) bool {
	*v = strings.TrimSpace(*v)
	switch {
	case *v == "":
		httpErrorT(w, r, http.StatusBadRequest, requiredKey)
	case utf8.RuneCountInString(*v) > maxLen:
		httpErrorT(w, r, http.StatusBadRequest, tooLongKey, "max", maxLen)
	case strings.ContainsRune(*v, 0): // Postgres's text can't hold it
		httpErrorT(w, r, http.StatusBadRequest, "error.sync_text_nul")
	default:
		return true
	}
	return false
}

func planName(w http.ResponseWriter, r *http.Request, v *string) bool {
	return planText(w, r, v, maxTrackNameLen, "error.plan_name_required", "error.track_name_too_long")
}

func planType(w http.ResponseWriter, r *http.Request, v *string) bool {
	return planText(w, r, v, maxTrackTypeLen, "error.track_type_required", "error.track_type_too_long")
}

// checkPlanDrawing is a request's drawing, checked; it answers the refusal itself.
func checkPlanDrawing(w http.ResponseWriter, r *http.Request, reqPoints []pathPoint, reqLegs []drawnLegReq) (planDrawing, bool) {
	points, legs, err := drawingOf(reqPoints, reqLegs)
	switch {
	case errors.Is(err, errTooManyDrawnPoints):
		httpErrorT(w, r, http.StatusBadRequest, "error.plan_too_many_points")
	case err != nil:
		writeAPIError(w, err.Error(), http.StatusBadRequest)
	case !parse.HasLine(parse.Drawing{Points: points, Legs: legs}.Route()):
		httpErrorT(w, r, http.StatusBadRequest, "error.drawn_no_line")
	default:
		return planDrawing{Points: points, Legs: legs}, true
	}
	return planDrawing{}, false
}

func (d planDrawing) route() (lons, lats []float64, parts []int32, meters float64) {
	return ingest.PlanRoute(parse.Drawing{Points: d.Points, Legs: d.Legs})
}

// positions counts what maxPlanPositions bounds.
func (d planDrawing) positions() int {
	n := len(d.Points)
	for _, leg := range d.Legs {
		n += len(leg.Path)
	}
	return n
}

// lockPlans makes one account's saves take turns until tx ends, so two at once can't both fit
// under a limit, and a request sent again finds the first one's row.
func lockPlans(ctx context.Context, tx pgx.Tx, userID string) error {
	_, err := tx.Exec(ctx, `SELECT 1 FROM users WHERE id = $1 FOR NO KEY UPDATE`, userID)
	return err
}

// handleListPlans serves `GET /v2/plans`, newest first, as Trips are listed.
func (s *Server) handleListPlans(w http.ResponseWriter, r *http.Request) {
	rows, err := s.pool.Query(r.Context(),
		`SELECT `+planColumns+` FROM plans WHERE user_id = $1 ORDER BY created_at DESC, id DESC`, userIDFromContext(r.Context()))
	var plans []plan
	if err == nil {
		plans, err = pgx.CollectRows(rows, scanPlan)
	}
	if s.writePlanError(w, r, err) {
		return
	}
	if plans == nil {
		plans = []plan{}
	}
	w.Header().Set("Cache-Control", "no-store")
	writeJSON(w, http.StatusOK, plans)
}

// handleGetPlan serves `GET /v2/plans/{id}`: the plan with its drawing.
func (s *Server) handleGetPlan(w http.ResponseWriter, r *http.Request) {
	id, ok := planIDFromPath(w, r)
	if !ok {
		return
	}
	p, err := s.planWithDrawing(r.Context(), userIDFromContext(r.Context()), id)
	if s.writePlanError(w, r, err) {
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	writeJSON(w, http.StatusOK, p)
}

func (s *Server) planWithDrawing(ctx context.Context, userID, id string) (planDetail, error) {
	var p planDetail
	var drawing []byte
	err := s.pool.QueryRow(ctx, `SELECT `+planColumns+`, drawing FROM plans WHERE id = $1 AND user_id = $2`, id, userID).
		Scan(&p.ID, &p.Name, &p.TrackType, &p.DistanceMeters, &p.Route, &p.CreatedAt, &p.UpdatedAt, &drawing)
	if err == nil {
		err = json.Unmarshal(drawing, &p.planDrawing)
	}
	return p, err
}

// handlePlanGPX serves `GET /v2/plans/{id}/gpx`: the plan as drawn, not the simplified route, as a
// GPX track. Not a GPX route, which many navigators plot anew between its points.
func (s *Server) handlePlanGPX(w http.ResponseWriter, r *http.Request) {
	id, ok := planIDFromPath(w, r)
	if !ok || limited(w, r, s.gpxLimiter, "error.gpx_rate_limit") {
		return
	}
	p, err := s.planWithDrawing(r.Context(), userIDFromContext(r.Context()), id)
	if s.writePlanError(w, r, err) {
		return
	}
	var gpx bytes.Buffer
	points := parse.Drawing{Points: p.Points, Legs: p.Legs}.Route()
	if s.writePlanError(w, r, export.WriteGPX(&gpx, export.GPXTrack{Name: p.Name, Type: p.TrackType, Points: points})) {
		return
	}
	w.Header().Set("Content-Type", "application/gpx+xml")
	w.Header().Set("Content-Disposition", mime.FormatMediaType("attachment", map[string]string{"filename": export.Slug(p.Name) + ".gpx"}))
	w.Header().Set("Cache-Control", "no-store")
	if _, err := w.Write(gpx.Bytes()); err != nil && !clientGone(w, r) {
		s.log.Warn("plan gpx send failed", "err", err)
	}
}

// handleCreatePlan serves `POST /v2/plans`: 201 with the new plan, or 200 with the one this
// external_id already saved.
func (s *Server) handleCreatePlan(w http.ResponseWriter, r *http.Request) {
	if limited(w, r, s.planLimiter, "error.plan_rate_limit") {
		return
	}
	r.Body = http.MaxBytesReader(w, r.Body, maxDrawnBodyBytes)
	var req createPlanRequest
	if err := decodeJSON(r.Body, &req); err != nil {
		writeAPIError(w, bodyError(err, "invalid request body"), http.StatusBadRequest)
		return
	}
	if !batchPattern.MatchString(req.ExternalID) {
		writeAPIError(w, `invalid "external_id", want 1 to 64 letters, digits, "_" or "-"`, http.StatusBadRequest)
		return
	}
	if !planName(w, r, &req.Name) || !planType(w, r, &req.TrackType) {
		return
	}
	drawing, ok := checkPlanDrawing(w, r, req.Points, req.Legs)
	if !ok {
		return
	}
	p, created, err := s.createPlan(r.Context(), userIDFromContext(r.Context()), req, drawing)
	if s.writePlanError(w, r, err) {
		return
	}
	status := http.StatusOK
	if created {
		status = http.StatusCreated
	}
	writeJSON(w, status, p)
}

func (s *Server) createPlan(ctx context.Context, userID string, req createPlanRequest, d planDrawing) (p plan, created bool, err error) {
	drawing, err := json.Marshal(d)
	if err != nil {
		return p, false, err
	}
	lons, lats, parts, meters := d.route()
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return p, false, err
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op once committed
	if err := lockPlans(ctx, tx, userID); err != nil {
		return p, false, err
	}
	rows, err := tx.Query(ctx, `SELECT `+planColumns+` FROM plans WHERE user_id = $1 AND external_id = $2`, userID, req.ExternalID)
	if err != nil {
		return p, false, err
	}
	p, err = pgx.CollectExactlyOneRow(rows, scanPlan)
	if !errors.Is(err, pgx.ErrNoRows) {
		return p, false, err
	}
	var count, held int
	if err := tx.QueryRow(ctx, `SELECT count(*), COALESCE(sum(positions), 0) FROM plans WHERE user_id = $1`, userID).Scan(&count, &held); err != nil {
		return p, false, err
	}
	switch {
	case count >= maxPlans:
		return p, false, errTooManyPlans
	case held+d.positions() > maxPlanPositions:
		return p, false, errPlansTooLong
	}
	rows, err = tx.Query(ctx, `
		INSERT INTO plans (user_id, external_id, name, track_type, drawing, positions, distance_meters, route)
		VALUES ($1, $2, $3, $4, $5, $6, $7, `+ingest.PlanRouteSQL("$8", "$9", "$10")+`)
		RETURNING `+planColumns, userID, req.ExternalID, req.Name, req.TrackType, drawing, d.positions(), meters, lons, lats, parts)
	if err != nil {
		return p, false, err
	}
	if p, err = pgx.CollectExactlyOneRow(rows, scanPlan); err != nil {
		return p, false, err
	}
	return p, true, tx.Commit(ctx)
}

// handleUpdatePlan serves `PATCH /v2/plans/{id}`: a new name, type or drawing. It clears
// external_id, which names the save that made the plan: the same drawing saved as a new plan later
// must not be answered with this one, changed since.
func (s *Server) handleUpdatePlan(w http.ResponseWriter, r *http.Request) {
	id, ok := planIDFromPath(w, r)
	if !ok || limited(w, r, s.planLimiter, "error.plan_rate_limit") {
		return
	}
	r.Body = http.MaxBytesReader(w, r.Body, maxDrawnBodyBytes)
	var req updatePlanRequest
	if err := decodeJSON(r.Body, &req); err != nil {
		writeAPIError(w, bodyError(err, "invalid request body"), http.StatusBadRequest)
		return
	}
	if (req.Name != nil && !planName(w, r, req.Name)) || (req.TrackType != nil && !planType(w, r, req.TrackType)) {
		return
	}
	var drawing *planDrawing
	if req.Points != nil || req.Legs != nil {
		d, ok := checkPlanDrawing(w, r, req.Points, req.Legs)
		if !ok {
			return
		}
		drawing = &d
	}
	p, err := s.updatePlan(r.Context(), userIDFromContext(r.Context()), id, req, drawing)
	if s.writePlanError(w, r, err) {
		return
	}
	writeJSON(w, http.StatusOK, p)
}

// updatePlan changes the plan's name and type where req has them, and its drawing unless d is nil.
func (s *Server) updatePlan(ctx context.Context, userID, id string, req updatePlanRequest, d *planDrawing) (p plan, err error) {
	set := `name = COALESCE($3, name), track_type = COALESCE($4, track_type), external_id = NULL, updated_at = now()`
	args := []any{id, userID, req.Name, req.TrackType}
	if d != nil {
		drawing, err := json.Marshal(d)
		if err != nil {
			return p, err
		}
		lons, lats, parts, meters := d.route()
		set += `, drawing = $5, positions = $6, distance_meters = $7, route = ` + ingest.PlanRouteSQL("$8", "$9", "$10")
		args = append(args, drawing, d.positions(), meters, lons, lats, parts)
	}
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return p, err
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op once committed
	if d != nil {
		if err := lockPlans(ctx, tx, userID); err != nil {
			return p, err
		}
		var others int
		if err := tx.QueryRow(ctx, `SELECT COALESCE(sum(positions), 0) FROM plans WHERE user_id = $1 AND id <> $2`, userID, id).Scan(&others); err != nil {
			return p, err
		}
		if others+d.positions() > maxPlanPositions {
			return p, errPlansTooLong
		}
	}
	if req.BaseUpdatedAt != nil {
		var saved time.Time
		if err := tx.QueryRow(ctx, `SELECT updated_at FROM plans WHERE id = $1 AND user_id = $2 FOR UPDATE`, id, userID).Scan(&saved); err != nil {
			return p, err
		}
		if !saved.Equal(*req.BaseUpdatedAt) {
			return p, errPlanChanged
		}
	}
	rows, err := tx.Query(ctx, `UPDATE plans SET `+set+` WHERE id = $1 AND user_id = $2 RETURNING `+planColumns, args...)
	if err != nil {
		return p, err
	}
	if p, err = pgx.CollectExactlyOneRow(rows, scanPlan); err != nil {
		return p, err
	}
	return p, tx.Commit(ctx)
}

// handleDeletePlan serves `DELETE /v2/plans/{id}`, responding 204.
func (s *Server) handleDeletePlan(w http.ResponseWriter, r *http.Request) {
	id, ok := planIDFromPath(w, r)
	if !ok {
		return
	}
	tag, err := s.pool.Exec(r.Context(), `DELETE FROM plans WHERE id = $1 AND user_id = $2`, id, userIDFromContext(r.Context()))
	if err == nil && tag.RowsAffected() == 0 {
		err = errPlanNotFound
	}
	if s.writePlanError(w, r, err) {
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func planIDFromPath(w http.ResponseWriter, r *http.Request) (string, bool) {
	id := r.PathValue("id")
	if !uuidPattern.MatchString(id) {
		writeAPIError(w, errPlanNotFound.Error(), http.StatusNotFound)
		return "", false
	}
	return id, true
}

// writePlanError answers err, reporting whether there was one.
func (s *Server) writePlanError(w http.ResponseWriter, r *http.Request, err error) bool {
	switch {
	case err == nil:
		return false
	case errors.Is(err, pgx.ErrNoRows), errors.Is(err, errPlanNotFound):
		writeAPIError(w, errPlanNotFound.Error(), http.StatusNotFound)
	case errors.Is(err, errTooManyPlans):
		writeAccountFailure(w, r, errTooManyPlans.(*accountError))
	case errors.Is(err, errPlanChanged):
		writeAccountFailure(w, r, errPlanChanged.(*accountError))
	case errors.Is(err, errPlansTooLong):
		writeAccountFailure(w, r, errPlansTooLong.(*accountError))
	case clientGone(w, r):
	default:
		s.log.Error("plan request failed", "err", err)
		httpErrorT(w, r, http.StatusInternalServerError, "error.internal")
	}
	return true
}
