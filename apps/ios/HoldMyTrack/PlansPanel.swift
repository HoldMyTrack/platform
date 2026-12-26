import HoldMyTrackCore
import UIKit

/// The sheet's Plans tab (apps/docs/SPEC.md FR-2.15), opened from You: every plan of the account, a
/// row each with its actions on it, Pin or Unpin, Open in…, Edit and Delete, and in the head the way
/// back. PlansController has the plans; each tap goes out as an Event.
@MainActor
final class PlansPanel: NSObject, UITableViewDataSource, UITableViewDelegate {
    enum Event { case back, tapRow(String), pin(String), open(String), edit(String), delete(String) }

    var onEvent: ((Event) -> Void)?
    /// For the sheet's head. Back is in it on every screen, since iOS has no Back of its own.
    let head = UIStackView()
    let content = UIView()

    private let backButton = Controls.iconButton(UIImage(resource: .chevronLeft), label: String(localized: "plans.back", defaultValue: "Back", comment: "Plans: leaves for You, or the map when its line there opened Plans."), id: "plansBack")
    private let title = Controls.label(String(localized: "plans.title", defaultValue: "Plans", comment: "Plans: the You tab's row and the screen's title."),
                                       font: Typeface.sans(DesignTokens.Text.xl, weight: DesignTokens.Weight.semibold), color: UIColor(resource: .ink))
    private let summary = Controls.label("", font: Typeface.sans(DesignTokens.Text.sm, relativeTo: .footnote), color: UIColor(resource: .inkSecondary))
    private let note = Controls.body()
    private let table = UITableView(frame: .zero, style: .plain)
    private var rows: [PlanRowCell.Row] = []
    private let demo: Bool

    init(demo: Bool) {
        self.demo = demo
        super.init()
        buildHead()
        buildContent()
    }

    private func buildHead() {
        title.accessibilityTraits = .header
        backButton.addAction(UIAction { [weak self] _ in self?.onEvent?(.back) }, for: .primaryActionTriggered)
        for v in [backButton, title] { head.addArrangedSubview(v) }
        head.alignment = .center
        head.spacing = DesignTokens.Space.s16
        head.isHidden = true
    }

    private func buildContent() {
        summary.accessibilityIdentifier = "plansSummary"
        note.accessibilityIdentifier = "plansNote"
        note.textAlignment = .center
        table.dataSource = self
        table.delegate = self
        table.register(PlanRowCell.self, forCellReuseIdentifier: PlanRowCell.reuse)
        table.backgroundColor = .clear
        table.accessibilityIdentifier = "planList"
        table.estimatedRowHeight = 64
        let line = Hairline()
        for v in [summary, line, table, note] as [UIView] {
            v.translatesAutoresizingMaskIntoConstraints = false
            content.addSubview(v)
        }
        // Clear of a landscape phone's notch side: the sheet itself runs edge to edge.
        let guide = content.safeAreaLayoutGuide
        let m = DesignTokens.Space.s16
        NSLayoutConstraint.activate([
            summary.topAnchor.constraint(equalTo: content.topAnchor),
            summary.leadingAnchor.constraint(equalTo: guide.leadingAnchor, constant: m),
            summary.trailingAnchor.constraint(equalTo: guide.trailingAnchor, constant: -m),
            line.topAnchor.constraint(equalTo: summary.bottomAnchor, constant: DesignTokens.Space.s8),
            line.leadingAnchor.constraint(equalTo: content.leadingAnchor),
            line.trailingAnchor.constraint(equalTo: content.trailingAnchor),
            table.topAnchor.constraint(equalTo: line.bottomAnchor),
            table.leadingAnchor.constraint(equalTo: content.leadingAnchor),
            table.trailingAnchor.constraint(equalTo: content.trailingAnchor),
            table.bottomAnchor.constraint(equalTo: content.bottomAnchor),
            note.topAnchor.constraint(equalTo: table.topAnchor, constant: m),
            note.leadingAnchor.constraint(equalTo: guide.leadingAnchor, constant: m),
            note.trailingAnchor.constraint(equalTo: guide.trailingAnchor, constant: -m),
        ])
    }

