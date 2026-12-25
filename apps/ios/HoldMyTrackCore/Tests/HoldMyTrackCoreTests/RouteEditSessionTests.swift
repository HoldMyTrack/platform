import Foundation
import Testing

@testable import HoldMyTrackCore

/// One Edit route session (root docs/SPEC.md FR-5.7, FR-5.9), as the web's RouteEditor runs it.
/// What each tool would do is the shared cases' (edit-route-tool.json); this covers the session
/// around them: picking a tool, where its knobs sit and go, Apply, Undo and Reset, and the drawing.
struct RouteEditSessionTests {
    /// Five points a second apart along a meridian.
    private let points = (0..<5).map { RoutePoint(lon: 10, lat: 50 + Double($0) * 0.001, t: 1000 * ($0 + 1)) }

    @Test func chopStartsWithTheKnobsAtTheEndsAndSaysWhyItWaits() {
        let session = RouteEditSession(points: points, base: nil)
        #expect(session.tool == .chop)
        #expect(session.knobs(in: session.visible) == (0, 4))
        #expect(session.outcome == .reason(.wholeTrack))
        #expect(!session.changed)
    }

    @Test func applyingChopPutsTheKnobsBackAndUndoBringsTheTrackBack() {
        var session = RouteEditSession(points: points, base: nil)
        session.setKnobs(lo: 1, hi: 3)
        session.apply()
        #expect(session.visible.map(\.t) == [2000, 3000, 4000])
        #expect(session.pending == RouteEdit(keep: TimeSpan(2000, 4000)))
        #expect(session.knobs(in: session.visible) == (0, 2), "a range tool's knobs go back to the ends")
        session.undo()
        #expect(session.visible.count == 5)
        #expect(!session.changed)
    }

    @Test func theKnobThatMovedIsTheOneTheArrowsStep() {
        var session = RouteEditSession(points: points, base: nil)
        session.setKnobs(lo: 0, hi: 3)
        #expect(session.active == .hi)
        session.step(-1)
        #expect(session.knobs(in: session.visible) == (0, 2))
        session.setKnobs(lo: 1, hi: 2)
        session.step(1)
        session.step(1)
        #expect(session.knobs(in: session.visible) == (2, 2), "the start knob stops at the end knob")
    }

    @Test func aTapMovesTheNearerRangeKnob() {
        var session = RouteEditSession(points: points, base: nil)
        session.tap(lon: 10.0001, lat: 50.0031)
        #expect(session.knobs(in: session.visible) == (0, 3))
        #expect(session.active == .hi)
        session.tap(lon: 10, lat: 50.001)
        #expect(session.knobs(in: session.visible) == (1, 3))
        #expect(session.active == .lo)
    }

    @Test func aPointAddedWhereASectionWasBridgedStaysAndBringsNoRemovedPointBack() {
        var bridged = RouteEditSession(points: points, base: nil)
        bridged.pick(.bridge)
        bridged.setKnobs(lo: 0, hi: 4)
        bridged.apply()
        for var session in [bridged, RouteEditSession(points: points, base: bridged.pending)] {
            session.pick(.add)
            session.tap(lon: 10.001, lat: 50.002)
            session.apply()
            #expect(session.visible.map(\.t) == [1000, 3001, 5000], "3000 is a removed point's moment")
            #expect(session.visible[1].lon == 10.001)
        }
    }

    @Test func aPointToolStartsInTheMiddleAndStaysOnItsPointAfterApply() {
        var session = RouteEditSession(points: points, base: nil)
        session.pick(.delete)
        #expect(session.state.at == 2)
        session.apply()
        #expect(session.visible.map(\.t) == [1000, 2000, 4000, 5000])
        #expect(session.state.at == 2, "the deleted point's next one, so a run of points goes a tap at a time")
        session.undo()
        #expect(session.state.at == 2, "and back on its own point after Undo")
    }

