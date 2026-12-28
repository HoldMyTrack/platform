package dev.holdmytrack.android.draw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The editor's steps: what each button leaves drawn, focused and undoable. */
class DrawSessionTest {
    private val a = Place(10.0, 50.0)
    private val b = Place(10.01, 50.0)
    private val c = Place(10.02, 50.0)
    private val x = Place(10.015, 50.01)
    private val straight = DrawSession(joining = Joining(null))
    private val three = straight.add(a).add(b).add(c)

    private val middle = three.edit(b)

    @Test
    fun eachModeWaitsForWhatItWorksOn() {
        val one = straight.add(a)
        assertEquals(listOf(false, true, true), listOf(straight, one, three).map { it.canEdit })
        assertEquals("one point is no route to look at", listOf(false, false, true), listOf(straight, one, three).map { it.canView })
        assertEquals(DrawMode.ADD, one.viewing().mode)
        assertEquals(listOf(false, false, true), listOf(straight, one, three).map { it.canReverse })
        assertEquals(listOf(false, true, true), listOf(straight, one, three).map { it.canClear })
    }

    @Test
    fun reverseTurnsTheRouteAndKeepsWhatIsPicked() {
        val path = DrawSession().add(a).add(c)
        val along = path.answered(mapOf(path.drawing.asks.single() to PathAnswer.Found(listOf(a, x, c))))
        assertEquals(listOf(c, a), along.reverse().points)
        assertEquals(along.drawing.legLine(0).reversed(), along.reverse().drawing.legLine(0))
        assertEquals("the same point", a, three.edit(a).reverse().let { it.points[it.focused] })
        assertEquals("the same leg", 1, three.edit(a).with(EditTool.INSERT).reverse().focused)
        assertEquals("a move not applied is dropped", null, middle.aimedAt(x, 5.0).reverse().aim)
        assertEquals(three.drawing, three.reverse().undo().drawing)
    }

    @Test
    fun clearStartsAgainAndUndoBringsTheRouteBack() {
        val cleared = middle.clear()
        assertTrue(cleared.points.isEmpty())
        assertEquals(DrawMode.ADD, cleared.mode)
        assertEquals("the same place can be drawn on", 1, cleared.add(c, 5.0).points.size)
        assertEquals(three.drawing, cleared.undo().drawing)
    }

    @Test
    fun editRouteOpensOnThePointNearestTheDot() {
        assertEquals("not before there's a point", DrawMode.ADD, straight.edit(a).mode)
        assertEquals(1, middle.focused)
        assertEquals("the last with no map yet", 2, three.edit(null).focused)
        assertEquals("ready to move it", EditTool.MOVE, three.edit(a).with(EditTool.DELETE).adding().edit(a).tool)
    }

    @Test
    fun aTapNearAPointPicksIt() {
        val near = Place(b.lon + 0.0001, b.lat)
        val hit = three.tapped(near, 50.0)!!
        assertEquals(DrawMode.EDIT to 1, hit.mode to hit.focused)
        assertNull("out of reach", three.tapped(near, 1.0))
        assertNull("no point yet", straight.tapped(a, 50.0))
        assertEquals("another one", 2, middle.tapped(c, 50.0)?.focused)
        assertNull("Insert slides its point instead", middle.with(EditTool.INSERT).tapped(b, 50.0))
    }

    @Test
    fun theDotIsJoinedToWhatItWouldJoin() {
        assertEquals(listOf(c), three.aimsFrom)
        assertTrue("nothing until the point is carried off", middle.aimsFrom.isEmpty())
        assertEquals(listOf(a, c), middle.aimedAt(x, 5.0).aimsFrom)
        assertEquals(listOf(b), three.edit(c).aimedAt(x, 5.0).aimsFrom)
        assertFalse("Delete has no dot", middle.with(EditTool.DELETE).aims)
    }

    @Test
    fun theCurrentPointIsTheLastUntilOneIsPicked() {
        assertEquals(2, three.current)
        assertEquals(1, middle.current)
        assertEquals("the new point is", -1, middle.with(EditTool.INSERT).current)
        assertEquals("none yet", -1, straight.current)
    }

    @Test
    fun moveCarriesThePointUntilApply() {
        assertFalse("nothing moved yet", middle.canApply)
        assertFalse("still on its place", middle.aimedAt(Place(b.lon + 0.00001, b.lat), 5.0).canApply)
        val carried = middle.aimedAt(x, 5.0)
        assertEquals("the drawing waits for Apply", three.points, carried.points)
        val moved = carried.apply()
        assertEquals(listOf(a, x, c), moved.points)
        assertEquals("the tool and the point stay", EditTool.MOVE to 1, moved.tool to moved.focused)
        assertFalse(moved.canApply)
        assertFalse("picking another drops it", carried.focus(2).canApply)
        assertEquals(three.points, carried.adding().points)
    }

