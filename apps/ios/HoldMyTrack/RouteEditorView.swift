import HoldMyTrackCore
import UIKit

/// The Edit window's Route tab (root docs/SPEC.md FR-5.7, FR-5.9), the web's RouteEditor: the
/// track's recorded points and the edit saved on them (RouteEditSession), the seven tools in a
/// row, then the chosen tool's sentence, the readout, its knob or knobs between ‹ and ›, and Apply
/// with the reason it waits, if it does; then Undo and Reset. A tap on the map moves a knob, and
/// Move point's point is dragged there. Nothing is sent from here: the window's Save sends
/// session.pending and session.splitAt. What Apply would do is drawn over the map through onDraw,
/// each stretch on its own (ADR-0050).
final class RouteEditorView: UIView {
    private let api: APIClient
    private let format: PanelFormat
    private let track: Track
    /// The overlay: what Apply would do, or nil to clear it.
    var onDraw: ((RouteEditDrawing.Shape?) -> Void)?
    /// The session changed, or finished loading: the window's tab and Save follow it.
    var onChange: (() -> Void)?
    /// The route's load finished, its points or the error shown: the editor's height is final.
    var onSettled: (() -> Void)?

    private(set) var session: RouteEditSession?
    private(set) var loading = false
    /// The tab shows: the map's taps and drags reach it.
    private(set) var shown = false
    /// The point a Move point drag holds, drawn at the finger; it goes to the session when let go.
    private var dragging: (t: Int, lon: Double, lat: Double)?
    /// The window is saving: nothing here changes meanwhile.
    var busy = false { didSet { render() } }

    private let note = Controls.body()
    private let body = UIStackView()
    private var toolButtons: [RouteTool: UIButton] = [:]
    private let about = Controls.body()
    private let readout = Controls.label("", font: Typeface.sans(DesignTokens.Text.md, weight: DesignTokens.Weight.semibold), color: UIColor(resource: .ink))
    private let range = RangeSlider()
    private let knob = UISlider()
    private lazy var back = stepButton(-1)
    private lazy var forward = stepButton(1)
    private let start = Controls.body()
    private let count = Controls.body()
    private let end = Controls.body()
    private let tapHint = Controls.body()
    private lazy var apply = button(String(localized: "Apply", comment: "Route editor: runs the chosen tool."), "routeApply", primary: true) { $0.perform { $0.apply() } }
    private let reason = Controls.body()
    private lazy var undo = button(String(localized: "Undo"), "routeUndo", hint: String(localized: "Undo the last change")) { $0.perform { $0.undo() } }
    private lazy var reset = button(String(localized: "Reset"), "routeReset", hint: String(localized: "Go back to the route as it was recorded (Undo brings the edits back)")) { $0.perform { $0.reset() } }
    private let splitNote = Controls.body()

