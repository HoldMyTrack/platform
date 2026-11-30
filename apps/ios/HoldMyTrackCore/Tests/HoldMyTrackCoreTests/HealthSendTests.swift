import Foundation
import Testing

@testable import HoldMyTrackCore

/// Sending ticked workouts (apps/ios/docs/ROADMAP.md 7c.3).
struct HealthSendTests {
    private let t0 = Date(timeIntervalSince1970: 1_800_000_000)

    private func workout(_ id: String, hours: Double = 0, points: Int = 100, sent: Bool = false) -> RecordedTrack {
        RecordedTrack(id: id, startedAt: t0.addingTimeInterval(hours * 3600), endedAt: t0.addingTimeInterval(hours * 3600 + 600),
                      movingSeconds: 600, meters: 1000, type: "walking", points: [], sent: sent, pointCount: points, source: HealthSync.source)
    }

    private func recording(_ id: String) -> RecordedTrack {
        RecordedTrack(id: id, startedAt: t0, endedAt: t0, movingSeconds: 0, meters: 0, type: "walking", points: [])
    }

    @Test func onlyWorkoutsShownNotHiddenAndNotOnTheirWayAreTickable() {
        let list = SyncList.of([recording("rec")], workouts: [workout("a", hours: 1), workout("b", hours: 2), workout("c", hours: 3, sent: true)],
                               hidden: ["b"], showHidden: true, types: [], inFlight: [])
        #expect(HealthSend.tickable(list, hidden: ["b"]).map(\.id) == ["a"])
        #expect(HealthSend.sendable(list, hidden: ["b"], ticked: ["a", "b", "c", "rec"]).map(\.id) == ["a"], "nothing unticked, hidden or on its way is sent")
    }

    @Test func selectAllTicksEveryRowOrUnticksWhenAllAre() {
        let rows = [workout("a"), workout("b")]
        #expect(HealthSend.toggledAll([], tickable: rows) == ["a", "b"])
        #expect(HealthSend.toggledAll(["a"], tickable: rows) == ["a", "b"])
        #expect(HealthSend.toggledAll(["a", "b", "x"], tickable: rows) == ["x"], "a tick on a row not shown is left alone")
        #expect(HealthSend.toggledAll([], tickable: []) == [])
    }

    @Test func selectAllShowsOnlyWhereAddTickedDoesAndStaysWhileSending() {
        let rows = [workout("a"), workout("b")]
        #expect(HealthSend.selectAll(tickable: rows, ticked: [], readable: false, sending: false) == nil, "no Add ticked, no Select all")
        #expect(HealthSend.selectAll(tickable: [], ticked: [], readable: true, sending: false) == nil)
        #expect(HealthSend.selectAll(tickable: rows, ticked: ["a"], readable: true, sending: false) == .init(none: false, enabled: true))
        #expect(HealthSend.selectAll(tickable: rows, ticked: ["a", "b"], readable: true, sending: false) == .init(none: true, enabled: true))
        #expect(HealthSend.selectAll(tickable: [], ticked: [], readable: true, sending: true) == .init(none: false, enabled: false),
                "kept, disabled, while the sent rows are on their way")
    }

    @Test func twoTickedCopiesOfOneWalkAreCounted() {
        let a = workout("a"), b = workout("b"), c = workout("c")
        let similar = ["a": [b], "b": [a], "c": [workout("z")]]
        #expect(HealthSend.doubled([a, b, c], similar: similar) == 2)
        #expect(HealthSend.doubled([a, c], similar: similar) == 0, "a double left unticked isn't counted")
    }

    @Test func batchesHoldTwentyFiveTracksOrTwentyThousandPoints() {
        let small = (0..<30).map { (id: "s\($0)", points: 100) }
        #expect(HealthSend.batches(small).map(\.count) == [25, 5])
        let big = [(id: "a", points: 12_000), (id: "b", points: 9_000), (id: "c", points: 100)]
        #expect(HealthSend.batches(big) == [["a", "b"], ["c"]])
        #expect(HealthSend.batches([]).isEmpty)
    }

    @Test func theServersAnswerIsSortedAndAMissingOneIsRefused() {
        let v = HealthSend.verdicts(["a", "b", "c", "d"], results: [
            (id: "a", status: "enqueued", error: nil), (id: "b", status: "already_processed", error: nil),
            (id: "c", status: "rejected", error: "too short"),
        ])
        #expect(v.landed == ["a", "b"])
        #expect(v.refused == ["c": .server("too short"), "d": .server(nil)])
    }

    @Test func theRouteGoesAsReadWithElevationOnlyWhereMeasured() {
        let points = [RecordedPoint(lat: 1, lon: 2, ele: 5, time: t0), RecordedPoint(lat: 1.1, lon: 2.1, ele: nil, time: t0.addingTimeInterval(1))]
        let json = HealthSend.track(id: "w", type: "cycling", points: points)
        #expect(json.externalID == "w")
        #expect(json.trackType == "cycling")
        #expect(json.name == nil)
        #expect(json.points.map(\.elevationM) == [5, nil])
    }

    @Test func aSentWorkoutIsOnItsWayThenLeavesOrComesBack() {
        let read = HealthRead(checkedAt: t0, workouts: [workout("a"), workout("b"), workout("c")], found: 3)
        let sending = read.sending(["a", "b"])
        #expect(sending.workouts.map(\.sent) == [true, true, false])
        let settled = sending.settled(landed: ["a"], failed: ["b"])
        #expect(settled.workouts.map(\.id) == ["b", "c"])
        #expect(settled.workouts.map(\.sent) == [false, false])
        #expect(settled.found == 3)
    }
}
