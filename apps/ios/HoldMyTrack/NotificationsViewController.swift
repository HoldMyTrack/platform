import HoldMyTrackCore
import UIKit

/// The notifications' list (apps/docs/SPEC.md FR-2.13), a page of the You tab. Showing it clears the
/// badge's count; a row stays unread until tapped or marked read.
final class NotificationsViewController: UITableViewController {
    private let store: Notifications
    private let onOpen: (NotificationRules.Screen) -> Void
    private let empty = Controls.body(String(localized: "notifications.empty",
                                             defaultValue: "Nothing yet. Finished uploads, Trip copies sent to you, data downloads, Private location changes and failed route edits show up here.",
                                             comment: "Notifications: none yet."))
    private let more = Controls.textButton(String(localized: "notifications.more", defaultValue: "Show more", comment: "Notifications: the older ones."), id: "notificationsMore")
    private lazy var readAll = UIBarButtonItem(title: String(localized: "notifications.readAll", defaultValue: "Mark all as read", comment: "Notifications: the bar's button."),
                                               primaryAction: UIAction(title: String(localized: "notifications.readAll", defaultValue: "Mark all as read", comment: "Notifications: the bar's button.")) { [weak self] _ in self?.store.markAllRead() })

    private static let footHeight: CGFloat = 56

    init(store: Notifications, onOpen: @escaping (NotificationRules.Screen) -> Void) {
        self.store = store
        self.onOpen = onOpen
        super.init(style: .plain)
        title = String(localized: "notifications.title", defaultValue: "Notifications", comment: "The You tab: the notifications row, and the screen's title.")
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    override func viewDidLoad() {
        super.viewDidLoad()
        tableView.backgroundColor = UIColor(resource: .bg)
        tableView.register(NotificationCell.self, forCellReuseIdentifier: "notification")
        tableView.accessibilityIdentifier = "notifications"
        readAll.tintColor = UIColor(resource: .accentStrong)
        readAll.accessibilityIdentifier = "notificationsReadAll"
        empty.accessibilityIdentifier = "notificationsEmpty"
        more.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            self.more.isEnabled = false
            Task {
                await self.store.more()
                self.more.isEnabled = true
            }
        }, for: .primaryActionTriggered)
        NotificationCenter.default.addObserver(forName: Notifications.changed, object: store, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.render() }
        }
        render()
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        store.listOpened()
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        store.listClosed()
    }

    private var rows: [AppNotification] { store.rows ?? [] }
    private var drawn: [AppNotification]?
    private var drawnOpen: Set<Int> = []

    private func render() {
        navigationItem.rightBarButtonItem = store.unread > 0 ? readAll : nil
        let foot = store.hasMore ? more : nil
        if tableView.tableFooterView !== foot {
            foot?.frame = CGRect(x: 0, y: 0, width: tableView.bounds.width, height: Self.footHeight)
            tableView.tableFooterView = foot
        }
        let head = store.rows?.isEmpty == true ? emptyBox : nil
        if tableView.tableHeaderView !== head {
            tableView.tableHeaderView = head
            view.setNeedsLayout()
        }
        // A read that changes nothing leaves the table, VoiceOver's place and a touch under way alone.
        guard store.rows != drawn || store.expanded != drawnOpen else { return }
        (drawn, drawnOpen) = (store.rows, store.expanded)
        tableView.reloadData()
    }

    /// What will show up here, at the top where the rows would be.
    private lazy var emptyBox: UIView = {
        let box = UIView()
        empty.translatesAutoresizingMaskIntoConstraints = false
        box.addSubview(empty)
        let pad = DesignTokens.Space.s16
        let trailing = empty.trailingAnchor.constraint(equalTo: box.safeAreaLayoutGuide.trailingAnchor, constant: -pad)
        // Gives way while the table has no width yet.
        trailing.priority = .required - 1
        NSLayoutConstraint.activate([
            empty.topAnchor.constraint(equalTo: box.topAnchor, constant: pad), empty.bottomAnchor.constraint(equalTo: box.bottomAnchor),
            empty.leadingAnchor.constraint(equalTo: box.safeAreaLayoutGuide.leadingAnchor, constant: pad), trailing,
        ])
        return box
    }()

    /// A table sizes its header by frame alone.
    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        guard let head = tableView.tableHeaderView else { return }
        let height = head.systemLayoutSizeFitting(CGSize(width: tableView.bounds.width, height: 0), withHorizontalFittingPriority: .required, verticalFittingPriority: .fittingSizeLevel).height
        if abs(head.frame.height - height) > 0.5 {
            head.frame.size = CGSize(width: tableView.bounds.width, height: height)
            tableView.tableHeaderView = head
        }
    }

    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int { rows.count }

    override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let cell = tableView.dequeueReusableCell(withIdentifier: "notification", for: indexPath)
        let n = rows[indexPath.row]
        (cell as? NotificationCell)?.show(n, expanded: store.expanded.contains(n.id), onRead: { [weak self] in self?.store.markRead(n) }, onOpen: onOpen)
        return cell
    }

    override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        let n = rows[indexPath.row], screen = n.target?.screen
        store.markRead(n)
        switch NotificationRules.tap(.list, items: n.items.count, opens: screen != nil) {
        case .expand: store.toggle(n.id)
        case .open: if let screen { onOpen(screen) }
        case .list, .none: break
        }
    }
}

