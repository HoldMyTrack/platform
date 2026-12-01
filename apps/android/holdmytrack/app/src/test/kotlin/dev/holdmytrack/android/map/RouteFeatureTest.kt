package dev.holdmytrack.android.map

import dev.holdmytrack.android.net.TrackMetricPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.LineString

/** The selected track's route, which the layers document's direction arrows ride (`docs/SPEC.md` FR-4.6). */
class RouteFeatureTest {

    private fun point(lon: Double) = TrackMetricPoint(lon, 0.0, 1.0)

    private fun lons(features: List<org.maplibre.geojson.Feature>) =
        features.map { feature -> (feature.geometry() as LineString).coordinates().map { it.longitude() } }

    @Test
    fun theWholeRouteInRecordingOrder() {
        val route = MapOverlays.routeFeatures(listOf(point(0.0), point(1.0), point(2.0)))
        assertEquals(true, route.single().getBooleanProperty("route"))
        assertEquals(listOf(listOf(0.0, 1.0, 2.0)), lons(route))
    }

    @Test
    fun aLinePerStretchSoNoneCrossesAGap() {
        val route = MapOverlays.routeFeatures(listOf(point(0.0), point(1.0), point(2.0), point(3.0)), listOf(0, 2))
        assertEquals(listOf(listOf(0.0, 1.0), listOf(2.0, 3.0)), lons(route))
    }

    @Test
    fun noRouteForAStretchTooShortToHaveADirection() {
        assertTrue(MapOverlays.routeFeatures(listOf(point(0.0))).isEmpty())
        assertEquals(listOf(listOf(0.0, 1.0)), lons(MapOverlays.routeFeatures(listOf(point(0.0), point(1.0), point(5.0)), listOf(0, 2))))
    }
}