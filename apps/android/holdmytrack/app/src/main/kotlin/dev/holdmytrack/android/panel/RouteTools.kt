package dev.holdmytrack.android.panel

import dev.holdmytrack.android.net.RouteEdit
import dev.holdmytrack.android.net.RoutePoint
import kotlin.math.cos
import kotlin.math.floor

/** One of the route editor's tools (`docs/SPEC.md` FR-5.7, FR-5.9); [wire] is its name in the
 *  shared cases. */
enum class RouteTool(val wire: String) {
    CHOP("chop"), BRIDGE("bridge"), BREAK("break"), SPLIT("split"), ADD("add"), MOVE("move"), DELETE("delete");

    /** Takes two knobs, a section between them. */
    val isRange: Boolean get() = this == CHOP || this == BRIDGE || this == BREAK

    /** Its knob moves smoothly along the line, not from point to point. */
    val isSmooth: Boolean get() = this == ADD

    companion object {
        fun of(wire: String): RouteTool = entries.first { it.wire == wire }
    }
}

/** One of a range tool's two knobs. */
enum class RangeKnob { LO, HI }

/** Why Apply can't run a tool as its knobs stand; [wire] is its name in the shared cases. */
enum class ToolReason(val wire: String) {
    KNOBS_TOGETHER("knobs_together"), WHOLE_TRACK("whole_track"), ALREADY_GAP("already_gap"), NO_LINE("no_line"),
    SPLIT_USED("split_used"), SPLIT_MADE("split_made"), SPLIT_END("split_end"),
    GAP("gap"), BRIDGE_GAP("bridge_gap"), ON_POINT("on_point"), NO_ROOM("no_room"), MOVE_DRAG("move_drag"),
}

/** The op Apply commits, or why it can't. */
sealed interface ToolOutcome {
    data class Op(val op: EditOp) : ToolOutcome
    data class Reason(val reason: ToolReason) : ToolOutcome
}

/** A tool and its knobs over the visible points. */
data class ToolState(
    val tool: RouteTool,
    val visible: List<RoutePoint>,
    val starts: List<Int> = listOf(0),
    /** A range tool's knobs, as indices into [visible], lo <= hi. */
    val lo: Int = 0,
    val hi: Int = 0,
    /** A point tool's knob; Add point's may sit a fraction along a segment. */
    val at: Double = 0.0,
    /** Add point: where the map was tapped, in place of the knob's place on the line. */
    val place: Pair<Double, Double>? = null,
    /** Move point: where its point was dragged to. */
    val moveTo: Pair<Double, Double>? = null,
    /** The point the session already splits at: one split a session, and the other edits wait
     *  for it to be undone, since they would apply to both parts. */
    val splitAt: Long? = null,
    /** Add point: the time of every point recorded, removed or not, none of which it takes. */
    val recorded: Set<Long> = emptySet(),
)

/** A point tool's knob by the time of the point at or before it and the fraction past that point,
 *  so an edit that shifts indices (Undo, Reset, a deleted point) leaves it where it was, or on the
 *  next point when its own is gone. */
data class PointKnob(val t: Long, val f: Double)

/** What the map shows of a tool: the result of Apply, drawn over the route as it stands. */
data class ToolDrawing(
    /** Points Apply removes, as index ranges; every segment touching one is dimmed. */
    val removed: List<IntRange> = emptyList(),
    /** Further segments dimmed, by their first point: one Add point bends away from. */
    val dimmed: List<Int> = emptyList(),
    /** From this point on, the line is the split's second part. */
    val second: Int? = null,
    /** Lines Apply adds, as lon/lat pairs. */
    val added: List<List<Pair<Double, Double>>> = emptyList(),
    val knobs: List<Knob> = emptyList(),
    /** A point Apply puts somewhere new. */
    val ghost: Pair<Double, Double>? = null,
    /** A point Apply deletes. */
    val cross: Int? = null,
) {
    data class Knob(val i: Int, val active: Boolean)
}

/**
 * The route editor's tools: which knobs each takes, where its knob goes, and what Apply would do —
 * the web's `routeTools.ts`; all three run `testdata/client-rules/edit-route-{step,nearest,tap-knob,tool}.json`.
 * A knob's position counts points along the visible route, so a stationary stretch isn't squashed
 * into a pixel; Add point's `i + f` is a fraction f of the way from point i to the next.
 */
