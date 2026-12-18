import HoldMyTrackCore
import UIKit

/// The account's notifications (apps/docs/SPEC.md FR-2.13): the list, the You tab's badge and the
/// pop-ups, read from `GET /v2/notifications` while the app is in front (start, pause). The
/// signed-in screen owns it, so what finished while the app was behind another still pops up on
/// the way back, and the next account starts clean. A new one knows nothing, and its first read
/// pops nothing up (NotificationRules.popUps).
@MainActor
final class Notifications {
    static let changed = Notification.Name("Notifications.changed")

    /// A pop-up and how long it stays; a failure's left is nil, until closed.
    struct PopUp {
        let notification: AppNotification
        let passing: Bool
        var left: TimeInterval?
    }

    private let api: APIClient
    /// The demo account has none.
    let offered: Bool
    private let processing: () -> Bool
    private var loop: Task<Void, Never>?
    private var nap: Task<Void, Never>?
    private var woken = false
    private var stopped = false

    private var known = NotificationRules.Known()
    private var held = NotificationRules.Pages<AppNotification>()
    /// When the newest was announced, nil with none.
    private(set) var latest: String?
    /// Bumped by a change made here: a read asked before it is dropped.
    private var changes = 0
    /// Marks the server hasn't taken yet: a read meanwhile may be from before them.
    private var marking = 0
    /// The list opens: its next read starts it again from the newest page, the rest being stale.
    private var restart = false
    private var listOpen = false
    /// Mark all as read since the list opened: the pages after it are older, so read too, though the
    /// server may answer one before it has taken the mark.
    private var allRead = false

    /// Nil until the first read.
    private(set) var rows: [AppNotification]?
    private(set) var unread = 0
    private(set) var unseen = 0
    private(set) var badge: NotificationRules.Badge?
    /// Newest first, as they stack.
    private(set) var popUps: [PopUp] = []
    /// The rows showing their files.
    private(set) var expanded: Set<Int> = []

    /// Not while the list is to start again, which would drop what came.
    var hasMore: Bool { held.next != nil && !restart }

    /// processing: whether something sent or edited here is still at work.
    init(api: APIClient, offered: Bool, processing: @escaping () -> Bool) {
        self.api = api
        self.offered = offered
        self.processing = processing
    }

    /// The badge in VoiceOver's words, nil with none.
    var spokenBadge: String? {
        guard let badge else { return nil }
        let new = unseen > 0 ? String(localized: "notifications.new", defaultValue: "\(unseen) new notifications", comment: "The You tab's badge and row, read by VoiceOver: how many new notifications.") : nil
        let failure = badge.failed ? String(localized: "notifications.failure", defaultValue: "A failure to look at", comment: "The You tab's badge and row, read by VoiceOver while a failure is unread.") : nil
        return [new, failure].compactMap { $0 }.joined(separator: ". ")
    }

    private func changed() { NotificationCenter.default.post(name: Self.changed, object: self) }

    // MARK: Reading

    /// The app came to the front: read now, then again and again (NotificationRules.check), and at
    /// once when the last of what was processing ends.
    func start() {
        guard offered, !stopped else { return }
        loop?.cancel()
        loop = Task { [weak self] in
            while !Task.isCancelled {
                guard var busy = self?.processing() else { return }
                await self?.read()
                let read = ContinuousClock.now
                while !Task.isCancelled {
                    guard let woken = await self?.rest() else { return }
                    if woken { break }
                    guard let now = self?.processing() else { return }
                    if busy && !now || read.duration(to: .now) >= .seconds(NotificationRules.check(processing: now)) { break }
                    busy = now
                }
            }
        }
    }

    func pause() {
        loop?.cancel()
        loop = nil
    }

    /// The signed-in screen is going: nothing more is read or shown.
    func stop() {
        stopped = true
        pause()
        popUps = []
        changed()
    }

    /// A second's wait, cut short by refresh, which it answers with true.
    private func rest() async -> Bool {
        if !woken {
            let nap = Task<Void, Never> { try? await Task.sleep(for: .seconds(1)) }
            self.nap = nap
            await withTaskCancellationHandler { await nap.value } onCancel: { nap.cancel() }
        }
        defer { woken = false }
        return woken
    }

    /// Something ended that may have made one: read now.
    func refresh() {
        woken = true
        nap?.cancel()
    }

