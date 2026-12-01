package dev.holdmytrack.android.panel

import dev.holdmytrack.android.net.RouteEdit
import dev.holdmytrack.android.net.RoutePoint
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** One step of a route edit session — what Undo takes back. */
sealed interface EditOp {
    /** Keep only [keep] (inclusive times). */
    data class Chop(val keep: Pair<Long, Long>) : EditOp

    /** Take [remove] (inclusive times) out and join its two ends. */
    data class Bridge(val remove: Pair<Long, Long>) : EditOp

    /** Take what lies strictly between [ends] out and leave a gap between them, the later one
     *  starting a stretch (ADR-0050). */
    data class Break(val ends: Pair<Long, Long>) : EditOp

    /** Take the one point at [t] out. */
    data class Drop(val t: Long) : EditOp

    /** Put the one point at [t] at [lon]/[lat] instead. */
    data class Move(val t: Long, val lon: Double, val lat: Double) : EditOp

    /** Put a new point at [lon]/[lat], at time [t] between its neighbours'. */
    data class Add(val t: Long, val lon: Double, val lat: Double) : EditOp

    /** Back to the track as recorded — itself a step, so Undo brings the edits back. */
    data object Reset : EditOp

    /** Split the track in two at the point at [t] (`docs/SPEC.md` FR-5.9). Not part of the
     *  edit: Save sends it beside the folded edit, which then applies to both parts. */
    data class Split(val t: Long) : EditOp
}

/** Points and where each stretch starts in them, 0 first (ADR-0050). */
data class Stretched(val points: List<RoutePoint>, val starts: List<Int>)

/**
 * The route editor's rules (`docs/SPEC.md` FR-5.7): the saved edit and the session's steps
 * fold into one [RouteEdit], which is what's sent, and replaying it over the recorded points is
 * what's drawn. Points are named by their time rather than their index, so a deleted point never
 * shifts what an earlier step meant. The web's `editRouteOps.ts`; both run
 * `testdata/client-rules/edit-route-*.json`.
 */
object EditRouteOps {

    /** Moving or deleting an added point changes its [RouteEdit.add] entry. */
    fun fold(base: RouteEdit?, ops: List<EditOp>): RouteEdit {
        var keep = base?.keep
        val remove = base?.remove.orEmpty().toMutableList()
        val breaks = base?.breaks.orEmpty().toMutableList()
        val drop = base?.drop.orEmpty().toMutableList()
        val move = base?.move.orEmpty().toMutableMap()
        val add = base?.add.orEmpty().toMutableMap()
        for (op in ops) {
            when (op) {
                EditOp.Reset -> {
                    keep = null
                    remove.clear()
                    breaks.clear()
                    drop.clear()
                    move.clear()
                    add.clear()
                }
                // Chop narrows what's already kept, never widens it.
                is EditOp.Chop -> keep = keep?.let { maxOf(it.first, op.keep.first) to minOf(it.second, op.keep.second) } ?: op.keep
                is EditOp.Bridge -> remove += op.remove
                is EditOp.Break -> breaks += op.ends
                is EditOp.Drop -> if (add.remove(op.t) == null) drop += op.t
                // A point moved twice ends where it was let go last.
                is EditOp.Move -> if (op.t in add) add[op.t] = op.lon to op.lat else move[op.t] = op.lon to op.lat
                is EditOp.Add -> add[op.t] = op.lon to op.lat
                is EditOp.Split -> Unit
            }
        }
        return RouteEdit(keep, remove, breaks, drop, move, add)
    }

    fun apply(points: List<RoutePoint>, edit: RouteEdit): List<RoutePoint> = applyStretched(points, listOf(0), edit).points

