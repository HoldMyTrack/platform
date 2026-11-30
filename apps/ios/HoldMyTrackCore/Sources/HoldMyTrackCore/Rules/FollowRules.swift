/// Whether the camera follows a recording (apps/docs/SPEC.md FR-5.1), Android's `FollowRules`.
/// Following belongs to the Tracks tab: another tab moves the camera as it does when not
/// recording and leaves the choice as it was for the way back.
public enum FollowRules {
    /// What starts or ends following.
    public enum Event: String, Sendable {
        /// A recording started, or one left unfinished resumed.
        case started
        /// A drag or rotation of the map (gestureFrees).
        case gesture
        /// The app flew the camera for the user: a track focused or checked, a Spot or photos
        /// framed, an editor opened on its place.
        case flown
        /// The image export opened.
        case export
        /// Find my location, while it's the follow toggle (locateIsToggle).
        case locate
    }

    /// Following after event (testdata/client-rules/recording-follow.json): a start follows on any tab; on Tracks, Find my location follows
    /// again and the rest free the camera; on another tab nothing else changes it.
    public static func next(following: Bool, event: Event, onTracksTab: Bool) -> Bool {
        if event == .started { return true }
        guard onTracksTab else { return following }
        return event == .locate
    }

    /// Whether the camera moves to each new position: a recording runs, it follows, and the Tracks tab shows.
    public static func follows(recording: Bool, following: Bool, onTracksTab: Bool) -> Bool {
        recording && following && onTracksTab
    }

    /// Whether Find my location is the follow toggle: on the Tracks tab while recording. Elsewhere it locates as always.
    public static func locateIsToggle(recording: Bool, onTracksTab: Bool) -> Bool { recording && onTracksTab }

    /// Whether a gesture frees the camera: a drag or a rotation. A pinch zooms around where it
    /// follows, and MapLibre reports its fingers' drift as a pan too; a tilt leaves the position.
    public static func gestureFrees(pan: Bool, pinch: Bool, rotate: Bool) -> Bool { rotate || (pan && !pinch) }
}
