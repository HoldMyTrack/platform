# Roadmap

Last updated: 2026-12-25.

## How to read this document

The remaining work toward the product `VISION.md` describes, by its §5 milestones; each step points at the §/FR holding its design. A subsection whose every box is checked is deleted. A step with an issue number keeps its detail and mockups in that GitHub issue.

## Milestone 2 — Release and community

The current milestone, from the public launch on, with no exit gate (`VISION.md` §5).

### Cost control

Can land alongside any other work (`IMPLEMENTATION.md` §5.7).

- [ ] Serve the basemap as `/{z}/{x}/{y}` tiles Cloudflare can cache, with `pmtiles serve` on the droplet first: every range read reaches R2, since the free plan caches files only up to 512 MB (`IMPLEMENTATION.md` §5.4). Worth it once traffic grows: about 97,000 basemap requests in the 30 days to 2026-10-14 were under 1% of R2's free reads. The web style (`apps/web/src/map/style.ts`) and the server-built Android style (`mapstyle.go`) move from `pmtiles://` to the tile URL.

### Plans

A route drawn before the journey, to send to a navigator and follow; it isn't a track (#1080).

- [x] Plans on the server, their own kind of record (#1081).
- [x] Web: Draw saves a route as a plan, and a Plans tab lists them (#1082).
- [x] Android and iOS: Plans under You, on a map with a list, kept offline, with Open in… and one pinned to the main map (#1083).
- [x] Web: a plan opens as directions in Google Maps or Apple Maps (#1154).
- [x] Web: Open in… gives directions to a plan's start too, and holds its GPX download (#1158).
- [ ] Android and iOS: Open in… gives directions to a plan's start (#1158).

### After launch

- [ ] Review how long original uploads are kept (today, until the track is deleted) once real accounts show what they cost. They're the most sensitive thing held (`DPIA.md` R2) and likely the largest storage line; an expired one can't be re-clipped, rebuilt or exported (`IMPLEMENTATION.md` §5.7).

---

## Ongoing

- [x] Describe every endpoint in the API contract, `services/server/api/` (`IMPLEMENTATION.md` §4.31).
- [x] One error shape for the JSON API (`SPEC.md` §1.4), described in the contract.
- [x] Generate the web client's types from the contract (`apps/web/src/apiSchema.ts`).
- [x] Typed Android wire classes (`net/Wire.kt`) checked against the contract (`WireContractTest`).
- [x] Fail a pull request whose contract change breaks an installed client (`scripts/check-contract-break.sh`).
- [ ] Make `apps/web/scripts/build-basemap.sh` resolve the newest Protomaps build from `https://build-metadata.protomaps.dev/builds.json` when `BUILD` is unset, so CI's basemap cache miss stops failing once the pinned build ages out (`DEVELOPMENT.md`, "CI").
- [ ] Turn on Sign in with Facebook (`SPEC.md` FR-1.10): Meta publishes the app only after Business Verification, which needs a business document such as an EIN letter or a DBA filing (`docs/DEPLOY.md` §4). Not a launch gate.