-- Deploy: maintenance — changes trajectory's type, which the previous release still inserts as a single line.
-- §3.3 tracks.trajectory: one line per stretch between pauses (ADR-0050). Every stored route is
-- one stretch until a reprocess reads its pauses.
ALTER TABLE tracks ALTER COLUMN trajectory TYPE geometry(MultiLineStringM, 4326) USING ST_Multi(trajectory);
