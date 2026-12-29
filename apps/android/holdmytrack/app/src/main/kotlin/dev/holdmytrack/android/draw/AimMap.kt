package dev.holdmytrack.android.draw

import android.graphics.PointF
import android.view.View
import dev.holdmytrack.android.map.CameraFramer
import dev.holdmytrack.android.plans.PlanRules
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap

/**
 * The map under an editor's fixed dot, for a drawing and for a saved track's route. The dot keeps its
 * place on the screen and the map its own as the sheet changes over them ([AimCamera.dotY]); a pinch
 * zooms about the dot. Only the person's own moves aim, never a flight made here to a picked point.
 */
class AimMap(
    private val root: View,
    private val map: () -> MapLibreMap?,
    /** What the editor's sheet needs in a map so many dp tall, with room for the dot ([AimCamera.dotY]). */
    private val sheetDp: (Float) -> Int,
    /** Whether the editor is open. */
    private val isOpen: () -> Boolean,
    /** Frames a box above the sheet, then says it has landed. */
    private val frame: (DoubleArray, () -> Unit) -> Unit,
    /** The dot was taken to a place by hand, a tap or a search. */
    private val onAimed: (Place) -> Unit,
    /** The map moved under the dot, or the dot itself did: it's drawn again. */
    private val onMoved: () -> Unit,
    /** The dot was taken somewhere: a position still waited for isn't to move it. */
    private val onSteered: () -> Unit,
) {
    private val density = root.resources.displayMetrics.density

    /** The place under the dot, kept there as the map's own height changes. */
    var under: Place? = null
        private set

    /** Where a flight is taking the dot, and its zoom, until it lands or a finger takes over. */
    private var goal: Pair<Place, Double>? = null

    /** The flight to all of the route is on: a sheet still laying out leaves it alone. */
    private var framing = false

    /** A finger moves the map, or let it go gliding. */
    private var byHand = false

    init {
        root.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom -> if (bottom - top != oldBottom - oldTop && isOpen()) root.post(::dotMoved) }
    }

    /** The editor takes the map. */
    fun start() {
        map()?.uiSettings?.isTiltGesturesEnabled = false
        goal = null
        under = null
    }

    /** The editor gives it back. */
    fun stop() {
        map()?.uiSettings?.run {
            focalPoint = null
            isTiltGesturesEnabled = true
        }
        goal = null
        framing = false
        under = null
    }

    /** Where the dot is in the map's view. */
    fun dot() = PointF(root.width / 2f, AimCamera.dotY(root.height.toFloat(), density, sheetDp(root.height / density)))

    /** The place under the dot, or the one it's on its way to. */
    fun aimed(): Place? = goal?.first ?: underDot()

    fun underDot(): Place? = map()?.projection?.fromScreenLocation(dot())?.let(::placeOf)

    fun metersPerDp(): Double {
        val camera = map()?.cameraPosition ?: return 0.0
        return AimCamera.metersPerDp(camera.target?.latitude ?: 0.0, camera.zoom)
    }

    /** Brings all of [line], its longitudes running on over the antimeridian, in sight above the
     *  sheet, once that has laid out. */
    fun frameAll(line: List<Place>) {
        val box = PlanRules.box(listOf(line.map { doubleArrayOf(it.lon, it.lat) })) ?: return
        framing = true
        byHand = false
        // A flight to a place is given up, and the dot is left wherever the frame puts it.
        goal = null
        under = null
        root.post { if (isOpen()) frame(box) { framing = false } else framing = false }
    }

    /** Brings [place] under the dot, near enough to tell it from its [neighbours]. */
    fun show(place: Place, neighbours: List<Place>, animate: Boolean) {
        val instance = map() ?: return
        val zoom = AimCamera.zoomFor(place, neighbours, instance.cameraPosition.zoom)
        onSteered()
        goal = place to zoom
        framing = false
        byHand = false
        under = place
        // The map may be about to change height, which moves the dot.
        if (animate) root.post(::fly) else {
            goal = null
            instance.moveCamera(CameraUpdateFactory.newCameraPosition(camera(instance, place, zoom)))
        }
    }

    /** Brings [place] under the dot unless it's in sight already, down to [bottom] of the view. */
    fun reveal(place: Place, bottom: Int) {
        val at = screenOf(place) ?: return
        val edge = AimCamera.DOT_ROOM_DP * density
        if (at.x in edge..root.width - edge && at.y in edge..bottom - edge) return
        show(place, emptyList(), animate = true)
    }

    /** Whether all of [line] is in sight, down to [bottom] of the view, or on its way there. */
    fun sees(line: List<Place>, bottom: Int): Boolean {
        if (framing) return true
        val camera = map()?.cameraPosition ?: return false
        val under = underDot() ?: return false
        val at = dot()
        fun dp(px: Float) = (px / density).toDouble()
        return AimCamera.within(line, under, dp(-at.x)..dp(root.width - at.x), dp(-at.y)..dp(bottom - at.y), camera.zoom, camera.bearing)
    }

    /** Where [place] is on the screen, the short way round from the dot. */
    fun screenOf(place: Place): PointF? {
        val centre = underDot()?.lon ?: 0.0
        return map()?.projection?.toScreenLocation(LatLng(place.lat, centre + Drawing.shortWay(place.lon - centre)))
    }

    private fun camera(instance: MapLibreMap, place: Place, zoom: Double): CameraPosition {
        val now = instance.cameraPosition
        val at = dot()
        val target = AimCamera.target(place, ((at.x - root.width / 2f) / density).toDouble(), ((at.y - root.height / 2f) / density).toDouble(), zoom, now.bearing)
        // A framed box leaves its padding on the camera, which would move the target off the middle.
        return CameraPosition.Builder(now).target(LatLng(target.lat, target.lon)).zoom(zoom).tilt(0.0).padding(0.0, 0.0, 0.0, 0.0).build()
    }

    private fun fly() {
        val to = goal ?: return
        val instance = map() ?: return
        val camera = camera(instance, to.first, to.second)
        // MapLibre flies nowhere and answers nothing when it's there already.
        if (camera == instance.cameraPosition) {
            goal = null
            return
        }
        instance.animateCamera(
            CameraUpdateFactory.newCameraPosition(camera), FLIGHT_MS,
            object : MapLibreMap.CancelableCallback {
                override fun onFinish() {
                    if (goal === to) goal = null
                }

                override fun onCancel() = Unit
            },
        )
    }

    private fun dotMoved() {
        val instance = map() ?: return
        if (!isOpen()) return
        instance.uiSettings.focalPoint = dot()
        val keep = under
        when {
            framing -> Unit
            goal != null -> fly()
            keep != null ->
                instance.moveCamera(CameraUpdateFactory.newCameraPosition(camera(instance, keep, instance.cameraPosition.zoom)))
        }
        onMoved()
    }

    /** A finger took the map: the flight is over. */
    fun onGesture() {
        goal = null
        byHand = true
        if (isOpen()) onSteered()
        framing = false
    }

    fun onCameraMove() {
        if (!isOpen()) return
        if (goal == null) under = underDot()
        if (byHand) under?.let(onAimed)
        onMoved()
    }

    fun placeOf(at: LatLng) = Place(Drawing.shortWay(Drawing.round6(at.longitude)), Drawing.round6(at.latitude))

    /** Brings a place found by the map's own controls under the dot. */
    fun aimAt(point: LatLng, zoom: Double) {
        val instance = map() ?: return
        aimAt(placeOf(point), maxOf(zoom, instance.cameraPosition.zoom))
    }

    /** Brings [box] into view with its middle under the dot, which a found place is for. */
    fun aimAt(box: DoubleArray) {
        val instance = map() ?: return
        // The square about the dot that the top of the map leaves, and some room around it.
        val side = (minOf(root.width.toFloat(), 2 * dot().y) * 0.8f).toInt()
        val pad = (root.width - side) / 2 to (root.height - side) / 2
        val fitted = instance.getCameraForLatLngBounds(
            LatLngBounds.from(box[3], box[2], box[1], box[0]), intArrayOf(pad.first, pad.second, pad.first, pad.second),
        ) ?: return
        onSteered()
        aimAt(placeOf(LatLng((box[1] + box[3]) / 2, (box[0] + box[2]) / 2)), minOf(fitted.zoom, CameraFramer.MAX_ZOOM))
    }

    private fun aimAt(place: Place, zoom: Double) {
        goal = place to zoom
        framing = false
        byHand = false
        under = place
        onAimed(place)
        fly()
    }

    companion object {
        private const val FLIGHT_MS = 300

        /** How near a point a tap still means it: half a 48dp target. */
        const val TAP_DP = 24
    }
}
