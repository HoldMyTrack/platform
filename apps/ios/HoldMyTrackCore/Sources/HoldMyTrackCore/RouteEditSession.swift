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

/// What the editor's overlay previews: what's outside the knobs going (Chop, the default), what's
/// between them (Bridge or Break, while its button is held), or the track in two at a knob
/// (Split, held).
public enum EditPreview: Equatable, Sendable { case chop, bridge, breakAt, split }

/// One Edit route session (root docs/SPEC.md FR-5.7, FR-5.9), Android's TrackEditor less its
/// views: the recorded points, the edit saved on them, the steps taken since, and the two knobs.
/// The knobs are held as the times of the points they sit on, not as indices, so a deleted point
/// elsewhere never moves them; nil is "at that end". Split is a step, so Undo takes it back, but
/// it isn't part of the edit: Save sends splitAt beside it. One split a session; once it's made
/// the other tools wait for Undo, since the edit applies to both parts. A route is one or more
/// stretches (ADR-0050), each drawn and measured on its own.
public struct RouteEditSession: Equatable, Sendable {
    public let points: [RoutePoint]
    /// Where each stretch starts in points.
    public let starts: [Int]
    public let base: RouteEdit?
    public private(set) var ops: [EditOp] = []
    public private(set) var knobLo: Int?
    public private(set) var knobHi: Int?

    public init(points: [RoutePoint], starts: [Int] = [0], base: RouteEdit?) {
        self.points = points
        self.starts = starts
        self.base = base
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

    /// The knobs' indices in visible: the first point at or after the low knob's time, the last
    /// at or before the high one's.
    public func knobs(in visible: [RoutePoint]) -> (lo: Int, hi: Int) {
        let last = visible.count - 1
        let lo = knobLo.map { t in visible.firstIndex { $0.t >= t } ?? 0 } ?? 0
        let found = knobHi.map { t in visible.lastIndex { $0.t <= t } ?? last } ?? last
        return (lo, max(lo, found))
    }

    /// The slider moved the knobs to indices lo and hi of visible.
    public mutating func setKnobs(lo: Int, hi: Int) {
        let visible = visible
        guard visible.count >= 2 else { return }
        let l = min(max(lo, 0), visible.count - 1)
        let h = min(max(hi, l), visible.count - 1)
        knobLo = l == 0 ? nil : visible[l].t
        knobHi = h == visible.count - 1 ? nil : visible[h].t
    }

    public var chopOp: EditOp? { tool { EditRouteOps.chop($0.points, lo: $1, hi: $2) } }
    public var bridgeOp: EditOp? { tool { EditRouteOps.bridge($0.points, lo: $1, hi: $2) } }
    public var breakOp: EditOp? { tool { EditRouteOps.breakAt($0.points, starts: $0.starts, lo: $1, hi: $2) } }

    /// The index Split would split visible at, or nil.
    public var splitIndex: Int? {
        guard splitAt == nil else { return nil }
        let visible = visible
        let (lo, hi) = knobs(in: visible)
        return EditRouteOps.splitIndex(visible, lo: lo, hi: hi)
    }

    /// Add point, Delete point and Move point wait while a split is made.
    public var pointToolsOn: Bool { splitAt == nil }

    private func tool(_ make: (Stretched, Int, Int) -> EditOp?) -> EditOp? {
        guard splitAt == nil else { return nil }
        let stretched = stretched
        let (lo, hi) = knobs(in: stretched.points)
        return make(stretched, lo, hi)
    }

    public mutating func chop() { push(chopOp) }
    public mutating func bridge() { push(bridgeOp) }
    public mutating func breakAt() { push(breakOp) }

    public mutating func split() {
        guard let at = splitIndex else { return }
        push(.split(t: visible[at].t))
    }

    /// Delete point on the point at t; a track keeps a stretch of two.
    public mutating func drop(_ t: Int) {
        let stretched = stretched
        guard pointToolsOn,
              EditRouteOps.hasLine(EditRouteOps.applyStretched(stretched.points, starts: stretched.starts, RouteEdit(drop: [t])))
        else { return }
        push(.drop(t: t))
    }

    /// Add point tapped at lon and lat: a point there, on the nearest line.
    public mutating func add(lon: Double, lat: Double) {
        guard pointToolsOn else { return }
        let stretched = stretched
        push(EditRouteOps.add(stretched.points, starts: stretched.starts, lon: lon, lat: lat))
    }

    /// Move point let go: the point at t at lon and lat.
    public mutating func move(_ t: Int, lon: Double, lat: Double) {
        guard pointToolsOn else { return }
        push(EditRouteOps.move(t: t, lon: lon, lat: lat))
    }

    public mutating func reset() { push(.reset) }

    public mutating func undo() {
        guard !ops.isEmpty else { return }
        ops.removeLast()
        toEnds()
    }

    /// Every step puts the knobs back at the ends, as the web's do.
    private mutating func push(_ op: EditOp?) {
        guard let op else { return }
        ops.append(op)
        toEnds()
    }

    private mutating func toEnds() {
        knobLo = nil
        knobHi = nil
    }
}

/// What the editor's overlay draws: lines by role (kept, preview, second), every point with
/// whether it would go, and the knobs, the web's routeEdit.ts and Android's RouteEditOverlay.
public enum RouteEditDrawing {
    public struct Point: Equatable, Sendable {
        public let point: RoutePoint
        public let removed: Bool
        /// In a split's second part.
        public var second = false
    }

