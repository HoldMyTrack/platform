package dev.holdmytrack.android.flows

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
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
        still(id("draw_mode_point")).click()
        expect("Point opens on the last point", device.wait(Until.hasObject(By.textContains("Point 3 of 3")), SHORT_MS))
        still(id("draw_step_back")).click()
        expect("‹ focuses the one before", device.wait(Until.hasObject(By.textContains("Point 2 of 3")), SHORT_MS))
        still(id("draw_insert")).click()
        need(id("draw_place_here"))
        pan(0, 200)
        still(id("draw_place_here")).click()
        expect("the new point is focused", device.wait(Until.hasObject(By.textContains("Point 3 of 4")), SHORT_MS))
        still(id("draw_delete")).click()
        expect("Delete focuses the one before", device.wait(Until.hasObject(By.textContains("Point 2 of 3")), SHORT_MS))
        still(id("draw_undo")).click()
        expect("Undo brings it back", device.wait(Until.hasObject(By.textContains("of 4")), SHORT_MS))
        still(id("draw_save")).click()
        expect("Save asks for the name on Details", device.wait(Until.hasObject(id("draw_error")), SHORT_MS))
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
        still(id("draw_tab_details")).click()
        need(id("draw_date"))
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
        need(id("plans_new")).click()
        still(By.res("android", "button1")).click()
        still(id("draw_mode_point")).click()
        expect("its points are back", device.wait(Until.hasObject(By.textContains("Point 3 of 3")), SHORT_MS))
    }

    @Test
    fun aSavedPlansRouteIsChanged() {
        openPlans()
        still(id("plan_edit").descContains(SHORE)).click()
        need(id("draw_name"))
        still(id("draw_tab_route")).click()
        still(id("draw_step_forward")).click()
        expect("the middle point", device.wait(Until.hasObject(By.textContains("Point 2 of 3")), SHORT_MS))
        val readout = still(id("draw_readout")).text
        still(id("draw_move")).click()
        still(id("draw_place_here")).click()
        assertEquals("the dot opens on the point it moves", readout, still(id("draw_readout")).text)
        still(id("draw_move")).click()
        need(id("draw_place_here"))
        pan(0, 200)
        still(id("draw_place_here")).click()
        val before = account.planMeters(SHORE)
        retrying { still(id("draw_save").enabled(true)).click() }
        expect("the editor closes", device.wait(Until.gone(id("draw_window")), TIMEOUT_MS))
        expect("the saved route is another length", waitUntil { account.planMeters(SHORE) != before })
    }

    @Test
    fun aRotationKeepsTheChangesToASavedPlan() {
        openPlans()
        still(id("plan_edit").descContains(SHORE)).click()
        need(id("draw_name")).text = "Turned"
        still(id("draw_tab_route")).click()
        still(id("draw_delete")).click()
        expect("two points left", device.wait(Until.hasObject(By.textContains("of 2")), SHORT_MS))
        try {
            device.setOrientationLeft()
            expect("the point is still deleted", device.wait(Until.hasObject(By.textContains("of 2")), TIMEOUT_MS))
            still(id("draw_undo")).click()
            expect("and Undo brings it back", device.wait(Until.hasObject(By.textContains("of 3")), SHORT_MS))
            still(id("draw_tab_details")).click()
            assertEquals("Turned", still(id("draw_name")).text)
        } finally {
            device.setOrientationNatural()
        }
    }

    /** Three points joined straight, the map moved between them. */
    private fun drawThree() {
        still(id("draw_joining")).click()
        still(By.text("Straight line")).click()
        still(id("draw_add").text("Start here")).click()
        pan(250, 150)
        still(id("draw_add").text("Add point")).click()
        pan(200, -150)
        still(id("draw_add")).click()
        pan(150, 100)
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
