package dev.holdmytrack.android.draw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The camera that puts a place under the dot. */
class AimCameraTest {
    private val place = Place(-81.6, 41.4)

    @Test
    fun aDotInTheMiddleLooksAtThePlace() {
        val target = AimCamera.target(place, 0.0, 0.0, 14.0, 30.0)
        assertEquals(place.lon, target.lon, 1e-9)
        assertEquals(place.lat, target.lat, 1e-9)
    }

    @Test
    fun aDotAboveTheMiddleLooksSouthOfThePlace() {
        val target = AimCamera.target(place, 0.0, -100.0, 14.0, 0.0)
        assertEquals(place.lon, target.lon, 1e-9)
        assertEquals(100 * AimCamera.metersPerDp(place.lat, 14.0), Drawing.meters(place, target), 2.0)
        assertTrue(target.lat < place.lat)
    }

    @Test
    fun aTurnedMapTurnsTheOffset() {
        // East is up, so what's below the dot on screen lies west.
        val target = AimCamera.target(place, 0.0, -100.0, 14.0, 90.0)
        assertTrue(target.lon < place.lon)
        assertEquals(place.lat, target.lat, 1e-6)
    }

    @Test
    fun aLineIsSeenWithinTheView() {
        val (xs, ys) = -180.0..180.0 to -200.0..100.0
        for (bearing in listOf(0.0, 90.0, 215.0)) {
            // The camera's target for an offset is the place that lies so far the other way from the dot.
            fun at(dx: Double, dy: Double) = AimCamera.target(place, -dx, -dy, 14.0, bearing)
            fun sees(vararg line: Place) = AimCamera.within(line.toList(), place, xs, ys, 14.0, bearing)
            assertTrue(sees(place, at(179.0, 0.0), at(-179.0, 0.0), at(0.0, -199.0), at(0.0, 99.0)))
            assertFalse("past the side", sees(place, at(181.0, 0.0)))
            assertFalse("past the top", sees(place, at(0.0, -201.0)))
            assertFalse("under the sheet", sees(at(0.0, 101.0), place))
        }
        assertTrue("over the antimeridian", AimCamera.within(listOf(Place(-179.99, 0.0)), Place(179.99, 0.0), xs, ys, 8.0, 0.0))
    }

    @Test
    fun aDensePointIsShownNearer() {
        val near = Place(-81.6, 41.40001)
        assertEquals("room enough", 14.0, AimCamera.zoomFor(place, listOf(Place(-81.5, 41.4)), 14.0), 0.0)
        assertTrue(AimCamera.zoomFor(place, listOf(near), 14.0) > 14.0)
        assertEquals("never past the map's detail", 18.0, AimCamera.zoomFor(place, listOf(near), 14.0), 0.0)
        assertEquals("nor out", 19.0, AimCamera.zoomFor(place, listOf(near), 19.0), 0.0)
        assertEquals(14.0, AimCamera.zoomFor(place, emptyList(), 14.0), 0.0)
    }

    @Test
    fun theDotStaysOverTheSheet() {
        assertEquals("on a phone", 0.36f * 2400, AimCamera.dotY(2400f, 2.6f, 412), 0.01f)
        assertEquals("on a low one", 228f, AimCamera.dotY(640f, 1f, 412), 0.01f)
        assertEquals("higher for a taller sheet", 136f, AimCamera.dotY(640f, 1f, 504), 0.01f)
        assertEquals("on its side", 32f, AimCamera.dotY(411f, 1f, 412), 0.01f)
        assertEquals("never off the top", 32f, AimCamera.dotY(300f, 1f, 412), 0.01f)
    }
}
