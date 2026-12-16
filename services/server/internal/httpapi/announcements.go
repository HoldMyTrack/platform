package httpapi

import (
	"context"
	"errors"
	"fmt"
	"net/url"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/jackc/pgx/v5"

	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
)

// Announcements (docs/SPEC.md FR-11.5, IMPLEMENTATION.md §4.20): an admin's word to every account,
// in the bell. The text is kept once, here, and each account's notification names it, so an edit
// or a withdrawal reaches everyone at once.

const (
	// announcementMaxChars keeps one readable as a row of the bell.
	announcementMaxChars = 300
	announcementMaxLink  = 200
)

// announcementDraft is what the form holds: a text for each of i18n.Supported, and the page of the
// site it opens, "" for none.
type announcementDraft struct {
	Texts map[string]string
	Link  string
}

// The reasons a draft is turned away, each a catalog key.
var (
	errAnnouncementText = errors.New("admin.announcement_error_text")
	errAnnouncementLink = errors.New("admin.announcement_error_link")
	// errAnnouncementSent is a form sent already with other words, as after the browser's Back.
	errAnnouncementSent = errors.New("admin.announcement_error_sent")
	// errAnnouncementWithdrawn is a form sent already whose announcement was withdrawn since.
	errAnnouncementWithdrawn = errors.New("admin.announcement_error_withdrawn")
)

// checkAnnouncement tidies a draft, each text to one line and the link to a path on the site, and
// says what is wrong with it.
func checkAnnouncement(d announcementDraft, siteURL string) (announcementDraft, error) {
	out := announcementDraft{Texts: map[string]string{}}
	var bad error
	for _, lang := range i18n.Supported {
		text := strings.Join(strings.Fields(d.Texts[lang]), " ")
		out.Texts[lang] = text
		if text == "" || utf8.RuneCountInString(text) > announcementMaxChars {
			bad = errAnnouncementText
		}
	}
	link, ok := sitePath(d.Link, siteURL)
	out.Link = link
	if bad == nil && !ok {
		bad = errAnnouncementLink
	}
	return out, bad
}

// sitePath is link as a path on this site, which a full address of it is cut down to; not ok, and
// as it was, for anything that could lead elsewhere. Browsers read a backslash as a slash and drop
// control characters, so "/\\host" and "/\t/host" are other sites.
func sitePath(link, siteURL string) (string, bool) {
	link = strings.TrimSpace(link)
	if link == "" {
		return "", true
	}
	path := link
	if site := strings.TrimRight(siteURL, "/"); site != "" && (link == site || strings.HasPrefix(link, site+"/")) {
		if path = strings.TrimPrefix(link, site); path == "" {
			path = "/"
		}
	}
	if !strings.HasPrefix(path, "/") || strings.HasPrefix(path, "//") || len(path) > announcementMaxLink ||
		strings.ContainsFunc(path, func(r rune) bool { return r == '\\' || unicode.IsControl(r) || unicode.IsSpace(r) }) {
		return link, false
	}
	if u, err := url.Parse(path); err != nil || u.Host != "" || u.Scheme != "" {
		return link, false
	}
	return path, true
}

// announcement is a row of announcements. Live is still in the bells: neither withdrawn nor older
// than they list.
type announcement struct {
	ID int64
	announcementDraft
	SentBy     string // an admin's email, "" once that account is gone
	SentAt     time.Time
	Recipients int64
	EditedAt   *time.Time
	Withdrawn  bool
	Live       bool
}

// announcementOutcome is the one entry of an announcement's outcomes in an account's bell.
type announcementOutcome struct {
	AnnouncementID int64 `json:"announcement_id"`
}

// announcedAccountsSQL is who an announcement goes to: every account but the demo's ($1).
const announcedAccountsSQL = ` FROM users WHERE deleted_at IS NULL AND id <> $1`

func (s *Server) announcedAccounts(ctx context.Context) (n int64, err error) {
	err = s.pool.QueryRow(ctx, `SELECT count(*)`+announcedAccountsSQL, DemoCustomerUserID).Scan(&n)
	return n, err
}

func announcementBatch(id int64) string {
	return fmt.Sprintf("announcement:%d", id)
}

