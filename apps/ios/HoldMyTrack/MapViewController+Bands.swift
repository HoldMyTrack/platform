import HoldMyTrackCore
import UIKit

/// The focused track's pace bands (root docs/SPEC.md FR-4.6): its metrics fetched when the
/// focus moves, again after its reprocess lands, and dropped when it clears; drawn by the layers
/// document's `route-bands` group while its track is drawn (PaceBands.drawn), with the legend in
/// Info.
extension MapViewController {
    /// The focus moved, or with refetch a reprocess landed. Binds what's drawn into the state;
    /// the caller renders.
    func updateBands(refetch: Bool = false) {
        let focused = session.panel.focused
        if focused != bands.metrics?.trackID || refetch {
            if !refetch { bands.metrics = nil }
            bands.task?.cancel()
            bands.task = focused.map { id in
                Task { [weak self] in
                    let metrics = try? await self?.flow.api.trackMetrics(id)
                    guard let self, !Task.isCancelled, self.session.panel.focused == id else { return }
                    self.bands.metrics = metrics
                    self.drawBands()
                    self.render()
                }
            }
        }
        drawBands()
    }

    private func drawBands() {
        // The Route tab's overlay stands in for the track and its bands while it shows.
        let drawn = routeEdit.shape == nil && MapChrome.tracksBold(panelTab) ? PaceBands.drawn(bands.metrics, focused: session.panel.focused, mapHidden: mapHidden) : nil
        state.geojson[PaceBands.group] = PaceBands.features(drawn)
        tracksPanel.setBands(drawn == nil ? nil : pair.map { PaceBands.colors($0.layers) }, count: drawn?.bands.count ?? 0)
    }
}

/// The metrics last fetched for the focused track, and the fetch under way.
struct BandsState {
    var metrics: RouteMetrics?
    var task: Task<Void, Never>?
}
