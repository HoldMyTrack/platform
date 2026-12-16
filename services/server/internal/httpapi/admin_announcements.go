package httpapi

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"net/http"
	"net/url"
	"strconv"

	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
	"github.com/HoldMyTrack/platform/services/server/internal/web"
)

// The admin panel's announcements (docs/SPEC.md FR-11.5): the list of those sent, and the form a
// new one or an edit goes through, written, previewed and only then sent. Each page works without
// JavaScript. The draft is in the address of every page that shows it, so a reload or the header's
// language menu, which comes back to the address it left, keeps it; a POST only ever redirects.
// An address can come from anyone, so a draft is previewed, with its Send button, only with the
// token this session's form carries (draftToken); without it the form opens, filled in.

const adminAnnouncementsPath = "/admin/announcements"

// adminAnnouncementRow is one announcement in templates/pages/admin-announcements.html.
type adminAnnouncementRow struct {
	ID         int64
	Texts      []adminAnnouncementText
	Link       string
	Sent       string
	SentBy     string
	Recipients string
	Edited     string // "" when it hasn't been
	Withdrawn  bool
	Live       bool
}

type adminAnnouncementText struct {
	Lang, Name, Text string
}

// adminAnnouncementView is what templates/pages/admin-announcement.html reads: the form, its
// preview, or what withdrawing asks.
type adminAnnouncementView struct {
	Step   string // "write", "preview" or "withdraw"
	ID     int64  // 0 for a new one
	FormID string
	Token  string // draftToken
	Draft  bool   // the words are a draft, saved nowhere but in the page's address
	Texts  []adminAnnouncementText
	Link   string
	Error  string
	// Recipients is how many accounts a new one goes to.
	Recipients string
	MaxChars   int
}

func announcementTexts(texts map[string]string) []adminAnnouncementText {
	out := make([]adminAnnouncementText, 0, len(i18n.Supported))
	for _, lang := range i18n.Supported {
		out = append(out, adminAnnouncementText{Lang: lang, Name: i18n.Names[lang], Text: texts[lang]})
	}
	return out
}

// GET /admin/announcements.
func (s *Server) handleAdminAnnouncements(w http.ResponseWriter, r *http.Request) {
	acct := s.adminAccount(w, r)
	if acct == nil {
		return
	}
	lang := pageLang(acct, r)
	l := i18n.Get(lang)
	list, err := s.listAnnouncements(r.Context(), nil)
	if err != nil {
		s.adminError(w, "admin announcements", err)
		return
	}
	rows := make([]adminAnnouncementRow, 0, len(list))
	for _, a := range list {
		row := adminAnnouncementRow{
			ID: a.ID, Texts: announcementTexts(a.Texts), Link: a.Link, SentBy: a.SentBy, Withdrawn: a.Withdrawn, Live: a.Live,
			Sent: web.LocalTime(l, a.SentAt, acct.profile.Timezone), Recipients: l.N("admin.announcement_recipients", a.Recipients),
		}
		if a.EditedAt != nil {
			row.Edited = web.LocalTime(l, *a.EditedAt, acct.profile.Timezone)
		}
		rows = append(rows, row)
	}
	s.pages.Render(w, http.StatusOK, "admin-announcements", web.PageData{Title: l.T("meta.admin_announcements_title"), Path: adminAnnouncementsPath, NoIndex: true, User: acct.user, Page: rows, Lang: lang})
}

func (s *Server) adminError(w http.ResponseWriter, op string, err error) {
	s.log.Error(op+" failed", "err", err)
	http.Error(w, "internal error", http.StatusInternalServerError)
}

func (s *Server) renderAnnouncement(w http.ResponseWriter, r *http.Request, acct *pageAccount, status int, view adminAnnouncementView) {
	lang := pageLang(acct, r)
	view.MaxChars = announcementMaxChars
	view.Token = draftToken(r)
	s.pages.Render(w, status, "admin-announcement", web.PageData{Title: i18n.Get(lang).T("meta.admin_announcements_title"), Path: adminAnnouncementsPath, NoIndex: true, User: acct.user, Page: view, Lang: lang})
}

