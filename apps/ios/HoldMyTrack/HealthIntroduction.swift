import HoldMyTrackCore
import UIKit

/// The banner over the map that names Apple Health and opens Apple Health access, once per phone
/// (apps/ios/docs/SPEC.md FR-3.1): it waits for the tour and its offer, and stays until it's
/// answered or the access screen is opened. For the demo account too, which App Review may use.
@MainActor
enum HealthIntroduction {
    private static let key = "health.introduced"

    /// The UI tests' -hmtTourSeen keeps the banner out of flows about something else, and
    /// -hmtTourReset forgets it was answered, as they do the tour (TourStore).
    private static var seen: Bool = {
        let arguments = ProcessInfo.processInfo.arguments
        if arguments.contains("-hmtTourSeen") { return true }
        if arguments.contains("-hmtTourReset") { UserDefaults.standard.removeObject(forKey: key) }
        return UserDefaults.standard.bool(forKey: key)
    }()

    static func update(_ map: MapViewController, account: Account, tourUp: Bool) {
        let on = RecordingController.defaultStore.healthSource(account: AccountKey.of(email: account.email, isDemo: account.isDemo)).on
        guard HealthAccess.introduced(seen: seen, available: HealthKitAccess.available, on: on, tourUp: tourUp) else {
            return map.hideNotice(.health)
        }
        map.notices.show(MapViewController.Notice.health.rawValue,
                         String(localized: "health.introduction", defaultValue: "Your outdoor workouts from Apple Health can be on your map. You choose which ones.",
                                comment: "The map's banner that introduces Apple Health, once per phone."),
                         actions: [.init(title: HealthAccessViewController.screenTitle, id: "healthIntroduction") { [weak map] in map?.onHealthAccess?() }],
                         onClose: { [weak map] in map.map(done) })
    }

    /// Answered: never again on this phone.
    static func done(_ map: MapViewController) {
        if !seen {
            seen = true
            UserDefaults.standard.set(true, forKey: key)
        }
        map.hideNotice(.health)
    }
}
