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
    }

    private var key: String { AccountKey.of(email: account.email, isDemo: account.isDemo) }

    /// Whether Sync offers Apple Health to this account at all.
    var offered: Bool {
        HealthKitAccess.offered && HealthAccess.block(isDemo: account.isDemo, emailVerified: account.emailVerified) == nil
    }

    /// The last read, decoded once and replaced by the next, since every render asks.
    private var cached: HealthRead?
    private var loaded = false

    /// The last read; none while switched off, or switched on and not read since, since switching
    /// off forgets it (HealthAccessViewController).
    var kept: HealthRead? {
        let source = store.healthSource(account: key)
        guard offered, source.on, !source.firstReadPending else { return nil }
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

    /// A read now, unless one is running or Apple Health can't be read.
    func read() {
        guard offered, task == nil else { return }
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
                self.store.setHidden(HealthSync.hiddenAfterRead(self.store.hidden(account: self.key), recordings: self.store.list(account: self.key), read: waiting),
                                     account: self.key)
                let kept = HealthRead(checkedAt: Date(), workouts: waiting, found: read.count)
                self.store.setHealthRead(kept, account: self.key)
                self.cached = kept
                self.loaded = true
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

    /// Sync went, or the app left the screen: a read running stops, keeping what was kept.
    func stop() {
        task?.cancel()
        task = nil
        current = nil
        if state == .reading { state = .idle }
    }

    private func changed() {
        NotificationCenter.default.post(name: Self.changed, object: self)
    }
}
