package ingest

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/HoldMyTrack/platform/services/server/internal/storage"
)

// RawItem is one file or synced track a request hands to the worker, after Check passed it:
// its bytes as they arrived, and what the `ingest` job needs to know about them.
type RawItem struct {
	// "upload" (an uploaded file) or a phone sync's source — the
	// `tracks.source` column's own provenance value, not just a label.
	Source   string
	Filename string
	Ext      string
	Data     []byte
	// ExternalID, when set, is the idempotency key as given instead of a content hash of
	// Data. Only a phone sync sets it: its tracks carry the platform's own stable record
	// id, and hashing the synced JSON instead would mint a new track on every retry that
	// reserialized a field differently. A file has no such id, so it's hashed.
	ExternalID string
	// Batch is Job's — set when one request enqueues many items.
	Batch string
	// NotificationID is the notification the job's outcome belongs to (jobs.notification_id); 0
	// for none.
	NotificationID int64
}

// Enqueued is what EnqueueRaw did with one item.
type Enqueued struct {
	ExternalID string
	// AlreadyProcessed means the account already has this track, fully ingested, so no job
	// was added. One whose ingest never finished isn't a repeat: enqueuing it again resumes it.
	AlreadyProcessed bool
}

// Querier is what EnqueueRaw runs on: the pool, or a transaction the caller commits.
type Querier interface {
	Query(ctx context.Context, sql string, args ...any) (pgx.Rows, error)
	Exec(ctx context.Context, sql string, args ...any) (pgconn.CommandTag, error)
}

// EnqueueRaw adds an `ingest` job for each item the account doesn't already have, with the
// item's bytes in the job's own `raw` column rather than in object storage: a request answers
// after two queries however many items it carries, and the worker moves the bytes to their
// raw key when it runs the job (PromoteRaw). Results are in the order of items.
//
// The existence check is the fast path of §4.0's idempotency invariant, not the guarantee —
// that is Process's ON CONFLICT DO NOTHING, which still holds when two identical uploads race
// past this check. It's scoped by source, matching tracks' (user_id, source, external_id)
// unique index. The jobs go in with one INSERT, so either every new item is enqueued or none.
func EnqueueRaw(ctx context.Context, db Querier, userID string, items []RawItem) ([]Enqueued, error) {
	out := make([]Enqueued, len(items))
	if len(items) == 0 {
		return out, nil
	}
	sources := make([]string, len(items))
	ids := make([]string, len(items))
	keys := make([]string, len(items))
	for i, it := range items {
		sources[i] = it.Source
		if it.ExternalID != "" {
			ids[i] = it.ExternalID
			// Scoped by source, unlike the content-addressed key below: a caller-supplied id
			// is only unique within its own source's namespace (a Health Connect UUID and a
			// HealthKit UUID could coincide in theory), whereas a hash collision across
			// sources is shared storage (RawNamed).
			keys[i] = fmt.Sprintf("raw/%s/%s/%s%s", userID, it.Source, it.ExternalID, it.Ext)
		} else {
			ids[i] = FileID(it.Data)
			keys[i] = fmt.Sprintf("raw/%s/%s%s", userID, ids[i], it.Ext)
		}
		out[i].ExternalID = ids[i]
	}

	rows, err := db.Query(ctx, `
		SELECT a.source, a.external_id FROM tracks a
		JOIN unnest($2::text[], $3::text[]) AS t(source, external_id)
		  ON a.source = t.source AND a.external_id = t.external_id
		WHERE a.user_id = $1 AND a.ingest_complete`,
		userID, sources, ids)
	if err != nil {
		return nil, fmt.Errorf("ingest: dedupe check: %w", err)
	}
	have := map[[2]string]bool{}
	for rows.Next() {
		var k [2]string
		if err := rows.Scan(&k[0], &k[1]); err != nil {
			rows.Close()
			return nil, fmt.Errorf("ingest: dedupe check: %w", err)
		}
		have[k] = true
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("ingest: dedupe check: %w", err)
	}

	var payloads []string
	var raws [][]byte
	var notifications []int64
	for i, it := range items {
		if have[[2]string{sources[i], ids[i]}] {
			out[i].AlreadyProcessed = true
			continue
		}
		payload, err := json.Marshal(Job{
			UserID:        userID,
			Source:        it.Source,
			SourceDetail:  it.Filename,
			ExternalID:    ids[i],
			RawPayloadKey: keys[i],
			RawBytes:      int64(len(it.Data)),
			Checked:       true,
			Batch:         it.Batch,
		})
		if err != nil {
			return nil, fmt.Errorf("ingest: job marshal: %w", err)
		}
		payloads = append(payloads, string(payload))
		raws = append(raws, it.Data)
		notifications = append(notifications, it.NotificationID)
	}
	if len(payloads) == 0 {
		return out, nil
	}
	if _, err := db.Exec(ctx, `
		INSERT INTO jobs (kind, user_id, payload, raw, notification_id)
		SELECT 'ingest', $1, p::jsonb, r, NULLIF(n, 0)
		FROM unnest($2::text[], $3::bytea[], $4::bigint[]) AS t(p, r, n)`,
		userID, payloads, raws, notifications); err != nil {
		return nil, fmt.Errorf("ingest: enqueue: %w", err)
	}
	return out, nil
}

// FileID is an uploaded file's external id: the SHA-256 of its bytes.
func FileID(data []byte) string {
	sum := sha256.Sum256(data)
	return hex.EncodeToString(sum[:])
}

