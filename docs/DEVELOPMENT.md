# HoldMyTrack: Development

Running HoldMyTrack locally, verifying a change, and bugs already hit once.

## Running it locally

Everything runs in Docker, the Vite dev server included: `docker compose up`, then open `http://localhost:5173`. `make help` lists the wrapper targets.

### The backend's compose services

`docker compose up` starts `web`, `db` (PostGIS), `rustfs` (S3-compatible, standing in for Cloudflare R2), `migrate` (applies the schema, then exits), `api` (`holdmytrack serve`) and `worker` (`holdmytrack work`), the last two from one image (`docs/ARCHITECTURE.md` §1.2). Both wait for a healthy `db` and a successful `migrate`. `rustfs` has no healthcheck; `holdmytrack` retries its Postgres and S3 connections at startup instead. Env vars (`POSTGRES_*`, `S3_*`) are Compose interpolation from the root `.env` (see `.env.example`), never `apps/web/.env`.

### Server-rendered pages in dev

Every page, the map's shell included, is rendered by Go (`IMPLEMENTATION.md` §4.19), but you open everything at `localhost:5173`. Vite proxies the page paths (`pageRoutes` in `vite.config.ts`) to `API_PROXY_TARGET` (`http://api:8080` in compose, `localhost:8080` by default on the host) and marks each request `X-HoldMyTrack-Vite: dev`; a dev Go server then answers with a shell that loads the app from Vite, with Fast Refresh. `vite preview` proxies without the marker, so the shell loads the build. `verify:map` and `verify:build` need a running Go server; `verify:map`'s flows, which upload tracks, the worker too.

`compose.yaml` mounts `services/server/internal/web` into `api` with `WEB_DEV_DIR` set, so templates and stylesheets are re-read on every request; a Go handler change needs `docker compose up -d --build api`. A new page path goes in both `registerPages` (`server.go`) and `pageRoutes`, whose patterns must allow a query string; a path missing from either 404s in dev only, since production's Caddy sends every non-static path to Go.

To try email verification, set `SKIP_EMAIL_VERIFICATION=false`: with neither `ZEPTOMAIL_TOKEN` nor `SMTP_HOST` set, the server logs each email, link included.

The end-to-end suites' sample files (`/static/testing/`) are generated. After changing `demo_data/` or `cmd/make-testing-files`, run this from `services/server` and commit what it writes to `internal/web/static/testing/`:

```bash
docker run --rm -v "$PWD":/src -w /src golang:1.27-bookworm go run ./cmd/make-testing-files
```

Use the Go version `go.mod` names: another release compresses the zips and JPEGs differently, failing the Go tests.

### Text and translations

Every piece of text a person reads is a catalog key in English and Russian (`IMPLEMENTATION.md` §4.21), and new text goes into both in the same change:

- **Server page, email or error:** `services/server/internal/i18n/locales/en.json` and `ru.json`; `{{t "key"}}` in a template (`tn` for a count, `th` for markup), `l.T("key")`, `accountFailure(status, "key")` or `httpErrorT(w, r, status, "key")` in Go. About and Help are whole templates: edit `about.html`/`help.html` and their `.ru.html` twins together.
- **Map app:** `apps/web/src/i18n/en.ts` and `ru.ts`, as `t('key')` or `tn('key', n)`; `tsc` fails until `ru.ts` has the key.
- **Android:** `res/values/strings.xml` and `res/values-ru/strings.xml`; Lint's `MissingTranslation` catches a gap.

A count needs every plural form: `.one`/`.other` in English, `.one`/`.few`/`.many`/`.other` in Russian. Placeholders stay identical. `go test ./internal/i18n` and `npm run test:unit` check both, and the web's type check refuses a `t()` or `tn()` call that leaves out a placeholder its English message names. To see Russian, use the language menu or `curl -H 'Accept-Language: ru' localhost:5173/help`; the menu's `hmt_lang` cookie beats the header and an account's Language setting beats both.

Adding a language takes a catalog on each surface, `about`/`help` translations, its plural rule (`i18n.PluralForm`) and separators (`Localizer.separators`), its code in `i18n.Supported`/`Names`, `locales_config.xml` and `build.gradle.kts`'s `localeFilters`, then `npm run build:style`.

