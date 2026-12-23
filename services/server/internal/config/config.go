// Package config reads the environment variables compose.yaml's backend services pass in:
// env vars, not a config file, as for the web client (root .env.example).
package config

import (
	"crypto/ecdsa"
	"crypto/x509"
	"encoding/base64"
	"encoding/pem"
	"fmt"
	"net"
	"net/url"
	"os"
	"strconv"
	"strings"
)

// Config is everything serve/work/migrate need to reach Postgres and the object store.
type Config struct {
	DatabaseURL string
	S3Endpoint  string
	S3Bucket    string
	S3AccessKey string
	S3SecretKey string
	// ListenAddr is only read by `serve`.
	ListenAddr string
	// MetricsAddr is where `serve` and `work` answer GET /metrics (internal/metrics). Empty,
	// the default, serves none; compose.prod.yml sets it for the Alloy service to scrape.
	MetricsAddr string
	// ZeptoMail* and SMTP* are all optional: with neither ZeptoMailToken nor SMTPHost set,
	// internal/mail logs instead of sending (mail.New). Read by `serve` and `work`, which mails a
	// finished data export.
	ZeptoMailURL   string
	ZeptoMailToken string
	SMTPHost       string
	SMTPPort       string
	SMTPUsername   string
	SMTPPassword   string
	SMTPFrom       string
	// AppBaseURL is the app's own origin: the links in its emails point there, and one on this
	// machine (IsLocal) lets the dev servers' origins call the API (httpapi's devOrigins). Read
	// by `serve` and `work`.
	AppBaseURL string
	// BasemapOrigin is where the basemap archive, fonts and sprites actually live — the
	// origin the served style document (internal/mapstyle, ARCHITECTURE.md §2.1) resolves
	// its asset URLs against. Mirrors the web client's VITE_BASEMAP_ORIGIN
	// (apps/web/src/map/config.ts's basemapOrigin) and defaults the same way it does: the
	// app's own origin, since every deployment that bundles the basemap alongside itself
	// serves it from there. Set it only for a deployment reading the archive from object
	// storage or a CDN. Only read by `serve`.
	BasemapOrigin string
	// Satellite* are the deployment's satellite imagery (docs/SPEC.md FR-4.10, docs/IMPLEMENTATION.md §4.26), which
	// the served style document hands native clients: an XYZ tile template with the provider's
	// key in it, the deepest zoom it serves, and the credit its terms require. Mirrors the web
	// client's VITE_SATELLITE_* (apps/web/src/map/config.ts's satelliteSource), and compose.prod.yml
	// passes the same values to both. An empty SatelliteTiles means no imagery: the style has no
	// satellite source and clients show no switch. The worker reads SatelliteTiles too, to probe
	// the imagery (internal/imagery).
	SatelliteTiles       string
	SatelliteTileSize    int
	SatelliteMaxZoom     int
	SatelliteAttribution string
	// MapTilerServiceToken reads the imagery's usage from MapTiler's Analytics API, and
	// SatelliteMonthlyRequests is the plan's monthly allowance it's compared with (internal/imagery,
	// docs/IMPLEMENTATION.md §4.26). The worker pauses imagery near the allowance; without both it
	// decides on its tile probe alone.
	MapTilerServiceToken string
	// NominatimURL is where the map's place search sends each search (internal/placesearch):
	// the OpenStreetMap Foundation's by default. "off" leaves the outlines alone answering.
	NominatimURL             string
	SatelliteMonthlyRequests int64
	// BRouterURL is the path server drawing asks for its legs (internal/pathserver). "off", the
	// default, answers every leg as unavailable.
	BRouterURL string
	// SkipEmailVerification bypasses the email-verification gate (docs/SPEC.md FR-1.8): every
	// new signup is created already verified, and no verification email is sent. The dev stack
	// turns it on, so its tests and a developer reach the map with no mailbox; on a real
	// deployment only a load test's throwaway override does (docs/PERFORMANCE.md), and `serve`
	// warns while it's on there (SkipsVerificationInPublic). Only read by `serve`.
	SkipEmailVerification bool
	// Google* configure "Sign in with Google" (docs/SPEC.md FR-1.9). An empty GoogleClientID
	// turns the feature off entirely — GET /v2/auth/providers reports it unavailable and the
	// web client hides the button — so, like SMTP_HOST, leaving these unset is a working
	// default rather than a half-configured one. GoogleRedirectURL defaults to AppBaseURL's
	// own /v2/auth/google/callback, right for any deployment serving the app and the API
	// from one origin (docs/IMPLEMENTATION.md §5.8); local dev overrides it because Vite (5173) and the API
	// (8080) are separate origins there. Only read by `serve`.
	GoogleClientID     string
	GoogleClientSecret string
	GoogleRedirectURL  string
	// Facebook* configure "Sign in with Facebook" (docs/SPEC.md FR-1.10) exactly as Google*
	// configure Google's: an empty FacebookAppID turns it off, and FacebookRedirectURL
	// defaults to AppBaseURL's own /v2/auth/facebook/callback. Only read by `serve`.
	FacebookAppID       string
	FacebookAppSecret   string
	FacebookRedirectURL string
	// Turnstile* turn on Cloudflare Turnstile on the /signup page (docs/SPEC.md FR-1.1). An
	// empty TurnstileSiteKey turns it off. Only read by `serve`.
	TurnstileSiteKey   string
	TurnstileSecretKey string
	// Apple* configure "Sign in with Apple" (docs/SPEC.md FR-1.11). An empty AppleServicesID,
	// the web's client id, turns it off; AppleBundleID, the iOS app's, adds the native
	// endpoint. Either needs the team, and the Sign in with Apple key's id and private key
	// (the .p8 file), which sign each request's client secret. AppleRedirectURL defaults to
	// AppBaseURL's own /v2/auth/apple/callback. Only read by `serve`.
	AppleServicesID  string
	AppleBundleID    string
	AppleTeamID      string
	AppleKeyID       string
	ApplePrivateKey  *ecdsa.PrivateKey
	AppleRedirectURL string
	// WebDevDir, when set, is a checkout's services/server/internal/web directory that `serve`
	// reads page templates and their stylesheet from, re-parsing on every request, instead
	// of the copies embedded in the binary — so editing a page in dev needs no image rebuild
	// (compose.yaml bind-mounts it). Empty everywhere else.
	WebDevDir string
	// WorkerConcurrency is how many main-lane jobs `work` runs at once (internal/worker's Run),
	// never more than one per account. The jobs are mostly waiting on object storage, so this
	// is bounded by memory, not CPU count (IMPLEMENTATION.md §5.2). Only read by `work`.
	WorkerConcurrency int
	// WorkerRenderConcurrency is how many render_fog jobs `work` runs at once, in a lane of
	// their own beside the main lane's WorkerConcurrency (internal/worker's Run), never more
	// than one per account. Only read by `work`.
	WorkerRenderConcurrency int
	// UploadsPerHour is how many files one account may upload in an hour (internal/httpapi's
	// defaultUploadsPerHour). Raised only on a load test's target. Only read by `serve`.
	UploadsPerHour int
	// TilesPerMinute is how many tile requests one account may make in a minute
	// (internal/httpapi's defaultTilesPerMinute). Raised only on a load test's target. Only
	// read by `serve`.
	TilesPerMinute int
	// SignupsPerHour is how many accounts one address may create with an email and password
	// in an hour (internal/httpapi's defaultSignupsPerHour). Raised only while a load test
	// creates its accounts. Only read by `serve`.
	SignupsPerHour int
	// RateLimitsOff turns every per-account and per-address request limit off
	// (internal/httpapi's SetRateLimitsOff), from RATE_LIMITS=off. Local development only:
	// Load refuses it unless AppBaseURL is local. Only read by `serve`.
	RateLimitsOff bool
	// R2DailyBudgetUSD is the daily R2 budget in US dollars (internal/budget, docs/DEPLOY.md
	// §4): what every account together may spend on object store requests in a UTC day before
	// the service starts giving things up. Read by `serve` and `work`.
	R2DailyBudgetUSD float64
	// MinAndroidBuild is the oldest Android versionCode the API still answers (internal/httpapi's
	// SetMinAndroidBuild, docs/DEPLOY.md §4); 0, the default, answers every build. Only read
	// by `serve`.
	MinAndroidBuild int
	// MinIOSBuild is the same for the iOS app's build number (SetMinIOSBuild).
	MinIOSBuild int
}

