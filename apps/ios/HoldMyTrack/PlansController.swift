import Foundation
import HoldMyTrackCore

/// The account's plans, which is Focused and which pinned, Android's PlansController. They come from the file on
/// the phone at first (PlanStore), so they show without signal, and then from the server, whose
/// answer is kept in turn. PlansPanel lists them and MapViewController+Plans draws them.
@MainActor
final class PlansController {
    /// Nil until they were read from the phone or the server.
    private(set) var plans: [Plan]?
    private(set) var focusedID: String?
    private(set) var pinnedID: String?
    /// Why there's nothing to list; a failed read over kept plans leaves them as they are.
    private(set) var error: String?
    var onChange: (() -> Void)?

    private let api: APIClient
    private let account: String
    private var reading: Task<Void, Never>?
    /// The session ended: nothing more is kept or read for it.
    private var stopped = false

    init(api: APIClient, account: String) {
        self.api = api
        self.account = account
    }

    var focused: Plan? { focusedID.flatMap(plan) }

    func plan(_ id: String) -> Plan? { plans?.first { $0.id == id } }

    /// Reads what's kept on the phone. One pinned is on the map before Plans opens, and may have
    /// changed or gone since, so the server is asked too.
    func restore() {
        PlanFiles.read(account: account) { [weak self] kept in
            guard let self, !self.stopped, let kept else { return }
            // The server's answer, if it was quicker, is newer.
            guard self.plans == nil else { return }
            self.plans = kept.plans
            self.pinnedID = kept.pinned
            self.describeTypes()
            self.onChange?()
            if self.pinnedID != nil { self.refresh() }
        }
    }

    func refresh() {
        guard !stopped else { return }
        reading?.cancel()
        reading = Task { [weak self, api] in
            do {
                let read = try await api.plans()
                guard !Task.isCancelled, let self else { return }
                // Before the phone's file was read, its pin isn't known yet.
                if self.plans == nil {
                    let kept = await PlanFiles.read(account: self.account)
                    guard !Task.isCancelled else { return }
                    if self.pinnedID == nil { self.pinnedID = kept?.pinned }
                }
                self.apply(read)
            } catch {
                guard !Task.isCancelled, let self else { return }
                let reason = TripsPanel.message(error, String(localized: "plans.loadFailed", defaultValue: "Your plans couldn't load. Check your connection and try again.", comment: "Plans: the list couldn't be read, and the phone keeps none."))
                self.error = self.plans?.isEmpty == false ? nil : reason
                self.onChange?()
            }
        }
    }

    private func apply(_ read: [Plan]) {
        guard !stopped else { return }
        plans = read
        error = nil
        let marks = PlanRules.afterRead(listed: read.map(\.id), marks: .init(focused: focusedID, pinned: pinnedID))
        focusedID = marks.focused
        pinnedID = marks.pinned
        describeTypes()
        keep()
        onChange?()
    }

    func focus(_ id: String?) {
        guard focusedID != id else { return }
        focusedID = id
        onChange?()
    }

    /// Pins id in place of any other, or unpins it.
    func togglePin(_ id: String) {
        pinnedID = pinnedID == id ? nil : id
        keep()
        onChange?()
    }

    /// A read asked before a save or a delete is out of date, so it's dropped.
    func saved(_ plan: Plan) {
        reading?.cancel()
        apply((plans ?? []).map { $0.id == plan.id ? plan : $0 })
    }

    func deleted(_ id: String) {
        reading?.cancel()
        apply((plans ?? []).filter { $0.id != id })
    }

    func stop() {
        stopped = true
        reading?.cancel()
    }

    /// A plan's type may be one no track list has described: its label, icon and travel mode are the
    /// server's.
    private func describeTypes() {
        TrackTypes.shared.refresh((plans ?? []).map(\.trackType), api: api)
    }

    private func keep() {
        guard !stopped else { return }
        PlanFiles.write(.init(plans: plans ?? [], pinned: pinnedID), account: account)
    }
}

/// The phone's file of plans (PlanStore), read and written off the main thread, one at a time so a
/// sign-out's clearing comes after every write before it.
enum PlanFiles {
    private static let store = PlanStore(url: URL.applicationSupportDirectory.appending(path: "plans.json"))
    private static let queue = DispatchQueue(label: "plans", qos: .userInitiated)

    @MainActor
    static func read(account: String, _ done: @escaping @MainActor (PlanStore.Kept?) -> Void) {
        Task { done(await read(account: account)) }
    }

    static func read(account: String) async -> PlanStore.Kept? {
        await withCheckedContinuation { answer in
            queue.async { answer.resume(returning: store.read(account: account)) }
        }
    }

    static func write(_ kept: PlanStore.Kept, account: String) {
        queue.async { store.write(kept, account: account) }
    }

    static func clear() {
        queue.async { store.clear() }
    }
}
