import HoldMyTrackCore
import MapLibre
import UIKit

/// Plans on the map (apps/docs/SPEC.md FR-2.15): all of them on the Plans tab, opened from You, and
/// the pinned one on the Tracks tab, drawn by the layers document's `plans` group (PlanLines).
extension MapViewController {
    func buildPlans() {
        plansPanel = PlansPanel(demo: account.isDemo)
        plansPanel.onEvent = { [weak self] in self?.handle($0) }
        plans.onChange = { [weak self] in
            guard let self else { return }
            self.bindPlans()
            self.render()
            self.renderPlans()
        }
        plans.restore()
    }

    /// What the tab showing draws, into the state; the caller renders.
    func bindPlans() {
        let all = plans.plans ?? []
        let shown = Set(PlanRules.shown(tab: panelTab, plans: all.map(\.id), pinned: plans.pinnedID))
        let drawn = all.filter { shown.contains($0.id) }
        if drawn != plansDrawn {
            plansDrawn = drawn
            state.geojson[PlanLines.group] = PlanLines.features(drawn)
        }
        state.vars[PlanLines.focusedVar] = (panelTab == .plans ? plans.focusedID : nil).map { .string($0) } ?? .null
    }

    func renderPlans() {
        plansPanel.render(plans, format: format)
        sheet.setNeedsLayout()
    }

    /// The map is back: the web may have changed or deleted the plans on it.
    func refreshPlans() {
        if panelTab == .plans || plans.pinnedID != nil { plans.refresh() }
    }

    /// A tap at point, over track: focuses the plan under it, if the tap is the plan's
    /// (PlanRules.tapped). The pinned one on Tracks opens Plans, which goes back to the map.
    func tapPlan(at point: CGPoint, track: String?) -> Bool {
        let r = TrackTap.radius
        let rect = CGRect(x: point.x - r, y: point.y - r, width: 2 * r, height: 2 * r)
        let under = mapView.visibleFeatures(in: rect, styleLayerIdentifiers: [PlanLines.lineID])
            .lazy.compactMap { $0.attribute(forKey: "id") as? String }.first
        guard let id = PlanRules.tapped(tab: panelTab, track: track, plan: under), let plan = plans.plan(id) else { return false }
        if panelTab != .plans {
            onOpenPlans?()
            if panelTab != .plans { show(.plans) }
        }
        focusPlan(plan)
        plansPanel.scrollTo(id)
        return true
    }

    private func focusPlan(_ plan: Plan) {
        plans.focus(plan.id)
        if let box = PlanRules.box(plan.route) { fit(box, animated: true) }
    }

    private func handle(_ event: PlansPanel.Event) {
        switch event {
        case .back: onLeavePlans?()
        case .tapRow(let id):
            guard let plan = plans.plan(id) else { return }
            // Before the camera, which frames the plan above where the sheet comes to rest.
            sheet.setDetent(SheetRules.afterRowTap(sheet.detent), animated: true)
            focusPlan(plan)
        case .pin(let id): plans.togglePin(id)
        case .open(let id): if let plan = plans.plan(id) { openPlanIn(plan) }
        case .edit(let id): if let plan = plans.plan(id) { editPlan(plan) }
        case .delete(let id): if let plan = plans.plan(id) { confirmDeletePlan(plan) }
        }
    }

    private func openPlanIn(_ plan: Plan) {
        OpenPlanViewController.present(over: self, plan: plan) { [weak self] in
            guard let self else { return }
            self.downloads.start(plan: plan.id, from: self) { [weak self] in self?.say($0) }
        }
    }

    private func editPlan(_ plan: Plan) {
        PlanFormViewController.present(over: self, api: flow.api, plan: plan) { [weak self] in self?.plans.saved($0) }
    }

    private func confirmDeletePlan(_ plan: Plan) {
        TripDialogs.confirm(over: view, title: String(localized: "plans.deleteTitle", defaultValue: "Delete this plan?", comment: "Plans: Delete's confirmation title."),
                            message: String(localized: "plans.deleteMessage", defaultValue: "“\(plan.name)” will be permanently deleted. This can't be undone.", comment: "Plans: Delete's confirmation."),
                            action: String(localized: "Delete")) { [weak self] in
            guard let self else { return nil }
            do {
                try await self.flow.api.deletePlan(plan.id)
                self.plans.deleted(plan.id)
                return nil
            } catch {
                return TripsPanel.message(error, String(localized: "The server couldn't be reached."))
            }
        }
    }
}
