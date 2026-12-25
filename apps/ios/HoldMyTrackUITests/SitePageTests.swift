import XCTest

/// The site's pages in the app, end to end against the dev stack. Skipped where no dev stack
/// answers, as on CI.
final class SitePageTests: XCTestCase {
    @MainActor
    func testSettingsOpensSignedInAndCloses() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: [])
        defer { account.delete() }
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        app.tabBars.buttons["tabYou"].tap()
        app.cells["youSettings"].tap()
        let page = app.webViews["webPage"]
        XCTAssertTrue(page.waitForExistence(timeout: 10))
        // Signed in: the page shows the account's own Settings, not the sign-in form.
        XCTAssertTrue(page.staticTexts.matching(NSPredicate(format: "label ==[c] 'Country'")).firstMatch.waitForExistence(timeout: 15))
        XCTAssertFalse(page.buttons["Sign in"].exists)
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.cells["youSettings"].waitForExistence(timeout: 5))
    }

    /// A verified account with no Country opens on Settings, with no map behind it.
    @MainActor
    func testTheFirstRunGatesOnSettings() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: [], country: false)
        defer { account.delete() }
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        let page = app.webViews["webPage"]
        XCTAssertTrue(page.waitForExistence(timeout: 15))
        XCTAssertTrue(app.navigationBars["Welcome — set up your account"].exists)
        XCTAssertFalse(app.tabBars.firstMatch.exists, "no map behind the first run")
        XCTAssertTrue(page.staticTexts.matching(NSPredicate(format: "label ==[c] 'Country'")).firstMatch.waitForExistence(timeout: 15))

        XCTAssertTrue(page.buttons["Save and continue"].exists)
        // Saving reaches the map only where the API is APP_BASE_URL's origin, which the stock dev
        // stack's isn't (docs/DEVELOPMENT.md), so the save itself isn't driven here.
    }

    /// Settings, Profile and About in the app's language and theme: English and Light, then, the
    /// session kept, Russian and Dark, each page's words and background following the app.
    @MainActor
    func testThePagesFollowTheAppsLanguageAndTheme() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: [])
        defer { account.delete() }
        let runs: [(language: String, theme: String, dark: Bool, words: [String: String])] = [
            ("en", "light", false, ["youSettings": "Country", "youProfile": "Explored places",
                                    "youAbout": "Every walk, run and ride you've recorded, kept in one place."]),
            ("ru", "dark", true, ["youSettings": "Страна", "youProfile": "Посещённые места",
                                  "youAbout": "Все записанные вами прогулки, пробежки и поездки хранятся в одном месте."]),
        ]
        for (index, run) in runs.enumerated() {
            let app = XCUIApplication()
            // Signed in once, in English: typing the password through a Russian keyboard drops
            // its Latin letters.
            app.launchArguments = (index == 0 ? ["-hmtSignedOut"] : []) + ["-hmtTourSeen", "-AppleLanguages", "(\(run.language))", "-theme", run.theme]
            app.launch()
            if index == 0 { account.signIn(app) }
            XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
            openYou(app)
            for id in ["youSettings", "youProfile", "youAbout"] {
                let when = "\(id), \(run.language), \(run.theme)"
                let opener = id == "youAbout" ? app.buttons[id] : app.cells[id]
                // About's tile sits under the rows, below the fold on a small screen or in Russian,
                // where iOS may not report it until it's scrolled to.
                if !opener.waitForExistence(timeout: 3) || !opener.isHittable { app.swipeUp() }
                XCTAssertTrue(opener.waitForExistence(timeout: 10), when)
                opener.tap()
                let page = app.webViews["webPage"]
                XCTAssertTrue(page.waitForExistence(timeout: 10), when)
                let words = page.staticTexts.matching(NSPredicate(format: "label ==[c] %@", run.words[id]!)).firstMatch
                XCTAssertTrue(words.waitForExistence(timeout: 15), "\(when): \(run.words[id]!)")
                let shade = Self.medianLuminance(page.screenshot().image.cgImage)
                if run.dark {
                    XCTAssertLessThan(shade, 0.35, "\(when): a dark page, luminance \(shade)")
                } else {
                    XCTAssertGreaterThan(shade, 0.65, "\(when): a light page, luminance \(shade)")
                }
                app.navigationBars.buttons.element(boundBy: 0).tap()
                XCTAssertTrue(app.cells["youSettings"].waitForExistence(timeout: 5), when)
            }
            app.terminate()
        }
    }

    /// An avatar picked in iOS's photo picker through the page's file input uploads.
    @MainActor
    func testAnAvatarUploadsFromThePhotoLibrary() throws {
        let base = try LaunchTests.requireDevStack(self)
        let account = try TestAccount(base: base, samples: [])
        defer { account.delete() }
        XCTAssertEqual(try account.avatarURL(), "", "no avatar to start with")
        let app = XCUIApplication()
        app.launchArguments = ["-hmtSignedOut", "-hmtTourSeen"]
        app.launch()
        account.signIn(app)
        XCTAssertTrue(app.otherElements["map"].waitForExistence(timeout: 15))
        openYou(app)
        app.cells["youSettings"].tap()
        let page = app.webViews["webPage"]
        XCTAssertTrue(page.waitForExistence(timeout: 10))

        // The file input offers iOS's menu: the photo library, the camera or Files.
        let choose = page.buttons["Choose an image"]
        XCTAssertTrue(choose.waitForExistence(timeout: 15))
        choose.tap()
        let library = app.buttons["Photo Library"]
        // The first tap can focus the input without raising the menu.
        if !library.waitForExistence(timeout: 5) { choose.tap() }
        XCTAssertTrue(library.waitForExistence(timeout: 5), "the file input's menu offers the library")
        library.tap()
        let first = app.images.matching(identifier: "PXGGridLayout-Info").firstMatch
        XCTAssertTrue(first.waitForExistence(timeout: 15))
        first.tap()
        // iOS's picker for a file input waits for Done after the pick where it offers one.
        let done = app.buttons["Done"]
        if done.waitForExistence(timeout: 5) { done.tap() }

        // Picking the file submits the form (static/settings.js).
        XCTAssertTrue(page.staticTexts["Avatar updated."].waitForExistence(timeout: 15), "the page says so")
        XCTAssertNotEqual(try account.avatarURL(), "", "the server has the avatar")
    }

    /// The You tab, tapped again while a sheet iOS raised after sign-in takes the tap.
    @MainActor
    private func openYou(_ app: XCUIApplication) {
        for _ in 0..<3 {
            app.tabBars.buttons["tabYou"].tap()
            if app.cells["youSettings"].waitForExistence(timeout: 3) { return }
        }
        XCTFail("the You tab didn't open")
    }

    /// The median luminance of image's top tenth, 0 black to 1 white, from a 32×32 copy: the
    /// page's background above its first pictures, whatever text sits on it.
    private static func medianLuminance(_ image: CGImage?) -> Double {
        guard let image, let top = image.cropping(to: CGRect(x: 0, y: 0, width: image.width, height: max(1, image.height / 10))) else { return -1 }
        let side = 32
        var bytes = [UInt8](repeating: 0, count: side * side * 4)
        let context = CGContext(data: &bytes, width: side, height: side, bitsPerComponent: 8, bytesPerRow: side * 4,
                                space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
        context?.draw(top, in: CGRect(x: 0, y: 0, width: side, height: side))
        var shades: [Double] = []
        for i in stride(from: 0, to: bytes.count, by: 4) {
            let red = 0.2126 * Double(bytes[i]), green = 0.7152 * Double(bytes[i + 1]), blue = 0.0722 * Double(bytes[i + 2])
            shades.append((red + green + blue) / 255)
        }
        shades.sort()
        return shades[shades.count / 2]
    }
}
