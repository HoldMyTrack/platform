import Foundation

/// One of the Route tab's tools (root docs/SPEC.md FR-5.7, FR-5.9).
public enum RouteTool: String, CaseIterable, Sendable {
    case chop, bridge, breakAt = "break", split, add, move, delete

    /// Takes two knobs, a section between them.
    public var isRange: Bool { self == .chop || self == .bridge || self == .breakAt }

    /// Its knob moves smoothly along the line, not from point to point.
    public var isSmooth: Bool { self == .add }
}

/// One of a range tool's two knobs.
public enum RangeKnob: String, Sendable { case lo, hi }

/// Why Apply can't run a tool as its knobs stand.
public enum ToolReason: String, Sendable {
    case knobsTogether = "knobs_together", wholeTrack = "whole_track", alreadyGap = "already_gap", noLine = "no_line"
    case splitUsed = "split_used", splitMade = "split_made", splitEnd = "split_end"
    case gap, bridgeGap = "bridge_gap", onPoint = "on_point", noRoom = "no_room", moveDrag = "move_drag"
}

/// The op Apply commits, or why it can't.
public enum ToolOutcome: Equatable, Sendable {
    case op(EditOp)
    case reason(ToolReason)
}

/// A tool and its knobs over the visible points.
public struct ToolState: Sendable {
    public var tool: RouteTool
    public var visible: [RoutePoint]
    public var starts: [Int]
    /// A range tool's knobs, as indices into visible, lo <= hi.
    public var lo: Int
    public var hi: Int
    /// A point tool's knob; Add point's may sit a fraction along a segment.
    public var at: Double
    /// Add point: where the map was tapped, in place of the knob's place on the line.
    public var place: [Double]?
    /// Move point: where its point was dragged to.
    public var moveTo: [Double]?
    /// The point the session already splits at: one split a session, and the other edits wait
    /// for it to be undone, since they would apply to both parts.
    public var splitAt: Int?
    /// Add point: the time of every point recorded, removed or not, none of which it takes.
    public var recorded: Set<Int>

    public init(tool: RouteTool, visible: [RoutePoint], starts: [Int] = [0], lo: Int = 0, hi: Int = 0, at: Double = 0,
                place: [Double]? = nil, moveTo: [Double]? = nil, splitAt: Int? = nil, recorded: Set<Int> = []) {
        self.tool = tool
        self.visible = visible
        self.starts = starts
        self.lo = lo
        self.hi = hi
        self.at = at
        self.place = place
        self.moveTo = moveTo
        self.splitAt = splitAt
        self.recorded = recorded
    }
}

/// A point tool's knob by the time of the point at or before it and the fraction past that
/// point, so an edit that shifts indices (Undo, Reset, a deleted point) leaves it where it was,
/// or on the next point when its own is gone.
public struct PointKnob: Equatable, Sendable {
    public let t: Int
    public let f: Double
}

/// What the map shows of a tool: the result of Apply, drawn over the route as it stands.
public struct ToolDrawing: Equatable, Sendable {
    public struct Knob: Equatable, Sendable {
        public let i: Int
        public let active: Bool
    }

    /// Points Apply removes, as index ranges; every segment touching one is dimmed.
    public var removed: [ClosedRange<Int>] = []
    /// Further segments dimmed, by their first point: one Add point bends away from.
    public var dimmed: [Int] = []
    /// From this point on, the line is the split's second part.
    public var second: Int?
    /// Lines Apply adds, as [lon, lat] pairs.
    public var added: [[[Double]]] = []
    public var knobs: [Knob] = []
    /// A point Apply puts somewhere new, [lon, lat].
    public var ghost: [Double]?
    /// A point Apply deletes.
    public var cross: Int?
}

/// The Route tab's tools: which knobs each takes, where its knob goes, and what Apply would do,
/// the web's routeTools.ts (testdata/client-rules/edit-route-{step,nearest,tap-knob,tool}.json).
/// A knob's position counts points along visible, so a stationary stretch isn't squashed into a
/// pixel; Add point's i + f is a fraction f of the way from point i to the next.
public enum RouteTools {
    /// Whether a segment runs from point i to the next, in one stretch (ADR-0050).
    static func isSegment(_ visible: [RoutePoint], _ starts: [Int], _ i: Int) -> Bool {
        i >= 0 && i + 1 < visible.count && !starts.contains(i + 1)
    }

    /// JavaScript's Math.round, which the cases are written by: halves up.
    static func jsRound(_ v: Double) -> Int { Int((v + 0.5).rounded(.down)) }

