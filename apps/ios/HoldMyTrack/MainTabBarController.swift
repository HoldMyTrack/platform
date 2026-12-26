import HoldMyTrackCore
import SafariServices
import UIKit

/// The signed-in app: Tracks, Trips, the record button, Sync and You
/// (apps/docs/SPEC.md FR-2.9), each tab keeping its state across a switch. Tracks, Trips
/// and Sync are one map screen with its sheet on that tab (MapHostViewController); Sync's sits in
/// a navigation controller whose bar stays hidden, and Upload opens as a sheet over it. Trips counts
/// copies waiting to be answered. The record button sits
/// over an empty middle item, with the recording's status above it (RecordingController). The
/// tour runs over all of it (TourController).
final class MainTabBarController: UITabBarController, UITabBarControllerDelegate, UINavigationControllerDelegate, TourHost {
    let map: MapViewController
    private let account: Account
    private unowned let flow: AppFlow
    private lazy var tour = TourController(host: self)
    private let recorder: RecordingController
    /// The recordings on the phone and their sending, followed on every tab.
    private let recordings: RecordingsSync
    /// What finished for the account: You's badge and list, and the pop-ups.
    private let notifications: Notifications
    private let popUps: NotificationPopUpsView
    private let recordButton = RecordButton()
    /// The bar's surface down to the screen's edge: in landscape UIKit lifts the bar above the
    /// home indicator, and the map would show in the gap.
    private let barFloor = UIView()
    /// Whether the leftover check has run for this screen, once on its first appearance.
    private var leftoverChecked = false
    /// The Live Activity's Stop question while it's up, taken down when the recording ends otherwise.
    private weak var stopAlert: UIAlertController?
    /// The question about a leftover while it's up.
    private weak var leftoverAlert: UIAlertController?
    /// The middle item under the record button, never selected.
    private let gap = UIViewController()

