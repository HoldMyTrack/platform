package stats

import "fmt"

// stat is one entry of the catalogue. A stat with key returns one value; one with prefix
// returns (group, value) rows, each stored as keyFor(prefix, group), or, with fold, (group,
// value, accounts, ids) rows folded by foldSmallGroups first, ids being the accounts' ids when
// fewer than minGroupAccounts (smallGroupIDs) and NULL otherwise. groups are written as 0 when the
// query has no row for them, so a series exists before its first non-zero day.
//
// query follows queryHead, which defines p (d0 and d1, the start of the day and of the next;
// demo, the demo account's id) and acct, the accounts every value counts: not deleted, not the
// demo. A query that needs CTEs of its own starts with ", name AS (…)". A NULL value is left
// out (a percentile over no rows).
type stat struct {
	key    string
	prefix string
	fold   bool
	groups []string
	query  string
}

// queryHead is put before every catalogue query. The casts type $1–$3 even in a query that
// doesn't refer to p.
const queryHead = `WITH p AS (SELECT $1::timestamptz AS d0, $2::timestamptz AS d1, $3::uuid AS demo),
acct AS (
	SELECT u.id, u.email_verified, u.password_hash IS NOT NULL AS has_password, u.locale, u.country, u.last_seen_at,
	       u.web_seen_at, u.android_seen_at, u.android_build, u.ios_seen_at, u.ios_build
	FROM users u, p WHERE u.deleted_at IS NULL AND u.id <> p.demo
)
`

// sources are tracks.source's values.
var sources = []string{"upload", "healthconnect", "healthkit", "recorded"}

// activeSince is the SQL for "last seen in the n days ending with D".
func activeSince(n int) string {
	return seenSince("last_seen_at", n)
}

// seenSince is the condition that column, one of acct's *_seen_at, falls in the n days up to
// the snapshot's day, as activeSince counts them.
func seenSince(column string, n int) string {
	return fmt.Sprintf(`%s >= (SELECT d0 FROM p) - make_interval(days => %d)`, column, n-1)
}

// clients are the client census's groups (internal/httpapi's client_seen.go).
var clients = []string{"web_only", "android_only", "ios_only", "both"}

