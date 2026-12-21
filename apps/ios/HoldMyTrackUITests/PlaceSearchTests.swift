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
