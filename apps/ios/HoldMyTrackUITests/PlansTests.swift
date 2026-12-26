import XCTest

/// Plans (apps/docs/SPEC.md FR-2.15), end to end against the dev stack, on an account with two plans
/// and no tracks, so nothing but a plan answers a tap on the map.
final class PlansTests: XCTestCase {
    private static let shore = "Shoreline ride"

    @MainActor
    func testAPinnedPlanOpensFromTheMapAndBackReturnsThere() throws {
        let (app, _) = try open()
        XCTAssertFalse(app.buttons["planPin"].exists, "no toolbar before a plan is focused")
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = "Plans"
        shot.lifetime = .keepAlways
        add(shot)
        focus(app, Self.shore)
        app.buttons["planPin"].tap()
        XCTAssertTrue(row(app, "Pinned").waitForExistence(timeout: 5), "the pinned row's badge")
        let grip = app.buttons["panelHandle"]
        grip.tap()
        XCTAssertTrue(grip.waitForLabel("Expand the panel", timeout: 5), "folded")
        app.buttons["plansBack"].tap()
        XCTAssertTrue(app.cells["youPlans"].waitForExistence(timeout: 5), "Back goes to You")
        app.cells["youPlans"].tap()
        XCTAssertTrue(grip.waitForLabel("Collapse the panel", timeout: 5), "opened again, the list is up")
        app.buttons["plansBack"].tap()
        XCTAssertTrue(app.cells["youPlans"].waitForExistence(timeout: 5))
        app.tabBars.buttons["tabTracks"].tap()
        XCTAssertTrue(app.staticTexts["panelSummary"].waitForExistence(timeout: 5))
        tapLine(app)
        app.buttons["plansBack"].tap()
        XCTAssertTrue(app.staticTexts["panelSummary"].waitForExistence(timeout: 5), "Back returns to the map")
        XCTAssertTrue(app.tabBars.buttons["tabTracks"].isSelected)
        app.tabBars.buttons["tabYou"].tap()
        XCTAssertTrue(app.cells["youPlans"].waitForExistence(timeout: 5), "You is itself again")
    }

    /// The record button switches to Tracks itself, with no tap on the bar.
    @MainActor
    func testARecordingStartedOnPlansFromTheMapLeavesYouItself() throws {
        let (app, _) = try open()
        focus(app, Self.shore)
        app.buttons["planPin"].tap()
        app.tabBars.buttons["tabTracks"].tap()
        XCTAssertTrue(app.staticTexts["panelSummary"].waitForExistence(timeout: 5))
        tapLine(app)
        let record = app.buttons["record"]
        record.tap()
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Allow While Using App"]
        if allow.waitForExistence(timeout: 3) { allow.tap() }
        XCTAssertTrue(record.waitForLabel("Pause recording", timeout: 10))
        XCTAssertTrue(app.tabBars.buttons["tabTracks"].isSelected)
        app.tabBars.buttons["tabYou"].tap()
        XCTAssertTrue(app.cells["youPlans"].waitForExistence(timeout: 5), "You, not Plans")
        record.press(forDuration: 2.6)
        XCTAssertTrue(record.waitForLabel("Start recording", timeout: 5), "stopped")
    }

    @MainActor
    func testAPlanIsRenamedThenDeleted() throws {
        let (app, account) = try open()
        focus(app, Self.shore)
        app.buttons["planEdit"].tap()
        let name = app.textFields["planName"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText(" 2")
        app.buttons["planSave"].tap()
        XCTAssertTrue(row(app, "\(Self.shore) 2").waitForExistence(timeout: 10))
        XCTAssertEqual(account.plans(), ["\(Self.shore) 2", "Towpath day"])
        app.buttons["planDelete"].tap()
        app.alerts.buttons["Delete"].tap()
        XCTAssertTrue(row(app, Self.shore).waitForNonExistence(timeout: 10))
        XCTAssertFalse(app.buttons["planPin"].exists, "the toolbar goes with it")
        XCTAssertEqual(account.plans(), ["Towpath day"])
    }

    @MainActor
    func testAPlanIsSharedAsGPX() throws {
        let (app, _) = try open()
        focus(app, Self.shore)
        app.buttons["planOpen"].tap()
        XCTAssertTrue(app.cells["openPlanApple"].waitForExistence(timeout: 5))
        app.cells["openPlanGPX"].tap()
        XCTAssertTrue(app.otherElements["ActivityListView"].waitForExistence(timeout: 20), "the share sheet")
    }

    @MainActor
    private func open() throws -> (XCUIApplication, TestAccount) {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: [])
        addTeardownBlock { account.delete() }
        try account.plan("Towpath day", type: "Walking", points: [[-81.60, 41.30], [-81.55, 41.31]])
        try account.plan(Self.shore, type: "Cycling", points: [[-81.80, 41.49], [-81.70, 41.49]])
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        app.tabBars.buttons["tabYou"].tap()
        XCTAssertTrue(app.cells["youPlans"].waitForExistence(timeout: 10))
        app.cells["youPlans"].tap()
        XCTAssertTrue(row(app, Self.shore).waitForExistence(timeout: 10))
        return (app, account)
    }

    /// Down the middle of the map, where the plan's line lies east to west at a height the test
    /// doesn't know, until a tap opens it. Slow enough that no two are a double tap.
    @MainActor
    private func tapLine(_ app: XCUIApplication) {
        for step in 0..<28 where !app.buttons["planPin"].exists {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.2 + Double(step) * 0.02)).tap()
            Thread.sleep(forTimeInterval: 0.6)
        }
        XCTAssertTrue(app.buttons["planPin"].waitForExistence(timeout: 5), "a tap on the pinned plan opens Plans with it focused")
    }

    @MainActor
    private func row(_ app: XCUIApplication, _ text: String) -> XCUIElement {
        app.cells.matching(identifier: "planRow").matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
    }

    @MainActor
    private func focus(_ app: XCUIApplication, _ name: String) {
        row(app, name).tap()
        XCTAssertTrue(app.buttons["planPin"].waitForExistence(timeout: 5), "the focused plan's toolbar")
    }
}

private extension XCUIElement {
    func waitForLabel(_ label: String, timeout: TimeInterval) -> Bool {
        let expected = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label == %@", label), object: self)
        return XCTWaiter().wait(for: [expected], timeout: timeout) == .completed
    }
}
