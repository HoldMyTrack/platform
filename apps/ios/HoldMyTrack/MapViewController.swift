import CoreLocation
import HoldMyTrackCore
import MapLibre
import UIKit

/// The map (apps/docs/SPEC.md FR-2.1–FR-2.7): the basemap style and the account's layers
/// document combined into one style (MapStyle), Normal and Fog of War, the Layers menu,
/// the first framing, Find my location, the notices for an unreachable basemap, coverage still
/// updating and an empty account, and the sheet with the Tracks and Trips tabs, shared by
/// the Tracks and Trips tabs of the tab bar (MapHostViewController). The date range is
/// MapViewController+Range, the sheet's wiring MapViewController+Panel.
final class MapViewController: UIViewController, @preconcurrency MLNMapViewDelegate, @preconcurrency CLLocationManagerDelegate {
    unowned let flow: AppFlow
    /// Read again when a site page closes (AppFlow.accountChanged): Settings can change the units.
    private(set) var account: Account
    private let documents: MapDocuments
    /// Made in viewDidLoad at the view's size: started at a zero frame, MapLibre keeps drawing
    /// into a quarter of the screen after it grows.
    var mapView: MLNMapView!
    let modes = ModeToggle()
    /// While recording, its status in the toggle's place (MapViewController+TopRow).
    let recordingCard = RecordingCard()
    /// Whether the tab bar and the record button show (MapChrome.bottomBarShown).
    var onBottomBar: ((Bool) -> Void)?
    /// The recording status's Stop: the tab bar asks first.
    var onStopAsked: (() -> Void)?
    let layersButton = UIButton(type: .system)
    let placesButton = UIButton(type: .system)
    /// Satellite's watch (MapViewController+Chrome).
    lazy var chrome = MapChromeViews { [weak self] in self?.onImagery($0) }
    let locateButton = UIButton(type: .system)
    /// Layers, Places, Find my location and the export down the right edge (MapViewController+Rail).
    lazy var rail = MapRail(layers: layersButton, places: placesButton, locate: locateButton, export: export.button)
    /// Layers waits for the layers document, which gives it Satellite and the swatches.
    lazy var layersMenu = MapMenuPopup(host: view, anchor: rail.layers, canOpen: { [unowned self] in self.pair != nil }) { [unowned self] in self.layersContent() }
    lazy var placesMenu = MapMenuPopup(host: view, anchor: rail.places) { [unowned self] in self.placesContent() }
    /// Fog's level menu, under the toggle and lined up with its start, once the document has levels.
    lazy var fogLevelMenu = MapMenuPopup(host: view, anchor: modes, alignStart: true, canOpen: { [unowned self] in
        self.state.mode == .fog && !self.levels.isEmpty && !self.modes.isHidden
    }) { [unowned self] in self.fogLevelContent() }
    /// The controls along the top: the toggle beside the rail, then what comes under them.
    let chromeColumn = PassThroughStackView()
    /// The toggle beside the rail.
    let topRow = PassThroughStackView()
    let notices = MapNotices()
    private let location = CLLocationManager()
    let modesRow = PassThroughStackView()
    /// Takes the row's room while the toggle is hidden, so the rail keeps its place.
    let modesSpacer = UIView()
    /// The place search (MapViewController+PlaceSearch).
    let search = PlaceSearchViews()

    var session = MapSession()

    // The area list and Dates (MapViewController+Area).
    /// The first and newest tracks' days, Dates' bounds.
    var history: (earliest: String?, latest: String?) = (nil, nil)
    /// How many tracks the last area held, more than listed past the cap; nil for a Trip.
    var areaTotal: Int?
    /// Whether the map was too far out to list anything at the last load.
    var zoomedOut = false
    /// The app is moving the camera itself, which the list doesn't follow.
    var appFlying = false
    var settleTask: Task<Void, Never>?
    weak var datesSheet: DatesViewController?

