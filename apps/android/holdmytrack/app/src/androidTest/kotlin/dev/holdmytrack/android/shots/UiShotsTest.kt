package dev.holdmytrack.android.shots

import android.content.Context
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import androidx.recyclerview.widget.RecyclerView
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.holdmytrack.android.BuildConfig
import dev.holdmytrack.android.MainActivity
import dev.holdmytrack.android.R
import dev.holdmytrack.android.flows.TestAccount
import dev.holdmytrack.android.flows.comeBack
import dev.holdmytrack.android.flows.goHome
import dev.holdmytrack.android.flows.keyboardShown
import dev.holdmytrack.android.flows.putKeyboardAway
import dev.holdmytrack.android.flows.signIn
import dev.holdmytrack.android.flows.waitUntil
import dev.holdmytrack.android.net.Session
import dev.holdmytrack.android.settings.AppTheme
import dev.holdmytrack.android.tour.TourStore
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * A screenshot of every `apps/docs/ui-states.json` entry this app can reach on the demo account, or
 * on a test account where the demo can't change what a state needs ([d_account], [e_pager], [f_notifications], [g_plans]),
 * saved as `<id>.png` in the app's files folder (`ui-shots/`), for `make ui-compare` to put beside
 * iOS's. Runs only when asked (`-e uiShots true`), so `make e2e-android` skips it.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class UiShotsTest {

    /** The phone's night mode before the test, or null when the test was skipped. */
    private var night: Boolean? = null

    @Before
    fun setUp() {
        assumeTrue("ui-compare only", InstrumentationRegistry.getArguments().getString("uiShots") == "true")
        Configurator.getInstance().waitForIdleTimeout = 0
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        device.executeShellCommand("settings put system font_scale 1.0")
        device.setOrientationNatural()
        night = "yes" in device.executeShellCommand("cmd uimode night")
        device.executeShellCommand("cmd uimode night no")
        // What an earlier run or a person picked, back to a new install's: iOS's shots start there too.
        CHOICES.forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit(commit = true) { clear() } }
        instrumentation.runOnMainSync { AppTheme.applySaved(context) }
    }

    @After
    fun restoreNight() {
        night?.let { device.executeShellCommand("cmd uimode night ${if (it) "yes" else "no"}") }
    }

    @Test
    fun a_default() {
        signedOut()
        shot("sign-in")
        demo()
        step("tracks") { tab("nav_tracks"); heights("tracks") }
        step("track-focused") {
            half()
            need(id("track_title")).click()
            need(id("track_actions")); settle()
            shot("track-focused")
            need(id("panel_info")).click()
            device.wait(Until.hasObject(id("info_value")), 10_000); settle()
            shot("track-info")
            device.pressBack(); settle()
        }
        step("tracks-checked") {
            half()
            // The focused row's tile: it alone is checked.
            need(id("track_tile_target")).click()
            need(id("track_actions")); settle()
            shot("tracks-checked")
            // Back unchecks every row.
            device.pressBack(); settle()
        }
        step("fog") {
            need(id("mode_fog")).click(); settle(4_000)
            shot("fog")
            need(id("mode_fog")).click()
            device.wait(Until.hasObject(id("fog_level_rows")), SHORT_MS); settle()
            shot("fog-levels")
            device.pressBack(); settle()
            need(id("mode_normal")).click(); settle()
        }
        step("layers-menu") { menu("layers_button", "layers-menu") }
        step("places-menu") { menu("places_button", "places-menu") }
        step("export") {
            need(id("export_button")).click()
            device.wait(Until.hasObject(id("export_viewfinder")), SHORT_MS); settle()
            shot("export")
            device.pressBack(); settle()
        }
        step("place-search") {
            need(id("place_search_button")).click()
            need(id("place_search_field")).click()
            need(id("place_search_field")).text = "Ohio"
            // Until the keyboard holds the field, Enter goes nowhere.
            waitUntil(5_000) {
                keyboardShown() && device.pressKeyCode(android.view.KeyEvent.KEYCODE_ENTER) &&
                    device.wait(Until.hasObject(id("place_search_results")), 2_000)
            }
            device.wait(Until.hasObject(id("place_search_place")), 60_000); settle()
            shot("place-search")
            need(id("place_search_cancel")).click(); settle()
        }
        step("trips") {
            tab("nav_trips")
            heights("trips")
            half()
            // The list opens scrolled past the open Trip (ui-states.json, trips-half), so its
            // folder and totals are brought back into view first.
            listToTop(R.id.trips_list)
            // The open Trip's folder: the name just above its totals.
            val stats = need(id("trips_stats")).visibleBounds
            val name = device.findObjects(id("trip_name")).filter { it.visibleBounds.bottom <= stats.top }
                .maxByOrNull { it.visibleBounds.top } ?: error("no open Trip's folder above its totals")
            val trip = name.text
            name.click(); settle()
            shot("trips-folded")
            need(By.res(PACKAGE, "trip_name").text(trip)).click(); settle()
        }
        step("library") {
            tab("nav_library")
            heights("library")
            half()
            need(id("library_sync")).click(); settle()
            heights("sync")
            device.pressBack(); settle()
        }
        step("you") {
            tab("nav_you")
            shot("you")
            need(id("you_privacy")).click(); settle(4_000)
            shot("privacy")
            device.pressBack(); settle()
            need(id("you_account")).click(); settle(6_000)
            shot("settings")
            device.pressBack(); settle()
        }
        assertTrue("steps that failed: $failed", failed.isEmpty())
    }

    @Test
    fun b_landscape() {
        signedOut()
        demo()
        device.setOrientationLeft(); settle(3_000)
        halves("landscape")
        device.setOrientationNatural()
    }

    @Test
    fun c_large() {
        device.executeShellCommand("settings put system font_scale 1.3")
        // Back to the default size whatever fails, for the tests after.
        try {
            signedOut()
            demo()
            halves("large")
            tab("nav_tracks")
            need(id("export_button")).click()
            need(id("export_viewfinder")); settle()
            shot("export-large")
            device.pressBack(); settle()
        } finally {
            device.executeShellCommand("settings put system font_scale 1.0")
        }
    }

    /** What the demo can't change, on a throwaway account that iOS's UIShotsTests fills the same
     *  way: the three sample tracks, an empty Trip and a newer one holding all three. */
    @Test
    fun d_account() {
        assumeTrue("the dev stack answers /healthz", devStack())
        val account = TestAccount.create(tracks = false)
        try {
            TestAccount.SAMPLES.forEach { account.add(it, account.sample(it)) }
            account.createTrip("Lakeside", emptyList())
            account.createTrip("Cuyahoga October", account.ids)
            signIn(account)
            half()
            need(id("track_title")).click()
            need(id("track_actions")); settle()
            need(id("panel_add_to_trip")).click()
            // The Trips are read as the sheet opens.
            need(By.text("Lakeside")); settle()
            shot("add-to-trip")
            device.pressBack(); settle()
        } finally {
            account.delete()
        }
    }

    /** Notifications, which the demo has none of: a throwaway account with a track that landed and
     *  a file that failed, as iOS's UIShotsTests fills it. The pop-ups come first, on the way back
     *  to the app, then You's badge and row, and the list with the failure's file open. */
    @Test
    fun f_notifications() {
        assumeTrue("the dev stack answers /healthz", devStack())
        val account = TestAccount.create(tracks = false)
        try {
            signIn(account); settle(4_000)
            tab("nav_you")
            need(id("you_notifications")).click(); settle()
            shot("notifications-empty")
            device.pressBack(); settle()
            tab("nav_tracks")
            goHome()
            account.addFailing("broken.gpx")
            comeBack()
            need(id("pop_up_text"))
            goHome()
            account.addNotified("west-side.gpx", account.sample("west-side.gpx"))
            comeBack()
            check(waitUntil(SHORT_MS) { device.findObjects(id("pop_up_text")).size == 2 }) { "two pop-ups" }
            // The first track moved the camera from the whole world: its streets take a moment to
            // load, and the pop-ups stay 6 s.
            settle(2_000)
            shot("notification-pop-ups")
            tab("nav_you")
            shot("you-notifications")
            need(id("you_notifications")).click(); settle()
            need(By.textContains("broken.gpx")).click(); settle(3_000)
            shot("notifications")
        } finally {
            account.delete()
        }
    }

    /** Library past one page, which the demo has too few tracks for: a throwaway account with
     *  [PAGED_TRACKS] tracks, the same files as iOS's UIShotsTests makes. */
    @Test
    fun e_pager() {
        assumeTrue("the dev stack answers /healthz", devStack())
        val account = TestAccount.create(tracks = false)
        try {
            account.addAll(List(PAGED_TRACKS) { "paged-$it.gpx" to pagedTrack(it) })
            signedOut()
            signIn(account)
            tab("nav_library")
            half()
            need(id("library_range")); settle()
            shot("library-pager")
        } finally {
            account.delete()
        }
    }

    /** A short walk near Cleveland, on a day and a line of its own for each [n]. */
    private fun pagedTrack(n: Int): ByteArray {
        val start = Instant.parse("2026-06-01T14:00:00Z").plus(n.toLong(), ChronoUnit.DAYS)
        val lat = 41.30 + (n % 10) * 0.012
        val lon = -81.75 + (n / 10) * 0.016
        val points = (0 until 30).joinToString("") { i ->
            "<trkpt lat=\"${lat + i * 0.0004}\" lon=\"$lon\"><time>${start.plusSeconds(i * 20L)}</time></trkpt>"
        }
        return ("<gpx version=\"1.1\" creator=\"ui-shots\" xmlns=\"http://www.topografix.com/GPX/1/1\">" +
            "<trk><type>walking</type><trkseg>$points</trkseg></trk></gpx>").toByteArray()
    }

    /** Plans, which the demo can't edit: a throwaway account with the plans iOS's UIShotsTests
     *  makes, listed, then one focused and pinned, its Open in…, its Edit, and the map it's on. */
    @Test
    fun g_plans() {
        assumeTrue("the dev stack answers /healthz", devStack())
        val account = TestAccount.create(tracks = false)
        try {
            account.add("west-side.gpx", account.sample("west-side.gpx"))
            signedOut()
            signIn(account)
            tab("nav_you")
            need(id("you_plans")).click(); settle(4_000)
            shot("plans-empty")
            PLANS.forEach { (name, type, points) -> account.createPlan(name, type, points) }
            // The first Back folds the sheet.
            device.pressBack(); settle()
            device.pressBack(); settle()
            need(id("you_plans")).click()
            need(By.text(PLANS.last().first)); settle(4_000)
            shot("plans")
            need(By.text(PLANS.last().first)).click()
            need(id("plan_row").selected(true))
            need(id("plan_pin")).click(); settle(4_000)
            shot("plan-focused")
            need(id("plan_open")).click()
            need(id("open_plan_gpx")); settle()
            shot("plan-open-in")
            need(id("open_plan_cancel")).click(); settle()
            need(id("plan_edit")).click()
            need(id("draw_head_track")).click(); need(id("draw_name")); settle()
            shot("plan-edit")
            editor("")
            device.pressBack(); settle()
            tab("nav_tracks"); settle(4_000)
            shot("plan-pinned")
            tab("nav_you")
            need(id("you_plans")).click(); settle(4_000)
            need(id("plans_new")).click()
            need(id("draw_add")); settle()
            shot("draw-new")
            device.pressBack(); settle()
            device.executeShellCommand("settings put system font_scale 1.3"); settle(4_000)
            need(id("plan_edit")).click()
            need(id("draw_head_track")).click(); need(id("draw_name")); settle()
            shot("plan-edit-large")
            editor("-large")
            device.pressBack(); settle()
        } finally {
            device.executeShellCommand("settings put system font_scale 1.0")
            account.delete()
        }
    }

    /** The modes of Route on a saved plan. */
    private fun editor(suffix: String) {
        need(id("draw_head_route")).click(); settle()
        shot("draw-view$suffix")
        need(id("draw_mode_add")).click(); settle()
        shot("draw-add$suffix")
        need(id("draw_mode_edit")).click(); settle()
        need(id("draw_insert")).click(); settle()
        shot("draw-edit$suffix")
    }

    private val failed = mutableListOf<String>()

    /** Whether the stack the app was built against answers, as iOS's LaunchTests.requireDevStack asks. */
    private fun devStack(): Boolean = runCatching {
        (URL("${BuildConfig.API_BASE_URL}/healthz").openConnection() as HttpURLConnection).run {
            connectTimeout = 5_000
            readTimeout = 5_000
            try { responseCode == 200 } finally { disconnect() }
        }
    }.getOrDefault(false)

    /** One part of the walk: a failure is noted, and the next part starts from the Tracks tab. */
    private fun step(name: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            failed += "$name: $e"
            device.findObject(id("nav_tracks"))?.click()
            settle()
        }
    }

    /** Tracks, Trips and Library half open, then You, each named `<tab>-half-<suffix>`. */
    private fun halves(suffix: String) {
        for ((nav, name) in listOf("nav_tracks" to "tracks", "nav_trips" to "trips", "nav_library" to "library")) {
            tab(nav)
            half()
            shot("$name-half-$suffix")
        }
        tab("nav_you")
        shot("you-$suffix")
    }

    /** The open tab's sheet closed, half open and open all the way, then half open again. */
    private fun heights(name: String) {
        dragHandle(1.0)
        shot("$name-collapsed")
        half()
        shot("$name-half")
        dragHandle(0.0)
        shot("$name-expanded")
        dragHandle(1.0)
        half()
    }

    private fun listToTop(list: Int) {
        instrumentation.runOnMainSync {
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>().singleOrNull()
                ?.findViewById<RecyclerView>(list)?.scrollToPosition(0)
        }
        settle()
    }

    private fun menu(button: String, name: String) {
        need(id(button)).click(); settle()
        shot(name)
        device.pressBack(); settle()
    }

    private fun half() {
        val handle = device.findObject(id("panel_handle")) ?: return
        if (handle.contentDescription == "Expand the panel") handle.click()
        settle()
    }

    /** The sheet's grip dragged to [fraction] of the map's height: 0 is the top, 1 the bottom. */
    private fun dragHandle(fraction: Double) {
        val handle = device.findObject(id("panel_handle")) ?: return
        val map = need(id("main_content")).visibleBounds
        val from = handle.visibleBounds
        val y = (map.top + (map.bottom - map.top) * fraction).toInt().coerceIn(map.top + 1, map.bottom - 1)
        device.swipe(from.centerX(), from.centerY(), from.centerX(), y, 40)
        settle()
    }

    private fun tab(nav: String) {
        need(id(nav)).click(); settle(3_000)
    }

    private fun signedOut() {
        instrumentation.runOnMainSync { Session.clear() }
        TourStore(context).let { it.save(it.load().copy(tour = true)) }
        MainActivity.openAfresh(context)
        need(id("demo")); settle()
    }

    private fun demo() {
        need(id("demo")).click()
        settle(4_000)
        // A recording a stray tap started in an earlier run is offered back; it's thrown away.
        device.findObject(By.text("Discard"))?.let {
            it.click(); settle()
            device.findObject(By.res("android", "button1"))?.click(); settle()
        }
        need(id("panel_handle")); settle()
    }

    private fun shot(name: String) {
        val dir = File(context.getExternalFilesDir(null), "ui-shots").apply { mkdirs() }
        device.takeScreenshot(File(dir, "$name.png"))
    }

    /** A failed wait leaves `_fail-<n>.png`, which ui-compare.py skips, to show what was there. */
    private fun need(selector: BySelector): UiObject2 =
        device.wait(Until.findObject(selector), TIMEOUT_MS) ?: run {
            shot("_fail-${++failures}")
            error("not on screen: $selector")
        }

    private var failures = 0

    private fun settle(ms: Long = 1_500) = Thread.sleep(ms)

    private companion object {
        /** What [g_plans] draws: name, type and points, lon to lat. */
        val PLANS = listOf(
            Triple("Towpath day", "Walking", listOf(-81.612 to 41.372, -81.606 to 41.352, -81.590 to 41.336, -81.583 to 41.318)),
            Triple("Lakefront ride", "Cycling", listOf(-81.835 to 41.488, -81.790 to 41.492, -81.752 to 41.489, -81.715 to 41.497, -81.690 to 41.512)),
        )

        const val PACKAGE = "dev.holdmytrack.android"
        const val TIMEOUT_MS = 30_000L
        const val SHORT_MS = 5_000L
        /** One more than a Library page holds. */
        const val PAGED_TRACKS = 101
        /** The preference files of the theme, the Layers and Places menus and the export window. */
        val CHOICES = listOf("app_theme", "map_roads", "map_layers", "map_paths", "map_spots", "map_satellite", "export")
        val instrumentation get() = InstrumentationRegistry.getInstrumentation()
        val context: Context get() = instrumentation.targetContext
        val device: UiDevice get() = UiDevice.getInstance(instrumentation)
        fun id(name: String): BySelector = By.res(PACKAGE, name)
    }
}