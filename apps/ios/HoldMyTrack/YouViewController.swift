import HoldMyTrackCore
import SafariServices
import UIKit

/// The theme, kept on the phone rather than the account (root docs/SPEC.md FR-4.8), so the
/// demo account can change it too.
@MainActor
enum Theme: String, CaseIterable {
    case system, light, dark

    static var current: Theme {
        get { Theme(rawValue: UserDefaults.standard.string(forKey: "theme") ?? "") ?? .system }
        set {
            UserDefaults.standard.set(newValue.rawValue, forKey: "theme")
            for scene in UIApplication.shared.connectedScenes {
                (scene as? UIWindowScene)?.windows.forEach(apply)
            }
        }
    }

    static func apply(to window: UIWindow) {
        window.overrideUserInterfaceStyle = switch current {
        case .system: .unspecified
        case .light: .light
        case .dark: .dark
        }
    }

    var title: String {
        switch self {
        case .system: String(localized: "System")
        case .light: String(localized: "Light")
        case .dark: String(localized: "Dark")
        }
    }
}

/// The You tab (apps/docs/SPEC.md FR-2.9), in Android's order: the account (avatar, name,
/// email, "country · timezone · units") over its all-time numbers and recent weeks, the halves
/// opening Settings and Track graph & trends; Notifications with the tab's badge; Plans; Privacy with its count; App: Theme inline,
/// Language and Take a tour; HoldMyTrack's About, Help and Contacts as tiles; Sign out and
/// Delete account…; the build. The numbers and the Private locations are read on each showing.
/// Nothing on it points to payment (ADR-0042).
final class YouViewController: UITableViewController {
    private unowned let flow: AppFlow
    private var account: Account
    private var avatar: UIImage?
    private let notifications: Notifications
    /// The Notifications row: the list.
    var onNotifications: (() -> Void)?
    /// The Plans row: the map with its sheet on them.
    var onPlans: (() -> Void)?
    /// Take a tour (TourController.request).
    var onTour: (() -> Void)?
    /// The account's tile version as the map last read it: a sync, upload, delete or edit moves
    /// it, so the numbers are read again (YouRefresh).
    var tileVersion: () -> String = { "" }
    /// When the account was last read.
    private var accountReadAtMs: Int64?
    /// When the numbers were last read, and against what.
    private var numbersRead: YouRefresh.Mark?
    /// A page was pushed over this one, or the app left: the next showing is a return.
    private var resumed = false
    private var numbersTask: Task<Void, Never>?
    private var privacyTask: Task<Void, Never>?

    private enum Row { case notifications, settings, profile, plans, privacy, theme, language, tour, web, delete, signOut }
    private var sections: [[Row]] {
        [[.settings, .profile]] + (notifications.offered ? [[.notifications]] : []) + [
            [.plans],
            [.privacy],
            [.theme, .language, .tour],
            [.web],
            [.signOut] + (account.isDemo ? [] : [.delete]),
        ]
    }

    /// The all-time numbers and recent weeks, once read (ProfileStats).
    private var totals: ProfileStats.Totals?
    private var weeks: [Int] = []
    /// How many Private locations, once read.
    private var privateCount: Int?
    /// About four months: as many weeks as fit beside the link on a phone.
    private static let recentWeeks = 16
    /// The tab's title, Android's ScreenTitle.
    private static let titleSize: CGFloat = 30
    /// The web tiles' corners, Android's card radius.
    private static let tileRadius: CGFloat = 20

