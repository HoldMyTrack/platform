import Foundation

/// How the camera frames tracks it flies to.
public enum MapFraming {
    /// The furthest a flight zooms in.
    public static let maxZoom = 15.0

    /// A fit's top and bottom padding (testdata/client-rules/frame-padding.json): under top, above
    /// what covers the bottom of a map height tall plus pad. When they leave no room, as with the
    /// sheet open all the way, the fit keeps a strip of minSpan, taken from the top first.
    public static func padding(height: Double, top: Double, coveredBelow: Double, pad: Double = 48, minSpan: Double = 96) -> (top: Double, bottom: Double) {
        let bottom = coveredBelow + pad
        let fitTop = min(top, max(pad, height - bottom - minSpan))
        let fitBottom = min(bottom, max(pad, height - fitTop - minSpan))
        return (fitTop, fitBottom)
    }

    /// A fit's padding on each side of the map.
    public struct Edges: Equatable, Sendable {
        public var top, left, bottom, right: Double
        public init(top: Double, left: Double, bottom: Double, right: Double) {
            (self.top, self.left, self.bottom, self.right) = (top, left, bottom, right)
        }
    }

    /// The edge padding to pass MapLibre for padding measured from the map's edges: MapLibre adds
    /// its content inset, the safe area with the tab bar, to every camera's edge padding.
    public static func lessInset(_ padding: Edges, inset: Edges) -> Edges {
        Edges(top: max(0, padding.top - inset.top), left: max(0, padding.left - inset.left),
              bottom: max(0, padding.bottom - inset.bottom), right: max(0, padding.right - inset.right))
    }

    /// The box about box's centre that a fit into a strip width by height points, on a map turned
    /// to bearing degrees, shows at maxZoom. The strip's own box, turned, would need more room
    /// than the strip has, so it's scaled down until its corners fit.
    public static func capBox(about box: [Double], width: Double, height: Double, bearing: Double, maxZoom: Double) -> [Double] {
        let lat = (box[1] + box[3]) / 2, lon = (box[0] + box[2]) / 2
        let turn = bearing * .pi / 180
        let (s, c) = (abs(sin(turn)), abs(cos(turn)))
        let scale = 1 / max((width * c + height * s) / width, (width * s + height * c) / height)
        // MapLibre's world is 512 points wide at zoom 0.
        let degreesPerPoint = 360 / (512 * pow(2, maxZoom))
        let halfLon = width / 2 * scale * degreesPerPoint
        let halfLat = height / 2 * scale * degreesPerPoint * cos(lat * .pi / 180)
        return [lon - halfLon, lat - halfLat, lon + halfLon, lat + halfLat]
    }

    /// The smallest box `[west, south, east, north]` holding every box, the short way round:
    /// across the antimeridian east passes 180 (Android's BoxUnion).
    public static func union(_ boxes: [[Double]]) -> [Double]? {
        guard !boxes.isEmpty else { return nil }
        let arcs = boxes.map { b -> (Double, Double) in
            let shift = 360 * ((b[0] + 180) / 360).rounded(.down)
            return (b[0] - shift, b[2] - shift)
        }
        var best = (-180.0, 180.0)
        for (start, _) in arcs {
            var end = start
            for (west, east) in arcs { end = max(end, west < start ? east + 360 : east) }
            if end - start < best.1 - best.0 { best = (start, end) }
        }
        return [best.0, boxes.map { $0[1] }.min()!, best.1, boxes.map { $0[3] }.max()!]
    }
}