func Load() (Config, error) {
	c := Config{
		DatabaseURL:    env("DATABASE_URL", ""),
		S3Endpoint:     env("S3_ENDPOINT", ""),
		S3Bucket:       env("S3_BUCKET", "holdmytrack-dev"),
		S3AccessKey:    env("S3_ACCESS_KEY", ""),
		S3SecretKey:    env("S3_SECRET_KEY", ""),
		ListenAddr:     env("LISTEN_ADDR", ":8080"),
		MetricsAddr:    env("METRICS_ADDR", ""),
		ZeptoMailURL:   env("ZEPTOMAIL_API_URL", "https://api.zeptomail.com/v1.1/email"),
		ZeptoMailToken: env("ZEPTOMAIL_TOKEN", ""),
		SMTPHost:       env("SMTP_HOST", ""),
		SMTPPort:       env("SMTP_PORT", "587"),
		SMTPUsername:   env("SMTP_USERNAME", ""),
		SMTPPassword:   env("SMTP_PASSWORD", ""),
		SMTPFrom:       env("SMTP_FROM", ""),
		AppBaseURL:     env("APP_BASE_URL", "http://localhost:5173"),
	}
	c.SkipEmailVerification = env("SKIP_EMAIL_VERIFICATION", "") == "true"
	if c.BasemapOrigin = env("BASEMAP_ORIGIN", ""); c.BasemapOrigin == "" {
		// Deliberately derived from AppBaseURL rather than given its own default, for the
		// same reason auth_session.go derives the session cookie's Secure flag from it: two env
		// vars that must agree are two env vars that can disagree.
		c.BasemapOrigin = c.AppBaseURL
	}
	c.SatelliteTiles = env("SATELLITE_TILES", "")
	c.SatelliteAttribution = env("SATELLITE_ATTRIBUTION", "")
	c.MapTilerServiceToken = env("MAPTILER_SERVICE_TOKEN", "")
	if v := env("SATELLITE_MONTHLY_REQUESTS", ""); v != "" {
		n, err := strconv.ParseInt(v, 10, 64)
		if err != nil || n <= 0 {
			return c, fmt.Errorf("config: SATELLITE_MONTHLY_REQUESTS must be a positive integer, got %q", v)
		}
		c.SatelliteMonthlyRequests = n
	}
	// MapTiler Satellite's tile size and deepest level, the web client's defaults too.
	var err error
	if c.NominatimURL, err = serviceURL("NOMINATIM_URL", "https://nominatim.openstreetmap.org"); err != nil {
		return c, err
	}
	if c.BRouterURL, err = serviceURL("BROUTER_URL", "off"); err != nil {
		return c, err
	}
	if c.SatelliteTileSize, err = positiveInt("SATELLITE_TILE_SIZE", 512); err != nil {
		return c, err
	}
	if c.SatelliteMaxZoom, err = positiveInt("SATELLITE_MAXZOOM", 18); err != nil {
		return c, err
	}
	if c.WorkerConcurrency, err = positiveInt("WORKER_CONCURRENCY", 4); err != nil {
		return c, err
	}
	if c.WorkerRenderConcurrency, err = positiveInt("WORKER_RENDER_CONCURRENCY", 2); err != nil {
		return c, err
	}
	if c.UploadsPerHour, err = positiveInt("UPLOADS_PER_HOUR", 100); err != nil {
		return c, err
	}
	if c.TilesPerMinute, err = positiveInt("TILES_PER_MINUTE", 1200); err != nil {
		return c, err
	}
	if c.SignupsPerHour, err = positiveInt("SIGNUPS_PER_HOUR", 5); err != nil {
		return c, err
	}
	if c.RateLimitsOff, err = rateLimitsOff(c.AppBaseURL); err != nil {
		return c, err
	}
	if c.R2DailyBudgetUSD, err = positiveFloat("R2_DAILY_BUDGET_USD", 2); err != nil {
		return c, err
	}
	if v := env("MIN_ANDROID_BUILD", ""); v != "" {
		if c.MinAndroidBuild, err = strconv.Atoi(v); err != nil || c.MinAndroidBuild < 0 {
			return c, fmt.Errorf("config: MIN_ANDROID_BUILD must be a versionCode, 0 or more, got %q", v)
		}
	}
	if v := env("MIN_IOS_BUILD", ""); v != "" {
		if c.MinIOSBuild, err = strconv.Atoi(v); err != nil || c.MinIOSBuild < 0 {
			return c, fmt.Errorf("config: MIN_IOS_BUILD must be a build number, 0 or more, got %q", v)
		}
	}
	c.WebDevDir = env("WEB_DEV_DIR", "")
	c.GoogleClientID = env("GOOGLE_CLIENT_ID", "")
	c.GoogleClientSecret = env("GOOGLE_CLIENT_SECRET", "")
	if c.GoogleRedirectURL = env("GOOGLE_REDIRECT_URL", ""); c.GoogleRedirectURL == "" {
		c.GoogleRedirectURL = c.AppBaseURL + "/v2/auth/google/callback"
	}
	if c.GoogleClientID != "" && c.GoogleClientSecret == "" {
		return c, fmt.Errorf("config: GOOGLE_CLIENT_SECRET is required when GOOGLE_CLIENT_ID is set")
	}
	c.FacebookAppID = env("FACEBOOK_APP_ID", "")
	c.FacebookAppSecret = env("FACEBOOK_APP_SECRET", "")
	if c.FacebookRedirectURL = env("FACEBOOK_REDIRECT_URL", ""); c.FacebookRedirectURL == "" {
		c.FacebookRedirectURL = c.AppBaseURL + "/v2/auth/facebook/callback"
	}
	if c.FacebookAppID != "" && c.FacebookAppSecret == "" {
		return c, fmt.Errorf("config: FACEBOOK_APP_SECRET is required when FACEBOOK_APP_ID is set")
	}
	c.TurnstileSiteKey = env("TURNSTILE_SITE_KEY", "")
	c.TurnstileSecretKey = env("TURNSTILE_SECRET_KEY", "")
	if c.TurnstileSiteKey != "" && c.TurnstileSecretKey == "" {
		return c, fmt.Errorf("config: TURNSTILE_SECRET_KEY is required when TURNSTILE_SITE_KEY is set")
	}
	c.AppleServicesID = env("APPLE_SERVICES_ID", "")
	c.AppleBundleID = env("APPLE_BUNDLE_ID", "")
	c.AppleTeamID = env("APPLE_TEAM_ID", "")
	c.AppleKeyID = env("APPLE_KEY_ID", "")
	if c.AppleRedirectURL = env("APPLE_REDIRECT_URL", ""); c.AppleRedirectURL == "" {
		c.AppleRedirectURL = c.AppBaseURL + "/v2/auth/apple/callback"
	}
	if c.AppleServicesID != "" || c.AppleBundleID != "" {
		if c.AppleServicesID == "" {
			return c, fmt.Errorf("config: APPLE_SERVICES_ID is required when APPLE_BUNDLE_ID is set")
		}
		if c.AppleTeamID == "" || c.AppleKeyID == "" {
			return c, fmt.Errorf("config: APPLE_TEAM_ID and APPLE_KEY_ID are required when APPLE_SERVICES_ID is set")
		}
		if c.ApplePrivateKey, err = applePrivateKey(env("APPLE_PRIVATE_KEY", "")); err != nil {
			return c, fmt.Errorf("config: APPLE_PRIVATE_KEY: %w", err)
		}
	}
	if c.DatabaseURL == "" {
		// Built from the POSTGRES_* Compose-interpolation vars in .env.example, the same
		// values db's compose service is configured with, rather than requiring a second
		// full DSN to be kept in sync by hand.
		user := env("POSTGRES_USER", "holdmytrack")
		pass := env("POSTGRES_PASSWORD", "holdmytrack")
		name := env("POSTGRES_DB", "holdmytrack")
		host := env("POSTGRES_HOST", "db")
		port := env("POSTGRES_PORT_INTERNAL", "5432") // container-internal, not the published host port
		c.DatabaseURL = databaseURL(user, pass, host, port, name)
	}
	if c.S3Endpoint == "" {
		return c, fmt.Errorf("config: S3_ENDPOINT is required")
	}
	return c, nil
}

