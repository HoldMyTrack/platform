import Foundation

/// One point of a track: where, and when in Unix milliseconds.
public struct RoutePoint: Equatable, Sendable {
    public let lon: Double
    public let lat: Double
    public let t: Int

    public init(lon: Double, lat: Double, t: Int) {
        self.lon = lon
        self.lat = lat
        self.t = t
    }
}

/// A span of times, both ends inclusive.
public struct TimeSpan: Equatable, Sendable {
    public let from: Int
    public let to: Int

    public init(_ from: Int, _ to: Int) {
        self.from = from
        self.to = to
    }
}

/// The edit the server stores for a track (root docs/IMPLEMENTATION.md §4.7.7), by timestamp:
/// add points, keep one span, remove others, break others leaving a gap, drop single points, move
/// points elsewhere.
public struct RouteEdit: Equatable, Sendable {
    public var keep: TimeSpan?
    public var remove: [TimeSpan] = []
    /// Spans whose points strictly between the ends go, with a gap left between the ends.
    public var breaks: [TimeSpan] = []
    public var drop: [Int] = []
    /// A point's new lon and lat, by its time.
    public var move: [Int: [Double]] = [:]
    /// An added point's lon and lat, by its time.
    public var add: [Int: [Double]] = [:]

    public init(
        keep: TimeSpan? = nil, remove: [TimeSpan] = [], breaks: [TimeSpan] = [], drop: [Int] = [],
        move: [Int: [Double]] = [:], add: [Int: [Double]] = [:]
    ) {
        self.keep = keep
        self.remove = remove
        self.breaks = breaks
        self.drop = drop
        self.move = move
        self.add = add
    }

    public var isEmpty: Bool {
        keep == nil && remove.isEmpty && breaks.isEmpty && drop.isEmpty && move.isEmpty && add.isEmpty
    }
}

/// Points and where each stretch starts in them, 0 first (ADR-0050).
public struct Stretched: Equatable, Sendable {
    public let points: [RoutePoint]
    public let starts: [Int]

    public init(points: [RoutePoint], starts: [Int]) {
        self.points = points
        self.starts = starts
    }
}

/// One step of an Edit route session.
public enum EditOp: Equatable, Sendable {
    /// Keep only the points from one time to another (inclusive): Chop.
    case chop(keep: TimeSpan)
    /// Remove the points between two knobs and join the knob points: Bridge.
    case bridge(remove: TimeSpan)
    /// Remove the points between two knobs and leave a gap between the knob points, the later one
    /// starting a stretch (ADR-0050): Break.
    case breakAt(ends: TimeSpan)
    /// Remove one point: Delete point.
    case drop(t: Int)
    /// Put one point somewhere else: Move point.
    case move(t: Int, lon: Double, lat: Double)
    /// Put a new point at lon and lat, at time t between its neighbours': Add point.
    case add(t: Int, lon: Double, lat: Double)
    /// Discard every earlier edit, including the one saved before this session.
    case reset
    /// Split the track in two at one point (§4.7.8). Not part of the edit: Save sends it beside
    /// the folded edit, which then applies to both pieces.
    case split(t: Int)
}

/// The Edit route session's history. A session is the edit the track already had when the
/// editor opened (base) plus a stack of ops committed since. What the map shows is always a
/// replay of the whole stack on top of the original points, never a mutated copy: Undo pops one
/// op, Cancel drops the stack, and Apply folds it into the one RouteEdit the server stores.
/// Every op addresses points by time, as the server's edit does, so the fold is collecting them.
public enum EditRouteOps {
    /// Folds base and the op stack into one edit; an unedited track folds to an empty one. Moving
    /// or deleting an added point changes its add entry, and adding one takes its moment out of the
    /// ranges removed before it, or it would be removed too.
    public static func fold(_ base: RouteEdit?, _ ops: [EditOp]) -> RouteEdit {
        var edit = base ?? RouteEdit()
        for op in ops {
            switch op {
            case .reset: edit = RouteEdit()
            case .chop(let keep):
                edit.keep = edit.keep.map { TimeSpan(max($0.from, keep.from), min($0.to, keep.to)) } ?? keep
            case .bridge(let remove): edit.remove.append(remove)
            case .breakAt(let ends): edit.breaks.append(ends)
            case .drop(let t):
                if edit.add.removeValue(forKey: t) == nil { edit.drop.append(t) }
            // A point dragged twice ends where it was dropped last.
            case .move(let t, let lon, let lat):
                if edit.add[t] != nil { edit.add[t] = [lon, lat] } else { edit.move[t] = [lon, lat] }
            case .add(let t, let lon, let lat):
                edit.remove = edit.remove.flatMap { without($0, t) }
                edit.add[t] = [lon, lat]
            case .split: break
            }
        }
        return edit
    }

