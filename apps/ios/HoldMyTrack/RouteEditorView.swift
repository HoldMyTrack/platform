import HoldMyTrackCore
import UIKit

/// The Edit window's Route tab (root docs/SPEC.md FR-5.7, FR-5.9), Android's TrackEditor: the
/// track's recorded points and the edit saved on them (RouteEditSession), a two-knob range over
/// the points as the edit leaves them, the range tools Chop, Bridge and Break, the point tools
/// Split, Add point, Move point and Delete point, then Undo and Reset. Nothing is sent from here:
/// the window's Save sends session.pending and session.splitAt. Every change is drawn over the
/// map through onDraw, each stretch on its own (ADR-0050). Bridge, Break and Split preview while
/// held; the tap that follows performs them.
final class RouteEditorView: UIView {
    private let api: APIClient
    private let format: PanelFormat
    private let track: Track
    /// The overlay: what the session would leave, or nil to clear it.
    var onDraw: ((RouteEditDrawing.Shape?) -> Void)?
    /// The session changed, or finished loading: the window's tab and Save follow it.
    var onChange: (() -> Void)?
    /// The route's load finished, its points or the error shown: the editor's height is final.
    var onSettled: (() -> Void)?

    private(set) var session: RouteEditSession?
    private(set) var loading = false
    private var preview = EditPreview.chop
    /// Add point is on: a tap on the map adds a point there.
    private(set) var addMode = false
    /// Delete point is on: a tap on a point on the map deletes it.
    private(set) var deleteMode = false
    /// Move point is on: a press on a point on the map drags it. At most one of the point modes
    /// is on.
    private(set) var moveMode = false
    /// The point a Move point drag holds, drawn at the finger; nothing is committed until let go.
    private var dragging: (t: Int, lon: Double, lat: Double)?
    /// The window is saving: nothing here changes meanwhile.
    var busy = false { didSet { render() } }

    private let note = Controls.body()
    private let body = UIStackView()
    private let readout = Controls.label("", font: Typeface.sans(DesignTokens.Text.md, weight: DesignTokens.Weight.semibold), color: UIColor(resource: .ink))
    private let slider = RangeSlider()
    private let start = Controls.body()
    private let count = Controls.body()
    private let end = Controls.body()
    private lazy var chop = tool(String(localized: "Chop"), "routeChop", hint: String(localized: "Keep only the part between the knobs")) { $0.perform { $0.chop() } }
    private lazy var bridge = tool(String(localized: "Bridge"), "routeBridge", hint: String(localized: "Remove the part between the knobs and join its two ends. Hold to preview.")) { $0.preview = .chop; $0.perform { $0.bridge() } }
    private lazy var breakButton = tool(String(localized: "Break"), "routeBreak", hint: String(localized: "Remove the part between the knobs and leave a gap: one track, two stretches. Hold to preview.")) { $0.preview = .chop; $0.perform { $0.breakAt() } }
    private lazy var split = tool(String(localized: "Split"), "routeSplit", hint: String(localized: "Split the track in two at the knob you moved")) { view in
        view.preview = .chop
        view.pointModesOff()
        view.perform { $0.split() }
    }
    private lazy var addPoint = tool(String(localized: "Add point"), "routeAddPoint", hint: String(localized: "Tap the map to add points to the nearest line")) { view in
        let on = !view.addMode
        view.pointModesOff()
        view.addMode = on
        view.render()
    }
    private lazy var deletePoint = tool(String(localized: "Delete point"), "routeDeletePoint", hint: String(localized: "Tap points on the map to delete them")) { view in
        let on = !view.deleteMode
        view.pointModesOff()
        view.deleteMode = on
        view.render()
    }
    private lazy var movePoint = tool(String(localized: "Move point"), "routeMovePoint", hint: String(localized: "Drag points on the map to move them")) { view in
        let on = !view.moveMode
        view.pointModesOff()
        view.moveMode = on
        view.render()
    }
    private lazy var undo = tool(String(localized: "Undo"), "routeUndo", hint: String(localized: "Undo the last change")) { $0.perform { $0.undo() } }
    private lazy var reset = tool(String(localized: "Reset"), "routeReset", hint: String(localized: "Go back to the route as it was recorded (Undo brings the edits back)")) { $0.perform { $0.reset() } }
    private let modeNote = Controls.body()

