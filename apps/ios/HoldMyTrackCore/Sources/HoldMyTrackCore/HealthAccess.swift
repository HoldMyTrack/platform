import Foundation

/// HealthKit access (apps/ios/docs/ROADMAP.md 7c.1), as values: the account's switch and where
/// HealthKit stands. HealthKit never says whether reading was refused, so after its sheet has been
/// answered the app knows only that it asked; a read that finds nothing then points to Health's
/// own settings.
public enum HealthAccess {
    /// What the access screen shows and whether the Sync tab reads HealthKit.
    public enum Readiness: Equatable, Sendable {
        /// No Health on this device: the switch can't turn on.
        case unavailable
        /// The account's switch is off: nothing is read.
        case off
        /// On, and Health's sheet hasn't been answered: the next step is to show it.
        case notAsked
        /// On, and the sheet was answered, whatever was chosen in it.
        case asked
    }

    /// available is HKHealthStore.isHealthDataAvailable(); asked is whether Health's sheet was
    /// answered for workouts and routes (its request status is no longer shouldRequest).
    public static func readiness(available: Bool, on: Bool, asked: Bool) -> Readiness {
        if !available { return .unavailable }
        if !on { return .off }
        return asked ? .asked : .notAsked
    }

    /// Whether the Sync tab reads HealthKit.
    public static func readable(_ readiness: Readiness) -> Bool { readiness == .asked }

    /// Whether the map's banner introduces Apple Health: once per phone, after the tour, and not
    /// to an account that has switched it on.
    public static func introduced(seen: Bool, available: Bool, on: Bool, tourUp: Bool) -> Bool {
        !seen && available && !on && !tourUp
    }

    /// Why an account can't sync, shown in place of the switch; nil when it can.
    public enum Block: Equatable, Sendable {
        /// The server refuses an unconfirmed account's sync.
        case unverified
        case demo
    }

    public static func block(isDemo: Bool, emailVerified: Bool) -> Block? {
        if isDemo { return .demo }
        return emailVerified ? nil : .unverified
    }
}

/// HealthKit's switch for one account, kept on the phone beside its recordings (apps/docs/SPEC.md
/// FR-5.3). Off at first: HealthKit is read only once the user has turned it on (ADR-0039).
public struct HealthSource: Codable, Equatable, Sendable {
    public var on: Bool
    /// Switched on and not read yet: the one read that runs without Refresh being tapped, on
    /// whichever of the access screen and the Sync tab shows once HealthKit can be read. Cleared
    /// by a read that finishes, and by switching off.
    public var firstReadPending: Bool

    public init(on: Bool = false, firstReadPending: Bool = false) {
        self.on = on
        self.firstReadPending = firstReadPending
    }

    /// The switch flipped: on asks for the first read, off forgets it.
    public func switched(_ on: Bool) -> HealthSource { HealthSource(on: on, firstReadPending: on) }
}

extension RecordingStore {
    /// The account's HealthKit switch; off when nothing was kept.
    public func healthSource(account: String) -> HealthSource {
        guard let data = try? Data(contentsOf: folder(account: account).appending(path: "healthkit")),
              let source = try? JSONDecoder().decode(HealthSource.self, from: data) else { return HealthSource() }
        return source
    }

    public func setHealthSource(_ source: HealthSource, account: String) {
        guard let folder = try? made(account), let data = try? JSONEncoder().encode(source) else { return }
        try? data.write(to: folder.appending(path: "healthkit"), options: .atomic)
    }
}
