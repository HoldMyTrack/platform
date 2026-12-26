import HoldMyTrackCore
import SafariServices
import UIKit

/// Apple Health access (apps/ios/docs/ROADMAP.md 7c.1), Health Connect access's counterpart on
/// Android: what is read and why, with the privacy policy, the account's switch, off until turned
/// on here (HealthSource), and where access stands. Turning it on shows Health's sheet at once.
/// HealthKit never says whether reading was refused, so once the sheet was answered the screen says
/// where access is changed. An account that can't sync gets the reason in place of the switch. A
/// sheet over the map or Sync, read again each time it shows, since access changes in the Health app.
final class HealthAccessViewController: UIViewController {
    private let api: APIClient
    private let account: Account
    private let store: RecordingStore
    private var onClose: (() -> Void)?

    private let accountNotice = Controls.body()
    private let toggle = UISwitch()
    private let statusDot = UIView()
    private let statusTitle = Controls.label("", font: Typeface.sans(DesignTokens.Text.lg, weight: DesignTokens.Weight.semibold, relativeTo: .body), color: UIColor(resource: .ink))
    private let status = Controls.body()
    private let hint = Controls.body()
    private let primary = Controls.secondaryButton("", id: "healthPrimary")
    /// Where access stands, gone with the switch for an account that can't sync.
    private var state = UIStackView()
    private var card = UIStackView()
    private var key: String { AccountKey.of(email: account.email, isDemo: account.isDemo) }

    init(api: APIClient, account: Account, store: RecordingStore) {
        self.api = api
        self.account = account
        self.store = store
        super.init(nibName: nil, bundle: nil)
        title = Self.screenTitle
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    static let screenTitle = String(localized: "health.access", defaultValue: "Apple Health access", comment: "Sync: the screen where Apple Health is switched on, and the link to it.")

    /// The screen as a sheet over the map or Sync, closed by Close or a swipe; onClose reads Sync again.
    static func sheet(api: APIClient, account: Account, store: RecordingStore, onClose: @escaping () -> Void) -> UINavigationController {
        let screen = HealthAccessViewController(api: api, account: account, store: store)
        screen.onClose = onClose
        let close = UIBarButtonItem(systemItem: .close, primaryAction: UIAction { [weak screen] _ in screen?.dismiss(animated: true) })
        close.accessibilityIdentifier = "healthClose"
        screen.navigationItem.leftBarButtonItem = close
        let nav = UINavigationController(rootViewController: screen)
        nav.modalPresentationStyle = .pageSheet
        nav.sheetPresentationController?.detents = [.medium(), .large()]
        nav.sheetPresentationController?.prefersGrabberVisible = true
        return nav
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = UIColor(resource: .bg)
        view.accessibilityIdentifier = "healthAccess"
        accountNotice.numberOfLines = 0
        accountNotice.accessibilityIdentifier = "healthAccountNotice"

        let name = Controls.label(String(localized: "health.name", defaultValue: "Apple Health", comment: "The Health app's name, as a source of workouts."),
                                  font: Typeface.sans(DesignTokens.Text.xl, weight: DesignTokens.Weight.semibold, relativeTo: .headline), color: UIColor(resource: .ink))
        toggle.accessibilityIdentifier = "healthSwitch"
        toggle.accessibilityLabel = String(localized: "health.name")
        toggle.addAction(UIAction { [weak self] _ in self?.switched() }, for: .valueChanged)
        let head = UIStackView(arrangedSubviews: [name, UIView(), toggle])
        head.alignment = .center
        head.spacing = DesignTokens.Space.s4

        statusDot.layer.cornerRadius = 5
        statusDot.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([statusDot.widthAnchor.constraint(equalToConstant: 10), statusDot.heightAnchor.constraint(equalToConstant: 10)])
        let titleRow = UIStackView(arrangedSubviews: [statusDot, statusTitle])
        titleRow.alignment = .center
        titleRow.spacing = DesignTokens.Space.s8
        statusTitle.accessibilityIdentifier = "healthStatusTitle"
        status.numberOfLines = 0
        status.accessibilityIdentifier = "healthStatus"
        let rationale = Controls.body(String(localized: "health.rationale", defaultValue: "HoldMyTrack reads your workouts and their GPS routes from Apple Health and lists them under + in Library, where you choose which to add to your map. It reads nothing else — no heart rate, no weight, no sleep — and it never writes anything back. Workouts recorded indoors have no route, so they are skipped.",
                                             comment: "Apple Health access: what is read and why."))
        rationale.accessibilityIdentifier = "healthRationale"
        let policy = Controls.textButton(String(localized: "Privacy policy"), id: "healthPolicy")
        policy.configuration?.contentInsets.leading = 0
        policy.contentHorizontalAlignment = .leading
        policy.accessibilityTraits = .link
        policy.addAction(UIAction { [weak self] _ in self?.showPolicy() }, for: .primaryActionTriggered)
        hint.numberOfLines = 0
        hint.accessibilityIdentifier = "healthHint"
        primary.addAction(UIAction { [weak self] _ in self?.primaryTapped() }, for: .primaryActionTriggered)

        state = Controls.column([titleRow, status, hint, primary], spacing: DesignTokens.Space.s8)
        card = Controls.column([head, state, rationale, policy], spacing: DesignTokens.Space.s8)
        card.isLayoutMarginsRelativeArrangement = true
        card.directionalLayoutMargins = .init(top: DesignTokens.Space.s12, leading: DesignTokens.Space.s16, bottom: DesignTokens.Space.s16, trailing: DesignTokens.Space.s16)
        card.backgroundColor = UIColor(resource: .surface)
        card.layer.cornerRadius = 12
        card.layer.borderWidth = 1
        card.layer.borderColor = UIColor(resource: .border).cgColor
        Controls.host(Controls.column([accountNotice, card]), in: self)
        registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (self: Self, _) in
            self.card.layer.borderColor = UIColor(resource: .border).cgColor
        }
    }