    init(api: APIClient, format: PanelFormat, track: Track) {
        self.api = api
        self.format = format
        self.track = track
        super.init(frame: .zero)
        accessibilityIdentifier = "routeEditor"
        range.accessibilityIdentifier = "routeRange"
        range.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            self.change { $0.setKnobs(lo: self.range.lower, hi: self.range.upper) }
        }, for: .valueChanged)
        range.describe = { [weak self] index in self?.place(Double(index)) ?? "" }
        knob.accessibilityIdentifier = "routeKnob"
        knob.accessibilityLabel = String(localized: "Position on the track", comment: "Route editor: the one knob of Split, Add point, Move point and Delete point, for VoiceOver.")
        knob.minimumTrackTintColor = UIColor(resource: .border)
        knob.maximumTrackTintColor = UIColor(resource: .border)
        knob.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            let smooth = self.session?.tool.isSmooth ?? false
            let value = Double(self.knob.value)
            self.change { $0.setAt(smooth ? value : value.rounded()) }
        }, for: .valueChanged)

        let tools = RouteTool.allCases.map { tool -> UIButton in
            let b = toolButton(tool)
            toolButtons[tool] = b
            return b
        }
        func row(_ views: [UIView], fill: Bool = true) -> UIStackView {
            let row = UIStackView(arrangedSubviews: views)
            row.spacing = DesignTokens.Space.s8
            row.distribution = fill ? .fillEqually : .fill
            row.alignment = .center
            return row
        }
        // One run of tools, wrapped three to a row on a phone.
        let toolRows = [row(Array(tools[0..<3])), row(Array(tools[3..<5])), row(Array(tools[5..<7]))]
        let sliders = UIStackView(arrangedSubviews: [range, knob])
        sliders.axis = .vertical
        let slider = row([back, sliders, forward], fill: false)
        let ends = UIStackView(arrangedSubviews: [start, count, end])
        ends.distribution = .equalSpacing
        count.textAlignment = .center
        count.accessibilityIdentifier = "routePointCount"
        readout.accessibilityIdentifier = "routeReadout"
        reason.accessibilityIdentifier = "routeReason"
        reason.numberOfLines = 0
        // Apply keeps its own width, the reason beside it or, with none, an empty stretch; a
        // required hugging alone in the row would squeeze the whole window to Apply's width.
        apply.setContentHuggingPriority(.defaultHigh, for: .horizontal)
        reason.setContentHuggingPriority(.defaultLow, for: .horizontal)
        let rest = UIView()
        rest.setContentHuggingPriority(.defaultLow - 1, for: .horizontal)
        let applyRow = row([apply, reason, rest], fill: false)
        let undoRow = row([undo, reset])
        for v in toolRows + [about, readout, slider, ends, tapHint, applyRow, undoRow, splitNote] as [UIView] {
            body.addArrangedSubview(v)
        }
        body.setCustomSpacing(DesignTokens.Space.s16, after: toolRows[2])
        body.axis = .vertical
        body.spacing = DesignTokens.Space.s8
        body.isHidden = true
        let column = Controls.column([note, body], spacing: DesignTokens.Space.s8)
        column.translatesAutoresizingMaskIntoConstraints = false
        addSubview(column)
        NSLayoutConstraint.activate([
            column.topAnchor.constraint(equalTo: topAnchor),
            column.bottomAnchor.constraint(equalTo: bottomAnchor),
            column.leadingAnchor.constraint(equalTo: leadingAnchor),
            column.trailingAnchor.constraint(equalTo: trailingAnchor),
        ])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    /// Loads the points the first time the tab opens; the session then lasts until the window
    /// closes, so switching tabs loses nothing.
    func open() {
        shown = true
        guard session == nil, !loading else { return render() }
        loading = true
        note.text = String(localized: "Loading points…")
        note.textColor = UIColor(resource: .inkSecondary)
        Task { [weak self] in
            guard let self else { return }
            do {
                let read = try await self.api.trackPoints(self.track.id)
                self.session = RouteEditSession(points: read.points, starts: read.starts, base: read.edit)
                self.note.isHidden = true
                self.render()
                self.onChange?()
            } catch {
                self.note.text = (error as? APIError)?.serverMessage ?? String(localized: "The changes couldn't be saved.")
                self.note.textColor = UIColor(resource: .danger)
            }
            self.loading = false
            self.onSettled?()
        }
    }

    /// The tab is out of sight: the map's taps and drags stop reaching it, and the overlay goes.
    func hide() {
        shown = false
        dragging = nil
        onDraw?(nil)
    }

    // MARK: The map's touches

    /// Whether the map's taps and drags edit the route now.
    var takesMap: Bool { shown && !busy && session?.locked == false }

    /// A tap on the map at lon and lat: a knob goes there.
    func tapped(lon: Double, lat: Double) {
        guard takesMap else { return }
        change { $0.tap(lon: lon, lat: lat) }
    }

    /// Whether a press on the point at t starts a Move point drag.
    func beginMove(_ t: Int) -> Bool {
        guard takesMap, session?.tool == .move, let p = session?.visible.first(where: { $0.t == t }) else { return false }
        dragging = (t, p.lon, p.lat)
        return true
    }

    /// The finger moved: the held point follows it.
    func moveTo(lon: Double, lat: Double) {
        guard let held = dragging else { return }
        dragging = (held.t, lon, lat)
        draw()
    }

    /// Let go (commit: Apply then moves it there) or interrupted.
    func endMove(commit: Bool) {
        guard let held = dragging else { return }
        dragging = nil
        if commit { change { $0.drag(held.t, lon: held.lon, lat: held.lat) } } else { draw() }
    }

    // MARK: Rendering

    /// A step that changes the edit: the window's Save follows it.
    private func perform(_ step: (inout RouteEditSession) -> Void) {
        guard session != nil, !busy else { return }
        step(&session!)
        render()
        onChange?()
    }

    /// A change to the tool or its knobs, which the window's Save doesn't see.
    private func change(_ step: (inout RouteEditSession) -> Void) {
        guard session != nil, !busy else { return }
        step(&session!)
        render()
    }

    private func render() {
        guard let session else { return }
        // One replay of the edit for the whole render: a slider drag renders on every step.
        let state = session.state
        let outcome = RouteTools.outcome(state)
        let visible = state.visible
        guard visible.count >= 2 else {
            body.isHidden = true
            onDraw?(nil)
            return
        }
        body.isHidden = false
        let last = visible.count - 1
        let tool = session.tool
        let distances = EditRouteOps.cumulativeDistances(visible, starts: state.starts)
        for (each, button) in toolButtons {
            setOn(button, each == tool)
            button.isEnabled = !busy
        }
        about.text = Self.about(tool)
        let movable = !busy && !session.locked
        range.isHidden = !tool.isRange
        knob.isHidden = tool.isRange
        range.set(lower: state.lo, upper: state.hi, maximum: last)
        range.active = state.lo == state.hi ? nil : (session.active == .lo ? .lower : .upper)
        range.isEnabled = movable
        knob.minimumValue = 0
        knob.maximumValue = Float(last)
        knob.value = Float(state.at)
        knob.isEnabled = movable
        knob.accessibilityValue = place(state.at)
        back.isEnabled = movable
        forward.isEnabled = movable
        let stepWord = tool.isSmooth ? (String(localized: "Previous segment"), String(localized: "Next segment")) : (String(localized: "Previous point"), String(localized: "Next point"))
        back.accessibilityLabel = stepWord.0
        forward.accessibilityLabel = stepWord.1
        if tool.isRange {
            let n = state.hi - state.lo + 1
            let points = String(localized: "edit.routePoints", defaultValue: "\(n) \(format.count(n)) points", comment: "Route editor: how many points the route has: the number for the plural, then as written.")
            readout.text = String(localized: "\(format.distanceValue(distances[state.lo])) – \(format.distanceValue(distances[state.hi])) \(format.unit) · \(clock(visible[state.lo].t))–\(clock(visible[state.hi].t)) · \(points)",
                                  comment: "Route editor: the section's distances along the route, its unit, the times at its ends, and how many points it holds.")
        } else {
            let at = RouteTools.knobReadout(visible, distances: distances, pos: state.at)
            let time = clock(Int(at.time.rounded()))
            readout.text = tool.isSmooth
                ? String(localized: "\(format.distanceValue(at.distance)) \(format.unit) · \(time) · between points \(at.seg + 1) and \(at.seg + 2)",
                         comment: "Route editor: Add point's knob: its distance along the route, the unit, the time, and the two points it sits between.")
                : String(localized: "\(format.distanceValue(at.distance)) \(format.unit) · \(time) · point \(Int(state.at) + 1) of \(visible.count)",
                         comment: "Route editor: a point tool's knob: its distance along the route, the unit, the time, and which point of how many.")
        }
        start.text = format.distance(0)
        count.text = String(localized: "edit.routePoints", defaultValue: "\(visible.count) \(format.count(visible.count)) points", comment: "Route editor: how many points the route has: the number for the plural, then as written.")
        end.text = format.distance(distances[last])
        tapHint.text = tool.isRange
            ? String(localized: "Tap the map to move the nearer knob to the nearest point.")
            : tool.isSmooth ? nil : String(localized: "Tap the map to put the knob on the nearest point.")
        tapHint.isHidden = tapHint.text == nil
        let why: ToolReason? = if case .reason(let r) = outcome { r } else { nil }
        apply.isEnabled = !busy && why == nil
        reason.text = why.map(Self.reason)
        reason.isHidden = why == nil
        apply.accessibilityHint = reason.text
        undo.isEnabled = !busy && session.changed
        reset.isHidden = !session.canReset
        reset.isEnabled = !busy
        if let splitting = session.splitAt {
            splitNote.text = String(localized: "Saving splits this track in two at \(clock(splitting)). The new part gets the same type, name and description.")
        } else {
            splitNote.text = nil
        }
        splitNote.isHidden = splitNote.text == nil
        draw(state, outcome)
    }

    /// The overlay alone, for each step of a drag: the held point at the finger, with the lines
    /// to its neighbours. state and outcome when the caller has them already.
    private func draw(_ given: ToolState? = nil, _ givenOutcome: ToolOutcome? = nil) {
        guard let session, shown else { return }
        let state = given ?? session.state
        guard state.visible.count >= 2 else { return }
        var drawing = RouteTools.drawing(state, givenOutcome ?? RouteTools.outcome(state), active: session.active)
        if let held = dragging, let i = state.visible.firstIndex(where: { $0.t == held.t }) {
            let to = [held.lon, held.lat]
            let before = state.starts.contains(i) || i == 0 ? [] : [[state.visible[i - 1].lon, state.visible[i - 1].lat]]
            let after = i == state.visible.count - 1 || state.starts.contains(i + 1) ? [] : [[state.visible[i + 1].lon, state.visible[i + 1].lat]]
            drawing.removed = [i...i]
            drawing.added = [before + [to] + after]
            drawing.ghost = to
        }
        onDraw?(RouteEditDrawing.shape(state.visible, starts: state.starts, drawing))
    }

    /// A point's time of day, in the zone the track was recorded in.
    private func clock(_ ms: Int) -> String { format.clock(Double(ms) / 1000, zone: track.timezone) }

    /// What VoiceOver says of a knob at pos.
    private func place(_ pos: Double) -> String {
        guard let stretched = session?.stretched, stretched.points.count >= 2 else { return "" }
        let visible = stretched.points
        let distances = EditRouteOps.cumulativeDistances(visible, starts: stretched.starts)
        let at = RouteTools.knobReadout(visible, distances: distances, pos: pos)
        return "\(format.distance(at.distance)), \(clock(Int(at.time.rounded())))"
    }

    /// The chosen tool's sentence, root docs/SPEC.md FR-5.7's wording.
    private static func about(_ tool: RouteTool) -> String {
        switch tool {
        case .chop: String(localized: "Keep the part between the knobs.")
        case .bridge: String(localized: "Remove the part between the knobs and join its ends.")
        case .breakAt: String(localized: "Remove the part between the knobs and leave a gap.")
        case .split: String(localized: "Split the track in two at the knob.")
        case .add: String(localized: "Add a point at the knob, or where you tap the map.")
        case .move: String(localized: "Pick a point with the knob, then drag it on the map to where it belongs.")
        case .delete: String(localized: "Delete the point at the knob.")
        }
    }

    private static func reason(_ reason: ToolReason) -> String {
        switch reason {
        case .knobsTogether: String(localized: "Drag the knobs apart to pick a section.")
        case .wholeTrack: String(localized: "Narrow the section to keep a part of it.")
        case .alreadyGap: String(localized: "There is already a gap here.")
        case .noLine: String(localized: "That would leave no part with two points.")
        case .splitUsed: String(localized: "Split is already used in this edit.")
        case .splitMade: String(localized: "Undo the split to make other edits.")
        case .splitEnd: String(localized: "A part needs at least two points. Move the knob inward.")
        case .gap: String(localized: "There is a gap here. Move the knob onto the line.")
        case .bridgeGap: String(localized: "There's a gap in this section, and Bridge can't close it. Pick a section without one.")
        case .onPoint: String(localized: "The knob is on a point. Move it between two points.")
        case .noRoom: String(localized: "There is no room for a point here. Move the knob to another segment.")
        case .moveDrag: String(localized: "Drag the point on the map to where it belongs.")
        }
    }

    // MARK: Buttons

    private static func title(_ tool: RouteTool) -> String {
        switch tool {
        case .chop: String(localized: "Chop")
        case .bridge: String(localized: "Bridge")
        case .breakAt: String(localized: "Break")
        case .split: String(localized: "Split")
        case .add: String(localized: "Add point")
        case .move: String(localized: "Move point")
        case .delete: String(localized: "Delete point")
        }
    }

    private static func icon(_ tool: RouteTool) -> UIImage {
        switch tool {
        case .chop: UIImage(resource: .crop)
        case .bridge: UIImage(resource: .link)
        case .breakAt: UIImage(resource: .unlink)
        case .split: UIImage(resource: .split)
        case .add: UIImage(resource: .mapPinPlus)
        case .move: UIImage(resource: .move)
        case .delete: UIImage(resource: .mapPinX)
        }
    }

    /// A tool's button: its icon beside its name, filled in the accent while it's the one chosen.
    private func toolButton(_ tool: RouteTool) -> UIButton {
        let b = button(Self.title(tool), "routeTool-\(tool.rawValue)") { $0.change { $0.pick(tool) } }
        b.configuration?.image = Controls.icon(Self.icon(tool), size: 16)
        b.configuration?.imagePadding = DesignTokens.Space.s4
        b.configuration?.contentInsets = NSDirectionalEdgeInsets(top: 6, leading: 6, bottom: 6, trailing: 6)
        return b
    }

    private func button(_ title: String, _ id: String, hint: String? = nil, primary: Bool = false, _ action: @escaping (RouteEditorView) -> Void) -> UIButton {
        var config = primary ? UIButton.Configuration.filled() : UIButton.Configuration.bordered()
        config.title = title
        config.baseForegroundColor = UIColor(resource: primary ? .onAccent : .ink)
        config.baseBackgroundColor = UIColor(resource: primary ? .accent : .surface)
        config.cornerStyle = .medium
        config.titleLineBreakMode = .byTruncatingTail
        config.titleTextAttributesTransformer = UIConfigurationTextAttributesTransformer { a in
            var a = a
            a.font = Typeface.sans(DesignTokens.Text.md, weight: DesignTokens.Weight.semibold)
            return a
        }
        let button = UIButton(configuration: config)
        button.accessibilityIdentifier = id
        button.accessibilityHint = hint
        button.heightAnchor.constraint(greaterThanOrEqualToConstant: 44).isActive = true
        button.addAction(UIAction { [weak self] _ in
            guard let self, !self.busy else { return }
            action(self)
        }, for: .primaryActionTriggered)
        return button
    }

    /// ‹ or ›: the knob one point, or for Add point one segment.
    private func stepButton(_ dir: Int) -> UIButton {
        let b = Controls.iconButton(Controls.icon(UIImage(resource: dir < 0 ? .chevronLeft : .chevronRight), size: 18), label: "", id: dir < 0 ? "routeStepBack" : "routeStepForward")
        b.addAction(UIAction { [weak self] _ in self?.change { $0.step(dir) } }, for: .primaryActionTriggered)
        return b
    }

    /// The chosen tool's look: filled in the accent.
    private func setOn(_ button: UIButton, _ on: Bool) {
        button.configuration?.baseBackgroundColor = UIColor(resource: on ? .accent : .surface)
        button.configuration?.baseForegroundColor = UIColor(resource: on ? .onAccent : .ink)
        button.accessibilityTraits = on ? [.button, .selected] : .button
    }
}
