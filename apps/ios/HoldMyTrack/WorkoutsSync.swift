import Foundation
import HealthKit
import HoldMyTrackCore

/// Apple Health's workouts on the Sync tab (apps/ios/docs/ROADMAP.md 7c.2): read when Sync opens and
/// the last read is a minute old, on Refresh, and once after switching on; kept per account as last
/// read (RecordingStore.healthRead) until the next one, so Sync lists them at once. A read lists
/// the workouts with a route from the last 90 days the account doesn't have (`POST /v2/sync/known`).
/// Only while Sync shows: Sync cancels a read when it goes, and nothing schedules one. A failed read
/// keeps what was kept, and one that finishes after the switch changed (Apple Health access, a
/// sheet over Sync) is dropped.
@MainActor
final class WorkoutsSync {
    static let changed = Notification.Name("WorkoutsSync.changed")

    private let api: APIClient
    private let account: Account
    private let store: RecordingStore
    private var task: Task<Void, Never>?
    /// The running read's token, so one cancelled and replaced neither clears nor reports over it.
    private var current: UUID?
    private(set) var state = HealthSync.ReadState.idle {
        didSet { if state != oldValue { changed() } }
    }

    init(api: APIClient, account: Account, store: RecordingStore = RecordingController.defaultStore) {
        self.api = api
        self.account = account
        self.store = store
        follow()
    }

    // MARK: Sending

    /// What the last send did: what it sent, what was refused and why, why it stopped short.
    struct Report: Equatable {
        var synced = 0
        var alreadyPresent = 0
        var stoppedBecause: String?
        /// Cut short by leaving Sync: said when Sync next opens, once.
        var leftSync = false
    }

    private var sendTask: Task<Void, Never>?
    /// How many of the ticked the running send has sent, and of how many; nil between sends.
    private(set) var progress: (sent: Int, of: Int)?
    private(set) var report: Report?
    /// Why each ticked workout wasn't taken, said on its row until it's sent again.
    private(set) var refusals: [String: HealthSend.Refusal] = [:]
    /// Sent workouts whose ingest failed since Sync last asked (takeFailed).
    private var failed: [RecordedTrack] = []
    /// A workout landed: the map reads its list and tiles again.
    var onLanded: (() -> Void)?
    private var following: Task<Void, Never>?

    var sending: Bool { sendTask != nil }
    /// Whether one is being sent, or sent and still processing.
    var busy: Bool { sending || following != nil }

    /// Sync opened: the last send's summary goes, unless it was cut short by leaving Sync, which
    /// is said this once. Refusals stay, as their rows stay ticked.
    func opened() {
        guard !sending else { return }
        if report?.leftSync == true { report?.leftSync = false } else { report = nil }
    }

