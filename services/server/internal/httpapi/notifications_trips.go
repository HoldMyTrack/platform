package httpapi

import (
	"context"
	"fmt"

	"github.com/jackc/pgx/v5"

	"github.com/HoldMyTrack/platform/services/server/internal/i18n"
)

// How the recipient answered a Trip copy, tripCopyOutcome's Answer.
const (
	tripCopyAccepted = "accepted"
	tripCopyDeclined = "declined"
)

// tripCopyOutcome is the one entry of a received Trip copy's outcomes: its trip_sends row, and the
// answer once there is one. It names neither the sender nor the Trip: both are read while the copy
// waits, and an answered one would otherwise tell the recipient of every later rename.
type tripCopyOutcome struct {
	SendID string `json:"send_id"`
	Answer string `json:"answer,omitempty"`
}

// sendTripSQL puts a copy of Trip $1, owned by $3, in the inbox of the account with address $2, if
// it can receive one, and returns that account's language. Its notification is written by the same
// statement, so an address with an account takes no extra round trip to answer. Sent again while
// it waits, it is news again.
const sendTripSQL = `
	WITH sent AS (
		INSERT INTO trip_sends (trip_id, recipient_id)
		SELECT $1, id FROM users
		WHERE email = $2 AND id <> $3 AND id <> $4 AND email_verified AND deleted_at IS NULL
		ON CONFLICT (trip_id, recipient_id) DO UPDATE SET sent_at = NOW()
		RETURNING id, recipient_id
	), told AS (
		INSERT INTO notifications (user_id, kind, batch, outcomes, created_at, ended_at, announced_at, settled_at)
		SELECT recipient_id, 'trip_copy', 'trip_send:' || id, jsonb_build_array(jsonb_build_object('send_id', id)), at, at, at, at
		FROM sent, clock_timestamp() AS at
		ON CONFLICT (user_id, batch) DO UPDATE SET
			created_at = EXCLUDED.created_at, ended_at = EXCLUDED.ended_at,
			announced_at = EXCLUDED.announced_at, settled_at = EXCLUDED.settled_at, read_at = NULL
	)
	SELECT COALESCE(u.locale, '') FROM sent JOIN users u ON u.id = sent.recipient_id`

// answerTripNotification records the recipient's answer in the copy's notification and marks it
// read, in the transaction that takes the copy out of the inbox.
func answerTripNotification(ctx context.Context, tx pgx.Tx, userID, sendID, answer string) error {
	_, err := tx.Exec(ctx, `
		UPDATE notifications SET outcomes = $3, read_at = COALESCE(read_at, NOW())
		WHERE user_id = $1 AND batch = 'trip_send:' || $2::text`, userID, sendID, []tripCopyOutcome{{SendID: sendID, Answer: answer}})
	if err != nil {
		return fmt.Errorf("trip copy notification: %w", err)
	}
	return nil
}

// waitingCopy is a Trip copy still in the inbox, in the sender's present words.
type waitingCopy struct {
	from, trip string
}

// waitingCopies is each of the copies the inbox (handleListTripSends) still lists, by its id.
func (s *Server) waitingCopies(ctx context.Context, userID string, copies map[int64]tripCopyOutcome) (map[string]*waitingCopy, error) {
	waiting := map[string]*waitingCopy{}
	var ids []string
	for _, o := range copies {
		if o.Answer == "" {
			ids = append(ids, o.SendID)
		}
	}
	if len(ids) == 0 {
		return waiting, nil
	}
	rows, err := s.pool.Query(ctx, `
		SELECT ss.id::text, `+senderNameSQL+`, st.name
		FROM trip_sends ss
		JOIN trips st ON st.id = ss.trip_id
		JOIN users u ON u.id = st.user_id
		WHERE ss.recipient_id = $1 AND ss.id = ANY($2::uuid[]) AND u.deleted_at IS NULL`, userID, ids)
	if err != nil {
		return nil, fmt.Errorf("waiting copies: %w", err)
	}
	defer rows.Close()
	for rows.Next() {
		var id string
		var c waitingCopy
		if err := rows.Scan(&id, &c.from, &c.trip); err != nil {
			return nil, fmt.Errorf("waiting copies: %w", err)
		}
		waiting[id] = &c
	}
	return waiting, rows.Err()
}

// describeTripCopy fills n's words and target. waiting is nil once the copy has left the inbox:
// answered, or withdrawn with its Trip or its sender's account.
func describeTripCopy(l *i18n.Localizer, n *notification, o tripCopyOutcome, waiting *waitingCopy) {
	n.Target = &notificationTarget{Kind: "trips"}
	switch {
	case o.Answer == tripCopyAccepted:
		n.Text = l.T("notification.trip_copy.accepted")
	case o.Answer == tripCopyDeclined:
		n.Text = l.T("notification.trip_copy.declined")
	case waiting == nil:
		n.Text = l.T("notification.trip_copy.withdrawn")
		n.Target = nil
	default:
		n.Text = l.T("notification.trip_copy.waiting", "from", waiting.from, "trip", waiting.trip)
	}
}
