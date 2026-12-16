package httpapi

import (
	"context"
	"errors"
	"net/http"
	"time"

	"github.com/jackc/pgx/v5"

	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
	"github.com/HoldMyTrack/platform/services/server/internal/tripcopy"
)

// Sending a copy of a Trip (IMPLEMENTATION.md §4.23, ADR-0036). A Trip's owner sends a copy
// to an email address; the recipient finds it in their inbox and accepts or declines it, and
// accepting enqueues the `trip_copy` job that copies the Trip as it is then into their
// account (tripcopy.Process). Stored in trip_sends until accepted or declined.

// tripSendLimiter bounds how many copies one account sends an hour: each is an email to
// someone else's inbox.
var tripSendLimiter = newFixedWindowLimiter(30, time.Hour)

type tripSendRequest struct {
	Email string `json:"email"`
}

// handleSendTrip serves `POST /v2/trips/{id}/send` with `{email}`. The answer is `204`
// whether or not the address belongs to an account that can receive it — anything else would
// tell the sender who has an account. Only a verified real account other than the sender's
// own gets the copy, a notification of it (sendTripSQL) and an email saying so
// (sendTripCopyEmail); a repeat send while the last one still waits refreshes it rather than adding
// another, and notifies and emails again.
func (s *Server) handleSendTrip(w http.ResponseWriter, r *http.Request) {
	tripID, ok := tripIDFromPath(w, r)
	if !ok {
		return
	}
	var req tripSendRequest
	if err := decodeJSON(r.Body, &req); err != nil {
		writeAPIError(w, bodyError(err, "invalid request body"), http.StatusBadRequest)
		return
	}
	email, err := normalizeEmail(req.Email)
	if err != nil {
		httpErrorT(w, r, http.StatusBadRequest, "error.invalid_email")
		return
	}
	ctx := r.Context()
	userID := userIDFromContext(ctx)
	owns, err := s.ownsTrip(ctx, userID, tripID)
	if err != nil {
		s.log.Error("trip send: trip lookup failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	if !owns {
		writeAPIError(w, errTripNotFound.Error(), http.StatusNotFound)
		return
	}
	if !tripSendLimiter.allow(userID) {
		httpErrorT(w, r, http.StatusTooManyRequests, "error.trip_send_limit")
		return
	}
	var lang string
	err = s.pool.QueryRow(ctx, sendTripSQL, tripID, email, userID, DemoCustomerUserID).Scan(&lang)
	if err != nil && !errors.Is(err, pgx.ErrNoRows) {
		s.log.Error("trip send failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	// The email goes after the answer (afterResponse): sent first, a slow SMTP exchange for a
	// registered address, and none for any other, would tell the sender which addresses have
	// accounts. A failed email is logged, not answered, for the same reason; the copy waits in
	// the inbox.
	w.WriteHeader(http.StatusNoContent)
	s.afterResponse(func() {
		if err != nil {
			return
		}
		if err := s.sendTripCopyEmail(context.WithoutCancel(ctx), userID, tripID, email, lang); err != nil {
			s.log.Error("trip copy email failed", "err", err)
		}
	})
}

// sendTripCopyEmail tells the recipient at email, in their own language (lang, or English
// when they've chosen none), that the sender sent them a copy of the Trip, with a link to
// the Trips tab where they answer it.
func (s *Server) sendTripCopyEmail(ctx context.Context, senderID, tripID, email, lang string) error {
	var from, trip string
	var tracks int64
	if err := s.pool.QueryRow(ctx, `
		SELECT `+senderNameSQL+`, st.name,
		       (SELECT count(*) FROM trip_tracks sa JOIN tracks a ON a.id = sa.track_id
		        WHERE sa.trip_id = st.id)
		FROM trips st JOIN users u ON u.id = st.user_id
		WHERE st.id = $1 AND u.id = $2`, tripID, senderID).Scan(&from, &trip, &tracks); err != nil {
		return err
	}
	if lang == "" {
		lang = "en"
	}
	l := i18n.Get(lang)
	return s.mailer.Send(ctx, email,
		l.T("email.trip_copy.subject", "from", from, "trip", trip),
		l.T("email.trip_copy.body", "from", from, "trip", trip,
			"tracks", l.N("count.tracks", tracks), "link", s.appBaseURL+"/?tab=trips"))
}

// tripSendJSON is one copy waiting in the recipient's inbox. From is the sender's name, or
// their email address when they've set none.
type tripSendJSON struct {
	ID         string    `json:"id"`
	TripName   string    `json:"trip_name"`
	From       string    `json:"from"`
	SentAt     time.Time `json:"sent_at"`
	TrackCount int64     `json:"track_count"`
}

// tripCopyingJSON is a copy the account accepted that hasn't finished arriving: its Trip
// appears once the `trip_copy` job has run.
type tripCopyingJSON struct {
	TripName string `json:"trip_name"`
	From     string `json:"from"`
}

type tripSendsResponse struct {
	Sends   []tripSendJSON    `json:"sends"`
	Copying []tripCopyingJSON `json:"copying"`
}

// senderNameSQL is how a sender is named to the people they send to.
const senderNameSQL = `COALESCE(NULLIF(u.display_name, ''), u.email)`

// handleListTripSends serves `GET /v2/trip-sends`: the copies waiting for the caller, newest
// first, and the ones they accepted that are still being copied. A send from an account being
// deleted is left out, as it can no longer be copied.
func (s *Server) handleListTripSends(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	userID := userIDFromContext(ctx)
	rows, err := s.pool.Query(ctx, `
		SELECT ss.id, st.name, `+senderNameSQL+`, ss.sent_at,
		       (SELECT count(*) FROM trip_tracks sa JOIN tracks a ON a.id = sa.track_id
		        WHERE sa.trip_id = st.id)
		FROM trip_sends ss
		JOIN trips st ON st.id = ss.trip_id
		JOIN users u ON u.id = st.user_id
		WHERE ss.recipient_id = $1 AND u.deleted_at IS NULL
		ORDER BY ss.sent_at DESC, ss.id DESC
	`, userID)
	if err != nil {
		if clientGone(w, r) {
			return
		}
		s.log.Error("trip sends list failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	sends, err := pgx.CollectRows(rows, func(row pgx.CollectableRow) (tripSendJSON, error) {
		var v tripSendJSON
		err := row.Scan(&v.ID, &v.TripName, &v.From, &v.SentAt, &v.TrackCount)
		return v, err
	})
	if err != nil {
		if clientGone(w, r) {
			return
		}
		s.log.Error("trip sends list failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	if sends == nil {
		sends = []tripSendJSON{}
	}
	rows, err = s.pool.Query(ctx, `
		SELECT st.name, `+senderNameSQL+`
		FROM jobs j
		JOIN trips st ON st.id = (j.payload->>'trip_id')::uuid
		JOIN users u ON u.id = st.user_id
		WHERE j.user_id = $1 AND j.kind = 'trip_copy' AND j.state = 'pending'
		ORDER BY j.id
	`, userID)
	if err != nil {
		if clientGone(w, r) {
			return
		}
		s.log.Error("trip copies list failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	copying, err := pgx.CollectRows(rows, func(row pgx.CollectableRow) (tripCopyingJSON, error) {
		var v tripCopyingJSON
		err := row.Scan(&v.TripName, &v.From)
		return v, err
	})
	if err != nil {
		if clientGone(w, r) {
			return
		}
		s.log.Error("trip copies list failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	if copying == nil {
		copying = []tripCopyingJSON{}
	}
	writeJSON(w, http.StatusOK, tripSendsResponse{Sends: sends, Copying: copying})
}

var errTripSendNotFound = errors.New("trip send not found")

// takeTripSend removes one of the caller's waiting copies, returning the Trip it offered —
// errTripSendNotFound when there's no such copy for them.
func takeTripSend(ctx context.Context, tx pgx.Tx, userID, sendID string) (string, error) {
	var tripID string
	err := tx.QueryRow(ctx, `DELETE FROM trip_sends WHERE id = $1 AND recipient_id = $2 RETURNING trip_id`,
		sendID, userID).Scan(&tripID)
	if errors.Is(err, pgx.ErrNoRows) {
		return "", errTripSendNotFound
	}
	return tripID, err
}

// handleAcceptTripSend serves `POST /v2/trip-sends/{id}/accept`: the copy leaves the inbox and
// a `trip_copy` job is queued for it in the same transaction. `202`: the Trip arrives once the
// job has run. An account at its limits (account_limits.go) is refused, and the copy stays in its
// inbox until there's room; a copy accepted below them is made whole, even past them.
func (s *Server) handleAcceptTripSend(w http.ResponseWriter, r *http.Request) {
	if s.refuseOverLimit(w, r, userIDFromContext(r.Context()), 0) {
		return
	}
	s.answerTripSend(w, r, tripCopyAccepted, func(ctx context.Context, tx pgx.Tx, userID, tripID string) error {
		return tripcopy.Enqueue(ctx, tx, tripcopy.Job{TripID: tripID, RecipientID: userID}, 0)
	}, http.StatusAccepted)
}

// handleDeclineTripSend serves `DELETE /v2/trip-sends/{id}`: the copy leaves the inbox and
// nothing is copied.
func (s *Server) handleDeclineTripSend(w http.ResponseWriter, r *http.Request) {
	s.answerTripSend(w, r, tripCopyDeclined, nil, http.StatusNoContent)
}

// answerTripSend takes the copy out of the inbox with the answer given, and runs then, if any, in
// the same transaction.
func (s *Server) answerTripSend(w http.ResponseWriter, r *http.Request, answer string,
	then func(ctx context.Context, tx pgx.Tx, userID, tripID string) error, status int) {
	sendID := r.PathValue("id")
	if !uuidPattern.MatchString(sendID) {
		writeAPIError(w, errTripSendNotFound.Error(), http.StatusNotFound)
		return
	}
	ctx := r.Context()
	userID := userIDFromContext(ctx)
	err := s.inTx(ctx, func(tx pgx.Tx) error {
		tripID, err := takeTripSend(ctx, tx, userID, sendID)
		if err != nil {
			return err
		}
		if err := answerTripNotification(ctx, tx, userID, sendID, answer); err != nil || then == nil {
			return err
		}
		return then(ctx, tx, userID, tripID)
	})
	if errors.Is(err, errTripSendNotFound) {
		writeAPIError(w, err.Error(), http.StatusNotFound)
		return
	}
	if err != nil {
		s.log.Error("trip send answer failed", "err", err)
		writeAPIError(w, "internal error", http.StatusInternalServerError)
		return
	}
	w.WriteHeader(status)
}
