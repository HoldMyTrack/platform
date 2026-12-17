import Foundation

/// Sending ticked workouts (apps/ios/docs/ROADMAP.md 7c.3, `apps/android/docs/SPEC.md` FR-3.4), as
/// values: what can be ticked, how the ticked go in batches, and what the server's answer means
/// for each. Only what's ticked and shown is sent (ADR-0039).
public enum HealthSend {
    /// The endpoint takes 100 a request; smaller keeps one request modest on mobile data.
    public static let maxBatchTracks = 25
    public static let maxBatchPoints = 20_000
    /// The server's ceiling for one track, checked here so a route it could never take isn't sent.
    public static let maxPoints = RecordingSync.maxPoints

    /// What Select all and the count offer: workouts shown, not hidden, not on their way.
    public static func tickable(_ list: SyncList, hidden: Set<String>) -> [RecordedTrack] {
        list.shown.filter { !$0.isRecording && !hidden.contains($0.id) && list.canSwipe($0) }
    }

    /// What Add sends: tickable and ticked.
    public static func sendable(_ list: SyncList, hidden: Set<String>, ticked: Set<String>) -> [RecordedTrack] {
        tickable(list, hidden: hidden).filter { ticked.contains($0.id) }
    }

    /// Select all ticks every tickable row, or, when all are ticked, unticks them.
    public static func toggledAll(_ ticked: Set<String>, tickable: [RecordedTrack]) -> Set<String> {
        let ids = Set(tickable.map(\.id))
        return ids.isSubset(of: ticked) && !ids.isEmpty ? ticked.subtracting(ids) : ticked.union(ids)
    }

    /// Select all beside the type chips: hidden (nil) where nothing could be sent, Add ticked
    /// being hidden too; shown, disabled, while a send runs, so the row doesn't come and go.
    public struct SelectAll: Equatable, Sendable {
        /// "Select none": every tickable row is ticked.
        public let none: Bool
        public let enabled: Bool
    }

    public static func selectAll(tickable: [RecordedTrack], ticked: Set<String>, readable: Bool, sending: Bool) -> SelectAll? {
        guard readable, sending || !tickable.isEmpty else { return nil }
        return SelectAll(none: !tickable.isEmpty && tickable.allSatisfy { ticked.contains($0.id) }, enabled: !sending && !tickable.isEmpty)
    }

    /// How many of the ticked cover the same time as another ticked one: said beside the count,
    /// and still sent if the user goes on.
    public static func doubled(_ sending: [RecordedTrack], similar: [String: [RecordedTrack]]) -> Int {
        let ids = Set(sending.map(\.id))
        return sending.filter { row in similar[row.id, default: []].contains { ids.contains($0.id) } }.count
    }

    /// The ticked rows in requests of at most maxBatchTracks tracks, a request going once it holds
    /// maxBatchPoints points, in the order given.
    public static func batches(_ rows: [(id: String, points: Int)]) -> [[String]] {
        var out: [[String]] = []
        var batch: [String] = []
        var points = 0
        for row in rows {
            batch.append(row.id)
            points += row.points
            if batch.count >= maxBatchTracks || points >= maxBatchPoints {
                out.append(batch)
                batch = []
                points = 0
            }
        }
        if !batch.isEmpty { out.append(batch) }
        return out
    }

    /// Why a ticked workout wasn't taken, said on the list, where it stays ticked.
    public enum Refusal: Equatable, Sendable {
        /// Gone from Apple Health since it was read.
        case gone
        /// Its route couldn't be read again: access taken back, or the phone locked.
        case routeUnreadable
        case tooManyPoints(Int)
        /// The server refused it, with its reason, or left it out of its answer.
        case server(String?)
    }

    /// The server's answer for one batch (`POST /v2/sync/tracks`): which it took, which it had
    /// already, and which it refused. One missing from the answer is refused, with no reason.
    public struct Verdicts: Equatable, Sendable {
        public let enqueued: [String]
        public let alreadyPresent: [String]
        public let refused: [String: Refusal]

        /// What the account has now: listed as on its way until its ingest ends.
        public var landed: [String] { enqueued + alreadyPresent }
    }

    public static func verdicts(_ batch: [String], results: [(id: String, status: String, error: String?)]) -> Verdicts {
        let byID = Dictionary(results.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        var enqueued: [String] = [], present: [String] = [], refused: [String: Refusal] = [:]
        for id in batch {
            switch byID[id]?.status {
            case "enqueued": enqueued.append(id)
            case "already_processed": present.append(id)
            default: refused[id] = .server(byID[id]?.error.flatMap { $0.isEmpty ? nil : $0 })
            }
        }
        return Verdicts(enqueued: enqueued, alreadyPresent: present, refused: refused)
    }

    /// The wire shape for one workout under `healthkit`, from the route as read again, never the
    /// line drawn, with its stretches; elevation only where a fix has it, since an unknown
    /// altitude isn't sea level.
    static func track(id: String, type: String, points: [RecordedPoint]) -> SyncTrackJSON {
        let time = ISO8601DateFormatter()
        time.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        let starts = Stretches.starts(points)
        return SyncTrackJSON(externalID: id, trackType: type, name: nil, description: nil,
                             points: points.map { SyncPointJSON(lat: $0.lat, lon: $0.lon, elevationM: $0.ele, time: time.string(from: $0.time)) },
                             stretches: starts.count > 1 ? starts : nil)
    }
}

extension APIClient {
    /// One batch of workouts under `healthkit`, each its route as read again: the server's verdicts.
    public func sendWorkouts(_ workouts: [(row: RecordedTrack, points: [RecordedPoint])], part: SendBatch.Part) async throws -> HealthSend.Verdicts {
        let body = SyncTracksRequestJSON(source: HealthSync.source, tracks: workouts.map { HealthSend.track(id: $0.row.id, type: $0.row.type, points: $0.points) },
                                         batch: part.batch, remaining: part.remaining)
        let json: SyncResultsJSON = try decode(try await send("POST", "v2/sync/tracks", body: body))
        return HealthSend.verdicts(workouts.map(\.row.id), results: json.results.map { ($0.externalID, $0.status, $0.error) })
    }
}
