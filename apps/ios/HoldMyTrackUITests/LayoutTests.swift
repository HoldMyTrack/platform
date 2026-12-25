import XCTest

/// Every tab's sheet, half open and open all the way: what it shows first starts right under the
/// grip, and what it shows last ends above the tab bar. Android's LayoutFlowsTest checks the
/// same; #872 was a band of empty sheet that pushed Trips' list under the tab bar.
final class LayoutTests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = true
    }

    @MainActor
    func testEveryTabsSheetStartsUnderItsGripAndEndsAboveTheTabBar() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base)
        defer { account.delete() }
        try account.trip("Lakeside")
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))

        XCTAssertTrue(app.staticTexts["panelSummary"].waitForExistence(timeout: 10))
        creditShows(app, "as the app opens")
        // The line empties and comes back as the list reads again.
        drag(app, toY: 0.98)
        sleep(2)
        creditShows(app, "after a drag")
        fits(app, "Tracks", first: app.staticTexts["panelSummary"], last: app.staticTexts["panelFooter"])
        app.tabBars.buttons["tabTrips"].tap()
        fits(app, "Trips", first: app.cells["tripFolder"].firstMatch, last: app.tables["tripsList"])
        app.tabBars.buttons["tabLibrary"].tap()
        fits(app, "Library", first: app.textFields["librarySearch"], last: app.tables["libraryList"])
        app.openSync()
        fits(app, "Sync", first: app.buttons["syncBack"], last: app.tables["sync"])

        // UIKit lifts the bar in landscape.
        app.tabBars.buttons["tabTracks"].tap()
        half(app)
        XCUIDevice.shared.orientation = .landscapeLeft
        defer { XCUIDevice.shared.orientation = .portrait }
        sleep(2)
        check(app, "Tracks, landscape", first: app.staticTexts["panelSummary"], last: app.staticTexts["panelFooter"])
        let row = app.tables["trackList"].cells.firstMatch
        XCTAssertLessThanOrEqual(row.frame.maxY, app.staticTexts["panelFooter"].frame.minY, "Tracks, landscape: its first row is whole")
    }

    /// The open tab's sheet at half and then all the way up, back to half after.
    @MainActor
    private func fits(_ app: XCUIApplication, _ tab: String, first: XCUIElement, last: XCUIElement) {
        half(app)
        check(app, "\(tab), half open", first: first, last: last)
        drag(app, toY: 0.05)
        check(app, "\(tab), open all the way", first: first, last: last)
        half(app)
    }

    @MainActor
    private func check(_ app: XCUIApplication, _ when: String, first: XCUIElement, last: XCUIElement) {
        guard first.waitForExistence(timeout: 10) else { return XCTFail("\(when): what it shows first isn't there") }
        guard last.waitForExistence(timeout: 10) else { return XCTFail("\(when): what it shows last isn't there") }
        sleep(1)
        let handle = app.buttons["panelHandle"].frame
        let gap = first.frame.minY - handle.maxY
        print("\(when): \(gap) pt under the grip")
        XCTAssertTrue((0..<Self.gripGap).contains(gap), "\(when): starts under the grip, \(gap) pt")
        let bar = app.tabBars.firstMatch.frame.minY
        // Half a point for the frames' rounding.
        XCTAssertLessThanOrEqual(last.frame.maxY, bar + 0.5, "\(when): ends above the tab bar")
    }

    /// The map's credit, above the closed sheet.
    @MainActor
    private func creditShows(_ app: XCUIApplication, _ when: String) {
        let credit = app.buttons["About this map"]
        XCTAssertTrue(credit.waitForExistence(timeout: 5), "\(when): the map's credit is there")
        sleep(1)
        XCTAssertLessThanOrEqual(credit.frame.maxY, app.buttons["panelHandle"].frame.minY + 0.5, "\(when): the map's credit is above the sheet")
    }

    /// Half open: closed with a drag, then the grip's tap, which opens it to half.
    @MainActor
    private func half(_ app: XCUIApplication) {
        let handle = app.buttons["panelHandle"]
        drag(app, toY: 0.98)
        if handle.label == "Expand the panel" { handle.tap() }
        let opened = NSPredicate(format: "label != %@", "Expand the panel")
        XCTAssertEqual(XCTWaiter.wait(for: [expectation(for: opened, evaluatedWith: handle)], timeout: 5), .completed, "half open")
        sleep(1)
    }

    /// A drag, not swipeUp, which the grip takes as a tap.
    @MainActor
    private func drag(_ app: XCUIApplication, toY y: CGFloat) {
        let handle = app.buttons["panelHandle"]
        XCTAssertTrue(handle.waitForExistence(timeout: 5))
        handle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            .press(forDuration: 0.2, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: y)))
        sleep(1)
    }

    private static let gripGap: CGFloat = 24
}
