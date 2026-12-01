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
 * saved, a Bridge and a Break saved, and a point added, deleted and moved on the map, each
 * tool picked first and run by Apply. Each flow
 * has its own fresh account ([TestAccount]) holding one sample track.
 */
@RunWith(AndroidJUnit4::class)
class RouteEditFlowsTest {

    /** Chop and Undo, then a Chop saved, then a Split saved: a second track. */
    @Test
    fun aChopAndASplitAreSaved() = withTrack { account, track ->
        openRouteTab()
        // Chop is the tool picked first, and with the whole track picked it says why it waits.
        expect("Apply waits", !need(id("edit_route_apply")).isEnabled)
        expect("with a reason", need(id("edit_route_reason")).text.isNotEmpty())
        // The low knob a third of the way: Chop keeps the rest; Undo brings it back.
        moveLowKnob(0.33)
        retrying { still(id("edit_route_apply")).click() }
        expect("Chop is a step", waitUntil { need(id("edit_route_undo")).isEnabled })
        retrying { need(id("edit_route_undo")).click() }
        expect("Undo takes it back", waitUntil { !need(id("edit_route_undo")).isEnabled })

        val before = account.distance(track)!!
        moveLowKnob(0.25)
        retrying { still(id("edit_route_apply")).click() }
        retrying { still(id("edit_save")).click() }
        expect("Edit closed once saved", device.wait(Until.gone(id("edit_route_panel")), TIMEOUT_MS))
        expect("the chop is saved", waitUntil { account.routeEdit(track)?.containsKey("keep") == true })
        // Reprocessed: the track shorter than before the chop, not only not yet marked pending.
        expect("reprocessed", waitUntil(REPROCESS_MS) { account.distance(track)?.let { it < before } == true && account.waitForTracks(1, 0) })

        // Split at its knob, which starts in the middle: two tracks once both parts are processed.
        openRouteTab()
        // Its knob starts in the middle, where a split can be made.
        tapUntil({ still(id("edit_route_tool_split")) }) { device.findObject(id("edit_route_apply"))?.isEnabled == true }
        retrying { still(id("edit_route_apply")).click() }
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
        retrying { still(id("edit_route_tool_bridge")).click() }
        moveLowKnob(0.3)
        moveHighKnob(0.6)
        retrying { still(id("edit_route_apply")).click() }
        expect("Bridge is a step", waitUntil { need(id("edit_route_undo")).isEnabled })
        retrying { still(id("edit_save")).click() }
        expect("Edit closed once saved", device.wait(Until.gone(id("edit_route_panel")), TIMEOUT_MS))
        expect("the bridge is saved", waitUntil { account.routeEdit(track)?.containsKey("remove") == true })
        expect("reprocessed", waitUntil(REPROCESS_MS) { account.distance(track)?.let { it < recorded } == true && account.waitForTracks(1, 0) })
        val bridged = account.distance(track)!!

        openRouteTab()
        retrying { still(id("edit_route_tool_break")).click() }
        moveLowKnob(0.3)
        moveHighKnob(0.6)
        retrying { still(id("edit_route_apply")).click() }
        expect("Break is a step", waitUntil { need(id("edit_route_undo")).isEnabled })
        retrying { still(id("edit_save")).click() }
        expect("Edit closed once saved", device.wait(Until.gone(id("edit_route_panel")), TIMEOUT_MS))
        expect("the break is saved", waitUntil { account.routeEdit(track)?.containsKey("break") == true })
        expect("reprocessed without its gap", waitUntil(REPROCESS_MS) { account.distance(track)?.let { it < bridged } == true && account.waitForTracks(1, 0) })
    }

