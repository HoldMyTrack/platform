# HoldMyTrack: Implementation

> **Scope note.** How the server and web app are built where the code can't say it: flows that cross files, packages or apps, invariants every change must keep, reasons for designs that aren't the obvious one, and traps. The system-level shape and stack are `ARCHITECTURE.md`, observable behavior is `SPEC.md`, and the Android app's own side is `apps/android/docs/IMPLEMENTATION.md`.

---

## 3. Database Schema

The migrations in `services/server/migrations/` are the authority on columns, keys and indexes. `0045_baseline.sql` is the schema the first 45 built; a schema change is a new numbered file after it, never an edit to an existing one, and each file's header names the section it serves. Each entry below is what the migration doesn't show.

```mermaid
erDiagram
    users ||--o{ tracks : owns
    users ||--o{ privacy_zones : sets
    privacy_zones |o--o{ tracks : "lists hidden"
    users ||--o{ fog_tiles : "z0-z14"
    users ||--o{ trips : owns
    users ||--o{ plans : draws
    users ||--o{ spot_captures : makes
    tracks ||--o{ track_tile_masks : "z14 masks"
    track_tile_masks ||--|| track_tile_mask_data : PNG
    tracks ||--o{ track_photos : has
    trips ||--o{ trip_tracks : holds
    tracks ||--o{ trip_tracks : "member of"
    spots ||--o{ spot_captures : "captured in"
    users {
        uuid id PK
        bigint map_version
        timestamptz deleted_at
    }
    tracks {
        uuid id PK
        text source
        text external_id
        geometry trajectory "line per stretch, M = epoch s"
        text raw_payload_key
        bool edit_pending
        bool drawn
        bool end_estimated
        uuid hidden_by FK
        uuid split_group
        uuid origin_id
    }
    fog_tiles {
        smallint zoom
        int tile_x
        int tile_y
        bool dirty
        bigint dirty_gen
    }
    track_photos {
        timestamptz route_at
        text image_key
    }
    spots {
        text osm_type
        bigint osm_id
        timestamptz retired_at
    }
```

### 3.1 `users`

No `tier` column (`VISION.md` §6.1). The demo account is a row recognized by its fixed id (§4.10). `password_hash` is NULL for an account that signs in only through `user_identities`. `map_version` only goes up (§4.2.6). `is_admin` is written only by `set-admin` (§4.20). `deleted_at` marks a closed account until the purge deletes the row (§4.28). A NULL `country` means Settings was never saved, which is the first-run gate (FR-1.7); a NULL `locale` means automatic.

### 3.3 `tracks`

Idempotency is `idx_tracks_dedupe` on `(user_id, source, external_id)` plus the persist step's `ON CONFLICT` (§4.0). `trajectory` is simplified display geometry, one line per stretch (ADR-0050), and coverage never comes from it. Its M is epoch seconds, which photos are placed by (§3.22), and its longitudes continue past ±180 (§4.1). A NULL `trajectory` has one cause: the route lies entirely inside Private locations. `hidden_by` is then the location the track is listed under (§7), and NULL whenever `trajectory` isn't. `split_group` and `origin_id` have no foreign key: a split group outlives its first row (§4.7.8) and a copy outlives its original (§3.25). No bbox column: PostGIS has no default GiST operator class for `box2d`, and the GiST index on `trajectory` already serves `&&`. `raw_points` is the original's point count, which bounds a GPX download (§4.35). `drawn` and `end_estimated` mark made-up times (§4.0.5).

### 3.6 `fog_tiles`

One row per account and tile, z0–z14, naming Fog's coverage PNG. Every dirty mark increments `dirty_gen`; a render clears `dirty` only if `dirty_gen` is unchanged since it read the tile (`fog.upsertTileRendered`), so a change landing mid-render leaves the tile dirty.

### 3.7 `privacy_zones`

Private locations (FR-7.1). `salt` seeds each clipped end's stretch (§4.1); only ingest reads it, and no response or export carries it. The radius range is enforced by the API, not the schema.

### 3.8 `jobs`

The queue (§4.1); there is no broker. A running job stays `pending`, with `locked_at` marking it taken. Finished rows stay for 30 days (§4.0), so partial indexes keep the claim and per-account reads cheap. `raw` holds an ingest's payload until the worker stores it. `error_code` is a failed ingest's reason, translated when read (§4.21); `last_error` is an English diagnostic; `seen_at` is when a failed ingest was dismissed in an app or its notification read; `notification_id` is the notification an ingest belongs to (§3.33). `attempts` counts claims, `retries` the reruns scheduled after a failure and `releases` the claims a shutdown handed back; the rest of `attempts` is the runs a worker died in.

### 3.9 `sessions`

The cookie value is a random UUID (`newToken`); the row keeps only its SHA-256, `token_hash`, the primary key, so a copy of the database or a backup holds nothing that signs in. Expiry is checked in SQL on every read; a daily sweep deletes expired rows here, in §3.10 and in §3.16 (`worker/auth_sweep.go`).

### 3.10 `password_resets`

Same shape as `sessions`, much shorter-lived (§4.9).

### 3.11 `track_tile_masks`

One unblurred mask per track per z14 tile it touches, drawn at ingest (§4.2.3). The PNG is in `track_tile_mask_data`, cascading from the mask row: a separate table keeps this one narrow for render scans and lets backups skip the bytes, which `rerender-coverage --masks` rebuilds. Masks live in Postgres because R2 round trips were most of a render (`PERFORMANCE.md`, 2026-10-09); at ~600 bytes a mask stays under the TOAST threshold. SQLite on the worker is the fallback if mask reads compete with map queries.

### 3.12 `admin_countries`

Overture's countries less OpenStreetMap's sea. `geom` is simplified for drawing; matching uses the full outline cut into ≤256-vertex pieces in `admin_country_parts`, so a coastline crossing is an index lookup (§4.2.4). Every outline table keeps `names`, the name in each app language but English, which is `name`.

### 3.13 `admin_regions`

The same two forms, the pieces in `admin_region_parts`. Keyed by `overture_id`, since not every region has an ISO code. A country without regions gets one row covering it. `local_type` is Overture's word for the kind of place (state, province, prefecture). `admin_boundaries_source` names the loaded extract, so seeding the same file again is skipped.

### 3.14 `track_country` / 3.15 `track_region`

Which countries and regions each trajectory touches, matched once at ingest and redone on every reseed; `track_county` and `track_city` (§3.32) the same a level down each. The cascade on `track_id` is the whole cleanup, since the tiles read these rows live. Matching reads the simplified `trajectory`: a ~3 m tolerance can't change a kilometre-scale intersection.

### 3.16 `email_verifications`

Same shape as `password_resets`. `email` is the address the code confirms; a change of address waits on this row until verified (§4.9). `code_hash` is the SHA-256 of the row's token hash and its 6-digit code, with the code's own expiry and wrong tries.

### 3.17 `user_identities`

Google, Facebook and Apple links (ADR-0009), keyed by the provider's stable `subject`, never the email. `UNIQUE (user_id, provider)` allows one identity per provider. An Apple link also keeps its `refresh_token` and the `client_id` it was issued to, the only way to revoke it when the account is deleted (§4.9).

### 3.18 `auth_handoffs` / `google_nonces`

One-time codes for a native app's browser sign-in, and nonces for Android's Google id_token (§4.9), hashed like `sessions`. Redeeming deletes the row in the statement that reads it; expired rows are purged on the next insert, so there is no sweeper.

### 3.19 `trips` / `trip_tracks`

`trip_tracks` cascades from both sides: deleting a track removes it from every Trip, an emptied Trip stays, and deleting a Trip deletes no track.

### 3.20 `spots`

Upserted on `(osm_type, osm_id)`. A place a planet import no longer sees is retired (`retired_at`), never deleted, so its captures stay (§4.25).

### 3.21 `spot_captures`

The primary key keeps the first capture, and no row is ever updated (§4.25).

### 3.22 `track_photos`

Several rows can name one image: a Trip copy's photo keeps the original's `image_key`, so the files go only with the last row naming them. No position column: `route_at` is a moment on the trajectory's M axis, located on every read, so route edits and Private locations apply to the photo (§4.27).

### 3.23 `exports` / `export_links`

No state column: until `ready_at` is set, a request's state is its job's. Parts live at `exports/{user_id}/{id}/{n}.zip` until `expires_at` (§4.29). An export link is hashed like `sessions` and goes with its export and with the account's sign-ins (`endSignIns`, `CloseAccounts`); expired links are purged on the next insert, so there is no sweeper.

### 3.24 `tz_parts`

timezone-boundary-builder's polygons in ≤256-vertex pieces (§4.30); `tz_boundaries_source` skips reloading the same file.

### 3.25 `trip_sends` / `trip_copies` / `received_origins`

`trip_sends` is the inbox, one row per Trip and recipient however often it's sent. `trip_copies` maps a sent Trip and recipient to the Trip the copy made, so a later copy adds to it. `received_origins` keeps every original an account has received, after the copy is deleted, so each arrives once ever (§4.23).

### 3.26 `admin_tile_geoms` / `admin_tiles_built`

Every level's outlines already clipped to each tile, shared by every account and emptied by a reseed; `build-admin-tiles` fills zooms 0–6 again, where a tile spans a country or more and its first request waited seconds. `admin_tiles_built` marks a built tile, an empty one included, so an empty tile isn't rebuilt on every request (§4.2.4). Below a level's merge zoom a tile reads none of it, so none is built.

### 3.27 `bike_paths`

One row per OSM way, upserted on `osm_id` and stored in Web Mercator, so a tile reprojects nothing. Nothing refers to a row, so a planet import deletes the ways it didn't see instead of retiring them (§4.24).

### 3.28 `daily_stats`

One row per UTC day and stat key, written once and never updated. No account id, by design (§4.32).

### 3.29 `r2_ops`

Object-store requests per UTC day and billing class, which every process adds to (§5.7).

### 3.30 `visitor_salts` / `visitor_days`

A random salt per UTC day, and the hash of each web visitor seen under it. Both are deleted for a day once its snapshot is stored (§4.32), and backups leave their rows out (`scripts/backup.sh`), so no dump outlives that. A restore starts the day on a new salt, counting its earlier visitors again.

### 3.31 `imagery_status`

One row: whether Satellite's imagery is offered to everyone, why not, and the usage it was decided on (§4.26). The worker writes it; a missing row means offered.

### 3.32 `admin_counties` / `admin_cities`

The County and City levels' outlines in the same two forms, pieces in `admin_county_parts` and `admin_city_parts`, matched into `track_county` and `track_city`. The `*_total` columns here and on the regions and countries count each level's own places below a place, for its tooltip; a country's `region_word` and `county_word` are what most of its regions and counties are. Each row is a place on its level, or the place above standing in for land the level's own leave uncovered (`kind`, §4.2.4). `region_id` and a city's `county_id` are the places it lies in; a stand-in's `county_id` is the County-level row it stands in for.

### 3.33 `notifications`

What finished for an account (§4.36), deleted 30 days after it was made. `batch` is the client's id for files picked together and `remaining` how many are still to come. `outcomes` holds an import's files that never became a job, duplicates and refusals, the rest of its outcome being read from its jobs; how a route edit ended (`ingest.EditOutcome`); how a Private location change went (`ingest.LocationOutcome`); which data download ended and how (`export.Outcome`); which Trip copy was sent and how it was answered (`tripCopyOutcome`); or which announcement it is (§3.34). `listed` is false for one that only pops up. `ended_at` is when its last file ended, `announced_at` when a read first listed it, `failures` and `files` how many of each it had then, and `settled_at` when nothing in it can change any more. `users.notifications_seen_at` is when the list was last opened.

### 3.34 `announcements`

What an admin announced (FR-11.5), kept for good. `texts` maps each language to its text, and `form_id` is the form it was sent from, so a second press of Send is the same announcement. `sent_by` is NULL once that admin's account is gone.

### 3.35 `plans`

Planned routes (FR-18, ADR-0052). `drawing` is the points and legs as drawn, read only to open the plan again; `route` is the line shown, simplified to a trajectory's tolerance (§3.3) but with no M, and with longitudes past ±180. `positions` counts the drawing's, for the account's limit. `external_id` names the save that made the plan and is cleared by any change, or the same drawing saved again later would be answered with the changed plan. It is one of the user's rows, so the account's deletion takes it by cascade.

## 4. Core Technical Workflows

### 4.0 The three ingest paths

They differ only in how bytes arrive; from §4.1 step 2 on the code is shared (`VISION.md` §4.1).

```mermaid
flowchart LR
    P1["Path 1: provider webhook<br/>(not built)"] --> PS[["provider_sync job"]]
    P2["Path 2: Health Connect, HealthKit,<br/>in-app recording"] --> SY["POST /v2/sync/tracks<br/>id = record id"]
    P3["Path 3: .gpx .fit .tcx"] --> UP["POST /v2/tracks/upload<br/>id = sha256(bytes)"]
    DR["Drawing"] --> DT["POST /v2/tracks/drawn<br/>id = the client's"]
    DT --> CK
    SY --> CK{"(user, source, id)<br/>already stored?"}
    UP --> CK
    CK -->|yes| DUP[already processed]
    CK -->|no| J[["ingest job,<br/>bytes in jobs.raw"]]
    J --> S2["§4.1 step 2: parse"]
    PS --> S2
```

