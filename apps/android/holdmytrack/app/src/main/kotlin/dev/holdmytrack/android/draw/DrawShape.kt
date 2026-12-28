package dev.holdmytrack.android.draw

import dev.holdmytrack.android.net.RoutePoint
import dev.holdmytrack.android.panel.RouteEditShape

/** A drawing as the route editor's overlay draws one: a leg waiting for its path dashed, as is one
 *  Apply replaces, and a knob at each point, the current one larger and in blue, the one Delete takes out crossed and none on View, or small rings past [MAX_KNOBS] of them. */
object DrawShape {
    private const val MAX_KNOBS = 150

    fun of(session: DrawSession): RouteEditShape {
        val d = session.drawing
        val deleted = if (session.mode == DrawMode.EDIT && session.tool == EditTool.DELETE) session.focused else -1
        val replaced = if (deleted >= 0 || session.carries) setOf(session.focused - 1, session.focused) else emptySet()
        val lines = d.legs.mapIndexedNotNull { i, leg ->
            if (leg == Leg.Gap) null else (if (leg.waits || i in replaced) "removed" else "kept") to d.legLine(i).map { it.lon to it.lat }
        }
        val points = d.points.mapIndexed { i, p -> RoutePoint(p.lon, p.lat, i.toLong()) }
        val current = if (deleted >= 0) -1 else session.current
        return RouteEditShape(
            lines = lines,
            points = points.map { it to false },
            knobs = points.filterIndexed { i, _ -> i != deleted && session.mode != DrawMode.VIEW && (i == current || points.size <= MAX_KNOBS) }.map { it to (it.t.toInt() == current) },
            ghost = null,
            cross = points.getOrNull(deleted),
            marksCurrent = true,
        )
    }
}
