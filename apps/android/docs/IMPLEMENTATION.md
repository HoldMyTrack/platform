# HoldMyTrack for Android: Implementation

> **Scope note.** How the Android app is built where the code can't say it: flows across files, invariants, reasons for a design that isn't the obvious one, and traps. The app's shape and stack are `apps/android/docs/ARCHITECTURE.md`, its behavior `apps/docs/SPEC.md` and `apps/android/docs/SPEC.md`, and the server side of every call root `docs/IMPLEMENTATION.md`. Detail confined to one class is in that class's KDoc.

---

## 1. App shell and navigation

### 1.1 Process start

`HoldMyTrackApplication.onCreate` runs in a fixed order: `Session.init` before anything reads the token, `MapLibre.getInstance` before any `MapView` exists, then `HttpRequestUtil.setOkHttpClient(HoldMyTrackApi.client)`. `AppOutdated.init` and `TrackTypes.init` set `net`'s hooks (§2.1) here too, before any request: until then a refused build opens nothing and a response's track types go unheard. The last call must happen in the `Application`: MapLibre may request as soon as a `MapView` exists, and anything sent before the swap goes out through its own client, without the token. The You tab's Theme is applied here as AppCompat's night mode, which also picks the map's style flavor.

### 1.2 Which screen a session reaches

```mermaid
stateDiagram-v2
    state "Settings (first run)" as FirstRun
    [*] --> SignIn: no token
    [*] --> VerifyEmail: token, email unconfirmed
    [*] --> Map: token
    state Map {
        [*] --> Checking: token restored from disk
        [*] --> Ready: token from a sign-in
        Checking --> Ready: 200
        Checking --> Unreachable: any failure but 401
        Unreachable --> Checking: resume, Try again
    }
    Map --> SignIn: 401, sign out, account deleted
    Map --> VerifyEmail: email unconfirmed
    Map --> FirstRun: real account, no Country
    FirstRun --> Map: saved, session read again
    SignIn --> Map: signed in, email confirmed
    SignIn --> VerifyEmail: signed in, unconfirmed
    VerifyEmail --> Map: confirmed, on resume or Continue
    VerifyEmail --> SignIn: 401, sign out
    Map --> Update: 426
    SignIn --> Update: 426
    Update --> [*]: Back closes the app
    note right of Update: opens over whichever screen made the refused request
```

- **`MapFragment.syncSession()` is the one place session state and map state are reconciled**, from `onResume` and once after the style loads. The basemap style is unauthenticated and loads at once; the account's layers wait for a verified token.
- **Only a `401` clears the session**, on the map and on the verify screen. Any other failure keeps the token, shows a notice and retries on the next resume.
- **`MainActivity` checks the session before `setContentView`**, so a signed-out launch creates no `MapView` and requests no style.
- **Sign-in, verify email and first-run Settings are each the root of a new task**, so no screen that needs a session is left under them and Back leaves the app. The map they lead to opens through `MainActivity.openAfresh`, with the launcher's intent at its task's base, and a launch from the icon that lands over an open map closes itself (`MainEntry.joinsOpenTask`), since a launcher's intent can still differ from that base (#1051).
- **Email confirmation and Country are kept on disk** so a cold start routes before `GET /v2/auth/me` answers; that answer refreshes both.
- **The verify screen has no change-email form**: the phone keys its state by email (§2.3), and a change would orphan it. `SyncActivity` checks confirmation too, since Health Connect's rationale intent opens it without the map.

### 1.3 Tabs

Tracks, Trips, Library, Sync and Plans are one `MapFragment` whose panel switches tabs, Plans under You's lit item; You is `YouTabFragment`, a stack of its own with `YouFragment` at the root and Privacy, Download your data and the web's pages pushed over it, so the bottom bar stays under them, as on iOS. `MainActivity` shows and hides the two, never replaces them, so the `MapView`, its camera, its layers and a recording survive a trip to You. Within You each page replaces the one under it on its back stack, so the one under resumes and reads again on the way back; MainActivity hides only the tab, so `YouFragment` takes the tab's hidden state from it (`onTabHidden`), not its own.