    // The sheet (MapViewController+Panel).
    let sheet = PanelSheetView()
    var tracksPanel: TracksPanel!
    var tripsPanel: TripsPanel!
    var libraryPanel: LibraryPanel!
    var plansPanel: PlansPanel!
    /// The account's plans, and the ones last drawn (MapViewController+Plans).
    lazy var plans = PlansController(api: flow.api, account: accountKey)
    var plansDrawn: [Plan] = []
    /// The Apple Health banner's button was tapped (HealthIntroduction).
    var onHealthAccess: (() -> Void)?
    /// The pinned plan's line was tapped: Plans opens over You, to come back to the map from.
    var onOpenPlans: (() -> Void)?
    /// Back on Plans.
    var onLeavePlans: (() -> Void)?
    /// The recordings waiting to be sent, beside Library's +; held here, since the tab bar counts
    /// them before the panel is built.
    var syncWaiting = 0 {
        didSet { libraryPanel?.setSyncWaiting(syncWaiting) }
    }
    /// The Sync tab's sheet, handed in by the tab bar, which owns the recordings it lists.
    var syncPanel: SyncPanel?
    /// The Sync tab's routes, simplified and banded once each (SyncLines.Shape), and what was
    /// last drawn of them.
    var syncShapes: [String: SyncLines.Shape] = [:]
    var syncDrawn: SyncLines.Drawn?
    var panelTab = PanelTab.tracks
    /// The list for the range or the open Trip, as the server last sent it.
    var tracks: [Track] = []
    var listLoading = false
    var listError: String?
    var listTask: Task<Void, Never>?
    /// The ids held Pending, and edits saved here not yet seen done (PendingDiff).
    var pendingIDs: Set<String> = []
    var awaiting: Set<String> = []
    var pendingTask: Task<Void, Never>?
    /// Download, the Tracks toolbar's (TrackDownload).
    lazy var downloads = TrackDownload(api: flow.api)
    /// Bumped whenever tracks change under the same query, so their tiles are fetched again.
    var tracksVersion = 0
    var editOpen = false {
        didSet {
            renderTopRow()
            if oldValue && !tourBlocked { onMapFreed?() }
        }
    }
    /// The focused track's pace bands (MapViewController+Bands).
    var bands = BandsState()
    /// Points of interest (MapViewController+Spots).
    var spots = SpotsState(categories: MapPreferences.spots())
    let spotViews = SpotViews()
    /// Fog's level menu and place popup (MapViewController+Fog).
    let fogViews = FogViews()
    /// The map image export (MapViewController+Export).
    let export = ExportState()
    /// The Private location editor (MapViewController+PrivateLocations).
    let privateLocations = PrivateLocationsState()
    /// Photos on the map (MapViewController+Photos).
    var photos = PhotosState()
    /// The Edit window while it's open, and the track it edits (MapViewController+RouteEdit).
    /// Set once the window is presented, so the Tracks sheet stays up while its tracks load and
    /// goes only once the Edit sheet takes its place (MapChrome.sheetShown).
    weak var editWindow: EditTrackViewController? {
        didSet { renderPanel() }
    }
    var routeEdit = RouteEditState()
    lazy var photoViews = PhotoViews(api: flow.api, format: { [unowned self] in self.format }, onOpen: { [weak self] in self?.openPhotos($0) })
    /// Capture of a place (CaptureController), which lives no longer than the map.
    lazy var capturing = CaptureController(api: flow.api, map: captureMap(), format: { [unowned self] in self.format })
    /// View on map's track, focused when the next list holds it.
    var focusWhenListed: String?
    /// The tab bar's Trips count: copies others sent, waiting.
    var onWaiting: ((Int) -> Void)?
    /// A Private location's change has reached every track.
    var onReprocessed: (() -> Void)?
    /// Whether a route edit's or a Private location's reprocess is being waited for.
    var reprocessing: Bool { !pendingIDs.isEmpty || !awaiting.isEmpty || privateLocations.refresh != nil }
    /// A row's Trip badge on the Tracks tab: the tab bar moves to Trips.
    var onWantsTrips: ((String) -> Void)?
    /// The empty map's Sync and Library's +: Sync in Library's place.
    var onWantsSync: (() -> Void)?
    /// A Library row's tap: the Tracks tab with that track focused on its day.
    var onOpenTrack: ((_ track: String, _ day: String) -> Void)?
    /// The user picked a mode on the toggle, which may earn Fog's first-time card (TourController).
    var onModePicked: ((MapMode) -> Void)?
    /// The first framing found whether the account has any track: the tour starts or is offered.
    var onHistoryKnown: ((Bool) -> Void)?
    /// The Edit window or the Private location editor gave the map back (tourBlocked).
    var onMapFreed: (() -> Void)?
    /// Whether the account has any track, as the first framing found; nil until then.
    var hasTracks: Bool?
    /// A recording runs (MapViewController+Recording).
    var recordingLive = false
    /// Whether the camera follows the recording on the Tracks tab (FollowRules), kept while another tab shows.
    var recordingFollowing = false
    /// Whether the camera has flown to the latest fix since it last followed; later fixes only pan.
    var recordingFollowed = false
    var lastRecordingPoints: [RecordedPoint] = []
    /// Counts the tour's camera moves, so a move's end only continues the latest (MapViewController+Tour).
    var tourMoves = 0

