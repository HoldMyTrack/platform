import Foundation
import HoldMyTrackCore
import Testing

@testable import HoldMyTrack

/// The panel's counts and moments as Android writes them (apps/docs/SPEC.md FR-2.7), in
/// the test run's English.
@MainActor
struct PanelFormatTests {
    private let format = PanelFormat(account: Account(email: "a@b.c", isDemo: false, emailVerified: true, country: "US", unitSystem: "metric"))

    @Test func aCountIsPluralAndGrouped() {
        #expect(format.trackCount(1) == "1 track")
        #expect(format.trackCount(6) == "6 tracks")
        #expect(format.trackCount(1234) == "1,234 tracks")
    }

    @Test func aFiguresSpacesDontBreak() {
        #expect(PanelFormat.whole("9h 46m") == "9h\u{00A0}46m")
        #expect(PanelFormat.whole(format.trackCount(1234)) == "1,234\u{00A0}tracks")
        #expect(PanelFormat.whole("43m") == "43m")
    }

    @Test func aRadiusIsInTheAccountsUnits() {
        #expect(format.radius(2000) == "2,000 m")
        let imperial = PanelFormat(account: Account(email: "a@b.c", isDemo: false, emailVerified: true, country: "US", unitSystem: "imperial"))
        #expect(imperial.radius(2000) == "6,562 ft")
    }

    @Test func theFooterCountsTheCheckedAndTheirDistance() {
        #expect(format.checkedFooter(count: 2, meters: 2_400) == "2 checked · \(format.totalDistance(2_400))")
        #expect(format.checkedFooter(count: 1234, meters: 0).hasPrefix("1,234 checked · "))
    }

    @Test func theFooterNamesAFocusedTrackAndItsDistance() {
        #expect(format.focusedFooter(label: "Morning run", meters: 5_200) == "“Morning run” · \(format.totalDistance(5_200))")
    }

    @Test func aMomentJoinsTheDateAndTimeWithAComma() throws {
        let utc = try #require(TimeZone(identifier: "UTC"))
        let moment = PanelFormat.dateTime(Date(timeIntervalSince1970: 1_790_000_000), zone: utc)
        // iOS writes a narrow no-break space before PM.
        #expect(moment == "Sep 21, 2026, 2:13\u{202F}PM", "Android’s form, without iOS’s “at”")
    }

    @Test func aStartNobodyGaveATimeIsItsDateAlone() {
        func track(dateOnly: Bool, name: String? = nil) -> Track {
            Track(id: "a", startedAt: "2009-07-04T04:00:00Z", dateOnly: dateOnly, timezone: "America/New_York", trackType: "walking", name: name)
        }
        #expect(format.startedAt(track(dateOnly: true)) == "Jul 4, 2009")
        #expect(format.label(track(dateOnly: true)) == "Jul 4, 2009")
        #expect(format.label(track(dateOnly: true, name: "Lake loop")) == "Lake loop")
        #expect(format.startedAt(track(dateOnly: false)) == "Jul 4, 2009, 12:00\u{202F}AM")
    }
}
