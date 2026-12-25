package dev.holdmytrack.android.panel

import android.graphics.PointF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.RangeSlider
import com.google.android.material.slider.Slider
import dev.holdmytrack.android.R
import dev.holdmytrack.android.map.RouteEditOverlay
import dev.holdmytrack.android.net.FailureText
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.RouteEdit
import dev.holdmytrack.android.net.Track
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import org.maplibre.android.maps.MapLibreMap

/**
 * The Edit window's Route tab — the web's `apps/web/src/ui/RouteEditor.tsx` (`docs/SPEC.md`
 * FR-5.7, FR-5.9): one track's recorded points and the edit already saved on them
 * ([RouteEditSession]), the seven tools in a run, then the chosen tool's sentence, the readout,
 * its knob or knobs between ‹ and ›, Apply with the reason it waits, if it does, and Undo and
 * Reset. A tap on the map moves a knob ([tapped]); Move point's point is dragged there
 * ([onMapTouch]). Nothing is sent from here: [pending] and [splitAt] are what the window's Save
 * sends, and what Apply would do is drawn over the map through [onDraw], each stretch on its own
 * (ADR-0050).
 */
class RouteEditor(
    private val root: View,
    /** Redraws the map overlay, or clears it with null. */
    private val onDraw: (RouteEditShape?) -> Unit,
    /** The session changed, or finished loading — the window's tab dot and Save follow it. */
    private val onChange: () -> Unit,
) {
    private val context = root.context
    private val res = context.resources

    private val note: TextView = root.findViewById(R.id.edit_route_note)
    private val body: View = root.findViewById(R.id.edit_route_body)
    private val about: TextView = root.findViewById(R.id.edit_route_about)
    private val readout: TextView = root.findViewById(R.id.edit_route_readout)
    private val range: RangeSlider = root.findViewById(R.id.edit_route_slider)
    private val knob: Slider = root.findViewById(R.id.edit_route_knob)
    private val back: MaterialButton = root.findViewById(R.id.edit_route_step_back)
    private val forward: MaterialButton = root.findViewById(R.id.edit_route_step_forward)
    private val start: TextView = root.findViewById(R.id.edit_route_start)
    private val count: TextView = root.findViewById(R.id.edit_route_count)
    private val end: TextView = root.findViewById(R.id.edit_route_end)
    private val tapHint: TextView = root.findViewById(R.id.edit_route_tap_hint)
    private val apply: MaterialButton = root.findViewById(R.id.edit_route_apply)
    private val reason: TextView = root.findViewById(R.id.edit_route_reason)
    private val undo: MaterialButton = root.findViewById(R.id.edit_route_undo)
    private val reset: MaterialButton = root.findViewById(R.id.edit_route_reset)
    private val splitNote: TextView = root.findViewById(R.id.edit_route_split_note)
    private val tools: Map<RouteTool, MaterialButton> = mapOf(
        RouteTool.CHOP to R.id.edit_route_tool_chop,
        RouteTool.BRIDGE to R.id.edit_route_tool_bridge,
        RouteTool.BREAK to R.id.edit_route_tool_break,
        RouteTool.SPLIT to R.id.edit_route_tool_split,
        RouteTool.ADD to R.id.edit_route_tool_add,
        RouteTool.MOVE to R.id.edit_route_tool_move,
        RouteTool.DELETE to R.id.edit_route_tool_delete,
    ).mapValues { root.findViewById(it.value) }

    private var trackId: String? = null
    /** The zone the open track was recorded in, which its points' times are shown in. */
    private var zone: ZoneId = ZoneId.systemDefault()
    private var session: RouteEditSession? = null
    private var generation = 0
    /** The tab shows: the map's taps and drags reach it. */
    private var shown = false

    /** The point a Move point drag holds, drawn at the finger; it goes to the session when let go. */
    private var dragging: Triple<Long, Double, Double>? = null
    /** The state when the drag's press landed, drawn under the finger for the whole drag. */
    private var dragState: ToolState? = null
    /** Where the press landed, and whether the finger has gone past the touch slop since: until
     *  it does, letting go is a tap. */
    private var pressedAt = PointF()
    private var pressedUnmoved = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    /** The window is saving: nothing here changes meanwhile. */
    var busy = false
        set(value) {
            field = value
            render()
        }

    init {
        range.stepSize = 1f
        range.addOnChangeListener { s, _, fromUser ->
            if (fromUser) change { it.setKnobs(s.values[0].roundToInt(), s.values[1].roundToInt()) }
        }
        knob.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            change { it.setAt(if (it.tool.isSmooth) value.toDouble() else value.roundToInt().toDouble()) }
        }
        back.setOnClickListener { change { it.step(-1) } }
        forward.setOnClickListener { change { it.step(1) } }
        for ((tool, button) in tools) button.setOnClickListener { change { it.pick(tool) } }
        apply.setOnClickListener { perform { it.apply() } }
        undo.setOnClickListener { perform { it.undo() } }
        reset.setOnClickListener { perform { it.reset() } }
        TooltipCompat.setTooltipText(undo, res.getString(R.string.edit_route_undo_title))
        TooltipCompat.setTooltipText(reset, res.getString(R.string.edit_route_reset_title))
    }

    /** Loads [track]'s points the first time the tab opens; the session then lasts until
     *  [close], so switching back to the Track tab loses nothing. */
    fun open(track: Track) {
        shown = true
        if (trackId == track.id) {
            render()
            return
        }
        trackId = track.id
        zone = PanelFormat.zone(track.timezone)
        session = null
        dragging = null
        val gen = ++generation
        note.setText(R.string.edit_route_loading)
        note.setTextColor(context.getColor(R.color.hmt_ink_meta))
        note.visibility = View.VISIBLE
        body.visibility = View.GONE
        HoldMyTrackApi.trackPoints(track.id) { result ->
            if (gen != generation) return@trackPoints
            result.onSuccess {
                session = RouteEditSession(it.points, it.stretches, it.edit)
                note.visibility = View.GONE
                render()
                onChange()
            }.onFailure {
                note.text = FailureText.of(it, res.getString(R.string.edit_save_failed))
                note.setTextColor(context.getColor(R.color.hmt_danger))
            }
        }
    }

    /** The tab is out of sight: the map's taps and drags stop reaching it, and the map keeps the
     *  route as it stands, without the tool's preview. */
    fun hide() {
        shown = false
        dragging = null
        val stretched = session?.stretched ?: return
        if (stretched.points.size >= 2) onDraw(RouteEditShape.of(stretched.points, stretched.starts, ToolDrawing()))
    }

    /** The window closed: the session and the overlay go. */
    fun close() {
        generation += 1
        trackId = null
        session = null
        shown = false
        dragging = null
        onDraw(null)
    }

    /** Whether the session changed anything — what Save sends, and the tab's dot. */
    val changed: Boolean get() = session?.changed == true

    /** The whole edit to send — null to go back to the track as recorded. Only meaningful when
     *  [changed]. */
    val pending: RouteEdit? get() = session?.pending

    /** The time to split the track at, sent beside [pending] — null for no split. */
    val splitAt: Long? get() = session?.splitAt

    /** Whether the map's taps and drags edit the route now. */
    private val takesMap: Boolean get() = shown && !busy && session?.locked == false

    /** A tap on the map at [lon]/[lat]: a knob goes there. */
    fun tapped(lon: Double, lat: Double) {
        if (takesMap) change { it.tap(lon, lat) }
    }

    /**
     * The map's own touches, before it pans, while Move point is the tool: a press on a point takes
     * the gesture — the map stays put, as a Private location's handle drag does — and once the
     * finger passes the touch slop each move draws the point under it, letting go being where
     * Apply moves it; let go before that, and it's a tap, which puts the knob on the point. A
     * second finger down drops the drag. Returns whether the touch was taken.
     */
    fun onMapTouch(event: MotionEvent, map: MapLibreMap, density: Float): Boolean {
        val s = session
        if (!takesMap || s == null || s.tool != RouteTool.MOVE) {
            dragging = null
            return false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val t = RouteEditOverlay.pointAt(map, PointF(event.x, event.y), density) ?: return false
                val state = s.state()
                val p = state.visible.firstOrNull { it.t == t } ?: return false
                dragging = Triple(t, p.lon, p.lat)
                dragState = state
                pressedAt = PointF(event.x, event.y)
                pressedUnmoved = true
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val was = dragging != null
                dragging = null
                if (was) render()
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val held = dragging ?: return false
                if (pressedUnmoved && hypot(event.x - pressedAt.x, event.y - pressedAt.y) < touchSlop) return true
                val at = map.projection.fromScreenLocation(PointF(event.x, event.y))
                dragging = Triple(held.first, at.longitude, at.latitude)
                pressedUnmoved = false
                dragState?.let(::draw)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val held = dragging ?: return false
                dragging = null
                dragState = null
                when {
                    event.actionMasked == MotionEvent.ACTION_CANCEL -> render()
                    pressedUnmoved -> {
                        val at = map.projection.fromScreenLocation(pressedAt)
                        change { it.tap(at.longitude, at.latitude) }
                    }
                    else -> change { it.drag(held.first, held.second, held.third) }
                }
                return true
            }
        }
        return dragging != null
    }

    /** A step that changes the edit: the window's Save follows it. */
    private fun perform(step: (RouteEditSession) -> Unit) {
        val s = session ?: return
        if (busy) return
        step(s)
        render()
        onChange()
    }

    /** A change to the tool or its knobs, which the window's Save doesn't see. */
    private fun change(step: (RouteEditSession) -> Unit) {
        val s = session ?: return
        if (busy) return
        step(s)
        render()
    }

    private fun render() {
        val s = session ?: return
        // One replay of the edit for the whole render: a slider drag renders on every step.
        val state = s.state()
        val visible = state.visible
        if (visible.size < 2) {
            body.visibility = View.GONE
            onDraw(null)
            return
        }
        body.visibility = View.VISIBLE
        val last = visible.size - 1
        val tool = s.tool
        val distances = EditRouteOps.cumulativeDistances(visible, state.starts)
        val outcome = RouteTools.outcome(state)
        for ((each, button) in tools) {
            button.isChecked = each == tool
            button.isEnabled = !busy
        }
        about.setText(
            when (tool) {
                RouteTool.CHOP -> R.string.edit_route_about_chop
                RouteTool.BRIDGE -> R.string.edit_route_about_bridge
                RouteTool.BREAK -> R.string.edit_route_about_break
                RouteTool.SPLIT -> R.string.edit_route_about_split
                RouteTool.ADD -> R.string.edit_route_about_add
                RouteTool.MOVE -> R.string.edit_route_about_move
                RouteTool.DELETE -> R.string.edit_route_about_delete
            },
        )
        val movable = !busy && !s.locked
        range.visibility = if (tool.isRange) View.VISIBLE else View.GONE
        knob.visibility = if (tool.isRange) View.GONE else View.VISIBLE
        range.valueFrom = 0f
        range.valueTo = last.toFloat()
        range.setValues(state.lo.toFloat(), state.hi.toFloat())
        range.isEnabled = movable
        knob.valueFrom = 0f
        knob.valueTo = last.toFloat()
        knob.stepSize = if (tool.isSmooth) 0f else 1f
        knob.value = state.at.toFloat().coerceIn(0f, last.toFloat())
        knob.isEnabled = movable
        back.isEnabled = movable
        forward.isEnabled = movable
        back.contentDescription = res.getString(if (tool.isSmooth) R.string.edit_route_prev_segment else R.string.edit_route_prev_point)
        forward.contentDescription = res.getString(if (tool.isSmooth) R.string.edit_route_next_segment else R.string.edit_route_next_point)
        readout.text = if (tool.isRange) {
            res.getString(
                R.string.edit_route_range_readout,
                PanelFormat.distanceValue(res, distances[state.lo]),
                PanelFormat.distanceValue(res, distances[state.hi]),
                PanelFormat.unit(res),
                clock(visible[state.lo].t),
                clock(visible[state.hi].t),
                res.getQuantityString(R.plurals.edit_route_points, state.hi - state.lo + 1, state.hi - state.lo + 1),
            )
        } else {
            val at = RouteTools.knobReadout(visible, distances, state.at)
            val distance = PanelFormat.distanceValue(res, at.distance)
            val time = clock(at.time.roundToLong())
            if (tool.isSmooth) {
                res.getString(R.string.edit_route_between_readout, distance, PanelFormat.unit(res), time, at.seg + 1, at.seg + 2)
            } else {
                res.getString(R.string.edit_route_point_readout, distance, PanelFormat.unit(res), time, state.at.toInt() + 1, visible.size)
            }
        }
        start.text = PanelFormat.distance(res, 0.0)
        count.text = res.getQuantityString(R.plurals.edit_route_points, visible.size, visible.size)
        end.text = PanelFormat.distance(res, distances[last])
        when {
            tool.isRange -> tapHint.setText(R.string.edit_route_tap_range)
            !tool.isSmooth -> tapHint.setText(R.string.edit_route_tap_point)
        }
        tapHint.visibility = if (tool.isSmooth) View.GONE else View.VISIBLE
        val why = (outcome as? ToolOutcome.Reason)?.reason
        apply.isEnabled = !busy && why == null
        reason.text = why?.let { res.getString(reasonText(it)) }
        reason.visibility = if (why == null) View.INVISIBLE else View.VISIBLE
        undo.isEnabled = !busy && s.changed
        reset.visibility = if (s.canReset) View.VISIBLE else View.GONE
        reset.isEnabled = !busy
        val splitting = s.splitAt
        splitNote.text = splitting?.let { res.getString(R.string.edit_route_split_note, clock(it)) }
        splitNote.visibility = if (splitting != null) View.VISIBLE else View.GONE
        draw(state, outcome)
    }

    /** The overlay alone, for each step of a drag: the held point at the finger, with the lines
     *  to its neighbours. */
    private fun draw(state: ToolState, outcome: ToolOutcome = RouteTools.outcome(state)) {
        val s = session ?: return
        if (!shown || state.visible.size < 2) return
        var drawing = RouteTools.drawing(state, outcome, s.active)
        dragging?.let { (t, lon, lat) ->
            val i = state.visible.indexOfFirst { it.t == t }
            if (i >= 0) {
                val to = lon to lat
                drawing = drawing.copy(removed = listOf(i..i), added = listOf(RouteTools.movedLine(state.visible, state.starts, i, to)), ghost = to)
            }
        }
        onDraw(RouteEditShape.of(state.visible, state.starts, drawing))
    }

    private fun reasonText(reason: ToolReason): Int = when (reason) {
        ToolReason.KNOBS_TOGETHER -> R.string.edit_route_reason_knobs_together
        ToolReason.WHOLE_TRACK -> R.string.edit_route_reason_whole_track
        ToolReason.ALREADY_GAP -> R.string.edit_route_reason_already_gap
        ToolReason.NO_LINE -> R.string.edit_route_reason_no_line
        ToolReason.SPLIT_USED -> R.string.edit_route_reason_split_used
        ToolReason.SPLIT_MADE -> R.string.edit_route_reason_split_made
        ToolReason.SPLIT_END -> R.string.edit_route_reason_split_end
        ToolReason.GAP -> R.string.edit_route_reason_gap
        ToolReason.BRIDGE_GAP -> R.string.edit_route_reason_bridge_gap
        ToolReason.ON_POINT -> R.string.edit_route_reason_on_point
        ToolReason.NO_ROOM -> R.string.edit_route_reason_no_room
        ToolReason.MOVE_DRAG -> R.string.edit_route_reason_move_drag
    }

    /** A point's time of day in the zone the track was recorded in. */
    private fun clock(ms: Long): String =
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
            .withLocale(res.configuration.locales[0])
            .withZone(zone)
            .format(Instant.ofEpochMilli(ms))
}
