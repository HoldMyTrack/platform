import HoldMyTrackCore
import UIKit

/// The pop-ups over the bottom bar on any tab (apps/docs/SPEC.md FR-2.13), drawn from
/// Notifications.popUps, newest on top. Their time runs only while they can be seen (inSight).
final class NotificationPopUpsView: UIStackView {
    private let store: Notifications
    private var drawn: [(id: Int, announcedAt: String)] = []
    private var clock: Timer?
    /// Nothing covers them and the app is in front.
    var inSight: () -> Bool = { true }
    /// A tapped pop-up, with the screen its target opens.
    var onTap: ((AppNotification, NotificationRules.Screen?) -> Void)?

    private static let tick: TimeInterval = 0.25
    private static let edge: CGFloat = 4
    private static let side: CGFloat = 48

    init(store: Notifications) {
        self.store = store
        super.init(frame: .zero)
        axis = .vertical
        spacing = DesignTokens.Space.s8
        NotificationCenter.default.addObserver(forName: Notifications.changed, object: store, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.render() }
        }
    }

    @available(*, unavailable)
    required init(coder: NSCoder) { fatalError("init(coder:) is not used") }

    /// Between and beside the pop-ups a touch reaches what is under them.
    override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        arrangedSubviews.contains { $0.frame.contains(point) }
    }

    private func render() {
        let now = store.popUps.map { (id: $0.notification.id, announcedAt: $0.notification.announcedAt) }
        guard !now.elementsEqual(drawn, by: ==) else { return }
        drawn = now
        arrangedSubviews.forEach { $0.removeFromSuperview() }
        for popUp in store.popUps { addArrangedSubview(card(popUp.notification)) }
        // The tab bar screen places them by its bar.
        superview?.setNeedsLayout()
        if drawn.isEmpty {
            clock?.invalidate()
            clock = nil
        } else if clock == nil {
            clock = Timer.scheduledTimer(withTimeInterval: Self.tick, repeats: true) { [weak self] timer in
                guard let self else { return timer.invalidate() }
                MainActor.assumeIsolated {
                    if self.inSight() { self.store.sighted(Self.tick) }
                }
            }
        }
    }

    private func card(_ n: AppNotification) -> UIView {
        let text = Controls.label(n.text, font: Typeface.sans(DesignTokens.Text.lg), color: UIColor(resource: .ink))
        text.numberOfLines = 0
        text.accessibilityIdentifier = "popUpText"
        text.accessibilityTraits = .button
        let close = Controls.iconButton(UIImage(resource: .x), label: String(localized: "notifications.close", defaultValue: "Close", comment: "A notification's pop-up: its ✕."), id: "popUpClose")
        close.configuration?.baseForegroundColor = UIColor(resource: .inkSecondary)
        close.setContentCompressionResistancePriority(.required, for: .horizontal)
        close.setContentHuggingPriority(.required, for: .horizontal)
        close.addAction(UIAction { [weak store] _ in store?.close(n.id) }, for: .primaryActionTriggered)
        let edge = UIView()
        edge.backgroundColor = n.failed ? UIColor(resource: .danger) : UIColor(resource: .accentStrong)
        let row = UIStackView(arrangedSubviews: [edge, text, close])
        row.spacing = DesignTokens.Space.s12
        row.alignment = .center
        row.layer.cornerRadius = DesignTokens.Radius.md
        row.clipsToBounds = true
        row.backgroundColor = UIColor(resource: .surface)
        row.layer.borderWidth = 1
        row.layer.borderColor = UIColor(resource: .borderStrong).resolvedColor(with: traitCollection).cgColor
        let box = UIView()
        box.layer.shadowColor = UIColor.black.cgColor
        box.layer.shadowOpacity = 0.18
        box.layer.shadowRadius = 6
        box.layer.shadowOffset = CGSize(width: 0, height: 2)
        row.translatesAutoresizingMaskIntoConstraints = false
        box.addSubview(row)
        NSLayoutConstraint.activate([
            row.topAnchor.constraint(equalTo: box.topAnchor), row.bottomAnchor.constraint(equalTo: box.bottomAnchor),
            row.leadingAnchor.constraint(equalTo: box.leadingAnchor), row.trailingAnchor.constraint(equalTo: box.trailingAnchor),
            row.heightAnchor.constraint(greaterThanOrEqualToConstant: Self.side),
            row.heightAnchor.constraint(greaterThanOrEqualTo: text.heightAnchor, constant: 2 * DesignTokens.Space.s10),
            edge.widthAnchor.constraint(equalToConstant: Self.edge), edge.heightAnchor.constraint(equalTo: row.heightAnchor),
        ])
        row.addGestureRecognizer(TapRecognizer { [weak self] in
            guard let self else { return }
            self.store.close(n.id)
            self.store.markRead(n)
            self.onTap?(n, n.target?.screen)
        })
        return box
    }

    /// A tap that runs a closure.
    private final class TapRecognizer: UITapGestureRecognizer {
        private let run: () -> Void

        init(_ run: @escaping () -> Void) {
            self.run = run
            super.init(target: nil, action: nil)
            addTarget(self, action: #selector(tapped))
        }

        @objc private func tapped() { run() }
    }
}