    var state = MapState()
    var pair: MapDocuments.Pair?
    /// The style last handed to MapLibre, which the next one is compared with.
    private var loaded: JSONValue?
    private var styleLoaded = false
    private var basemapLoaded = false
    private var basemapFailed = false
    private var basemapClock: Date?
    private var coverageTask: Task<Void, Never>?
    private var loadTask: Task<Void, Never>?
    /// The theme last loaded.
    private var loadedFlavor: String?
    /// Find my location was tapped and waits on the prompt or the first position.
    var locating = false

    /// The first framing happens once per sign-in, not on every return to the map.
    var framed = false
    /// The camera flew somewhere before the opening view ran, as to a plan opened without signal:
    /// that is the view, and openOnce only learns whether the account is empty.
    var flownFirst = false
    /// The opening view's read is out, and was asked for again meanwhile.
    var opening = false
    var openAgain = false
    /// How many more times a failed read for an empty map is made.
    var openRetriesLeft = 0
    var openRetry: Task<Void, Never>?
    /// Counts the camera's moves by the user or the app's fits, so an opening view's answer that
    /// lands after one leaves the camera where it went.
    var cameraMoves = 0
    /// The moves count when an open Trip held the opening view's move back.
    var openingHeldAt: Int?

    var format: PanelFormat { PanelFormat(account: account) }

    private var flavor: String { traitCollection.userInterfaceStyle == .dark ? "dark" : "light" }
    var accountKey: String { AccountKey.of(email: account.email, isDemo: account.isDemo) }

