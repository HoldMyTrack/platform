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

/**
 * The Edit window's work on a route end to end, as [MapFlowsTest] runs its flows: a Chop and a Split
 * saved, a Bridge and a Break saved, and a point inserted, deleted and moved under the map's dot.
 * Each flow has its own fresh account ([TestAccount]) holding one sample track.
 */
@RunWith(AndroidJUnit4::class)
class RouteEditFlowsTest {

    /** Chop, Undo and Redo, then a Chop saved, then a Split saved: a second track. */
    @Test
    fun aChopAndASplitAreSaved() = withTrack { account, track ->
        openRoute("chop")
        // Chop is the tool picked first, and with the whole track picked it waits.
        expect("Apply waits", !need(id("edit_route_apply")).isEnabled)
        expect("with a reason", need(id("edit_route_about")).text.contains(context.getString(R.string.edit_route_reason_whole_track)))
        // The low knob a third of the way: Chop keeps the rest; Undo brings it back, and Redo takes it again.
        moveLowKnob(0.33)
        apply()
        expect("Chop is a step", waitUntil { need(id("edit_route_undo")).isEnabled })
        retrying { need(id("edit_route_undo")).click() }
        expect("Undo takes it back", waitUntil { !need(id("edit_route_undo")).isEnabled })
        retrying { need(id("edit_route_redo")).click() }
        expect("Redo brings it again", waitUntil { need(id("edit_route_undo")).isEnabled && !need(id("edit_route_redo")).isEnabled })
        retrying { need(id("edit_route_undo")).click() }

        val before = account.distance(track)!!
        moveLowKnob(0.25)
        apply()
        save()
        expect("the chop is saved", waitUntil { account.routeEdit(track)?.containsKey("keep") == true })
        // Reprocessed: the track shorter than before the chop, not only not yet marked pending.
        expect("reprocessed", waitUntil(REPROCESS_MS) { account.distance(track)?.let { it < before } == true && account.waitForTracks(1, 0) })

        // Split at the point nearest the dot, on the whole route's middle: two tracks once both parts are processed.
        openRoute("split")
        if (!waitUntil(SHORT_MS) { need(id("edit_route_apply")).isEnabled }) repeat(2) { retrying { still(id("edit_route_step_forward")).click() } }
        apply()
        val note = context.getString(R.string.edit_route_split_note, "").substringBefore(" at ")
        expect("Save says it splits", device.wait(Until.hasObject(By.textStartsWith(note)), SHORT_MS))
        save()
        expect("split in two", account.waitForTracks(2, SPLIT_MS))
    }

    /** A Bridge saved, then a Break over the same knobs saved: each reprocessed shorter, since a
     *  Bridge's join counts and a Break's gap doesn't (ADR-0050). */
    @Test
    fun aBridgeAndABreakAreSaved() = withTrack { account, track ->
        val recorded = account.distance(track)!!
        openRoute("bridge")
        moveLowKnob(0.3)
        moveHighKnob(0.6)
        apply()
        expect("Bridge is a step", waitUntil { need(id("edit_route_undo")).isEnabled })
        save()
        expect("the bridge is saved", waitUntil { account.routeEdit(track)?.containsKey("remove") == true })
        expect("reprocessed", waitUntil(REPROCESS_MS) { account.distance(track)?.let { it < recorded } == true && account.waitForTracks(1, 0) })
        val bridged = account.distance(track)!!

        openRoute("break")
        moveLowKnob(0.3)
        moveHighKnob(0.6)
        apply()
        expect("Break is a step", waitUntil { need(id("edit_route_undo")).isEnabled })
        save()
        expect("the break is saved", waitUntil { account.routeEdit(track)?.containsKey("break") == true })
        expect("reprocessed without its gap", waitUntil(REPROCESS_MS) { account.distance(track)?.let { it < bridged } == true && account.waitForTracks(1, 0) })
    }

    /** Insert puts a point on the route once Apply is pressed, one more on the count, and waits for
     *  the map to move before another; Undo takes it back. */
    @Test
    fun insertAPointOnTheRoute() = withTrack { _, _ ->
        openRoute("move")
        val before = points()
        retrying { still(id("edit_route_tool_add")).click() }
        expect("Apply on", waitUntil { need(id("edit_route_apply")).isEnabled })
        apply()
        expect("on the new point, Apply waits", waitUntil { !need(id("edit_route_apply")).isEnabled })
        pan(0, 160)
        expect("moved on, it can insert again", waitUntil { need(id("edit_route_apply")).isEnabled })
        view()
        expect("a point more", waitUntil { points() == before + 1 })
        still(id("edit_mode_edit")).click()
        retrying { need(id("edit_route_undo")).click() }
        view()
        expect("Undo takes it back", waitUntil { points() == before })
        discard()
    }

