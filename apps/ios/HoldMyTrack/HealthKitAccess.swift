import HealthKit
import HoldMyTrackCore
import UIKit

/// The app's one HKHealthStore and what it asks for: workouts and their routes, read only, and
/// nothing else (ADR-0017). Where access stands is HealthAccess's.
@MainActor
enum HealthKitAccess {
    static let store = HKHealthStore()
    /// Every type the app reads; the entitlement and Info.plist name no others.
    static let readTypes: Set<HKObjectType> = [HKObjectType.workoutType(), HKSeriesType.workoutRoute()]

    static var available: Bool { HKHealthStore.isHealthDataAvailable() }

    /// Whether Health's sheet was answered for readTypes. A refusal reads the same as a grant.
    static func asked() async -> Bool {
        guard available else { return false }
        let status = try? await store.statusForAuthorizationRequest(toShare: [], read: readTypes)
        return status == .unnecessary
    }

    /// Health's sheet, when it hasn't been answered; it shows nothing once it has.
    static func request() async {
        guard available else { return }
        try? await store.requestAuthorization(toShare: [], read: readTypes)
    }

    static func readiness(_ source: HealthSource) async -> HealthAccess.Readiness {
        HealthAccess.readiness(available: available, on: source.on, asked: source.on ? await asked() : false)
    }

    /// Every workout started in the last 90 days with a route, as Sync rows (HealthSync.row),
    /// newest first. Only while Sync shows: the caller cancels it when Sync goes.
    static func readWorkouts(now: Date = Date()) async throws -> [RecordedTrack] {
        let since = HKQuery.predicateForSamples(withStart: now.addingTimeInterval(-HealthSync.window), end: nil)
        let newest = [NSSortDescriptor(key: HKSampleSortIdentifierStartDate, ascending: false)]
        let workouts = try await samples(HKObjectType.workoutType(), since, sort: newest).compactMap { $0 as? HKWorkout }
        var rows: [RecordedTrack] = []
        for workout in workouts {
            try Task.checkCancellation()
            var routes: [[RecordedPoint]] = []
            for case let route as HKWorkoutRoute in try await samples(HKSeriesType.workoutRoute(), HKQuery.predicateForObjects(from: workout)) {
                routes.append(try await fixes(route))
            }
            if let row = HealthSync.row(id: workout.uuid.uuidString, type: workout.workoutActivityType, start: workout.startDate,
                                        end: workout.endDate, duration: workout.duration, routes: routes, pauses: pauses(workout), now: now) {
                rows.append(row)
            }
        }
        return rows
    }

    /// What reading a ticked workout's route again found.
    enum Reread {
        case found([RecordedPoint])
        /// No longer in Apple Health.
        case gone
        /// There, with no route to be had: access taken back, or fewer than two points.
        case refused
    }

    /// A kept row's route, read again by the workout's UUID to send: a route goes as read, never
    /// as drawn.
    static func reread(_ id: String) async throws -> Reread {
        guard let uuid = UUID(uuidString: id) else { return .gone }
        let found = try await samples(HKObjectType.workoutType(), HKQuery.predicateForObject(with: uuid))
        guard let workout = found.first as? HKWorkout else { return .gone }
        var routes: [[RecordedPoint]] = []
        for case let route as HKWorkoutRoute in try await samples(HKSeriesType.workoutRoute(), HKQuery.predicateForObjects(from: workout)) {
            routes.append(try await fixes(route))
        }
        let points = HealthSync.stretched(routes: routes, pauses: pauses(workout))
        return points.count >= HealthSync.minPoints ? .found(points) : .refused
    }

    /// The workout's pauses, from its events (HealthSync.pauses).
    private static func pauses(_ workout: HKWorkout) -> [(start: Date, end: Date)] {
        HealthSync.pauses((workout.workoutEvents ?? []).map { ($0.type, $0.dateInterval.start) }, end: workout.endDate)
    }

    private static func samples(_ type: HKSampleType, _ predicate: NSPredicate, sort: [NSSortDescriptor]? = nil) async throws -> [HKSample] {
        try await withCheckedThrowingContinuation { done in
            store.execute(HKSampleQuery(sampleType: type, predicate: predicate, limit: HKObjectQueryNoLimit, sortDescriptors: sort) { _, found, error in
                if let error { done.resume(throwing: error) } else { done.resume(returning: found ?? []) }
            })
        }
    }

    /// A route's fixes, which HealthKit hands over in batches; elevation only where one was measured.
    private static func fixes(_ route: HKWorkoutRoute) async throws -> [RecordedPoint] {
        try await withCheckedThrowingContinuation { done in
            var points: [RecordedPoint] = []
            store.execute(HKWorkoutRouteQuery(route: route) { _, batch, finished, error in
                if let error { return done.resume(throwing: error) }
                points += (batch ?? []).map {
                    RecordedPoint(lat: $0.coordinate.latitude, lon: $0.coordinate.longitude,
                                  ele: $0.verticalAccuracy >= 0 ? $0.altitude : nil, time: $0.timestamp)
                }
                if finished { done.resume(returning: points) }
            })
        }
    }

    /// The Health app, where access is changed. iOS opens no page of an app's Health access.
    static func openHealth() {
        if let url = URL(string: "x-apple-health://") { UIApplication.shared.open(url) }
    }
}
