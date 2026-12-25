/// Where the map's Tracks sheet rests (apps/docs/SPEC.md FR-2.7): its head alone,
/// half the map, or nearly all of it.
public enum SheetDetent: Int, Equatable, Sendable, CaseIterable {
    case collapsed, half, expanded
}

public enum SheetRules {
    /// The sheet's height at each detent, in a container height tall, with a head of head: never
    /// shorter than its head; open all the way, the whole container, over the map's top row as on
    /// Android; half in between, or as tall as its head and least of its content where half a
    /// landscape phone is too short for them.
    public static func heights(container: Double, head: Double, least: Double = 0) -> [SheetDetent: Double] {
        let expanded = max(head, container)
        let half = min(expanded, max(head + least, container / 2))
        return [.collapsed: head, .half: half, .expanded: expanded]
    }

    /// The detent a drag released at height with velocity (points a second, up positive) comes
    /// to rest at: the one nearest where the motion would carry it in a fifth of a second, so a
    /// flick moves on a detent and a slow release settles on the nearest.
    public static func resting(height: Double, velocity: Double, heights: [SheetDetent: Double]) -> SheetDetent {
        let projected = height + velocity * 0.2
        return SheetDetent.allCases.min { a, b in
            abs((heights[a] ?? 0) - projected) < abs((heights[b] ?? 0) - projected)
        } ?? .collapsed
    }

    /// The handle's tap: a closed sheet opens halfway, an open one closes.
    public static func toggled(_ detent: SheetDetent) -> SheetDetent {
        detent == .collapsed ? .half : .collapsed
    }

    /// A row's tap: an open sheet comes down to half the map, so the focused track shows above it
    /// and the next row is still a tap away; a half or collapsed sheet stays where it is.
    public static func afterRowTap(_ detent: SheetDetent) -> SheetDetent {
        detent == .expanded ? .half : detent
    }
}

/// Which track a tap on the map picks (apps/docs/SPEC.md FR-2.7: a track within 14
/// points of the finger).
public enum TrackTap {
    /// How far from the finger a track still counts as tapped.
    public static let radius = 14.0

    /// The layers a tap is asked about: the tracks group's lines, which draw every track the
    /// panel lists; hidden tracks are filtered out of them, so a tap never picks one.
    public static func layerIDs(_ document: LayersDocument) -> Set<String> {
        Set(document.groups.filter { $0.id == "tracks" }.flatMap(\.layers)
            .filter { $0["type"]?.string == "line" }
            .compactMap { $0["id"]?.string })
    }

    /// The tapped track from the features under the finger, topmost first, each its `id`
    /// attribute: the first that is a track the panel lists, so a stale tile's track of a
    /// deleted track is passed over.
    public static func pick(_ ids: [String?], listed: Set<String>) -> String? {
        ids.lazy.compactMap { $0 }.first { listed.contains($0) }
    }
}