    @Test func addPointStartsInsideASegmentAndPlacesWhereTheMapWasTapped() {
        var session = RouteEditSession(points: points, base: nil)
        session.pick(.add)
        #expect(session.state.at == 2.5)
        session.step(1)
        #expect(session.state.at == 3.5)
        session.tap(lon: 10.001, lat: 50.0015)
        #expect(session.state.at == 1.5)
        guard case .op(.add(let t, let lon, _)) = session.outcome else { return #expect(Bool(false)) }
        #expect(t == 2500 && lon == 10.001)
        session.setAt(2)
        #expect(session.state.at == 2.5, "a knob let go on a point moves into the segment after it")
    }

    @Test func moveWaitsForApply() {
        var session = RouteEditSession(points: points, base: nil)
        session.pick(.move)
        #expect(session.outcome == .reason(.moveDrag))
        session.drag(2000, lon: 10.12345678, lat: 50.00149999)
        #expect(session.state.at == 1, "the knob goes to the dragged point")
        #expect(!session.changed)
        session.apply()
        #expect(session.pending?.move[2000] == [10.123457, 50.0015])
    }

    @Test func aSplitHoldsBackTheOtherToolsAndTheKnobs() {
        var session = RouteEditSession(points: points, base: nil)
        session.pick(.split)
        session.apply()
        #expect(session.splitAt == 3000)
        #expect(session.pending == nil, "a split isn't part of the edit")
        #expect(session.outcome == .reason(.splitUsed))
        session.pick(.chop)
        #expect(session.outcome == .reason(.splitMade))
        session.setKnobs(lo: 1, hi: 3)
        #expect(session.knobs(in: session.visible) == (0, 4), "the knobs wait too")
        session.undo()
        #expect(session.splitAt == nil)
    }

    @Test func resetIsAStepOverTheSavedEditAndDropsATappedPlace() {
        var session = RouteEditSession(points: points, base: RouteEdit(drop: [3000]))
        #expect(session.canReset)
        session.pick(.add)
        session.tap(lon: 10.001, lat: 50.0015)
        session.reset()
        #expect(session.pending == nil)
        #expect(session.changed)
        #expect(session.place == nil)
        session.undo()
        #expect(session.visible.count == 4)
    }

    @Test func theDrawingShowsWhatApplyWouldDo() {
        func shape(_ session: RouteEditSession) -> RouteEditDrawing.Shape {
            let s = session.stretched
            return RouteEditDrawing.shape(s.points, starts: s.starts, session.drawing)
        }
        var session = RouteEditSession(points: points, base: nil)
        session.setKnobs(lo: 1, hi: 3)
        let chop = shape(session)
        #expect(chop.lines.map(\.role) == ["removed", "kept", "removed"])
        #expect(chop.points.map(\.removed) == [true, false, false, false, true])
        #expect(chop.knobs.map(\.point.t) == [2000, 4000])
        session.pick(.bridge)
        let bridge = shape(session)
        #expect(bridge.lines.map(\.role) == ["kept", "removed", "kept", "added"])
        #expect(bridge.points.map(\.removed) == [false, false, true, false, false])
        session.pick(.breakAt)
        #expect(shape(session).lines.map(\.role) == ["kept", "removed", "kept"], "no line joins the knobs")
        session.setKnobs(lo: 1, hi: 2)
        #expect(shape(session).lines.map(\.role) == ["kept", "removed", "kept"], "knobs on neighbours dim the segment between")
        session.pick(.delete)
        session.setAt(2)
        let delete = shape(session)
        #expect(delete.cross?.t == 3000)
        #expect(delete.lines.map(\.role) == ["kept", "removed", "kept", "added"])
        session.pick(.split)
        #expect(shape(session).lines.map(\.role) == ["kept", "second"])
        // A stretch starting at 3: the lines stop at the gap before it.
        let gapped = RouteEditSession(points: points, starts: [0, 3], base: nil)
        #expect(shape(gapped).lines.map { $0.coordinates.count } == [3, 2])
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
