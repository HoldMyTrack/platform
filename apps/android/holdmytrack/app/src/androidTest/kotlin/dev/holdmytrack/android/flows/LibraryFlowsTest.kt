package dev.holdmytrack.android.flows

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Library (`apps/docs/SPEC.md` FR-4.1) end to end on the demo account, as [MapFlowsTest] runs its
 * flows: counted and searched, a row checked and opened on the map, and Sync in its place.
 */
@RunWith(AndroidJUnit4::class)
class LibraryFlowsTest {

    @Test
    fun theDemoFindsATrackOpensItAndReachesSync() {
        signInDemo()
        // Every track, counted, the first page listed.
        tapUntil({ still(id("nav_library")) }) { device.hasObject(id("library_list")) }
        need(id("track_text"))
        expect("the count: ${need(id("library_count")).text}", waitUntil { need(id("library_count")).text.endsWith("tracks") })
        chipsToTheEnd()
        expect("no filter, no Reset", !device.hasObject(id("library_reset")))

        // A search that matches nothing says so; Reset brings every track back.
        retrying { need(id("library_search")).text = NOTHING }
        expect("says nothing matches", waitUntil { device.findObject(id("library_empty"))?.text?.contains(NOTHING) == true })
        chipsToTheEnd()
        retrying { still(id("library_reset")).click() }
        need(id("track_text"))

        // Checking a row offers Download; the demo has no Delete.
        tapUntil({ need(id("track_tile_target")) }) { device.hasObject(id("library_download")) }
        expect("no Delete for the demo", !device.hasObject(id("library_delete")))
        tapUntil({ still(id("library_uncheck")) }) { !device.hasObject(id("library_download")) }

        // A row opens on the Tracks tab, focused.
        tapUntil({ need(id("track_text")) }) { device.hasObject(id("track_actions")) }
        expect("on the Tracks tab", need(id("nav_tracks")).isSelected)

        // Sync opens in Library's place; a tap on the tab goes back.
        tapUntil({ still(id("nav_library")) }) { device.hasObject(id("library_sync")) }
        tapUntil({ still(id("library_sync")) }) { device.hasObject(id("sync_list")) }
        tapUntil({ still(id("nav_library")) }) { device.hasObject(id("library_sync")) }
        expect("Sync gone", device.wait(Until.gone(id("sync_list")), SHORT_MS))
    }

    /** The filter chips scrolled to their end, where Reset sits: the row scrolls sideways. */
    private fun chipsToTheEnd() {
        val chips = need(id("library_chips"))
        retrying { (if (chips.isScrollable) chips else chips.parent).scroll(Direction.RIGHT, 1f) }
    }

    @Before
    fun wake() = wakeDevice()

    private companion object {
        const val NOTHING = "zzzz-no-such-track"

        @BeforeClass
        @JvmStatic
        fun prepare() = prepareDevice()

        @AfterClass
        @JvmStatic
        fun restore() = restoreDevice()
    }
}
