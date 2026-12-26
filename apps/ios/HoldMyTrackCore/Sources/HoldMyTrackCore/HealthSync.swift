import Foundation
import HealthKit

/// Apple Health's part of the Sync tab (apps/ios/docs/ROADMAP.md 7c.2), as values: which workouts
/// a read lists, how each becomes a row, and when opening Sync reads again. A workout is a
/// RecordedTrack with `source` "healthkit", its id the workout's UUID and its points the route
/// simplified for drawing; the route sent is read again by UUID (7c.3).
public enum HealthSync {
    public static let source = "healthkit"
    /// How far back a read lists; older workouts stay in Apple Health.
    public static let window: TimeInterval = 90 * 86_400
    /// The server's floor: a route of fewer points is never listed.
    public static let minPoints = 2
    /// Opening Sync again within this reads nothing: what was read a moment ago is listed.
    public static let readGap: TimeInterval = 60

    /// Whether opening Sync reads Apple Health: just switched on, never read, or last read at
    /// least readGap ago. Refresh reads whatever this says.
    public static func readDue(firstReadPending: Bool, lastRead: Date?, now: Date) -> Bool {
        guard !firstReadPending, let lastRead else { return true }
        return now.timeIntervalSince(lastRead) >= readGap
    }

    /// A workout as a Sync row, from its routes' fixes and its pauses (stretched). Nil when it
    /// started before the window or its route has fewer than minPoints. The distance is each
    /// stretch's, before it's simplified for drawing, never the gap between two, and each stretch
    /// is drawn on its own, as the track will be once synced (ADR-0050).
    public static func row(id: String, type: HKWorkoutActivityType, start: Date, end: Date, duration: TimeInterval,
                           routes: [[RecordedPoint]], pauses: [(start: Date, end: Date)] = [], now: Date) -> RecordedTrack? {
        guard start >= now.addingTimeInterval(-window) else { return nil }
        let points = stretched(routes: routes, pauses: pauses)
        guard points.count >= minPoints else { return nil }
        let meters = Stretches.meters(points)
        let full = RecordedTrack(id: id, startedAt: start, endedAt: end, movingSeconds: duration, meters: meters,
                                 type: typeName(type), points: points, source: source)
        return RecordedTrack(id: id, startedAt: start, endedAt: end, movingSeconds: duration, meters: meters,
                             type: full.type, points: full.drawnPoints, pointCount: points.count, source: source)
    }

    /// A workout's route as one list of points in time order, each stretch's first marked: each
    /// route after the first, which HealthKit starts after a pause, and the points after each pause
    /// event (Stretches.fromPauses).
    public static func stretched(routes: [[RecordedPoint]], pauses: [(start: Date, end: Date)]) -> [RecordedPoint] {
        let ordered = routes.map { $0.sorted { $0.time < $1.time } }.filter { !$0.isEmpty }.sorted { $0[0].time < $1[0].time }
        var points: [RecordedPoint] = []
        var starts = [0]
        for route in ordered {
            if !points.isEmpty { starts.append(points.count) }
            points += route
        }
        return Stretches.marked(points, starts: starts + Stretches.fromPauses(points.map(\.time), pauses))
    }

    /// A workout's pauses from its events: each pause, the user's or the watch's own, to the
    /// resume after it, or to end with none.
    public static func pauses(_ events: [(type: HKWorkoutEventType, date: Date)], end: Date) -> [(start: Date, end: Date)] {
        var out: [(start: Date, end: Date)] = []
        var since: Date?
        for event in events.sorted(by: { $0.date < $1.date }) {
            switch event.type {
            case .pause, .motionPaused: since = since ?? event.date
            case .resume, .motionResumed:
                if let start = since { out.append((start, event.date)) }
                since = nil
            default: break
            }
        }
        if let since { out.append((since, end)) }
        return out
    }

    /// What a read lists, newest first: the account's tracks (known, `POST /v2/sync/known`) left
    /// out, so a reinstall or a second phone agrees and a track deleted on the web is offered
    /// again; one the server is still adding (processing) listed as on its way.
    public static func waiting(_ read: [RecordedTrack], known: Set<String>, processing: Set<String>) -> [RecordedTrack] {
        read.compactMap { row -> RecordedTrack? in
            if processing.contains(row.id) {
                var sent = row
                sent.sent = true
                return sent
            }
            return known.contains(row.id) ? nil : row
        }.sorted { $0.startedAt > $1.startedAt }
    }

    /// The hidden rows worth remembering after a read: recordings still on the phone, and workouts
    /// the read listed. A workout gone (synced from another phone, aged out) is forgotten.
    public static func hiddenAfterRead(_ hidden: Set<String>, recordings: [RecordedTrack], read: [RecordedTrack]) -> Set<String> {
        hidden.intersection(Set(recordings.map(\.id)).union(read.map(\.id)))
    }

    /// Where a read stands, as Sync's Apple Health line says it.
    public enum ReadState: Equatable, Sendable {
        case idle
        case reading
        case failed(String)
    }

    /// What Sync's Apple Health line says.
    public enum Line: Equatable, Sendable {
        case unavailable, off, setup, reading, notRead
        /// The account can't sync, so the switch isn't offered.
        case blocked(HealthAccess.Block)
        case failed(String)
        case read(Date)
    }

    public static func line(_ readiness: HealthAccess.Readiness, block: HealthAccess.Block? = nil, state: ReadState, checkedAt: Date?) -> Line {
        if let block { return .blocked(block) }
        switch readiness {
        case .unavailable: return .unavailable
        case .off: return .off
        case .notAsked: return .setup
        case .asked:
            switch state {
            case .reading: return .reading
            case .failed(let message): return .failed(message)
            case .idle: return checkedAt.map(Line.read) ?? .notRead
            }
        }
    }

