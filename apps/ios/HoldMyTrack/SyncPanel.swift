import HoldMyTrackCore
import UIKit

/// The sheet's Sync tab, opened from Library's + (apps/docs/SPEC.md FR-3.5): every
/// recording on this phone not on the map yet, newest first. Recordings send themselves
/// (RecordingsSync); each row says how far it got, with Retry over them. Type chips narrow the
/// list; a row swiped aside is hidden, with Undo, and Show hidden brings it back. One sent stays
/// listed, on its way, until it lands. Upload heads it, across from ‹ Library. What a row offers is SyncList's. The rows are drawn dashed on the map (SyncLines), the first
/// showing framed; a tap on a row or its line picks it out, and ⓘ says what else covers its time
/// (SyncSimilar, and the server for the account's tracks).
@MainActor
final class SyncPanel: NSObject, UITableViewDataSource, UITableViewDelegate {
    enum Event {
        /// ‹: Library again, in Sync's place.
        case library
        /// Upload, over Sync as a sheet.
        case upload
        /// Apple Health access, over Sync as a sheet.
        case healthAccess
        /// A row hidden or back: said over the map, with Undo.
        case hid(String, undo: () -> Void)
        /// The rows to draw on the map, highlight picked out.
        case lines([RecordedTrack], highlight: String?)
        /// The camera onto this box.
        case frame([Double])
        /// A message over the map.
        case say(String)
        /// The account's track a row overlaps, opened on the Tracks tab on its day.
        case openOnMap(TrackOverlap)
    }

    var onEvent: ((Event) -> Void)?
    /// ‹ Library, Upload and the unsent recordings' bar, at the top of the content, so the closed
    /// sheet is its grip alone, as Android's. A drag on it moves the sheet (PanelSheetView.dragsSheet).
    let head = UIStackView()
    let content = UIView()

    private let recordings: RecordingsSync
    let workouts: WorkoutsSync
    /// The workouts ticked to add; none when the tab opens (ADR-0039).
    private var ticked: Set<String> = []
    private let sendBar = WorkoutSendBar()
    /// Where Apple Health stood when last asked; nil until then, or where it isn't offered.
    private var healthReadiness: HealthAccess.Readiness?
    private let healthRefresh = Controls.iconButton(UIImage(resource: .refreshCw), label: String(localized: "sync.healthRefresh", defaultValue: "Read Apple Health again",
                                                                                                  comment: "Sync: the button that reads Apple Health now."), id: "syncHealthRefresh")
    private let api: APIClient
    private let account: Account
    private weak var host: UIViewController?
    private let table = UITableView(frame: .zero, style: .plain)
    /// How many recordings aren't sent yet, or that they're going, with Retry.
    private let unsentLine = Controls.label("", font: Typeface.sans(DesignTokens.Text.md, weight: DesignTokens.Weight.semibold, relativeTo: .body), color: UIColor(resource: .ink))
    private let retry = Controls.iconButton(UIImage(resource: .refreshCw), label: String(localized: "sync.retry", defaultValue: "Send recordings again", comment: "Sync: the button that sends the recordings not sent yet now."), id: "syncRetry")
    private let bar: UIStackView
    /// Apple Health's state and the way to its access screen (HealthAccessViewController).
    private let healthLine = Controls.body()
    private let healthRow: UIStackView

    private var showing = false
    private var types: Set<String> = []
    private var showHidden = false
    /// Sent recordings whose ingest failed, said over the list until the tab next opens.
    private var failedLines: [String] = []
    private var list = SyncList.of([], hidden: [], showHidden: false, types: [])
    /// The hidden rows as last read, so a render reads the phone's list once.
    private var hidden: Set<String> = []
    /// The types last asked about, so a render asks again only when the list's types change.
    private var describedTypes: Set<String>?
    /// The row picked out on the list and the map.
    private var highlight: String?
    /// The camera framed this showing's rows already.
    private var framed = false
    /// The other waiting rows each one overlaps, by id, as last rendered.
    private var similar: [String: [RecordedTrack]] = [:]
    /// The account's track each row overlaps, as the server last answered, and for which rows.
    private var overlaps: [String: TrackOverlap] = [:]
    private var overlapsAsked: Set<String>?
    private var overlapsTask: Task<Void, Never>?
    /// Delete's question while it's up.
    private weak var deleteAlert: UIAlertController?

    private enum Item {
        case notice(String, id: String, failed: Bool)
        case filters
        case row(RecordedTrack)
        case note(String)
        case showHidden
    }
    private var items: [Item] = []

