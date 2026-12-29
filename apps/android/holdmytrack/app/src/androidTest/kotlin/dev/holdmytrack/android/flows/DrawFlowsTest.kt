package dev.holdmytrack.android.flows

import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.google.android.material.bottomnavigation.BottomNavigationView
import dev.holdmytrack.android.MainActivity
import dev.holdmytrack.android.R
import dev.holdmytrack.android.draw.AimCamera
import dev.holdmytrack.android.panel.RouteRoom
import dev.holdmytrack.android.panel.SheetSpace
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
        still(id("plans_new")).click()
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
        expect("Save asks for the name", device.wait(Until.hasObject(id("draw_error")), SHORT_MS))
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
        open("draw_head_track", "draw_name")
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
        expect("a pop-up says it's saved", device.wait(Until.hasObject(id("pop_up_text").textContains("being processed")), SHORT_MS))
        expect("the track lands", account.waitForTracks(1, 60_000))
        expect("and another that it's added", device.wait(Until.hasObject(id("pop_up_text").textContains("added")), TIMEOUT_MS))
    }

    @Test
    fun aDrawingLeftUnfinishedIsCarriedOnWith() {
        openPlans()
        still(id("plans_new")).click()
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
        need(id("draw_window"))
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
    fun aButtonWithNothingToWorkOnIsDisabled() {
        openPlans()
        still(id("plans_new")).click()
        val route = listOf("draw_mode_view", "draw_mode_edit", "draw_undo", "draw_redo", "draw_reverse", "draw_clear")
        fun enabled() = route.filter { still(id(it)).isEnabled }
        assertEquals("nothing drawn", emptyList<String>(), enabled())
        still(id("draw_add").text("Start here")).click()
        expect("one point", device.wait(Until.hasObject(id("draw_clear").enabled(true)), SHORT_MS))
        assertEquals("one point to edit or clear, none to look at", listOf("draw_mode_edit", "draw_undo", "draw_clear"), enabled())
        still(id("draw_mode_edit")).click()
        expect("nowhere to insert", !still(id("draw_insert")).isEnabled)
    }

    @Test
    fun aRouteIsReversedAndClearedAndBroughtBack() {
        openPlans()
        still(id("plan_edit").descContains(SHORE)).click()
        need(id("draw_window"))
        expect("View changes nothing", !device.hasObject(id("draw_steps")))
        pick(1, of = 3)
        still(id("draw_reverse")).click()
        expect("the first point is the last", device.wait(Until.hasObject(By.textContains("Point 3 of 3")), SHORT_MS))
        still(id("draw_clear")).click()
        need(id("draw_add").text("Start here"))
        still(id("draw_undo").enabled(true)).click()
        need(id("draw_add").text("Add point"))
        // Show my tracks is offered only while drawing.
        still(id("layers_button")).click()
        need(id("layers_my_tracks").checked(true)).click()
        need(id("layers_my_tracks").checked(false)).click()
        need(id("layers_my_tracks").checked(true))
        device.pressBack()
        val before = account.planStart(SHORE)
        retrying { still(id("draw_save").enabled(true)).click() }
        expect("the editor closes", device.wait(Until.gone(id("draw_window")), TIMEOUT_MS))
        expect("the plan starts at its other end", waitUntil { account.planStart(SHORE) != before })
        tapUntil({ still(id("layers_button")) }) { device.hasObject(id("layers_roads")) }
        expect("gone from Layers", !device.hasObject(id("layers_my_tracks")))
        device.pressBack()
    }

    @Test
    fun aRouteAlongRoadsTakesPointsAndMovesThem() {
        openPlans()
        still(id("plan_edit").descContains(SHORE)).click()
        need(id("draw_window"))
        pick(3, of = 3)
        still(id("draw_mode_add")).click()
        still(id("draw_join_roads")).click()
        pan(250, 200)
        still(id("draw_add").enabled(true)).click()
        found()
        still(id("draw_save").enabled(true)).click()
        expect("the editor closes", device.wait(Until.gone(id("draw_window")), TIMEOUT_MS))
        expect("the new leg bends along roads", waitUntil { account.planVertices(SHORE) > 6 })
        val along = account.planMeters(SHORE)

        still(id("plan_edit").descContains(SHORE)).click()
        need(id("draw_window"))
        pick(4, of = 4)
        still(id("draw_step_back")).click()
        expect("the leg's start", device.wait(Until.hasObject(By.textContains("Point 3 of 4")), SHORT_MS))
        still(id("draw_insert")).click()
        expect("Insert goes on the leg", device.wait(Until.hasObject(By.textContains("between 3 and 4")), SHORT_MS))
        Thread.sleep(500)
        apply()
        still(id("draw_save").enabled(true)).click()
        expect("the editor closes again", device.wait(Until.gone(id("draw_window")), TIMEOUT_MS))
        assertEquals("a point put on the route leaves its shape", along, account.planMeters(SHORE), 1.0)

        still(id("plan_edit").descContains(SHORE)).click()
        need(id("draw_window"))
        pick(5, of = 5)
        pan(-150, 150)
        apply()
        found()
        still(id("draw_save").enabled(true)).click()
        expect("saved with the end moved", device.wait(Until.gone(id("draw_window")), TIMEOUT_MS))
        expect("the route is another length", waitUntil { kotlin.math.abs(account.planMeters(SHORE) - along) > 5 })
        expect("and still bends", account.planVertices(SHORE) > 6)
    }

    /** The paths asked for are in, with none missed. */
    private fun found() {
        Thread.sleep(1_000)
        expect("the path is looked up", device.wait(Until.gone(By.textContains("Finding a path")), TIMEOUT_MS))
        expect("and found", !device.hasObject(id("draw_note")))
    }

    @Test
    fun aRecordingCarriesOnWhileATrackIsDrawn() {
        walking {
            need(id("record_button")).click()
            need(id("recording_status"))
            try {
                tapUntil({ still(id("nav_library")) }) { device.hasObject(id("library_sync")) }
                tapUntil({ still(id("library_sync")) }) { device.hasObject(id("sync_draw")) }
                still(id("sync_draw")).click()
                drawThree()
                still(id("draw_save").enabled(true)).click()
                expect("the editor closes", device.wait(Until.gone(id("draw_window")), TIMEOUT_MS))
                expect("the track lands", account.waitForTracks(1, 60_000))
                still(id("nav_tracks")).click()
                need(id("recording_status"))
            } finally {
                need(id("recording_status_stop")).click()
                need(By.res("android", "button1")).click()
                expect("the recording ends", device.wait(Until.gone(id("recording_status")), TIMEOUT_MS))
            }
        }
    }

    @Test
    fun aPlaceFoundTakesThePointThere() {
        openPlans()
        still(id("plan_edit").descContains(SHORE)).click()
        need(id("draw_window"))
        pick(1, of = 3)
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        need(id("place_search_field")).text = "Italy"
        // An Enter sent before the field takes keys is lost.
        expect("a place found", (1..4).any {
            device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
            device.wait(Until.hasObject(id("place_search_place")), TIMEOUT_MS / 3)
        })
        retrying { need(id("place_search_place")).click() }
        expect("the point goes along", device.wait(Until.hasObject(By.textContains("moved")), SHORT_MS))
        apply()
        still(id("draw_undo")).click()
    }

    @Test
    fun aRotationKeepsTheChangesToASavedPlan() {
        openPlans()
        still(id("plan_edit").descContains(SHORE)).click()
        open("draw_head_track", "draw_name")
        need(id("draw_name")).text = "Turned"
        open("draw_head_route_title", "draw_whole_route")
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
            // No room for both headers: closed, Route gives the other one back.
            expect("Route stands alone", !device.hasObject(id("draw_head_track")))
            still(id("draw_head_route_title")).click()
            open("draw_head_track", "draw_name")
            assertEquals("Turned", still(id("draw_name")).text)
            expect("all of the field is in sight", need(id("draw_name")).visibleBounds.height() > 40 * context.resources.displayMetrics.density)
            open("draw_head_route_title", "draw_apply")
        } finally {
            device.setOrientationNatural()
        }
    }

    @Test
    fun theNameStaysInSightWhileItsTyped() {
        openPlans()
        still(id("plan_edit").descContains(SHORE)).click()
        open("draw_head_track", "draw_name")
        val whole = still(id("draw_name")).visibleBounds.height()
        still(id("draw_name")).click()
        expect("the keyboard comes up", waitUntil(SHORT_MS) { keyboardShown() })
        assertEquals("the whole field shows", whole, still(id("draw_name")).visibleBounds.height())
        still(id("draw_head_route_title")).click()
        expect("the keyboard goes with the fields", waitUntil(SHORT_MS) { !keyboardShown() })
        need(id("draw_whole_route"))
    }

    /** The dot works only while Route is open, which keeps its tool and point meanwhile. */
    @Test
    fun oneSectionIsOpenAtATime() {
        openPlans()
        still(id("plan_edit").descContains(SHORE)).click()
        pick(2, of = 3)
        pan(0, 200)
        expect("the point is carried", device.wait(Until.hasObject(By.textContains("moved")), SHORT_MS))
        open("draw_head_track", "draw_name")
        expect("Route is closed", !device.hasObject(id("draw_apply")) && !device.hasObject(id("draw_mode_edit")))
        pan(200, 0)
        open("draw_head_route_title", "draw_apply")
        need(By.textContains("Point 2 of 3"))
        expect("what wasn't applied is dropped", !still(id("draw_apply")).isEnabled)
        expect("the fields are closed", !device.hasObject(id("draw_name")))
    }

    /** The editor comes back only once the map's style is in, seconds on a slow connection. */
    @Test
    fun nothingOpensOverAnEditorComingBack() {
        changeAPlan()
        beforeTheEditorIsBack { it.findViewById<View>(R.id.plans_new).performClick() }
        // On through the time the map is there and its style isn't, until an editor opens.
        val until = SystemClock.uptimeMillis() + SHORT_MS
        var open = false
        while (!open && SystemClock.uptimeMillis() < until) instrumentation.runOnMainSync {
            val now = main() ?: return@runOnMainSync
            open = now.findViewById<View>(R.id.draw_window).isVisible
            if (!open) now.findViewById<View>(R.id.plans_new).performClick()
        }
        expect("the change is still there", device.wait(Until.hasObject(By.textContains("of 2")), TIMEOUT_MS))
    }

    @Test
    fun anEditorComesBackWithTheMap() {
        changeAPlan()
        beforeTheEditorIsBack { it.findViewById<BottomNavigationView>(R.id.bottom_nav).selectedItemId = R.id.nav_you }
        need(id("you_account"))
        Thread.sleep(5_000)
        need(id("nav_library")).click()
        expect("the change is still there", device.wait(Until.hasObject(By.textContains("of 2")), TIMEOUT_MS))
    }

    @Test
    fun aDayPickedBeforeTheEditorIsBackIsTaken() {
        need(id("nav_library")).click()
        still(id("library_sync")).click()
        still(id("sync_draw")).click()
        still(id("draw_join_straight")).click()
        still(id("draw_add").text("Start here")).click()
        open("draw_head_track", "draw_name")
        still(id("draw_date")).click()
        still(By.res(PACKAGE, "month_navigation_previous")).click()
        Thread.sleep(500)
        device.findObjects(By.text("15")).first().click()
        expect("the 15th is picked", waitUntil(SHORT_MS) { need(By.res(PACKAGE, "mtrl_picker_header_selection_text")).text.contains("15") })
        beforeTheEditorIsBack { activity ->
            val picker = activity.supportFragmentManager.fragments.flatMap { it.childFragmentManager.fragments }.filterIsInstance<DialogFragment>().single()
            picker.requireDialog().findViewById<View>(com.google.android.material.R.id.confirm_button).performClick()
        }
        expect("the day is taken", waitUntil { need(id("draw_date")).text.contains("15") })
    }

    @Test
    fun aDrawingGivenUpIsGone() {
        openPlans()
        still(id("plans_new")).click()
        drawThree()
        device.pressBack()
        expect("Back closes the editor", device.wait(Until.gone(id("draw_window")), TIMEOUT_MS))
        start()
        openPlans()
        still(id("plans_new")).click()
        // Start new.
        still(By.res("android", "button2")).click()
        still(id("draw_cancel")).click()
        expect("Cancel closes the editor", device.wait(Until.gone(id("draw_window")), TIMEOUT_MS))
        still(id("plans_new")).click()
        need(id("draw_add").text("Start here"))
    }

    /** The answer comes to a process the recording service would keep, its screen gone for good. */
    @Test
    fun aDrawingSavedAsTheAppIsLeftIsNotOfferedAgain() {
        openPlans()
        still(id("plans_new")).click()
        drawThree()
        open("draw_head_track", "draw_name")
        need(id("draw_name")).text = "Left at once"
        instrumentation.runOnMainSync {
            val screen = main()!!
            screen.findViewById<View>(R.id.draw_save).performClick()
            screen.finish()
        }
        expect("the plan is saved", waitUntil { account.plans().any { it.first == "Left at once" } })
        start()
        openYou()
        need(id("you_plans")).click()
        still(id("plans_new")).click()
        need(id("draw_add").text("Start here"))
    }

    @Test
    fun theMapStillTiltsAfterARotationWhileDrawing() {
        openPlans()
        still(id("plans_new")).click()
        need(id("draw_add"))
        beforeTheEditorIsBack { }
        still(id("draw_cancel")).click()
        expect("the editor closes", device.wait(Until.gone(id("draw_window")), TIMEOUT_MS))
        expect("the map tilts", onMap { it.uiSettings.isTiltGesturesEnabled })
    }

    @Test
    fun theMapStaysWhereItIsDrawnOnAsTheFirstTrackComes() {
        openPlans()
        still(id("plans_new")).click()
        still(id("draw_join_straight")).click()
        pan(250, 150)
        Thread.sleep(2_000)
        val before = onMap { it.cameraPosition.target!! }
        account.add("west-side.gpx", account.sample("west-side.gpx"))
        goHome()
        context.startActivity(context.packageManager.getLaunchIntentForPackage(PACKAGE)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        need(id("draw_add"))
        Thread.sleep(5_000)
        val after = onMap { it.cameraPosition.target!! }
        assertEquals(before.latitude, after.latitude, 0.01)
        assertEquals(before.longitude, after.longitude, 0.01)
    }

    private fun <T : Any> onMap(read: (MapLibreMap) -> T): T {
        lateinit var value: T
        val ready = CountDownLatch(1)
        instrumentation.runOnMainSync {
            main()!!.findViewById<MapView>(R.id.map_view).getMapAsync {
                value = read(it)
                ready.countDown()
            }
        }
        expect("the map answers", ready.await(10, TimeUnit.SECONDS))
        return value
    }

    private fun changeAPlan() {
        openPlans()
        still(id("plan_edit").descContains(SHORE)).click()
        need(id("draw_window"))
        pick(1, of = 3)
        still(id("draw_delete")).click()
        apply()
        expect("two points left", device.wait(Until.hasObject(By.textContains("of 2")), SHORT_MS))
    }

    /** The map's screen in front; on the main thread. */
    private fun main() = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().firstOrNull()

    /** Makes the screen again, as a rotation does, and runs [act] on the new one before the map's
     *  style is in, all on the main thread: from outside, the style would win. */
    private fun beforeTheEditorIsBack(act: (MainActivity) -> Unit) {
        val old = resumedActivity() as MainActivity
        instrumentation.runOnMainSync(old::recreate)
        var done = false
        var early = false
        val until = SystemClock.uptimeMillis() + SHORT_MS
        while (!done && SystemClock.uptimeMillis() < until) {
            instrumentation.runOnMainSync {
                val now = main()?.takeIf { it !== old }
                if (now != null) {
                    done = true
                    early = !now.findViewById<View>(R.id.draw_window).isVisible
                    act(now)
                }
            }
        }
        expect("a new screen", done)
        expect("without the editor yet", early)
    }

    /** Three points joined straight, the map moved between them. */
    private fun drawThree() {
        still(id("draw_join_straight")).click()
        still(id("draw_add").text("Start here")).click()
        pan(250, 150)
        still(id("draw_add").text("Add point")).click()
        pan(200, -150)
        still(id("draw_add")).click()
        pan(150, 100)
    }

    /** Opens a section by its [head], which [shows] something. */
    private fun open(head: String, shows: String) {
        still(id(head)).click()
        expect("$head opens", device.wait(Until.hasObject(id(shows)), SHORT_MS))
    }

    private fun apply() = still(id("draw_apply").enabled(true)).click()

    /** Picks point [n] of [of] on Edit route by the slider, which is no node of its own to find: it's
     *  between ‹ and ›, its track 16dp in from them. */
    private fun pick(n: Int, of: Int) {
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
        val density = context.resources.displayMetrics.density
        lateinit var space: SheetSpace
        instrumentation.runOnMainSync { space = SheetSpace.of(main()!!.findViewById(R.id.draw_window), height / density) }
        val sheet = RouteRoom.DRAWING.sheetDp(space)
        device.click(device.displayWidth / 2, AimCamera.dotY(height, density, sheet).toInt())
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
