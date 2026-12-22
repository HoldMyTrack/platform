import Foundation

/// The map's place search (apps/docs/SPEC.md FR-2.14, root docs/SPEC.md FR-4.15): what a search
/// sends, which answer the field shows, and the pin on the place picked. The text, the reuse of an
/// answer, the box and the pin are shared rules (testdata/client-rules/place-*.json).
public enum PlaceSearch {
    /// The layers document's group, and its GeoJSON source, holding the pin.
    public static let group = "searched-place"
    /// The pin's image, which the app draws in the colors the document gives.
    public static let pinImage = "searched-place-pin"
    static let pinKey = "holdmytrack:pin"

    /// The longest search the server takes, in characters (services/server/api/paths/places.yaml).
    public static let maxQuery = 200

    /// What Go's `unicode.IsSpace` counts as space: the server's `strings.Fields` splits on these.
    private static func isSpace(_ s: Unicode.Scalar) -> Bool {
        switch s.value {
        case 0x09...0x0D, 0x20, 0x85, 0xA0, 0x1680, 0x2000...0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000: true
        default: false
        }
    }

    /// What a search sends, as the server reads it: each run of space one space, none at the ends,
    /// empty when there is nothing to send. Control characters, which the server refuses and no one
    /// sees in the field, are dropped; the text is cut to maxQuery characters (Unicode scalars, as
    /// the server counts them).
    public static func searchText(_ input: String) -> String {
        var words: [String] = []
        var word = String.UnicodeScalarView()
        for s in input.unicodeScalars {
            if isSpace(s) {
                if !word.isEmpty { words.append(String(word)) }
                word = String.UnicodeScalarView()
            } else if s.properties.generalCategory != .control {
                word.append(s)
            }
        }
        if !word.isEmpty { words.append(String(word)) }
        let cut = String(String.UnicodeScalarView(words.joined(separator: " ").unicodeScalars.prefix(maxQuery)))
        return String(cut.unicodeScalars.reversed().drop(while: isSpace).reversed().map(Character.init))
    }

    /// The map's view as the endpoint's `bbox`: west,south,east,north. The server rounds it
    /// outward and decides which views to ignore (root docs/IMPLEMENTATION.md §4.37).
    public static func viewParam(west: Double, south: Double, east: Double, north: Double) -> String {
        [west, south, east, north].map { String(format: "%.4f", $0) }.joined(separator: ",")
    }

    /// A found place's box as the camera fits it: a place across the antimeridian comes with west
    /// greater than east, and goes east past 180 instead.
    public static func placeBox(_ bbox: [Double]) -> [Double] {
        let (west, south, east, north) = (bbox[0], bbox[1], bbox[2], bbox[3])
        return [west, south, east < west ? east + 360 : east, north]
    }

    /// Where a search stands: asked, answered from Nominatim or from the outlines, or failed.
    public enum Outcome: String, Sendable { case loading, nominatim, outlines, failed }

    /// Whether the same search over the same view shows this outcome again instead of asking: each
    /// request takes one of Nominatim's slots. An answer from the outlines or a failure is asked
    /// again, since Nominatim may answer now; the server caches neither.
    public static func reuses(_ outcome: Outcome) -> Bool {
        outcome == .loading || outcome == .nominatim
    }

    /// The line under the results that says who answered.
    public enum Credit: String, Sendable { case nominatim, outlines, outlinesDemo }

    /// Which line an answer gets. The demo never reaches Nominatim, so its line doesn't suggest
    /// that a later search finds more.
    public static func credit(outlines: Bool, demo: Bool) -> Credit {
        guard outlines else { return .nominatim }
        return demo ? .outlinesDemo : .outlines
    }

    /// Whether the field's text keeps the pin on the place picked from the search pickedFor: only
    /// while it still says that search, so any edit that changes it, emptying it included, takes
    /// the pin away.
    public static func keepsPin(pickedFor: String?, text: String) -> Bool {
        pickedFor != nil && searchText(text) == pickedFor
    }

    /// The answer shown under the field's text: only the one for what it says, so an edit hides an
    /// answer until that is asked, or the text is back.
    public static func current(_ answer: PlaceSearchAnswer?, text: String) -> PlaceSearchAnswer? {
        guard let answer, answer.q == searchText(text) else { return nil }
        return answer
    }

    /// What VoiceOver hears for an answer.
    public enum Announcement: Equatable, Sendable { case searching, none, found(Int), failed(String) }

    public static func announcement(_ answer: PlaceSearchAnswer) -> Announcement {
        switch answer.state {
        case .loading: .searching
        case .failed(let message): .failed(message)
        case .done(let places, _): places.isEmpty ? .none : .found(places.count)
        }
    }

    /// The pin's source data: the picked place's point, or nothing.
    public static func pinFeatures(_ place: Place?) -> JSONValue {
        let features: [JSONValue] = place.map { p in
            [.object([
                "type": .string("Feature"),
                "properties": .object([:]),
                "geometry": .object(["type": .string("Point"), "coordinates": .array([.number(p.lon), .number(p.lat)])]),
            ])]
        } ?? []
        return .object(["type": .string("FeatureCollection"), "features": .array(features)])
    }

    /// The pin's colors, which the document gives and the app draws its shape in.
    public static func pinColors(_ document: LayersDocument) -> (fill: String, ring: String)? {
        for layer in document.groups.first(where: { $0.id == group })?.layers ?? [] {
            if let fill = layer["metadata"]?[pinKey]?["fill"]?.string, let ring = layer["metadata"]?[pinKey]?["ring"]?.string { return (fill, ring) }
        }
        return nil
    }
}

/// A search's answer, with the text it asked for.
public struct PlaceSearchAnswer: Equatable, Sendable {
    public enum State: Equatable, Sendable {
        case loading
        case done(places: [Place], outlines: Bool)
        case failed(String)
    }

    public let q: String
    public let state: State

    public init(q: String, state: State) {
        self.q = q
        self.state = state
    }
}

/// A place or address a search found.
public struct Place: Equatable, Sendable {
    public let name: String
    public let detail: String
    public let lat: Double
    public let lon: Double
    /// West, south, east, north; west is greater than east across the antimeridian.
    public let bbox: [Double]

    public init(name: String, detail: String, lat: Double, lon: Double, bbox: [Double]) {
        self.name = name
        self.detail = detail
        self.lat = lat
        self.lon = lon
        self.bbox = bbox
    }
}

extension APIClient {
    /// `GET /v2/places/search` for q, near the view: the places found, and whether only the
    /// outlines answered (root docs/SPEC.md FR-4.15).
    public func searchPlaces(_ q: String, view: String) async throws -> (places: [Place], outlines: Bool) {
        let json: PlaceSearchJSON = try decode(try await send("GET", "v2/places/search", query: [URLQueryItem(name: "q", value: q), URLQueryItem(name: "bbox", value: view)]))
        let places = json.places.compactMap { p in p.bbox.count == 4 ? Place(name: p.name, detail: p.detail, lat: p.lat, lon: p.lon, bbox: p.bbox) : nil }
        return (places, json.source == "outlines")
    }
}