    /** Delete takes out the point picked, which › steps; Move carries one with the map, Back puts it
     *  back, Save asks for Apply first, and Reset has the moved point to take back. */
    @Test
    fun deleteAndMoveAPointOnTheMap() = withTrack { account, track ->
        openRoute("delete")
        val before = points()
        val picked = need(id("edit_route_readout")).text
        retrying { still(id("edit_route_step_forward")).click() }
        expect("› steps to the next point", waitUntil { need(id("edit_route_readout")).text != picked })
        apply()
        expect("a point fewer", waitUntil { points() == before - 1 })
        retrying { need(id("edit_route_undo")).click() }
        expect("every point back", waitUntil { points() == before })

        retrying { still(id("edit_route_tool_move")).click() }
        expect("nothing to move before the map does", waitUntil { !need(id("edit_route_apply")).isEnabled })
        // Caught on its way there, the map would leave the dot beside the point.
        Thread.sleep(CAMERA_MS)
        pan(120, 160)
        expect("the point is carried", waitUntil { need(id("edit_route_apply")).isEnabled })
        device.pressBack()
        expect("Back puts it back, the editor still open", waitUntil { device.findObject(id("edit_route_apply"))?.isEnabled == false })
        Thread.sleep(CAMERA_MS)
        pan(120, 160)
        still(id("edit_save")).click()
        expect("Save asks for Apply", device.wait(Until.hasObject(id("edit_error").text(context.getString(R.string.draw_needs_apply))), SHORT_MS))
        apply()
        expect("no point fewer", points() == before)
        expect("Reset has it to take back", waitUntil { need(id("edit_route_reset")).isEnabled })
        save()
        expect("the move is saved", waitUntil { account.routeEdit(track)?.containsKey("move") == true })
    }

    /** One section open at a time, the map's own controls staying: Route left for the name and
     *  opened again has the tool and the point it was left with, and closed leaves the headers. */
    @Test
    fun oneSectionIsOpenAtATime() = withTrack { _, _ ->
        openRoute("move")
        need(id("map_rail"))
        val readout = need(id("edit_route_readout")).text
        still(id("edit_head_track")).click()
        expect("Track opens", device.wait(Until.hasObject(id("edit_name")), SHORT_MS))
        expect("and Route closes", !device.hasObject(id("edit_route_apply")))
        still(id("edit_head_photos")).click()
        expect("Photos opens", device.wait(Until.hasObject(id("photos_add")), SHORT_MS))
        expect("and Track closes", !device.hasObject(id("edit_name")))
        still(id("edit_head_route")).click()
        expect("Route opens on Edit", device.wait(Until.hasObject(id("edit_route_apply")), SHORT_MS))
        Thread.sleep(CAMERA_MS)
        expect("the same point is picked, not carried", need(id("edit_route_readout")).text == readout && !need(id("edit_route_apply")).isEnabled)
        still(id("edit_head_route")).click()
        expect("closed, only the headers are left", device.wait(Until.gone(id("edit_route_apply")), SHORT_MS) && device.hasObject(id("edit_head_track")))
        still(id("edit_cancel")).click()
        expect("nothing to ask about", device.wait(Until.gone(id("edit_window")), TIMEOUT_MS))
        expect("the sheet is back", device.wait(Until.hasObject(id("panel_handle")), TIMEOUT_MS))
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

    /** The only track focused, Edit opened on it, its Route open and [tool] picked. */
    private fun openRoute(tool: String) {
        expandSheet()
        if (!device.hasObject(id("track_actions"))) tapUntil({ need(id("track_text")) }) { device.hasObject(id("track_actions")) }
        // Edit waits for the track to be processed again after a save.
        expect("Edit on", waitUntil { device.findObject(id("panel_edit"))?.isEnabled == true })
        tapUntil({ still(id("panel_edit")) }) { device.hasObject(id("edit_head_route")) }
        tapUntil({ still(id("edit_head_route")) }) { device.hasObject(id("edit_route_mode")) }
        // The camera onto the route.
        Thread.sleep(CAMERA_MS)
        tapUntil({ still(id("edit_mode_edit")) }) { device.hasObject(id("edit_route_apply")) }
        retrying { still(id("edit_route_tool_$tool")).click() }
        Thread.sleep(CAMERA_MS)
    }

    private fun apply() = retrying { still(id("edit_route_apply").enabled(true)).click() }

    private fun save() {
        retrying { still(id("edit_save")).click() }
        expect("Edit closed once saved", device.wait(Until.gone(id("edit_window")), TIMEOUT_MS))
    }

    private fun view() = tapUntil({ still(id("edit_mode_view")) }) { device.hasObject(id("edit_route_whole")) }

    /** How many points the readout counts: "point 4 of 121" or "121 points". */
    private fun points(): Int {
        val text = need(id("edit_route_readout")).text
        return (Regex("of (\\d+)").find(text) ?: Regex("(\\d+) point").find(text))!!.groupValues[1].toInt()
    }

    private fun discard() {
        retrying { still(id("edit_cancel")).click() }
        device.wait(Until.findObject(By.text(context.getString(R.string.edit_discard))), SHORT_MS)?.click()
    }

    /** Drags the map by [dx], [dy], within the strip the sheet leaves. */
    private fun pan(dx: Int, dy: Int) {
        val (x, y) = device.displayWidth / 2 to device.displayHeight / 4
        device.swipe(x, y, x - dx, y + dy, DRAG_STEPS)
        device.waitForIdle()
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
        const val DRAG_STEPS = 30

        @BeforeClass
        @JvmStatic
        fun prepare() = prepareDevice()

        @AfterClass
        @JvmStatic
        fun restore() = restoreDevice()
    }
}
