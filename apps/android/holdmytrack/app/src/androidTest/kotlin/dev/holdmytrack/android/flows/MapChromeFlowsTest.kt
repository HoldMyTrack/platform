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
import java.util.regex.Pattern

/**
 * End-to-end flows over what floats on the map, as [MapFlowsTest] runs its own: the mode toggle
 * and Dates, Fog's level menu and a place named on a tap, a Places category loaded in the area,
 * and the empty map's pointer to Sync. One fresh account ([TestAccount]) with the sample tracks
 * serves the class; the empty map has its own.
 */
@RunWith(AndroidJUnit4::class)
class MapChromeFlowsTest {

    /** The rail's buttons top to bottom, Fog and Normal, To set and cleared in Dates, and the
     *  map kept across a tab switch. */
    @Test
    fun theMapOpensAndSwitchesModes() {
        signIn(account)
        need(id("mode_bar"))
        val rail = listOf("layers_button", "places_button", "locate_button", "export_button").map { need(id(it)).visibleBounds.top }
        expect("Layers, Places, Find my location, export: $rail", rail == rail.sorted())
        tapUntil({ still(id("mode_fog")) }) { need(id("mode_fog")).isChecked }
        tapUntil({ still(id("mode_normal")) }) { need(id("mode_normal")).isChecked }

        expandSheet()
        val unset = datesLabel()
        tapUntil({ still(id("panel_dates")) }) { device.hasObject(id("dates_before")) }
        tapUntil({ still(id("dates_before")) }) { device.hasObject(id("month_navigation_fragment_toggle")) }
        // Day 1 of the month the calendar opens on, today's: a later day is after today on the 1st
        // or 2nd, and the calendar greys it out.
        val month = need(id("month_navigation_fragment_toggle")).text.substringBefore(' ')
        tapUntil({ need(By.desc(Pattern.compile(""".*\b${Pattern.quote(month)} 1\b.*"""))) }) {
            device.findObject(id("mtrl_picker_header_selection_text"))?.text?.contains(Regex("""\b1\b""")) == true
        }
        tapUntil({ need(id("confirm_button")) }) { !device.hasObject(id("confirm_button")) }
        expect("To is set", device.wait(Until.hasObject(id("dates_before_clear")), SHORT_MS))
        retrying { still(id("dates_clear")).click() }
        expect("Clear dates clears To", device.wait(Until.gone(id("dates_before_clear")), SHORT_MS))
        tapUntil({ still(By.text(context.getString(R.string.dates_done))) }) { !device.hasObject(id("dates_before")) }
        expect("Dates back as it was", waitUntil { datesLabel() == unset })

        openYou()
        tapUntil({ still(id("nav_tracks")) }) { device.hasObject(id("panel_handle")) }
        need(id("map_view"))
    }

    /** Fog names its level, its menu offers Auto and each level, a picked level holds, a tap on
     *  the map names the place there, and Auto lets go of the lock. */
    @Test
    fun fogsLevelMenuLocksALevelAndATapNamesAPlace() {
        signIn(account)
        try {
            tapUntil({ still(id("mode_fog")) }) { need(id("mode_fog")).isChecked }
            // Fog names its level once the layers document has them.
            expect("Fog names its level", waitUntil { fogLabel().contains(" · ") })
            openFogMenu()
            // A country may have its own word for its regions.
            val state = context.getString(R.string.fog_type_state)
            val region = if (device.hasObject(levelRow(state))) state else context.getString(R.string.fog_level_region)
            retrying { still(levelRow(region)).click() }
            val locked = context.getString(R.string.fog_level_locked)
            expect("$region locked: ${fogLabel()}", waitUntil { fogLabel().let { region in it && locked in it } })
            // The middle of the map between the toggle and the bottom bar, Fog showing no sheet:
            // the tracks' state.
            val top = need(id("mode_bar")).visibleBounds.bottom
            val bottom = need(id("bottom_bar")).visibleBounds.top
            tapUntil({ need(id("map_view")).also { device.click(it.visibleBounds.centerX(), (top + bottom) / 2) } }) {
                device.hasObject(id("fog_place_name"))
            }
            openFogMenu()
            retrying { still(levelRow(context.getString(R.string.fog_level_auto))).click() }
            expect("Auto unlocks: ${fogLabel()}", waitUntil { locked !in fogLabel() })
        } finally {
            runCatching { tapUntil({ still(id("mode_normal")) }) { need(id("mode_normal")).isChecked } }
        }
    }

    /** A picked category counts on the Places button, not on Layers, and "Show in this area"
     *  loads its places and says how many. The picks are the phone's, so Playgrounds goes back off. */
    @Test
    fun aPickedCategoryShowsItsPlacesInTheArea() {
        signIn(account)
        val layers = need(id("layers_button")).contentDescription
        setPlaygrounds(false)
        val before = placesLabel()
        try {
            setPlaygrounds(true)
            expect("the badge counts the pick", waitUntil { placesLabel() != before })
            expect("places count on their own button", need(id("layers_button")).contentDescription == layers)
            val offer = still(id("show_in_area")).text
            retrying { need(id("show_in_area")).click() }
            expect("it says what it found", waitUntil {
                device.findObject(id("show_in_area"))?.text?.let { it != offer && !it.endsWith("…") } == true
            })
            setPlaygrounds(false)
            expect("Show in this area goes", device.wait(Until.gone(id("show_in_area")), SHORT_MS))
            expect("the badge back", waitUntil { placesLabel() == before })
        } finally {
            runCatching { setPlaygrounds(false) }
        }
    }

    /** An account with nothing on the map is pointed to Sync: the notice's Sync opens it in
     *  Library's place. */
    @Test
    fun anEmptyMapPointsToSync() {
        val empty = TestAccount.create(tracks = false)
        try {
            signIn(empty)
            tapUntil({ still(id("map_notice_action")) }) { device.hasObject(id("sync_list")) }
            expect("Sync opens the Library tab", need(id("nav_library")).isSelected)
        } finally {
            empty.delete()
        }
    }

    private fun datesLabel(): String = need(id("panel_dates")).let { it.text ?: it.contentDescription.orEmpty() }

    private fun fogLabel(): String = device.findObject(id("mode_fog"))?.contentDescription.orEmpty()

    private fun placesLabel(): String = need(id("places_button")).contentDescription.orEmpty()

    private fun levelRow(name: String) = id("fog_level_radio").textStartsWith(name)

    /** A tap on Fog while it's on opens its menu; a tap during the map's first load is lost. */
    private fun openFogMenu() {
        tapUntil({ still(id("mode_fog")) }) { device.hasObject(id("fog_level_rows")) }
        // A row each for Auto and the levels.
        atLeast(id("fog_level_radio"), 2)
    }

    @Before
    fun wake() = wakeDevice()

    private companion object {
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
