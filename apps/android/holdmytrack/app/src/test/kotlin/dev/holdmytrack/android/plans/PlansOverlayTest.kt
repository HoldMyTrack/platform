package dev.holdmytrack.android.plans

import dev.holdmytrack.android.net.Plan
import org.junit.Assert.assertEquals
import org.junit.Test
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point

/** What the layers document's `plans` group is given to draw. */
class PlansOverlayTest {

    private fun plan(vararg route: List<DoubleArray>) = Plan("a", "A", "cycling", 1.0, route.toList())

    @Test
    fun `a plan is a line per stretch, then its finish and its start`() {
        val features = PlansOverlay.features(plan(listOf(doubleArrayOf(1.0, 2.0), doubleArrayOf(3.0, 4.0)), listOf(doubleArrayOf(5.0, 6.0), doubleArrayOf(7.0, 8.0))))
        assertEquals(listOf(null, "finish", "start"), features.map { if (it.hasProperty("end")) it.getStringProperty("end") else null })
        assertEquals(listOf("a", "a", "a"), features.map { it.getStringProperty("id") })
        assertEquals(2, (features[0].geometry() as MultiLineString).lineStrings().size)
        assertEquals(listOf(7.0, 8.0), (features[1].geometry() as Point).coordinates())
        assertEquals(listOf(1.0, 2.0), (features[2].geometry() as Point).coordinates())
    }

    @Test
    fun `a route with no point draws nothing`() {
        assertEquals(emptyList<Any>(), PlansOverlay.features(plan()))
    }
}