    init(api: APIClient, format: PanelFormat, track: Track) {
        self.api = api
        self.format = format
        self.track = track
        super.init(frame: .zero)
        accessibilityIdentifier = "routeEditor"
        slider.accessibilityIdentifier = "routeRange"
        slider.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            self.session?.setKnobs(lo: self.slider.lower, hi: self.slider.upper)
            self.render()
        }, for: .valueChanged)
        slider.describe = { [weak self] index in self?.place(index) ?? "" }
        holdToPreview(bridge, .bridge)
        holdToPreview(breakButton, .breakAt)
        holdToPreview(split, .split)

        let ends = UIStackView(arrangedSubviews: [start, count, end])
        ends.distribution = .equalSpacing
        count.textAlignment = .center
        count.accessibilityIdentifier = "routePointCount"
        func row(_ views: [UIView]) -> UIStackView {
            let row = UIStackView(arrangedSubviews: views)
            row.spacing = DesignTokens.Space.s8
            row.distribution = .fillEqually
            return row
        }
        // The range tools, then the point tools two to a row, as Android's.
        func label(_ text: String) -> UILabel {
            Controls.label(text.uppercased(), font: Typeface.sans(DesignTokens.Text.xs, weight: DesignTokens.Weight.semibold), color: UIColor(resource: .inkSecondary))
        }
        let groups: [UIView] = [
            label(String(localized: "Range", comment: "Route editor: the tools that act between the knobs.")), row([chop, bridge, breakButton]),
            label(String(localized: "Point", comment: "Route editor: the tools that act at a point.")), row([split, addPoint]), row([movePoint, deletePoint]),
        ]
        for v in [readout, slider, ends] + groups + [row([undo, reset]), modeNote] as [UIView] {
            body.addArrangedSubview(v)
        }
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

    /// The tab is out of sight: the point modes go off, and the overlay with them.
    func hide() {
        pointModesOff()
        onDraw?(nil)
    }

    private func pointModesOff() {
        addMode = false
        deleteMode = false
        moveMode = false
        dragging = nil
    }

    // MARK: The map's touches

    /// A tap on the point at t in Delete point mode.
    func dropPoint(_ t: Int) {
        guard deleteMode, !busy else { return }
        perform { $0.drop(t) }
    }

    /// A tap on the map at lon and lat in Add point mode.
    func addPoint(lon: Double, lat: Double) {
        guard addMode, !busy else { return }
        perform { $0.add(lon: lon, lat: lat) }
    }

    /// Whether a press on the point at t starts a Move point drag.
    func beginMove(_ t: Int) -> Bool {
        guard moveMode, !busy, let p = session?.visible.first(where: { $0.t == t }) else { return false }
        dragging = (t, p.lon, p.lat)
        return true
    }

    /// The finger moved: the held point follows it.
    func moveTo(lon: Double, lat: Double) {
        guard let held = dragging else { return }
        dragging = (held.t, lon, lat)
        draw()
    }

    /// Let go (commit) or interrupted: one step, or nothing.
    func endMove(commit: Bool) {
        guard let held = dragging else { return }
        dragging = nil
        if commit { perform { $0.move(held.t, lon: held.lon, lat: held.lat) } } else { draw() }
    }

    // MARK: Rendering

    private func perform(_ change: (inout RouteEditSession) -> Void) {
        guard session != nil, !busy else { return }
        change(&session!)
        render()
        onChange?()
    }

    private func render() {
        guard let session else { return }
        let stretched = session.stretched
        let visible = stretched.points
        guard visible.count >= 2 else {
            body.isHidden = true
            onDraw?(nil)
            return
        }
        body.isHidden = false
        let distances = EditRouteOps.cumulativeDistances(visible, starts: stretched.starts)
        let (lo, hi) = session.knobs(in: visible)
        slider.set(lower: lo, upper: hi, maximum: visible.count - 1)
        slider.isEnabled = !busy
        readout.text = String(localized: "\(format.distanceValue(distances[lo])) – \(format.distanceValue(distances[hi])) \(format.unit) · \(clock(visible[lo].t))–\(clock(visible[hi].t))",
                              comment: "Route editor: the range's distances along the route, its unit, and the times at its ends.")
        start.text = format.distance(0)
        count.text = String(localized: "edit.routePoints", defaultValue: "\(visible.count) \(format.count(visible.count)) points", comment: "Route editor: how many points the route has: the number for the plural, then as written.")
        end.text = format.distance(distances[visible.count - 1])

        let splitting = session.splitAt
        chop.isEnabled = !busy && session.chopOp != nil
        bridge.isEnabled = !busy && session.bridgeOp != nil
        breakButton.isEnabled = !busy && session.breakOp != nil
        split.isEnabled = !busy && session.splitIndex != nil
        addPoint.isEnabled = !busy && session.pointToolsOn
        deletePoint.isEnabled = !busy && session.pointToolsOn
        movePoint.isEnabled = !busy && session.pointToolsOn
        if !session.pointToolsOn { pointModesOff() }
        setOn(addPoint, addMode)
        setOn(deletePoint, deleteMode)
        setOn(movePoint, moveMode)
        undo.isEnabled = !busy && session.changed
        reset.isHidden = !session.canReset
        reset.isEnabled = !busy
        if let splitting {
            modeNote.text = String(localized: "Saving splits this track in two at \(clock(splitting)). The new part gets the same type, name and description.")
        } else if addMode {
            modeNote.text = String(localized: "Tap the map to add a point between the two nearest points.")
        } else if deleteMode {
            modeNote.text = String(localized: "Tap a point on the map to delete it.")
        } else if moveMode {
            modeNote.text = String(localized: "Press a point on the map and drag it to move it.")
        } else {
            modeNote.text = nil
        }
        modeNote.isHidden = modeNote.text == nil
        draw()
    }

    /// The overlay alone, for each step of a drag: the held point at the finger.
    private func draw() {
        guard let session else { return }
        let stretched = session.stretched
        let visible = stretched.points
        guard visible.count >= 2 else { return }
        let (lo, hi) = session.knobs(in: visible)
        let shown = dragging.map { held in visible.map { $0.t == held.t ? RoutePoint(lon: held.lon, lat: held.lat, t: $0.t) : $0 } } ?? visible
        // The split made, else the one Split would make while it's held.
        let splitIndex = session.splitAt.flatMap { t in visible.firstIndex { $0.t == t } }
            ?? (preview == .split ? session.splitIndex : nil)
        let shownPreview: EditPreview = switch preview {
        case .bridge where session.bridgeOp != nil: .bridge
        case .breakAt where session.breakOp != nil: .breakAt
        default: .chop
        }
        onDraw?(RouteEditDrawing.shape(shown, starts: stretched.starts, lo: lo, hi: hi, preview: shownPreview, split: splitIndex))
    }

    /// A point's time of day, in the zone the track was recorded in.
    private func clock(_ ms: Int) -> String { format.clock(Double(ms) / 1000, zone: track.timezone) }

    /// What VoiceOver says of a knob at index.
    private func place(_ index: Int) -> String {
        guard let stretched = session?.stretched, stretched.points.indices.contains(index) else { return "" }
        let visible = stretched.points
        let distances = EditRouteOps.cumulativeDistances(visible, starts: stretched.starts)
        return "\(format.distance(distances[index])), \(clock(visible[index].t))"
    }

    // MARK: Buttons

    private func tool(_ title: String, _ id: String, hint: String, _ action: @escaping (RouteEditorView) -> Void) -> UIButton {
        var config = UIButton.Configuration.bordered()
        config.title = title
        config.baseForegroundColor = UIColor(resource: .ink)
        config.baseBackgroundColor = UIColor(resource: .surface)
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

    /// A toggle's look: filled in the accent while on.
    private func setOn(_ button: UIButton, _ on: Bool) {
        button.configuration?.baseBackgroundColor = UIColor(resource: on ? .accent : .surface)
        button.configuration?.baseForegroundColor = UIColor(resource: on ? .onAccent : .ink)
        button.accessibilityTraits = on ? [.button, .selected] : .button
    }

    /// The web previews Bridge, Break and Split while hovered; on a phone, while held.
    private func holdToPreview(_ button: UIButton, _ what: EditPreview) {
        button.addAction(UIAction { [weak self] _ in
            self?.preview = what
            self?.draw()
        }, for: .touchDown)
        for event: UIControl.Event in [.touchUpOutside, .touchCancel, .touchDragExit] {
            button.addAction(UIAction { [weak self] _ in
                self?.preview = .chop
                self?.draw()
            }, for: event)
        }
    }
}
