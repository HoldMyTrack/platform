import Foundation

/// Why the Edit window's Track or Photos tab can't be used.
public enum EditBlock: Equatable, Sendable { case checkOne, pending, isPrivate, noOriginal, badTimes }

/// Whether the Route and Photos tabs can be used for the Edit window's tracks, Android's and
/// the web's EditAvailability. One track's answer is the server's (the list's `route_edit` and
/// `photos`, root docs/SPEC.md FR-5.7 and FR-15.1); the app adds only the rule that depends on
/// the selection: one track.
public enum EditAvailability {
    public static func route(_ group: [Track]) -> EditBlock? {
        guard group.count == 1 else { return .checkOne }
        return block(group[0].routeEdit)
    }

    public static func photos(_ group: [Track]) -> EditBlock? {
        guard group.count == 1 else { return .checkOne }
        return block(group[0].photosBlock)
    }

    /// A code the app doesn't know, from a newer server, is left to the server to refuse.
    static func block(_ code: String?) -> EditBlock? {
        switch code {
        case "pending": .pending
        case "private": .isPrivate
        case "no_original": .noOriginal
        case "bad_times": .badTimes
        default: nil
        }
    }
}

/// One Edit route session (root docs/SPEC.md FR-5.7, FR-5.9), the web's RouteEditor less its
/// views: the recorded points, the edit saved on them, the steps taken since, the tool picked and
/// its knobs (RouteTools). A range tool's knobs are held as the times of the points they sit on,
/// nil being "at that end", and a point tool's knob as a PointKnob, so an edit elsewhere never
/// moves them. Split is a step, so Undo takes it back, but it isn't part of the edit: Save sends
/// splitAt beside it. One split a session; once it's made the other tools wait for Undo, since
/// the edit applies to both parts. A route is one or more stretches (ADR-0050), each drawn and
/// measured on its own.
public struct RouteEditSession: Equatable, Sendable {
    public let points: [RoutePoint]
    /// Where each stretch starts in points.
    public let starts: [Int]
    public let base: RouteEdit?
    private let recorded: Set<Int>
    public private(set) var ops: [EditOp] = []
    public private(set) var tool = RouteTool.chop
    public private(set) var knobLo: Int?
    public private(set) var knobHi: Int?
    /// The range knob ‹ and › move: the one last dragged, tapped or stepped.
    public private(set) var active = RangeKnob.lo
    /// The point tools' one knob; nil puts it in the middle of the track.
    public private(set) var pointKnob: PointKnob?
    /// Add point: where the map was tapped.
    public private(set) var place: [Double]?
    /// Move point: the point dragged, by time, and where it was let go.
    public private(set) var moved: (t: Int, to: [Double])?

    public init(points: [RoutePoint], starts: [Int] = [0], base: RouteEdit?) {
        self.points = points
        self.starts = starts
        self.base = base
        recorded = Set(points.map(\.t))
    }

    public static func == (a: Self, b: Self) -> Bool {
        a.points == b.points && a.starts == b.starts && a.base == b.base && a.ops == b.ops && a.tool == b.tool
            && a.knobLo == b.knobLo && a.knobHi == b.knobHi && a.active == b.active && a.pointKnob == b.pointKnob
            && a.place == b.place && a.moved?.t == b.moved?.t && a.moved?.to == b.moved?.to
    }

    /// The points as the session's edit leaves them, with where each stretch starts in them.
    public var stretched: Stretched { EditRouteOps.applyStretched(points, starts: starts, EditRouteOps.fold(base, ops)) }

    /// The points as the session's edit leaves them.
    public var visible: [RoutePoint] { stretched.points }

    /// Whether the session changed anything: what Save sends, and the tab's dot.
    public var changed: Bool { !ops.isEmpty }

    /// The whole edit to send, nil to go back to the track as recorded.
    public var pending: RouteEdit? {
        let edit = EditRouteOps.fold(base, ops)
        return edit.isEmpty ? nil : edit
    }

