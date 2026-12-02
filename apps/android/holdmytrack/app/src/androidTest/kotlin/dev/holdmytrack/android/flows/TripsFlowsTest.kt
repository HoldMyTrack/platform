package dev.holdmytrack.android.flows

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.Until
import dev.holdmytrack.android.R
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

/**
 * End-to-end flows over the Trips tab's sheet, as [MapFlowsTest] runs its own: its list starting
 * under the grip at every height, and Trips shown in Normal while the Tracks tab keeps Fog. One
 * fresh account ([TestAccount]) with a Trip of every sample serves the class.
 */
@RunWith(AndroidJUnit4::class)
class TripsFlowsTest {

    @Test
    fun theTripsListStartsUnderTheGrip() {
        signIn(account)
        openTrips()
        underTheGrip("opened")
        val topRow = need(id("layers_button")).visibleBounds.top
        drag(toY = device.displayHeight / 20)
        underTheGrip("open all the way")
        expect("open all the way, over the map's top row", need(id("panel_handle")).visibleBounds.top < topRow)
        tapUntil({ still(id("nav_library")) }) { device.hasObject(id("library_search")) }
        openTrips()
        underTheGrip("back from Library")
        drag(toY = device.displayHeight * 49 / 50)
        val expand = context.getString(R.string.panel_expand)
        expect("closed", waitUntil { device.findObject(id("panel_handle"))?.contentDescription == expand })
        tapUntil({ still(id("panel_handle")) }) { device.findObject(id("panel_handle"))?.contentDescription != expand }
        underTheGrip("closed and opened again")
    }

    /** Fog hides the sheet; Trips show Normal with no toggle, the open Trip's numbers between its
     *  folder and its rows, folding with them; the Tracks tab is back in Fog. */
    @Test
    fun tripsShowNormalAndTheTracksTabKeepsItsMode() {
        signIn(account)
        try {
            tapUntil({ still(id("mode_fog")) }) { need(id("mode_fog")).isChecked }
            expect("the sheet is Normal mode's", device.wait(Until.gone(id("panel_handle")), SHORT_MS))

            openTrips()
            expect("no mode toggle on Trips", device.wait(Until.gone(id("mode_bar")), SHORT_MS))
            expandSheet()
            // Read until two readings in a row agree and are in order: the list updates as the
            // Trip's own copy and its rows arrive, and one reading taken across an update can
            // be in order, or out of it, by chance.
            need(id("trips_stats"))
            need(id("track_text"))
            var order = ""
            var held = 0
            val ordered = waitUntil(SHORT_MS) {
                val stats = device.findObject(id("trips_stats"))?.visibleBounds
                val folder = device.findObject(id("trip_toggle"))?.visibleBounds
                val row = device.findObject(id("track_text"))?.visibleBounds
                val now = "folder $folder, numbers $stats, first row $row"
                val inOrder = stats != null && folder != null && row != null && stats.top >= folder.bottom && stats.bottom <= row.top
                held = if (inOrder && now == order) held + 1 else 0
                order = now
                held >= 1
            }
            expect("the numbers between the folder and its rows: $order", ordered)

            // A tap on the open Trip folds its numbers and rows away, and back.
            tapUntil({ still(id("trip_toggle")) }) { !device.hasObject(id("trips_stats")) }
            expect("the rows fold with them", !device.hasObject(id("track_text")))
            tapUntil({ still(id("trip_toggle")) }) { device.hasObject(id("trips_stats")) }

            tapUntil({ still(id("nav_tracks")) }) { device.hasObject(id("mode_bar")) }
            expect("Fog again", need(id("mode_fog")).isChecked)
        } finally {
            runCatching { tapUntil({ still(id("mode_normal")) }) { need(id("mode_normal")).isChecked } }
        }
    }

    /** The first Trip's folder starts right under the sheet's grip. */
    private fun underTheGrip(`when`: String) {
        val handle = still(id("panel_handle")).visibleBounds
        val folder = still(id("trip_toggle")).visibleBounds
        val gap = folder.top - handle.bottom
        expect("the list starts under the grip, $gap px: $`when`", gap in 0 until (GRIP_GAP_DP * context.resources.displayMetrics.density).roundToInt())
    }

    /** The grip dragged to [toY], slowly enough to read as a drag and not a tap. */
    private fun drag(toY: Int) {
        val handle = still(id("panel_handle")).visibleBounds
        device.drag(handle.centerX(), handle.centerY(), handle.centerX(), toY, DRAG_STEPS)
        device.waitForIdle()
    }

    @Before
    fun wake() = wakeDevice()

    private companion object {
        const val TRIP = "Lakeside"
        const val GRIP_GAP_DP = 24
        const val DRAG_STEPS = 40

        lateinit var account: TestAccount

        @BeforeClass
        @JvmStatic
        fun createAccount() {
            prepareDevice()
            account = TestAccount.create()
            account.createTrip(TRIP, account.ids)
        }

        @AfterClass
        @JvmStatic
        fun deleteAccount() {
            restoreDevice()
            if (::account.isInitialized) account.delete()
        }
    }
}
