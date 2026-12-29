package dev.holdmytrack.android.panel

import dev.holdmytrack.android.draw.Place
import dev.holdmytrack.android.net.RouteEdit
import dev.holdmytrack.android.net.RoutePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One Edit route session, What each tool would do is the shared cases' (edit-route-tool.json); this
 *  covers the session around them: the modes, where the knobs and the dot sit and go, Apply, Undo,
 *  Redo and Reset, and the drawing. */
class RouteEditSessionTest {

    /** Five points a second apart along a meridian. */
    private val points = (0 until 5).map { RoutePoint(10.0, 50 + it * 0.001, 1000L * (it + 1)) }

    private fun session(mode: RouteMode = RouteMode.EDIT, base: RouteEdit? = null, starts: List<Int> = listOf(0)) =
        RouteEditSession(points, starts, base).apply { switch(mode) }

    private fun point(tool: RouteTool, base: RouteEdit? = null) = session(base = base).apply { pick(tool) }

    private fun RouteEditSession.outcome() = RouteTools.outcome(state())

    private fun RouteEditSession.shown() = drawing(state(), outcome())

    private fun RouteEditSession.knobs() = knobs(stretched.points)

    private fun RouteEditSession.roles() = RouteEditShape.of(state().visible, state().starts, shown()).lines.map { it.first }

    @Test
    fun `Chop starts with the knobs at the ends and says why it waits`() {
        val s = session()
        assertEquals(RouteTool.CHOP, s.tool)
        assertEquals(0 to 4, s.knobs())
        assertEquals(ToolOutcome.Reason(ToolReason.WHOLE_TRACK), RouteTools.outcome(s.state()))
        assertFalse(s.changed)
    }

    @Test
    fun `applying Chop puts the knobs back and Undo brings the track back`() {
        val s = session()
        s.setKnobs(1, 3)
        s.apply()
        assertEquals(listOf(2000L, 3000L, 4000L), s.stretched.points.map { it.t })
        assertEquals(RouteEdit(keep = 2000L to 4000L), s.pending)
        assertEquals("a range tool's knobs go back to the ends", 0 to 2, s.knobs())
        s.undo()
        assertEquals(5, s.stretched.points.size)
        assertFalse(s.changed)
    }

    @Test
    fun `the knob that moved is the one the arrows step`() {
        val s = session()
        s.setKnobs(0, 3)
        assertEquals(RangeKnob.HI, s.active)
        s.step(-1)
        assertEquals(0 to 2, s.knobs())
        s.setKnobs(1, 2)
        s.step(1)
        s.step(1)
        assertEquals("the start knob stops at the end knob", 2 to 2, s.knobs())
    }

    @Test
    fun `a tap moves the nearer range knob`() {
        val s = session()
        assertTrue(s.tap(Place(10.0001, 50.0031), REACH))
        assertEquals(0 to 3, s.knobs())
        assertEquals(RangeKnob.HI, s.active)
        s.tap(Place(10.0, 50.001), REACH)
        assertEquals(1 to 3, s.knobs())
        assertEquals(RangeKnob.LO, s.active)
    }

    @Test
    fun `a point tool starts in the middle and stays on its point after Apply`() {
        val s = point(RouteTool.DELETE)
        assertEquals(2.0, s.state().at, 0.0)
        s.apply()
        assertEquals(listOf(1000L, 2000L, 4000L, 5000L), s.stretched.points.map { it.t })
        assertEquals("the deleted point's next one", 2.0, s.state().at, 0.0)
        s.undo()
        assertEquals("and back on its own point after Undo", 2.0, s.state().at, 0.0)
    }

    @Test
    fun `it opens on View, which changes nothing`() {
        val s = RouteEditSession(points, listOf(0), null)
        assertEquals(RouteMode.VIEW, s.mode)
        s.apply()
        assertTrue(s.tap(Place(10.0, 50.001), REACH))
        assertFalse(s.changed)
        assertFalse(s.aims)
        assertNull(s.dotAt(s.state()))
        assertEquals(emptyList<ToolDrawing.Knob>(), s.shown().knobs)
    }

    @Test
    fun `a point tool starts nearest the dot, and the next one stays on its point`() {
        val s = session()
        s.pick(RouteTool.MOVE, Place(10.0002, 50.0031))
        assertEquals(3.0, s.state().at, 0.0)
        s.pick(RouteTool.DELETE, Place(10.0, 50.0))
        assertEquals("not where the dot is", 3.0, s.state().at, 0.0)
        s.pick(RouteTool.BRIDGE)
        s.pick(RouteTool.SPLIT, Place(10.0, 50.001))
        assertEquals("nearest the dot again", 1.0, s.state().at, 0.0)
    }

