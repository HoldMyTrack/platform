package httpapi

import (
	"bytes"
	"context"
	"net/http"
	"testing"

	"github.com/HoldMyTrack/platform/services/server/internal/ingest"
)

// A GPX file's own name and description become the track's when it comes in, and redoing the
// track from its original (a Private location's reprocessing) leaves the name a person typed.
func TestUploadedGPXKeepsItsNameUntilEdited(t *testing.T) {
	d := newDBTestWithS3(t, newMemS3())
	me := d.newAccount(false)
	gpx := bytes.Replace(northGPX(10.0), []byte(`<gpx><trk>`),
		[]byte(`<gpx><metadata><name>Klippern</name></metadata><trk><name>Klippern</name><desc>On snowshoes</desc>`), 1)
	if resp := d.uploadFile(me, "2026-12-13_3424256795_Klippern - komoot.gpx", gpx); resp.Status != "enqueued" {
		t.Fatalf("upload: %q", resp.Status)
	}
	res, err := ingest.Process(context.Background(), d.pool, d.srv.store, d.latestIngestJob(me))
	if err != nil || !res.Persisted {
		t.Fatalf("ingest: %+v, %v", res, err)
	}
	name := func() (string, string) {
		t.Helper()
		a := d.track(me, res.TrackID)
		var n, desc string
		if a.Name != nil {
			n = *a.Name
		}
		if a.Description != nil {
			desc = *a.Description
		}
		return n, desc
	}
	if n, desc := name(); n != "Klippern" || desc != "On snowshoes" {
		t.Fatalf("after ingest: %q, %q, want the file's", n, desc)
	}

	d.decode(d.do(me, "PATCH", "/v2/tracks/"+res.TrackID, map[string]any{"track_type": "snowshoe", "name": "Klippern from the north", "description": "On snowshoes"}), http.StatusOK, nil)
	d.decode(d.do(me, "POST", "/v2/private-locations", map[string]any{"name": "Home", "lon": 10.0, "lat": 50.0, "radius_m": 250}), http.StatusCreated, nil)
	d.runReprivacyJob(me)
	if n, _ := name(); n != "Klippern from the north" {
		t.Errorf("after reprocessing: %q, want the typed name", n)
	}
}
