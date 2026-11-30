import HoldMyTrackCore
import UIKit

/// One Sync row (apps/docs/SPEC.md FR-3.2), as Android draws it: the type's tile, a
/// spinner while being sent or on its way; the title, the meta line and a note; Edit
/// and Delete for a recording still on the phone; ⓘ while other tracks cover the same time;
/// dimmed with an eye while hidden.
final class SyncRowCell: UITableViewCell {
    static let reuse = "syncRow"

    struct Row: Equatable {
        let id: String
        let title: String
        let meta: String
        /// How far its send got.
        let note: String?
        let processing: Bool
        let kind: TrackKind
        let hidden: Bool
        /// Edit and Delete: on the phone and not being sent (SyncList.canEdit).
        let editable: Bool
        /// A workout from Apple Health, not a recording.
        let workout: Bool
        /// Its tick: nil for a row that can't be ticked, a recording or one on its way.
        let ticked: Bool?
        /// How many tracks cover the same time: other rows, and the account's track it overlaps.
        let similar: Int
        /// Picked out on the map.
        let highlighted: Bool
    }

    var onEdit: (() -> Void)?
    var onDelete: (() -> Void)?
    var onSimilar: (() -> Void)?
    var onTick: (() -> Void)?

    private let tile = UIImageView()
    private let spinner = UIActivityIndicatorView(style: .medium)
    private let title = Controls.label("", font: Typeface.sans(DesignTokens.Text.lg, relativeTo: .body), color: UIColor(resource: .ink))
    private let meta = Controls.label("", font: Typeface.sans(DesignTokens.Text.sm, relativeTo: .footnote), color: UIColor(resource: .inkSecondary))
    private let note = Controls.label("", font: Typeface.sans(DesignTokens.Text.sm, relativeTo: .footnote), color: UIColor(resource: .accent))
    private let hiddenMark = UIImageView(image: Controls.icon(UIImage(resource: .eyeOff), size: 16))
    private let edit = Controls.iconButton(Controls.icon(UIImage(resource: .pencil), size: 18), label: "", id: "recordingEdit")
    private let delete = Controls.iconButton(Controls.icon(UIImage(resource: .trash2), size: 18), label: "", id: "recordingDelete")
    /// iOS's own selection circle, as Mail's and Photos' edit lists.
    private let tick = UIButton(configuration: .plain())
    private let similar = Controls.iconButton(Controls.icon(UIImage(resource: .info), size: 18), label: "", id: "recordingSimilar")

    /// The track rows' tile: 40 points, the large radius, as Android's.
    private static let tileSide: CGFloat = 40
    private static let hiddenAlpha: CGFloat = 0.55

    override init(style: UITableViewCell.CellStyle, reuseIdentifier: String?) {
        super.init(style: style, reuseIdentifier: reuseIdentifier)
        backgroundColor = .clear
        selectionStyle = .none
        Controls.rowLine(self)
        accessibilityIdentifier = "recordingRow"
        tile.layer.cornerRadius = DesignTokens.Radius.lg
        tile.contentMode = .center
        outlineTile()
        // A layer's border doesn't follow the appearance on its own.
        registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (self: Self, _) in self.outlineTile() }
        spinner.hidesWhenStopped = true
        spinner.translatesAutoresizingMaskIntoConstraints = false
        tile.addSubview(spinner)
        for label in [title, meta, note] { label.numberOfLines = 0 }
        note.accessibilityIdentifier = "syncRowNote"
        hiddenMark.tintColor = UIColor(resource: .inkMuted)
        hiddenMark.setContentHuggingPriority(.required, for: .horizontal)
        edit.tintColor = UIColor(resource: .inkSecondary)
        delete.tintColor = UIColor(resource: .danger)
        edit.addAction(UIAction { [weak self] _ in self?.onEdit?() }, for: .primaryActionTriggered)
        delete.addAction(UIAction { [weak self] _ in self?.onDelete?() }, for: .primaryActionTriggered)
        similar.tintColor = UIColor(resource: .accent)
        similar.addAction(UIAction { [weak self] _ in self?.onSimilar?() }, for: .primaryActionTriggered)