**`notifications/Notifications` is process-wide, and only the screen that started its checks can stop them** (`start`, `stop`): opening the list from a pop-up can start a second `MainActivity` whose `onStart` runs before the first one's late `onStop`, which would otherwise end the checks of the screen in front.

**An intent that asks `MainActivity` for something goes through `MainActivity.fromApp`**, the unexported alias: the activity is exported for the launcher, so it drops the action and extras of any launch addressed to it directly (`MainEntry`).

**View on map**, from Library and a Sync row, hands the track's id and local day to `MainActivity` (`onNewIntent` when the map exists; ignored when replayed from recents). The map acts once the session is confirmed: inside the range it focuses the track, outside it applies that day as the range first. The fit is padded by the height the sheet is heading to, since fitting to the sheet mid-collapse put the track at the top of the screen.

What survives a recreation is chosen item by item, and each was a bug: the fragment is added only on a first create; the once-per-process camera fit, the map mode, the base margins of MapLibre's logo, attribution and compass, and, outside a Trip, the panel's Focused track, Checked group, Hidden set and filters go into the saved state. Without the mode, the buttons restored their own checked state and showed Fog over a map in Normal; without the margins, MapLibre's restored values were lifted a second time. The panel's state is restored before the panel is built and holds ids without tracks until the first list prunes it (`PanelState.setTracks`); a first list that fails drops the Checked group and the Focused track, which would otherwise have Back and the toolbar act on rows nobody sees.

Every screen draws edge-to-edge: Android 15+ does at `targetSdk` 35+, and `HoldMyTrackApplication` calls `enableEdgeToEdge()` before each Activity's `onCreate` so Android 14 matches. The map's chrome adds the status bar's inset to the top row's margin (`ChromeInsets.install`) and passes the insets on unconsumed. On a landscape phone the map, its sheet and its editors run under the navigation bar or camera cutout at the side, their content padded clear of it, and everything placed over the map (the popups, the export viewfinder) keeps clear of it too; the You tab pads itself and hides the side insets from its pages. The keyboard covers `MainActivity` and never shrinks it (`adjustResize`, edge to edge): a shorter map shows less ground, and the Tracks list reloads for it and drops Checked and Hidden from what left it (`docs/SPEC.md` FR-5.8). So the bottom bar pads by the navigation bar alone, in place of Material's padding, which adds the keyboard, and the editors along the map's bottom rise over the keyboard themselves (`ChromeInsets.placeEditors`).

### 1.4 The web's pages in a WebView

Settings, Track graph & trends and About are the server's pages in `web/WebPageFragment` (ADR-0042), pages of the You tab; a new account's first-run Settings is the same fragment full screen in `web/WebPageActivity`, with no map or bottom bar behind it. A page that finds the session over leaves the tab for the map, whose session check takes it from there (`MainActivity.checkSession`); how the server renders a page for the app is root `docs/IMPLEMENTATION.md` §4.19. Library is native (`panel/LibraryTab`): the rules it applies itself are `panel/LibraryRules`, which runs the shared cases (`testdata/client-rules/library-*.json`), and its Download, the Tracks toolbar's too, fetches `GET /v2/tracks/gpx` into the cache and saves through `CreateDocument` (`panel/TrackDownload`), whose launchers are registered with `MapFragment`, since they can't be once it has started.

- **Signed in by cookie.** WebView requests never pass through the app's `OkHttpClient`, so the session, the in-app marker and the language are written into the WebView's cookie store before every load. A header would reach only the first request; a cookie rides on every link, form POST and redirect.
- **`route` acts on where a navigation goes**, decided by `web/WebRoute` from the link's parts (`testdata/client-rules/web-page-route.json`): the page's own path stays, `/` opens the native map, the sign-in pages close the page and leave the map's session check to act (`YouTabFragment.leave`), anything else opens in a Custom Tab. Trap: `shouldOverrideUrlLoading` is never offered a POST or reliably the redirect after one, so `route` runs again in `onPageStarted`. That is how first-run Settings' save, redirecting to `/`, reaches the map; `route` reads the session first, because the map gates on a Country only the server has heard of. `onPageStarted` isn't told the method, so `shouldInterceptRequest` records the main frame's POST and `onPageStarted` takes it: a form the server refuses, answering with the page at the form's path, stays in the page.

