import HoldMyTrackCore
import XCTest

/// A fresh account on the dev stack, as Android's flows use: signed up with a password, given a
/// Country so it skips the first run, and the three sample tracks under `/static/testing/`
/// uploaded and processed. Deleted at the end of the test.
final class TestAccount {
    let email = "ios-flows-\(Int(Date().timeIntervalSince1970 * 1000))@holdmytrack.local"
    let password = "flows-test-password"
    private let base: String
    private let session = URLSession(configuration: .ephemeral)
    private(set) var ids: [String] = []

    static let samples = ["west-side.gpx", "evening-loop.tcx", "mill-creek-falls.fit"]

    /// samples: which of the sample files to upload first.
    /// country false leaves it unset, for the first run.
    init(base: String, samples: [String] = TestAccount.samples, country: Bool = true) throws {
        self.base = base
        try signUp()
        if country { try call("PATCH", "/v2/account/settings", ["display_name": "", "country": "US", "timezone": "America/New_York"]) }
        for name in samples { try upload(name, data: try sample(name)) }
        try settle(count: samples.count)
    }

    /// A sample file's bytes, from the dev stack.
    func sample(_ name: String) throws -> Data { try get("/static/testing/\(name)") }

    /// Uploads a file, a sample when no data is given, behind the app's back, as the web would, and
    /// waits for its track.
    func add(_ name: String, data: Data? = nil) throws {
        try upload(name, data: try data ?? sample(name))
        try settle(count: ids.count + 1)
    }

    /// As add, for many files, waiting once for them all.
    func addAll(_ files: [(name: String, data: Data)]) throws {
        for file in files { try upload(file.name, data: file.data) }
        try settle(count: ids.count + files.count)
    }

    /// Uploads a GPX file the server refuses, having no points, as name and waits until its failure
    /// is a notification.
    func addFailing(_ name: String) throws {
        let empty = #"<gpx version="1.1" creator="flows" xmlns="http://www.topografix.com/GPX/1/1"><trk><trkseg/></trk></gpx>"#
        do { try upload(name, data: Data(empty.utf8)) } catch let error as NSError where error.code == 422 {}
        let deadline = Date().addingTimeInterval(120)
        while (try call("GET", "/v2/notifications", nil) as? [String: Any])?["unread_failure"] as? Bool != true {
            guard Date() < deadline else { throw NSError(domain: "TestAccount", code: 4, userInfo: [NSLocalizedDescriptionKey: "\(name) never failed"]) }
            Thread.sleep(forTimeInterval: 0.5)
        }
    }

    /// How many tracks the account has, Pending ones included; throws when the server doesn't
    /// answer with a list.
    func trackCount() throws -> Int {
        guard let rows = (try call("GET", "/v2/tracks", nil) as? [String: Any])?["tracks"] as? [[String: Any]] else {
            throw NSError(domain: "TestAccount", code: 2, userInfo: [NSLocalizedDescriptionKey: "no track list"])
        }
        return rows.count
    }

    /// Asks for an archive of the account and waits until it's ready, so its notification is.
    func requestExport() throws {
        try call("POST", "/v2/account/export", nil)
        let deadline = Date().addingTimeInterval(120)
        while (try call("GET", "/v2/account/export", nil) as? [String: Any])?["state"] as? String != "ready" {
            guard Date() < deadline else { throw NSError(domain: "TestAccount", code: 5, userInfo: [NSLocalizedDescriptionKey: "the archive isn't ready"]) }
            Thread.sleep(forTimeInterval: 0.5)
        }
    }

