package httpapi

// Covers docs/SPEC.md FR-1.1–FR-1.6 and FR-2.1 (accounts, sessions, the demo).

import (
	"bytes"
	"context"
	"fmt"
	"image"
	"image/png"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"
)

// signUp posts the /signup page's form, as a browser on the app's origin does, and returns its
// status: 303 once the account is made.
func (d *dbTest) signUp(t *testing.T, email, password, timezone string) int {
	t.Helper()
	form := url.Values{"email": {email}, "password": {password}, "timezone": {timezone}}
	req := httptest.NewRequest("POST", "/signup", strings.NewReader(form.Encode()))
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.Header.Set("Origin", "https://app.example")
	return serveChecked(t, d.srv.ServeHTTP, req).Code
}

// An account's life, end to end: signing up on the page, then through the JSON API verifying
// the address, saving Settings and an avatar, signing out and in, and resetting the password.
// Each JSON step's exchange is also checked against the API contract (dbTest.do).
func TestAccountFlow(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	ctx := context.Background()
	email := fmt.Sprintf("flow-%d@holdmytrack.invalid", time.Now().UnixNano())
	t.Cleanup(func() {
		if _, err := d.pool.Exec(context.Background(), `DELETE FROM users WHERE email = $1`, email); err != nil {
			t.Errorf("delete account: %v", err)
		}
	})
	const password = "a long enough password"

	if code := d.signUp(t, email, password, "Europe/Berlin"); code != http.StatusSeeOther {
		t.Fatalf("signup: %d", code)
	}
	var signedUp authResponseWithSession
	d.decode(d.do(account{}, "POST", "/v2/auth/login", map[string]any{"email": email, "password": password}), http.StatusOK, &signedUp)
	if signedUp.EmailVerified || signedUp.Timezone != "Europe/Berlin" || signedUp.SessionToken == "" || signedUp.UnitSystem != "metric" {
		t.Fatalf("signup: %+v", signedUp)
	}
	me := account{session: signedUp.SessionToken}
	if err := d.pool.QueryRow(ctx, `SELECT id FROM users WHERE email = $1`, email).Scan(&me.id); err != nil {
		t.Fatal(err)
	}
	d.decode(d.do(me, "GET", "/v2/auth/me", nil), http.StatusOK, nil)
	d.decode(d.do(me, "POST", "/v2/auth/resend-verification", nil), http.StatusOK, nil)
	var verified authResponseWithSession
	d.decode(d.do(me, "POST", "/v2/auth/verify-code", map[string]any{"code": d.mailedCode(email)}), http.StatusOK, &verified)
	if !verified.EmailVerified {
		t.Fatalf("verify: %+v", verified)
	}

	var saved authResponse
	d.decode(d.do(me, "PATCH", "/v2/account/settings", map[string]any{
		"display_name": " Sam ", "country": "us", "timezone": "America/New_York", "locale": "",
	}), http.StatusOK, &saved)
	if saved.DisplayName != "Sam" || saved.Country != "US" || saved.Timezone != "America/New_York" || saved.UnitSystem != "imperial" {
		t.Fatalf("settings: %+v", saved)
	}

	var img bytes.Buffer
	if err := png.Encode(&img, image.NewRGBA(image.Rect(0, 0, 8, 8))); err != nil {
		t.Fatal(err)
	}
	var body bytes.Buffer
	mw := multipart.NewWriter(&body)
	part, _ := mw.CreateFormFile("file", "me.png")
	part.Write(img.Bytes())
	mw.Close()
	d.decode(d.send(me, "POST", "/v2/account/avatar", mw.FormDataContentType(), body.Bytes()), http.StatusOK, &saved)
	if saved.AvatarURL == "" {
		t.Fatalf("avatar upload: %+v", saved)
	}
	// Stored re-encoded (internal/avatar), so the same picture, not the same bytes.
	rec := d.do(me, "GET", "/v2/account/avatar", nil)
	if rec.Code != http.StatusOK || rec.Header().Get("Content-Type") != "image/png" {
		t.Fatalf("avatar read: %d %s", rec.Code, rec.Header().Get("Content-Type"))
	}
	if read, err := png.Decode(rec.Body); err != nil || read.Bounds() != image.Rect(0, 0, 8, 8) {
		t.Fatalf("avatar read back: %v", err)
	}
	d.decode(d.do(me, "DELETE", "/v2/account/avatar", nil), http.StatusOK, &saved)
	if saved.AvatarURL != "" {
		t.Fatalf("avatar removal: %+v", saved)
	}

	if rec := d.do(me, "POST", "/v2/auth/logout", nil); rec.Code != http.StatusNoContent {
		t.Fatalf("logout: %d", rec.Code)
	}
	if rec := d.do(me, "GET", "/v2/auth/me", nil); rec.Code != http.StatusUnauthorized {
		t.Fatalf("me after logout: %d", rec.Code)
	}
	d.decode(d.do(account{}, "POST", "/v2/auth/login", map[string]any{"email": email, "password": password}), http.StatusOK, nil)

	d.resetPassword(email, "another long password")
	if rec := d.do(account{}, "POST", "/v2/auth/login", map[string]any{"email": email, "password": password}); rec.Code != http.StatusUnauthorized {
		t.Fatalf("old password after reset: %d", rec.Code)
	}
}

// The demo starts a session on the shared demo account, which reads as verified and has no
// address to show.
func TestDemoStart(t *testing.T) {
	d := newDBTest(t)
	var demo authResponseWithSession
	d.decode(d.do(account{}, "POST", "/v2/auth/demo", nil), http.StatusCreated, &demo)
	t.Cleanup(func() {
		if _, err := d.pool.Exec(context.Background(), `DELETE FROM sessions WHERE token_hash = $1`, tokenHash(demo.SessionToken)); err != nil {
			t.Errorf("delete demo session: %v", err)
		}
	})
	if !demo.IsDemo || !demo.EmailVerified || demo.Email != "" || demo.SessionToken == "" {
		t.Fatalf("demo: %+v", demo)
	}
}