/// A notification in the list: a dot while unread, its text and time, Mark as read, and a ▾ over
/// its files or a › to what it opens.
private final class NotificationCell: UITableViewCell {
    private let dot = UIView()
    private let words = Controls.label("", font: Typeface.sans(DesignTokens.Text.lg), color: UIColor(resource: .ink))
    private let time = Controls.label("", font: Typeface.sans(DesignTokens.Text.sm, relativeTo: .footnote), color: UIColor(resource: .inkSecondary))
    private let read = Controls.iconButton(UIImage(resource: .check), label: String(localized: "notifications.read", defaultValue: "Mark as read", comment: "Notifications: a row's check mark."), id: "notificationRead")
    private let mark = UIImageView()
    private let details = Controls.column([], spacing: DesignTokens.Space.s12)
    private var onRead: () -> Void = {}

    private static let dotSide: CGFloat = 8
    private static let markSide: CGFloat = 18

    override init(style: UITableViewCell.CellStyle, reuseIdentifier: String?) {
        super.init(style: style, reuseIdentifier: reuseIdentifier)
        backgroundColor = .clear
        words.numberOfLines = 0
        words.accessibilityIdentifier = "notificationText"
        dot.layer.cornerRadius = Self.dotSide / 2
        read.configuration?.baseForegroundColor = UIColor(resource: .inkSecondary)
        read.addAction(UIAction { [weak self] _ in self?.onRead() }, for: .primaryActionTriggered)
        mark.tintColor = UIColor(resource: .inkMuted)
        mark.contentMode = .center
        let text = Controls.column([words, time], spacing: DesignTokens.Space.s2)
        let row = UIStackView(arrangedSubviews: [dot, text, read, mark])
        row.alignment = .center
        row.spacing = DesignTokens.Space.s10
        row.setCustomSpacing(0, after: read)
        // Under the text, past the dot.
        details.isLayoutMarginsRelativeArrangement = true
        details.directionalLayoutMargins = .init(top: 0, leading: Self.dotSide + DesignTokens.Space.s10, bottom: DesignTokens.Space.s12, trailing: 0)
        let column = Controls.column([row, details], spacing: 0)
        column.translatesAutoresizingMaskIntoConstraints = false
        contentView.addSubview(column)
        let pad = DesignTokens.Space.s12
        NSLayoutConstraint.activate([
            column.topAnchor.constraint(equalTo: contentView.topAnchor), column.bottomAnchor.constraint(equalTo: contentView.bottomAnchor),
            column.leadingAnchor.constraint(equalTo: contentView.safeAreaLayoutGuide.leadingAnchor, constant: pad),
            column.trailingAnchor.constraint(equalTo: contentView.safeAreaLayoutGuide.trailingAnchor, constant: -pad),
            row.heightAnchor.constraint(greaterThanOrEqualTo: text.heightAnchor, constant: 2 * DesignTokens.Space.s10),
            row.heightAnchor.constraint(greaterThanOrEqualToConstant: 64),
            dot.widthAnchor.constraint(equalToConstant: Self.dotSide), dot.heightAnchor.constraint(equalToConstant: Self.dotSide),
            mark.widthAnchor.constraint(equalToConstant: Self.markSide),
        ])
        Controls.rowLine(self)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    func show(_ n: AppNotification, expanded: Bool, onRead: @escaping () -> Void, onOpen: @escaping (NotificationRules.Screen) -> Void) {
        self.onRead = onRead
        let screen = n.target?.screen
        let tap = NotificationRules.tap(.list, items: n.items.count, opens: screen != nil)
        dot.alpha = n.read ? 0 : 1
        dot.backgroundColor = n.failed ? UIColor(resource: .danger) : UIColor(resource: .accentStrong)
        words.text = n.text
        words.font = Typeface.sans(DesignTokens.Text.lg, weight: n.read ? DesignTokens.Weight.regular : DesignTokens.Weight.semibold)
        words.accessibilityValue = n.read ? nil : String(localized: "notifications.unread", defaultValue: "Unread", comment: "Notifications: VoiceOver's word for a row not read yet.")
        words.accessibilityTraits = tap == .none ? .staticText : .button
        time.text = n.at.formatted(date: .abbreviated, time: .shortened)
        read.isHidden = n.read
        mark.isHidden = tap == .none
        mark.image = Controls.icon(UIImage(resource: tap == .expand ? .chevronDown : .chevronRight), size: Self.markSide)
        mark.transform = tap == .expand && expanded ? CGAffineTransform(rotationAngle: .pi) : .identity
        details.arrangedSubviews.forEach { $0.removeFromSuperview() }
        details.isHidden = !expanded || n.items.isEmpty
        if !details.isHidden { fill(n, screen, onOpen) }
    }

    /// Its files, each with its reason or existing track, then Library when that's where it leads.
    private func fill(_ n: AppNotification, _ screen: NotificationRules.Screen?, _ onOpen: @escaping (NotificationRules.Screen) -> Void) {
        for item in n.items {
            let reason = Controls.body(item.text)
            reason.accessibilityIdentifier = "notificationFileText"
            guard !item.title.isEmpty else {
                details.addArrangedSubview(reason)
                continue
            }
            let title: UIView
            if let to = item.target?.screen {
                let link = Controls.textButton(item.title, id: "notificationFile")
                link.configuration?.contentInsets = .zero
                link.contentHorizontalAlignment = .leading
                link.addAction(UIAction { _ in onOpen(to) }, for: .primaryActionTriggered)
                title = link
            } else {
                let name = Controls.label(item.title, font: Typeface.sans(DesignTokens.Text.lg, weight: DesignTokens.Weight.semibold), color: UIColor(resource: .ink))
                name.numberOfLines = 0
                title = name
            }
            details.addArrangedSubview(Controls.column([title, reason], spacing: 0))
        }
        if screen == .library {
            let link = Controls.textButton(String(localized: "notifications.library", defaultValue: "See in Library", comment: "Notifications: the link under an import's files."), id: "notificationLibrary")
            link.configuration?.contentInsets = .zero
            link.contentHorizontalAlignment = .leading
            link.addAction(UIAction { _ in onOpen(.library) }, for: .primaryActionTriggered)
            details.addArrangedSubview(link)
        }
    }
}
