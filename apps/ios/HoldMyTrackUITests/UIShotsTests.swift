import XCTest

/// A screenshot of every `apps/docs/ui-states.json` entry this app can reach on the demo account, or
/// on a test account where the demo can't change what a state needs (testD_Account, testE_Pager, testF_Notifications, testG_Plans),
/// attached under its id for `make ui-compare` to put beside Android's. Runs only when asked
/// (`TEST_RUNNER_HMT_UI_SHOTS=1`), so `make e2e-ios` skips it.
final class UIShotsTests: XCTestCase {
    /// The theme, the Layers and Places menus and the export window as a new install has them,
    /// whatever an earlier run or a person picked: Android's shots start there too.
    private static let choices = [
        "-theme", "system", "-map.satellite", "NO", "-map.roads", "<true/>", "-map.showLayers", "<true/>",
        "-map.showPlaces", "<true/>", "-map.toggles", "{}", "-map.spots", "()", "-export.showStats", "NO"
    ]

    /// The simulator's appearance before the test, or nil when the test was skipped.
    private var appearance: XCUIDevice.Appearance?

    override func setUpWithError() throws {
        continueAfterFailure = true
        guard ProcessInfo.processInfo.environment["HMT_UI_SHOTS"] == "1" else { throw XCTSkip("ui-compare only") }
        appearance = XCUIDevice.shared.appearance
        XCUIDevice.shared.appearance = .light
    }

    override func tearDown() {
        XCUIDevice.shared.orientation = .portrait
        if let appearance { XCUIDevice.shared.appearance = appearance }
    }

    @MainActor
    func testA_Default() throws {
        let app = try launch()
        shot("sign-in")
        demo(app)
        let handle = app.buttons["panelHandle"]
        app.tabBars.buttons["tabTracks"].tap()
        heights(app, "tracks")
        half(app)
        let row = app.cells.matching(identifier: "trackRow").firstMatch
        if row.waitForExistence(timeout: 10) {
            row.tap()
            _ = app.otherElements["trackActions"].waitForExistence(timeout: 10)
            settle()
            shot("track-focused")
            app.buttons["barInfo"].tap()
            _ = app.staticTexts["Moving time"].waitForExistence(timeout: 10)
            settle()
            shot("track-info")
            if app.otherElements["trackInfo"].exists { app.navigationBars.buttons.firstMatch.tap() }
            settle()
            if !handle.isHittable || handle.label == "Expand the panel" { half(app) }
            // The focused row's tile: it alone is checked.
            row.buttons["rowTile"].tap()
            _ = app.otherElements["trackActions"].waitForExistence(timeout: 5)
            settle()
            shot("tracks-checked")
            if app.buttons["selectMenu"].exists { PanelTests.uncheckAll(app) }
            settle()
        }

        app.buttons["modeFog"].tap()
        settle(4)
        shot("fog")
        app.buttons["modeFog"].tap()
        settle()
        shot("fog-levels")
        // A tap on the map could open a Fog place's popup, so where Fog's button is, which can't be
        // tapped by name under the open menu's catcher.
        app.buttons["modeFog"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        settle()
        app.buttons["modeNormal"].tap()
        settle()

        for (button, name) in [("layers", "layers-menu"), ("places", "places-menu")] {
            app.buttons[button].tap()
            settle()
            shot(name)
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.5)).tap()
            settle()
        }
        app.buttons["export"].tap()
        _ = app.otherElements["exportViewfinder"].waitForExistence(timeout: 10)
        settle()
        shot("export")
        if app.buttons["exportClose"].exists { app.buttons["exportClose"].tap() }
        settle()
        // The demo's search answers from the outlines, so a region is found without Nominatim.
        app.buttons["placeSearch"].tap()
        let search = app.textFields["placeSearchField"]
        if search.waitForExistence(timeout: 5) {
            search.typeText("Ohio\n")
            _ = app.buttons["placeSearchPlace"].firstMatch.waitForExistence(timeout: 15)
            settle()
            shot("place-search")
            app.buttons["placeSearchCancel"].tap()
            settle()
        }

        app.tabBars.buttons["tabTrips"].tap()
        heights(app, "trips")
        half(app)
        let folder = app.cells["tripFolder"].firstMatch
        if folder.waitForExistence(timeout: 10) {
            folder.tap()
            settle()
            shot("trips-folded")
            folder.tap()
        }

        app.tabBars.buttons["tabLibrary"].tap()
        heights(app, "library")
        half(app)
        if app.buttons["librarySync"].waitForExistence(timeout: 5) {
            app.buttons["librarySync"].tap()
            heights(app, "sync")
            if app.buttons["syncBack"].exists { app.buttons["syncBack"].tap() }
        }

