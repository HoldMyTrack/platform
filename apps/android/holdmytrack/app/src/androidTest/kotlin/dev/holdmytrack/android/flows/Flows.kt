package dev.holdmytrack.android.flows

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.location.Location
import android.location.LocationManager
import android.location.provider.ProviderProperties
import android.os.SystemClock
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.google.android.material.bottomsheet.BottomSheetBehavior
import dev.holdmytrack.android.MainActivity
import dev.holdmytrack.android.R
import dev.holdmytrack.android.map.MapSpots
import dev.holdmytrack.android.net.Session
import dev.holdmytrack.android.recording.RecordingService
import dev.holdmytrack.android.recording.db.LiveRecordingJournal
import dev.holdmytrack.android.tour.TourCard
import dev.holdmytrack.android.tour.TourSeen
import dev.holdmytrack.android.tour.TourStore
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/*
 * The steps every flow class drives the app with, on an emulator against the dev stack
 * (`docs/DEVELOPMENT.md`, "Android verification"): waits, taps that retry what the app drops
 * while it settles, signing in and a walk for the recorder.
 */

const val PACKAGE = "dev.holdmytrack.android"
// Generous: an emulator on a busy machine takes seconds to draw a screen.
const val TIMEOUT_MS = 60_000L
const val SHORT_MS = 5_000L
const val SIGN_IN_MS = 15_000L
/** Quarter-second readings a view's bounds must hold before it's tapped ([still]). */
const val STILL_READINGS = 2

val instrumentation get() = InstrumentationRegistry.getInstrumentation()
val context: Context get() = instrumentation.targetContext
val device: UiDevice get() = UiDevice.getInstance(instrumentation)

fun id(name: String): BySelector = By.res(PACKAGE, name)

/** The device's own stay-on setting, put back after the class ([restoreDevice]). */
private var stayOn = "0"

/** Sets the emulator up for a class of flows: permissions, no error dialogs, the screen kept on. */
fun prepareDevice() {
    // The phone keeps the Places picks over a sign-out, so an earlier use of this emulator would count in them.
    MapSpots.set(context, emptyList())
    // The map animates while recording (the camera follows, the button pulses), so the app never
    // goes idle; waiting for it before each query would time every query out.
    Configurator.getInstance().waitForIdleTimeout = 0
    val automation = instrumentation.uiAutomation
    listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS)
        .forEach { automation.grantRuntimePermission(PACKAGE, it) }
    automation.executeShellCommand("appops set $PACKAGE android:mock_location allow").close()
    // A loaded emulator's own apps (the launcher) can stop responding; their dialog would cover the app.
    automation.executeShellCommand("settings put global hide_error_dialogs 1").close()
    // Kept on for the class, since a flow's waits can outlast the screen-off timeout.
    stayOn = device.executeShellCommand("settings get global stay_on_while_plugged_in").trim().takeIf { it.toIntOrNull() != null } ?: "0"
    device.executeShellCommand("settings put global stay_on_while_plugged_in 7")
}

fun restoreDevice() {
    device.executeShellCommand("settings put global stay_on_while_plugged_in $stayOn")
}

/** Wakes and unlocks an emulator that booted asleep, so [need] doesn't time out on a black screen. */
fun wakeDevice() {
    device.wakeUp()
    device.executeShellCommand("wm dismiss-keyguard")
}

fun need(selector: BySelector): UiObject2 =
    device.wait(Until.findObject(selector), TIMEOUT_MS) ?: fail("not on screen: $selector")

/** Fails with the screen, its views and the log saved in the app's external files folder under
 *  `failures/`, one set per failing test and time (adb pull it), so a later failure keeps them. */