    /**
     * [apply] with the stretches: [starts] are where they start in [points], and the result's
     * are where they start in what survives. As on the server, a removed point's gap moves to the
     * next point kept, the first point kept at or after a Break's later end starts a stretch, and
     * an added point goes after any at its moment and starts none.
     */
    fun applyStretched(points: List<RoutePoint>, starts: List<Int>, edit: RouteEdit): Stretched {
        val startSet = starts.toHashSet()
        var marked = points.mapIndexed { i, p -> p to (i > 0 && i in startSet) }
        if (edit.add.isNotEmpty()) {
            val withAdded = ArrayList<Pair<RoutePoint, Boolean>>(marked.size + edit.add.size)
            var i = 0
            for ((t, at) in edit.add.entries.sortedBy { it.key }) {
                while (i < marked.size && marked[i].first.t <= t) withAdded += marked[i++]
                withAdded += RoutePoint(at.first, at.second, t) to false
            }
            marked = withAdded + marked.subList(i, marked.size)
        }
        val drop = edit.drop.toHashSet()
        val broken = BooleanArray(edit.breaks.size)
        val out = ArrayList<RoutePoint>(marked.size)
        val outStarts = mutableListOf(0)
        var carry = false
        for ((p, starting) in marked) {
            val t = p.t
            val keep = edit.keep
            val gone = (keep != null && (t < keep.first || t > keep.second)) ||
                t in drop ||
                edit.remove.any { (a, b) -> t in a..b } ||
                edit.breaks.any { (a, b) -> t > a && t < b }
            if (gone) {
                carry = carry || starting
                continue
            }
            var starts = starting || carry
            carry = false
            edit.breaks.forEachIndexed { i, (_, b) ->
                if (!broken[i] && t >= b) {
                    broken[i] = true
                    starts = true
                }
            }
            if (starts && out.isNotEmpty()) outStarts += out.size
            out += edit.move[t]?.let { (lon, lat) -> p.copy(lon = lon, lat = lat) } ?: p
        }
        return Stretched(out, outStarts)
    }

    /** Each stretch's first and last index within points [from] to [to], inclusive, so a line
     *  drawn over them never crosses a gap. */
    fun stretchRuns(starts: List<Int>, from: Int, to: Int): List<IntRange> {
        val runs = mutableListOf<IntRange>()
        var a = from
        for (s in starts) {
            if (s > from && s <= to) {
                runs += a until s
                a = s
            }
        }
        if (a <= to) runs += a..to
        return runs
    }

    /** Whether any stretch holds two points or more: whether there's a route to draw. */
    fun hasLine(stretched: Stretched): Boolean =
        stretchRuns(stretched.starts, 0, stretched.points.size - 1).any { it.last > it.first }

    /** The point at [t] let go at [lon]/[lat], rounded to the 1e-6° (~0.1 m) the server sends
     *  points in. */
    fun move(t: Long, lon: Double, lat: Double): EditOp = EditOp.Move(t, round6(lon), round6(lat))

    private fun round6(v: Double) = Math.round(v * 1e6) / 1e6

    /** Keep the knobs' stretch — nothing when the knobs are at both ends already, or would
     *  leave fewer than two points. */
    fun chop(visible: List<RoutePoint>, lo: Int, hi: Int): EditOp? {
        if (lo <= 0 && hi >= visible.size - 1) return null
        if (hi - lo < 1) return null
        return EditOp.Chop(visible[lo].t to visible[hi].t)
    }

    /** Remove what's strictly between the knobs, keeping both knob points and joining them —
     *  nothing when there's no point between them. */
    fun bridge(visible: List<RoutePoint>, lo: Int, hi: Int): EditOp? {
        if (hi - lo < 2) return null
        return EditOp.Bridge(visible[lo + 1].t to visible[hi - 1].t)
    }

    /** Remove what's strictly between the knobs and leave a gap — nothing when it would change
     *  nothing, or leave no stretch of two points. */
    fun breakAt(visible: List<RoutePoint>, starts: List<Int>, lo: Int, hi: Int): EditOp? {
        if (hi <= lo || (hi == lo + 1 && hi in starts)) return null
        val ends = visible[lo].t to visible[hi].t
        val after = applyStretched(visible, starts, RouteEdit(breaks = listOf(ends)))
        return if (hasLine(after)) EditOp.Break(ends) else null
    }