        app.tabBars.buttons["tabYou"].tap()
        settle()
        shot("you")
        for (cell, name) in [("youPrivacy", "privacy"), ("youSettings", "settings")] {
            guard app.cells[cell].waitForExistence(timeout: 5) else { continue }
            app.cells[cell].tap()
            settle(name == "settings" ? 6 : 4)
            shot(name)
            app.navigationBars.buttons.element(boundBy: 0).tap()
            settle()
        }
    }

    @MainActor
    func testB_Landscape() throws {
        let app = try launch()
        demo(app)
        XCUIDevice.shared.orientation = .landscapeLeft
        settle(3)
        halves(app, "landscape")
    }

    @MainActor
    func testC_Large() throws {
        let app = try launch(extra: ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryXXXL"])
        demo(app)
        halves(app, "large")
        app.tabBars.buttons["tabTracks"].tap()
        settle()
        app.buttons["export"].tap()
        XCTAssertTrue(app.otherElements["exportViewfinder"].waitForExistence(timeout: 10))
        settle()
        shot("export-large")
        if app.buttons["exportClose"].exists { app.buttons["exportClose"].tap() }
    }

    /// What the demo can't change, on a throwaway account that Android's UiShotsTest fills the same
    /// way: the three sample tracks, an empty Trip and a newer one holding all three.
    @MainActor
    func testD_Account() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base)
        defer { account.delete() }
        try account.trip("Lakeside", tracks: [])
        try account.trip("Cuyahoga October")
        let app = try launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 20))
        settle(4)
        // Right after Save Password's sheet the grip has no hit point, so it's tapped by
        // coordinate until the rows show.
        let handle = app.buttons["panelHandle"]
        let row = app.cells.matching(identifier: "trackRow").firstMatch
        for _ in 0..<3 where !row.exists {
            if handle.label == "Expand the panel" { handle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap() }
            _ = row.waitForExistence(timeout: 5)
        }
        XCTAssertTrue(row.exists)
        row.tap()
        XCTAssertTrue(app.otherElements["trackActions"].waitForExistence(timeout: 10))
        settle()
        app.buttons["barAddToTrip"].tap()
        XCTAssertTrue(app.otherElements["tripPicker"].waitForExistence(timeout: 5))
        // The Trips are read as the sheet opens.
        XCTAssertTrue(app.cells.matching(identifier: "tripPickerRow").element(boundBy: 1).waitForExistence(timeout: 10))
        settle()
        shot("add-to-trip")
    }

    /// Notifications, which the demo has none of: a throwaway account with a track that landed and a
    /// file that failed, as Android's UiShotsTest fills it. The pop-ups come first, on the way back
    /// to the app, then You's badge and row, and the list with the failure's file open.
    @MainActor
    func testF_Notifications() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: [])
        defer { account.delete() }
        let app = try launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 20))
        settle(4)
        app.tabBars.buttons["tabYou"].tap()
        XCTAssertTrue(app.cells["youNotifications"].waitForExistence(timeout: 10))
        app.cells["youNotifications"].tap()
        settle()
        shot("notifications-empty")
        app.navigationBars.buttons.element(boundBy: 0).tap()
        app.tabBars.buttons["tabTracks"].tap()
        XCUIDevice.shared.press(.home)
        try account.addFailing("broken.gpx")
        app.activate()
        let popUps = app.buttons.matching(identifier: "popUpText")
        XCTAssertTrue(popUps.firstMatch.waitForExistence(timeout: 20))
        XCUIDevice.shared.press(.home)
        try account.add("west-side.gpx")
        app.activate()
        XCTAssertTrue(popUps.element(boundBy: 1).waitForExistence(timeout: 20))
        shot("notification-pop-ups")
        app.tabBars.buttons["tabYou"].tap()
        // The track is in the numbers, while the pop-ups are still up.
        _ = app.descendants(matching: .any)["Tracks, 1"].firstMatch.waitForExistence(timeout: 4)
        shot("you-notifications")
        app.cells["youNotifications"].tap()
        settle()
        app.buttons.matching(identifier: "notificationText").matching(NSPredicate(format: "label CONTAINS 'broken.gpx'")).firstMatch.tap()
        settle()
        shot("notifications")
    }

    /// Library past one page, which the demo has too few tracks for: a throwaway account with 101
    /// tracks, one more than a page holds, the same files as Android's UiShotsTest makes.
    @MainActor
    func testE_Pager() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: [])
        defer { account.delete() }
        try account.addAll((0..<101).map { (name: "paged-\($0).gpx", data: pagedTrack($0)) })
        let app = try launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 20))
        settle(4)
        app.tabBars.buttons["tabLibrary"].tap()
        XCTAssertTrue(app.staticTexts["libraryRange"].waitForExistence(timeout: 15))
        settle()
        shot("library-pager")
    }

    /// A short walk near Cleveland, on a day and a line of its own for each n.
    private func pagedTrack(_ n: Int) -> Data {
        let first = Date(timeIntervalSince1970: 1_780_322_400) // 2026-06-01T14:00:00Z
        let start = first.addingTimeInterval(Double(n) * 86_400)
        let lat = 41.30 + Double(n % 10) * 0.012
        let lon = -81.75 + Double(n / 10) * 0.016
        let points = (0..<30).map { i in
            let time = ISO8601DateFormatter().string(from: start.addingTimeInterval(Double(i) * 20))
            return "<trkpt lat=\"\(lat + Double(i) * 0.0004)\" lon=\"\(lon)\"><time>\(time)</time></trkpt>"
        }.joined()
        return Data(("<gpx version=\"1.1\" creator=\"ui-shots\" xmlns=\"http://www.topografix.com/GPX/1/1\">"
            + "<trk><type>walking</type><trkseg>\(points)</trkseg></trk></gpx>").utf8)
    }

    /// Plans, which the demo has none of: a throwaway account with the plans Android's UiShotsTest
    /// makes, listed, then one focused and pinned, its Open in…, its Edit, and the map it's on.
    @MainActor
    func testG_Plans() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: ["west-side.gpx"])
        defer { account.delete() }
        let app = try launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 20))
        settle(4)
        app.tabBars.buttons["tabYou"].tap()
        XCTAssertTrue(app.cells["youPlans"].waitForExistence(timeout: 10))
        app.cells["youPlans"].tap()
        settle(4)
        shot("plans-empty")
        try account.plan("Towpath day", type: "Walking", points: [[-81.612, 41.372], [-81.606, 41.352], [-81.590, 41.336], [-81.583, 41.318]])
        try account.plan("Lakefront ride", type: "Cycling", points: [[-81.835, 41.488], [-81.790, 41.492], [-81.752, 41.489], [-81.715, 41.497], [-81.690, 41.512]])
        app.buttons["plansBack"].tap()
        settle()
        app.cells["youPlans"].tap()
        let row = app.descendants(matching: .any).matching(identifier: "planRow").firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        settle(4)
        shot("plans")
        row.tap()
        XCTAssertTrue(app.buttons["planPin"].firstMatch.waitForExistence(timeout: 5))
        app.buttons["planPin"].firstMatch.tap()
        settle(4)
        shot("plan-focused")
        app.buttons["planOpen"].firstMatch.tap()
        XCTAssertTrue(app.cells["openPlanGPX"].waitForExistence(timeout: 5))
        settle()
        shot("plan-open-in")
        app.navigationBars.buttons["Cancel"].tap()
        settle()
        app.buttons["planEdit"].firstMatch.tap()
        XCTAssertTrue(app.textFields["planName"].waitForExistence(timeout: 5))
        settle()
        shot("plan-edit")
        app.navigationBars.buttons["Cancel"].tap()
        settle()
        app.tabBars.buttons["tabTracks"].tap()
        settle(4)
        shot("plan-pinned")
    }

    // MARK: Steps

    @MainActor
    private func launch(extra: [String] = []) throws -> XCUIApplication {
        try LaunchTests.requireDevStack(self)
        XCUIDevice.shared.orientation = .portrait
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"] + Self.choices + extra
        app.launch()
        _ = app.buttons["demo"].waitForExistence(timeout: 20)
        settle()
        return app
    }

    @MainActor
    private func demo(_ app: XCUIApplication) {
        app.buttons["demo"].tap()
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 20))
        settle(4)
    }

    /// Tracks, Trips and Library half open, then You, each named `<tab>-half-<suffix>`.
    @MainActor
    private func halves(_ app: XCUIApplication, _ suffix: String) {
        for (tab, name) in [("tabTracks", "tracks"), ("tabTrips", "trips"), ("tabLibrary", "library")] {
            app.tabBars.buttons[tab].tap()
            settle(2)
            half(app)
            shot("\(name)-half-\(suffix)")
        }
        app.tabBars.buttons["tabYou"].tap()
        settle()
        shot("you-\(suffix)")
    }

    /// The open tab's sheet closed, half open and open all the way, then half open again.
    @MainActor
    private func heights(_ app: XCUIApplication, _ name: String) {
        settle(2)
        drag(app, toY: 0.98)
        shot("\(name)-collapsed")
        half(app)
        shot("\(name)-half")
        drag(app, toY: 0.02)
        shot("\(name)-expanded")
        drag(app, toY: 0.98)
        half(app)
    }

    /// A drag, not swipeUp, which the grip takes as a tap.
    @MainActor
    private func drag(_ app: XCUIApplication, toY y: CGFloat) {
        let handle = app.buttons["panelHandle"]
        guard handle.waitForExistence(timeout: 5) else { return }
        handle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            .press(forDuration: 0.2, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: y)))
        settle()
    }

    @MainActor
    private func half(_ app: XCUIApplication) {
        let handle = app.buttons["panelHandle"]
        if handle.waitForExistence(timeout: 5), handle.label == "Expand the panel" { handle.tap() }
        settle()
    }

    private func shot(_ name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func settle(_ seconds: UInt32 = 2) { sleep(seconds) }
}