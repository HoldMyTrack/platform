package httpapi

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/HoldMyTrack/platform/services/server/internal/db"
	"github.com/HoldMyTrack/platform/services/server/internal/mapstyle"
	"github.com/HoldMyTrack/platform/services/server/internal/storage"
	"github.com/HoldMyTrack/platform/services/server/internal/web"
)

// Tests that need a real Postgres+PostGIS read TEST_DATABASE_URL and skip without it; CI's Go
// job and `make test-go` both set it (docs/DEVELOPMENT.md). They migrate that database, and
// every row they write hangs off accounts they create and delete again, so a shared dev
// database is fine too.

// dbTest is a real Server over the test database, with an object store that holds nothing.
type dbTest struct {
	t    *testing.T
	pool *pgxpool.Pool
	srv  *Server
}

func newDBTest(t *testing.T) *dbTest {
	t.Helper()
	return newDBTestWithS3(t, http.HandlerFunc(emptyS3))
}

// newDBTestWithS3 is newDBTest over s3 as the object store, for a test that reads back what it
// stores (memS3, photos_test.go).
func newDBTestWithS3(t *testing.T, s3Handler http.Handler) *dbTest {
	t.Helper()
	url := os.Getenv("TEST_DATABASE_URL")
	if url == "" {
		t.Skip("TEST_DATABASE_URL not set")
	}
	ctx := context.Background()
	pool, err := db.Open(ctx, url, 0)
	if err != nil {
		t.Fatalf("open test database: %v", err)
	}
	t.Cleanup(pool.Close)
	if err := db.Migrate(ctx, pool); err != nil {
		t.Fatalf("migrate test database: %v", err)
	}
	s3 := httptest.NewServer(s3Handler)
	t.Cleanup(s3.Close)
	store, err := storage.New(s3.URL, "test", "test", "test")
	if err != nil {
		t.Fatalf("store: %v", err)
	}
	pages, err := web.New(web.Embedded(), false, "test", "https://app.example")
	if err != nil {
		t.Fatalf("templates: %v", err)
	}
	srv := New(pool, store, slog.New(slog.DiscardHandler), &sentMail{}, "https://app.example", "", mapstyle.Satellite{}, "test", false, GoogleOAuthConfig{}, FacebookOAuthConfig{}, AppleOAuthConfig{}, pages)
	srv.afterResponse = func(f func()) { f() } // inline, so a test reads the mail as soon as it's answered
	return &dbTest{t: t, pool: pool, srv: srv}
}

// emptyS3 answers the S3 calls a track delete makes as a bucket with nothing in it.
func emptyS3(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/xml")
	if _, ok := r.URL.Query()["location"]; ok {
		io.WriteString(w, `<LocationConstraint xmlns="http://s3.amazonaws.com/doc/2006-03-01/">us-east-1</LocationConstraint>`)
		return
	}
	io.WriteString(w, `<ListBucketResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/"><Name>test</Name><IsTruncated>false</IsTruncated></ListBucketResult>`)
}

// account is a verified account (or a demo one) with a live session, past first-run Settings
// (a Country, metric).
type account struct {
	id, session string
}

// newAccount creates a verified account with a live session, or opens a session on the demo.
// The demo is the one shared Demo Customer row the migrations create, so it is never deleted;
// its cleanup removes what the test gave it instead.
func (d *dbTest) newAccount(demo bool) account {
	d.t.Helper()
	ctx := context.Background()
	var a account
	if demo {
		a.id = DemoCustomerUserID
		d.t.Cleanup(func() {
			for _, q := range []string{
				`DELETE FROM trips WHERE user_id = $1`,
				`DELETE FROM tracks WHERE user_id = $1`,
				`DELETE FROM plans WHERE user_id = $1`,
				`DELETE FROM sessions WHERE user_id = $1`,
			} {
				if _, err := d.pool.Exec(context.Background(), q, a.id); err != nil {
					d.t.Errorf("clean demo account: %v", err)
				}
			}
		})
	} else {
		email := fmt.Sprintf("test-%d@holdmytrack.invalid", time.Now().UnixNano())
		if err := d.pool.QueryRow(ctx,
			`INSERT INTO users (email, email_verified, country) VALUES ($1, true, 'DE') RETURNING id`,
			email).Scan(&a.id); err != nil {
			d.t.Fatalf("create account: %v", err)
		}
		d.t.Cleanup(func() {
			if _, err := d.pool.Exec(context.Background(), `DELETE FROM users WHERE id = $1`, a.id); err != nil {
				d.t.Errorf("delete account: %v", err)
			}
		})
	}
	var hash []byte
	a.session, hash = newToken()
	if _, err := d.pool.Exec(ctx,
		`INSERT INTO sessions (token_hash, user_id, expires_at) VALUES ($1, $2, NOW() + INTERVAL '1 hour')`,
		hash, a.id); err != nil {
		d.t.Fatalf("create session: %v", err)
	}
	return a
}

