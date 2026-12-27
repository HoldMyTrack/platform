package httpapi

import (
	"encoding/json"
	"net/http"
	"net/url"
	"strings"

	"github.com/HoldMyTrack/platform/services/server/internal/fog"
	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
	"github.com/HoldMyTrack/platform/services/server/internal/pathserver"
	"github.com/HoldMyTrack/platform/services/server/internal/web"
)

// The server-rendered pages (ADR-0012, IMPLEMENTATION.md §4.19): internal/web renders them,
// this file decides who is asking. Unlike the API JSON routes, a page never answers 401 — a
// signed-out visitor gets the page with a "Sign in" link where the account menu would be.
// The auth pages themselves — sign in, sign up, reset, verify — are in auth_pages.go.

// staticPage serves a page whose content is the same for everyone — only the header differs.
// Signed out, that makes the whole page the same for everyone, so it's served from
// RenderPublic's cache, cacheable; signed in, it's rendered fresh with the account's header.
// canonicalPath is for a page that shares its content with another URL (About with `/`).
// titleKey and descriptionKey are catalog keys.
func (s *Server) staticPage(page, titleKey, descriptionKey, canonicalPath string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		acct, ok := s.pageAccount(w, r)
		if !ok {
			return
		}
		lang := pageLang(acct, r)
		l := i18n.Get(lang)
		data := web.PageData{Title: l.T(titleKey), Description: l.T(descriptionKey), Path: r.URL.Path, CanonicalPath: canonicalPath, Lang: lang, App: appPlatform(r)}
		if acct != nil {
			data.User = acct.user
		}
		// The apps' copy links to the video instead of playing it.
		if page == "about" && data.App == "" {
			s.allowVideo(w.Header())
		}
		if data.User == nil {
			s.pages.RenderPublic(w, page, data)
			return
		}
		s.pages.Render(w, http.StatusOK, page, data)
	}
}

// handleLogoutPage serves `POST /logout` — the header's Sign out form. The same revocation as
// `POST /v2/auth/logout` (endSession), then a redirect to the map rather than a 204.
func (s *Server) handleLogoutPage(w http.ResponseWriter, r *http.Request) {
	s.endSession(w, r)
	http.Redirect(w, r, "/", http.StatusSeeOther)
}

// sameOrigin guards the pages' form POSTs against cross-site request forgery. A plain
// urlencoded form POST is exactly what a hostile page can send, so page forms require the
// browser's Origin header (or, from an older browser that omits it, Referer) to be this app's
// own origin (APP_BASE_URL). A request that carries neither is refused too. The JSON API's
// writes get the looser check in ServeHTTP (crossSiteAPIWrite), which lets a request with no
// Origin through, since the native apps send none.
func (s *Server) sameOrigin(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if !s.isSameOrigin(r) {
			http.Error(w, "cross-origin form submission refused", http.StatusForbidden)
			return
		}
		next(w, r)
	}
}

func (s *Server) isSameOrigin(r *http.Request) bool {
	want, err := url.Parse(s.appBaseURL)
	if err != nil || want.Host == "" {
		return false
	}
	wantOrigin := want.Scheme + "://" + want.Host
	if origin := r.Header.Get("Origin"); origin != "" {
		return origin == wantOrigin
	}
	referer := r.Header.Get("Referer")
	return referer == wantOrigin || strings.HasPrefix(referer, wantOrigin+"/")
}