    init(flow: AppFlow, account: Account) {
        self.flow = flow
        self.account = account
        self.documents = MapDocuments(api: flow.api, account: AccountKey.of(email: account.email, isDemo: account.isDemo))
        super.init(nibName: nil, bundle: nil)
        MapPreferences.restore(into: &state)
        Spots.apply(categories: spots.categories, captured: [:], target: nil, to: &state)
        pickedMode = state.mode
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = UIColor(resource: .bg)
        // A page sheet over the map turns the screen's tint grey, which greys the checked fill of
        // the mode toggle and the rail; the checked state has to stay readable under it.
        view.tintAdjustmentMode = .normal
        mapView = MLNMapView(frame: view.bounds)
        mapView.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        mapView.delegate = self
        mapView.styleJSON = Self.emptyStyle
        mapView.setCenter(CLLocationCoordinate2D(latitude: 20, longitude: 0), zoomLevel: 1, animated: false)
        // MapLibre's mark and its credit at the bottom start, as on Android (placeAttribution).
        mapView.logoViewPosition = .bottomLeft
        mapView.attributionButtonPosition = .bottomLeft
        mapView.accessibilityIdentifier = "map"
        view.addSubview(mapView)
        layoutChrome()
        buildPanel()
        NotificationCenter.default.addObserver(forName: AppFlow.accountChanged, object: nil, queue: .main) { [weak self] note in
            let changed = note.userInfo?["account"] as? Account
            MainActor.assumeIsolated {
                guard let self, let account = changed else { return }
                self.account = account
                self.renderPanel()
            }
        }
        registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (self: Self, _) in
            // iOS flips the theme in the background for its snapshots; a real change there is caught
            // on the return (returned).
            guard UIApplication.shared.applicationState != .background else { return }
            self.load()
            self.exportLookChanged()
        }
        location.delegate = self
        // iOS calls no viewDidAppear as the app comes back to the front.
        NotificationCenter.default.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self, self.viewIfLoaded?.window != nil else { return }
                self.returned()
            }
        }
        load()
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        countSatelliteWait(onScreen: true)
        returned()
    }

    /// The map is back, from another tab, the background or Upload over it: what may have changed
    /// meanwhile is read again (apps/docs/SPEC.md FR-2.2, FR-2.3, FR-2.7, FR-2.8).
    func returned() {
        if loadedFlavor != flavor { load() }
        checkCoverage()
        loadCaptures()
        openOnce(asked: true)
        loadHistory()
        loadList()
        tripsPanel.reloadOpen()
        tripsPanel.refresh()
        refreshPlans()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        let guide = view.safeAreaLayoutGuide.layoutFrame
        // Open all the way, the sheet reaches the status bar, over the map's top row, as on Android
        // (apps/docs/SPEC.md FR-2.7).
        sheet.setRoom(container: guide.height)
        layersMenu.place()
        placesMenu.place()
        fogLevelMenu.place()
        // Its head's height is read from its own layout, which otherwise comes after this one.
        sheet.layoutIfNeeded()
        placeAttribution()
        layoutExport()
    }

    /// The rail turns before the layout that measures it for the sheet.
    override func viewWillTransition(to size: CGSize, with coordinator: any UIViewControllerTransitionCoordinator) {
        super.viewWillTransition(to: size, with: coordinator)
        rail.layOut(landscape: size.width > size.height)
    }

    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        coverageTask?.cancel()
        countSatelliteWait(onScreen: false)
        // A capture goes on across a tab switch, as on Android; leaving the map drops the Private
        // location editor's draft: iOS has no Back, and the Tracks tab is where it shows.
        closePrivateEditor()
        closeExport()
        dismissMenus()
    }

    // MARK: The documents

    /// The kept pair at once, then the server's: a theme or language change, or a new tile
    /// version, comes through here.
    private func load() {
        let flavor = flavor, language = AppLanguage.current
        loadedFlavor = flavor
        loadTask?.cancel()
        if let kept = documents.kept(flavor: flavor, language: language) { show(kept) }
        loadTask = Task {
            do {
                let fetched = try await documents.fetch(flavor: flavor, language: language)
                // An earlier theme's answer, landing late, would replace this one's.
                guard !Task.isCancelled else { return }
                show(fetched)
            } catch let error as APIError {
                if pair == nil, error != .outdated, !Task.isCancelled { mapFailed(Self.describe(MapChrome.loadFailure(error))) }
            } catch {}
        }
    }

    /// The documents or the style didn't load: where the app asked and what came back, in small
    /// print, and Try again (Android's reportFailure).
    private func mapFailed(_ what: String) {
        notice(.mapFailed, String(localized: "The map couldn't load."), detail: "\(flow.api.app.apiBaseURL.absoluteString) — \(what)",
               action: (String(localized: "Try again"), { [weak self] in
                   self?.hideNotice(.mapFailed)
                   self?.load()
               }))
    }

    private static func describe(_ failure: MapChrome.LoadFailure) -> String {
        switch failure {
        case .status(let status, let message): message.map { "\(status) \($0)" } ?? "HTTP \(status)"
        case .noAnswer: String(localized: "no answer", comment: "Map: the small print when the server didn't answer.")
        case .unreadable: String(localized: "an answer the app can't read", comment: "Map: the small print when the server's answer couldn't be read.")
        }
    }

    private func show(_ pair: MapDocuments.Pair) {
        self.pair = pair
        hideNotice(.mapFailed)
        render()
        if styleLoaded, let style = mapView.style {
            addBadgeImages(to: style)
            addPinImage(to: style)
        }
        updateRailMenus()
        renderInArea()
        countSatelliteWait(onScreen: viewIfLoaded?.window != nil)
        renderLevel()
    }

    /// The style for the current state: patched in place when only properties changed, else
    /// reloaded, which keeps the camera.
    func render() {
        guard let pair else { return }
        let next = MapStyle.compose(style: pair.style, document: SyncLines.adding(to: pair.layers), state: state, apiBase: flow.api.app.apiBaseURL)
        if let loaded, styleLoaded, let style = mapView.style, let changes = MapStyle.changes(from: loaded, to: next),
           MapPatcher.apply(changes, to: style) {
            self.loaded = next
            return
        }
        guard next != loaded, let json = String(data: next.data, encoding: .utf8) else { return }
        let basemapChanged = BasemapStatus.sourceChanged(from: loaded, to: next)
        loaded = next
        styleLoaded = false
        if basemapChanged { startBasemapClock() }
        mapView.styleJSON = json
    }

    /// A move the app's own fits didn't make: the user's.
    func mapView(_ mapView: MLNMapView, regionWillChangeWith reason: MLNCameraChangeReason, animated: Bool) {
        let gestures: MLNCameraChangeReason = [.gesturePan, .gesturePinch, .gestureRotate, .gestureZoomIn, .gestureZoomOut, .gestureOneFingerZoom, .gestureTilt]
        if !reason.isDisjoint(with: gestures) { cameraMoves += 1 }
        followGesture(reason)
    }

    func mapView(_ mapView: MLNMapView, regionDidChangeAnimated animated: Bool) {
        renderLevel()
        spots.area.cameraMoved()
        renderInArea()
        placeSpotPopup()
        placeFogPlace()
        regroupPhotos()
        cameraSettled()
    }

    func mapViewRegionIsChanging(_ mapView: MLNMapView) {
        renderLevel()
        placeSpotPopup()
        placeFogPlace()
        placePhotos()
        capturing.mapRotated()
    }

    func mapView(_ mapView: MLNMapView, didFinishLoading style: MLNStyle) {
        styleLoaded = true
        addBadgeImages(to: style)
        addPinImage(to: style)
        addGuide(to: style)
        addRouteEdit(to: style)
        addRecording(to: style)
        addPrivateLocations(to: style)
    }

    /// How far down the controls over the map reach: popups and the editors' framing stay below them.
    var chromeBottom: CGFloat {
        topRow.convert(topRow.bounds, to: view).maxY + DesignTokens.Space.s8
    }

    /// The tracks' lines a tap is asked about (TrackTap).
    var trackLayers: Set<String> { pair.map { TrackTap.layerIDs($0.layers) } ?? [] }

    // MARK: Modes and the Layers menu

    /// The mode picked on the Tracks tab, which state.mode shows there and comes back to after
    /// Trips (TabMode).
    var pickedMode = MapMode.normal

    /// The user's pick, shown at once on the Tracks tab.
    func pickMode(_ mode: MapMode) {
        pickedMode = mode
        MapPreferences.save(state, mode: pickedMode)
        applyTabMode()
    }

    /// The mode for the tab showing, and the toggle, which is only the Tracks tab's.
    func applyTabMode() {
        let onTracks = panelTab == .tracks
        // The editor is the Tracks tab's, in Normal.
        if !onTracks || pickedMode != .normal { closePrivateEditor() }
        let shown = TabMode.shown(picked: pickedMode, onTracksTab: onTracks)
        modes.select(pickedMode)
        renderTopRow()
        renderLevel()
        // The account's tracks step aside for the Sync tab's own lines, and their photos with them.
        var hidden = TabMode.hiddenGroups(syncing: panelTab == .sync, editingRoute: routeEdit.shape != nil)
        // The searched place's pin and the pinned plan stay out of an exported image.
        if exportOpen { hidden.formUnion([PlaceSearch.group, PlanLines.group]) }
        photoViews.markers.isHidden = panelTab == .sync
        if photoViews.markers.isHidden { photoViews.popup.close() }
        let asideChanged = hidden != state.hiddenGroups
        state.hiddenGroups = hidden
        guard shown != state.mode else {
            if asideChanged { render() }
            return
        }
        state.mode = shown
        renderLevel()
        render()
        checkCoverage()
        renderPanel()
        refreshPhotos(force: false)
    }

    // MARK: Framing

    /// The camera on box, clear of the controls over the map, at most maxZoom.
    func fit(_ box: [Double], animated: Bool, maxZoom: Double = MapFraming.maxZoom, completion: (() -> Void)? = nil) {
        // A move for the user, which ends following a recording.
        followEvent(.flown)
        let bounds = MLNCoordinateBounds(sw: CLLocationCoordinate2D(latitude: box[1], longitude: box[0]),
                                         ne: CLLocationCoordinate2D(latitude: box[3], longitude: box[2]))
        // The Edit sheet stands where the Tracks sheet was while it's up, and the tab bar covers
        // the map below the Tracks sheet.
        let safe = view.safeAreaInsets
        let covered = editWindow?.coveredHeight ?? ((sheet.isHidden ? 0 : sheet.restingHeight) + safe.bottom)
        let padding = fitPadding(top: safe.top + 120, covered: covered, side: 48, pad: 48)
        // One move, so the list knows when the app's flight is over (cameraSettled): a box that
        // would zoom in past maxZoom, a found address's point among them, gives way to the box
        // maxZoom shows about its centre. That box comes from the view's size, as MapLibre clamps
        // a point's zoom to its own deepest.
        let camera = mapView.cameraThatFitsCoordinateBounds(bounds, edgePadding: padding)
        let zoom = MLNZoomLevelForAltitude(camera.altitude, camera.pitch, camera.centerCoordinate.latitude, mapView.bounds.size)
        var target = bounds
        if zoom > maxZoom || (box[2] - box[0] < 1e-9 && box[3] - box[1] < 1e-9) {
            // The strip the fit fills: MapLibre adds its content inset to the padding.
            let inset = mapView.contentInset
            let width = mapView.bounds.width - padding.left - padding.right - inset.left - inset.right
            let height = mapView.bounds.height - padding.top - padding.bottom - inset.top - inset.bottom
            let cap = MapFraming.capBox(about: box, width: Double(width), height: Double(height), bearing: mapView.direction, maxZoom: maxZoom)
            target = MLNCoordinateBounds(sw: CLLocationCoordinate2D(latitude: cap[1], longitude: cap[0]),
                                         ne: CLLocationCoordinate2D(latitude: cap[3], longitude: cap[2]))
        }
        appFlying = true
        cameraMoves += 1
        if !framed { flownFirst = true }
        mapView.setVisibleCoordinateBounds(target, edgePadding: padding, animated: animated) { [weak self] in
            DispatchQueue.main.async {
                self?.appFlying = false
                completion?()
            }
        }
    }

    /// The edge padding for a fit under top and above covered, both from the map's edges, side and
    /// pad clear of the safe area: MapFraming's strip, never under the status bar or the notch.
    func fitPadding(top: CGFloat, covered: CGFloat, side: CGFloat, pad: Double) -> UIEdgeInsets {
        let safe = view.safeAreaInsets
        let fit = MapFraming.padding(height: Double(mapView.bounds.height - safe.top), top: Double(top - safe.top),
                                     coveredBelow: Double(covered), pad: pad)
        return cameraPadding(.init(top: Double(safe.top) + fit.top, left: Double(safe.left + side),
                                   bottom: fit.bottom, right: Double(safe.right + side)))
    }

    /// The edge padding to pass MapLibre for padding from the map's edges (MapFraming.lessInset).
    func cameraPadding(_ edges: MapFraming.Edges) -> UIEdgeInsets {
        let i = mapView.contentInset
        let p = MapFraming.lessInset(edges, inset: .init(top: i.top, left: i.left, bottom: i.bottom, right: i.right))
        return UIEdgeInsets(top: p.top, left: p.left, bottom: p.bottom, right: p.right)
    }

    // MARK: Find my location

    private func locate() {
        switch location.authorizationStatus {
        case .notDetermined:
            locating = true
            location.requestWhenInUseAuthorization()
        case .denied, .restricted: say(String(localized: "HoldMyTrack needs location access to show where you are. Turn it on in Settings."))
        default: followUser()
        }
    }

    /// iOS also calls this when the delegate is set, at every launch: only a tap's prompt follows.
    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        switch manager.authorizationStatus {
        case .authorizedWhenInUse, .authorizedAlways:
            // Capture's notice asks for precise location, which can come back from Settings.
            if manager.accuracyAuthorization == .fullAccuracy { hideNotice(.capture) }
            if locating { followUser() }
        case .denied, .restricted: locating = false
        default: break
        }
    }

    /// Flies to at least zoom 14 and follows the position until the map is panned. Before the
    /// first position the camera waits for it (didUpdate): following with none loses the zoom.
    private func followUser() {
        mapView.showsUserLocation = true
        guard mapView.userLocation?.location != nil else {
            locating = true
            return
        }
        locating = false
        cameraMoves += 1
        // Following sets its own zoom as it starts; zooming after keeps following.
        mapView.setUserTrackingMode(.follow, animated: true) { [weak self] in
            MainActor.assumeIsolated {
                guard let self, self.mapView.zoomLevel < 14 else { return }
                self.mapView.setZoomLevel(14, animated: true)
            }
        }
    }

    func mapView(_ mapView: MLNMapView, didUpdate userLocation: MLNUserLocation?) {
        if locating, location.authorizationStatus != .notDetermined, userLocation?.location != nil { followUser() }
    }

    // MARK: Coverage still updating

    /// Whether the account's tiles moved, checked on every return in every mode: the layers and the
    /// tracks are fetched again if so, or once the server is done redrawing. Fog says while it is
    /// (root docs/SPEC.md FR-4.2).
    func checkCoverage() {
        coverageTask?.cancel()
        if state.mode == .normal { hideNotice(.coverage) }
        coverageTask = Task {
            var wasRendering = false
            while !Task.isCancelled {
                guard let status = try? await flow.api.coverageStatus() else { return }
                if let explored = status.explored { fogViews.explored = explored }
                if status.rendering {
                    wasRendering = true
                    if state.mode != .normal { notice(.coverage, String(localized: "Your map is still being updated, so Fog may be incomplete for now. It'll refresh on its own.")) }
                    try? await Task.sleep(for: .seconds(5))
                    continue
                }
                hideNotice(.coverage)
                // With no document yet, the one on its way is the latest.
                guard let shown = pair?.layers.tileVersion, wasRendering || status.tileVersion != shown else { return }
                tracksVersion += 1
                updateTracksQuery()
                load()
                return
            }
        }
    }

    // MARK: The basemap's reachability

    /// Started by a style whose basemap source is new (BasemapStatus.sourceChanged).
    private func startBasemapClock() {
        basemapLoaded = false
        basemapFailed = false
        basemapClock = Date()
        hideNotice(.basemap)
        Task {
            try? await Task.sleep(for: .milliseconds(BasemapStatus.waitMs + 100))
            updateBasemapNotice()
        }
    }

    private func updateBasemapNotice() {
        let waited = basemapClock.map { Int(Date().timeIntervalSince($0) * 1000) } ?? 0
        switch BasemapStatus.of(loaded: basemapLoaded, failed: basemapFailed, waitedMs: waited) {
        case .unreachable: notice(.basemap, String(localized: "The map can't reach its tile server. Your network may be blocking it."))
        case .loaded, .loading: hideNotice(.basemap)
        }
    }

    /// The style's basemap source, whose tiles alone say whether the basemap is reachable: the
    /// map as a whole never finishes rendering while another source's tiles fail.

    /// Called off the main thread for every tile of every source: the basemap's and the
    /// imagery's arrivals and failures.
    nonisolated func mapView(_ mapView: MLNMapView, tileDidTriggerAction operation: MLNTileOperation, x: Int, y: Int, z: Int,
                             wrap: Int, overscaledZ: Int, sourceID: String) {
        guard sourceID == ExportStyle.basemapSource || sourceID == MapStyle.satelliteID else { return }
        let loaded: Bool
        switch operation {
        case .loadFromNetwork, .loadFromCache: loaded = true
        case .error: loaded = false
        default: return
        }
        Task { @MainActor [weak self] in
            guard let self else { return }
            if sourceID == MapStyle.satelliteID {
                self.chrome.satellite.tile(loaded: loaded)
            } else if loaded ? !self.basemapLoaded : !self.basemapFailed {
                if loaded { self.basemapLoaded = true } else { self.basemapFailed = true }
                self.updateBasemapNotice()
            }
        }
    }

    func mapViewDidFailLoadingMap(_ mapView: MLNMapView, withError error: Error) {
        mapFailed(error.localizedDescription)
    }

    // MARK: Notices

    enum Notice: Int { case mapFailed, basemap, satellite, coverage, empty, capped, capture, health }

    /// Shows kind's notice over the top row, or changes its words (MapNotices.show).
    func notice(_ kind: Notice, _ text: String, detail: String? = nil, action: (title: String, run: () -> Void)? = nil, onClose: (() -> Void)? = nil) {
        notices.show(kind.rawValue, text, detail: detail, actions: action.map { [MapNotices.Action(title: $0.title, id: "noticeAction", run: $0.run)] } ?? [], onClose: onClose)
    }

    /// Whether kind's notice is up.
    func noticeShown(_ kind: Notice) -> Bool { notices.shown(kind.rawValue) }

    func hideNotice(_ kind: Notice) {
        notices.hide(kind.rawValue)
    }

    // MARK: Layout

    /// The base map's credit, where MapChrome.credit puts it.
    private func placeAttribution() {
        let place = MapChrome.credit(sheetShown: !sheet.isHidden, collapsedSheet: Double(sheet.collapsedHeight), logoWidth: Double(mapView.logoView.bounds.width), gap: Double(DesignTokens.Space.s8), space: Double(DesignTokens.Space.s4))
        mapView.logoViewMargins = CGPoint(x: place.logoX, y: place.lift)
        mapView.attributionButtonMargins = CGPoint(x: place.buttonX, y: place.lift)
    }

    private func layoutChrome() {
        // A tap on Fog while it's on opens its level menu and changes nothing else, so Fog's
        // first-time card, which says to pick a level, stays up.
        modes.onPick = { [weak self] mode in
            guard let self else { return }
            if MapChrome.fogMenuOnTap(tapped: mode, current: self.state.mode) { return self.fogLevelMenu.toggle() }
            self.pickMode(mode)
            self.onModePicked?(mode)
        }
        modes.select(state.mode)
        recordingCard.onStop = { [weak self] in self?.onStopAsked?() }

        locateButton.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            if FollowRules.locateIsToggle(recording: self.recordingLive, onTracksTab: self.panelTab == .tracks) { return self.followEvent(.locate) }
            self.locate()
        }, for: .primaryActionTriggered)
        layersButton.addAction(UIAction { [weak self] _ in self?.layersMenu.open() }, for: .primaryActionTriggered)
        placesButton.addAction(UIAction { [weak self] _ in self?.placesMenu.open() }, for: .primaryActionTriggered)
        updateRailMenus()

        // Room after the toggle, or the row's while it's empty.
        modesSpacer.isUserInteractionEnabled = false
        // The place search first, as on Android and the web.
        setUpPlaceSearch()
        for v in [search.item, modes, modesSpacer] { modesRow.addArrangedSubview(v) }
        modesRow.alignment = .center
        modesRow.spacing = DesignTokens.Space.s8
        let inArea = PassThroughStackView(arrangedSubviews: [spotViews.inArea])
        inArea.axis = .vertical
        inArea.alignment = .center
        spotViews.inArea.addAction(UIAction { [weak self] _ in self?.loadInArea() }, for: .primaryActionTriggered)
        spotViews.popup.onCapture = { [weak self] spot in
            self?.closeFogPlace()
            self?.capturing.start(spot)
        }
        // The toggle, the recording's status and Show in this area at the start, the rail at the end.
        let start = PassThroughStackView(arrangedSubviews: [modesRow, recordingCard, inArea])
        start.axis = .vertical
        start.spacing = DesignTokens.Space.s8
        rail.layOut(landscape: view.bounds.width > view.bounds.height)
        // The start takes the row's room; the rail keeps to its buttons.
        for v in [start, rail.view] { topRow.addArrangedSubview(v) }
        topRow.spacing = DesignTokens.Space.s8
        topRow.alignment = .top
        for v in [topRow, capturing.banner] { chromeColumn.addArrangedSubview(v) }
        chromeColumn.axis = .vertical
        chromeColumn.spacing = DesignTokens.Space.s8
        let column = chromeColumn

        // Over the map and under its controls: the photo markers, then the popups.
        photoViews.markers.frame = view.bounds
        photoViews.markers.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.insertSubview(photoViews.markers, aboveSubview: mapView)
        view.insertSubview(spotViews.popup, aboveSubview: photoViews.markers)
        bindPhotos()
        // The notices over the top row, full width.
        for v in [column, notices, sheet] {
            v.translatesAutoresizingMaskIntoConstraints = false
            view.addSubview(v)
        }
        setUpFogControl()
        setUpExport()
        renderTopRow()
        bindPrivateEditor()
        // Over the sheet: opened low on the map, the photo popup runs past the sheet's edge.
        view.addSubview(photoViews.popup)
        let guide = view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            column.topAnchor.constraint(equalTo: guide.topAnchor, constant: DesignTokens.Space.s8),
            column.leadingAnchor.constraint(equalTo: guide.leadingAnchor, constant: DesignTokens.Space.s12),
            column.trailingAnchor.constraint(equalTo: guide.trailingAnchor, constant: -DesignTokens.Space.s12),
            notices.topAnchor.constraint(equalTo: column.topAnchor),
            notices.leadingAnchor.constraint(equalTo: column.leadingAnchor),
            notices.trailingAnchor.constraint(equalTo: column.trailingAnchor),
            // Edge to edge, as Android's: in landscape the sheet runs under the notch's side
            // margin, and its content keeps clear of it.
            sheet.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            sheet.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            sheet.bottomAnchor.constraint(equalTo: guide.bottomAnchor),
        ])
        // The head can grow after this view's own layout, as Tracks' line arrives.
        sheet.onChange = { [weak self] in self?.placeAttribution() }
        sheet.leastContent = { [weak self] in self.map { $0.panelTab == .tracks ? $0.tracksPanel.leastHeight : 0 } ?? 0 }
    }

    /// What the map shows before the documents arrive: the background alone.
    static let emptyStyle = ##"{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#e8e4da"}}]}"##
}

