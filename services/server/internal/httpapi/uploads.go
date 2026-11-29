package httpapi

import "github.com/HoldMyTrack/platform/services/server/internal/i18n"

// jobErrorMessage is what a failed ingest job shows a person: its error_code's catalog message
// in the reader's language (ingest.FailureCode, IMPLEMENTATION.md §4.21). A failure with no code
// shows last_error as it is; the worker gives every failed ingest job a
// code, so that fallback is only a guard.
func jobErrorMessage(l *i18n.Localizer, errorCode, lastError *string) string {
	if errorCode != nil {
		return l.T("ingest_error." + *errorCode)
	}
	if lastError != nil {
		return *lastError
	}
	return ""
}