// appShell serves the React app — the map, at `/`, the one page that isn't rendered here
// (ADR-0012). Only for a session that has something to show: no session gets the signed-out
// home page instead (About's content), an unverified real account to
// /verify-pending, one that has never saved Settings to /settings (pageAccount.home). The
// React app's own copies of the first two checks (App.tsx) stay as a fallback for a session
// that ends while the page is open.
func (s *Server) appShell(titleKey string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		acct, ok := s.pageAccount(w, r)
		if !ok {
			return
		}
		lang := pageLang(acct, r)
		l := i18n.Get(lang)
		// Signed out, `/` is the site's front page — About's content, not a redirect to a
		// sign-in form, since `/` is the URL people type, share and search engines rank.
		if acct == nil {
			s.allowVideo(w.Header())
			s.pages.RenderPublic(w, "about", web.PageData{Title: l.T("meta.home_title"), Description: l.T("meta.home_description"), Path: "/", Lang: lang})
			return
		}
		if home := acct.home(); home != "/" {
			http.Redirect(w, r, home, http.StatusSeeOther)
			return
		}
		// The map's first tile requests carry this as `cv` (setTileCacheControl), so they're
		// cacheable without a GET /v2/coverage/status round trip before the first paint. A
		// failed read just leaves it empty: the tiles still load, uncached.
		var mapVersion int64
		tileVersion := ""
		if err := s.pool.QueryRow(r.Context(), `SELECT map_version FROM users WHERE id = $1`, acct.info.userID).Scan(&mapVersion); err != nil {
			s.log.Error("app shell: map version lookup failed", "err", err)
		} else {
			tileVersion = fog.TileVersion(acct.info.userID, mapVersion)
		}
		s.pages.RenderApp(w, web.AppPage{
			PageData:    web.PageData{Title: l.T(titleKey), Path: r.URL.Path, NoIndex: true, User: acct.user, Lang: lang},
			TileVersion: tileVersion,
			PathKinds:   pathKinds(l),
			// Only a dev server honours this, and only for a request Vite's dev proxy marked
			// (apps/web/vite.config.ts); `vite preview` and production get the built bundle.
			ViteDev: s.pages.Dev() && r.Header.Get(viteDevHeader) == "dev",
		})
	}
}

// pathKinds is what Draw offers to follow (web.AppPage's PathKinds).
func pathKinds(l *i18n.Localizer) string {
	type kind struct {
		ID    string `json:"id"`
		Label string `json:"label"`
		MaxKm int    `json:"max_km"`
	}
	kinds := make([]kind, 0, len(pathserver.Kinds))
	for _, k := range pathserver.Kinds {
		kinds = append(kinds, kind{k.ID, l.T("path_kind." + k.ID), k.MaxLegKm})
	}
	b, _ := json.Marshal(kinds) // strings always marshal
	return string(b)
}

// viteDevHeader is how Vite's dev proxy tells the app shell to load the bundle from Vite's
// dev server rather than from /assets/ — the same name as apps/web/vite.config.ts's.
const viteDevHeader = "X-HoldMyTrack-Vite"

// unavailable answers a page request whose session couldn't be looked up, signed out and in the
// browser's language: 503 with a Retry-After, as the lookup's failure is the server's and passing.
func (s *Server) unavailable(w http.ResponseWriter, r *http.Request) {
	lang := pageLang(nil, r)
	w.Header().Set("Retry-After", "30")
	s.pages.Render(w, http.StatusServiceUnavailable, "unavailable", web.PageData{Title: i18n.Get(lang).T("meta.unavailable_title"), Path: r.URL.Path, NoIndex: true, Lang: lang})
}

// notFound answers every path nothing else claims: an HTML page for a browser, the API's error
// shape under its own prefixes, where a client expects no page.
func (s *Server) notFound(w http.ResponseWriter, r *http.Request) {
	if isAPIPath(r.URL.Path) || strings.HasPrefix(r.URL.Path, "/tiles/") {
		writeAPIError(w, "not found", http.StatusNotFound)
		return
	}
	acct, ok := s.pageAccount(w, r)
	if !ok {
		return
	}
	lang := pageLang(acct, r)
	data := web.PageData{Title: i18n.Get(lang).T("meta.notfound_title"), Path: r.URL.Path, NoIndex: true, Lang: lang}
	if acct != nil {
		data.User = acct.user
	}
	s.pages.Render(w, http.StatusNotFound, "notfound", data)
}
