package dev.holdmytrack.android.draw

import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.datepicker.CalendarConstraints
import com.google.android.material.datepicker.DateValidatorPointBackward
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.holdmytrack.android.R
import dev.holdmytrack.android.map.DateFilter
import dev.holdmytrack.android.map.RouteEditOverlay
import dev.holdmytrack.android.map.SpotsController
import dev.holdmytrack.android.net.FailureText
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.Plan
import dev.holdmytrack.android.net.PlanWithDrawingJson
import dev.holdmytrack.android.net.Session
import dev.holdmytrack.android.panel.RouteRoom
import dev.holdmytrack.android.panel.SheetSpace
import dev.holdmytrack.android.panel.TracksPanel
import dev.holdmytrack.android.plans.PlansController
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

/**
 * The drawing editor on the map: [DrawWindow] along the bottom, the dot ([AimView]) over it and the
 * route under the dot ([AimMap]).
 */
internal class DrawController(
    private val fragment: Fragment,
    private val root: View,
    private val map: () -> MapLibreMap?,
    private val style: () -> Style?,
    private val panel: () -> TracksPanel,
    private val plans: PlansController,
    private val spots: SpotsController,
    /** Frames a box above the sheet, then says it has landed. */
    frame: (DoubleArray, () -> Unit) -> Unit,
    /** The camera is the editor's: a recording isn't followed. */
    private val onTakesCamera: () -> Unit,
    /** Opened or closed: the chrome around it follows. */
    private val onChanged: () -> Unit,
    private val onPlanSaved: (Plan) -> Unit,
    /** Whether the person is still where the editor opens: on the map, with nothing else over it. */
    private val free: () -> Boolean,
    /** Whether the map is in front with no other editor or export over it. */
    private val clear: () -> Boolean,
    /** The dot was taken somewhere by hand: a position still waited for isn't to move it. */
    private val onSteered: () -> Unit,
) : DrawWindow.Host {
    private val context = root.context
    private val density = root.resources.displayMetrics.density
    private val card: View = root.findViewById(R.id.draw_window)
    private val dot: AimView = root.findViewById(R.id.draw_aim)
    private val window = DrawWindow(card, this)

    /** The map under the dot. */
    val aim = AimMap(root, map, sheetDp = { RouteRoom.DRAWING.sheetDp(SheetSpace.of(root, it)) }, isOpen = { window.isOpen }, frame, onAimed = { window.aimedAt(it) }, onMoved = ::moved, onSteered)

    val isOpen: Boolean get() = window.isOpen

    val closeOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = window.back()
    }

    /** A plan or a draft is being read, so a second tap opens nothing. */
    private var opening = false

    private val kept = ViewModelProvider(fragment)[DrawKept::class.java]

    /** An editor from before the view was made again is still to open: another would drop what it holds. */
    private val comingBack: Boolean get() = !isOpen && kept.state != null

    /** The style has been in since the view was made. */
    private var styled = false

    init {
        // Outlives a rotation, but its listener doesn't; at once, since OK can be tapped before the editor is back.
        @Suppress("UNCHECKED_CAST")
        (fragment.childFragmentManager.findFragmentByTag(DATE_PICKER) as? MaterialDatePicker<Long>)?.let(::followDate)
    }

    /** New plan or Draw a track: carries on with the one left unfinished, if the person wants. */
    fun startNew(kind: DrawKind) {
        if (opening || isOpen || comingBack) return
        opening = true
        val from = panel().tab
        DraftStore.read(context, Session.email, kind) { draft ->
            opening = false
            if (!fragment.isAdded || isOpen || !free() || panel().tab != from) return@read
            if (draft == null || draft.drawing.points.isEmpty()) return@read open { window.openNew(kind, null) }
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.draw_continue_title)
                .setMessage(R.string.draw_continue_message)
                .setPositiveButton(R.string.draw_continue) { _, _ ->
                    open { window.openNew(kind, draft) }
                    frameAll(draft.drawing)
                }
                .setNegativeButton(R.string.draw_start_new) { _, _ -> open { window.openNew(kind, null) } }
                .show()
        }
    }

    fun edit(plan: Plan) {
        if (opening || isOpen || comingBack) return
        opening = true
        val from = panel().tab
        HoldMyTrackApi.planDrawing(plan.id) { result ->
            opening = false
            if (!fragment.isAdded || isOpen || !free() || panel().tab != from) return@planDrawing
            result.onSuccess(::openPlan).onFailure {
                val reason = FailureText.of(it, context.getString(R.string.something_went_wrong), context.getString(R.string.network_error))
                Toast.makeText(context, context.getString(R.string.plan_open_failed, reason), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openPlan(plan: PlanWithDrawingJson) {
        open { window.openPlan(plan) }
        plans.editingId = plan.id
        frameAll(DrawSaving.drawing(plan))
    }

    private fun open(show: () -> Unit) {
        if (map() == null) return
        panel().dismissPopups()
        panel().hold(true)
        spots.setEditing(true, hidden = false)
        onTakesCamera()
        aim.start()
        closeOnBack.isEnabled = true
        dot.isVisible = true
        show()
        onChanged()
    }

    override fun onClosed() {
        aim.stop()
        dot.isVisible = false
        style()?.let(RouteEditOverlay::clear)
        plans.editingId = null
        kept.state = null
        onSteered()
        spots.setEditing(false)
        closeOnBack.isEnabled = false
        panel().hold(false)
        onChanged()
    }

    override fun onPlanSaved(plan: Plan) {
        plans.saved(plan)
        onPlanSaved.invoke(plan)
    }

    override fun onPlanGone(id: String) = plans.deleted(id)

    private fun frameAll(drawing: Drawing) = aim.frameAll(drawing.line())

    override fun frame(drawing: Drawing) = frameAll(drawing)

    override fun aimed(): Place? = aim.aimed()

    override fun metersPerDp(): Double = aim.metersPerDp()

    override fun show(place: Place, neighbours: List<Place>, animate: Boolean) = aim.show(place, neighbours, animate)

    /** The map moved under the dot. */
    private fun moved() {
        drawDot()
        window.renderReadout()
    }

    fun onMapTap(point: LatLng) = window.tapped(aim.placeOf(point), aim.metersPerDp() * AimMap.TAP_DP)

    /** The view is about to go, perhaps to be rebuilt: [onStyleReady] opens the editor again. */
    fun keep() {
        // Gone again before the style came in: what was kept is still to be opened.
        if (isOpen) kept.state = window.state(aim.under ?: aimed())
    }

    /** The view goes: a lookup still out would answer into it, over what the next one draws. */
    fun release() {
        // As it is now: a save may have failed since [keep], and its answer won't come again.
        if (isOpen) kept.state = window.state(kept.state?.under ?: aim.under)
        kept.detach(window)
        released = true
        window.release()
    }

    private var released = false

    override fun onPlaced() = onSteered()

    override fun deliver(answer: DrawWindow.() -> Unit) = if (released) kept.deliver(answer) else window.answer()

    /** The style is (again) in. */
    fun onStyleReady() {
        if (isOpen) return draw(window.shown)
        styled = true
        if (comingBack) return comeBack()
        // MapLibre carries its settings into the next view: off, if an editor was open that isn't coming back.
        map()?.uiSettings?.isTiltGesturesEnabled = true
        kept.attach(window)
    }

    /** Opens the editor from before the view was made again, once the style is in and [clear]:
     *  over another tab or editor it would take the bottom bar and Back from it. */
    fun comeBack() {
        if (released || !styled || isOpen || !clear()) return
        val state = kept.state ?: return
        open { window.restore(state) }
        plans.editingId = state.saved?.id
        // Last: a save's answer waiting here may close the editor.
        kept.attach(window)
    }

    override fun draw(session: DrawSession) {
        val loaded = style()
        if (loaded != null) RouteEditOverlay.set(loaded, DrawShape.of(session), density)
        drawDot()
    }

    private fun drawDot() {
        val session = window.shown
        if (map() == null || !isOpen || !window.aims) return dot.show(null, emptyList(), null)
        dot.show(aim.dot(), session.aimsFrom.mapNotNull(aim::screenOf), session.spot?.let { aim.screenOf(it.at) })
    }

    override fun pickDate(current: String) {
        fun millis(day: String) = LocalDate.parse(day).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val today = millis(DateFilter.today(Session.timezone))
        val picker = MaterialDatePicker.Builder.datePicker()
            .setTitleText(R.string.draw_date)
            .setCalendarConstraints(
                CalendarConstraints.Builder().setStart(millis(DrawSaving.FIRST_DAY)).setEnd(today).setOpenAt(millis(current))
                    .setValidator(DateValidatorPointBackward.before(today + 1)).build(),
            )
            .setSelection(millis(current))
            .build()
        followDate(picker)
        picker.show(fragment.childFragmentManager, DATE_PICKER)
    }

    private fun followDate(picker: MaterialDatePicker<Long>) {
        picker.clearOnPositiveButtonClickListeners()
        picker.addOnPositiveButtonClickListener {
            val day = Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate().toString()
            if (comingBack) kept.state = kept.state?.dated(day) else window.datePicked(day)
        }
    }

    private companion object {
        const val DATE_PICKER = "draw_date_picker"
    }
}
