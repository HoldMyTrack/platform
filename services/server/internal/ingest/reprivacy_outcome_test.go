package ingest

import "testing"

func TestLocationOutcomeRecordRun(t *testing.T) {
	o := LocationOutcome{Tracks: 3}
	if o.recordRun(0, []string{"a", "b", "c"}, true, false) {
		t.Error("announced with no track through")
	}
	if !o.recordRun(1, []string{"a"}, true, false) || o.Waiting != 1 || o.Code != "" {
		t.Errorf("two through, one waiting: not announced, or %+v", o)
	}
	late := o
	if late.recordRun(2, nil, false, true) || late.Waiting != 0 || late.Code != "" {
		t.Errorf("the last one through after all: announced again, or %+v", late)
	}
	if !o.recordRun(2, []string{"a"}, false, true) || o.Waiting != 0 || len(o.Failed) != 1 || o.Code != FailInternal || o.Runs != 3 {
		t.Errorf("given up on: not announced again, or %+v", o)
	}
	quick := LocationOutcome{Tracks: 1}
	if !quick.recordRun(0, nil, false, false) {
		t.Error("all through in one run: not announced")
	}
}
