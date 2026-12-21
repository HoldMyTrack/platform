import Foundation

/// Why a call to the API failed.
public enum APIError: Error, Equatable, Sendable {
    /// `426 app_outdated`: the server turns this build away (root docs/IMPLEMENTATION.md §4.33).
    case outdated
    /// Any other answer outside 2xx, with the server's code and its message as sent (docs/SPEC.md §1.4),
    /// which the screens show unreworded so the app and the server never disagree.
    case http(status: Int, code: String?, message: String?)
    /// No answer: offline, the server down, or a timeout.
    case unreachable
    /// An answer the app can't read.
    case unreadable

    /// The server's own message, when it sent one.
    public var serverMessage: String? {
        if case .http(_, _, let message) = self, let message, !message.isEmpty { return message }
        return nil
    }
}

/// A document fetched with its ETag, or the word that the one kept is still current.
public enum Fetched: Equatable, Sendable {
    case notModified
    case document(Data, etag: String?)
}


/// Whether the account's coverage is being redrawn, the tile version it's at, and how many places
/// of each Fog level it has explored, nil from a server before the counts.
public struct CoverageStatus: Equatable, Sendable {
    public let rendering: Bool
    public let tileVersion: String
    public let explored: FogLevels.Explored?
}

/// A new session: its token and the account it signs in to.
public struct SessionGrant: Equatable, Sendable {
    public let token: String
    public let account: Account
}

/// Which sign-in providers the server has configured (`GET /v2/auth/providers`).
public struct Providers: Equatable, Sendable {
    public let google: Bool
    public let facebook: Bool
    public let apple: Bool

    public static let none = Providers(google: false, facebook: false, apple: false)
}

/// The JSON API, over URLSession with no client library (apps/ios/docs/ARCHITECTURE.md §2).
/// Every request names the build in its User-Agent and asks in the app's language; the session
/// token goes as a bearer header to the API's own origin only. A `426` from any call is reported
/// through onOutdated before the call throws, so no screen has to recognise it.
public final class APIClient: Sendable {
    public let app: AppInfo
    private let language: String
    private let urlSession: URLSession
    private let token: @Sendable () -> String?

    /// The session's token now, nil when signed out.
    public var sessionToken: String? { token() }
    private let onOutdated: @Sendable () -> Void

    public init(
        app: AppInfo,
        language: String,
        session: URLSession = .shared,
        token: @escaping @Sendable () -> String?,
        onOutdated: @escaping @Sendable () -> Void
    ) {
        self.app = app
        self.language = language
        self.urlSession = session
        self.token = token
        self.onOutdated = onOutdated
    }

    // MARK: Sign-in and session

    public func providers() async throws -> Providers {
        let json: ProvidersJSON = try await decode(send("GET", "v2/auth/providers"))
        return Providers(google: json.google, facebook: json.facebook, apple: json.apple)
    }

    public func login(email: String, password: String) async throws -> SessionGrant {
        try await grant(send("POST", "v2/auth/login", body: CredentialsJSON(email: email, password: password)))
    }

    public func demo() async throws -> SessionGrant {
        try await grant(send("POST", "v2/auth/demo"))
    }

    /// Signs in with the authorization code Sign in with Apple gave the app, exchanged by the
    /// server under the app's bundle ID (root docs/IMPLEMENTATION.md §4.9). name is Apple's, sent
    /// on the first authorization only; with timezone, it's for an account the sign-in creates.
    public func apple(code: String, name: String?, timezone: String) async throws -> SessionGrant {
        try await grant(send("POST", "v2/auth/apple/token", body: AppleTokenJSON(authorizationCode: code, name: name, tz: timezone)))
    }

    /// Redeems a browser sign-in's one-time code with the verifier its challenge was made from.
    public func handoff(code: String, verifier: String) async throws -> SessionGrant {
        try await grant(send("POST", "v2/auth/handoff", body: HandoffJSON(code: code, verifier: verifier)))
    }

    /// The signed-in account, which is also the check that a kept token still works.
    public func me() async throws -> Account {
        let json: AccountJSON = try await decode(send("GET", "v2/auth/me"))
        return Account(json)
    }

