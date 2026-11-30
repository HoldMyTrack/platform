package dev.holdmytrack.android.map

import org.maplibre.android.maps.MapLibreMap.OnCameraMoveStartedListener

/** Which camera moves are the user's: one keeps a later opening view from moving the camera
 *  ([CameraFramer.moved]). */
object CameraMoves {

    /**
     * A touch gesture's. MapLibre also starts a move, as `REASON_API_ANIMATION`, when it applies
     * the map's first camera or one a recreation restores, sometimes after the opening view has
     * asked for its tracks, and counted as the user's it leaves the map on the whole world (#971).
     * The compass starts its move that way too, but shows only once a rotate gesture has counted;
     * keys and a D-pad move the camera without starting a move at all.
     */
    fun byUser(reason: Int): Boolean = reason == OnCameraMoveStartedListener.REASON_API_GESTURE
}
