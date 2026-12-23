-- §3.3 tracks.drawn and tracks.end_estimated: a track drawn on the map has made-up times (ADR-0051).
ALTER TABLE tracks
    ADD COLUMN drawn boolean NOT NULL DEFAULT false,
    ADD COLUMN end_estimated boolean NOT NULL DEFAULT false;
