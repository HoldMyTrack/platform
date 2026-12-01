import XCTest

/// The Edit window's Route tab, end to end on a fresh account against the dev stack. Skipped
/// where no dev stack answers, as on CI.
final class RouteEditTests: XCTestCase {
    /// Chop and Undo on the map, then a Chop saved, then a Split saved: a second track.
    @MainActor
    func testAChopAndASplitAreSaved() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: ["west-side.gpx"])
        defer { account.delete() }
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        openRouteTab(app)

        // The low knob a third of the way: Chop keeps the rest; Undo brings it back.
        let range = app.otherElements["routeRange"]
        XCTAssertTrue(range.waitForExistence(timeout: 15))
        // Chop is the tool picked first, and with the whole track picked it says why it waits.
        XCTAssertFalse(app.buttons["routeApply"].isEnabled)
        XCTAssertTrue(app.staticTexts["routeReason"].exists)
        moveLowKnob(range, to: 0.33)
        app.buttons["routeApply"].tap()
        attach("Chopped")
        XCTAssertTrue(app.buttons["routeUndo"].isEnabled)
        app.buttons["routeUndo"].tap()
        XCTAssertFalse(app.buttons["routeUndo"].isEnabled)

        moveLowKnob(range, to: 0.25)
        app.buttons["routeApply"].tap()
        app.buttons["editSave"].tap()
        XCTAssertTrue(app.segmentedControls["editTabs"].waitForNonExistence(timeout: 30))
        XCTAssertNotNil(account.routeEdit(account.ids[0])?["keep"], "the chop is saved")
        XCTAssertTrue(account.waitForTracks(1, timeout: 60), "reprocessed")

        // Split at its knob, which starts in the middle: two tracks once both parts are processed.
        openRouteTab(app)
        XCTAssertTrue(range.waitForExistence(timeout: 15))
        app.buttons["routeTool-split"].tap()
        XCTAssertTrue(app.sliders["routeKnob"].exists)
        app.buttons["routeApply"].tap()
        XCTAssertTrue(app.staticTexts.containing(NSPredicate(format: "label BEGINSWITH 'Saving splits'")).firstMatch.exists)
        attach("Split")
        app.buttons["editSave"].tap()
        XCTAssertTrue(app.segmentedControls["editTabs"].waitForNonExistence(timeout: 30))
        XCTAssertTrue(account.waitForTracks(2, timeout: 90), "split in two")
    }

    /// A Bridge saved, then a Break over the same knobs saved: each reprocessed shorter, since a
    /// Bridge's join counts and a Break's gap doesn't (ADR-0050).
    @MainActor
    func testABridgeAndABreakAreSaved() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: ["west-side.gpx"])
        defer { account.delete() }
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        let track = account.ids[0]
        let recorded = try XCTUnwrap(account.distance(track))
        let range = app.otherElements["routeRange"]

        openRouteTab(app)
        XCTAssertTrue(range.waitForExistence(timeout: 15))
        app.buttons["routeTool-bridge"].tap()
        moveLowKnob(range, to: 0.3)
        moveHighKnob(range, to: 0.6)
        app.buttons["routeApply"].tap()
        XCTAssertTrue(app.buttons["routeUndo"].isEnabled, "Bridge is a step")
        attach("Bridged")
        app.buttons["editSave"].tap()
        XCTAssertTrue(app.segmentedControls["editTabs"].waitForNonExistence(timeout: 30))
        XCTAssertNotNil(account.routeEdit(track)?["remove"], "the bridge is saved")
        XCTAssertTrue(account.waitForTracks(1, timeout: 60), "reprocessed")
        let bridged = try XCTUnwrap(account.distance(track))
        XCTAssertLessThan(bridged, recorded)

        openRouteTab(app)
        XCTAssertTrue(range.waitForExistence(timeout: 15))
        app.buttons["routeTool-break"].tap()
        moveLowKnob(range, to: 0.3)
        moveHighKnob(range, to: 0.6)
        app.buttons["routeApply"].tap()
        XCTAssertTrue(app.buttons["routeUndo"].isEnabled, "Break is a step")
        attach("Broken")
        app.buttons["editSave"].tap()
        XCTAssertTrue(app.segmentedControls["editTabs"].waitForNonExistence(timeout: 30))
        XCTAssertNotNil(account.routeEdit(track)?["break"], "the break is saved")
        XCTAssertTrue(account.waitForTracks(1, timeout: 60), "reprocessed")
        XCTAssertLessThan(try XCTUnwrap(account.distance(track)), bridged, "the gap doesn't count")
    }

    /// Add point puts a point where the map is tapped once Apply is pressed, one more on the
    /// count, and Undo takes it back.
    @MainActor
    func testAddAPointOnTheMap() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: ["west-side.gpx"])
        defer { account.delete() }
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        openRouteTab(app)
        XCTAssertTrue(app.otherElements["routeRange"].waitForExistence(timeout: 15))
        sleep(2) // the camera onto the track
        let count = app.staticTexts["routePointCount"]
        let before = count.label
        app.buttons["routeTool-add"].tap()
        app.otherElements["map"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.325)).tap()
        let apply = app.buttons["routeApply"]
        let enabled = NSPredicate(format: "isEnabled == true")
        XCTAssertEqual(XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: enabled, object: apply)], timeout: 5), .completed)
        XCTAssertEqual(count.label, before, "nothing added before Apply")
        apply.tap()
        XCTAssertNotEqual(count.label, before, "a point more")
        attach("Added")
        XCTAssertTrue(app.buttons["routeUndo"].isEnabled, "the add is a step")
        app.buttons["routeUndo"].tap()
        XCTAssertEqual(count.label, before)
    }

    /// Delete point takes out the point at its knob, which a tap on the map moves and › steps;
    /// Move point takes a point dragged on the map where it's let go.
    @MainActor
    func testDeleteAndMoveAPointOnTheMap() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: ["west-side.gpx"])
        defer { account.delete() }
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        openRouteTab(app)
        XCTAssertTrue(app.otherElements["routeRange"].waitForExistence(timeout: 15))
        sleep(2) // the camera onto the track
        let count = app.staticTexts["routePointCount"]
        let readout = app.staticTexts["routeReadout"]
        let before = count.label
        let map = app.otherElements["map"]

        app.buttons["routeTool-delete"].tap()
        let middle = readout.label
        app.buttons["routeStepForward"].tap()
        XCTAssertNotEqual(readout.label, middle, "› steps the knob")
        map.coordinate(withNormalizedOffset: CGVector(dx: 0.1, dy: 0.2)).tap()
        // The map holds a single tap until its double tap can't follow.
        Thread.sleep(forTimeInterval: 0.5)
        let first = readout.label
        map.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.45)).tap()
        Thread.sleep(forTimeInterval: 0.5)
        XCTAssertNotEqual(readout.label, first, "a tap moves the knob to the nearest point")
        app.buttons["routeApply"].tap()
        XCTAssertNotEqual(count.label, before, "a point fewer")
        attach("Deleted")
        app.buttons["routeUndo"].tap()
        XCTAssertEqual(count.label, before)

        // Move point: short drags out from the middle of the track's band, each the other way so
        // a miss, which pans the map, is undone by the next, until one starts on a point.
        app.buttons["routeTool-move"].tap()
        let apply = app.buttons["routeApply"]
        XCTAssertFalse(apply.isEnabled, "nothing to move before a drag")
        let centre = CGVector(dx: 0.5, dy: 0.325)
        func away(_ spot: CGVector) -> CGFloat { hypot(spot.dx - centre.dx, spot.dy - centre.dy) }
        var spots: [CGVector] = []
        for row in stride(from: 0.2, through: 0.45, by: 0.025) {
            for column in stride(from: 0.1, through: 0.9, by: 0.025) { spots.append(CGVector(dx: column, dy: row)) }
        }
        spots.sort { away($0) < away($1) }
        var dir: CGFloat = 1
        for spot in spots where !apply.isEnabled {
            let at = map.coordinate(withNormalizedOffset: spot)
            at.press(forDuration: 0.2, thenDragTo: at.withOffset(CGVector(dx: 24 * dir, dy: 0)), withVelocity: .slow, thenHoldForDuration: 0.3)
            dir = -dir
        }
        XCTAssertTrue(apply.isEnabled, "a drag from a point")
        XCTAssertEqual(count.label, before, "nothing moved before Apply")
        apply.tap()
        XCTAssertTrue(app.buttons["routeUndo"].isEnabled, "the move is a step")
        XCTAssertEqual(count.label, before, "no point fewer")
        attach("Moved")
    }

    @MainActor
    private func openRouteTab(_ app: XCUIApplication) {
        let actions = app.otherElements["trackActions"]
        if !actions.exists {
            app.buttons["panelHandle"].tap()
            let row = app.cells.matching(identifier: "trackRow").firstMatch
            XCTAssertTrue(row.waitForExistence(timeout: 15))
            row.tap()
        }
        let edit = app.buttons["barEdit"]
        XCTAssertTrue(edit.waitForExistence(timeout: 10))
        let enabled = NSPredicate(format: "isEnabled == true")
        XCTAssertEqual(XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: enabled, object: edit)], timeout: 60), .completed)
        edit.tap()
        let tabs = app.segmentedControls["editTabs"]
        XCTAssertTrue(tabs.waitForExistence(timeout: 5))
        tabs.buttons.element(boundBy: 1).tap()
    }

    /// Drags the low knob from the range's start to fraction of its width.
    @MainActor
    private func moveLowKnob(_ range: XCUIElement, to fraction: Double) {
        let start = range.coordinate(withNormalizedOffset: CGVector(dx: 0.04, dy: 0.5))
        start.press(forDuration: 0.1, thenDragTo: range.coordinate(withNormalizedOffset: CGVector(dx: fraction, dy: 0.5)))
    }

    /// Drags the high knob from the range's end to fraction of its width.
    @MainActor
    private func moveHighKnob(_ range: XCUIElement, to fraction: Double) {
        let end = range.coordinate(withNormalizedOffset: CGVector(dx: 0.96, dy: 0.5))
        end.press(forDuration: 0.1, thenDragTo: range.coordinate(withNormalizedOffset: CGVector(dx: fraction, dy: 0.5)))
    }

    @MainActor
    private func attach(_ name: String) {
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }
}