## 2. Session and auth

### 2.1 One credential, two HTTP stacks

The app's calls and MapLibre Native's tile fetches both need the session, and MapLibre never sees a cookie jar. So the token is a bearer header added by an interceptor on the one `OkHttpClient` both use (§1.1), and `net/Session` is a process-wide `object`.

The shared client's interceptors apply to the map's requests too:
- **Bearer**, per request, so sign-in, sign-out and expiry apply to the next tile; only to the API's origin, since the basemap is on a domain HoldMyTrack doesn't own. The origin is compared parsed (`net/ApiOrigin`): a string prefix of the base URL also matches `holdmytrack.app.evil.tld`.
- **Origin**, the API's, on every request leaving it. The basemap's edge rule refuses a request without one and the satellite key accepts only the deployment's origin (root `docs/IMPLEMENTATION.md` §5.4), so without it the map draws nothing.
- **User-Agent**, carrying the version and commit (§6) the server's minimum-build check reads.
- **Outdated** (`AppOutdated`, through `HoldMyTrackApi.onRefusedBuild`): a `426 app_outdated` on any call opens the Update screen, so no screen checks for it.

**Images alone are cached on disk**, through a copy of that client (`HoldMyTrackApi.image`): photos are served immutable and the avatar's URL carries its version, while MapLibre keeps its own tile cache. The cache is emptied by `Session.clear`, since the avatar's path is the same for every account.

**Account state outside `Session` registers to go with it.** A process-wide `object` that holds something of the account's (captures, thumbnails, the upload queue, the map's open Trip and Fog pick) calls `Session.onClear` from its own `init`, and `Session.clear`, main thread only, runs every hook before it returns. A new holder does the same. A request that writes such state records `Session.generation` as it starts and drops an answer that lands after a sign-out, which would otherwise write the last account's back.

**`net` depends on nothing else of the app.** The map, the panels and the screens depend on it, so what a response means for them reaches them through a hook they set at start: `HoldMyTrackApi.onTrackTypes` and `onRefusedBuild`, `Session.onClear`. `NetLayerTest` fails on an import that crosses.

**The Update screen opens over the app.** The interceptor runs before the refused call's callback, and clearing the task first would hand that callback a destroyed fragment, so Back calls `finishAffinity` instead. A refused call's callback is never delivered (`HoldMyTrackApi.refusedBuild`), since Back can tear the screens down while another refused call is in flight; suspending callers get their exception, and their scopes end with their screens. Android drops an activity started from the background, so `AppOutdated` counts the screens in front through the application's activity callbacks and holds a refusal met with none until one comes back (`OutdatedScreen`).

### 2.2 The wire

**Every body is a class in `net/Wire.kt`, held to `services/server/api` by `WireContractTest`**, which walks each class's serial descriptor against the contract's schema: a field the server renames, drops, retypes or sends as null fails CI instead of a decode on a phone. Response classes list only what the app reads and unknown keys are skipped, so a field the server adds breaks no installed version. The test task declares the contract as an input, since it sits outside the Gradle project.

**`ApiException` carries the server's `message` unreworded** (root `docs/SPEC.md` §1.4), with `error` as `errorCode` for callers to branch on.

### 2.3 Sign-in and per-account state

- **Sign-up is the web's page in a Custom Tab**, opened with `app_challenge` and redeemed like Facebook's round trip below (root `docs/IMPLEMENTATION.md` §4.9), so its sign-ups pass the page's Turnstile check, which a native form can't show. Sign-in checks only that both fields are filled; every other rule is the server's.
- **Google** asks Credential Manager for an ID token for the server's *web* client id, the audience the server checks. A picker failure in development is almost always a missing Android OAuth client for the debug key's SHA-1, reported as a generic error or as no Google account available; logcat names the exception (`GoogleFailure`).
- **Facebook** runs the server's flow in a Custom Tab (root `docs/IMPLEMENTATION.md` §4.9). The verifier, for sign-up as for Facebook, is saved before the tab opens, since the process can die behind it. `OAuthRedirectActivity`, exported and without UI, receives `holdmytrack://oauth` and, only while no session is held and a verifier under an hour old is saved, forwards it with `CLEAR_TOP | SINGLE_TOP`, which closes the tab and keeps `SignInActivity` unexported. Since any app can fire that link, only a redeemed code uses the verifier up; a forged `?error=` shows an error and the real redirect still lands (`OAuthRedirectRule`).

