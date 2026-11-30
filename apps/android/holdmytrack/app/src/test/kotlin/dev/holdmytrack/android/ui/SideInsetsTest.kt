package dev.holdmytrack.android.ui

import androidx.core.graphics.Insets
import org.junit.Assert.assertEquals
import org.junit.Test

/** The sides a landscape phone's navigation bar or camera cutout takes, and what keeps clear of them (#957). */
class SideInsetsTest {

    @Test
    fun `the sides are the cutout at one and the navigation bar at the other, never the top or bottom`() {
        val navigation = Insets.of(0, 0, 126, 0)
        val cutout = Insets.of(100, 0, 0, 40)
        assertEquals(Insets.of(100, 0, 126, 0), sidesOf(navigation, cutout))
    }

    @Test
    fun `where both are at one side, the wider counts`() {
        assertEquals(Insets.of(100, 0, 0, 0), sidesOf(Insets.of(60, 0, 0, 0), Insets.of(100, 0, 0, 0)))
    }

    @Test
    fun `taking the sides out keeps the top and bottom`() {
        assertEquals(Insets.of(0, 24, 0, 48), topAndBottom(Insets.of(100, 24, 126, 48)))
    }

    @Test
    fun `centred where it fits`() {
        assertEquals(450f, centredWithin(500f, 100f, 0f, 1000f))
    }

    @Test
    fun `kept clear of the start and the end`() {
        assertEquals(112f, centredWithin(20f, 100f, 112f, 1000f))
        assertEquals(774f, centredWithin(990f, 100f, 112f, 874f))
    }

    @Test
    fun `at the start where it is wider than the room`() {
        assertEquals(112f, centredWithin(500f, 900f, 112f, 874f))
    }
}