package dev.holdmytrack.android.panel

import android.content.res.Configuration
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.slider.RangeSlider
import com.google.android.material.slider.Slider
import dev.holdmytrack.android.R
import dev.holdmytrack.android.draw.Drawing
import dev.holdmytrack.android.draw.Place
import dev.holdmytrack.android.draw.stepOnHold
import dev.holdmytrack.android.net.FailureText
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.RouteEdit
import dev.holdmytrack.android.net.RoutePoint
import dev.holdmytrack.android.net.Track
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * The Edit window's buttons that work on the route (`docs/SPEC.md` FR-5.7, FR-5.9): one track's
 * recorded points and the edit already saved on them ([RouteEditSession]), the switch between View and
 * Edit, and the rows of the tool picked. It renders the session and decides nothing;
 * [Host] has the map. Nothing is sent from here: [pending] and [splitAt] are what the window's Save
 * sends.
 */
class RouteEditor(
    private val root: View,
    /** The Route section's header, which has the switch between View and Edit. */
    private val head: LinearLayout,
    private val host: Host,
    /** The session changed, its mode included, or finished loading. */
    private val onChange: () -> Unit,
) {
    /** The map under the sheet. */
    interface Host {
        /** The place under the dot, or null before the map is ready. */
        fun aimed(): Place?

        /** Brings [place] under the dot, near enough to tell it from its [neighbours]. */
        fun show(place: Place, neighbours: List<Place>, animate: Boolean)

        /** Brings [place] into sight, if it isn't. */
        fun reveal(place: Place)

        /** Whether all of [line] is in sight above the sheet. */
        fun sees(line: List<Place>): Boolean

        /** Brings all of [line] into sight above the sheet. */
        fun frame(line: List<Place>)

        /** The route and what Apply would do, or nothing with null. */
        fun draw(shape: RouteEditShape?)

        /** The dot, and what it's joined to, are drawn again. */
        fun drawDot()

        fun metersPerDp(): Double

        /** The person placed something: what was to move the dot by itself no longer does. */
        fun onPlaced()
    }

    private val context = root.context
    private val res = context.resources
    private fun <T : View> find(id: Int): T = root.findViewById(id)

    private val note: TextView = find(R.id.edit_route_note)
    private val body: LinearLayout = find(R.id.edit_route_body)
    private val modes: MaterialButtonToggleGroup = head.findViewById(R.id.edit_route_mode)
    private val steps: LinearLayout = find(R.id.edit_route_steps)
    private val undo: Button = find(R.id.edit_route_undo)
    private val redo: Button = find(R.id.edit_route_redo)
    private val reset: Button = find(R.id.edit_route_reset)
    private val readout: TextView = find(R.id.edit_route_readout)
    private val splitNote: TextView = find(R.id.edit_route_split_note)
    private val whole: Button = find(R.id.edit_route_whole)
    private val rows: View = find(R.id.edit_route_rows)
    private val range: RangeSlider = find(R.id.edit_route_slider)
    private val knob: Slider = find(R.id.edit_route_knob)
    private val back: Button = find(R.id.edit_route_step_back)
    private val forward: Button = find(R.id.edit_route_step_forward)
    private val tools: LinearLayout = find(R.id.edit_route_tools)
    private val pointTools: MaterialButtonToggleGroup = find(R.id.edit_route_point_tools)
    private val sectionTools: MaterialButtonToggleGroup = find(R.id.edit_route_section_tools)
    private val about: TextView = find(R.id.edit_route_about)
    private val apply: Button = find(R.id.edit_route_apply)

    private val sideways = res.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private var trackId: String? = null

    /** The zone the open track was recorded in, which its points' times are shown in. */
    private var zone: ZoneId = ZoneId.systemDefault()
    private var session: RouteEditSession? = null
    private var generation = 0

    /** The controls are being filled from the session, whose listeners stay quiet. */
    private var rendering = false

    /** The distance to each point, worked out once per edit: a drag asks at every step. */
    private var measured: Pair<List<RoutePoint>, DoubleArray>? = null

    /** The window is saving: nothing here changes meanwhile. */
    var busy = false
        set(value) {
            field = value
            render()
        }

    /** The window says why it can't save: the hint gives that line its room, which would lift the sheet to the dot. */
    var refused = false
        set(value) {
            if (field == value) return
            field = value
            render(draws = false)
        }

    /** The section is open; otherwise only the route shows, on the map. */
    var showing = true
        set(value) {
            field = value
            root.isVisible = value
            renderModes()
        }

    /** The mode the section was left in, for when it's opened again. */
    private var resumes = RouteMode.VIEW

    /** Open on a track whose route can be edited, its points perhaps still being read. */
    val isOpen: Boolean get() = trackId != null

    /** The route's tools have the map, rather than View. */
    val works: Boolean get() = session?.let { it.mode != RouteMode.VIEW } == true

    init {
        RouteHead(head, modes, steps, sideways)
        if (sideways) laySideways()
        fitWords(listOf(sectionTools, pointTools))
        modes.addOnButtonCheckedListener { _, id, checked -> if (checked && !rendering) switch(MODES.entries.first { it.value == id }.key) }
        for (group in listOf(pointTools, sectionTools)) group.addOnButtonCheckedListener { _, id, checked ->
            if (checked && !rendering) take { it.pick(TOOLS.entries.first { tool -> tool.value == id }.key, host.aimed()) }
        }
        range.stepSize = 1f
        range.addOnChangeListener { s, _, fromUser ->
            if (fromUser && !rendering) change(shows = false) { it.setKnobs(s.values[0].roundToInt(), s.values[1].roundToInt()) }
        }
        range.addOnSliderTouchListener(object : RangeSlider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: RangeSlider) = Unit
            override fun onStopTrackingTouch(slider: RangeSlider) = revealKnob()
        })
        knob.addOnChangeListener { _, value, fromUser ->
            if (fromUser && !rendering) change(animate = false) { it.setAt(if (it.tool.isSmooth) value.toDouble() else value.roundToInt().toDouble()) }
        }
        // It counts points from 1, as the readout does.
        knob.setLabelFormatter { (it.toInt() + 1).toString() }
        range.setLabelFormatter { (it.toInt() + 1).toString() }
        back.stepOnHold { held -> step(-1, held) }
        forward.stepOnHold { held -> step(1, held) }
        apply.setOnClickListener {
            val s = session ?: return@setOnClickListener
            it.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            host.onPlaced()
            change { s.apply() }
        }
        undo.setOnClickListener { change { it.undo() } }
        redo.setOnClickListener { change { it.redo() } }
        reset.setOnClickListener { change { it.reset() } }
        whole.setOnClickListener { frame() }
    }

    /** The words of [groups] fit their rows, all in one size. */
    private fun fitWords(groups: List<MaterialButtonToggleGroup>) {
        val words = FittedWords(groups.map { it.children.filterIsInstance<Button>().toList() })
        for (group in groups) group.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) group.post { words.fit(groups.map { it.width }) }
        }
    }

    /** A phone on its side has little height: what fits side by side is, to leave the dot some map. */
    private fun laySideways() {
        fun share(part: View, weight: Float) {
            part.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply {
                if (part === apply || part === about || part === pointTools) marginStart = res.getDimensionPixelSize(R.dimen.hmt_space_12)
            }
        }
        val act: LinearLayout = find(R.id.edit_route_act)
        for (row in listOf(act, tools)) row.orientation = LinearLayout.HORIZONTAL
        act.removeView(about)
        find<LinearLayout>(R.id.edit_route_line).addView(about)
        share(about, 1f)
        share(sectionTools, 4f)
        share(pointTools, 3f)
        share(tools, 4f)
        share(apply, 1f)
    }

    /** Reads [track]'s points; the session then lasts until [close]. */
    fun open(track: Track) {
        trackId = track.id
        resumes = RouteMode.VIEW
        zone = PanelFormat.zone(track.timezone)
        session = null
        val gen = ++generation
        say(res.getString(R.string.edit_route_loading))
        HoldMyTrackApi.trackPoints(track.id) { result ->
            if (gen != generation) return@trackPoints
            result.onSuccess {
                session = RouteEditSession(it.points, it.stretches, it.edit)
                note.isVisible = false
                render()
                frame()
                onChange()
            }.onFailure { say(FailureText.of(it, res.getString(R.string.edit_save_failed)), failed = true) }
        }
    }

    /** Several tracks, or one whose route can't be edited: [why] stands in the tools' place. */
    fun openBlocked(why: String?) {
        close()
        say(why)
    }

    private fun say(text: String?, failed: Boolean = false) {
        note.text = text
        note.setTextColor(context.getColor(if (failed) R.color.hmt_danger else R.color.hmt_ink_meta))
        note.isVisible = text != null
        body.isVisible = false
        renderModes()
    }

    /** What may be in the section's header, which shows with the section closed too. */
    private fun renderModes() {
        modes.isVisible = showing && body.isVisible
        steps.isVisible = modes.isVisible && works
    }

    /** The section closed: the map is on View until [resume], and what wasn't applied is dropped. */
    fun rest() {
        resumes = session?.mode ?: RouteMode.VIEW
        change(shows = false) { it.switch(RouteMode.VIEW) }
    }

    /** The section opened again, with the mode, the tool and the point it was left with. */
    fun resume() {
        if (resumes != RouteMode.VIEW) take { it.switch(resumes) }
    }

    /** The window closed: the session and the overlay go. */
    fun close() {
        generation += 1
        trackId = null
        session = null
        measured = null
        host.draw(null)
        host.drawDot()
    }

    /** Whether the session changed anything: what Save sends. */
    val changed: Boolean get() = session?.changed == true

    /** A point was carried off and not applied: Save and Back ask about it first. */
    val carries: Boolean get() = session?.carries == true

    /** The whole edit to send, null to go back to the track as recorded. Only meaningful when
     *  [changed]. */
    val pending: RouteEdit? get() = session?.pending

    /** The time to split the track at, sent beside [pending]; null for no split. */
    val splitAt: Long? get() = session?.splitAt

    /** Whether the map's dot shows. */
    val aims: Boolean get() = session?.aims == true

    /** The points the dot is joined to. */
    val aimsFrom: List<Place> get() = session?.takeIf { it.carries }?.let { it.neighbours(it.state()) }.orEmpty()

    /** The place on the route a new point would go. */
    val spot: Place? get() = session?.let { it.spot(it.state()) }

    /** The point carried off goes back to its place. */
    fun letGo() = change { it.settle() }

    /** A new style has none of it. */
    fun redraw() = render()

    /** A tap on the map: a knob or a point is picked, otherwise the place comes under the dot with
     *  what the tool carries. */
    fun tapped(at: Place, reach: Double) {
        val s = session ?: return
        if (busy || s.mode == RouteMode.VIEW) return
        if (s.tap(at, reach)) return change(shows = s.onPoint) {}
        aimedAt(at)
        host.show(at, emptyList(), animate = true)
    }

    /** The dot is taken to [at], by hand at every step of the camera: the route is drawn anew only
     *  when a point is first carried off or put back, the rest following the dot over the map. */
    fun aimedAt(at: Place) {
        val s = session ?: return
        if (busy || !s.aims) return
        val (carried, lay) = s.carries to (s.spot(s.state()) == null)
        s.aimedAt(at, host.metersPerDp() * ON_POINT_DP)
        render(draws = s.carries != carried || (s.spot(s.state()) == null) != lay)
    }

    private fun switch(next: RouteMode) = take { it.switch(next, host.aimed()) }

    /** [step] picks the mode or the tool. */
    private fun take(step: (RouteEditSession) -> Unit) {
        val s = session ?: return
        val (was, wasOnPoint) = s.mode to s.onPoint
        val sawAll = was == RouteMode.VIEW && host.sees(line(s))
        change(step = step)
        if (s.reframes(was, wasOnPoint, sawAll)) frame()
    }

    private fun step(dir: Int, held: Boolean) {
        change(animate = !held) { it.step(dir) }
        revealKnob()
    }

    /** All of the route as edited. */
    private fun frame() {
        host.frame(line(session ?: return))
    }

    private fun line(s: RouteEditSession): List<Place> = Drawing(s.stretched.points.map { Place(it.lon, it.lat) }).line()

    /** The section's knob last moved, brought into sight. */
    private fun revealKnob() {
        val s = session?.takeIf { it.onSection } ?: return
        val visible = s.stretched.points
        val (lo, hi) = s.knobs(visible)
        visible.getOrNull(if (s.active == RangeKnob.LO) lo else hi)?.let { host.reveal(Place(it.lon, it.lat)) }
    }

    /** Runs [step] on the session; with [shows], what a point tool then picks goes under the dot. */
    private fun change(shows: Boolean = true, animate: Boolean = true, step: (RouteEditSession) -> Unit) {
        val s = session ?: return
        if (busy) return
        step(s)
        render()
        if (shows) {
            val state = s.state()
            s.dotAt(state)?.let { host.show(it, s.neighbours(state), animate) }
        }
        onChange()
    }

    /** [draws] the route too, which following the dot at every step of the camera does without. */
    private fun render(draws: Boolean = true) {
        val s = session ?: return
        // One replay of the edit for the whole render: a slider drag renders on every step.
        val state = s.state()
        val visible = state.visible
        body.isVisible = visible.size >= 2
        renderModes()
        if (visible.size < 2) return host.draw(null)
        rendering = true
        val distances = measured?.takeIf { it.first === visible }?.second
            ?: EditRouteOps.cumulativeDistances(visible, state.starts).also { measured = visible to it }
        val outcome = RouteTools.outcome(state)
        val movable = !busy && !s.locked
        modes.check(MODES.getValue(s.mode))
        undo.isEnabled = !busy && s.changed
        redo.isEnabled = !busy && s.canRedo
        reset.isEnabled = !busy && s.canReset
        whole.isVisible = s.mode == RouteMode.VIEW
        rows.isVisible = s.mode != RouteMode.VIEW
        // Sideways it stands beside the readout and takes no height.
        val roomy = sideways || RouteRoom.EDIT_WINDOW.fits(SheetSpace.of(root))
        about.isVisible = s.mode != RouteMode.VIEW && roomy && !refused
        if (s.mode != RouteMode.VIEW) {
            renderKnobs(s, state, movable)
            renderTools(s, outcome)
        }
        // Without the hint, the readout gives way to what Apply waits for.
        readout.text = waits(outcome)?.takeIf { s.mode != RouteMode.VIEW && !roomy } ?: readout(s, state, distances)
        splitNote.text = s.splitAt?.let { res.getString(R.string.edit_route_split_note, clock(it)) }
        splitNote.isVisible = s.locked
        rendering = false
        if (draws) host.draw(RouteEditShape.of(visible, state.starts, s.drawing(state, outcome), marksCurrent = s.onPoint))
        host.drawDot()
    }

    private fun renderKnobs(s: RouteEditSession, state: ToolState, movable: Boolean) {
        val last = (state.visible.size - 1).toFloat()
        val section = s.onSection
        range.isVisible = section
        knob.isVisible = !section
        if (section) {
            range.valueFrom = 0f
            range.valueTo = last
            range.setValues(state.lo.toFloat(), state.hi.toFloat())
        } else {
            knob.valueFrom = 0f
            knob.valueTo = last
            knob.stepSize = if (s.tool.isSmooth) 0f else 1f
            knob.value = state.at.toFloat().coerceIn(0f, last)
        }
        range.isEnabled = movable
        knob.isEnabled = movable
        back.isEnabled = movable
        forward.isEnabled = movable
        back.contentDescription = res.getString(if (s.tool.isSmooth) R.string.edit_route_prev_segment else R.string.edit_route_prev_point)
        forward.contentDescription = res.getString(if (s.tool.isSmooth) R.string.edit_route_next_segment else R.string.edit_route_next_point)
    }

    private fun renderTools(s: RouteEditSession, outcome: ToolOutcome) {
        // One tool over the two rows: a row's own single selection knows nothing of the other's.
        val picked = TOOLS.getValue(s.tool)
        for (row in listOf(sectionTools, pointTools)) if (row.children.any { it.id == picked }) row.check(picked) else row.clearChecked()
        val waits = waits(outcome)
        apply.isEnabled = !busy && outcome !is ToolOutcome.Reason
        val does = res.getString(
            when (s.tool) {
                RouteTool.CHOP -> R.string.edit_route_about_chop
                RouteTool.BRIDGE -> R.string.edit_route_about_bridge
                RouteTool.BREAK -> R.string.edit_route_about_break
                RouteTool.SPLIT -> R.string.edit_route_about_split
                RouteTool.ADD -> R.string.edit_route_about_add
                RouteTool.MOVE -> R.string.edit_route_about_move
                RouteTool.DELETE -> R.string.edit_route_about_delete
            },
        )
        about.text = if (s.locked) waits else listOfNotNull(does, waits).joinToString(" ")
    }

    /** What Apply waits for, or null when it doesn't or that goes without saying. */
    private fun waits(outcome: ToolOutcome): String? = (outcome as? ToolOutcome.Reason)?.reason?.let(::reasonText)?.let(res::getString)

    private fun readout(s: RouteEditSession, state: ToolState, distances: DoubleArray): String {
        val visible = state.visible
        if (s.mode == RouteMode.VIEW) {
            return res.getQuantityString(R.plurals.draw_viewing, visible.size, visible.size, PanelFormat.distance(res, distances.last()))
        }
        if (s.onSection) {
            val count = state.hi - state.lo + 1
            return res.getString(
                R.string.edit_route_range_readout,
                PanelFormat.distanceValue(res, distances[state.lo]),
                PanelFormat.distanceValue(res, distances[state.hi]),
                PanelFormat.unit(res),
                clock(visible[state.lo].t),
                clock(visible[state.hi].t),
                res.getQuantityString(R.plurals.edit_route_points, count, count),
            )
        }
        val i = state.at.toInt()
        state.moveTo?.let { (lon, lat) ->
            val moved = Drawing.meters(Place(visible[i].lon, visible[i].lat), Place(lon, lat))
            return res.getString(R.string.draw_moving, i + 1, visible.size, PanelFormat.movedDistance(res, moved))
        }
        val at = RouteTools.knobReadout(visible, distances, state.at)
        val distance = PanelFormat.distanceValue(res, at.distance)
        val time = clock(at.time.roundToLong())
        if (s.spot(state) != null) return res.getString(R.string.edit_route_between_readout, distance, PanelFormat.unit(res), time, i + 1, i + 2)
        return res.getString(R.string.edit_route_point_readout, distance, PanelFormat.unit(res), time, i + 1, visible.size)
    }

    /** What to say beside what the tool does, or null where that says it. */
    private fun reasonText(reason: ToolReason): Int? = when (reason) {
        ToolReason.KNOBS_TOGETHER -> R.string.edit_route_reason_knobs_together
        ToolReason.WHOLE_TRACK -> R.string.edit_route_reason_whole_track
        ToolReason.ALREADY_GAP -> R.string.edit_route_reason_already_gap
        ToolReason.NO_LINE -> R.string.edit_route_reason_no_line
        ToolReason.SPLIT_USED -> R.string.edit_route_reason_split_used
        ToolReason.SPLIT_MADE -> R.string.edit_route_reason_split_made
        ToolReason.SPLIT_END -> R.string.edit_route_reason_split_end
        ToolReason.GAP -> R.string.edit_route_reason_gap
        ToolReason.BRIDGE_GAP -> R.string.edit_route_reason_bridge_gap
        ToolReason.ON_POINT -> R.string.draw_insert_hint
        ToolReason.NO_ROOM -> R.string.edit_route_reason_no_room
        ToolReason.MOVE_DRAG -> null
    }

    /** A point's time of day in the zone the track was recorded in. */
    private fun clock(ms: Long): String =
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
            .withLocale(res.configuration.locales[0])
            .withZone(zone)
            .format(Instant.ofEpochMilli(ms))

    private companion object {
        /** How near its point the dot still counts as on it. */
        const val ON_POINT_DP = 3
        val MODES = mapOf(RouteMode.VIEW to R.id.edit_mode_view, RouteMode.EDIT to R.id.edit_mode_edit)
        val TOOLS = mapOf(
            RouteTool.ADD to R.id.edit_route_tool_add, RouteTool.MOVE to R.id.edit_route_tool_move,
            RouteTool.DELETE to R.id.edit_route_tool_delete, RouteTool.SPLIT to R.id.edit_route_tool_split,
            RouteTool.CHOP to R.id.edit_route_tool_chop, RouteTool.BRIDGE to R.id.edit_route_tool_bridge,
            RouteTool.BREAK to R.id.edit_route_tool_break,
        )
    }
}