**The phone keys its own state by the account's email**: recordings and the live journal (§5), hidden Sync rows, the plans and the pin (§3.4), unfinished drawings (§3.7), the Health Connect switch, the last Load (§4.2), the last recording type and the closed empty-map notice. The demo account shares the empty key, harmless since it can't sync. Account deletion clears the recordings, hidden rows, switch, last Load and closed notice before clearing the session, so a new account with the same address starts clean (`settings/AccountDeletion`).

**The You tab's Language save resends the whole profile**, because the settings endpoint replaces Name, Country and Timezone with Language. How a sign-in applies the account's language is `settings/AppLanguage`.

## 3. Map overlays

### 3.1 Layers and the style

The style is `GET /v2/map/style/{flavor}?lang=`, unmodified, fetched beside `GET /v2/map/layers` (root `docs/ARCHITECTURE.md` §2.1), whose groups `MapLayers` builds by type and property name: MapLibre Native can't add a layer from JSON. Whichever of the two arrives last compares their builds, and a document from another build reloads the style, once each time the map comes on screen. The style's URL names the build of the layers document kept or fetched: MapLibre hands over its cached style before asking the server, so a URL without it can give the old one again. When that load fails, the URL without the build is tried, for whatever style is cached. The reload is posted, since MapLibre drops the callback of a `setStyle` made inside another's.

**A style reload discards every custom layer and image**, so everything that adds to the style is idempotent and re-adds on each load: `MapLayers`, `MapOverlays`, `MapSatellite`, `MapRoads`, `MapSpots` with its badge bitmaps, the Sync candidates and the Private location circles. `syncSession()` attaches them once the session is verified.

**Order, bottom to top, matches the web's layer by layer**: Fog's coverage, the trails and dirt tracks lifted out of the basemap's roads, the bike paths, the account's routes, all under the basemap's first symbol layer; Spots, then a recording under way, over everything. MapLibre Native has no `moveLayer`, so lifting a layer is remove and re-add, as is a coverage refresh.

- **`setMode` applies the document's view**, properties only, so a switch is instant and a reload re-applies it.
- **Only the tracks URL carries a filter**: Dates or the open Trip, appended to the document's path. `VectorSource` can't change its URL, so a Dates change replaces the source and its layers. The area is the list's alone: past its cap the tracks layer's `capped` and `listed` vars draw only the listed routes (`MapOverlays.setTrackCap`).
- **The hidden, focused and checked ids are vars** the document's filters bind. The Sync candidates draw like the layers whose role they share; a recording under way fills the document's `live` group (root `docs/IMPLEMENTATION.md` §4.3).
- **An unreachable basemap is caught by the clock** (`BasemapWatch`, root `docs/IMPLEMENTATION.md` §5.4): a failed PMTiles header fails the source, not a tile, so no tile `Error` arrives.

### 3.2 Tile versions

Tiles are cached by URL, so refreshing means a new URL (root `docs/IMPLEMENTATION.md` §4.2.6). The tile version and the last layers document are kept on disk: a cold start attaches at them, then the status is read on attach and every resume; a moved version refetches the document, replacing changed sources. The status is read only once attached, so a `304` hands back the kept document even at another stored version. Routes also carry an app-side `v` for an edit the server's version doesn't reflect yet. `map/CoverageWatch` follows a render to its end, also when a resume finds the account rendering, so an import made on the web is followed. It pauses while the map is off screen and carries on when the map comes back, so a render that finished meanwhile still clears the notice and runs what waited on it; the Pending check likewise schedules nothing while the map is off screen.

### 3.3 Logic ported from the web

Where the web has a rule, the app ports it as a pure Kotlin class running the shared cases (`testdata/client-rules/`, ADR-0049); `RouteBands` runs the server's (`testdata/pace-bands.json`). The rest copy the web's cases; a change to one side needs the other: `BoxUnion`, `CoverageWatch`, `Viewfinder`, `PhotoDraft`, `PhotoPrep`, `PhotoExifFields`, `SpotText`, and `sync/Similar`, whose test runs the server's overlap cases both ways round.

