import XCTest

/// Apple Health access (apps/ios/docs/ROADMAP.md 7c.1) on a fresh account.
final class HealthTests: XCTestCase {
    /// Sync says Apple Health is off and leads to its access screen, where the switch starts off;
    /// switched on, Health's sheet asks for workouts and routes, and once answered the screen is
    /// ready to read and says where access is changed. Health keeps the answer per app, so on a
    /// simulator that answered before the sheet doesn't show again.
    @MainActor
    func testAppleHealthIsOffUntilSwitchedOnThenAsksForWorkoutsAndRoutes() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: [])
        defer { account.delete() }
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        // A new account's empty map points to Sync.
        let toSync = app.buttons["noticeAction"]
        XCTAssertTrue(toSync.waitForExistence(timeout: 10))
        toSync.tap()

        let line = app.staticTexts["syncHealthLine"]
        XCTAssertTrue(line.waitForExistence(timeout: 5))
        XCTAssertTrue(line.label.contains("off"), line.label)
        app.buttons["syncHealthAccess"].tap()

        let toggle = app.switches["healthSwitch"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 5))
        XCTAssertEqual(toggle.value as? String, "0", "off at first")
        XCTAssertEqual(app.staticTexts["healthStatusTitle"].label, "Off")
        attach(app, "Apple Health off")

        toggle.tap()
        // Health's sheet runs in its own process but shows in the app's hierarchy, with stable ids.
        let allow = app.buttons["UIA.Health.Allow.Button"]
        if allow.waitForExistence(timeout: 5) {
            attach(app, "Health's sheet")
            let asked = app.cells.matching(NSPredicate(format: "identifier BEGINSWITH 'UIA.Health.Read.' OR identifier BEGINSWITH 'UIA.Health.Write.'"))
            XCTAssertEqual(Set(asked.allElementsBoundByIndex.map(\.identifier)),
                           ["UIA.Health.Read.Workouts.SwitchCell", "UIA.Health.Read.WorkoutRoutes.SwitchCell"], "workouts and routes, read only")
            app.cells["UIA.Health.AuthSheet.AllCategoryButton"].tap()
            allow.tap()
            // iOS 27 then asks how far back to share: all of it, as the list reaches back 90 days.
            let all = app.cells.containing(.staticText, identifier: "All Recorded Data and Future Data").firstMatch
            if all.waitForExistence(timeout: 5) {
                attach(app, "Health's data range")
                all.tap()
                app.buttons.matching(NSPredicate(format: "label == 'Allow'")).firstMatch.tap()
            }
        }
        XCTAssertTrue(labelled(app.staticTexts["healthStatusTitle"], "Ready to read", timeout: 10))
        XCTAssertTrue(app.staticTexts["healthHint"].exists, "where access is changed, since Health never says")
        XCTAssertEqual(app.switches["healthSwitch"].value as? String, "1")
        attach(app, "Apple Health on")

        app.buttons["healthClose"].tap()
        let on = NSPredicate(format: "label BEGINSWITH 'Apple Health · ' OR label == 'Reading Apple Health…'")
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: on, object: line)], timeout: 10), .completed, line.label)
    }

    /// With Apple Health on, Sync reads it and lists its workouts with a route beside the
    /// recordings, each from Apple Health and with no Edit; Refresh reads again. Needs workouts in
    /// the simulator's Health store (apps/ios/scripts/seed-health.sh) and Health's sheet answered,
    /// which the test above does.
    @MainActor
    func testWorkoutsFromAppleHealthAreListedOnSync() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: [])
        defer { account.delete() }
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        let toSync = app.buttons["noticeAction"]
        XCTAssertTrue(toSync.waitForExistence(timeout: 15))
        toSync.tap()
        app.buttons["syncHealthAccess"].tap()
        let toggle = app.switches["healthSwitch"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 5))
        toggle.tap()
        let allow = app.buttons["UIA.Health.Allow.Button"]
        if allow.waitForExistence(timeout: 3) {
            app.cells["UIA.Health.AuthSheet.AllCategoryButton"].tap()
            allow.tap()
            let all = app.cells.containing(.staticText, identifier: "All Recorded Data and Future Data").firstMatch
            if all.waitForExistence(timeout: 5) {
                all.tap()
                app.buttons.matching(NSPredicate(format: "label == 'Allow'")).firstMatch.tap()
            }
        }
        XCTAssertTrue(labelled(app.staticTexts["healthStatusTitle"], "Ready to read", timeout: 10))
        app.buttons["healthClose"].tap()

        let line = app.staticTexts["syncHealthLine"]
        let read = NSPredicate(format: "label BEGINSWITH 'Apple Health · read'")
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: read, object: line)], timeout: 60), .completed, line.label)
        let fromHealth = app.cells.matching(identifier: "workoutRow")
        guard fromHealth.count > 0 else {
            throw XCTSkip("No workouts with a route in the simulator's Health store: run apps/ios/scripts/seed-health.sh")
        }
        attach(app, "\(fromHealth.count) workouts from Apple Health")
        XCTAssertFalse(fromHealth.firstMatch.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Edit'")).firstMatch.exists, "a workout has no Edit")
        XCTAssertTrue(fromHealth.firstMatch.staticTexts.matching(NSPredicate(format: "label ENDSWITH 'From Apple Health'")).firstMatch.exists)
        app.buttons["syncHealthRefresh"].tap()
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: read, object: line)], timeout: 60), .completed, line.label)
        Thread.sleep(forTimeInterval: 3)
        attach(app, "Sync after Refresh")
    }

    @MainActor
    private func labelled(_ element: XCUIElement, _ label: String, timeout: TimeInterval) -> Bool {
        let wait = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label == %@", label), object: element)
        return XCTWaiter.wait(for: [wait], timeout: timeout) == .completed
    }

    @MainActor
    private func attach(_ app: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }
}
