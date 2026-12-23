import Foundation

/// One local day with tracks, from `GET /v2/tracks/histogram`.
public struct TrackDay: Equatable, Sendable {
    /// "2026-11-21", the account's own local day.
    public let date: String
    public let count: Int
    public let distanceMeters: Double

    public init(date: String, count: Int, distanceMeters: Double) {
        self.date = date
        self.count = count
        self.distanceMeters = distanceMeters
    }
}

/// The You tab's numbers and its glance at the track graph, by the web Profile page's rules
/// (services/server/internal/httpapi/profile_page.go), as Android's ProfileStats. The days are
/// the histogram's buckets: ascending, never one without a track.
public enum ProfileStats {
    /// The first day a track can have, a drawn one's (root docs/SPEC.md FR-3.8). The server refuses
    /// a histogram from before it.
    public static let firstDay = "1900-01-01"

    public struct Totals: Equatable, Sendable {
        public let count: Int
        public let distanceMeters: Double
        public let activeDays: Int
        public let longestStreakDays: Int
    }

    /// Count and distance are sums, active days the number of days, the streak the longest run
    /// of consecutive ones.
    public static func totals(_ days: [TrackDay]) -> Totals {
        var count = 0, distance = 0.0, run = 0, longest = 0
        var previous: Date?
        for day in days {
            count += day.count
            distance += day.distanceMeters
            let date = Self.date(day.date)
            if let previous, let date, calendar.dateComponents([.day], from: previous, to: date).day == 1 { run += 1 } else { run = 1 }
            longest = max(longest, run)
            previous = date
        }
        return Totals(count: count, distanceMeters: distance, activeDays: days.count, longestStreakDays: longest)
    }

    /// The last weeks weeks through today, Sunday to Saturday column by column as a year's grid
    /// is, the last column this week. Each cell is shaded by count, as the grid's shadeLevel does:
    /// 0 for none, then 1, 2, and 3 for three or more; the days after today are -1, left blank.
    public static func recentWeeks(_ days: [TrackDay], today: String, weeks: Int) -> [Int] {
        guard let end = date(today) else { return [] }
        let byDate = Dictionary(days.map { ($0.date, $0.count) }, uniquingKeysWith: +)
        let weekday = calendar.component(.weekday, from: end) // 1 is Sunday
        guard let sunday = calendar.date(byAdding: .day, value: -(weekday - 1) - 7 * (weeks - 1), to: end) else { return [] }
        return (0..<(weeks * 7)).map { i in
            guard let day = calendar.date(byAdding: .day, value: i, to: sunday) else { return -1 }
            if day > end { return -1 }
            return min(byDate[string(day)] ?? 0, 3)
        }
    }

    private static let calendar: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "UTC")!
        return c
    }()

    private static func date(_ text: String) -> Date? {
        let parts = text.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3 else { return nil }
        return calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2]))
    }

    private static func string(_ date: Date) -> String {
        let p = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", p.year!, p.month!, p.day!)
    }
}

/// Which of the You tab's reads to make again, as Android's YouRefresh. Both are made on every
/// return to the app or from another of its screens (resumed). On a switch between tabs the
/// numbers, which read every track day, are read only when the tracks could have
/// changed: the tile version moved, a notification came, the day turned, or they're maxAge old;
/// the account once it is that old. A landed track is announced before the tile version moves,
/// which waits for its coverage render.
public enum YouRefresh {
    public struct Mark: Equatable, Sendable {
        public let atMs: Int64
        public let tileVersion: String
        public let today: String
        /// When the newest notification was announced, empty with none.
        public let notified: String

        public init(atMs: Int64, tileVersion: String, today: String, notified: String = "") {
            (self.atMs, self.tileVersion, self.today, self.notified) = (atMs, tileVersion, today, notified)
        }
    }

    public static let maxAgeMs: Int64 = 10 * 60_000

    public static func of(numbers: Mark?, accountAtMs: Int64?, now: Mark, resumed: Bool) -> (account: Bool, numbers: Bool) {
        let readNumbers = numbers.map { resumed || now.atMs - $0.atMs >= maxAgeMs || now.tileVersion != $0.tileVersion || now.notified != $0.notified || now.today != $0.today } ?? true
        let readAccount = accountAtMs.map { resumed || now.atMs - $0 >= maxAgeMs } ?? true
        return (readAccount, readNumbers)
    }
}

/// The You tab's account card's words.
public enum AccountCard {
    /// The first letters of the first two words: "Sam Taylor" is "ST", an email its first.
    public static func initials(_ text: String) -> String {
        let head = text.split(separator: "@").first.map(String.init) ?? text
        return head.split(whereSeparator: { " ._-".contains($0) }).prefix(2).compactMap(\.first).map { String($0).uppercased() }.joined()
    }

    /// Whether the email shows under the name: without a display name the email is the name, and
    /// the demo has none of its own (testdata/client-rules/account-email.json).
    public static func showsEmail(displayName: String, email: String, demo: Bool) -> Bool {
        !displayName.isEmpty && !email.isEmpty && !demo
    }

    /// "United States · America/New_York · mi", or nil with no Country yet.
    public static func place(country: String?, timezone: String, unit: String) -> String? {
        guard let country, !country.isEmpty else { return nil }
        return [country, timezone, unit].filter { !$0.isEmpty }.joined(separator: " · ")
    }
}
