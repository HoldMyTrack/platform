import Foundation

/// What the notifications do, as values (root docs/SPEC.md FR-9.7, apps/docs/SPEC.md FR-2.13),
/// each rule with its cases in testdata/client-rules/notification-*.json.
public enum NotificationRules {
    /// Three pop-ups at most are up at once.
    public static let maxPopUps = 3
    /// How long a success stays up, in seconds, while it can be seen.
    public static let popUpSeconds = 6.0

    /// What the pop-ups go by, of one notification: when it ended and when it was announced, in
    /// epoch milliseconds.
    public struct Heard: Equatable, Sendable {
        public let id: Int
        public let at: Int64
        public let announcedAt: Int64
        public let new: Bool
        public let quiet: Bool

        public init(id: Int, at: Int64, announcedAt: Int64, new: Bool, quiet: Bool) {
            self.id = id
            self.at = at
            self.announcedAt = announcedAt
            self.new = new
            self.quiet = quiet
        }
    }

    /// since: the newest announcement known, nil before the first read. passed: the highest id
    /// known of those that only pop up.
    public struct Known: Equatable, Sendable {
        public let since: Int64?
        public let passed: Int

        public init(since: Int64? = nil, passed: Int = 0) {
            self.since = since
            self.passed = passed
        }
    }

    /// Which of a read's notifications pop up, oldest first, and what is known after it.
    public static func popUps(_ known: Known, listed: [Heard], passing: [Heard], listOpen: Bool) -> (known: Known, show: [Int]) {
        let newest = listed.map(\.announcedAt).max() ?? 0
        let passed = max(known.passed, passing.map(\.id).max() ?? 0)
        // The first read: all of it finished while the app was closed.
        guard let since = known.since else { return (Known(since: newest, passed: passed), []) }
        let due = listed.filter { $0.new && !$0.quiet && !listOpen && $0.announcedAt > since } + passing.filter { $0.id > known.passed }
        let order = due.sorted { ($0.announcedAt, $0.at, $0.id) < ($1.announcedAt, $1.at, $1.id) }
        return (Known(since: max(since, newest), passed: passed), order.map(\.id))
    }

    /// A pop-up on the screen; passing, one the list doesn't hold.
    public struct Shown: Equatable, Sendable {
        public let id: Int
        public let failed: Bool
        public let passing: Bool

        public init(id: Int, failed: Bool, passing: Bool) {
            self.id = id
            self.failed = failed
            self.passing = passing
        }
    }

    /// Which of shown, newest first, closes when there are too many; nil while they fit.
    public static func givesWay(_ shown: [Shown]) -> Int? {
        guard shown.count > maxPopUps else { return nil }
        return (shown.last { !$0.failed && !$0.passing } ?? shown.last { $0.failed } ?? shown.last)?.id
    }

    public enum Place: String, Sendable { case list, popUp }
    public enum Tap: String, Sendable { case expand, list, open, none }

    /// What a tap does on one naming items files, whose target this app opens or not.
    public static func tap(_ place: Place, items: Int, opens: Bool) -> Tap {
        if items > 0 { return place == .list ? .expand : .list }
        return opens ? .open : .none
    }

    /// The app's screen for a notification's target.
    public enum Screen: Equatable, Sendable {
        case track(id: String, day: String)
        case library, privacy, dataDownload, trips
        /// A page of the site, at its path.
        case page(String)
    }

    /// The screen for a target's kind, id and day; nil for one this build can't open.
    public static func screen(kind: String?, id: String?, day: String?) -> Screen? {
        switch kind {
        case "track":
            guard let id, let day, !id.isEmpty, !day.isEmpty else { return nil }
            return .track(id: id, day: day)
        case "library": return .library
        case "private_locations": return .privacy
        case "data_download": return .dataDownload
        case "trips": return .trips
        case "page":
            guard let id, id.hasPrefix("/"), !id.hasPrefix("//") else { return nil }
            return .page(id)
        default: return nil
        }
    }

    /// The You tab's badge: text empty is a dot.
    public struct Badge: Equatable, Sendable {
        public let text: String
        public let failed: Bool
    }

    public static func badge(unseen: Int, unreadFailure: Bool) -> Badge? {
        if unseen > 0 { return Badge(text: unseen > 99 ? "99+" : "\(unseen)", failed: unreadFailure) }
        return unreadFailure ? Badge(text: "", failed: true) : nil
    }

    /// Rows of the list, newest first, and what the page after them is asked by.
    public struct Pages<Row> {
        public var rows: [Row]
        public var next: String?

        public init(rows: [Row] = [], next: String? = nil) {
            self.rows = rows
            self.next = next
        }
    }

    /// The open list after its newest page is read again, ordered by at, then id.
    public static func pages<Row>(_ held: Pages<Row>, newest page: Pages<Row>, key: (Row) -> (at: Int64, id: Int)) -> Pages<Row> {
        guard page.next != nil, let last = page.rows.last.map(key) else { return page }
        let ids = Set(page.rows.map { key($0).id })
        // Nothing joins up: rows between the two weren't read.
        guard held.rows.contains(where: { ids.contains(key($0).id) }) else { return page }
        let under = held.rows.filter { !ids.contains(key($0).id) && key($0) < last }
        return under.isEmpty ? page : Pages(rows: page.rows + under, next: held.next)
    }

    /// Seconds until the next read while the app is in front.
    public static func check(processing: Bool) -> Int { processing ? 2 : 60 }
}
