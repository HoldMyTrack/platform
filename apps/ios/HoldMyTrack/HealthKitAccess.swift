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

    /// Whether Sync leads to Apple Health access: Debug builds only until its workouts are sent
    /// (apps/ios/docs/ROADMAP.md 7c.3), so a release never offers a switch that reads nothing.
    static var offered: Bool {
        #if DEBUG
        true
        #else
        false
        #endif
    }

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

    /// The Health app, where access is changed. iOS opens no page of an app's Health access.
    static func openHealth() {
        if let url = URL(string: "x-apple-health://") { UIApplication.shared.open(url) }
    }
}
