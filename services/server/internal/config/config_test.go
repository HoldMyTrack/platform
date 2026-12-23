package config

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"encoding/base64"
	"encoding/pem"
	"strings"
	"testing"

	"github.com/jackc/pgx/v5/pgconn"
)

func TestRateLimitsOff(t *testing.T) {
	t.Setenv("S3_ENDPOINT", "http://rustfs:9000")
	cases := []struct {
		value, baseURL string
		off, fails     bool
	}{
		{"", "https://holdmytrack.app", false, false},
		{"on", "https://holdmytrack.app", false, false},
		{"off", "http://localhost:5173", true, false},
		{"off", "http://127.0.0.1:8080", true, false},
		{"off", "http://[::1]:8080", true, false},
		{"off", "https://holdmytrack.app", false, true},
		{"off", "http://localhost.holdmytrack.app", false, true},
		{"no", "http://localhost:5173", false, true},
	}
	for _, c := range cases {
		t.Setenv("RATE_LIMITS", c.value)
		t.Setenv("APP_BASE_URL", c.baseURL)
		cfg, err := Load()
		if (err != nil) != c.fails {
			t.Errorf("RATE_LIMITS=%q at %s: error %v, want failure %v", c.value, c.baseURL, err, c.fails)
			continue
		}
		if err == nil && cfg.RateLimitsOff != c.off {
			t.Errorf("RATE_LIMITS=%q at %s: off %v, want %v", c.value, c.baseURL, cfg.RateLimitsOff, c.off)
		}
	}
}

func TestApplePrivateKey(t *testing.T) {
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	der, err := x509.MarshalPKCS8PrivateKey(key)
	if err != nil {
		t.Fatal(err)
	}
	p8 := string(pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: der}))
	for name, v := range map[string]string{
		"the .p8 file":     p8,
		"newlines as \\n":  strings.ReplaceAll(p8, "\n", `\n`),
		"the base64 alone": base64.StdEncoding.EncodeToString(der),
	} {
		got, err := applePrivateKey(v)
		if err != nil || !got.Equal(key) {
			t.Errorf("%s: %v", name, err)
		}
	}
	for name, v := range map[string]string{"empty": "", "garbage": "not a key"} {
		if _, err := applePrivateKey(v); err == nil {
			t.Errorf("%s: accepted", name)
		}
	}
}

func TestAppleNeedsItsKey(t *testing.T) {
	t.Setenv("S3_ENDPOINT", "http://rustfs:9000")
	t.Setenv("APPLE_SERVICES_ID", "com.holdmytrack.web")
	t.Setenv("APPLE_TEAM_ID", "TEAM123456")
	t.Setenv("APPLE_KEY_ID", "KEY1234567")
	if _, err := Load(); err == nil {
		t.Fatal("loaded without APPLE_PRIVATE_KEY")
	}
	t.Setenv("APPLE_SERVICES_ID", "")
	t.Setenv("APPLE_BUNDLE_ID", "dev.holdmytrack.ios")
	if _, err := Load(); err == nil {
		t.Fatal("loaded a bundle id without a services id")
	}
}

// A password with the characters a URL gives meaning to still connects with that password.
func TestDatabaseURLEscapesItsParts(t *testing.T) {
	const pass = "p/a+s=s@w?o#r%d"
	cfg, err := pgconn.ParseConfig(databaseURL("hold my", pass, "db", "5432", "holdmytrack"))
	if err != nil {
		t.Fatal(err)
	}
	if cfg.User != "hold my" || cfg.Password != pass || cfg.Host != "db" || cfg.Port != 5432 || cfg.Database != "holdmytrack" {
		t.Fatalf("parsed back as user %q, password %q, %s:%d/%s", cfg.User, cfg.Password, cfg.Host, cfg.Port, cfg.Database)
	}
}

// Skipping verification is warned about only where others can reach the deployment.
func TestSkipsVerificationInPublic(t *testing.T) {
	for _, tc := range []struct {
		skip bool
		base string
		want bool
	}{
		{true, "https://holdmytrack.com", true},
		{true, "http://localhost:5173", false},
		{false, "https://holdmytrack.com", false},
	} {
		c := Config{SkipEmailVerification: tc.skip, AppBaseURL: tc.base}
		if got := c.SkipsVerificationInPublic(); got != tc.want {
			t.Errorf("skip %v at %s: %v, want %v", tc.skip, tc.base, got, tc.want)
		}
	}
}

// A NOMINATIM_URL that would fail every search fails the start instead (internal/placesearch).
func TestServiceURL(t *testing.T) {
	for v, want := range map[string]string{
		"https://nominatim.openstreetmap.org": "https://nominatim.openstreetmap.org",
		"https://nominatim.example/":          "https://nominatim.example",
		"http://nominatim:8080/base":          "http://nominatim:8080/base",
		"off":                                 "",
		"Off":                                 "",
		" OFF ":                               "",
	} {
		t.Setenv("NOMINATIM_URL", v)
		if got, err := serviceURL("NOMINATIM_URL", ""); err != nil || got != want {
			t.Errorf("serviceURL(%q) = %q, %v; want %q", v, got, err, want)
		}
	}
	for _, bad := range []string{"https://nominatim.example/%zz", "nominatim.example", "ftp://nominatim.example", "https://", "https://n.example/?key=1", "no"} {
		t.Setenv("NOMINATIM_URL", bad)
		if _, err := serviceURL("NOMINATIM_URL", ""); err == nil {
			t.Errorf("serviceURL(%q) accepted", bad)
		}
	}
}