object RouteTools {

    /** Whether a segment runs from point [i] to the next, in one stretch (ADR-0050). */
    private fun isSegment(visible: List<RoutePoint>, starts: List<Int>, i: Int): Boolean =
        i >= 0 && i + 1 < visible.size && (i + 1) !in starts

    /** JavaScript's Math.round, which the cases are written by: halves up. */
    private fun jsRound(v: Double): Int = floor(v + 0.5).toInt()

    /** Where ‹ ([dir] -1) or › (+1) moves a knob at [pos], kept within [lower]..[upper]: the next
     *  point, or for a [smooth] knob the middle of the next segment. A knob with nowhere to go stays. */
    fun step(
        visible: List<RoutePoint>, starts: List<Int>, smooth: Boolean, pos: Double, dir: Int,
        lower: Double = 0.0, upper: Double = (visible.size - 1).toDouble(),
    ): Double {
        if (!smooth) return (jsRound(pos) + dir).toDouble().coerceIn(lower, maxOf(lower, upper))
        var best: Double? = null
        for (i in 0 until visible.size - 1) {
            val mid = i + 0.5
            if (!isSegment(visible, starts, i) || mid < lower || mid > upper) continue
            val b = best
            if (if (dir > 0) mid > pos + 1e-9 && (b == null || mid < b) else mid < pos - 1e-9 && (b == null || mid > b)) best = mid
        }
        return best ?: pos
    }

    /** Where a tap at [lon]/[lat] puts a knob: the nearest point, or for a [smooth] knob the
     *  nearest place on a segment, measured flat with longitude scaled by the cosine of the
     *  latitude. The first wins a tie. A smooth knob with no segment to sit on takes the nearest point. */
    fun nearest(visible: List<RoutePoint>, starts: List<Int>, smooth: Boolean, lon: Double, lat: Double): Double {
        if (smooth) {
            var best: Pair<Double, Double>? = null
            for (i in 0 until visible.size - 1) {
                if (!isSegment(visible, starts, i)) continue
                val (f, d) = EditRouteOps.segmentNearest(visible[i], visible[i + 1], lon, lat)
                if (best == null || d < best.second) best = i + f to d
            }
            best?.let { return it.first }
        }
        val k = cos(lat * Math.PI / 180)
        var bestI = 0
        var bestD = Double.POSITIVE_INFINITY
        visible.forEachIndexed { i, p ->
            val d = ((p.lon - lon) * k).let { it * it } + (p.lat - lat).let { it * it }
            if (d < bestD) {
                bestI = i
                bestD = d
            }
        }
        return bestI.toDouble()
    }

    /** Which of two knobs a tap on point [index] moves: the nearer one, so they never cross; the
     *  start knob on a tie or at it, the end knob past it. */
    fun tapKnob(lo: Int, hi: Int, index: Int): RangeKnob = when {
        index <= lo -> RangeKnob.LO
        index >= hi -> RangeKnob.HI
        index - lo <= hi - index -> RangeKnob.LO
        else -> RangeKnob.HI
    }