- **Path 1** is a design only (`VISION.md` §4.1): webhook receivers answer at once and enqueue, and the backfill at connect is a separate, resumable, rate-limited job (§5.1).
- **Path 2** on Android: Health Connect routes written by other apps can't be read in the background (`ConsentRequired` even with "Always allow", checked on a device), so sync is foreground-only. Don't build a background route sync: it would bring in tracks with nothing to draw. Samsung Health exposes no routes at all. The iOS side, over HealthKit, is `apps/ios/docs/IMPLEMENTATION.md` §4.

**All three are idempotent on `(user_id, source, external_id)`**, under concurrent duplicates too. The check at receive time is a fast path; the guarantee is `idx_tracks_dedupe` plus the persist step's `ON CONFLICT DO NOTHING` (§4.1 step 6).

**Imports are rows of the `jobs` table** (`kind = 'ingest'`): every file and synced track is a job carrying its file name, source, state and error, so the Upload menu and the bell (§4.36) read imports with no uploads table (`imports.go`). App versions before Android 0.55.0 and iOS 0.47.0 list a failed one until its `jobs.seen_at` is set, through `GET /v2/uploads/active` and `POST /v2/uploads/seen`. A daily sweep deletes finished jobs 30 days after they finish (`worker/job_history.go`). `GET /v2/uploads/{external_id}` answers only from the caller's own jobs: an upload's id is its file's hash, which would otherwise tell anyone holding a file whether someone uploaded it. Clients refresh the map when an import finishes, not when its request returns, since the request only enqueued it.

#### 4.0.3 `POST /v2/sync/tracks`

Path 2's endpoint (`sync_tracks.go`); each track gets its own result. It is idempotent on the caller's record id, not a content hash, since a retry may serialize the JSON differently, and the raw key is scoped by source (`raw/{user}/{source}/{id}`) because that id is unique only within its source. `external_id` is pattern-checked because it goes into an object key, and type, name and description are held to the track edit's bounds, so a bad value is refused here instead of failing in the worker. `rejected` is only ever about the track or the account's limits: a fault on our side fails the request, since the apps send a rejected recording again only when asked. `parse.ParseJSON` decodes the body into the same structs the file parsers produce, so the pipeline has no Path 2 branch. A stored payload names the type `track_type`; one that still says `activity_type`, stored before migration 0057 on a database that never ran its rewrite, reads as type "unknown".

`POST /v2/sync/known` makes the server the one record of what was sent: an id is known if a `tracks` row or a `pending` job carries it, so a reinstall or a second phone agrees, and a deleted track is offered again.

#### 4.0.4 In-app GPS recording

A stopped recording posts to §4.0.3 with `source = "recorded"` and a UUID minted at recording start, so a retried submit is recognized. It goes there directly, not into Health Connect or HealthKit for Path 2 to read back: writing would need a route-write permission, and reading back would bring Health Connect's foreground-only route reads to points the app already holds. The cost is that other apps on the phone never see a recording. It is the one path that sets `name` and `description` at ingest. Its `track_type` is free text, which is why §4.0.3 bounds it. The app side is `apps/android/docs/IMPLEMENTATION.md` §5 and `apps/ios/docs/IMPLEMENTATION.md` §5.

#### 4.0.5 `POST /v2/tracks/drawn`

A drawing (FR-3.8, ADR-0051) is checked and enqueued like an upload, with `parse.Drawing` as its original under the extension `.drawing`, which no upload may have. Traps:
- **The start's zone is looked up in the request**, since the clock times typed mean nothing without it, and the original keeps the moments they came to. The zone is kept in the drawing and never looked up again, or a split part starting in another zone, or a later timezone release, would show the typed time as another one, perhaps on another day.
- **Every point has a millisecond of its own** (`spreadTimes`), since a route edit names a point by it (§4.7.7). So the shortest span, a minute, bounds how many points a drawing may hold.
- **A row or total reads a track's time through `shownSecondsSQL`.** Falling back to `duration_seconds` by hand would count a drawn track's typed span as time recorded.
- **`moving_seconds` is NULL while `drawn`, and `duration_seconds` while `end_estimated`**, on ingest and on every reprocess. `drawnTimesOf` decides `started_at`, the duration and `end_estimated` from the original each time, so a reset route edit brings a typed end back. It looks for a moved end on the route before Private locations clip it, since one can cover the cut. An end typed with no start leaves `duration_seconds` NULL, and Info reads the end from `recorded_ended_at`.
- **The trajectory's times never leave the account.** They are ids for route edits, splits and photos, and at their even pace the first visible one tells how much a Private location hides. `ingest.DisplayedTrack` times the visible points afresh for downloads, archives and Trip copies, and `Displayed.At` moves a photo's moment with them.

#### 4.0.6 Plans aren't ingested

`/v2/plans` (FR-18) checks a drawing as `POST /v2/tracks/drawn` does (`drawingOf`) and stores it in the request: no job, no original in R2 and no Pending state. So its line is simplified in Go, a chunk at a time (`ingest.PlanRoute`): PostGIS's simplification takes minutes over the worst drawing allowed and can't be interrupted. The list carries every plan's `route`, so a client draws and keeps them all from one request, and only opening a plan to edit it, or its GPX, reads the drawing.

### 4.1 Ingestion pipeline

```mermaid
sequenceDiagram
    participant C as Client
    participant A as api
    participant DB as Postgres
    participant W as worker
    participant S as Object storage
    C->>A: upload or sync
    A->>DB: existence check, INSERT ingest job with bytes in jobs.raw
    A-->>C: accepted
    W->>DB: claim job
    W->>S: put raw payload (PromoteRaw)
    W->>DB: clear jobs.raw
    W->>W: parse, clip at Private locations, touched tiles, simplify
    W->>DB: INSERT track ON CONFLICT DO NOTHING, ingest_complete false
    W->>DB: masks, dirty tiles, regions, enqueue render_fog, ingest_complete true
    W->>DB: render_fog claims, composites dirty tiles z14 to z0
    W->>S: put tile PNGs
    W->>DB: bump users.map_version
```

The order matters:
1. **Receive.** Validate, run `ingest.Check`, check `(user_id, source, external_id)`, and enqueue with the bytes in `jobs.raw`, a column of its own because the Upload menu reads `payload` on every row. A request writes nothing to object storage, so a 100-track sync answers as fast as one file; writing to R2 concurrently in the request would still grow with the batch. The worker stores the bytes before parsing (`ingest.PromoteRaw`); a retry after a failed write finds them still in the row. **Every rule a file can fail is in `Check`**: steps 2–4 and the bounds of the columns step 6 fills, on the points before clipping, which only shrinks a route. So a job fails only on our side, and the worker retries an ingest without limit. An upload's parse holds about 30 MiB for a quarter of a second at the 200,000-point cap, so the API parses one upload per CPU at a time and refuses one as busy past four waiting per CPU; a sync's points are decoded already. The worker runs `Check` on a job no request checked (`ingest.Job.Checked`): a Trip copy or the demo seed.
2. **Parse**, streamed: a 100-mile ride at 1 Hz is 36,000+ points. Parsers don't check ranges, so `keepValid` and `keepTimed` filter what they return, and `ParseGPX` reads only the recorded line in time order, since step 3 clips from whichever points come first and last. A file's name and description are stored only by step 6's insert, so a re-parse (`reprivacy`, a route edit) never overwrites one the person typed.
3. **Clip** against the account's Private locations, read when the job runs, before anything is stored (§7).
4. **Coverage** from the raw points: the touched z14 tiles, by segment. A route past `maxTrackTiles` fails, since a zigzag between far points could reach millions; a 10,000 km trip is about 12,000.
5. **Simplify** each stretch for display into `trajectory` (`ST_SimplifyPreserveTopology`).
6. **Persist** with `ON CONFLICT DO NOTHING`, then draw masks, mark tiles dirty and match regions. The row commits with `ingest_complete = false` and is flagged complete at the end. A conflict on an incomplete row is an earlier run cut off, so the job carries on with it (every step is safe to repeat) and step 1 doesn't count it as stored.
7. **Render** in a `render_fog` job (§4.2), not added while the account has one waiting unclaimed, since that job reads the dirty flags only once claimed. A bulk import queues one render.

**Clipping** (`ingest.ClipEnds`) drops the leading points inside any zone and then a further stretch past the edge, and the same at the end, since three ends on the edge would fix the circle and its center. The stretch is fixed per end, secret and at most a radius, the bound `reprivacy`'s search relies on (§7), except after a first segment out longer than a radius: that end is the segment's far point, since one placed on the segment would lie on the line to the hidden start, and a location change may then miss it, leaving it clipped further than needed, never less. `clip.go` says how it is drawn. Clipping a clipped route changes nothing, which a route edit's second clip relies on (§4.7.7). A route entirely inside zones is stored with a NULL `trajectory`, zero metrics and no masks instead of being dropped, so it comes back when the zone goes, and with `hidden_by` set (`ingest.HiddenBy`, §7).

**Antimeridian.** Each longitude moves by whole turns to within 180° of the one before (`unwrapLons`), so 179.95 → −179.98 is stored as 179.95 → 180.02; otherwise the segment ran round the world, with masks in every z14 column. Everything that meets −180…180 wraps back: masks (`tilemath.SegmentTilesBuffered`, `fog.projectToTile`), tracks tiles and region matching (`geo.WrappedSQL`), written GPX (`parse.WrapLon`) and route edits (`RouteEdit.Apply` unwraps again, and `Validate` accepts ±540).

**Stretches** (ADR-0050). A pause reaches ingest as `Break` on the first point after it (`parse.Point`), parsed from the original on every reprocess: each parser's doc comment says which of its format's marks it reads, and a synced track's `stretches` name the points directly. The apps work those out from a recording's pauses, from Health Connect's pause segments, and from HealthKit's routes and pause events (`testdata/client-rules/pause-stretches.json`), and measure and draw a Sync row per stretch the same way. Every step that drops points moves a dropped point's `Break` to the next one kept (`parse.Filter`), so deleting that point leaves the pause in place. Metrics, touched tiles and masks walk each stretch on its own (`parse.Stretches`); a one-point stretch is a dot of coverage and no line. **A PostGIS function that takes one line needs a part of `trajectory`**: `ST_InterpolatePoint` refuses a multi-line and `ST_EndPoint` returns NULL for one, so photo placement picks the nearest part (`ST_Dump`) and a span reads the first and last (`ST_GeometryN`).

**The queue** (`internal/worker`, whose package comment covers the claim, the three lanes and fairness): a render or export never holds up an upload, and a new user's upload goes ahead of someone's thousandth file.
- One account's lanes run side by side. That is safe because of `dirty_gen` (§3.6), `EnqueueRenderFog` queuing behind a claimed render, and Pending tracks staying out of composites (§4.2.5). Renders inside a job (route edit, reprivacy) take a per-account advisory lock (`lockRenders`), since a stale pass storing after a fresher one would leave its tile stale.
- A deleted account's jobs are never claimed (§4.28). `worker_test.go` pins the fairness and lane rules.
- A job failing on a database or storage error stays `pending` and reruns with growing delays for about 2.5 h, an ingest every 2 h after that without end (`worker/retry.go`); a bad file, a panic, a value Postgres refuses (SQLSTATE class 22 or 23), an original missing from storage, a route edit and `reprivacy` (§4.2.5) fail at once. A job whose worker died with it three times fails as abandoned; `worker/doc.go` says how a crash is told from an outage.

### 4.2 Fog of War — precomputed raster mask

```mermaid
flowchart LR
    T["clipped raw points"] --> S["segments, buffered<br/>by stroke width"]
    S --> M["per-track mask<br/>z14, 128 px"]
    M --> U["per-tile composite<br/>max"]
    U --> P["pyramid z13 to z0<br/>2x2 brightest"]
    P --> V["served: traced vector<br/>or tinted PNG"]
```

**Storage.** Coverage is a bitmap, one single-channel 128 px PNG (~19 m a pixel) per touched z14 tile, because a per-request `ST_Union` of thousands of polygons is the scaling wall (ADR-0003); `internal/fog`'s package comment says why that size.

**Stroke.** Each route is stroked about 48 m either side: wide enough that a walked neighbourhood clears between its streets (blocks are often 100–150 m deep), narrow enough not to merge parallel streets. The stroke needs the raw points, which is why masks are drawn per track at ingest (§4.2.3). A tile counts as touched when the stroke reaches it, not only the line (`tilemath.SegmentTilesBuffered`, walked a column at a time over exact pixel coordinates); otherwise `gg` clipped the overflow without a sign.

**Pyramid.** Each level up takes the brightest of four children, not their mean, so a place visited once stays clear at every zoom. A new track dirties a few tiles, so a render's cost doesn't grow with history.

**After a drawing change** a deploy runs `rerender-coverage` (`DEPLOY.md`), which marks tiles dirty and queues a render per account instead of rendering, so it never races the worker. A change to the stroke, the tiles a route reaches or `TileSize` also needs `--masks`, which redraws masks from `DisplayedPoints` in tile order so concurrent redraws don't deadlock. Until then a tile of the wrong size is refused when read.

**Serving.** `/tiles/v1/fog-vector/` (`fogvector.go`) traces the stored PNG per request into veil polygons and edge lines (~0.2 ms a tile), which clients draw as a fill and a blurred line: a crisp outline at every zoom, where a 128 px raster shown at 512 px was blocky or blurred. A tile is traced with its four neighbours' pixels along each side (`fog.Sides`), read with it in one query and fetched side by side, so an outline crossing a side meets the neighbour's exactly; extrapolated instead, the two met only within a fraction of a pixel, a kink at street zoom. A neighbour that can't be read falls back to that. Smoothing leaves points within a pixel of a side alone, so it keeps the meeting, and the clients draw the edge with butt caps so the overlap doesn't double.

