package httpapi

import (
	"net/url"
	"testing"
	"time"
)

// A window reaches back as far as asked, and up to two years ahead.
func TestDateWindowSpan(t *testing.T) {
	now := time.Date(2026, 11, 15, 12, 0, 0, 0, time.UTC)
	for q, ok := range map[string]bool{
		"from=0001-01-01&to=2026-12-31": true,
		"from=0000-01-01&to=2026-12-31": false,
		"to=0001-06-01":                 false,
		"to=0002-06-01":                 true,
		"from=2025-01-01&to=2028-11-15": true,
		"from=0001-01-01&to=9999-12-31": false,
		"from=2025-01-01&to=2028-11-16": false,
	} {
		v, _ := url.ParseQuery(q)
		if _, _, err := dateWindow(v, now, time.UTC); (err == nil) != ok {
			t.Errorf("%s: err %v, want ok=%v", q, err, ok)
		}
	}
}
