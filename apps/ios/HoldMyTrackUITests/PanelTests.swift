import XCTest

/// The Tracks and Trips panel, end to end against the dev stack: read on the demo, changed
/// only on a fresh account (TestAccount). Skipped where no dev stack answers, as on CI.
final class PanelTests: XCTestCase {
    @MainActor
    func testTheDemoListsItsTracksAndCantChangeThem() throws {
        try LaunchTests.requireDevStack(self)
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        app.buttons["demo"].tap()
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        app.buttons["panelHandle"].tap()
        let rows = app.cells.matching(identifier: "trackRow")
        XCTAssertTrue(rows.firstMatch.waitForExistence(timeout: 10))

        // A row's tap focuses it: the toolbar takes the summary's place.
        rows.firstMatch.tap()
        XCTAssertTrue(app.otherElements["trackActions"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["barEdit"].isEnabled, "the demo account can't edit")
        XCTAssertTrue(app.buttons["barFocus"].isEnabled)
        app.buttons["barFocus"].tap()
        sleep(2)
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = "Pace bands"
        shot.lifetime = .keepAlways
        add(shot)
        // Info: the server's lines, and the legend of the bands the map draws.
        app.buttons["barInfo"].tap()
        XCTAssertTrue(app.otherElements["trackInfo"].waitForExistence(timeout: 5))
        // Each line is one element to VoiceOver, its label and value together.
        let moving = app.otherElements["trackInfo"].otherElements.matching(NSPredicate(format: "label BEGINSWITH 'Moving time, '")).firstMatch
        XCTAssertTrue(moving.waitForExistence(timeout: 10), "the server's lines")
        XCTAssertTrue(app.otherElements["infoBands"].exists)
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.otherElements["trackInfo"].waitForNonExistence(timeout: 5))

        // The tile checks the focused row: its ⋯ has Download on and Delete off for the demo.
        Self.showRows(app, rows)
        rows.element(boundBy: 0).buttons["rowTile"].tap()
        XCTAssertTrue(app.otherElements["trackActions"].waitForExistence(timeout: 5))
        app.buttons["barMore"].tap()
        XCTAssertTrue(app.buttons["moreDownload"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["moreDownload"].isEnabled)
        XCTAssertFalse(app.buttons["moreDelete"].isEnabled)
        // Download hands the GPX to the share sheet, Save to Files among its choices.
        app.buttons["moreDownload"].tap()
        XCTAssertTrue(app.cells["Save to Files"].waitForExistence(timeout: 30), "the share sheet")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.15)).tap()
        XCTAssertTrue(app.otherElements["ActivityListView"].waitForNonExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH '1 checked · '")).firstMatch.exists, "the footer counts the checked")
        Self.uncheckAll(app)

        app.tabBars.buttons["tabTrips"].tap()
        XCTAssertTrue(app.cells["tripFolder"].firstMatch.waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["newTrip"].exists, "no +: a Trip is made with Add to trip")
        XCTAssertFalse(app.buttons["tripEdit"].firstMatch.isEnabled, "the demo can't change a Trip")

        app.tabBars.buttons["tabYou"].tap()
        XCTAssertTrue(app.cells["youPlans"].waitForExistence(timeout: 10))
        app.cells["youPlans"].tap()
        XCTAssertTrue(app.buttons["planEdit"].firstMatch.waitForExistence(timeout: 10), "the demo's plans")
        XCTAssertFalse(app.buttons["planEdit"].firstMatch.isEnabled, "the demo can't edit a plan")
        XCTAssertFalse(app.buttons["planDelete"].firstMatch.isEnabled)
        XCTAssertTrue(app.buttons["planPin"].firstMatch.isEnabled)
    }