### Seeding a fresh database

`migrate` creates the schema and the Demo Customer's `users` row but no data, and `docker compose up` runs no seeds. Without them "Try the demo" opens an empty account, Fog's levels have no boundaries, and tracks show their account's timezone. Make the boundaries file with `scripts/boundaries-extract.sh ~/boundaries` (`docs/DEPLOY.md` §6; needs the [duckdb](https://duckdb.org/docs/installation) CLI), then:

```bash
curl -sSfL -o ~/boundaries/timezones-with-oceans-2026d.geojson.zip https://github.com/evansiroky/timezone-boundary-builder/releases/download/2026d/timezones-with-oceans.geojson.zip
docker compose run --rm -v ~/boundaries:/data:ro api seed-admin-boundaries --file /data/overture-2026-09-23.0-levels-sea-osm20261111-boundaries.csv.gz   # IMPLEMENTATION.md §4.2.4
docker compose run --rm -v ~/boundaries:/data:ro api seed-timezones --file /data/timezones-with-oceans-2026d.geojson.zip       # IMPLEMENTATION.md §4.30
docker compose run --rm api seed-demo-customer   # IMPLEMENTATION.md §4.10, SPEC.md FR-2.2
```

The world's counties and cities take a long extract. `PLACES=US scripts/boundaries-extract.sh ~/boundaries` takes them for the listed countries only, into a file named for them, which the seed loads with `--partial`.

Each takes a few minutes. Seeding boundaries and timezones first matches the demo at ingest; either order works. All three skip what is already loaded (`--force` makes either seed reload). `seed-demo-customer` never changes a track already seeded, so after `demo_data/` changes run it once with `--reset`, which deletes the demo's tracks first.

After a change to how Fog tiles are drawn (`internal/fog`), `docker compose run --rm api rerender-coverage` queues a re-render of every account's tiles (`--user <id>` for one; `--masks` to redraw masks first, after a stroke change).

Spots (`SPEC.md` FR-14) needs an import: cut a small extract with `scripts/spots-extract.sh <work-dir> <geofabrik-pbf-url>` from a [Geofabrik](https://download.geofabrik.de/) region (`docs/DEPLOY.md` §6), put `spots.geojsonseq` in `/tmp/spots`, and run `docker compose run --rm -v /tmp/spots:/data:ro api import-spots /data/spots.geojsonseq`. Bike paths (`SPEC.md` FR-4.9) likewise: `scripts/bike-paths-extract.sh <work-dir> <geofabrik-url>` (the Spots work-dir reuses its download), then `docker compose run --rm -v /tmp/bike-paths:/data:ro api import-bike-paths /data/bike-paths.geojsonseq`.

The path server for drawing (`SPEC.md` FR-5.13) is off in dev. To turn it on, download the 5° squares you'll draw in, named by their south-west corner (Cleveland and Columbus are in two: `scripts/brouter-segments.sh .brouter W85_N40 W85_N35`, about 180 MB), uncomment `COMPOSE_PROFILES` and `BROUTER_URL` in the root `.env` (`.env.example`), and run `docker compose up -d`. A leg outside those squares finds no path; a later run with other squares adds them.

### The whole world in dev

The setup above covers a small region. To develop and test against everything production has, run this once, in place of the region downloads:

```bash
caffeinate -i scripts/dev-whole-world.sh   # Linux: systemd-inhibit --what=idle:sleep scripts/dev-whole-world.sh
docker compose up -d
```

It sets the planet basemap, downloads the path server's 10 GB, loads Fog's outlines and the timezones unless the database has them, and makes and imports Spots and bike paths from the 95 GB planet file. The planet takes about 1.5 hours to download; it needs `osmium-tool`, `duckdb` if the outlines aren't loaded, and 120 GB of disk, most of it free again once `.planet/` is deleted. Its header lists the steps, which can be run one at a time, such as `scripts/dev-whole-world.sh basemap paths`. A setting `.env` or `apps/web/.env.local` already has is left alone, except that `COMPOSE_PROFILES` gains `paths`.

### Admin, stats and the Android WebView

For the admin panel (`/admin`, `IMPLEMENTATION.md` §4.20), sign up locally and run `docker compose run --rm api set-admin you@example.com true`.

`worker` takes the daily statistics (`IMPLEMENTATION.md` §4.32) within an hour of midnight UTC and at its start. `docker compose run --rm api stats` prints the newest day, `stats 2026-10-13` one day, `stats tracks_by_source --days 90` a key's (or prefix's) series. `stats --take [day]` writes a snapshot now, yesterday by default, but with today's state values, so use it only locally. To retake a day, delete its `daily_stats` rows.

