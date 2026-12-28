package dev.holdmytrack.android.panel

import dev.holdmytrack.android.draw.Drawing
import dev.holdmytrack.android.draw.Place
import dev.holdmytrack.android.net.RouteEdit
import dev.holdmytrack.android.net.RoutePoint

/** What the sheet is for: looking at the route, or changing it with one of its tools. */
enum class RouteMode { VIEW, EDIT }

/**
 * One Edit route session (`docs/SPEC.md` FR-5.7, FR-5.9): the recorded points, the edit saved on
 * them, the steps taken since and those undone, the mode, the tool and its knobs ([RouteTools]). A
 * range tool's knobs are held as the times of the points they sit on, null being "at that end", and
 * a point tool's as a [PointKnob], so an edit elsewhere never moves them. Split is a step,
 * so Undo takes it back, but it isn't part of the edit: Save sends [splitAt] beside [pending]. One
 * split a session; once it's made the other tools and the knobs wait for Undo, since the edit
 * applies to both parts.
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
    private var undone: List<EditOp> = emptyList()

    var mode = RouteMode.VIEW
        private set

    /** View keeps it and uses none. Chop comes first: the map can be moved under it without
     *  carrying a point off. */
    var tool = RouteTool.CHOP
        private set

    /** The tool in hand works on the section between two knobs. */
    val onSection: Boolean get() = mode == RouteMode.EDIT && tool.isRange

    /** The tool in hand works at one point. */
    val onPoint: Boolean get() = mode == RouteMode.EDIT && !tool.isRange

    private var knobLo: Long? = null
    private var knobHi: Long? = null

    /** The range knob ‹ and › move: the one last dragged, tapped or stepped. */
    var active = RangeKnob.LO
        private set

    /** The point tools' one knob; null puts it in the middle of the track. */
    private var pointKnob: PointKnob? = null

    /** Insert just put the knob's point there: nothing more goes in until the dot or the knob is taken on. */
    private var rests = false

    /** Move: where the dot carried the point picked, waiting for Apply. */
    private var moved: Place? = null

    /** The points as the session's edit leaves them, with where each stretch starts in them;
     *  replayed once per change of [ops], since a knob's drag asks for it on every step. */
    val stretched: Stretched
        get() {
            val ops = ops
            replayed?.let { (from, result) -> if (from === ops) return result }
            return EditRouteOps.applyStretched(points, starts, EditRouteOps.fold(base, ops)).also { replayed = ops to it }
        }
    private var replayed: Pair<List<EditOp>, Stretched>? = null

    /** Whether the session changed anything: what Save sends. */
    val changed: Boolean get() = ops.isNotEmpty()

    val canRedo: Boolean get() = undone.isNotEmpty()

    /** The whole edit to send, null to go back to the track as recorded. */
    val pending: RouteEdit? get() = EditRouteOps.fold(base, ops).takeUnless { it.isEmpty }

    /** The time to split the track at, sent beside [pending]. */
    val splitAt: Long? get() = EditRouteOps.splitPoint(ops)

    /** Whether Reset has anything to take back. */
    val canReset: Boolean get() = !EditRouteOps.fold(base, ops).isEmpty && splitAt == null

    /** With a split made, the knobs wait for it to be undone, as every other edit does. */
    val locked: Boolean get() = splitAt != null

    /** Whether the map's dot shows: it carries a point, or slides a new one along the route. */
    val aims: Boolean get() = onPoint && !locked && (tool == RouteTool.MOVE || tool == RouteTool.ADD)

    /** The point picked is away from its place, waiting for Apply. */
    val carries: Boolean get() = moved != null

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
        val pos = pointKnob?.let { RouteTools.knobFromTime(visible, it) }
        val at = if (rests && pos != null) pos else RouteTools.placeKnob(visible, stretched.starts, tool.isSmooth, pos)
        return ToolState(
            tool, visible, stretched.starts, lo, hi, at,
            moveTo = moved?.let { it.lon to it.lat },
            splitAt = splitAt,
            recorded = recorded,
        )
    }

    /** Where the dot belongs for [s]: on the point picked, where it was carried to, or where a new
     *  one would go. Null without a point tool in hand. */
    fun dotAt(s: ToolState): Place? = when {
        !onPoint || s.visible.isEmpty() -> null
        else -> moved ?: spot(s) ?: place(s.visible[s.at.toInt()])
    }

    /** Insert: the place on the route a new point would go, or null when it would go nowhere. */
    fun spot(s: ToolState): Place? {
        if (!onPoint || s.tool != RouteTool.ADD || locked) return null
        val seg = s.at.toInt()
        if (s.at == seg.toDouble() || seg + 1 >= s.visible.size || seg + 1 in s.starts) return null
        val (lon, lat) = RouteTools.along(s.visible[seg], s.visible[seg + 1], s.at - seg)
        return Place(lon, lat)
    }

    /** The points beside what the tool works on, in its stretch. */
    fun neighbours(s: ToolState): List<Place> {
        val i = s.at.toInt()
        if (spot(s) != null) return listOf(place(s.visible[i]), place(s.visible[i + 1]))
        return listOfNotNull(
            s.visible.getOrNull(i - 1)?.takeIf { i !in s.starts },
            s.visible.getOrNull(i + 1)?.takeIf { i + 1 !in s.starts },
        ).map(::place)
    }

    private fun place(p: RoutePoint) = Place(p.lon, p.lat)

    /** Whether to look or to change; what wasn't applied is dropped, and a point tool starts at the
     *  point nearest [near]. */
    fun switch(next: RouteMode, near: Place? = null) = take(near) { mode = next }

    /** The tool to work with; what wasn't applied is dropped. The first point tool after a range
     *  tool starts at the point nearest [near], and one after another stays on the same point. */
    fun pick(next: RouteTool, near: Place? = null) = take(near) { tool = next }

    /** Whether the map goes back to all of the route once the mode or the tool changed from [was],
     *  in hand at one point if [wasOnPoint]. A point tool came close to its point. Edit's sheet is
     *  taller than View's, so a route that was all in sight ([sawAll]) is brought back above it, and
     *  a part looked at closely stays. */
    fun reframes(was: RouteMode, wasOnPoint: Boolean, sawAll: Boolean): Boolean =
        !onPoint && (wasOnPoint || (was == RouteMode.VIEW && mode == RouteMode.EDIT && sawAll))

    private fun take(near: Place?, change: () -> Unit) {
        val was = onPoint
        change()
        settle()
        if (onPoint && !was && near != null) setAt(nearest(near))
    }

    /** What wasn't applied is dropped. */
    fun settle() {
        moved = null
        rests = false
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

    /** The point tools' knob onto [pos]; what wasn't applied is dropped. */
    fun setAt(pos: Double) {
        val visible = stretched.points
        if (visible.isEmpty() || locked) return
        pointKnob = RouteTools.knobToTime(visible, pos)
        settle()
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

    private fun nearest(at: Place): Double {
        val s = stretched
        return RouteTools.nearest(s.points, s.starts, tool.isSmooth, at.lon, at.lat)
    }

    /** A tap on the map at [at]: a range tool's nearer knob goes to the nearest point, and so does
     *  the point Split and Delete pick. Move picks one within [reach] meters. False when the tap picks
     *  nothing and brings its place under the dot instead. */
    fun tap(at: Place, reach: Double): Boolean {
        if (locked || mode == RouteMode.VIEW) return true
        val visible = stretched.points
        if (tool == RouteTool.ADD) return false
        val i = nearest(at).toInt()
        if (tool == RouteTool.MOVE && Drawing.meters(place(visible[i]), at) > reach) return false
        if (tool.isRange) {
            val (lo, hi) = knobs(visible)
            setKnob(RouteTools.tapKnob(lo, hi, i), i, visible)
        } else {
            setAt(i.toDouble())
        }
        return true
    }

    /** The dot taken to [at]: Move carries its point there and Insert slides the new one along the
     *  route, within [reach] meters of a point being on it. */
    fun aimedAt(at: Place, reach: Double) {
        if (!aims) return
        val s = state()
        if (tool == RouteTool.MOVE) {
            pointKnob = RouteTools.knobToTime(s.visible, s.at)
            moved = at.takeIf { Drawing.meters(place(s.visible[s.at.toInt()]), at) > reach }
        } else if (!rests || Drawing.meters(place(s.visible[s.at.toInt()]), at) > reach) {
            setAt(nearest(at))
        }
    }

    /** Apply: the tool's op, when it has one. A range tool's knobs go back to the ends; a point
     *  tool's stays, on the point just inserted if it was one, so the next is a step away. */
    fun apply() {
        if (mode == RouteMode.VIEW) return
        val s = state()
        val op = (RouteTools.outcome(s) as? ToolOutcome.Op)?.op ?: return
        if (!tool.isRange) pointKnob = if (op is EditOp.Add) PointKnob(op.t, 0.0) else RouteTools.knobToTime(s.visible, s.at)
        perform(op)
        rests = op is EditOp.Add
    }

    fun reset() = perform(EditOp.Reset)

    private fun perform(op: EditOp) {
        ops = ops + op
        undone = emptyList()
        if (tool.isRange || op == EditOp.Reset) toEnds()
        settle()
    }

    fun undo() {
        val last = ops.lastOrNull() ?: return
        ops = ops.dropLast(1)
        undone = undone + last
        toEnds()
        settle()
    }

    fun redo() {
        val next = undone.lastOrNull() ?: return
        ops = ops + next
        undone = undone.dropLast(1)
        toEnds()
        settle()
    }

    private fun toEnds() {
        knobLo = null
        knobHi = null
        active = RangeKnob.LO
    }

    /** What the map shows of [s]: the route alone on View, elsewhere what Apply would do. The dot's
     *  own part, a line to it from the point's neighbours or from the route, is drawn over the map. */
    fun drawing(s: ToolState, outcome: ToolOutcome): ToolDrawing {
        val drawing = if (mode == RouteMode.VIEW && !locked) ToolDrawing() else RouteTools.drawing(s, outcome, active)
        val i = s.at.toInt()
        return when {
            mode == RouteMode.VIEW -> drawing.copy(knobs = emptyList())
            s.tool.isRange || locked -> drawing
            s.tool == RouteTool.MOVE -> if (carries) ToolDrawing(removed = listOf(i..i)) else ToolDrawing(knobs = listOf(ToolDrawing.Knob(i, true)))
            s.tool == RouteTool.ADD -> ToolDrawing(knobs = if (spot(s) == null) listOf(ToolDrawing.Knob(i, true)) else emptyList())
            // The cross stands for the point Delete takes out.
            drawing.cross != null -> drawing.copy(knobs = emptyList())
            else -> drawing
        }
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
    /** The active knob stands out in its own colour: the current point. */
    val marksCurrent: Boolean = false,
) {
    companion object {
        /** [visible], its stretches starting at [starts] and no line crossing from one to the
         *  next (ADR-0050), drawn as [drawing] says. */
        fun of(visible: List<RoutePoint>, starts: List<Int>, drawing: ToolDrawing, marksCurrent: Boolean = false): RouteEditShape {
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
                marksCurrent = marksCurrent,
            )
        }
    }
}
