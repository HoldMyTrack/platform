package dev.holdmytrack.android.draw

/** What the drawing becomes once saved. */
enum class DrawKind { PLAN, TRACK }

/** The Route tab's two modes: points added at the end, or one point worked on. */
enum class DrawMode { ADD, POINT }

/** A point being placed: the map moves under the dot until Place here or Cancel. */
enum class Placing { MOVE, INSERT }

/** The way the next point is joined: along [kind], or straight with null. */
data class Joining(val kind: PathKind? = PathKind.TRAILS) {
    val leg: Leg get() = kind?.let { Leg.Along(it) } ?: Leg.Straight
}

/**
 * The editor's Route tab as a value: the drawing with its undo and redo, the mode, the focused
 * point and what is being placed. Each function returns the next one.
 */
data class DrawSession(
    val drawing: Drawing = Drawing(),
    val past: List<Drawing> = emptyList(),
    val future: List<Drawing> = emptyList(),
    val joining: Joining = Joining(),
    val mode: DrawMode = DrawMode.ADD,
    /** The point worked on; kept inside the drawing. */
    val focused: Int = 0,
    val placing: Placing? = null,
) {
    val points: List<Place> get() = drawing.points
    val canUndo: Boolean get() = past.isNotEmpty() && placing == null
    val canRedo: Boolean get() = future.isNotEmpty() && placing == null

    /** Whether the map's dot shows: where the next point goes. */
    val aims: Boolean get() = mode == DrawMode.ADD || placing != null

    /** The points the dot is joined to while aiming. */
    val aimsFrom: List<Place>
        get() = when (placing) {
            null -> if (mode == DrawMode.ADD) listOfNotNull(points.lastOrNull()) else emptyList()
            Placing.MOVE -> listOfNotNull(points.getOrNull(focused - 1), points.getOrNull(focused + 1))
            Placing.INSERT -> listOfNotNull(points.getOrNull(focused), points.getOrNull(focused + 1))
        }

    private fun changed(next: Drawing, focus: Int): DrawSession {
        if (next == drawing) return copy(placing = null)
        return copy(drawing = next, past = past + drawing, future = emptyList(), placing = null).focus(focus)
    }

    fun focus(index: Int): DrawSession = copy(focused = index.coerceIn(0, maxOf(0, points.lastIndex)))

    fun withMode(next: DrawMode): DrawSession = when {
        next == mode || (next == DrawMode.POINT && points.isEmpty()) -> this
        // Point opens on the point added last.
        next == DrawMode.POINT -> copy(mode = next, placing = null).focus(points.lastIndex)
        else -> copy(mode = next, placing = null)
    }

    fun add(at: Place): DrawSession = changed(drawing.add(at, joining.leg), points.size)

    fun place(what: Placing): DrawSession = if (points.isEmpty()) this else copy(placing = what)
    fun cancelPlacing(): DrawSession = copy(placing = null)

    /** Place here: the focused point moved to [at], or a new one there after it, focused in turn. */
    fun placeAt(at: Place): DrawSession = when (placing) {
        null -> this
        Placing.MOVE -> changed(drawing.move(focused, at), focused)
        Placing.INSERT -> changed(drawing.insertAfter(focused, at), focused + 1)
    }

    /** Without the focused point, the one before it focused. With no point left, back to Add. */
    fun delete(): DrawSession {
        if (points.isEmpty()) return this
        val next = changed(drawing.remove(focused), focused - 1)
        return if (next.points.isEmpty()) next.copy(mode = DrawMode.ADD) else next
    }

    fun undo(): DrawSession = if (!canUndo) this else restored(past.last(), past.dropLast(1), listOf(drawing) + future)
    fun redo(): DrawSession = if (!canRedo) this else restored(future.first(), past + drawing, future.drop(1))

    private fun restored(next: Drawing, past: List<Drawing>, future: List<Drawing>): DrawSession {
        val back = copy(drawing = next, past = past, future = future).focus(focused)
        return if (next.points.isEmpty()) back.copy(mode = DrawMode.ADD) else back
    }

    /** The server's [answers], in every drawing Undo and Redo hold too: no step of its own. */
    fun answered(answers: Map<PathAsk, PathAnswer>): DrawSession =
        copy(drawing = drawing.answered(answers), past = past.map { it.answered(answers) }, future = future.map { it.answered(answers) })

    fun retry(): DrawSession = copy(drawing = drawing.retried())
}
