package dev.holdmytrack.android.flows

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.Until
import dev.holdmytrack.android.R
import dev.holdmytrack.android.UploadActivity
import org.junit.AfterClass
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Upload end to end, as [MapFlowsTest] runs its flows: a file another app opens in HoldMyTrack is
 * listed and sent only on Upload, and its track reaches Library once processed. The file is
 * opened from the phone's Downloads as a `content://` URI, the only kind Upload takes
 * (`imports/SharedFiles`). Each flow has its own fresh account ([TestAccount]).
 */
@RunWith(AndroidJUnit4::class)
class UploadFlowsTest {

    /** Listed on Upload, nothing sent unasked, then sent on a tap and landed as a track. */
    @Test
    fun aFileOpenedInTheAppIsUploaded() = withFile("west-side.gpx", GPX) { account, file ->
        signIn(account)
        open(file, GPX)
        expect("listed", waitUntil { device.findObject(id("upload_shared_names"))?.text?.contains("west-side.gpx") == true })
        Thread.sleep(UNASKED_MS)
        expect("nothing is sent unasked", account.waitForTracks(0, 0))
        retrying { still(id("upload_shared_send")).click() }
        expect("the list empties", device.wait(Until.gone(id("upload_shared_names")), SHORT_MS))
        expect("landed as a track", account.waitForTracks(1, INGEST_MS))
        expect("nothing refused", device.findObject(id("upload_errors"))?.text.isNullOrEmpty())
        // The way to Library came after the sheet opened, and all of it fits (#1099).
        need(id("upload_see_library"))
        expect("the sheet ends at the screen's edge", waitUntil(SHORT_MS) { sheetPastTheEdge() == 0 })
    }

    /** With Library showing and nothing touched, the upload's own watch reads it again once the
     *  server has processed the file. */
    @Test
    fun anUploadThatFinishesProcessingReachesLibrary() = withFile("evening-loop.tcx", TCX) { account, file ->
        signIn(account)
        open(file, TCX)
        retrying { still(id("upload_shared_send")).click() }
        device.pressBack()
        // Back to Library at once, which reads its page before the file is processed.
        tapUntil({ still(id("nav_library")) }) { device.hasObject(id("library_count")) }
        val first = need(id("library_count")).text
        // Processed before Library read it, the flow can't tell the watch from Library's own read.
        assumeTrue("processed before Library read its page ($first): run with the worker paused", first.startsWith("0"))
        expect("Library caught up by itself", waitUntil(INGEST_MS) { device.findObject(id("library_count"))?.text?.startsWith("1 ") == true })
    }

    /** The app left for the home screen with the keyboard up: the first Back on Upload still closes it (#1089). */
    @Test
    fun backClosesUploadAfterTheKeyboardWasLeftUp() = withFile("evening-loop.tcx", TCX) { account, file ->
        signIn(account)
        tapUntil({ still(id("place_search_button")) }) { device.hasObject(id("place_search_field")) }
        expect("the keyboard up", waitUntil { keyboardShown() })
        goHome()
        open(file, TCX)
        still(id("upload_shared_send"))
        device.pressBack()
        expect("Back closes Upload", device.wait(Until.gone(id("upload_sheet")), SHORT_MS))
    }

    /** How far Upload's sheet runs past the bottom of the screen, in pixels, read in the app: UI
     *  Automator clips what it reports to the screen. Null when Upload isn't on top. */
    private fun sheetPastTheEdge(): Int? {
        val upload = resumedActivity() as? UploadActivity ?: return null
        var past = 0
        instrumentation.runOnMainSync {
            val sheet = upload.findViewById<View>(R.id.upload_sheet)
            val at = IntArray(2).also(sheet::getLocationInWindow)
            past = at[1] + sheet.height - sheet.rootView.height
        }
        return past
    }

    /** Runs [flow] with [name] in the phone's Downloads and a fresh account with no tracks, and
     *  removes both after. */
    private fun withFile(name: String, type: String, flow: (TestAccount, Uri) -> Unit) {
        val account = TestAccount.create(tracks = false)
        var file: Uri? = null
        try {
            // A copy a killed run left would make this one "west-side (1).gpx".
            runCatching { context.contentResolver.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "${MediaStore.Downloads.DISPLAY_NAME} = ?", arrayOf(name)) }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, type)
            }
            file = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
            context.contentResolver.openOutputStream(file)!!.use { it.write(account.sample(name)) }
            flow(account, file)
        } finally {
            file?.let { runCatching { context.contentResolver.delete(it, null, null) } }
            account.delete()
        }
    }

    /** [file] opened in the app, as a file manager opens it. */
    private fun open(file: Uri, type: String) {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(file, type).setPackage(PACKAGE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
        need(id("upload_shared_send"))
    }

    @Before
    fun wake() = wakeDevice()

    private companion object {
        const val GPX = "application/gpx+xml"
        const val TCX = "application/vnd.garmin.tcx+xml"
        /** Long enough for a send nobody asked for to land. */
        const val UNASKED_MS = 4_000L
        const val INGEST_MS = 90_000L

        @BeforeClass
        @JvmStatic
        fun prepare() = prepareDevice()

        @AfterClass
        @JvmStatic
        fun restore() = restoreDevice()
    }
}