    /// Ends the session token names on the server. The phone forgets it without waiting
    /// (apps/docs/SPEC.md FR-1.3), so the token is passed in rather than read when the
    /// request is built, by which time it's gone.
    public func logout(token: String) async throws {
        var request = request("POST", "v2/auth/logout")
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        _ = try await perform(request)
    }

    /// The 6-digit code from the verification email, typed in this session, which stays signed in.
    public func verifyCode(_ code: String) async throws -> Account {
        let json: AccountJSON = try await decode(send("POST", "v2/auth/verify-code", body: CodeJSON(code: code)))
        return Account(json)
    }

    /// Mails a fresh verification code; the server's answer, its hourly limit included, is the
    /// message to show.
    public func resendVerification() async throws -> String {
        let json: MessageJSON = try await decode(send("POST", "v2/auth/resend-verification"))
        return json.message
    }

    // MARK: The map

    /// The basemap style, `GET /v2/map/style/{flavor}?lang=`: unauthenticated and the same for
    /// every account, revalidated with the ETag kept from the last fetch.
    public func mapStyle(flavor: String, language: String, etag: String?) async throws -> Fetched {
        try await fetch("v2/map/style/\(flavor)", query: [URLQueryItem(name: "lang", value: language)], etag: etag)
    }

    /// The account's layers document, `GET /v2/map/layers?flavor=` (ADR-0048).
    public func mapLayers(flavor: String, etag: String?) async throws -> Fetched {
        try await fetch("v2/map/layers", query: [URLQueryItem(name: "flavor", value: flavor)], etag: etag)
    }

    /// A page of track days for the date slider, newest first, before a day if given, with the
    /// account's first track day.
    public func trackDays(limit: Int, before: String?) async throws -> (days: [String], earliest: String?) {
        var items = [URLQueryItem(name: "days", value: String(limit))]
        if let before { items.append(URLQueryItem(name: "before", value: before)) }
        let json: HistogramJSON = try await decode(send("GET", "v2/tracks/histogram", query: items))
        return (json.buckets.map(\.date), json.earliest)
    }

    /// Every track day from from through to, ascending, with its count and distance: the You
    /// tab's numbers and recent weeks (ProfileStats).
    public func trackDays(from: String, to: String) async throws -> [TrackDay] {
        let items = [URLQueryItem(name: "from", value: from), URLQueryItem(name: "to", value: to)]
        let json: HistogramJSON = try await decode(send("GET", "v2/tracks/histogram", query: items))
        return json.buckets.map { TrackDay(date: $0.date, count: $0.count, distanceMeters: $0.distanceMeters) }
    }


    public func coverageStatus() async throws -> CoverageStatus {
        let json: CoverageStatusJSON = try await decode(send("GET", "v2/coverage/status"))
        return CoverageStatus(rendering: json.rendering, tileVersion: json.tileVersion, explored: json.explored.map {
            FogLevels.Explored(countries: $0.countries, regions: $0.regions, counties: $0.counties, cities: $0.cities)
        })
    }

    /// Prepares a request MapLibre is about to send: the API's own get the session and the app's
    /// headers (authorize); every other, the basemap's and the imagery's, gets the API's Origin,
    /// which the basemap's edge rule and the imagery key check (root docs/IMPLEMENTATION.md §5.4).
    public func prepareMapRequest(_ request: inout URLRequest) {
        guard let url = request.url else { return }
        if ApiOrigin.isAPI(url, base: app.apiBaseURL) {
            authorize(&request)
        } else if let origin = Self.origin(of: app.apiBaseURL) {
            request.setValue(origin, forHTTPHeaderField: "Origin")
        }
    }

    /// Deletes the cookies storage would send to the API: a session cookie left on disk is a token
    /// no request reads.
    public func forgetCookies(in storage: HTTPCookieStorage) {
        for cookie in storage.cookies(for: app.apiBaseURL) ?? [] {
            storage.deleteCookie(cookie)
        }
    }

