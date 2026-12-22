package dev.holdmytrack.android.map

import dev.holdmytrack.android.panel.PanelState

/**
 * Which tracks the map's list and tracks show, the visible area under Dates or a Trip, and
 * the rules between that scope, the panel's selection ([panel]) and the camera (`docs/SPEC.md`
 * FR-5.11, FR-5.12, FR-13.6): Dates and the area keep the selection, which the next list prunes
 * ([PanelState.setTracks]); setting Dates or opening a Trip moves the camera once
 * ([consumeFly]). The web's `session.ts`; both run `testdata/client-rules/web-session.json`.
 */
class MapSession(private val panel: PanelState) {

    /** The Dates filter; all time until set. */
    var dates = DateFilter.ALL_TIME
        private set

    /** The map view the list was last asked about, `[west, south, east, north]`; null until the
     *  opening view settles. */
    var area: List<Double>? = null
        private set

    /** The open Trip (`docs/SPEC.md` FR-13.6): the list and tracks are its tracks, [dates]
     *  and [area] kept for when it closes. */
    var tripId: String? = null
        private set

    /** The camera moves onto what's shown next: a Trip's list, or what Dates match. */
    var flyRequest = false
        private set

    /** Dates set by hand give way to a camera moved before their answer; a View on map's day
     *  doesn't, since the user asked for that track. */
    private var flyYields = false

    /** Dates changed ([DateFilter.setting]); [fly] moves the camera onto the matches once, never
     *  with a Trip open. */
    fun setDates(next: DateFilter, fly: Boolean) {
        dates = next
        flyRequest = fly && tripId == null
        flyYields = true
    }

    /** The list is asked about this view; false for one it was already asked about. */
    fun areaLoaded(box: List<Double>): Boolean {
        if (AreaLoad.same(area, box)) return false
        area = box
        return true
    }

    /** View on map for a track not listed: Dates on its own day, and the camera onto it. */
    fun viewDay(day: String) {
        setDates(DateFilter(day, day), fly = true)
        flyYields = false
    }

    fun enterTrip(id: String) {
        tripId = id
        flyRequest = true
        panel.startOver()
    }

    /** Back to the area and Dates; the camera stays. */
    fun exitTrip() {
        tripId = null
        flyRequest = false
        panel.startOver()
    }

    /** Whether a flight was requested, which this answer uses up. */
    fun consumeFly(): Boolean = flyRequest.also { flyRequest = false }

    /** Whether Dates' answer still moves the camera, [moved] since it was asked for. */
    fun fliesToDates(moved: Boolean): Boolean = !moved || !flyYields

    /** Dates carried through a recreation. */
    fun restore(saved: DateFilter) {
        dates = saved
    }
}