    /**
     * A point at [lon]/[lat], between the two neighbours of the nearest segment in any stretch,
     * at a time between theirs in proportion to its distance from each, rounded to 1e-6° as a
     * move is. Distance to a segment is measured flat, longitude scaled by the cosine of the
     * latitude. Null when no segment has a millisecond free between its ends.
     */
    fun add(visible: List<RoutePoint>, starts: List<Int>, lon: Double, lat: Double): EditOp? {
        val startSet = starts.toHashSet()
        var best = -1
        var bestD = 0.0
        for (i in 0 until visible.size - 1) {
            if (i + 1 in startSet) continue
            val a = visible[i]
            val b = visible[i + 1]
            if (b.t - a.t < 2) continue
            val d = segmentDistance(a, b, lon, lat)
            if (best < 0 || d < bestD) {
                best = i
                bestD = d
            }
        }
        if (best < 0) return null
        val a = visible[best]
        val b = visible[best + 1]
        val at = RoutePoint(round6(lon), round6(lat), 0)
        val da = haversine(a, at)
        val db = haversine(at, b)
        val f = if (da + db > 0) da / (da + db) else 0.5
        val t = minOf(b.t - 1, maxOf(a.t + 1, Math.round(a.t + f * (b.t - a.t))))
        return EditOp.Add(t, at.lon, at.lat)
    }

    /** The flat squared distance from lon/lat to the segment a–b, longitude scaled by cos(lat). */
    private fun segmentDistance(a: RoutePoint, b: RoutePoint, lon: Double, lat: Double): Double {
        val k = cos(lat * Math.PI / 180)
        val ax = (a.lon - lon) * k
        val ay = a.lat - lat
        val bx = (b.lon - lon) * k
        val by = b.lat - lat
        val dx = bx - ax
        val dy = by - ay
        val len = dx * dx + dy * dy
        val f = if (len > 0) min(1.0, maxOf(0.0, -(ax * dx + ay * dy) / len)) else 0.0
        val x = ax + f * dx
        val y = ay + f * dy
        return x * x + y * y
    }

    /** The time the session splits the track at, or null — at most one split a session. */
    fun splitPoint(ops: List<EditOp>): Long? = ops.firstNotNullOfOrNull { (it as? EditOp.Split)?.t }

    /** The index Split would split [visible] at: the one knob moved off its end, as long as it
     *  leaves two points on each side (the point itself counting on both). Null with both knobs
     *  at the ends, or both moved — a split is one point, not a stretch. */
    fun splitIndex(visible: List<RoutePoint>, lo: Int, hi: Int): Int? {
        val last = visible.size - 1
        val at = when {
            lo > 0 && hi >= last -> lo
            lo <= 0 && hi < last -> hi
            else -> return null
        }
        return at.takeIf { it in 1..last - 1 }
    }

    /** Distance along [points] to each one, in meters (haversine): nothing across a gap, into a
     *  stretch starting at [starts]. */
    fun cumulativeDistances(points: List<RoutePoint>, starts: List<Int> = listOf(0)): DoubleArray {
        val startSet = starts.toHashSet()
        val out = DoubleArray(points.size)
        for (i in 1 until points.size) out[i] = out[i - 1] + if (i in startSet) 0.0 else haversine(points[i - 1], points[i])
        return out
    }

    private const val EARTH_RADIUS_M = 6371008.8

    private fun haversine(a: RoutePoint, b: RoutePoint): Double {
        val toRad = Math.PI / 180
        val dLat = (b.lat - a.lat) * toRad
        val dLon = (b.lon - a.lon) * toRad
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(a.lat * toRad) * cos(b.lat * toRad) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(h)))
    }
}