    /// Back from the Health app, where access is changed, while the screen shows.
    private var activeObserver: NSObjectProtocol?

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        refresh()
        activeObserver = NotificationCenter.default.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.refresh() }
        }
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        if let activeObserver { NotificationCenter.default.removeObserver(activeObserver) }
        activeObserver = nil
    }

    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        if navigationController?.isBeingDismissed == true { onClose?() }
    }

    private var readiness: HealthAccess.Readiness = .off
    /// Counts reads of where things stand, so one that finishes after a later one is dropped.
    private var generation = 0

    /// Where things stand, read again: access may have changed in the Health app.
    private func refresh() {
        generation += 1
        let mine = generation
        Task {
            let readiness = await HealthKitAccess.readiness(store.healthSource(account: key))
            guard mine == generation else { return }
            self.readiness = readiness
            render()
        }
    }

    /// Switched on, Health's sheet shows at once when it hasn't been answered; switched off,
    /// nothing is read and what was read is forgotten. Health's own access is left alone.
    private func switched() {
        let source = store.healthSource(account: key).switched(toggle.isOn)
        store.setHealthSource(source, account: key)
        if !source.on { store.forgetHealthRead(account: key) }
        // A read started before the flip answers for the old switch.
        generation += 1
        Task {
            if source.on, !(await HealthKitAccess.asked()) { await HealthKitAccess.request() }
            refresh()
        }
    }

    private func primaryTapped() {
        switch readiness {
        case .notAsked: Task { await HealthKitAccess.request(); refresh() }
        case .asked: HealthKitAccess.openHealth()
        case .off, .unavailable: break
        }
    }

    /// Why an account can't sync from Apple Health, here in place of the switch and on Sync.
    static func reason(_ block: HealthAccess.Block) -> String {
        switch block {
        case .demo: String(localized: "health.demo", defaultValue: "Syncing from Apple Health needs an account of your own.", comment: "Apple Health access and Sync, for the demo account.")
        case .unverified: String(localized: "health.unverified", defaultValue: "Syncing from Apple Health needs a confirmed email address.",
                                 comment: "Apple Health access and Sync, for an account whose email isn't confirmed.")
        }
    }

    private func render() {
        let block = HealthAccess.block(isDemo: account.isDemo, emailVerified: account.emailVerified)
        accountNotice.isHidden = block == nil
        accountNotice.text = block.map(Self.reason)
        toggle.isHidden = block != nil
        state.isHidden = block != nil
        toggle.isEnabled = readiness != .unavailable
        toggle.isOn = readiness == .notAsked || readiness == .asked
        hint.isHidden = true
        primary.isHidden = true
        let dot: UIColor
        switch readiness {
        case .unavailable:
            statusTitle.text = String(localized: "health.unavailable", defaultValue: "Not available", comment: "Apple Health access: no Health on this device.")
            status.text = String(localized: "health.unavailableStatus", defaultValue: "Apple Health isn't available on this device, so there is nothing to sync from.",
                                 comment: "Apple Health access: no Health on this device.")
            dot = UIColor(resource: .inkFaint)
        case .off:
            statusTitle.text = String(localized: "health.off", defaultValue: "Off", comment: "Apple Health access: the switch is off.")
            status.text = String(localized: "health.offStatus", defaultValue: "Nothing is read from Apple Health until you turn it on.", comment: "Apple Health access: what off means.")
            dot = UIColor(resource: .inkFaint)
        case .notAsked:
            statusTitle.text = String(localized: "health.setup", defaultValue: "One more step", comment: "Apple Health access: Health's sheet hasn't been answered.")
            status.text = String(localized: "health.notAsked", defaultValue: "HoldMyTrack can't read your workouts yet.", comment: "Apple Health access: Health's sheet hasn't been answered.")
            primary.configuration?.title = String(localized: "health.allow", defaultValue: "Allow Apple Health access", comment: "Apple Health access: the button that shows Health's sheet.")
            primary.isHidden = false
            dot = UIColor(resource: .accent)
        case .asked:
            statusTitle.text = String(localized: "health.ready", defaultValue: "Ready to read", comment: "Apple Health access: Health's sheet was answered.")
            status.text = String(localized: "health.listed", defaultValue: "HoldMyTrack can read its workouts and their routes.", comment: "Apple Health access: what can be read once Health's sheet was answered.")
            hint.text = String(localized: "health.where", defaultValue: "Apple Health doesn't tell apps what you allowed. To check, in the Health app tap your picture, then Apps, then HoldMyTrack: Workouts and Workout Routes should be on, sharing all recorded data.",
                               comment: "Apple Health access: where to check access, since Health never says whether reading was refused.")
            hint.isHidden = false
            primary.configuration?.title = String(localized: "health.open", defaultValue: "Open Health", comment: "Apple Health access: the button that opens the Health app.")
            primary.isHidden = false
            dot = UIColor(resource: .success)
        }
        statusDot.backgroundColor = dot
    }

    private func showPolicy() {
        present(SFSafariViewController(url: api.app.apiBaseURL.appending(path: "privacy")), animated: true)
    }
}
