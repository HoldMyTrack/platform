-- A Cut's join counts like any other part of the route (docs/SPEC.md FR-5.7, #949): every track
-- saved with a Cut is reprocessed for its totals. An hour on, so the previous release's worker,
-- still running while this migrates, doesn't take the job and sum them the old way.
INSERT INTO jobs (kind, user_id, payload, run_after)
SELECT 'reprivacy', user_id, jsonb_build_object('user_id', user_id, 'track_ids', jsonb_agg(id ORDER BY id)), now() + interval '1 hour'
FROM tracks
WHERE route_edit ? 'remove' AND raw_payload_key IS NOT NULL
GROUP BY user_id;