The inversion is the server's because MapLibre can't invert a raster (no `raster-color`), and a shader would otherwise be written twice.

**Veils** (`coverageGroup.ts`) are darker than the basemap they cover, so explored ground is the lighter part of the map in either theme: dark ink at 0.82 over the light basemap, black at 0.7 over the dark one, which leaves the map under the fog readable. A cream veil over the dark basemap would make unexplored ground the brightest part of the screen. Over imagery, whose own darks would hide a dark veil, it is a cream mist at 0.82: at 0.6 it left imagery too clear to tell fogged ground from revealed. A visited place's outline and hover tint are drawn on the basemap and an unvisited one's border on the veil, so each veil carries its own colour for both: the veil's colour on cleared ground reads only while it contrasts with the basemap, and black on the dark basemap does not. The fog is designed over the vector basemap, with imagery optional (§4.26). The veil and the Country/Region fills are the layers document's `coverage` group (`ARCHITECTURE.md` §2.1), beneath the first basemap label, so labels stay on top: not the style's first symbol layer, which is the routes' arrows (`applyLayers.ts`).

#### 4.2.3 Per-track masks

Fog is composited from per-track masks (§3.11), drawn at ingest from points already in memory, so ingest costs the track's own tiles. **A dirty tile is always recomposited whole from the masks of non-Pending tracks, never decremented**, so a delete is one fewer row feeding it, with no re-parse of the tracks sharing the tile. An unreadable mask is skipped and counted. Tile routes are a plain lookup, and a request whose client has gone answers `499` without logging (`clientGone`).

**Refreshing an open page.** Coverage URLs change only with the tile version (§4.2.6). `GET /v2/coverage/status` reports `rendering` while any coverage-changing job is still `pending` (a claimed job stays `pending`), `ingest` included, since the watch starts before the render exists; one waiting out a retry's delay doesn't count. The client's watch (`useCoverageRefresh.ts`) refetches whenever `version` moves, not only when done, since a reprocess renders twice (§4.2.5).

#### 4.2.4 Country, Region, County and City levels

Below exact coverage, Fog reveals whole countries, then regions, counties and cities (FR-4.2). The levels switch only by layer `minzoom`/`maxzoom`, never blended. The layers document's `levels` carry each level's band and layers: the level control (the web's `fogLevels.ts`, the apps' `FogLevels`) locks one by moving its layers' zoom ranges to every zoom and the others' to none, so the lock never touches the mode's visibility. Every outline source has tiles at every zoom to 10 for that. Further out than a zoom below its band, a County or City tile holds two features (`mergedGeoms`): where the account has been as one, each place at least two pixels wide, and the veil for the rest. There a place is a few pixels: each as its own outline made a z6 tile of central France's towns 673 KB, and the explored ones each as their own made a heavy history's world tile 303 KB. The web highlights the place under the pointer with feature-state, which MapLibre Native can't set, so each level also has a picked-border layer whose filter matches the `fogPlace` var against the outline's tile `id`: the apps bind it on a tap, and its default, null, matches nothing. The `tiers` stay for Android builds before the level control, which name the level from them and throw on a tier they don't know. The control's words for the account's regions and counties are the commonest `local_type` in its country, filled into the document per request like the tile version, and in the Account's `fog_words` for the web, which builds its own document.

**Each level tiles the land**, so a route anywhere clears one place on it: where a level's own places leave land uncovered, the extract adds the deepest place above with an outline there, as a stand-in (`kind` is what it is). In a region with counties, its stand-in loses Overture's inland water: what the counties leave there is water the region's outline runs through to its border (the St Marys River, where Michigan's reaches Canada and Chippewa County stops at the shore), not land they missed. Water inside a county, or in a region without counties, stays the place's. A stand-in's piece under 1 km² is a sliver where a town's outline stops short of its county's, or of the coast its county's follows (232 of Harju County's 234 pieces, Tallinn's piers and beaches). One running partly along the coast or a cut lake, the country's outline less its land borders, joins the water; one enclosed by places joins the place it shares the longest border with, under the same parent first, so it names no hairline on hover and a walk through it clears the place walked in. One that is nearly all coast and touches no other place, an islet, stays. A city is an outlined locality whose parent is not a locality. Where two cities overlap the smaller is cut out of the larger, or the veil over both would stack. Only a level's own places are matched by geometry; a tile clears a place also when anything below it is matched, through the parent ids the extract takes from Overture's hierarchy, so drift between independently simplified outlines never leaves a cleared city in a fogged county. The explored counts, on the coverage status for the control and in each outline's feature for its tooltip, come from the same sets (`visitedCTEs`) on every request: a stored count would have to be undone by every deletion, route edit and Private location change. Only the totals, fixed by the outlines, are stored by the seed.

