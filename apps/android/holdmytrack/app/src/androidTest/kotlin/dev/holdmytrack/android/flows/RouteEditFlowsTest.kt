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
import kotlin.math.hypot

/**
 * The Edit window's Route tab end to end, as [MapFlowsTest] runs its flows: a Chop and a Split
 * saved, a Bridge and a Break saved, and a point added, deleted and moved on the map. Each flow
 * has its own fresh account ([TestAccount]) holding one sample track.
 */
@RunWith(AndroidJUnit4::class)
class RouteEditFlowsTest {

    /** Chop and Undo, then a Chop saved, then a Split saved: a second track. */
    @Test
    fun aChopAndASplitAreSaved() = withTrack { account, track ->
        openRouteTab()
        // The low knob a third of the way: Chop keeps the rest; Undo brings it back.
        moveLowKnob(0.33)
        retrying { still(id("edit_route_chop")).click() }
        expect("Chop is a step", waitUntil { need(id("edit_route_undo")).isEnabled })
        retrying { need(id("edit_route_undo")).click() }
        expect("Undo takes it back", waitUntil { !need(id("edit_route_undo")).isEnabled })

        val before = account.distance(track)!!
        moveLowKnob(0.25)
        retrying { still(id("edit_route_chop")).click() }
        retrying { still(id("edit_save")).click() }
        expect("Edit closed once saved", device.wait(Until.gone(id("edit_route_panel")), TIMEOUT_MS))
        expect("the chop is saved", waitUntil { account.routeEdit(track)?.containsKey("keep") == true })
        // Reprocessed: the track shorter than before the chop, not only not yet marked pending.
        expect("reprocessed", waitUntil(REPROCESS_MS) { account.distance(track)?.let { it < before } == true && account.waitForTracks(1, 0) })

        // Split at a knob: two tracks once both parts are processed.
        openRouteTab()
        moveLowKnob(0.5)
        retrying { still(id("edit_route_split")).click() }
        val note = context.getString(R.string.edit_route_split_note, "").substringBefore(" at ")
        expect("Save says it splits", device.wait(Until.hasObject(By.textStartsWith(note)), SHORT_MS))
        retrying { still(id("edit_save")).click() }
        expect("Edit closed once saved", device.wait(Until.gone(id("edit_route_panel")), TIMEOUT_MS))
        expect("split in two", account.waitForTracks(2, SPLIT_MS))
    }

    /** A Bridge saved, then a Break over the same knobs saved: each reprocessed shorter, since a
     *  Bridge's join counts and a Break's gap doesn't (ADR-0050). */
    @Test
    fun aBridgeAndABreakAreSaved() = withTrack { account, track ->
        val recorded = account.distance(track)!!
        openRouteTab()
        moveLowKnob(0.3)
        moveHighKnob(0.6)
        retrying { still(id("edit_route_bridge")).click() }
        expect("Bridge is a step", waitUntil { need(id("edit_route_undo")).isEnabled })
        retrying { still(id("edit_save")).click() }
        expect("Edit closed once saved", device.wait(Until.gone(id("edit_route_panel")), TIMEOUT_MS))
        expect("the bridge is saved", waitUntil { account.routeEdit(track)?.containsKey("remove") == true })
        expect("reprocessed", waitUntil(REPROCESS_MS) { account.distance(track)?.let { it < recorded } == true && account.waitForTracks(1, 0) })
        val bridged = account.distance(track)!!

        openRouteTab()
        moveLowKnob(0.3)
        moveHighKnob(0.6)
        retrying { still(id("edit_route_break")).click() }
        expect("Break is a step", waitUntil { need(id("edit_route_undo")).isEnabled })
        retrying { still(id("edit_save")).click() }
        expect("Edit closed once saved", device.wait(Until.gone(id("edit_route_panel")), TIMEOUT_MS))
        expect("the break is saved", waitUntil { account.routeEdit(track)?.containsKey("break") == true })
        expect("reprocessed without its gap", waitUntil(REPROCESS_MS) { account.distance(track)?.let { it < bridged } == true && account.waitForTracks(1, 0) })
    }

    /** Add point puts a point where the map is tapped, one more on the count, and Undo takes it
     *  back. */
    @Test
    fun addAPointOnTheMap() = withTrack { _, _ ->
        openRouteTab()
        Thread.sleep(CAMERA_MS)
        val before = need(id("edit_route_count")).text
        retrying { still(id("edit_route_add_point")).click() }
        val map = need(id("map_view")).visibleBounds
        val bottom = still(id("edit_window")).visibleBounds.top
        device.click(map.centerX(), (map.top + map.height() / 10 + bottom) / 2)
        expect("a point more", waitUntil { need(id("edit_route_count")).text != before })
        expect("the add is a step", need(id("edit_route_undo")).isEnabled)
        retrying { need(id("edit_route_undo")).click() }
        expect("Undo takes it back", waitUntil { need(id("edit_route_count")).text == before })
        retrying { still(id("edit_cancel")).click() }
        device.wait(Until.findObject(By.text(context.getString(R.string.edit_discard))), SHORT_MS)?.click()
    }