// GET /admin/announcements/new.
func (s *Server) handleAdminAnnouncementNew(w http.ResponseWriter, r *http.Request) {
	acct := s.adminAccount(w, r)
	if acct == nil {
		return
	}
	s.renderAnnouncement(w, r, acct, http.StatusOK, adminAnnouncementView{Step: "write", FormID: newFormID(), Texts: announcementTexts(nil)})
}

// draftToken marks a draft as written in this session's own form. It is in the preview's address,
// so it is a keyed hash the session can't be read back from; "" without a session.
func draftToken(r *http.Request) string {
	cookie, err := r.Cookie(sessionCookieName)
	if err != nil || cookie.Value == "" {
		return ""
	}
	mac := hmac.New(sha256.New, []byte(cookie.Value))
	mac.Write([]byte("announcement draft"))
	return hex.EncodeToString(mac.Sum(nil))
}

func ownDraft(r *http.Request) bool {
	want := draftToken(r)
	return want != "" && hmac.Equal([]byte(r.FormValue("token")), []byte(want))
}

// newFormID is what makes a form sent twice one announcement.
func newFormID() string {
	id, _ := newToken()
	return id
}

// liveAnnouncement is the announcement the path names, or nil after answering the request: the 404
// page for none, and the list for one that can't be changed any more, as from a page left open.
func (s *Server) liveAnnouncement(w http.ResponseWriter, r *http.Request) *announcement {
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil {
		s.notFound(w, r)
		return nil
	}
	list, err := s.listAnnouncements(r.Context(), &id)
	if err != nil {
		s.adminError(w, "admin announcement", err)
		return nil
	}
	if len(list) == 0 {
		s.notFound(w, r)
		return nil
	}
	if !list[0].Live {
		http.Redirect(w, r, adminAnnouncementsPath, http.StatusSeeOther)
		return nil
	}
	return &list[0]
}

// GET /admin/announcements/{id}/edit and /withdraw.
func (s *Server) handleAdminAnnouncementStep(step string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		acct := s.adminAccount(w, r)
		if acct == nil {
			return
		}
		a := s.liveAnnouncement(w, r)
		if a == nil {
			return
		}
		s.renderAnnouncement(w, r, acct, http.StatusOK, adminAnnouncementView{Step: step, ID: a.ID, Texts: announcementTexts(a.Texts), Link: a.Link})
	}
}

// formAnnouncement reads the form: the draft checked, and the form's own fields as a view to show
// it again in, with what was wrong.
func (s *Server) formAnnouncement(r *http.Request, lang string) (announcementDraft, adminAnnouncementView, error) {
	d := announcementDraft{Texts: map[string]string{}, Link: r.FormValue("link")}
	for _, l := range i18n.Supported {
		d.Texts[l] = r.FormValue("text_" + l)
	}
	d, err := checkAnnouncement(d, s.appBaseURL)
	view := adminAnnouncementView{Step: "write", FormID: r.FormValue("form_id"), Texts: announcementTexts(d.Texts), Link: d.Link}
	if !uuidPattern.MatchString(view.FormID) {
		view.FormID = newFormID()
	}
	if err != nil {
		view.Error = i18n.Get(lang).T(err.Error(), "n", strconv.Itoa(announcementMaxChars))
	}
	return d, view, err
}

// draftBack are the reasons the form is shown again with its draft instead of the preview, the
// `back` parameter: the preview's own button, which has nothing to say, or why Send refused it.
var draftBack = map[string]error{"edit": nil, "sent": errAnnouncementSent, "withdrawn": errAnnouncementWithdrawn}

// redirectToDraft goes to the page that shows the draft in view, as back says (draftBack).
func redirectToDraft(w http.ResponseWriter, r *http.Request, view adminAnnouncementView, back string) {
	q := url.Values{"form_id": {view.FormID}, "token": {draftToken(r)}, "link": {view.Link}}
	for _, t := range view.Texts {
		q.Set("text_"+t.Lang, t.Text)
	}
	path := adminAnnouncementsPath
	if view.ID != 0 {
		path += "/" + strconv.FormatInt(view.ID, 10)
	}
	if back != "" {
		q.Set("back", back)
	}
	http.Redirect(w, r, path+"/preview?"+q.Encode(), http.StatusSeeOther)
}