    static func origin(of url: URL) -> String? {
        guard let scheme = url.scheme, let host = url.host else { return nil }
        let port = url.port.map { ":\($0)" } ?? ""
        return "\(scheme)://\(host)\(port)"
    }

    private func fetch(_ path: String, query: [URLQueryItem], etag: String?) async throws -> Fetched {
        var request = request("GET", path)
        var components = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)!
        components.queryItems = query
        request.url = components.url
        if let etag { request.setValue(etag, forHTTPHeaderField: "If-None-Match") }
        // The kept copy is the cache; URLSession's own would answer a revalidation itself.
        request.cachePolicy = .reloadIgnoringLocalCacheData
        let (data, http) = try await exchange(request)
        if http.statusCode == 304 { return .notModified }
        try check(http, data)
        return .document(data, etag: http.value(forHTTPHeaderField: "ETag"))
    }

    // MARK: Requests

    /// The request for path on the API, with the app's headers and, since it's the API's own
    /// origin, the session token.
    func request(_ method: String, _ path: String, body: Data? = nil) -> URLRequest {
        var request = URLRequest(url: app.apiBaseURL.appending(path: path), timeoutInterval: 30)
        request.httpMethod = method
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let body {
            request.httpBody = body
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        authorize(&request)
        return request
    }

    /// Adds the app's headers, and the token when the request is bound for the API's own origin;
    /// a request anywhere else (the basemap, imagery) gets neither the token nor the headers.
    /// The API's requests send and keep no cookie: the server reads its session cookie before the
    /// bearer token, so one kept from another account would sign this one out.
    public func authorize(_ request: inout URLRequest) {
        guard let url = request.url, ApiOrigin.isAPI(url, base: app.apiBaseURL) else { return }
        request.httpShouldHandleCookies = false
        request.setValue(app.userAgent, forHTTPHeaderField: "User-Agent")
        request.setValue(language, forHTTPHeaderField: "Accept-Language")
        if let token = token(), !token.isEmpty {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
    }

    func send(_ method: String, _ path: String, query: [URLQueryItem] = []) async throws -> Data {
        var request = request(method, path)
        if !query.isEmpty, let url = request.url, var c = URLComponents(url: url, resolvingAgainstBaseURL: false) {
            c.queryItems = query
            // URLComponents leaves '+' as is, which the server reads as a space.
            c.percentEncodedQuery = c.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
            request.url = c.url
        }
        return try await perform(request)
    }

    func send<Body: Encodable>(_ method: String, _ path: String, body: Body) async throws -> Data {
        guard let data = try? JSONEncoder().encode(body) else { throw APIError.unreadable }
        return try await perform(request(method, path, body: data))
    }

    func perform(_ request: URLRequest) async throws -> Data {
        try await performWithResponse(request).0
    }

    /// perform with the response, for a call that reads its headers.
    func performWithResponse(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        let (data, http) = try await exchange(request)
        try check(http, data)
        return (data, http)
    }

    private func exchange(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        let data: Data
        let response: URLResponse
        do {
            (data, response) = try await urlSession.data(for: request)
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            throw APIError.unreachable
        }
        guard let http = response as? HTTPURLResponse else { throw APIError.unreadable }
        return (data, http)
    }

    private func check(_ http: HTTPURLResponse, _ data: Data) throws {
        if (200..<300).contains(http.statusCode) { return }
        let failure = try? JSONDecoder().decode(ErrorJSON.self, from: data)
        if http.statusCode == 426 {
            onOutdated()
            throw APIError.outdated
        }
        throw APIError.http(status: http.statusCode, code: failure?.error, message: failure?.message)
    }

    func decode<T: Decodable>(_ data: Data) throws -> T {
        do { return try JSONDecoder().decode(T.self, from: data) } catch { throw APIError.unreadable }
    }

    private func grant(_ data: Data) throws -> SessionGrant {
        let token: SessionTokenJSON = try decode(data)
        let account: AccountJSON = try decode(data)
        return SessionGrant(token: token.sessionToken, account: Account(account))
    }
}