    /** Delete point takes out the point tapped on the map, and Undo puts it back; Move point drags
     *  one, a step with no point fewer. */
    @Test
    fun deleteAndMoveAPointOnTheMap() = withTrack { _, _ ->
        openRouteTab()
        // The camera onto the track.
        Thread.sleep(CAMERA_MS)
        val before = need(id("edit_route_count")).text
        retrying { still(id("edit_route_delete_point")).click() }

        // Taps over the map above the editor until one lands on a point, from the middle of the
        // band, where the camera centres the track, outward.
        val map = need(id("map_view")).visibleBounds
        val top = map.top + map.height() / 10
        val bottom = still(id("edit_window")).visibleBounds.top
        val centreX = map.centerX()
        val centreY = (top + bottom) / 2
        val spots = (top until bottom step GRID_PX).flatMap { y -> (map.left + GRID_PX until map.right - GRID_PX step GRID_PX).map { x -> x to y } }
            .sortedBy { (x, y) -> hypot((x - centreX).toDouble(), (y - centreY).toDouble()) }
        var hit: Pair<Int, Int>? = null
        for ((x, y) in spots) {
            device.click(x, y)
            // The map holds a single tap until its double tap can't follow; the wait also keeps
            // the next tap from being a double tap.
            Thread.sleep(TAP_GAP_MS)
            if (need(id("edit_route_count")).text != before) {
                hit = x to y
                break
            }
        }
        val point = hit ?: fail("no tap on the track deleted a point")
        // Undo takes each delete back, however many taps landed.
        var steps = 0
        while (need(id("edit_route_undo")).isEnabled) {
            retrying { need(id("edit_route_undo")).click() }
            device.waitForIdle()
            steps++
            if (steps > MAX_UNDOS) fail("Undo never ran out")
        }
        expect("a delete to undo", steps > 0)
        expect("every point back", need(id("edit_route_count")).text == before)

        // The same place pressed and dragged in Move point mode: one step, no point fewer.
        retrying { still(id("edit_route_move_point")).click() }
        device.drag(point.first, point.second, point.first + DRAG_PX, point.second + DRAG_PX / 2, DRAG_STEPS)
        expect("the move is a step", waitUntil { need(id("edit_route_undo")).isEnabled })
        expect("no point fewer", need(id("edit_route_count")).text == before)
        retrying { still(id("edit_cancel")).click() }
        device.wait(Until.findObject(By.text(context.getString(R.string.edit_discard))), SHORT_MS)?.click()
    }

    /** Runs [flow] on a fresh account holding West Side alone, and deletes it after. */
    private fun withTrack(flow: (TestAccount, String) -> Unit) {
        val account = TestAccount.create(tracks = false)
        try {
            account.add(SAMPLE, account.sample(SAMPLE))
            signIn(account)
            flow(account, account.ids.single())
        } finally {
            account.delete()
        }
    }

    /** The only track focused, Edit opened on it, and its Route tab picked. */
    private fun openRouteTab() {
        expandSheet()
        if (!device.hasObject(id("track_actions"))) tapUntil({ need(id("track_text")) }) { device.hasObject(id("track_actions")) }
        // Edit waits for the track to be processed again after a save.
        expect("Edit on", waitUntil { device.findObject(id("panel_edit"))?.isEnabled == true })
        tapUntil({ still(id("panel_edit")) }) { device.hasObject(id("edit_tab_route")) }
        tapUntil({ still(id("edit_tab_route")) }) { device.hasObject(id("edit_route_chop")) }
    }

    /** The range's low knob dragged from its start to [fraction] of its width. */
    private fun moveLowKnob(fraction: Double) {
        val range = boundsInApp(R.id.edit_route_slider)
        val from = range.left + range.width() / 25
        device.drag(from, range.centerY(), range.left + (range.width() * fraction).toInt(), range.centerY(), DRAG_STEPS)
    }

    /** The range's high knob dragged from its end to [fraction] of its width. */
    private fun moveHighKnob(fraction: Double) {
        val range = boundsInApp(R.id.edit_route_slider)
        val from = range.right - range.width() / 25
        device.drag(from, range.centerY(), range.left + (range.width() * fraction).toInt(), range.centerY(), DRAG_STEPS)
    }

    @Before
    fun wake() = wakeDevice()

    private companion object {
        const val SAMPLE = "west-side.gpx"
        const val REPROCESS_MS = 60_000L
        const val SPLIT_MS = 90_000L
        const val CAMERA_MS = 2_000L
        const val TAP_GAP_MS = 500L
        const val GRID_PX = 40
        const val DRAG_PX = 120
        const val DRAG_STEPS = 30
        const val MAX_UNDOS = 50

        @BeforeClass
        @JvmStatic
        fun prepare() = prepareDevice()

        @AfterClass
        @JvmStatic
        fun restore() = restoreDevice()
    }
}