    /// Where ‹ (dir -1) or › (+1) moves a knob at pos, kept within lower...upper: the next point,
    /// or for a smooth knob the middle of the next segment. A knob with nowhere to go stays.
    public static func step(_ visible: [RoutePoint], starts: [Int], smooth: Bool, pos: Double, dir: Int, lower: Double = 0, upper: Double? = nil) -> Double {
        let upper = upper ?? Double(visible.count - 1)
        if !smooth { return min(upper, max(lower, Double(jsRound(pos) + dir))) }
        var best: Double?
        for i in 0..<max(0, visible.count - 1) {
            let mid = Double(i) + 0.5
            guard isSegment(visible, starts, i), mid >= lower, mid <= upper else { continue }
            if dir > 0 ? mid > pos + 1e-9 && (best == nil || mid < best!) : mid < pos - 1e-9 && (best == nil || mid > best!) { best = mid }
        }
        return best ?? pos
    }

    /// Where a tap at lon and lat puts a knob: the nearest point, or for a smooth knob the nearest
    /// place on a segment, measured flat with longitude scaled by the cosine of the latitude. The
    /// first wins a tie. A smooth knob with no segment to sit on takes the nearest point.
    public static func nearest(_ visible: [RoutePoint], starts: [Int], smooth: Bool, lon: Double, lat: Double) -> Double {
        if smooth {
            var best: (pos: Double, d: Double)?
            for i in 0..<max(0, visible.count - 1) where isSegment(visible, starts, i) {
                let (f, d) = EditRouteOps.segmentNearest(visible[i], visible[i + 1], lon: lon, lat: lat)
                if best == nil || d < best!.d { best = (Double(i) + f, d) }
            }
            if let best { return best.pos }
        }
        let k = cos(lat * Double.pi / 180)
        var best = (i: 0, d: Double.infinity)
        for (i, p) in visible.enumerated() {
            let d = pow((p.lon - lon) * k, 2) + pow(p.lat - lat, 2)
            if d < best.d { best = (i, d) }
        }
        return Double(best.i)
    }

    /// Which of two knobs a tap on point index moves: the nearer one, so they never cross; the
    /// start knob on a tie or at it, the end knob past it.
    public static func tapKnob(lo: Int, hi: Int, index: Int) -> RangeKnob {
        if index <= lo { return .lo }
        if index >= hi { return .hi }
        return index - lo <= hi - index ? .lo : .hi
    }

    public static func outcome(_ s: ToolState) -> ToolOutcome {
        let (visible, starts, lo, hi) = (s.visible, s.starts, s.lo, s.hi)
        let last = visible.count - 1
        if s.splitAt != nil { return .reason(s.tool == .split ? .splitUsed : .splitMade) }
        func out(_ op: EditOp?, _ reason: ToolReason) -> ToolOutcome { op.map { .op($0) } ?? .reason(reason) }
        let i = min(last, max(0, jsRound(s.at)))
        switch s.tool {
        case .chop:
            if hi <= lo { return .reason(.knobsTogether) }
            return out(EditRouteOps.chop(visible, lo: lo, hi: hi), .wholeTrack)
        case .bridge:
            // A removed point's gap moves to the next point kept, so the ends would stay apart.
            if starts.contains(where: { $0 > lo && $0 <= hi }) { return .reason(.bridgeGap) }
            return out(EditRouteOps.bridge(visible, lo: lo, hi: hi), .knobsTogether)
        case .breakAt:
            if hi <= lo { return .reason(.knobsTogether) }
            if hi == lo + 1 && starts.contains(hi) { return .reason(.alreadyGap) }
            return out(EditRouteOps.breakAt(visible, starts: starts, lo: lo, hi: hi), .noLine)
        case .split:
            if i < 1 || i > last - 1 { return .reason(.splitEnd) }
            return .op(.split(t: visible[i].t))
        case .delete:
            let t = visible[i].t
            let after = EditRouteOps.applyStretched(visible, starts: starts, RouteEdit(drop: [t]))
            return out(EditRouteOps.hasLine(after) ? .drop(t: t) : nil, .noLine)
        case .move:
            guard let to = s.moveTo, to.count >= 2 else { return .reason(.moveDrag) }
            return .op(EditRouteOps.move(t: visible[i].t, lon: to[0], lat: to[1]))
        case .add:
            let seg = min(max(0, last - 1), max(0, Int(s.at.rounded(.down))))
            guard isSegment(visible, starts, seg) else { return .reason(.gap) }
            let a = visible[seg]
            let b = visible[seg + 1]
            let f = s.at - Double(seg)
            // A knob on a recorded point would stack the new point on it.
            if s.place == nil && (f <= 0 || f >= 1) { return .reason(.onPoint) }
            let at = s.place ?? along(a, b, f)
            return out(EditRouteOps.addBetween(a, b, lon: at[0], lat: at[1], recorded: s.recorded), .noRoom)
        }
    }

    /// The place a fraction f of the way from a to b, [lon, lat].
    public static func along(_ a: RoutePoint, _ b: RoutePoint, _ f: Double) -> [Double] {
        [a.lon + (b.lon - a.lon) * f, a.lat + (b.lat - a.lat) * f]
    }

