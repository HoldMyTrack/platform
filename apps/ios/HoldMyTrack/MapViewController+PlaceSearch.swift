import HoldMyTrackCore
import MapLibre
import UIKit

/// The map's place search (apps/docs/SPEC.md FR-2.14, root docs/IMPLEMENTATION.md §4.37): the
/// button first in the top row opens it; a search asks on the keyboard's Search key only; a place
/// picked flies the map there as a move of the user's own, so the list follows it, and is pinned
/// through the layers document's `searched-place` group while the field still says the search it
/// was picked from. The decisions are HoldMyTrackCore's PlaceSearch.
extension MapViewController {
    func setUpPlaceSearch() {
        search.button.addAction(UIAction { [weak self] _ in self?.openPlaceSearch() }, for: .primaryActionTriggered)
        let panel = search.panel
        panel.onText = { [weak self] text in self?.placeSearchTextChanged(text) }
        panel.onSubmit = { [weak self] in self?.submitPlaceSearch() }
        panel.onPick = { [weak self] place in self?.pickPlace(place) }
        panel.onDismiss = { [weak self] in self?.closePlaceSearch() }
        panel.cancel.addAction(UIAction { [weak self] _ in self?.cancelPlaceSearch() }, for: .primaryActionTriggered)
    }

    var placeSearchOpen: Bool { search.panel.superview != nil }

    func openPlaceSearch() {
        guard !placeSearchOpen else { return }
        dismissMenus()
        let panel = search.panel
        panel.frame = view.bounds
        panel.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(panel)
        // The row and the rail stay put underneath, out of sight.
        chromeColumn.alpha = 0
        renderPlaceSearch()
        panel.field.becomeFirstResponder()
    }

    /// The search out of sight, its text, answer and pin kept. VoiceOver goes back to the button,
    /// unless something else took the user elsewhere.
    func closePlaceSearch(returnsFocus: Bool = true) {
        guard placeSearchOpen else { return }
        search.panel.field.resignFirstResponder()
        search.panel.removeFromSuperview()
        chromeColumn.alpha = exportOpen ? 0 : 1
        if returnsFocus { UIAccessibility.post(notification: .screenChanged, argument: search.button) }
    }

    /// Cancel: the search ends, its pin with it.
    func cancelPlaceSearch() {
        clearPlaceSearch()
        closePlaceSearch()
    }

    /// Empties the search and takes the pin away; also when an editor takes the top row's place.
    func clearPlaceSearch() {
        search.task?.cancel()
        search.task = nil
        search.asked = nil
        search.answer = nil
        search.panel.field.text = ""
        unpinPlace()
        renderPlaceSearch()
    }

    private func placeSearchTextChanged(_ text: String) {
        if search.pinnedFor != nil && !PlaceSearch.keepsPin(pickedFor: search.pinnedFor, text: text) { unpinPlace() }
        if PlaceSearch.searchText(text).isEmpty {
            search.task?.cancel()
            search.task = nil
            search.asked = nil
            search.answer = nil
        }
        renderPlaceSearch()
    }

    private func submitPlaceSearch() {
        let q = PlaceSearch.searchText(search.panel.field.text ?? "")
        guard !q.isEmpty else { return }
        let b = mapView.visibleCoordinateBounds
        let bbox = PlaceSearch.viewParam(west: b.sw.longitude, south: b.sw.latitude, east: b.ne.longitude, north: b.ne.latitude)
        let key = "\(bbox) \(q)"
        guard key != search.asked else { return renderPlaceSearch() }
        search.asked = key
        search.task?.cancel()
        search.answer = .init(q: q, state: .loading)
        renderPlaceSearch(announce: true)
        let api: APIClient = flow.api
        search.task = Task { [weak self] in
            let state: PlaceSearchAnswer.State
            let outcome: PlaceSearch.Outcome
            do {
                let found = try await api.searchPlaces(q, view: bbox)
                state = .done(places: found.places, outlines: found.outlines)
                outcome = found.outlines ? .outlines : .nominatim
            } catch {
                state = .failed((error as? APIError)?.serverMessage ?? String(localized: "The server couldn't be reached."))
                outcome = .failed
            }
            guard let self, !Task.isCancelled else { return }
            if !PlaceSearch.reuses(outcome) { self.search.asked = nil }
            self.search.answer = .init(q: q, state: state)
            self.renderPlaceSearch(announce: true)
        }
    }

