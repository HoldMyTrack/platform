package dev.holdmytrack.android.draw

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/** Where the camera looks for a place to sit under the editor's dot, which is above the middle of
 *  the map view since the sheet covers its bottom. For a map with no tilt. */
object AimCamera {
    /** Where down a map [height] tall the dot stays, whatever the sheet does: a little over the
     *  middle, and above the sheet with Route open on a low screen, which needs [sheetDp]
     *  ([dev.holdmytrack.android.panel.RouteRoom]). */
    fun dotY(height: Float, density: Float, sheetDp: Int): Float =
        minOf(height * DOT_PART, height - sheetDp * density).coerceAtLeast(DOT_ROOM_DP * density)

    private const val DOT_PART = 0.36f

    /** The map kept clear on each side of the dot. */
    const val DOT_ROOM_DP = 32

    private const val TILE_DP = 512.0

    /** The camera's target that puts [place] [dx], [dy] dp right of and below the view's middle,
     *  at [zoom] and [bearing] degrees. */
    fun target(place: Place, dx: Double, dy: Double, zoom: Double, bearing: Double): Place {
        val world = TILE_DP * 2.0.pow(zoom)
        val turn = Math.toRadians(bearing)
        // The offset on screen, turned back into the world's axes.
        val x = (place.lon + 180) / 360 * world - (dx * cos(turn) - dy * sin(turn))
        val y = mercator(place.lat) * world - (dx * sin(turn) + dy * cos(turn))
        return Place(x / world * 360 - 180, latitude((y / world).coerceIn(0.0, 1.0)))
    }

    /** Whether all of [line] lies within [xs] and [ys], in dp right of and below [under], the place
     *  under the dot, at [zoom] and [bearing] degrees. Worked out here, since asking the map for each
     *  of a recording's thousands of points holds the screen up. */
    fun within(line: List<Place>, under: Place, xs: ClosedRange<Double>, ys: ClosedRange<Double>, zoom: Double, bearing: Double): Boolean {
        val world = TILE_DP * 2.0.pow(zoom)
        val (turnCos, turnSin) = Math.toRadians(bearing).let { cos(it) to sin(it) }
        val middle = mercator(under.lat)
        return line.all {
            val x = Drawing.shortWay(it.lon - under.lon) / 360 * world
            val y = (mercator(it.lat) - middle) * world
            x * turnCos + y * turnSin in xs && y * turnCos - x * turnSin in ys
        }
    }

    /** The zoom to show [place] at: [zoom], or nearer when a neighbour would sit within
     *  [APART_DP] of it, as points of a dense route do. */
    fun zoomFor(place: Place, neighbours: List<Place>, zoom: Double): Double {
        val near = neighbours.map { Drawing.meters(place, it) }.filter { it > 0 }.minOrNull() ?: return zoom
        val needed = zoom + log2(APART_DP * metersPerDp(place.lat, zoom) / near)
        return needed.coerceAtMost(MAX_ZOOM).coerceAtLeast(zoom)
    }

    /** How many meters a dp covers at [lat] and [zoom]. */
    fun metersPerDp(lat: Double, zoom: Double): Double = 2 * PI * EARTH_RADIUS_M * cos(Math.toRadians(lat)) / (TILE_DP * 2.0.pow(zoom))

    private fun mercator(lat: Double) = 0.5 - ln(tan(PI / 4 + Math.toRadians(lat) / 2)) / (2 * PI)
    private fun latitude(y: Double) = Math.toDegrees(2 * atan(exp((0.5 - y) * 2 * PI)) - PI / 2)

    private const val EARTH_RADIUS_M = 6378137.0
    private const val APART_DP = 32.0
    private const val MAX_ZOOM = 18.0
}
