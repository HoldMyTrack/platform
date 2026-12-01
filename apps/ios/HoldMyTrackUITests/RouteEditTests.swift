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
        moveLowKnob(range, to: 0.33)
        app.buttons["routeChop"].tap()
        attach("Chopped")
        XCTAssertTrue(app.buttons["routeUndo"].isEnabled)
        app.buttons["routeUndo"].tap()
        XCTAssertFalse(app.buttons["routeUndo"].isEnabled)

        moveLowKnob(range, to: 0.25)
        app.buttons["routeChop"].tap()
        app.buttons["editSave"].tap()
        XCTAssertTrue(app.segmentedControls["editTabs"].waitForNonExistence(timeout: 30))
        XCTAssertNotNil(account.routeEdit(account.ids[0])?["keep"], "the chop is saved")
        XCTAssertTrue(account.waitForTracks(1, timeout: 60), "reprocessed")

        // Split at a knob: two tracks once both parts are processed.
        openRouteTab(app)
        XCTAssertTrue(range.waitForExistence(timeout: 15))
        moveLowKnob(range, to: 0.5)
        app.buttons["routeSplit"].tap()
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
        moveLowKnob(range, to: 0.3)
        moveHighKnob(range, to: 0.6)
        app.buttons["routeBridge"].tap()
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
        moveLowKnob(range, to: 0.3)
        moveHighKnob(range, to: 0.6)
        app.buttons["routeBreak"].tap()
        XCTAssertTrue(app.buttons["routeUndo"].isEnabled, "Break is a step")
        attach("Broken")
        app.buttons["editSave"].tap()
        XCTAssertTrue(app.segmentedControls["editTabs"].waitForNonExistence(timeout: 30))
        XCTAssertNotNil(account.routeEdit(track)?["break"], "the break is saved")
        XCTAssertTrue(account.waitForTracks(1, timeout: 60), "reprocessed")
        XCTAssertLessThan(try XCTUnwrap(account.distance(track)), bridged, "the gap doesn't count")
    }

    /// Add point puts a point where the map is tapped, one more on the count, and Undo takes it
    /// back.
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
        app.buttons["routeAddPoint"].tap()
        app.otherElements["map"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.325)).tap()
        let changed = NSPredicate(format: "label != %@", before)
        XCTAssertEqual(XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: changed, object: count)], timeout: 5), .completed, "a point more")
        attach("Added")
        XCTAssertTrue(app.buttons["routeUndo"].isEnabled, "the add is a step")
        app.buttons["routeUndo"].tap()
        XCTAssertEqual(count.label, before)
    }

    /// Delete point takes out the point tapped on the map; Move point drags one.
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
        let before = count.label

        // A grid of taps over the map above the sheet until one lands on a point.
        app.buttons["routeDeletePoint"].tap()
        let map = app.otherElements["map"]
        var hit: XCUICoordinate?
        // The camera centres the track in the band above the sheet, so the search starts there and
        // works outward, hitting within a few taps instead of sweeping from a corner.
        let rows: [CGFloat] = Array(stride(from: 0.2, through: 0.45, by: 0.025))
        let columns: [CGFloat] = Array(stride(from: 0.1, through: 0.9, by: 0.025))
        let centre = CGVector(dx: 0.5, dy: 0.325)
        func away(_ spot: CGVector) -> CGFloat { hypot(spot.dx - centre.dx, spot.dy - centre.dy) }
        var spots: [CGVector] = []
        for row in rows {
            for column in columns { spots.append(CGVector(dx: column, dy: row)) }
        }
        spots.sort { away($0) < away($1) }
        for spot in spots {
            let at = map.coordinate(withNormalizedOffset: spot)
            at.tap()
            // The map holds a single tap until its double tap can't follow, so the count changes a
            // moment after the tap returns; the wait also keeps the next tap from being a double tap.
            Thread.sleep(forTimeInterval: 0.5)
            if count.label != before {
                hit = at
                break
            }
        }
        let point = try XCTUnwrap(hit, "a tap on the track deletes a point")
        attach("Deleted")
        // Undo takes each delete back, however many taps landed.
        let undo = app.buttons["routeUndo"]
        var steps = 0
        while undo.isEnabled {
            undo.tap()
            steps += 1
        }
        XCTAssertGreaterThan(steps, 0)
        XCTAssertEqual(count.label, before)

        // The same place pressed and dragged in Move point mode: one step, no point fewer.
        app.buttons["routeMovePoint"].tap()
        point.press(forDuration: 0.2, thenDragTo: point.withOffset(CGVector(dx: 60, dy: 30)))
        XCTAssertTrue(app.buttons["routeUndo"].isEnabled, "the move is a step")
        XCTAssertEqual(count.label, before)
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
