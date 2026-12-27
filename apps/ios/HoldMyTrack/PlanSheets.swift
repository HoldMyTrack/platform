import HoldMyTrackCore
import UIKit

/// Edit plan (apps/docs/SPEC.md FR-2.15): its name and its type; its route changes on the web alone.
/// Save writes only what changed (PlanRules.edit); a refusal keeps the sheet open with the reason
/// and what was typed.
final class PlanFormViewController: UIViewController, UITextFieldDelegate {
    private let api: APIClient
    private let plan: Plan
    private let onSaved: (Plan) -> Void
    private let name = Controls.field(String(localized: "Name"), id: "planName")
    private let typeButton = Controls.secondaryButton("", id: "planType")
    private let error = Controls.error(id: "planError")
    private var type: String
    private var counts: [(type: String, count: Int)] = []
    /// The Type picker while open, which the account's types reach if they arrive after it.
    private weak var picker: TypePickerViewController?
    private var saving = false

    static func present(over presenter: UIViewController, api: APIClient, plan: Plan, onSaved: @escaping (Plan) -> Void) {
        let nav = UINavigationController(rootViewController: PlanFormViewController(api: api, plan: plan, onSaved: onSaved))
        nav.sheetPresentationController?.detents = [.medium(), .large()]
        nav.sheetPresentationController?.prefersGrabberVisible = true
        presenter.present(nav, animated: true)
    }

    private init(api: APIClient, plan: Plan, onSaved: @escaping (Plan) -> Void) {
        self.api = api
        self.plan = plan
        self.onSaved = onSaved
        type = plan.trackType
        super.init(nibName: nil, bundle: nil)
        title = String(localized: "plans.editTitle", defaultValue: "Edit plan", comment: "Plans: the Edit sheet's title.")
        name.text = plan.name
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    override func viewDidLoad() {
        super.viewDidLoad()
        navigationItem.leftBarButtonItem = UIBarButtonItem(systemItem: .cancel, primaryAction: UIAction { [weak self] _ in self?.dismiss(animated: true) })
        navigationItem.rightBarButtonItem = UIBarButtonItem(title: String(localized: "Save"), primaryAction: UIAction { [weak self] _ in self?.save() })
        navigationItem.rightBarButtonItem?.style = .done
        navigationItem.rightBarButtonItem?.accessibilityIdentifier = "planSave"
        name.autocapitalizationType = .sentences
        name.returnKeyType = .done
        name.delegate = self
        name.accessibilityLabel = String(localized: "Name")
        name.addAction(UIAction { [weak self] _ in self?.render() }, for: .editingChanged)
        typeButton.contentHorizontalAlignment = .leading
        typeButton.addAction(UIAction { [weak self] _ in self?.pickType() }, for: .primaryActionTriggered)
        _ = TripSheets.stack([Controls.body(String(localized: "Name")), name, Controls.body(String(localized: "Type")), typeButton, error], in: self)
        render()
        Task { [weak self, api] in
            guard let read = try? await api.typeCounts() else { return }
            TrackTypes.shared.merge(read.types)
            guard let self else { return }
            self.counts = read.counts
            self.render()
            self.picker?.replace(options: self.options())
        }
    }

    private func options() -> [TypeSearch.Option] {
        TypeSearch.options(current: type, known: TypeSearch.recordingKnown(server: counts, local: []), label: TrackTypes.shared.label)
    }

    private func pickType() {
        let format = { (n: Int) in NumberFormatter.localizedString(from: NSNumber(value: n), number: .decimal) }
        picker = TypePickerViewController.present(over: self, options: options(), current: type, format: format) { [weak self] value in
            self?.type = value
            self?.render()
        }
    }

    private var edited: PlanRules.Edit? { PlanRules.edit(name: plan.name, trackType: plan.trackType, typedName: name.text ?? "", pickedType: type) }

    private func render() {
        typeButton.configuration?.title = TrackTypes.shared.label(type)
        typeButton.accessibilityLabel = "\(String(localized: "Type")), \(TrackTypes.shared.label(type))"
        navigationItem.rightBarButtonItem?.title = saving ? String(localized: "Saving…") : String(localized: "Save")
        navigationItem.rightBarButtonItem?.isEnabled = !saving && edited != nil
        navigationItem.leftBarButtonItem?.isEnabled = !saving
        isModalInPresentation = saving
        name.isEnabled = !saving
        typeButton.isEnabled = !saving
    }

    private func save() {
        guard !saving, let edit = edited else { return }
        guard !edit.isEmpty else { return dismiss(animated: true) }
        saving = true
        error.isHidden = true
        render()
        Task {
            do {
                let saved = try await api.updatePlan(plan.id, edit)
                dismiss(animated: true)
                onSaved(saved)
            } catch {
                saving = false
                render()
                let reason = TripsPanel.message(error, String(localized: "plans.saveFailed", defaultValue: "The plan couldn't be saved. Check your connection and try again.", comment: "Plans: Edit's save failed with no word from the server."))
                self.error.text = reason
                self.error.isHidden = false
                UIAccessibility.post(notification: .announcement, argument: reason)
            }
        }
    }

    func textFieldShouldReturn(_ textField: UITextField) -> Bool {
        save()
        return false
    }

    /// Up to a Trip name's limit, which the server's maxPlanNameLen (httpapi/plans.go) equals.
    func textField(_ textField: UITextField, shouldChangeCharactersIn range: NSRange, replacementString string: String) -> Bool {
        guard let clipped = TripSheets.clip(textField.text ?? "", range, string, limit: TripForms.nameLimit) else { return true }
        textField.text = clipped.text
        if let caret = textField.position(from: textField.beginningOfDocument, offset: clipped.caret) {
            textField.selectedTextRange = textField.textRange(from: caret, to: caret)
        }
        render()
        return false
    }
}

/// A plan's Open in…: directions to its start, apps that follow its route, handed a GPX, then maps that only take a few of
/// its points and find their own way through them.
final class OpenPlanViewController: UITableViewController {
    private enum Row { case startGoogle, startApple, gpx, google, apple }
    private static let sections: [[Row]] = [[.startGoogle, .startApple], [.gpx], [.google, .apple]]