The Android and iOS apps show Settings, Profile, Sync and About as these pages in a web view. A form must come from `APP_BASE_URL`'s origin (`localhost:5173`), so the apps' debug builds talk to the web's dev server there, which proxies the API's `/v2`, `/tiles` and `/healthz`, and their pages save with no change to `api`. An iOS simulator reaches `localhost` directly (`apps/ios/README.md`). The Android emulator, or a phone over USB, reaches it through `adb reverse tcp:5173 tcp:5173`, which every Android debug build sets up on each connected device (`apps/android/holdmytrack/app/build.gradle.kts`).

### Dev uses the planet basemap from `tiles.holdmytrack.com`

Set `VITE_BASEMAP_ORIGIN=https://tiles.holdmytrack.com/<YYYYMMDD>` (production's dated prefix, `docs/DEPLOY.md` §5) in `apps/web/.env.local`, which is gitignored, and `BASEMAP_ORIGIN` to the same value in the root `.env`, then run `docker compose up -d web api`. Without `BASEMAP_ORIGIN`, the API's Content-Security-Policy allows only `localhost` and the browser blocks every tile. The zone answers with `Access-Control-Allow-Origin: *` and the bucket's CORS lists `http://localhost:5173` for preflights; any other `Origin` gets `403`. Each tile counts as a production R2 request.

The Playwright suites use a regional extract, `apps/web/public/basemap/basemap.pmtiles` (Ohio, z0–14, cut by `make basemap`). The `test` service bind-mounts `apps/web`, so Vite would read `.env.local` there; `compose.yaml` pins `VITE_BASEMAP_ORIGIN` (empty) and `VITE_API_BASE_URL` on that service, and real env vars outrank `.env` files.

### Satellite imagery in dev

Off unless configured (`docs/SPEC.md` FR-4.10). Set `SATELLITE_*` in the root `.env` and recreate `web` and `api`; `compose.yaml` passes the web the same values as `VITE_SATELLITE_*`, which outrank `apps/web/.env.local`. A MapTiler key must allow `http://localhost:5173`. For a keyless local check (never a deployment), use Esri World Imagery: `https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}`, tile size 256. `tests/smoke.mjs` step 9 tests the switch over stub tiles; CI sets a stand-in host.

## Verification

Re-run this after any change to `compose.yaml`, a Dockerfile or the Vite config:

1. `docker compose up` → `localhost:5173` renders Columbus with streets, labels and sprites, in light and dark.
2. Edit `apps/web/src/ui/VersionBanner.tsx` on the host → the container's Vite logs `hmr update` within a couple of seconds. If not, try `VITE_WATCH_POLL=1`.
3. `curl -H "Range: bytes=0-1023" http://localhost:5173/basemap/basemap.pmtiles` → `206`, never `200`.
4. `make verify` → all 7 checks pass.
5. `make verify-build` → all 4 checks pass.
6. `docker compose run --rm web pmtiles show public/basemap/basemap.pmtiles` → z0–14.
7. `npm run dev` in `apps/web` still works and binds loopback-only, since `VITE_DEV_HOST` is unset outside the container.

### Go database tests

Go tests that need PostGIS use the database `TEST_DATABASE_URL` names (`internal/httpapi/dbtest_test.go`) and skip without it. They migrate it and delete the accounts they create. `make test-go` creates `holdmytrack_test` in compose's `db` and runs the suite. With the stack up, the same from `services/server`, after a one-time `docker compose exec db createdb -U holdmytrack holdmytrack_test`:

```bash
TEST_DATABASE_URL=postgres://holdmytrack:holdmytrack@localhost:5432/holdmytrack_test go test -p 1 ./...
```

Several packages share that database, so the suite runs one package at a time (`-p 1`, in `make test-go` and CI): the worker's tests claim any runnable job, another package's included. A test that reads back stored objects uses `internal/storage/storagetest`'s in-memory S3.

Every request `internal/httpapi`'s tests send through `dbTest.do`, `dbTest.send` or `serveChecked` is checked against the API contract in `services/server/api/` (`IMPLEMENTATION.md` §4.31). A new endpoint fails `TestContractCoversEveryRoute` until its operations are in `api/paths/` and its path in `api/openapi.yaml`'s index, and a full database run fails while no test produces a response it describes; `testdata/contract-unexercised.txt` lists the existing gaps. Mark every object `additionalProperties: false`. `go test -run TestContract ./internal/httpapi` runs without a database. After a contract change, run `npm run gen:api-types` in `apps/web` (CI's `verify:api-types` fails while `src/apiSchema.ts` is stale) the Android tests, whose `WireContractTest` checks `net/Wire.kt`, and `swift test` in `apps/ios/HoldMyTrackCore`, whose `WireContractTests` checks `Wire.swift`.

### Android verification

The app has JUnit tests over its pure logic (`./gradlew :app:testDebugUnitTest` in `apps/android/holdmytrack`) and instrumented tests on an emulator (`make e2e-android`, "End-to-end suites"): UI Automator flows over the map, and the recording journal and store; there is no Health Connect test double. An emulator recording needs a moving location (Extended controls › Location › Routes, or `adb emu geo fix` in a loop), or Stop drops it. After a change to the sync code, re-check on a physical device with real Health Connect data: a run cut off midway, a route not handed over, a reinstall (synced sessions must not come back) and a track deleted on the web (its session must). Only one device and one provider (Fitbit) have been tested; Samsung's missing routes rest on Samsung's documentation.

CI also runs `./gradlew --continue :app:lintDebug :app:minifyReleaseWithR8 :app:optimizeReleaseResources`. Lint fails on any warning `app/lint-baseline.xml` doesn't list: fix a new one, and run `:app:updateLintBaseline` only to drop entries a fix removed. The release is compiled through R8 and resource shrinking but not packaged, since packaging needs the upload key.

### iOS verification

CI also runs SwiftLint (`apps/ios/.swiftlint.yml`) and compiles the Release build, unsigned, as `apps/ios/scripts/upload-testflight.sh` archives it, which drops the Debug-only code and takes `stamp-build.sh`'s Release path. Lint fails on any warning `apps/ios/swiftlint-baseline.json` doesn't list: fix a new one, and run `swiftlint lint --write-baseline swiftlint-baseline.json` in `apps/ios` only to drop entries a fix removed. `make test-ios` runs the lint too.

The simulator has a Health store but no workouts in it. `apps/ios/scripts/seed-health.sh` writes some, one per case HealthKit sync handles and one per GPX file given, moved into the last 90 days; `list` shows what the store holds and `clear` deletes what it wrote. It installs a separate app, Health Seeder, which holds the write permission HoldMyTrack never asks for. On its first run, tap Select All before Allow in Health's sheet: Allow with the switches off is a refusal that a reinstall doesn't clear.

### End-to-end suites

Each client's flows run against the dev stack, which `make e2e-stack` rebuilds from the checkout it runs in, starts and waits for on `.env`'s `API_PORT`. The rebuild applies that checkout's migrations to the dev database, and the stack keeps running that checkout's code after the run. Every checkout shares the one compose project, so a new worktree needs the main checkout's `.env` and any `compose.override.yaml` copied in; without `.env` the target stops. A release runs its client's suite on the commit it ships (`DEPLOY.md` §10).

| Client | Command | Needs | In CI |
|---|---|---|---|
| Web | `make e2e-web` | Docker and the basemap extract (`make basemap`) | each pull request that touches the web or the server |
| Android | `make e2e-android` | an Android emulator image (AVD), JDK 17 and the Android SDK | no |
| iOS | `make e2e-ios` | Xcode and an iPhone simulator (`IOS_DESTINATION=…` names another) | no |

- The Android flows rebuild and install the debug app, which talks to `localhost:5173` through `adb reverse`, as every debug build does.
- With no device attached, `make e2e-android` cold-boots the AVD headless and shuts it down after the run, saving no snapshot; `ANDROID_AVD=<name>` picks one when there are several. An emulator already running is used and left running; one resumed from a snapshot, or past about two full runs, can fail or hang flows at random (#971).
- A failing flow saves the screen, the view tree, the log and the message to `failures/` in the app's external files folder, one set per test and time: `adb pull /sdcard/Android/data/dev.holdmytrack.android/files/failures`.
- Both APKs stay installed after a run, so the emulator keeps its recordings: the store tests open a throwaway database file each, and the flows only sign out whoever was signed in. `make test-android-device ANDROID_TESTS=dev.holdmytrack.android.recording.db.RecordingStoresTest` runs the store tests without the dev stack.
- `make e2e-ios` passes `HMT_API_BASE_URL` on the command line, which outranks `Config/Local.xcconfig`. Run from Xcode, the UI tests use the xcconfig's origin and skip when it doesn't answer. `IOS_UI_TESTS=HoldMyTrackUITests/LaunchTests` runs one class.
- The iOS demo tests sign in as the demo, which the dev stack allows a few times an hour from one address; one refused with "Too many demo sessions" passes again once the hour is up. `CaptureTests` skips while the dev stack has no Spots ("Seeding a fresh database").

### Comparing the apps

`make ui-compare` runs Android's `UiShotsTest` on the emulator and iOS's `UIShotsTests` on `IOS_DESTINATION`, each capturing every `apps/docs/ui-states.json` entry it can reach on the demo account, or on a test account it makes on the dev stack where the demo can't change what a state needs, then writes `ui-compare/index.html`: one page with both apps side by side per entry, what to expect, what may differ and why, and what is decided or open. It needs what `make e2e-android` and `make e2e-ios` need, and takes about ten minutes. It starts the stack with `RATE_LIMITS=off`, since the shot tests pass the demo sign-in and upload limits; the stack keeps that until the next `docker compose up`. An entry either app didn't capture is listed at the top. Both shot tests skip in the end-to-end suites.

### CI

`.github/workflows/ci.yml` runs on each push to `main` and each pull request; on a pull request its `changes` job skips the Go, web, Android, map verification and ops-config jobs when nothing they read changed, Markdown excluded, and a push to `main` runs every job, so a read outside a job's folder that its filter misses fails on merge; add that read to the filter. Run workflow on a branch (Actions, CI or iOS) runs every job before merging; its results count toward the pull request's required checks. Its basemap extract is cached on `apps/web/scripts/build-basemap.sh` and cut on a miss, which 404s once the pinned Protomaps build ages out (about a week): bump `BUILD` in the script. A `govulncheck` failure on a pull request that changes no dependency means a new advisory: bump the module or Go itself.

`.github/workflows/contract.yml` fails a pull request touching `services/server/api/` on a change an installed client can't follow, such as a response field removed: against the base branch (`scripts/check-contract-break.sh`), and against each release tag `android/<versionCode>` or `ios/<build>` from the minimum production's `/healthz` reports for that app, counting only breaks the pull request adds (`scripts/check-contract-release.sh`). An intended break carries the `contract-break` label and ships with a raised `MIN_ANDROID_BUILD` (`DEPLOY.md` §10). A change oasdiff calls breaking that no client can feel, such as declaring a limit the server already enforced, goes in `services/server/api/breaking-ignore.txt` with why.

`.github/workflows/ios.yml` runs the iOS tests on a macOS runner only for a push or pull request touching a file other than Markdown under `apps/ios/`, `testdata/client-rules/`, `services/server/api/` or the design sources `scripts/make-design.py` reads; it is its own workflow so that path filter keeps the macOS runner off every other pull request, and a nightly run on `main` runs it whatever changed. Its two jobs, the tests and the lint with the Release build, match Android's. On a pull request the filter is its `changes` job, as in `ci.yml`, so a skipped run still reports its checks and they can be required. Its UI tests aren't in it: they need the dev stack ("End-to-end suites").

## Writing a migration

A deploy runs new migrations while the previous release's `api` and `worker` still serve (`DEPLOY.md` §7), so a migration must work with the old code too:

- **Fine:** a new table, a nullable or defaulted column, a new index, a short `UPDATE`, queueing jobs.
- **Not fine:** dropping or renaming what the old code uses, `NOT NULL` without a default on a column it inserts into, changing a column's type, a constraint it can break, or a lock held for more than a moment (rewriting a large table, a long backfill).

Removing or renaming takes two releases: stop using it, then drop it. A migration that can't be compatible starts with `-- Deploy: maintenance — <why>`, and the deploy runs it in maintenance mode (`DEPLOY.md` §7); without that line it runs with the site up.

## Gotchas worth not rediscovering

- **Never bind-mount host `node_modules` into a container.** Its native macOS binaries (Rolldown, lightningcss) kill a Linux container. `compose.yaml` mounts a named volume at `/app/node_modules`, which `apps/web/docker/entrypoint.sh` reconciles against the lockfile hash.
- **Headless Chromium needs SwiftShader flags or MapLibre never renders.** With no GPU, Chromium won't fall back to software WebGL on its own, and the test failure doesn't name the cause. The `test` service passes `--enable-unsafe-swiftshader --use-gl=angle --use-angle=swiftshader` as `PW_CHROMIUM_ARGS`.
- **The `go-pmtiles` image has no shell and `WorkingDir "/"`.** The binary is `/go-pmtiles`; `docker run` needs `-w /work` or relative outputs stay in the container, and `build-basemap.sh` can't run there. The dev image copies the binary to `/usr/local/bin/pmtiles`.
- **`vite.config.ts` declares its own `process`.** `tsconfig.json`'s `types` is only `["vite/client"]`, so a bare `process` elsewhere fails `tsc`.
- **Playwright is pinned exactly.** Its browser build is keyed to its version; a caret range let the package drift from the image's browser.
- **`ST_SimplifyPreserveTopology` drops the M ordinate in PostGIS 3.6**, returning a plain `LINESTRING` without the epoch seconds. `internal/ingest/simplify.go` simplifies X/Y, then reattaches each surviving vertex's timestamp by matching coordinates in order; read its doc comment before collapsing it to one call.
- **A `styledata`-only listener can miss first load, and adding a source makes `isStyleLoaded()` dip to `false`.** The listener is attached after `'load'`, so `useMapLayers` also calls its overlay attach directly. A new source drops `isStyleLoaded()` while its tiles load, so `tests/smoke.mjs`'s `styleLoaded()` waits for `true` on two checks 150ms apart. Once overlays exist, `isStyleLoaded()` is no one-shot signal.
- **Inside the `test` service, `localhost` is that container.** `network_mode: "service:api"` puts it on `api`'s network stack so `localhost:8080` works and browser, Vite and `api` stay same-site for the `SameSite=Lax` session cookie; a base of `api:8080` loses the cookie.
- **Idempotency lives at persist time.** The upload handler's existing-row check is a fast path racing uploads can both pass; the guarantee is `internal/ingest.Process`'s `ON CONFLICT (user_id, source, external_id) DO NOTHING`. Any new job kind writing `tracks` needs the same.
- **`map.setFilter`/`map.setLayoutProperty` call `_update(true)` even when nothing changes** (maplibre-gl 6.9.0). `useMapLayers` re-applies mode and hidden tracks on every `'styledata'`, since `addLayer` resets them, so an unconditional setter there loops forever (setter → `'styledata'` → setter) and `isStyleLoaded()` never settles. `mapMode.ts`'s `setVisible` and `tracks.ts`'s `setHiddenTracks` diff first; any `map.set*` call on that path needs the same guard.
- **`go:embed` can't reach from `internal/db/` into `migrations/`.** `migrations/embed.go` embeds the SQL beside it and `internal/db` imports that package.

## Commands

`make help` lists the wrapper targets. `make test` runs every CI test suite that needs only Docker, the doc checks included; `make test-android` and `make test-ios` run the apps' on the host, and `make test-all` runs all three. Not wrapped:

```bash
scripts/check-file-size.sh                                        # soft size warnings
cd apps/web && npm run gen:api-types                              # after a contract change
cd apps/web && npm run build:style                                # after a change under src/map that a served document carries
```

On the host, `npm run build` must precede `verify:build`, and `npm run basemap` needs `pmtiles` on `PATH`.