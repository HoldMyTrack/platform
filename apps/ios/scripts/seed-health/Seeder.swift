// Writes workouts with routes into a simulator's Health store, for building and testing
// HealthKit sync without an iPhone or an Apple Watch (apps/ios/docs/ROADMAP.md phase 7c).
// Never shipped: HoldMyTrack itself asks only to read workouts and routes (ADR-0017), and the
// write permission stays with this separate app. Built and run by ../seed-health.sh, which says
// how; this file is the whole app.
//
// Traps found building it on the iOS 27.2 simulator:
// - The entitlements go in the binary's __TEXT,__entitlements section, as Xcode does for a
//   simulator build; an ad-hoc signature carrying them makes the launch fail with no process.
//   HealthKit also wants application-identifier among them, or every request fails with
//   "Missing application-identifier entitlement".
// - iOS 27 ends an app with no scene lifecycle at launch, so this is a SwiftUI App.
// - Allow tapped with the sheet's switches off is a refusal HealthKit keeps; neither a
//   reinstall nor relaunching brings the sheet back. Tap Select All first.

import CoreLocation
import HealthKit
import SwiftUI

@main
struct HealthSeeder: App {
    var body: some Scene {
        WindowGroup { Text("Health Seeder").task { await seedHealth() } }
    }
}

let store = HKHealthStore()
let workoutType = HKObjectType.workoutType()
let routeType = HKSeriesType.workoutRoute()

func say(_ line: String) {
    print("seed-health: \(line)")
    fflush(stdout)
}

/// A workout to write: its type, when, and its route as chunks of fixes, each chunk one
/// insertRouteData call; routes holds one array per HKWorkoutRoute attached to it.
struct Seed {
    let name: String
    let type: HKWorkoutActivityType
    let start: Date
    let end: Date
    let routes: [[CLLocation]]
}

@MainActor
func seedHealth() async {
    let args = Array(CommandLine.arguments.dropFirst())
    let mode = args.first ?? "seed"
    guard HKHealthStore.isHealthDataAvailable() else { return finish("Health isn't available here", code: 1) }
    do {
        try await store.requestAuthorization(toShare: [workoutType, routeType], read: [workoutType, routeType])
    } catch {
        return finish("access failed: \(error.localizedDescription)", code: 1)
    }
    if store.authorizationStatus(for: workoutType) != .sharingAuthorized || store.authorizationStatus(for: routeType) != .sharingAuthorized {
        return finish("""
        writing was refused. Turn Workouts and Workout Routes on for Health Seeder in the Health app \
        (profile › Apps), or erase the simulator's content, then run again and tap Select All before Allow.
        """, code: 1)
    }
    do {
        switch mode {
        case "clear":
            say("deleted \(try await clear()) of this seeder's workouts")
        case "list":
            try await list()
        case "seed":
            let gpx = gpxSeeds()
            for seed in builtInSeeds() + gpx { try await write(seed) }
            say("wrote \(builtInSeeds().count) built-in workouts and \(gpx.count) from GPX files")
        default:
            return finish("unknown mode \(mode): seed, clear or list", code: 2)
        }
    } catch {
        return finish("failed: \(error.localizedDescription)", code: 1)
    }
    finish("done", code: 0)
}

func finish(_ line: String, code: Int32) {
    say(line)
    exit(code)
}

// MARK: - The built-in cases