    /// What is left of range without the moment t.
    private static func without(_ range: TimeSpan, _ t: Int) -> [TimeSpan] {
        if t < range.from || t > range.to { return [range] }
        return [TimeSpan(range.from, t - 1), TimeSpan(t + 1, range.to)].filter { $0.from <= $0.to }
    }

    /// The points that survive edit, in order, moved where it moves them: the same as the
    /// server's, so what the editor shows is exactly what Apply will produce.
    public static func apply(_ points: [RoutePoint], _ edit: RouteEdit) -> [RoutePoint] {
        applyStretched(points, starts: [0], edit).points
    }

    /// apply with the stretches: starts are where they start in points, and the result's are
    /// where they start in what survives. As on the server, a removed point's gap moves to the next
    /// point kept, the first point kept at or after a Break's later end starts a stretch, and an
    /// added point goes after any at its moment and starts none.
    public static func applyStretched(_ points: [RoutePoint], starts: [Int], _ edit: RouteEdit) -> Stretched {
        let startSet = Set(starts)
        var marked = points.enumerated().map { (point: $0.element, starting: $0.offset > 0 && startSet.contains($0.offset)) }
        // An added point from the server that isn't a [lon, lat] pair is left out.
        let added = edit.add.compactMap { t, at in at.count >= 2 ? (t: t, lon: at[0], lat: at[1]) : nil }.sorted { $0.t < $1.t }
        if !added.isEmpty {
            var withAdded: [(point: RoutePoint, starting: Bool)] = []
            var i = 0
            for a in added {
                while i < marked.count && marked[i].point.t <= a.t {
                    withAdded.append(marked[i])
                    i += 1
                }
                withAdded.append((RoutePoint(lon: a.lon, lat: a.lat, t: a.t), false))
            }
            marked = withAdded + marked[i...]
        }
        let drop = Set(edit.drop)
        var broken = Array(repeating: false, count: edit.breaks.count)
        var out: [RoutePoint] = []
        var outStarts = [0]
        var carry = false
        for (p, starting) in marked {
            let t = p.t
            var gone = drop.contains(t)
                || edit.remove.contains { t >= $0.from && t <= $0.to }
                || edit.breaks.contains { t > $0.from && t < $0.to }
            if let keep = edit.keep, t < keep.from || t > keep.to { gone = true }
            if gone {
                carry = carry || starting
                continue
            }
            var starts = starting || carry
            carry = false
            for (i, span) in edit.breaks.enumerated() where !broken[i] && t >= span.to {
                broken[i] = true
                starts = true
            }
            if starts && !out.isEmpty { outStarts.append(out.count) }
            // A move from the server that isn't a [lon, lat] pair leaves the point where it was.
            if let to = edit.move[t], to.count >= 2 {
                out.append(RoutePoint(lon: to[0], lat: to[1], t: t))
            } else {
                out.append(p)
            }
        }
        return Stretched(points: out, starts: outStarts)
    }

    /// Each stretch's first and last index within points from...to, so a line drawn over them
    /// never crosses a gap.
    public static func stretchRuns(_ starts: [Int], from: Int, to: Int) -> [ClosedRange<Int>] {
        var runs: [ClosedRange<Int>] = []
        var a = from
        for s in starts where s > from && s <= to {
            runs.append(a...(s - 1))
            a = s
        }
        if a <= to { runs.append(a...to) }
        return runs
    }

    /// Whether any stretch holds two points or more: whether there's a route to draw.
    public static func hasLine(_ stretched: Stretched) -> Bool {
        stretchRuns(stretched.starts, from: 0, to: stretched.points.count - 1).contains { $0.upperBound > $0.lowerBound }
    }

    /// v rounded to the 1e-6° (about 0.1 m) the server sends points in. Halves round up, as the
    /// web's Math.round.
    private static func round6(_ v: Double) -> Double { (v * 1e6 + 0.5).rounded(.down) / 1e6 }

    /// The op Move point commits: the point at t dropped at lon and lat, rounded to 1e-6°.
    public static func move(t: Int, lon: Double, lat: Double) -> EditOp {
        .move(t: t, lon: round6(lon), lat: round6(lat))
    }

