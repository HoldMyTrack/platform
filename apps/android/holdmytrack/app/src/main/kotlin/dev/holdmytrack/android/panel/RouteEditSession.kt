package dev.holdmytrack.android.panel

import dev.holdmytrack.android.net.RouteEdit
import dev.holdmytrack.android.net.RoutePoint

/**
 * One Edit route session (`docs/SPEC.md` FR-5.7, FR-5.9), the web's RouteEditor and iOS's
 * RouteEditSession less their views: the recorded points, the edit saved on them, the steps taken
 * since, the tool picked and its knobs ([RouteTools]). A range tool's knobs are held as the times
 * of the points they sit on, null being "at that end", and a point tool's knob as a [PointKnob],
 * so an edit elsewhere never moves them. Split is a step, so Undo takes it back, but it isn't part
 * of the edit: Save sends [splitAt] beside [pending]. One split a session; once it's made the
 * other tools and the knobs wait for Undo, since the edit applies to both parts.
 */
class RouteEditSession(
    val points: List<RoutePoint>,
    /** Where each stretch starts in [points]. */
    val starts: List<Int> = listOf(0),
    val base: RouteEdit?,
) {
    private val recorded = points.mapTo(HashSet()) { it.t }

    var ops: List<EditOp> = emptyList()
        private set
    var tool = RouteTool.CHOP
        private set
    private var knobLo: Long? = null
    private var knobHi: Long? = null

    /** The range knob ‹ and › move: the one last dragged, tapped or stepped. */
    var active = RangeKnob.LO
        private set

    /** The point tools' one knob; null puts it in the middle of the track. */
    private var pointKnob: PointKnob? = null

    /** Add point: where the map was tapped. */
    var place: Pair<Double, Double>? = null
        private set

    /** Move point: the point dragged, by time, and where it was let go. */
    private var moved: Pair<Long, Pair<Double, Double>>? = null

    /** The points as the session's edit leaves them, with where each stretch starts in them;
     *  replayed once per change of [ops], since a knob's drag asks for it on every step. */
    val stretched: Stretched
        get() {
            val ops = ops
            replayed?.let { (from, result) -> if (from === ops) return result }
            return EditRouteOps.applyStretched(points, starts, EditRouteOps.fold(base, ops)).also { replayed = ops to it }
        }
    private var replayed: Pair<List<EditOp>, Stretched>? = null

    /** Whether the session changed anything: what Save sends, and the tab's dot. */
    val changed: Boolean get() = ops.isNotEmpty()

    /** The whole edit to send, null to go back to the track as recorded. */
    val pending: RouteEdit? get() = EditRouteOps.fold(base, ops).takeUnless { it.isEmpty }

    /** The time to split the track at, sent beside [pending]. */
    val splitAt: Long? get() = EditRouteOps.splitPoint(ops)

    /** Whether Reset has anything to take back. */
    val canReset: Boolean get() = !EditRouteOps.fold(base, ops).isEmpty && splitAt == null

    /** With a split made, the knobs wait for it to be undone, as every other edit does. */
    val locked: Boolean get() = splitAt != null

    /** The range knobs' indices in [visible]: the first point at or after the low knob's time,
     *  the last at or before the high one's. */
    fun knobs(visible: List<RoutePoint>): Pair<Int, Int> {
        val last = visible.size - 1
        val lo = knobLo?.let { t -> visible.indexOfFirst { it.t >= t }.coerceAtLeast(0) } ?: 0
        val found = knobHi?.let { t -> visible.indexOfLast { it.t <= t } } ?: last
        return lo to maxOf(lo, if (found < 0) last else found)
    }

    /** The tool and its knobs over the visible points: one replay of the edit. */
    fun state(): ToolState {
        val stretched = stretched
        val visible = stretched.points
        val (lo, hi) = knobs(visible)
        val movedIndex = moved?.let { (t, _) -> visible.indexOfFirst { it.t == t } } ?: -1
        val at = if (movedIndex >= 0) movedIndex.toDouble()
        else RouteTools.placeKnob(visible, stretched.starts, tool.isSmooth, pointKnob?.let { RouteTools.knobFromTime(visible, it) })
        return ToolState(
            tool, visible, stretched.starts, lo, hi, at, place,
            moveTo = if (movedIndex >= 0) moved?.second else null,
            splitAt = splitAt,
            recorded = recorded,
        )
    }

    fun pick(next: RouteTool) {
        tool = next
        place = null
        moved = null
    }

    /** The slider moved the range knobs to indices [lo] and [hi]; the one that moved is the one ‹
     *  and › move next. */
    fun setKnobs(lo: Int, hi: Int) {
        val visible = stretched.points
        if (visible.size < 2 || locked) return
        val (was, _) = knobs(visible)
        val l = lo.coerceIn(0, visible.size - 1)
        val h = hi.coerceIn(l, visible.size - 1)
        knobLo = if (l == 0) null else visible[l].t
        knobHi = if (h == visible.size - 1) null else visible[h].t
        active = if (l != was) RangeKnob.LO else RangeKnob.HI
    }

    private fun setKnob(which: RangeKnob, i: Int, visible: List<RoutePoint>) {
        if (i !in visible.indices) return
        when (which) {
            RangeKnob.LO -> knobLo = if (i == 0) null else visible[i].t
            RangeKnob.HI -> knobHi = if (i == visible.size - 1) null else visible[i].t
        }
        active = which
    }

    /** The point tools' knob onto [pos], which drops a tapped place or a dragged point. */
    fun setAt(pos: Double) {
        val visible = stretched.points
        if (visible.isEmpty() || locked) return
        pointKnob = RouteTools.knobToTime(visible, pos)
        place = null
        moved = null
    }

    /** ‹ ([dir] -1) or ›: the active range knob, or the point knob, one step. */
    fun step(dir: Int) {
        if (locked) return
        val s = state()
        if (tool.isRange) {
            val pos = if (active == RangeKnob.LO) s.lo else s.hi
            val (lower, upper) = if (active == RangeKnob.LO) 0 to s.hi else s.lo to s.visible.size - 1
            val next = RouteTools.step(s.visible, s.starts, false, pos.toDouble(), dir, lower.toDouble(), upper.toDouble())
            setKnob(active, next.toInt(), s.visible)
        } else {
            setAt(RouteTools.step(s.visible, s.starts, tool.isSmooth, s.at, dir))
        }
    }

    /** A tap on the map at [lon]/[lat]: the nearer range knob, or the point knob, to the nearest
     *  point; Add point's knob to the nearest place on the line, the point going where the tap was. */
    fun tap(lon: Double, lat: Double) {
        if (locked) return
        val s = state()
        if (s.visible.size < 2) return
        if (tool.isRange) {
            val i = RouteTools.nearest(s.visible, s.starts, false, lon, lat).toInt()
            setKnob(RouteTools.tapKnob(s.lo, s.hi, i), i, s.visible)
        } else {
            setAt(RouteTools.nearest(s.visible, s.starts, tool.isSmooth, lon, lat))
            if (tool.isSmooth) place = lon to lat
        }
    }

    /** Move point let go: the point at [t] goes to [lon]/[lat] once Apply is pressed. */
    fun drag(t: Long, lon: Double, lat: Double) {
        if (tool != RouteTool.MOVE || locked) return
        place = null
        moved = t to (lon to lat)
    }

    /** Apply: the tool's op, when it has one. A range tool's knobs go back to the ends; a point
     *  tool's stays, so the next point is a step away. */
    fun apply() {
        val s = state()
        val op = (RouteTools.outcome(s) as? ToolOutcome.Op)?.op ?: return
        if (!tool.isRange) pointKnob = RouteTools.knobToTime(s.visible, s.at)
        ops = ops + op
        if (tool.isRange) toEnds()
        place = null
        moved = null
    }

    fun reset() {
        ops = ops + EditOp.Reset
        toEnds()
        place = null
        moved = null
    }

    fun undo() {
        if (ops.isEmpty()) return
        ops = ops.dropLast(1)
        toEnds()
        place = null
        moved = null
    }

    private fun toEnds() {
        knobLo = null
        knobHi = null
        active = RangeKnob.LO
    }
}