        let text = Controls.column([title, meta, note], spacing: 2)
        tick.accessibilityIdentifier = "syncTick"
        tick.setContentHuggingPriority(.required, for: .horizontal)
        tick.addAction(UIAction { [weak self] _ in self?.onTick?() }, for: .primaryActionTriggered)
        let row = UIStackView(arrangedSubviews: [tick, tile, text, hiddenMark, similar, edit, delete])
        row.alignment = .center
        row.spacing = DesignTokens.Space.s8
        row.translatesAutoresizingMaskIntoConstraints = false
        contentView.addSubview(row)
        NSLayoutConstraint.activate([
            tick.widthAnchor.constraint(greaterThanOrEqualToConstant: 44),
            tick.heightAnchor.constraint(greaterThanOrEqualToConstant: 44),
            tile.widthAnchor.constraint(equalToConstant: Self.tileSide),
            tile.heightAnchor.constraint(equalToConstant: Self.tileSide),
            spinner.centerXAnchor.constraint(equalTo: tile.centerXAnchor),
            spinner.centerYAnchor.constraint(equalTo: tile.centerYAnchor),
            row.topAnchor.constraint(equalTo: contentView.topAnchor, constant: DesignTokens.Space.s8),
            row.bottomAnchor.constraint(equalTo: contentView.bottomAnchor, constant: -DesignTokens.Space.s8),
            row.leadingAnchor.constraint(equalTo: contentView.leadingAnchor, constant: DesignTokens.Space.s16),
            row.trailingAnchor.constraint(equalTo: contentView.trailingAnchor, constant: -DesignTokens.Space.s8),
        ])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    /// A thin outline, as the track rows' tile.
    private func outlineTile() {
        tile.layer.borderColor = UIColor(resource: .borderStrong).resolvedColor(with: traitCollection).cgColor
    }

    func configure(_ row: Row) {
        contentView.backgroundColor = row.highlighted ? UIColor(resource: .surfaceTint) : .clear
        if row.highlighted { accessibilityTraits.insert(.selected) } else { accessibilityTraits.remove(.selected) }
        title.text = row.title
        accessibilityIdentifier = row.workout ? "workoutRow" : "recordingRow"
        meta.text = row.meta
        note.text = row.note
        note.isHidden = row.note == nil
        let alpha = row.hidden ? Self.hiddenAlpha : 1
        for label in [title, meta, note] { label.alpha = alpha }
        hiddenMark.isHidden = !row.hidden

        tile.image = row.processing ? nil : Controls.icon(TrackTypes.icon(row.kind), size: 18)
        // On its way, the spinner alone, as Android's.
        tile.layer.borderWidth = row.processing ? 0 : 1
        tile.tintColor = UIColor(resource: .inkSecondary)
        if row.processing { spinner.startAnimating() } else { spinner.stopAnimating() }
        tick.isHidden = row.ticked == nil
        let on = row.ticked == true
        tick.configuration?.image = UIImage(systemName: on ? "checkmark.circle.fill" : "circle",
                                            withConfiguration: UIImage.SymbolConfiguration(pointSize: 22))
        tick.tintColor = UIColor(resource: on ? .accent : .inkMuted)
        tick.accessibilityLabel = String(localized: "sync.tickRow", defaultValue: "Tick \(row.title)", comment: "Sync: a workout's tick, read out with its title.")
        tick.accessibilityValue = on ? String(localized: "sync.tickOn", defaultValue: "ticked", comment: "Sync: a workout's tick, on.") : nil
        if on { tick.accessibilityTraits.insert(.selected) } else { tick.accessibilityTraits.remove(.selected) }
        similar.isHidden = row.similar == 0
        similar.accessibilityLabel = String(localized: "sync.similarRow", defaultValue: "\(row.title): \(row.similar) similar tracks", comment: "Sync: a row's ⓘ, read out with its title and how many tracks cover the same time.")
        // Named per row, since VoiceOver reads each control on its own.
        edit.isHidden = !row.editable
        delete.isHidden = !row.editable
        edit.accessibilityLabel = String(localized: "sync.editRow", defaultValue: "Edit \(row.title)", comment: "Sync: a recording's Edit, read out with its title.")
        delete.accessibilityLabel = String(localized: "sync.deleteRow", defaultValue: "Delete \(row.title)", comment: "Sync: a recording's Delete, read out with its title.")
    }
}