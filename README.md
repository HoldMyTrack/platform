# <picture><source media="(prefers-color-scheme: dark)" srcset="brand/logo-on-dark.png"><img src="brand/logo-on-light.png" alt="" height="48" align="bottom"></picture> HoldMyTrack

[![Go coverage](https://img.shields.io/codecov/c/github/HoldMyTrack/platform?flag=go&logo=go&logoColor=white&label=Go%20coverage)](https://app.codecov.io/gh/HoldMyTrack/platform?flags%5B0%5D=go) [![TypeScript coverage](https://img.shields.io/codecov/c/github/HoldMyTrack/platform?flag=typescript&logo=typescript&logoColor=white&label=TypeScript%20coverage)](https://app.codecov.io/gh/HoldMyTrack/platform?flags%5B0%5D=typescript) [![Kotlin coverage](https://img.shields.io/codecov/c/github/HoldMyTrack/platform?flag=kotlin&logo=kotlin&logoColor=white&label=Kotlin%20coverage)](https://app.codecov.io/gh/HoldMyTrack/platform?flags%5B0%5D=kotlin) [![Swift coverage](https://img.shields.io/codecov/c/github/HoldMyTrack/platform?flag=swift&logo=swift&logoColor=white&label=Swift%20coverage)](https://app.codecov.io/gh/HoldMyTrack/platform?flags%5B0%5D=swift)

A free, open-source platform for outdoor activities. It keeps the journeys you choose, from a watch, the phone, a cloud service or a file, and keeps every one in a list you can sort, search and download as GPX, and turns them into maps and exploration stats: one map of every place they reached and the nearby streets, parks and trails they haven't, so the next walk, run or ride can go somewhere new, and each holiday or multi-day hike can be kept as a Trip with its photos. What it is and isn't: [`docs/VISION.md` §1](docs/VISION.md#1-executive-summary).

Live at [holdmytrack.com](https://holdmytrack.com), with a no-signup demo account to explore.

## What it does

Each feature links to the part of [`docs/SPEC.md`](docs/SPEC.md) that defines its behavior.

- **Bring in what you choose.** GPX, FIT and TCX files, plus Health Connect and Apple Health sync and GPS recording in the apps, through one ingest pipeline. Nothing comes in that you didn't pick, and a hint marks a likely second copy ([FR-3](docs/SPEC.md#5-fr-3--track-upload--ingestion)).
- **Every track in one Library.** Sort, filter and search every track you keep, apart from the map, and download any of them as GPX, so your tracks outlive the apps that recorded them ([FR-17](docs/SPEC.md#19-fr-17--library)).
- **One map, two views.** Every track drawn together, and Fog of War, which clears wherever you have ever been. Pick a track and it is colored by pace ([FR-4](docs/SPEC.md#6-fr-4--map-visualization)).
- **Somewhere new, close to home.** The fog shows which streets, parks and trails nearby you haven't been to.
- **Points of interest.** Playgrounds, dog parks, monuments, viewpoints, waterfalls and historic sites from OpenStreetMap, with what OSM knows about each; the apps capture one when you stand in it for 30 seconds ([FR-14](docs/SPEC.md#16-fr-14--spots)).
- **Trips.** Hand-picked sets of tracks, such as a multi-day hike, a holiday or a race weekend, each with its own name, map and totals ([FR-13](docs/SPEC.md#15-fr-13--trips)).
- **Plans.** Routes drawn on the web or in the Android app before the journey, shown over your tracks and downloaded as GPX to follow ([FR-18](docs/SPEC.md#20-fr-18--plans)).
- **Photos.** Your photos on a track, placed on the route by capture time and adjustable while editing the track, shown on the focused route and across a Trip; kept as a resized copy, never the original ([FR-15](docs/SPEC.md#17-fr-15--track-photos)).
- **Track graph and trends.** A private, GitHub-style daily grid of your tracks, and weekly or monthly totals of the ground you covered ([FR-6](docs/SPEC.md#8-fr-6--track-graph-profile), [FR-8](docs/SPEC.md#10-fr-8--trends)).
- **Private by default.** Nobody else sees your map. Private locations hide where routes start and end near home or work, and no heart rate or other health data is read or stored ([FR-7](docs/SPEC.md#9-fr-7--privacy-controls), [ADR-0017](docs/adr/0017-no-health-data.md)).
- **Share an image, not your map.** Frame any view and export it as a high-resolution image, sized for social media if you like ([FR-4.7](docs/SPEC.md#fr-47-map-image-export)).

## Layout

```
holdmytrack/
├── compose.yaml                 # single entry point for local dev
├── compose.prod.yml             # minimal single-VPS production deployment
├── Makefile                     # thin wrapper over compose; `make help`, `make test`
├── codecov.yml                  # Go, TypeScript, Kotlin and Swift coverage reporting; informational, never a merge gate
├── .github/workflows/ci.yml     # each test suite on push and PR when its files change (docs/DEVELOPMENT.md, "CI")
├── .github/workflows/contract.yml # fails a PR whose API contract change breaks installed clients
├── .github/workflows/ios.yml    # the iOS tests, lint and Release build, started by hand (docs/DEVELOPMENT.md, "CI")
├── ops/alloy/config.alloy       # the alloy service's log and metrics shipping to Grafana Cloud (docs/DEPLOY.md §13)
├── ops/grafana/                 # alert rules (apply.py) and dashboard pushed to the Grafana stack (docs/DEPLOY.md §13)
├── .env.example                 # Compose interpolation only — never VITE_*
├── .env.prod.example            # compose.prod.yml's own env template
├── .editorconfig
├── .gitleaksignore             # findings CI's secrets scan reports that aren't secrets, each with why
├── scripts/
│   ├── backup.sh                # nightly Postgres dump and object sync to the backup bucket (docs/DEPLOY.md §11)
│   ├── restore-drill.sh         # restores the newest backup into a throwaway container and checks it (docs/DEPLOY.md §11)
│   ├── maintenance.sh           # flips the deployment's maintenance page (docs/DEPLOY.md §7)
│   ├── spots-extract.sh         # downloads OSM data and filters it into the Spots places file, off the server (docs/DEPLOY.md §6)
│   ├── bike-paths-extract.sh    # the same for the bike paths file (docs/DEPLOY.md §6)
│   ├── boundaries-extract.sh    # cuts the country and region outlines file from Overture with DuckDB, off the server (docs/DEPLOY.md §6)
│   ├── boundaries-extract.sql   # the query boundaries-extract.sh runs
│   ├── boundaries-ocean.sql     # the sea it cuts, from OpenStreetMap's coastline
│   ├── boundaries-lakes.sql     # the large lakes it cuts, from Overture
│   ├── boundaries-water.sql     # the inland water it cuts out of land no county covers
│   ├── lib/osm-download.sh      # the OSM download and checksum both OSM extract scripts share
│   ├── brouter-segments.sh      # loads or refreshes the path server's map data, on the server (docs/DEPLOY.md §6)
│   ├── dev-whole-world.sh       # gives the local dev stack the whole world's data (docs/DEVELOPMENT.md)
│   ├── check-doc-refs.sh        # fails on a citation whose heading no longer exists (AGENTS.md)
│   ├── check-doc-style.sh       # fails on the writing rules a pattern can catch (AGENTS.md)
│   ├── check-user-flows.py      # fails on a UI test apps/docs/user-flows.json doesn't name, or a named one missing
│   ├── check-file-size.sh       # warns when a change grows a file past the soft size limit
│   ├── check-contract-break.sh  # the breaking-change check against the base branch contract.yml runs (docs/DEVELOPMENT.md, "CI")
│   ├── check-contract-release.sh # the same against each release production still lets in (docs/DEPLOY.md §10)
│   ├── ui-compare.py            # puts both apps' screenshots side by side on one page, for make ui-compare
│   ├── with-android-emulator.sh # runs a command with an Android device, starting an emulator when none is attached
│   └── loadtest-sampler.sh      # samples a deployment's CPU, memory and job queue during a load test (docs/PERFORMANCE.md)
├── docs/
│   ├── VISION.md                # product, market, funding, milestones
│   ├── ARCHITECTURE.md          # system architecture, key decisions, stack, where each app sits
│   ├── IMPLEMENTATION.md        # schema, workflows, each feature's own detail
│   ├── SPEC.md                  # observable behavior, FR-N.M, independent of the above
│   ├── ROADMAP.md               # the remaining-work checklist
│   ├── adr/                     # Architecture Decision Records — why, not just what
│   ├── DEVELOPMENT.md           # running it locally, verification, gotchas, commands
│   ├── DEPLOY.md                # the production deployment runbook
│   ├── PERFORMANCE.md           # how to run a load test or benchmark, and the latest result per area
│   └── DPIA.md                  # the data protection impact assessment
├── testdata/                    # cases every client's tests read; client-rules/ holds the shared rules' (ADR-0049)
├── AGENTS.md                    # orientation for coding agents
├── brand/                       # logo.svg, the mark's master; make_icons.py renders every logo and icon from it, the README's included; play/ and app-store/ hold the store listings' screenshots
│   └── play/                    # the Play store listing per language: feature-graphic.png and the phone screenshots uploaded (phone-NN-<what>.png); source/ holds shoot.mjs, which retakes the raw captures, and render.mjs, which draws the callouts
├── apps/
│   ├── android/                 # Kotlin. Health Connect sync + in-app GPS recording; own docs/
│   ├── docs/SPEC.md             # what both apps do; each app's docs/SPEC.md holds only where it differs
│   ├── docs/ui-states.json      # the screens both apps must keep alike, for make ui-compare
│   ├── docs/user-flows.json     # what a person does in the apps, with each app's UI test per flow
│   ├── ios/                     # Swift. HealthKit sync + in-app GPS recording; own docs/, whose ROADMAP.md is its plan
│   └── web/                     # the React map app (pages are server-rendered by services/server)
│       ├── Dockerfile  .dockerignore  docker/entrypoint.sh
│       ├── package.json  tsconfig.json  vite.config.ts
│       ├── scripts/build-basemap.sh
│       ├── scripts/landing-shots/ # retakes the About page's screenshots
│       ├── public/basemap/      # .pmtiles gitignored; fonts + sprites committed
│       ├── src/
│       └── tests/
└── services/
    └── server/                  # the api/worker binary of docs/ARCHITECTURE.md §1.2
        ├── go.mod  go.sum
        ├── README.md            # the serve/work/migrate contract
        ├── Dockerfile
        ├── cmd/holdmytrack/     # main.go: serve / work / migrate
        ├── cmd/loadtest/        # the load-test driver docs/PERFORMANCE.md's sessions run
        ├── cmd/delayproxy/      # adds object-storage latency to the dev stack, for render measurements
        ├── cmd/make-testing-files/ # generates the end-to-end suites' sample files
        ├── internal/            # one package per concern, each described in its package comment
        └── migrations/          # embedded *.sql, applied in order by `cmd/holdmytrack migrate`
```

This is the repository's only layout tree; other documents point here.

## Documents

| Document | Read it when |
| :-- | :-- |
| [`docs/VISION.md`](docs/VISION.md) | Product scope, market rationale, funding model, milestones: what ships and in what order. |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | System-level shape: the key decisions, the architecture diagram, the stack, and what is deferred. Read it before `IMPLEMENTATION.md` for anything touching more than one feature. |
| [`docs/IMPLEMENTATION.md`](docs/IMPLEMENTATION.md) | How the built pieces work where the code can't say it: the schema, ingest and tile flows, invariants, reasons and traps. |
| [`docs/SPEC.md`](docs/SPEC.md) | What a user or client can rely on, as numbered requirements (FR-N.M): limits, guarantees, cross-feature rules. |
| [`docs/ROADMAP.md`](docs/ROADMAP.md) | The remaining-work checklist toward the product `VISION.md` describes. |
| [Issues labelled `bug`](https://github.com/HoldMyTrack/platform/issues?q=is%3Aissue%20state%3Aopen%20label%3Abug) | Open defects in shipped functionality. A bug found while building something is filed there. |
| [`docs/adr/`](docs/adr/) | Why each hard-to-reverse decision was made, and what was rejected. |
| [`docs/DEVELOPMENT.md`](docs/DEVELOPMENT.md) | Running the stack, verifying a change, and gotchas already hit. |
| [`docs/DEPLOY.md`](docs/DEPLOY.md) | Standing up a deployment. |
| [`docs/PERFORMANCE.md`](docs/PERFORMANCE.md) | Measured performance: how to run a load test or benchmark, and the latest result per area. A session you run updates its area. |
| [`docs/DPIA.md`](docs/DPIA.md) | The data protection impact assessment: the personal data processed, its legal basis, the risks to users and the measures against them. |
| [`services/server/api/`](services/server/api/) | The JSON API's contract: `openapi.yaml` indexes every path, `paths/` holds each area's operations and `components/` the shared shapes. The server's tests and the apps' wire contract tests hold the code to it. |
| [`apps/docs/SPEC.md`](apps/docs/SPEC.md) | What both apps do, as numbered requirements under the same rules as `docs/SPEC.md`. |
| [`apps/docs/ui-states.json`](apps/docs/ui-states.json) | The screens and states both apps must keep alike, with what may differ and why; `make ui-compare` shows them side by side. |
| [`apps/docs/user-flows.json`](apps/docs/user-flows.json) | What a person does in the apps, by feature, with each app's UI test for each flow or why there is none; `scripts/check-user-flows.py` holds it to the tests. |
| [`apps/android/docs/`](apps/android/docs/) | The Android app's own `ARCHITECTURE.md` (shape, decisions, stack), `SPEC.md` (where it differs from `apps/docs/SPEC.md`) and `IMPLEMENTATION.md`. |
| [`apps/ios/docs/`](apps/ios/docs/) | The iOS app's own documents: Android's three, and `ROADMAP.md`, the plan from here to the App Store, to read before any iOS work. |
| [`AGENTS.md`](AGENTS.md) | You are a coding agent: the product's boundaries and the documentation, commit and Markdown conventions. |

## License

MIT — see [LICENSE](LICENSE).