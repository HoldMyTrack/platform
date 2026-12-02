import CoreLocation
import HoldMyTrackCore
import MapLibre
import UIKit

/// The recording on the map (apps/docs/SPEC.md FR-5.1): its line and a point at its latest fix
/// fill the layers document's `live` group, drawn from the fixes the phone holds, since the server
/// has never seen them. Everything else works as when not recording. On the Tracks tab the camera
/// follows (FollowRules): it flies to the first fix, then only pans, so a zoom picked meanwhile
/// sticks, until a drag, rotation, a flight for the user or the export frees it; Find my location
/// follows again.
extension MapViewController {
    /// The document's `live` group's source (apps/web/src/map/liveGroup.ts).
    private static let liveSource = "live-recording"

    /// The recording's state and fixes, from RecordingController.
    func showRecording(active: Bool, points: [RecordedPoint]) {
        loadViewIfNeeded()
        if active != recordingLive {
            // While the camera followed, the list didn't follow it (MapChrome.listFollows).
            let wasFollowing = followsRecording
            recordingLive = active
            recordingFollowing = active && FollowRules.next(following: recordingFollowing, event: .started, onTracksTab: panelTab == .tracks)
            recordingFollowed = false
            renderTopRow()
            renderFollow()
            if wasFollowing, !active { followArea(always: true) }
            if !active, !tourBlocked { onMapFreed?() }
        }
        drawRecording(points)
        followRecording()
    }

    /// Whether the camera follows the recording now (FollowRules.follows).
    var followsRecording: Bool {
        FollowRules.follows(recording: recordingLive, following: recordingFollowing, onTracksTab: panelTab == .tracks)
    }

    /// event on the tab showing (FollowRules.next): Find my location shows it, following again,
    /// or Find my location while it follows, goes back to the latest fix, and once the camera is
    /// free the list asks about the view.
    func followEvent(_ event: FollowRules.Event) {
        let next = FollowRules.next(following: recordingFollowing, event: event, onTracksTab: panelTab == .tracks)
        guard next != recordingFollowing || event == .locate else { return }
        recordingFollowing = next
        recordingFollowed = false
        renderFollow()
        followRecording()
        // An app's flight has its own target and leaves the list to it, as when not recording.
        if !next, panelTab == .tracks, event != .flown { followArea(always: true) }
    }

    /// The Tracks tab came back, or left: a camera following the recording returns to its latest fix.
    func followTabChanged() {
        recordingFollowed = false
        renderFollow()
        followRecording()
    }

    /// Find my location: the follow toggle on the Tracks tab while recording, filled while the
    /// camera follows; the plain locate everywhere else.
    func renderFollow() {
        let toggle = FollowRules.locateIsToggle(recording: recordingLive, onTracksTab: panelTab == .tracks)
        let on = toggle && recordingFollowing
        locateButton.configuration?.image = UIImage(resource: on ? .locateFollowing : .locateFixed)
        locateButton.accessibilityLabel = toggle
            ? String(localized: "locate.follow", defaultValue: "Follow the recording", comment: "Find my location while recording: follow the recording again.")
            : String(localized: "Find my location")
        locateButton.accessibilityValue = toggle
            ? (on ? String(localized: "locate.following", defaultValue: "Following", comment: "Find my location while recording: the camera follows the recording.")
                : String(localized: "locate.free", defaultValue: "Not following", comment: "Find my location while recording: the camera doesn't follow the recording."))
            : nil
    }

    /// A drag or rotation the user made frees the camera; a pinch keeps following (FollowRules.gestureFrees).
    func followGesture(_ reason: MLNCameraChangeReason) {
        guard FollowRules.gestureFrees(pan: reason.contains(.gesturePan), pinch: reason.contains(.gesturePinch), rotate: reason.contains(.gestureRotate)) else { return }
        followEvent(.gesture)
    }

    /// The camera on the latest fix while it follows: flown to at the first, panned after.
    private func followRecording() {
        guard followsRecording, let last = lastRecordingPoints.last else { return }
        let at = CLLocationCoordinate2D(latitude: last.lat, longitude: last.lon)
        // The recording's follow has the camera, not Find my location's.
        if mapView.userTrackingMode != .none { mapView.setUserTrackingMode(.none, animated: false) }
        if recordingFollowed {
            mapView.setCenter(at, animated: true)
        } else {
            recordingFollowed = true
            mapView.setCenter(at, zoomLevel: max(mapView.zoomLevel, 16), animated: true)
        }
    }

    /// Something that just happened, in a Toast over the tabs, with an action such as Undo: the
    /// last one replaces the one before.
    func say(_ text: String, action: (title: String, run: () -> Void)? = nil) {
        loadViewIfNeeded()
        let tabs = tabBarController
        Toast.show(text, action: action, over: tabs?.view ?? view, above: tabs?.tabBar)
    }

    /// A style just loaded: its `live` source starts empty, so the fixes held go on it.
    func addRecording(to style: MLNStyle) {
        drawRecording(lastRecordingPoints)
    }

    /// A line per stretch and a point at the latest fix, straight onto the source rather than
    /// through MapState: a recording's points grow for hours, and the style's diff would compare
    /// them all on every fix.
    private func drawRecording(_ points: [RecordedPoint]) {
        lastRecordingPoints = recordingLive ? points : []
        guard let source = mapView.style?.source(withIdentifier: Self.liveSource) as? MLNShapeSource else { return }
        var features: [MLNShape & MLNFeature] = Stretches.lines(lastRecordingPoints).map { line in
            var coordinates = line.map { CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) }
            return MLNPolylineFeature(coordinates: &coordinates, count: UInt(coordinates.count))
        }
        if let last = lastRecordingPoints.last {
            let dot = MLNPointFeature()
            dot.coordinate = CLLocationCoordinate2D(latitude: last.lat, longitude: last.lon)
            features.append(dot)
        }
        source.shape = MLNShapeCollectionFeature(shapes: features)
    }
}