**Boundaries**: `scripts/boundaries-extract.sh` cuts countries, dependencies, regions, counties and cities from a pinned Overture release with DuckDB, off the server, dropping the code-less duplicate drawing of a disputed region. Counties and cities are simplified to 10 m: at full detail they would be 3.7 GB. **Neighbours keep their shared border at every step**, or slivers of veil open between them: simplified one by one, Ohio's counties stopped meeting along 1,780 km of border. The extract snaps each level's edges within 15 m back together per country (`ST_CoverageClean`), the seed simplifies each level's drawing as one coverage (`ST_CoverageSimplify`, the world for countries, per country for regions, counties and cities: the world's regions at once ran Postgres out of memory on the 4 GB droplet), and a tile simplifies its outlines together again, to a pixel. Disputed areas, drawn overlapping by Overture, stay as they are: cleaning would hand them to one side. Every level draws at every zoom, so each outline is drawn twice: 50 m near and 1 km for zoom 6 and out; drawn only for its own zooms, a country was 5 km off at zoom 10. Overture is OpenStreetMap's administrative borders assembled into polygons: Natural Earth, even unsimplified at 1:10m, put Niagara Falls in Canada and St Peter's Square in Italy; GADM's licence forbids redistribution; geoBoundaries mixes sources and licences country by country; and cutting the planet ourselves means redoing Overture's multipolygon assembly. **Every outline is cut to OpenStreetMap's coastline**, the water polygons from osmdata.openstreetmap.de that the basemap draws, so it matches a shoreline walk; outlines running into the territorial sea would count a ferry as a visit. Overture's own land clip follows a generalized coast for countries and regions (a straight line across Tallinn Bay, Kräsuli islet a triangle) and leaves counties and localities unclipped (Ust-Luga's took in 6,844 km² of the Gulf of Finland), so the extract takes each outline as drawn, territorial sea included, and cuts the sea itself, simplified to the 50 m the seed draws at and less islets under a hectare: at 10 m the countries alone were 31 million points, 718,000 islets among them, and drawing them ran Postgres out of memory. Simplifying the sea rather than the outlines leaves their land borders meeting, and each of osmdata's polygons is simplified whole before it is cut into pieces, so the pieces meet: simplified one by one, the gaps between them were straight lines of land across the sea. Outlines still run across lakes to the border in the water (Michigan's to the Canadian border in Lake Huron), so the extract cuts out every lake of 1,000 km² or more from Overture's water, simplified to 20 m; a smaller lake cut out would be a veiled hole in cleared ground, and intermittent ones are salt pans people walk on. The extract's file name carries what it cuts and the day of OpenStreetMap's sea (`geo.BoundariesKey`), since the seed skips a name it has loaded and osmdata keeps only its latest. Overture deletes old releases, so the extract lives in our app bucket; it stays out of the image and the repository, where a committed copy would be a distribution of the database under its own ODbL notice, and the public script is the record of how it was derived. `seed-admin-boundaries` replaces them in one transaction, re-matches every track and bumps every account's tile version. Matching runs once per track at ingest (`geo.MatchTrack`) against the full-detail pieces, the trajectory wrapped into −180…180.

**Served as live MVT, not a precomputed pyramid**: the cost scales with a fixed boundary set, not with history, so there's no dirty machinery to keep. Fog's query returns every outline with a piece at least 4 pixels across at the tile's zoom, its pieces under that dropped (an islet shares no border it could open), simplified to a pixel as one coverage, with whether the account cleared it, and the tile's sea, its frame minus those outlines, in the veil's colour so nothing shifts crossing a level; what drops out is sea. With every outline the world's z0 City tile carried 983 KB for the US's towns alone, and at one pixel z4 took 3 s to build. A tile's clipped outlines and sea are stored on its first request (§3.26), the built mark inserted first with `ON CONFLICT DO NOTHING` so a concurrent build waits; tiles to zoom 10 are kept, and the seed empties them last in its transaction. Cutting visited outlines out per request took 0.5 s at z0.

#### 4.2.5 Pending tracks drop out of every map read (FR-5.8)

A track is Pending (`edit_pending`) while an Edit route or Private location reprocess is queued or running, its geometry and masks stale or half-rewritten. **Every map read filters `AND NOT edit_pending`**: tracks tiles, Fog composites at every level and Country/Region. A new map read needs it too.

**Two renders per reprocess, inside the job**: enqueueing sets the flag and dirties the tracks' current tiles in one transaction; the job renders (dropping them), reprocesses, clears the flag (unless a later `reprivacy` still covers the track) and renders again. A failed edit clears the flag and renders, restoring the old masks. A failed `reprivacy` track keeps the flag, since its old masks ignore the new location, and is rerun after a growing delay, five times at most; so is the whole batch after a run that failed outright. Pending clears before Fog is current, so clients refetch on `/v2/coverage/status`, not on the badge (§4.2.3). The web hides a Pending route itself as soon as the list shows it, apart from the user's hidden set. Clients then poll `GET /v2/tracks/pending` for their ids, at most 200 a request (`pendingBatches`). Every client's list is an area's, so a list speaks only for the rows it holds (`pendingChange`): one of those finishing means rereading the list, and one it doesn't show finishes by the check alone (`pendingCheck`).

#### 4.2.6 Caching: one tile version per account

Every per-user tile is cacheable for good under the account's **tile version** (`tile_version` from `/v2/coverage/status`, and in every tile path of `/v2/map/layers`): `private, max-age=31536000, immutable` when asked with the account's own version, `private, no-cache` otherwise. None passes a shared cache: the origin isn't behind Cloudflare (`ARCHITECTURE.md` §1.2), and a tile points at where its owner lives.

**The version is a counter, `users.map_version`**, not a timestamp: the latest `rendered_at` goes backwards when tiles are deleted, and a key must never return for different content. **Every change to tile content is followed by a bump**, the change first, so a tile fetched in between is newer than its label, never older:
- the worker, after every render pass that stored anything, a failed one included;
- changes with no render behind them: enqueueing a reprocess, deleting or editing a track, a timezone change, a Trip membership change, the demo reset;
- the Spots and bike-path imports and `seed-admin-boundaries`, for every account.

A release that changes what a tile kind draws gives it a new path (`countries`): a migration's bump runs while the previous release still serves.

On the wire the version is prefixed with the start of the account id, so two accounts on one device never share a key. The tracks layer adds a per-page `v` (load time, then a counter), so a change the page made before a new version arrives isn't served from cache, not even another tab's. One upload invalidates every tile of the account; a per-tile key is the next step if measurements call for it.

### 4.3 Track vector tiles

**Tracks are a live query** (`handleTracksTile`), `ST_AsMVT` over the account's non-Pending tracks, because they follow filters that can't be precomputed. A route stored past ±180 is drawn through `geo.WrappedSQL`, a part each side, since PROJ would rejoin the parts round the world; a tile on the far side matches it through its envelope shifted 360°.

**The filter is the list's** (`parseTrackFilter`, §4.7) without its area: the apps always append `from`/`to` to the document's tile path, the web only while Dates is set (FR-5.12), since an absent bound means unrestricted. Type, Distance, hidden and focused are id sets the `tracks` group's filters bind (ADR-0048): a change refetches no tile, but MapLibre re-parses the source's loaded tiles in its workers, about 180 ms over 1,000 heavy routes in Chrome and longer in Firefox. **The hover, which changes per row as a pointer moves down the list, is not a filter**: the web copies the hovered route's lines out of the loaded tiles into the `track-hover` GeoJSON source (`setHoveredTrack`), which Android, without hover, leaves empty. **On the web the map and the list are one set** (FR-5.11): the id sets come from the list, and past its cap the `capped` and `listed` vars limit every route layer to the listed ids, and the tiles carry `since`, the start of the oldest listed track: the newest 1,000 in view are exactly the routes in view starting at or after it, so a low-zoom tile holds about the listed routes rather than the whole history (`PERFORMANCE.md` "Heavy accounts": 8.6 MB to 440 KB for 20,000 tracks). A pan that changes the oldest listed refetches the tiles. `capped` defaults to false in the document, so a client that never binds it draws every route. Under the cap the allow-list stays unbound, or every pan would blank the new edge until the list reloads. **Every refresh gets a new URL** (the per-page `v`): MapLibre caches overzoomed slices by URL, and an unchanged one kept a route's pre-edit shape past z14.

A route has four looks (normal, Checked, Focused, hovered), each with and without imagery, so eight in all; a change to one is a decision about the other seven. The look is the layers document's, in both of its views, and a property one view sets the other sets too, or it stays on the map after a switch.

An app's recording under way is the `live` group (`liveGroup.ts`), a GeoJSON source the app fills from the phone with a line per stretch of two fixes or more (`testdata/client-rules/stretch-lines.json`) and its latest position, drawn over every mode and label; the web leaves it empty.

#### 4.3.1 Pace-colored segments

A GeoJSON layer over the routes for the focused track, since a vector tile can't carry per-vertex colour; `GET /v2/tracks/{id}/route-metrics` computes speeds from `trajectory`'s vertices and their M times, and the runs of points by band (`paceBands`), which clients slice the points by. Each client adds the whole line in recording order, marked `route`, for the direction chevrons; on the runs they would bunch wherever the pace changes. The chevrons are text in the layers document, in a one-glyph font beside the basemap's (`apps/web/scripts/chevronFont.mjs`), since only text placed along a line honours `text-max-angle`: an icon or a line pattern piles up into a blot on a wiggle, and a pattern also stretches up to 2× within a zoom level. **The font must be on the basemap's origin before a document naming it ships**, or no client draws chevrons. Android bands the Sync tab's candidates, not yet uploaded, by the same rule; both run `testdata/pace-bands.json`. The bins span the whole route and no run crosses a gap (`paceBandsInStretches`), and a stretch's first point takes its second's speed; `stretches` gives each stretch's first index. Douglas-Peucker keeps vertices by shape, not speed, so a straight stretch shows coarse bands; the fix is re-parsing the focused track's raw payload, as Edit route does.

#### 4.3.3 Map image export

Client-side (§5.5); Android and iOS follow the same design (`apps/android/docs/IMPLEMENTATION.md` §3.5, `apps/ios/docs/IMPLEMENTATION.md` §3.5). The largest size offered is the smaller of the GPU's render-buffer limit and MapLibre's 4096 px canvas cap (`maxExportSide`), since past either MapLibre silently draws smaller.

**Capture renders a second, hidden map** at the window's CSS size and the live camera, with the resolution from `pixelRatio`, so labels and lines keep their on-screen proportions. It applies the same layers document without Spots, with the live map's hidden and bold ids and bands, so **a change to how the live map attaches layers reaches the export too**. The `plans` group's source stays empty there, since plans aren't clipped by Private locations (ADR-0052). The apps leave the `live` group's source empty too, so a recording under way stays out of the image (`apps/docs/SPEC.md` FR-2.11).

**Photo markers are drawn onto the final canvas**, beside attribution (§5.6) and the watermark, by the shared `photoMarkerLayout` cases and the live markers' constants (`photoMarkerLook.ts`, `PhotoMarkerLook`); a symbol layer would put every thumbnail in the style.

**The server draws the stats card** (`internal/statscard`) so its numbers and look have one implementation; the map stays here (§5.5). The PNG is the panel alone at the image's scale, placed above the watermark by the `statsCardPlacement` cases. Export draws the card the frame previewed.

### 4.5 Per-track pace, and distance trends

Pace is route context on one track (§4.3.1) and trends a plain rollup per period; nothing further (`VISION.md` §1.1). Moving time is summed in ingest's distance pass (`computeMetrics`). **Info's text is the server's** (`internal/trackinfo`, `POST /v2/tracks/info`): its lines and note come formatted in the account's units and language, so pace, speed and the stopped speed the note names (`ingest.MovingSpeedThresholdMps`) have one implementation; each client lays them out and adds the bands' legend from the layers document. The trends query left-joins its sums onto a `generate_series` of every bucket, so empty periods are zeroes and the Profile page's chart shows its gaps.

### 4.6 Overlapping tracks

One ride synced from a watch and uploaded as its `.fit` has two `external_id`s, and nothing on ingest matches them (ADR-0039); the hint is FR-3.5 (`ingest/overlap.go`). Time is compared because it is what every copy agrees on, and measuring against the longer duration keeps a short walk inside a long hike apart. Each track is compared by `recorded_started_at`/`recorded_ended_at`, its parsed first and last point narrowed to its split range but before clipping and edits, since Private locations shorten the shown span. The lookup stays a range scan on `idx_tracks_user_recorded_start`: an 80% overlap bounds the start difference to a quarter of the span. **Android's Sync tab applies the same rule** (`sync/Similar.kt`, tested against the same cases); change both.

### 4.7 Track listing and filtering

**One filter parser** (`parseTrackFilter`) serves the list, the area list and the tracks tiles, so the panel and the map can't disagree. **The web's area list is an endpoint of its own** (`GET /v2/tracks/area`, `track_area.go`): slim rows, since it reloads on every settled move, and `GET /v2/tracks` stays what the apps and a Trip read; the editing panel reads its tracks in full (`GET /v2/tracks/{id}`) and keeps them while it is open, since a move of the map or Back takes rows out of the list: a missing row is read again, and only a `404` closes it (`useEditWindow.ts`); a missing row's reprocess is the Pending check's to finish (§4.2.5). A view across the antimeridian is two boxes, parsed as Spots' are (§4.25), each `&&` against constant parameters so `idx_tracks_spatial` answers the OR; a route stored past ±180 (§4.1) also matches the boxes shifted 360°. A track with no route matches by its location's circle instead (§7). It returns the newest 1,000 and the area's `total`; without `bbox`, the newest `limit` of the whole history, for the opening view. **On the web only a camera move the app didn't make reloads the area**: `flyToBBox` and the opening view's jump mark theirs (`APP_FLIGHT`) for `useAreaList.ts` to skip, and the opening view and Dates' flight ask for their area once they land; a new way of moving the camera must mark itself or decide to reload. **The map's lists are unpaged**: the facets, the routes' id sets and Check all need the whole result, so Type and Distance filter client-side over it, and the map draws every match. **Library pages `GET /v2/tracks` with `page`** (`track_page.go`, `SPEC.md` FR-17.1): numbered offset pages, since a person jumps to a page under any of four sorts, with `id` breaking ties in the sort's direction, since two sources' copies of a ride share a start time. Search and Distance are parsed apart from `parseTrackFilter`, so the tiles never take them. A page picks its 100 ids before computing the row columns, so the bbox and Trips subqueries run per shown row. Search is `strpos` over `unaccent(lower(…))` (the `unaccent` extension, migration 0063), so `%` and `_` are plain text; it scans the account's rows with no index. **The web's Library page is a React island** (`apps/web/src/library/`) in a Go page (`/library`), so it shares the Tracks panel's filters, Check all and delete dialog (`ui/trackControls.css`); it reads these pages and keeps sort, filters and page in the URL (`libraryState.ts`). The URL holds the Type filter as the types left out, as the panel does, and sends the types kept, so on a cold load with types left out the first request goes without them, for the bounds. **`bbox` is computed, the short way round**: PostGIS keeps the box in the geometry header, and one wider than 180° is recomputed from `ST_ShiftLongitude` with the narrower kept. **Every day is the track's local day** (§4.30); the account's zone decides only what "today" is. The histogram pages by track-day, since the slider packs only days with track. `track_type` is the source's free text, never normalized; how to show one (`internal/tracktype`) comes beside the rows, once per type, in `requestLang`'s language.

**Device rules are one set on every client**: the web, Android and iOS run the same cases for each rule `testdata/client-rules/README.md` lists, so a rule can't change on one platform alone.

#### 4.7.5 Delete a track — a full purge (FR-5.6)

The cascade takes masks with their bytes, region rows, Trip memberships and photo rows. Object storage has no foreign keys, so `handleDeleteTrack`:
- removes the raw payload only when no other row (a split piece, a Trip copy) names it;
- reads the photo keys before the `DELETE` and removes them after, keeping any a copy still names (§3.22);
- reads the track's tiles from its masks **before** the cascade, marks them dirty and enqueues a render; recompositing (§4.2.3) does the rest.

A group delete runs one request at a time, so several don't mark the same tiles at once.

#### 4.7.7 Edit route, and the recompute flow

```mermaid
flowchart TD
    E[Edit route save] --> P
    S["Split: route edit<br/>plus new piece row"] --> P
    Z[Private location change] --> P
    P["one transaction: edit_pending,<br/>current tiles dirty, version bump,<br/>edit_route or reprivacy job"] --> R1["render: Pending dropped"]
    R1 --> RE["reprocess from raw: clip,<br/>narrow to piece, apply edit, clip again"]
    RE --> U["UPDATE row, overwrite masks,<br/>rematch regions, old and new tiles dirty"]
    U --> C[clear edit_pending]
    RE -.->|edit failed| F["clear edit_pending,<br/>old tiles dirty"]
    F --> R3["render: back as it was"]
    RE -.->|reprivacy failed| Q["stays Pending,<br/>rerun after a delay"]
    C --> R2["render: back with new masks"]
```

**The edit is a spec replayed over the raw payload** (`tracks.route_edit`, `ingest.RouteEdit`): add, keep, remove, break, drop and move, every point named by its unix-ms timestamp. Break keeps the knob points and the later one starts a stretch (ADR-0050); an added point takes a time between its neighbours', since a timestamp is its name. Points are added before ranges are removed, so a client takes an added point's moment out of the ranges an earlier Bridge removed, and gives it a moment nothing was recorded at, or the point removed there would come back with it. The original is untouched, so Reset is a NULL spec. Timestamps rather than indices, since indices into the clipped list shift when a Private location changes and `reprivacy` replays the stored edit over a differently clipped list; so a route without forward-running timestamps can't be edited.

**Reprocessing is ingest's own pipeline ending in an UPDATE** (`reprocessTrack`, shared by the `edit_route` and `reprivacy` jobs): the same load and clip (§4.1 steps 2–3), the edit, and **a second clip**, because chopping away the first point outside a zone would otherwise expose the points behind it. It clears region rows before re-matching, since matching only inserts, and overwrites masks in place so a tile the route still crosses never lacks one. `edit_pending` is set with the enqueue, guarded by `AND NOT edit_pending` so a track can't be edited twice at once, and cleared on any failure, leaving the previous route (`FailRouteEdit`), a job that panicked or was abandoned included. Each reprocess is worked out and checked, the tile limit included, before anything is written (`prepareReprocess`), and an edit job prepares every piece of a split before applying any, so a refused edit leaves every piece as it was.

**The editor's points** (`GET /v2/tracks/{id}/route-points`) are re-parsed from the raw payload and clipped as the job will clip them, since the raw payload still holds the hidden ends. Each client's editing session folds its ops with the server's predicate, stretches included (`testdata/client-rules/edit-route-*.json`, which the server runs too: `edit_rules_test.go`). Ingest and every reprocess store whether those points' timestamps run forward (`editable_times`), so the list can say so (`route_edit`); NULL, not yet looked at, passes.

**The web edits in Draw's panel** (`EditPanel.tsx`, in the Tracks panel's place), with one Save for its sections. The first route tool picked reads the points, not the panel's opening, since that counts toward the hourly limit and hides the other tracks. The route and the photos share the map's clicks: a tool in hand takes the photos off it, and leaving the Route section puts the tool down. A closed section is hidden, never unmounted, or photos being prepared would stop and an unsaved change of place would lose its row. Its session (`draw/useRouteSession.ts`, `draw/editing.ts`) shares Draw's look and point tools, not its value (§4.39): a recorded route has tens of thousands of points, each named by its moment, so its steps are ops folded into the spec and replayed.

- **A point the web adds replaces what the spec said between its two neighbours** (the `thread` op). The op drops the edits under the line and removes the recorded moments there anew, in ranges around the new points, so bridging a section again leaves nothing of the path before in the spec. Add point, Split between two points and Bridge along paths all go through it, and it writes only the spec's own fields, so the apps open such an edit like any other.
- **Each point of a path and each range between two of them counts toward the 10,000 entries an edit may have**, so a path is thinned before it goes in, and the web refuses at Apply what the server would refuse at Save.
- **Each point's tool has a slider beside the map**, since recorded points can be too close together to click between or tell apart.
- **Move point drags only the point picked**, by a click or the slider: a drag that took whatever point was pressed would move one when a click slips, and any other drag has to pan the map. Letting go commits the move without Apply, since a point already drawn in its new place would be lost by a Save before Apply.
- **What follows the pointer has a map source of its own** (`map/routeEdit.ts`): sending a long route to the map's worker on every move drops the drag to a few frames a second.

#### 4.7.8 Split a track (FR-5.9)

**A piece is a row over the same raw payload, narrowed to a stretch** (`split_group`, `split_from`, `split_to`, inclusive, so pieces share the point they meet at). Everything that turns a raw payload into points narrows through `LoadPiecePoints`, after the Private location clip and before the edit (the reprocess, `DisplayedTrack`, the editor), and clips the narrowed ends again, since a split made at home leaves an end inside a zone. The range sits outside `route_edit`, so Reset returns a piece to its own stretch. Both pieces start with the same `route_edit`, and Apply puts every added point among whatever points it is given, so the reprocess and the split check take only the added points inside the piece's range (`RouteEdit.ForPiece`). Where no point was recorded at the split, narrowing puts one on the line there, so both pieces still meet; a piece's own edit then sees a recorded point at its end, and `ForPiece` turns the added point there into a move. When a Private location hides that end, judged by the recorded line, the added point stays an added one, or the piece would stop short of the split; the stored edit therefore keeps it as added, and `ForPiece` runs again on every use.

**Split rides on the route edit**: one request and job, with the new piece Pending from its insert. Its `external_id` is the original's plus `#split:<ms>`, so a re-import still matches the original row and pieces never collide. If the job fails, the new piece has no geometry.

### 4.8 Track graph — a private, per-user contribution grid

`/profile` (FR-6) is server-rendered from two queries however many years it shows (`profile_page.go`): the day histogram over the whole history and Trends. Every year's cards are derived in Go from local-day buckets (§4.30). `internal/web/format.go` ports the web's `format.ts` and changes with it; its `Imperial` decides every client's units, sent as the Account's `unit_system`. Shading is a count or distance quantiles of that year's active days, never a composite effort score, which would need a training-load formula.

The explored places (FR-6.3, `profile_exploration.go`) open a level at a time by link, as the page's toggles do, so a request queries only the countries and the opened chain, never an account's thousands of cities at once. Explored comes from `visitedCTEs`, the sets Fog's tiles and tooltip count from, and the totals from the seed's `*_total` columns. The count words are the web's Fog catalog entries, copied into the server's as `fog.count.*`: the profile is server-rendered and can't read the web's.

### 4.9 Accounts and sign-in

Email and password with server-side sessions, owned end to end, so no vendor can revoke sign-in (§4.0). Google, Facebook and Apple are optional extra ways into the same accounts, and every sign-in ends in one `startSession`, so nothing downstream knows how an account signed in. What each flow does is FR-1.

**Sessions** are an opaque cookie (§3.9) checked in SQL on every request; sign-out deletes the row. `requireAuth` puts the user and its timezone in the request context, `requireVerified` wraps every route that needs a confirmed email, and resend and change-email are only `requireAuth`. Sign-in counts failures only, per email and per address, before the password is compared. A reset ends every session and reset row, then starts one session.

**An email change waits for proof**: the verification row carries the new address, and verifying applies it with the account row locked. Applying it at once let anyone take an unproven address, blocking its owner's signup and, after a reset, handing them an account whose provider link belonged to someone else.

**A verification code** (`verify_code.go`) proves the mailbox to the session that types it, so a first verification keeps that session and ends the rest. The email carries no link, since mail security scanners open every link in a message. Only the account's newest row is checked, so a resend or address change retires the older code. Each account confirming an address has a code of its own, so the per-code and per-account limits alone would let many accounts guess at one address together: wrong codes are also counted per address across accounts (`codeTriesPerAddress`), and a change to an address another account is confirming is refused. The hash binds each code to its row, so equal codes in two rows differ.

**Mail** (`internal/mail`) goes through ZeptoMail's HTTPS API when `ZEPTOMAIL_TOKEN` is set, since DigitalOcean blocks outgoing SMTP, and plain SMTP otherwise. With neither configured it logs messages in dev, but on an `https://` deployment only that a message wasn't sent, since a logged link opens the account. A failed send surfaces only when someone asks for mail, so the `worker` checks the provider every 5 minutes without sending (`mail.RunCheck`) and an alert watches the result.

```mermaid
sequenceDiagram
    participant App as App
    participant Tab as Custom Tab or browser sheet
    participant S as api
    participant F as Facebook
    App->>Tab: open /v2/auth/facebook/start?app_challenge=S256(v)
    Tab->>S: start
    S-->>Tab: round-trip cookie (state, challenge), redirect
    Tab->>F: consent
    F-->>Tab: redirect to callback with code, state
    Tab->>S: callback
    S->>F: exchange code with app secret, GET /me
    S->>S: resolve account, INSERT auth_handoffs
    S-->>Tab: redirect holdmytrack://oauth?code=id
    Tab-->>App: code
    App->>S: POST /v2/auth/handoff {code, v}
    S->>S: DELETE RETURNING, verifier and expiry checked
    S-->>App: session token
```

**Sign-up from an app** opens `/signup?app_challenge=` in the same kind of tab, so its sign-ups pass the page's Turnstile check; the form carries the challenge, and the new account gets the handoff instead of a cookie (`signup_page.go`). That page shows no provider button and no link, since each would finish in the tab instead of the app.

**The web flow** (`oauth.go`, shared by `google_auth.go` and `facebook_auth.go`) is the authorization-code flow run server-side with no provider script or library (ADR-0009); in a browser the callback sets the session cookie instead of the handoff. Round-trip state is one `SameSite=Lax` cookie. Every failure shows one generic message, the cause only in the log.

**Google** adds PKCE, and is linked by verified email: `resolveVerifiedUser`, shared with Apple, says how linking an unverified account closes pre-account takeover. Android posts a Credential Manager ID token to `POST /v2/auth/google/token`, whose signature is checked since a client sent it (`google_idtoken.go`), and whose nonce, asked for first from `POST /v2/auth/google/nonce`, the post spends, and requires once `MIN_ANDROID_BUILD` passes the first build that asks for one, so a copied token signs nobody in; iOS runs the browser flow with the handoff, as for Facebook, so it needs no Google SDK.

**Facebook** is **never linked by email**, since Facebook doesn't say the email is verified: an email already in use is refused and a new account starts unverified. A Facebook link made under a victim's address doesn't survive the victim taking the account over: Google's and Apple's unverified branch drops it, so does a password reset of an unverified account (`resetPassword`), and a first verification needs the code typed in a session of the account, which only its linked Facebook or a reset can start. Both takeovers end sessions, app handoffs and reset links in their transaction (`endSignIns`). In an app the redirect carries a code, not a session (RFC 8252), because any app can register `holdmytrack://`: without the verifier a code is worthless, and a wrong guess burns it. Meta's SDK was rejected for its default event logging and advertising-ID collection. `resolveFacebookUser`'s new-account path has no automated test.

**Apple** is linked by verified email like Google. Three traps: the client secret is an ES256 JWT this server signs per request with the Sign in with Apple key (`appleClientSecret`); asking for the name and email makes Apple answer with a cross-site `form_post`, so its round-trip cookie is `SameSite=None` and `crossSiteAPIWrite` lets Apple's origin post the callback, which only the state check then trusts; and Apple accepts only an `https://` return URL on a registered domain, so the flow can't complete against a local stack. The name arrives only in the first authorization's `user` field. The iOS app posts its authorization code to `POST /v2/auth/apple/token`, exchanged under the bundle ID, so no token a client sent needs its signature checked. The refresh token is kept with the client id it was issued to (§3.17), and `closeAccount` revokes it once the deletion commits, logging a failure. Apple's notifications are JWTs checked against its published keys (`jwks.go`, shared with Google's Android tokens).

**Credentials**: a deployment serves app and API from one origin, so the API allows the dev and test origins (`devOrigins`) only when `APP_BASE_URL` is on localhost. MapLibre's tile fetches bypass `api.ts`, so `requestCredentials.ts` adds credentials only for the API's own origin; the basemap CDN and imagery would refuse a credentialed request. The test suites' cookie trap is in `DEVELOPMENT.md`.

**Settings**: the JSON API and the page call the same cores in `account.go`, and Android reads the page's option lists from the same functions, so what a client offers is what saving accepts. `loadAuthResponse` builds every account response.

### 4.10 The no-signup demo

**A real, read-only account**, so the demo runs the real auth, ingest and fog pipeline instead of a second one in the browser. **One shared account, recognized by its fixed id** (`DemoCustomerUserID`): the session lookup compares against it, which makes it read-only and exempt from verification, and every query that must skip the demo (password reset, Google's email match, Trip recipients, `set-admin`) excludes the same id. `requireNotDemo` enforces read-only; disabled controls are a courtesy.

**Seeded at deploy through the real ingest** (`seed-demo-customer`), since seeding per visitor would take minutes. `demo_data/manifest.json` carries what a file can't (names, photos, Trips, captures, plans) and is applied on every run. Its keys are stable across deployments: a capture names its place by OSM type and id, not `spots.id`. `--reset` exists because the idempotent skip is blind to edits.

**The export** (`export-demo-tracks`) writes `DisplayedTrack`, never the original, because `demo_data/` is in a public repository: what zones and edits removed must be absent from the file. A drawn track is refused, since GPX can't mark its times as made up (ADR-0051). Captures are those between the run's first and last point, except places reaching into the owner's Private locations. Traps: the demo's own Private locations clip again when seeding, and two people's recordings of one outing both stay (§4.6), so export one.

**Per-address limits key on `clientIP`**, which reads Caddy's `X-Forwarded-For`.

### 4.19 Server-rendered pages (ADR-0012)

**Security.** No page may be framed (`frame-ancestors 'none'`), since a framed signed-in page's clicks are same-origin. Scripts run only from this origin's files (`script-src 'self'`), so a template keeps its script in `static/`, never inline; `internal/web`'s tests refuse an inline one. Page forms require `Origin`, or `Referer` when the browser omits it, to match `APP_BASE_URL`; `/v2` writes refuse a foreign `Origin` and accept none, as the native apps send none. This stops an auto-submitted `text/plain` form from signing a victim's browser into an attacker's account through `/v2/auth/login`, which `SameSite=Lax` doesn't. Auth pages and JSON endpoints call the same cores, which return an `accountError` (a status and a catalog key) for what a person should see.

**Turnstile** (`httpapi/turnstile.go`) guards `/signup` alone, so only that page's CSP adds `https://challenges.cloudflare.com` to `script-src` and `frame-src`, for the widget's script and its iframe. `createAccountLimited` checks the form's token with Cloudflare's siteverify before it takes the address's signup slot, so a slow answer holds none, and skips the call for an address already at its limit. A siteverify that can't answer, or reports an error no visitor can fix, refuses the signup as one to try later, so the check can't be skipped by making it fail.

**The React shell** (`templates/app/app.html`) is `/` for a signed-in account. The handler redirects first (no session, unverified, no Country), so the first-run gate is the server's. Every sign-in, demo start and sign-out redirects to a bare `/`, so no session inherits another's camera. The Go image never sees Vite's manifest, so `vite.config.ts` gives each entry (the map's `app`, Library's `library`) and its stylesheet fixed names, which the pages link with the build version and Caddy serves `no-cache`. Styles two entries share are `@import`ed by each entry's stylesheet, since a CSS chunk of their own would have no `<link>`. The header's Take a tour (FR-4.14) is a link to `/?tour` on every page; on the map, the app takes over a plain click on `[data-tour-start]` and starts the tour without a reload, so the header's own script holds nothing of the map's.

**The Upload menu and the map talk through window events.** `static/upload.js` owns uploading on every page, and the React app only sends and listens:

```mermaid
sequenceDiagram
    participant M as Map app (React)
    participant U as Upload menu (upload.js)
    participant B as Bell (notifications.js)
    M->>U: hmt:upload-files (a drop on the map, or the first-run panel's picker)
    U->>U: data-in-flight = imports in flight
    U-->>M: hmt:imports-in-flight (count, for the first-run panel)
    U-->>B: hmt:imports-in-flight, hmt:notifications-changed (read again)
    U-->>M: hmt:imports-changed (an import finished)
    M->>M: reload the list and the days
```

The first-run panel (FR-5.10) reads `data-in-flight` on mount before it listens, since the menu may have rendered before React mounted.

**For the apps** a page is the same page marked by the `hmt_app` cookie (FR-9.6, ADR-0042), set in the WebView's cookie store, because a header reaches only the first request and a query parameter wouldn't survive links and redirects. Its value, `android` or `ios`, is `PageData.App`, for wording that names a platform. Traps: the public cache key includes the value, and a WebView form POST carries the API's origin, so the app's `API_BASE_URL` must be `APP_BASE_URL`'s origin.

**Pages that quote the system change with it**: Help's numbers; the privacy policy's processors, cookies, session lifetimes and backup window, in both language files with their date.

### 4.20 Admin panel (FR-11)

In the app, reusing sessions, renderer and formatting, and showing the product's view of an account instead of raw tables. `is_admin` is written only by `set-admin`, so the web is never an escalation path; an email allowlist (admin is whoever registers the address first) and a promotion page (a stolen admin session escalates) were rejected. Access is read per page and fails as a 404, so a revoke applies on the next load. `/admin` charts `daily_stats` (§4.32) as server-drawn SVG instead of sending it to Grafana, which keeps about 14 days and draws a daily value as a flat line.

**An announcement is the one thing the panel writes**, so a stolen admin session could reach everyone: the text is plain and its link is checked to stay on the site (`sitePath`), never a way to another one. The draft is in the preview's address, so a link from anyone could hold one: only a draft with the session's own token (`draftToken`) is previewed with its Send button, and any other opens the form. Sending writes one notification per account, in one statement. Each names the `announcements` row and the words are read from there, so an edit is one update and nobody's read state moves; withdrawing deletes the notifications and keeps the row.

### 4.21 Localization (FR-12)

No i18n library: each surface has flat `key → message` catalogs with `{name}` placeholders and plural forms as sibling keys, and a test per surface checks every catalog against English for keys, plural forms and placeholders. A language needing gender agreement or nested selects is when to adopt one. **The language is decided once, by the server** (`i18n.Resolve`); the map app reads `<html lang>`, and the style, emails and errors take the request's, so no two parts of a page disagree. The menu's choice is a cookie because the server needs it with the request (exempt from consent under ePrivacy Art. 5(3)), and signup doesn't copy it into the account. Automatic is never shown checked, since a cached signed-out page can't tell a choice from the browser's language. One URL serves every language, so crawlers index English.
- About and Help have whole-page Russian files: **a change to an English section needs the same change in its `.ru.html`**.
- The worker stores `jobs.error_code` from ingest's sentinel errors, rendered in the reader's language; a request refusing a file with `ingest.Check` sends the same code's message. **A new user-visible failure needs a code and an `ingest_error.<code>` message in every catalog.**
- `ru.ts` is typed over `en.ts`'s keys, so a missing translation fails `tsc`.
- The served style is one document per language and flavor, picked by `?lang=` rather than `Accept-Language`, so MapLibre's URL-keyed cache never mixes languages; a test holds the two language lists together.
- Android sends its locale as `Accept-Language`.

### 4.23 Trips (FR-13)

```mermaid
sequenceDiagram
    participant S as Sender
    participant A as api
    participant DB as Postgres
    participant W as worker
    participant R as Recipient
    S->>A: send a copy to an email
    A->>DB: INSERT trip_sends and notification SELECT a verified account, else nothing
    A-->>S: same answer either way
    A-)R: email in the recipient's language
    R->>A: accept
    A->>DB: DELETE trip_sends, notification read, INSERT trip_copy job, one transaction
    W->>DB: Trip's tracks not yet received
    W->>W: DisplayedTrack as GPX, or a drawing for a drawn track, under the recipient's raw prefix
    W->>W: ingest.Process as the recipient, source trip
    W->>DB: trip_copies, received_origins, photo rows sharing files
    W->>DB: bump the recipient's version
```

**A Trip holds only its owner's tracks**: adding reads the caller's rows `FOR KEY SHARE` and fails unless it found every one; the lock makes a concurrent delete wait instead of failing the foreign key. The `trip` filter needs no ownership check, since every query it narrows is already the caller's. Every membership change bumps the tile version, since a `?trip=` tracks tile depends on it; a rename doesn't.

**Sending never reveals an account**: the inbox row comes from an `INSERT … SELECT` matching only a verified, non-demo, non-deleted account other than the sender's. **The copy is the recipient's own data, made like an upload** (ADR-0036, `internal/tripcopy`), so the recipient's Private locations, masks and region matching apply. Photo rows share the original's files (§3.22), read `FOR KEY SHARE` so a racing photo delete sees the copy's row. Each original arrives once ever, every step is idempotent, and a track whose owner has an edit pending is retried later.

**The web** keeps the open Trip in its map session and `?trip=`; with one open, the track query is the Trip alone and the selected range is left as it was.

### 4.24 Trails and bike paths (FR-4.9)

```mermaid
flowchart LR
    PL[(OSM planet PBF)] --> SE["spots-extract.sh<br/>osmium, off the server"]
    PL --> BE["bike-paths-extract.sh<br/>osmium, off the server"]
    SE --> SI["import-spots:<br/>upsert, retire unseen"]
    BE --> BI["import-bike-paths:<br/>upsert, delete unseen"]
    SI --> ST[(spots)]
    BI --> BT[("bike_paths, EPSG:3857")]
    ST --> T1["/tiles/v1/spots/, z13+"]
    BT --> T2["/tiles/v1/bike-paths/, z9+"]
    SI -->|if changed| V["bump every<br/>account's version"]
    BI -->|if changed| V
```

**Trails and dirt tracks are in the basemap's `roads` layer**, which the stock Protomaps style draws faintly. `buildStyle` splices `PATH_LAYER_IDS` right after that layer, always on, so the served documents carry them; **their ids are part of the served style's contract**, since the layers document's `bike-paths` group lifts them over the veil by id.

**The bike kinds come from their own import** because the basemap has no paths below z13. **The extract keeps every way with one of the tags and `Kind` narrows it, so a new kind changes both.** Below z13 a way shorter than a pixel is dropped. A Go test holds the document's z9 minimum and source layer to the tile handler's.

**Every path paints over Fog**: the group's `lifts` move the basemap path layers above the coverage group, and the bike layers and routes go on top, in every mode and the export; under the veil, unridden paths showed at a fifth of their colour. Clients move only a layer still below; the web diffs every property first, since each change fires another `styledata` (`DEVELOPMENT.md`).

### 4.25 Spots (FR-14)

**A category is one clean OSM tag set** (`spots.Category`): all of `historic=*` would bring millions of boundary stones, wayside crosses and plaques, and OSM has no tag for architecture worth seeing.

**The import** (`internal/spots`) retires the places a planet run didn't see, refusing to retire too many. Waterfalls are held until the file ends, since a viewpoint that leaves one out can come after it; one that gains a viewpoint is retired by the next planet run like a place gone from OSM. **No row is ever deleted, so captures' cascade never fires on a refresh.** The version is bumped only if the upsert changed something.

**The tiles are the same for every account.** A retired place is flagged and hidden unless captured, and the captured badge is styled from the account's capture list rather than baked in, which would need a bump per capture. **Show in this area** splits a view across the antimeridian into two boxes, whether its bounds come unwrapped (web) or wrapped (Android), and orders results named first, then by `md5(id)`, so the result limit thins the map evenly. On the web it is the map's only button; the track list follows the map without one (FR-5.11).

```mermaid
flowchart LR
    G[phone GPS fix] --> IN{"inside a ticked<br/>spot's area?"}
    IN -->|no| G
    IN -->|"yes, for 30 s"| P["POST capture<br/>with the last fix"]
    P --> CK{"server: within 10 m<br/>of the outline, live?"}
    CK -->|yes| K["INSERT spot_captures,<br/>first one kept"]
```

**Captures** (`spot_captures.go`): only the phone captures, since a desktop browser's position is too coarse. The server checks the last fix against the whole outline with a few metres' slack, because a fix is a few metres off either way. **A capture is never changed or removed while its account exists**, so both clients keep their list and ask only `since` their newest (inclusive, merged by place) on every return to the app. A change that could remove or re-date a capture has to make the clients reload the whole list.

### 4.26 Satellite mode (FR-4.10)

**The imagery belongs to the deployment**: an XYZ template with its key, a tile size, a max zoom and a credit, read by the web at build time and by the API at run time from the same `.env.prod` lines. holdmytrack.com uses MapTiler on a free plan that pauses instead of billing (§5.4); Sentinel-2 cloudless is free, but at 10 m a pixel it blurs at street level.

**Hybrid over our own style**, a raster layer right after `background`, switched as a layer since `setStyle` reloads every overlay; a second style on another schema would need a second planet archive and rewritten path layers. **What satellite hides and dims is derived at build time and published in the style's metadata**: hidden, `background` and every fill; dimmed, road lines with no opacity of their own; and for Roads (FR-4.13), every `roads_*` layer, published with or without imagery. **Clients read the lists from the metadata**: a derivation over a live style misses roads already dimmed. The server fills in the configured source, or deletes source, layer and satellite metadata, then computes the ETag. Android sends `Origin: <API origin>` on requests outside the API (`OriginInterceptor`), since the key is restricted by origin.

**The worker pauses imagery before MapTiler does** (`internal/imagery`): every 30 minutes it reads the billing period's requests from MapTiler's Analytics API with a service token, and hourly it probes the world tile; at 95% of `SATELLITE_MONTHLY_REQUESTS`, or after two failed probes in a row, it stores imagery as paused in `imagery_status` (§3.31). The probe sends the site as `Referer`, since the key only serves the site's origins and a bare request is refused whatever the plan's state. A usage read that fails keeps the stored decision. The API reads it at most once a minute: paused, the served style leaves the imagery out, so native clients show no switch, and `GET /v2/map/imagery` answers false for the web, which builds its imagery in and asks this at load and every 5 minutes.

**Failed imagery keeps its layer** (the `satelliteStatus` rule): only the satellite look, its hidden fills and dimmed roads, goes, so a tile arriving later is noticed and brings the look back.

### 4.27 Photos (FR-15, ADR-0024)

The routes are under `/v2/photos` because the mux rejects `/v2/tracks/{id}/photos` beside the fixed segments there.
- **A row never points at a missing image**: inserted in a transaction, both images stored, then committed. Types are sniffed and dimensions checked.
- **Placement is one function**, also behind `POST /v2/photos/place`, which stores nothing; the web settles each photo's moment as it's picked and uploads on Save. No photo exists without a place.
- **The position is computed on every read** (`ST_LocateAlong`, clamped to the M range of the stretch nearest in time), so a moment cut away, or one in a pause, sits at the nearest end of what is drawn and returns with the route. No Private location check is needed: cut ends are gone from the trajectory and a pass-through is drawn whole.
- **Delete** removes the files only when no other row names them (§3.22).

**Preparing a photo in the browser** (`photoPrep.ts`): the original never leaves it. A large photo must never be decoded at full size, since a 200 MP panorama takes about 800 MB and kills a phone's tab; the file's comments say which decode paths each engine honours. A large PNG still decodes whole in Chromium (#849).

### 4.28 Account deletion (FR-1.12)

**Close at once, purge in the worker.** `closeAccount` deletes, in one transaction (`db.CloseAccounts`), every way back in (sessions, identities, reset and verification rows, handoffs), clears the password, renames the email to a placeholder and stamps `deleted_at`, so no sign-in path needs a check of its own and the address is free at once. It is behind `requireAuth` alone, so an unverified account can delete itself. The purge (`worker/account_purge.go`) runs on its own ticker, so a busy queue can't delay it:
- drop unclaimed jobs, and wait while one runs, since it could write after the listing;
- remove objects by prefix, except photo files another account's rows name, and the received copies' files no other account's rows name; any failure leaves the account for a later sweep, held back 10 minutes so accounts failing every time don't fill each batch, since nothing names what's left once the row is gone; removal past 15 minutes ends the batch and sits out one sweep, so a stalled store can't hold up the other sweeps and a big account carries on where it stopped;
- `DELETE FROM users`, whose cascade takes the rest.

**An account never verified** is closed by the daily auth sweep 7 days after signup once it has no live verification row (`worker/unverified_accounts.go`), through the same `db.CloseAccounts`, leaving out the demo account, which is stored unverified. `verifyCode` checks `deleted_at`, since the sweep can close the account while a verification waits for its row lock.

**A new per-account object prefix must be added to the purge.** Backups keep the data up to 8 weeks (`DEPLOY.md` §11).

### 4.29 Downloading your data (FR-1.13)

A request is an `exports` row and an `export` job, made under a lock on the `users` row, so repeated taps return the one being prepared. The worker's long lane builds it (§4.1). Each route is written from `DisplayedTrack` and each raw payload once. The email links to Settings, never to the archive. A part is served through `http.ServeContent`, so a Range request resumes it, to its account or to the holder of an export link: the Android app makes one per part for the system download manager, which would otherwise keep the session's token in a database outside the app. A link names one part and lasts a day, or until its export ends or the account's sign-ins are ended. The weekly limit counts from `users.last_export_ready_at`, stamped in the statement that marks an export ready, because a new request expires the earlier row and the sweep deletes it.

### 4.30 Each track's own timezone (FR-3.7)

**The track's zone, for labels and grouping alike.** The account's zone would show a 07:00 run in Tokyo at 18:00 the day before, and the viewing device's would group the same history differently on a laptop and a phone. Labels in one zone and grouping in another would put a row near midnight in a different day from its slider slot. A source's own offset is no substitute: GPX and TCX carry none, and an offset has no history. The polygons sit in PostGIS like the country outlines (§4.2.4), not in a Go library such as `tzf`, whose simplified copy would be a second geography. A track entirely inside a Private location still carries its zone, far coarser than the location it hides.

`tracks.timezone` is an IANA name, never an offset, so `AT TIME ZONE` gives the offset in force on the track's date. It is looked up at ingest from the first recorded point, before clipping, with the account's zone where no polygon contains it; a reprocess looks again, which changes only split pieces. A drawn track's comes from its drawing instead (§4.0.5). The `timezones-with-oceans` set gives a point at sea a zone, where the `-now` variant would merge zones whose clocks agree only today. `seed-timezones` re-matches every recorded track in its transaction; a zone the database's tzdata doesn't know is skipped and logged, since converting to it would fail. Grouping reads `localStartedAt` per row, and no local-time column is stored, since one would freeze each offset. Clients convert an instant to local time with their own zone data, which can merge a zone with a neighbor whose clock differed before 1970, so no track starts earlier (`ingest.Check`). `ORDER BY started_at` stays: across zones, local times can disagree with the order things happened.

### 4.31 The API contract (`services/server/api/`)

`openapi.yaml` is the contract the server speaks: it indexes every path, each a `$ref` into its area's file in `paths/`, with shared shapes in `components/`. **The server's tests hold the handlers to it**: every exchange they make is validated (`contract_test.go`, kin-openapi). That checks the bytes sent (a nil slice as `null`, an `omitempty` dropping a required field), which generated types can't. `TestContractCoversEveryRoute` fails on a route the contract lacks or an operation no route registers. The web's `apiSchema.ts` is generated from it, Android's `WireContractTest` checks `net/Wire.kt` against it and iOS's `WireContractTests` `Wire.swift`.

Traps:
- The file describes what the handler accepts: a field it doesn't insist on is optional, an optional array also `nullable`, and an undeclared request field is refused (`decodeJSON`), so request objects are closed.
- Every error is one JSON shape (`SPEC.md` §1.4), so an error that later needs a code keeps its shape under installed clients. A code is its message key (`api_errors.go`), pinned by enums, so renaming a key a client branches on fails a test; a code chosen at each of some 250 call sites was rejected, since few have a client branching on them. RFC 9457 Problem Details was rejected too: it wants a URI per error type and splits a translated message between `title` and `detail`, for third-party consumers HoldMyTrack doesn't have.
- The cross-origin 403 and the 426 (§4.33) answer before any operation and aren't in the contract; paths outside `/v2` aren't checked.

### 4.32 Service statistics

**A daily snapshot, because past state can't be rebuilt**: `last_seen_at` holds only the latest visit, and a deleted account's row is gone. Once per UTC day the worker (`internal/stats`) stores each value in `daily_stats`, the only record: Grafana receives only the keys an alert reads (`metrics.alertedStats`). It takes only yesterday, so a missed day stays a gap. **Aggregates only**: the demo account is left out, and a country group standing for fewer than 5 accounts folds into `other`, judged by the accounts behind a value, not the value. `other` counts the distinct accounts behind the groups it took, from the ids a small group's query returns, since one account counts in every country its tracks were in; when those are fewer than 5 it takes the smallest kept group with it, or is left out when none is kept (`foldSmallGroups`). Object sizes are recorded as each object is written (`tracks.raw_bytes`, `fog_tiles.bytes`), since asking R2 costs a request per object.

**Visits**: an account's first authenticated request each UTC day writes `last_seen_at` (never the demo's), and `web_seen_at`, or an app's `android_seen_at` or `ios_seen_at` with its build, again when the build changes; an app's WebView marks neither. `/admin` counts each app's builds from these columns when it loads, leaving out builds below the minimum (§4.33), to show when the minimum can rise. The snapshot stores no build, since a build's newest day would date one account's visits.

**Web visitors** are counted without an account: a page view from a browser (not an app's WebView or sign-up tab, not a crawler) stores `sha256(salt ‖ address ‖ User-Agent)` under the day's salt, once per process a day. The salt lives in `visitor_salts` so every api process and a restarted one hash a visitor alike, and the snapshot deletes it with the day's hashes once `visitors` is stored, after which no hash can be matched to an address or to another day. A missed snapshot leaves its day's rows until the next one deletes them.

### 4.33 Turning away old app builds

`MIN_ANDROID_BUILD` and `MIN_IOS_BUILD` let a route kept for old installs be retired: an app's builds below its minimum get `426 app_outdated` on every `/v2` request before any handler (`app_outdated.go`). The build is the commit count in the app's User-Agent (`HoldMyTrack-Android/` or `HoldMyTrack-iOS/`); one with no number counts as 0, which is exactly the Android builds from before the gate. Play's in-app updates would leave the decision on the phone. Tiles and pages keep answering, so an old build's map doesn't blank out. Nothing else is ever refused, since anyone could claim to be an old build.

### 4.34 Design tokens

`tokens.css` is the one source of the palette and the spacing, radius, type and elevation scales, loaded by the page layout and the map shell alike right after `fonts.css`, the self-hosted typefaces; every colour has a light and a dark value. The Android theme carries the same palette, fonts, scales and Lucide icon set (`apps/android/docs/IMPLEMENTATION.md` §6), so a change to either needs the matching change there. The iOS app's are written from these files and Android's by `apps/ios/scripts/make-design.py`, which CI runs with `--check`.

### 4.35 GPX download (FR-17.2)

`GET /v2/tracks/gpx` writes each track from `DisplayedTrack` with the data download's `WriteGPX` and file names, so the two can't differ. **Every check needing no parse runs before any original is read**: ownership, state and size, and only a request passing them counts against the hourly limit. Size is `tracks.raw_points`, the original's point count, since parsing originals is the cost and the simplified `trajectory` undercounts it. Ingest sets it and a split piece copies it. A track kept before it existed is counted as the download parses it, the count stored for every track sharing the original, and the request refused once the total passes the cap; a `count_points` job per account (migration 0064, main lane) counts the rest in the background, skipping an original it can't read. **The file is built in a temporary file and sent with its length**, so an original that no longer reads refuses the whole request instead of cutting a download short, and memory holds one track's points at a time. The server deletes a temporary file a crash left behind when it next starts. It is a GET, so a browser can download it with the session cookie and no script.

### 4.36 Notifications (FR-9.7)

```mermaid
stateDiagram-v2
    [*] --> Open: first file of a pick, or first request of a sync
    Open --> Settled: last file came and every job ended
    Open --> Announced: quiet for 3 minutes, something ended
    Announced --> Announced: a job fails or a file is refused (announced again, unread)
    Announced --> Settled: every job ended
    Settled --> Announced: more of the same pick or sync came and ended (announced again, unread)
```

**Reading the list is what announces** (`announceQuery` in `httpapi/notifications.go`): the jobs already record an import's outcome, so the worker writes nothing for it, and a second copy of the outcome can't disagree with the first. A kind whose outcome no job keeps is inserted already announced and settled, in the transaction that ends its work.

**A route edit's notification is written as Pending clears** (`notifyEdit`), so the map, which sees the badge go, finds it at once. Its batch is the job's id: a run handed back by a shutdown after that only renders, since the track may be Pending for a newer edit. A failure is written in the transaction that marks the job failed (`settleFailed`), since a failed job is never claimed again and nothing else would clear Pending. The track stays Pending while a `reprivacy` job is queued for it, as after an applied edit, because its route isn't clipped for the new location. The worker then renders its Fog in the main lane, since the render lane may be paused for the day (§5.7); a `render_fog` job queued in the transaction keeps the coverage status busy meanwhile and stands in if that render fails. An applied edit is written unlisted and read, and sent as `passing` for 10 minutes, which every count and list query leaves out.

**A Private location change's notification is made with its job, unannounced**, and each run of the job is recorded in it in the transaction that ends the run, with the rerun of the tracks it failed on (`endReprivacyRun`). The job's payload carries its id from rerun to rerun. A run that failed before that is ended by the worker in the transaction that marks the job failed (`ingest.FailReprivacy`): its tracks are Pending, and nothing else would queue them again. `runs` against the job's `retry` tells the two apart, and keeps a run two workers made from being recorded twice. Whatever takes a track out of Pending also takes it out of the notifications that gave up on it (`resolveLocationFailures`), and a run that fails on a track no longer Pending doesn't count it.

**A data download's notification names its `exports` row and copies nothing from it**, so its size and last day are read with the list and a row that expired or was replaced reads as gone. It is written by the transaction that makes the export ready, or by the one that marks its job failed (`export.Notify`). A job taken for dead can still finish, so ready replaces a failure and never the reverse, unless a newer request has replaced the download, which is then never opened (`markExportReady`).

**A Trip copy's notification holds only its `trip_sends` id and the answer.** The sender's name and the Trip's are read while the copy waits; kept or read afterwards, they would outlive the sender's account or tell the recipient of later renames. The statement that fills the inbox writes it (`sendTripSQL`): a round trip of its own would make the answer slower for an address with an account (§4.23).

**Files come one request each**, so the server can't tell a finished pick from a slow one. Each request says how many are still to come; a closed tab never sends them, hence the quiet time, which also counts from the last job to end so a long queue isn't announced piecemeal. Between files the page speaks through `POST /v2/uploads/batch`: every minute that it is still sending, and that it is done when the last file was turned away unrecorded. A sync in several requests counts the same way, in tracks; one of its requests that adds nothing makes no notification, but still updates `remaining` on the one the sync has (`passPick`), or a last one of repeats would leave it waiting. `remaining` only goes down, since a request its client gave up on can commit after the next ones, and a synced track still processing under the same batch gets no second job, since a request whose answer was lost is sent again.

**A notification is locked before its jobs, several in id order, and before anything is decided** (`announce`, `markRead`, `dismissFailure`), so two windows announce once, a file can't join a notification being settled, a dismissal doesn't miss an announcement under way, and none of them deadlock. Later failures and files are told by their count, never by `finished_at`, which is when the job's transaction began and can precede an announcement that didn't see it.

**An ingest job with no notification would fail unseen**, so `serve` gives each one its own as it starts (`AdoptImports`): during a deploy the previous release takes files until it is replaced.

**The client gets a target's kind and id, never an address**, so each client opens its own screen and one it doesn't know shows as text. An announcement's `page` is the exception, its id a path on the site. Of the upload refusals only a 422 is recorded, so `upload.js` shows a note for every other one and none for that: a new recorded refusal has to leave the notes too, or it is shown twice. An outcome that can't be recorded is answered 500, so the note comes back. The apps show a recorded refusal or a repeat both ways: the note answers on the Upload sheet, over which no pop-up shows, and the notification stays in the list.

**Marking read says what was on screen** (`through`), and skips a notification with more failures than it was announced with: reading one dismisses its failures everywhere, and the person may have clicked before the last one showed.

`static/notifications.js` keeps the time of the newest notification it has seen in `sessionStorage`, which lasts from page to page but not past the tab or a sign-out: what finishes during a page load still pops up, and what finished while the site was closed doesn't. The apps keep it in memory, for the life of the signed-in session. What every client decides alike (which pop-up gives way, what a tap does, the badge, when to ask again) is in `testdata/client-rules/notification-*.json`.

### 4.37 Place search (FR-4.15)

`GET /v2/places/search` (`internal/placesearch`) answers from its cache, then Nominatim, then the outlines:

```mermaid
flowchart LR
    Q[search] --> C{cached?}
    C -- yes --> R[answer]
    C -- no --> B{refused in the last hour?}
    B -- yes --> O[outlines]
    B -- no --> T{turn within 3 s?}
    T -- no --> O
    T -- yes --> N[Nominatim]
    N -- answer --> K[cache 24 h] --> R
    N -- 403, 429, 509 --> X[stop asking for an hour] --> O
    N -- other failure --> O
    O --> R
```

- Nominatim's usage policy allows one request a second from the whole service, so the pace is kept in the API process. **A second API process would double it**: the pace would have to move to the database first.
- A picked place is pinned through the layers document's `searched-place` group: a client with place search fills its GeoJSON source with the place's point and draws the pin in the colors its `holdmytrack:pin` metadata gives. The pin shows only while the search box still says the search it was picked from: any edit that changes it takes the pin away, and so do Edit and Draw, which empty the box when they take the controls' place (`testdata/client-rules/place-search-pin.json`).
- The policy also forbids search as you type. A client searches only when the person submits, and credits OpenStreetMap under every answer, Nominatim's or the outlines', as the policy and the data's licence require.
- The demo searches the outlines alone. Its limit counts per address, so a script holding many addresses could otherwise keep the queue more than 3 s ahead and leave every account to the outlines.
- The `User-Agent` names the service and `APP_BASE_URL`, as the policy requires. `NOMINATIM_URL` points at another Nominatim, or `off` leaves the outlines answering; `serve` refuses to start on one that isn't an http or https URL, which would fail every search with an error quoting its text into the logs.
- The cache is in memory, 5,000 answers at most, so search text never reaches the disk or the backups; a deploy empties it. A timer set for the oldest answer's expiry drops it with no search coming, so no search outlives its day on a quiet server (`DPIA.md`, the privacy policy). An answer from the outlines isn't cached.
- A view wider or taller than 50 km, its width taken at its middle latitude, goes as no view: Nominatim favours places in a larger viewbox to the point of dropping those outside it, so over Ohio "Lisbon" finds only Ohio's, and over Europe "Hanoi" finds only a Polish village. A smaller view still puts Cleveland's Euclid Avenue before Brooklyn's, and a far city at worst second, under a namesake in the view ("Saigon" over Berlin). The limit is a size, not a zoom: the same zoom covers several times the ground on a desktop that it does on a phone, and a whole city on a wide screen may need one zoom more before its view counts.
- A view across the antimeridian goes as no view: Nominatim takes a viewbox's corners in either order, so it would favour everything outside it.
- The outlines match the start of `name`, and of `names` in a language other than English, cities only of `kind` `city`. The language key is written into the SQL, and the statement is planned per search, so the match uses the cities' index for that language (`0076_place_search_names.sql`); each app language needs its own, or a search reads every city. Places rank by bounding-box area: `ST_Area` over thousands of detailed outlines takes seconds. An outline across the antimeridian has a box from -180 to 180, so its box is taken from the outline shifted to 0–360 instead, and comes back with west greater than east. Nominatim's box for such a place is the same, so each search asks for outlines simplified to 0.1° and boxes it the same way.

### 4.38 Path server (FR-5.13)

`POST /v2/path-legs` (`internal/pathserver`) asks BRouter, a container of its own on the Docker network, for one leg:

```mermaid
flowchart LR
    L[leg] --> S{the account's turn and a slot within 5 s?}
    S -- no --> U[unavailable]
    S -- yes --> B[BRouter]
    B -- failure --> U
    B -- "no way, no map data, out of time" --> N[no_path]
    B -- path --> E{ends near enough to the points?}
    E -- no --> N
    E -- yes --> F[found]
```

- BRouter looks for the nearest way up to 60 km from a point and answers as if nothing were wrong: a point in Lake Erie comes back as a street on the shore, 20 km away. Hence the check on the ends. How near is `snap_m`, which Draw takes from the zoom: zoomed out, a click meant for a road is hundreds of meters off it.
- At its `MAXTHREADS` BRouter stops the oldest route it is working on, so the API queues instead, and `MAXTHREADS` in both compose files is one over its slots: BRouter counts a leg for a moment after answering it, and with no thread to spare the next leg would stop the other one. BRouter works on after its caller hangs up, so a slot is held until it answers, and its `maxRunningTime` stays under the API's timeout. The slots are per `api` process: a second one would overrun BRouter.
- An account has one leg worked on at a time, so none takes every slot. The demo's visitors share one account, so each address takes turns as an account does, and all of them together get one slot, since a script can hold many addresses.
- Legs over 30 km, which only roads allow, take turns at one slot between them, so long drives leave the other to everyone else's short legs.
- BRouter prints each request with its points, so the container's command drops those lines before Docker keeps them and Alloy ships them (§5.8). The endpoint is a POST for the same reason.
- Two places no road joins, such as an island with its own roads, can take BRouter its whole 20 s. Running out of time is `no_path`, since asking again would hold a slot as long, and a warning in the log, since a slow server looks the same.
- A leg's time is CPU, not disk, and Java's optimizing compiler shares BRouter's one CPU with the search: with it, the first legs of 25 km after a start took 4 to 10 s on the droplet. `TieredStopAtLevel=1` leaves that compiler out, for 1.5 to 3.5 s from the first leg. A BRouter that has answered many legs would be faster with it, but drawing is too rare to keep one warm between restarts.
- Before the first load there is no `segments4` directory and every leg is `unavailable`. A square missing from a loaded set is `no_path`, since open sea has no file either, so a partial set isn't noticed.
- The data's format belongs to the BRouter release: a new set may need a new image, and the reverse.
- The container mounts the directory above `segments4`, since a refresh swaps that by renaming and a mount of it would keep the old one.

### 4.39 Draw (FR-3.9, FR-18.2)

The web's drawing is a value (`apps/web/src/draw/drawing.ts`) that every change replaces, and Undo keeps the ones before. A leg along paths waits until the server answers for it:

```mermaid
stateDiagram-v2
    [*] --> waiting: added, an end moved
    waiting --> along: found
    waiting --> straight: no_path, too long, unavailable, limited
    straight --> waiting: Try again, after unavailable or limited
    along --> waiting: an end moved
    straight --> waiting: an end moved
```

- **A leg holds its path**, so Undo and a restored draft bring back the route as it was; asked for again, it could go another way, and would count toward the account's hour.
- **An answer is no step of its own.** It fills every drawing waiting for it, those Undo and Redo hold included.
- **A found path moves the points placed for it onto itself**, or each click a little off a path would leave a spur out to the point and back. A point where another line is already drawn stays. The next leg is asked for from the moved point, so legs are asked for in order, one at a time as §4.38 needs.
- **The kinds of path are the server's** (`pathserver.Kinds`), sent to the page with their names, so adding one changes no client. Deriving it from the track's type kept a walk off roads and a drawing to one kind.
- **A preview's path is asked for once the pointer has rested**, since a drag passes hundreds of places, and is kept for the change it previews.
- **A waiting leg is SVG over the map** (`map/waitingLegs.ts`): a map layer's dashes move only by restyling it, and each step would fire `styledata`, which every overlay redraws on.
- **The line is the server's** (`parse.Drawing`): point, path, point. A path's ends can lie off the points, so a client drawing the path alone would show another length than the saved track's.
- **`external_id` is a hash of the drawing sent**, so sending it again after a lost answer is the same track, while a drawing changed in between is a new one. A random id kept for the retry would make the server drop the change.
- **The account's tracks step aside whole**, while drawing and editing, for one faded layer over the same source (`drawTracks.ts`). Restyling their own layers never settles: the layers document puts its look back on every `styledata`, and each change fires another.
- **A plan's draft names the plan**, and is stored only once something changed. Opening the plan brings back its own draft and leaves the others waiting. It also holds the plan's `updated_at`, so opening the plan drops a draft of an earlier one. The header's Draw brings one back unchecked: the save sends that `updated_at` as `base_updated_at`, and the server refuses to undo a later one. Saving or deleting the plan drops its drafts in that browser.
- **A saved plan doesn't say which kind of path a leg followed**, so opened again its legs take the first kind, and moving an end of one asks for that kind.
- **The Upload menu follows a saved drawing** through the `hmt:import-sent` event, since the drawing isn't one of its own transfers.
- **Draw's pop-ups go through `hmt:pop-up`** to `static/notifications.js`, which shows them in the demo too, where there is no bell.

## 5. Engineering Risks & Mitigations

### 5.1 Ingest path risk, per path

The paths' independence is the mitigation (`VISION.md` §4.1). **Path 1** connectors: webhooks only, answering at once and enqueuing; a per-provider rate limiter shared across workers; deletion on deauthorization built with the connector (§7); and everything working with no connector. **Path 2**: degrade honestly, counting and explaining the routes Health Connect withholds. **Path 3** is fed arbitrary files: cap the size before reading the body, refuse archives (ADR-0039), and never let one bad file abort a batch.

### 5.2 Parsing overhead

Stream (§4.1). Bound concurrency by memory, not CPU: jobs mostly wait on object storage, and each render tile in flight holds decoded masks. One account's backlog is the stress case, and the fair claim (§4.1) keeps it from starving others.

### 5.3 Tile payload at low zoom

Fog's pyramid makes a z3 tile the size of a z14 one, and `ST_AsMVTGeom`'s 4096-unit grid caps a route's vertices per tile (611 tracks over Cleveland: 40 KB at z4, 44 KB at z8). So routes draw from z4: Normal mode has nothing else to show, and a fit to a long trip would otherwise land on an empty map. The web and Android share the minimum zoom.

### 5.4 Basemap cost and build

Self-hosted Protomaps, the planet build unmodified (~138 GB, a couple of dollars a month on R2, no egress), because metered tiles charge per pan and a regional extract blanks the map everywhere else. Pin a dated build, since Protomaps keeps about a week of them; each has its own prefix with its fonts and sprites, so a client never sees a half-swap. Serving needs range requests and CORS; behind Cloudflare a response rule sets `Access-Control-Allow-Origin: *`, since one cached copy serves every origin. **Every range read is a billed R2 GET**, as the free plan doesn't edge-cache the archive, so Cloudflare refuses any `Origin` but the site's and local dev's and rate-limits per IP (`DEPLOY.md` §5). That stops other sites; a determined script is what the rate rule and a budget alert are for. The Playwright suites use a small Ohio extract under the same name.

A network that throttles the tile host stalls range reads instead of failing them, so each client times its first basemap tile (`SPEC.md` FR-4.4, the `basemapStatus` rule). On the web a stalled basemap also holds back MapLibre's `load`, which every overlay waits on: `useMapInstance.ts` watches the raw instance, and no route draws until a tile arrives.

### 5.5 Export rendering

The export renders in the browser (§4.3.3): the map is already drawn there, and a server renderer would be new infrastructure and a cost per export. Its ceiling is one tab's canvas and GPU.

### 5.6 Attribution

The basemap is an ODbL Produced Work, so the OSM credit shows on the map and in every export; the Noto Sans glyphs ship with `OFL.txt`; imagery carries its provider's credit. Android must not disable MapLibre's attribution control. The web export bakes text derived from the style's attribution, so the two can't drift.

### 5.7 Cost control

Costs scale with users while the service stays free (`VISION.md` §4.3), so the system bounds itself.
- **Per-point streams aren't stored**; ingest can derive them from the raw payload when a feature needs them. The photo cap bounds the line that grows with use.
- **Raw payloads are kept as long as their track**, since `reprivacy` and route edits re-parse them. A failed ingest has none, so the worker removes its original as it fails (`ingest.DiscardRaw`), unless a track names the same key.
- **Rate limits** (`httpapi/rate_limits.go`) are per account, except on the shared demo account, which counts per address. Tiles count per minute with a high ceiling, since pans and exports burst and one refused tile fails an export. Phone sync counts tracks as well as requests, which bounds a sync-delete-sync loop that renders each time. A per-address limit keys an IPv6 caller on its /64 (`rateLimitAddress`), since one connection is usually given the whole block. A limit that counts only successes (signup) or only failures (sign-in) takes its slot before the attempt and refunds it after; counting afterwards let parallel requests all pass the check. The counts are in memory, per `api` process.
- **Per-account limits** (ADR-0043, `account_limits.go`) count waiting ingest jobs by their size, so a queued import can't slip under, and count an original shared by split pieces once. The check takes no lock: a slight overshoot is harmless, and a lock would serialize an import. A Trip copy is checked when accepted. `fitWithinLimits` lets a sync batch take what fits.
- **The daily R2 budget** (`SPEC.md` FR-16, `internal/budget`) exists because R2 has no spending cap, only billing notifications after the money is spent. It counts requests in `internal/storage`'s HTTP transport, since the bill counts what the client library sends underneath (listing pages, multipart parts, range reads). Each process adds its counts to the UTC day's row every 30 s and reads the total back, so the budget is the deployment's; they are priced at list prices without the free allowance, so the count never falls below the bill. A day, not a month, so a bad day can't stop the rest of the month; stages, not one switch, so Fog doesn't go blank to save renders that can wait. The API wraps the routes that touch the bucket (`httpapi/budget.go`), shared account cores return the refusal as their error, and the worker stops claiming the render lane, then the long lane. The basemap is outside it.
- **Cost per active user** is measured from day one (`VISION.md` §5), from `last_seen_at` (§4.32).

### 5.8 Minimal deployment topology

The topology is `ARCHITECTURE.md` §1.2's diagram and the steps are `DEPLOY.md`. What the files don't say:
- `compose.prod.yml` stands alone instead of overlaying `compose.yaml`, since the two topologies differ too much.
- Caddy is the one origin, with automatic TLS; `www` and retired domains redirect to it, so one origin holds the session cookie. That is why the production API base is relative and a deployment allows no other origin (`devOrigins`). The cookie's `Secure` flag derives from `APP_BASE_URL`.
- No `*.pmtiles` enters a build context.
- **Backups** (`scripts/backup.sh`, `restore-drill.sh`, `DEPLOY.md` §11): `rclone` is configured by environment, so the scripts never name a bucket; `pg_dump` runs in the `db` container to match its version; the object sync uses `--backup-dir`, pruned by folder stamps because a moved object keeps its old modification time; fog and masks are skipped. **A new kind of stored object needs adding to the drill's expected keys and `backup.sh`'s filter.** Not covered: losing the Cloudflare account, and up to a day of writes.
- **Metrics** (`internal/metrics`) listen on their own port, since Caddy forwards every path it doesn't serve to the API. **A label takes values only from a fixed set, never an id**, for the free tier's series limit. Queue gauges run in `serve`, so they report while the worker is down.
- **Logs** ship to Grafana Cloud through Alloy (`ops/alloy/`), scrubbed by a list of known leaks, so **a new log line keeps to ids, job kinds and errors**. Every line carries `version`. Alert rules in `ops/grafana/` name their contact point directly, and the backup-age rules never go no-data, because Grafana mails a no-data summary's raw template.

---

## 7. Privacy & Security Implementation

Privacy is applied at ingest (ADR-0002): once §4.1 step 3 drops a point, no render bug, cached raster or export can contain it.
- **Private locations** (§3.7, FR-7.1): ends are clipped with a secret random stretch (§4.1). A pass-through stays whole: it reveals neither end, splitting would force a multi-part `trajectory` on every consumer, and a bridging line would still draw a chord through the circle.
- **Retroactive application**: each change enqueues its reprocessing in the same transaction. The affected tracks are those whose `trajectory` comes within twice the old or new radius plus a margin (an end lies up to a radius past the edge, and the trajectory is simplified), every fully hidden one, and every drawn one, whose long straight leg can be cut back far beyond that reach (`AffectedUnseenTracks`). When locations overlap, an end can leave through another one's edge, so `ingest.AffectedTracks` searches the whole overlapping cluster, each location by its radius plus the cluster's largest. A change takes a per-account lock (`ingest.LockZones`) that ingest also takes to save a track, rereading the locations under it and clipping again if they changed: otherwise an upload clipped just before a change and saved just after it would be neither clipped by it nor found by it. One `reprivacy` job reprocesses the batch with each stored edit, rendering once before and once after for the whole batch (§4.2.5). **Re-clipping is why privacy is applied on the server, not before upload.**
- **Hidden tracks are listed by their location's circle** (FR-5.11): `tracks.hidden_by` is the location holding the first of the track's points inside any, the first by salt where locations overlap, written by ingest and every reprocess (a location deleted mid-job leaves it NULL until that deletion's own job). The area list matches it when the view's point nearest the circle's center lies within the radius (`hiddenInAreaSQL`), and every row query gives it the circle's bbox (`trackBBoxColumns`). That bbox goes only to the owner's own list: a Trip copy skips tracks with no route (§4.23), and nothing else that leaves the account reads it. Each client's fits over several tracks leave such a row out (the `fitBoxes` and `selectionBoxes` client rules), so a camera only lands on the circle from framing that row alone.
- **The web editor**'s circles exist only while the Privacy tab is mounted, so they never reach an export.
- **Raw payloads** keep the unclipped points: private, encrypted server-side, never publicly addressable, and the most sensitive thing held (§5.7).
- **The Apple refresh token** (§3.17) is kept unencrypted, never logged or returned: it can only revoke the link.
- **Tile authorization**: the user comes from the session, never a parameter (`?user_id=` would be an IDOR). Any shared map needs signed, expiring URLs.
- **The Content-Security-Policy** (`httpapi/csp.go`) keeps every fetch, frame and form on this origin. The map's basemap and imagery hosts come from `BASEMAP_ORIGIN` and `SATELLITE_TILES`, the same settings the web build reads, and are added to `img-src` and `connect-src`; any other host a page fetches from must be added there, or the browser blocks it with only a console error. The About page alone may frame YouTube's player (`allowVideo`), which `static/video.js` adds on a press. Local development also allows any localhost port, for the dev server's cross-port API and Vite's websocket.
- **Operator access**: the admin panel is the one place an account sees another's data, and not its routes; it is gated on a flag only the CLI sets and answers 404 to everyone else. Anything letting an admin see or change a route should come with an audit log.