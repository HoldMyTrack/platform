package dev.holdmytrack.android.flows

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import dev.holdmytrack.android.R
import org.junit.After
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Notifications end to end (`apps/docs/SPEC.md` FR-2.13), as [MapFlowsTest] runs its flows: what
 * ended while the app was behind another pops up on the way back, and the You tab's list holds it.
 * Each flow has a fresh account of its own.
 */
@RunWith(AndroidJUnit4::class)
class NotificationFlowsTest {

    private lateinit var account: TestAccount

    /** A failure pops up over the bar and stays; a tap opens the list on its file and reason, and
     *  marking it read leaves the tab without a badge. */
    @Test
    fun aFailedUploadPopsUpAndOpensTheListOnItsReason() {
        signIn(account)
        firstRead()
        device.pressHome()
        account.addFailing("broken.gpx")
        comeBack()
        need(id("pop_up_text"))
        // Longer than a success stays.
        Thread.sleep(OUTLASTS_A_SUCCESS_MS)
        expect("a failure stays", device.hasObject(id("pop_up_text")))
        tapUntil({ still(id("pop_up_text")) }) { device.hasObject(id("notifications_list")) }
        expect("the pop-up went", device.wait(Until.gone(id("pop_up_text")), SHORT_MS))
        // Open on the reason, under the line naming the file.
        expect("its file", device.wait(Until.hasObject(id("notification_text").textContains("broken.gpx")), TIMEOUT_MS))
        expect("the reason", device.wait(Until.hasObject(id("notification_file_text")), TIMEOUT_MS))
        // The tap marked it read.
        expect("read", device.wait(Until.gone(id("notification_read")), TIMEOUT_MS))
        device.pressBack()
        need(id("you_notifications"))
        expect("no badge left", device.wait(Until.gone(id("you_notifications_count")), TIMEOUT_MS))
    }

    /** A track that landed pops up for a few seconds, counts on You, whose numbers read before it
     *  came include it, and its row opens it on the map. */
    @Test
    fun aFinishedUploadCountsOnYouAndOpensItsTrack() {
        signIn(account)
        openYou()
        expect("no tracks yet", device.wait(Until.hasObject(tracksStat("0")), TIMEOUT_MS))
        tapUntil({ still(id("nav_tracks")) }) { device.hasObject(id("mode_bar")) }
        firstRead()
        device.pressHome()
        account.add("west-side.gpx", account.sample("west-side.gpx"))
        comeBack()
        need(id("pop_up_text"))
        expect("a success goes by itself", device.wait(Until.gone(id("pop_up_text")), TIMEOUT_MS))
        openYou()
        expect("counted", need(id("you_notifications_count")).text == "1")
        expect("in the numbers", device.wait(Until.hasObject(tracksStat("1")), TIMEOUT_MS))
        tapUntil({ still(id("you_notifications")) }) { device.hasObject(id("notifications_list")) }
        need(id("notification_text"))
        tapUntil({ still(id("notification_main")) }) { device.hasObject(id("track_actions")) }
    }

    /** A ready download's pop-up opens its page over the list left open on You, without counting
     *  that list as seen: the failure's pop-up stays. */
    @Test
    fun aReadyDownloadOpensItsPageAndLeavesTheFailure() {
        signIn(account)
        openYou()
        tapUntil({ still(id("you_notifications")) }) { device.hasObject(id("notifications_empty")) }
        tapUntil({ still(id("nav_tracks")) }) { device.hasObject(id("mode_bar")) }
        firstRead()
        device.pressHome()
        account.addFailing("broken.gpx")
        account.requestExport()
        comeBackAsLeft()
        expect("both", waitUntil(TIMEOUT_MS) { device.findObjects(id("pop_up_text")).size == 2 })
        // The download ended last, so its pop-up is on top.
        tapUntil({ still(id("pop_up_text")) }) { device.hasObject(id("export_status")) }
        expect("the failure stays", need(id("pop_up_text")).text.contains("broken.gpx"))
    }

    /** Tapped on the download's own page, its pop-up opens no second one over it. */
    @Test
    fun aDownloadReadyOnItsPageOpensNoSecond() {
        signIn(account)
        openYou()
        tapUntil({ still(id("you_privacy")) }) { device.hasObject(id("privacy_add")) }
        scrollTo(id("privacy_download"))
        tapUntil({ still(id("privacy_download")) }) { device.hasObject(id("export_request")) }
        device.pressHome()
        account.requestExport()
        comeBackAsLeft()
        need(id("pop_up_text"))
        tapUntil({ still(id("pop_up_text")) }) { !device.hasObject(id("pop_up_text")) }
        need(id("export_status"))
        device.pressBack()
        need(id("privacy_add"))
    }

    /** A success behind the keyboard keeps its time until the keyboard goes. */
    @Test
    fun aPopUpWaitsForTheKeyboard() {
        signIn(account)
        tapUntil({ still(id("nav_library")) }) { device.hasObject(id("library_search")) }
        firstRead()
        device.pressHome()
        account.add("west-side.gpx", account.sample("west-side.gpx"))
        comeBackAsLeft()
        tapUntil({ still(id("library_search")) }) { keyboardShown() }
        Thread.sleep(OUTLASTS_A_SUCCESS_MS)
        device.pressBack()
        expect("its time waited", device.wait(Until.hasObject(id("pop_up_text")), SHORT_MS))
        expect("and runs again", device.wait(Until.gone(id("pop_up_text")), TIMEOUT_MS))
    }

    /** With none, the list says what will show up; the demo account has no row for it. */
    @Test
    fun anEmptyListSaysWhatShowsUpAndTheDemoHasNone() {
        signIn(account)
        openYou()
        tapUntil({ still(id("you_notifications")) }) { device.hasObject(id("notifications_empty")) }
        expect("nothing to mark", !device.hasObject(By.text(context.getString(R.string.notifications_read_all))))
        signInDemo()
        openYou()
        need(id("you_privacy"))
        expect("no Notifications for the demo", !device.hasObject(id("you_notifications")))
    }

    /** You's Tracks number, reading [count]. */
    private fun tracksStat(count: String) = id("you_stat_tracks").hasDescendant(id("stat_value").text(count))

    /** The first read of a process pops nothing up, so the flow waits for it. */
    private fun firstRead() = Thread.sleep(FIRST_READ_MS)

    @Before
    fun prepareAccount() {
        wakeDevice()
        account = TestAccount.create(tracks = false)
    }

    @After
    fun deleteAccount() = account.delete()

    private companion object {
        const val FIRST_READ_MS = 4_000L
        const val OUTLASTS_A_SUCCESS_MS = 8_000L

        @BeforeClass
        @JvmStatic
        fun prepare() = prepareDevice()

        @AfterClass
        @JvmStatic
        fun restore() = restoreDevice()
    }
}
