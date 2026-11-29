-- Deploy: maintenance — drops users.imports_seen_at, which the previous release reads on every Upload menu poll.
-- §3.8 A failure the account saw on the Sync page before it was removed stays seen: it takes that
-- time as its own jobs.seen_at, which alone decides what the Upload menu lists.
UPDATE jobs j SET seen_at = u.imports_seen_at
FROM users u
WHERE u.id = j.user_id AND j.kind = 'ingest' AND j.state = 'failed' AND j.seen_at IS NULL
  AND (j.finished_at IS NULL OR j.finished_at <= u.imports_seen_at);
ALTER TABLE users DROP COLUMN imports_seen_at;