var catalogue = []stat{
	// Accounts and track.
	{key: "accounts", query: `SELECT count(*) FROM acct`},
	{key: "accounts_verified", query: `SELECT count(*) FROM acct WHERE email_verified`},
	// Deleted accounts count until their row is purged; deletions are derived when read.
	{key: "signups", query: `SELECT count(*) FROM users u, p WHERE u.created_at >= p.d0 AND u.created_at < p.d1 AND u.id <> p.demo`},
	{key: "active_1d", query: `SELECT count(*) FROM acct WHERE ` + activeSince(1)},
	{key: "active_7d", query: `SELECT count(*) FROM acct WHERE ` + activeSince(7)},
	{key: "active_30d", query: `SELECT count(*) FROM acct WHERE ` + activeSince(30)},
	// Unique web visitors, signed in or not (internal/httpapi's visitors.go); Take deletes the
	// day's hashes once this is stored.
	{key: "visitors", query: `SELECT count(*) FROM visitor_days v, p WHERE v.day = (p.d0 AT TIME ZONE 'UTC')::date`},

	// Clients: who used the website, an app or both in the last 30 days — someone on both apps
	// counts as Android — and which builds of each app, so MIN_ANDROID_BUILD and MIN_IOS_BUILD
	// can be raised once none below them is left.
	{prefix: "clients_30d", groups: clients, query: `
		, c AS (SELECT ` + seenSince("web_seen_at", 30) + ` AS web, ` + seenSince("android_seen_at", 30) + ` AS android,
		               ` + seenSince("ios_seen_at", 30) + ` AS ios FROM acct)
		SELECT CASE WHEN web AND (android OR ios) THEN 'both' WHEN web THEN 'web_only' WHEN android THEN 'android_only' ELSE 'ios_only' END, count(*)
		FROM c WHERE web OR android OR ios GROUP BY 1`},
	{prefix: "android_builds_30d", query: `
		SELECT android_build::text, count(*) FROM acct WHERE ` + seenSince("android_seen_at", 30) + ` GROUP BY 1`},
	{prefix: "ios_builds_30d", query: `
		SELECT ios_build::text, count(*) FROM acct WHERE ` + seenSince("ios_seen_at", 30) + ` GROUP BY 1`},
	{prefix: "signin_method", groups: []string{"password", "google", "facebook", "apple"}, query: `
		SELECT 'password', count(*) FROM acct WHERE has_password
		UNION ALL
		SELECT i.provider, count(*) FROM user_identities i JOIN acct a ON a.id = i.user_id GROUP BY i.provider`},
	{prefix: "locale", query: `SELECT coalesce(locale, ''), count(*) FROM acct GROUP BY 1`},

	// Countries: folded by the accounts behind each value.
	{prefix: "accounts_by_country", fold: true, query: `
		SELECT coalesce(country, ''), count(*), count(*), ` + smallGroupIDs("id") + ` FROM acct GROUP BY 1`},
	{prefix: "active_30d_by_country", fold: true, query: `
		SELECT coalesce(country, ''), count(*), count(*), ` + smallGroupIDs("id") + ` FROM acct WHERE ` + activeSince(30) + ` GROUP BY 1`},
	{prefix: "track_accounts_by_country", fold: true, query: `
		SELECT c.code, count(DISTINCT a.user_id), count(DISTINCT a.user_id), ` + smallGroupIDs("a.user_id") + `
		FROM track_country ac
		JOIN tracks a ON a.id = ac.track_id
		JOIN acct u ON u.id = a.user_id
		JOIN admin_countries c ON c.id = ac.country_id
		GROUP BY c.code`},
	{prefix: "tracks_by_country", fold: true, query: `
		SELECT c.code, count(*), count(DISTINCT a.user_id), ` + smallGroupIDs("a.user_id") + `
		FROM track_country ac
		JOIN tracks a ON a.id = ac.track_id
		JOIN acct u ON u.id = a.user_id
		JOIN admin_countries c ON c.id = ac.country_id
		GROUP BY c.code`},

	// Tracks.
	{key: "tracks", query: `SELECT count(*) FROM tracks a JOIN acct u ON u.id = a.user_id`},
	{key: "tracks_added", query: `
		SELECT count(*) FROM tracks a JOIN acct u ON u.id = a.user_id, p
		WHERE a.created_at >= p.d0 AND a.created_at < p.d1`},
	// How many accounts tracks_added came from: a hundred tracks from one account and from
	// ten read differently.
	{key: "tracks_added_accounts", query: `
		SELECT count(DISTINCT a.user_id) FROM tracks a JOIN acct u ON u.id = a.user_id, p
		WHERE a.created_at >= p.d0 AND a.created_at < p.d1`},
	{prefix: "tracks_by_source", groups: sources, query: `
		SELECT a.source, count(*) FROM tracks a JOIN acct u ON u.id = a.user_id GROUP BY a.source`},
	{prefix: "tracks_added_by_source", groups: sources, query: `
		SELECT a.source, count(*) FROM tracks a JOIN acct u ON u.id = a.user_id, p
		WHERE a.created_at >= p.d0 AND a.created_at < p.d1 GROUP BY a.source`},
	{prefix: "tracks_per_account", query: `
		, per AS (SELECT count(*)::float8 AS c FROM tracks a JOIN acct u ON u.id = a.user_id GROUP BY a.user_id),
		v AS (
			SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY c) AS p50,
			       percentile_cont(0.9) WITHIN GROUP (ORDER BY c) AS p90,
			       max(c) AS mx
			FROM per
		)
		SELECT g, x FROM v, LATERAL (VALUES ('p50', v.p50), ('p90', v.p90), ('max', v.mx)) AS t(g, x)`},

	// Storage the database measures. A photo's files are shared by the copies of a Trip it was
	// sent in (IMPLEMENTATION.md §4.23), so each image_key counts once.
	{key: "photos", query: `SELECT count(*) FROM track_photos ph JOIN acct u ON u.id = ph.user_id`},
	{key: "storage_bytes.photos", query: `
		SELECT coalesce(sum(b), 0) FROM (
			SELECT DISTINCT ON (ph.image_key) ph.bytes AS b
			FROM track_photos ph JOIN acct u ON u.id = ph.user_id
		) f`},
	{key: "storage_bytes.exports", query: `
		SELECT coalesce(sum(s), 0)
		FROM exports e JOIN acct u ON u.id = e.user_id, unnest(e.part_sizes) s
		WHERE e.expires_at IS NULL OR e.expires_at > NOW()`},
	// Originals, by the size recorded beside each key; split pieces share one, so each key
	// counts once. Masks are in the database: pg_column_size reads each one's stored size.
	{key: "storage_bytes.originals", query: `
		SELECT coalesce(sum(b), 0) FROM (
			SELECT max(a.raw_bytes) AS b FROM tracks a JOIN acct u ON u.id = a.user_id
			WHERE a.raw_payload_key IS NOT NULL GROUP BY a.raw_payload_key
		) f`},
	{key: "storage_bytes.masks", query: `
		SELECT coalesce(sum(pg_column_size(d.png)), 0)
		FROM track_tile_mask_data d JOIN tracks a ON a.id = d.track_id JOIN acct u ON u.id = a.user_id`},
	{key: "storage_bytes.fog", query: `
		SELECT coalesce(sum(f.bytes), 0) FROM fog_tiles f JOIN acct u ON u.id = f.user_id`},
	// Everything an account stores, over accounts storing anything: what a quota would bound.
	// A photo shared with a Trip copy counts for each account holding it.
	{prefix: "storage_bytes_per_account", query: `
		, per AS (
			SELECT user_id, sum(b)::float8 AS b FROM (
				SELECT a.user_id, max(a.raw_bytes) AS b FROM tracks a
				WHERE a.raw_payload_key IS NOT NULL GROUP BY a.user_id, a.raw_payload_key
				UNION ALL
				SELECT a.user_id, sum(pg_column_size(d.png)) FROM track_tile_mask_data d
				JOIN tracks a ON a.id = d.track_id GROUP BY a.user_id
				UNION ALL
				SELECT user_id, sum(bytes) FROM fog_tiles GROUP BY user_id
				UNION ALL
				SELECT user_id, max(bytes) FROM track_photos GROUP BY user_id, image_key
			) x
			WHERE user_id IN (SELECT id FROM acct)
			GROUP BY user_id HAVING sum(b) > 0
		),
		v AS (
			SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY b) AS p50,
			       percentile_cont(0.9) WITHIN GROUP (ORDER BY b) AS p90,
			       max(b) AS mx
			FROM per
		)
		SELECT g, x FROM v, LATERAL (VALUES ('p50', v.p50), ('p90', v.p90), ('max', v.mx)) AS t(g, x)`},
	// The most originals one account keeps, what its storage limit (ADR-0043) bounds, for the
	// alert at half of it.
	{key: "original_bytes_per_account.max", query: `
		SELECT coalesce(max(b), 0) FROM (
			SELECT sum(o) AS b FROM (
				SELECT a.user_id, max(a.raw_bytes) AS o FROM tracks a JOIN acct u ON u.id = a.user_id
				WHERE a.raw_payload_key IS NOT NULL GROUP BY a.user_id, a.raw_payload_key
			) k GROUP BY user_id
		) per`},
	// Rows naming an object whose size isn't recorded: 0 unless a write failed to record one.
	{key: "storage_bytes_unmeasured_rows", query: `
		SELECT (SELECT count(*) FROM tracks a JOIN acct u ON u.id = a.user_id
		        WHERE a.raw_payload_key IS NOT NULL AND a.raw_bytes IS NULL)
		     + (SELECT count(*) FROM fog_tiles f JOIN acct u ON u.id = f.user_id
		        WHERE f.object_key IS NOT NULL AND f.bytes IS NULL)`},

	// Features.
	{key: "trips", query: `SELECT count(*) FROM trips s JOIN acct u ON u.id = s.user_id`},
	{key: "trips_added", query: `
		SELECT count(*) FROM trips s JOIN acct u ON u.id = s.user_id, p
		WHERE s.created_at >= p.d0 AND s.created_at < p.d1`},
	{key: "trip_sends", query: `
		SELECT count(*) FROM trip_sends ss JOIN trips s ON s.id = ss.trip_id JOIN acct u ON u.id = s.user_id, p
		WHERE ss.sent_at >= p.d0 AND ss.sent_at < p.d1`},
	{key: "spot_captures", query: `SELECT count(*) FROM spot_captures c JOIN acct u ON u.id = c.user_id`},
	{key: "spot_captures_added", query: `
		SELECT count(*) FROM spot_captures c JOIN acct u ON u.id = c.user_id, p
		WHERE c.captured_at >= p.d0 AND c.captured_at < p.d1`},
	{prefix: "accounts_with", groups: []string{"trips", "spots", "photos", "privacy_zones"}, query: `
		SELECT 'trips', count(*) FROM acct u WHERE EXISTS (SELECT 1 FROM trips x WHERE x.user_id = u.id)
		UNION ALL
		SELECT 'spots', count(*) FROM acct u WHERE EXISTS (SELECT 1 FROM spot_captures x WHERE x.user_id = u.id)
		UNION ALL
		SELECT 'photos', count(*) FROM acct u WHERE EXISTS (SELECT 1 FROM track_photos x WHERE x.user_id = u.id)
		UNION ALL
		SELECT 'privacy_zones', count(*) FROM acct u WHERE EXISTS (SELECT 1 FROM privacy_zones x WHERE x.user_id = u.id)`},
	// An export's row stays for its 7 days, so the next day's snapshot still sees it.
	{key: "exports_requested", query: `
		SELECT count(*) FROM exports e JOIN acct u ON u.id = e.user_id, p
		WHERE e.requested_at >= p.d0 AND e.requested_at < p.d1`},

	// Object store requests, by the class R2 bills them as, from the daily budget's own count
	// (internal/budget): what the operations cost, kept past r2_ops' use for the day.
	{prefix: "r2_ops", groups: []string{"class_a", "class_b"}, query: `
		SELECT 'class_' || lower(o.class), o.count FROM r2_ops o, p WHERE o.day = (p.d0 AT TIME ZONE 'UTC')::date`},

	// Jobs: finished ones by the day they finished, pending ones as they stand. Jobs without an
	// account (none today) count; the demo's don't.
	{prefix: "jobs", query: `
		SELECT j.kind || '.' || j.state, count(*) FROM jobs j, p
		WHERE j.user_id IS DISTINCT FROM p.demo
		  AND (j.state = 'pending' OR (j.finished_at >= p.d0 AND j.finished_at < p.d1))
		GROUP BY j.kind, j.state`},
	// "internal" is ours; every other code is the user's file.
	{prefix: "ingest_failed", query: `
		SELECT coalesce(j.error_code, 'internal'), count(*) FROM jobs j, p
		WHERE j.kind = 'ingest' AND j.state = 'failed' AND j.user_id IS DISTINCT FROM p.demo
		  AND j.finished_at >= p.d0 AND j.finished_at < p.d1
		GROUP BY 1`},
}

// smallGroupIDs is the ids of the accounts behind a group, by column, when there are fewer than
// minGroupAccounts of them, and NULL otherwise: what foldSmallGroups needs to count the
// distinct accounts behind "other" when one account can count in several groups.
func smallGroupIDs(column string) string {
	return fmt.Sprintf("CASE WHEN count(DISTINCT %[1]s) < %[2]d THEN array_agg(DISTINCT %[1]s::text) END", column, minGroupAccounts)
}
