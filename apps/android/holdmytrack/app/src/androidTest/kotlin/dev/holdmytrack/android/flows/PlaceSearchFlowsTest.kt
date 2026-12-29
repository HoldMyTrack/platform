package dev.holdmytrack.android.flows

import android.app.Activity
import android.app.LocaleManager
import android.content.Intent
import android.graphics.Rect
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inspector.WindowInspector
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Until
import dev.holdmytrack.android.MainActivity
import dev.holdmytrack.android.R
import dev.holdmytrack.android.SignInActivity
import dev.holdmytrack.android.SyncActivity
import dev.holdmytrack.android.panel.TripSheet
import dev.holdmytrack.android.recording.RecordingService
import org.junit.After
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The map's place search (`apps/docs/SPEC.md` FR-2.14) end to end, as [MapFlowsTest] runs its
 * flows, on a fresh account ([TestAccount]): the dev stack's server asks Nominatim or answers from
 * its outlines, and a country is found either way.
 */
@RunWith(AndroidJUnit4::class)
class PlaceSearchFlowsTest {

    /** The button sits first in the top row; typing asks nothing and Search does; an answer shows
     *  only under the text it asked for; a pick closes the search and flies there, the list
     *  following; open again the search is kept, and Cancel ends it. */
    @Test
    fun aSearchAsksOnSearchAndAPickedPlaceMovesTheMapWithTheListFollowing() {
        signIn(account)
        val summary = need(id("panel_summary"))
        expect("the list loaded", waitUntil { summary.text.isNotEmpty() })
        val listed = summary.text

        val open = still(id("place_search_button"))
        expect("first in the top row", open.visibleBounds.left < need(id("mode_normal")).visibleBounds.left)
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        val field = need(id("place_search_field"))
        field.text = "Italy"
        expect("typing asks nothing", !device.wait(Until.hasObject(id("place_search_results")), 2_000))
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
        expect("a place found", device.wait(Until.hasObject(id("place_search_place")), TIMEOUT_MS))
        expect("OpenStreetMap's credit", need(id("place_search_source")).text.contains("OpenStreetMap"))

        // An answer shows only under the text it asked for.
        field.text = "Italyn"
        expect("an edit hides the answer", device.wait(Until.gone(id("place_search_place")), SHORT_MS))
        field.text = "Italy"
        expect("the text back shows it", device.wait(Until.hasObject(id("place_search_place")), SHORT_MS))

        // A pick closes the search and flies there; the list follows, as it does a pan.
        retrying { need(id("place_search_place")).click() }
        expect("the search closes", device.wait(Until.gone(id("place_search_field")), SHORT_MS))
        expect("the list follows the map to Italy", waitUntil { device.findObject(id("panel_summary"))?.text?.let { it != listed } == true })

        // A rotation rebuilds the map; the search and its pin come back with it.
        device.setOrientationLandscape()
        need(id("place_search_button"))
        device.setOrientationNatural()
        need(id("place_search_button"))

        // Open again, the search is still there; Cancel ends it.
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        expect("the text kept", need(id("place_search_field")).text == "Italy")
        expect("the answer kept", device.wait(Until.hasObject(id("place_search_place")), SHORT_MS))

        // Another tab of the bottom bar, which the keyboard covers, closes the search and keeps it.
        putKeyboardAway()
        tapUntil({ still(id("nav_trips")) }) { !device.hasObject(id("place_search_field")) }
        retrying { need(id("nav_tracks")).click() }
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        expect("the text kept across the tabs", need(id("place_search_field")).text == "Italy")

        // The app's language changed: the text stays, and the answer in the old one goes.
        val languages = context.getSystemService(LocaleManager::class.java)
        val before = languages.applicationLocales
        try {
            languages.applicationLocales = LocaleList.forLanguageTags("ru")
            expect("the old language's answer gone", device.wait(Until.gone(id("place_search_place")), TIMEOUT_MS))
            expect("the text kept across the languages", need(id("place_search_field")).text == "Italy")
            retrying { still(id("place_search_field")).click() }
            device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
            expect("asked again in the new one", device.wait(Until.hasObject(By.textStartsWith("Италия")), TIMEOUT_MS))
        } finally {
            languages.applicationLocales = before
        }
        expect("and again on the way back", device.wait(Until.gone(By.textStartsWith("Италия")), TIMEOUT_MS))

        // A rotation once the search is under way, its answer most likely still to come.
        need(id("place_search_field")).text = "France"
        waitUntil(SHORT_MS) { keyboardShown() }
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
        need(id("place_search_results"))
        device.setOrientationLandscape()
        device.setOrientationNatural()
        expect("the search answers after a rotation", device.wait(Until.hasObject(id("place_search_place")), TIMEOUT_MS))
        expect("under its text", need(id("place_search_field")).text == "France")
        retrying { still(id("place_search_cancel")).click() }
        expect("Cancel closes it", device.wait(Until.gone(id("place_search_field")), SHORT_MS))
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        expect("Cancel emptied it", need(id("place_search_field")).text != "France")
        expect("and the answer", !device.hasObject(id("place_search_place")))
        device.unfreezeRotation()
        // The first Back puts the keyboard away.
        putKeyboardAway()
        device.pressBack()
        expect("Back closes it", device.wait(Until.gone(id("place_search_field")), SHORT_MS))

        // See Library and the like open a tab: over the one already showing too, the search closes.
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        openTracks()
        expect("the tab asked for closes it", device.wait(Until.gone(id("place_search_field")), SHORT_MS))

        // Nor does one open when the system destroyed the screen come back over the notification's Stop.
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        recreateAskedToStop()
        need(id("place_search_button"))
        expect("the search stays closed", !device.wait(Until.hasObject(id("place_search_field")), 2_000))

        // A recording started under it closes it, so the recording's status shows.
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        putKeyboardAway()
        tapUntil({ still(id("record_button")) }) { !device.hasObject(id("place_search_field")) }
        need(id("recording_status"))

        // So do a hold, for its countdown, short of the two seconds that stop, and a pause.
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        putKeyboardAway()
        retrying { still(id("record_button")).click(1_000) }
        expect("a hold closes it", device.wait(Until.gone(id("place_search_field")), SHORT_MS))
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        putKeyboardAway()
        retrying { still(id("record_button")).click() }
        expect("a pause closes it", device.wait(Until.gone(id("place_search_field")), SHORT_MS))
        retrying { still(id("recording_status_stop")).click() }
        retrying { need(By.res("android", "button1")).click() }
        expect("the recording ends", device.wait(Until.gone(id("recording_status")), TIMEOUT_MS))
    }

