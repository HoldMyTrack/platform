-- §3.33 how many files and tracks an import held when it was last announced: more since are announced
-- again. Those announced and still open hold what they were announced with.
ALTER TABLE notifications ADD COLUMN files integer NOT NULL DEFAULT 0;
UPDATE notifications n
SET files = jsonb_array_length(n.outcomes) + (SELECT count(*) FROM jobs j WHERE j.notification_id = n.id)
WHERE n.kind = 'import' AND n.announced_at IS NOT NULL;
