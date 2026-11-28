package dev.holdmytrack.android.flows

import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import dev.holdmytrack.android.MainActivity
import dev.holdmytrack.android.R
import dev.holdmytrack.android.export.ExportViewfinderView
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * The map image export (`apps/docs/SPEC.md` FR-2.11) end to end, as [MapFlowsTest] runs its flows,
 * on a fresh account ([TestAccount]) with the sample tracks.
 */
@RunWith(AndroidJUnit4::class)
class ExportFlowsTest {

    /** The viewfinder opens over the map with the image's size, Show stats waits for checked
     *  tracks, Close puts the map back, a preset sets its own size, and Capture saves the image
     *  and opens the share sheet. The saved image is deleted after. */
    @Test
    fun theViewfinderSizesTheImageAndCaptureSavesAndShares() {
        signIn(account)
        val since = System.currentTimeMillis() / 1000
        try {
            tapUntil({ still(id("export_button")) }) { device.hasObject(id("export_size")) }
            val size = need(id("export_size")).text
            expect("the long side 1920: $size", size.startsWith("1920 × ") || size.endsWith(" × 1920"))
            expect("the chrome steps aside", device.wait(Until.gone(id("mode_bar")), SHORT_MS))
            // Nothing checked: Show stats can't be ticked.
            expect("Show stats off with nothing checked", !need(id("export_stats")).isEnabled)
            tapUntil({ still(id("export_close")) }) { device.hasObject(id("mode_bar")) }
            expect("the viewfinder gone", !device.hasObject(id("export_size")))

            // With a track checked, Show stats previews the server's card in the window.
            expandSheet()
            tapUntil({ need(id("track_tile_target")) }) { checkedRows() == 1 }
            tapUntil({ still(id("export_button")) }) { device.hasObject(id("export_size")) }
            // Show stats is kept on the phone, so an earlier run may have left it ticked.
            expect("Show stats on with a track checked", waitUntil { need(id("export_stats")).isEnabled })
            retrying { need(id("export_stats")).let { if (!it.isChecked) it.click() } }
            expect("the stats card", waitUntil { statsCardShown() })
            tapUntil({ still(id("export_choice")) }) { device.hasObject(By.textStartsWith("Instagram")) }
            val square = context.getString(R.string.export_preset, "Instagram", context.getString(R.string.export_row_square))
            retrying { need(By.text(square)).click() }
            expect("the preset's size", waitUntil { device.findObject(id("export_size"))?.text == "1080 × 1080" })

            retrying { still(id("export_capture")).click() }
            expect("the image is made", device.wait(Until.gone(id("export_capture")), TIMEOUT_MS))
            expect("the share sheet", device.wait(Until.hasObject(By.pkg(CHOOSER)), TIMEOUT_MS))
            device.pressBack()
            expect("saved to Pictures", savedSince(since) > 0)
        } finally {
            runCatching { deleteSavedSince(since) }
            runCatching { uncheckAll() }
        }
    }

    /** Whether the window draws the server's stats card, read in the app: it's painted, not a view. */
    private fun statsCardShown(): Boolean {
        var shown = false
        instrumentation.runOnMainSync {
            val main = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>().singleOrNull() ?: return@runOnMainSync
            shown = main.findViewById<ExportViewfinderView>(R.id.export_frame)?.statsCard != null
        }
        return shown
    }

    private fun savedSince(seconds: Long): Int =
        context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media._ID), SAVED, arrayOf("$seconds"), null)
            ?.use { it.count } ?: 0

    private fun deleteSavedSince(seconds: Long) {
        context.contentResolver.delete(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, SAVED, arrayOf("$seconds"))
    }

    @Before
    fun wake() = wakeDevice()

    private companion object {
        /** The app's images in Pictures/HoldMyTrack added since a time, in seconds. */
        const val SAVED = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE 'Pictures/HoldMyTrack%' AND ${MediaStore.Images.Media.DATE_ADDED} >= ?"
        /** The system's share sheet: the intent resolver, or the framework on older versions. */
        val CHOOSER: Pattern = Pattern.compile("com\\.android\\.intentresolver|android")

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