fun fail(message: String): Nothing {
    val dir = java.io.File(context.getExternalFilesDir(null), "failures").apply { mkdirs() }
    val stamp = java.text.SimpleDateFormat("MMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
    val base = "${failingTest()}-$stamp"
    device.takeScreenshot(java.io.File(dir, "$base.png"))
    device.dumpWindowHierarchy(java.io.File(dir, "$base.xml"))
    // UI Automator's own polling would fill the window; without it the log reaches back to sign-in.
    java.io.File(dir, "$base.log").writeText(device.executeShellCommand("logcat -d -t 4000 -v time UiDevice:S QueryController:S AccessibilityNodeInfoDumper:S *:V"))
    java.io.File(dir, "$base.txt").writeText(message)
    throw AssertionError(message)
}

/** `Class.method` of the flow test on the stack, or `flow` when none is. */
private fun failingTest(): String =
    Throwable().stackTrace.firstOrNull { it.className.endsWith("Test") }
        ?.let { "${it.className.substringAfterLast('.')}.${it.methodName.substringBefore('$')}" } ?: "flow"

/** Fails, saving the screen, unless [holds]. */
fun expect(message: String, holds: Boolean) {
    if (!holds) fail(message)
}

/** Whether [holds] comes true within [timeoutMs], asked every quarter second. */
fun waitUntil(timeoutMs: Long = TIMEOUT_MS, holds: () -> Boolean): Boolean {
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    while (true) {
        if (holds()) return true
        if (SystemClock.uptimeMillis() > deadline) return false
        Thread.sleep(250)
    }
}

/** At least [n] of [selector] on screen. */
fun atLeast(selector: BySelector, n: Int) =
    expect("fewer than $n on screen: $selector", waitUntil { device.findObjects(selector).size >= n })

/** Exactly [n] of [selector] on screen, within the timeout. */
fun count(selector: BySelector, n: Int): Boolean = waitUntil { device.findObjects(selector).size == n }

/** Rows whose check target offers to uncheck them (`panel_row_uncheck`). */
fun checkedTiles(): BySelector = id("track_tile_target").descStartsWith("Uncheck ")

fun checkedRows(): Int = device.findObjects(checkedTiles()).size

/** View [id]'s bounds on screen, read in the app: UI Automator doesn't list a Material slider. */
fun boundsInApp(id: Int): Rect {
    val bounds = Rect()
    instrumentation.runOnMainSync {
        val main = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<MainActivity>().singleOrNull() ?: return@runOnMainSync
        main.findViewById<View>(id)?.getGlobalVisibleRect(bounds)
    }
    expect("on screen: ${context.resources.getResourceEntryName(id)}", !bounds.isEmpty)
    return bounds
}

/** Every listed row unchecked, those scrolled off too, through the master checkbox: it clears
 *  whenever any row is checked (`ToolbarRules.masterTap`). */
fun uncheckAll() {
    expandSheet()
    val clears = context.getString(R.string.panel_uncheck_all)
    val master = id("panel_check_all")
    if (need(master).contentDescription == clears) {
        tapUntil({ still(master) }) { device.findObject(master)?.contentDescription?.let { it != clears } == true }
    }
}

/** [selector] once it's on screen and its bounds have held for half a second, two readings in a
 *  row: a dialog sliding back down as the keyboard goes, or a layout that stalls for a dropped
 *  frame, takes a tap meant for it elsewhere. */
fun still(selector: BySelector): UiObject2 {
    var last = need(selector).visibleBounds
    var held = 0
    expect("still moving: $selector", waitUntil {
        Thread.sleep(250)
        val now = need(selector).visibleBounds
        held = if (now == last) held + 1 else 0
        last = now
        held >= STILL_READINGS
    })
    return need(selector)
}

/** Taps what [target] finds until [done] holds, for taps the app can drop while it settles. */
fun tapUntil(target: () -> UiObject2, done: () -> Boolean) {
    for (attempt in 1..3) {
        retrying { target().click() }
        val deadline = SystemClock.uptimeMillis() + SHORT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (done()) return
            Thread.sleep(250)
        }
    }
    fail("tapped three times, nothing changed")
}

/** Runs [action] again if the view it found was replaced meanwhile. */
fun retrying(action: () -> Unit) {
    repeat(3) {
        try {
            return action()
        } catch (_: StaleObjectException) {
            device.waitForIdle()
        }
    }
    action()
}

/** The bottom bar's Trips tapped until it's the one marked and the sheet shows its list. Each tap
 *  waits for the bar to stop moving: back from the Save screen it's still being laid out, and a
 *  tap read from those bounds lands on the record button and starts a recording, which then hides
 *  the sheet from every flow after. */
fun openTrips() {
    tapUntil({ still(id("nav_trips")) }) {
        if (device.hasObject(id("recording_status"))) fail("a tap on Trips started a recording")
        device.hasObject(id("nav_trips").selected(true)) && device.hasObject(id("trips_list"))
    }
}

/** The Tracks sheet open full height and at rest, so its rows are on screen. The handle says
 *  "Collapse" as the sheet starts to open; a tap on a row while it still slides is taken as a
 *  drag, and the sheet settles back down with no rows (#971). */
fun expandSheet() {
    val expanded = { device.hasObject(id("panel_handle").descStartsWith("Collapse")) }
    need(id("panel_handle"))
    if (!expanded()) tapUntil({ need(id("panel_handle")) }, expanded)
    still(id("panel_handle"))
}

