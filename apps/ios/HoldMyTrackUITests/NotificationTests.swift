import XCTest

/// Notifications end to end against the dev stack (apps/docs/SPEC.md FR-2.13): what ended while the
/// app was behind another pops up on the way back, and the You tab's list holds it. Skipped where
/// no dev stack answers, as on CI.
final class NotificationTests: XCTestCase {
    /// A failure pops up over the bar and stays; a tap opens the list on its file's reason, and
    /// reading it leaves the tab without a badge.
    @MainActor
    func testAFailedUploadPopsUpAndOpensTheListOnItsReason() throws {
        let (app, account) = try signedIn()
        defer { account.delete() }
        XCUIDevice.shared.press(.home)
        try account.addFailing("broken.gpx")
        app.activate()
        let popUp = app.buttons["popUpText"].firstMatch
        XCTAssertTrue(popUp.waitForExistence(timeout: 20))
        // Longer than a success stays.
        sleep(8)
        XCTAssertTrue(popUp.exists, "a failure stays")
        popUp.tap()
        XCTAssertTrue(app.tables["notifications"].waitForExistence(timeout: 10))
        XCTAssertTrue(popUp.waitForNonExistence(timeout: 5), "the pop-up went")
        XCTAssertTrue(app.staticTexts["notificationFileText"].waitForExistence(timeout: 10), "open on the reason")
        XCTAssertTrue(app.buttons["notificationText"].label.contains("broken.gpx"), "the file it names")
        XCTAssertTrue(app.buttons["notificationRead"].waitForNonExistence(timeout: 10), "read by the tap")
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.cells["youNotifications"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.otherElements["youNotificationsCount"].waitForNonExistence(timeout: 20), "no badge left")
    }

    /// A track that landed pops up for a few seconds, counts on You, whose numbers read before it
    /// came include it, and its row opens it on the map.
    @MainActor
    func testAFinishedUploadCountsOnYouAndOpensItsTrack() throws {
        let (app, account) = try signedIn()
        defer { account.delete() }
        app.tabBars.buttons["tabYou"].tap()
        let stat = { (count: Int) in app.descendants(matching: .any)["Tracks, \(count)"].firstMatch }
        XCTAssertTrue(stat(0).waitForExistence(timeout: 10), "no tracks yet")
        app.tabBars.buttons["tabTracks"].tap()
        XCUIDevice.shared.press(.home)
        try account.add("west-side.gpx")
        app.activate()
        let popUp = app.buttons["popUpText"].firstMatch
        XCTAssertTrue(popUp.waitForExistence(timeout: 20))
        XCTAssertTrue(popUp.waitForNonExistence(timeout: 20), "a success goes by itself")
        app.tabBars.buttons["tabYou"].tap()
        XCTAssertTrue(app.cells["youNotifications"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.otherElements["youNotificationsCount"].waitForExistence(timeout: 5), "counted")
        XCTAssertTrue(stat(1).waitForExistence(timeout: 10), "in the numbers")
        app.cells["youNotifications"].tap()
        let row = app.buttons["notificationText"].firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        row.tap()
        XCTAssertTrue(app.otherElements["trackActions"].waitForExistence(timeout: 20), "focused on the map")
    }

    /// A ready download's pop-up opens its page over the list left open on You, without counting that
    /// list as seen: the failure's pop-up stays.
    @MainActor
    func testAReadyDownloadOpensItsPageAndLeavesTheFailure() throws {
        let (app, account) = try signedIn()
        defer { account.delete() }
        app.tabBars.buttons["tabYou"].tap()
        XCTAssertTrue(app.cells["youNotifications"].waitForExistence(timeout: 10))
        app.cells["youNotifications"].tap()
        XCTAssertTrue(app.staticTexts["notificationsEmpty"].waitForExistence(timeout: 10))
        app.tabBars.buttons["tabTracks"].tap()
        XCUIDevice.shared.press(.home)
        try account.addFailing("broken.gpx")
        try account.requestExport()
        app.activate()
        let popUps = app.buttons.matching(identifier: "popUpText")
        let failure = popUps.matching(NSPredicate(format: "label CONTAINS 'broken.gpx'")).firstMatch
        let download = popUps.matching(NSPredicate(format: "NOT label CONTAINS 'broken.gpx'")).firstMatch
        XCTAssertTrue(failure.waitForExistence(timeout: 20))
        XCTAssertTrue(download.waitForExistence(timeout: 5))
        download.tap()
        XCTAssertTrue(app.staticTexts["exportStatus"].waitForExistence(timeout: 10))
        XCTAssertTrue(failure.exists, "the failure stays")
    }

    /// Tapped on the download's own page, its pop-up opens no second one over it.
    @MainActor
    func testADownloadReadyOnItsPageOpensNoSecond() throws {
        let (app, account) = try signedIn()
        defer { account.delete() }
        app.tabBars.buttons["tabYou"].tap()
        XCTAssertTrue(app.cells["youPrivacy"].waitForExistence(timeout: 10))
        app.cells["youPrivacy"].tap()
        XCTAssertTrue(app.cells["downloadData"].waitForExistence(timeout: 10))
        app.cells["downloadData"].tap()
        XCTAssertTrue(app.buttons["requestExport"].waitForExistence(timeout: 10))
        XCUIDevice.shared.press(.home)
        try account.requestExport()
        app.activate()
        let popUp = app.buttons["popUpText"].firstMatch
        XCTAssertTrue(popUp.waitForExistence(timeout: 20))
        popUp.tap()
        XCTAssertTrue(popUp.waitForNonExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["exportStatus"].waitForExistence(timeout: 5))
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.cells["downloadData"].waitForExistence(timeout: 5), "Privacy is right under it")
    }

