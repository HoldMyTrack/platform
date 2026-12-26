import UIKit

/// The controls every screen draws the same way, in the web's palette and type: one place for
/// the look, so a screen only says what it shows.
@MainActor
enum Controls {
    /// A notice box's fill, as Android's hmt_notice_bg: the accent at 10%.
    static var noticeFill: UIColor { UIColor(resource: .accent).withAlphaComponent(0.1) }

    /// The line under a list row, across the whole sheet as on Android, or none. Set on the cell,
    /// since a table aligns an unset cell's line with its text.
    static func rowLine(_ cell: UITableViewCell, shown: Bool = true) {
        cell.separatorInset = shown ? .zero : .init(top: 0, left: 0, bottom: 0, right: .greatestFiniteMagnitude)
    }

    /// The screen's one main action: filled with the accent.
    static func primaryButton(_ title: String, id: String) -> UIButton {
        var config = UIButton.Configuration.filled()
        config.baseBackgroundColor = UIColor(resource: .accent)
        config.baseForegroundColor = UIColor(resource: .onAccent)
        config.cornerStyle = .medium
        config.contentInsets = .init(top: DesignTokens.Space.s12, leading: DesignTokens.Space.s16, bottom: DesignTokens.Space.s12, trailing: DesignTokens.Space.s16)
        config.titleTextAttributesTransformer = font(Typeface.sans(DesignTokens.Text.xl, weight: DesignTokens.Weight.semibold))
        config.title = title
        let button = UIButton(configuration: config)
        button.accessibilityIdentifier = id
        return button
    }

    /// Another way in or on: outlined, so the primary action stays the obvious one.
    static func secondaryButton(_ title: String, id: String, icon: UIImage? = nil) -> UIButton {
        var config = UIButton.Configuration.bordered()
        config.baseBackgroundColor = UIColor(resource: .surface)
        config.baseForegroundColor = UIColor(resource: .ink)
        config.cornerStyle = .medium
        config.background.strokeColor = UIColor(resource: .borderStrong)
        config.background.strokeWidth = 1
        config.contentInsets = .init(top: DesignTokens.Space.s12, leading: DesignTokens.Space.s16, bottom: DesignTokens.Space.s12, trailing: DesignTokens.Space.s16)
        // Semibold, as Android's outlined buttons.
        config.titleTextAttributesTransformer = font(Typeface.sans(DesignTokens.Text.xl, weight: DesignTokens.Weight.semibold))
        config.title = title
        config.image = icon
        config.imagePadding = DesignTokens.Space.s8
        let button = UIButton(configuration: config)
        button.accessibilityIdentifier = id
        return button
    }

    /// A link-like action: text in the accent.
    static func textButton(_ title: String, id: String) -> UIButton {
        var config = UIButton.Configuration.plain()
        config.baseForegroundColor = UIColor(resource: .accent)
        config.titleTextAttributesTransformer = font(Typeface.sans(DesignTokens.Text.lg))
        config.title = title
        let button = UIButton(configuration: config)
        button.accessibilityIdentifier = id
        return button
    }

    static func field(_ placeholder: String, id: String) -> UITextField {
        let field = UITextField()
        hint(field, placeholder)
        field.font = Typeface.sans(DesignTokens.Text.xl)
        field.adjustsFontForContentSizeCategory = true
        field.textColor = UIColor(resource: .ink)
        field.backgroundColor = UIColor(resource: .surface)
        field.borderStyle = .roundedRect
        field.autocorrectionType = .no
        field.autocapitalizationType = .none
        field.accessibilityIdentifier = id
        field.heightAnchor.constraint(greaterThanOrEqualToConstant: 44).isActive = true
        return field
    }

    /// field's placeholder in the secondary ink: the system's grey is under 2:1 on the surface.
    static func hint(_ field: UITextField, _ text: String) {
        field.attributedPlaceholder = NSAttributedString(string: text, attributes: [.foregroundColor: UIColor(resource: .inkSecondary)])
    }

    static func title(_ text: String) -> UILabel {
        label(text, font: Typeface.serif(DesignTokens.Text.xxl), color: UIColor(resource: .ink))
    }

    static func body(_ text: String = "", color: UIColor = UIColor(resource: .inkSecondary)) -> UILabel {
        label(text, font: Typeface.sans(DesignTokens.Text.lg), color: color)
    }

    /// Where a failure says what went wrong, in the danger color; hidden while empty.
    static func error(id: String) -> UILabel {
        let label = label("", font: Typeface.sans(DesignTokens.Text.lg), color: UIColor(resource: .danger))
        label.accessibilityIdentifier = id
        label.isHidden = true
        return label
    }

    static func label(_ text: String, font: UIFont, color: UIColor) -> UILabel {
        let label = UILabel()
        label.text = text
        label.font = font
        label.textColor = color
        label.numberOfLines = 0
        label.adjustsFontForContentSizeCategory = true
        return label
    }

    /// A vertical column of views, the way every screen lays its content out.
    static func column(_ views: [UIView], spacing: CGFloat = DesignTokens.Space.s12) -> UIStackView {
        let stack = UIStackView(arrangedSubviews: views)
        stack.axis = .vertical
        stack.spacing = spacing
        return stack
    }

