import Foundation

/// What Plans decides (apps/docs/SPEC.md FR-2.15), as plain values; the rules Android applies too
/// run testdata/client-rules' `plan-*` and `plans-*` files.
public enum PlanRules {
    /// How many points between a plan's ends its directions go through: a link opened in a phone's
    /// browser takes three, Google Maps' limit there.
    public static let pointsBetween = 3

    /// The box around route, [west, south, east, north], for the camera; nil with no point.
    public static func box(_ route: [[[Double]]]) -> [Double]? {
        let points = route.flatMap { $0 }
        guard let first = points.first else { return nil }
        return points.reduce([first[0], first[1], first[0], first[1]]) { box, p in
            [min(box[0], p[0]), min(box[1], p[1]), max(box[2], p[0]), max(box[3], p[1])]
        }
    }

    /// route's start, between points evenly along it and its end, for directions.
    public static func waypoints(_ route: [[[Double]]], between: Int = pointsBetween) -> [[Double]] {
        let points = route.flatMap { $0 }
        guard let first = points.first, let last = points.last else { return [] }
        // Each stretch's own segments: none over a gap.
        let segments = route.flatMap { zip($0, $0.dropFirst()) }.map { (from: $0, to: $1, length: meters($0, $1)) }
        let total = segments.reduce(0) { $0 + $1.length }
        func at(_ target: Double) -> [Double] {
            var passed = 0.0
            for s in segments {
                if s.length > 0, passed + s.length >= target {
                    let part = (target - passed) / s.length
                    return [s.from[0] + (s.to[0] - s.from[0]) * part, s.from[1] + (s.to[1] - s.from[1]) * part]
                }
                passed += s.length
            }
            return last
        }
        let middle = total > 0 && between > 0 ? (1...between).map { at(total * Double($0) / Double(between + 1)) } : []
        return ([first] + middle + [last]).map { [wrapped($0[0]), $0[1]] }
    }

    private static func wrapped(_ lon: Double) -> Double {
        if (-180...180).contains(lon) { return lon }
        let turned = (lon + 180).truncatingRemainder(dividingBy: 360)
        return (turned < 0 ? turned + 360 : turned) - 180
    }

    private static func meters(_ a: [Double], _ b: [Double]) -> Double {
        let rad = Double.pi / 180
        let h = pow(sin((b[1] - a[1]) * rad / 2), 2) + cos(a[1] * rad) * cos(b[1] * rad) * pow(sin((b[0] - a[0]) * rad / 2), 2)
        return 2 * 6_371_008.8 * asin(min(1, h.squareRoot()))
    }

    /// Google Maps' `travelmode` for a plan of kind, or nil to leave it to the maps app.
    public static func travelMode(_ kind: TrackKind) -> String? {
        switch kind {
        case .foot: "walking"
        case .wheels, .solowheel, .eScooter: "bicycling"
        case .motor: "driving"
        case .other: nil
        }
    }

    private static func place(_ p: [Double], comma: String) -> String {
        String(format: "%.6f%@%.6f", locale: Locale(identifier: "en_US_POSIX"), p[1], comma, p[0])
    }

    /// Google Maps' directions to route's start. They name no origin, so they set out from where the
    /// person is, and no way of travel: a ride often starts with a drive to it.
    public static func startGoogleURL(_ route: [[[Double]]]) -> String? {
        waypoints(route, between: 0).first.map { "https://www.google.com/maps/dir/?api=1&destination=\(place($0, comma: "%2C"))" }
    }

    /// Apple Maps' directions to route's start, as startGoogleURL's. Before iOS 18.4 (unified false)
    /// it takes only its older links.
    public static func startAppleURL(_ route: [[[Double]]], unified: Bool = true) -> String? {
        waypoints(route, between: 0).first.map {
            (unified ? "https://maps.apple.com/directions?destination=" : "https://maps.apple.com/?daddr=") + place($0, comma: ",")
        }
    }

    /// Google Maps' directions through points (developers.google.com/maps/documentation/urls).
    public static func googleURL(_ points: [[Double]], mode: String?) -> String? {
        guard points.count > 1 else { return nil }
        let places = points.map { place($0, comma: "%2C") }
        var url = "https://www.google.com/maps/dir/?api=1&origin=\(places[0])&destination=\(places[places.count - 1])"
        if places.count > 2 { url += "&waypoints=" + places[1..<(places.count - 1)].joined(separator: "%7C") }
        if let mode { url += "&travelmode=\(mode)" }
        return url
    }

    /// Apple Maps' directions through points, asked to travel as travelMode says
    /// (developer.apple.com/documentation/mapkit/unified-map-urls). Before iOS 18.4 (stops false)
    /// its links take no stops, only the two ends, and have no word for cycling.
    public static func appleURL(_ points: [[Double]], mode: String?, stops: Bool) -> String? {
        guard points.count > 1 else { return nil }
        let places = points.map { place($0, comma: ",") }
        let last = places[places.count - 1]
        if stops {
            let words = ["walking": "walking", "bicycling": "cycling", "driving": "driving"]
            return "https://maps.apple.com/directions?source=\(places[0])"
                + places[1..<(places.count - 1)].map { "&waypoint=\($0)" }.joined()
                + "&destination=\(last)" + (mode.flatMap { words[$0] }.map { "&mode=\($0)" } ?? "")
        }
        let flags = ["walking": "w", "driving": "d"]
        return "https://maps.apple.com/?saddr=\(places[0])&daddr=\(last)" + (mode.flatMap { flags[$0] }.map { "&dirflg=\($0)" } ?? "")
    }

    /// What Edit writes: nil for what stays as it is.
    public struct Edit: Equatable, Sendable {
        public let name: String?
        public let trackType: String?
        public var isEmpty: Bool { name == nil && trackType == nil }
    }

    /// Edit's form over a plan of name and trackType, or nil while it can't be saved.
    public static func edit(name: String, trackType: String, typedName: String, pickedType: String) -> Edit? {
        let nextName = typedName.trimmingCharacters(in: .whitespacesAndNewlines)
        let nextType = pickedType.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !nextName.isEmpty, !nextType.isEmpty else { return nil }
        return Edit(name: nextName == name ? nil : nextName, trackType: nextType == trackType ? nil : nextType)
    }

    public struct Marks: Equatable, Sendable {
        public var focused: String?
        public var pinned: String?

        public init(focused: String?, pinned: String?) {
            self.focused = focused
            self.pinned = pinned
        }
    }

    /// marks once the account's plans were read again as listed.
    public static func afterRead(listed: [String], marks: Marks) -> Marks {
        Marks(focused: marks.focused.flatMap { listed.contains($0) ? $0 : nil }, pinned: marks.pinned.flatMap { listed.contains($0) ? $0 : nil })
    }

    /// The plans the map draws on tab.
    public static func shown(tab: PanelTab, plans: [String], pinned: String?) -> [String] {
        switch tab {
        case .plans: plans
        case .tracks: plans.filter { $0 == pinned }
        case .trips, .library, .sync: []
        }
    }

    /// The plan a tap focuses with track and plan under it.
    public static func tapped(tab: PanelTab, track: String?, plan: String?) -> String? {
        switch tab {
        case .plans: plan
        case .tracks: track == nil ? plan : nil
        case .trips, .library, .sync: nil
        }
    }

    /// Where leaving Plans goes: the map when the pinned plan's line on it opened Plans, else You.
    public enum Back: Equatable, Sendable { case you, map }

    public static func back(fromMap: Bool) -> Back { fromMap ? .map : .you }
}
