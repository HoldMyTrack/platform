package dev.holdmytrack.android.draw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Route tab's steps: what each button leaves drawn, focused and undoable. */
class DrawSessionTest {
    private val a = Place(10.0, 50.0)
    private val b = Place(10.01, 50.0)
    private val c = Place(10.02, 50.0)
    private val x = Place(10.015, 50.01)
    private val straight = DrawSession(joining = Joining(null))
    private val three = straight.add(a).add(b).add(c)

    @Test
    fun pointOpensOnTheLastPointAndNotBeforeThereIsOne() {
        assertEquals(DrawMode.ADD, straight.withMode(DrawMode.POINT).mode)
        assertEquals(2, three.withMode(DrawMode.POINT).focused)
    }

    @Test
    fun theDotIsJoinedToWhatItWouldJoin() {
        assertEquals(listOf(c), three.aimsFrom)
        val point = three.withMode(DrawMode.POINT).focus(1)
        assertFalse(point.aims)
        assertEquals(listOf(a, c), point.place(Placing.MOVE).aimsFrom)
        assertEquals(listOf(b, c), point.place(Placing.INSERT).aimsFrom)
        assertEquals(listOf(b), point.focus(2).place(Placing.MOVE).aimsFrom)
    }

    @Test
    fun placingMovesOrInsertsAndFocusesThePoint() {
        val point = three.withMode(DrawMode.POINT).focus(1)
        val moved = point.place(Placing.MOVE).placeAt(x)
        assertEquals(listOf(a, x, c), moved.points)
        assertEquals(1, moved.focused)
        assertNull(moved.placing)
        val inserted = point.place(Placing.INSERT).placeAt(x)
        assertEquals(listOf(a, b, x, c), inserted.points)
        assertEquals(2, inserted.focused)
        assertEquals("Cancel changes nothing", point, point.place(Placing.MOVE).cancelPlacing())
        assertEquals("placed where it was is no step", point, point.place(Placing.MOVE).placeAt(b))
    }

    @Test
    fun deleteFocusesThePointBefore() {
        val point = three.withMode(DrawMode.POINT)
        assertEquals(1, point.delete().focused)
        assertEquals(0, point.focus(0).delete().focused)
        val none = point.delete().delete().delete()
        assertTrue(none.points.isEmpty())
        assertEquals("with nothing left to focus", DrawMode.ADD, none.mode)
    }

    @Test
    fun undoAndRedoWalkTheSteps() {
        val back = three.undo().undo()
        assertEquals(listOf(a), back.points)
        assertEquals(three.drawing, back.redo().redo().drawing)
        assertFalse("a new step drops what was undone", back.add(x).canRedo)
        assertFalse("nothing is undone while a point is placed", three.withMode(DrawMode.POINT).place(Placing.MOVE).canUndo)
        assertEquals("the focus stays inside", 1, three.withMode(DrawMode.POINT).undo().focused)
    }

    @Test
    fun anAnswerReachesWhatUndoBringsBack() {
        val drawn = DrawSession().add(a).add(b)
        val ask = drawn.drawing.asks.single()
        val answered = drawn.withMode(DrawMode.POINT).delete().answered(mapOf(ask to PathAnswer.Found(listOf(a, b))))
        assertTrue(answered.undo().drawing.asks.isEmpty())
    }
}