    /// The map's drawing for a tool's state and what Apply would do; active is the range knob ‹
    /// and › move. A split already made is drawn whichever tool is chosen.
    public static func drawing(_ s: ToolState, _ outcome: ToolOutcome, active: RangeKnob) -> ToolDrawing {
        let (visible, starts, lo, hi) = (s.visible, s.starts, s.lo, s.hi)
        let last = visible.count - 1
        var d = ToolDrawing()
        func lonLat(_ i: Int) -> [Double] { [visible[i].lon, visible[i].lat] }
        if let splitAt = s.splitAt {
            if let i = visible.firstIndex(where: { $0.t == splitAt }) {
                d.second = i
                d.knobs = [.init(i: i, active: false)]
            }
            return d
        }
        let op: EditOp? = if case .op(let o) = outcome { o } else { nil }
        let i = min(last, max(0, jsRound(s.at)))
        switch s.tool {
        case .chop, .bridge, .breakAt:
            d.knobs = lo == hi ? [.init(i: lo, active: true)] : [.init(i: lo, active: active == .lo), .init(i: hi, active: active == .hi)]
            guard op != nil else { break }
            if s.tool == .chop {
                if lo > 0 { d.removed.append(0...(lo - 1)) }
                if hi < last { d.removed.append((hi + 1)...last) }
            } else {
                if hi - lo >= 2 { d.removed.append((lo + 1)...(hi - 1)) } else { d.dimmed.append(lo) }
                if s.tool == .bridge { d.added.append([lonLat(lo), lonLat(hi)]) }
            }
        case .split:
            d.knobs = [.init(i: i, active: true)]
            if op != nil { d.second = i }
        case .delete:
            d.knobs = [.init(i: i, active: true)]
            guard op != nil else { break }
            d.cross = i
            d.removed.append(i...i)
            if isSegment(visible, starts, i - 1) && isSegment(visible, starts, i) { d.added.append([lonLat(i - 1), lonLat(i + 1)]) }
        case .move:
            d.knobs = [.init(i: i, active: true)]
            guard let to = s.moveTo else { break }
            d.removed.append(i...i)
            d.ghost = to
            let before = starts.contains(i) || i == 0 ? [] : [lonLat(i - 1)]
            let after = i == last || starts.contains(i + 1) ? [] : [lonLat(i + 1)]
            d.added.append(before + [to] + after)
        case .add:
            guard case .add(_, let lon, let lat) = op else { break }
            let seg = min(last - 1, max(0, Int(s.at.rounded(.down))))
            d.ghost = [lon, lat]
            if s.place != nil {
                d.dimmed.append(seg)
                d.added.append([lonLat(seg), [lon, lat], lonLat(seg + 1)])
            }
        }
        return d
    }

    public static func knobToTime(_ visible: [RoutePoint], _ pos: Double) -> PointKnob {
        let last = visible.count - 1
        let i = min(last, max(0, Int(pos.rounded(.down))))
        return PointKnob(t: visible[i].t, f: min(1, max(0, pos - Double(i))))
    }

    /// The knob's position in visible: on the first point at or after its time, the fraction kept
    /// only while that point is its own.
    public static func knobFromTime(_ visible: [RoutePoint], _ k: PointKnob) -> Double {
        let last = visible.count - 1
        let i = visible.firstIndex { $0.t >= k.t } ?? last
        return min(Double(last), Double(i) + (visible[i].t == k.t ? k.f : 0))
    }

    /// Where a tool's one knob sits for pos, the middle of the track when it hasn't been moved: on
    /// a point, or for a smooth knob inside a segment (the middle of the one starting or else ending
    /// there), so Add point never starts on a recorded point.
    public static func placeKnob(_ visible: [RoutePoint], starts: [Int], smooth: Bool, pos: Double?) -> Double {
        let last = Double(visible.count - 1)
        let at = min(last, max(0, pos ?? last / 2))
        if !smooth { return Double(jsRound(at)) }
        guard at == at.rounded(.down) else { return at }
        let i = Int(at)
        if isSegment(visible, starts, i) { return at + 0.5 }
        if isSegment(visible, starts, i - 1) { return at - 0.5 }
        return at
    }

    /// The readout's distance and time at a knob: a point's own, or for a knob inside a segment the
    /// share of the way between its ends. seg is the point it sits on or after.
    public static func knobReadout(_ visible: [RoutePoint], distances: [Double], pos: Double) -> (seg: Int, distance: Double, time: Double) {
        let last = visible.count - 1
        let seg = min(max(0, last - 1), Int(pos.rounded(.down)))
        let f = pos - Double(seg)
        if f <= 0 || last == 0 { return (seg, distances[seg], Double(visible[seg].t)) }
        return (seg,
                distances[seg] + (distances[seg + 1] - distances[seg]) * f,
                Double(visible[seg].t) + Double(visible[seg + 1].t - visible[seg].t) * f)
    }
}
