# Performance

How to run a load test or benchmark, then the latest result per area and the finding that shaped the design. How each measured piece works lives in `IMPLEMENTATION.md`. Earlier sessions are in git history; a finding from one stays as a dated line under its area where another document cites it.

## Running a session

### Tools

- `services/server/cmd/loadtest`: the driver. Its package comment lists the subcommands and flags. The target is `-base`; tokens and track sets go in `-dir`, outside the repo.
- `scripts/loadtest-sampler.sh`: run on the server during a test, writing to a file there; its header has the commands. Every 5 s it records host load and memory, each container's CPU and memory, the job queue by kind and state, and database size and connections.
- `services/server/cmd/delayproxy`: adds latency in front of the dev stack's object store, so a render on a laptop pays per object what production pays to R2. Sessions below use 80 ms a round trip.
- `go test -bench` in `services/server/internal/fog`: per-tile costs (`tilecost_bench_test.go`).

### Test accounts

Production requires a verified email (`SPEC.md` FR-1.8) and Turnstile's pass on the sign-up page (`SPEC.md` FR-1.1), where `loadtest signup` makes its accounts, so test accounts are created while `api` runs with `SKIP_EMAIL_VERIFICATION=true` and Turnstile off from a throwaway Compose override; `compose.prod.yml` doesn't pass the first variable through.

1. On the server, write `/tmp/lt-override.yml` adding `SKIP_EMAIL_VERIFICATION: "true"`, `SIGNUPS_PER_HOUR: "100"` and an empty `TURNSTILE_SITE_KEY` to `api`'s environment, and recreate `api` with `-f compose.prod.yml -f /tmp/lt-override.yml … up -d --no-deps api`.
2. `loadtest signup 21` (20 load accounts, the last one for `probe`) into a fresh `-dir`. Its `tokens.json` is the only copy of the accounts' sessions until `cleanup`, so `signup` refuses to run over one.
3. Recreate `api` without the override straight away and delete the file. Check that no account other than the test ones was created while the bypass was on.

For the run, the same kind of override raises three limits, which go back to their defaults afterwards:
- `UPLOADS_PER_HOUR` (say to 100000): `seed` and `import` send far more than an account's 100 files an hour (`SPEC.md` FR-3.1).
- `TILES_PER_MINUTE`: `browse` runs several visitors per account, past one account's 1,200 tiles a minute (`SPEC.md` FR-4.11).
- `R2_DAILY_BUDGET_USD`, on `api` and `worker`, which both apply it: the run's R2 requests count toward the daily budget (`DEPLOY.md` §4), whose stages would pause renders and refuse uploads mid-test. Restore it once the current UTC day's spend (`r2_ops`) is under 70% of the default, usually after midnight UTC: the run's requests stay in that day's spend, and a lower budget the same day puts every account under the stages it crosses (`SPEC.md` FR-16.1).

Afterwards `loadtest cleanup` deletes the accounts and the purge (`IMPLEMENTATION.md` §4.28) removes their rows and objects. Check that no test row or pending job is left. Finish both before 00:00 UTC on the day of `signup`: the next daily snapshot (`IMPLEMENTATION.md` §4.32) counts a deleted account's signup until its row is purged, and its email is already rewritten, so no filter can recognize it.

### Scenarios

- **Seed**: `seed` uploads the 53 demo tracks (`internal/httpapi/demo_data`) to every account, 1,113 jobs, and the queue is timed to empty. Three tracks cross 200+ z14 tiles each (the "2026-01-22 Vietnam" drive 756).
- **Browse ramp**: `browse` with 10, 25, 50, 100 and 200 people for 3 minutes each, the worker idle. Each person mixes Normal and Fog and every 1.5–4 s pans, zooms or switches mode, requesting what the web client would for a 1280×800 window and keeping fetched tiles per tile version as a browser does (`IMPLEMENTATION.md` §4.2.6). `-cold` drops that cache; `-mode` keeps everyone in one mode. A Normal visitor from z4 asks for the area's track list on every view (`SPEC.md` FR-5.11), reported as `tracks-area`; a Spots visitor at z10–12 asks "Show in this area" on one view in three (`SPEC.md` FR-14.4), reported as `spots-area`. A view costs 2.3–4 requests with the cache, about 7.5 cold.
- **Import**: `gen 5 1000` then `import 5`: five accounts each upload a 1,000-track set at once, one file at a time as the web's Upload menu does. Two minutes in, and again deep into the backlog, `probe` uploads one track from another account and times it to processed, the fairness check. A 12-person `browse` runs meanwhile.
- **Library**: `library` with people in the Library (`SPEC.md` FR-17), each opening page 1 and every 2–5 s paging on or changing the sort, search, Distance, dates or type from the bounds the page reports, each move reported by name. `gpx` has every load account download its newest page of tracks at once; the server takes 60 downloads an hour from an account, so a run makes one each. `-account N` points `browse`, `library` and `gpx` at one account, such as a heavy one.
- **Stop** a step on more than 2% errors, a p95 over 5 s on two consecutive steps, under 10% memory available, or an out-of-memory kill.

