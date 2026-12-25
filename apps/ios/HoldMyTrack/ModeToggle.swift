import HoldMyTrackCore
import UIKit

/// Normal and Fog of War at the map's top start, Android's mode bar: a panel of two buttons, each
/// an icon and its label, the active one filled. Fog's names the level in view while it's on
/// (fogTitle). Labels that outgrow the row's room, as at a large text size, scroll sideways, so the
/// rail keeps its place.
final class ModeToggle: UIView {
    var onPick: ((MapMode) -> Void)?
    private var buttons: [MapMode: UIButton] = [:]
    private(set) var mode = MapMode.normal
    /// Fog's label as last set, drawn again at a new text size.
    private var fog = (text: String(localized: "Fog"), locked: false, menu: false, spoken: String(localized: "Fog"))

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = UIColor(resource: .surface)
        layer.cornerRadius = DesignTokens.Radius.md
        outline(MapLook.ring)
        layer.shadowColor = UIColor.black.cgColor
        layer.shadowOpacity = 0.15
        layer.shadowRadius = 2
        layer.shadowOffset = CGSize(width: 0, height: 1)
        accessibilityIdentifier = "modes"
        let row = UIStackView()
        row.spacing = DesignTokens.Space.s2
        row.translatesAutoresizingMaskIntoConstraints = false
        let scroll = RowScrollView()
        scroll.showsHorizontalScrollIndicator = false
        scroll.translatesAutoresizingMaskIntoConstraints = false
        scroll.addSubview(row)
        addSubview(scroll)
        for (mode, icon, id) in [(MapMode.normal, UIImage(resource: .route), "modeNormal"), (.fog, UIImage(resource: .cloudFog), "modeFog")] {
            var config = UIButton.Configuration.filled()
            config.image = Controls.icon(icon, size: 18)
            config.titleLineBreakMode = .byTruncatingTail
            config.imagePadding = DesignTokens.Space.s6
            config.background.cornerRadius = DesignTokens.Radius.sm
            config.contentInsets = NSDirectionalEdgeInsets(top: 0, leading: DesignTokens.Space.s10, bottom: 0, trailing: DesignTokens.Space.s10)
            let button = UIButton(configuration: config)
            button.accessibilityIdentifier = id
            button.heightAnchor.constraint(greaterThanOrEqualToConstant: 48).isActive = true
            button.setContentHuggingPriority(.required, for: .horizontal)
            button.setContentCompressionResistancePriority(.required, for: .horizontal)
            button.addAction(UIAction { [weak self] _ in self?.onPick?(mode) }, for: .primaryActionTriggered)
            buttons[mode] = button
            row.addArrangedSubview(button)
        }
        setTitles()
        registerForTraitChanges([UITraitPreferredContentSizeCategory.self]) { (self: Self, _) in self.setTitles() }
        let inset = DesignTokens.Space.s4
        let content = scroll.contentLayoutGuide
        let whole = scroll.widthAnchor.constraint(equalTo: row.widthAnchor)
        whole.priority = .defaultHigh - 1
        NSLayoutConstraint.activate([
            scroll.topAnchor.constraint(equalTo: topAnchor, constant: inset),
            scroll.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -inset),
            scroll.leadingAnchor.constraint(equalTo: leadingAnchor, constant: inset),
            scroll.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -inset),
            row.topAnchor.constraint(equalTo: content.topAnchor),
            row.bottomAnchor.constraint(equalTo: content.bottomAnchor),
            row.leadingAnchor.constraint(equalTo: content.leadingAnchor),
            row.trailingAnchor.constraint(equalTo: content.trailingAnchor),
            scroll.heightAnchor.constraint(equalTo: row.heightAnchor),
            whole,
        ])
        select(.normal)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    private var fogButton: UIButton { buttons[.fog]! }

    private func setTitles() {
        setTitle(.normal, plain: String(localized: "Normal"))
        setFogTitle(fog.text, locked: fog.locked, menu: fog.menu, spoken: fog.spoken)
    }

    /// Fills mode's button, as one choice of two.
    func select(_ mode: MapMode) {
        self.mode = mode
        for (value, button) in buttons {
            let active = value == mode
            button.configuration?.baseBackgroundColor = active ? MapLook.toggleOn : .clear
            button.configuration?.baseForegroundColor = active ? MapLook.onToggleOn : UIColor(resource: .ink)
            button.accessibilityTraits = active ? [.button, .selected] : .button
        }
    }

    /// Fog's label: "Fog" while it's off, else "Fog · City" with a lock while one holds and the
    /// chevron saying it opens a menu; spoken as said.
    func setFogTitle(_ text: String, locked: Bool, menu: Bool, spoken: String) {
        fog = (text, locked, menu, spoken)
        guard menu else { return setTitle(.fog, plain: text) }
        let font = Self.font
        let line = NSMutableAttributedString(string: text, attributes: [.font: font])
        let symbol = UIImage.SymbolConfiguration(pointSize: font.pointSize * 0.75, weight: .semibold)
        for name in (locked ? ["lock.fill"] : []) + ["chevron.down"] {
            guard let image = UIImage(systemName: name, withConfiguration: symbol)?.withRenderingMode(.alwaysTemplate) else { continue }
            line.append(NSAttributedString(string: " "))
            line.append(NSAttributedString(attachment: NSTextAttachment(image: image)))
        }
        fogButton.configuration?.attributedTitle = AttributedString(line)
        fogButton.accessibilityLabel = spoken
    }

    private func setTitle(_ mode: MapMode, plain: String) {
        buttons[mode]?.configuration?.attributedTitle = AttributedString(plain, attributes: AttributeContainer([.font: Self.font]))
        buttons[mode]?.accessibilityLabel = plain
    }

    /// The labels' face at the reader's text size.
    static var font: UIFont { Typeface.sans(DesignTokens.Text.md, weight: DesignTokens.Weight.semibold, relativeTo: .footnote) }
}

/// Scrolls from a drag that starts on a button too, which a scroll view leaves to the button.
private final class RowScrollView: UIScrollView {
    override func touchesShouldCancel(in view: UIView) -> Bool { true }
}
