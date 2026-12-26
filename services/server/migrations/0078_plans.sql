-- §3.35 plans: routes drawn before the journey, a kind of record of their own (ADR-0052).
CREATE TABLE plans (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    external_id text,
    name text NOT NULL,
    track_type text NOT NULL,
    drawing json NOT NULL,
    positions integer NOT NULL,
    route geometry(MultiLineString, 4326) NOT NULL,
    distance_meters double precision NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (user_id, external_id)
);