    func render(_ plans: PlansController, format: PanelFormat) {
        let all = plans.plans ?? []
        summary.text = all.isEmpty ? " " : String(localized: "plans.summary", defaultValue: "\(all.count) plans", comment: "Plans: how many, before their distance together.")
            + " · " + format.totalDistance(all.map(\.distanceMeters).reduce(0, +))
        note.text = plans.error ?? (plans.plans == nil ? String(localized: "Loading…")
            : String(localized: "plans.empty", defaultValue: "No plans yet. A plan is a route you draw before a journey, to follow later. Draw one on the HoldMyTrack website, on a computer.", comment: "Plans: the list with none in it."))
        note.textColor = UIColor(resource: plans.error == nil ? .inkSecondary : .danger)
        note.isHidden = !all.isEmpty
        let next = all.map { PlanRowCell.Row(id: $0.id, name: $0.name, kind: TrackTypes.shared.kind($0.trackType), meta: "\(TrackTypes.shared.label($0.trackType)) · \(format.distance($0.distanceMeters))", focused: $0.id == plans.focusedID, pinned: $0.id == plans.pinnedID) }
        guard next != rows else { return }
        rows = next
        table.reloadData()
    }

    /// Centers id's row in the list, never moving the sheet.
    func scrollTo(_ id: String) {
        guard let index = rows.firstIndex(where: { $0.id == id }) else { return }
        table.scrollToRow(at: IndexPath(row: index, section: 0), at: .middle, animated: true)
    }

    func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int { rows.count }

    func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let cell = tableView.dequeueReusableCell(withIdentifier: PlanRowCell.reuse, for: indexPath)
        (cell as? PlanRowCell)?.bind(rows[indexPath.row], demo: demo) { [weak self] in self?.onEvent?($0) }
        return cell
    }

    func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        onEvent?(.tapRow(rows[indexPath.row].id))
    }
}

/// One plan, drawn as a track's row is (TrackRowCell): the tile of its type's kind, its name over
/// its type and distance, a badge under them on the pinned one, and its actions at the end, as a
/// Trip's folder has.
final class PlanRowCell: UITableViewCell {
    static let reuse = "plan"

    struct Row: Equatable {
        let id: String
        let name: String
        let kind: TrackKind
        let meta: String
        let focused: Bool
        let pinned: Bool
    }

    private let icon = UIImageView()
    private let title = Controls.label("", font: Typeface.sans(DesignTokens.Text.md, weight: DesignTokens.Weight.semibold), color: UIColor(resource: .ink))
    private let meta = Controls.label("", font: Typeface.sans(DesignTokens.Text.xs, relativeTo: .footnote), color: UIColor(resource: .inkSecondary))
    private let actions = UIStackView()
    private var text: UIView?
    private let badge = TrackRowCell.badge(String(localized: "plans.pinned", defaultValue: "Pinned", comment: "Plans: the badge of the plan drawn on the main map."), id: "badgePinned")