// rateLimitsOff reads RATE_LIMITS, "on" (the default) or "off". Off is refused for an
// appBaseURL that isn't local, so a development .env copied to a server can't take the
// limits away there.
func rateLimitsOff(appBaseURL string) (bool, error) {
	switch v := env("RATE_LIMITS", "on"); v {
	case "on":
		return false, nil
	case "off":
		if !IsLocal(appBaseURL) {
			return false, fmt.Errorf("config: RATE_LIMITS=off is for local development only, and APP_BASE_URL is %q", appBaseURL)
		}
		return true, nil
	default:
		return false, fmt.Errorf("config: RATE_LIMITS must be on or off, got %q", v)
	}
}

// SkipsVerificationInPublic reports a deployment others can reach that skips email
// verification: a load test's override left behind lets anyone claim any address.
func (c Config) SkipsVerificationInPublic() bool {
	return c.SkipEmailVerification && !IsLocal(c.AppBaseURL)
}

// IsLocal reports an APP_BASE_URL on this machine: local development, never a deployment.
func IsLocal(rawURL string) bool {
	u, err := url.Parse(rawURL)
	if err != nil {
		return false
	}
	switch u.Hostname() {
	case "localhost", "127.0.0.1", "::1":
		return true
	}
	return false
}

func positiveInt(key string, def int) (int, error) {
	v, ok := os.LookupEnv(key)
	if !ok || v == "" {
		return def, nil
	}
	n, err := strconv.Atoi(v)
	if err != nil || n <= 0 {
		return 0, fmt.Errorf("config: %s must be a positive integer, got %q", key, v)
	}
	return n, nil
}