// Processed reports whether the account already has the track source and externalID name, fully
// ingested: EnqueueRaw's existence check for one item, which an upload runs before parsing the
// file so a repeat costs no parse.
func Processed(ctx context.Context, db Querier, userID, source, externalID string) (bool, error) {
	rows, err := db.Query(ctx, `
		SELECT 1 FROM tracks
		WHERE user_id = $1 AND source = $2 AND external_id = $3 AND ingest_complete
		LIMIT 1`, userID, source, externalID)
	if err != nil {
		return false, fmt.Errorf("ingest: dedupe check: %w", err)
	}
	defer rows.Close()
	found := rows.Next()
	return found, rows.Err()
}

// KnownExternalIDs returns which of ids the account already has from source: a track row
// in any state, or an ingest job still waiting to run. It answers a phone's "is this synced
// yet?" (IMPLEMENTATION.md §4.0.3's `POST /v2/sync/known`), so it counts everything a repeat
// sync would answer `already_processed` for, plus what's
// queued, so a session sent a moment ago doesn't come back while the worker catches up. A
// deleted track's row is gone and its job finished, so its id isn't known any more.
// processing is the known ids whose ingest job is still pending — queued or running — the ones
// sent and not on the map yet; a job that ended, done or failed, isn't.
func KnownExternalIDs(ctx context.Context, db Querier, userID, source string, ids []string) (known, processing []string, err error) {
	if len(ids) == 0 {
		return nil, nil, nil
	}
	rows, err := db.Query(ctx, `
		SELECT external_id, false FROM tracks
		WHERE user_id = $1 AND source = $2 AND external_id = ANY($3::text[])
		UNION
		SELECT payload->>'external_id', true FROM jobs
		WHERE user_id = $1 AND kind = 'ingest' AND state = 'pending'
		  AND payload->>'source' = $2 AND payload->>'external_id' = ANY($3::text[])`,
		userID, source, ids)
	if err != nil {
		return nil, nil, fmt.Errorf("ingest: known ids: %w", err)
	}
	type knownRow struct {
		ID      string
		Pending bool
	}
	found, err := pgx.CollectRows(rows, pgx.RowToStructByPos[knownRow])
	if err != nil {
		return nil, nil, fmt.Errorf("ingest: known ids: %w", err)
	}
	// An id with a row and a pending job — a cut-off ingest running again — comes back twice.
	seen := make(map[string]bool, len(found))
	for _, row := range found {
		if !seen[row.ID] {
			seen[row.ID] = true
			known = append(known, row.ID)
		}
		if row.Pending {
			processing = append(processing, row.ID)
		}
	}
	return known, processing, nil
}

// PromoteRaw writes a job's inline raw payload (EnqueueRaw) to its raw key and clears it from
// the row, before the job is processed. A job enqueued with its payload already in object
// storage has none, and this does nothing. A retry after a failed write finds the bytes still
// in the row, and writing the same key twice is harmless.
func PromoteRaw(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, jobID int64, rawKey string) error {
	var raw []byte
	err := pool.QueryRow(ctx, `SELECT raw FROM jobs WHERE id = $1 AND raw IS NOT NULL`, jobID).Scan(&raw)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil
	}
	if err != nil {
		return fmt.Errorf("ingest: read inline raw payload: %w", err)
	}
	if err := store.Put(ctx, rawKey, bytes.NewReader(raw), int64(len(raw))); err != nil {
		return fmt.Errorf("ingest: raw payload upload: %w", err)
	}
	if _, err := pool.Exec(ctx, `UPDATE jobs SET raw = NULL WHERE id = $1`, jobID); err != nil {
		return fmt.Errorf("ingest: clear inline raw payload: %w", err)
	}
	return nil
}

// RawNamed reports whether userID's tracks or pending ingests other than exceptJob (0 for
// none) still name rawKey. An upload's key is content-addressed (raw/{userID}/{sha256}{ext}),
// so the same file uploaded twice, a split's pieces, or a re-upload still waiting for ingest
// can share one; a synced track's is its source and external id. Every key sits under its
// owner's prefix, so only the owner's rows are read,
// through their user_id indexes; raw_payload_key has none.
func RawNamed(ctx context.Context, pool *pgxpool.Pool, userID, rawKey string, exceptJob int64) (bool, error) {
	var named bool
	err := pool.QueryRow(ctx, `
		SELECT EXISTS (SELECT 1 FROM tracks WHERE user_id = $1 AND raw_payload_key = $2)
		    OR EXISTS (SELECT 1 FROM jobs WHERE user_id = $1 AND kind = 'ingest' AND state = 'pending'
		                 AND id <> $3 AND payload->>'raw_payload_key' = $2)
	`, userID, rawKey, exceptJob).Scan(&named)
	return named, err
}

// DiscardRaw drops the original of an ingest that failed: the job row's inline copy, and the
// object at its raw key unless a track or another pending ingest still names it. Nothing
// else removes it before the account's purge, and with no track the user can neither see
// it, delete it nor find it in their data download (docs/DPIA.md keeps originals only as long
// as their track). The worker runs it inside the failed job, while the account's other
// ingests wait their turn, so none can promote the same key in between.
func DiscardRaw(ctx context.Context, pool *pgxpool.Pool, store *storage.Store, jobID int64, userID, rawKey string) error {
	if _, err := pool.Exec(ctx, `UPDATE jobs SET raw = NULL WHERE id = $1`, jobID); err != nil {
		return fmt.Errorf("ingest: clear failed job's inline raw payload: %w", err)
	}
	if rawKey == "" {
		return nil
	}
	named, err := RawNamed(ctx, pool, userID, rawKey, jobID)
	if err != nil {
		return fmt.Errorf("ingest: check failed job's raw payload: %w", err)
	}
	if named {
		return nil
	}
	if err := store.Remove(ctx, rawKey); err != nil {
		return fmt.Errorf("ingest: remove failed job's raw payload: %w", err)
	}
	return nil
}