    public struct Shape: Equatable, Sendable {
        public var lines: [(role: String, points: [RoutePoint])] = []
        public var points: [Point] = []
        public var knobs: [RoutePoint] = []

        public static func == (a: Shape, b: Shape) -> Bool {
            a.lines.map(\.role) == b.lines.map(\.role) && a.lines.map(\.points) == b.lines.map(\.points) && a.points == b.points && a.knobs == b.knobs
        }
    }

    /// visible, its stretches starting at starts and no line crossing from one to the next
    /// (ADR-0050), with the knobs at lo and hi: the part between them kept and both sides dashed;
    /// with bridge or breakAt, that part dashed, and for bridge a straight kept line joining the
    /// knobs unless a gap already lies between them; with split, the track in its two parts, the
    /// second its own color, and the one knob between them.
    public static func shape(_ visible: [RoutePoint], starts: [Int] = [0], lo: Int, hi: Int, preview: EditPreview, split: Int?) -> Shape {
        var shape = Shape()
        let last = visible.count - 1
        guard last >= 1 else { return shape }
        func line(_ role: String, _ part: ArraySlice<RoutePoint>) {
            if part.count >= 2 { shape.lines.append((role, Array(part))) }
        }
        // Points from...to, a line per stretch.
        func lines(_ role: String, _ from: Int, _ to: Int) {
            for run in EditRouteOps.stretchRuns(starts, from: from, to: to) { line(role, visible[run]) }
        }
        if let split {
            lines("kept", 0, split)
            lines("second", split, last)
            shape.points = visible.enumerated().map { i, p in Point(point: p, removed: false, second: i > split) }
            shape.knobs = [visible[split]]
            return shape
        }
        let between = (preview == .bridge && hi - lo >= 2) || (preview == .breakAt && hi > lo)
        if between {
            lines("kept", 0, lo)
            if preview == .bridge && !starts.contains(where: { $0 > lo && $0 <= hi }) { line("kept", [visible[lo], visible[hi]][...]) }
            lines("kept", hi, last)
            lines("preview", lo, hi)
        } else {
            lines("preview", 0, lo)
            lines("kept", lo, hi)
            lines("preview", hi, last)
        }
        shape.points = visible.enumerated().map { i, p in
            Point(point: p, removed: between ? (i > lo && i < hi) : (i < lo || i > hi))
        }
        shape.knobs = lo == hi ? [visible[lo]] : [visible[lo], visible[hi]]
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
