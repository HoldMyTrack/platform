import Foundation

/// A route drawn before the journey (root docs/SPEC.md FR-18.1). Its route is a line of
/// `[lon, lat]` points per stretch between gaps, its longitudes past ±180 across the antimeridian.
public struct Plan: Equatable, Sendable {
    public let id: String
    public let name: String
    public let trackType: String
    public let distanceMeters: Double
    public let route: [[[Double]]]

    public init(id: String, name: String, trackType: String, distanceMeters: Double, route: [[[Double]]]) {
        self.id = id
        self.name = name
        self.trackType = trackType
        self.distanceMeters = distanceMeters
        self.route = route
    }

    init(_ json: PlanJSON) {
        self.init(id: json.id, name: json.name, trackType: json.trackType, distanceMeters: json.distanceMeters, route: json.route)
    }

    var json: PlanJSON { PlanJSON(id: id, name: name, trackType: trackType, distanceMeters: distanceMeters, route: route) }
}

extension APIClient {
    /// `GET /v2/plans`: the account's plans, newest first.
    public func plans() async throws -> [Plan] {
        let json: [PlanJSON] = try decode(try await send("GET", "v2/plans"))
        return json.map(Plan.init)
    }

    /// `PATCH /v2/plans/{id}`: the name, the type or both; what edit leaves nil stays as it is.
    public func updatePlan(_ id: String, _ edit: PlanRules.Edit) async throws -> Plan {
        let json: PlanJSON = try decode(try await send("PATCH", "v2/plans/\(id)", body: PlanPatchJSON(name: edit.name, trackType: edit.trackType)))
        return Plan(json)
    }

    /// `DELETE /v2/plans/{id}`: one already gone counts as deleted.
    public func deletePlan(_ id: String) async throws {
        try await delete("v2/plans/\(id)")
    }

    /// `GET /v2/plans/{id}/gpx`, saved as downloadTracksGPX saves the tracks'.
    public func downloadPlanGPX(_ id: String) async throws -> URL {
        var request = request("GET", "v2/plans/\(id)/gpx")
        request.setValue("application/gpx+xml, application/json", forHTTPHeaderField: "Accept")
        return try await saveAttachment(request)
    }
}

/// Plans on the map: the layers document's `plans` group (root docs/IMPLEMENTATION.md §4.0.6),
/// whose source the app fills.
public enum PlanLines {
    /// The group's id, and its source's.
    public static let group = "plans"
    public static let lineID = "plans-line"
    public static let focusedVar = "focusedPlan"

    /// Each plan's lines, then its ends, the start last so it's on top where a loop ends at it.
    public static func features(_ plans: [Plan]) -> JSONValue {
        let features = plans.flatMap { plan -> [JSONValue] in
            let points = plan.route.flatMap { $0 }
            guard let first = points.first, let last = points.last else { return [] }
            func position(_ p: [Double]) -> JSONValue { .array(p.prefix(2).map { .number($0) }) }
            func feature(_ type: String, _ coordinates: JSONValue, end: String? = nil) -> JSONValue {
                var properties: [String: JSONValue] = ["id": .string(plan.id)]
                if let end { properties["end"] = .string(end) }
                return .object(["type": .string("Feature"), "properties": .object(properties),
                                "geometry": .object(["type": .string(type), "coordinates": coordinates])])
            }
            return [feature("MultiLineString", .array(plan.route.map { .array($0.map(position)) })),
                    feature("Point", position(last), end: "finish"), feature("Point", position(first), end: "start")]
        }
        return .object(["type": .string("FeatureCollection"), "features": .array(features)])
    }

    /// document with the plans group alone, for a map with no session: it needs no tile.
    public static func only(in document: LayersDocument) -> LayersDocument {
        var document = document
        document.groups.removeAll { $0.id != group }
        return document
    }
}

/// The account's plans as last read, and which one is pinned, in one file on the phone, so both
/// open without signal (apps/docs/SPEC.md FR-2.15). The file names its account, is used only
/// for it, and goes with the session.
public struct PlanStore: Sendable {
    public struct Kept: Equatable, Sendable {
        public var plans: [Plan]
        public var pinned: String?

        public init(plans: [Plan], pinned: String?) {
            self.plans = plans
            self.pinned = pinned
        }
    }

    private struct File: Codable {
        let account: String
        let pinned: String?
        let plans: [PlanJSON]
    }

    private let url: URL

    public init(url: URL) { self.url = url }

    /// What's kept for account; nil for nothing, another account's, or a file this build can't read.
    public func read(account: String) -> Kept? {
        guard let data = try? Data(contentsOf: url), let file = try? JSONDecoder().decode(File.self, from: data), file.account == account else { return nil }
        return Kept(plans: file.plans.map(Plan.init), pinned: file.pinned)
    }

    public func write(_ kept: Kept, account: String) {
        guard let data = try? JSONEncoder().encode(File(account: account, pinned: kept.pinned, plans: kept.plans.map(\.json))) else { return }
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? data.write(to: url, options: .atomic)
        // An atomic write makes a new file, so each one is left out of the backup again.
        var file = url
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? file.setResourceValues(values)
    }

    public func clear() { try? FileManager.default.removeItem(at: url) }
}
