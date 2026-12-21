package dev.holdmytrack.android.flows

import android.app.LocaleManager
import android.os.LocaleList
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import dev.holdmytrack.android.MainActivity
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
