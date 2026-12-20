# Roadmap

Last updated: 2026-12-19.

## How to read this document

The remaining work toward the product `VISION.md` describes, by its §5 milestones; each step points at the §/FR holding its design. A subsection whose every box is checked is deleted, with its folder of images in `mockups/`.

## Milestone 2 — Release and community

The current milestone, from the public launch on, with no exit gate (`VISION.md` §5).

### Cost control

Can land alongside any other work (`IMPLEMENTATION.md` §5.7).

- [ ] Serve the basemap as `/{z}/{x}/{y}` tiles Cloudflare can cache, with `pmtiles serve` on the droplet first: every range read reaches R2, since the free plan caches files only up to 512 MB (`IMPLEMENTATION.md` §5.4). Worth it once traffic grows: about 97,000 basemap requests in the 30 days to 2026-10-14 were under 1% of R2's free reads. The web style (`apps/web/src/map/style.ts`) and the server-built Android style (`mapstyle.go`) move from `pmtiles://` to the tile URL.

### Draw a track

A past journey drawn on the web map becomes a kept track, for the years no device recorded. The first two steps can land in either order. The prototype and the search mockups: [`mockups/draw-a-track/`](mockups/draw-a-track/).

- [ ] Path server: BRouter in its own container with a memory limit, on brouter.de's planet segments (9.4 GB; an update downloads beside the old set, so about 20 GB free on the droplet), behind a routing endpoint with a per-account limit and a cap on leg length. The track's kind picks the profile, on foot, bike or car, so a walk crosses the park a ride goes around; where no mapped path exists, a leg is drawn freehand.
- [ ] Search for places and addresses on the web map and both apps' maps: the server forwards each search to the OpenStreetMap Foundation's Nominatim, at most one a second across all accounts as its usage policy requires, caches the answers and sends no IP address or account. `DPIA.md` and the privacy policy name the Foundation as a recipient. If it blocks us, the country, region and city outlines already loaded answer instead.
- [ ] Drawn tracks on the server: the drawing, its waypoints and each leg's mode, is the track's original, so it reopens as drawn. Its date and start time are local at its first point, as every track's are (`SPEC.md` FR-3.7), the start 00:00 by default; with an end time the points' times run evenly between the two, else at a typical speed for its kind. There is no elevation. A stored flag hides pace, speed and moving time; distance, Fog, places, photo placement (FR-15.2) and Private locations work as for any track. An ADR records the decision.
- [ ] Web drawing tool: Draw, in the header beside Upload and hidden at phone widths, opens a panel in place of the left one with the distance so far, date, start and optional end time, type and name. Its tools are Edit route's (`SPEC.md` FR-5.7), each listed with what it does, plus Follow paths and Freehand, whose clicks on the map each add a leg at the end at once; every other tool shows what it would do and waits for Apply, and Bridge joins its ends straight or along paths. Changing the type while drawing redraws the Follow paths legs for it, and Undo takes that back; after saving, a type change leaves the route as it is, as for any track. Save sends the track, Pending until a notification says it's ready, and the panel stays open with a new drawing on the same day and type. Leaving the page with points asks first, and the drawing stays in the browser as a draft per account until saved or discarded. The demo account draws too, with Sign up to save in place of Save, and its draft carries over to the account then signed up in that browser.
- [ ] The drawing tool edits every track on the web, recorded ones too, and the web's current editor goes: Bridge along paths replaces a stretch GPS got wrong with the path walked, its points timed between the stretch's ends as Add point's are. The apps keep theirs.

### Plans

A route drawn before the journey, to send to a navigator and follow; the recording comes in as any track does. It builds on Draw a track's path server, search and drawing tool. Mockups: [`mockups/plans/`](mockups/plans/).

- [ ] Plans on the server: a plan is a drawing, its waypoints and each leg's mode, with a name and type, and no date, times or elevation. It isn't a track: it counts in no Fog, places or stats, isn't in the Library, and Private locations don't clip it. Only its owner deletes it. `DPIA.md` covers what a plan stores, on the server and on the phone. An ADR records why a plan is its own kind of record.
- [ ] Web: Draw asks whether it's a journey you made or a route to take; a route takes a name and type in place of date and times and saves as a plan. Plans is a tab between Trips and Privacy that lists them and draws them over the tracks, faded; each opens in Draw, downloads as GPX or is deleted. Plans are made and edited only on the web.
- [ ] Android and iOS: the Tracks sheet switches between Tracks and Plans. An opened plan stays on the map until it's closed, recording included, and Open in… shares it as GPX or as directions for Google Maps, or Apple Maps on iOS, which find their own way through a few of its points. Plans are kept on the phone to open without signal.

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