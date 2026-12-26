import XCTest

/// Apple Health access (apps/ios/docs/ROADMAP.md 7c.1), on a fresh account and on the demo.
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
        XCTAssertTrue(app.staticTexts["healthRationale"].exists, "what is read and why, on the screen")
        XCTAssertTrue(app.descendants(matching: .any)["healthPolicy"].exists)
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

    /// Once the tour is left, a banner names Apple Health and opens its access screen, for the demo
    /// account too, and doesn't come back: there it
    /// says what is read and that syncing needs an account of one's own, with no switch, as Sync does.
    @MainActor
    func testABannerNamesAppleHealthOnceAndTheDemoSeesWhyItCantSync() throws {
        _ = try LaunchTests.requireDevStack(self)
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourReset"]
        app.launch()
        XCTAssertTrue(app.buttons["demo"].waitForExistence(timeout: 10))
        app.buttons["demo"].tap()
        XCTAssertTrue(app.buttons["tourSkip"].waitForExistence(timeout: 20), "the demo's tour comes first")
        let banner = app.buttons["healthIntroduction"]
        XCTAssertFalse(banner.exists, "the banner waits for the tour")
        app.buttons["tourSkip"].tap()
        XCTAssertTrue(banner.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["notice"].label.contains("Apple Health"))
        attach(app, "Apple Health banner")
        banner.tap()

        let notice = app.staticTexts["healthAccountNotice"]
        XCTAssertTrue(notice.waitForExistence(timeout: 5))
        XCTAssertTrue(notice.label.contains("account of your own"), notice.label)
        XCTAssertTrue(app.staticTexts["healthRationale"].exists)
        XCTAssertTrue(app.descendants(matching: .any)["healthPolicy"].exists)
        XCTAssertFalse(app.switches["healthSwitch"].exists, "nothing to switch on")
        XCTAssertFalse(app.staticTexts["healthStatusTitle"].exists)
        attach(app, "Apple Health access, demo")
        app.buttons["healthClose"].tap()
        XCTAssertTrue(banner.waitForNonExistence(timeout: 5), "answered, it's gone")

        app.openSync()
        let line = app.staticTexts["syncHealthLine"]
        XCTAssertTrue(line.waitForExistence(timeout: 5))
        XCTAssertTrue(line.label.contains("account of your own"), line.label)
        XCTAssertFalse(app.buttons["syncHealthRefresh"].exists)
        attach(app, "Sync, demo")
        app.buttons["syncHealthAccess"].tap()
        XCTAssertTrue(notice.waitForExistence(timeout: 5))

        // Launched again as someone who has seen the tour, nothing resets what was answered.
        app.terminate()
        app.launchArguments = []
        app.launch()
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 20))
        XCTAssertFalse(banner.waitForExistence(timeout: 8), "it shows once per phone")
    }

    /// With Apple Health on, Sync reads it and lists its workouts with a route beside the
    /// recordings, each from Apple Health and with no Edit; Refresh reads again. Needs workouts in
    /// the simulator's Health store (apps/ios/scripts/seed-health.sh) and Health's sheet answered,
    /// which openSyncWithAppleHealth does.
    @MainActor
    func testWorkoutsFromAppleHealthAreListedOnSync() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: [])
        defer { account.delete() }
        let app = XCUIApplication()
        let rows = try openSyncWithAppleHealth(app, account)
        attach(app, "\(rows.count) workouts from Apple Health")
        XCTAssertFalse(rows.firstMatch.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Edit'")).firstMatch.exists, "a workout has no Edit")
        XCTAssertTrue(rows.firstMatch.staticTexts.matching(NSPredicate(format: "label ENDSWITH 'From Apple Health'")).firstMatch.exists)
        app.buttons["syncHealthRefresh"].tap()
        XCTAssertTrue(waitForRead(app))
    }

    /// Nothing is ticked when Sync opens; Select all ticks every workout and Select none unticks
    /// them; one ticked and added is sent, unticked, listed as on its way and then gone from the
    /// list once it's on the account.
    @MainActor
    func testATickedWorkoutIsSentAndLandsOnTheAccount() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: [])
        defer { account.delete() }
        let app = XCUIApplication()
        let rows = try openSyncWithAppleHealth(app, account)
        let line = app.staticTexts["syncTicked"]
        // Every workout listed, those below the sheet's fold included, as the bar counts them.
        let listed = try XCTUnwrap(Int(line.label.split(separator: " ")[3]), line.label)
        XCTAssertTrue(line.label.hasPrefix("Ticked: 0 of \(listed)"), line.label)
        XCTAssertFalse(app.buttons["syncAdd"].isEnabled, "nothing ticked, nothing to add")

        app.buttons["syncSelectAll"].tap()
        XCTAssertTrue(line.label.hasPrefix("Ticked: \(listed) of \(listed)"), line.label)
        XCTAssertEqual(app.buttons["syncSelectAll"].label, "Select none")
        app.buttons["syncSelectAll"].tap()
        XCTAssertTrue(line.label.hasPrefix("Ticked: 0 of"), line.label)

        let first = rows.firstMatch
        let title = first.staticTexts.firstMatch.label
        first.buttons["syncTick"].tap()
        XCTAssertTrue(line.label.hasPrefix("Ticked: 1 of \(listed)"), line.label)
        attach(app, "One workout ticked")
        app.buttons["syncAdd"].tap()
        let results = app.cells["syncResults"]
        XCTAssertTrue(results.waitForExistence(timeout: 30), "the send's summary")
        XCTAssertTrue(results.staticTexts.firstMatch.label.hasPrefix("Sent: 1."), results.staticTexts.firstMatch.label)
        attach(app, "Sent")
        XCTAssertTrue(account.waitForTracks(1, timeout: 60), "the workout is a track on the account")
        let stillThere = app.cells.matching(identifier: "workoutRow").containing(NSPredicate(format: "label == %@", title))
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: NSPredicate(format: "count == 0"), object: stillThere)], timeout: 20), .completed,
                       "landed, \(title) leaves the list")
    }

    /// Signs in as account, opens Sync from the empty map, turns Apple Health on, answering
    /// Health's sheet if it shows, and waits for the first read: the workout rows. Skips when the
    /// simulator's Health store has no workout with a route.
    @MainActor
    private func openSyncWithAppleHealth(_ app: XCUIApplication, _ account: TestAccount) throws -> XCUIElementQuery {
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
        XCTAssertTrue(waitForRead(app), app.staticTexts["syncHealthLine"].label)
        let rows = app.cells.matching(identifier: "workoutRow")
        guard rows.count > 0 else {
            throw XCTSkip("No workouts with a route in the simulator's Health store: run apps/ios/scripts/seed-health.sh")
        }
        return rows
    }

    @MainActor
    private func waitForRead(_ app: XCUIApplication) -> Bool {
        let read = NSPredicate(format: "label BEGINSWITH 'Apple Health · read'")
        return XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: read, object: app.staticTexts["syncHealthLine"])], timeout: 60) == .completed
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
