package dev.holdmytrack.android.flows

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.Until
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * The map as it comes back from the home screen, end to end as [MapFlowsTest] runs its flows: a
 * track that arrived while the app was away is listed and drawn on its return, with no tab
 * switched. Each flow has its own fresh account ([TestAccount]).
 */
@RunWith(AndroidJUnit4::class)
class MapReturnFlowsTest {

    /** The empty map's pointer to Sync goes, and the track is listed. */
    @Test
    fun theAppsReturnReadsTheMapAgain() {
        val account = TestAccount.create(tracks = false)
        try {
            signIn(account)
            need(id("map_notice_action"))
            device.pressHome()
            account.add("west-side.gpx", account.sample("west-side.gpx"))
            comeBack()
            expect("the pointer goes", device.wait(Until.gone(id("map_notice_action")), TIMEOUT_MS))
            expandSheet()
            need(id("track_text"))
        } finally {
            account.delete()
        }
    }

    /** The launcher's icon after a sign-in brings back the map left, not another over it: one
     *  Back from it leaves the app (#1051). */
    @Test
    fun theIconBringsBackTheSameMap() {
        val account = TestAccount.create(tracks = false)
        try {
            signIn(account)
            need(id("map_view"))
            repeat(2) {
                device.pressHome()
                comeBack()
            }
            device.pressBack()
            expect("the app left", waitUntil { device.currentPackageName != PACKAGE })
        } finally {
            account.delete()
        }
    }

    /** A track that arrived while a map with tracks was away is drawn on its return, its area's
     *  tiles already loaded without it. */
    @Test
    fun theAppsReturnDrawsTheNewTrack() {
        val account = TestAccount.create(tracks = false)
        try {
            val westSide = account.sample("west-side.gpx")
            account.add("west-side.gpx", westSide)
            signIn(account)
            need(id("map_view"))
            Thread.sleep(SETTLE_MS)
            val before = trackPixels()
            expect("the first track drawn", before > 0)
            device.pressHome()
            // The same track a little south and in another year, in the same view.
            account.add("south.gpx", shifted(westSide))
            comeBack()
            need(id("panel_handle"))
            expect("the second track drawn: $before pixels before, ${trackPixels()} after", waitUntil { trackPixels() > before * 3 / 2 })
        } finally {
            account.delete()
        }
    }

    /** A GPX moved 0.012 degrees south, its times moved to 2019. */
    private fun shifted(gpx: ByteArray): ByteArray {
        val south = Regex("""lat="([0-9.]+)"""").replace(gpx.decodeToString()) { "lat=\"${it.groupValues[1].toDouble() - 0.012}\"" }
        return Regex("<time>20[0-9]{2}").replace(south, "<time>2019").encodeToByteArray()
    }

    /** How many pixels of the map, left of the rail and between the top chrome and the sheet, are
     *  the tracks' color. */
    private fun trackPixels(): Int {
        val shot = instrumentation.uiAutomation.takeScreenshot() ?: return 0
        val width = shot.width
        val height = shot.height
        val pixels = IntArray(width * height)
        shot.getPixels(pixels, 0, width, 0, 0, width, height)
        var count = 0
        for (y in height / 5 until height * 4 / 5) {
            for (x in 0 until width * 3 / 4) {
                val p = pixels[y * width + x]
                if (near(Color.red(p), 0xb0) && near(Color.green(p), 0x7e) && near(Color.blue(p), 0x2e)) count++
            }
        }
        return count
    }

    private fun near(channel: Int, target: Int) = abs(channel - target) < COLOR_TOLERANCE

    @Before
    fun wake() = wakeDevice()

    private companion object {
        /** The map's first frames: the camera flying onto the tracks and the tiles loading. */
        const val SETTLE_MS = 5_000L
        const val COLOR_TOLERANCE = 14

        @BeforeClass
        @JvmStatic
        fun prepare() = prepareDevice()

        @AfterClass
        @JvmStatic
        fun restore() = restoreDevice()
    }
}
