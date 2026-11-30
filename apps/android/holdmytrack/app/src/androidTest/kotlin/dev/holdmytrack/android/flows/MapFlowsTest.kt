package dev.holdmytrack.android.flows

import android.os.SystemClock
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import dev.holdmytrack.android.MainActivity
import dev.holdmytrack.android.R
import dev.holdmytrack.android.recording.RecordingService
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.regex.Pattern

/**
 * End-to-end flows over the map's state rules, on an emulator against the dev stack the app was
 * built for (`docs/DEVELOPMENT.md`, "Android verification"): new Dates keeping Checked and Hidden
 * on the tracks still listed, a dimmed Edit tab saying why on a tap, a Trip opened from the Trips
 * tab and closed by Back, a recording
 * reaching the Sync sheet, the keyboard covering the map without shortening it, and a Trip
 * renamed and sent from its sheets, the Private location editor keeping Save above the keyboard,
 * the Type picker adding a type from its sheet, and the open Trip's totals on screen after a
 * rotation, the notification's Stop asking first, and the camera following a recording. One fresh
 * account ([TestAccount]) serves the class, in method-name order.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class MapFlowsTest {

    /** Edit over two tracks: a tap on the dimmed Route tab says why under the tabs and leaves
     *  the Track tab open. Its rows are unchecked again for the next flow. */
    @Test
    fun a_aDimmedEditTabSaysWhyOnATap() {
        signIn()
        expandSheet()
        atLeast(id("track_tile_target"), 2)
        for (row in 0..1) {
            tapUntil({ device.findObjects(id("track_tile_target"))[row] }) { checkedRows() > row }
        }
        try {
            tapUntil({ still(id("panel_edit")) }) { device.hasObject(id("edit_tab_route")) }
            need(id("edit_tab_route")).click()
            val reason = context.getString(R.string.edit_route_check_one)
            expect("the Route tab's reason", device.wait(Until.hasObject(id("edit_tab_blocked").text(reason)), TIMEOUT_MS))
            need(id("edit_track_panel"))
        } finally {
            // Out of Edit and nothing checked, whatever failed, so the next flow starts as before;
            // a cleanup that fails too leaves the first failure the one reported.
            runCatching {
                device.findObject(id("edit_cancel"))?.click()
                device.wait(Until.gone(id("edit_tab_route")), TIMEOUT_MS)
                expandSheet()
                while (checkedRows() > 0) {
                    val checked = checkedRows()
                    tapUntil({ device.findObject(checkedTiles()) }) { checkedRows() < checked }
                }
            }
        }
    }

    /** `docs/SPEC.md` FR-5.8: a list reloaded for new Dates keeps Checked and Hidden on the tracks
     *  still listed. */
    @Test
    fun a_newDatesKeepCheckedAndHiddenOnTheTracksStillListed() {
        signIn()
        expandSheet()
        // The opening view lists the newest two: Mill Creek Falls (Oct 6), then Evening Loop (Oct 5).
        atLeast(id("track_tile_target"), 2)
        for (row in 0..1) {
            tapUntil({ device.findObjects(id("track_tile_target"))[row] }) { checkedRows() > row }
        }
        need(id("track_actions"))
        need(id("panel_visibility")).click()
        expect("two rows hidden", count(id("track_hidden"), 2))

        // From Oct 6, by each track's local day in New York: Mill Creek Falls stays listed, Evening
        // Loop goes, and the camera flies onto Mill Creek Falls.
        pickFrom(LocalDate.of(2026, 10, 6))
        expandSheet()
        expect("only Mill Creek Falls listed", count(id("track_text"), 1))
        expect("Mill Creek Falls still hidden", count(id("track_hidden"), 1))
        expect("Mill Creek Falls still checked", count(checkedTiles(), 1))
        need(id("track_actions"))
    }

    @Test
    fun b_theTripsTabOpensTheNewestTripAndBackReturnsToTheArea() {
        signIn()
        val members = listOf(account.idsByDay.getValue("2026-10-01"), account.idsByDay.getValue("2026-10-06"))
        account.createTrip(TRIP, members)
        openTrips()
        expandSheet()
        need(By.text(TRIP))
        expect("the Trip's two rows", count(id("track_text"), 2))

        device.pressBack()
        assertTrue("Trip closed", device.wait(Until.gone(By.text(TRIP)), TIMEOUT_MS))
        // Back to the map collapses the sheet; until it has, the handle still offers Collapse.
        need(id("panel_handle").descStartsWith("Expand"))
        expandSheet()
        assertTrue("the range's rows", device.wait(Until.hasObject(id("track_text")), TIMEOUT_MS))
    }

    /** The keyboard covers the map and never shortens it
     *  (`apps/android/docs/IMPLEMENTATION.md` §1.3): a shorter map shows less ground, and the
     *  next camera move, such as Dates' flight, lists only that, dropping Checked and Hidden from
     *  the rest (`docs/SPEC.md` FR-5.8). */
    @Test
    fun d_theKeyboardCoversTheMapWithoutShorteningIt() {
        signIn()
        expandSheet()
        val before = mapHeight()
        // Dates' From, typed: the keyboard comes up over the map and the bottom bar.
        tapUntil({ still(id("panel_dates")) }) { device.hasObject(id("dates_after")) }
        // Dates is a sheet along the bottom, capped at 60% of the screen, the map in view above it.
        expect("Dates within its cap", still(id("map_sheet_toolbar")).visibleBounds.top >= device.displayHeight * 2 / 5)
        need(id("dates_after")).click()
        need(id("mtrl_picker_header_toggle")).click()
        expect("the keyboard up", waitUntil { keyboardShown() })
        // A shortened map is so as soon as the keyboard is: watched for a few seconds.
        val heights = (1..KEYBOARD_SAMPLES).map { Thread.sleep(250); mapHeight() }
        expect("the map ${before}px tall under the keyboard, not ${heights.distinct()}", heights.all { it == before })
        // Out without setting anything: the keyboard, the picker, then Dates.
        device.pressBack()
        expect("the keyboard down", waitUntil { !keyboardShown() })
        device.pressBack()
        tapUntil({ still(By.text(context.getString(R.string.dates_done))) }) { !device.hasObject(id("dates_after")) }
    }

    /** Edit trip and Send a copy are sheets: Save waits for a Name and closes once saved; Send
     *  stays open on "Sent to …" until Close. */
    @Test
    fun e_aTripIsRenamedAndSentFromSheets() {
        signIn()
        account.createTrip(SHEET_TRIP, listOf(account.idsByDay.getValue("2026-10-01")))
        openTrips()
        expandSheet()
        need(By.text(SHEET_TRIP))
        // The newest Trip's folder is the first. A list redraw that lands mid-tap loses it.
        tapUntil({ need(id("trip_edit")) }) { device.hasObject(id("trip_dialog_name")) }
        val name = need(id("trip_dialog_name"))
        name.text = ""
        expect("no Save without a Name", waitUntil { device.findObject(By.text("Save"))?.isEnabled == false })
        name.text = RENAMED_TRIP
        // The sheet rides up with the keyboard: tapped once it has settled.
        retrying { still(By.text("Save").enabled(true)).click() }
        assertTrue("the sheet closed once saved", device.wait(Until.gone(id("trip_dialog_name")), TIMEOUT_MS))
        need(By.text(RENAMED_TRIP))

        tapUntil({ need(id("trip_send")) }) { device.hasObject(id("send_copy_email")) }
        need(id("send_copy_email")).text = "nobody@example.com"
        retrying { still(By.text("Send").enabled(true)).click() }
        need(id("send_copy_status").textStartsWith("Sent to nobody@example.com"))
        // The sheet grows with the "Sent to …" line: Close is tapped once it has settled.
        tapUntil({ still(By.desc("Close")) }) { !device.hasObject(id("send_copy_email")) }
    }

    /** The Private location editor is a sheet over the live map: with the keyboard up for Name,
     *  Save stays above it, and Cancel closes it without saving. */
    @Test
    fun f_thePrivateLocationEditorKeepsSaveAboveTheKeyboard() {
        signIn()
        // You › Privacy › Add, as a person gets there.
        tapUntil({ still(id("nav_you")) }) { device.hasObject(id("you_privacy")) }
        retrying { need(id("you_privacy")).click() }
        retrying { need(id("privacy_add")).click() }
        retrying { need(id("private_editor_name")).click() }
        expect("the keyboard up", waitUntil { keyboardShown() })
        expect("Save above the keyboard", waitUntil { saveAboveKeyboard() })
        // Cancel with the keyboard still up: Back would close the editor once it's down.
        retrying { still(id("private_editor_cancel")).click() }
        assertTrue("Cancel closed the editor", device.wait(Until.gone(id("private_editor")), TIMEOUT_MS))
    }

    /** The Type field's picker is a sheet: a search with no match offers an Add row, which sets
     *  the field and closes it. Edit is cancelled, so nothing is saved. */
    @Test
    fun g_theTypePickerAddsANewTypeFromItsSheet() {
        signIn()
        expandSheet()
        // need waits for a row: the list may still be loading once the sheet has opened.
        tapUntil({ need(id("track_tile_target")) }) { checkedRows() > 0 }
        try {
            tapUntil({ still(id("panel_edit")) }) { device.hasObject(id("edit_type")) }
            tapUntil({ still(id("edit_type")) }) { device.hasObject(id("picker_search")) }
            need(id("picker_search")).text = NEW_TYPE
            retrying { still(By.textStartsWith(context.getString(R.string.recording_type_add, NEW_TYPE))).click() }
            assertTrue("the picker closed", device.wait(Until.gone(id("picker_search")), TIMEOUT_MS))
            expect("the field shows the new type", waitUntil { device.findObject(id("edit_type"))?.text?.contains(NEW_TYPE, ignoreCase = true) == true })
            need(id("edit_cancel")).click()
            val title = context.getString(R.string.edit_discard_title)
            expect("Cancel asks before dropping the type", device.wait(Until.hasObject(By.text(title)), TIMEOUT_MS))
            need(By.res("android", "button1")).click()
            expect("Discard closes Edit", device.wait(Until.gone(id("edit_type")), TIMEOUT_MS))
        } finally {
            runCatching {
                device.findObject(id("edit_cancel"))?.click()
                if (device.hasObject(id("edit_type"))) device.wait(Until.findObject(By.res("android", "button1")), 2_000)?.click()
                device.wait(Until.gone(id("edit_type")), TIMEOUT_MS)
                expandSheet()
                while (checkedRows() > 0) {
                    val checked = checkedRows()
                    tapUntil({ device.findObject(checkedTiles()) }) { checkedRows() < checked }
                }
            }
        }
    }

    /** Whether the editor's Save is wholly on screen above the keyboard, read in the app: UI
     *  Automator sees a view the keyboard covers as on screen. An emulator with a hardware keyboard
     *  shows only a floating bar, with no inset, so there Save needs only to be on screen. */
    private fun saveAboveKeyboard(): Boolean {
        var above = false
        instrumentation.runOnMainSync {
            val main = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>().singleOrNull() ?: return@runOnMainSync
            val save = main.findViewById<View>(R.id.private_editor_save)
            val insets = ViewCompat.getRootWindowInsets(save) ?: return@runOnMainSync
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val at = IntArray(2).also(save::getLocationOnScreen)
            above = save.isShown && at[1] + save.height <= main.window.decorView.height - keyboard
        }
        return above
    }

    /** The map view's height in the app, read on its main thread: UI Automator sees only the
     *  dialog on top. */
    private fun mapHeight(): Int {
        var height = 0
        instrumentation.runOnMainSync {
            val main = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>().single()
            height = main.findViewById<View>(R.id.map_view).height
        }
        return height
    }

    private fun keyboardShown(): Boolean = device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")

    @Test
    fun c_aSavedRecordingReachesLibrary() {
        signIn()
        // Its own name each run, so a walk an earlier run left can't pass for this one.
        val walk = "$WALK ${System.currentTimeMillis() % 100_000}"
        walking {
            need(id("record_button")).click()
            need(id("recording_status"))
            // A recording keeps only past a minute of moving time (`RecordingRules.MIN_DURATION_MS`).
            Thread.sleep(RECORDING_MS)
            need(id("recording_status_stop")).click()
            need(By.res("android", "button1")).click()
            // The Save screen fills its fields once the recording loads, replacing the views.
            need(id("recording_save"))
            device.waitForIdle()
            retrying { need(id("recording_name")).text = walk }
            retrying { need(id("recording_save")).click() }
            assertTrue("the Save screen closed", device.wait(Until.gone(id("recording_save")), TIMEOUT_MS))
        }
        need(id("panel_handle"))
        // Save sends it: once the server has processed it, Library lists it. Library reads its
        // page each time it opens, so it's opened again until the walk is there.
        tapUntil({ still(id("nav_library")) }) { device.hasObject(id("library_search")) }
        retrying { need(id("library_search")).text = walk }
        // The row's title: the search field holds the same text.
        val row = id("track_title").text(walk)
        // Listed once the count reads "1 of …" too: the newest walk heads the list before the
        // search applies, and the search's page read would clear a check made there.
        val searched = id("library_count").textStartsWith("1 of ")
        val deadline = SystemClock.uptimeMillis() + INGEST_MS
        while (!waitUntil(SHORT_MS) { device.hasObject(searched) && device.hasObject(row) }) {
            if (SystemClock.uptimeMillis() > deadline) fail("the saved walk never reached Library")
            retrying { need(id("nav_tracks")).click() }
            retrying { need(id("nav_library")).click() }
        }
        // Gone again, so the test account doesn't fill up with walks: checked by its tile, the
        // search leaving it the only row, then Delete. The sheet may still be sliding up, which
        // loses a tap.
        tapUntil({ still(id("track_tile_target")) }) { device.hasObject(id("library_delete")) }
        retrying { need(id("library_delete")).click() }
        retrying { need(By.res("android", "button1")).click() }
        assertTrue("the walk was deleted", device.wait(Until.gone(row), TIMEOUT_MS))
    }

    /** The notification's Stop asks first in the app (`RecordingController.confirmStop`): Keep
     *  recording keeps it, Stop ends it. Under a minute of moving time, the stopped walk is
     *  dropped, so nothing is left to clean up. */
    @Test
    fun i_theNotificationsStopAsksFirst() {
        signIn()
        walking {
            need(id("record_button")).click()
            need(id("recording_status"))
            tapNotificationStop()
            need(By.text(context.getString(R.string.recording_stop_confirm_title)))
            need(By.res("android", "button2")).click()
            assertTrue("Keep recording keeps it", device.wait(Until.hasObject(id("recording_status")), SHORT_MS))
            tapNotificationStop()
            need(By.text(context.getString(R.string.recording_stop_confirm_title)))
            need(By.res("android", "button1")).click()
            assertTrue("Stop ends it", device.wait(Until.gone(id("recording_status")), TIMEOUT_MS))
            // Past a minute of moving time, Stop keeps the walk and opens its Save screen; under
            // it, the walk is dropped, which is what leaves nothing behind.
            if (device.wait(Until.hasObject(id("recording_save")), SHORT_MS)) {
                retrying { need(id("recording_discard")).click() }
                retrying { need(By.res("android", "button1")).click() }
                fail("the walk ran past a minute and was kept; discarded")
            }
        }
    }

    /** While recording, the Tracks tab keeps its sheet and mode toggle and the camera follows,
     *  Find my location saying so; a drag frees it and a tap on Find my location follows again
     *  (`apps/docs/SPEC.md` FR-5.1). Stopped under a minute of moving time, the walk is dropped. */
    @Test
    fun j_theCameraFollowsARecordingUntilDragged() {
        signIn()
        walking {
            need(id("record_button")).click()
            need(id("recording_status"))
            val following = context.getString(R.string.locate_following)
            expect("the sheet and the mode toggle stay", device.hasObject(id("panel_handle")) && device.hasObject(id("mode_bar")))
            expect("the camera follows", waitUntil { locateState() == following })
            retrying { need(id("map_view")).swipe(Direction.LEFT, 0.4f) }
            expect("a drag frees it", waitUntil { locateState() == context.getString(R.string.locate_free) })
            retrying { still(id("locate_button")).click() }
            expect("Find my location follows again", waitUntil { locateState() == following })
            retrying { need(id("recording_status_stop")).click() }
            need(By.res("android", "button1")).click()
            assertTrue("Stop ends it", device.wait(Until.gone(id("recording_status")), TIMEOUT_MS))
        }
    }

    /** What Find my location tells a screen reader while it's the follow toggle. */
    private fun locateState(): String? {
        val activity = resumedActivity() ?: return null
        var state: CharSequence? = null
        instrumentation.runOnMainSync { state = activity.findViewById<View>(R.id.locate_button)?.let(ViewCompat::getStateDescription) }
        return state?.toString()
    }

    /** From the home screen, as a person does: the shade, then the recording notification's Stop. */
    private fun tapNotificationStop() {
        device.pressHome()
        device.openNotification()
        // Some versions show action labels in capitals.
        val label = Pattern.compile(Pattern.quote(context.getString(R.string.recording_stop)), Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
        val stop = By.pkg("com.android.systemui").text(label)
        if (!device.wait(Until.hasObject(stop), SHORT_MS)) {
            // Collapsed under other notifications: its actions show once it's expanded.
            val title = need(By.pkg("com.android.systemui").text(context.getString(R.string.recording_notification_title)))
            title.swipe(Direction.DOWN, 1f)
        }
        // The shade slides down, and a tap before it has settled is lost; the notification is
        // posted again every few seconds, replacing the view.
        retrying { still(stop).click() }
    }

    /** Sets Dates' From to [day] through its sheet and the picker's calendar, then Done. Not typed:
     *  the dialogs slide as the keyboard comes and goes, and taps land on what moved under
     *  ([d_theKeyboardCoversTheMapWithoutShorteningIt] has the keyboard's own case). */
    private fun pickFrom(day: LocalDate) {
        need(id("panel_dates")).click()
        // The sheet slides up: From is tapped once it has settled.
        tapUntil({ still(id("dates_after")) }) { device.hasObject(id("month_navigation_fragment_toggle")) }
        // The picker opens on the first track's month, so the day is forward of it.
        val month = day.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault()))
        fun shown(): String {
            var text = ""
            retrying { text = need(id("month_navigation_fragment_toggle")).text }
            return text
        }
        var pages = 0
        while (shown() != month && pages++ < MONTHS) {
            retrying { need(id("month_navigation_next")).click() }
            device.waitForIdle()
        }
        expect("the picker shows $month", shown() == month)
        // By its label, which names the month: the calendar keeps the months either side laid out too.
        val label = day.format(DateTimeFormatter.ofPattern("MMMM d", Locale.getDefault()))
        // The header names the selection, "Oct 6, 2026".
        val picked = Regex("""\b${day.format(DateTimeFormatter.ofPattern("MMM", Locale.getDefault()))}\w*\.? ${day.dayOfMonth}\b""")
        tapUntil({ need(By.descContains(label)) }) { picked.containsMatchIn(need(id("mtrl_picker_header_selection_text")).text) }
        tapUntil({ need(id("confirm_button")) }) { !device.hasObject(id("confirm_button")) }
        tapUntil({ still(By.text(context.getString(R.string.dates_done))) }) { !device.hasObject(id("dates_after")) }
    }

    /** The sheet's content ends where the screen does at its resting height, after a rotation too
     *  (`TracksPanel.fitContent`): the open Trip's totals show above the bottom bar, the sheet
     *  not dragged. */
    @Test
    fun h_theOpenTripsTotalsStayOnScreenAfterARotation() {
        signIn()
        account.createTrip(ROTATION_TRIP, listOf(account.idsByDay.getValue("2026-10-01")))
        openTrips()
        need(By.text(ROTATION_TRIP))
        expect("the totals on screen", waitUntil { totalsOnScreen() })
        try {
            device.setOrientationLandscape()
            device.waitForIdle()
            device.setOrientationNatural()
            device.waitForIdle()
            expect("the totals on screen after a rotation", waitUntil { totalsOnScreen() })
        } finally {
            device.unfreezeRotation()
        }
    }

    /** The open Trip's totals start above the bottom bar. */
    private fun totalsOnScreen(): Boolean {
        val totals = device.findObject(id("trips_stats")) ?: return false
        val bar = device.findObject(id("bottom_bar")) ?: return false
        return totals.visibleBounds.height() > 0 && totals.visibleBounds.top < bar.visibleBounds.top
    }

    private fun signIn() = signIn(account)

    @Before
    fun wake() = wakeDevice()

    /** A recording a failed flow left running would hide the sheet from every flow after it. */
    @After
    fun endRecording() {
        RecordingService.forgetAccount(context, account.email)
    }

    private companion object {
        /** How long the server may take to process a sent recording. */
        const val INGEST_MS = 120_000L
        /** Months the picker may page forward to reach a day: Dates' bounds span the account. */
        const val MONTHS = 24
        /** Quarter seconds the map's height is read under the keyboard. */
        const val KEYBOARD_SAMPLES = 12
        const val RECORDING_MS = 70_000L
        const val TRIP = "Flows trip"
        const val SHEET_TRIP = "Sheets trip"
        const val ROTATION_TRIP = "Rotation trip"
        const val NEW_TYPE = "Sheet picker walk"
        const val RENAMED_TRIP = "Sheets trip, renamed"
        const val WALK = "Flows walk"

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
