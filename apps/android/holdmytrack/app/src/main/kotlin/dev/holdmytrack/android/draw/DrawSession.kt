package dev.holdmytrack.android.draw

import kotlin.math.roundToInt

/** What the drawing becomes once saved. */
enum class DrawKind { PLAN, TRACK }

/** What the sheet is for: looking at the route, adding points at its end, or changing it. */
enum class DrawMode { VIEW, ADD, EDIT }

/** What Apply does on Edit route: a new point on the route, the point picked moved, or taken out. */
enum class EditTool { INSERT, MOVE, DELETE }

/** The way the next point is joined: along [kind], or straight with null. */
data class Joining(val kind: PathKind? = PathKind.TRAILS) {
    val leg: Leg get() = kind?.let { Leg.Along(it) } ?: Leg.Straight
}

/**
 * The editor's route as a value: the drawing with its undo and redo, the mode, and on Edit
 * route the tool, the point picked and where the dot took it. Each function returns the next one.
 */
data class DrawSession(
    val drawing: Drawing = Drawing(),
    val past: List<Drawing> = emptyList(),
    val future: List<Drawing> = emptyList(),
    val joining: Joining = Joining(),
    val mode: DrawMode = DrawMode.ADD,
    val tool: EditTool = EditTool.MOVE,
    /** The point picked, kept inside the drawing; for Insert, the leg after it. */
    val focused: Int = 0,
    /** Where the dot was taken to: the point's new place, or the place a new one goes on the route
     *  nearest to. Null with nothing for Apply to place. */
    val aim: Place? = null,
    /** Where the dot was for the last Add point: a path found may have moved the point off it. */
    val addedAt: Place? = null,
) {
    val points: List<Place> get() = drawing.points
    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()
    val canView: Boolean get() = points.size > 1
    val canEdit: Boolean get() = points.isNotEmpty()
    val canReverse: Boolean get() = points.size > 1
    val canClear: Boolean get() = points.isNotEmpty()
    val canInsert: Boolean get() = drawing.legs.any { it != Leg.Gap }

    private fun on(tool: EditTool) = mode == DrawMode.EDIT && this.tool == tool

    /** The point drawn as the current one, or -1: the one picked, or the last, which the next joins. */
    val current: Int
        get() = when {
            mode == DrawMode.VIEW -> -1
            mode == DrawMode.ADD -> points.lastIndex
            tool == EditTool.INSERT && spot != null -> -1
            else -> focused
        }

    /** Whether the map's dot shows. */
    val aims: Boolean get() = mode != DrawMode.VIEW && !on(EditTool.DELETE)

    /** Where the dot belongs on Edit route. */
    val dotAt: Place? get() = if (mode == DrawMode.EDIT) aim ?: points.getOrNull(focused) else null

    /** The points beside what the tool works on. */
    val neighbours: List<Place>
        get() = when {
            mode != DrawMode.EDIT -> emptyList()
            tool == EditTool.INSERT -> listOfNotNull(points.getOrNull(focused), points.getOrNull(focused + 1))
            else -> listOfNotNull(points.getOrNull(focused - 1), points.getOrNull(focused + 1))
        }

    /** The points the dot is joined to. */
    val aimsFrom: List<Place>
        get() = when {
            mode == DrawMode.ADD -> listOfNotNull(points.lastOrNull())
            carries -> neighbours
            else -> emptyList()
        }

    /** The point picked is away from its place, waiting for Apply. */
    val carries: Boolean get() = on(EditTool.MOVE) && aim != null

    /** Where on the route Insert puts a point, or null when it would put none. */
    val spot: Spot? by lazy(LazyThreadSafetyMode.NONE) { if (on(EditTool.INSERT)) aim?.let { drawing.onRoute(it, focused) } else null }

    val canApply: Boolean
        get() = mode == DrawMode.EDIT && when (tool) {
            EditTool.INSERT -> spot != null
            EditTool.MOVE -> aim != null
            EditTool.DELETE -> points.isNotEmpty()
        }

    /** The dot taken to [at]: Move carries its point there and Insert slides the new one along the
     *  route, within [reach] meters of a point being on it. */
    fun aimedAt(at: Place, reach: Double): DrawSession = when {
        on(EditTool.MOVE) -> copy(aim = at.takeIf { Drawing.meters(points[focused], at) > reach })
        on(EditTool.INSERT) -> {
            val spot = drawing.onRoute(at, focused)
            val on = spot == null || listOf(spot.leg, spot.leg + 1).any { Drawing.meters(points[it], spot.at) <= reach }
            if (on) copy(aim = null) else copy(aim = at, focused = spot!!.leg)
        }
        else -> this
    }

    /** A tap at [at] on the map while adding or editing, [reach] meters being how near a point it still means it: Edit route
     *  with that point picked, or null for a tap that brings its place under the dot. Insert has no
     *  point to pick, so every tap does. */
    fun tapped(at: Place, reach: Double): DrawSession? {
        if (mode == DrawMode.VIEW || on(EditTool.INSERT)) return null
        val hit = drawing.nearest(at)?.takeIf { Drawing.meters(points[it], at) <= reach } ?: return null
        return (if (mode == DrawMode.EDIT) this else edit(at)).focus(hit)
    }

    /** Edit route, on the point nearest [near] and ready to move it. */
    fun edit(near: Place?): DrawSession {
        if (mode == DrawMode.EDIT || !canEdit) return this
        return copy(mode = DrawMode.EDIT, tool = EditTool.MOVE, addedAt = null).focus(near?.let(drawing::nearest) ?: points.lastIndex)
    }

    /** Add points; what wasn't applied is dropped. */
    fun adding(): DrawSession = copy(mode = DrawMode.ADD, aim = null)

    /** View, the route as it is; what wasn't applied is dropped. */
    fun viewing(): DrawSession = if (!canView) this else copy(mode = DrawMode.VIEW, aim = null)

    fun with(tool: EditTool): DrawSession =
        if (tool == this.tool || (tool == EditTool.INSERT && !canInsert)) this else copy(tool = tool).focus(focused)

    /** Point [index] picked, or for Insert the leg after it, halfway along. What wasn't applied is dropped. */
    fun focus(index: Int): DrawSession {
        if (!on(EditTool.INSERT)) return copy(focused = index.coerceIn(0, maxOf(0, points.lastIndex)), aim = null)
        val leg = index.coerceIn(0, drawing.legs.lastIndex)
        return copy(focused = leg, aim = drawing.halfway(leg))
    }

    private fun changed(next: Drawing): DrawSession =
        if (next == drawing) this else copy(drawing = next, past = past + drawing, future = emptyList())

    /** On what's left of the drawing: Add points with no point, Move with nowhere to insert. */
    private fun fitted(focus: Int): DrawSession = when {
        points.isEmpty() -> adding().copy(focused = 0)
        on(EditTool.INSERT) && !canInsert -> copy(tool = EditTool.MOVE).focus(focus)
        else -> focus(focus)
    }

    /** A new last point at [at], or nothing within [reach] meters of the last one or of where it was put. */
    fun add(at: Place, reach: Double = 0.0): DrawSession {
        if (listOfNotNull(points.lastOrNull(), addedAt).any { Drawing.meters(it, at) <= reach }) return this
        val next = changed(drawing.add(at, joining.leg))
        return if (next.points.size == points.size) this else next.copy(addedAt = at)
    }

    /** The slider let go at [value], 1 being the first point: the nearest one, or for Insert, whose
     *  knob sits between two, the leg it's on. */
    fun slid(value: Float): DrawSession = focus((if (on(EditTool.INSERT)) value.toInt() else value.roundToInt()) - 1)

    /** Apply: the tool's step. The tool stays, on the point placed or the one before the one deleted. */
    fun apply(): DrawSession = when {
        !canApply -> this
        tool == EditTool.MOVE -> changed(drawing.move(focused, aim!!)).focus(focused)
        tool == EditTool.DELETE -> changed(drawing.remove(focused)).fitted(focused - 1)
        // The dot is on the new point, so nothing waits until it's taken on.
        else -> spot!!.let { changed(drawing.insert(it)).copy(focused = it.leg + 1, aim = null) }
    }

    /** The whole route the other way, the same point or leg still picked. */
    fun reverse(): DrawSession =
        if (!canReverse) this
        else changed(drawing.reversed()).copy(addedAt = null).focus((if (on(EditTool.INSERT)) drawing.legs.lastIndex else points.lastIndex) - focused)

    /** Every point gone, to start again. */
    fun clear(): DrawSession = if (!canClear) this else changed(Drawing()).copy(addedAt = null).fitted(0)

    fun undo(): DrawSession = if (!canUndo) this else restored(past.last(), past.dropLast(1), listOf(drawing) + future)
    fun redo(): DrawSession = if (!canRedo) this else restored(future.first(), past + drawing, future.drop(1))

    private fun restored(next: Drawing, past: List<Drawing>, future: List<Drawing>): DrawSession =
        copy(drawing = next, past = past, future = future, addedAt = null).fitted(focused)

    /** The server's [answers], in every drawing Undo and Redo hold too: no step of its own. */
    fun answered(answers: Map<PathAsk, PathAnswer>): DrawSession =
        copy(drawing = drawing.answered(answers), past = past.map { it.answered(answers) }, future = future.map { it.answered(answers) })

    fun retry(): DrawSession = copy(drawing = drawing.retried())
}