    /// The op Chop commits for knobs on visible[lo] and visible[hi], or nil when the
    /// knobs sit on both ends and there's nothing to chop.
    public static func chop(_ visible: [RoutePoint], lo: Int, hi: Int) -> EditOp? {
        if lo <= 0 && hi >= visible.count - 1 { return nil }
        if hi - lo < 1 { return nil } // a track needs two points to stay a track
        return .chop(keep: TimeSpan(visible[lo].t, visible[hi].t))
    }

    /// The op Bridge commits: removes every point strictly between the knobs, so the two
    /// knob points survive and are joined. nil when there's nothing between them.
    public static func bridge(_ visible: [RoutePoint], lo: Int, hi: Int) -> EditOp? {
        if hi - lo < 2 { return nil }
        return .bridge(remove: TimeSpan(visible[lo + 1].t, visible[hi - 1].t))
    }

    /// The op Break commits for knobs on visible[lo] and visible[hi], whose stretches
    /// start at starts: removes every point strictly between them and leaves a gap. nil when it
    /// would change nothing, or leave no stretch of two points.
    public static func breakAt(_ visible: [RoutePoint], starts: [Int], lo: Int, hi: Int) -> EditOp? {
        if hi <= lo || (hi == lo + 1 && starts.contains(hi)) { return nil }
        let ends = TimeSpan(visible[lo].t, visible[hi].t)
        let after = applyStretched(visible, starts: starts, RouteEdit(breaks: [ends]))
        return hasLine(after) ? .breakAt(ends: ends) : nil
    }

    /// The op Add point commits on the segment from a to b: a point at lon and lat, rounded to
    /// 1e-6° as a move is, at a time between theirs in proportion to its distance from each, or the
    /// nearest after it, else before it, that isn't in recorded: at a removed point's own moment it
    /// would bring that point back. nil when the two have no millisecond free between them.
    public static func addBetween(_ a: RoutePoint, _ b: RoutePoint, lon: Double, lat: Double, recorded: Set<Int> = []) -> EditOp? {
        if b.t - a.t < 2 { return nil }
        let at = RoutePoint(lon: round6(lon), lat: round6(lat), t: 0)
        let da = haversine(a, at)
        let db = haversine(at, b)
        let f = da + db > 0 ? da / (da + db) : 0.5
        let share = min(b.t - 1, max(a.t + 1, Int((Double(a.t) + f * Double(b.t - a.t) + 0.5).rounded(.down))))
        guard let t = (share..<b.t).first(where: { !recorded.contains($0) })
            ?? ((a.t + 1)...share).last(where: { !recorded.contains($0) }) else { return nil }
        return .add(t: t, lon: at.lon, lat: at.lat)
    }

    /// Where on the segment a-b lon and lat is nearest, as a fraction from a, and how far,
    /// squared: measured flat, with longitude scaled by the cosine of the latitude.
    public static func segmentNearest(_ a: RoutePoint, _ b: RoutePoint, lon: Double, lat: Double) -> (f: Double, d: Double) {
        let k = cos(lat * Double.pi / 180)
        let ax = (a.lon - lon) * k
        let ay = a.lat - lat
        let bx = (b.lon - lon) * k
        let by = b.lat - lat
        let dx = bx - ax
        let dy = by - ay
        let len = dx * dx + dy * dy
        let f = len > 0 ? min(1, max(0, -(ax * dx + ay * dy) / len)) : 0
        let x = ax + f * dx
        let y = ay + f * dy
        return (f, x * x + y * y)
    }

    /// The point the session splits the track at, or nil: at most one split per session.
    public static func splitPoint(_ ops: [EditOp]) -> Int? {
        for case .split(let t) in ops { return t }
        return nil
    }

    /// Cumulative walked distance in meters at each point: the slider's readout. Nothing is
    /// walked across a gap, into a stretch starting at starts.
    public static func cumulativeDistances(_ points: [RoutePoint], starts: [Int] = [0]) -> [Double] {
        let startSet = Set(starts)
        var out: [Double] = []
        var acc = 0.0
        for i in points.indices {
            if i > 0 && !startSet.contains(i) { acc += haversine(points[i - 1], points[i]) }
            out.append(acc)
        }
        return out
    }

    private static let earthRadius = 6371008.8

    private static func haversine(_ a: RoutePoint, _ b: RoutePoint) -> Double {
        let toRad = Double.pi / 180
        let dLat = (b.lat - a.lat) * toRad
        let dLon = (b.lon - a.lon) * toRad
        let h = pow(sin(dLat / 2), 2) + cos(a.lat * toRad) * cos(b.lat * toRad) * pow(sin(dLon / 2), 2)
        return 2 * earthRadius * asin(min(1, h.squareRoot()))
    }
}