    /// The time to split the track at, sent beside pending.
    public var splitAt: Int? { EditRouteOps.splitPoint(ops) }

    /// Whether Reset has anything to take back.
    public var canReset: Bool { !EditRouteOps.fold(base, ops).isEmpty && splitAt == nil }

    /// With a split made, the knobs wait for it to be undone, as every other edit does.
    public var locked: Bool { splitAt != nil }

    /// The range knobs' indices in visible: the first point at or after the low knob's time, the
    /// last at or before the high one's.
    public func knobs(in visible: [RoutePoint]) -> (lo: Int, hi: Int) {
        let last = visible.count - 1
        let lo = knobLo.map { t in visible.firstIndex { $0.t >= t } ?? 0 } ?? 0
        let found = knobHi.map { t in visible.lastIndex { $0.t <= t } ?? last } ?? last
        return (lo, max(lo, found))
    }

    /// The point tools' knob in visible: on the dragged point while Move point holds one.
    public func at(in stretched: Stretched) -> Double {
        let visible = stretched.points
        if let moved, let i = visible.firstIndex(where: { $0.t == moved.t }) { return Double(i) }
        let pos = pointKnob.map { RouteTools.knobFromTime(visible, $0) }
        return RouteTools.placeKnob(visible, starts: stretched.starts, smooth: tool.isSmooth, pos: pos)
    }

    /// The tool and its knobs over the visible points.
    public var state: ToolState {
        let stretched = stretched
        let (lo, hi) = knobs(in: stretched.points)
        let moveTo = moved.flatMap { m in stretched.points.contains { $0.t == m.t } ? m.to : nil }
        return ToolState(tool: tool, visible: stretched.points, starts: stretched.starts, lo: lo, hi: hi,
                         at: at(in: stretched), place: place, moveTo: moveTo, splitAt: splitAt, recorded: recorded)
    }

    public var outcome: ToolOutcome { RouteTools.outcome(state) }

    public var drawing: ToolDrawing {
        let state = state
        return RouteTools.drawing(state, RouteTools.outcome(state), active: active)
    }

    // MARK: Changes

    public mutating func pick(_ next: RouteTool) {
        tool = next
        place = nil
        moved = nil
    }

    /// The slider moved the range knobs to indices lo and hi of visible; the one that moved is
    /// the one ‹ and › move next.
    public mutating func setKnobs(lo: Int, hi: Int) {
        let visible = visible
        guard visible.count >= 2, !locked else { return }
        let (was, _) = knobs(in: visible)
        let l = min(max(lo, 0), visible.count - 1)
        let h = min(max(hi, l), visible.count - 1)
        knobLo = l == 0 ? nil : visible[l].t
        knobHi = h == visible.count - 1 ? nil : visible[h].t
        active = l != was ? .lo : .hi
    }

    /// A range knob onto index i, and it becomes the one ‹ and › move.
    private mutating func setKnob(_ which: RangeKnob, _ i: Int) {
        let visible = visible
        guard visible.indices.contains(i) else { return }
        let last = visible.count - 1
        switch which {
        case .lo: knobLo = i == 0 ? nil : visible[i].t
        case .hi: knobHi = i == last ? nil : visible[i].t
        }
        active = which
    }

    /// The point tools' knob onto pos, which drops a tapped place or a dragged point.
    public mutating func setAt(_ pos: Double) {
        let visible = visible
        guard !visible.isEmpty, !locked else { return }
        pointKnob = RouteTools.knobToTime(visible, pos)
        place = nil
        moved = nil
    }

    /// ‹ (dir -1) or ›: the active range knob, or the point knob, one step.
    public mutating func step(_ dir: Int) {
        guard !locked else { return }
        let state = state
        if tool.isRange {
            let pos = active == .lo ? state.lo : state.hi
            let (lower, upper) = active == .lo ? (0, state.hi) : (state.lo, state.visible.count - 1)
            let next = RouteTools.step(state.visible, starts: state.starts, smooth: false, pos: Double(pos), dir: dir, lower: Double(lower), upper: Double(upper))
            setKnob(active, Int(next))
        } else {
            setAt(RouteTools.step(state.visible, starts: state.starts, smooth: tool.isSmooth, pos: state.at, dir: dir))
        }
    }

