package dev.holdmytrack.android.panel

import android.annotation.SuppressLint
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import dev.holdmytrack.android.R
import dev.holdmytrack.android.draw.AimCamera
import dev.holdmytrack.android.draw.AimMap
import dev.holdmytrack.android.draw.AimView
import dev.holdmytrack.android.draw.Place
import dev.holdmytrack.android.map.SpotsController
import dev.holdmytrack.android.map.RouteEditOverlay
import dev.holdmytrack.android.net.FailureText
import dev.holdmytrack.android.net.Track
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.photos.PhotosController
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

/**
 * The two editors that open along the bottom of the map and hold it meanwhile: the Edit window
 * over the toolbar's target, its route's tools working through the dot in the middle of the map
 * ([AimMap]), and the Private location editor. Back closes each; a press on a Private location's
 * handle takes the touch before the map pans.
 */
class EditController(
    private val root: View,
    private val panelState: PanelState,
    private val panel: () -> TracksPanel,
    private val photos: PhotosController,
    private val spots: SpotsController,
    private val map: () -> MapLibreMap?,
    /** The style once loaded, user layers or not. */
    private val style: () -> Style?,
    /** The style once the user layers are on it. */
    private val attached: () -> Style?,
    /** Whether the drawing editor has the map. */
    private val drawing: () -> Boolean,
    /** Frames a box above the window, then says it has landed. */
    frame: (DoubleArray, () -> Unit) -> Unit,
    /** The camera is the route editor's: a recording isn't followed. */
    private val onTakesCamera: () -> Unit,
    /** The dot was taken somewhere by hand: a position still waited for isn't to move it. */
    private val onSteered: () -> Unit,
    /** Where the Private location editor opens a new circle, between the top row and what covers the bottom. */
    openAreaCenterY: () -> Float,
    onPrivateLocationsChanged: () -> Unit,
    /** The Edit window opened or closed: the chrome around it follows. */
    private val onWindowChanged: (open: Boolean) -> Unit,
    /** The Private location editor opened or closed: the chrome around it follows. */
    onPrivacyChanged: (open: Boolean) -> Unit,
    /** The window closed: [saved] when something was written, [editedTrack] when a route edit was applied. */
    private val onWindowClosed: (saved: Boolean, editedTrack: String?) -> Unit,
) : RouteEditor.Host {
    /** The track whose route is being edited, while it is: the map draws the editor's line in its place. */
    var editingTrackId: String? = null
        private set
    private val density = root.resources.displayMetrics.density
    private val dot: AimView = root.findViewById(R.id.draw_aim)
    private val windowView: View = root.findViewById(R.id.edit_window)

    val window: EditTrackWindow = EditTrackWindow(
        windowView,
        route = this,
        onPickPhotos = photos::pick,
        onPhotoOverlay = photos::setOverlay,
        onModeChanged = photos::render,
        onClose = ::onClosed,
    )

    /** The map under the dot, while a route is edited. */
    val aim = AimMap(root, map, AimCamera.EDIT_FOLDED_DP, isOpen = { editingTrackId != null }, frame, onAimed = { window.routeEditor.aimedAt(it) }, onMoved = ::drawDot, onSteered)

    lateinit var privacy: PrivateLocationEditor
        private set

    /** Back closes the Edit window before it leaves the map. */
    val closeWindowOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = window.back()
    }

    /** Back closes the Private location editor, unsaved, before it leaves the map. */
    val closePrivacyOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = privacy.stop()
    }

    init {
        privacy = PrivateLocationEditor(
            root.findViewById(R.id.private_editor),
            map = map,
            style = attached,
            onEditorOpen = {
                closePrivacyOnBack.isEnabled = true
                onPrivacyChanged(true)
            },
            // Closing the editor gives the map back.
            onEditorClose = {
                closePrivacyOnBack.isEnabled = false
                if (privacy.isShowing) privacy.stop()
                onPrivacyChanged(false)
            },
            onChanged = onPrivateLocationsChanged,
            openAreaCenterY = openAreaCenterY,
        )
    }

    /** Whether the Private location editor is open over the map. */
    val privacyEditing: Boolean get() = privacy.isEditing

    /** An Edit is reading its tracks, so a second tap opens nothing. */
    private var opening = false

    /**
     * The toolbar's Edit: the window over its target, each track read in full first, since the
     * area list's rows leave out the description, the track's edit and the photos (`docs/SPEC.md`
     * FR-5.11). A read that fails says so, and nothing opens.
     */
    fun open(group: List<Track>) {
        if (opening || window.isOpen) return
        opening = true
        val full = mutableListOf<Track>()
        fun next() {
            if (full.size == group.size) {
                opening = false
                // A drawing came back or was started while the tracks were read.
                if (!drawing()) openWindow(full)
                return
            }
            HoldMyTrackApi.track(group[full.size].id) { result ->
                result.onSuccess {
                    full += it
                    next()
                }.onFailure { failure ->
                    opening = false
                    val reason = FailureText.of(failure, root.resources.getString(R.string.map_unreachable))
                    Toast.makeText(root.context, root.resources.getString(R.string.edit_open_failed, reason), Toast.LENGTH_LONG).show()
                }
            }
        }
        next()
    }

    private fun openWindow(group: List<Track>) {
        panel().dismissPopups()
        panel().hold(true)
        window.open(group)
        if (window.routeEditor.isOpen) {
            editingTrackId = group.single().id
            spots.setEditing(true, hidden = false)
            onTakesCamera()
            aim.start()
            dot.isVisible = true
        }
        // The photos follow the window: its one track's, which it manages.
        photos.refresh(force = false)
        closeWindowOnBack.isEnabled = true
        onWindowChanged(true)
    }

    /** Takes the press before the map pans when it lands on a handle. */
    @SuppressLint("ClickableViewAccessibility")
    fun takeHandleDrags(mapView: MapView) {
        mapView.setOnTouchListener { _, event ->
            privacy.isShowing && privacy.onMapTouch(event)
        }
    }

    override fun aimed(): Place? = aim.aimed()

    override fun show(place: Place, neighbours: List<Place>, animate: Boolean) = aim.show(place, neighbours, animate)

    override fun reveal(place: Place) = aim.reveal(place, windowView.top)

    override fun sees(line: List<Place>): Boolean = aim.sees(line, windowView.top)

    override fun frame(line: List<Place>) = aim.frameAll(line)

    override fun metersPerDp(): Double = aim.metersPerDp()

    override fun seesDot(): Boolean = aim.dot().y < windowView.top || !window.makeRoom()

    override fun onPlaced() = onSteered()

    override fun draw(shape: RouteEditShape?) {
        val loaded = style() ?: return
        if (shape == null) RouteEditOverlay.clear(loaded) else RouteEditOverlay.set(loaded, shape, density)
    }

    override fun drawDot() {
        val editor = window.routeEditor
        if (map() == null || !editor.aims) return dot.show(null, emptyList(), null)
        dot.show(aim.dot(), editor.aimsFrom.mapNotNull(aim::screenOf), editor.spot?.let(aim::screenOf))
    }

    /** The style is (again) in: a new one has no route on it. */
    fun onStyleReady() {
        if (editingTrackId != null) window.routeEditor.redraw()
    }

    fun onMapTap(point: LatLng) {
        if (editingTrackId != null) window.routeEditor.tapped(aim.placeOf(point), aim.metersPerDp() * AimMap.TAP_DP)
    }

    private fun onClosed(saved: Boolean, trackApplied: Boolean, photosSaved: Boolean) {
        photos.editClosed(photosSaved)
        val edited = editingTrackId?.also {
            aim.stop()
            dot.isVisible = false
            onSteered()
            spots.setEditing(false)
        }
        editingTrackId = null
        closeWindowOnBack.isEnabled = false
        panel().hold(false)
        onWindowChanged(false)
        onWindowClosed(saved, edited?.takeIf { trackApplied })
    }
}