    /** Add point puts a point where the map is tapped once Apply is pressed, one more on the
     *  count, and Undo takes it back. */
    @Test
    fun addAPointOnTheMap() = withTrack { _, _ ->
        openRouteTab()
        Thread.sleep(CAMERA_MS)
        val before = need(id("edit_route_count")).text
        retrying { still(id("edit_route_tool_add")).click() }
        val map = need(id("map_view")).visibleBounds
        val bottom = still(id("edit_window")).visibleBounds.top
        device.click(map.centerX(), (map.top + map.height() / 10 + bottom) / 2)
        expect("Apply on", waitUntil { need(id("edit_route_apply")).isEnabled })
        expect("nothing added before Apply", need(id("edit_route_count")).text == before)
        retrying { still(id("edit_route_apply")).click() }
        expect("a point more", waitUntil { need(id("edit_route_count")).text != before })
        expect("the add is a step", need(id("edit_route_undo")).isEnabled)
        retrying { need(id("edit_route_undo")).click() }
        expect("Undo takes it back", waitUntil { need(id("edit_route_count")).text == before })
        retrying { still(id("edit_cancel")).click() }
        device.wait(Until.findObject(By.text(context.getString(R.string.edit_discard))), SHORT_MS)?.click()
    }

    /** Delete point takes out the point at its knob, which a tap on the map moves and › steps;
     *  Move point takes a point dragged on the map where it's let go. */
    @Test
    fun deleteAndMoveAPointOnTheMap() = withTrack { _, _ ->
        openRouteTab()
        // The camera onto the track.
        Thread.sleep(CAMERA_MS)
        val before = need(id("edit_route_count")).text
        val map = need(id("map_view")).visibleBounds
        val top = map.top + map.height() / 10
        val bottom = still(id("edit_window")).visibleBounds.top

        retrying { still(id("edit_route_tool_delete")).click() }
        val middle = need(id("edit_route_readout")).text
        retrying { still(id("edit_route_step_forward")).click() }
        expect("› steps the knob", waitUntil { need(id("edit_route_readout")).text != middle })
        // A tap puts the knob on the point nearest it, so after a step away the same tap brings it
        // back to the same point.
        val spotX = map.left + map.width() / 3
        val spotY = (top + bottom) / 2
        device.click(spotX, spotY)
        // The map holds a single tap until its double tap can't follow.
        Thread.sleep(TAP_GAP_MS)
        val tapped = need(id("edit_route_readout")).text
        retrying { still(id("edit_route_step_back")).click() }
        if (!waitUntil { need(id("edit_route_readout")).text != tapped }) retrying { still(id("edit_route_step_forward")).click() }
        expect("a step away", waitUntil { need(id("edit_route_readout")).text != tapped })
        device.click(spotX, spotY)
        expect("the tap puts the knob back on the nearest point", waitUntil { need(id("edit_route_readout")).text == tapped })
        retrying { still(id("edit_route_apply")).click() }
        expect("a point fewer", waitUntil { need(id("edit_route_count")).text != before })
        retrying { need(id("edit_route_undo")).click() }
        expect("every point back", waitUntil { need(id("edit_route_count")).text == before })

        // Move point: short drags out from the middle of the band, each the other way so a miss,
        // which pans the map, is undone by the next, until one starts on a point.
        retrying { still(id("edit_route_tool_move")).click() }
        expect("nothing to move before a drag", !need(id("edit_route_apply")).isEnabled)
        val centreX = map.centerX()
        val centreY = (top + bottom) / 2
        val spots = (top until bottom step GRID_PX).flatMap { y -> (map.left + GRID_PX until map.right - GRID_PX step GRID_PX).map { x -> x to y } }
            .sortedBy { (x, y) -> hypot((x - centreX).toDouble(), (y - centreY).toDouble()) }
        var dir = 1
        for ((x, y) in spots) {
            if (need(id("edit_route_apply")).isEnabled) break
            device.drag(x, y, x + DRAG_PX * dir, y, DRAG_STEPS)
            device.waitForIdle()
            dir = -dir
        }
        expect("a drag from a point", need(id("edit_route_apply")).isEnabled)
        expect("nothing moved before Apply", need(id("edit_route_count")).text == before)
        retrying { still(id("edit_route_apply")).click() }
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
        tapUntil({ still(id("edit_tab_route")) }) { device.hasObject(id("edit_route_tool_chop")) }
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
        const val DRAG_PX = 48
        const val DRAG_STEPS = 30

        @BeforeClass
        @JvmStatic
        fun prepare() = prepareDevice()

        @AfterClass
        @JvmStatic
        fun restore() = restoreDevice()
    }
}