    /** The app left for the home screen with the search's keyboard up, then opened on another
     *  screen: the first Back there closes it (#1098). */
    @Test
    fun theFirstBackWorksAfterTheKeyboardWasLeftUp() {
        leaveWithTheKeyboardUp()
        context.startActivity(Intent(context, SyncActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        backClosesHealthAccess()
    }

    /** The same with the map come back to first, and the screen opened from it. */
    @Test
    fun theFirstBackWorksOnAScreenOpenedAfterComingBack() {
        leaveWithTheKeyboardUp()
        launch()
        tapUntil({ still(id("place_search_cancel")) }) { !device.hasObject(id("place_search_field")) }
        expect("the keyboard down", waitUntil { !keyboardShown() })
        val from = main()!!
        instrumentation.runOnMainSync { from.startActivity(Intent(from, SyncActivity::class.java)) }
        backClosesHealthAccess()
    }

    /** The same on the map itself, whose own window had the search's field in use on the way back. */
    @Test
    fun theFirstBackLeavesTheMapAfterTheSearchIsCancelled() {
        leaveWithTheKeyboardUp()
        launch()
        tapUntil({ still(id("place_search_cancel")) }) { !device.hasObject(id("place_search_field")) }
        expect("the keyboard down", waitUntil { !keyboardShown() })
        Thread.sleep(SETTLE_MS)
        device.pressBack()
        expect("Back leaves the app", waitUntil(SHORT_MS) { resumedActivity() == null })
    }

    /** The same on a screen with text fields, which Android would focus in passing. */
    @Test
    fun theFirstBackWorksOnAScreenWithFieldsAfterComingBack() {
        openSignInAfterTheKeyboardWasLeftUp()
        device.pressBack()
        expect("Back closes it", waitUntil(SHORT_MS) { liveActivities().none { it is SignInActivity } })
    }

    /** No field takes the cursor as a screen opens: it would bring autofill or the keyboard up. */
    @Test
    fun aScreenOpenedAfterTheKeyboardWasLeftUpHasNoFieldFocused() {
        openSignInAfterTheKeyboardWasLeftUp()
        val screen = liveActivities().single { it is SignInActivity }
        var focused: View? = null
        instrumentation.runOnMainSync { focused = screen.currentFocus }
        expect("no field focused, not $focused", focused !is EditText)
    }

    /** The same with a dialog over the screen opened, as Health Connect asks for the rationale. */
    @Test
    fun theFirstBackClosesADialogAfterTheKeyboardWasLeftUp() {
        leaveWithTheKeyboardUp()
        context.startActivity(
            Intent(context, SyncActivity::class.java).setAction("androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val button = By.res("android", "button1")
        need(button)
        Thread.sleep(SETTLE_MS)
        device.pressBack()
        expect("Back closes the dialog", device.wait(Until.gone(button), SHORT_MS))
        expect("and only the dialog", liveActivities().any { it is SyncActivity })
    }

    /** In split screen nothing is paused as the other app is tapped: the first Back still
     *  closes a sheet over the map (#1101). Twice, since entering split screen does pause the map. */
    @Test
    fun theFirstBackClosesASheetAfterTheOtherAppInSplitScreenWasTapped() = inSplitScreen {
        repeat(2) {
            openTheSearchInSplitScreen()
            tapTheOtherApp()
            tapUntil({ still(id("place_search_cancel")) }) { !device.hasObject(id("place_search_field")) }
            backClosesTheLayers()
        }
    }

    /** The same with the field left in a sheet, whose window isn't the screen's. */
    @Test
    fun theFirstBackClosesASheetAfterAFormWasLeftForTheOtherAppInSplitScreen() = inSplitScreen {
        openTheSearchInSplitScreen()
        tapUntil({ still(id("place_search_cancel")) }) { !device.hasObject(id("place_search_field")) }
        backClosesTheLayers()
        val map = main()!!
        instrumentation.runOnMainSync { TripSheet.create(map, "", emptyList()) {} }
        tapUntil({ still(id("trip_dialog_name")) }) { waitUntil(2_000) { keyboardShown() } }
        tapTheOtherApp()
        tapUntil({ still(By.desc("Cancel").pkg(context.packageName)) }) { !device.hasObject(id("trip_dialog_name")) }
        backClosesTheLayers()
    }

    /** A rotation leaves nothing behind, so nothing is cleared and the search keeps its keyboard. */
    @Test
    fun aRotationKeepsTheSearchsKeyboard() {
        signIn(account)
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        expect("the keyboard up", waitUntil { keyboardShown() })
        try {
            repeat(3) { round ->
                for (landscape in listOf(true, false)) {
                    val old = main()!!
                    if (landscape) device.setOrientationLandscape() else device.setOrientationNatural()
                    expect("the screen made again", waitUntil { main().let { it != null && it !== old && it.hasWindowFocus() } })
                    Thread.sleep(SETTLE_MS)
                    var focused: View? = null
                    val screen = main()!!
                    instrumentation.runOnMainSync { focused = screen.currentFocus }
                    expect("the cursor in the search, round $round, not $focused", focused is EditText)
                    expect("the keyboard up, round $round", waitUntil(SHORT_MS) { keyboardShown() })
                }
            }
        } finally {
            device.unfreezeRotation()
        }
    }

    /** A theme changed while the app was away makes the map again as it comes back: the search is
     *  open with its keyboard, as it was left (#1102). */
    @Test
    fun aThemeChangedWhileAwayKeepsTheSearchsKeyboard() {
        signIn(account)
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        comeBackInAnotherTheme(
            before = { expect("the keyboard up", waitUntil { keyboardShown() }) },
            after = { expect("the keyboard up again", waitUntil(SHORT_MS) { keyboardShown() }) },
        )
    }

    /** Put away to read the results, the keyboard doesn't come back over them. */
    @Test
    fun aThemeChangedWhileAwayLeavesAKeyboardPutAwayDown() {
        openTheSearchAndPutItsKeyboardAway()
        comeBackInAnotherTheme(before = {}, after = { expectNoKeyboard() })
    }

    /** The same over a rotation. */
    @Test
    fun aRotationLeavesAKeyboardPutAwayDown() {
        openTheSearchAndPutItsKeyboardAway()
        try {
            for (landscape in listOf(true, false)) {
                val old = main()!!
                if (landscape) device.setOrientationLandscape() else device.setOrientationNatural()
                expect("the screen made again", waitUntil { main().let { it != null && it !== old && it.hasWindowFocus() } })
                expectNoKeyboard()
            }
        } finally {
            device.unfreezeRotation()
        }
    }

    private fun openTheSearchAndPutItsKeyboardAway() {
        signIn(account)
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        expect("the keyboard up", waitUntil { keyboardShown() })
        // Android counts it as shown before the app sees it on screen.
        Thread.sleep(SETTLE_MS)
        putKeyboardAway()
    }

    private fun expectNoKeyboard() {
        need(id("place_search_field"))
        expect("the keyboard stays down", !waitUntil(2_000) { keyboardShown() })
    }

    /** Home, the other theme and back at once, until the search opened before its window had the
     *  focus: the map is made again in time for that only when the theme is slow to land. */
    private fun comeBackInAnotherTheme(before: () -> Unit, after: () -> Unit) {
        val night = "yes" in device.executeShellCommand("cmd uimode night")
        var early = false
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val watch = ActivityLifecycleCallback { activity, stage ->
            if (activity !is MainActivity || stage != Stage.STARTED) return@ActivityLifecycleCallback
            activity.window.decorView.viewTreeObserver.addOnPreDrawListener {
                val open = activity.findViewById<View>(R.id.place_search)?.isShown == true
                if (open && !activity.hasWindowFocus()) early = true
                true
            }
        }
        try {
            var dark = !night
            for (round in 1..THEME_ROUNDS) {
                before()
                goHome()
                val old = main()
                instrumentation.runOnMainSync { early = false; monitor.addLifecycleCallback(watch) }
                device.executeShellCommand("cmd uimode night ${if (dark) "yes" else "no"}")
                launch()
                expect("the map made again", waitUntil { main().let { it != null && it !== old && it.hasWindowFocus() } })
                instrumentation.runOnMainSync { monitor.removeLifecycleCallback(watch) }
                after()
                if (early) return
                dark = !dark
            }
            expect("the search open before the focus in one of $THEME_ROUNDS rounds", false)
        } finally {
            instrumentation.runOnMainSync { monitor.removeLifecycleCallback(watch) }
            device.executeShellCommand("cmd uimode night ${if (night) "yes" else "no"}")
        }
    }

    /** The tap that opens the search is also the one that gives the app the focus. */
    @Test
    fun theTapThatComesBackFromTheOtherAppOpensTheSearchWithItsKeyboard() = inSplitScreen {
        val map = main()!!
        expect("the other app has the focus", waitUntil { !map.hasWindowFocus() })
        Thread.sleep(SETTLE_MS)
        still(id("place_search_button")).click()
        need(id("place_search_field"))
        expect("the keyboard up", waitUntil(SHORT_MS) { keyboardShown() })
    }

    /** A tap can land at any point while the app, just come back, clears what the keyboard left
     *  (`KeyboardsBack`): the search opened by it has the cursor and the keyboard at each. */
    @Test
    fun theSearchOpenedAsTheAppComesBackHasItsKeyboard() {
        signIn(account)
        need(id("place_search_button"))
        val map = main()!!
        for (messages in 0..CLEARING_MESSAGES) {
            goHome()
            instrumentation.runOnMainSync {
                val window = map.window.decorView
                window.viewTreeObserver.addOnWindowFocusChangeListener(object : ViewTreeObserver.OnWindowFocusChangeListener {
                    override fun onWindowFocusChanged(hasFocus: Boolean) {
                        if (!hasFocus) return
                        window.viewTreeObserver.removeOnWindowFocusChangeListener(this)
                        after(messages) { map.findViewById<View>(R.id.place_search_button).performClick() }
                    }
                })
            }
            launch()
            expect("the keyboard up, $messages messages after the focus", waitUntil(SHORT_MS) { keyboardShown() })
            tapUntil({ still(id("place_search_cancel")) }) { !device.hasObject(id("place_search_field")) }
            expect("the keyboard down", waitUntil { !keyboardShown() })
        }
    }

    /** Runs [action] on the main thread once it has got through [messages] rounds of its queue. */
    private fun after(messages: Int, action: () -> Unit) {
        if (messages == 0) action() else Handler(Looper.getMainLooper()).post { after(messages - 1, action) }
    }

    private fun inSplitScreen(block: () -> Unit) {
        signIn(account)
        val opener = main()!!
        instrumentation.runOnMainSync {
            opener.startActivity(
                Intent(Settings.ACTION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT),
            )
        }
        var fills = false
        try {
            expect("split screen", waitUntil { main()?.isInMultiWindowMode == true })
            need(OTHER_APP)
            block()
        } finally {
            device.executeShellCommand("am force-stop $OTHER_PACKAGE")
            // Android makes the screen again as split screen closes: the next test would sign in on one about to go.
            fills = waitUntil { resumedActivity()?.let(::fillsTheScreen) == true }
            Thread.sleep(SETTLE_MS)
        }
        expect("the app fills the screen again", fills)
    }

    private fun fillsTheScreen(screen: Activity): Boolean =
        !screen.isInMultiWindowMode && screen.windowManager.run { currentWindowMetrics.bounds == maximumWindowMetrics.bounds }

    private fun openTheSearchInSplitScreen() {
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        expect("the keyboard up", waitUntil { keyboardShown() })
    }

    /** On the blank edge beside its search bar: a field to type in would move the keyboard to it and
     *  leave nothing behind, and a row of its list opens a screen that outlives it. Above the
     *  keyboard, whose own tips make it taller for a while and take a tap meant for what they
     *  cover; one that shows as the tap lands costs another. */
    private fun tapTheOtherApp() {
        val map = main()!!
        val icon = still(OTHER_APP).visibleBounds
        expect("the other app has the focus", waitUntil {
            device.click(OTHER_EDGE_PX, minOf(icon.top + OTHER_BAR_PX, keyboardTop() - KEYBOARD_GAP_PX))
            waitUntil(SHORT_MS) { WindowInspector.getGlobalWindowViews().none { it.hasWindowFocus() } }
        })
        Thread.sleep(SETTLE_MS)
        expect("the map still resumed", resumedActivity() === map)
    }

    /** The on-screen keyboard's top edge, once it has stopped moving. */
    private fun keyboardTop(): Int {
        var top = -1
        expect("the keyboard at rest", waitUntil {
            val last = top
            val keyboard = instrumentation.uiAutomation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            top = keyboard?.let { window -> Rect().also(window::getBoundsInScreen).top } ?: -1
            top > 0 && top == last
        })
        return top
    }

    private fun backClosesTheLayers() {
        expect("the keyboard down", waitUntil { !keyboardShown() })
        tapUntil({ still(id("layers_button")) }) { device.hasObject(id("layers_master")) }
        Thread.sleep(SETTLE_MS)
        device.pressBack()
        expect("Back closes the sheet", device.wait(Until.gone(id("layers_master")), SHORT_MS))
        expect("and only it", resumedActivity() is MainActivity)
    }

    private fun openSignInAfterTheKeyboardWasLeftUp() {
        leaveWithTheKeyboardUp()
        launch()
        tapUntil({ still(id("place_search_cancel")) }) { !device.hasObject(id("place_search_field")) }
        expect("the keyboard down", waitUntil { !keyboardShown() })
        val from = main()!!
        instrumentation.runOnMainSync { from.startActivity(Intent(from, SignInActivity::class.java)) }
        expect("Sign in open", waitUntil { resumedActivity() is SignInActivity })
        Thread.sleep(SETTLE_MS)
    }

    private fun leaveWithTheKeyboardUp() {
        signIn(account)
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        expect("the keyboard up", waitUntil { keyboardShown() })
        goHome()
    }

    /** Back as from the launcher; [comeBack] waits for the bottom bar, which the keyboard covers. */
    private fun launch() {
        context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        need(id("place_search_field"))
    }

    private fun backClosesHealthAccess() {
        expect("Health Connect access open", waitUntil { resumedActivity() is SyncActivity })
        Thread.sleep(SETTLE_MS)
        device.pressBack()
        expect("Back closes it", waitUntil(SHORT_MS) { liveActivities().none { it is SyncActivity } })
    }

    private fun main(): MainActivity? = liveActivities().filterIsInstance<MainActivity>().singleOrNull()

    /** The screen made again with the notification's Stop, which the system hands over once it has
     *  started and before its first layout. */
    private fun recreateAskedToStop() {
        val old = main()!!
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        var asked = false
        val stop = ActivityLifecycleCallback { activity, stage ->
            if (activity is MainActivity && activity !== old && stage == Stage.STARTED && !asked) {
                asked = true
                instrumentation.callActivityOnNewIntent(activity, MainActivity.fromApp(activity).setAction(RecordingService.ACTION_STOP))
            }
        }
        instrumentation.runOnMainSync {
            monitor.addLifecycleCallback(stop)
            old.recreate()
        }
        expect("the screen made again", waitUntil { asked })
        instrumentation.runOnMainSync { monitor.removeLifecycleCallback(stop) }
    }

    /** The Tracks tab, asked for as another screen of the app does. */
    private fun openTracks() {
        val from = main()!!
        instrumentation.runOnMainSync { MainActivity.openTab(from, MainActivity.Tab.TRACKS) }
    }

    /** A recording a failed flow left running would be offered to every flow after. */
    @After
    fun endRecording() {
        RecordingService.forgetAccount(context, account.email)
    }

    companion object {
        /** What Android sends a window that has just got the focus has landed by then. */
        const val SETTLE_MS = 1_000L

        const val THEME_ROUNDS = 5

        /** More than the clearing takes. */
        const val CLEARING_MESSAGES = 5

        const val OTHER_PACKAGE = "com.android.settings"
        val OTHER_APP: BySelector = By.pkg(OTHER_PACKAGE)
        const val OTHER_EDGE_PX = 20
        /** From the top of the search bar's icon, the first view found, to just under the bar. */
        const val OTHER_BAR_PX = 130
        const val KEYBOARD_GAP_PX = 15

        lateinit var account: TestAccount

        @BeforeClass
        @JvmStatic
        fun createAccount() {
            prepareDevice()
            account = TestAccount.create()
        }

        @AfterClass
        @JvmStatic
        fun deleteAccount() {
            restoreDevice()
            if (::account.isInitialized) account.delete()
        }
    }
}
