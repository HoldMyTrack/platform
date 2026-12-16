package httpapi

// Covers docs/SPEC.md FR-9.7 for Trip copies (FR-13.7).

import (
	"net/http"
	"testing"
)

func TestTripCopyNotifies(t *testing.T) {
	d := newDBTest(t)
	me, you := d.newAccount(false), d.newAccount(false)
	d.exec(`UPDATE users SET display_name = 'Dad' WHERE id = $1`, me.id)
	trip := d.newTrip(me, "Alps")
	send := func() {
		t.Helper()
		d.decode(d.do(me, "POST", "/v2/trips/"+trip+"/send", map[string]any{"email": d.address(you)}), http.StatusNoContent, nil)
	}
	// at is the one at i, newest first, of want in all.
	at := func(i, want int) notification {
		t.Helper()
		got := d.notifications(you, "")
		if len(got.Notifications) != want {
			t.Fatalf("%d notifications, want %d: %+v", len(got.Notifications), want, got)
		}
		return got.Notifications[i]
	}

	send()
	first := at(0, 1)
	if first.Kind != "trip_copy" || first.Text != "Dad sent you a copy of “Alps”" || first.Failed || first.Read || !first.New ||
		first.Target == nil || first.Target.Kind != "trips" {
		t.Errorf("sent: %+v", first)
	}
	if got := d.notifications(me, ""); len(got.Notifications) != 0 {
		t.Errorf("the sender is told %+v", got)
	}

	// Sent again while it waits: the same one, news again.
	d.do(you, "POST", "/v2/notifications/read", map[string]any{"id": first.ID})
	if !at(0, 1).Read {
		t.Error("unread after reading it")
	}
	send()
	if n := at(0, 1); n.ID != first.ID || n.Read || !n.AnnouncedAt.After(first.AnnouncedAt) {
		t.Errorf("sent again: %+v", n)
	}

	// Someone else's answer changes nothing.
	sendID := d.inbox(you)[0].ID
	if rec := d.do(me, "DELETE", "/v2/trip-sends/"+sendID, nil); rec.Code != http.StatusNotFound || at(0, 1).Read {
		t.Errorf("declined by the sender: %d, %+v", rec.Code, at(0, 1))
	}

	// Answered: read, and it names nobody, whatever the sender renames later.
	d.decode(d.do(you, "DELETE", "/v2/trip-sends/"+sendID, nil), http.StatusNoContent, nil)
	if n := at(0, 1); !n.Read || n.Text != "You declined a Trip copy" {
		t.Errorf("declined: %+v", n)
	}
	send()
	d.decode(d.do(you, "POST", "/v2/trip-sends/"+d.inbox(you)[0].ID+"/accept", nil), http.StatusAccepted, nil)
	if n := at(0, 2); !n.Read || n.Text != "You accepted a Trip copy" || n.Target == nil {
		t.Errorf("accepted: %+v", n)
	}

	// Withdrawn with its Trip: nothing is left to open.
	send()
	d.decode(d.do(me, "DELETE", "/v2/trips/"+trip, nil), http.StatusNoContent, nil)
	if n := at(0, 3); n.Text != "A Trip copy sent to you is no longer available" || n.Target != nil {
		t.Errorf("withdrawn: %+v", n)
	}
}