// GET /admin/announcements/preview and /admin/announcements/{id}/preview — the draft in the query
// as the bell will show it, or the form again (draftBack, or a draft that isn't this session's).
func (s *Server) handleAdminAnnouncementPreview(w http.ResponseWriter, r *http.Request) {
	acct := s.adminAccount(w, r)
	if acct == nil {
		return
	}
	lang := pageLang(acct, r)
	_, view, err := s.formAnnouncement(r, lang)
	if r.PathValue("id") != "" {
		a := s.liveAnnouncement(w, r)
		if a == nil {
			return
		}
		view.ID = a.ID
	}
	view.Draft = r.URL.RawQuery != ""
	why, back := draftBack[r.FormValue("back")]
	switch {
	case back:
		view.Error = ""
		if why != nil {
			view.Error = i18n.Get(lang).T(why.Error())
		}
		s.renderAnnouncement(w, r, acct, http.StatusOK, view)
		return
	case err != nil:
		s.renderAnnouncement(w, r, acct, http.StatusBadRequest, view)
		return
	case !ownDraft(r):
		view.FormID = newFormID()
		s.renderAnnouncement(w, r, acct, http.StatusOK, view)
		return
	}
	view.Step = "preview"
	if view.ID == 0 {
		n, err := s.announcedAccounts(r.Context())
		if err != nil {
			s.adminError(w, "announcement recipients", err)
			return
		}
		view.Recipients = i18n.Get(lang).N("admin.announcement_goes_to", n)
	}
	s.renderAnnouncement(w, r, acct, http.StatusOK, view)
}

// POST /admin/announcements — sends a previewed draft.
func (s *Server) handleAdminAnnouncementSend(w http.ResponseWriter, r *http.Request) {
	acct := s.adminAccount(w, r)
	if acct == nil {
		return
	}
	d, view, err := s.formAnnouncement(r, pageLang(acct, r))
	if err != nil {
		redirectToDraft(w, r, view, "") // whose check says what is wrong
		return
	}
	id, err := s.sendAnnouncement(r.Context(), acct.info.userID, view.FormID, d)
	for back, why := range draftBack {
		if why != nil && errors.Is(err, why) {
			view.FormID = newFormID()
			redirectToDraft(w, r, view, back)
			return
		}
	}
	if err != nil {
		s.adminError(w, "send announcement", err)
		return
	}
	if id != 0 {
		s.log.Info("announcement sent", "announcement_id", id, "admin_id", acct.info.userID)
	}
	http.Redirect(w, r, adminAnnouncementsPath, http.StatusSeeOther)
}

// POST /admin/announcements/{id} — saves a previewed edit.
func (s *Server) handleAdminAnnouncementSave(w http.ResponseWriter, r *http.Request) {
	acct := s.adminAccount(w, r)
	if acct == nil {
		return
	}
	a := s.liveAnnouncement(w, r)
	if a == nil {
		return
	}
	d, view, err := s.formAnnouncement(r, pageLang(acct, r))
	view.ID = a.ID
	if err != nil {
		redirectToDraft(w, r, view, "")
		return
	}
	s.changeAnnouncement(w, r, acct, "edited", func() (bool, error) { return s.editAnnouncement(r.Context(), a.ID, d) }, a.ID)
}

// POST /admin/announcements/{id}/withdraw.
func (s *Server) handleAdminAnnouncementWithdraw(w http.ResponseWriter, r *http.Request) {
	acct := s.adminAccount(w, r)
	if acct == nil {
		return
	}
	a := s.liveAnnouncement(w, r)
	if a == nil {
		return
	}
	s.changeAnnouncement(w, r, acct, "withdrawn", func() (bool, error) { return s.withdrawAnnouncement(r.Context(), a.ID) }, a.ID)
}

// changeAnnouncement runs change and goes back to the list, which shows how the announcement stands
// whether or not it could still be changed.
func (s *Server) changeAnnouncement(w http.ResponseWriter, r *http.Request, acct *pageAccount, what string, change func() (bool, error), id int64) {
	ok, err := change()
	if err != nil {
		s.adminError(w, "announcement "+what, err)
		return
	}
	if ok {
		s.log.Info("announcement "+what, "announcement_id", id, "admin_id", acct.info.userID)
	}
	http.Redirect(w, r, adminAnnouncementsPath, http.StatusSeeOther)
}