    private func read() async {
        let asked = changes
        // A failed read is let go: the next one comes.
        guard let page = try? await api.notifications(), !Task.isCancelled, !stopped else { return }
        // Marked read meanwhile: the answer is from before it. A mark still on its way reads again
        // once taken.
        guard marking == 0 else { return }
        guard asked == changes else { return refresh() }
        let newest = NotificationRules.Pages(rows: page.rows, next: page.next)
        held = restart ? newest : NotificationRules.pages(held, newest: newest, key: \.key)
        restart = false
        rows = held.rows
        latest = page.latest
        (unread, unseen) = (page.unread, page.unseen)
        badge = NotificationRules.badge(unseen: page.unseen, unreadFailure: page.unreadFailure)
        let next = NotificationRules.popUps(known, listed: page.rows.map(\.heard), passing: page.passing.map(\.heard), listOpen: listOpen)
        known = next.known
        for id in next.show {
            let passing = page.passing.first { $0.id == id }
            if let n = passing ?? page.rows.first(where: { $0.id == id }) { popUp(n, passing: passing != nil) }
        }
        changed()
        // What lands while the list is open has been seen.
        if listOpen, page.unseen > 0 { seen() }
    }

    // MARK: Pop-ups

    private func popUp(_ n: AppNotification, passing: Bool) {
        // Announced again, it takes its old pop-up's place.
        popUps.removeAll { $0.notification.id == n.id }
        popUps.insert(PopUp(notification: n, passing: passing, left: n.failed ? nil : NotificationRules.popUpSeconds), at: 0)
        if let id = NotificationRules.givesWay(popUps.map { .init(id: $0.notification.id, failed: $0.notification.failed, passing: $0.passing) }) {
            popUps.removeAll { $0.notification.id == id }
        }
        UIAccessibility.post(notification: .announcement, argument: n.text)
    }

    /// The pop-ups have been in sight for seconds more.
    func sighted(_ seconds: TimeInterval) {
        for i in popUps.indices { popUps[i].left = popUps[i].left.map { $0 - seconds } }
        let before = popUps.count
        popUps.removeAll { ($0.left ?? 1) <= 0 }
        if popUps.count != before { changed() }
    }

    func close(_ id: Int) {
        popUps.removeAll { $0.notification.id == id }
        changed()
    }

    // MARK: The list

    /// The list is in front: it shows what the pop-ups say, except the passing ones, and the
    /// badge's count starts again.
    func listOpened() {
        listOpen = true
        restart = true
        allRead = false
        popUps.removeAll { !$0.passing }
        changed()
        seen()
    }

    func listClosed() { listOpen = false }

    private func seen() { write { try await $0.notificationsSeen() } }

    /// Read again only once the server took it: a failing write would repeat with every read.
    private func write(marks: Bool = false, _ send: @escaping @Sendable (APIClient) async throws -> Void) {
        if marks { marking += 1 }
        Task { [weak self, api] in
            let taken = (try? await send(api)) != nil
            if marks { self?.marking -= 1 }
            if !taken {
                guard marks, let self else { return }
                // The rows read here aren't: the list starts again, since a read corrects only its
                // newest page.
                self.restart = true
                self.allRead = false
            }
            self?.refresh()
        }
    }

    func toggle(_ id: Int) {
        expanded.formSymmetricDifference([id])
        changed()
    }

    /// A pop-up naming files opens the list on them.
    func expand(_ id: Int) { expanded.insert(id) }

    func markRead(_ n: AppNotification) {
        // As it is held: one announced again since n was drawn has more to show, and is left to the server.
        let current = held.rows.firstIndex { $0.id == n.id }
        if let current, held.rows[current].read { return }
        if let current, held.rows[current].announcedAt == n.announcedAt {
            changes += 1
            held.rows[current].read = true
            held.rows[current].new = false
            rows = held.rows
            unread = max(0, unread - 1)
            changed()
        }
        write(marks: true) { try await $0.notificationsRead(n.id, through: n.announcedAt) }
    }

    func markAllRead() {
        guard let latest else { return }
        changes += 1
        allRead = true
        for i in held.rows.indices {
            held.rows[i].read = true
            held.rows[i].new = false
        }
        rows = held.rows
        unread = 0
        changed()
        write(marks: true) { try await $0.notificationsRead(nil, through: latest) }
    }

    /// Show more: the page after the last row.
    func more() async {
        guard let after = held.next, let page = try? await api.notifications(before: after) else { return }
        // The list started again meanwhile: these rows would leave a gap.
        if held.next == after, !restart {
            let ids = Set(held.rows.map(\.id))
            var older = page.rows.filter { !ids.contains($0.id) }
            if allRead {
                for i in older.indices { (older[i].read, older[i].new) = (true, false) }
            }
            held = .init(rows: held.rows + older, next: page.next)
            rows = held.rows
        }
        changed()
    }
}