    @MainActor
    func testEditAndDeleteOnAFreshAccount() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base)
        defer { account.delete() }
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        app.buttons["panelHandle"].tap()
        let rows = app.cells.matching(identifier: "trackRow")
        XCTAssertTrue(rows.firstMatch.waitForExistence(timeout: 10))
        // The list is the opening view's area, which may not hold every sample.
        let listed = rows.count

        // Edit one: its new name shows on its row.
        rows.firstMatch.tap()
        app.buttons["barEdit"].tap()
        let name = app.textFields["editName"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.press(forDuration: 1)
        if app.menuItems["Select All"].waitForExistence(timeout: 2) { app.menuItems["Select All"].tap() }
        name.typeText("Renamed by iOS")
        // A new type, from the Type picker's search. Not one the samples use: the picker lists
        // every type the account has and offers those instead of an Add row.
        app.buttons["editType"].tap()
        let search = app.searchFields["typeSearch"]
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        search.typeText("Paragliding")
        app.tables["typeList"].staticTexts["Add “Paragliding”"].tap()
        XCTAssertTrue(app.buttons["editType"].staticTexts["Paragliding"].waitForExistence(timeout: 5))
        app.navigationBars.buttons["Cancel"].tap()
        XCTAssertTrue(app.alerts["Discard changes?"].waitForExistence(timeout: 5), "Cancel asks before dropping the fields")
        app.alerts.buttons["Keep editing"].tap()
        XCTAssertTrue(app.alerts.firstMatch.waitForNonExistence(timeout: 5))
        app.buttons["editSave"].tap()
        XCTAssertTrue(app.staticTexts["Renamed by iOS"].waitForExistence(timeout: 15))

        // Two checked: Edit greys out Name and Description, and says why.
        Self.showRows(app, rows)
        rows.element(boundBy: 0).buttons["rowTile"].tap()
        rows.element(boundBy: 1).buttons["rowTile"].tap()
        app.buttons["barEdit"].tap()
        XCTAssertTrue(app.staticTexts["editMultiNote"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.textFields["editName"].isEnabled)
        // Route and Photos show dimmed; a tap on Route says why and leaves Track picked.
        let route = app.segmentedControls["editTabs"].buttons["Route"]
        XCTAssertFalse(route.isEnabled)
        XCTAssertFalse(app.staticTexts["editTabBlocked"].exists)
        route.tap()
        XCTAssertTrue(app.staticTexts["editTabBlocked"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["editMultiNote"].exists)
        XCTAssertFalse(app.buttons["panelHandle"].exists, "the Tracks sheet is away while Edit is open")
        app.navigationBars.buttons["Cancel"].tap()
        Self.uncheckAll(app)
        app.staticTexts["Renamed by iOS"].tap()
        XCTAssertTrue(app.otherElements["trackActions"].waitForExistence(timeout: 5))

        // Delete it, confirmed: one row fewer.
        app.buttons["barMore"].tap()
        app.buttons["moreDelete"].tap()
        XCTAssertTrue(app.alerts.firstMatch.waitForExistence(timeout: 5))
        app.alerts.buttons.element(boundBy: 1).tap()
        XCTAssertTrue(app.otherElements["trackActions"].waitForNonExistence(timeout: 15), "the toolbar goes with its target")
        Self.showRows(app, rows)
        let fewer = NSPredicate(format: "count == %d", listed - 1)
        XCTAssertEqual(XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: fewer, object: rows)], timeout: 15), .completed)
    }

    /// Trips has no head of its own: its list starts under the grip at every height of the sheet,
    /// whichever tab showed before, and the sheet opens up to the map's top row.
    @MainActor
    func testTheTripsListStartsUnderTheGrip() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base)
        defer { account.delete() }
        try account.trip("Lakeside")
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        let handle = app.buttons["panelHandle"]
        let folder = app.cells["tripFolder"].firstMatch
        func underTheGrip(_ when: String) {
            XCTAssertTrue(folder.waitForExistence(timeout: 10), when)
            sleep(1)
            XCTAssertLessThan(folder.frame.minY - handle.frame.maxY, 24, "the list starts under the grip: \(when)")
        }

        // A drag, not swipeUp, which the grip takes as a tap and closes the sheet.
        func drag(toY y: CGFloat) {
            handle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
                .press(forDuration: 0.2, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: y)))
        }

        app.tabBars.buttons["tabTrips"].tap()
        underTheGrip("opened")
        let topRow = app.buttons["layers"].frame.minY
        drag(toY: 0.05)
        underTheGrip("open all the way")
        XCTAssertLessThan(handle.frame.minY, topRow, "open all the way, over the map's top row")
        app.tabBars.buttons["tabLibrary"].tap()
        XCTAssertTrue(app.textFields["librarySearch"].waitForExistence(timeout: 10))
        app.tabBars.buttons["tabTrips"].tap()
        underTheGrip("back from Library")
        drag(toY: 0.98)
        XCTAssertEqual(handle.label, "Expand the panel", "closed")
        handle.tap()
        underTheGrip("closed and opened again")
    }

    /// Trips shows its Trip in Normal, with no mode toggle, and the Tracks tab gets its mode back.
    @MainActor
    func testTripsShowNormalAndTheTracksTabKeepsItsMode() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base)
        defer { account.delete() }
        try account.trip("Lakeside")
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        let modes = app.otherElements["modes"]
        app.buttons["modeFog"].tap()
        XCTAssertFalse(app.buttons["panelHandle"].isHittable, "the sheet is Normal mode's")

        app.tabBars.buttons["tabTrips"].tap()
        XCTAssertTrue(app.cells["tripFolder"].firstMatch.waitForExistence(timeout: 10))
        XCTAssertFalse(modes.exists, "no mode toggle on Trips")
        let stats = app.staticTexts["tripStats"]
        XCTAssertTrue(stats.waitForExistence(timeout: 10), "the open Trip's numbers")
        let firstRow = app.cells.matching(identifier: "trackRow").firstMatch
        XCTAssertTrue(firstRow.waitForExistence(timeout: 10))
        XCTAssertGreaterThan(stats.frame.minY, app.cells["tripFolder"].firstMatch.frame.maxY, "under its folder")
        XCTAssertLessThan(stats.frame.maxY, firstRow.frame.minY, "above its rows")
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = "Trips"
        shot.lifetime = .keepAlways
        add(shot)

        // A tap on the open Trip folds its numbers and rows away, and back.
        let folder = app.cells["tripFolder"].firstMatch
        folder.tap()
        XCTAssertEqual(folder.value as? String, "Folded")
        XCTAssertTrue(stats.waitForNonExistence(timeout: 5), "the numbers fold away with the rows")
        folder.tap()
        XCTAssertEqual(folder.value as? String, "Open")
        XCTAssertTrue(stats.waitForExistence(timeout: 5), "and come back with them")

        app.tabBars.buttons["tabTracks"].tap()
        XCTAssertTrue(modes.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["modeFog"].isSelected, "Fog again")
    }

    /// Edit trip and Send a copy are sheets: Save waits for a Name and closes once saved; Send
    /// stays open on "Sent to …" with the field cleared for another address.
    @MainActor
    func testATripIsRenamedAndSentFromSheets() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base)
        defer { account.delete() }
        try account.trip("Lakeside")
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        app.tabBars.buttons["tabTrips"].tap()
        XCTAssertTrue(app.cells["tripFolder"].firstMatch.waitForExistence(timeout: 10))

        app.buttons["tripEdit"].firstMatch.tap()
        let name = app.textFields["tripName"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        // Its end, so the caret follows the name: the field may not have focus yet.
        name.coordinate(withNormalizedOffset: CGVector(dx: 0.95, dy: 0.5)).tap()
        let save = app.buttons["tripSave"]
        name.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: "Lakeside".count))
        XCTAssertFalse(save.isEnabled, "no Save without a Name")
        name.typeText("Lakeside loop")
        let about = app.textViews["tripDescription"]
        about.tap()
        about.typeText("Two days on the shore.\nBack by the ridge.")
        keep("Edit trip")
        save.tap()
        XCTAssertTrue(name.waitForNonExistence(timeout: 10), "the sheet closes once saved")
        XCTAssertTrue(app.cells["tripFolder"].staticTexts["Lakeside loop"].waitForExistence(timeout: 10))

        app.buttons["tripSend"].firstMatch.tap()
        let email = app.textFields["sendEmail"]
        XCTAssertTrue(email.waitForExistence(timeout: 5))
        email.tap()
        email.typeText("nobody@example.com")
        app.buttons["sendCopy"].tap()
        let status = app.staticTexts["sendStatus"]
        XCTAssertTrue(status.waitForExistence(timeout: 10))
        XCTAssertTrue(status.label.hasPrefix("Sent to nobody@example.com"))
        XCTAssertEqual(email.value as? String ?? "", "Email", "the field cleared for another address")
        keep("Send a copy")
        app.navigationBars.buttons["Close"].tap()
        XCTAssertTrue(email.waitForNonExistence(timeout: 5))
    }

    /// Root docs/SPEC.md FR-5.8: a list reloaded for new Dates keeps Checked and Hidden on the
    /// tracks still listed.
    @MainActor
    func testNewDatesKeepCheckedAndHiddenOnTheTracksStillListed() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base)
        defer { account.delete() }
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        app.buttons["panelHandle"].tap()
        let rows = app.tables["trackList"].cells.matching(identifier: "trackRow")
        // The newest first: Mill Creek Falls (Oct 6), then Evening Loop (Oct 5).
        XCTAssertTrue(rows.element(boundBy: 1).waitForExistence(timeout: 10))
        rows.element(boundBy: 0).buttons["rowTile"].tap()
        rows.element(boundBy: 1).buttons["rowTile"].tap()
        XCTAssertTrue(app.otherElements["trackActions"].waitForExistence(timeout: 5))
        app.buttons["barVisibility"].tap()
        let hidden = app.tables["trackList"].buttons.matching(identifier: "badgeHidden")
        XCTAssertTrue(waitFor(hidden, count: 2), "two rows hidden")

        // From Oct 6, by each track's local day in New York: Mill Creek Falls stays listed and
        // Evening Loop goes. The calendar opens on the first track's month, October, once the
        // account's days are in: From's hint names the first track then.
        app.buttons["datesFilter"].tap()
        let from = app.buttons["datesAfter"]
        let known = NSPredicate(format: "value BEGINSWITH 'First track: '")
        XCTAssertEqual(XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: known, object: from)], timeout: 10), .completed, "the first track's day")
        from.tap()
        let calendar = app.datePickers["datesCalendar"]
        XCTAssertTrue(calendar.waitForExistence(timeout: 5))
        calendar.buttons.matching(NSPredicate(format: "label CONTAINS 'October 6'")).firstMatch.tap()
        XCTAssertTrue(app.buttons["datesAfterClear"].waitForExistence(timeout: 5), "From is set")
        app.buttons["Done"].tap()
        Self.showRows(app, rows)
        XCTAssertTrue(waitFor(rows, count: 1), "one row listed")
        // Mill Creek Falls' file has no name: its row is titled by its start.
        XCTAssertTrue(rows.element(boundBy: 0).staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Oct 6, 2026'")).firstMatch.exists, "Mill Creek Falls listed")
        XCTAssertTrue(waitFor(hidden, count: 1), "Mill Creek Falls still hidden")
        XCTAssertTrue(rows.element(boundBy: 0).buttons["rowTile"].label.hasPrefix("Uncheck "), "Mill Creek Falls still checked")
        XCTAssertTrue(app.otherElements["trackActions"].exists)
    }

    /// The Trips tab opens the newest Trip on its rows, and the Tracks tab closes it, back on the
    /// area's list with the sheet folded. iOS has no Back: the Tracks tab is Android's Back here.
    @MainActor
    func testTheTripsTabOpensTheNewestTripAndTheTracksTabReturnsToTheArea() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base)
        defer { account.delete() }
        try account.trip("Older trip")
        // A second apart, so the two are told apart by when they were made.
        sleep(1)
        try account.trip("Newest trip", tracks: Array(account.ids.prefix(1)))
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))

        app.tabBars.buttons["tabTrips"].tap()
        let folders = app.tables["tripsList"].cells.matching(identifier: "tripFolder")
        XCTAssertTrue(folders.element(boundBy: 1).waitForExistence(timeout: 10))
        XCTAssertTrue(folders.element(boundBy: 0).staticTexts["Newest trip"].exists, "the newest first")
        XCTAssertEqual(folders.element(boundBy: 0).value as? String, "Open")
        XCTAssertEqual(folders.element(boundBy: 1).value as? String, "Folded")
        let tripRows = app.tables["tripsList"].cells.matching(identifier: "trackRow")
        XCTAssertTrue(waitFor(tripRows, count: 1), "the Trip's one row")

        app.tabBars.buttons["tabTracks"].tap()
        XCTAssertTrue(app.tables["tripsList"].waitForNonExistence(timeout: 5), "the Trip closed")
        XCTAssertEqual(app.buttons["panelHandle"].label, "Expand the panel", "the sheet folded")
        app.buttons["panelHandle"].tap()
        // More rows than the Trip holds: the area's list, not the Trip's.
        let areaRows = app.tables["trackList"].cells.matching(identifier: "trackRow")
        let more = NSPredicate(format: "count > 1")
        XCTAssertEqual(XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: more, object: areaRows)], timeout: 10), .completed, "the area's rows")
    }

    /// The sheet's content ends where the screen does at its resting height, after a rotation too:
    /// the open Trip's totals show above the tab bar, the sheet not dragged.
    @MainActor
    func testTheOpenTripsTotalsStayOnScreenAfterARotation() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base)
        defer { account.delete() }
        try account.trip("Rotation trip", tracks: Array(account.ids.prefix(1)))
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        app.tabBars.buttons["tabTrips"].tap()
        let stats = app.staticTexts["tripStats"]
        func onScreen() -> Bool {
            stats.exists && stats.isHittable && stats.frame.minY < app.tabBars.firstMatch.frame.minY
        }
        XCTAssertTrue(stats.waitForExistence(timeout: 10))
        XCTAssertTrue(onScreen(), "the totals on screen")
        XCUIDevice.shared.orientation = .landscapeLeft
        defer { XCUIDevice.shared.orientation = .portrait }
        sleep(1)
        XCUIDevice.shared.orientation = .portrait
        // Read once the window is portrait again, so the frames are the new layout's.
        let window = app.windows.firstMatch
        let portrait = NSPredicate { _, _ in window.frame.height > window.frame.width }
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: portrait, object: nil)], timeout: 5), .completed)
        let settled = NSPredicate { _, _ in onScreen() }
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: settled, object: nil)], timeout: 10), .completed, "the totals on screen after a rotation")
        keep("Trip after a rotation")
    }

    /// Root docs/SPEC.md FR-5.2–FR-5.3: Type and Distance narrow the list, and Reset clears both.
    @MainActor
    func testTheTypeAndDistanceFiltersNarrowTheList() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base)
        defer { account.delete() }
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        app.buttons["panelHandle"].tap()
        let rows = app.tables["trackList"].cells.matching(identifier: "trackRow")
        XCTAssertTrue(rows.element(boundBy: 1).waitForExistence(timeout: 10))
        // The opening view's list, once it has settled.
        sleep(2)
        let listed = rows.count

        // Type: Mill Creek Falls is the one Cycling track.
        let type = app.buttons["typeFilter"]
        type.tap()
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Cycling, '")).firstMatch.tap()
        XCTAssertTrue(waitFor(rows, count: listed - 1), "Cycling off the list")
        XCTAssertEqual(type.value as? String, "Filtered")
        app.buttons["resetFilters"].tap()
        XCTAssertTrue(waitFor(rows, count: listed), "Reset brings it back")
        XCTAssertEqual(type.value as? String, "All types")

        // Distance: the shortest end dragged to 3 mi of the slider's 1 to 4 leaves the 3.6 mi
        // ride and drops the shorter Evening Loop.
        app.buttons["distanceFilter"].tap()
        let range = app.otherElements["distanceRange"]
        XCTAssertTrue(range.waitForExistence(timeout: 5))
        let shortest = range.descendants(matching: .any)["Shortest"]
        let longest = range.descendants(matching: .any)["Longest"]
        // The knobs sit on the track's ends, 1 and 4 mi: 3 mi is a third of the way back from 4.
        let step = (longest.frame.midX - shortest.frame.midX) / 3
        let from = shortest.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        from.press(forDuration: 0.2, thenDragTo: from.withOffset(CGVector(dx: 2 * step, dy: 0)))
        XCTAssertEqual(shortest.value as? String, "3 mi")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.1)).tap()
        XCTAssertTrue(range.waitForNonExistence(timeout: 5))
        XCTAssertTrue(waitFor(rows, count: 1), "the 3.6 mi ride alone")
        app.buttons["resetFilters"].tap()
        XCTAssertTrue(waitFor(rows, count: listed), "Reset clears Distance too")
    }

    /// Add to trip's sheet adds the checked tracks to a Trip in one tap, or to a new one named
    /// in its own sheet, which the Trips tab then opens.
    @MainActor
    func testTracksAreAddedToATripOrANewOneFromAddToTrip() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base)
        defer { account.delete() }
        try account.trip("Lakeside", tracks: [])
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        app.buttons["panelHandle"].tap()
        let rows = app.tables["trackList"].cells.matching(identifier: "trackRow")
        XCTAssertTrue(rows.element(boundBy: 1).waitForExistence(timeout: 10))

        // Two checked, into Lakeside.
        rows.element(boundBy: 0).buttons["rowTile"].tap()
        rows.element(boundBy: 1).buttons["rowTile"].tap()
        app.buttons["barAddToTrip"].tap()
        let picker = app.otherElements["tripPicker"]
        XCTAssertTrue(picker.waitForExistence(timeout: 5))
        let lakeside = app.cells.matching(identifier: "tripPickerRow").containing(NSPredicate(format: "label == 'Lakeside'")).firstMatch
        XCTAssertTrue(lakeside.waitForExistence(timeout: 10))
        lakeside.tap()
        XCTAssertTrue(picker.waitForNonExistence(timeout: 10), "the sheet closes once added")
        XCTAssertTrue(app.staticTexts["toast"].waitForExistence(timeout: 5), "the confirmation")
        XCTAssertEqual(account.trips()["Lakeside"]?.count, 2, "both in Lakeside")

        // One, into a new Trip: the Trips tab opens it.
        Self.uncheckAll(app)
        Self.showRows(app, rows)
        rows.element(boundBy: 0).buttons["rowTile"].tap()
        app.buttons["barAddToTrip"].tap()
        let new = app.cells["tripPickerNew"]
        XCTAssertTrue(new.waitForExistence(timeout: 10))
        new.tap()
        let name = app.textFields["tripName"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Ridge weekend")
        app.buttons["tripSave"].tap()
        XCTAssertTrue(name.waitForNonExistence(timeout: 10))
        let folder = app.cells.matching(NSPredicate(format: "identifier == 'tripFolder' AND value == 'Open'")).firstMatch
        XCTAssertTrue(folder.waitForExistence(timeout: 10), "the new Trip open on the Trips tab")
        XCTAssertTrue(folder.staticTexts["Ridge weekend"].exists)
        XCTAssertEqual(account.trips()["Ridge weekend"]?.count, 1)
    }

    /// Whether query holds count elements within ten seconds.
    private func waitFor(_ query: XCUIElementQuery, count: Int) -> Bool {
        let holds = NSPredicate(format: "count == %d", count)
        return XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: holds, object: query)], timeout: 10) == .completed
    }

    private func keep(_ name: String) {
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    /// The sheet opened to its rows if it's folded. A row's tap leaves it where it was
    /// (SheetRules.afterRowTap), so a handle tap could fold it instead.
    static func showRows(_ app: XCUIApplication, _ rows: XCUIElementQuery) {
        if !rows.element(boundBy: 0).isHittable { app.buttons["panelHandle"].tap() }
        XCTAssertTrue(rows.element(boundBy: 0).waitForExistence(timeout: 5))
    }

    /// The master checkbox's menu: None, which ends selecting.
    static func uncheckAll(_ app: XCUIApplication) {
        app.buttons["selectMenu"].tap()
        app.buttons["None"].tap()
    }
}