    /// Puts column in a scroll view filling controller's view inside its readable margins, so
    /// a large text size or the keyboard never cuts a screen off.
    static func host(_ column: UIStackView, in controller: UIViewController) {
        let scroll = UIScrollView()
        scroll.keyboardDismissMode = .interactive
        scroll.alwaysBounceVertical = true
        scroll.translatesAutoresizingMaskIntoConstraints = false
        column.translatesAutoresizingMaskIntoConstraints = false
        controller.view.addSubview(scroll)
        scroll.addSubview(column)
        let margins = controller.view.readableContentGuide
        NSLayoutConstraint.activate([
            scroll.topAnchor.constraint(equalTo: controller.view.topAnchor),
            scroll.bottomAnchor.constraint(equalTo: controller.view.bottomAnchor),
            scroll.leadingAnchor.constraint(equalTo: controller.view.leadingAnchor),
            scroll.trailingAnchor.constraint(equalTo: controller.view.trailingAnchor),
            column.topAnchor.constraint(equalTo: scroll.contentLayoutGuide.topAnchor, constant: DesignTokens.Space.s32),
            column.bottomAnchor.constraint(equalTo: scroll.contentLayoutGuide.bottomAnchor, constant: -DesignTokens.Space.s32),
            column.leadingAnchor.constraint(equalTo: margins.leadingAnchor),
            column.trailingAnchor.constraint(equalTo: margins.trailingAnchor),
        ])
    }

    /// icon redrawn size points square, still a template, for a place a full-size icon is too big.
    static func icon(_ icon: UIImage, size: CGFloat) -> UIImage {
        UIGraphicsImageRenderer(size: CGSize(width: size, height: size)).image { _ in
            icon.draw(in: CGRect(x: 0, y: 0, width: size, height: size))
        }.withRenderingMode(.alwaysTemplate)
    }

    /// An icon button of the panel's toolbars: 44 points square, its label for VoiceOver.
    static func iconButton(_ icon: UIImage, label: String, id: String) -> UIButton {
        var config = UIButton.Configuration.plain()
        config.image = icon
        config.baseForegroundColor = UIColor(resource: .ink)
        let button = UIButton(configuration: config)
        button.accessibilityLabel = label
        button.accessibilityIdentifier = id
        button.widthAnchor.constraint(equalToConstant: 44).isActive = true
        button.heightAnchor.constraint(equalToConstant: 44).isActive = true
        return button
    }

    /// An action on a Trip's folder or a plan's row, in an outlined box, as Android's.
    static func rowAction(_ icon: ImageResource, _ label: String, id: String) -> UIButton {
        var config = UIButton.Configuration.bordered()
        config.image = Controls.icon(UIImage(resource: icon), size: 16)
        config.cornerStyle = .medium
        config.baseForegroundColor = UIColor(resource: .ink)
        config.baseBackgroundColor = UIColor(resource: .surface)
        config.background.strokeColor = UIColor(resource: .border)
        config.background.strokeWidth = 1
        config.contentInsets = NSDirectionalEdgeInsets(top: 8, leading: 8, bottom: 8, trailing: 8)
        let button = UIButton(configuration: config)
        button.accessibilityLabel = label
        button.accessibilityIdentifier = id
        button.widthAnchor.constraint(equalToConstant: 36).isActive = true
        button.heightAnchor.constraint(equalToConstant: 36).isActive = true
        return button
    }

    /// A table's section head in small bold capitals, spaced, as Android's section labels (You,
    /// Privacy).
    /// subtitle: a paragraph under the title, as Android's under a section's heading.
    static func styleSectionHeader(_ header: UITableViewHeaderFooterView, title: String, subtitle: String? = nil) {
        var config = UIListContentConfiguration.groupedHeader()
        config.attributedText = NSAttributedString(string: title.localizedUppercase, attributes: [
            .font: Typeface.sans(DesignTokens.Text.xs, weight: DesignTokens.Weight.bold, relativeTo: .caption2),
            .foregroundColor: UIColor(resource: .inkSecondary),
            .kern: 0.7,
        ])
        if let subtitle {
            config.secondaryText = subtitle
            config.secondaryTextProperties.font = Typeface.sans(DesignTokens.Text.md, relativeTo: .subheadline)
            config.secondaryTextProperties.color = UIColor(resource: .inkSecondary)
            config.textToSecondaryTextVerticalPadding = DesignTokens.Space.s8
        }
        header.contentConfiguration = config
        // Read as the word, not spelled out as capitals, with the paragraph after it.
        header.accessibilityLabel = [title, subtitle].compactMap { $0 }.joined(separator: ". ")
    }

    /// A filter's capsule with a ▾ after its title, as the Tracks tab's and Library's filters are:
    /// one line, cut short with an ellipsis, as on Android and the web.
    static func styleFilter(_ button: UIButton, id: String) {
        var config = UIButton.Configuration.bordered()
        config.cornerStyle = .capsule
        config.baseForegroundColor = UIColor(resource: .ink)
        config.baseBackgroundColor = UIColor(resource: .surface)
        config.background.strokeColor = UIColor(resource: .border)
        config.image = Controls.icon(UIImage(resource: .chevronDown), size: 12)
        config.imagePlacement = .trailing
        config.imagePadding = 4
        config.titleLineBreakMode = .byTruncatingTail
        config.titleTextAttributesTransformer = font(Typeface.sans(DesignTokens.Text.md, relativeTo: .subheadline))
        button.configuration = config
        button.accessibilityIdentifier = id
    }

    static func font(_ font: UIFont) -> UIConfigurationTextAttributesTransformer {
        UIConfigurationTextAttributesTransformer { attributes in
            var attributes = attributes
            attributes.font = font
            return attributes
        }
    }
}

/// A one-pixel line in the table's separator colour, as thin as a list row's line on any screen:
/// its height follows the screen it is on, known only once it is in a window.
final class Hairline: UIView {
    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .separator
        registerForTraitChanges([UITraitDisplayScale.self]) { (self: Self, _) in self.invalidateIntrinsicContentSize() }
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    override var intrinsicContentSize: CGSize {
        CGSize(width: UIView.noIntrinsicMetric, height: 1 / max(traitCollection.displayScale, 1))
    }
}
