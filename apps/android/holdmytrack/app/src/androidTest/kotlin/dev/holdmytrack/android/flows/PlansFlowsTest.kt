package dev.holdmytrack.android.flows

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import dev.holdmytrack.android.panel.TrackKind
import dev.holdmytrack.android.panel.TrackTypes
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/** Plans (`apps/docs/SPEC.md` FR-2.15), end to end against the dev stack, on an account with two
 *  plans and no tracks, so nothing but a plan answers a tap on the map. */
@RunWith(AndroidJUnit4::class)
class PlansFlowsTest {

    @Before
    fun setUp() {
        account = TestAccount.create(tracks = false)
        // JUnit skips tearDown when setUp fails.
        try {
            account.createPlan("Towpath day", "Walking", listOf(-81.60 to 41.30, -81.55 to 41.31))
            account.createPlan(SHORE, "Cycling", listOf(-81.80 to 41.49, -81.70 to 41.49))
            signIn(account)
            openPlans()
        } catch (e: Throwable) {
            account.delete()
            throw e
        }
    }

    @After
    fun tearDown() = account.delete()

    @Test
    fun aPinnedPlanOpensFromTheMapAndBackReturnsThere() {
        expect("no plan focused at first", !device.hasObject(focused()))
        focus(SHORE)
        action("plan_pin").click()
        expect("the pinned row's badge", device.wait(Until.hasObject(id("plan_pinned")), SHORT_MS))
        leave("you_plans")
        // A type no run has met, so only the server's answer for it says it's on foot.
        val type = "Walk ${System.nanoTime() % 1_000_000}"
        account.createPlan("Made meanwhile", type, listOf(-81.60 to 41.30, -81.55 to 41.31))
        need(id("you_plans")).click()
        expect("opened again, the list is up and read again", count(id("plan_name"), 3))
        expect("the server describes a type only a plan has", waitUntil { TrackTypes.kind(type) == TrackKind.FOOT })
        leave("you_plans")
        need(id("nav_tracks")).click()
        need(id("panel_summary_head"))
        tapLine()
        expect("the plan is focused on Plans", device.hasObject(focused()))
        leave("panel_summary_head")
        expect("Tracks is lit", need(id("nav_tracks")).isSelected)
    }

    @Test
    fun aPlanIsRenamedThenDeleted() {
        focus(SHORE)
        action("plan_edit").click()
        still(id("draw_head_track")).click()
        need(id("draw_name")).text = "Shoreway"
        retrying { still(id("draw_save").enabled(true)).click() }
        need(id("plan_name").text("Shoreway"))
        assertEquals(listOf("Shoreway" to "Cycling", "Towpath day" to "Walking"), account.plans())
        action("plan_delete", "Shoreway").click()
        need(By.res("android", "button1")).click()
        expect("one row left", count(id("plan_name"), 1))
        expect("no plan focused", !device.hasObject(focused()))
        assertEquals(listOf("Towpath day" to "Walking"), account.plans())
    }

    @Test
    fun aPlanIsSharedAsGpx() {
        focus(SHORE)
        action("plan_open").click()
        need(id("open_plan_start_google"))
        need(id("open_plan_google"))
        still(id("open_plan_gpx")).click()
        expect("the share sheet names the plan's file", device.wait(Until.hasObject(By.textContains(".gpx")), TIMEOUT_MS))
        device.pressBack()
        expect("back on Plans", device.wait(Until.hasObject(id("plans_list")), SHORT_MS))
    }

    private fun openPlans() {
        openYou()
        need(id("you_plans")).click()
        expect("both plans", count(id("plan_name"), 2))
    }

    /** The sheet slides up with its rows already listed, and takes a tap on one meanwhile as a drag. */
    private fun focus(name: String) = tapUntil({ still(id("plan_name").text(name)) }) { device.hasObject(focused()) }

    private fun focused() = id("plan_row").selected(true)

    /** One of the actions on [name]'s row, each named for its plan. */
    private fun action(button: String, name: String = SHORE) = still(id(button).descContains(name))

    /** Back folds an open sheet first, as on every map tab, then leaves Plans for the screen [target] is on. */
    private fun leave(target: String) {
        repeat(2) {
            if (!device.hasObject(id(target))) device.pressBack()
            if (device.wait(Until.hasObject(id(target)), SHORT_MS)) return
        }
        fail("Back didn't leave Plans for $target")
    }

    /** Down the middle of the map, where the plan's line lies east to west at a height the test
     *  doesn't know, until a tap opens it. Slow enough that no two are a double tap. */
    private fun tapLine() {
        val top = device.displayHeight / 5
        val step = (20 * context.resources.displayMetrics.density).toInt()
        for (y in top..device.displayHeight * 3 / 4 step step) {
            device.click(device.displayWidth / 2, y)
            SystemClock.sleep(700)
            if (device.hasObject(focused())) return
        }
        fail("no tap down the map found the pinned plan")
    }

    companion object {
        private const val SHORE = "Shoreline ride"
        private lateinit var account: TestAccount

        @BeforeClass
        @JvmStatic
        fun prepare() = prepareDevice()

        @AfterClass
        @JvmStatic
        fun restore() = restoreDevice()
    }
}
