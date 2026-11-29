package db

import (
	"context"
	"testing"

	"github.com/jackc/pgx/v5/pgxpool"
)

// 0068 keeps seen what the Sync page had marked seen: a failure that finished by the account's
// imports_seen_at takes it as its own seen_at, and a later or dismissed one keeps what it had.
func TestMigrationKeepsSyncPageFailuresSeen(t *testing.T) {
	ctx := context.Background()
	pool, err := pgxpool.NewWithConfig(ctx, scratchDatabase(t))
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	migrateBefore(t, pool, "0068")

	if _, err := pool.Exec(ctx, `
		INSERT INTO users (id, email, password_hash, email_verified, imports_seen_at)
		VALUES ('00000000-0000-0000-0000-0000000000a1', 'seen@example.test', 'x', true, '2026-11-20T12:00:00Z');
		INSERT INTO jobs (kind, user_id, payload, state, finished_at, seen_at) VALUES
		 ('ingest', '00000000-0000-0000-0000-0000000000a1', '{"source_detail":"before.gpx"}', 'failed', '2026-11-19T12:00:00Z', NULL),
		 ('ingest', '00000000-0000-0000-0000-0000000000a1', '{"source_detail":"after.gpx"}', 'failed', '2026-11-21T12:00:00Z', NULL),
		 ('ingest', '00000000-0000-0000-0000-0000000000a1', '{"source_detail":"dismissed.gpx"}', 'failed', '2026-11-19T12:00:00Z', '2026-11-19T13:00:00Z'),
		 ('ingest', '00000000-0000-0000-0000-0000000000a1', '{"source_detail":"done.gpx"}', 'done', '2026-11-19T12:00:00Z', NULL);`); err != nil {
		t.Fatal(err)
	}
	if err := Migrate(ctx, pool); err != nil {
		t.Fatal(err)
	}

	want := map[string]string{
		"before.gpx":    "2026-11-20T12:00:00Z",
		"after.gpx":     "",
		"dismissed.gpx": "2026-11-19T13:00:00Z",
		"done.gpx":      "",
	}
	rows, err := pool.Query(ctx, `SELECT payload->>'source_detail', COALESCE(to_char(seen_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"'), '') FROM jobs`)
	if err != nil {
		t.Fatal(err)
	}
	defer rows.Close()
	for rows.Next() {
		var name, seen string
		if err := rows.Scan(&name, &seen); err != nil {
			t.Fatal(err)
		}
		if seen != want[name] {
			t.Errorf("%s seen_at %q, want %q", name, seen, want[name])
		}
	}
	if err := rows.Err(); err != nil {
		t.Fatal(err)
	}
	var column bool
	if err := pool.QueryRow(ctx, `SELECT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name = 'users' AND column_name = 'imports_seen_at')`).Scan(&column); err != nil || column {
		t.Errorf("users.imports_seen_at still there (%v)", err)
	}
}
