import HoldMyTrackCore
import UIKit

/// The sheet's Plans tab (apps/docs/SPEC.md FR-2.15), opened from You: every plan of the account, a
/// row each, and in the head the way back and the focused plan's toolbar: Pin or Unpin, Open in…,
/// Edit and Delete. PlansController has the plans; each tap goes out as an Event.
@MainActor
final class PlansPanel: NSObject, UITableViewDataSource, UITableViewDelegate {
    enum Event { case back, tapRow(String), pin, open, edit, delete }

    var onEvent: ((Event) -> Void)?
    /// For the sheet's head. Back is in it on every screen, since iOS has no Back of its own.
    let head = UIStackView()
    let content = UIView()

    private let backButton = Controls.iconButton(UIImage(resource: .chevronLeft), label: String(localized: "plans.back", defaultValue: "Back", comment: "Plans: leaves for You, or the map when its line there opened Plans."), id: "plansBack")
    private let title = Controls.label(String(localized: "plans.title", defaultValue: "Plans", comment: "Plans: the You tab's row and the screen's title."),
                                       font: Typeface.sans(DesignTokens.Text.xl, weight: DesignTokens.Weight.semibold), color: UIColor(resource: .ink))
    private let actions = UIStackView()
    private let pinButton = Controls.iconButton(UIImage(resource: .pin), label: "", id: "planPin")
    private let openButton = Controls.iconButton(UIImage(resource: .externalLink), label: "", id: "planOpen")
    private let editButton = Controls.iconButton(UIImage(resource: .pencil), label: "", id: "planEdit")
    private let deleteButton = Controls.iconButton(UIImage(resource: .trash2), label: "", id: "planDelete")
    private let summary = Controls.label("", font: Typeface.sans(DesignTokens.Text.sm, relativeTo: .footnote), color: UIColor(resource: .inkSecondary))
    private let note = Controls.body()
    private let table = UITableView(frame: .zero, style: .plain)
    private var rows: [PlanRowCell.Row] = []

    override init() {
        super.init()
        buildHead()
        buildContent()
    }

    private func buildHead() {
        title.accessibilityTraits = .header
        for (button, event) in [(backButton, Event.back), (pinButton, .pin), (openButton, .open), (editButton, .edit), (deleteButton, .delete)] {
            button.addAction(UIAction { [weak self] _ in self?.onEvent?(event) }, for: .primaryActionTriggered)
        }
        for v in [pinButton, openButton, editButton, deleteButton] { actions.addArrangedSubview(v) }
        actions.distribution = .equalSpacing
        actions.accessibilityIdentifier = "planActions"
        for v in [backButton, title, actions] { head.addArrangedSubview(v) }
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
        let focused = plans.focused
        title.isHidden = focused != nil
        actions.isHidden = focused == nil
        if let focused {
            let pinned = focused.id == plans.pinnedID
            pinButton.configuration?.image = UIImage(resource: pinned ? .pinOff : .pin)
            pinButton.accessibilityLabel = pinned
                ? String(localized: "plans.unpin", defaultValue: "Unpin “\(focused.name)” from the map", comment: "Plans: takes the plan off the main map.")
                : String(localized: "plans.pin", defaultValue: "Pin “\(focused.name)” to the map", comment: "Plans: keeps the plan drawn on the main map.")
            openButton.accessibilityLabel = String(localized: "plans.openTarget", defaultValue: "Open “\(focused.name)” in…", comment: "Plans: hands the plan to another app. The placeholder is its name.")
            editButton.accessibilityLabel = String(localized: "plans.editTarget", defaultValue: "Edit “\(focused.name)”", comment: "Plans: the plan's name and type.")
            deleteButton.accessibilityLabel = String(localized: "plans.deleteTarget", defaultValue: "Delete “\(focused.name)”", comment: "Plans: deletes the plan.")
        }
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
        (cell as? PlanRowCell)?.bind(rows[indexPath.row])
        return cell
    }

    func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        onEvent?(.tapRow(rows[indexPath.row].id))
    }
}

/// One plan, drawn as a track's row is (TrackRowCell): the tile of its type's kind, its name over
/// its type and distance, and a badge on the pinned one.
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
    private let badge = TrackRowCell.badge(String(localized: "plans.pinned", defaultValue: "Pinned", comment: "Plans: the badge of the plan drawn on the main map."), id: "badgePinned")

    override init(style: UITableViewCell.CellStyle, reuseIdentifier: String?) {
        super.init(style: style, reuseIdentifier: reuseIdentifier)
        backgroundColor = .clear
        selectionStyle = .none
        Controls.rowLine(self)
        for label in [title, meta] {
            label.numberOfLines = 1
            label.lineBreakMode = .byTruncatingTail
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
        let row = UIStackView(arrangedSubviews: [icon, Controls.column([title, meta], spacing: DesignTokens.Space.s2), badge])
        row.spacing = DesignTokens.Space.s12
        row.alignment = .center
        row.translatesAutoresizingMaskIntoConstraints = false
        contentView.addSubview(row)
        NSLayoutConstraint.activate([
            row.topAnchor.constraint(equalTo: contentView.topAnchor, constant: DesignTokens.Space.s8),
            row.bottomAnchor.constraint(equalTo: contentView.bottomAnchor, constant: -DesignTokens.Space.s8),
            row.leadingAnchor.constraint(equalTo: contentView.layoutMarginsGuide.leadingAnchor),
            row.trailingAnchor.constraint(equalTo: contentView.layoutMarginsGuide.trailingAnchor),
        ])
        isAccessibilityElement = true
        accessibilityIdentifier = "planRow"
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    func bind(_ row: Row) {
        icon.image = TrackTypes.icon(row.kind)
        title.text = row.name
        meta.text = row.meta
        badge.isHidden = !row.pinned
        contentView.backgroundColor = row.focused ? UIColor(resource: .surfaceTint) : .clear
        accessibilityLabel = [row.name, row.meta, row.pinned ? badge.accessibilityLabel : nil].compactMap { $0 }.joined(separator: ". ")
        accessibilityTraits = row.focused ? [.button, .selected] : .button
    }
}