    fun outcome(s: ToolState): ToolOutcome {
        val visible = s.visible
        val last = visible.size - 1
        if (s.splitAt != null) return ToolOutcome.Reason(if (s.tool == RouteTool.SPLIT) ToolReason.SPLIT_USED else ToolReason.SPLIT_MADE)
        fun out(op: EditOp?, reason: ToolReason): ToolOutcome = op?.let { ToolOutcome.Op(it) } ?: ToolOutcome.Reason(reason)
        val i = jsRound(s.at).coerceIn(0, maxOf(0, last))
        return when (s.tool) {
            RouteTool.CHOP ->
                if (s.hi <= s.lo) ToolOutcome.Reason(ToolReason.KNOBS_TOGETHER) else out(EditRouteOps.chop(visible, s.lo, s.hi), ToolReason.WHOLE_TRACK)
            RouteTool.BRIDGE ->
                // A removed point's gap moves to the next point kept, so the ends would stay apart.
                if (s.starts.any { it in s.lo + 1..s.hi }) ToolOutcome.Reason(ToolReason.BRIDGE_GAP) else out(EditRouteOps.bridge(visible, s.lo, s.hi), ToolReason.KNOBS_TOGETHER)
            RouteTool.BREAK -> when {
                s.hi <= s.lo -> ToolOutcome.Reason(ToolReason.KNOBS_TOGETHER)
                s.hi == s.lo + 1 && s.hi in s.starts -> ToolOutcome.Reason(ToolReason.ALREADY_GAP)
                else -> out(EditRouteOps.breakAt(visible, s.starts, s.lo, s.hi), ToolReason.NO_LINE)
            }
            RouteTool.SPLIT ->
                if (i < 1 || i > last - 1) ToolOutcome.Reason(ToolReason.SPLIT_END) else ToolOutcome.Op(EditOp.Split(visible[i].t))
            RouteTool.DELETE -> {
                val t = visible[i].t
                val after = EditRouteOps.applyStretched(visible, s.starts, RouteEdit(drop = listOf(t)))
                out(if (EditRouteOps.hasLine(after)) EditOp.Drop(t) else null, ToolReason.NO_LINE)
            }
            RouteTool.MOVE -> s.moveTo?.let { (lon, lat) -> ToolOutcome.Op(EditRouteOps.move(visible[i].t, lon, lat)) }
                ?: ToolOutcome.Reason(ToolReason.MOVE_DRAG)
            RouteTool.ADD -> {
                val seg = floor(s.at).toInt().coerceIn(0, maxOf(0, last - 1))
                if (!isSegment(visible, s.starts, seg)) return ToolOutcome.Reason(ToolReason.GAP)
                val a = visible[seg]
                val b = visible[seg + 1]
                val f = s.at - seg
                // A knob on a recorded point would stack the new point on it.
                if (s.place == null && (f <= 0 || f >= 1)) return ToolOutcome.Reason(ToolReason.ON_POINT)
                val (lon, lat) = s.place ?: along(a, b, f)
                out(EditRouteOps.addBetween(a, b, lon, lat, s.recorded), ToolReason.NO_ROOM)
            }
        }
    }

    /** The place a fraction [f] of the way from [a] to [b]. */
    fun along(a: RoutePoint, b: RoutePoint, f: Double): Pair<Double, Double> =
        a.lon + (b.lon - a.lon) * f to a.lat + (b.lat - a.lat) * f

    /** The map's drawing for a tool's state and what Apply would do; [active] is the range knob ‹
     *  and › move. A split already made is drawn whichever tool is chosen. */
    fun drawing(s: ToolState, outcome: ToolOutcome, active: RangeKnob): ToolDrawing {
        val visible = s.visible
        val starts = s.starts
        val lo = s.lo
        val hi = s.hi
        val last = visible.size - 1
        fun lonLat(i: Int) = visible[i].lon to visible[i].lat
        s.splitAt?.let { t ->
            val i = visible.indexOfFirst { it.t == t }
            return if (i >= 0) ToolDrawing(second = i, knobs = listOf(ToolDrawing.Knob(i, false))) else ToolDrawing()
        }
        val op = (outcome as? ToolOutcome.Op)?.op
        val i = jsRound(s.at).coerceIn(0, maxOf(0, last))
        return when (s.tool) {
            RouteTool.CHOP, RouteTool.BRIDGE, RouteTool.BREAK -> {
                val knobs = if (lo == hi) listOf(ToolDrawing.Knob(lo, true))
                else listOf(ToolDrawing.Knob(lo, active == RangeKnob.LO), ToolDrawing.Knob(hi, active == RangeKnob.HI))
                when {
                    op == null -> ToolDrawing(knobs = knobs)
                    s.tool == RouteTool.CHOP -> ToolDrawing(
                        removed = listOfNotNull(if (lo > 0) 0..lo - 1 else null, if (hi < last) hi + 1..last else null),
                        knobs = knobs,
                    )
                    else -> ToolDrawing(
                        removed = if (hi - lo >= 2) listOf(lo + 1..hi - 1) else emptyList(),
                        dimmed = if (hi - lo >= 2) emptyList() else listOf(lo),
                        added = if (s.tool == RouteTool.BRIDGE) listOf(listOf(lonLat(lo), lonLat(hi))) else emptyList(),
                        knobs = knobs,
                    )
                }
            }
            RouteTool.SPLIT -> ToolDrawing(second = if (op != null) i else null, knobs = listOf(ToolDrawing.Knob(i, true)))
            RouteTool.DELETE -> {
                val knobs = listOf(ToolDrawing.Knob(i, true))
                if (op == null) ToolDrawing(knobs = knobs)
                else ToolDrawing(
                    removed = listOf(i..i),
                    added = if (isSegment(visible, starts, i - 1) && isSegment(visible, starts, i)) listOf(listOf(lonLat(i - 1), lonLat(i + 1))) else emptyList(),
                    knobs = knobs,
                    cross = i,
                )
            }
            RouteTool.MOVE -> {
                val knobs = listOf(ToolDrawing.Knob(i, true))
                val to = s.moveTo ?: return ToolDrawing(knobs = knobs)
                ToolDrawing(removed = listOf(i..i), added = listOf(movedLine(visible, starts, i, to)), knobs = knobs, ghost = to)
            }
            RouteTool.ADD -> {
                val add = op as? EditOp.Add ?: return ToolDrawing()
                val seg = floor(s.at).toInt().coerceIn(0, maxOf(0, last - 1))
                val at = add.lon to add.lat
                if (s.place == null) ToolDrawing(ghost = at)
                else ToolDrawing(dimmed = listOf(seg), added = listOf(listOf(lonLat(seg), at, lonLat(seg + 1))), ghost = at)
            }
        }
    }

