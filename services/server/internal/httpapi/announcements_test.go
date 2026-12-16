package httpapi

// Covers docs/SPEC.md FR-11.5 (announcements) and FR-9.7 for them.

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
)

func TestCheckAnnouncement(t *testing.T) {
	const site = "https://app.example"
	texts := func(en, ru string) map[string]string { return map[string]string{"en": en, "ru": ru} }
	long := strings.Repeat("я", announcementMaxChars)
	for _, c := range []struct {
		name  string
		draft announcementDraft
		link  string
		err   error
	}{
		{"no link", announcementDraft{Texts: texts("Hi", "Привет")}, "", nil},
		{"longest text", announcementDraft{Texts: texts("Hi", long)}, "", nil},
		{"too long", announcementDraft{Texts: texts("Hi", long+"я")}, "", errAnnouncementText},
		{"one language", announcementDraft{Texts: texts("Hi", " \n ")}, "", errAnnouncementText},
		{"a page", announcementDraft{Texts: texts("Hi", "Привет"), Link: " /privacy?a=1#b "}, "/privacy?a=1#b", nil},
		{"the page's full address", announcementDraft{Texts: texts("Hi", "Привет"), Link: site + "/help"}, "/help", nil},
		{"the site itself", announcementDraft{Texts: texts("Hi", "Привет"), Link: site}, "/", nil},
		{"too long a link", announcementDraft{Texts: texts("Hi", "Привет"), Link: "/" + strings.Repeat("a", announcementMaxLink)}, "", errAnnouncementLink},
	} {
		got, err := checkAnnouncement(c.draft, site+"/")
		if !errors.Is(err, c.err) || (err == nil && got.Link != c.link) {
			t.Errorf("%s: link %q, %v; want %q, %v", c.name, got.Link, err, c.link, c.err)
		}
	}
	for _, link := range []string{"https://evil.example/", "//evil.example", "/\\evil.example", "/\t/evil.example", "javascript:alert(1)", "privacy", site + ".evil.example/", site + "//evil.example"} {
		if _, err := checkAnnouncement(announcementDraft{Texts: texts("Hi", "Привет"), Link: link}, site); !errors.Is(err, errAnnouncementLink) {
			t.Errorf("link %q: %v, want it refused", link, err)
		}
	}
	if got, _ := checkAnnouncement(announcementDraft{Texts: texts(" One\r\n two ", "Привет")}, site); got.Texts["en"] != "One two" {
		t.Errorf("tidied to %q", got.Texts["en"])
	}
}

