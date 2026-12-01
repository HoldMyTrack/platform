import Foundation
import Testing

@testable import HoldMyTrackCore

/// One Edit route session (root docs/SPEC.md FR-5.7, FR-5.9), as Android's TrackEditor runs it.
struct RouteEditSessionTests {
    /// Five points a second apart along a meridian.
    private let points = (0..<5).map { RoutePoint(lon: 10, lat: 50 + Double($0) * 0.001, t: 1000 * ($0 + 1)) }

    @Test func theKnobsStartAtTheEndsAndOfferNothingToChop() {
        let session = RouteEditSession(points: points, base: nil)
        #expect(session.knobs(in: session.visible) == (0, 4))
        #expect(session.chopOp == nil)
        #expect(session.splitIndex == nil)
        #expect(!session.changed)
    }

    @Test func choppingKeepsTheKnobsStretchAndUndoBringsItBack() {
        var session = RouteEditSession(points: points, base: nil)
        session.setKnobs(lo: 1, hi: 3)
        session.chop()
        #expect(session.visible.map(\.t) == [2000, 3000, 4000])
        #expect(session.pending == RouteEdit(keep: TimeSpan(2000, 4000)))
        #expect(session.knobs(in: session.visible) == (0, 2), "a step puts the knobs back at the ends")
        session.undo()
        #expect(session.visible.count == 5)
        #expect(!session.changed)
    }

    @Test func theKnobsFollowTheirPointsWhenAnotherIsDeleted() {
        var session = RouteEditSession(points: points, base: nil)
        session.drop(1000)
        session.setKnobs(lo: 1, hi: 2)
        let visible = session.visible
        #expect(visible[session.knobs(in: visible).lo].t == 3000)
    }

    @Test func aTrackKeepsTwoPoints() {
        var session = RouteEditSession(points: Array(points.prefix(2)), base: nil)
        session.drop(1000)
        #expect(!session.changed)
    }

    @Test func oneMovedKnobSplitsAndTheOtherToolsWaitForUndo() {
        var session = RouteEditSession(points: points, base: nil)
        session.setKnobs(lo: 2, hi: 4)
        #expect(session.splitIndex == 2)
        session.split()
        #expect(session.splitAt == 3000)
        #expect(session.pending == nil, "a split isn't part of the edit")
        #expect(session.chopOp == nil && session.bridgeOp == nil && session.breakOp == nil && session.splitIndex == nil)
        session.drop(4000)
        #expect(session.visible.count == 5, "point tools wait while a split is made")
        session.undo()
        #expect(session.splitAt == nil)
    }

    @Test func resetIsAStepOverTheSavedEdit() {
        var session = RouteEditSession(points: points, base: RouteEdit(drop: [3000]))
        #expect(session.canReset)
        session.reset()
        #expect(session.pending == nil)
        #expect(session.changed)
        session.undo()
        #expect(session.visible.count == 4)
    }

    @Test func aMoveIsRoundedToTheServersPrecision() {
        var session = RouteEditSession(points: points, base: nil)
        session.move(2000, lon: 10.12345678, lat: 50.00149999)
        #expect(session.pending?.move[2000] == [10.123457, 50.0015])
    }

    @Test func theDrawingDashesWhatChopBridgeOrBreakWouldTakeOut() {
        let chop = RouteEditDrawing.shape(points, lo: 1, hi: 3, preview: .chop, split: nil)
        #expect(chop.lines.map(\.role) == ["preview", "kept", "preview"])
        #expect(chop.points.map(\.removed) == [true, false, false, false, true])
        #expect(chop.knobs.map(\.t) == [2000, 4000])
        let bridge = RouteEditDrawing.shape(points, lo: 1, hi: 3, preview: .bridge, split: nil)
        #expect(bridge.lines.map(\.role) == ["kept", "kept", "kept", "preview"])
        #expect(bridge.points.map(\.removed) == [false, false, true, false, false])
        let gap = RouteEditDrawing.shape(points, lo: 1, hi: 3, preview: .breakAt, split: nil)
        #expect(gap.lines.map(\.role) == ["kept", "kept", "preview"], "no line joins the knobs")
        // A stretch starting at 3: the lines stop at the gap before it.
        let stretched = RouteEditDrawing.shape(points, starts: [0, 3], lo: 0, hi: 4, preview: .chop, split: nil)
        #expect(stretched.lines.map { $0.points.map(\.t) } == [[1000, 2000, 3000], [4000, 5000]])
        let split = RouteEditDrawing.shape(points, lo: 2, hi: 4, preview: .chop, split: 2)
        #expect(split.lines.map(\.role) == ["kept", "second"])
        #expect(split.knobs.map(\.t) == [3000])
        #expect(split.points.map(\.second) == [false, false, false, true, true])
    }

    @Test func breakLeavesAGapAndAddPutsAPointOnTheNearestLine() {
        var session = RouteEditSession(points: points, base: nil)
        session.setKnobs(lo: 1, hi: 3)
        session.breakAt()
        #expect(session.pending == RouteEdit(breaks: [TimeSpan(2000, 4000)]))
        #expect(session.stretched.starts == [0, 2])
        session.add(lon: points[0].lon, lat: points[0].lat)
        #expect(session.visible.count == 5, "the gap's ends kept, a point added before it")
        session.drop(session.visible[1].t)
        #expect(session.pending?.add.isEmpty == true, "deleting an added point takes its add away")
    }

    @Test func deleteKeepsAStretchOfTwo() {
        var session = RouteEditSession(points: Array(points.prefix(3)), starts: [0, 2], base: nil)
        session.drop(1000)
        #expect(!session.changed, "the only line's point stays")
    }

    @Test func availabilityIsTheServersAnswerForOneTrack() {
        let ok = Track(id: "a", startedAt: "", trackType: "ride")
        let pending = Track(id: "b", startedAt: "", trackType: "ride", routeEdit: "pending", photosBlock: "no_original")
        #expect(EditAvailability.route([ok]) == nil)
        #expect(EditAvailability.route([ok, pending]) == .checkOne)
        #expect(EditAvailability.route([pending]) == .pending)
        #expect(EditAvailability.photos([pending]) == .noOriginal)
        #expect(EditAvailability.route([Track(id: "c", startedAt: "", trackType: "ride", routeEdit: "from_the_future")]) == nil)
    }
}
