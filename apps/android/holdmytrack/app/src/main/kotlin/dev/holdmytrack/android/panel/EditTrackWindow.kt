package dev.holdmytrack.android.panel

import android.content.res.Configuration
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import dev.holdmytrack.android.R
import dev.holdmytrack.android.draw.FoldingFields
import dev.holdmytrack.android.map.PhotoMarkerOverlay
import dev.holdmytrack.android.net.FailureText
import dev.holdmytrack.android.net.Track
import dev.holdmytrack.android.net.ApiException
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.Photo
import dev.holdmytrack.android.recording.TrackTypePicker
import dev.holdmytrack.android.recording.RecordingTypes
import dev.holdmytrack.android.recording.TypeCount
import dev.holdmytrack.android.recording.TypeSearch

/**
 * The Edit window (`docs/SPEC.md` FR-5.5, FR-5.7, FR-15), opened from the Tracks toolbar's Edit over
 * its target: a sheet along the bottom of the map, as the drawing editor's is, behind one Save and
 * Cancel.
 *
 *  - **The fields** fold away ([FoldingFields]). One track has Name, Type, Description and its
 *    photos ([PhotosTab]); several have Type only, since the others have nothing to set
 *    consistently across different tracks: they're disabled with a note saying why.
 *  - **The route's tools** ([RouteEditor]) stay under them, for one track whose route can be
 *    edited; otherwise the reason stands in their place.
 *
 * Save writes what changed — the fields first (one `PATCH /v2/tracks/{id}` each, one after
 * another, a group's resending each track's own name and description), then the photos,
 * then the route edit — and closes; a refusal keeps the window open with the server's reason,
 * a retried Save skips what already went, and a later step failing still reports the earlier
 * ones saved. Cancel and Back write nothing, and ask first while anything is
 * unsaved, which can be a lot of typing, chopping or sliding to lose.
 */
