package dev.holdmytrack.android.flows

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import dev.holdmytrack.android.draw.AimCamera
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/** The drawing editor, end to end against the dev stack: a plan and a track drawn with the dot, a
 *  drawing carried on with, and a saved plan's route changed. Legs are straight, so no test waits
 *  for the path server, which is off in a plain dev stack. */
@RunWith(AndroidJUnit4::class)
class DrawFlowsTest {
    private lateinit var account: TestAccount

    @Before
    fun setUp() {
        account = TestAccount.create(tracks = false)
        // JUnit skips tearDown when setUp fails.
        try {
            account.createPlan(SHORE, "Cycling", listOf(-81.80 to 41.49, -81.75 to 41.48, -81.70 to 41.49))
            signIn(account)
        } catch (e: Throwable) {
            account.delete()
            throw e
        }
    }

    @After
    fun tearDown() = account.delete()

    @Test
    fun aPlanIsDrawnPointByPointAndSaved() {
        openPlans()
        need(id("plans_new")).click()
        drawThree()
        // On the point just placed, still under the dot.
        still(id("draw_add")).click()
        device.waitForIdle()
        tapDot()
        expect("a tap on the point picks it on Edit route", device.wait(Until.hasObject(By.textContains("Point 4 of 4")), SHORT_MS))
        still(id("draw_delete")).click()
        apply()
        expect("Delete goes back a point", device.wait(Until.hasObject(By.textContains("Point 3 of 3")), SHORT_MS))
        still(id("draw_step_back")).click()
        expect("‹ picks the one before", device.wait(Until.hasObject(By.textContains("Point 2 of 3")), SHORT_MS))
        still(id("draw_insert")).click()
        expect("Insert goes on the next leg", device.wait(Until.hasObject(By.textContains("between 2 and 3")), SHORT_MS))
        // Caught on its way there, the map would leave the dot nearest the corner, where a point already is.
        Thread.sleep(500)
        pan(0, 200)
        apply()
        still(id("draw_move")).click()
        expect("the new point is picked", device.wait(Until.hasObject(By.textContains("Point 3 of 4")), SHORT_MS))
        still(id("draw_undo")).click()
        expect("Undo takes it back", device.wait(Until.hasObject(By.textContains("of 3")), SHORT_MS))
        still(id("draw_mode_view")).click()
        expect("View has nothing to do to the route", device.wait(Until.gone(id("draw_apply")), SHORT_MS))
        need(By.textContains("3 points"))
        still(id("draw_whole_route")).click()
        still(id("draw_mode_add")).click()
        still(id("draw_add").text("Add point"))
        still(id("draw_save")).click()
        expect("Save unfolds the fields and asks for the name", device.wait(Until.hasObject(id("draw_error")), SHORT_MS))
        need(id("draw_name")).text = "Drawn here"
        retrying { still(id("draw_save").enabled(true)).click() }
        need(id("plan_name").text("Drawn here"))
        assertEquals("Drawn here", account.plans().first().first)
    }

    @Test
    fun aTrackIsDrawnAndLands() {
        need(id("nav_library")).click()
        still(id("library_sync")).click()
        still(id("sync_draw")).click()
        drawThree()
        need(id("draw_grip")).click()
        val day = need(id("draw_date")).text
        still(id("draw_date")).click()
        need(By.res("dev.holdmytrack.android", "confirm_button"))
        try {
            device.setOrientationLeft()
            device.waitForIdle()
            device.setOrientationNatural()
            Thread.sleep(3_000)
            still(By.res("dev.holdmytrack.android", "month_navigation_previous")).click()
            Thread.sleep(500)
            device.findObjects(By.text("15")).first().click()
            still(By.res("dev.holdmytrack.android", "confirm_button")).click()
        } finally {
            device.setOrientationNatural()
        }
        expect("a day picked after a rotation is taken", waitUntil { need(id("draw_date")).text.let { it != day && it.contains("15") } })
        still(id("draw_save")).click()
        expect("the editor closes", device.wait(Until.gone(id("draw_window")), TIMEOUT_MS))
        expect("the track lands", account.waitForTracks(1, 60_000))
    }

    @Test
    fun aDrawingLeftUnfinishedIsCarriedOnWith() {
        openPlans()
        need(id("plans_new")).click()
        drawThree()
        device.pressBack()
        expect("Back closes the editor", device.wait(Until.gone(id("draw_window")), TIMEOUT_MS))
        // Closed, the editor must take nothing from the fields the platform fills in again.
        device.setOrientationLeft()
        device.waitForIdle()
        device.setOrientationNatural()
        device.waitForIdle()
        still(id("plans_new")).click()
        still(By.res("android", "button1")).click()
        pick(3, of = 3)
    }

