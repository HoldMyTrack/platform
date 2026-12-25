import HoldMyTrackCore
import UIKit

/// The place search open over the map (apps/docs/SPEC.md FR-2.14): the field and Cancel over the
/// top row, the answer under them, and a veil over the rest of the map, the row and the rail
/// staying put underneath. What it asks and shows is MapViewController+PlaceSearch's.
final class PlaceSearchView: UIView, UITextFieldDelegate {
    let field = UISearchTextField()
    let cancel = Controls.textButton(String(localized: "Cancel"), id: "placeSearchCancel")
    /// The text changed by typing, pasting or the field's ✕.
    var onText: ((String) -> Void)?
    var onSubmit: (() -> Void)?
    var onPick: ((Place) -> Void)?
    /// A tap on the veil: the search closes and keeps its text.
    var onDismiss: (() -> Void)?

    private let card = UIView()
    private let scroll = UIScrollView()
    private let list = UIStackView()
    /// The credit, under the list rather than in it, so it shows however long the list.
    private let foot = UIStackView()
    private var scrollHeight: NSLayoutConstraint!
    private var lastReturn = Date.distantPast

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = UIColor(resource: .surface).withAlphaComponent(0.6)
        let veil = UITapGestureRecognizer(target: self, action: #selector(veilTapped(_:)))
        veil.cancelsTouchesInView = false
        addGestureRecognizer(veil)

        Controls.hint(field, String(localized: "placeSearch.placeholder", defaultValue: "Search places", comment: "The map's place search: the field's hint."))
        field.accessibilityLabel = String(localized: "placeSearch.label", defaultValue: "Search for a place or address", comment: "The map's place search: the field, read by VoiceOver.")
        field.accessibilityIdentifier = "placeSearchField"
        field.font = Typeface.sans(DesignTokens.Text.xl)
        field.backgroundColor = UIColor(resource: .surface)
        field.returnKeyType = .search
        field.enablesReturnKeyAutomatically = true
        field.autocorrectionType = .no
        field.clearButtonMode = .whileEditing
        field.delegate = self
        field.addAction(UIAction { [weak self] _ in self?.onText?(self?.field.text ?? "") }, for: .editingChanged)
        let fieldPanel = panel(field, inset: DesignTokens.Space.s4)
        field.heightAnchor.constraint(equalToConstant: 40).isActive = true
        cancel.setContentHuggingPriority(.required, for: .horizontal)
        cancel.setContentCompressionResistancePriority(.required, for: .horizontal)
        let top = UIStackView(arrangedSubviews: [fieldPanel, cancel])
        top.spacing = DesignTokens.Space.s8
        top.alignment = .center

        list.axis = .vertical
        list.translatesAutoresizingMaskIntoConstraints = false
        scroll.addSubview(list)
        scroll.translatesAutoresizingMaskIntoConstraints = false
        card.backgroundColor = UIColor(resource: .surface)
        card.layer.cornerRadius = DesignTokens.Radius.lg
        card.outline(MapLook.ring)
        card.layer.shadowColor = UIColor.black.cgColor
        card.layer.shadowOpacity = 0.15
        card.layer.shadowRadius = 4
        card.layer.shadowOffset = CGSize(width: 0, height: 2)
        card.addSubview(scroll)
        foot.axis = .vertical
        foot.translatesAutoresizingMaskIntoConstraints = false
        card.addSubview(foot)
        card.isHidden = true
        card.accessibilityIdentifier = "placeSearchResults"

        for v in [top, card] {
            v.translatesAutoresizingMaskIntoConstraints = false
            addSubview(v)
        }
        let guide = safeAreaLayoutGuide
        scrollHeight = scroll.heightAnchor.constraint(equalToConstant: 0)
        // The list gives way first: the credit under it keeps its lines.
        scrollHeight.priority = .defaultLow
        NSLayoutConstraint.activate([
            top.topAnchor.constraint(equalTo: guide.topAnchor, constant: DesignTokens.Space.s8),
            top.leadingAnchor.constraint(equalTo: guide.leadingAnchor, constant: DesignTokens.Space.s12),
            top.trailingAnchor.constraint(equalTo: guide.trailingAnchor, constant: -DesignTokens.Space.s12),
            card.topAnchor.constraint(equalTo: top.bottomAnchor, constant: DesignTokens.Space.s8),
            card.leadingAnchor.constraint(equalTo: top.leadingAnchor),
            card.trailingAnchor.constraint(equalTo: top.trailingAnchor),
            card.bottomAnchor.constraint(lessThanOrEqualTo: keyboardLayoutGuide.topAnchor, constant: -DesignTokens.Space.s8),
            // Over the bottom bar too while no keyboard is up.
            card.bottomAnchor.constraint(lessThanOrEqualTo: guide.bottomAnchor, constant: -DesignTokens.Space.s8),
            scroll.topAnchor.constraint(equalTo: card.topAnchor),
            scroll.bottomAnchor.constraint(equalTo: foot.topAnchor),
            foot.bottomAnchor.constraint(equalTo: card.bottomAnchor),
            foot.leadingAnchor.constraint(equalTo: card.leadingAnchor),
            foot.trailingAnchor.constraint(equalTo: card.trailingAnchor),
            scroll.leadingAnchor.constraint(equalTo: card.leadingAnchor),
            scroll.trailingAnchor.constraint(equalTo: card.trailingAnchor),
            scrollHeight,
            list.topAnchor.constraint(equalTo: scroll.contentLayoutGuide.topAnchor),
            list.bottomAnchor.constraint(equalTo: scroll.contentLayoutGuide.bottomAnchor),
            list.leadingAnchor.constraint(equalTo: scroll.frameLayoutGuide.leadingAnchor),
            list.trailingAnchor.constraint(equalTo: scroll.frameLayoutGuide.trailingAnchor),
        ])
        keyboardLayoutGuide.usesBottomSafeArea = false
        accessibilityViewIsModal = true
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    override func layoutSubviews() {
        super.layoutSubviews()
        list.layoutIfNeeded()
        let height = list.systemLayoutSizeFitting(CGSize(width: scroll.bounds.width, height: 0), withHorizontalFittingPriority: .required, verticalFittingPriority: .fittingSizeLevel).height
        if scrollHeight.constant != height { scrollHeight.constant = height }
    }

    /// Shows answer under the field, or nothing. demo is whether the session is the demo's.
    func render(_ answer: PlaceSearchAnswer?, demo: Bool) {
        list.arrangedSubviews.forEach { $0.removeFromSuperview() }
        foot.arrangedSubviews.forEach { $0.removeFromSuperview() }
        card.isHidden = answer == nil
        guard let answer else { return }
        switch answer.state {
        case .loading:
            list.addArrangedSubview(note(String(localized: "placeSearch.searching", defaultValue: "Searching…", comment: "The map's place search: a search under way."), failed: false))
        case .failed(let message):
            list.addArrangedSubview(note(message, failed: true))
        case .done(let places, let outlines):
            if places.isEmpty {
                list.addArrangedSubview(note(String(localized: "placeSearch.none", defaultValue: "Nothing found.", comment: "The map's place search: a search that found no place."), failed: false))
            }
            for place in places {
                let row = PlaceRow(place)
                row.addAction(UIAction { [weak self] _ in self?.onPick?(place) }, for: .touchUpInside)
                list.addArrangedSubview(row)
            }
            foot.addArrangedSubview(credit(PlaceSearch.credit(outlines: outlines, demo: demo)))
        }
        setNeedsLayout()
    }

    // MARK: The field

    /// A held Return on a hardware keyboard repeats every few hundredths of a second: one search,
    /// as on the web, not one per repeat once an answer came from the outlines.
    func textFieldShouldReturn(_ textField: UITextField) -> Bool {
        let now = Date()
        defer { lastReturn = now }
        guard now.timeIntervalSince(lastReturn) > 0.5 else { return false }
        onSubmit?()
        return false
    }

    /// No longer than the server takes, in its characters; a paste is cut to fit.
    func textField(_ textField: UITextField, shouldChangeCharactersIn range: NSRange, replacementString string: String) -> Bool {
        let now = (textField.text ?? "") as NSString
        let next = now.replacingCharacters(in: range, with: string)
        guard next.unicodeScalars.count > PlaceSearch.maxQuery else { return true }
        textField.text = String(String.UnicodeScalarView(next.unicodeScalars.prefix(PlaceSearch.maxQuery)))
        onText?(textField.text ?? "")
        return false
    }

    // MARK: Pieces

    @objc private func veilTapped(_ tap: UITapGestureRecognizer) {
        let point = tap.location(in: self)
        guard hitTest(point, with: nil) === self else { return }
        onDismiss?()
    }

    /// VoiceOver's two-finger scrub, the veil's tap for a user who can't reach it.
    override func accessibilityPerformEscape() -> Bool {
        guard let onDismiss else { return false }
        onDismiss()
        return true
    }

    private func panel(_ content: UIView, inset: CGFloat) -> UIView {
        let panel = UIView()
        panel.backgroundColor = UIColor(resource: .surface)
        panel.layer.cornerRadius = DesignTokens.Radius.md
        panel.outline(MapLook.ring)
        panel.layer.shadowColor = UIColor.black.cgColor
        panel.layer.shadowOpacity = 0.15
        panel.layer.shadowRadius = 2
        panel.layer.shadowOffset = CGSize(width: 0, height: 1)
        content.translatesAutoresizingMaskIntoConstraints = false
        panel.addSubview(content)
        NSLayoutConstraint.activate([
            content.topAnchor.constraint(equalTo: panel.topAnchor, constant: inset),
            content.bottomAnchor.constraint(equalTo: panel.bottomAnchor, constant: -inset),
            content.leadingAnchor.constraint(equalTo: panel.leadingAnchor, constant: inset),
            content.trailingAnchor.constraint(equalTo: panel.trailingAnchor, constant: -inset),
        ])
        return panel
    }

    private func note(_ text: String, failed: Bool) -> UIView {
        let label = Controls.label(text, font: Typeface.sans(DesignTokens.Text.lg), color: UIColor(resource: failed ? .danger : .inkSecondary))
        label.numberOfLines = 0
        label.accessibilityIdentifier = "placeSearchNote"
        return padded(label, vertical: DesignTokens.Space.s16)
    }

    /// Under every answer: who searched, or that only the outlines did, and OpenStreetMap's credit.
    private func credit(_ line: PlaceSearch.Credit) -> UIView {
        let by = switch line {
        case .outlines: String(localized: "placeSearch.outlines", defaultValue: "Only countries, regions and cities can be found right now.", comment: "The map's place search: Nominatim couldn't answer, so only the server's outlines did.")
        case .outlinesDemo: String(localized: "placeSearch.outlinesDemo", defaultValue: "The demo finds only countries, regions and cities. Sign up to search for addresses too.", comment: "The map's place search in the demo, which searches only the server's outlines.")
        case .nominatim: String(localized: "placeSearch.byNominatim", defaultValue: "Search by OpenStreetMap Nominatim", comment: "The map's place search: who answered, under the results.")
        }
        let contributors = String(localized: "placeSearch.osmContributors", defaultValue: "© OpenStreetMap contributors", comment: "The map's place search: OpenStreetMap's credit under the results, a link to its copyright page.")
        let font = Typeface.sans(DesignTokens.Text.sm)
        let text = NSMutableAttributedString(string: "\(by) · ", attributes: [.font: font, .foregroundColor: UIColor(resource: .inkSecondary)])
        text.append(NSAttributedString(string: contributors, attributes: [.font: font, .link: URL(string: "https://www.openstreetmap.org/copyright")!, .underlineStyle: NSUnderlineStyle.single.rawValue]))
        let view = UITextView()
        view.attributedText = text
        view.isEditable = false
        view.isScrollEnabled = false
        view.backgroundColor = .clear
        view.textContainerInset = .zero
        view.textContainer.lineFragmentPadding = 0
        view.linkTextAttributes = [.foregroundColor: UIColor(resource: .accent)]
        view.accessibilityIdentifier = "placeSearchSource"
        view.setContentCompressionResistancePriority(.required, for: .vertical)
        let box = padded(view, vertical: DesignTokens.Space.s12)
        let line = UIView()
        line.backgroundColor = UIColor(resource: .border)
        line.translatesAutoresizingMaskIntoConstraints = false
        box.addSubview(line)
        NSLayoutConstraint.activate([
            line.topAnchor.constraint(equalTo: box.topAnchor),
            line.leadingAnchor.constraint(equalTo: box.leadingAnchor),
            line.trailingAnchor.constraint(equalTo: box.trailingAnchor),
            line.heightAnchor.constraint(equalToConstant: 1),
        ])
        return box
    }

    private func padded(_ content: UIView, vertical: CGFloat) -> UIView {
        let box = UIView()
        content.translatesAutoresizingMaskIntoConstraints = false
        box.addSubview(content)
        NSLayoutConstraint.activate([
            content.topAnchor.constraint(equalTo: box.topAnchor, constant: vertical),
            content.bottomAnchor.constraint(equalTo: box.bottomAnchor, constant: -vertical),
            content.leadingAnchor.constraint(equalTo: box.leadingAnchor, constant: DesignTokens.Space.s16),
            content.trailingAnchor.constraint(equalTo: box.trailingAnchor, constant: -DesignTokens.Space.s16),
        ])
        return box
    }
}

/// A place found: a pin in a tinted circle, its name, and where it is.
private final class PlaceRow: UIControl {
    init(_ place: Place) {
        super.init(frame: .zero)
        let icon = UIImageView(image: UIImage(resource: .mapPin).withRenderingMode(.alwaysTemplate))
        icon.tintColor = UIColor(resource: .accent)
        icon.contentMode = .scaleAspectFit
        let circle = UIView()
        circle.backgroundColor = Controls.noticeFill
        circle.layer.cornerRadius = 16
        icon.translatesAutoresizingMaskIntoConstraints = false
        circle.addSubview(icon)
        let name = Controls.label(place.name, font: Typeface.sans(DesignTokens.Text.xl, weight: DesignTokens.Weight.semibold), color: UIColor(resource: .ink))
        let detail = Controls.label(place.detail, font: Typeface.sans(DesignTokens.Text.md), color: UIColor(resource: .inkSecondary))
        detail.isHidden = place.detail.isEmpty
        for label in [name, detail] { label.numberOfLines = 1 }
        let text = UIStackView(arrangedSubviews: [name, detail])
        text.axis = .vertical
        text.spacing = DesignTokens.Space.s2
        let row = UIStackView(arrangedSubviews: [circle, text])
        row.spacing = DesignTokens.Space.s12
        row.alignment = .center
        row.isUserInteractionEnabled = false
        row.translatesAutoresizingMaskIntoConstraints = false
        addSubview(row)
        NSLayoutConstraint.activate([
            circle.widthAnchor.constraint(equalToConstant: 32),
            circle.heightAnchor.constraint(equalToConstant: 32),
            icon.centerXAnchor.constraint(equalTo: circle.centerXAnchor),
            icon.centerYAnchor.constraint(equalTo: circle.centerYAnchor),
            icon.widthAnchor.constraint(equalToConstant: 16),
            icon.heightAnchor.constraint(equalToConstant: 16),
            row.topAnchor.constraint(equalTo: topAnchor, constant: DesignTokens.Space.s12),
            row.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -DesignTokens.Space.s12),
            row.leadingAnchor.constraint(equalTo: leadingAnchor, constant: DesignTokens.Space.s16),
            row.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -DesignTokens.Space.s16),
        ])
        isAccessibilityElement = true
        accessibilityTraits = .button
        accessibilityLabel = place.detail.isEmpty ? place.name : "\(place.name), \(place.detail)"
        accessibilityIdentifier = "placeSearchPlace"
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    override func accessibilityActivate() -> Bool {
        sendActions(for: .touchUpInside)
        return true
    }

    override var isHighlighted: Bool {
        didSet { backgroundColor = isHighlighted ? UIColor(resource: .surfaceTint) : .clear }
    }
}