    init(flow: AppFlow, account: Account, notifications: Notifications) {
        self.notifications = notifications
        self.flow = flow
        self.account = account
        super.init(style: .insetGrouped)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    override func viewDidLoad() {
        super.viewDidLoad()
        tableView.backgroundColor = UIColor(resource: .bg)
        tableView.register(UITableViewCell.self, forCellReuseIdentifier: "row")
        tableView.accessibilityIdentifier = "you"
        // The tab's title over the card, as Android's.
        let title = Controls.label(String(localized: "You"), font: Typeface.serif(Self.titleSize, weight: 500), color: UIColor(resource: .ink))
        title.accessibilityTraits = .header
        tableView.tableHeaderView = wrap(title, top: DesignTokens.Space.s8)
        tableView.tableFooterView = footer()
        // The numbers stack two by two past a text size (statsView).
        registerForTraitChanges([UITraitPreferredContentSizeCategory.self]) { (self: Self, _) in self.tableView.reloadData() }
        loadAvatar()
        // A return to the app while You shows is a return, read as one.
        NotificationCenter.default.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                self.resumed = true
                // Behind another tab, the next showing is the return.
                guard self.viewIfLoaded?.window != nil else { return }
                self.load()
                self.resumed = false
            }
        }
        NotificationCenter.default.addObserver(forName: Notifications.changed, object: notifications, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                if self.drawnBadge != self.notifications.badge { self.tableView.reloadData() }
                // A track that landed while You shows. A failed read waits for the next showing:
                // this hears every read of the notifications.
                guard self.viewIfLoaded?.window != nil, self.numbersRead != nil else { return }
                let now = self.mark()
                if YouRefresh.of(numbers: self.numbersRead, accountAtMs: self.accountReadAtMs, now: now, resumed: false).numbers { self.readNumbers(now) }
            }
        }
        NotificationCenter.default.addObserver(forName: AppFlow.accountChanged, object: nil, queue: .main) { [weak self] note in
            let changed = note.userInfo?["account"] as? Account
            MainActor.assumeIsolated {
                guard let self, let account = changed else { return }
                self.account = account
                // A removed photo goes back to the initials.
                self.avatarView.image = nil
                self.loadAvatar()
                self.tableView.reloadData()
            }
        }
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        load()
        resumed = false
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        resumed = navigationController.map { $0.topViewController !== self } ?? false
    }

    /// The account, which the web can change, and its numbers when they could have changed
    /// (YouRefresh), and the Private locations on every
    /// showing, since the map's editor changes them. A read overtaken by a newer one is dropped.
    private func load() {
        let now = mark()
        let reads = YouRefresh.of(numbers: numbersRead, accountAtMs: accountReadAtMs, now: now, resumed: resumed)
        if reads.account {
            accountReadAtMs = now.atMs
            // A failed read is made again on the next showing.
            flow.refreshAccount { [weak self] read in
                // Not a newer read's mark: only this one's failure is made again.
                if !read, self?.accountReadAtMs == now.atMs { self?.accountReadAtMs = nil }
            }
        }
        if reads.numbers { readNumbers(now) }
        privacyTask?.cancel()
        privacyTask = Task { [weak self, api = flow.api!] in
            let locations = try? await api.privateLocations()
            guard !Task.isCancelled, let self, let locations else { return }
            self.privateCount = locations.count
            self.tableView.reloadData()
        }
    }

    private func mark() -> YouRefresh.Mark {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: account.timezone) ?? .current
        let p = calendar.dateComponents([.year, .month, .day], from: Date())
        let today = String(format: "%04d-%02d-%02d", p.year!, p.month!, p.day!)
        return YouRefresh.Mark(atMs: Int64(Date().timeIntervalSince1970 * 1000), tileVersion: tileVersion(), today: today, notified: notifications.latest ?? "")
    }

    private func readNumbers(_ now: YouRefresh.Mark) {
        numbersRead = now
        numbersTask?.cancel()
        numbersTask = Task { [weak self, api = flow.api!] in
            let days = try? await api.allTrackDays()
            guard !Task.isCancelled, let self else { return }
            // A failed read is made again on the next showing.
            guard let days else { return self.numbersRead = nil }
            self.totals = ProfileStats.totals(days)
            self.weeks = ProfileStats.recentWeeks(days, today: now.today, weeks: Self.recentWeeks)
            self.tableView.reloadData()
        }
    }

    /// The table's width the rows were last laid out for: the numbers, Theme and the tiles stack by it.
    private var rowsWidth: CGFloat = 0

    /// A laid-out row's content width and side margin, which a cell only has once the table has
    /// placed it: the numbers, Theme and the tiles stack by them (RowStacks). Nil until a row
    /// shows, and again when the table's width changes.
    private var rowMetrics: (width: CGFloat, margin: CGFloat)?

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        if tableView.bounds.width != rowsWidth {
            rowsWidth = tableView.bounds.width
            rowMetrics = nil
            tableView.reloadData()
        }
        for view in [tableView.tableHeaderView, tableView.tableFooterView].compactMap({ $0 }) {
            let size = view.systemLayoutSizeFitting(CGSize(width: tableView.bounds.width, height: 0), withHorizontalFittingPriority: .required, verticalFittingPriority: .fittingSizeLevel)
            if abs(view.frame.height - size.height) > 0.5 {
                view.frame.size.height = size.height
                if view === tableView.tableHeaderView { tableView.tableHeaderView = view } else { tableView.tableFooterView = view }
            }
        }
    }

    /// target's rows, scrolled into view for the tour's You steps to point at.
    func revealTour(_ target: TourTarget) {
        let paths = tourPaths(target)
        guard !paths.isEmpty else { return }
        tableView.scrollToRow(at: paths[paths.count / 2], at: .middle, animated: false)
    }

    func tourCells(_ target: TourTarget) -> [UITableViewCell] { tourPaths(target).compactMap(tableView.cellForRow(at:)) }

    /// Take a tour, or Notifications, which the demo doesn't have, Plans and Privacy.
    private func tourPaths(_ target: TourTarget) -> [IndexPath] {
        guard isViewLoaded else { return [] }
        let wanted: [Row] = target == .youTour ? [.tour] : [.notifications, .plans, .privacy]
        return sections.enumerated().flatMap { section, rows in
            rows.enumerated().filter { wanted.contains($0.element) }.map { IndexPath(row: $0.offset, section: section) }
        }
    }

    // MARK: The account and its numbers

    private let avatarView = UIImageView()

    /// The account's half of the card: avatar, name, email and "country · timezone · units".
    private func accountView() -> UIView {
        avatarView.tintColor = UIColor(resource: .inkSecondary)
        // The initials in the accent on its tint, as Android's.
        avatarView.backgroundColor = UIColor(resource: .accent).withAlphaComponent(0.2)
        avatarView.contentMode = .scaleAspectFill
        avatarView.layer.cornerRadius = 28
        avatarView.clipsToBounds = true
        avatarView.isAccessibilityElement = false
        let initials = Controls.label(AccountCard.initials(account.displayName.isEmpty ? account.email : account.displayName),
                                      font: Typeface.sans(DesignTokens.Text.xl, weight: DesignTokens.Weight.semibold), color: UIColor(resource: .accentStrong))
        initials.textAlignment = .center
        initials.isHidden = avatarView.image != nil
        let face = UIView()
        for v in [avatarView, initials] as [UIView] {
            v.translatesAutoresizingMaskIntoConstraints = false
            face.addSubview(v)
            NSLayoutConstraint.activate([v.topAnchor.constraint(equalTo: face.topAnchor), v.bottomAnchor.constraint(equalTo: face.bottomAnchor),
                                         v.leadingAnchor.constraint(equalTo: face.leadingAnchor), v.trailingAnchor.constraint(equalTo: face.trailingAnchor)])
        }
        face.widthAnchor.constraint(equalToConstant: 56).isActive = true
        face.heightAnchor.constraint(equalToConstant: 56).isActive = true
        let name = Controls.label(account.displayName.isEmpty ? account.email : account.displayName,
                                  font: Typeface.serif(DesignTokens.Text.xxl), color: UIColor(resource: .ink))
        // One line, cut at its end, as Android's.
        name.numberOfLines = 1
        name.accessibilityIdentifier = "account"
        var lines: [UIView] = [name]
        if AccountCard.showsEmail(displayName: account.displayName, email: account.email, demo: account.isDemo) { lines.append(Controls.body(account.email)) }
        let country = account.country.isEmpty ? nil : Locale.current.localizedString(forRegionCode: account.country) ?? account.country
        if let text = AccountCard.place(country: country, timezone: account.timezone, unit: PanelFormat(account: account).unit) {
            let place = Controls.label(text, font: Typeface.sans(DesignTokens.Text.sm, relativeTo: .footnote), color: UIColor(resource: .inkSecondary))
            place.numberOfLines = 0
            lines.append(place)
        }
        let text = Controls.column(lines, spacing: DesignTokens.Space.s2)
        let row = UIStackView(arrangedSubviews: [face, text])
        row.spacing = DesignTokens.Space.s16
        row.alignment = .center
        return row
    }

    /// The numbers' half: Tracks, Distance, Active days and Longest streak, the recent weeks
    /// and the link to Track graph & trends.
    private func statsView(width: CGFloat) -> UIView {
        let format = PanelFormat(account: account)
        let captionFont = Typeface.sans(DesignTokens.Text.xs, relativeTo: .caption2)
        // Each number's narrowest unbroken width: its caption's widest word, the caption wrapping
        // between words; the number shrinks to fit (minimumScaleFactor).
        var widths: [Double] = []
        func stat(_ label: String, _ value: String?) -> UIView {
            widths.append(Double(Self.widestWord(label, captionFont)))
            let number = Controls.label(value ?? "—", font: Typeface.sans(DesignTokens.Text.xl, weight: DesignTokens.Weight.semibold, relativeTo: .title3), color: UIColor(resource: .ink))
            number.adjustsFontSizeToFitWidth = true
            number.minimumScaleFactor = 0.6
            number.numberOfLines = 1
            let caption = Controls.label(label, font: captionFont, color: UIColor(resource: .inkSecondary))
            // As many lines as its words need, as Android's: a cap would cut a caption whose every
            // word fits its quarter.
            caption.numberOfLines = 0
            let column = Controls.column([number, caption], spacing: 2)
            column.isAccessibilityElement = true
            column.accessibilityLabel = "\(label), \(value ?? "—")"
            return column
        }
        let t = totals
        func pair(_ first: UIView, _ second: UIView) -> UIStackView {
            let row = UIStackView(arrangedSubviews: [first, second])
            row.alignment = .top
            row.distribution = .fillEqually
            row.spacing = DesignTokens.Space.s8
            return row
        }
        // Four across, or two rows of two when the text is large or a caption's word doesn't fit
        // its quarter, as Android's.
        let numbers = UIStackView(arrangedSubviews: [
            pair(stat(String(localized: "you.tracks", defaultValue: "Tracks", comment: "The You tab's numbers: how many tracks."), t.map { format.count($0.count) }),
                 stat(String(localized: "you.distance", defaultValue: "Distance", comment: "The You tab's numbers: the distance of them all."), t.map { format.totalDistance($0.distanceMeters) })),
            pair(stat(String(localized: "you.activeDays", defaultValue: "Active days", comment: "The You tab's numbers: days with a track."), t.map { format.count($0.activeDays) }),
                 stat(String(localized: "you.longestStreak", defaultValue: "Longest streak", comment: "The You tab's numbers: the most days in a row with a track."), t.map { format.count($0.longestStreakDays) })),
        ])
        numbers.axis = largeText || RowStacks.stacks(widths: widths, gap: DesignTokens.Space.s8, available: width, shares: .equal) ? .vertical : .horizontal
        let stacked = numbers.axis == .vertical
        numbers.distribution = stacked ? .fill : .fillEqually
        numbers.spacing = stacked ? DesignTokens.Space.s12 : DesignTokens.Space.s8
        numbers.accessibilityIdentifier = "youNumbers"
        let link = Controls.label(String(localized: "you.graphLink", defaultValue: "Track graph & trends", comment: "The You tab: the link to the track graph."),
                                  font: Typeface.sans(DesignTokens.Text.md, weight: DesignTokens.Weight.semibold, relativeTo: .body), color: UIColor(resource: .accentStrong))
        // With a ›, as Android's.
        let chevron = UIImageView(image: Controls.icon(UIImage(resource: .chevronRight), size: 16))
        chevron.tintColor = UIColor(resource: .accentStrong)
        chevron.setContentHuggingPriority(.required, for: .horizontal)
        // With large text the row runs out of room: the › and the weeks keep their size, so the
        // words are what gives way, wrapping flush against the › as Android's.
        chevron.setContentCompressionResistancePriority(.required, for: .horizontal)
        link.textAlignment = .right
        let linkRow = UIStackView(arrangedSubviews: [link, chevron])
        linkRow.alignment = .center
        linkRow.spacing = DesignTokens.Space.s4
        let grid = RecentWeeksView(levels: weeks)
        grid.setContentCompressionResistancePriority(.required, for: .horizontal)
        let bottom = UIStackView(arrangedSubviews: [grid, UIView(), linkRow])
        bottom.alignment = .center
        bottom.spacing = DesignTokens.Space.s12
        return Controls.column([numbers, bottom], spacing: DesignTokens.Space.s12)
    }

    /// The version and the commit, how a report names the build.
    private func footer() -> UIView {
        let app = flow.api.app
        let label = Controls.label(String(localized: "Version \(app.version) (\(app.build)), commit \(app.commit)"),
                                   font: Typeface.sans(DesignTokens.Text.sm, relativeTo: .footnote), color: UIColor(resource: .inkSecondary))
        label.textAlignment = .center
        label.accessibilityIdentifier = "build"
        #if DEBUG
        // Whether the dev stack answers, which is how a Debug build shows where it points.
        let server = Controls.label(app.apiBaseURL.absoluteString, font: Typeface.sans(DesignTokens.Text.sm, relativeTo: .footnote), color: UIColor(resource: .inkSecondary))
        server.textAlignment = .center
        server.accessibilityIdentifier = "server"
        Task {
            let status = await ServerCheck.run(app, language: AppLanguage.current)
            server.text = "\(app.apiBaseURL.absoluteString): \(status)"
        }
        return wrap(Controls.column([label, server], spacing: DesignTokens.Space.s4), top: DesignTokens.Space.s8)
        #else
        return wrap(label, top: DesignTokens.Space.s8)
        #endif
    }

    private func wrap(_ content: UIView, top: CGFloat) -> UIView {
        let box = UIView(frame: CGRect(x: 0, y: 0, width: 320, height: 80))
        content.translatesAutoresizingMaskIntoConstraints = false
        box.addSubview(content)
        NSLayoutConstraint.activate([
            content.topAnchor.constraint(equalTo: box.topAnchor, constant: top),
            content.bottomAnchor.constraint(equalTo: box.bottomAnchor, constant: -DesignTokens.Space.s16),
            content.leadingAnchor.constraint(equalTo: box.layoutMarginsGuide.leadingAnchor, constant: DesignTokens.Space.s8),
            content.trailingAnchor.constraint(equalTo: box.layoutMarginsGuide.trailingAnchor, constant: -DesignTokens.Space.s8),
        ])
        return box
    }

    private func loadAvatar() {
        guard !account.avatarURL.isEmpty else { return }
        Task {
            guard let data = try? await flow.api.data(path: account.avatarURL), let image = UIImage(data: data) else { return }
            avatarView.image = image
            tableView.reloadData()
        }
    }

    // MARK: Rows

    override func numberOfSections(in tableView: UITableView) -> Int { sections.count }

    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int { sections[section].count }

    override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        switch sections[section].first {
        case .theme: String(localized: "you.sectionApp", defaultValue: "App", comment: "The You tab: the section for this app's settings.")
        case .web: "HoldMyTrack"
        default: nil
        }
    }

    /// Small bold capitals, spaced, as Android's section labels.
    override func tableView(_ tableView: UITableView, willDisplayHeaderView view: UIView, forSection section: Int) {
        guard let header = view as? UITableViewHeaderFooterView, let title = self.tableView(tableView, titleForHeaderInSection: section) else { return }
        Controls.styleSectionHeader(header, title: title)
    }

    override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let cell = tableView.dequeueReusableCell(withIdentifier: "row", for: indexPath)
        cell.contentView.subviews.filter { $0.tag == Self.customTag }.forEach { $0.removeFromSuperview() }
        cell.contentConfiguration = nil
        cell.accessoryType = .disclosureIndicator
        cell.accessoryView = nil
        cell.accessibilityElements = nil
        cell.accessibilityValue = nil
        cell.selectionStyle = .default
        cell.backgroundColor = UIColor(resource: .surface)
        var config = UIListContentConfiguration.valueCell()
        config.textProperties.font = Typeface.sans(DesignTokens.Text.xl)
        config.imageProperties.tintColor = UIColor(resource: .inkSecondary)
        let row = sections[indexPath.section][indexPath.row]
        switch row {
        case .notifications:
            (config.text, config.image, cell.accessibilityIdentifier) = (String(localized: "notifications.title", defaultValue: "Notifications", comment: "The You tab: the notifications row, and the screen's title."), UIImage(resource: .bell), "youNotifications")
            drawnBadge = notifications.badge
            cell.accessibilityValue = notifications.spokenBadge
            if let badge = notifications.badge { cell.accessoryView = badgeView(badge) }
        case .settings:
            host(accountView(), in: cell)
            cell.accessibilityIdentifier = "youSettings"
            return cell
        case .profile:
            host(statsView(width: rowWidth(cell)), in: cell)
            cell.accessoryType = .none
            cell.accessibilityIdentifier = "youProfile"
            return cell
        case .plans:
            config = UIListContentConfiguration.subtitleCell()
            config.textProperties.font = Typeface.sans(DesignTokens.Text.xl)
            config.secondaryTextProperties.color = UIColor(resource: .inkSecondary)
            (config.text, config.image, cell.accessibilityIdentifier) = (String(localized: "plans.title", defaultValue: "Plans", comment: "Plans: the You tab's row and the screen's title."), UIImage(resource: .route), "youPlans")
            config.secondaryText = String(localized: "you.plansSub", defaultValue: "Routes drawn to follow later", comment: "The You tab's Plans row: what's there.")
            config.imageProperties.tintColor = UIColor(resource: .inkSecondary)
        case .privacy:
            config = UIListContentConfiguration.subtitleCell()
            config.textProperties.font = Typeface.sans(DesignTokens.Text.xl)
            config.secondaryTextProperties.color = UIColor(resource: .inkSecondary)
            (config.text, config.image, cell.accessibilityIdentifier) = (String(localized: "Privacy"), UIImage(resource: .shield), "youPrivacy")
            config.secondaryText = privateCount.flatMap { $0 > 0 ? String(localized: "you.privacyCount", defaultValue: "\($0) private locations · your data", comment: "The You tab's Privacy row: how many Private locations.") : nil }
                ?? String(localized: "you.privacySub", defaultValue: "Private locations and your data", comment: "The You tab's Privacy row: what's there.")
            config.imageProperties.tintColor = UIColor(resource: .inkSecondary)
        case .theme:
            (config.text, config.image, cell.accessibilityIdentifier) = (String(localized: "Theme"), UIImage(resource: .contrast), "youTheme")
            cell.accessoryType = .none
            cell.selectionStyle = .none
            let control = themeControl()
            let fits = !RowStacks.stacks(widths: [Self.labelWidth(config), control.intrinsicContentSize.width], gap: rowMargin,
                                         available: rowWidth(cell), shares: .natural)
            guard largeText || !fits else {
                cell.accessoryView = control
                break
            }
            // Large text, or a language whose labels don't fit beside it: the label over the control,
            // as Android stacks it, so neither squeezes the other.
            config.directionalLayoutMargins = .zero
            let label = UIListContentView(configuration: config)
            host(Controls.column([label, control], spacing: DesignTokens.Space.s8), in: cell)
            // The label and each segment reachable on their own, as beside the label the control is.
            cell.accessibilityElements = [label, control]
            return cell
        case .language:
            (config.text, config.image, cell.accessibilityIdentifier) = (String(localized: "Language"), UIImage(resource: .globe), "youLanguage")
            let value = Locale.current.localizedString(forLanguageCode: AppLanguage.current)?.localizedCapitalized
            config.secondaryText = value
            // Its value beside the label while both fit on one line, under it otherwise, as
            // Android's Language row stacks; the chevron keeps its own room.
            let valueWidth = ((value ?? "") as NSString).size(withAttributes: [.font: config.secondaryTextProperties.font]).width
            let fits = !RowStacks.stacks(widths: [Self.labelWidth(config), valueWidth], gap: rowMargin,
                                         available: rowWidth(cell) - chevronRoom, shares: .natural)
            if largeText || !fits { config.prefersSideBySideTextAndSecondaryText = false }
        case .tour: (config.text, config.image, cell.accessibilityIdentifier) = (String(localized: "you.tour", defaultValue: "Take a tour", comment: "The You tab: start the tour again."), UIImage(resource: .circleHelp), "youTour")
        case .web:
            // Edge to edge, so each tile lines up with the cards above it.
            host(webTiles(width: tableView.bounds.width - tableView.layoutMargins.left - tableView.layoutMargins.right), in: cell, edgeToEdge: true)
            cell.accessoryType = .none
            cell.selectionStyle = .none
            // Each tile its own card on the page, as Android's.
            cell.backgroundColor = .clear
            cell.accessibilityIdentifier = "youWeb"
            return cell
        case .delete:
            (config.text, config.image, cell.accessibilityIdentifier) = (String(localized: "you.delete", defaultValue: "Delete account…", comment: "The You tab: open Delete account."), UIImage(resource: .trash2), "youDelete")
            config.textProperties.color = UIColor(resource: .danger)
            config.imageProperties.tintColor = UIColor(resource: .danger)
            cell.accessoryType = .none
        case .signOut:
            (config.text, config.image, cell.accessibilityIdentifier) = (String(localized: "Sign out"), nil, "signOut")
            cell.accessoryType = .none
        }
        cell.contentConfiguration = config
        return cell
    }

    /// The badge the Notifications row was last drawn with.
    private var drawnBadge: NotificationRules.Badge?

    /// The tab's badge again, beside what it counts, before the row's ›.
    private func badgeView(_ badge: NotificationRules.Badge) -> UIView {
        let count = Controls.label(badge.text.isEmpty ? "!" : badge.text, font: Typeface.sans(DesignTokens.Text.sm, weight: DesignTokens.Weight.semibold, relativeTo: .footnote), color: UIColor(resource: .surface))
        count.textAlignment = .center
        let height = count.intrinsicContentSize.height + DesignTokens.Space.s4
        let pill = UIView(frame: CGRect(x: 0, y: 0, width: max(height, count.intrinsicContentSize.width + DesignTokens.Space.s12), height: height))
        pill.backgroundColor = badge.failed ? UIColor(resource: .danger) : UIColor(resource: .accent)
        pill.layer.cornerRadius = height / 2
        count.frame = pill.bounds
        pill.addSubview(count)
        pill.accessibilityIdentifier = "youNotificationsCount"
        pill.isAccessibilityElement = true
        pill.accessibilityLabel = notifications.spokenBadge
        let chevron = UIImageView(image: Controls.icon(UIImage(resource: .chevronRight), size: 18))
        chevron.tintColor = UIColor(resource: .inkMuted)
        let box = UIView(frame: CGRect(x: 0, y: 0, width: pill.frame.width + DesignTokens.Space.s8 + 18, height: max(height, 18)))
        pill.center.y = box.bounds.midY
        chevron.frame = CGRect(x: pill.frame.maxX + DesignTokens.Space.s8, y: box.bounds.midY - 9, width: 18, height: 18)
        box.addSubview(pill)
        box.addSubview(chevron)
        return box
    }

    private static let customTag = 4242

    /// What a disclosure chevron takes of a row's content width: its glyph, which grows with the
    /// text, and the row's gap before it.
    private var chevronRoom: CGFloat {
        UIFontMetrics(forTextStyle: .body).scaledValue(for: 12, compatibleWith: traitCollection) + rowMargin
    }

    /// A row label's narrowest unbroken width: laid out as the cell lays it, icon and padding
    /// included, holding only its widest word.
    private static func labelWidth(_ config: UIListContentConfiguration) -> CGFloat {
        var widest = config
        widest.text = widestWordText(config.text ?? "", config.textProperties.font)
        widest.secondaryText = nil
        widest.directionalLayoutMargins = .zero
        return UIListContentView(configuration: widest).systemLayoutSizeFitting(
            CGSize(width: UIView.layoutFittingExpandedSize.width, height: 0),
            withHorizontalFittingPriority: .fittingSizeLevel, verticalFittingPriority: .fittingSizeLevel).width
    }

    /// Whether the text is large enough that rows laid out for the default size stack (the shared
    /// largeText rule): You's numbers two by two, Theme's control and Language's value under their
    /// labels, the tiles one above another. These also stack when they don't fit (RowStacks).
    private var largeText: Bool {
        LargeText.isOn(scale: Double(UIFontMetrics(forTextStyle: .body).scaledValue(for: 100, compatibleWith: traitCollection) / 100))
    }

    /// text's widest word in font: the narrowest text that wraps between words can be.
    private static func widestWord(_ text: String, _ font: UIFont) -> CGFloat {
        (widestWordText(text, font) as NSString).size(withAttributes: [.font: font]).width
    }

    private static func widestWordText(_ text: String, _ font: UIFont) -> String {
        text.split(whereSeparator: \.isWhitespace).map(String.init)
            .max { ($0 as NSString).size(withAttributes: [.font: font]).width < ($1 as NSString).size(withAttributes: [.font: font]).width } ?? text
    }

    /// The width a row's content has: the table's, less the inset-grouped section's margins and
    /// the cell's own.
    private func rowWidth(_ cell: UITableViewCell) -> CGFloat {
        if let rowMetrics { return rowMetrics.width }
        // Until a row has shown: the cell, not yet placed, has UIKit's default margins.
        let margins = cell.contentView.directionalLayoutMargins
        return tableView.bounds.width - tableView.layoutMargins.left - tableView.layoutMargins.right - margins.leading - margins.trailing
    }

    /// The gap a row keeps between its content and an accessory: its side margin once laid out.
    private var rowMargin: CGFloat { rowMetrics?.margin ?? DesignTokens.Space.s16 }

    /// A row with no accessory, placed, gives the real content width and margin; when they differ
    /// from what the rows were built with, the rows are built again once with them.
    override func tableView(_ tableView: UITableView, willDisplay cell: UITableViewCell, forRowAt indexPath: IndexPath) {
        guard cell.accessoryType == .none, cell.accessoryView == nil else { return }
        cell.layoutIfNeeded()
        let measured = (width: cell.contentView.layoutMarginsGuide.layoutFrame.width, margin: cell.contentView.directionalLayoutMargins.trailing)
        guard measured.width > 0 else { return }
        if let known = rowMetrics, abs(known.width - measured.width) < 0.5, abs(known.margin - measured.margin) < 0.5 { return }
        rowMetrics = measured
        // After this pass: a reload inside willDisplay would rebuild the cell being shown.
        DispatchQueue.main.async { [weak self] in self?.tableView.reloadData() }
    }

    /// A custom row's content inside its cell's margins, or across the whole cell with none.
    private func host(_ content: UIView, in cell: UITableViewCell, edgeToEdge: Bool = false) {
        content.tag = Self.customTag
        content.translatesAutoresizingMaskIntoConstraints = false
        cell.contentView.addSubview(content)
        NSLayoutConstraint.activate([
            content.topAnchor.constraint(equalTo: cell.contentView.topAnchor, constant: edgeToEdge ? 0 : DesignTokens.Space.s12),
            content.bottomAnchor.constraint(equalTo: cell.contentView.bottomAnchor, constant: edgeToEdge ? 0 : -DesignTokens.Space.s12),
            content.leadingAnchor.constraint(equalTo: edgeToEdge ? cell.contentView.leadingAnchor : cell.contentView.layoutMarginsGuide.leadingAnchor),
            content.trailingAnchor.constraint(equalTo: edgeToEdge ? cell.contentView.trailingAnchor : cell.contentView.layoutMarginsGuide.trailingAnchor),
        ])
    }

    /// Theme inline, as Android's toggle: this phone's choice, applied at once.
    private func themeControl() -> UISegmentedControl {
        let control = UISegmentedControl(items: Theme.allCases.map(\.title))
        control.selectedSegmentIndex = Theme.allCases.firstIndex(of: Theme.current) ?? 0
        control.accessibilityIdentifier = "themeControl"
        control.addAction(UIAction { action in
            guard let control = action.sender as? UISegmentedControl else { return }
            Theme.current = Theme.allCases[control.selectedSegmentIndex]
        }, for: .valueChanged)
        control.sizeToFit()
        return control
    }

    /// About, Help and Contacts side by side, as Android's tiles, stacked when the text is large or
    /// the widest title doesn't fit its third of [width].
    private func webTiles(width: CGFloat) -> UIView {
        func tile(_ title: String, _ icon: ImageResource, id: String, _ run: @escaping () -> Void) -> UIButton {
            var config = UIButton.Configuration.filled()
            config.image = Controls.icon(UIImage(resource: icon), size: 20)
            config.imagePlacement = .top
            config.imagePadding = DesignTokens.Space.s6
            config.title = title
            config.baseForegroundColor = UIColor(resource: .ink)
            config.baseBackgroundColor = UIColor(resource: .surface)
            config.background.cornerRadius = Self.tileRadius
            config.contentInsets = .init(top: DesignTokens.Space.s12, leading: DesignTokens.Space.s8, bottom: DesignTokens.Space.s12, trailing: DesignTokens.Space.s8)
            config.imageColorTransformer = UIConfigurationColorTransformer { _ in UIColor(resource: .inkSecondary) }
            // One line, cut short with "…" where it can't fit, as Android's tiles are.
            config.titleLineBreakMode = .byTruncatingTail
            let button = UIButton(configuration: config, primaryAction: UIAction { _ in run() })
            button.accessibilityIdentifier = id
            return button
        }
        let tiles = [
            tile(String(localized: "About"), .info, id: "youAbout") { [weak self] in
                guard let self else { return }
                self.navigationController?.pushViewController(WebPageViewController(flow: self.flow, page: .about), animated: true)
            },
            tile(String(localized: "Help"), .circleHelp, id: "youHelp") { [weak self] in self?.browse("/help") },
            tile(String(localized: "Contacts"), .mail, id: "youContacts") { [weak self] in self?.browse("/contacts") },
        ]
        let row = UIStackView(arrangedSubviews: tiles)
        // Large text, or a title too wide for its third: one above another, full width and closer
        // together, as Android stacks them, so no word breaks.
        let stacked = largeText || RowStacks.stacks(widths: tiles.map { Double($0.intrinsicContentSize.width) },
                                                    gap: DesignTokens.Space.s8, available: width, shares: .equal)
        row.axis = stacked ? .vertical : .horizontal
        row.distribution = .fillEqually
        row.spacing = stacked ? DesignTokens.Space.s4 : DesignTokens.Space.s8
        return row
    }

    override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        switch sections[indexPath.section][indexPath.row] {
        case .notifications: onNotifications?()
        case .plans: onPlans?()
        case .settings: navigationController?.pushViewController(WebPageViewController(flow: flow, page: .settings), animated: true)
        case .profile: navigationController?.pushViewController(WebPageViewController(flow: flow, page: .profile), animated: true)
        case .privacy: navigationController?.pushViewController(PrivacyViewController(flow: flow, account: account), animated: true)
        // D11: the app's language is iOS's per-app setting, in the system's Settings.
        case .language: UIApplication.shared.open(URL(string: UIApplication.openSettingsURLString)!)
        case .tour: onTour?()
        case .delete: confirmDelete()
        case .signOut: flow.signOut()
        case .theme, .web: break
        }
    }

    /// A page of the site over the app, as Android's browser tab.
    private func browse(_ path: String) {
        present(SFSafariViewController(url: flow.api.app.apiBaseURL.appending(path: String(path.dropFirst()))), animated: true)
    }

    // MARK: Delete account (root docs/SPEC.md FR-1.12)

    /// Android's dialog: what goes, and how to confirm, by typing the account's email. The
    /// server judges the email; a refusal brings the dialog back with why, keeping what was
    /// typed, and without what goes, already read: with all three and the keyboard up, the
    /// dialog outgrows the screen and cuts its buttons off. On success the phone forgets the
    /// account and Sign in says it was deleted. An Apple-linked account's authorization is
    /// revoked by the server.
    private func confirmDelete(error: String? = nil, typed: String = "") {
        let hint = String(localized: "delete.hint", defaultValue: "Deletes your account and everything in it, for good: every track and the files you uploaded, your photos, Trips, Private locations and captured places, and the recordings on this phone that haven't synced. It can't be undone, and backups keep it for up to 8 weeks.",
                          comment: "Delete account: what goes.")
        let confirm = String(localized: "delete.confirm", defaultValue: "You'll be signed out everywhere, and everything in the account will be gone within a few minutes. To confirm, type your email address, \(account.email).",
                             comment: "Delete account: how to confirm, with the account's email.")
        let alert = UIAlertController(title: String(localized: "delete.title", defaultValue: "Delete account", comment: "Delete account: the dialog's title."),
                                      message: (error.map { [$0, confirm] } ?? [hint, confirm]).joined(separator: "\n\n"), preferredStyle: .alert)
        alert.addTextField { field in
            field.placeholder = String(localized: "delete.email", defaultValue: "Email address", comment: "Delete account: the email field.")
            field.keyboardType = .emailAddress
            field.autocapitalizationType = .none
            field.autocorrectionType = .no
            field.accessibilityIdentifier = "deleteEmail"
            field.text = typed
        }
        alert.addAction(UIAlertAction(title: String(localized: "Cancel"), style: .cancel))
        let deleteAction = UIAlertAction(title: String(localized: "delete.submit", defaultValue: "Delete", comment: "Delete account: the button."), style: .destructive) { [weak self, weak alert] _ in
            guard let self else { return }
            let typed = alert?.textFields?.first?.text ?? ""
            Task {
                do {
                    try await self.flow.api.deleteAccount(email: typed)
                    self.flow.accountDeleted()
                } catch {
                    self.confirmDelete(error: (error as? APIError)?.serverMessage ?? String(localized: "The account couldn't be deleted. Try again."), typed: typed)
                }
            }
        }
        alert.addAction(deleteAction)
        present(alert, animated: true)
    }
}