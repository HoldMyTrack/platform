package dev.holdmytrack.android.plans

import dev.holdmytrack.android.net.Plan
import dev.holdmytrack.android.panel.PanelTab
import dev.holdmytrack.android.panel.TrackKind
import dev.holdmytrack.android.trimWhiteSpace
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** What Plans decides (`apps/docs/SPEC.md` FR-2.15), as plain values; the rules iOS applies too run
 *  `testdata/client-rules`' `plan-*` and `plans-*` files. */
object PlanRules {
    /** How many points between a plan's ends its directions go through: a link opened in a phone's
     *  browser takes three, Google Maps' limit there. */
    const val POINTS_BETWEEN = 3

    /** The box around [route], as the camera frames one. */
    fun box(route: List<List<DoubleArray>>): DoubleArray? {
        val points = route.flatten()
        if (points.isEmpty()) return null
        return doubleArrayOf(points.minOf { it[0] }, points.minOf { it[1] }, points.maxOf { it[0] }, points.maxOf { it[1] })
    }

    /** [route]'s start, [between] points evenly along it and its end, for directions. */
    fun waypoints(route: List<List<DoubleArray>>, between: Int = POINTS_BETWEEN): List<DoubleArray> {
        val points = route.flatten()
        if (points.isEmpty()) return emptyList()
        // Each stretch's own segments: none over a gap.
        val segments = route.flatMap { it.zipWithNext() }.map { (a, b) -> Triple(a, b, meters(a, b)) }
        val total = segments.sumOf { it.third }
        val middle = if (total <= 0) emptyList() else (1..between).map { at(segments, total * it / (between + 1)) }
        return (listOf(points.first()) + middle + listOf(points.last())).map { doubleArrayOf(wrapped(it[0]), it[1]) }
    }

    private fun at(segments: List<Triple<DoubleArray, DoubleArray, Double>>, target: Double): DoubleArray {
        var passed = 0.0
        for ((a, b, length) in segments) {
            if (length > 0 && passed + length >= target) {
                val part = (target - passed) / length
                return doubleArrayOf(a[0] + (b[0] - a[0]) * part, a[1] + (b[1] - a[1]) * part)
            }
            passed += length
        }
        return segments.last().second
    }

    private fun wrapped(lon: Double): Double = if (lon in -180.0..180.0) lon else ((lon + 180) % 360 + 360) % 360 - 180

    private fun meters(a: DoubleArray, b: DoubleArray): Double {
        val (lat1, lat2) = Math.toRadians(a[1]) to Math.toRadians(b[1])
        val h = sin((lat2 - lat1) / 2).pow(2) + cos(lat1) * cos(lat2) * sin(Math.toRadians(b[0] - a[0]) / 2).pow(2)
        return 2 * EARTH_RADIUS_M * asin(sqrt(h.coerceAtMost(1.0)))
    }

    /** Google Maps' `travelmode` for a plan of [kind], or null to leave it to the maps app. */
    fun travelMode(kind: TrackKind): String? = when (kind) {
        TrackKind.FOOT -> "walking"
        TrackKind.WHEELS, TrackKind.SOLOWHEEL, TrackKind.E_SCOOTER -> "bicycling"
        TrackKind.MOTOR -> "driving"
        TrackKind.OTHER -> null
    }

    private fun place(p: DoubleArray) = String.format(Locale.ROOT, "%.6f%%2C%.6f", p[1], p[0])

    /** Google Maps' directions to [route]'s start. They name no origin, so they set out from where the
     *  person is, and no way of travel: a ride often starts with a drive to it. */
    fun startGoogleUrl(route: List<List<DoubleArray>>): String? {
        val start = waypoints(route, between = 0).firstOrNull() ?: return null
        return "https://www.google.com/maps/dir/?api=1&destination=" + place(start)
    }

    /** Google Maps' directions through [points] (developers.google.com/maps/documentation/urls). */
    fun googleUrl(points: List<DoubleArray>, mode: String?): String? {
        if (points.size < 2) return null
        val between = points.subList(1, points.size - 1)
        return buildString {
            append("https://www.google.com/maps/dir/?api=1&origin=").append(place(points.first()))
            append("&destination=").append(place(points.last()))
            if (between.isNotEmpty()) append("&waypoints=").append(between.joinToString("%7C", transform = ::place))
            if (mode != null) append("&travelmode=").append(mode)
        }
    }

    /** What Edit writes: null for what stays as it is. */
    data class Edit(val name: String?, val trackType: String?) {
        val isEmpty: Boolean get() = name == null && trackType == null
    }

    /** Edit's form over a plan of [name] and [trackType], or null while it can't be saved. */
    fun edit(name: String, trackType: String, typedName: String, pickedType: String): Edit? {
        val nextName = typedName.trimWhiteSpace()
        val nextType = pickedType.trimWhiteSpace()
        if (nextName.isEmpty() || nextType.isEmpty()) return null
        return Edit(nextName.takeIf { it != name }, nextType.takeIf { it != trackType })
    }

    data class Marks(val focused: String?, val pinned: String?)

    /** [marks] once the account's plans were read again as [listed]. */
    fun afterRead(listed: Collection<String>, marks: Marks): Marks =
        Marks(marks.focused?.takeIf { it in listed }, marks.pinned?.takeIf { it in listed })

    /** The plans the map draws on [tab]. */
    fun shown(tab: PanelTab, plans: List<String>, pinned: String?): List<String> = when (tab) {
        PanelTab.PLANS -> plans
        PanelTab.TRACKS -> plans.filter { it == pinned }
        PanelTab.TRIPS, PanelTab.LIBRARY, PanelTab.SYNC -> emptyList()
    }

    /** The plan a tap focuses with [track] and [plan] under it. */
    fun tapped(tab: PanelTab, track: String?, plan: String?): String? = when (tab) {
        PanelTab.PLANS -> plan
        PanelTab.TRACKS -> plan.takeIf { track == null }
        PanelTab.TRIPS, PanelTab.LIBRARY, PanelTab.SYNC -> null
    }

    /** [plans] with [saved] in its row's place, or first when it's new, as the server lists them. */
    fun withSaved(plans: List<Plan>, saved: Plan): List<Plan> =
        if (plans.any { it.id == saved.id }) plans.map { if (it.id == saved.id) saved else it } else listOf(saved) + plans

    private const val EARTH_RADIUS_M = 6_371_008.8
}
