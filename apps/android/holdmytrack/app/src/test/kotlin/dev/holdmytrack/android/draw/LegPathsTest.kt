package dev.holdmytrack.android.draw

import org.junit.Assert.assertEquals
import org.junit.Test

/** How far off a path a point may be, as an answer moves it. */
class LegPathsTest {
    private val a = Place(10.0, 50.0)
    private val b = Place(10.01, 50.0)
    private val onPath = Place(10.011, 50.001)

    @Test
    fun aPointMovedOntoAPathStaysAsLooseAsItWasPlaced() {
        val snaps = mapOf(a to 40.0, b to 1000.0)
        assertEquals(1000.0, LegPaths.carried(snaps, listOf(a, b), listOf(a, onPath))[onPath])
        assertEquals("nothing moved", snaps, LegPaths.carried(snaps, listOf(a, b), listOf(a, b)))
        assertEquals("its own stays", 5.0, LegPaths.carried(snaps + (onPath to 5.0), listOf(b), listOf(onPath))[onPath])
        assertEquals("a saved plan's point has none", emptyMap<Place, Double>(), LegPaths.carried(emptyMap(), listOf(b), listOf(onPath)))
    }
}
