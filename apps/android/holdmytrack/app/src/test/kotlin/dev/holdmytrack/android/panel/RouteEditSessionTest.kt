package dev.holdmytrack.android.panel

import dev.holdmytrack.android.net.RouteEdit
import dev.holdmytrack.android.net.RoutePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One Edit route session, as the web's RouteEditor and iOS's RouteEditSession run it. What each
 *  tool would do is the shared cases' (edit-route-tool.json); this covers the session around them:
 *  picking a tool, where its knobs sit and go, Apply, Undo and Reset, and the drawing. */
class RouteEditSessionTest {

    /** Five points a second apart along a meridian. */
    private val points = (0 until 5).map { RoutePoint(10.0, 50 + it * 0.001, 1000L * (it + 1)) }

    private fun session(base: RouteEdit? = null, starts: List<Int> = listOf(0)) = RouteEditSession(points, starts, base)

    private fun RouteEditSession.knobs() = knobs(stretched.points)

    private fun RouteEditSession.roles() = RouteEditShape.of(state().visible, state().starts, RouteTools.drawing(state(), RouteTools.outcome(state()), active)).lines.map { it.first }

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
        s.tap(10.0001, 50.0031)
        assertEquals(0 to 3, s.knobs())
        assertEquals(RangeKnob.HI, s.active)
        s.tap(10.0, 50.001)
        assertEquals(1 to 3, s.knobs())
        assertEquals(RangeKnob.LO, s.active)
    }

    @Test
    fun `a point tool starts in the middle and stays on its point after Apply`() {
        val s = session()
        s.pick(RouteTool.DELETE)
        assertEquals(2.0, s.state().at, 0.0)
        s.apply()
        assertEquals(listOf(1000L, 2000L, 4000L, 5000L), s.stretched.points.map { it.t })
        assertEquals("the deleted point's next one", 2.0, s.state().at, 0.0)
        s.undo()
        assertEquals("and back on its own point after Undo", 2.0, s.state().at, 0.0)
    }

    @Test
    fun `Add point starts inside a segment and places where the map was tapped`() {
        val s = session()
        s.pick(RouteTool.ADD)
        assertEquals(2.5, s.state().at, 0.0)
        s.step(1)
        assertEquals(3.5, s.state().at, 0.0)
        s.tap(10.001, 50.0015)
        assertEquals(1.5, s.state().at, 1e-9)
        val add = (RouteTools.outcome(s.state()) as ToolOutcome.Op).op as EditOp.Add
        assertEquals(2500L, add.t)
        assertEquals(10.001, add.lon, 0.0)
        s.setAt(2.0)
        assertEquals("a knob let go on a point moves into the segment after it", 2.5, s.state().at, 0.0)
    }

    @Test
    fun `a point added where a section was bridged stays, and brings no removed point back`() {
        val bridged = session()
        bridged.pick(RouteTool.BRIDGE)
        bridged.setKnobs(0, 4)
        bridged.apply()
        for (s in listOf(bridged, session(base = bridged.pending))) {
            s.pick(RouteTool.ADD)
            s.tap(10.001, 50.002)
            s.apply()
            assertEquals("3000 is a removed point's moment", listOf(1000L, 3001L, 5000L), s.stretched.points.map { it.t })
            assertEquals(10.001, s.stretched.points[1].lon, 0.0)
        }
    }

    @Test
    fun `Move point waits for Apply`() {
        val s = session()
        s.pick(RouteTool.MOVE)
        assertEquals(ToolOutcome.Reason(ToolReason.MOVE_DRAG), RouteTools.outcome(s.state()))
        s.drag(2000L, 10.12345678, 50.00149999)
        assertEquals("the knob goes to the dragged point", 1.0, s.state().at, 0.0)
        assertFalse(s.changed)
        s.apply()
        assertEquals(10.123457 to 50.0015, s.pending?.move?.get(2000L))
    }

    @Test
    fun `a split holds back the other tools and the knobs`() {
        val s = session()
        s.pick(RouteTool.SPLIT)
        s.apply()
        assertEquals(3000L, s.splitAt)
        assertNull("a split isn't part of the edit", s.pending)
        assertEquals(ToolOutcome.Reason(ToolReason.SPLIT_USED), RouteTools.outcome(s.state()))
        s.pick(RouteTool.CHOP)
        assertEquals(ToolOutcome.Reason(ToolReason.SPLIT_MADE), RouteTools.outcome(s.state()))
        s.setKnobs(1, 3)
        assertEquals("the knobs wait too", 0 to 4, s.knobs())
        s.undo()
        assertNull(s.splitAt)
    }

    @Test
    fun `Reset is a step over the saved edit and drops a tapped place`() {
        val s = session(base = RouteEdit(drop = listOf(3000L)))
        assertTrue(s.canReset)
        s.pick(RouteTool.ADD)
        s.tap(10.001, 50.0015)
        s.reset()
        assertNull(s.pending)
        assertTrue(s.changed)
        assertNull(s.place)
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
        val delete = RouteEditShape.of(s.state().visible, s.state().starts, RouteTools.drawing(s.state(), RouteTools.outcome(s.state()), s.active))
        assertEquals(3000L, delete.cross?.t)
        assertEquals(listOf("kept", "removed", "kept", "added"), delete.lines.map { it.first })
        s.pick(RouteTool.SPLIT)
        assertEquals(listOf("kept", "second"), s.roles())
        val gapped = session(starts = listOf(0, 3))
        assertEquals("the lines stop at the gap", listOf(3, 2), RouteEditShape.of(gapped.state().visible, gapped.state().starts, RouteTools.drawing(gapped.state(), RouteTools.outcome(gapped.state()), gapped.active)).lines.map { it.second.size })
    }
}