/// One workout per case HealthKit sync has to handle (apps/ios/docs/ROADMAP.md 7c.2, 7c.3),
/// each named in its log line. Places are apart so only "overlap" overlaps anything.
func builtInSeeds() -> [Seed] {
    let day: TimeInterval = 86_400
    let now = Date()
    func at(_ daysAgo: Double, hour: Double = 9) -> Date {
        Calendar.current.startOfDay(for: now.addingTimeInterval(-daysAgo * day)).addingTimeInterval(hour * 3600)
    }
    func loop(_ lat: Double, _ lon: Double, from start: Date, points: Int, every seconds: TimeInterval = 5,
              radius: Double = 0.01, altitude: Bool = true) -> [CLLocation] {
        (0..<points).map { i in
            let a = Double(i) / Double(max(points - 1, 1)) * 2 * .pi
            return CLLocation(coordinate: .init(latitude: lat + radius * sin(a), longitude: lon + radius * 1.5 * cos(a)),
                              altitude: altitude ? 20 + 15 * sin(a * 3) : 0, horizontalAccuracy: 5,
                              verticalAccuracy: altitude ? 3 : -1, course: -1, speed: -1,
                              timestamp: start.addingTimeInterval(Double(i) * seconds))
        }
    }
    func seed(_ name: String, _ type: HKWorkoutActivityType, _ start: Date, _ routes: [[CLLocation]], minutes: Double? = nil) -> Seed {
        let last = routes.flatMap { $0 }.map(\.timestamp).max()
        let end = minutes.map { start.addingTimeInterval($0 * 60) } ?? last ?? start.addingTimeInterval(3600)
        return Seed(name: name, type: type, start: start, end: end, routes: routes)
    }
    let walk = at(2)
    let ride = at(8)
    let rideFixes = loop(52.09, 5.12, from: ride, points: 720, every: 5, radius: 0.04)
    return [
        seed("walk", .walking, walk, [loop(52.37, 4.89, from: walk, points: 600)]),
        seed("overlap", .running, walk.addingTimeInterval(600), [loop(52.372, 4.892, from: walk.addingTimeInterval(600), points: 300)]),
        seed("run-no-altitude", .running, at(5), [loop(51.92, 4.48, from: at(5), points: 500, altitude: false)]),
        // A pause makes a second route on the same workout.
        seed("ride-two-routes", .cycling, ride, [Array(rideFixes[..<360]), Array(rideFixes[360...]).map {
            CLLocation(coordinate: $0.coordinate, altitude: $0.altitude, horizontalAccuracy: 5, verticalAccuracy: 3,
                       course: -1, speed: -1, timestamp: $0.timestamp.addingTimeInterval(600))
        }]),
        seed("hike", .hiking, at(11), [loop(50.85, 5.69, from: at(11), points: 1_500, every: 6, radius: 0.03)]),
        seed("no-route", .traditionalStrengthTraining, at(12), [], minutes: 45),
        seed("one-point", .walking, at(13), [loop(52.16, 4.49, from: at(13), points: 1)], minutes: 20),
        seed("swim-open-water", .swimming, at(16), [loop(52.30, 4.75, from: at(16), points: 200, radius: 0.004)]),
        seed("ski", .downhillSkiing, at(30), [loop(47.13, 10.27, from: at(30), points: 800, radius: 0.02)]),
        seed("too-many-points", .cycling, at(40), [loop(51.44, 5.48, from: at(40), points: 50_001, every: 1, radius: 0.08)]),
        seed("day-89", .walking, at(89), [loop(53.22, 6.57, from: at(89), points: 300)]),
        seed("day-91", .walking, at(91), [loop(53.20, 5.80, from: at(91), points: 300)]),
    ]
}

// MARK: - GPX files

/// Each .gpx in Documents/gpx as a workout, moved to a day in the last 90 so sync lists it,
/// keeping its time of day and spacing: the first file 3 days ago, then one every 4 days.
func gpxSeeds() -> [Seed] {
    let folder = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("gpx")
    let files = ((try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? [])
        .filter { $0.pathExtension.lowercased() == "gpx" }
        .sorted { $0.lastPathComponent < $1.lastPathComponent }
    return files.enumerated().compactMap { index, file in
        guard let data = try? Data(contentsOf: file) else { return nil }
        let parsed = GPX(data)
        guard let first = parsed.fixes.first?.timestamp else {
            say("skipped \(file.lastPathComponent): no timed points")
            return nil
        }
        let day = Calendar.current.startOfDay(for: Date().addingTimeInterval(-Double(3 + index * 4) * 86_400))
        let shift = day.timeIntervalSince(Calendar.current.startOfDay(for: first))
        let fixes = parsed.fixes.map {
            CLLocation(coordinate: $0.coordinate, altitude: $0.altitude, horizontalAccuracy: 5,
                       verticalAccuracy: $0.verticalAccuracy, course: -1, speed: -1, timestamp: $0.timestamp.addingTimeInterval(shift))
        }
        return Seed(name: file.lastPathComponent, type: activity(parsed.type), start: fixes.first!.timestamp,
                    end: fixes.last!.timestamp, routes: [fixes])
    }
}

/// A GPX <type> as HealthKit's nearest type; anything unknown is .other.
func activity(_ type: String?) -> HKWorkoutActivityType {
    switch type?.lowercased() ?? "" {
    case "walking", "walk": .walking
    case "running", "run", "trail_running": .running
    case "cycling", "biking", "ride", "mountain_biking": .cycling
    case "hiking", "hike": .hiking
    case "swimming": .swimming
    case "skiing", "alpine_skiing": .downhillSkiing
    case "cross_country_skiing": .crossCountrySkiing
    case "rowing": .rowing
    case "paddling", "kayaking": .paddleSports
    case "sailing": .sailing
    default: .other
    }
}

final class GPX: NSObject, XMLParserDelegate {
    private(set) var fixes: [CLLocation] = []
    private(set) var type: String?
    private var lat = 0.0, lon = 0.0
    private var ele: Double?
    private var time: Date?
    private var text = ""
    private var inPoint = false
    private let iso = ISO8601DateFormatter()
    private let isoFraction: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()

    init(_ data: Data) {
        super.init()
        let parser = XMLParser(data: data)
        parser.delegate = self
        parser.parse()
    }

    func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName: String?,
                attributes: [String: String] = [:]) {
        text = ""
        if name == "trkpt" {
            inPoint = true
            lat = Double(attributes["lat"] ?? "") ?? 0
            lon = Double(attributes["lon"] ?? "") ?? 0
            ele = nil
            time = nil
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) { text += string }

    func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        switch name {
        case "ele" where inPoint: ele = Double(value)
        case "time" where inPoint: time = iso.date(from: value) ?? isoFraction.date(from: value)
        case "type" where !inPoint && type == nil: type = value
        case "trkpt":
            inPoint = false
            if let time {
                fixes.append(CLLocation(coordinate: .init(latitude: lat, longitude: lon), altitude: ele ?? 0,
                                        horizontalAccuracy: 5, verticalAccuracy: ele == nil ? -1 : 3,
                                        course: -1, speed: -1, timestamp: time))
            }
        default: break
        }
    }
}

