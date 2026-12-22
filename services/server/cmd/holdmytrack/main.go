// cmd/holdmytrack is the one binary, two modes, per docs/ARCHITECTURE.md §1.2 and
// services/server/README.md: `serve`, `work`, `migrate` subcommands, not separate binaries.
package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path"
	"path/filepath"
	"strings"
	"syscall"
	"time"
	// Embeds Go's own copy of the IANA timezone database into the binary — needed for
	// time.LoadLocation(user's stored timezone) to work regardless of whether the deployed
	// image (services/server/Dockerfile's distroless base) happens to carry
	// /usr/share/zoneinfo, rather than depending on that being true.
	_ "time/tzdata"

	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/HoldMyTrack/platform/services/server/internal/bikepaths"
	"github.com/HoldMyTrack/platform/services/server/internal/budget"
	"github.com/HoldMyTrack/platform/services/server/internal/config"
	"github.com/HoldMyTrack/platform/services/server/internal/db"
	"github.com/HoldMyTrack/platform/services/server/internal/geo"
	"github.com/HoldMyTrack/platform/services/server/internal/httpapi"
	"github.com/HoldMyTrack/platform/services/server/internal/imagery"
	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
	"github.com/HoldMyTrack/platform/services/server/internal/mail"
	"github.com/HoldMyTrack/platform/services/server/internal/mapstyle"
	"github.com/HoldMyTrack/platform/services/server/internal/metrics"
	"github.com/HoldMyTrack/platform/services/server/internal/spots"
	"github.com/HoldMyTrack/platform/services/server/internal/stats"
	"github.com/HoldMyTrack/platform/services/server/internal/storage"
	"github.com/HoldMyTrack/platform/services/server/internal/web"
	"github.com/HoldMyTrack/platform/services/server/internal/worker"
)

// gitSHA is set at link time via -ldflags "-X main.gitSHA=..." (services/server/Dockerfile's
// GIT_SHA build arg) — /healthz reports it so a browser tab can detect it's running against a
// stale build, and so a bug report can be tied to the exact commit that produced it. Every log
// line carries it too, so an error in Grafana names the deploy that logged it.
var gitSHA = "unknown"

