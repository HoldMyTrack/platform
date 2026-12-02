import Foundation

/// A route's stretches on the phone, before it's sent (ADR-0050): where each starts among its
/// points, 0 first. The server measures and draws each on its own, so the Sync tab's rows do too.
public enum Stretches {
    /// Where each stretch starts in points: 0, and each point marked startsStretch.
    public static func starts(_ points: [RecordedPoint]) -> [Int] {
        [0] + points.indices.filter { $0 > 0 && points[$0].startsStretch }
    }

    /// Each stretch's indices among count points.
    public static func runs(_ starts: [Int], count: Int) -> [Range<Int>] {
        let inside = starts.filter { $0 < count }
        return inside.enumerated().map { i, from in from..<(i + 1 < inside.count ? inside[i + 1] : count) }
    }

    /// points cut where each point marked startsStretch begins, so no line crosses a pause; a
    /// stretch of fewer than two points has no line.
    public static func lines(_ points: [RecordedPoint]) -> [ArraySlice<RecordedPoint>] {
        runs(starts(points), count: points.count).filter { $0.count >= 2 }.map { points[$0] }
    }

    /// Where a health service's route starts each stretch, from its points' times (never falling)
    /// and its pauses (start, end, any order): the first point after a pause's start and the first
    /// at or after its end each start one, so points recorded during a pause are a stretch of
    /// their own. Android's Stretches.fromPauses; both run
    /// `testdata/client-rules/pause-stretches.json`.
    public static func fromPauses(_ times: [Date], _ pauses: [(start: Date, end: Date)]) -> [Int] {
        var starts: Set<Int> = [0]
        for pause in pauses {
            if let i = times.firstIndex(where: { $0 > pause.start }), i > 0 { starts.insert(i) }
            if let i = times.firstIndex(where: { $0 >= pause.end }), i > 0 { starts.insert(i) }
        }
        return starts.sorted()
    }

    /// points with each one starting a stretch at starts marked, and only those.
    public static func marked(_ points: [RecordedPoint], starts: [Int]) -> [RecordedPoint] {
        let set = Set(starts)
        return points.enumerated().map { i, p in
            var p = p
            p.startsStretch = i > 0 && set.contains(i)
            return p
        }
    }

    /// The route's length in meters, each stretch's own: nothing across a gap.
    public static func meters(_ points: [RecordedPoint]) -> Double {
        points.indices.dropFirst().reduce(0) { total, i in points[i].startsStretch ? total : total + Recording.distance(points[i - 1], points[i]) }
    }
}