    /// A tap on the map at lon and lat: the nearer range knob, or the point knob, to the nearest
    /// point; Add point's knob to the nearest place on the line, the point going where the tap was.
    public mutating func tap(lon: Double, lat: Double) {
        guard !locked else { return }
        let state = state
        guard state.visible.count >= 2 else { return }
        if tool.isRange {
            let i = Int(RouteTools.nearest(state.visible, starts: state.starts, smooth: false, lon: lon, lat: lat))
            setKnob(RouteTools.tapKnob(lo: state.lo, hi: state.hi, index: i), i)
        } else {
            setAt(RouteTools.nearest(state.visible, starts: state.starts, smooth: tool.isSmooth, lon: lon, lat: lat))
            if tool.isSmooth { place = [lon, lat] }
        }
    }

    /// Move point let go: the point at t goes to lon and lat once Apply is pressed.
    public mutating func drag(_ t: Int, lon: Double, lat: Double) {
        guard tool == .move, !locked else { return }
        place = nil
        moved = (t, [lon, lat])
    }

    /// Apply: the tool's op, when it has one. A range tool's knobs go back to the ends; a point
    /// tool's stays, so the next point is a step away.
    public mutating func apply() {
        let state = state
        guard case .op(let op) = RouteTools.outcome(state) else { return }
        if !tool.isRange { pointKnob = RouteTools.knobToTime(state.visible, state.at) }
        ops.append(op)
        if tool.isRange { toEnds() }
        place = nil
        moved = nil
    }

    public mutating func reset() {
        ops.append(.reset)
        toEnds()
        place = nil
        moved = nil
    }

    public mutating func undo() {
        guard !ops.isEmpty else { return }
        ops.removeLast()
        toEnds()
        place = nil
        moved = nil
    }

    private mutating func toEnds() {
        knobLo = nil
        knobHi = nil
        active = .lo
    }
}

/// What the editor's overlay draws for a ToolDrawing, the web's routeEdit.ts editFeatures: a line
/// per run of segments with one role (kept, second, removed), the lines Apply adds, every point
/// with whether Apply removes it, the knobs, and a point put somewhere new or deleted.
public enum RouteEditDrawing {
    public struct Point: Equatable, Sendable {
        public let point: RoutePoint
        public let removed: Bool
    }

    public struct Shape: Equatable, Sendable {
        /// Each line's role and its [lon, lat] pairs.
        public var lines: [Line] = []
        public var points: [Point] = []
        public var knobs: [(point: RoutePoint, active: Bool)] = []
        public var ghost: [Double]?
        public var cross: RoutePoint?

        public static func == (a: Shape, b: Shape) -> Bool {
            a.lines == b.lines && a.points == b.points && a.knobs.map(\.point) == b.knobs.map(\.point)
                && a.knobs.map(\.active) == b.knobs.map(\.active) && a.ghost == b.ghost && a.cross == b.cross
        }
    }

    public struct Line: Equatable, Sendable {
        public let role: String
        public let coordinates: [[Double]]
    }

    /// visible, its stretches starting at starts and no line crossing from one to the next
    /// (ADR-0050), drawn as drawing says.
    public static func shape(_ visible: [RoutePoint], starts: [Int] = [0], _ drawing: ToolDrawing) -> Shape {
        var shape = Shape()
        func removed(_ i: Int) -> Bool { drawing.removed.contains { $0.contains(i) } }
        func role(_ j: Int) -> String {
            if removed(j) || removed(j + 1) || drawing.dimmed.contains(j) { return "removed" }
            if let second = drawing.second, j >= second { return "second" }
            return "kept"
        }
        for run in EditRouteOps.stretchRuns(starts, from: 0, to: visible.count - 1) where run.upperBound > run.lowerBound {
            var from = run.lowerBound
            for j in run.lowerBound..<run.upperBound where j + 1 == run.upperBound || role(j + 1) != role(j) {
                shape.lines.append(Line(role: role(j), coordinates: visible[from...(j + 1)].map { [$0.lon, $0.lat] }))
                from = j + 1
            }
        }
        for line in drawing.added where line.count >= 2 { shape.lines.append(Line(role: "added", coordinates: line)) }
        shape.points = visible.enumerated().map { Point(point: $1, removed: removed($0)) }
        shape.knobs = drawing.knobs.filter { visible.indices.contains($0.i) }.map { (visible[$0.i], $0.active) }
        shape.ghost = drawing.ghost
        shape.cross = drawing.cross.flatMap { visible.indices.contains($0) ? visible[$0] : nil }
        return shape
    }
}