### 3.4 The panel, editors and touches

The split follows the web's: `MapSession` holds the area and Dates or the Trip shown and the camera's next flight, `PanelState` the focus, checked group, hidden set and filters, and `TracksPanel` binds views and redraws from it in one `render()`. `MapFragment` owns the map and composes one controller per feature; `AreaController` binds the session to the list, Dates' sheet and the camera's settling. Trap: a controller that registers a permission request or the photo picker is created as a fragment field, since registering after the fragment starts throws; Back callbacks are asked last-added first, export's before the editors' before the sheet's.

- **The list follows the map, never the app's own flights**: `CameraFramer` marks each camera move it makes, the opening view and every fit, and `AreaController.onCameraIdle` skips the settle that ends one (`consumeAppFlight`), or focusing a row would shrink the list to that row's route; a gesture that cancels a flight clears the mark. Dates' flight asks about where it lands itself, since that may be the view already asked about.
- **The area's rows are slim** (`GET /v2/tracks/area`): `EditController.open` reads each track in full (`GET /v2/tracks/{id}`) before the window opens, for the description, the route's edit and the photos.
- **Touch order**: a tap asks `MapSpots.spotAt` first unless an editor holds the map, so a spot's tap never focuses a track under it. The Private location handle is taken in a touch listener on the `MapView`, which runs before MapLibre's gestures (the web's `dragPan.disable()`). Photo markers are views, so their taps never reach the map.
- **Plans are drawn from the phone's copy** (`plans/PlanStore`, a file with the plans as last read and the pin), and a read of the server only replaces it, so a failed one leaves them on the map. It is dropped with the session (`Session.onClear`), and an answer that arrives after belongs to nobody. `PlansController` decides what is drawn and what a tap means through `PlanRules`; the overlay is on the export's list of what stays out.
- **Edits run one request at a time**: parallel deletes raced each other's coverage re-render. A group edit resends each track's own name and description, since the endpoint replaces them, and skips saves already sent on a retry.
- **Pending**: a row entering or leaving Pending refetches the routes and starts the coverage watch, and while one is, the Pending check is polled (root `docs/IMPLEMENTATION.md` §4.2.5).
- **A Private location change reprocesses whole tracks**, so the editor hands the coverage watch a callback that re-reads routes, list, days and metrics once the server has drained.

### 3.5 Map image export

The web's design (root `docs/IMPLEMENTATION.md` §4.3.3).

- **The image is drawn on a second, hidden `MapView`**: `MapSnapshotter` takes layers only before its style loads, while the overlays add to a loaded style. `MapFragment.prepareExportStyle` replays the live map's overlay calls on it, so **a change to how the live map attaches its layers has to reach the export too**.
- **It's read on map idle with `TextureView.getBitmap`**: "fully rendered" never comes when a tile fails, and `MapLibreMap.snapshot` never answered for a 4K image. Idle can fail to come too, seen with satellite imagery refused while routes are bold, so a map that has drawn and then drawn nothing for 2 s counts as done.
- **The credit comes from the style document**: a loaded source reports its archive's attribution, which leaves Protomaps out.
- **The stats card is the one previewed**: `ExportStatsCard` holds the server's PNG for the frame's size and theme, and Capture waits for it, then draws it on the image before the credit and the mark.

### 3.6 The tour

`tour/TourController` runs the tour from `MainActivity`, which implements `TourHost` over its tabs and `MapFragment`'s mode, sheet, Layers, Places and Fog level menus and camera; `TourSteps` and the shared `TourRules` decide, and `TourOverlay` draws over the whole window and follows its target's views every frame.

- **The Layers, Places and Fog level menus are `PopupWindow`s, windows above the overlay** (`map/MenuPopup`): held for the tour they're shown neither focusable nor touchable, and one the user had open is taken over as held, so it closes after the step, or the tap on the tour's Next would only dismiss them. Layers and Places are capped at 40% of the screen so they can't cover the card. Fog's level menu hangs from its mode button, so the tour holds it only once Fog is the mode (`TourSteps.menuMoves`), and only once the document has levels, retrying as they arrive. The menus are windows of their own, so `MapFragment` closes them with its view and when the export opens.
- **A tab or a sheet still settling has no target yet**: a step whose views don't appear within 30 frames is skipped in the direction of travel.

### 3.7 The drawing editor and the Edit window

Both editors work through one fixed dot: `draw/AimMap` holds the map under it for each. Both sheets have sections (`panel/SectionHeads`, whose rules are `EditSections`): the dot works only while Route is open. The Edit window's route is a `RouteEditSession` over `RouteTools`, whose rules are the shared cases', in place of the `DrawSession` below: a recording has times and stretches, and its edit is stored by time.

- **A recording has thousands of points**, so the dot's moves never redraw the route: `RouteEditor.aimedAt` redraws it only when a point is first carried off or put back, and `AimView` draws the lines to the dot over the map.
- **`RouteRoom` holds each sheet's height with Route at its tallest**: a row added to Route, or a header, raises its number (the navigation bar is added as measured), or the dot ends up under the sheet on a low screen.
- **The map leaves the edited track out of the account's** (`MapFragment.tracksHidden`), or its line as stored would lie under the one being edited.

`draw/DrawController` puts the editor over the map for a new plan, a saved plan or a new track. `Drawing` and `DrawSession` are the web's drawing (root `docs/IMPLEMENTATION.md` §4.39): values replaced by every change, `DrawSession` holding the mode, the tool, the point picked and what Apply would do. `DrawWindow` renders one session and decides nothing.

```mermaid
flowchart LR
    map[Map moved by hand] -->|aimedAt| S[DrawSession]
    sheet[Buttons, slider, fields] --> S
    paths[LegPaths: one lookup at a time] -->|answered| S
    S --> W[DrawWindow and the overlay]
    S --> K[DrawKept: over a rotation]
    S --> D[DraftStore: a new drawing, on disk]
```

- **The dot's place comes from the map's height alone** (`AimCamera.dotY`), never from the sheet's, so opening a section moves neither the dot nor the map. The fields may cover the dot, which is off while they're open.
- **Only the user's own moves aim**: a flight the editor makes to a picked point must not carry that point along. A place chosen by a tap, a search or Find my location goes through `aimAt`, which counts as such a move.
- **What outlives the map's view goes through `DrawKept`**: the open session, and a save's answer, which is delivered to the editor on screen, or it would reach the released one and leave the new one waiting. `DrawController.release` stops the old editor's lookups, or a late path would write its older drawing over the draft. The editor is back only once the map's style is in and the map in front, seconds after a rotation on a slow connection, so whatever can happen before then has to ask `comingBack`, or it works on an editor that isn't there and what `DrawKept` holds is lost.
- **One path lookup is out at a time for the whole app** (`LegTurn`), because the server works on past a caller that left and turns away an account's next leg after a short wait. An editor rebuilt by a rotation waits for the lookup the old one left, or a slow leg would come back straight.
- **A save sent again can be refused as made from an older version because the first one arrived.** `DrawSaving.landed` compares the plan as the server has it with what was sent before the app says it was changed somewhere else.
- **The account's tracks fade by restyling their own layer** (`MapLayers.State.quietTracks`), where the web draws one of its own (root `docs/IMPLEMENTATION.md` §4.39): here the document's look is put back only by `MapLayers.apply`, so there is no loop to avoid.
- **A draft keeps how far each point may be from a path**, as the web's does. Without it a leg asked for later uses the server's least distance, and a point placed zoomed out finds no path.

## 4. Sync engine

The flow is the sequence diagram in `apps/android/docs/SPEC.md` FR-3. Health Connect hands routes only to a foreground read (root `docs/IMPLEMENTATION.md` §4.0), and the app enforces that by cancelling: the Sync tab's reads and sends run in the map's `lifecycleScope`, and leaving the tab, the app stopping or the You tab covering the map cancels them. So `SyncRunner` hands each batch to `SyncProgress` as it lands, not when the run ends: a cancelled run keeps what it sent.

### 4.1 Permissions

- **Three Health Connect permissions are declared, no more**: an unused data type is a documented Play rejection cause. `READ_HEALTH_DATA_IN_BACKGROUND` is left out because it changes nothing for route reads.
- **`SyncActivity` handles Health Connect's rationale intent**; without a handler the permission dialog can fail to appear. An `activity-alias` takes Health Connect's "see how this app used your data" link.
- **Health Connect's settings open on its home screen**: the per-app permission page's API needs a signature permission and its `SecurityException` kills the process, so the app names the path and catches every exception around the launch.
- **The source switch is the app's** (`sync/SyncSources`, ADR-0039), off whatever Health Connect has granted. Turning it off forgets the last Load.

### 4.2 Load

**`sync/WaitingLoader.load` is the only place Health Connect is read**, from a screen's scope. It reads 90 days of sessions with routes, asks `POST /v2/sync/known` which ids the server has (root `docs/IMPLEMENTATION.md` §4.0.3), hands those still processing to `SyncProgress`, prunes hidden sessions only after a read that withheld nothing, and replaces `WaitingStore`'s rows in one transaction. A cancelled or failed read changes nothing, so cancelling needs no cleanup. There is no cursor: each Load asks Health Connect and the server afresh, so a reinstall or second phone agrees and a deleted track is offered again.

**`sync/WaitingStore` keeps what a Load found**, in a second SQLite database, so the tab opens without reading Health Connect. It keeps each session's drawn line, not its route; a session is read again by id when it's sent.

### 4.3 Sending and landing

- **`sync/SyncRunner.send`** sends sessions in batches below the server's cap, then each recording alone, deleting it from the phone once taken. The Sync tab's Add hands it ticked sessions; `sync/RecordingSends` hands it the unsent recordings, process-wide like `imports/FileImports`, on Save, on every `MainActivity` resume and on Retry. A recording open in Save or Edit, or whose Delete is being asked about, is held back until that closes, or a send would take it from under the user. One whose request failed goes last in the next send, an order kept in memory, so it can't keep the others on the phone. It keeps what the server refused only in memory, so a refusal is asked for again after a restart but not on every resume. The JSON is built from the route as read, never the simplified line. A failed request for sessions stops the run, leaving the rest ticked; one for a recording stops it only when the rest would fail too (`RecordingSendRules.failure`), or a recording the server can't take would keep those after it on the phone.
- **`sync/SyncProgress` is process-wide**: it reads nothing from Health Connect, so it outlives the tab. While it holds anything and has a listener it polls `/v2/sync/known` (`syncOutcome`). A sent recording stays in the store, marked, until it lands or fails; `resume` takes marked rows back after a restart. **A landing refetches the tracks tile at once**, since the tile version moves only after the coverage render that follows ingest.
- **The candidates on the map**: the account's routes step aside on the Sync tab. `map/Simplify` thins each route for drawing only, with speeds by the server's track-metrics rule on the coarser line, so a candidate's pace bands are smoother than the synced track's.

### 4.4 File upload

`imports/FileImports` follows each accepted file by its own id (`GET /v2/uploads/{external_id}`) until it's no longer processing, and tells its landed listeners, `MapFragment` while it's started, to catch up. With no listener it pauses, and the next one added starts it again. Not by the count of imports running: that counts every source on the account, so a web import starting as the phone's ends would hide it.

`imports/FileImports` is process-wide with its own scope, so an upload outlives a rotation or a trip to another app, unlike a Health Connect read. Each file is copied into the app's cache as it is queued, off the main thread, since the read grant on a picked or shared file ends with the screen that received it. The picker asks for `*/*` and the queue decides by file name, because providers label these files inconsistently; for the same reason the manifest doesn't claim `application/octet-stream`, or the app would be offered for every binary file.

**A pick or a sync is one notification through `net/SendBatch`** (root `docs/IMPLEMENTATION.md` §4.36): each request carries the batch's id and how many files or tracks are still to come, and `POST /v2/uploads/batch` tells its end when no request could. A sign-out drops the batch without telling, since the session is gone.

## 5. Recording and crash recovery

The lifecycle is the state diagram in `apps/docs/SPEC.md` FR-5, and the wire contract root `docs/IMPLEMENTATION.md` §4.0.4. `recording/RecordingService`, a foreground location service, holds the recording, whose moving time, distance, pauses and owner are `RecordingSession`, plain values under unit test; the map binds to it only to watch, which is also how reopening the app mid-recording redraws the route so far. The record button and the notification send intents. Every fix the GPS gives is recorded, whatever its accuracy: the phone decides what a fix is, and a stray point is fixed in the route editor, never dropped by a rule on the user's behalf (ADR-0039).

**Whether the camera follows is `RecordingController`'s** (`FollowRules`), kept across tabs and through a recreation; while it follows, the list and the opening view leave the camera alone. MapLibre reports a pinch's two fingers as a move too, so only a one-finger move frees it.

### 5.1 Stop

- **The notification's Stop goes through the map**: the Save screen needs an app window to open over, and a tap in the shade is confirmed there first, where the map's hold is its own confirmation. A Stop that arrives before the map has bound waits for the bind; one replayed from recents is ignored.
- **Stop saves in the service** on an application-lifetime scope, since Stop can come with no screen open and the service may die once it leaves the foreground. The row is inserted in the same transaction that clears the journal; only then does the Save screen open, so Back, or the screen never opening, still leaves the recording stored.
- **`external_id` is a UUID minted at Start**, under the account signed in then. It keys the journal and makes a retried submit idempotent on the server.

### 5.2 The journal

A foreground service survives the screen going away, not the process. So each fix is also appended to `recording/db/LiveRecordingJournal`, one row per fix so a write stays small over a multi-hour recording. Writes go in order through one single-threaded dispatcher on an application-lifetime scope, and a failed write is logged, so a full disk doesn't end the recording.

**Invariant: a journal row with no recording running in this process is a leftover from one that died**, because Stop moves the recording into the saved table and clears the journal in one transaction.

**Recovery is offered, never automatic.** The service is `START_NOT_STICKY`: a sticky restart counts as a start from the background, which gets no while-in-use location, and would resume without the user knowing. The map looks for a leftover when it binds to an idle service, queued behind pending writes so a Stop just made isn't mistaken for one. Resume comes back paused with the last fix cleared, so the dead time adds neither time nor distance. Another account's leftover isn't offered; a Start that finds one saves it first, since the journal holds one recording.

### 5.3 The store

`recording/db/RecordedTrackStore` (its KDoc says why not Room) scopes rows per account (§2.3). Upgrades drop and recreate except tables holding unsynced recordings, the only copy anywhere. A saved recording's points are a row each in their own table, as the journal's are: a row must fit one `CursorWindow` (2 MB), which a single JSON value of about 18 hours of fixes outgrows, and the recording then can't be read back.

## 6. Build traps

- **The API base is the one value from outside the build**, a Gradle property per build type, so the Play build can't pick up a dev address. Against a dev stack it must be the stack's `APP_BASE_URL` origin, or the WebView's form POSTs are refused (root `docs/IMPLEMENTATION.md` §4.19). A physical device needs `adb reverse` for the API port and the web dev server's (`apps/android/holdmytrack/README.md`).
- **Cleartext `http://` is allowed in debug only**, by `usesCleartextTraffic` in `src/debug/AndroidManifest.xml`.
- **The version comes from git**: `versionCode` is the commit count, so it rises with every commit as Play requires, and the short SHA is baked in, the same one `/healthz` reports. Outside a checkout the code is 1. `versionName` is raised by hand (root `docs/DEPLOY.md` §10).
- **`gradle/libs.versions.toml` gives each pin its reason.** The ones that bite: the `kotlin` version is the whole app's compiler, since the serialization plugin brings the Kotlin Gradle plugin at that version and it outranks the Android Gradle Plugin's built-in one, so a bump there is a compiler upgrade; and applying `org.jetbrains.kotlin.android` beside that built-in support is an error.
- **Languages are English and Russian** (root `docs/IMPLEMENTATION.md` §4.21). Strings the same in every language are `translatable="false"`, so lint's missing-translation check covers the rest. Russian strings write counts as "label: N" to avoid plural forms. `localeFilters` keeps only `en` and `ru`, so a phone in another language gets all-English, not English mixed with a library's translations.
- **The look is the web's tokens** (`res/values/colors.xml`, `values-night/colors.xml`, `dimens.xml`, value for value, CSS px as dp), so a change to the web's `tokens.css` needs the matching change here.