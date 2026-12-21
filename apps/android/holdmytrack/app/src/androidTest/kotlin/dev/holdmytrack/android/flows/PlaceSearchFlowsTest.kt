package dev.holdmytrack.android.flows

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.Until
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
        retrying { need(id("place_search_cancel")).click() }
        expect("Cancel closes it", device.wait(Until.gone(id("place_search_field")), SHORT_MS))
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        expect("Cancel emptied it", need(id("place_search_field")).text != "Italy")
        expect("and the answer", !device.hasObject(id("place_search_place")))
        device.unfreezeRotation()
        // The first Back puts the keyboard away.
        if (waitUntil(SHORT_MS) { keyboardShown() }) device.pressBack()
        device.pressBack()
        expect("Back closes it", device.wait(Until.gone(id("place_search_field")), SHORT_MS))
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