## Results

### Heavy accounts — 2026-11-09, dev stack

Two accounts seeded straight into the database with 5,000 and 20,000 tracks of 245 points each, random walks in one region of about 65 × 55 km: what a long history around home looks like. Times are the query alone, run twice; the region fits one tile up to z8, so those tiles carry every route.

| Tracks tile, centre of the region | 5,000: warm | tile | 20,000: warm | tile |
| :-- | --: | --: | --: | --: |
| z4 | 220 ms | 1.0 MB | 739 ms | 4.1 MB |
| z6 | 223 ms | 2.2 MB | 813 ms | 8.6 MB |
| z8 | 207 ms | 1.8 MB | 785 ms | 7.1 MB |
| z10 | 79 ms | 0.7 MB | 315 ms | 2.7 MB |
| z12 | 8 ms | 53 KB | 30 ms | 214 KB |

- **Low-zoom tiles grow with the whole history** in their square, in time and in bytes: a tile below z10 reads and sends every stored point of every route in it, though at that zoom most fall on one pixel. Past the list's 1,000 the browser draws only the listed routes (FR-5.11), so most of a heavy tile is sent to be hidden.
- **The area list** (`GET /v2/tracks/area`, a 1,000×750 px view, HTTP round trip, warm): z8 0.15 s and 0.33 s, z10 0.11 s and 0.22 s, z12 11 ms and 34 ms; 1,000 rows are 330 KB, 67 KB gzipped. The total behind a cut list was most of the time: testing every line against the view took 400 ms for 15,000 routes, the routes' boxes alone 72 ms, 2 apart, so the total counts boxes.
- **Past the cap the tiles carry `since`** (`IMPLEMENTATION.md` §4.3), the start of the oldest listed track, and stop growing with the history: z4 156 ms and 211 KB, z6 156 ms and 440 KB, z8 60 ms and 364 KB, z10 24 ms and 193 KB, the same for both accounts.
- **In the browser** (Chrome with the GPU, the dev build, 6 pans at z10 over 1,000 listed): the map was never the cost, hiding every route changed nothing. Rendering 1,000 list rows on each reload was, 5.3 s of long tasks, the longest 254 ms: a new `Intl` formatter per date and number (1.8 s), then React. With formatters kept and only the rows in view rendered (`listWindow.ts`), no long task at all.
- A 10-person `-mode normal` browse over these accounts (`browse 10 60s`, the demo tracks' centres): `tracks-area` p95 147 ms, `tracks` p95 117 ms, no errors.

### Production load test — 2026-10-22, `9a298d5a`

The production VPS (2 vCPU, 4 GB), two render loops beside four main ones (`IMPLEMENTATION.md` §4.1), Fog traced into vector tiles per request (`IMPLEMENTATION.md` §4.2), Heatmap as pass counts, and 2.4 million Spots places. All three scenarios, 21 accounts, driven from a laptop about 45 ms from the server, which every p50 below includes.

| People | Views/s | Fog p95 | Heatmap p95 | Tracks p95 | Region p95 | Country p95 | Show in this area p95 | Errors |
| :-- | :-- | :-- | :-- | :-- | :-- | :-- | :-- | :-- |
| 10 | 3.4 | 0.19 s | 0.47 s | 0.13 s | 0.91 s | 0.14 s | 0.13 s | 0 |
| 25 | 8.6 | 0.19 s | 0.15 s | 0.17 s | 1.53 s | 0.13 s | 0.24 s | 0 |
| 50 | 17.5 | 0.17 s | 0.16 s | 0.08 s | 0.27 s | 0.13 s | 0.13 s | 0 |
| 100 | 35.0 | 0.20 s | 0.17 s | 0.11 s | 0.16 s | 0.12 s | 0.17 s | 0 |
| 200 | 69.6 | 0.82 s | 0.32 s | 0.44 s | 0.12 s | 0.12 s | 0.14 s | 0 |
| 200, Fog only | 69.6 | 0.49 s | – | – | 0.24 s | 0.37 s | 0.49 s | 0 |

- Views rose in step with people to 200; nothing saturated. Postgres averaged 18–39% CPU over the mixed steps and 56% Fog-only, with bursts to 193% at 25 people while its cache warmed, which is the Region p95 at 10 and 25. The API averaged 15% at 200 people and 21% Fog-only, peaking at 88% while many first views traced Fog at once. At least 2.3 GB of memory stayed free.
- "Show in this area" (`SPEC.md` FR-14.4) stayed under 0.5 s p95 at every step.
- Seed: 1,113 uploads accepted in 32 s, ingested in about 6.5 minutes; the renders' end went unrecorded.
- Import: 5,000 files sent in 2 min 40 s without a failure, ingested in about 17 minutes (about 300 a minute), renders done 33 minutes later. Each importing account went through two or three renders, as more of its tracks landed while one ran.
- Fairness: a `probe` upload was processed in 5 s both times, once with 3,363 ingests queued and once with eight renders waiting.
- Browsing during the import: every 30-second p95 under 309 ms and no server error; 42 requests failed in one 30-second drop of the laptop's network.
- The purge removed the 21 accounts in 22 minutes, about 3–4 minutes for each 1,000-track account, leaving no row, pending job or object. Its worker sat under 1% CPU, waiting on object deletes sent one at a time.
- The run's object-store requests cost about $2.33, past the default daily budget, which `R2_DAILY_BUDGET_USD` was raised over.

Earlier findings behind current choices:
- 2026-10-08: the API saturated at about 6 views/s decoding, colouring and encoding each Fog and Heatmap tile per request, which led to serving stored bytes. One first-in-first-out worker left another account's upload waiting over 55 minutes, which led to the fair worker (`IMPLEMENTATION.md` §4.1). Renders ran at about 1.3 tiles/s on sequential object-store round trips, which led to running them side by side (`IMPLEMENTATION.md` §4.2).
- 2026-10-09, `c040021`: once tiles were served from stored bytes, Postgres ran out first, at 110–145% CPU on the live Country, Region and Tracks tiles.
- 2026-10-09, `7d013f0`: redrawing 835 tracks' masks one at a time took about 0.4 s each, nearly all R2 round trips, which led to masks in Postgres and redraws side by side.
- 2026-10-09, `f3f28d2`: a probe sent while four accounts' renders held all four worker loops waited 7 min 35 s, which led to the render lane.
- 2026-10-10, `535cec9`: the same three scenarios before Fog vector tiles and Heatmap counts: Fog p95 0.67 s at 200 people, import ingested in 11 minutes and rendered 25 minutes later.
- 2026-12-04, `d3d5c4a7`: the same browse ramp served 26 views/s at 200 people with every p95 near 7 s, Postgres at 166% CPU. Each Country and Region outline counted its explored places by reading every place under it: the world's Country tile took 450 ms on an idle server and 5.2 s beside the import's renders, 4.7 s of it counting. That led to counting the visited places per parent once per tile (#1005), 20 ms for the same tile on an idle server.

### Render round trips — 2026-10-10, dev stack

A tile's object-store round trips run side by side (`internal/fog`'s package comment, Rendering): its Fog and Heatmap PUTs together, a pyramid tile's children read in one query and fetched together. With `delayproxy` and two render loops, re-rendering two 1,000-track accounts in full (7,813 and 8,134 z14 tiles plus pyramid) took 152 / 180 s against 365 / 423 s before. Served tiles were byte-identical between builds.
- 2026-10-09: rendering sixteen tiles at a time took the Vietnam track's render from 780 s to 52 s. Redrawing a 1,000-track account's masks in parallel took 37 s against 311 s, and purging it 36 s against 225 s.
- 2026-10-10: moving masks into Postgres alone made a full render about 10% faster; the tile's own round trips were the rest.

### Tile size — 2026-10-09, dev stack

The choice of 128 px Fog and Heatmap tiles (`IMPLEMENTATION.md` §4.2). One seeded account redrawn at both sizes and screenshotted at zoom 10, 13 and 16.

| Per tile, laptop | 64 px | 128 px |
| :-- | :-- | :-- |
| Composite Fog / Heatmap | 6.8 / 13 µs | 27 / 65 µs |
| A pyramid step | 7.8 µs | 31 µs |
| A stored mask, average | about 275 bytes | 616 bytes |

- At zoom 10 the 64 px routes merged where they ran close; at 128 px they stayed apart. At zoom 13 the 128 px lines followed their roads where 64 px drew a staircase.
- 300 random jittery walks all drew at 128 px with `minStepPx` at half a pixel; without that skip, GPS jitter while standing still made segments too short to stroke (`fog.minStepPx`).
- 512 px composited Fog in 1.1 ms and Heatmap in 3.3 ms and stored about 5 times the bytes of 128 px; 256 px looked the same as 512.

### Country and Region tiles — 2026-10-09, dev stack

What keeping clipped outlines per tile (`admin_tile_geoms`, `IMPLEMENTATION.md` §4.2.4) saves. Queries run in `psql` as an account with 611 tracks, third of three runs.

| Tile | Live | Outlines alone | Account filter alone | Built once | Kept |
| :-- | :-- | :-- | :-- | :-- | :-- |
| Country z0/0/0 | 80 ms | 85 ms | 0.8 ms | 191 ms | 2.3 ms |
| Region z4/4/5 | 29 ms | 29 ms | 0.8 ms | 56 ms | 0.9 ms |

- Transforming and clipping the outlines is nearly all of an expensive tile. The account filter starts from the account's own tracks, since an `EXISTS` over a shared region scanned every account's matches.
- A kept tile serves the same bytes in 0.7–2.3 ms; its first request costs about twice the live query, once per tile for all accounts.

### Bike-path tiles — 2026-10-10, dev stack

`bikePathsQuery` in `psql` over downtown Cleveland with the Ohio extract (16,208 ways, `IMPLEMENTATION.md` §4.24), warm: at z9 a 13.6 KB tile took 140 ms with lines stored in WGS 84 and reprojected per request, 2.2 ms stored in Web Mercator; at z13, 1.2 ms against 0.5 ms. The table stores Web Mercator. No region denser than Ohio was measured.

### Heatmap as pass counts — 2026-10-15, dev stack

Storing the Heatmap as pass counts drawn as MapLibre heatmap circles against the rendered raster, on three accounts, with object-store requests read off `r2_ops`; panning on a Pixel 10a held 60 fps with either.

| Measure | Raster | Counts |
| :-- | :-- | :-- |
| Full re-render, 1,339 z14 tiles | 3.4 / 3.6 s | 3.4 / 3.7 s |
| Five uploads replayed, object-store requests | 316 / 522 | 316 / 520 |
| Stored Heatmap, z14 / zoomed out | 1,041 / 753 KB | 679 / 634 KB |

- Counting a z14 tile with three tracks takes 136 µs, the narrowing done as a row pass and a column pass.
- A heat-points tile takes 3–6 ms to serve from z9, mostly the object read, and is up to 51 KB at z15 over a dense area. Up to z8, cells counted from mask rows took 11–25 ms a tile.

### Heat-points tiles encoded in Go — 2026-10-15, dev stack

Encoding heat-points tiles in Go in place of `ST_AsMVT`, `browse -mode heatmap` over 8 seeded accounts, before and after. At 100 and 200 people a tile's database transactions fell from about 2.8 to 2.1, with p50 / p95 unchanged at 3 / 6–9 ms and database CPU within 3 points: the round trip removed was cheap. One of the two left is the session lookup.

### Fog as vector tiles — 2026-10-15, dev stack

Tracing Fog into vector tiles at request time (`IMPLEMENTATION.md` §4.2, Serving) against the PNG route, which only rewrites the stored bytes' header. `browse -mode fog` over 5 seeded accounts, vector or `-fog-png`, same build.

| Fog-only browse | p50 / p95, PNG → vector | API CPU mean (max), PNG → vector | Database CPU, PNG → vector |
| :-- | :-- | :-- | :-- |
| 100 people | 3 / 8 → 3 / 8 ms | 6 (13) → 8 (23)% | 33 → 25% |
| 200 people | 2 / 5 → 2 / 5 ms | 10 (16) → 14 (57)% | 36 → 34% |

- No request failed. The trace costs API CPU, 2–4 points on average with peaks while many first views trace together.
- A z14 vector tile is a median 234 bytes against the PNG's 1,743.
- Tracing takes about 210 µs plus 38 µs to decode the stored PNG, reusing the sample grid and simplifying each outline in one pass.