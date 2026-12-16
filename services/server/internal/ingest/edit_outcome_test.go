package ingest

import (
	"errors"
	"fmt"
	"testing"
)

func TestRouteKept(t *testing.T) {
	boom := errors.New("boom")
	for _, c := range []struct {
		name  string
		cause error
		want  bool
	}{
		{"refused before anything was written", fmt.Errorf("edit: %w", errFewPointsAfterEdit), true},
		{"failed after the route was written", fmt.Errorf("edit: %w (and more)", routeSavedError{boom}), false},
		{"died", nil, false},
	} {
		if got := routeKept(c.cause); got != c.want {
			t.Errorf("%s: %v, want %v", c.name, got, c.want)
		}
	}
	if got := editFailureCode(routeSavedError{errTooManyTiles}); got != FailTooLarge {
		t.Errorf("a wrapped cause's code: %q", got)
	}
}
