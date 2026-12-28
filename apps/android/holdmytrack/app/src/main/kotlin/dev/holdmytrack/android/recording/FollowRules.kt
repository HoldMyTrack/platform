package dev.holdmytrack.android.recording

import dev.holdmytrack.android.panel.PanelTab

/**
 * Whether the camera follows a recording (`apps/docs/SPEC.md` FR-5.1), as plain values
 * `RecordingController` keeps. Following belongs to the Tracks tab: another tab moves the camera as
 * it does when not recording and leaves the choice as it was for the way back.
 */
object FollowRules {
    /** What starts or ends following. */
    enum class Event {
        /** A recording started, or one left by a process death resumed. */
        STARTED,

        /** A drag or rotation of the map ([gestureFrees]). */
        GESTURE,

        /** The app flew the camera for the user: a track focused or checked, a Spot or photos
         *  framed, an editor opened on its place. */
        FLOWN,

        /** The image export opened. */
        EXPORT,

        /** Find my location, while it's the follow toggle ([locateIsToggle]). */
        LOCATE,
    }

    /** Following after [event] on [tab] (`testdata/client-rules/recording-follow.json`): a start follows on any tab; on Tracks, Find my location
     *  follows again and the rest free the camera; on another tab nothing else changes it. */
    fun next(following: Boolean, event: Event, tab: PanelTab): Boolean = when {
        event == Event.STARTED -> true
        tab != PanelTab.TRACKS -> following
        else -> event == Event.LOCATE
    }

    /** Whether the camera moves to each new position: a recording runs, it follows, and the Tracks tab shows.
     *  Never while a route is [drawing], which can stay open as the tab changes: the camera places its points. */
    fun follows(recording: Boolean, following: Boolean, tab: PanelTab, drawing: Boolean = false): Boolean =
        !drawing && recording && following && tab == PanelTab.TRACKS

    /** Whether Find my location is the follow toggle: on the Tracks tab while recording. Elsewhere, and while [drawing], it locates as always. */
    fun locateIsToggle(recording: Boolean, tab: PanelTab, drawing: Boolean = false): Boolean = !drawing && recording && tab == PanelTab.TRACKS

    /** The gestures MapLibre reports a camera move by. */
    enum class Gesture { MOVE, ROTATE, SCALE, SHOVE }

    /** Whether [gesture] with [pointers] fingers down frees the camera: a one-finger drag or a
     *  rotation. A pinch zooms around where it follows, and MapLibre reports the two fingers'
     *  drift as a move too; a tilt leaves the position. */
    fun gestureFrees(gesture: Gesture, pointers: Int): Boolean = when (gesture) {
        Gesture.MOVE -> pointers == 1
        Gesture.ROTATE -> true
        Gesture.SCALE, Gesture.SHOVE -> false
    }
}