    override init(style: UITableViewCell.CellStyle, reuseIdentifier: String?) {
        super.init(style: style, reuseIdentifier: reuseIdentifier)
        backgroundColor = .clear
        selectionStyle = .none
        Controls.rowLine(self)
        for label in [title, meta] {
            label.numberOfLines = 0
        }
        icon.tintColor = UIColor(resource: .inkSecondary)
        icon.contentMode = .center
        icon.layer.cornerRadius = DesignTokens.Radius.lg
        icon.layer.borderWidth = 1
        // A layer's color doesn't follow the theme on its own.
        icon.layer.borderColor = UIColor(resource: .borderStrong).cgColor
        registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (cell: Self, _) in
            cell.icon.layer.borderColor = UIColor(resource: .borderStrong).resolvedColor(with: cell.traitCollection).cgColor
        }
        icon.widthAnchor.constraint(equalToConstant: 40).isActive = true
        icon.heightAnchor.constraint(equalToConstant: 40).isActive = true
        let text = Controls.column([title, meta, badge], spacing: DesignTokens.Space.s2)
        text.alignment = .leading
        let row = UIStackView(arrangedSubviews: [icon, text, actions])
        row.spacing = DesignTokens.Space.s12
        actions.spacing = DesignTokens.Space.s6
        actions.setContentCompressionResistancePriority(.required, for: .horizontal)
        row.alignment = .center
        row.translatesAutoresizingMaskIntoConstraints = false
        contentView.addSubview(row)
        NSLayoutConstraint.activate([
            row.topAnchor.constraint(equalTo: contentView.topAnchor, constant: DesignTokens.Space.s8),
            row.bottomAnchor.constraint(equalTo: contentView.bottomAnchor, constant: -DesignTokens.Space.s8),
            row.leadingAnchor.constraint(equalTo: contentView.layoutMarginsGuide.leadingAnchor),
            row.trailingAnchor.constraint(equalTo: contentView.layoutMarginsGuide.trailingAnchor),
        ])
        // The row's text read as one, then each action on its own.
        text.isAccessibilityElement = true
        text.accessibilityIdentifier = "planRow"
        self.text = text
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    /// demo: Edit and Delete are off, saying why, as on a Trip's folder.
    func bind(_ row: Row, demo: Bool, onEvent: @escaping (PlansPanel.Event) -> Void) {
        icon.image = TrackTypes.icon(row.kind)
        title.text = row.name
        meta.text = row.meta
        badge.isHidden = !row.pinned
        contentView.backgroundColor = row.focused ? UIColor(resource: .surfaceTint) : .clear
        text?.accessibilityLabel = [row.name, row.meta, row.pinned ? badge.accessibilityLabel : nil].compactMap { $0 }.joined(separator: ". ")
        text?.accessibilityTraits = row.focused ? [.button, .selected] : .button
        for v in actions.arrangedSubviews { v.removeFromSuperview() }
        let pin = row.pinned
            ? String(localized: "plans.unpin", defaultValue: "Unpin “\(row.name)” from the map", comment: "Plans: takes the plan off the main map.")
            : String(localized: "plans.pin", defaultValue: "Pin “\(row.name)” to the map", comment: "Plans: keeps the plan drawn on the main map.")
        let open = String(localized: "plans.openTarget", defaultValue: "Open “\(row.name)” in…", comment: "Plans: hands the plan to another app. The placeholder is its name.")
        let off = String(localized: "plans.demo", defaultValue: "Not available for demo accounts — create an account to change plans", comment: "Plans: why Edit and Delete are off for the demo account.")
        let edit = demo ? off : String(localized: "plans.editTarget", defaultValue: "Edit “\(row.name)”", comment: "Plans: the plan's name and type.")
        let delete = demo ? off : String(localized: "plans.deleteTarget", defaultValue: "Delete “\(row.name)”", comment: "Plans: deletes the plan.")
        let buttons: [(UIButton, PlansPanel.Event)] = [
            (Controls.rowAction(row.pinned ? .pinOff : .pin, pin, id: "planPin"), .pin(row.id)),
            (Controls.rowAction(.externalLink, open, id: "planOpen"), .open(row.id)),
            (Controls.rowAction(.pencil, edit, id: "planEdit"), .edit(row.id)),
            (Controls.rowAction(.trash2, delete, id: "planDelete"), .delete(row.id)),
        ]
        for (button, event) in buttons {
            button.addAction(UIAction { _ in onEvent(event) }, for: .primaryActionTriggered)
            actions.addArrangedSubview(button)
        }
        for (button, _) in buttons.suffix(2) { button.isEnabled = !demo }
    }
}
