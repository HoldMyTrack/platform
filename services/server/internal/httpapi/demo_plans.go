package httpapi

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"path"
	"strings"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
	"github.com/HoldMyTrack/platform/services/server/internal/parse"
)

// demoPlanDir is the demo_data/ subdirectory the plans' drawings are in, a directory for the
// reason demoPhotoDir is one.
const demoPlanDir = "plans"

// demoManifestPlan is one plan the seed gives the account (docs/SPEC.md FR-18). File, in
// demoPlanDir, is what plans.drawing holds. Private locations don't cut a plan, so one that
// reaches into its owner's must not be added: demo_data/ is public. CreatedAt orders the list.
type demoManifestPlan struct {
	File      string    `json:"file"`
	Name      string    `json:"name"`
	Type      string    `json:"type"`
	CreatedAt time.Time `json:"created_at"`
}

// readDemoPlan reads a plan's drawing, held to the rules a request's is.
func readDemoPlan(fsys fs.FS, file string) (planDrawing, error) {
	b, err := fs.ReadFile(fsys, path.Join(demoPlanDir, file))
	if err != nil {
		return planDrawing{}, err
	}
	var raw struct {
		Points []pathPoint   `json:"points"`
		Legs   []drawnLegReq `json:"legs"`
	}
	if err := json.Unmarshal(b, &raw); err != nil {
		return planDrawing{}, err
	}
	points, legs, err := drawingOf(raw.Points, raw.Legs)
	if err != nil {
		return planDrawing{}, err
	}
	if !parse.HasLine(parse.Drawing{Points: points, Legs: legs}.Route()) {
		return planDrawing{}, errors.New("no line")
	}
	return planDrawing{Points: points, Legs: legs}, nil
}

// checkDemoPlans refuses what the API would, a plan with no date, and a file listed twice, since
// the file's name is what a re-run finds the plan by.
func checkDemoPlans(fsys fs.FS, plans []demoManifestPlan) error {
	if len(plans) > maxPlans {
		return fmt.Errorf("%d plans, over the limit of %d", len(plans), maxPlans)
	}
	files := map[string]bool{}
	positions := 0
	for _, p := range plans {
		switch {
		case strings.TrimSpace(p.Name) == "" || len([]rune(p.Name)) > maxTrackNameLen:
			return fmt.Errorf("plan %q: name must be 1–%d characters", p.File, maxTrackNameLen)
		case strings.TrimSpace(p.Type) == "" || len([]rune(p.Type)) > maxTrackTypeLen:
			return fmt.Errorf("plan %q: type must be 1–%d characters", p.File, maxTrackTypeLen)
		case p.CreatedAt.IsZero():
			return fmt.Errorf("plan %q needs created_at", p.File)
		case files[p.File]:
			return fmt.Errorf("plan file %q is listed twice", p.File)
		}
		files[p.File] = true
		d, err := readDemoPlan(fsys, p.File)
		if err != nil {
			return fmt.Errorf("plan %q: %w", p.File, err)
		}
		positions += d.positions()
	}
	if positions > maxPlanPositions {
		return fmt.Errorf("the plans hold %d positions, over the limit of %d", positions, maxPlanPositions)
	}
	return nil
}

// seedDemoPlans gives the account the manifest's plans, each found again by its file's name, so a
// re-run fixes one that drifted. A plan the manifest doesn't name is left alone; --reset is what
// removes those.
func seedDemoPlans(ctx context.Context, pool *pgxpool.Pool, fsys fs.FS, userID string, plans []demoManifestPlan) error {
	for _, p := range plans {
		d, err := readDemoPlan(fsys, p.File)
		if err != nil {
			return fmt.Errorf("plan %q: %w", p.File, err)
		}
		drawing, err := json.Marshal(d)
		if err != nil {
			return fmt.Errorf("plan %q: %w", p.File, err)
		}
		lons, lats, parts, meters := d.route()
		if _, err := pool.Exec(ctx, `
			INSERT INTO plans (user_id, external_id, name, track_type, drawing, positions, distance_meters, created_at, updated_at, route)
			VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $8, `+ingest.PlanRouteSQL("$9", "$10", "$11")+`)
			ON CONFLICT (user_id, external_id) DO UPDATE SET name = EXCLUDED.name, track_type = EXCLUDED.track_type,
				drawing = EXCLUDED.drawing, positions = EXCLUDED.positions, distance_meters = EXCLUDED.distance_meters,
				created_at = EXCLUDED.created_at, updated_at = EXCLUDED.updated_at, route = EXCLUDED.route`,
			userID, "demo-plan/"+p.File, p.Name, p.Type, drawing, d.positions(), meters, p.CreatedAt, lons, lats, parts); err != nil {
			return fmt.Errorf("plan %q: %w", p.File, err)
		}
	}
	return nil
}
