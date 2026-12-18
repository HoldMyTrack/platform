import Foundation

/// What a notification, or a file it names, opens, as the server says it (NotificationRules.screen).
public struct NotificationTarget: Equatable, Sendable {
    public let kind: String
    public let id: String?
    public let day: String?

    public var screen: NotificationRules.Screen? { NotificationRules.screen(kind: kind, id: id, day: day) }
}

/// A file a notification names, or the track whose edit failed: title is empty when the
/// notification's text names it, text why it is there.
public struct NotificationItem: Equatable, Sendable {
    public let title: String
    public let text: String
    public let target: NotificationTarget?
}

/// One of `GET /v2/notifications`'s (root docs/SPEC.md FR-9.7). at is when it ended; announcedAt
/// is kept as the server sent it, since `POST /v2/notifications/read` takes it back to the
/// microsecond.
public struct AppNotification: Equatable, Sendable {
    public let id: Int
    public let at: Date
    /// When it ended, to the microsecond, as the server orders the list: two can end in the same
    /// millisecond, and Date keeps no more than milliseconds of what it parses.
    let atMicros: Int64
    public let announcedAt: String
    public let text: String
    public let failed: Bool
    public var read: Bool
    public var new: Bool
    public let quiet: Bool
    public let target: NotificationTarget?
    public let items: [NotificationItem]

    public var heard: NotificationRules.Heard {
        NotificationRules.Heard(id: id, at: Self.millis(at), announcedAt: Self.millis(Self.date(announcedAt) ?? at), new: new, quiet: quiet)
    }

    /// Its place in the list: by when it ended, then id.
    public var key: (at: Int64, id: Int) { (atMicros, id) }

    private static func millis(_ date: Date) -> Int64 { Int64((date.timeIntervalSince1970 * 1000).rounded(.down)) }

    /// text's instant in microseconds, from date, the same instant to the second.
    static func micros(_ text: String, date: Date) -> Int64 {
        let seconds = Int64(date.timeIntervalSince1970.rounded(.down))
        guard let dot = text.firstIndex(of: ".") else { return seconds * 1_000_000 }
        let digits = text[text.index(after: dot)...].prefix { $0.isASCII && $0.isNumber }
        return seconds * 1_000_000 + (Int64(String((digits + "000000").prefix(6))) ?? 0)
    }

    /// An instant with a fraction of any length, or none, as Go writes them.
    static func date(_ text: String) -> Date? {
        (try? Date(text, strategy: Date.ISO8601FormatStyle(includingFractionalSeconds: true))) ?? (try? Date(text, strategy: .iso8601))
    }
}

/// A page of the list, with what the You tab's badge counts. next asks for the page after it;
/// latest is the newest announcement, which Mark all as read reaches to; passing only pop up.
public struct NotificationPage: Equatable, Sendable {
    public let unseen: Int
    public let unread: Int
    public let unreadFailure: Bool
    public let latest: String?
    public let rows: [AppNotification]
    public let next: String?
    public let passing: [AppNotification]
}

extension APIClient {
    /// `GET /v2/notifications`: the newest page, or the one after before.
    public func notifications(before: String? = nil) async throws -> NotificationPage {
        let json: NotificationsJSON = try decode(try await send("GET", "v2/notifications", query: before.map { [URLQueryItem(name: "before", value: $0)] } ?? []))
        return try NotificationPage(json)
    }

    /// `POST /v2/notifications/seen`: the list was opened.
    public func notificationsSeen() async throws { _ = try await send("POST", "v2/notifications/seen") }

    /// `POST /v2/notifications/read`: id, or all of them, as announced up to through.
    public func notificationsRead(_ id: Int?, through: String) async throws {
        _ = try await send("POST", "v2/notifications/read", body: NotificationsReadJSON(id: id, through: through))
    }

    /// `POST /v2/uploads/batch`: more of batch is coming, or, done, no more is.
    public func tellBatch(_ batch: String, done: Bool) async throws {
        _ = try await send("POST", "v2/uploads/batch", body: UploadsBatchJSON(batch: batch, done: done))
    }
}

extension NotificationPage {
    init(_ json: NotificationsJSON) throws {
        self.init(unseen: json.unseen, unread: json.unread, unreadFailure: json.unreadFailure, latest: json.latest,
                  rows: try json.notifications.map(AppNotification.init), next: json.next, passing: try json.passing.map(AppNotification.init))
    }
}

extension AppNotification {
    init(_ json: NotificationJSON) throws {
        guard let at = Self.date(json.at) else { throw APIError.unreadable }
        self.init(id: json.id, at: at, atMicros: Self.micros(json.at, date: at), announcedAt: json.announcedAt, text: json.text, failed: json.failed, read: json.read, new: json.new, quiet: json.quiet,
                  target: json.target.map(NotificationTarget.init),
                  items: json.items.map { NotificationItem(title: $0.title, text: $0.text, target: $0.target.map(NotificationTarget.init)) })
    }
}

extension NotificationTarget {
    init(_ json: NotificationTargetJSON) { self.init(kind: json.kind, id: json.id, day: json.day) }
}