    @Test
    fun `View keeps the tool, and a point tool starts anew after it`() {
        val s = point(RouteTool.DELETE)
        s.switch(RouteMode.VIEW)
        assertFalse(s.onPoint)
        s.switch(RouteMode.EDIT, Place(10.0, 50.001))
        assertEquals(RouteTool.DELETE, s.tool)
        assertEquals(1.0, s.state().at, 0.0)
    }

    @Test
    fun `the map goes back to the whole route after a point, and from View when it was all in sight`() {
        val s = session()
        assertTrue(s.reframes(RouteMode.VIEW, wasOnPoint = false, sawAll = true))
        assertFalse("a part looked at closely stays", s.reframes(RouteMode.VIEW, wasOnPoint = false, sawAll = false))
        assertTrue(s.reframes(RouteMode.EDIT, wasOnPoint = true, sawAll = false))
        assertFalse("another range tool", s.reframes(RouteMode.EDIT, wasOnPoint = false, sawAll = true))
        s.pick(RouteTool.MOVE)
        assertFalse("a point tool comes to its point", s.reframes(RouteMode.VIEW, wasOnPoint = false, sawAll = true))
        s.switch(RouteMode.VIEW)
        assertTrue(s.reframes(RouteMode.EDIT, wasOnPoint = true, sawAll = false))
    }

    @Test
    fun `only Move and Insert have the dot`() {
        val s = session()
        assertEquals(listOf(RouteTool.ADD, RouteTool.MOVE), RouteTool.entries.filter { s.pick(it); s.aims })
    }

    @Test
    fun `Insert slides along the route to the place nearest the dot`() {
        val s = point(RouteTool.ADD)
        assertEquals(2.5, s.state().at, 0.0)
        s.step(1)
        assertEquals(3.5, s.state().at, 0.0)
        assertFalse("a tap picks no point", s.tap(Place(10.001, 50.0015), REACH))
        s.aimedAt(Place(10.001, 50.0015), REACH)
        assertEquals(1.5, s.state().at, 1e-6)
        val spot = s.spot(s.state())!!
        assertEquals("on the route, not under the dot", 10.0, spot.lon, 0.0)
        assertEquals(50.0015, spot.lat, 1e-9)
        assertEquals(listOf(Place(10.0, 50.001), Place(10.0, 50.002)), s.neighbours(s.state()))
        s.setAt(2.0)
        assertEquals("a knob let go on a point moves into the segment after it", 2.5, s.state().at, 0.0)
    }

    @Test
    fun `an inserted point keeps the dot until it's taken on`() {
        val s = point(RouteTool.ADD)
        s.aimedAt(Place(10.0, 50.0015), REACH)
        s.apply()
        assertEquals(listOf(1000L, 2000L, 2500L, 3000L, 4000L, 5000L), s.stretched.points.map { it.t })
        assertEquals("on the new point", Place(10.0, 50.0015), s.dotAt(s.state()))
        assertEquals("a second Apply adds nothing", ToolOutcome.Reason(ToolReason.ON_POINT), s.outcome())
        s.aimedAt(Place(10.00001, 50.0015), REACH)
        assertNull("still on it", s.spot(s.state()))
        s.aimedAt(Place(10.0, 50.0018), REACH)
        assertEquals(50.0018, s.spot(s.state())!!.lat, 1e-9)
    }

    @Test
    fun `Insert puts nothing in a gap`() {
        val s = session(starts = listOf(0, 3)).apply { pick(RouteTool.ADD) }
        s.setAt(2.6)
        assertNull(s.spot(s.state()))
        assertEquals(ToolOutcome.Reason(ToolReason.GAP), s.outcome())
        assertEquals("a gap has no neighbour across it", listOf(Place(10.0, 50.001)), s.neighbours(s.state()))
    }

    @Test
    fun `a point added where a section was bridged stays, and brings no removed point back`() {
        val bridged = session()
        bridged.pick(RouteTool.BRIDGE)
        bridged.setKnobs(0, 4)
        bridged.apply()
        for (s in listOf(bridged, session(base = bridged.pending))) {
            s.pick(RouteTool.ADD)
            s.aimedAt(Place(10.001, 50.002), REACH)
            s.apply()
            assertEquals("3000 is a removed point's moment", listOf(1000L, 3001L, 5000L), s.stretched.points.map { it.t })
        }
    }