// sendAnnouncement puts d in every account's bell, once per form: a second press of Send changes
// nothing, and id is 0 for it.
func (s *Server) sendAnnouncement(ctx context.Context, adminID, formID string, d announcementDraft) (id int64, err error) {
	err = s.inTx(ctx, func(tx pgx.Tx) error {
		err := tx.QueryRow(ctx, `
			INSERT INTO announcements (form_id, texts, link, sent_by) VALUES ($1, $2, $3, $4)
			ON CONFLICT (form_id) DO NOTHING RETURNING id`, formID, d.Texts, d.Link, adminID).Scan(&id)
		if errors.Is(err, pgx.ErrNoRows) {
			var same, withdrawn bool
			if err := tx.QueryRow(ctx, `SELECT texts = $2::jsonb AND link = $3, withdrawn_at IS NOT NULL FROM announcements WHERE form_id = $1`,
				formID, d.Texts, d.Link).Scan(&same, &withdrawn); err != nil {
				return err
			}
			switch {
			case withdrawn:
				return errAnnouncementWithdrawn
			case !same:
				return errAnnouncementSent
			}
			return nil
		}
		if err != nil {
			return err
		}
		tag, err := tx.Exec(ctx, `
			INSERT INTO notifications (user_id, kind, batch, outcomes, ended_at, announced_at, settled_at)
			SELECT id, 'announcement', $2, $3, at, at, at
			FROM (SELECT id`+announcedAccountsSQL+`) AS u, clock_timestamp() AS at`,
			DemoCustomerUserID, announcementBatch(id), []announcementOutcome{{AnnouncementID: id}})
		if err != nil {
			return err
		}
		_, err = tx.Exec(ctx, `UPDATE announcements SET recipients = $2 WHERE id = $1`, id, tag.RowsAffected())
		return err
	})
	return id, err
}

// editAnnouncement changes what every bell says, leaving each as read or unread as it was. ok is
// false for one that isn't live.
func (s *Server) editAnnouncement(ctx context.Context, id int64, d announcementDraft) (ok bool, err error) {
	tag, err := s.pool.Exec(ctx, `
		UPDATE announcements SET texts = $2, link = $3, edited_at = NOW()
		WHERE id = $1 AND `+announcementLiveSQL(4), id, d.Texts, d.Link, notificationDays)
	return tag.RowsAffected() > 0, err
}

// withdrawAnnouncement takes it out of every bell, and keeps it in the admin's list.
func (s *Server) withdrawAnnouncement(ctx context.Context, id int64) (ok bool, err error) {
	err = s.inTx(ctx, func(tx pgx.Tx) error {
		tag, err := tx.Exec(ctx, `UPDATE announcements SET withdrawn_at = NOW() WHERE id = $1 AND `+announcementLiveSQL(2), id, notificationDays)
		if ok = tag.RowsAffected() > 0; err != nil || !ok {
			return err
		}
		_, err = tx.Exec(ctx, `DELETE FROM notifications WHERE kind = 'announcement' AND batch = $1`, announcementBatch(id))
		return err
	})
	return ok, err
}

// announcementLiveSQL is announcement.Live, with notificationDays as the statement's parameter n.
func announcementLiveSQL(n int) string {
	return fmt.Sprintf(`(withdrawn_at IS NULL AND sent_at > NOW() - make_interval(days => $%d))`, n)
}

// listAnnouncements is every announcement ever sent, newest first, or the one with id only.
func (s *Server) listAnnouncements(ctx context.Context, only *int64) ([]announcement, error) {
	rows, err := s.pool.Query(ctx, `
		SELECT a.id, a.texts, a.link, COALESCE(u.email, ''), a.sent_at, a.recipients, a.edited_at, a.withdrawn_at IS NOT NULL, `+announcementLiveSQL(1)+`
		FROM announcements a LEFT JOIN users u ON u.id = a.sent_by
		WHERE $2::bigint IS NULL OR a.id = $2
		ORDER BY a.sent_at DESC, a.id DESC`, notificationDays, only)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(row pgx.CollectableRow) (announcement, error) {
		var a announcement
		err := row.Scan(&a.ID, &a.Texts, &a.Link, &a.SentBy, &a.SentAt, &a.Recipients, &a.EditedAt, &a.Withdrawn, &a.Live)
		return a, err
	})
}

// announcementsByID is the words of each announcement a page of the bell names.
func (s *Server) announcementsByID(ctx context.Context, announced map[int64]announcementOutcome) (map[int64]announcementDraft, error) {
	out := map[int64]announcementDraft{}
	if len(announced) == 0 {
		return out, nil
	}
	ids := make([]int64, 0, len(announced))
	for _, o := range announced {
		ids = append(ids, o.AnnouncementID)
	}
	rows, err := s.pool.Query(ctx, `SELECT id, texts, link FROM announcements WHERE id = ANY($1)`, ids)
	if err != nil {
		return nil, fmt.Errorf("announcements: %w", err)
	}
	defer rows.Close()
	for rows.Next() {
		var id int64
		var d announcementDraft
		if err := rows.Scan(&id, &d.Texts, &d.Link); err != nil {
			return nil, fmt.Errorf("announcements: %w", err)
		}
		out[id] = d
	}
	return out, rows.Err()
}

// textIn is the announcement in lang, or in the default language when it was sent before lang had
// a catalog.
func (d announcementDraft) textIn(lang string) string {
	if text := d.Texts[lang]; text != "" {
		return text
	}
	return d.Texts[i18n.Default]
}

// describeAnnouncement fills n's words and target. It never pops up: nobody is waiting for it.
func describeAnnouncement(l *i18n.Localizer, n *notification, d announcementDraft) {
	n.Quiet = true
	n.Text = d.textIn(l.Lang())
	if d.Link != "" {
		n.Target = &notificationTarget{Kind: "page", ID: d.Link}
	}
}