    /// Whether the account has count tracks, none Pending, within timeout seconds.
    func waitForTracks(_ count: Int, timeout: TimeInterval) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            let json = try? call("GET", "/v2/tracks", nil) as? [String: Any]
            let rows = json?["tracks"] as? [[String: Any]] ?? []
            if rows.count == count && !rows.contains(where: { $0["pending"] as? Bool == true }) { return true }
            Thread.sleep(forTimeInterval: 1)
        }
        return false
    }

    /// A place of category in box (west, south, east, north), with a point inside its area, the
    /// mean of its outer ring, and one about 120 m north of it.
    func place(_ category: String, in box: [Double]) throws -> (id: Int, inside: (lat: Double, lon: Double), outside: (lat: Double, lon: Double))? {
        let bbox = box.map { String($0) }.joined(separator: ",")
        let found = try call("GET", "/v2/spots?bbox=\(bbox)&categories=\(category)", nil) as? [String: Any]
        guard let id = (found?["spots"] as? [[String: Any]])?.first?["id"] as? Int,
              let detail = try call("GET", "/v2/spots/\(id)", nil) as? [String: Any],
              let rings = ((detail["area"] as? [String: Any])?["coordinates"] as? [[[[Double]]]])?.first?.first,
              rings.count > 1 else { return nil }
        let ring = rings.dropLast()
        let lat = ring.map { $0[1] }.reduce(0, +) / Double(ring.count)
        let lon = ring.map { $0[0] }.reduce(0, +) / Double(ring.count)
        return (id, (lat, lon), (lat + 0.0011, lon))
    }

    /// The places the account has captured.
    func captures() -> [Int] {
        let json = (try? call("GET", "/v2/spots/captures", nil)) as? [String: Any]
        return (json?["captures"] as? [[String: Any]] ?? []).compactMap { $0["spot_id"] as? Int }
    }

    /// The track's photos' captions, in route order, an empty string for none.
    func photoCaptions(_ track: String) -> [String] {
        let json = (try? call("GET", "/v2/photos?track=\(track)", nil)) as? [String: Any]
        return (json?["photos"] as? [[String: Any]] ?? []).map { $0["caption"] as? String ?? "" }
    }

    /// The track's distance in meters, nil when it isn't listed.
    func distance(_ track: String) -> Double? {
        let json = (try? call("GET", "/v2/tracks", nil)) as? [String: Any]
        let row = (json?["tracks"] as? [[String: Any]] ?? []).first { $0["id"] as? String == track }
        return (row?["distance_meters"] as? NSNumber)?.doubleValue
    }

    /// The edit saved on the track's route, as the server sends it, or nil for none.
    func routeEdit(_ track: String) -> [String: Any]? {
        let json = (try? call("GET", "/v2/tracks/\(track)/route-points", nil)) as? [String: Any]
        return json?["edit"] as? [String: Any]
    }

    /// The account's avatar, "" for none.
    func avatarURL() throws -> String {
        guard let url = (try call("GET", "/v2/auth/me", nil) as? [String: Any])?["avatar_url"] as? String else {
            throw NSError(domain: "TestAccount", code: 3, userInfo: [NSLocalizedDescriptionKey: "no avatar_url in /v2/auth/me"])
        }
        return url
    }

    /// The account's Private locations, as the server sends them.
    func privateLocations() -> [[String: Any]] {
        (try? call("GET", "/v2/private-locations", nil)) as? [[String: Any]] ?? []
    }

    /// Adds a Private location around Cleveland's Public Square, and returns its id.
    func addPrivateLocation(_ name: String) throws -> String {
        let made = try call("POST", "/v2/private-locations", ["name": name, "lat": 41.4993, "lon": -81.6944, "radius_m": 200])
        return try XCTUnwrap((made as? [String: Any])?["id"] as? String)
    }

    /// Deletes a Private location behind the app's back, as the web would.
    func deletePrivateLocation(_ id: String) throws { try call("DELETE", "/v2/private-locations/\(id)", nil) }

    /// A Trip named name holding the tracks, every uploaded one unless given.
    func trip(_ name: String, tracks: [String]? = nil) throws {
        try call("POST", "/v2/trips", ["name": name, "description": "", "track_ids": tracks ?? ids])
    }

    /// A plan named name along straight lines through points, each `[lon, lat]`.
    func plan(_ name: String, type: String, points: [[Double]]) throws {
        try call("POST", "/v2/plans", ["external_id": UUID().uuidString, "name": name, "track_type": type,
                                       "points": points.map { ["lon": $0[0], "lat": $0[1]] },
                                       "legs": Array(repeating: ["mode": "freehand"], count: points.count - 1)])
    }

    /// The account's plans' names, newest first.
    func plans() -> [String] {
        ((try? call("GET", "/v2/plans", nil)) as? [[String: Any]] ?? []).compactMap { $0["name"] as? String }
    }

    /// Each Trip's tracks, by its name.
    func trips() -> [String: [String]] {
        let json = (try? call("GET", "/v2/trips", nil)) as? [String: Any]
        let rows = json?["trips"] as? [[String: Any]] ?? []
        return Dictionary(rows.compactMap { row in
            (row["name"] as? String).map { ($0, row["track_ids"] as? [String] ?? []) }
        }, uniquingKeysWith: { first, _ in first })
    }

    /// Deletes a track behind the app's back, as the web would.
    func deleteTrack(_ id: String) throws { try call("DELETE", "/v2/tracks/\(id)", nil) }

    func delete() {
        _ = try? call("DELETE", "/v2/account", ["email": email])
    }

    /// Whether the dev stack answers `/healthz` at base.
    static func answers(_ base: URL) -> Bool {
        let sem = DispatchSemaphore(value: 0)
        nonisolated(unsafe) var ok = false
        URLSession.shared.dataTask(with: URLRequest(url: base.appending(path: "healthz"), timeoutInterval: 5)) { _, response, _ in
            ok = (response as? HTTPURLResponse)?.statusCode == 200
            sem.signal()
        }.resume()
        sem.wait()
        return ok
    }

    /// Signs the app in as this account from the sign-in screen.
    @MainActor
    func signIn(_ app: XCUIApplication) {
        let field = app.textFields["email"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        field.typeText(email)
        let secret = app.secureTextFields["password"]
        secret.tap()
        secret.typeText(password)
        app.buttons["primary"].tap()
        // iOS offers to save the password in a sheet over the app, which takes the next tap.
        let save = app.sheets["Save Password?"]
        if save.waitForExistence(timeout: 8) {
            // A tap while it slides in can be lost.
            for _ in 0..<3 where save.exists {
                save.buttons.matching(NSPredicate(format: "label != 'Save'")).firstMatch.tap()
                _ = save.waitForNonExistence(timeout: 3)
            }
        }
    }

    private func settle(count: Int) throws {
        let deadline = Date().addingTimeInterval(120)
        while Date() < deadline {
            let json = try call("GET", "/v2/tracks", nil) as? [String: Any]
            let rows = json?["tracks"] as? [[String: Any]] ?? []
            if rows.count == count && !rows.contains(where: { $0["pending"] as? Bool == true }) {
                ids = rows.compactMap { $0["id"] as? String }
                return
            }
            Thread.sleep(forTimeInterval: 0.5)
        }
        throw NSError(domain: "TestAccount", code: 1, userInfo: [NSLocalizedDescriptionKey: "uploads not settled"])
    }

    private func upload(_ name: String, data: Data) throws {
        let boundary = UUID().uuidString
        var body = Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"file\"; filename=\"\(name)\"\r\nContent-Type: application/octet-stream\r\n\r\n".utf8)
        body.append(data)
        body.append(Data("\r\n--\(boundary)--\r\n".utf8))
        var request = URLRequest(url: URL(string: base + "/v2/tracks/upload")!)
        request.httpMethod = "POST"
        request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        request.httpBody = body
        _ = try send(request)
    }

    private func get(_ path: String) throws -> Data {
        try send(URLRequest(url: URL(string: base + path)!))
    }

    /// The account made on the /signup page's form, the only way to make one (docs/SPEC.md
    /// FR-1.1), with the app's origin a form needs. Its 303 sets the session cookie the ephemeral
    /// session keeps and is followed to a page that answers 200; a refusal answers 4xx, which send
    /// throws on.
    private func signUp() throws {
        var form = URLComponents()
        form.queryItems = [URLQueryItem(name: "email", value: email), URLQueryItem(name: "password", value: password)]
        var request = URLRequest(url: URL(string: base + "/signup")!)
        request.httpMethod = "POST"
        request.httpBody = Data((form.percentEncodedQuery ?? "").replacingOccurrences(of: "+", with: "%2B").utf8)
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.setValue(base, forHTTPHeaderField: "Origin")
        _ = try send(request)
    }

    @discardableResult
    private func call(_ method: String, _ path: String, _ body: [String: Any]?) throws -> Any? {
        var request = URLRequest(url: URL(string: base + path)!)
        request.httpMethod = method
        if let body {
            request.httpBody = try JSONSerialization.data(withJSONObject: body)
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        let data = try send(request)
        return data.isEmpty ? nil : try? JSONSerialization.jsonObject(with: data)
    }

    /// The session cookie the signup set rides along in the ephemeral session's cookie store.
    private func send(_ request: URLRequest) throws -> Data {
        let sem = DispatchSemaphore(value: 0)
        nonisolated(unsafe) var result: (Data?, URLResponse?, Error?)
        session.dataTask(with: request) { data, response, error in
            result = (data, response, error)
            sem.signal()
        }.resume()
        sem.wait()
        if let error = result.2 { throw error }
        let status = (result.1 as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else {
            throw NSError(domain: "TestAccount", code: status, userInfo: [NSLocalizedDescriptionKey: "\(request.httpMethod ?? "") \(request.url!.path): \(status) \(String(decoding: result.0 ?? Data(), as: UTF8.self))"])
        }
        return result.0 ?? Data()
    }
}

extension XCUIApplication {
    /// Sync, in Library's place: the Library tab, then its +, unless Library shows Sync already.
    @MainActor
    func openSync() {
        tabBars.buttons["tabLibrary"].tap()
        if tables["sync"].waitForExistence(timeout: 1) { return }
        let add = buttons["librarySync"]
        XCTAssertTrue(add.waitForExistence(timeout: 5), "Library's + opens Sync")
        add.tap()
        XCTAssertTrue(tables["sync"].waitForExistence(timeout: 5), "Sync in Library's place")
    }
}