    @Test
    fun insertSlidesANewPointAlongTheRoute() {
        val insert = middle.with(EditTool.INSERT)
        assertEquals("halfway along the next leg", 10.015, insert.spot!!.at.lon, 1e-5)
        val slid = insert.aimedAt(Place(10.005, 50.01), 5.0)
        assertEquals("on any leg", 0, slid.focused)
        val placed = slid.apply()
        assertEquals("on the route, not where the dot is", listOf(a, Place(10.005, 50.0), b, c), placed.points)
        assertEquals("on the new point", 1, placed.focused)
        assertFalse("nothing more until the map moves", placed.canApply)
        assertFalse("not on a point", insert.aimedAt(b, 5.0).canApply)
        assertEquals("the last leg is the end", 1, insert.focus(9).focused)
        assertEquals("no route yet", EditTool.MOVE, straight.add(a).edit(a).with(EditTool.INSERT).tool)
    }

    @Test
    fun viewShowsTheRouteAndNothingToDo() {
        val viewing = middle.with(EditTool.DELETE).viewing()
        assertEquals(DrawMode.VIEW, viewing.mode)
        assertEquals("no point stands out", -1, viewing.current)
        assertFalse(viewing.aims)
        assertFalse(viewing.canApply)
        assertNull("a tap picks nothing", viewing.tapped(b, 50.0))
        assertEquals("a move not applied is dropped", three.points, middle.aimedAt(x, 5.0).viewing().points)
        assertEquals("Edit starts afresh", EditTool.MOVE, viewing.edit(b).tool)
        assertEquals("nothing to view yet", DrawMode.ADD, straight.viewing().mode)
    }

    @Test
    fun theSliderPicksTheNearestPointAndInsertTheLegItIsOn() {
        assertEquals(listOf(0, 0, 1, 2, 2), listOf(1f, 1.4f, 1.6f, 2.8f, 3f).map { middle.slid(it).focused })
        val insert = middle.with(EditTool.INSERT)
        assertEquals(listOf(0, 0, 1, 1), listOf(1f, 1.9f, 2.1f, 3f).map { insert.slid(it).focused })
    }

    @Test
    fun addPointTwiceInOnePlaceAddsOne() {
        val near = Place(c.lon + 0.00001, c.lat)
        assertEquals("on the last point", three, three.add(near, 5.0))
        val along = DrawSession().add(a).add(x)
        val moved = along.answered(mapOf(along.drawing.asks.single() to PathAnswer.Found(listOf(a, b))))
        assertEquals(listOf(a, b), moved.points)
        assertEquals("a path took the point off the dot, which hasn't moved", moved, moved.add(x, 5.0))
        assertEquals("elsewhere it adds", 3, moved.add(c, 5.0).points.size)
        assertEquals("undone, the same place is free again", 2, moved.undo().add(x, 5.0).points.size)
    }

    @Test
    fun deleteStaysPickedAndGoesBackAPoint() {
        val delete = three.edit(c).with(EditTool.DELETE)
        assertEquals(1, delete.apply().focused)
        assertEquals(0, delete.focus(0).apply().focused)
        val none = delete.apply().apply().apply()
        assertTrue(none.points.isEmpty())
        assertEquals("with nothing left to pick", DrawMode.ADD, none.mode)
    }

    @Test
    fun undoAndRedoWalkTheSteps() {
        val back = three.undo().undo()
        assertEquals(listOf(a), back.points)
        assertEquals(three.drawing, back.redo().redo().drawing)
        assertFalse("a new step drops what was undone", back.add(x).canRedo)
        assertEquals("the point picked stays inside", 1, three.edit(c).undo().focused)
        assertFalse("and a move not applied is dropped", three.edit(a).aimedAt(x, 5.0).undo().canApply)
        assertEquals("nowhere to insert", EditTool.MOVE, three.edit(a).with(EditTool.INSERT).undo().undo().tool)
    }

    @Test
    fun anAnswerReachesWhatUndoBringsBack() {
        val drawn = DrawSession().add(a).add(b)
        val ask = drawn.drawing.asks.single()
        val answered = drawn.edit(b).with(EditTool.DELETE).apply().answered(mapOf(ask to PathAnswer.Found(listOf(a, b))))
        assertTrue(answered.undo().drawing.asks.isEmpty())
    }
}