    private let plan: Plan
    private let onGPX: () -> Void

    static func present(over presenter: UIViewController, plan: Plan, onGPX: @escaping () -> Void) {
        let nav = UINavigationController(rootViewController: OpenPlanViewController(plan: plan, onGPX: onGPX))
        nav.sheetPresentationController?.detents = [.medium(), .large()]
        nav.sheetPresentationController?.prefersGrabberVisible = true
        presenter.present(nav, animated: true)
    }

    private init(plan: Plan, onGPX: @escaping () -> Void) {
        self.plan = plan
        self.onGPX = onGPX
        super.init(style: .insetGrouped)
        title = String(localized: "plans.openTitle", defaultValue: "Open \(plan.name) in…", comment: "Plans: the Open in… sheet's title.")
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    override func viewDidLoad() {
        super.viewDidLoad()
        tableView.backgroundColor = UIColor(resource: .bg)
        tableView.accessibilityIdentifier = "openPlan"
        navigationItem.leftBarButtonItem = UIBarButtonItem(systemItem: .cancel, primaryAction: UIAction { [weak self] _ in self?.dismiss(animated: true) })
    }

    override func numberOfSections(in tableView: UITableView) -> Int { Self.sections.count }
    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int { Self.sections[section].count }

    override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        switch section {
        case 0: String(localized: "plans.openStart", defaultValue: "Directions to the start", comment: "Plans, Open in…: over the maps that lead to where the plan starts.")
        case 1: String(localized: "plans.openFollows", defaultValue: "Follows your route", comment: "Plans, Open in…: over the apps that keep to the plan's route.")
        default: String(localized: "plans.openDirections", defaultValue: "Directions along the route, approximately", comment: "Plans, Open in…: over the maps that find their own way.")
        }
    }

    private static let throughPoints = String(localized: "plans.openThrough", defaultValue: "Its own route through your start, your end and a few points between", comment: "Plans, Open in…: what a maps app does with the plan.")

    override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let cell = UITableViewCell(style: .default, reuseIdentifier: nil)
        var config = UIListContentConfiguration.subtitleCell()
        switch Self.sections[indexPath.section][indexPath.row] {
        case .startGoogle:
            config.text = "Google Maps"
            cell.accessibilityIdentifier = "openPlanStartGoogle"
        case .startApple:
            config.text = "Apple Maps"
            cell.accessibilityIdentifier = "openPlanStartApple"
        case .gpx:
            config.text = String(localized: "plans.openGPX", defaultValue: "Share as GPX…", comment: "Plans, Open in…: the plan's file, to the share sheet.")
            config.secondaryText = String(localized: "plans.openGPXSub", defaultValue: "OsmAnd, Organic Maps, Komoot, Garmin Connect, Wahoo and other apps that open a route file", comment: "Plans, Open in…: which apps take the file.")
            cell.accessibilityIdentifier = "openPlanGPX"
        case .google:
            config.text = "Google Maps"
            config.secondaryText = Self.throughPoints
            cell.accessibilityIdentifier = "openPlanGoogle"
        case .apple:
            config.text = "Apple Maps"
            config.secondaryText = Self.appleTakesStops ? Self.throughPoints
                : String(localized: "plans.openEnds", defaultValue: "Its own route from your start to your end", comment: "Plans, Open in…: what Apple Maps does with the plan before iOS 18.4.")
            cell.accessibilityIdentifier = "openPlanApple"
        }
        config.textProperties.font = Typeface.sans(DesignTokens.Text.xl)
        config.textProperties.color = UIColor(resource: .ink)
        config.secondaryTextProperties.color = UIColor(resource: .inkSecondary)
        cell.contentConfiguration = config
        cell.accessibilityTraits = .button
        return cell
    }

    /// Apple Maps' links take stops from iOS 18.4 (PlanRules.appleURL), and its newer form of link.
    private static var appleTakesStops: Bool {
        if #available(iOS 18.4, *) { true } else { false }
    }

    override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        let points = PlanRules.waypoints(plan.route), mode = PlanRules.travelMode(TrackTypes.shared.kind(plan.trackType))
        let link: String? = switch Self.sections[indexPath.section][indexPath.row] {
        case .startGoogle: PlanRules.startGoogleURL(plan.route)
        case .startApple: PlanRules.startAppleURL(plan.route, unified: Self.appleTakesStops)
        case .gpx: nil
        case .google: PlanRules.googleURL(points, mode: mode)
        case .apple: PlanRules.appleURL(points, mode: mode, stops: Self.appleTakesStops)
        }
        dismiss(animated: true) { [onGPX] in
            if let link { URL(string: link).map { UIApplication.shared.open($0) } } else { onGPX() }
        }
    }
}