func TestAnnouncements(t *testing.T) {
	d := newDBTest(t)
	ctx := context.Background()
	admin, reader, demo := d.newAccount(false), d.newAccount(false), d.newAccount(true)
	d.exec(`UPDATE users SET is_admin = true WHERE id = $1`, admin.id)
	d.exec(`UPDATE users SET country = 'US', timezone = 'UTC', locale = NULL WHERE id = ANY($1)`, []string{admin.id, reader.id})
	d.exec(`UPDATE users SET locale = 'ru' WHERE id = $1`, reader.id)
	t.Cleanup(func() {
		for _, table := range []string{"notifications WHERE kind = 'announcement'", "announcements"} {
			if _, err := d.pool.Exec(ctx, "DELETE FROM "+table); err != nil {
				t.Error(err)
			}
		}
	})
	get := func(as account, path string) *httptest.ResponseRecorder {
		t.Helper()
		req := httptest.NewRequest(http.MethodGet, path, nil)
		req.AddCookie(&http.Cookie{Name: sessionCookieName, Value: as.session})
		rec := httptest.NewRecorder()
		d.srv.ServeHTTP(rec, req)
		return rec
	}
	has := func(rec *httptest.ResponseRecorder, status int, want ...string) {
		t.Helper()
		if rec.Code != status {
			t.Fatalf("status %d, want %d: %s", rec.Code, status, rec.Body)
		}
		for _, w := range want {
			if !strings.Contains(rec.Body.String(), w) {
				t.Errorf("missing %q", w)
			}
		}
	}
	fields := url.Values{"form_id": {"b123028b-354d-4838-bb84-b31213269791"}, "text_en": {"New privacy policy"}, "text_ru": {"Новая политика"}, "link": {"/privacy"}}
	with := func(name, value string) url.Values {
		out := url.Values{}
		for k, v := range fields {
			out[k] = v
		}
		out.Set(name, value)
		return out
	}
	bell := func(as account) []notification {
		t.Helper()
		return d.notifications(as, "").Notifications
	}

	// Nobody else finds any of it.
	for _, as := range []account{reader, demo} {
		if rec := get(as, "/admin/announcements"); rec.Code != http.StatusNotFound {
			t.Errorf("the list for another account: %d", rec.Code)
		}
		if rec := d.form(as, "/admin/announcements", fields); rec.Code != http.StatusNotFound {
			t.Errorf("sent by another account: %d", rec.Code)
		}
	}
	if len(bell(reader)) != 0 {
		t.Fatal("another account's announcement arrived")
	}

	// Written, refused, previewed, and back.
	has(get(admin, "/admin/announcements/new"), http.StatusOK, `name="text_en"`, `name="text_ru"`, `action="/admin/announcements/preview"`)
	// As this account's own form asks for it, with the token from that form.
	token := func(as account) string {
		t.Helper()
		_, rest, _ := strings.Cut(get(as, "/admin/announcements/new").Body.String(), `name="token" value="`)
		value, _, ok := strings.Cut(rest, `"`)
		if !ok || value == "" || value == as.session {
			t.Fatalf("the form's token: %q", value)
		}
		return value
	}
	own := token(admin)
	preview := func(path string, draft url.Values) *httptest.ResponseRecorder {
		t.Helper()
		return get(admin, path+"/preview?"+draft.Encode()+"&token="+own)
	}
	const all = "/admin/announcements"
	has(preview(all, with("text_ru", "")), http.StatusBadRequest, "New privacy policy", "Write the text in every language")
	has(preview(all, with("link", "https://evil.example")), http.StatusBadRequest, "a page on this site")
	has(preview(all, fields), http.StatusOK, "Новая политика", "no pop-up and no email", "Send to everyone")
	has(preview(all, with("back", "edit")), http.StatusOK, "<textarea", "Новая политика")
	has(get(admin, all+"/preview"), http.StatusBadRequest, "<textarea")
	if rec := get(reader, all+"/preview?"+fields.Encode()); rec.Code != http.StatusNotFound {
		t.Errorf("previewed by another account: %d", rec.Code)
	}
	// A link from elsewhere, another admin's included, opens the form filled in and nothing to send.
	second := d.newAccount(false)
	d.exec(`UPDATE users SET is_admin = true, country = 'US', timezone = 'UTC' WHERE id = $1`, second.id)
	for _, t2 := range []string{"", "&token=", "&token=" + token(second)} {
		rec := get(admin, all+"/preview?"+fields.Encode()+t2)
		has(rec, http.StatusOK, "<textarea", "Новая политика", own)
		if strings.Contains(rec.Body.String(), "Send to everyone") || strings.Contains(rec.Body.String(), fields.Get("form_id")) {
			t.Errorf("a link with %q can be sent as it is", t2)
		}
	}
	// refused follows a Send that was turned away back to the form, the draft in its address.
	refused := func(draft url.Values, want ...string) {
		t.Helper()
		rec := d.form(admin, all, draft)
		if rec.Code != http.StatusSeeOther || !strings.HasPrefix(rec.Header().Get("Location"), all+"/preview?") {
			t.Fatalf("not turned away: %d to %q", rec.Code, rec.Header().Get("Location"))
		}
		body := get(admin, rec.Header().Get("Location")).Body.String()
		for _, w := range append(want, "<textarea", draft.Get("text_en")) {
			if !strings.Contains(body, w) {
				t.Errorf("turned away: missing %q", w)
			}
		}
		if strings.Contains(body, draft.Get("form_id")) && len(want) > 0 {
			t.Error("the same form again, which would be turned away again")
		}
	}
	if len(bell(reader)) != 0 {
		t.Fatal("a preview was sent")
	}

	// Sent, and the second press of the button changes nothing.
	for range 2 {
		if rec := d.form(admin, "/admin/announcements", fields); rec.Code != http.StatusSeeOther {
			t.Fatalf("sent: %d %s", rec.Code, rec.Body)
		}
	}
	got := bell(reader)
	if len(got) != 1 || got[0].Kind != "announcement" || got[0].Read || !got[0].New || !got[0].Quiet || got[0].Failed ||
		got[0].Target == nil || *got[0].Target != (notificationTarget{Kind: "page", ID: "/privacy"}) {
		t.Fatalf("the reader's bell: %+v", got)
	}
	if got[0].Text != "Новая политика" || len(bell(admin)) != 1 || bell(admin)[0].Text != "New privacy policy" {
		t.Errorf("each in its language: %q, %+v", got[0].Text, bell(admin))
	}
	var toDemo int
	if err := d.pool.QueryRow(ctx, `SELECT count(*) FROM notifications WHERE user_id = $1`, DemoCustomerUserID).Scan(&toDemo); err != nil || toDemo != 0 {
		t.Errorf("the demo account got %d (%v)", toDemo, err)
	}
	if later := d.newAccount(false); len(bell(later)) != 0 {
		t.Error("an account made later got it")
	}
	// The same form with other words, as after the browser's Back, isn't dropped in silence.
	refused(with("text_en", "Other"), "already sent with a different text")

	var id int64
	if err := d.pool.QueryRow(ctx, `SELECT id FROM announcements ORDER BY id DESC LIMIT 1`).Scan(&id); err != nil {
		t.Fatal(err)
	}
	path := fmt.Sprintf("/admin/announcements/%d", id)
	email, _ := d.email(admin)
	has(get(admin, "/admin/announcements"), http.StatusOK, "New privacy policy", "Новая политика", email, "in the bell", path+"/edit", path+"/withdraw")

	// Edited: the new words, still read.
	d.do(reader, http.MethodPost, "/v2/notifications/read", map[string]any{"id": got[0].ID})
	has(get(admin, path+"/edit"), http.StatusOK, "Новая политика", `action="`+path+`/preview"`)
	has(preview(path, with("text_ru", "Политика изменилась")), http.StatusOK, "Save changes", `action="`+path+`"`)
	if rec := d.form(admin, path, with("text_ru", "Политика изменилась")); rec.Code != http.StatusSeeOther {
		t.Fatalf("edited: %d", rec.Code)
	}
	if n := bell(reader)[0]; n.Text != "Политика изменилась" || !n.Read {
		t.Errorf("after the edit: %+v", n)
	}
	if rec := d.form(reader, path, fields); rec.Code != http.StatusNotFound {
		t.Errorf("edited by another account: %d", rec.Code)
	}

	// Withdrawn: out of every bell, still listed, and not to be changed again.
	has(get(admin, path+"/withdraw"), http.StatusOK, "Политика изменилась")
	if rec := d.form(admin, path+"/withdraw", nil); rec.Code != http.StatusSeeOther {
		t.Fatalf("withdrawn: %d", rec.Code)
	}
	if len(bell(reader)) != 0 || len(bell(admin)) != 0 {
		t.Error("still in a bell after withdrawing it")
	}
	rec := get(admin, "/admin/announcements")
	has(rec, http.StatusOK, "New privacy policy", ">withdrawn<")
	if strings.Contains(rec.Body.String(), path+"/edit") {
		t.Error("a withdrawn one can be edited")
	}
	// Nor does the form it was sent from, the browser's Back away, say it was sent again.
	refused(with("text_ru", "Политика изменилась"), "was withdrawn")
	refused(fields, "was withdrawn")
	if rec := d.form(admin, path, fields); rec.Code != http.StatusSeeOther || len(bell(reader)) != 0 {
		t.Errorf("edited after withdrawing: %d", rec.Code)
	}
	if rec := get(admin, "/admin/announcements/999999999/edit"); rec.Code != http.StatusNotFound {
		t.Errorf("an unknown one: %d", rec.Code)
	}
}