// MARK: - HealthKit

func write(_ seed: Seed) async throws {
    let config = HKWorkoutConfiguration()
    config.activityType = seed.type
    config.locationType = seed.routes.isEmpty ? .indoor : .outdoor
    let builder = HKWorkoutBuilder(healthStore: store, configuration: config, device: nil)
    try await builder.beginCollection(at: seed.start)
    try await builder.endCollection(at: seed.end)
    guard let workout = try await builder.finishWorkout() else { throw SeedError.noWorkout(seed.name) }
    for fixes in seed.routes {
        let route = HKWorkoutRouteBuilder(healthStore: store, device: nil)
        // In chunks, as a watch hands them over; a route of one call this long is slow to write.
        for chunk in stride(from: 0, to: fixes.count, by: 1_000) {
            try await route.insertRouteData(Array(fixes[chunk..<min(chunk + 1_000, fixes.count)]))
        }
        try await route.finishRoute(with: workout, metadata: nil)
    }
    let points = seed.routes.map(\.count)
    say("\(seed.name): \(workout.uuid) \(seed.start.formatted(date: .abbreviated, time: .shortened)), routes \(points)")
}

enum SeedError: LocalizedError {
    case noWorkout(String)
    var errorDescription: String? {
        switch self {
        case .noWorkout(let name): "HealthKit made no workout for \(name)"
        }
    }
}

/// This seeder's own workouts and routes; HealthKit lets an app delete only what it wrote.
func clear() async throws -> Int {
    let mine = HKQuery.predicateForObjects(from: HKSource.default())
    let routes = try await samples(routeType, mine)
    if !routes.isEmpty { try await store.delete(routes) }
    let workouts = try await samples(workoutType, mine)
    if !workouts.isEmpty { try await store.delete(workouts) }
    return workouts.count
}

/// Every workout in the store, newest first, with its routes' point counts, as HoldMyTrack
/// reads them: what the sync list should show, before the 90-day and 2-point rules.
func list() async throws {
    let workouts = try await samples(workoutType, nil).compactMap { $0 as? HKWorkout }.sorted { $0.startDate > $1.startDate }
    for workout in workouts {
        var counts: [Int] = []
        for case let route as HKWorkoutRoute in try await samples(routeType, HKQuery.predicateForObjects(from: workout)) {
            counts.append(try await fixes(route))
        }
        say("\(workout.startDate.formatted(date: .abbreviated, time: .shortened)) type \(workout.workoutActivityType.rawValue) "
            + "from \(workout.sourceRevision.source.name): routes \(counts)")
    }
    say("\(workouts.count) workouts")
}

func samples(_ type: HKSampleType, _ predicate: NSPredicate?) async throws -> [HKSample] {
    try await withCheckedThrowingContinuation { done in
        store.execute(HKSampleQuery(sampleType: type, predicate: predicate, limit: HKObjectQueryNoLimit, sortDescriptors: nil) { _, found, error in
            if let error { done.resume(throwing: error) } else { done.resume(returning: found ?? []) }
        })
    }
}

func fixes(_ route: HKWorkoutRoute) async throws -> Int {
    try await withCheckedThrowingContinuation { done in
        var count = 0
        store.execute(HKWorkoutRouteQuery(route: route) { _, batch, finished, error in
            if let error { return done.resume(throwing: error) }
            count += batch?.count ?? 0
            if finished { done.resume(returning: count) }
        })
    }
}