    @Test
    fun aSavedPlansRouteIsChanged() {
        openPlans()
        still(id("plan_edit").descContains(SHORE)).click()
        need(id("draw_name"))
        pick(1, of = 3)
        still(id("draw_step_forward")).click()
        expect("the middle point", device.wait(Until.hasObject(By.textContains("Point 2 of 3")), SHORT_MS))
        val readout = still(id("draw_readout")).text
        pan(0, 200)
        expect("the map carries the point", device.wait(Until.hasObject(By.textContains("moved")), SHORT_MS))
        still(id("draw_save")).click()
        expect("Save waits for Apply", device.wait(Until.hasObject(id("draw_error")), SHORT_MS))
        device.pressBack()
        expect("Back puts it back", device.wait(Until.hasObject(By.text(readout)), SHORT_MS))
        pan(0, 200)
        apply()
        val before = account.planMeters(SHORE)
        retrying { still(id("draw_save").enabled(true)).click() }
        expect("the editor closes", device.wait(Until.gone(id("draw_window")), TIMEOUT_MS))
        expect("the saved route is another length", waitUntil { account.planMeters(SHORE) != before })
    }

    @Test
    fun aPlaceFoundTakesThePointThere() {
        openPlans()
        still(id("plan_edit").descContains(SHORE)).click()
        need(id("draw_name"))
        pick(1, of = 3)
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        need(id("place_search_field")).text = "Italy"
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
        expect("a place found", device.wait(Until.hasObject(id("place_search_place")), TIMEOUT_MS))
        retrying { need(id("place_search_place")).click() }
        expect("the point goes along", device.wait(Until.hasObject(By.textContains("moved")), SHORT_MS))
        apply()
        still(id("draw_undo")).click()
    }

    @Test
    fun aRotationKeepsTheChangesToASavedPlan() {
        openPlans()
        still(id("plan_edit").descContains(SHORE)).click()
        need(id("draw_name")).text = "Turned"
        pick(1, of = 3)
        still(id("draw_delete")).click()
        apply()
        expect("two points left", device.wait(Until.hasObject(By.textContains("of 2")), SHORT_MS))
        try {
            device.setOrientationLeft()
            expect("the point is still deleted", device.wait(Until.hasObject(By.textContains("of 2")), TIMEOUT_MS))
            still(id("draw_undo")).click()
            expect("and Undo brings it back", device.wait(Until.hasObject(By.textContains("of 3")), SHORT_MS))
            apply()
            expect("Apply works with the phone on its side", device.wait(Until.hasObject(By.textContains("of 2")), SHORT_MS))
            still(id("draw_undo")).click()
            still(id("draw_grip")).click()
            Thread.sleep(500)
            // The fields come back where they were scrolled to.
            repeat(3) { need(id("draw_scroll")).visibleBounds.run { device.swipe(centerX(), top + 10, centerX(), bottom - 10, 20) } }
            assertEquals("Turned", still(id("draw_name")).text)
        } finally {
            device.setOrientationNatural()
        }
    }

    /** Three points joined straight, the map moved between them. */
    private fun drawThree() {
        still(id("draw_join_straight")).click()
        fold()
        still(id("draw_add").text("Start here")).click()
        pan(250, 150)
        still(id("draw_add").text("Add point")).click()
        pan(200, -150)
        still(id("draw_add")).click()
        pan(150, 100)
    }

    private fun fold() {
        need(id("draw_grip")).click()
        expect("the fields fold away", device.wait(Until.gone(id("draw_name")), SHORT_MS))
        Thread.sleep(500)
    }

    private fun apply() = still(id("draw_apply").enabled(true)).click()

    /** Picks point [n] of [of] on Edit route by the slider, which is no node of its own to find: it's
     *  between ‹ and ›, its track 16dp in from them. */
    private fun pick(n: Int, of: Int) {
        if (device.hasObject(id("draw_name"))) fold()
        still(id("draw_mode_edit")).click()
        val from = still(id("draw_step_back")).visibleBounds
        val to = still(id("draw_step_forward")).visibleBounds
        val side = (16 * context.resources.displayMetrics.density).toInt()
        val width = to.left - from.right - 2 * side
        device.click(from.right + side + width * (n - 1) / (of - 1), from.centerY())
        expect("point $n is picked", device.wait(Until.hasObject(By.textContains("Point $n of $of")), SHORT_MS))
    }

    /** Taps where the dot is. */
    private fun tapDot() {
        val height = device.findObject(id("draw_window")).visibleBounds.bottom.toFloat()
        device.click(device.displayWidth / 2, AimCamera.dotY(height, context.resources.displayMetrics.density).toInt())
    }

    /** Drags the map by [dx], [dy], within the strip the sheet leaves. */
    private fun pan(dx: Int, dy: Int) {
        val (x, y) = device.displayWidth / 2 to device.displayHeight / 3
        device.swipe(x, y, x - dx, y - dy, 30)
        device.waitForIdle()
    }

    private fun openPlans() {
        openYou()
        need(id("you_plans")).click()
        expect("the plan", count(id("plan_name"), 1))
    }

    companion object {
        private const val SHORE = "Shoreline ride"

        @BeforeClass
        @JvmStatic
        fun prepare() = prepareDevice()

        @AfterClass
        @JvmStatic
        fun restore() = restoreDevice()
    }
}