    /// A success behind the keyboard keeps its time until the keyboard goes.
    @MainActor
    func testAPopUpWaitsForTheKeyboard() throws {
        let (app, account) = try signedIn()
        defer { account.delete() }
        app.tabBars.buttons["tabLibrary"].tap()
        let search = app.textFields["librarySearch"]
        XCTAssertTrue(search.waitForExistence(timeout: 10))
        search.tap()
        // With the Mac's keyboard connected the on-screen one exists below the screen.
        let keyboard = app.keyboards.firstMatch
        let up = keyboard.waitForExistence(timeout: 3) && keyboard.frame.minY < app.frame.maxY - 100
        try XCTSkipUnless(up, "the simulator uses the Mac's keyboard")
        XCUIDevice.shared.press(.home)
        try account.add("west-side.gpx")
        app.activate()
        XCTAssertTrue(keyboard.waitForExistence(timeout: 5), "back with the keyboard")
        let popUp = app.buttons["popUpText"].firstMatch
        XCTAssertTrue(popUp.waitForExistence(timeout: 10))
        sleep(9)
        XCTAssertTrue(popUp.exists, "its time waits")
        search.typeText("\n")
        XCTAssertTrue(keyboard.waitForNonExistence(timeout: 5))
        XCTAssertTrue(popUp.waitForNonExistence(timeout: 12), "and runs again")
    }

    /// With none, the list says what will show up; the demo account has no row for it.
    @MainActor
    func testAnEmptyListSaysWhatShowsUpAndTheDemoHasNone() throws {
        let (app, account) = try signedIn()
        defer { account.delete() }
        app.tabBars.buttons["tabYou"].tap()
        XCTAssertTrue(app.cells["youNotifications"].waitForExistence(timeout: 10))
        app.cells["youNotifications"].tap()
        XCTAssertTrue(app.staticTexts["notificationsEmpty"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["notificationsReadAll"].exists, "nothing to mark")
        app.terminate()
        app.launch()
        XCTAssertTrue(app.buttons["demo"].waitForExistence(timeout: 20))
        app.buttons["demo"].tap()
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 20))
        app.tabBars.buttons["tabYou"].tap()
        XCTAssertTrue(app.cells["youPrivacy"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.cells["youNotifications"].exists, "no Notifications for the demo")
    }

    /// The app signed in to a fresh account with no tracks, its first read of the notifications
    /// done: that one pops nothing up.
    @MainActor
    private func signedIn() throws -> (XCUIApplication, TestAccount) {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: [])
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 20))
        sleep(4)
        return (app, account)
    }
}
