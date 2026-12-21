import XCTest

/// The map's place search (apps/docs/SPEC.md FR-2.14), end to end against the dev stack, whose
/// server asks Nominatim or answers from its outlines: a country is found either way. Skipped
/// where no dev stack answers, as on CI.
final class PlaceSearchTests: XCTestCase {
    @MainActor
    func testASearchAsksOnSearchAndAPickedPlaceMovesTheMapWithTheListFollowing() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base)
        defer { account.delete() }
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        let summary = app.staticTexts["panelSummary"]
        XCTAssertTrue(summary.waitForExistence(timeout: 30))
        let listed = summary.label

        // First in the top row, before the mode toggle.
        let open = app.buttons["placeSearch"]
        XCTAssertTrue(open.exists)
        XCTAssertLessThan(open.frame.minX, app.otherElements["modes"].frame.minX)
        open.tap()
        let field = app.textFields["placeSearchField"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        // Typing alone asks nothing; the keyboard's Search key does.
        field.typeText("Italy")
        XCTAssertFalse(app.otherElements["placeSearchResults"].exists)
        field.typeText("\n")
        let place = app.buttons["placeSearchPlace"].firstMatch
        XCTAssertTrue(place.waitForExistence(timeout: 20))
        XCTAssertTrue((app.textViews["placeSearchSource"].value as? String)?.contains("OpenStreetMap") == true)
        attach("Results")

        // An answer shows only under the text it asked for.
        field.typeText("n")
        XCTAssertTrue(place.waitForNonExistence(timeout: 5))
        field.typeText(XCUIKeyboardKey.delete.rawValue)
        XCTAssertTrue(place.waitForExistence(timeout: 5))

        // A pick closes the search and flies there; the list follows, as it does a pan.
        place.tap()
        XCTAssertTrue(field.waitForNonExistence(timeout: 5))
        XCTAssertTrue(summary.waitForLabel(notEqualTo: listed, timeout: 30), "the list follows the map to Italy")
        attach("Picked")

        // Open again, the search is still there; Cancel ends it.
        open.tap()
        XCTAssertEqual(field.value as? String, "Italy")
        XCTAssertTrue(place.waitForExistence(timeout: 5))
        app.buttons["placeSearchCancel"].tap()
        XCTAssertTrue(field.waitForNonExistence(timeout: 5))
        open.tap()
        XCTAssertNotEqual(field.value as? String, "Italy")
        XCTAssertFalse(place.exists)
    }

    /// Edit empties the search once its window is up; one whose track can't be opened leaves it.
    @MainActor
    func testEditEmptiesTheSearchOnlyOnceItOpens() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: ["west-side.gpx"])
        defer { account.delete() }
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        app.buttons["panelHandle"].tap()
        let row = app.cells.matching(identifier: "trackRow").firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 30))
        row.tap()
        let open = app.buttons["placeSearch"]
        let field = app.textFields["placeSearchField"]
        let veil = app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.4))

        // Typed and never sent, which counts as a search too.
        open.tap()
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.typeText("Berea")
        veil.tap()
        XCTAssertTrue(field.waitForNonExistence(timeout: 5))
        app.buttons["barEdit"].tap()
        XCTAssertTrue(app.textFields["editName"].waitForExistence(timeout: 10))
        app.navigationBars.buttons["Cancel"].tap()
        XCTAssertTrue(open.waitForExistence(timeout: 5))
        open.tap()
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        XCTAssertNotEqual(field.value as? String, "Berea", "Edit emptied it")

        field.typeText("Berea")
        veil.tap()
        XCTAssertTrue(field.waitForNonExistence(timeout: 5))
        try account.deleteTrack(account.ids[0])
        app.buttons["barEdit"].tap()
        let alert = app.alerts.firstMatch
        XCTAssertTrue(alert.waitForExistence(timeout: 10), "the track can't be opened")
        alert.buttons.firstMatch.tap()
        XCTAssertTrue(open.waitForExistence(timeout: 5))
        open.tap()
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        XCTAssertEqual(field.value as? String, "Berea", "an Edit that didn't open keeps it")
    }

    /// A Private location empties the search once its editor is up; one that's gone leaves it.
    @MainActor
    func testAPrivateLocationEmptiesTheSearchOnlyOnceItOpens() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: ["west-side.gpx"])
        defer { account.delete() }
        let gone = try account.addPrivateLocation("Gone")
        _ = try account.addPrivateLocation("Kept")
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        let open = app.buttons["placeSearch"]
        let field = app.textFields["placeSearchField"]
        let veil = app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.4))
        XCTAssertTrue(open.waitForHittable(timeout: 10))
        open.tap()
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.typeText("Berea")
        veil.tap()
        XCTAssertTrue(field.waitForNonExistence(timeout: 5))

        try openPrivateLocation("Gone", app) { try account.deletePrivateLocation(gone) }
        XCTAssertTrue(open.waitForHittable(timeout: 15), "the map comes back with no editor")
        open.tap()
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        XCTAssertEqual(field.value as? String, "Berea", "one that didn't open keeps it")
        veil.tap()
        XCTAssertTrue(field.waitForNonExistence(timeout: 5))

        try openPrivateLocation("Kept", app)
        XCTAssertTrue(app.otherElements["locationEditor"].waitForExistence(timeout: 15))
        app.buttons["locationCancel"].tap()
        XCTAssertTrue(open.waitForHittable(timeout: 10))
        open.tap()
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        XCTAssertNotEqual(field.value as? String, "Berea", "its editor emptied it")
    }

    /// Taps the location's row on Privacy, once listed and after meanwhile.
    @MainActor
    private func openPrivateLocation(_ name: String, _ app: XCUIApplication, meanwhile: () throws -> Void = {}) rethrows {
        app.tabBars.buttons["tabYou"].tap()
        let privacy = app.cells["youPrivacy"]
        XCTAssertTrue(privacy.waitForExistence(timeout: 10))
        privacy.tap()
        let row = app.cells.containing(.staticText, identifier: name).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        try meanwhile()
        row.tap()
    }

    @MainActor
    private func attach(_ name: String) {
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }
}

private extension XCUIElement {
    func waitForLabel(notEqualTo label: String, timeout: TimeInterval) -> Bool {
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label != %@", label), object: self)
        return XCTWaiter.wait(for: [gone], timeout: timeout) == .completed
    }
}