/** The activity on screen now, or null between two. */
fun resumedActivity(): Activity? {
    var resumed: Activity? = null
    instrumentation.runOnMainSync {
        resumed = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).singleOrNull()
    }
    return resumed
}

/** Starts the app afresh, keeping whatever session it has, and returns once its new screen has
 *  replaced the old ones: until then a query finds an old screen's views. [tourSeen] false puts
 *  the phone back to having shown no tour, offer or card. */
fun start(tourSeen: Boolean = true) {
    // The tour's offer and the first-time cards would cover the map. The phone keeps what it has
    // shown, not the account (TourStore), so the flows mark them all seen.
    TourStore(context).save(if (tourSeen) TourSeen(tour = true, cards = TourCard.entries.toSet()) else TourSeen())
    // Every old screen finished first, not only the one on top, which may be Privacy or Sign in
    // over the map: an old map's onStop, coming after a new one's onStart, would unhook what the
    // new one has just hooked up, such as the recording service's listener.
    // Finished again each time and gone for two readings: a screen an old one was still opening,
    // as the map does Sign in, comes late and would pass for the new one.
    var gone = 0
    expect("the old screens gone", waitUntil {
        val old = liveActivities()
        instrumentation.runOnMainSync { old.forEach(Activity::finish) }
        gone = if (old.isEmpty()) gone + 1 else 0
        gone >= 2
    })
    MainActivity.openAfresh(context)
    expect("the app started afresh", waitUntil { resumedActivity() != null })
}

/** The app's activities not yet destroyed. */
fun liveActivities(): List<Activity> {
    val live = mutableListOf<Activity>()
    instrumentation.runOnMainSync {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        Stage.entries.filter { it != Stage.DESTROYED }.forEach { live += monitor.getActivitiesInStage(it) }
    }
    return live
}

/** To the home screen, returning once the app is stopped: a [comeBack] before that resumes a screen
 *  only paused, which doesn't start again and so reads nothing that came meanwhile (#1059). */
fun goHome() {
    device.pressHome()
    expect("the app stopped", waitUntil { startedActivities().isEmpty() })
}

/** The app's activities started and not yet stopped. */
private fun startedActivities(): List<Activity> {
    val started = mutableListOf<Activity>()
    instrumentation.runOnMainSync {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        listOf(Stage.STARTED, Stage.RESUMED, Stage.PAUSED).forEach { started += monitor.getActivitiesInStage(it) }
    }
    return started
}

/** Back from the home screen as from the launcher: the task the app left, on the screen left. */
fun comeBack() {
    val launch = context.packageManager.getLaunchIntentForPackage(PACKAGE)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(launch)
    need(id("bottom_nav"))
}

/** Taps [selector] until its screen goes, waiting out a sign-in each time: a tap that lands before
 *  the screen settles is lost, and a sign-in can take seconds. */
fun tapAway(selector: BySelector) {
    for (attempt in 1..3) {
        retrying { device.findObject(selector)?.click() }
        if (device.wait(Until.gone(selector), SIGN_IN_MS)) return
    }
    fail("tapped three times, still on screen: $selector")
}

/** Opens the app with no session, on Sign in. */
fun signedOut() {
    clearLeftover()
    instrumentation.runOnMainSync { Session.clear() }
    start()
    need(id("email"))
}

/** The bottom bar's You, tapped until its page shows. */
fun openYou() {
    tapUntil({ still(id("nav_you")) }) { device.hasObject(id("you_account")) }
}

/** Scrolls the page down until [selector] is on screen. */
fun scrollTo(selector: BySelector) {
    repeat(6) {
        if (device.hasObject(selector)) return
        device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 0.8f)
    }
    need(selector)
}

/** Drops whatever recording the journal holds, through the service as a deleted account's goes
 *  (`RecordingService.forgetAccount`), so one still running ends with its row. The journal holds
 *  one recording and offers it to its own account over the map, so a killed run's walk would
 *  cover the next flow under that account, and another account's would hide this one's. */
fun clearLeftover() {
    val journal = LiveRecordingJournal(context)
    val left = journal.leftover() ?: return
    RecordingService.forgetAccount(context, left.account)
    expect("the journal emptied", waitUntil { journal.leftover() == null })
}

/** Opens the app signed in to [account], on the map, whoever it was left signed in as. */
fun signIn(account: TestAccount, tourSeen: Boolean = true) {
    clearLeftover()
    instrumentation.runOnMainSync { Session.clear() }
    start(tourSeen)
    need(id("email").enabled(true)).text = account.email
    need(id("password")).text = account.password
    tapAway(id("submit"))
    need(id("panel_handle"))
    watchSheet()
}