func main() {
	log := slog.New(slog.NewJSONHandler(os.Stdout, nil)).With("version", gitSHA)
	// For packages that log without a logger passed in (internal/fog's render warnings).
	slog.SetDefault(log)

	if len(os.Args) < 2 {
		fmt.Fprintln(os.Stderr, "usage: holdmytrack <serve|work|migrate|seed-demo-customer|seed-demo-copy|export-demo-tracks|seed-admin-boundaries|build-admin-tiles|seed-timezones|rerender-coverage|import-spots|import-bike-paths|set-admin|stats>")
		os.Exit(2)
	}

	cfg, err := config.Load()
	if err != nil {
		log.Error("config", "err", err)
		os.Exit(1)
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	// db and the object store are separate compose services with their own startup time; retrying
	// here means api/worker/migrate don't need a fragile healthcheck-based `depends_on`
	// condition on the object store specifically (see compose.yaml's comment on that).
	// `work` runs several jobs at once in its main and render lanes, each rendering up to 16
	// tiles side by side (internal/fog's renderParallelism), so it gets a bigger pool than
	// pgx's default.
	var maxConns int32
	if os.Args[1] == "work" {
		maxConns = int32(4 * (cfg.WorkerConcurrency + cfg.WorkerRenderConcurrency))
	}
	var pool *pgxpool.Pool
	err = retry(ctx, log, "db connect", func() (err error) {
		pool, err = db.Open(ctx, cfg.DatabaseURL, maxConns)
		return err
	})
	if err != nil {
		log.Error("db open", "err", err)
		os.Exit(1)
	}
	defer pool.Close()

	switch os.Args[1] {
	case "migrate":
		if err := db.Migrate(ctx, pool); err != nil {
			log.Error("migrate", "err", err)
			os.Exit(1)
		}
		log.Info("migrate: up to date")

	case "serve":
		if cfg.SkipsVerificationInPublic() {
			log.Warn("SKIP_EMAIL_VERIFICATION is on for a deployment others can reach: every signup is verified unchecked; turn it off once the load test is over", "app_base_url", cfg.AppBaseURL)
		}
		store, err := storage.New(cfg.S3Endpoint, cfg.S3AccessKey, cfg.S3SecretKey, cfg.S3Bucket)
		if err != nil {
			log.Error("storage", "err", err)
			os.Exit(1)
		}
		if err := retry(ctx, log, "storage ensure bucket", func() error { return store.EnsureBucket(ctx) }); err != nil {
			log.Error("storage bucket", "err", err)
			os.Exit(1)
		}
		mailer, err := newMailer(cfg, log, "serve")
		if err != nil {
			log.Error("mail", "err", err)
			os.Exit(1)
		}
		webFS, webReload := web.Embedded(), false
		if cfg.WebDevDir != "" {
			webFS, webReload = os.DirFS(cfg.WebDevDir), true
		}
		pages, err := web.New(webFS, webReload, gitSHA, cfg.AppBaseURL)
		if err != nil {
			log.Error("page templates", "err", err)
			os.Exit(1)
		}
		srv := httpapi.New(pool, store, log, mailer, cfg.AppBaseURL, cfg.BasemapOrigin, mapstyle.Satellite{
			Tiles: cfg.SatelliteTiles, TileSize: cfg.SatelliteTileSize, MaxZoom: cfg.SatelliteMaxZoom, Attribution: cfg.SatelliteAttribution,
		}, gitSHA, cfg.SkipEmailVerification, httpapi.GoogleOAuthConfig{
			ClientID: cfg.GoogleClientID, ClientSecret: cfg.GoogleClientSecret, RedirectURL: cfg.GoogleRedirectURL,
		}, httpapi.FacebookOAuthConfig{
			AppID: cfg.FacebookAppID, AppSecret: cfg.FacebookAppSecret, RedirectURL: cfg.FacebookRedirectURL,
		}, httpapi.AppleOAuthConfig{
			ServicesID: cfg.AppleServicesID, BundleID: cfg.AppleBundleID, TeamID: cfg.AppleTeamID,
			KeyID: cfg.AppleKeyID, PrivateKey: cfg.ApplePrivateKey, RedirectURL: cfg.AppleRedirectURL,
		}, pages)
		srv.SetUploadsPerHour(cfg.UploadsPerHour)
		if err := srv.AdoptImports(ctx); err != nil {
			log.Error("imports without a notification not adopted", "err", err)
		}
		srv.SetTilesPerMinute(cfg.TilesPerMinute)
		srv.SetSignupsPerHour(cfg.SignupsPerHour)
		srv.SetTurnstile(cfg.TurnstileSiteKey, cfg.TurnstileSecretKey)
		srv.SetPlaceSearch(cfg.NominatimURL, "HoldMyTrack (+"+cfg.AppBaseURL+")")
		srv.SetPathServer(cfg.BRouterURL)
		httpapi.SetRateLimitsOff(cfg.RateLimitsOff)
		if cfg.RateLimitsOff {
			log.Warn("serve: RATE_LIMITS=off, no request limits apply")
		}
		srv.SetMinAndroidBuild(cfg.MinAndroidBuild)
		srv.SetMinIOSBuild(cfg.MinIOSBuild)
		// No ReadTimeout or WriteTimeout: a 16 MiB upload, a data export's download or a photo
		// over a slow uplink is a legitimate request that takes minutes. ReadHeaderTimeout and IdleTimeout still free a connection
		// that sends nothing useful.
		httpSrv := &http.Server{
			Addr:              cfg.ListenAddr,
			Handler:           srv,
			ReadHeaderTimeout: 10 * time.Second,
			IdleTimeout:       2 * time.Minute,
		}
		metrics.RegisterQueue(pool, log)
		metrics.RegisterStats(pool, log)
		budget.RegisterCollector(pool, cfg.R2DailyBudgetUSD, log)
		go budget.RunFlusher(ctx, pool, log)
		srv.SetBudget(budget.NewGate(pool, cfg.R2DailyBudgetUSD, log))
		metrics.Serve(ctx, cfg.MetricsAddr, log)
		log.Info("serve: listening", "addr", cfg.ListenAddr)
		ln, err := net.Listen("tcp", cfg.ListenAddr)
		if err != nil {
			log.Error("serve", "err", err)
			os.Exit(1)
		}
		if err := serveUntilDone(ctx, httpSrv, ln, 8*time.Second, log); err != nil {
			log.Error("serve", "err", err)
			os.Exit(1)
		}

	case "work":
		store, err := storage.New(cfg.S3Endpoint, cfg.S3AccessKey, cfg.S3SecretKey, cfg.S3Bucket)
		if err != nil {
			log.Error("storage", "err", err)
			os.Exit(1)
		}
		metrics.Serve(ctx, cfg.MetricsAddr, log)
		log.Info("work: polling", "concurrency", cfg.WorkerConcurrency)
		mailer, err := newMailer(cfg, log, "work")
		if err != nil {
			log.Error("mail", "err", err)
			os.Exit(1)
		}
		go mail.RunCheck(ctx, mailer, 5*time.Minute, log)
		notifier := &worker.Notifier{Mailer: mailer, BaseURL: cfg.AppBaseURL}
		go budget.RunFlusher(ctx, pool, log)
		gate := budget.NewGate(pool, cfg.R2DailyBudgetUSD, log)
		watch := imagery.NewWatch(imagery.Config{
			Tiles:   cfg.SatelliteTiles,
			Referer: strings.TrimRight(cfg.AppBaseURL, "/") + "/",
			Token:   cfg.MapTilerServiceToken,
			Limit:   cfg.SatelliteMonthlyRequests,
		}, pool, log)
		if err := worker.Run(ctx, pool, store, log, notifier, gate, watch, cfg.WorkerConcurrency, cfg.WorkerRenderConcurrency); err != nil {
			log.Error("work", "err", err)
			os.Exit(1)
		}

	case "seed-demo-customer":
		// One-time (idempotent — safe to re-run on redeploy) seed of the persistent demo
		// account's track history — httpapi.SeedDemoCustomer's own doc comment explains
		// why this runs here, out of band, rather than per "Try Demo" request. --reset wipes
		// the account's existing tracks first, for when demo_data/ itself changed.
		reset := len(os.Args) == 3 && os.Args[2] == "--reset"
		if len(os.Args) > 3 || (len(os.Args) == 3 && !reset) {
			fmt.Fprintln(os.Stderr, "usage: holdmytrack seed-demo-customer [--reset]")
			os.Exit(2)
		}
		store, err := storage.New(cfg.S3Endpoint, cfg.S3AccessKey, cfg.S3SecretKey, cfg.S3Bucket)
		if err != nil {
			log.Error("storage", "err", err)
			os.Exit(1)
		}
		if err := retry(ctx, log, "storage ensure bucket", func() error { return store.EnsureBucket(ctx) }); err != nil {
			log.Error("storage bucket", "err", err)
			os.Exit(1)
		}
		log.Info("seed-demo-customer: starting", "reset", reset)
		if err := httpapi.SeedDemoCustomer(ctx, pool, store, log, reset); err != nil {
			log.Error("seed-demo-customer", "err", err)
			os.Exit(1)
		}
		log.Info("seed-demo-customer: done")

	case "seed-demo-copy":
		// Fills a fresh, verified account with the Demo Customer's history and Private
		// locations, for an account someone else signs in to, such as App Review's.
		if len(os.Args) != 3 {
			fmt.Fprintln(os.Stderr, "usage: holdmytrack seed-demo-copy <email>")
			os.Exit(2)
		}
		store, err := storage.New(cfg.S3Endpoint, cfg.S3AccessKey, cfg.S3SecretKey, cfg.S3Bucket)
		if err != nil {
			log.Error("storage", "err", err)
			os.Exit(1)
		}
		if err := httpapi.SeedDemoCopy(ctx, pool, store, log, os.Args[2]); err != nil {
			log.Error("seed-demo-copy", "err", err)
			os.Exit(1)
		}
		log.Info("seed-demo-copy: done", "email", os.Args[2])

	case "export-demo-tracks":
		// Writes picked tracks out of this deployment, as their owner sees them, as demo_data/ GPX files for
		// the Demo Customer's history — httpapi.ExportDemoTracks's doc comment has the
		// details. Writes only to the local directory given; the DB and storage are only read.
		if len(os.Args) < 4 {
			fmt.Fprintln(os.Stderr, "usage: holdmytrack export-demo-tracks <out-dir> <track-id>...")
			os.Exit(2)
		}
		store, err := storage.New(cfg.S3Endpoint, cfg.S3AccessKey, cfg.S3SecretKey, cfg.S3Bucket)
		if err != nil {
			log.Error("storage", "err", err)
			os.Exit(1)
		}
		files, err := httpapi.ExportDemoTracks(ctx, pool, store, os.Args[2], os.Args[3:])
		for _, f := range files {
			log.Info("export-demo-tracks: wrote", "file", f)
		}
		if err != nil {
			log.Error("export-demo-tracks", "err", err)
			os.Exit(1)
		}
		log.Info("export-demo-tracks: done", "files", len(files))

	case "rerender-coverage":
		// One-off, on deploying a change to how Fog tiles are drawn (docs/DEPLOY.md):
		// queues a full re-render of every account's tiles, or of one account's with --user;
		// --masks redraws every track's stored masks first, for a change to the stroke.
		// Idempotent. See internal/ingest.RerenderCoverage's doc comment.
		userID, masks := "", false
		for i := 2; i < len(os.Args); i++ {
			switch {
			case os.Args[i] == "--masks":
				masks = true
			case os.Args[i] == "--user" && i+1 < len(os.Args):
				userID = os.Args[i+1]
				i++
			default:
				fmt.Fprintln(os.Stderr, "usage: holdmytrack rerender-coverage [--masks] [--user <id>]")
				os.Exit(2)
			}
		}
		store, err := storage.New(cfg.S3Endpoint, cfg.S3AccessKey, cfg.S3SecretKey, cfg.S3Bucket)
		if err != nil {
			log.Error("storage", "err", err)
			os.Exit(1)
		}
		if err := ingest.RerenderCoverage(ctx, pool, store, log, userID, masks); err != nil {
			log.Error("rerender-coverage", "err", err)
			os.Exit(1)
		}

	case "seed-admin-boundaries":
		// The outlines of Fog's levels, from the extract scripts/boundaries-extract.sh makes
		// (docs/DEPLOY.md §6), and a re-match of every track against them. Safe to re-run: the
		// extract already loaded is skipped unless --force. Reads geo.BoundariesKey from the app
		// bucket, or --file's local copy; --partial takes one with some countries' counties and
		// cities only. See internal/geo.SeedAdminBoundaries's own doc comment.
		var file string
		force, partial := false, false
		for i := 2; i < len(os.Args); i++ {
			switch {
			case os.Args[i] == "--force":
				force = true
			case os.Args[i] == "--partial":
				partial = true
			case os.Args[i] == "--file" && i+1 < len(os.Args):
				file = os.Args[i+1]
				i++
			default:
				fmt.Fprintln(os.Stderr, "usage: holdmytrack seed-admin-boundaries [--force] [--partial] [--file <boundaries.csv.gz>]")
				os.Exit(2)
			}
		}
		var src io.ReadCloser
		name := path.Base(geo.BoundariesKey)
		if file != "" {
			src, err = os.Open(file)
			name = filepath.Base(file)
		} else {
			var store *storage.Store
			if store, err = storage.New(cfg.S3Endpoint, cfg.S3AccessKey, cfg.S3SecretKey, cfg.S3Bucket); err == nil {
				src, err = store.Get(ctx, geo.BoundariesKey)
			}
		}
		if err != nil {
			log.Error("seed-admin-boundaries", "err", err)
			os.Exit(1)
		}
		log.Info("seed-admin-boundaries: starting", "file", name, "force", force, "partial", partial)
		stats, err := geo.SeedAdminBoundaries(ctx, pool, log, src, name, force, partial)
		src.Close()
		if err != nil {
			log.Error("seed-admin-boundaries", "err", err)
			os.Exit(1)
		}
		if stats.Unchanged {
			log.Info("seed-admin-boundaries: already loaded, nothing to do (--force reloads it)", "file", name)
			break
		}
		log.Info("seed-admin-boundaries: done", "countries", stats.Countries, "regions", stats.Regions,
			"counties", stats.Counties, "cities", stats.Cities,
			"skipped_regions", stats.SkippedRegions, "whole_country_regions", stats.WholeCountryRegions,
			"track_countries", stats.TrackCountries, "track_regions", stats.TrackRegions,
			"track_counties", stats.TrackCounties, "track_cities", stats.TrackCities)

	case "build-admin-tiles":
		// Fog's outline tiles from zoom 0 to httpapi.PrebuildMaxZoom, which seed-admin-boundaries
		// leaves empty: run it after a seed, with the site up (docs/DEPLOY.md §6), so no visitor
		// waits on a tile spanning a continent being built. Safe to re-run: a built tile is skipped.
		if len(os.Args) > 2 {
			fmt.Fprintln(os.Stderr, "usage: holdmytrack build-admin-tiles")
			os.Exit(2)
		}
		start := time.Now()
		if err := httpapi.BuildAdminTiles(ctx, pool, log, httpapi.PrebuildMaxZoom, 4); err != nil {
			log.Error("build-admin-tiles", "err", err)
			os.Exit(1)
		}
		log.Info("build-admin-tiles: done", "took", time.Since(start).Round(time.Second))

	case "seed-timezones":
		// The timezone polygons each track's own zone is looked up in (IMPLEMENTATION.md
		// §4.30), from timezone-boundary-builder's release zip (docs/DEPLOY.md §6), and a
		// re-match of every track against them. Safe to re-run: the file already loaded is
		// skipped unless --force. Reads geo.TimezonesKey from the app bucket, or --file's local
		// copy. See internal/geo.SeedTimezones's own doc comment.
		var file string
		force := false
		for i := 2; i < len(os.Args); i++ {
			switch {
			case os.Args[i] == "--force":
				force = true
			case os.Args[i] == "--file" && i+1 < len(os.Args):
				file = os.Args[i+1]
				i++
			default:
				fmt.Fprintln(os.Stderr, "usage: holdmytrack seed-timezones [--force] [--file <timezones-with-oceans.geojson.zip>]")
				os.Exit(2)
			}
		}
		var src io.ReadCloser
		name := path.Base(geo.TimezonesKey)
		if file != "" {
			src, err = os.Open(file)
			name = filepath.Base(file)
		} else {
			var store *storage.Store
			if store, err = storage.New(cfg.S3Endpoint, cfg.S3AccessKey, cfg.S3SecretKey, cfg.S3Bucket); err == nil {
				src, err = store.Get(ctx, geo.TimezonesKey)
			}
		}
		if err != nil {
			log.Error("seed-timezones", "err", err)
			os.Exit(1)
		}
		log.Info("seed-timezones: starting", "file", name, "force", force)
		stats, err := geo.SeedTimezones(ctx, pool, log, src, name, force)
		src.Close()
		if err != nil {
			log.Error("seed-timezones", "err", err)
			os.Exit(1)
		}
		if stats.Unchanged {
			log.Info("seed-timezones: already loaded, nothing to do (--force reloads it)", "file", name)
			break
		}
		log.Info("seed-timezones: done", "zones", stats.Zones, "unknown_zones", len(stats.UnknownZones), "tracks", stats.Tracks)

	case "import-spots":
		// The load, and each quarterly refresh, of the Spots places from an OpenStreetMap extract
		// made off-box (docs/DEPLOY.md §6) — upserted, so safe to re-run. --planet says the file
		// is the whole planet, so the places it doesn't have are retired (docs/SPEC.md FR-14.1). See
		// internal/spots.Import's doc comment.
		args := os.Args[2:]
		planet := len(args) > 0 && args[0] == "--planet"
		if planet {
			args = args[1:]
		}
		if len(args) != 1 {
			fmt.Fprintln(os.Stderr, "usage: holdmytrack import-spots [--planet] <file.geojsonseq>")
			os.Exit(2)
		}
		f, err := os.Open(args[0])
		if err != nil {
			log.Error("import-spots", "err", err)
			os.Exit(1)
		}
		log.Info("import-spots: starting", "file", args[0], "planet", planet)
		stats, err := spots.Import(ctx, pool, log, f, planet)
		f.Close()
		if err != nil {
			log.Error("import-spots", "err", err, "imported", stats.Imported, "changed", stats.Changed)
			os.Exit(1)
		}
		log.Info("import-spots: done", "imported", stats.Imported, "changed", stats.Changed,
			"retired", stats.Retired, "skipped", stats.Skipped, "near_viewpoint", stats.NearViewpoint)

	case "import-bike-paths":
		// The load, and each refresh, of the Bike paths and Shared paths overlay from an
		// OpenStreetMap extract made off-box (docs/DEPLOY.md §6) — upserted, so safe to re-run.
		// --planet says the file is the whole planet, so the ways it doesn't have are deleted.
		// See internal/bikepaths.Import's doc comment.
		args := os.Args[2:]
		planet := len(args) > 0 && args[0] == "--planet"
		if planet {
			args = args[1:]
		}
		if len(args) != 1 {
			fmt.Fprintln(os.Stderr, "usage: holdmytrack import-bike-paths [--planet] <file.geojsonseq>")
			os.Exit(2)
		}
		f, err := os.Open(args[0])
		if err != nil {
			log.Error("import-bike-paths", "err", err)
			os.Exit(1)
		}
		log.Info("import-bike-paths: starting", "file", args[0], "planet", planet)
		stats, err := bikepaths.Import(ctx, pool, log, f, planet)
		f.Close()
		if err != nil {
			log.Error("import-bike-paths", "err", err, "imported", stats.Imported, "changed", stats.Changed)
			os.Exit(1)
		}
		log.Info("import-bike-paths: done", "imported", stats.Imported, "changed", stats.Changed,
			"deleted", stats.Deleted, "skipped", stats.Skipped)

	case "set-admin":
		// Grants or revokes the admin panel (/admin, FR-11) — deliberately a shell-only
		// operation: nothing on the web can make an account an admin.
		if len(os.Args) != 4 || (os.Args[3] != "true" && os.Args[3] != "false") {
			fmt.Fprintln(os.Stderr, "usage: holdmytrack set-admin <email> true|false")
			os.Exit(2)
		}
		admin := os.Args[3] == "true"
		if err := httpapi.SetAdmin(ctx, pool, os.Args[2], admin); err != nil {
			log.Error("set-admin", "err", err)
			os.Exit(1)
		}
		log.Info("set-admin: done", "email", os.Args[2], "admin", admin)

	case "stats":
		// Prints the daily service statistics (IMPLEMENTATION.md §4.32): the newest day's,
		// one day's, or a key's series. Only reads, except --take (docs/DEVELOPMENT.md).
		err := stats.RunCLI(ctx, pool, os.Args[2:], os.Stdout, time.Now())
		if errors.Is(err, stats.ErrUsage) {
			fmt.Fprintln(os.Stderr, stats.Usage)
			os.Exit(2)
		}
		if err != nil {
			log.Error("stats", "err", err)
			os.Exit(1)
		}

	default:
		fmt.Fprintf(os.Stderr, "unknown subcommand %q; want serve, work, migrate, seed-demo-customer, seed-demo-copy, export-demo-tracks, rerender-coverage, seed-admin-boundaries, build-admin-tiles, seed-timezones, import-spots, import-bike-paths, set-admin, or stats\n", os.Args[1])
		os.Exit(2)
	}
	// What a one-off subcommand asked of the object store counts toward the day's R2 budget
	// too; serve and work have flushed theirs as they stopped.
	if err := budget.Flush(context.Background(), pool); err != nil {
		log.Error("budget flush", "err", err)
	}
}

// retry gives dependency services (db, object store) room to finish starting up without requiring
// a healthcheck for each one specifically. 15 attempts at 2s apart is 30s, comfortably past
// a cold `docker compose up` on this stack.
func retry(ctx context.Context, log *slog.Logger, what string, fn func() error) error {
	const attempts = 15
	const delay = 2 * time.Second
	var err error
	for i := 1; i <= attempts; i++ {
		if err = fn(); err == nil {
			return nil
		}
		log.Warn("retrying", "what", what, "attempt", i, "err", err)
		select {
		case <-time.After(delay):
		case <-ctx.Done():
			return ctx.Err()
		}
	}
	return fmt.Errorf("%s: giving up after %d attempts: %w", what, attempts, err)
}

// serveUntilDone serves on ln until ctx is cancelled, then shuts down, returning once requests
// still running have finished or drain has passed. Serve returns as soon as Shutdown starts,
// so this waits for the drain itself: returning then let main close the pool under requests
// still running, and the process exit cut them off. 8 s (main's drain) fits inside docker
// stop's default 10 s grace.
func serveUntilDone(ctx context.Context, srv *http.Server, ln net.Listener, drain time.Duration, log *slog.Logger) error {
	drained := make(chan struct{})
	go func() {
		defer close(drained)
		<-ctx.Done()
		shutdownCtx, cancel := context.WithTimeout(context.Background(), drain)
		defer cancel()
		if err := srv.Shutdown(shutdownCtx); err != nil {
			log.Error("serve: shutdown", "err", err)
		}
	}()
	if err := srv.Serve(ln); err != nil && err != http.ErrServerClosed {
		return err
	}
	<-drained
	return nil
}

// newMailer is the account emails' sender, for `serve` (verification, reset) and `work` (a
// finished data export). Bodies go to the log only off a real deployment; on one, mail left
// unconfigured is a misconfiguration worth a warning at start, not a reason to log live account
// links.
func newMailer(cfg config.Config, log *slog.Logger, mode string) (mail.Sender, error) {
	// SMTP_FROM falls back to SMTP_USERNAME: the account authenticating is usually the one
	// sending.
	smtpFrom := cfg.SMTPFrom
	if smtpFrom == "" {
		smtpFrom = cfg.SMTPUsername
	}
	mc := mail.Config{
		ZeptoMailURL: cfg.ZeptoMailURL, ZeptoMailToken: cfg.ZeptoMailToken,
		SMTPHost: cfg.SMTPHost, SMTPPort: cfg.SMTPPort, SMTPUsername: cfg.SMTPUsername, SMTPPassword: cfg.SMTPPassword,
		From: smtpFrom,
	}
	realDeployment := strings.HasPrefix(cfg.AppBaseURL, "https://")
	if realDeployment && !mc.Configured() {
		log.Warn(mode + ": neither ZEPTOMAIL_TOKEN nor SMTP_HOST set; account emails will not be sent")
	}
	return mail.New(mc, !realDeployment, log)
}