/// What Save's track write came to.
public enum RouteEditOutcome: Equatable, Sendable {
    case queued
    /// The split would leave a part entirely inside Private locations: the server's explanation,
    /// for the user to confirm with allowHidden.
    case splitHidesPart(String)
}

extension RouteEdit {
    init(_ json: RouteEditJSON) {
        self.init(
            keep: json.keep.flatMap { $0.count == 2 ? TimeSpan($0[0], $0[1]) : nil },
            remove: (json.remove ?? []).compactMap { $0.count == 2 ? TimeSpan($0[0], $0[1]) : nil },
            breaks: (json.breaks ?? []).compactMap { $0.count == 2 ? TimeSpan($0[0], $0[1]) : nil },
            drop: json.drop ?? [],
            move: Self.byTime(json.move),
            add: Self.byTime(json.add)
        )
    }

    /// Positions keyed by a time as JSON carries it, a string.
    private static func byTime(_ json: [String: [Double]]?) -> [Int: [Double]] {
        Dictionary((json ?? [:]).compactMap { k, v in Int(k).map { ($0, v) } }, uniquingKeysWith: { a, _ in a })
    }

    private static func byTimeJSON(_ positions: [Int: [Double]]) -> [String: [Double]]? {
        positions.isEmpty ? nil : Dictionary(positions.map { (String($0.key), $0.value) }, uniquingKeysWith: { a, _ in a })
    }

    var json: RouteEditJSON {
        RouteEditJSON(
            keep: keep.map { [$0.from, $0.to] },
            remove: remove.isEmpty ? nil : remove.map { [$0.from, $0.to] },
            breaks: breaks.isEmpty ? nil : breaks.map { [$0.from, $0.to] },
            drop: drop.isEmpty ? nil : drop,
            move: Self.byTimeJSON(move),
            add: Self.byTimeJSON(add)
        )
    }
}

extension APIClient {
    /// `GET /v2/tracks/{id}/route-points`: every point the track was processed from,
    /// clipped by Private locations, where each stretch starts in them, and the edit saved on them.
    public func trackPoints(_ id: String) async throws -> (points: [RoutePoint], starts: [Int], edit: RouteEdit?) {
        let json: RoutePointsJSON = try decode(try await send("GET", "v2/tracks/\(id)/route-points"))
        let points = json.points.compactMap { p in p.count >= 3 ? RoutePoint(lon: p[0], lat: p[1], t: Int(p[2])) : nil }
        return (points, json.stretches, json.edit.map(RouteEdit.init))
    }

    /// `POST /v2/tracks/{id}/route-edit`: the whole new edit (nil resets the track), and the
    /// split beside it; the track reads Pending until reprocessed.
    public func saveRouteEdit(_ id: String, edit: RouteEdit?, splitAt: Int?, allowHidden: Bool) async throws -> RouteEditOutcome {
        let body = RouteEditRequestJSON(edit: edit?.json, splitAt: splitAt, allowHidden: allowHidden ? true : nil)
        do {
            _ = try await send("POST", "v2/tracks/\(id)/route-edit", body: body)
            return .queued
        } catch APIError.http(422, "split_hides_part"?, let message) {
            return .splitHidesPart(message ?? "")
        }
    }
}