    @Test
    fun `the dot carries a point, which moves on Apply`() {
        val s = point(RouteTool.MOVE)
        assertEquals(ToolOutcome.Reason(ToolReason.MOVE_DRAG), s.outcome())
        assertTrue("a tap near a point picks it", s.tap(Place(10.00001, 50.001), REACH))
        assertEquals(1.0, s.state().at, 0.0)
        assertFalse("one far from any brings its place under the dot", s.tap(Place(10.01, 50.001), REACH))
        s.aimedAt(Place(10.00001, 50.001), REACH)
        assertFalse("still on its place", s.carries)
        s.aimedAt(Place(10.12345678, 50.00149999), REACH)
        assertTrue(s.carries)
        assertEquals(Place(10.12345678, 50.00149999), s.dotAt(s.state()))
        assertEquals(listOf(1..1), s.shown().removed)
        assertFalse(s.changed)
        s.apply()
        assertEquals(10.123457 to 50.0015, s.pending?.move?.get(2000L))
        assertFalse(s.carries)
        assertEquals(Place(10.123457, 50.0015), s.dotAt(s.state()))
    }

    @Test
    fun `a carried point goes back when another, a tool or a mode is picked`() {
        val s = point(RouteTool.MOVE)
        for (leave in listOf({ s.step(1) }, { s.pick(RouteTool.DELETE) }, { s.switch(RouteMode.VIEW) }, { s.settle() })) {
            s.switch(RouteMode.EDIT)
            s.pick(RouteTool.MOVE)
            s.aimedAt(Place(10.1, 50.0), REACH)
            assertTrue(s.carries)
            leave()
            assertFalse(s.carries)
        }
        assertFalse(s.changed)
    }

    @Test
    fun `Redo brings back what Undo took, until another change`() {
        val s = point(RouteTool.DELETE)
        s.apply()
        s.apply()
        assertFalse(s.canRedo)
        s.undo()
        s.undo()
        s.redo()
        assertEquals("in the order made", listOf(1000L, 2000L, 4000L, 5000L), s.stretched.points.map { it.t })
        assertTrue(s.canRedo)
        s.setAt(0.0)
        s.apply()
        assertFalse(s.canRedo)
        assertEquals(listOf(2000L, 4000L, 5000L), s.stretched.points.map { it.t })
    }

    @Test
    fun `a split holds back the other tools and the knobs`() {
        val s = point(RouteTool.SPLIT)
        s.apply()
        assertEquals(3000L, s.splitAt)
        assertNull("a split isn't part of the edit", s.pending)
        assertEquals(ToolOutcome.Reason(ToolReason.SPLIT_USED), s.outcome())
        s.pick(RouteTool.MOVE)
        assertFalse("nor does the dot carry anything", s.aims)
        s.pick(RouteTool.CHOP)
        assertEquals(ToolOutcome.Reason(ToolReason.SPLIT_MADE), s.outcome())
        s.setKnobs(1, 3)
        assertEquals("the knobs wait too", 0 to 4, s.knobs())
        s.switch(RouteMode.VIEW)
        assertEquals("View shows both parts", listOf("kept", "second"), s.roles())
        s.undo()
        assertNull(s.splitAt)
    }

    @Test
    fun `Reset is a step over the saved edit`() {
        val s = session(base = RouteEdit(drop = listOf(3000L)))
        assertTrue(s.canReset)
        s.setKnobs(1, 2)
        s.reset()
        assertNull(s.pending)
        assertTrue(s.changed)
        assertFalse(s.canReset)
        assertEquals(0 to 4, s.knobs())
        s.undo()
        assertEquals(4, s.stretched.points.size)
    }

    @Test
    fun `the drawing shows what Apply would do`() {
        val s = session()
        s.setKnobs(1, 3)
        assertEquals(listOf("removed", "kept", "removed"), s.roles())
        s.pick(RouteTool.BRIDGE)
        assertEquals(listOf("kept", "removed", "kept", "added"), s.roles())
        s.pick(RouteTool.BREAK)
        assertEquals("no line joins the knobs", listOf("kept", "removed", "kept"), s.roles())
        s.setKnobs(1, 2)
        assertEquals("knobs on neighbours dim the segment between", listOf("kept", "removed", "kept"), s.roles())
        s.pick(RouteTool.DELETE)
        s.setAt(2.0)
        val delete = RouteEditShape.of(s.state().visible, s.state().starts, s.shown())
        assertEquals(3000L, delete.cross?.t)
        assertEquals("the cross stands for the knob", emptyList<Any>(), delete.knobs)
        assertEquals(listOf("kept", "removed", "kept", "added"), delete.lines.map { it.first })
        s.pick(RouteTool.SPLIT)
        assertEquals(listOf("kept", "second"), s.roles())
        val gapped = session(starts = listOf(0, 3))
        assertEquals("the lines stop at the gap", listOf(3, 2), RouteEditShape.of(gapped.state().visible, gapped.state().starts, gapped.shown()).lines.map { it.second.size })
    }

    private companion object {
        const val REACH = 5.0
    }
}