class EditTrackWindow(
    private val card: View,
    /** The map under the route's tools — see [RouteEditor]. */
    route: RouteEditor.Host,
    /** Add photos: open the system photo picker, and hand what's picked to [photosTab]. */
    onPickPhotos: () -> Unit,
    /** The photos' draft on the map — see [PhotosTab]. */
    onPhotoOverlay: (PhotoMarkerOverlay?) -> Unit,
    /** The route's tools took the map or gave it back: the photos are off it meanwhile. */
    private val onModeChanged: () -> Unit,
    /** Called once the window closes: whether anything was written, whether that included a
     *  route edit, which leaves the track Pending until its reprocess lands, and whether any
     *  photo was written, so the map reads them again. */
    private val onClose: (saved: Boolean, trackApplied: Boolean, photosSaved: Boolean) -> Unit,
) {
    private val context = card.context
    private val res = context.resources

    private val title: TextView = card.findViewById(R.id.edit_title)
    private val subtitle: TextView = card.findViewById(R.id.edit_subtitle)
    private val typeLayout: TextInputLayout = card.findViewById(R.id.edit_type_layout)
    private val typeField: TextInputEditText = card.findViewById(R.id.edit_type)
    private val nameLayout: TextInputLayout = card.findViewById(R.id.edit_name_layout)
    private val nameField: TextInputEditText = card.findViewById(R.id.edit_name)
    private val descriptionLayout: TextInputLayout = card.findViewById(R.id.edit_description_layout)
    private val descriptionField: TextInputEditText = card.findViewById(R.id.edit_description)
    private val multiNote: View = card.findViewById(R.id.edit_multi_note)
    private val error: TextView = card.findViewById(R.id.edit_error)
    private val cancel: Button = card.findViewById(R.id.edit_cancel)
    private val save: Button = card.findViewById(R.id.edit_save)
    private val photosTitle: TextView = card.findViewById(R.id.edit_photos_title)
    private val photosBlocked: TextView = card.findViewById(R.id.edit_photos_blocked)
    private val photosPanel: View = card.findViewById(R.id.edit_photos_panel)
    private val scroll: MaxHeightScrollView = card.findViewById(R.id.edit_scroll)
    private val fold = FoldingFields(card.findViewById(R.id.edit_header), card.findViewById(R.id.edit_grip), card.findViewById(R.id.edit_fields), scroll, onChange = ::folded)

    /** On its side a phone has no height for the fields and the tools at once: it shows one or the other. */
    private val sideways = res.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** Something is being typed: a small phone has no height for the tools above the keyboard too. */
    private var typing = false

    /** The route's tools, which take the map's taps and moves. */
    val routeEditor: RouteEditor = RouteEditor(card.findViewById(R.id.edit_route_panel), route, ::routeChanged)

    /** The photos — `MapFragment` hands it the saved photos and what the picker returns. */
    val photosTab = PhotosTab(photosPanel, onPickPhotos, onPhotoOverlay) {
        renderPhotos()
        showAdded()
        // A change to the photos answers whatever Save last refused about them.
        if (!saving) showError(null)
    }

    /** Whether the route's tools had the map when last told ([onModeChanged]). */
    private var worked = false

    /** How many new photos the window last showed ([showAdded]). */
    private var added = 0

    /** Why photos can't be added, or null when they can. */
    private var photosUnavailable: String? = null
    private var tracks: List<Track> = emptyList()
    private var known: List<TypeCount> = emptyList()

    /** The Type picker last opened, which the account's types reach if they arrive after it. */
    private var picker: TrackTypePicker.Handle? = null

    /** The raw `track_type` the Type field holds — the field itself shows its label. Empty
     *  for a group of mixed types until one is picked: empty keeps each track's own. */
    private var trackType = ""

    /** The group's tracks don't all share one type. */
    private var mixedTypes = false
    private var saving = false

    /** "Saving photos n of m…" while the photos are written. */
    private var photoProgress: Pair<Int, Int>? = null

    /** What Save has written, by id, so one retried after a failure writes the rest
     *  ([EditPlan.writes]), and a Cancel after one still reports that something changed. */
    private val written = mutableMapOf<String, EditPlan.Write>()

    /** Tracks whose last write failed: the server may have taken it. */
    private val unsure = mutableSetOf<String>()

    val isOpen: Boolean
        get() = card.visibility == View.VISIBLE

    /** The route's tools have the map — the photos are off it meanwhile. */
    val showingRoute: Boolean
        get() = isOpen && routeEditor.works

    /** The one track the window is open on, or null for a group. */
    val single: Track?
        get() = tracks.singleOrNull()?.takeIf { isOpen }

    init {
        typeField.setOnClickListener { openTypePicker() }
        typeLayout.setEndIconOnClickListener { openTypePicker() }
        cancel.setOnClickListener { cancel() }
        save.setOnClickListener { save() }
        nameField.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) hideKeyboard()
            action == EditorInfo.IME_ACTION_DONE
        }
        ViewCompat.setOnApplyWindowInsetsListener(card) { _, insets ->
            typing = insets.isVisible(WindowInsetsCompat.Type.ime())
            renderRoom()
            insets
        }
    }

    private fun folded() {
        if (fold.folded) hideKeyboard()
        renderRoom()
    }

    /** The tools show unless the fields need their room. */
    private fun renderRoom() {
        routeEditor.hidden = routeEditor.isOpen && (typing || (sideways && !fold.folded))
    }

    /** Folds the fields when they're over the map's dot; false when there was nothing to fold. */
    fun makeRoom(): Boolean {
        if (fold.folded) return false
        fold.set(true)
        return true
    }

    /** Photos just added are under the other fields: the window scrolls to them. */
    private fun showAdded() {
        val now = photosTab.draft.added.size
        if (now > added) scroll.post { scroll.smoothScrollTo(0, photosTitle.top) }
        added = now
    }

    private fun routeChanged() {
        if (!saving) showError(null)
        if (routeEditor.works == worked) return
        worked = routeEditor.works
        photosTab.active = photosUnavailable == null && !worked
        onModeChanged()
    }

    /** The photos' heading with how many Save would leave, and why none can be added. */
    private fun renderPhotos() {
        val single = tracks.size == 1
        val count = photosTab.count
        photosTitle.isVisible = single
        photosTitle.text = if (count > 0) res.getString(R.string.photos_count, count) else res.getString(R.string.photos_tab)
        photosBlocked.isVisible = single && photosUnavailable != null
        photosBlocked.text = photosUnavailable
        photosPanel.isVisible = single && photosUnavailable == null
    }

    /**
     * Opens over [group] — at least one. The Type picker lists every type the account uses
     * (`docs/SPEC.md` FR-5.5), read as it opens; until they arrive, or when the read fails, it
     * lists the current type and still takes a new one.
     */
    fun open(group: List<Track>) {
        tracks = group
        known = emptyList()
        HoldMyTrackApi.accountTypeCounts { result ->
            // A later opening asked again.
            if (tracks !== group) return@accountTypeCounts
            result.onSuccess { counts ->
                known = counts.map { (type, count) -> TypeCount(type, count) }
                // A picker opened before they arrived lists them now.
                picker?.update(known)
            }
        }
        val single = group.singleOrNull()
        written.clear()
        unsure.clear()
        saving = false
        photoProgress = null
        mixedTypes = group.any { it.trackType != group.first().trackType }
        trackType = if (mixedTypes) "" else group.first().trackType
        title.text = if (single != null) {
            res.getString(R.string.edit_title_one)
        } else {
            res.getQuantityString(R.plurals.edit_title_many, group.size, group.size)
        }
        subtitle.text = if (single != null) {
            PanelFormat.rowLabel(res, single)
        } else {
            res.getString(R.string.edit_multi_subtitle)
        }
        typeField.setText(if (trackType.isEmpty()) "" else TrackTypes.label(trackType))
        // "Mixed types" stands in the empty field, shown without focus, until a type is picked.
        typeLayout.isExpandedHintEnabled = !mixedTypes
        typeLayout.placeholderText = if (mixedTypes) res.getString(R.string.edit_type_mixed) else null
        nameField.setText(single?.name.orEmpty())
        descriptionField.setText(single?.description.orEmpty())
        nameLayout.isEnabled = single != null
        descriptionLayout.isEnabled = single != null
        multiNote.visibility = if (single == null) View.VISIBLE else View.GONE
        val blocked = EditAvailability.track(group)
        photosUnavailable = EditAvailability.photos(group)?.let { res.getString(blockMessage(it)) }
        worked = false
        added = 0
        showError(null)
        renderBusy()
        renderPhotos()
        card.visibility = View.VISIBLE
        scroll.scrollTo(0, 0)
        if (single == null || blocked != null) routeEditor.openBlocked(blocked?.let { res.getString(blockMessage(it)) }) else routeEditor.open(single)
        if (single != null && photosUnavailable == null) {
            photosTab.open(single)
            photosTab.active = true
        }
        // On its side the phone starts on the tools, when there are any.
        fold.set(sideways && routeEditor.isOpen, animate = false)
        renderRoom()
    }

    private fun blockMessage(block: EditBlock): Int = when (block) {
        EditBlock.CHECK_ONE -> R.string.edit_route_check_one
        EditBlock.PENDING -> R.string.edit_route_processing
        EditBlock.PRIVATE -> R.string.track_private_note
        EditBlock.NO_ORIGINAL -> R.string.edit_route_no_original
        EditBlock.BAD_TIMES -> R.string.edit_route_bad_times
    }

    /** The saved photos of the one track the window is open on, or why they couldn't be read
     *  — `MapFragment` owns them, since they're also the map's markers. */
    fun setPhotos(photos: List<Photo>, failure: String?) = photosTab.setPhotos(photos, failure)

    /** Nothing more is written. */
    private fun close() {
        if (saving) return
        finish(trackApplied = false)
    }

    /** Back: a point carried off and not applied goes back first, then as Cancel. */
    fun back() {
        if (!saving && routeEditor.carries) return routeEditor.letGo()
        cancel()
    }

    /** Closes, asking first while anything in the window is unsaved. */
    private fun cancel() {
        if (saving) return
        if (photosTab.draft.isEmpty && !routeEditor.changed && fieldWrites().isEmpty()) {
            close()
            return
        }
        MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_HoldMyTrack_Dialog_Destructive)
            .setTitle(R.string.edit_discard_title)
            .setMessage(R.string.edit_discard_message)
            .setPositiveButton(R.string.edit_discard) { _, _ -> close() }
            .setNegativeButton(R.string.edit_keep_editing, null)
            .show()
    }

    private fun openTypePicker() {
        if (saving) return
        picker = TrackTypePicker.show(context, trackType, known) { picked ->
            trackType = picked
            typeField.setText(TrackTypes.label(picked))
            showError(null)
        }
    }

    /** What Save would write of the fields as they are. */
    private fun fieldWrites(): List<EditPlan.Write> = EditPlan.writes(
        tracks, trackType, nameField.text?.toString().orEmpty(), descriptionField.text?.toString().orEmpty(), written.values, unsure,
    )

    private fun save() {
        if (routeEditor.carries) return showError(res.getString(R.string.draw_needs_apply))
        val type = trackType.trim()
        val name = nameField.text?.toString().orEmpty().trim()
        val description = descriptionField.text?.toString().orEmpty()
        val invalid = when {
            type.isEmpty() && !mixedTypes -> res.getString(R.string.edit_type_required)
            TypeSearch.codePoints(type) > MAX_TYPE -> res.getQuantityString(R.plurals.edit_type_too_long, MAX_TYPE, MAX_TYPE)
            TypeSearch.codePoints(name) > MAX_NAME -> res.getQuantityString(R.plurals.edit_name_too_long, MAX_NAME, MAX_NAME)
            TypeSearch.codePoints(description) > MAX_DESCRIPTION -> res.getQuantityString(R.plurals.edit_description_too_long, MAX_DESCRIPTION, MAX_DESCRIPTION)
            else -> null
        }
        if (invalid != null) {
            showError(invalid)
            fold.set(false)
            scroll.scrollTo(0, 0)
            return
        }
        // Every new photo needs its place before anything is written, and a caption in bounds.
        photosTab.invalid()?.let {
            showError(it)
            fold.set(false)
            scroll.post { scroll.smoothScrollTo(0, photosTitle.top) }
            return
        }
        val writes = fieldWrites()
        if (writes.isEmpty()) {
            savePhotos()
            return
        }
        saving = true
        showError(null)
        renderBusy()
        hideKeyboard()
        writeNext(writes, 0)
    }

    /** One at a time, as the web does: a group is a handful of rows picked by hand. */
    private fun writeNext(writes: List<EditPlan.Write>, index: Int) {
        if (index == writes.size) {
            savePhotos()
            return
        }
        val write = writes[index]
        unsure += write.id
        HoldMyTrackApi.updateTrack(write.id, write.trackType, write.name, write.description) { result ->
            result.onSuccess {
                unsure -= write.id
                written[write.id] = write
                writeNext(writes, index + 1)
            }.onFailure { failure ->
                saving = false
                renderBusy()
                showError(FailureText.of(failure, res.getString(R.string.edit_save_failed)))
            }
        }
    }

    /** The photo draft, once the fields are in — when they changed. */
    private fun savePhotos() {
        val single = tracks.singleOrNull()
        if (single == null || photosTab.draft.isEmpty) {
            saveRoute()
            return
        }
        saving = true
        showError(null)
        hideKeyboard()
        renderBusy()
        photosTab.save(single.id, onProgress = { done, total ->
            photoProgress = done to total
            renderBusy()
        }) { failure ->
            photoProgress = null
            if (failure == null) {
                saveRoute()
                return@save
            }
            saving = false
            renderBusy()
            showError(FailureText.of(failure, res.getString(R.string.edit_save_failed)))
        }
    }

    /** The route edit, once the fields and photos are in — when it changed. */
    private fun saveRoute() {
        val single = tracks.singleOrNull()
        if (single == null || !routeEditor.changed) {
            finish(trackApplied = false)
            return
        }
        saving = true
        renderBusy()
        sendRoute(single.id, allowHidden = false)
    }

    private fun sendRoute(id: String, allowHidden: Boolean) {
        saving = true
        renderBusy()
        HoldMyTrackApi.routeEdit(id, routeEditor.pending, routeEditor.splitAt, allowHidden) { result ->
            result.onSuccess { finish(trackApplied = true) }
                .onFailure { failure ->
                    saving = false
                    renderBusy()
                    if ((failure as? ApiException)?.errorCode == HoldMyTrackApi.SPLIT_HIDES_PART) {
                        // Everything before the track is written; the question is the split alone.
                        confirmHiddenSplit(id, failure.message.orEmpty())
                        return@onFailure
                    }
                    showError(FailureText.of(failure, res.getString(R.string.edit_save_failed)))
                }
        }
    }

    /** A split leaving one part inside a Private location: the server's explanation, and the
     *  choice to go ahead (`docs/SPEC.md` FR-5.9). */
    private fun confirmHiddenSplit(id: String, message: String) {
        MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_HoldMyTrack_Dialog)
            .setTitle(R.string.edit_route_split_hidden_title)
            .setMessage(message)
            .setPositiveButton(R.string.edit_route_split_hidden_confirm) { _, _ -> sendRoute(id, allowHidden = true) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun finish(trackApplied: Boolean) {
        saving = false
        hideKeyboard()
        routeEditor.close()
        val photosSaved = photosTab.photosSaved
        photosTab.close()
        card.visibility = View.GONE
        onClose(written.isNotEmpty() || unsure.isNotEmpty() || trackApplied, trackApplied, photosSaved)
    }

    private fun renderBusy() {
        save.isEnabled = !saving
        cancel.isEnabled = !saving
        val progress = photoProgress
        save.text = when {
            progress != null -> res.getString(R.string.photos_saving_n, minOf(progress.first + 1, progress.second), progress.second)
            saving -> res.getString(R.string.edit_saving)
            else -> res.getString(R.string.edit_save)
        }
        typeLayout.isEnabled = !saving
        nameField.isEnabled = !saving && tracks.size == 1
        descriptionField.isEnabled = !saving && tracks.size == 1
        routeEditor.busy = saving
        photosTab.busy = saving
    }

    private fun showError(message: String?) {
        error.text = message
        error.visibility = if (message == null) View.GONE else View.VISIBLE
    }

    private fun hideKeyboard() {
        val imm = context.getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(card.windowToken, 0)
        card.findFocus()?.clearFocus()
    }

    private companion object {
        /** The server's own bounds (`tracks.go`'s maxTrackTypeLen and friends). */
        const val MAX_TYPE = TrackTypePicker.MAX_LENGTH
        const val MAX_NAME = 200
        const val MAX_DESCRIPTION = 2000
    }
}
