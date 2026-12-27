package dev.holdmytrack.android.draw

import dev.holdmytrack.android.net.RoutePoint
import dev.holdmytrack.android.panel.RouteEditShape

/** A drawing as the route editor's overlay draws one: a leg waiting for its path dashed, and a knob
 *  at each point, the focused one larger, or small rings past [MAX_KNOBS] of them. */
object DrawShape {
    private const val MAX_KNOBS = 150

    fun of(session: DrawSession): RouteEditShape {
        val d = session.drawing
        val lines = d.legs.mapIndexedNotNull { i, leg ->
            if (leg == Leg.Gap) null else (if (leg.waits) "removed" else "kept") to d.legLine(i).map { it.lon to it.lat }
        }
        val points = d.points.mapIndexed { i, p -> RoutePoint(p.lon, p.lat, i.toLong()) }
        val focused = if (session.mode == DrawMode.POINT) session.focused else -1
        return RouteEditShape(
            lines = lines,
            points = points.map { it to false },
            knobs = points.filterIndexed { i, _ -> i == focused || points.size <= MAX_KNOBS }.map { it to (it.t.toInt() == focused) },
            ghost = null,
            cross = null,
        )
    }
}
