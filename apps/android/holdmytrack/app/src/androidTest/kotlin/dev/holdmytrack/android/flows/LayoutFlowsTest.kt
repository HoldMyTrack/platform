package dev.holdmytrack.android.flows

import android.graphics.Rect
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.BySelector
import dev.holdmytrack.android.R
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

/**
 * Every tab's sheet, half open and open all the way: its content starts right under the grip (the
 * summary for Tracks, whose head it is; each other tab's whole content), and what it shows last
 * ends above the bottom bar. iOS's LayoutTests checks the same; #872
 * was a band of empty sheet that pushed Trips' list under the tab bar.
 */
@RunWith(AndroidJUnit4::class)
class LayoutFlowsTest {

    @Test
    fun everyTabsSheetStartsUnderItsGripAndEndsAboveTheBottomBar() {
        signIn(account)
        fits("Tracks", first = id("panel_summary"), last = id("panel_footer"))
        openTrips()
        fits("Trips", first = id("panel_trips_content"), last = id("trips_list"))
        tapUntil({ still(id("nav_library")) }) { device.hasObject(id("library_search")) }
        fits("Library", first = id("panel_library_content"), last = id("library_list"))
        // Library opens on Sync when it was left there.
        if (!device.hasObject(id("sync_list"))) tapUntil({ still(id("library_sync")) }) { device.hasObject(id("sync_list")) }
        fits("Sync", first = id("panel_sync_content"), last = id("sync_list"))
        expect("every sheet fits:\n${failed.joinToString("\n")}", failed.isEmpty())
    }

    /** What didn't hold, so one run reports every tab and height. */
    private val failed = mutableListOf<String>()

    /** The open tab's sheet at half and then all the way up, back to half after. */
    private fun fits(tab: String, first: BySelector, last: BySelector) {
        half()
        check("$tab, half open", first, last)
        drag(toY = device.displayHeight / 20)
        check("$tab, open all the way", first, last)
        half()
    }

    private fun check(`when`: String, first: BySelector, last: BySelector) {
        try {
            // The grip's bar is drawn in its target's top 24dp; the rest reaches under the first row.
            val grip = still(id("panel_handle")).visibleBounds.top + px(GRIP_DRAWN_DP)
            val gap = still(first).visibleBounds.top - grip
            Log.i(TAG, "$`when`: ${gap / density}dp under the grip")
            if (gap !in 0 until px(GRIP_GAP_DP)) failed += "$`when`: starts ${gap / density}dp under the grip"
            val bar = need(id("bottom_nav")).visibleBounds
            val end: Rect = still(last).visibleBounds
            if (end.bottom > bar.top) failed += "$`when`: ends ${end.bottom - bar.top}px into the bottom bar"
        } catch (e: AssertionError) {
            failed += "$`when`: ${e.message}"
        }
    }

    /** Half open: closed with a drag, then the grip's tap, which opens it to half. */
    private fun half() {
        val expand = context.getString(R.string.panel_expand)
        drag(toY = device.displayHeight * 49 / 50)
        expect("closed", waitUntil { device.findObject(id("panel_handle"))?.contentDescription == expand })
        tapUntil({ still(id("panel_handle")) }) { device.findObject(id("panel_handle"))?.contentDescription != expand }
    }

    /** The grip dragged to [toY], slowly enough to read as a drag and not a tap. */
    private fun drag(toY: Int) {
        val handle = still(id("panel_handle")).visibleBounds
        device.drag(handle.centerX(), handle.centerY(), handle.centerX(), toY, DRAG_STEPS)
        device.waitForIdle()
    }

    private val density: Float get() = context.resources.displayMetrics.density

    private fun px(dp: Int): Int = (dp * density).roundToInt()

    @Before
    fun wake() = wakeDevice()

    private companion object {
        const val TAG = "LayoutFlowsTest"
        const val GRIP_DRAWN_DP = 24
        /** Tracks' summary is the head's first row, 7dp under the bar; the other tabs' content
         *  starts under the head, 35dp. A band of empty sheet, as #872's, is far more. */
        const val GRIP_GAP_DP = 48
        const val DRAG_STEPS = 40

        lateinit var account: TestAccount

        @BeforeClass
        @JvmStatic
        fun createAccount() {
            prepareDevice()
            account = TestAccount.create()
            account.createTrip("Lakeside", account.ids)
        }

        @AfterClass
        @JvmStatic
        fun deleteAccount() {
            restoreDevice()
            if (::account.isInitialized) account.delete()
        }
    }
}