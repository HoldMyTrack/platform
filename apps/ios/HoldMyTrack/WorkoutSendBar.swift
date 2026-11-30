import HoldMyTrackCore
import UIKit

/// The Sync head's bar for Apple Health's workouts (apps/ios/docs/ROADMAP.md 7c.3), as Android's
/// over its Health Connect sessions: how many are ticked of how many with their distance, or how
/// far a send got, and Add ticked. Select all sits beside the type chips (SyncPanel). Only ticked rows are sent (ADR-0039).
@MainActor
final class WorkoutSendBar: UIStackView {
    var onAdd: (() -> Void)?

    private let line = Controls.body()
    private let add = Controls.primaryButton(String(localized: "sync.addTicked", defaultValue: "Add ticked", comment: "Sync: send the ticked workouts."), id: "syncAdd")

    init() {
        super.init(frame: .zero)
        alignment = .center
        spacing = DesignTokens.Space.s8
        line.numberOfLines = 0
        line.accessibilityIdentifier = "syncTicked"
        line.accessibilityTraits.insert(.updatesFrequently)
        add.setContentHuggingPriority(.required, for: .horizontal)
        addArrangedSubview(line)
        addArrangedSubview(add)
        add.addAction(UIAction { [weak self] _ in self?.onAdd?() }, for: .primaryActionTriggered)
    }

    @available(*, unavailable)
    required init(coder: NSCoder) { fatalError("init(coder:) is not used") }

    /// ticked of tickable, meters theirs; doubled of them cover the same time as another ticked;
    /// progress while a send runs.
    func show(ticked: Int, tickable: Int, meters: String, doubled: Int, progress: (sent: Int, of: Int)?) {
        if let progress {
            line.text = String(localized: "sync.progress", defaultValue: "Sent \(progress.sent) of \(progress.of)…", comment: "Sync: how far a send of ticked workouts got.")
        } else if doubled > 0 {
            line.text = String(localized: "sync.tickedSimilar", defaultValue: "Ticked: \(ticked) of \(tickable) · similar: \(doubled)",
                               comment: "Sync: how many workouts are ticked, of how many, and how many of them cover the same time as another ticked one.")
        } else {
            line.text = String(localized: "sync.ticked", defaultValue: "Ticked: \(ticked) of \(tickable) · \(meters)",
                               comment: "Sync: how many workouts are ticked, of how many, and their distance.")
        }
        add.isEnabled = ticked > 0 && progress == nil
    }
}
