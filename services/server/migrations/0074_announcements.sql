-- §3.34 what an admin announces to every account. texts is each language's text; form_id is the form it
-- was sent from, so one sent twice is one announcement.
CREATE TABLE announcements (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    form_id uuid NOT NULL UNIQUE,
    texts jsonb NOT NULL,
    link varchar(200) NOT NULL DEFAULT '',
    sent_by uuid REFERENCES users(id) ON DELETE SET NULL,
    sent_at timestamptz NOT NULL DEFAULT now(),
    recipients integer NOT NULL DEFAULT 0,
    edited_at timestamptz,
    withdrawn_at timestamptz
);
