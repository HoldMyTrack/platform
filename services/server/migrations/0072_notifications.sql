-- §3.33 notifications: what finished for an account, listed under the header's bell. An import's
-- outcome stays in its jobs, which name the notification they belong to; outcomes holds the files
-- that never became a job (duplicates and refusals).
CREATE TABLE notifications (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    kind varchar(32) NOT NULL,
    batch varchar(64),
    remaining integer NOT NULL DEFAULT 0,
    outcomes jsonb NOT NULL DEFAULT '[]',
    failures integer NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now(),
    touched_at timestamptz NOT NULL DEFAULT now(),
    ended_at timestamptz,
    announced_at timestamptz,
    settled_at timestamptz,
    read_at timestamptz,
    UNIQUE (user_id, batch)
);
CREATE INDEX idx_notifications_user ON notifications (user_id, ended_at DESC, id DESC);
CREATE INDEX idx_notifications_unsettled ON notifications (user_id) WHERE settled_at IS NULL;
CREATE INDEX idx_notifications_created ON notifications (created_at);

ALTER TABLE jobs ADD COLUMN notification_id bigint REFERENCES notifications(id) ON DELETE SET NULL;
CREATE INDEX idx_jobs_notification ON jobs (notification_id) WHERE notification_id IS NOT NULL;

ALTER TABLE users ADD COLUMN notifications_seen_at timestamptz;