// testTrack is the part of a tracks row the tests care about.
type testTrack struct {
	trackType      string
	distanceMeters float64
	movingSeconds  *int
	durationSecs   int
	startedAt      time.Time
	// at, when set, gives the track a short track starting at this [lon, lat].
	at *[2]float64
	// timezone is the zone it was recorded in; the owner's when empty.
	timezone string
}

func (d *dbTest) newTrack(owner account, a testTrack) string {
	d.t.Helper()
	if a.startedAt.IsZero() {
		a.startedAt = time.Date(2026, 5, 1, 10, 0, 0, 0, time.UTC)
	}
	var track *string
	if a.at != nil {
		lon, lat, m := a.at[0], a.at[1], a.startedAt.Unix()
		wkt := fmt.Sprintf("LINESTRINGM(%f %f %d, %f %f %d)", lon, lat, m, lon+0.001, lat+0.001, m+60)
		track = &wkt
	}
	var id string
	if err := d.pool.QueryRow(context.Background(), `
		INSERT INTO tracks (user_id, source, track_type, distance_meters, moving_seconds, duration_seconds, started_at, trajectory, timezone)
		VALUES ($1, 'upload', $2, $3, $4, $5, $6, ST_Multi(ST_GeomFromText($7, 4326)),
		        COALESCE(NULLIF($8, ''), (SELECT timezone FROM users WHERE id = $1))) RETURNING id
	`, owner.id, a.trackType, a.distanceMeters, a.movingSeconds, a.durationSecs, a.startedAt, track, a.timezone).Scan(&id); err != nil {
		d.t.Fatalf("create track: %v", err)
	}
	return id
}

// do sends one request as as (the zero account is signed out), with body JSON-encoded when
// it isn't nil.
func (d *dbTest) do(as account, method, path string, body any) *httptest.ResponseRecorder {
	d.t.Helper()
	if body == nil {
		return d.send(as, method, path, "", nil)
	}
	b, err := json.Marshal(body)
	if err != nil {
		d.t.Fatalf("encode body: %v", err)
	}
	return d.send(as, method, path, "application/json", b)
}

// send is do for a body that isn't JSON, such as a multipart upload: body is sent as it is,
// with contentType, and the exchange is checked against the contract the same way.
func (d *dbTest) send(as account, method, path, contentType string, body []byte) *httptest.ResponseRecorder {
	d.t.Helper()
	req := httptest.NewRequest(method, path, bytes.NewReader(body))
	if contentType != "" {
		req.Header.Set("Content-Type", contentType)
	}
	if as.session != "" {
		req.Header.Set("Authorization", bearerPrefix+as.session)
	}
	rec := httptest.NewRecorder()
	d.srv.ServeHTTP(rec, req)
	checkContract(d.t, req, body, rec)
	return rec
}

// form posts one of the site's own forms to path as as (the zero account is signed out), from
// its own origin and with the session as the cookie a browser holds.
func (d *dbTest) form(as account, path string, fields url.Values) *httptest.ResponseRecorder {
	d.t.Helper()
	req := httptest.NewRequest(http.MethodPost, path, strings.NewReader(fields.Encode()))
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.Header.Set("Origin", "https://app.example")
	if as.session != "" {
		req.AddCookie(&http.Cookie{Name: sessionCookieName, Value: as.session})
	}
	rec := httptest.NewRecorder()
	d.srv.ServeHTTP(rec, req)
	return rec
}

// changeEmail asks, from /verify-pending, for as's address to become email.
func (d *dbTest) changeEmail(as account, email string) {
	d.t.Helper()
	if rec := d.form(as, "/verify-pending/email", url.Values{"email": {email}}); rec.Code != http.StatusSeeOther {
		d.t.Fatalf("change email: status %d, want 303: %s", rec.Code, strings.TrimSpace(rec.Body.String()))
	}
}

// resetPassword asks /forgot for a reset link to email and sets password through it, returning
// the session /reset starts.
func (d *dbTest) resetPassword(email, password string) string {
	d.t.Helper()
	if rec := d.form(account{}, "/forgot", url.Values{"email": {email}}); rec.Code != http.StatusOK {
		d.t.Fatalf("forgot: status %d, want 200", rec.Code)
	}
	rec := d.form(account{}, "/reset", url.Values{"token": {d.mailedToken(email, "/reset")}, "password": {password}})
	if rec.Code != http.StatusSeeOther {
		d.t.Fatalf("reset: status %d, want 303: %s", rec.Code, strings.TrimSpace(rec.Body.String()))
	}
	for _, c := range rec.Result().Cookies() {
		if c.Name == sessionCookieName {
			return c.Value
		}
	}
	d.t.Fatal("reset started no session")
	return ""
}

// decode reads rec's JSON body into v, failing the test on a status other than want.
func (d *dbTest) decode(rec *httptest.ResponseRecorder, want int, v any) {
	d.t.Helper()
	if rec.Code != want {
		d.t.Fatalf("status %d, want %d: %s", rec.Code, want, strings.TrimSpace(rec.Body.String()))
	}
	if v != nil {
		if err := json.Unmarshal(rec.Body.Bytes(), v); err != nil {
			d.t.Fatalf("decode %q: %v", rec.Body.String(), err)
		}
	}
}