    init(recordings: RecordingsSync, api: APIClient, account: Account, host: UIViewController) {
        self.recordings = recordings
        workouts = WorkoutsSync(api: api, account: account)
        self.api = api
        self.account = account
        self.host = host
        unsentLine.numberOfLines = 0
        unsentLine.accessibilityIdentifier = "syncUnsent"
        unsentLine.accessibilityTraits.insert(.updatesFrequently)
        retry.setContentHuggingPriority(.required, for: .horizontal)
        bar = UIStackView(arrangedSubviews: [unsentLine, retry])
        bar.alignment = .center
        healthLine.numberOfLines = 0
        healthLine.accessibilityIdentifier = "syncHealthLine"
        let healthAccess = Controls.textButton(HealthAccessViewController.screenTitle, id: "syncHealthAccess")
        healthAccess.contentHorizontalAlignment = .leading
        let healthLineRow = UIStackView(arrangedSubviews: [healthLine, healthRefresh])
        healthLineRow.alignment = .center
        healthRefresh.setContentHuggingPriority(.required, for: .horizontal)
        healthRow = UIStackView(arrangedSubviews: [healthLineRow, healthAccess])
        healthRow.axis = .vertical
        healthRow.alignment = .leading
        // Hidden where the access screen would only say why nothing can sync.
        healthRow.isHidden = !workouts.offered
        healthLineRow.widthAnchor.constraint(equalTo: healthRow.widthAnchor).isActive = true
        super.init()
        head.axis = .vertical
        head.spacing = DesignTokens.Space.s8
        head.isLayoutMarginsRelativeArrangement = true
        head.directionalLayoutMargins = .init(top: 0, leading: DesignTokens.Space.s12, bottom: DesignTokens.Space.s8, trailing: DesignTokens.Space.s12)
        // Sync opens from Library's + (apps/docs/SPEC.md FR-4.1); "‹ Library" goes back to it,
        // as iOS's own back buttons name where they lead.
        var backConfig = UIButton.Configuration.plain()
        backConfig.image = Controls.icon(UIImage(resource: .chevronLeft), size: 20)
        backConfig.imagePadding = DesignTokens.Space.s4
        backConfig.title = String(localized: "library.title", defaultValue: "Library", comment: "Library: the tab's title.")
        backConfig.baseForegroundColor = UIColor(resource: .accent)
        backConfig.contentInsets.leading = 0
        backConfig.titleTextAttributesTransformer = Controls.font(Typeface.sans(DesignTokens.Text.lg))
        let back = UIButton(configuration: backConfig)
        back.accessibilityLabel = String(localized: "sync.back", defaultValue: "Back to Library", comment: "Sync: the ‹ that goes back to Library.")
        back.accessibilityIdentifier = "syncBack"
        back.heightAnchor.constraint(greaterThanOrEqualToConstant: 44).isActive = true
        back.addAction(UIAction { [weak self] _ in self?.onEvent?(.library) }, for: .primaryActionTriggered)
        // Upload heads the sheet, apart from the recordings' Retry (apps/docs/SPEC.md FR-3.5).
        let upload = Controls.secondaryButton(String(localized: "Upload"), id: "syncUpload", icon: UIImage(resource: .upload))
        upload.addAction(UIAction { [weak self] _ in self?.onEvent?(.upload) }, for: .primaryActionTriggered)
        upload.isHidden = account.isDemo
        // No title, as on Android: ‹ Library and the rows say where this is.
        let title = UIStackView(arrangedSubviews: [back, UIView(), upload])
        title.alignment = .center
        head.addArrangedSubview(title)
        head.addArrangedSubview(healthRow)
        head.addArrangedSubview(sendBar)
        sendBar.isHidden = true
        sendBar.onAdd = { [weak self] in self?.add() }
        head.addArrangedSubview(bar)
        healthAccess.addAction(UIAction { [weak self] _ in self?.onEvent?(.healthAccess) }, for: .primaryActionTriggered)
        healthRefresh.addAction(UIAction { [weak self] _ in self?.workouts.read() }, for: .primaryActionTriggered)
        retry.addAction(UIAction { [weak self] _ in self?.retryAll() }, for: .primaryActionTriggered)

        table.dataSource = self
        table.delegate = self
        table.register(SyncRowCell.self, forCellReuseIdentifier: SyncRowCell.reuse)
        table.register(UITableViewCell.self, forCellReuseIdentifier: "plain")
        table.register(UITableViewCell.self, forCellReuseIdentifier: "filters")
        table.backgroundColor = .clear
        table.accessibilityIdentifier = "sync"
        for v in [head, table] as [UIView] {
            v.translatesAutoresizingMaskIntoConstraints = false
            content.addSubview(v)
        }
        NSLayoutConstraint.activate([
            head.topAnchor.constraint(equalTo: content.topAnchor),
            // Clear of a landscape phone's notch side, as the table's rows are.
            head.leadingAnchor.constraint(equalTo: content.safeAreaLayoutGuide.leadingAnchor),
            head.trailingAnchor.constraint(equalTo: content.safeAreaLayoutGuide.trailingAnchor),
            table.topAnchor.constraint(equalTo: head.bottomAnchor),
            table.bottomAnchor.constraint(equalTo: content.bottomAnchor),
            table.leadingAnchor.constraint(equalTo: content.leadingAnchor),
            table.trailingAnchor.constraint(equalTo: content.trailingAnchor),
        ])
        NotificationCenter.default.addObserver(forName: RecordingsSync.changed, object: recordings, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.changed() }
        }
        NotificationCenter.default.addObserver(forName: TrackTypes.changed, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.render() }
        }
        NotificationCenter.default.addObserver(forName: WorkoutsSync.changed, object: workouts, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.render()
                self?.showHealthLine()
            }
        }
        // Access may have changed in the Health app.
        NotificationCenter.default.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.renderHealth() }
        }
        // Apple Health is read only while Sync is on screen.
        NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.workouts.stop() }
        }
    }

    // MARK: Showing

    /// The tab showed, from another tab or a launch: every type, hidden rows put away.
    func start() {
        showing = true
        workouts.opened()
        // A refused workout stays ticked with its reason; nothing else is ticked on opening.
        ticked = Set(workouts.refusals.keys)
        describedTypes = nil
        highlight = nil
        framed = false
        // The account's tracks may have changed since: an answer is asked for again, not kept.
        overlaps = [:]
        overlapsAsked = nil
        types = []
        showHidden = false
        failedLines = []
        takeFailed()
        render()
        renderHealth(opening: true)
    }

    /// Where Apple Health stands, under the head, asked again on opening, when its access screen
    /// closes and when the app returns; a read follows when one is due (WorkoutsSync).
    func renderHealth(opening: Bool = false) {
        guard showing, !healthRow.isHidden else { return }
        let key = AccountKey.of(email: account.email, isDemo: account.isDemo)
        Task { [weak self] in
            let readiness = await HealthKitAccess.readiness(RecordingController.defaultStore.healthSource(account: key))
            guard let self, self.showing else { return }
            let was = self.healthReadiness
            self.healthReadiness = readiness
            if was != readiness { self.render() }
            self.showHealthLine()
            if HealthAccess.readable(readiness) {
                if opening { self.workouts.readIfDue() } else { self.workouts.readIfPending() }
            }
        }
    }

    private func showHealthLine() {
        guard let readiness = healthReadiness else { return }
        healthRefresh.isHidden = !HealthAccess.readable(readiness)
        healthRefresh.isEnabled = workouts.state != .reading
        healthLine.textColor = UIColor(resource: .inkSecondary)
        let line = HealthSync.line(readiness, state: workouts.state, checkedAt: workouts.checkedAt)
        healthLine.text = switch line {
        case .unavailable: String(localized: "health.unavailableStatus")
        case .off: String(localized: "sync.healthOff", defaultValue: "Apple Health is off. Turn it on in Apple Health access to list its workouts here.",
                          comment: "Sync: Apple Health's switch is off.")
        case .setup: String(localized: "sync.healthSetup", defaultValue: "Apple Health needs one more step before its workouts can be listed.",
                            comment: "Sync: Apple Health is on and Health's sheet hasn't been answered.")
        case .reading: String(localized: "sync.healthReading", defaultValue: "Reading Apple Health…", comment: "Sync: Apple Health is being read.")
        case .failed(let message): message
        case .read(let checkedAt):
            String(localized: "sync.healthRead", defaultValue: "Apple Health · read \(checkedAt.formatted(.relative(presentation: .named)))",
                   comment: "Sync: when Apple Health was last read, as in \"5 minutes ago\".")
        case .notRead: String(localized: "sync.healthNotRead", defaultValue: "Apple Health · not read yet", comment: "Sync: Apple Health hasn't been read yet.")
        }
        if case .failed = line { healthLine.textColor = UIColor(resource: .danger) }
    }

    func stop() {
        workouts.stop()
        showing = false
        overlapsTask?.cancel()
        onEvent?(.lines([], highlight: nil))
    }

    private func changed() {
        takeFailed()
        render()
    }

    /// Sent recordings whose ingest failed: back on the list, and said over it.
    private func takeFailed() {
        guard showing else { return }
        failedLines += (recordings.takeFailed() + workouts.takeFailed()).map {
            String(localized: "sync.rowFailed", defaultValue: "Couldn't add \(Self.date($0)) \(TrackTypes.shared.label($0.type)): something went wrong on our side. It's back on the list to try again.",
                   comment: "Sync: a sent recording's ingest failed; its start and type.")
        }
    }

    func render() {
        guard showing else { return }
        let all = recordings.all
        let health = workouts.rows
        let listedTypes = Set((all + health).map(\.type))
        if listedTypes != describedTypes {
            describedTypes = listedTypes
            TrackTypes.shared.refresh(Array(listedTypes), api: api)
        }
        hidden = recordings.hidden
        list = SyncList.of(all, workouts: health, hidden: hidden, showHidden: showHidden, types: types, inFlight: recordings.inFlight)
        types = list.pickedTypes(types)
        similar = SyncSimilar.waiting(list.comparable)
        // An answer about a row no longer compared, hidden since or filtered out, goes.
        let comparable = Set(list.comparable.map(\.id))
        overlaps = overlaps.filter { comparable.contains($0.key) }
        askOverlaps(list.comparable)

        var items: [Item] = []
        if account.isDemo {
            items.append(.notice(String(localized: "sync.demo", defaultValue: "The demo account is read-only — it can't add, edit, or delete tracks. Create an account to sync your own data.", comment: "Sync: the demo account can't send."), id: "syncDemo", failed: false))
        }
        if let summary = sendSummary { items.append(.notice(summary, id: "syncResults", failed: false)) }
        let problems = failedLines + sendProblems
        if !problems.isEmpty { items.append(.notice(problems.joined(separator: "\n"), id: "syncProblems", failed: true)) }
        if list.types.count > 1 || offersSelectAll { items.append(.filters) }
        items += list.shown.map(Item.row)
        let healthReadable = healthReadiness.map(HealthAccess.readable) ?? false
        if list.everything.isEmpty {
            items.append(.note(healthReadable
                ? String(localized: "sync.listEmptyHealth", defaultValue: "Nothing waiting. Recordings and Apple Health's workouts with a route show up here until they're on your map.",
                         comment: "Sync: nothing on the phone or in Apple Health to send.")
                : String(localized: "sync.listEmpty", defaultValue: "Nothing waiting. Recordings show up here until they're on your map.", comment: "Sync: nothing on the phone to send.")))
        }
        // Apple Health never says what it withheld: a read that found nothing says where to look.
        if HealthSync.saysWhereToLook(readable: healthReadable, read: workouts.kept) {
            items.append(.note(String(localized: "health.where")))
        }
        if list.hiddenCount > 0 || showHidden { items.append(.showHidden) }
        self.items = items
        table.reloadData()
        renderBar()
        renderSendBar(healthReadable: healthReadable)
        let drawn = list.drawn
        onEvent?(.lines(drawn, highlight: highlight))
        if !framed, let box = SyncLines.box(drawn) {
            framed = true
            onEvent?(.frame(box))
        }
    }

    /// The account's track each offered row overlaps (`POST /v2/tracks/overlaps`), asked again
    /// when the rows change, or on the next render after a failure. A hint only: when the server
    /// can't say, the rows go without it.
    private func askOverlaps(_ offered: [RecordedTrack]) {
        let ids = Set(offered.map(\.id))
        guard !account.isDemo, ids != overlapsAsked else { return }
        overlapsAsked = ids
        overlapsTask?.cancel()
        overlapsTask = Task { [weak self, api] in
            let answer = try? await api.trackOverlaps(offered)
            guard !Task.isCancelled, let self else { return }
            guard let answer else {
                self.overlapsAsked = nil
                self.overlaps = [:]
                self.table.reloadData()
                return
            }
            self.overlaps = answer
            self.table.reloadData()
        }
    }

    /// The recordings not sent yet, sent by themselves, or now on Retry.
    private func renderBar() {
        let unsent = RecordingSends.waiting(list.everything.filter(\.isRecording), hidden: hidden, isDemo: account.isDemo)
        bar.isHidden = unsent == 0
        unsentLine.text = recordings.sending
            ? String(localized: "sync.sending", defaultValue: "Sending recordings…", comment: "Sync: recordings are being sent now.")
            : String(localized: "sync.unsent", defaultValue: "\(unsent) recordings not sent yet", comment: "Sync: how many recordings aren't sent yet.")
        retry.isEnabled = !recordings.sending
    }

    /// What a row's note says.
    private static func words(_ note: RecordingSends.Note) -> String {
        switch note {
        case .processing: String(localized: "sync.processing", defaultValue: "Adding to your map…", comment: "Sync: a sent row on its way to the map.")
        case .sending: String(localized: "sync.rowSending", defaultValue: "Sending…", comment: "Sync: a recording being sent now.")
        case .waiting: String(localized: "sync.rowWaiting", defaultValue: "Not sent yet. It goes the next time the app opens with a connection.", comment: "Sync: a recording not sent yet, no connection most likely.")
        case .refused(let refusal): String(localized: "sync.rowRefused", defaultValue: "Not sent: \(words(refusal))", comment: "Sync: a recording the server refused, and why.")
        }
    }

    private static func words(_ refusal: RecordingSync.Refusal) -> String {
        switch refusal {
        case .tooManyPoints: String(localized: "sync.tooManyPoints", defaultValue: "over \(RecordingSync.maxPoints) points", comment: "Sync: why a recording wasn't sent: too long, and the limit.")
        case .ingestFailed: String(localized: "sync.ingestFailed", defaultValue: "the server couldn't add it", comment: "Sync: why a recording is back on the list: its processing failed.")
        case .server(let message): message ?? String(localized: "sync.refused", defaultValue: "the server gave no reason", comment: "Sync: the server refused a recording, giving no reason.")
        }
    }

    static func date(_ track: RecordedTrack) -> String { PanelFormat.dateTime(track.startedAt) }

    /// Where a row comes from, said on it and in the similar-tracks sheet.
    static func from(_ track: RecordedTrack) -> String {
        track.isRecording
            ? String(localized: "sync.recorded", defaultValue: "Recorded on this phone", comment: "Sync: where a row comes from.")
            : String(localized: "sync.fromHealth", defaultValue: "From Apple Health", comment: "Sync: a row that is a workout from Apple Health.")
    }

    /// A row's title: the name typed for it, else when it started.
    static func title(_ track: RecordedTrack) -> String {
        if let name = track.name, !name.isEmpty { return name }
        return date(track)
    }

    private func row(_ track: RecordedTrack) -> SyncRowCell.Row {
        let named = !(track.name ?? "").isEmpty
        let format = PanelFormat(account: account)
        let meta = [named ? Self.date(track) : nil, format.distance(track.meters), TrackTypes.shared.label(track.type), Self.from(track)]
            .compactMap { $0 }.joined(separator: " · ")
        let hidden = hidden.contains(track.id)
        return SyncRowCell.Row(
            id: track.id, title: Self.title(track), meta: meta,
            note: track.isRecording ? recordings.note(track).map(Self.words)
                : track.sent ? Self.words(.processing) : workouts.refusals[track.id].map(Self.words),
            processing: track.sent || recordings.isSending(track.id), kind: TrackTypes.shared.kind(track.type),
            hidden: hidden, editable: list.canEdit(track), workout: !track.isRecording,
            ticked: tickable.contains { $0.id == track.id } ? ticked.contains(track.id) : nil,
            similar: SyncSimilar.count(track, waiting: similar, onMap: overlaps[track.id] != nil),
            highlighted: track.id == highlight
        )
    }

    // MARK: Sending workouts

    /// What Select all and the count offer, and what Add sends.
    private var tickable: [RecordedTrack] { HealthSend.tickable(list, hidden: hidden) }

    private func renderSendBar(healthReadable: Bool) {
        let offered = tickable
        sendBar.isHidden = !(healthReadable && (!offered.isEmpty || workouts.sending))
        let sending = offered.filter { ticked.contains($0.id) }
        sendBar.show(ticked: sending.count, tickable: offered.count,
                     meters: PanelFormat(account: account).totalDistance(sending.reduce(0) { $0 + $1.meters }),
                     doubled: HealthSend.doubled(sending, similar: similar), progress: workouts.progress)
    }

    private func toggleTick(_ id: String) {
        guard tickable.contains(where: { $0.id == id }) else { return }
        if ticked.remove(id) == nil { ticked.insert(id) }
        render()
    }

    private func selectAll() {
        ticked = HealthSend.toggledAll(ticked, tickable: tickable)
        render()
    }

    /// Sends what's ticked and shown, nothing else; what the server takes is unticked and listed
    /// as on its way, what it refuses stays ticked with its reason.
    private func add() {
        let rows = HealthSend.sendable(list, hidden: hidden, ticked: ticked)
        guard !rows.isEmpty else { return }
        workouts.send(rows) { [weak self] taken in
            guard let self else { return }
            self.ticked.subtract(taken)
            if let highlight = self.highlight, taken.contains(highlight) { self.highlight = nil }
        }
    }

    /// What the last send sent, over the list.
    private var sendSummary: String? {
        guard let report = workouts.report, workouts.progress == nil, report.synced + report.alreadyPresent > 0 else { return nil }
        return report.alreadyPresent > 0
            ? String(localized: "sync.sentWithPresent", defaultValue: "Sent \(report.synced) new, \(report.alreadyPresent) already in HoldMyTrack. They stay listed until they're on your map.",
                     comment: "Sync: what a send of workouts did, when some were on the account already.")
            : String(localized: "sync.sent", defaultValue: "Sent: \(report.synced). They stay listed until they're on your map.", comment: "Sync: how many workouts a send sent.")
    }

    /// What the last send couldn't do: each refused workout with its reason, and why it stopped.
    private var sendProblems: [String] {
        let shown = workouts.rows.filter { workouts.refusals[$0.id] != nil && !$0.sent }
        var lines = shown.map { row in
            String(localized: "sync.refusedRow", defaultValue: "Refused: \(Self.date(row)) \(TrackTypes.shared.label(row.type)) — \(Self.words(workouts.refusals[row.id]!))",
                   comment: "Sync: a workout the send couldn't add; its start, type and why.")
        }
        if let stopped = workouts.report?.stoppedBecause {
            lines.append(String(localized: "sync.stopped", defaultValue: "Stopped early. \(stopped)", comment: "Sync: a send of workouts stopped short, and why."))
        }
        return lines
    }

    /// Why a ticked workout wasn't taken.
    static func words(_ refusal: HealthSend.Refusal) -> String {
        switch refusal {
        case .gone: String(localized: "sync.refusalGone", defaultValue: "It's no longer in Apple Health.", comment: "Sync: a ticked workout deleted from Apple Health since it was read.")
        case .routeUnreadable: String(localized: "sync.refusalRoute", defaultValue: "Apple Health wouldn't hand over its route. Check that Workout Routes are still allowed, with the phone unlocked.",
                                      comment: "Sync: a ticked workout whose route couldn't be read again.")
        case .tooManyPoints(let points): String(localized: "sync.refusalPoints", defaultValue: "More route points than one sync request accepts: \(points)",
                                                comment: "Sync: a ticked workout whose route is too long to send; its point count.")
        case .server(let message): message ?? String(localized: "sync.refused")
        }
    }

    // MARK: Actions

    private func retryAll() {
        failedLines = []
        recordings.send(retry: true)
        render()
    }

    /// A row tapped, or its ⓘ's pick: picked out on the list and the map, the camera on it.
    private func pick(_ track: RecordedTrack) {
        highlight = track.id
        render()
        if let box = SyncLines.box([track]) { onEvent?(.frame(box)) }
        scroll(to: track.id)
    }

    /// A line tapped on the map: its row picked out and scrolled to.
    func focus(_ id: String) {
        highlight = id
        render()
        scroll(to: id)
    }

    private func scroll(to id: String) {
        guard let index = items.firstIndex(where: { if case .row(let t) = $0 { t.id == id } else { false } }) else { return }
        table.scrollToRow(at: IndexPath(row: index, section: 0), at: .middle, animated: true)
    }

    /// A row's ⓘ: what else covers its time, a waiting row picked out here, the account's track
    /// opened on the map.
    private func showSimilar(_ track: RecordedTrack) {
        guard let host else { return }
        let format = PanelFormat(account: account)
        func meta(_ t: RecordedTrack) -> String {
            [(t.name ?? "").isEmpty ? nil : Self.date(t), format.distance(t.meters), TrackTypes.shared.label(t.type), Self.from(t)]
                .compactMap { $0 }.joined(separator: " · ")
        }
        let waiting = similar[track.id, default: []].map { other in
            SimilarTracksViewController.Item(kind: TrackTypes.shared.kind(other.type), title: Self.title(other), meta: meta(other)) { [weak self] in self?.pick(other) }
        }
        let onMap = overlaps[track.id].map { o in
            let started = format.moment(o.startedAt, zone: o.timezone ?? "")
            let named = !o.name.trimmingCharacters(in: .whitespaces).isEmpty
            return SimilarTracksViewController.Item(kind: TrackTypes.shared.kind(o.trackType), title: named ? o.name : started,
                                                    meta: [named ? started : nil, TrackTypes.shared.label(o.trackType)].compactMap { $0 }.joined(separator: " · ")) { [weak self] in
                self?.onEvent?(.openOnMap(o))
            }
        }
        let lead = String(localized: "similar.lead", defaultValue: "\(Self.title(track)) (\(meta(track))) covers the same time as:", comment: "Similar tracks: the row asked about, its title and meta line.")
        let sheet = SimilarTracksViewController(lead: lead, waiting: waiting, onMap: onMap)
        sheet.sheetPresentationController?.detents = [.medium(), .large()]
        host.present(sheet, animated: true)
    }

    private func toggleType(_ type: String) {
        if types.contains(type) { types.remove(type) } else { types.insert(type) }
        render()
    }

    private func swiped(_ track: RecordedTrack) {
        let wasHidden = hidden.contains(track.id)
        recordings.hidden = SyncHidden.swiped(track.id, in: hidden)
        render()
        let text = wasHidden
            ? String(localized: "sync.unhidden", defaultValue: "Back on the list", comment: "Sync: a hidden row swiped back.")
            : String(localized: "sync.hidden", defaultValue: "Hidden — it won't be offered again", comment: "Sync: a row swiped aside.")
        onEvent?(.hid(text, undo: { [weak self] in
            // One that landed or was deleted meanwhile isn't hidden again: nothing would prune it.
            guard let self, (self.recordings.all + self.workouts.rows).contains(where: { $0.id == track.id }) else { return }
            self.recordings.hidden = SyncHidden.setting(track.id, hidden: wasHidden, in: self.recordings.hidden)
            self.render()
        }))
    }

    private func edit(_ track: RecordedTrack) {
        guard let host else { return }
        let editor = RecordingEditViewController(track: track, account: account, recordings: recordings, api: api)
        editor.onGPX = { [weak self] track in self?.downloadGPX(track) }
        host.present(UINavigationController(rootViewController: editor), animated: true)
    }

    /// Why Delete or Discard left a recording; nil for one it deleted.
    static func words(_ deletion: RecordingSends.Deletion) -> String? {
        switch deletion {
        case .sending: String(localized: "sync.deleteSending", defaultValue: "It's already being sent. Once it's on your map, delete it there.", comment: "Sync: Delete on a recording whose send had started.")
        case .landed: String(localized: "sync.deleteLanded", defaultValue: "It's already on your map. Delete it there.", comment: "Sync: Delete on a recording that landed while the question was open.")
        case .deleted: nil
        }
    }

    /// Delete asks first: the phone's copy is the only one. One question at a time.
    private func confirmDelete(_ track: RecordedTrack) {
        guard let host, deleteAlert?.presentingViewController == nil else { return }
        // Kept by the alert's actions, so it goes with the alert.
        let hold = recordings.hold(track.id)
        let alert = UIAlertController(title: String(localized: "sync.deleteTitle", defaultValue: "Delete this recording?", comment: "Sync: deleting a recording, the question."),
                                      message: String(localized: "sync.deleteMessage", defaultValue: "It hasn't reached your account, so this is the only copy. This can't be undone.", comment: "Sync: deleting a recording, why it asks."),
                                      preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: String(localized: "Cancel"), style: .cancel) { _ in hold.release() })
        alert.addAction(UIAlertAction(title: String(localized: "recording.delete", defaultValue: "Delete", comment: "A recording: delete it from the phone."), style: .destructive) { [weak self] _ in
            if let self, let text = Self.words(self.recordings.delete(track.id)) { self.onEvent?(.say(text)) }
            hold.release()
        })
        deleteAlert = alert
        (host.presentedViewController ?? host).present(alert, animated: true)
    }

    /// The route as GPX, through the share sheet: Save to Files among its choices.
    private func downloadGPX(_ track: RecordedTrack) {
        guard let host else { return }
        let name = Self.title(track)
        let safe = name.components(separatedBy: CharacterSet(charactersIn: "/\\:?%*|\"<>")).joined(separator: "-")
        let file = FileManager.default.temporaryDirectory.appending(path: "\(safe).gpx")
        guard (try? RecordingSync.gpx(track, name: name).write(to: file, atomically: true, encoding: .utf8)) != nil else { return }
        let share = UIActivityViewController(activityItems: [file], applicationActivities: nil)
        share.popoverPresentationController?.sourceView = host.view
        share.completionWithItemsHandler = { _, _, _, _ in try? FileManager.default.removeItem(at: file) }
        (host.presentedViewController ?? host).present(share, animated: true)
    }

    // MARK: Table

    func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int { items.count }

    func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let item = items[indexPath.row]
        if case .row(let track) = item {
            let cell = tableView.dequeueReusableCell(withIdentifier: SyncRowCell.reuse, for: indexPath) as! SyncRowCell
            cell.configure(row(track))
            cell.onEdit = { [weak self] in self?.edit(track) }
            cell.onDelete = { [weak self] in self?.confirmDelete(track) }
            cell.onSimilar = { [weak self] in self?.showSimilar(track) }
            cell.onTick = { [weak self] in self?.toggleTick(track.id) }
            return cell
        }
        if case .filters = item {
            // Its own cell, rebuilt each time: a plain row's configuration owns its content view.
            let cell = tableView.dequeueReusableCell(withIdentifier: "filters", for: indexPath)
            cell.backgroundColor = .clear
            cell.selectionStyle = .none
            cell.contentView.subviews.forEach { $0.removeFromSuperview() }
            filters(in: cell.contentView)
            return cell
        }
        let cell = tableView.dequeueReusableCell(withIdentifier: "plain", for: indexPath)
        // The configuration first: clearing it afterwards would drop the clear color.
        cell.backgroundConfiguration = nil
        cell.backgroundColor = .clear
        cell.separatorInset = tableView.separatorInset
        cell.selectionStyle = .none
        cell.accessoryType = .none
        var config = UIListContentConfiguration.subtitleCell()
        config.textProperties.font = Typeface.sans(DesignTokens.Text.md, relativeTo: .body)
        config.secondaryTextProperties.color = UIColor(resource: .inkSecondary)
        switch item {
        case .notice(let text, let id, let failed):
            config.text = text
            config.textProperties.color = UIColor(resource: failed ? .danger : .ink)
            cell.accessibilityIdentifier = id
            // In a box of the accent at 10% with no rule under it, as Android's notice.
            var box = UIBackgroundConfiguration.clear()
            box.backgroundColor = Controls.noticeFill
            box.cornerRadius = DesignTokens.Radius.sm
            box.backgroundInsets = .init(top: DesignTokens.Space.s4, leading: DesignTokens.Space.s16, bottom: DesignTokens.Space.s4, trailing: DesignTokens.Space.s16)
            cell.backgroundConfiguration = box
            cell.separatorInset = .init(top: 0, left: 0, bottom: 0, right: .greatestFiniteMagnitude)
            config.directionalLayoutMargins = .init(top: DesignTokens.Space.s12, leading: DesignTokens.Space.s24, bottom: DesignTokens.Space.s12, trailing: DesignTokens.Space.s24)
        case .note(let text):
            config.text = text
            config.textProperties.color = UIColor(resource: .inkSecondary)
            cell.accessibilityIdentifier = "syncEmpty"
        case .showHidden:
            config.text = showHidden
                ? String(localized: "sync.dontShowHidden", defaultValue: "Don't show hidden", comment: "Sync: put the hidden rows away.")
                : String(localized: "sync.showHidden", defaultValue: "Show hidden (\(list.hiddenCount))", comment: "Sync: list the hidden rows, and how many.")
            config.textProperties.color = UIColor(resource: .accent)
            cell.selectionStyle = .default
            cell.accessibilityIdentifier = "syncShowHidden"
        case .row, .filters: break
        }
        config.imageProperties.tintColor = UIColor(resource: .inkSecondary)
        cell.contentConfiguration = config
        return cell
    }

    /// One chip per type listed; a list with one type has no filters.
    /// Select all beside the chips, as Android's: while there's a workout to tick and no send runs.
    private var offersSelectAll: Bool { !tickable.isEmpty && !workouts.sending }

    private func filters(in container: UIView) {
        let labels = list.types.sorted { TrackTypes.shared.label($0) < TrackTypes.shared.label($1) }
        let chips = UIStackView(arrangedSubviews: labels.map { type in
            var config = types.contains(type) ? UIButton.Configuration.filled() : UIButton.Configuration.tinted()
            config.title = TrackTypes.shared.label(type)
            config.cornerStyle = .capsule
            config.baseBackgroundColor = UIColor(resource: .accent)
            config.baseForegroundColor = types.contains(type) ? UIColor(resource: .onAccent) : UIColor(resource: .ink)
            let chip = UIButton(configuration: config, primaryAction: UIAction { [weak self] _ in self?.toggleType(type) })
            chip.accessibilityTraits = types.contains(type) ? [.button, .selected] : .button
            chip.accessibilityIdentifier = "syncType"
            return chip
        })
        chips.spacing = DesignTokens.Space.s8
        let scroll = UIScrollView()
        scroll.showsHorizontalScrollIndicator = false
        scroll.accessibilityLabel = String(localized: "sync.types", defaultValue: "Track types", comment: "Sync: the type chips, read out.")
        chips.translatesAutoresizingMaskIntoConstraints = false
        scroll.addSubview(chips)
        NSLayoutConstraint.activate([
            chips.topAnchor.constraint(equalTo: scroll.contentLayoutGuide.topAnchor),
            chips.bottomAnchor.constraint(equalTo: scroll.contentLayoutGuide.bottomAnchor),
            chips.leadingAnchor.constraint(equalTo: scroll.contentLayoutGuide.leadingAnchor),
            chips.trailingAnchor.constraint(equalTo: scroll.contentLayoutGuide.trailingAnchor),
            chips.heightAnchor.constraint(equalTo: scroll.frameLayoutGuide.heightAnchor),
        ])
        scroll.heightAnchor.constraint(equalToConstant: 36).isActive = true
        scroll.isHidden = list.types.count < 2
        // The chips scroll; Select all stays at the row's end.
        let selectAll = Controls.textButton(tickable.allSatisfy { ticked.contains($0.id) }
            ? String(localized: "sync.selectNone", defaultValue: "Select none", comment: "Sync: untick every workout shown.")
            : String(localized: "sync.selectAll", defaultValue: "Select all", comment: "Sync: tick every workout shown."), id: "syncSelectAll")
        selectAll.configuration?.titleTextAttributesTransformer = Controls.font(Typeface.sans(DesignTokens.Text.lg, weight: DesignTokens.Weight.semibold))
        selectAll.setContentHuggingPriority(.required, for: .horizontal)
        selectAll.setContentCompressionResistancePriority(.required, for: .horizontal)
        selectAll.isHidden = !offersSelectAll
        selectAll.addAction(UIAction { [weak self] _ in self?.selectAll() }, for: .primaryActionTriggered)
        // The chips take the width Select all leaves; with no chips, a spacer keeps it at the end.
        scroll.setContentHuggingPriority(.defaultLow, for: .horizontal)
        scroll.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        let spacer = UIView()
        spacer.isHidden = !scroll.isHidden
        let row = UIStackView(arrangedSubviews: [scroll, spacer, selectAll])
        row.alignment = .center
        row.spacing = DesignTokens.Space.s8
        row.translatesAutoresizingMaskIntoConstraints = false
        container.addSubview(row)
        NSLayoutConstraint.activate([
            row.topAnchor.constraint(equalTo: container.topAnchor, constant: DesignTokens.Space.s4),
            row.bottomAnchor.constraint(equalTo: container.bottomAnchor, constant: -DesignTokens.Space.s4),
            row.leadingAnchor.constraint(equalTo: container.leadingAnchor, constant: DesignTokens.Space.s16),
            row.trailingAnchor.constraint(equalTo: container.trailingAnchor, constant: -DesignTokens.Space.s8),
            row.heightAnchor.constraint(greaterThanOrEqualToConstant: 44),
        ])
    }

    func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        switch items[indexPath.row] {
        case .row(let track): pick(track)
        case .showHidden:
            showHidden.toggle()
            render()
        case .notice, .note, .filters: break
        }
    }

    /// A swipe either way hides the row, or brings a hidden one back; not while it's being sent or
    /// on its way.
    func tableView(_ tableView: UITableView, trailingSwipeActionsConfigurationForRowAt indexPath: IndexPath) -> UISwipeActionsConfiguration? {
        swipe(indexPath)
    }

    func tableView(_ tableView: UITableView, leadingSwipeActionsConfigurationForRowAt indexPath: IndexPath) -> UISwipeActionsConfiguration? {
        swipe(indexPath)
    }

    private func swipe(_ indexPath: IndexPath) -> UISwipeActionsConfiguration? {
        guard case .row(let track) = items[indexPath.row], list.canSwipe(track) else { return nil }
        let hidden = hidden.contains(track.id)
        let action = UIContextualAction(style: .normal, title: hidden
            ? String(localized: "sync.unhide", defaultValue: "Show", comment: "Sync: a hidden row's swipe, bringing it back.")
            : String(localized: "sync.hide", defaultValue: "Hide", comment: "Sync: a row's swipe, hiding it.")) { [weak self] _, _, done in
            self?.swiped(track)
            done(true)
        }
        action.image = UIImage(resource: hidden ? .eye : .eyeOff)
        action.backgroundColor = UIColor(resource: .inkSecondary)
        return UISwipeActionsConfiguration(actions: [action])
    }
}