/** What the editor's overlay draws for a [ToolDrawing], the web's routeEdit.ts `editFeatures`: a
 *  line per run of segments with one role (kept, second, removed), the lines Apply adds, every
 *  point with whether Apply removes it, the knobs, and a point put somewhere new or deleted. */
data class RouteEditShape(
    val lines: List<Pair<String, List<Pair<Double, Double>>>>,
    val points: List<Pair<RoutePoint, Boolean>>,
    val knobs: List<Pair<RoutePoint, Boolean>>,
    val ghost: Pair<Double, Double>?,
    val cross: RoutePoint?,
    /** The active knob stands out in its own colour: the drawing editor's current point. */
    val marksCurrent: Boolean = false,
) {
    companion object {
        /** [visible], its stretches starting at [starts] and no line crossing from one to the
         *  next (ADR-0050), drawn as [drawing] says. */
        fun of(visible: List<RoutePoint>, starts: List<Int>, drawing: ToolDrawing): RouteEditShape {
            fun removed(i: Int) = drawing.removed.any { i in it }
            fun role(j: Int) = when {
                removed(j) || removed(j + 1) || j in drawing.dimmed -> "removed"
                drawing.second != null && j >= drawing.second -> "second"
                else -> "kept"
            }
            val lines = mutableListOf<Pair<String, List<Pair<Double, Double>>>>()
            for (run in EditRouteOps.stretchRuns(starts, 0, visible.size - 1)) {
                if (run.last <= run.first) continue
                var from = run.first
                for (j in run.first until run.last) {
                    if (j + 1 == run.last || role(j + 1) != role(j)) {
                        lines += role(j) to visible.subList(from, j + 2).map { it.lon to it.lat }
                        from = j + 1
                    }
                }
            }
            for (line in drawing.added) if (line.size >= 2) lines += "added" to line
            return RouteEditShape(
                lines = lines,
                points = visible.mapIndexed { i, p -> p to removed(i) },
                knobs = drawing.knobs.filter { it.i in visible.indices }.map { visible[it.i] to it.active },
                ghost = drawing.ghost,
                cross = drawing.cross?.let { visible.getOrNull(it) },
            )
        }
    }
}
