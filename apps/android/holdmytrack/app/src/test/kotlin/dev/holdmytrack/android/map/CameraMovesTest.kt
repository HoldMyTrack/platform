package dev.holdmytrack.android.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.android.maps.MapLibreMap.OnCameraMoveStartedListener

class CameraMovesTest {

    @Test
    fun `only a gesture is the user's move`() {
        assertTrue(CameraMoves.byUser(OnCameraMoveStartedListener.REASON_API_GESTURE))
        assertFalse("the map's first or restored camera", CameraMoves.byUser(OnCameraMoveStartedListener.REASON_API_ANIMATION))
        assertFalse("the app's own flights", CameraMoves.byUser(OnCameraMoveStartedListener.REASON_DEVELOPER_ANIMATION))
    }
}