/// Whether this phone closed the empty map notice for an account (AccountKey), which then stays
/// down for it.
@MainActor
enum EmptyNoticeDismissal {
    private static let defaults = UserDefaults.standard

    private static func key(_ account: String) -> String { "map.emptyNoticeClosed.\(account)" }

    static func closed(account: String) -> Bool { defaults.bool(forKey: key(account)) }

    static func close(account: String) { defaults.set(true, forKey: key(account)) }

    static func forget(account: String) { defaults.removeObject(forKey: key(account)) }
}

/// The Layers menu, kept on the phone rather than the account (apps/docs/SPEC.md FR-2.2):
/// all off but Roads and Show layers until changed. The mode lasts the app session, through a
/// theme or language change.
@MainActor
enum MapPreferences {
    private static let defaults = UserDefaults.standard
    private static var mode = MapMode.normal
    /// The Fog level locked, for the app session.
    private static var fogLevel: String?

    static func restore(into state: inout MapState) {
        state.mode = mode
        state.fogLevel = fogLevel
        state.satellite = defaults.bool(forKey: "map.satellite")
        state.roads = defaults.object(forKey: "map.roads") as? Bool ?? true
        state.showLayers = defaults.object(forKey: "map.showLayers") as? Bool ?? true
        state.showPlaces = defaults.object(forKey: "map.showPlaces") as? Bool ?? true
        state.toggles = defaults.dictionary(forKey: "map.toggles") as? [String: Bool] ?? [:]
    }

    /// mode is the Tracks tab's pick, which the map may not be showing on another tab.
    static func save(_ state: MapState, mode picked: MapMode) {
        mode = picked
        fogLevel = state.fogLevel
        defaults.set(state.satellite, forKey: "map.satellite")
        defaults.set(state.roads, forKey: "map.roads")
        defaults.set(state.showLayers, forKey: "map.showLayers")
        defaults.set(state.showPlaces, forKey: "map.showPlaces")
        defaults.set(state.toggles.filter { $0.key != Spots.group }, forKey: "map.toggles")
    }

    /// The places picked, every one off until ticked.
    static func spots() -> [SpotCategory] {
        let saved = Set(defaults.stringArray(forKey: "map.spots") ?? [])
        return SpotCategory.allCases.filter { saved.contains($0.rawValue) }
    }

    static func saveSpots(_ categories: [SpotCategory]) {
        defaults.set(categories.map(\.rawValue), forKey: "map.spots")
    }
}
