import HoldMyTrackCore
import UIKit

/// The Sync head's filters row, as Android's: a chip per type listed when there's more than one,
/// scrolling, and Select all at the row's end (HealthSend.selectAll). Made once and updated in
/// place, so a tap keeps VoiceOver's focus on its control and the chips keep their scroll.
@MainActor
final class SyncFilters: UIStackView {
    var onType: ((String) -> Void)?
    var onSelectAll: (() -> Void)?

    private let scroll = UIScrollView()
    private let chips = UIStackView()
    /// Keeps Select all at the end when there are no chips.
    private let spacer = UIView()
    private let selectAll = Controls.textButton("", id: "syncSelectAll")
    /// The chips last drawn, so the same types and picks draw nothing new.
    private var drawn: (types: [String], picked: Set<String>)?

    init() {
        super.init(frame: .zero)
        alignment = .center
        spacing = DesignTokens.Space.s8
        chips.spacing = DesignTokens.Space.s8
        scroll.showsHorizontalScrollIndicator = false
        scroll.accessibilityLabel = String(localized: "sync.types", defaultValue: "Track types", comment: "Sync: the type chips, read out.")
        chips.translatesAutoresizingMaskIntoConstraints = false
        scroll.addSubview(chips)
        NSLayoutConstraint.activate([
            chips.topAnchor.constraint(equalTo: scroll.contentLayoutGuide.topAnchor),
            chips.bottomAnchor.constraint(equalTo: scroll.contentLayoutGuide.bottomAnchor),
            chips.leadingAnchor.constraint(equalTo: scroll.contentLayoutGuide.leadingAnchor),
            chips.trailingAnchor.constraint(equalTo: scroll.contentLayoutGuide.trailingAnchor),
            chips.heightAnchor.constraint(equalTo: scroll.frameLayoutGuide.heightAnchor),
            scroll.heightAnchor.constraint(equalToConstant: 36),
            heightAnchor.constraint(greaterThanOrEqualToConstant: 44),
        ])
        // The chips take the width Select all leaves.
        scroll.setContentHuggingPriority(.defaultLow, for: .horizontal)
        scroll.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        selectAll.configuration?.titleTextAttributesTransformer = Controls.font(Typeface.sans(DesignTokens.Text.lg, weight: DesignTokens.Weight.semibold))
        selectAll.setContentHuggingPriority(.required, for: .horizontal)
        selectAll.setContentCompressionResistancePriority(.required, for: .horizontal)
        selectAll.addAction(UIAction { [weak self] _ in self?.onSelectAll?() }, for: .primaryActionTriggered)
        for view in [scroll, spacer, selectAll] { addArrangedSubview(view) }
    }

    @available(*, unavailable)
    required init(coder: NSCoder) { fatalError("init(coder:) is not used") }

    /// types the chips, picked those on; the row hides when it has neither chips nor Select all.
    func show(types: [String], picked: Set<String>, selectAll state: HealthSend.SelectAll?) {
        if drawn?.types != types || drawn?.picked != picked {
            drawn = (types, picked)
            chips.arrangedSubviews.forEach { $0.removeFromSuperview() }
            for type in types.sorted(by: { TrackTypes.shared.label($0) < TrackTypes.shared.label($1) }) {
                let on = picked.contains(type)
                var config = on ? UIButton.Configuration.filled() : UIButton.Configuration.tinted()
                config.title = TrackTypes.shared.label(type)
                config.cornerStyle = .capsule
                config.baseBackgroundColor = UIColor(resource: .accent)
                config.baseForegroundColor = on ? UIColor(resource: .onAccent) : UIColor(resource: .ink)
                let chip = UIButton(configuration: config, primaryAction: UIAction { [weak self] _ in self?.onType?(type) })
                chip.accessibilityTraits = on ? [.button, .selected] : .button
                chip.accessibilityIdentifier = "syncType"
                chips.addArrangedSubview(chip)
            }
        }
        scroll.isHidden = types.count < 2
        spacer.isHidden = !scroll.isHidden
        selectAll.isHidden = state == nil
        selectAll.isEnabled = state?.enabled ?? false
        selectAll.configuration?.title = state?.none == true
            ? String(localized: "sync.selectNone", defaultValue: "Select none", comment: "Sync: untick every workout shown.")
            : String(localized: "sync.selectAll", defaultValue: "Select all", comment: "Sync: tick every workout shown.")
        isHidden = scroll.isHidden && selectAll.isHidden
    }
}
