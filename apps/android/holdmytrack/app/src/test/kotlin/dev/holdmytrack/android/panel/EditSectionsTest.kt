package dev.holdmytrack.android.panel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sections of an editor's sheet: which is open, whose headers show, and the height Route is given. */
class EditSectionsTest {
    private val all = EditSection.entries.toSet()

    @Test
    fun `a header opens its section, closes the one open, and closes its own`() {
        assertEquals(EditSection.ROUTE, EditSections.toggled(EditSection.TRACK, EditSection.ROUTE))
        assertEquals(EditSection.PHOTOS, EditSections.toggled(null, EditSection.PHOTOS))
        assertNull(EditSections.toggled(EditSection.ROUTE, EditSection.ROUTE))
    }

    @Test
    fun `Route stands alone only where the screen is low`() {
        assertEquals(all, EditSections.headers(EditSection.ROUTE, crowded = false, typing = false))
        assertEquals(setOf(EditSection.ROUTE), EditSections.headers(EditSection.ROUTE, crowded = true, typing = false))
        assertEquals("closed, the others are back", all, EditSections.headers(null, crowded = true, typing = false))
        assertEquals(all, EditSections.headers(EditSection.TRACK, crowded = true, typing = false))
        assertEquals("the keyboard takes their room", setOf(EditSection.TRACK), EditSections.headers(EditSection.TRACK, crowded = true, typing = true))
        assertEquals(all, EditSections.headers(EditSection.TRACK, crowded = false, typing = true))
    }

    @Test
    fun `a low screen and large text crowd it`() {
        for (room in RouteRoom.entries) {
            assertFalse(room.crowded(space(914f, 1f)))
            assertTrue(room.crowded(space(640f, 1f)))
            assertTrue("on its side", room.crowded(space(411f, 1f)))
            assertTrue(room.sheetDp(space(1200f, 1.3f)) > room.sheetDp(space(1200f, 1f)))
            assertEquals("small text needs no less", room.sheetDp(space(914f, 1f)), room.sheetDp(space(914f, 0.85f)))
        }
        val buttons = space(914f, 1f).copy(bar = 48f)
        assertEquals("three buttons take their room", 24, RouteRoom.EDIT_WINDOW.sheetDp(buttons) - RouteRoom.EDIT_WINDOW.sheetDp(space(914f, 1f)))
        assertTrue(RouteRoom.EDIT_WINDOW.crowded(space(800f, 1.3f)))
        assertFalse("a drawing's Route is lower", RouteRoom.DRAWING.crowded(space(800f, 1.3f)))
        assertTrue(RouteRoom.EDIT_WINDOW.fits(space(640f, 1.3f)))
        assertFalse("the hint goes", RouteRoom.EDIT_WINDOW.fits(space(640f, 2f)))
        assertTrue(RouteRoom.EDIT_WINDOW.fits(space(914f, 2f)))
        assertEquals("two headers fewer", 96, RouteRoom.EDIT_WINDOW.sheetDp(space(914f, 1f)) - RouteRoom.EDIT_WINDOW.sheetDp(space(640f, 1f)))
        assertEquals("one header fewer", 48, RouteRoom.DRAWING.sheetDp(space(914f, 1f)) - RouteRoom.DRAWING.sheetDp(space(640f, 1f)))
    }

    /** With the gesture bar. */
    private fun space(height: Float, fontScale: Float) = SheetSpace(height, fontScale, bar = 24f)
}