    /// Sends the ticked rows under `healthkit`, a batch at a time (HealthSend.batches), each
    /// route read again by UUID; ticked tells which were taken, a batch at a time, so a send cut
    /// short keeps what it sent. Only while Sync shows: stop() cancels it, which the server's
    /// idempotency on each workout's UUID makes safe.
    func send(_ rows: [RecordedTrack], taken: @escaping ([String]) -> Void) {
        guard sendTask == nil, !rows.isEmpty else { return }
        stopReading()
        report = Report()
        progress = (0, rows.count)
        for row in rows { refusals[row.id] = nil }
        changed()
        let byID = Dictionary(rows.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let planned = HealthSend.batches(rows.map { ($0.id, $0.pointCount) })
        sendTask = Task { [weak self] in
            guard let self else { return }
            let sync = SendBatch(.sync, api: self.api)
            sync.begin()
            defer {
                sync.end()
                self.sendTask = nil
                self.progress = nil
                self.changed()
                self.follow()
            }
            var sent = 0
            var left = rows.count
            for ids in planned {
                left -= ids.count
                var batch: [(row: RecordedTrack, points: [RecordedPoint])] = []
                for id in ids {
                    guard let row = byID[id] else { continue }
                    switch try? await HealthKitAccess.reread(id) {
                    case .found(let points) where points.count > HealthSend.maxPoints: self.refusals[id] = .tooManyPoints(points.count)
                    case .found(let points): batch.append((row, points))
                    case .gone: self.refusals[id] = .gone
                    case .refused, nil: self.refusals[id] = .routeUnreadable
                    }
                    if Task.isCancelled { return }
                }
                if !batch.isEmpty {
                    let verdicts: HealthSend.Verdicts
                    do {
                        verdicts = try await self.api.sendWorkouts(batch, part: sync.part(remaining: left))
                        sync.answered(200)
                    } catch {
                        sync.failed(error)
                        // A request that failed decided nothing: the rest stay ticked.
                        if !Task.isCancelled {
                            self.report?.stoppedBecause = (error as? APIError)?.serverMessage
                                ?? String(localized: "Couldn't reach HoldMyTrack. Check your connection and try again.")
                        }
                        return
                    }
                    self.report?.synced += verdicts.enqueued.count
                    self.report?.alreadyPresent += verdicts.alreadyPresent.count
                    for (id, refusal) in verdicts.refused { self.refusals[id] = refusal }
                    if let kept = self.kept { self.keep(kept.sending(Set(verdicts.landed))) }
                    taken(verdicts.landed)
                    sent += verdicts.landed.count
                }
                self.progress = (sent, rows.count)
                self.changed()
                if Task.isCancelled { return }
            }
        }
    }

    /// Sent workouts whose ingest failed since last asked, once each: back on the list.
    func takeFailed() -> [RecordedTrack] {
        defer { failed = [] }
        return failed
    }

    /// Asks every 2 seconds, on any tab, about the workouts the server took, until each lands,
    /// leaving the list, or its ingest fails, putting it back on it (RecordingSync.outcome).
    private func follow() {
        guard following == nil else { return }
        following = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(RecordingSync.poll))
                guard let self, let kept = self.kept else { break }
                let sent = kept.workouts.filter(\.sent)
                guard !sent.isEmpty else { break }
                guard let answer = try? await self.api.known(source: HealthSync.source, sent.map(\.id)),
                      let now = self.kept else { continue }
                var landed: Set<String> = [], failed: Set<String> = []
                for row in sent {
                    switch RecordingSync.outcome(row.id, known: answer.known, processing: answer.processing) {
                    case .landed: landed.insert(row.id)
                    case .failed: failed.insert(row.id)
                    case nil: break
                    }
                }
                guard !landed.isEmpty || !failed.isEmpty else { continue }
                self.keep(now.settled(landed: landed, failed: failed))
                self.failed += sent.filter { failed.contains($0.id) }
                if !landed.isEmpty { self.onLanded?() }
                self.changed()
            }
            self?.following = nil
        }
    }

    private func keep(_ read: HealthRead) {
        store.setHealthRead(read, account: key)
        cached = read
        loaded = true
    }

    private var key: String { AccountKey.of(email: account.email, isDemo: account.isDemo) }

    /// Why this account can't sync from Apple Health; nil when it can.
    var block: HealthAccess.Block? {
        HealthAccess.block(isDemo: account.isDemo, emailVerified: account.emailVerified)
    }

    /// The last read, decoded once and replaced by the next, since every render asks.
    private var cached: HealthRead?
    private var loaded = false

    /// The last read; none while switched off, or switched on and not read since, since switching
    /// off forgets it (HealthAccessViewController).
    var kept: HealthRead? {
        let source = store.healthSource(account: key)
        guard block == nil, source.on, !source.firstReadPending else { return nil }
        if !loaded {
            cached = store.healthRead(account: key)
            loaded = true
        }
        return cached
    }

    var rows: [RecordedTrack] { kept?.workouts ?? [] }
    var checkedAt: Date? { kept?.checkedAt }

    /// Sync showed: a read when one is due (HealthSync.readDue).
    func readIfDue() {
        let source = store.healthSource(account: key)
        guard HealthSync.readDue(firstReadPending: source.firstReadPending, lastRead: checkedAt, now: Date()) else { return }
        read()
    }

    /// Back on Sync, open all along (from Apple Health access, the app's return): a read only
    /// when Apple Health was just switched on.
    func readIfPending() {
        if store.healthSource(account: key).firstReadPending { read() }
    }

    /// A read now, unless one or a send is running, or Apple Health can't be read.
    func read() {
        guard block == nil, task == nil, sendTask == nil else { return }
        let token = UUID()
        current = token
        let started = store.healthSource(account: key)
        task = Task { [weak self] in
            guard let self else { return }
            defer { if self.current == token { self.task = nil; self.current = nil } }
            guard HealthAccess.readable(await HealthKitAccess.readiness(self.store.healthSource(account: self.key))), self.current == token else { return }
            self.state = .reading
            do {
                let read = try await HealthKitAccess.readWorkouts()
                let ids = read.map(\.id)
                let answer = ids.isEmpty ? (known: [], processing: []) : try await self.api.known(source: HealthSync.source, ids)
                try Task.checkCancellation()
                guard self.current == token else { return }
                // Switched off, or off and on, while it read: what it found answers for the old switch.
                guard self.store.healthSource(account: self.key) == started else {
                    self.state = .idle
                    return
                }
                let waiting = HealthSync.waiting(read, known: answer.known, processing: answer.processing)
                // Sent ones the read finds landed or failed: as follow() would have said.
                var landedAny = false
                for row in self.kept?.workouts.filter(\.sent) ?? [] {
                    switch RecordingSync.outcome(row.id, known: answer.known, processing: answer.processing) {
                    case .landed: landedAny = true
                    case .failed: self.failed.append(row)
                    case nil: break
                    }
                }
                self.store.setHidden(HealthSync.hiddenAfterRead(self.store.hidden(account: self.key), recordings: self.store.list(account: self.key), read: waiting),
                                     account: self.key)
                self.keep(HealthRead(checkedAt: Date(), workouts: waiting, found: read.count))
                if landedAny { self.onLanded?() }
                self.follow()
                var source = self.store.healthSource(account: self.key)
                source.firstReadPending = false
                self.store.setHealthSource(source, account: self.key)
                self.state = .idle
                self.changed()
            } catch _ where self.current != token || Task.isCancelled {
                return
            } catch let error as APIError {
                self.state = .failed(error.serverMessage ?? String(localized: "Couldn't reach HoldMyTrack. Check your connection and try again."))
            } catch {
                // HealthKit refuses reads while the phone is locked, among other things.
                self.state = .failed(String(localized: "sync.healthFailed", defaultValue: "Apple Health couldn't be read. Try again with the phone unlocked.",
                                            comment: "Sync: reading Apple Health failed."))
            }
        }
    }

    /// Sync went, or the app left the screen: a read or a send running stops, keeping what was
    /// kept and what was sent.
    func stop() {
        if let sendTask {
            sendTask.cancel()
            report?.stoppedBecause = String(localized: "sync.stoppedLeft", defaultValue: "You left Sync, so the rest weren't sent.",
                                            comment: "Sync: a send of workouts stopped because Sync closed or the app went to the background.")
            report?.leftSync = true
        }
        stopReading()
    }

    private func stopReading() {
        task?.cancel()
        task = nil
        current = nil
        if state == .reading { state = .idle }
    }

    private func changed() {
        NotificationCenter.default.post(name: Self.changed, object: self)
    }
}