    /** The point at [i] moved to [to], with the line to its neighbours in its stretch. */
    fun movedLine(visible: List<RoutePoint>, starts: List<Int>, i: Int, to: Pair<Double, Double>): List<Pair<Double, Double>> {
        val before = if (i == 0 || i in starts) emptyList() else listOf(visible[i - 1].lon to visible[i - 1].lat)
        val after = if (i == visible.size - 1 || (i + 1) in starts) emptyList() else listOf(visible[i + 1].lon to visible[i + 1].lat)
        return before + listOf(to) + after
    }

    fun knobToTime(visible: List<RoutePoint>, pos: Double): PointKnob {
        val i = floor(pos).toInt().coerceIn(0, visible.size - 1)
        return PointKnob(visible[i].t, (pos - i).coerceIn(0.0, 1.0))
    }

    /** The knob's position in [visible]: on the first point at or after its time, the fraction
     *  kept only while that point is its own. */
    fun knobFromTime(visible: List<RoutePoint>, k: PointKnob): Double {
        val last = visible.size - 1
        val i = visible.indexOfFirst { it.t >= k.t }.let { if (it < 0) last else it }
        return minOf(last.toDouble(), i + if (visible[i].t == k.t) k.f else 0.0)
    }

    /** Where a tool's one knob sits for [pos], the middle of the track when it hasn't been moved:
     *  on a point, or for a [smooth] knob inside a segment (the middle of the one starting or else
     *  ending there), so Add point never starts on a recorded point. */
    fun placeKnob(visible: List<RoutePoint>, starts: List<Int>, smooth: Boolean, pos: Double?): Double {
        val last = (visible.size - 1).toDouble()
        val at = (pos ?: (last / 2)).coerceIn(0.0, maxOf(0.0, last))
        if (!smooth) return jsRound(at).toDouble()
        if (at != floor(at)) return at
        val i = at.toInt()
        return when {
            isSegment(visible, starts, i) -> at + 0.5
            isSegment(visible, starts, i - 1) -> at - 0.5
            else -> at
        }
    }

    /** The readout's distance and time at a knob: a point's own, or for a knob inside a segment
     *  the share of the way between its ends. `seg` is the point it sits on or after. */
    data class Readout(val seg: Int, val distance: Double, val time: Double)

    fun knobReadout(visible: List<RoutePoint>, distances: DoubleArray, pos: Double): Readout {
        val last = visible.size - 1
        val seg = floor(pos).toInt().coerceIn(0, maxOf(0, last - 1))
        val f = pos - seg
        if (f <= 0 || last == 0) return Readout(seg, distances[seg], visible[seg].t.toDouble())
        return Readout(
            seg,
            distances[seg] + (distances[seg + 1] - distances[seg]) * f,
            visible[seg].t + (visible[seg + 1].t - visible[seg].t) * f,
        )
    }
}
