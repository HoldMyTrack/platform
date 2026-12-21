package dev.holdmytrack.android.flows

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.Until
import org.junit.AfterClass
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Capturing a place (`apps/docs/SPEC.md` FR-2.8) end to end, as [MapFlowsTest] runs its flows, on
 * a fresh account ([TestAccount]) with the GPS provider mocked ([MockGps]): away from the place
 * the banner says how far, and inside it 30 seconds of fixes capture it on the server. Skipped
 * while the dev stack has no Spots.
 */
@RunWith(AndroidJUnit4::class)
class CaptureFlowsTest {

    @Test
    fun walkingIntoAPlaceCapturesIt() {
        val account = TestAccount.create(tracks = false)
        try {
            // Around the sample tracks, Northfield, Ohio.
            val place = account.place("playground", NORTHFIELD)
            assumeTrue("no playground in the dev stack's places", place != null)
            place!!
            MockGps(place.inside).use { gps ->
                signIn(account)
                setPlaygrounds(true)
                // Find my location flies to the place, its badge under the map's centre.
                retrying { still(id("locate_button")).click() }
                Thread.sleep(CAMERA_MS)
                val map = need(id("map_view")).visibleBounds
                tapUntil({ need(id("map_view")).also { device.click(map.centerX(), map.centerY()) } }) {
                    device.hasObject(id("spot_popup_capture"))
                }

                gps.at = place.outside
                retrying { still(id("spot_popup_capture")).click() }
                need(id("capture_banner"))
                expect("says how far", waitUntil { device.findObject(id("capture_detail"))?.text?.endsWith(" away") == true })
                // A tab switch keeps the capture going.
                openYou()
                tapUntil({ still(id("nav_tracks")) }) { device.hasObject(id("panel_handle")) }
                expect("the capture outlasts a tab switch", device.wait(Until.hasObject(id("capture_banner")), SHORT_MS))

                // Back over the open place search closes it, not the capture under it.
                tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
                putKeyboardAway()
                device.pressBack()
                expect("Back closes the search", device.wait(Until.gone(id("place_search_field")), SHORT_MS))
                expect("the capture outlasts the search", device.hasObject(id("capture_banner")))
                // Nor over the export's viewfinder.
                tapUntil({ still(id("export_button")) }) { device.hasObject(id("export_size")) }
                device.pressBack()
                expect("Back closes the viewfinder", device.wait(Until.gone(id("export_size")), SHORT_MS))
                expect("the capture outlasts the export", device.wait(Until.hasObject(id("capture_banner")), SHORT_MS))

                gps.at = place.inside
                expect("the server has the capture", waitUntil(CAPTURE_MS) { place.id in account.captures() })
                expect("capture ends by itself", device.wait(Until.gone(id("capture_banner")), TIMEOUT_MS))
            }
        } finally {
            runCatching { setPlaygrounds(false) }
            account.delete()
        }
    }

    @Before
    fun wake() = wakeDevice()

    private companion object {
        val NORTHFIELD = listOf(-81.56, 41.28, -81.48, 41.33)
        const val CAMERA_MS = 4_000L
        /** The 30 seconds inside a capture takes, with room for the server. */
        const val CAPTURE_MS = 60_000L

        @BeforeClass
        @JvmStatic
        fun prepare() = prepareDevice()

        @AfterClass
        @JvmStatic
        fun restore() = restoreDevice()
    }
}
