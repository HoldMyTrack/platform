package dev.holdmytrack.android.flows

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import dev.holdmytrack.android.R
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end flows over the Tracks sheet's toolbar, as [MapFlowsTest] runs its own: what the
 * demo can and can't do to its tracks, and a track edited and deleted on a fresh account
 * ([TestAccount]), which the class creates and deletes.
 */
@RunWith(AndroidJUnit4::class)
class TracksFlowsTest {

    /** A row's tap focuses it: Edit is off for the demo, Focus and Info work, Download offers the
     *  save screen, and the demo's Trips can't be changed. */
    @Test
    fun theDemoListsItsTracksAndCantChangeThem() {
        signInDemo()
        expandSheet()
        tapUntil({ need(id("track_text")) }) { device.hasObject(id("track_actions")) }
        expect("the demo can't edit", !need(id("panel_edit")).isEnabled)
        expect("Focus on", need(id("panel_focus")).isEnabled)
        retrying { still(id("panel_focus")).click() }

        // Info: the server's lines, and the legend of the bands the map draws.
        tapUntil({ still(id("panel_info")) }) { device.hasObject(id("info_lines")) }
        // The lines are the server's, in its words.
        expect("the server's lines", device.wait(Until.hasObject(By.textStartsWith("Moving time")), TIMEOUT_MS))
        need(id("info_bands"))
        device.pressBack()
        expect("Info closed", device.wait(Until.gone(id("info_lines")), SHORT_MS))

        // The tile checks the focused row: Download hands the GPX to the save screen.
        expandSheet()
        tapUntil({ need(id("track_tile_target")) }) { checkedRows() == 1 }
        tapUntil({ still(id("panel_more")) }) { device.hasObject(By.text(context.getString(R.string.panel_more_download))) }
        retrying { need(By.text(context.getString(R.string.panel_more_download))).click() }
        expect("the save screen", device.wait(Until.hasObject(By.pkg(DOCUMENTS)), TIMEOUT_MS))
        device.pressBack()
        expect("back from the save screen", device.wait(Until.hasObject(id("track_actions")), TIMEOUT_MS))
        val footer = context.getString(R.string.panel_footer, 1, "").trimEnd()
        expect("the footer counts the checked", need(id("panel_footer")).text.startsWith(footer))
        uncheckAll()

        openTrips()
        need(id("trip_name"))
        expect("the demo can't change a Trip", !need(id("trip_edit")).isEnabled)

        openYou()
        need(id("you_plans")).click()
        need(id("plan_name"))
        expect("the demo can't edit a plan", !need(id("plan_edit")).isEnabled)
        expect("nor delete one", !need(id("plan_delete")).isEnabled)
        expect("but can pin one", need(id("plan_pin")).isEnabled)
    }

    /** Edit renames one track and gives it a new type; two checked grey out Name and say why on
     *  a dimmed tab; Delete takes one row off the list. */
    @Test
    fun editAndDeleteOnAFreshAccount() {
        signIn(account)
        expandSheet()
        atLeast(id("track_text"), 2)
        // The list is the opening view's area, which may not hold every sample.
        val listed = device.findObjects(id("track_text")).size

        tapUntil({ need(id("track_text")) }) { device.hasObject(id("track_actions")) }
        tapUntil({ still(id("panel_edit")) }) { device.hasObject(id("edit_name")) }
        retrying { need(id("edit_name")).text = RENAMED }
        // A new type, from the Type picker's search. Not one the samples use: the picker lists
        // every type the account has and offers those instead of an Add row.
        tapUntil({ still(id("edit_type")) }) { device.hasObject(id("picker_search")) }
        need(id("picker_search")).text = NEW_TYPE
        retrying { still(By.textStartsWith(context.getString(R.string.recording_type_add, NEW_TYPE))).click() }
        expect("the field shows the new type", waitUntil { device.findObject(id("edit_type"))?.text?.contains(NEW_TYPE, ignoreCase = true) == true })
        retrying { still(id("edit_cancel")).click() }
        expect("Cancel asks before dropping the fields", device.wait(Until.hasObject(By.text(context.getString(R.string.edit_discard_title))), TIMEOUT_MS))
        retrying { need(By.text(context.getString(R.string.edit_keep_editing))).click() }
        expect("still editing", device.wait(Until.gone(By.text(context.getString(R.string.edit_discard_title))), SHORT_MS))
        retrying { still(id("edit_save")).click() }
        expect("Edit closed once saved", device.wait(Until.gone(id("edit_name")), TIMEOUT_MS))
        expandSheet()
        need(id("track_title").text(RENAMED))

        // Two checked: Edit greys out Name and says why on a tap on the dimmed Route tab.
        for (row in 0..1) {
            tapUntil({ device.findObjects(id("track_tile_target"))[row] }) { checkedRows() > row }
        }
        tapUntil({ still(id("panel_edit")) }) { device.hasObject(id("edit_multi_note")) }
        expect("Name off for two", !need(id("edit_name")).isEnabled)
        expect("no reason before a tap", !device.hasObject(id("edit_tab_blocked")))
        need(id("edit_tab_route")).click()
        need(id("edit_tab_blocked"))
        expect("the sheet away while Edit is open", !device.hasObject(id("panel_handle")))
        retrying { still(id("edit_cancel")).click() }
        expect("Edit closed", device.wait(Until.gone(id("edit_multi_note")), TIMEOUT_MS))
        uncheckAll()

        // Delete it, confirmed: one row fewer.
        tapUntil({ need(id("track_title").text(RENAMED)) }) { device.hasObject(id("track_actions")) }
        tapUntil({ still(id("panel_more")) }) { device.hasObject(By.text(context.getString(R.string.panel_more_delete))) }
        retrying { need(By.text(context.getString(R.string.panel_more_delete))).click() }
        retrying { need(By.res("android", "button1")).click() }
        expect("the toolbar goes with its target", device.wait(Until.gone(id("track_actions")), TIMEOUT_MS))
        expandSheet()
        expect("one row fewer", count(id("track_text"), listed - 1))
    }

    @Before
    fun wake() = wakeDevice()

    private companion object {
        const val RENAMED = "Renamed by Android"
        const val NEW_TYPE = "Paragliding"
        /** The system's save screen, Download's CreateDocument. */
        val DOCUMENTS = java.util.regex.Pattern.compile("com\\.(google\\.)?android\\.documentsui")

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