/** Opens the app on the demo account, as [signIn] does for a test account. */
fun signInDemo(tourSeen: Boolean = true) {
    clearLeftover()
    instrumentation.runOnMainSync { Session.clear() }
    start(tourSeen)
    // On screen first: Sign in can take seconds to open, and tapAway takes a button not yet
    // there for one already gone.
    need(id("demo").enabled(true))
    tapAway(id("demo"))
    need(id("panel_handle"))
    watchSheet()
}

/** Logs each state the Tracks sheet takes with the call that moved it, tagged `SheetWatch`, for
 *  the log [fail] saves: the app collapsing the sheet under a flow (#971). */
fun watchSheet() {
    instrumentation.runOnMainSync {
        val main = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<MainActivity>().singleOrNull() ?: return@runOnMainSync
        val sheet = main.findViewById<View>(R.id.tracks_sheet) ?: return@runOnMainSync
        BottomSheetBehavior.from(sheet).addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
            override fun onStateChanged(bottomSheet: View, newState: Int) {
                android.util.Log.d("SheetWatch", "state $newState", Throwable())
            }

            override fun onSlide(bottomSheet: View, slideOffset: Float) = Unit
        })
    }
}

/**
 * The GPS provider mocked, a fix a second from [at] until closed: held there, a hair apart each
 * time as GPS gives them, or walking [stepDeg] north each second. [at] can be moved meanwhile. A
 * provider left registered would starve every later flow of fixes, so a failed start removes it.
 */
class MockGps(@Volatile var at: Pair<Double, Double>, private val stepDeg: Double = 0.0) : AutoCloseable {
    private val locations = context.getSystemService(LocationManager::class.java)
    private val running = AtomicBoolean(true)
    private val thread: Thread

    init {
        locations.addTestProvider(
            LocationManager.GPS_PROVIDER, false, false, false, false, true, true, true,
            ProviderProperties.POWER_USAGE_LOW, ProviderProperties.ACCURACY_FINE,
        )
        try {
            locations.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)
            thread = thread { send() }
        } catch (e: Throwable) {
            runCatching { locations.removeTestProvider(LocationManager.GPS_PROVIDER) }
            throw e
        }
    }

    private fun send() {
        var tick = 0
        while (running.get()) {
            val walking = stepDeg != 0.0
            if (walking && tick > 0) at = at.first + stepDeg to at.second
            val fix = Location(LocationManager.GPS_PROVIDER).apply {
                latitude = at.first + if (!walking && tick % 2 == 0) HOLD_JITTER_DEG else 0.0
                longitude = at.second
                accuracy = 5f
                if (walking) speed = WALK_SPEED_MS
                time = System.currentTimeMillis()
                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            }
            runCatching { locations.setTestProviderLocation(LocationManager.GPS_PROVIDER, fix) }
            tick++
            Thread.sleep(1_000)
        }
    }

    override fun close() {
        running.set(false)
        thread.join()
        runCatching { locations.removeTestProvider(LocationManager.GPS_PROVIDER) }
    }

    private companion object {
        const val HOLD_JITTER_DEG = 0.000001
        const val WALK_SPEED_MS = 1.4f
    }
}

/** Playgrounds ticked or not in the Places menu, whatever an earlier run left: the pick is the phone's. */
fun setPlaygrounds(on: Boolean) {
    tapUntil({ still(id("places_button")) }) { device.hasObject(id("places_playground")) }
    if (need(id("places_playground")).isChecked != on) retrying { need(id("places_playground")).click() }
    expect("Playgrounds ${if (on) "on" else "off"}", waitUntil { need(id("places_playground")).isChecked == on })
    device.pressBack()
    expect("the menu closed", device.wait(Until.gone(id("places_playground")), SHORT_MS))
}

/** Runs [block] while the GPS provider walks north from Cleveland's Public Square, a fix a second,
 *  ~11 m apart: an emulator recording needs a moving location, or Stop drops it. */
fun walking(block: () -> Unit) = MockGps(41.4993 to -81.6944, stepDeg = 0.0001).use { block() }

/** Whether the on-screen keyboard is up. */
fun keyboardShown(): Boolean = device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")

/** Back puts the keyboard away if it comes up, and it's gone before the next tap, which would
 *  otherwise land on its keys as it slides down. */
fun putKeyboardAway() {
    if (!waitUntil(SHORT_MS) { keyboardShown() }) return
    device.pressBack()
    expect("the keyboard goes", waitUntil(SHORT_MS) { !keyboardShown() })
}