    /// Whether Sync says where Apple Health's access is checked: a read found no workout with a
    /// route at all, which is what a refusal looks like. One whose workouts are all on the account
    /// found some.
    public static func saysWhereToLook(readable: Bool, read: HealthRead?) -> Bool {
        readable && read?.found == 0
    }

    /// Apple Health's workout type as the `track_type` sent, in the names Health Connect's and
    /// FIT's sessions land under (Android's ExerciseTypes), so the Type filter matches across
    /// sources. A type this table lacks is `unknown`, as the server names a track with none.
    public static func typeName(_ type: HKWorkoutActivityType) -> String { names[type] ?? "unknown" }

    private static let names: [HKWorkoutActivityType: String] = [
        .americanFootball: "football_american", .archery: "archery", .australianFootball: "football_australian",
        .badminton: "badminton", .barre: "barre", .baseball: "baseball", .basketball: "basketball", .bowling: "bowling",
        .boxing: "boxing", .cardioDance: "dancing", .climbing: "rock_climbing", .cooldown: "stretching",
        .coreTraining: "core_training", .cricket: "cricket", .crossCountrySkiing: "skiing", .crossTraining: "cross_training",
        .curling: "curling", .cycling: "cycling", .discSports: "frisbee_disc", .downhillSkiing: "skiing",
        .elliptical: "elliptical", .equestrianSports: "equestrian", .fencing: "fencing", .fishing: "fishing",
        .fitnessGaming: "fitness_gaming", .flexibility: "stretching", .functionalStrengthTraining: "strength_training",
        .golf: "golf", .gymnastics: "gymnastics", .handCycling: "cycling", .handball: "handball",
        .highIntensityIntervalTraining: "high_intensity_interval_training", .hiking: "hiking", .hockey: "hockey",
        .hunting: "hunting", .jumpRope: "jump_rope", .kickboxing: "kickboxing", .lacrosse: "lacrosse",
        .martialArts: "martial_arts", .mindAndBody: "mind_and_body", .mixedCardio: "mixed_cardio",
        .other: "other_workout", .paddleSports: "paddling", .pickleball: "pickleball", .pilates: "pilates", .play: "play",
        .preparationAndRecovery: "stretching", .racquetball: "racquetball", .rowing: "rowing", .rugby: "rugby",
        .running: "running", .sailing: "sailing", .skatingSports: "skating", .snowboarding: "snowboarding",
        .snowSports: "snow_sports", .soccer: "soccer", .socialDance: "dancing", .softball: "softball", .squash: "squash",
        .stairClimbing: "stair_climbing", .stairs: "stair_climbing", .stepTraining: "step_training",
        .surfingSports: "surfing", .swimBikeRun: "triathlon", .swimming: "swimming", .tableTennis: "table_tennis",
        .taiChi: "tai_chi", .tennis: "tennis", .trackAndField: "track_and_field",
        .traditionalStrengthTraining: "strength_training", .underwaterDiving: "scuba_diving", .volleyball: "volleyball",
        .walking: "walking", .waterFitness: "water_fitness", .waterPolo: "water_polo", .waterSports: "water_sports",
        .wheelchairRunPace: "wheelchair", .wheelchairWalkPace: "wheelchair", .wrestling: "wrestling", .yoga: "yoga",
    ]
}

extension HealthRead {
    /// The server took these (HealthSend.Verdicts.landed): listed as on their way until their
    /// ingest ends, no longer tickable.
    public func sending(_ ids: Set<String>) -> HealthRead {
        HealthRead(checkedAt: checkedAt, workouts: workouts.map { row in
            guard ids.contains(row.id) else { return row }
            var sent = row
            sent.sent = true
            return sent
        }, found: found)
    }

    /// Their ingest ended (RecordingSync.outcome): a landed one leaves the list, a failed one is
    /// back on it to send again.
    public func settled(landed: Set<String>, failed: Set<String>) -> HealthRead {
        HealthRead(checkedAt: checkedAt, workouts: workouts.compactMap { row in
            if landed.contains(row.id) { return nil }
            guard failed.contains(row.id) else { return row }
            var back = row
            back.sent = false
            return back
        }, found: found)
    }
}

/// What Apple Health had waiting when Sync last read it, kept per account beside its recordings
/// so Sync lists it again, after the app is closed too, without reading Apple Health.
public struct HealthRead: Codable, Equatable, Sendable {
    public let checkedAt: Date
    /// The workouts waiting (HealthSync.waiting).
    public let workouts: [RecordedTrack]
    /// How many workouts with a route the read found, those on the account included.
    public let found: Int

    public init(checkedAt: Date, workouts: [RecordedTrack], found: Int) {
        self.checkedAt = checkedAt
        self.workouts = workouts
        self.found = found
    }
}

extension RecordingStore {
    /// The account's last read of Apple Health; nil before the first, or after switching off.
    public func healthRead(account: String) -> HealthRead? {
        guard let data = try? Data(contentsOf: folder(account: account).appending(path: "healthkit-read.json")) else { return nil }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        return try? decoder.decode(HealthRead.self, from: data)
    }

    public func setHealthRead(_ read: HealthRead, account: String) {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        guard let folder = try? made(account), let data = try? encoder.encode(read) else { return }
        try? data.write(to: folder.appending(path: "healthkit-read.json"), options: .atomic)
    }

    /// Switched off: what was read is no longer listed.
    public func forgetHealthRead(account: String) {
        try? FileManager.default.removeItem(at: folder(account: account).appending(path: "healthkit-read.json"))
    }
}