// positiveFloat reads key as a number above 0, def when unset.
func positiveFloat(key string, def float64) (float64, error) {
	v := os.Getenv(key)
	if v == "" {
		return def, nil
	}
	f, err := strconv.ParseFloat(v, 64)
	if err != nil || !(f > 0) {
		return 0, fmt.Errorf("config: %s must be a number above 0, got %q", key, v)
	}
	return f, nil
}

func env(key, def string) string {
	if v, ok := os.LookupEnv(key); ok && v != "" {
		return v
	}
	return def
}

// applePrivateKey reads a Sign in with Apple key: the .p8 file's PEM, its newlines real or
// written as \n so it fits one line of an env file, or just the base64 between its header lines.
func applePrivateKey(v string) (*ecdsa.PrivateKey, error) {
	v = strings.TrimSpace(strings.ReplaceAll(v, `\n`, "\n"))
	if v == "" {
		return nil, fmt.Errorf("required when APPLE_SERVICES_ID is set")
	}
	var der []byte
	if block, _ := pem.Decode([]byte(v)); block != nil {
		der = block.Bytes
	} else {
		var err error
		if der, err = base64.StdEncoding.DecodeString(strings.Join(strings.Fields(v), "")); err != nil {
			return nil, fmt.Errorf("neither PEM nor base64")
		}
	}
	key, err := x509.ParsePKCS8PrivateKey(der)
	if err != nil {
		return nil, err
	}
	ec, ok := key.(*ecdsa.PrivateKey)
	if !ok {
		return nil, fmt.Errorf("not an EC key")
	}
	return ec, nil
}

// databaseURL is the connection URL for these parts, each escaped: a generated password
// (openssl rand -base64) can hold "/", "+" or "=", and one with "@", "?", "#" or "%" set by
// hand would otherwise split the URL somewhere else.
func databaseURL(user, pass, host, port, name string) string {
	u := url.URL{
		Scheme:   "postgres",
		User:     url.UserPassword(user, pass),
		Host:     net.JoinHostPort(host, port),
		Path:     "/" + name,
		RawQuery: "sslmode=disable",
	}
	return u.String()
}

// serviceURL reads the address of a service the API asks, def when unset: "off", in any case, is
// none, and anything else must be an http or https URL without a query. A value that only fails
// when a request is sent would fail every one, each error quoting what was asked into the logs.
func serviceURL(name, def string) (string, error) {
	v := env(name, def)
	if strings.EqualFold(strings.TrimSpace(v), "off") {
		return "", nil
	}
	v = strings.TrimSuffix(v, "/")
	u, err := url.Parse(v)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" || u.RawQuery != "" || u.Fragment != "" {
		return "", fmt.Errorf("config: %s must be an http or https URL without a query, or off, got %q", name, v)
	}
	return v, nil
}
