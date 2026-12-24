import Testing

@testable import HoldMyTrackCore

/// What testdata/client-rules/web-session.json leaves out: when Dates' answer moves the camera
/// (root docs/SPEC.md FR-5.12).
struct MapSessionTests {
    private let day = DateFilter(after: "2026-10-05", before: "2026-10-05")

    @Test func datesSetByHandLeaveACameraMovedBeforeTheirAnswer() {
        var session = MapSession()
        session.setDates(day, fly: true)
        #expect(session.fliesToDates(moved: false))
        #expect(!session.fliesToDates(moved: true))
    }

    @Test func aViewOnMapsDayIsFlownToHoweverTheCameraMovedUntilDatesAreSetByHand() {
        var session = MapSession()
        session.viewDay("2026-10-05")
        #expect(session.fliesToDates(moved: true))
        session.setDates(day, fly: true)
        #expect(!session.fliesToDates(moved: true))
    }
}
