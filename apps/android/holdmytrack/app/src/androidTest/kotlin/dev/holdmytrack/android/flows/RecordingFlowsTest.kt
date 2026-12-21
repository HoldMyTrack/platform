package dev.holdmytrack.android.flows

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import dev.holdmytrack.android.MainActivity
import dev.holdmytrack.android.R
import dev.holdmytrack.android.recording.RecordedPoint
import dev.holdmytrack.android.recording.RecordingService
import dev.holdmytrack.android.recording.db.LiveRecordingJournal
import org.junit.After
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * Crash recovery (`apps/docs/SPEC.md` FR-5.1) end to end, as [MapFlowsTest] runs its flows. The
 * app runs in the test's process, so it can't be killed and come back; a journal row with no
 * recording running is what a process death leaves (`apps/android/docs/IMPLEMENTATION.md` §5), so
 * the flow writes one and starts the app again, whose map looks for a leftover as it binds to the
 * idle service. One fresh account ([TestAccount]) serves the class.
 */
@RunWith(AndroidJUnit4::class)
class RecordingFlowsTest {

    /** The leftover is asked about: Discard, asked first, drops it; Resume brings it back paused,
     *  its moving time going on from where it was and no place search over its status, and Discard
     *  on its Save screen drops it. */
    @Test
    fun aRecordingTheAppDiesInIsOfferedBack() {
        signIn(account)
        leaveARecording()
        start()
        offered()
        retrying { need(By.res("android", "button2")).click() }
        expect("Discard asks first", device.wait(Until.hasObject(By.text(context.getString(R.string.recording_discard_confirm_title))), SHORT_MS))
        retrying { need(By.res("android", "button1")).click() }
        expect("no recording", device.wait(Until.gone(id("recording_status")), SHORT_MS))
        expect("nothing left over", LiveRecordingJournal(context).leftover() == null)

        // Made again with the place search open, as when the system killed the app under it.
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        leaveARecording()
        val searching = liveActivities().filterIsInstance<MainActivity>().single()
        instrumentation.runOnMainSync { searching.recreate() }
        offered()
        retrying { need(By.res("android", "button1")).click() }
        need(id("recording_status"))
        expect("the search closed", !device.hasObject(id("place_search_field")))
        expect("the moving time goes on from where it was", waitUntil { device.findObject(id("recording_status_time"))?.text?.startsWith("0:01:") == true })
        retrying { still(id("recording_status_stop")).click() }
        retrying { need(By.res("android", "button1")).click() }
        need(id("recording_discard"))
        device.waitForIdle()
        retrying { still(id("recording_discard")).click() }
        retrying { need(By.res("android", "button1")).click() }
        expect("the Save screen closed", device.wait(Until.gone(id("recording_save")), TIMEOUT_MS))
        expect("no recording", !device.hasObject(id("recording_status")))
    }

    private fun offered() {
        expect("the leftover is asked about", device.wait(Until.hasObject(By.text(context.getString(R.string.recording_leftover_title))), TIMEOUT_MS))
    }

    /** A recording past a minute of moving time in the journal, as one the process died in leaves
     *  it: two fixes around Cleveland's Public Square. */
    private fun leaveARecording() {
        val journal = LiveRecordingJournal(context)
        val id = "flows-${System.currentTimeMillis()}"
        val now = Instant.now()
        journal.begin(id, account.email)
        journal.append(id, 0, RecordedPoint(41.4993, -81.6944, 200f, now.minusSeconds(LEFT_S)), movingMs = 0, distanceM = 0.0)
        journal.append(id, 1, RecordedPoint(41.5050, -81.6944, 200f, now), movingMs = LEFT_S * 1_000, distanceM = 630.0)
    }

    @Before
    fun wake() = wakeDevice()

    /** A recording a failed flow left running or in the journal would be offered to every flow after. */
    @After
    fun endRecording() {
        RecordingService.forgetAccount(context, account.email)
    }

    private companion object {
        /** The leftover's moving time, past the minute a recording needs to be kept. */
        const val LEFT_S = 62L

        lateinit var account: TestAccount

        @BeforeClass
        @JvmStatic
        fun createAccount() {
            prepareDevice()
            account = TestAccount.create(tracks = false)
        }

        @AfterClass
        @JvmStatic
        fun deleteAccount() {
            restoreDevice()
            if (::account.isInitialized) account.delete()
        }
    }
}
