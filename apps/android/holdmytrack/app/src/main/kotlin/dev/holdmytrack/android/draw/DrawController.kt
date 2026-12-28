package dev.holdmytrack.android.draw

import android.graphics.PointF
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
import dev.holdmytrack.android.map.CameraFramer
import dev.holdmytrack.android.map.DateFilter
import dev.holdmytrack.android.map.RouteEditOverlay
import dev.holdmytrack.android.map.SpotsController
import dev.holdmytrack.android.net.FailureText
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.Plan
import dev.holdmytrack.android.net.PlanWithDrawingJson
import dev.holdmytrack.android.net.Session
import dev.holdmytrack.android.panel.TracksPanel
import dev.holdmytrack.android.plans.PlanRules
import dev.holdmytrack.android.plans.PlansController
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

/**
 * The drawing editor on the map: [DrawWindow] along the bottom, the dot ([AimView]) over it and the
 * route under the dot. The dot keeps its place on the screen and the map its own as the sheet folds
 * over them ([AimCamera.dotY]); a pinch zooms about the dot.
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
    private val frame: (DoubleArray, () -> Unit) -> Unit,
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
    private val aim: AimView = root.findViewById(R.id.draw_aim)
    private val window = DrawWindow(card, this)

    val isOpen: Boolean get() = window.isOpen

    val closeOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = window.back()
    }

    /** A plan or a draft is being read, so a second tap opens nothing. */
    private var opening = false

    /** The place under the dot, kept there as the map's own height changes. */
    private var under: Place? = null

    /** Where a flight is taking the dot, and its zoom, until it lands or a finger takes over. */
    private var goal: Pair<Place, Double>? = null
    /** The flight to all of the route is on: a sheet still laying out leaves it alone. */
    private var framing = false

    /** A finger moves the map, or let it go gliding. */
    private var byHand = false
    private val kept = ViewModelProvider(fragment)[DrawKept::class.java]

    /** An editor from before the view was made again is still to open: another would drop what it holds. */
    private val comingBack: Boolean get() = !isOpen && kept.state != null

    /** The style has been in since the view was made. */
    private var styled = false

    init {
        root.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom -> if (bottom - top != oldBottom - oldTop && isOpen) root.post(::dotMoved) }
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
        val instance = map() ?: return
        panel().dismissPopups()
        panel().hold(true)
        spots.setEditing(true, hidden = false)
        onTakesCamera()
        instance.uiSettings.isTiltGesturesEnabled = false
        goal = null
        under = null
        closeOnBack.isEnabled = true
        aim.isVisible = true
        show()
        onChanged()
    }

    override fun onClosed() {
        map()?.uiSettings?.run {
            focalPoint = null
            isTiltGesturesEnabled = true
        }
        goal = null
        framing = false
        under = null
        aim.isVisible = false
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

    /** Once the sheet has laid out, so the fit leaves room above it. */
    private fun frameAll(drawing: Drawing) {
        val box = PlanRules.box(listOf(drawing.line().map { doubleArrayOf(it.lon, it.lat) })) ?: return
        framing = true
        byHand = false
        // A flight to a place is given up, and the dot is left wherever the frame puts it.
        goal = null
        under = null
        root.post { if (isOpen) frame(box) { framing = false } else framing = false }
    }

    private fun dot() = PointF(root.width / 2f, AimCamera.dotY(root.height.toFloat(), density))

    override fun showsDot() = dot().y < card.top

    override fun frame(drawing: Drawing) = frameAll(drawing)

    override fun aimed(): Place? = goal?.first ?: underDot()

    private fun underDot(): Place? {
        val at = map()?.projection?.fromScreenLocation(dot()) ?: return null
        return placeOf(at)
    }

    override fun metersPerDp(): Double {
        val camera = map()?.cameraPosition ?: return 0.0
        return AimCamera.metersPerDp(camera.target?.latitude ?: 0.0, camera.zoom)
    }

    override fun show(place: Place, neighbours: List<Place>, animate: Boolean) {
        val instance = map() ?: return
        val zoom = AimCamera.zoomFor(place, neighbours, instance.cameraPosition.zoom)
        onSteered()
        goal = place to zoom
        framing = false
        byHand = false
        under = place
        // The map may be about to change height, which moves the dot.
        if (animate) root.post(::fly) else {
            goal = null
            instance.moveCamera(CameraUpdateFactory.newCameraPosition(camera(instance, place, zoom)))
        }
    }

    private fun camera(instance: MapLibreMap, place: Place, zoom: Double): CameraPosition {
        val now = instance.cameraPosition
        val at = dot()
        val target = AimCamera.target(place, ((at.x - root.width / 2f) / density).toDouble(), ((at.y - root.height / 2f) / density).toDouble(), zoom, now.bearing)
        // A framed box leaves its padding on the camera, which would move the target off the middle.
        return CameraPosition.Builder(now).target(LatLng(target.lat, target.lon)).zoom(zoom).tilt(0.0).padding(0.0, 0.0, 0.0, 0.0).build()
    }

    private fun fly() {
        val to = goal ?: return
        val instance = map() ?: return
        val camera = camera(instance, to.first, to.second)
        // MapLibre flies nowhere and answers nothing when it's there already.
        if (camera == instance.cameraPosition) {
            goal = null
            return
        }
        instance.animateCamera(
            CameraUpdateFactory.newCameraPosition(camera), FLIGHT_MS,
            object : MapLibreMap.CancelableCallback {
                override fun onFinish() {
                    if (goal === to) goal = null
                }

                override fun onCancel() = Unit
            },
        )
    }

    private fun dotMoved() {
        val instance = map() ?: return
        if (!isOpen) return
        instance.uiSettings.focalPoint = dot()
        val keep = under
        when {
            framing -> Unit
            goal != null -> fly()
            keep != null ->
                instance.moveCamera(CameraUpdateFactory.newCameraPosition(camera(instance, keep, instance.cameraPosition.zoom)))
        }
        drawDot()
    }

    /** A finger took the map: the flight is over. */
    fun onGesture() {
        goal = null
        byHand = true
        if (isOpen) onSteered()
        framing = false
    }

    fun onCameraMove() {
        if (!isOpen) return
        if (goal == null) under = underDot()
        if (byHand) under?.let(window::aimedAt)
        drawDot()
        window.renderReadout()
    }

    fun onMapTap(point: LatLng) = window.tapped(placeOf(point), metersPerDp() * TAP_DP)

    private fun placeOf(at: LatLng) = Place(Drawing.shortWay(Drawing.round6(at.longitude)), Drawing.round6(at.latitude))

    /** Brings a place found by the map's own controls under the dot. */
    fun aimAt(point: LatLng, zoom: Double) {
        val instance = map() ?: return
        aimAt(placeOf(point), maxOf(zoom, instance.cameraPosition.zoom))
    }

    /** Brings [box] into view with its middle under the dot, which a found place is for. */
    fun aimAt(box: DoubleArray) {
        val instance = map() ?: return
        // The square about the dot that the top of the map leaves, and some room around it.
        val side = (minOf(root.width.toFloat(), 2 * dot().y) * 0.8f).toInt()
        val pad = (root.width - side) / 2 to (root.height - side) / 2
        val fitted = instance.getCameraForLatLngBounds(
            LatLngBounds.from(box[3], box[2], box[1], box[0]), intArrayOf(pad.first, pad.second, pad.first, pad.second),
        ) ?: return
        onSteered()
        aimAt(placeOf(LatLng((box[1] + box[3]) / 2, (box[0] + box[2]) / 2)), minOf(fitted.zoom, CameraFramer.MAX_ZOOM))
    }

    private fun aimAt(place: Place, zoom: Double) {
        goal = place to zoom
        framing = false
        byHand = false
        under = place
        window.aimedAt(place)
        fly()
    }

    /** The view is about to go, perhaps to be rebuilt: [onStyleReady] opens the editor again. */
    fun keep() {
        // Gone again before the style came in: what was kept is still to be opened.
        if (isOpen) kept.state = window.state(under ?: aimed())
    }

    /** The view goes: a lookup still out would answer into it, over what the next one draws. */
    fun release() {
        // As it is now: a save may have failed since [keep], and its answer won't come again.
        if (isOpen) kept.state = window.state(kept.state?.under ?: under)
        kept.detach(window)
        released = true
        window.release()
    }

    private var released = false

    override fun onPlaced() = onSteered()

    override fun deliver(answer: DrawWindow.() -> Unit) = if (released) kept.deliver(answer) else window.answer()

    /** The style is (again) in. */
    fun onStyleReady() {
        if (isOpen) return draw(window.session)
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
        val instance = map()
        val session = window.session
        if (instance == null || !isOpen || !session.aims) return aim.show(null, emptyList(), null)
        val at = dot()
        val centre = underDot()?.lon ?: 0.0
        fun onScreen(place: Place) = instance.projection.toScreenLocation(LatLng(place.lat, centre + Drawing.shortWay(place.lon - centre)))
        aim.show(at, session.aimsFrom.map(::onScreen), session.spot?.let { onScreen(it.at) })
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
        const val FLIGHT_MS = 300
        const val DATE_PICKER = "draw_date_picker"

        /** How near a point a tap still means it: half a 48dp target. */
        const val TAP_DP = 24
    }
}