    init(flow: AppFlow, account: Account) {
        let map = MapViewController(flow: flow, account: account)
        self.map = map
        self.account = account
        recorder = RecordingController(account: AccountKey.of(email: account.email, isDemo: account.isDemo))
        recordings = RecordingsSync(api: flow.api, account: AccountKey.of(email: account.email, isDemo: account.isDemo), emailVerified: account.emailVerified, isDemo: account.isDemo)
        notifications = Notifications(api: flow.api, offered: !account.isDemo && account.emailVerified) { [weak map, recordings] in
            Uploads.shared.busy || recordings.busy || map?.syncPanel?.workouts.busy == true || map?.reprocessing == true
        }
        popUps = NotificationPopUpsView(store: notifications)
        self.flow = flow
        super.init(nibName: nil, bundle: nil)
        delegate = self
        let mapHost = MapHostViewController(map: map, tab: .tracks)
        mapHost.tabBarItem = UITabBarItem(title: String(localized: "Tracks"), image: UIImage(resource: .map), tag: 0)
        mapHost.tabBarItem.accessibilityIdentifier = "tabTracks"
        let trips = MapHostViewController(map: map, tab: .trips)
        trips.tabBarItem = UITabBarItem(title: String(localized: "Trips"), image: UIImage(resource: .bookOpen), tag: 1)
        trips.tabBarItem.accessibilityIdentifier = "tabTrips"
        let syncPanel = SyncPanel(recordings: recordings, api: flow.api, account: account, host: map)
        map.syncPanel = syncPanel
        // Library, with Sync opened from its head in its place (apps/docs/SPEC.md FR-4.1).
        let libraryHost = MapHostViewController(map: map, tab: .library)
        let sync = UINavigationController(rootViewController: libraryHost)
        sync.setNavigationBarHidden(true, animated: false)
        sync.tabBarItem = UITabBarItem(title: String(localized: "library.title", defaultValue: "Library", comment: "Library: the tab's title."), image: UIImage(resource: .library), tag: 2)
        let home = YouViewController(flow: flow, account: account, notifications: notifications)
        let you = UINavigationController(rootViewController: home)
        you.navigationBar.prefersLargeTitles = false
        you.setNavigationBarHidden(true, animated: false)
        you.delegate = self
        you.tabBarItem = UITabBarItem(title: String(localized: "You"), image: UIImage(resource: .user), tag: 3)
        you.tabBarItem.accessibilityIdentifier = "tabYou"
        gap.tabBarItem = UITabBarItem(title: nil, image: nil, tag: 4)
        gap.tabBarItem.isEnabled = false
        viewControllers = [mapHost, trips, gap, sync, you]
        tabBar.tintColor = UIColor(resource: .accent)
        tabBar.backgroundColor = UIColor(resource: .surface)
        sync.tabBarItem.accessibilityIdentifier = "tabLibrary"
        sync.delegate = self
        syncPanel.onEvent = { [weak self, weak map, weak libraryHost] event in
            guard let self else { return }
            switch event {
            case .library: libraryHost?.switchTo(.library)
            case .upload: self.presentUpload()
            case .healthAccess: self.presentHealthAccess()
            case .lines(let tracks, let highlight):
                map?.drawSyncLines(tracks, highlight: highlight)
            case .frame(let box):
                map?.fit(box, animated: true)
            case .openOnMap(let track):
                guard let map, let mapHost = self.viewControllers?.first, let day = track.day(accountZone: self.account.timezone) else { return }
                self.selectedViewController = mapHost
                map.viewOnMap(track: track.trackID, day: day)
            case .say(let text):
                map?.say(text)
            case .hid(let text, let undo):
                map?.say(text, action: (String(localized: "sync.undo", defaultValue: "Undo", comment: "Sync: put a hidden row back, or hide it again."), undo))
            }
        }
        home.onNotifications = { [weak self] in self?.openNotifications(animated: true) }
        home.onPlans = { [weak self] in self?.openPlans(fromMap: false) }
        map.onOpenPlans = { [weak self] in self?.openPlans(fromMap: true) }
        map.onHealthAccess = { [weak self] in self?.presentHealthAccess() }
        tour.onChange = { [weak self] in
            guard let self else { return }
            HealthIntroduction.update(self.map, account: self.account, tourUp: self.tour.up)
        }
        map.onLeavePlans = { [weak self] in self?.leavePlans() }
        home.onTour = { [weak self] in self?.tour.request() }
        home.tileVersion = { [weak map] in map?.pair?.layers.tileVersion ?? "" }
        map.onHistoryKnown = { [weak self] any in self?.tour.historyKnown(any) }
        map.onModePicked = { [weak self] mode in self?.tour.notice(.mode(mode)) }
        map.onMapFreed = { [weak self] in self?.tour.mapFreed() }
        map.onWaiting = { [weak self, weak trips] count in
            let badge = count > 0 ? "\(count)" : nil
            guard let trips, trips.tabBarItem.badgeValue != badge else { return }
            trips.tabBarItem.badgeValue = badge
            // Answering a copy marks its notification read.
            self?.notifications.refresh()
        }
        map.onReprocessed = { [weak self] in self?.notifications.refresh() }
        // The server may have announced the batch it was told had ended.
        NotificationCenter.default.addObserver(forName: SendBatch.ended, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.notifications.refresh() }
        }
        NotificationCenter.default.addObserver(forName: Notifications.changed, object: notifications, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.renderNotifications() }
        }
        NotificationCenter.default.addObserver(forName: RecordingsSync.changed, object: recordings, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.countWaiting() }
        }
        countWaiting()
        NotificationCenter.default.addObserver(forName: Uploads.landed, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.map.importLanded() }
        }
        map.onWantsSync = { [weak self] in self?.openSync() }
        map.onOpenTrack = { [weak self, weak map] track, day in
            guard let self, let map, let mapHost = self.viewControllers?.first else { return }
            self.selectedViewController = mapHost
            map.viewOnMap(track: track, day: day)
        }
        map.onWantsTrips = { [weak self, weak trips] id in
            guard let self, let trips else { return }
            trips.pendingTrip = id
            self.selectedViewController = trips
        }
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    override func viewDidLoad() {
        super.viewDidLoad()
        setUpRecording()
        setUpPopUps()
        NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.notifications.pause() }
        }
        NotificationCenter.default.addObserver(forName: RecordingResume.asked, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.checkLeftover() }
        }
        NotificationCenter.default.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self, self.viewIfLoaded?.window != nil else { return }
                self.notifications.start()
                self.recordings.send()
                // Copies of Trips may have been sent while the app was away: the map counts them
                // itself while it shows (returned).
                if self.map.isViewLoaded, self.map.view.window == nil { self.map.tripsPanel.refreshCount() }
            }
        }
    }

    /// The You tab's badge (NotificationRules.badge); a Trip copy that came moves Trips' too.
    private func renderNotifications() {
        let item = viewControllers?.last?.tabBarItem
        item?.badgeValue = notifications.badge?.text
        item?.badgeColor = notifications.badge?.failed == true ? UIColor(resource: .danger) : UIColor(resource: .accent)
        item?.accessibilityValue = notifications.spokenBadge
        let copies = (notifications.rows ?? []).filter { $0.target?.screen == .trips }.map(\.announcedAt)
        if copies != tripCopiesSeen {
            tripCopiesSeen = copies
            if map.isViewLoaded { map.tripsPanel.refreshCount() }
        }
    }

    /// The Trip copies Trips' badge was last read for, by when each was announced.
    private var tripCopiesSeen: [String] = []

    private var youNav: UINavigationController? { viewControllers?.last as? UINavigationController }

    private func openNotifications(animated: Bool) {
        youNav?.pushViewController(NotificationsViewController(store: notifications) { [weak self] in self?.open($0) }, animated: animated)
    }

    /// Plans over You; fromMap, by the pinned plan's line, straight there, to go back to the map.
    private func openPlans(fromMap: Bool) {
        guard let nav = youNav else { return }
        let host = MapHostViewController(map: map, tab: .plans)
        host.fromMap = fromMap
        if fromMap { nav.popToRootViewController(animated: false) }
        nav.pushViewController(host, animated: !fromMap)
        selectedViewController = nav
    }

    /// A switch made in code; the user's own tap on the bar comes through didSelect instead.
    override var selectedViewController: UIViewController? {
        didSet { endPlansFromMap() }
    }

    /// Plans opened from the map was a look aside from it: another tab ends it, or You would open
    /// on it next time. A page pushed over it stays.
    private func endPlansFromMap() {
        guard let nav = youNav, selectedViewController !== nav else { return }
        let kept = nav.viewControllers.filter { ($0 as? MapHostViewController)?.fromMap != true }
        if kept.count != nav.viewControllers.count { nav.setViewControllers(kept, animated: false) }
    }

    private var plansHost: MapHostViewController? { youNav?.topViewController as? MapHostViewController }

    /// Back on Plans (PlanRules.back). The map moves out before You shows without Plans.
    private func leavePlans() {
        guard let nav = youNav, let host = plansHost else { return }
        switch PlanRules.back(fromMap: host.fromMap) {
        case .you: nav.popToRootViewController(animated: true)
        case .map: selectedViewController = viewControllers?.first
        }
    }

    /// Opens what a notification is about.
    private func open(_ screen: NotificationRules.Screen) {
        switch screen {
        case .track(let id, let day): map.onOpenTrack?(id, day)
        case .library:
            guard let nav = libraryNav else { return }
            // Over the tab already showing, nothing else closes it.
            map.closePlaceSearch(returnsFocus: false)
            nav.popToRootViewController(animated: false)
            libraryHost?.switchTo(.library)
            selectedViewController = nav
            map.libraryPanel.showRecentlyAdded()
        case .trips:
            map.closePlaceSearch(returnsFocus: false)
            selectedViewController = viewControllers?[1]
            // Already the tab showing, it read nothing.
            if map.isViewLoaded { map.tripsPanel.refresh() }
        case .privacy: pushOnYou(PrivacyViewController(flow: flow, account: account))
        case .dataDownload: pushOnYou(DataExportViewController(api: flow.api, email: account.email))
        case .page(let path):
            guard let url = URL(string: path, relativeTo: flow.api.app.apiBaseURL)?.absoluteURL else { return }
            present(SFSafariViewController(url: url), animated: true)
        }
    }

    /// controller over the You tab's list, or over You when the list isn't open, in place of one of
    /// its kind on top. Pushed before the tab shows, or the list under it would count as opened.
    private func pushOnYou(_ controller: UIViewController) {
        guard let nav = youNav else { return }
        if let top = nav.topViewController, type(of: top) == type(of: controller) {
            nav.setViewControllers(nav.viewControllers.dropLast() + [controller], animated: false)
        } else {
            nav.pushViewController(controller, animated: selectedViewController === nav)
        }
        selectedViewController = nav
    }

    /// Over the bar and clear of the record button, under the status the recording shows there;
    /// hidden with the bar while an editor has the map.
    private func setUpPopUps() {
        view.insertSubview(popUps, belowSubview: recordButton)
        popUps.inSight = { [weak self] in
            guard let self else { return false }
            return !self.popUps.isHidden && self.presentedViewController == nil && self.view.window != nil && UIApplication.shared.applicationState == .active
                && self.view.keyboardLayoutGuide.layoutFrame.minY >= self.popUps.frame.maxY
        }
        popUps.onTap = { [weak self] n, screen in
            guard let self else { return }
            switch NotificationRules.tap(.popUp, items: n.items.count, opens: screen != nil) {
            case .list:
                self.notifications.expand(n.id)
                self.selectedViewController = self.youNav
                self.youNav?.popToRootViewController(animated: false)
                self.openNotifications(animated: false)
            case .open: if let screen { self.open(screen) }
            case .expand, .none: break
            }
        }
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        if !leftoverChecked {
            leftoverChecked = true
            checkLeftover()
        }
        notifications.start()
        recordings.send()
    }

    /// What a crash or a swipe left: resumed for the notification's tap, else asked about. A
    /// resume takes down the question about the same recording.
    private func checkLeftover() {
        recorder.checkLeftover(resumeAsked: RecordingResume.take())
        if recorder.state != .idle, let alert = leftoverAlert {
            alert.presentingViewController?.dismiss(animated: true)
            leftoverAlert = nil
        }
    }

    /// Over whatever is already presented, such as the Update screen or an opened file's Upload,
    /// which would otherwise keep the question from showing.
    private func presentOnTop(_ alert: UIAlertController) {
        var top: UIViewController = self
        while let presented = top.presentedViewController, !presented.isBeingDismissed { top = presented }
        top.present(alert, animated: true)
    }

    private func askAboutLeftover(_ left: RecordingJournal.Leftover) {
        guard recorder.isCurrent(left) else { return }
        if let mapHost = viewControllers?.first { selectedViewController = mapHost }
        let format = PanelFormat(account: account)
        let message = String(localized: "recording.leftoverMessage", defaultValue: "HoldMyTrack was closed while recording. \(RecordingStatus.clock(left.moving)) · \(format.distance(left.meters)) was recorded before it stopped.", comment: "The prompt about a recording the app was closed in: its moving time and distance.")
        let alert = UIAlertController(title: String(localized: "recording.leftoverTitle", defaultValue: "Unfinished recording", comment: "The prompt about a recording the app was closed in."), message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: String(localized: "recording.resume", defaultValue: "Resume", comment: "An unfinished recording: go on recording it."), style: .default) { [weak self] _ in
            // A place search open under the question would hide the recording's status.
            self?.showMap()
            self?.recorder.resume(left)
        })
        alert.addAction(UIAlertAction(title: String(localized: "recording.save", defaultValue: "Save", comment: "An unfinished recording: keep it as Stop would."), style: .default) { [weak self] _ in
            guard let self, self.recorder.isCurrent(left) else { return }
            // Saved, it opens for naming as a Stop's does.
            if let saved = self.recorder.save(left) {
                self.recordings.recorded()
                self.openRecording(saved)
            } else {
                self.map.say(String(localized: "recording.tooShort", defaultValue: "Too short — not saved.", comment: "Recording: Stop on less than a minute or two points."))
            }
        })
        alert.addAction(UIAlertAction(title: String(localized: "recording.discard", defaultValue: "Discard", comment: "An unfinished recording: delete it."), style: .destructive) { [weak self] _ in
            self?.confirmDiscard(left)
        })
        leftoverAlert = alert
        presentOnTop(alert)
    }

    /// Discard asks first: the copy on the phone is the only one.
    private func confirmDiscard(_ left: RecordingJournal.Leftover) {
        let alert = UIAlertController(title: String(localized: "recording.discardTitle", defaultValue: "Discard this recording?", comment: "Discarding an unfinished recording: the question."),
                                      message: String(localized: "recording.discardMessage", defaultValue: "The track will be deleted from this device. This can't be undone.", comment: "Discarding an unfinished recording: why it asks."),
                                      preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: String(localized: "Cancel"), style: .cancel) { [weak self] _ in self?.askAboutLeftover(left) })
        alert.addAction(UIAlertAction(title: String(localized: "recording.discard", defaultValue: "Discard", comment: "An unfinished recording: delete it."), style: .destructive) { [weak self] _ in
            self?.recorder.discard(left)
        })
        leftoverAlert = alert
        presentOnTop(alert)
    }

    // MARK: Recording

    private func setUpRecording() {
        view.addSubview(recordButton)
        recordButton.onTap = { [weak self] in
            guard let self else { return }
            if RecordingStatus.showsMap(stopping: false, state: self.recorder.state) {
                self.showMap()
            } else {
                self.map.closePlaceSearch(returnsFocus: false)
            }
            let pauses = self.recorder.state == .recording
            self.recorder.tap()
            // A tap is the obvious guess at stop.
            if pauses { self.say(String(localized: "record.holdToStop", defaultValue: "Hold to stop recording", comment: "Recording: said on a pause, since a tap is the obvious guess at stop.")) }
        }
        recordButton.onStop = { [weak self] in
            guard let self else { return }
            if RecordingStatus.showsMap(stopping: true, state: self.recorder.state) { self.showMap() }
            self.recorder.stop()
        }
        // The hold's countdown shows in the status too, where the finger can't hide it.
        recordButton.onHolding = { [weak self] holding in
            if holding { self?.map.closePlaceSearch(returnsFocus: false) }
            self?.map.showRecordingHold(holding ? Recording.holdToStop - RecordButton.holdDelay : nil)
        }
        map.onStopAsked = { [weak self] in self?.askToStop() }
        // An editor or the export over the map has the screen: no tab or recording starts under it.
        map.onBottomBar = { [weak self] shown in
            self?.tabBar.isHidden = !shown
            self?.view.setNeedsLayout()
            self?.recordButton.isHidden = !shown
            self?.popUps.isHidden = !shown
        }
        recorder.format = PanelFormat(account: account)
        recorder.onChange = { [weak self] in self?.renderRecording() }
        recorder.onTick = { [weak self] in self?.renderRecordingStatus() }
        recorder.onMessage = { [weak self] text in self?.map.say(text) }
        recorder.onRefused = { [weak self] in self?.offerLocationSettings() }
        recorder.onLeftover = { [weak self] left in self?.askAboutLeftover(left) }
        // Stop opens the new recording on the Save screen; it counts as waiting at once, whether
        // the Save screen saves it or is cancelled.
        recorder.onSaved = { [weak self] track in
            self?.recordings.recorded()
            self?.openRecording(track)
        }
        recordings.onLanded = { [weak self] in self?.map.recordingLanded() }
        map.syncPanel?.workouts.onLanded = { [weak self] in self?.map.recordingLanded() }
        recordings.onFailed = { [weak self] in
            guard let self else { return }
            self.map.say(String(localized: "sync.failed", defaultValue: "A recording couldn't be added: something went wrong on our side. It's back on the Sync tab to try again.",
                                comment: "Sync: a sent recording's ingest failed."))
            self.notifications.refresh()
        }
    }

    /// The button over the middle item, by frame: the tab bar isn't in a hierarchy the
    /// controller's view can constrain to, and moves with its own layout.
    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        let bar = tabBar.convert(tabBar.bounds, to: view)
        let items = bar.height - tabBar.safeAreaInsets.bottom
        if let holder = tabBar.superview {
            if barFloor.superview !== holder {
                barFloor.backgroundColor = UIColor(resource: .surface)
                barFloor.isUserInteractionEnabled = false
                holder.insertSubview(barFloor, belowSubview: tabBar)
            }
            let edge = tabBar.frame
            barFloor.frame = CGRect(x: edge.minX, y: edge.maxY, width: edge.width, height: max(0, holder.bounds.maxY - edge.maxY))
            // Only under a bar in view: hidden, or slid off the screen, it leaves no strip.
            barFloor.isHidden = tabBar.isHidden || edge.minY >= holder.bounds.maxY
        }
        clearBar(bar)
        let side = RecordButton.side
        recordButton.frame = CGRect(x: bar.midX - side / 2, y: bar.minY + items / 2 - side / 2, width: side, height: side)
        layoutPopUps(above: min(bar.minY, recordButton.frame.minY))
    }

    /// Ends every tab's safe area at the bar's top: in landscape UIKit lifts the bar over the home
    /// indicator but leaves the safe area as if it hadn't, and the sheet's last line went under it.
    private func clearBar(_ bar: CGRect) {
        guard let shown = selectedViewController, shown.isViewLoaded, shown.view.window != nil else { return }
        let atBottom = !tabBar.isHidden && bar.minY < view.bounds.maxY && bar.midY > view.bounds.midY
        let own = shown.view.safeAreaInsets.bottom - shown.additionalSafeAreaInsets.bottom
        let short = atBottom ? max(0, view.bounds.maxY - bar.minY - own) : 0
        for tab in viewControllers ?? [] where abs(tab.additionalSafeAreaInsets.bottom - short) > 0.5 {
            tab.additionalSafeAreaInsets.bottom = short
        }
    }

    private func layoutPopUps(above top: CGFloat) {
        let pad = DesignTokens.Space.s12
        let width = view.bounds.width - view.safeAreaInsets.left - view.safeAreaInsets.right - 2 * pad
        let height = popUps.systemLayoutSizeFitting(CGSize(width: width, height: 0), withHorizontalFittingPriority: .required, verticalFittingPriority: .fittingSizeLevel).height
        popUps.frame = CGRect(x: view.safeAreaInsets.left + pad, y: top - DesignTokens.Space.s8 - height, width: width, height: height)
        Toast.clear(popUps)
    }

    /// The recording's state or fixes changed: the button, the status and the map.
    private func renderRecording() {
        recordButton.recordingState = recorder.state
        if recorder.state == .idle, let alert = stopAlert {
            alert.presentingViewController?.dismiss(animated: true)
            stopAlert = nil
        }
        renderRecordingStatus()
        map.showRecording(active: recorder.state != .idle, points: recorder.recording.points)
    }

    /// The status over the map alone, every second of the clock.
    private func renderRecordingStatus() {
        guard let status = recorder.status(format: PanelFormat(account: account), at: Date()) else { return }
        map.showRecordingStatus(clock: status.clock, detail: status.detail, paused: status.paused)
    }

    private func say(_ text: String) {
        Toast.show(text, over: view, above: tabBar)
    }

    /// The Tracks tab, where the recording is drawn and its outcome said, with no place search over
    /// its status.
    private func showMap() {
        map.closePlaceSearch(returnsFocus: false)
        guard let mapHost = viewControllers?.first, selectedViewController !== mapHost else { return }
        selectedViewController = mapHost
    }

    /// The status's Stop over the map, or the Live Activity's: it asks first, since a tap in
    /// either is easy to make by mistake.
    func askToStop() {
        // One question at a time: a second tap on the Lock Screen's Stop finds it up.
        guard recorder.state != .idle, stopAlert == nil else { return }
        showMap()
        let left = recorder.recording
        let format = PanelFormat(account: account)
        let message = String(localized: "recording.stopMessage", defaultValue: "\(RecordingStatus.clock(left.moving(at: Date()))) · \(format.distance(left.meters)) recorded so far.", comment: "Stopping from the Live Activity: the moving time and distance so far.")
        let alert = UIAlertController(title: String(localized: "recording.stopTitle", defaultValue: "Stop recording?", comment: "Stopping from the Live Activity: the question."), message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: String(localized: "recording.keep", defaultValue: "Keep recording", comment: "Stopping from the Live Activity: don't."), style: .cancel))
        alert.addAction(UIAlertAction(title: String(localized: "activity.stop", defaultValue: "Stop", comment: "The recording's Live Activity: stop, which opens the app to ask first."), style: .destructive) { [weak self] _ in
            self?.recorder.stop()
        })
        stopAlert = alert
        presentOnTop(alert)
    }

    /// The signed-in screen is going: a sign-out or an ended session keeps the recording as a
    /// Stop would, and a deleted account's is dropped with everything else it had.
    func endRecording(save: Bool) {
        recorder.end(save: save)
        recordings.stop()
        notifications.stop()
        // A capture outlasts a tab switch, never the session: its save would go to the next account.
        if map.isViewLoaded { map.capturing.stop() }
    }

    /// The Save screen over whatever shows, as Android opens it the moment a recording stops.
    private func openRecording(_ track: RecordedTrack) {
        let editor = RecordingEditViewController(track: track, account: account, recordings: recordings, api: flow.api, justStopped: true)
        editor.onSaved = { [weak self] in
            guard let self else { return }
            self.map.say(self.account.isDemo
                ? String(localized: "recording.savedDemo", defaultValue: "Recording saved on this phone. The demo account can't add it to the map.", comment: "Recording: saved from the Save screen by the demo account.")
                : String(localized: "recording.savedSending", defaultValue: "Recording saved. It's on its way to your map.", comment: "Recording: saved from the Save screen."))
        }
        presentWhenFree(UINavigationController(rootViewController: editor))
    }

    /// controller over whatever is presented; when an alert is still closing, such as Stop's
    /// question, once it has gone, since iOS refuses a presentation during another's dismissal.
    private func presentWhenFree(_ controller: UIViewController) {
        whenFree { top in top.present(controller, animated: true) }
    }

    /// action with the top-most presented controller, once nothing is being dismissed.
    private func whenFree(_ action: @escaping (UIViewController) -> Void) {
        var top: UIViewController = self
        while let presented = top.presentedViewController {
            if presented.isBeingDismissed {
                let again: () -> Void = { [weak self] in self?.whenFree(action) }
                if presented.transitionCoordinator?.animate(alongsideTransition: nil, completion: { _ in again() }) != true {
                    DispatchQueue.main.async(execute: again)
                }
                return
            }
            top = presented
        }
        action(top)
    }

    /// The You tab's bar shows only over the pages pushed from it, never over the You page, which
    /// has its own title; the map, Sync's or Plans', never shows it.
    func navigationController(_ navigationController: UINavigationController, willShow viewController: UIViewController, animated: Bool) {
        navigationController.setNavigationBarHidden(viewController is MapHostViewController || viewController is YouViewController, animated: animated)
    }

    /// Location is off for HoldMyTrack: Settings is where it's turned on.
    private func offerLocationSettings() {
        let alert = UIAlertController(title: nil, message: RecordingController.needsLocation, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: String(localized: "Cancel"), style: .cancel))
        alert.addAction(UIAlertAction(title: String(localized: "Settings"), style: .default) { _ in
            UIApplication.shared.open(URL(string: UIApplication.openSettingsURLString)!)
        })
        present(alert, animated: true)
    }

    /// The middle item is the record button's place, never a tab.
    /// A tap on Library while it shows Sync goes back to Library, as Back does on Android.
    func tabBarController(_ tabBarController: UITabBarController, shouldSelect viewController: UIViewController) -> Bool {
        if viewController === selectedViewController, viewController === libraryNav, libraryHost?.panelTab == .sync {
            libraryHost?.switchTo(.library)
        }
        return viewController !== gap
    }

    /// The user's own pick of a tab, which may earn the Trips card.
    func tabBarController(_ tabBarController: UITabBarController, didSelect viewController: UIViewController) {
        endPlansFromMap()
        tour.notice(.tab(tourTab))
    }

    // MARK: The tour

    var isDemo: Bool { account.isDemo }

    /// The tab bar's items, the record button's empty one in the middle.
    private static let tourTabs: [TourTab?] = [.map, .trips, nil, .sync, .you]

    var tourTab: TourTab { Self.tourTabs[min(selectedIndex, Self.tourTabs.count - 1)] ?? .map }

    func showTourTab(_ tab: TourTab, root: Bool) {
        guard let index = Self.tourTabs.firstIndex(of: tab), let next = viewControllers?[index] else { return }
        if root { (next as? UINavigationController)?.popToRootViewController(animated: false) }
        // The tour's Sync step, its only root Sync, is Library's Sync; once the tour moves on,
        // Library is Library again, so its end or the user's next visit doesn't find Sync.
        if tab == .sync && root {
            libraryHost?.switchTo(.sync)
            tourOpenedSync = true
        } else if tourOpenedSync {
            libraryHost?.switchTo(.library)
            tourOpenedSync = false
        }
        selectedViewController = next
    }

    /// The tour's Sync step put Sync in Library's place.
    private var tourOpenedSync = false

    /// The fourth item: Library's navigation, its map host at the root.
    private var libraryNav: UINavigationController? { viewControllers?[3] as? UINavigationController }
    private var libraryHost: MapHostViewController? { libraryNav?.viewControllers.first as? MapHostViewController }

    /// Library counts the recordings waiting to be sent, on its item and beside its +.
    private func countWaiting() {
        let waiting = RecordingSends.waiting(recordings.all, hidden: recordings.hidden, isDemo: account.isDemo)
        libraryNav?.tabBarItem.badgeValue = waiting > 0 ? "\(waiting)" : nil
        map.syncWaiting = waiting
    }

    /// Sync, in Library's place: the empty map's pointer and Library's +.
    private func openSync() {
        guard let nav = libraryNav else { return }
        nav.popToRootViewController(animated: false)
        libraryHost?.switchTo(.sync)
        selectedViewController = nav
    }

    func tourViews(_ target: TourTarget) -> [UIView] {
        switch target {
        case .youRows, .youTour: return youHome?.tourCells(target) ?? []
        case .record: return [recordButton]
        default:
            // The map's controls only while a map tab shows it: on Sync, with no page over it.
            let syncAtMap = (viewControllers?[3] as? UINavigationController)?.topViewController is MapHostViewController
            return tourTab == .map || tourTab == .trips || (tourTab == .sync && syncAtMap) ? map.tourViews(target) : []
        }
    }

    func revealTourTarget(_ target: TourTarget) {
        if target == .youTour || target == .youRows { youHome?.revealTour(target) }
    }

    var tourContainer: UIView { view }

    private var youHome: YouViewController? {
        (viewControllers?.last as? UINavigationController)?.viewControllers.first as? YouViewController
    }

    /// Privacy's row or Add: the map, with the editor on a saved location's id or a new one.
    func editPrivateLocation(_ id: String?) {
        guard let mapHost = viewControllers?.first, let you = viewControllers?.last as? UINavigationController else { return }
        selectedViewController = mapHost
        you.popToRootViewController(animated: false)
        map.editPrivateLocation(id)
    }

    /// Files opened or shared from another app: Upload over Sync, in Library's place, for an
    /// account that can; closing Upload leaves Sync.
    func upload(_ files: [URL]) {
        guard let sync = libraryNav else { return }
        // Over Sync already showing, nothing else closes it.
        map.closePlaceSearch(returnsFocus: false)
        sync.popToRootViewController(animated: false)
        libraryHost?.switchTo(.sync)
        selectedViewController = sync
        guard !account.isDemo else {
            // Over whatever sheet is up, which would cover a Toast on the tabs.
            let top = TripDialogs.top(view) ?? self
            Toast.show(String(localized: "Not available for demo accounts — create an account to upload your own tracks."), over: top.view, above: top === self ? tabBar : nil)
            return
        }
        Uploads.shared.share(files)
        presentUpload()
    }

    /// Apple Health access over the map or Sync; Sync reads where it stands again when it closes.
    private func presentHealthAccess() {
        whenFree { [weak self] top in
            guard let self else { return }
            HealthIntroduction.done(self.map)
            top.present(HealthAccessViewController.sheet(api: self.flow.api, account: self.account, store: RecordingController.defaultStore) { [weak self] in
                self?.map.syncPanel?.renderHealth()
            }, animated: true)
        }
    }

    /// Upload as a sheet over what shows, unless it's up already anywhere in what's presented,
    /// such as under its own file picker or an alert. Checked once nothing is closing, so a
    /// second ask during a dismissal doesn't open a second sheet.
    private func presentUpload() {
        whenFree { [weak self] top in
            guard let self else { return }
            var shown = self.presentedViewController
            while let controller = shown {
                if (controller as? UINavigationController)?.viewControllers.first is UploadViewController { return }
                shown = controller.presentedViewController
            }
            top.present(UploadViewController.sheet(api: self.flow.api) { [weak self] in
                guard let map = self?.map, map.viewIfLoaded?.window != nil else { return }
                map.returned()
            }, animated: true)
        }
    }
}