    private func pickPlace(_ place: Place) {
        search.pinnedFor = PlaceSearch.current(search.answer, text: search.panel.field.text ?? "")?.q
        state.geojson[PlaceSearch.group] = PlaceSearch.pinFeatures(place)
        render()
        closePlaceSearch()
        // The user's own move: the list follows it once the map lands.
        fit(PlaceSearch.placeBox(place.bbox), animated: true) { [weak self] in self?.followArea() }
    }

    private func unpinPlace() {
        search.pinnedFor = nil
        guard state.geojson[PlaceSearch.group] != nil else { return }
        state.geojson[PlaceSearch.group] = nil
        render()
    }

    private func renderPlaceSearch(announce: Bool = false) {
        let current = PlaceSearch.current(search.answer, text: search.panel.field.text ?? "")
        search.panel.render(current, demo: account.isDemo)
        guard announce, placeSearchOpen, let current else { return }
        let words = switch PlaceSearch.announcement(current) {
        case .searching: String(localized: "placeSearch.searching", defaultValue: "Searching…", comment: "The map's place search: a search under way.")
        case .none: String(localized: "placeSearch.none", defaultValue: "Nothing found.", comment: "The map's place search: a search that found no place.")
        case .found(let n): String(localized: "placeSearch.found", defaultValue: "\(n) places found", comment: "The map's place search, read by VoiceOver: how many places a search found.")
        case .failed(let message): message
        }
        UIAccessibility.post(notification: .announcement, argument: words)
    }

    /// The pin, drawn on each style load, which drops the images with the layers. The colors are
    /// the layers document's, the shape the app's, as the web draws it.
    func addPinImage(to style: MLNStyle) {
        guard let pair, style.image(forName: PlaceSearch.pinImage) == nil, let colors = PlaceSearch.pinColors(pair.layers) else { return }
        let size = CGSize(width: 28, height: 36)
        let image = UIGraphicsImageRenderer(size: size).image { context in
            let cx = size.width / 2, cy: CGFloat = 12.5, r: CGFloat = 10.5, tip = size.height - 1.5
            let pin = UIBezierPath()
            pin.move(to: CGPoint(x: cx, y: tip))
            pin.addCurve(to: CGPoint(x: cx - r, y: cy), controlPoint1: CGPoint(x: cx - 3, y: size.height - 9), controlPoint2: CGPoint(x: cx - r, y: cy + 7))
            pin.addArc(withCenter: CGPoint(x: cx, y: cy), radius: r, startAngle: .pi, endAngle: 0, clockwise: true)
            pin.addCurve(to: CGPoint(x: cx, y: tip), controlPoint1: CGPoint(x: cx + r, y: cy + 7), controlPoint2: CGPoint(x: cx + 3, y: size.height - 9))
            pin.close()
            context.cgContext.setShadow(offset: CGSize(width: 0, height: 1), blur: 2, color: UIColor.black.withAlphaComponent(0.35).cgColor)
            Self.color(colors.fill).setFill()
            pin.fill()
            context.cgContext.setShadow(offset: .zero, blur: 0, color: nil)
            pin.lineWidth = 2
            Self.color(colors.ring).setStroke()
            pin.stroke()
            Self.color(colors.ring).setFill()
            UIBezierPath(ovalIn: CGRect(x: cx - 4, y: cy - 4, width: 8, height: 8)).fill()
        }
        style.setImage(image, forName: PlaceSearch.pinImage)
    }
}

/// The place search's button, panel and what it holds, for MapViewController+PlaceSearch.
@MainActor
final class PlaceSearchViews {
    let button = UIButton(type: .system)
    lazy var item = RailItem(button, icon: UIImage(resource: .search),
                             label: String(localized: "placeSearch.open", defaultValue: "Search places", comment: "The map's search button, read by VoiceOver: open the place search."),
                             id: "placeSearch")
    let panel = PlaceSearchView()
    var answer: PlaceSearchAnswer?
    /// The view and text of the request in flight or last answered.
    var asked: String?
    /// The search the pinned place was picked from, or nil with no pin.
    var pinnedFor: String?
    var task: Task<Void, Never>?
}
