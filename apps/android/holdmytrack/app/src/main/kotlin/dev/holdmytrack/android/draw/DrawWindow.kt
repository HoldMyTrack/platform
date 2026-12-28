package dev.holdmytrack.android.draw

import android.content.res.Configuration
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dev.holdmytrack.android.R
import dev.holdmytrack.android.map.DateFilter
import dev.holdmytrack.android.map.DatesSheet
import dev.holdmytrack.android.imports.FileImports
import dev.holdmytrack.android.net.ApiException
import dev.holdmytrack.android.net.FailureText
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.Plan
import dev.holdmytrack.android.notifications.Notifications
import dev.holdmytrack.android.net.PlanWithDrawingJson
import dev.holdmytrack.android.net.Session
import dev.holdmytrack.android.net.toPlan
import dev.holdmytrack.android.panel.MaxHeightScrollView
import dev.holdmytrack.android.panel.PanelFormat
import dev.holdmytrack.android.panel.TrackTypes
import dev.holdmytrack.android.recording.TrackTypePicker
import dev.holdmytrack.android.recording.TypeCount

/**
 * The drawing editor's sheet: a plan or a drawn track, new, or a saved plan (root `docs/SPEC.md`
 * FR-3.9, FR-18.2). It holds the [DrawSession] and the form and sends them; [Host] has the map under
 * it. Folded ([FoldingFields]) it keeps only what places points. A new drawing is kept as a [Draft] at every change, so Cancel asks nothing.
 */
internal class DrawWindow(private val card: View, private val host: Host) {

    /** The map under the sheet. */
    interface Host {
        /** The place under the dot, or null before the map is ready. */
        fun aimed(): Place?

        /** Brings [place] under the dot, near enough to tell it from its [neighbours]. */
        fun show(place: Place, neighbours: List<Place>, animate: Boolean)

        /** Whether the sheet leaves the dot in sight. */
        fun showsDot(): Boolean

        /** Brings all of [drawing] in sight above the sheet. */
        fun frame(drawing: Drawing)

        /** The session changed: the route and the dot are drawn again. */
        fun draw(session: DrawSession)
        fun metersPerDp(): Double
        fun pickDate(current: String)

        /** The person placed something: what was to move the dot by itself no longer does. */
        fun onPlaced()

        /** Runs [answer] on the editor on screen: this one, or the one that took its place while a save was out. */
        fun deliver(answer: DrawWindow.() -> Unit)
        fun onClosed()
        fun onPlanSaved(plan: Plan)

        /** The plan [id] was deleted elsewhere. */
        fun onPlanGone(id: String)
    }

    private val context = card.context
    private val res = context.resources
    private fun <T : View> find(id: Int): T = card.findViewById(id)

    private val title: TextView = find(R.id.draw_title)
    private val cancel: Button = find(R.id.draw_cancel)
    private val save: Button = find(R.id.draw_save)
    private val undo: Button = find(R.id.draw_undo)
    private val redo: Button = find(R.id.draw_redo)
    private val steps: View = find(R.id.draw_steps)
    private val reverse: Button = find(R.id.draw_reverse)
    private val clear: Button = find(R.id.draw_clear)
    private val readout: TextView = find(R.id.draw_readout)
    private val noteRow: View = find(R.id.draw_note_row)
    private val note: TextView = find(R.id.draw_note)
    private val retry: Button = find(R.id.draw_retry)
    private val add: Button = find(R.id.draw_add)
    private val modes: MaterialButtonToggleGroup = find(R.id.draw_mode)
    private val editing: Button = find(R.id.draw_mode_edit)
    private val top: LinearLayout = find(R.id.draw_top)
    private val joinGroup: MaterialButtonToggleGroup = find(R.id.draw_join)
    private val viewing: Button = find(R.id.draw_mode_view)
    private val whole: Button = find(R.id.draw_whole_route)
    private val editRows: View = find(R.id.draw_edit_rows)
    private val tools: MaterialButtonToggleGroup = find(R.id.draw_tool)
    private val insert: Button = find(R.id.draw_insert)
    private val apply: Button = find(R.id.draw_apply)
    private val slider: Slider = find(R.id.draw_slider)
    private val stepBack: Button = find(R.id.draw_step_back)
    private val stepForward: Button = find(R.id.draw_step_forward)
    private val nameField: TextInputEditText = find(R.id.draw_name)
    private val nameLayout: TextInputLayout = find(R.id.draw_name_layout)
    private val typeField: TextInputEditText = find(R.id.draw_type)
    private val typeLayout: TextInputLayout = find(R.id.draw_type_layout)
    private val dateField: TextInputEditText = find(R.id.draw_date)
    private val dateLayout: TextInputLayout = find(R.id.draw_date_layout)
    private val about: TextView = find(R.id.draw_about)
    private val error: TextView = find(R.id.draw_error)
    private val scroll: MaxHeightScrollView = find(R.id.draw_scroll)
    private val fold = FoldingFields(find(R.id.draw_header), find(R.id.draw_grip), find(R.id.draw_fields), scroll, onChange = ::folded)

    /** On its side a phone has no height for the fields and the tools at once: it shows one or the other. */
    private val sideways = res.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private var kind = DrawKind.PLAN

    /** The saved plan this changes, or null for a new drawing. */
    private var saved: PlanWithDrawingJson? = null
    private var form = DrawForm()
    private var saving = false

    private var known: List<TypeCount> = emptyList()
    private var picker: TrackTypePicker.Handle? = null

    /** Fields and slider being filled from the state, whose listeners stay quiet. */
    private var rendering = false

    var session = DrawSession()
        private set

    private val paths = LegPaths(snapMeters = { host.metersPerDp() * SNAP_DP }) { change(session) }

    val isOpen: Boolean get() = card.isVisible

    private var keyboard = false

    /** The name is being typed. */
    private var typing = false

    /** The tools leave their room to the fields on a phone on its side, and above the keyboard while
     *  the name is typed: a small phone has no height for both. */
    private val showsTools: Boolean get() = !typing && (!sideways || fold.folded)

    init {
        // Its state is the session's: fields filled in by the platform while it's closed would pass for typing.
        card.isSaveFromParentEnabled = false
        if (sideways) {
            top.orientation = LinearLayout.HORIZONTAL
            for (part in listOf(modes, steps)) part.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        cancel.setOnClickListener { cancel() }
        save.setOnClickListener { save(over = false) }
        undo.setOnClickListener { show(session.undo()) }
        redo.setOnClickListener { show(session.redo()) }
        reverse.setOnClickListener { show(session.reverse()) }
        clear.setOnClickListener { show(session.clear()) }
        modes.addOnButtonCheckedListener { _, id, checked ->
            if (checked && !rendering) show(
                when (id) {
                    R.id.draw_mode_edit -> session.edit(host.aimed())
                    R.id.draw_mode_view -> session.viewing()
                    else -> session.adding()
                },
            )
        }
        joinGroup.addOnButtonCheckedListener { _, id, checked ->
            if (checked && !rendering) join(JOINS.entries.first { it.value == id }.key)
        }
        tools.addOnButtonCheckedListener { _, id, checked ->
            if (checked && !rendering) show(session.with(TOOLS.entries.first { it.value == id }.key))
        }
        apply.setOnClickListener {
            if (!session.canApply || !seesDot()) return@setOnClickListener
            (session.spot?.at ?: session.aim)?.let(paths::placed)
            tick(it)
            host.onPlaced()
            show(session.apply())
        }
        whole.setOnClickListener {
            host.frame(session.drawing)
        }
        add.setOnClickListener {
            if (!seesDot()) return@setOnClickListener
            val at = host.aimed() ?: return@setOnClickListener
            val added = session.add(at, onPoint())
            host.onPlaced()
            // Still on the last point.
            if (added.points.size == session.points.size) return@setOnClickListener say(R.string.draw_add_elsewhere)
            paths.placed(at)
            tick(it)
            change(added)
        }
        retry.setOnClickListener {
            // What's on its way is what was drawn when Save was tapped.
            if (saving) return@setOnClickListener
            paths.retry()
            change(session.retry())
        }
        slider.addOnChangeListener { _, value, fromUser ->
            if (fromUser && !rendering) slideTo(value)
        }
        // A tap where the knob stands changes no value, but still picks its point.
        slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit
            override fun onStopTrackingTouch(slider: Slider) = slideTo(slider.value)
        })
        slider.setLabelFormatter { (session.slid(it).focused + 1).toString() }
        stepOnHold(stepBack, -1)
        stepOnHold(stepForward, 1)
        nameField.doAfterTextChanged { edited { copy(name = it?.toString().orEmpty()) } }
        nameField.setOnFocusChangeListener { _, _ -> typed() }
        ViewCompat.setOnApplyWindowInsetsListener(card) { _, insets ->
            keyboard = insets.isVisible(WindowInsetsCompat.Type.ime())
            typed()
            insets
        }
        nameField.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) hideKeyboard()
            action == EditorInfo.IME_ACTION_DONE
        }
        typeField.setOnClickListener { pickType() }
        typeLayout.setEndIconOnClickListener { pickType() }
        dateField.setOnClickListener { pickDate() }
        dateLayout.setEndIconOnClickListener { pickDate() }
    }

    /** Nothing is placed unseen: with the fields over the dot, they fold instead. Folded already, on a
     *  low screen, there's no more to give. */
    private fun seesDot(): Boolean {
        if (!session.aims || fold.folded || host.showsDot()) return true
        fold.set(true)
        return false
    }

    private fun tick(view: View) = view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)

    /** A new drawing of [kind], or [draft] carried on with. */
    fun openNew(kind: DrawKind, draft: Draft?) {
        this.kind = kind
        saved = null
        // The one given up goes now, not with the first point of the next.
        if (draft == null) DraftStore.write(context, account(), kind, null)
        begin(
            DrawSession(draft?.drawing?.retried() ?: Drawing(), joining = draft?.joining ?: Joining()),
            draft?.form ?: DrawForm(date = if (kind == DrawKind.TRACK) today() else ""),
            snaps = draft?.snaps.orEmpty(),
        )
    }

    /** [plan] with its drawing. */
    fun openPlan(plan: PlanWithDrawingJson) {
        kind = DrawKind.PLAN
        saved = plan
        begin(DrawSession(DrawSaving.drawing(plan)).viewing(), DrawForm(plan.name, plan.trackType))
    }

    /** What [restore] opens again; null while closed. */
    fun state(under: Place?): DrawState? =
        if (isOpen) DrawState(kind, saved, session, form, fold.folded, under, paths.snaps, saving) else null

    fun restore(state: DrawState) {
        kind = state.kind
        saved = state.saved
        begin(state.session, state.form, state.folded, state.snaps)
        if (state.saving) busy(true)
        if (state.session.mode == DrawMode.EDIT) showPicked() else state.under?.let { host.show(it, emptyList(), animate = true) }
    }

    private fun begin(session: DrawSession, form: DrawForm, folded: Boolean = sideways, snaps: Map<Place, Double> = emptyMap()) {
        paths.clear(snaps)
        this.form = form
        saving = false
        picker = null
        known = emptyList()
        showError(null)
        title.setText(if (kind == DrawKind.TRACK) R.string.draw_title_track else if (saved == null) R.string.plan_new else R.string.plan_edit)
        about.setText(if (kind == DrawKind.PLAN) R.string.draw_about_plan else R.string.draw_about_track)
        dateLayout.isVisible = kind == DrawKind.TRACK
        rendering = true
        nameField.setText(form.name)
        rendering = false
        card.isVisible = true
        scroll.scrollTo(0, 0)
        fold.set(folded, animate = false)
        change(session)
        HoldMyTrackApi.accountTypeCounts { result ->
            result.onSuccess { counts ->
                known = counts.map { (type, count) -> TypeCount(type, count) }
                picker?.update(known)
            }
        }
    }

    /** Every change to the drawing passes here: it takes the paths known, asks for those still
     *  waited for, is kept and drawn. */
    private fun change(next: DrawSession) {
        if (!isOpen) return
        val before = session
        session = next.answered(paths.known)
        paths.moved(next.points, session.points)
        paths.want(session.drawing.asks)
        if (session.drawing != before.drawing || before.carries) {
            showError(null)
            keep()
        }
        render()
        // An answer moved the point onto its path: the dot stays on it.
        if (session.mode == DrawMode.EDIT && session.dotAt != before.dotAt && next.dotAt == before.dotAt) showPicked()
    }

    private fun edited(change: DrawForm.() -> DrawForm) {
        if (rendering || !isOpen) return
        form = form.change()
        showError(null)
        keep()
        render()
    }

    private fun account() = Session.email

    private fun keep() {
        if (saved != null || !isOpen) return
        DraftStore.write(context, account(), kind, if (session.points.isEmpty()) null else Draft(session.drawing, form, session.joining, paths.snaps))
    }

    /** [next], with the dot on what it picks. */
    private fun show(next: DrawSession, animate: Boolean = true) {
        change(next)
        showPicked(animate)
    }

    /** What's picked goes under the dot; while adding, the dot stays where the person left it. */
    private fun showPicked(animate: Boolean = true) {
        session.dotAt?.let { host.show(it, session.neighbours, animate) }
    }

    /** A tap on the map: a point within [reach] meters of it is picked, otherwise the place comes
     *  under the dot with what the tool carries. */
    fun tapped(at: Place, reach: Double) {
        if (!isOpen || saving) return
        session.tapped(at, reach)?.let { return show(it) }
        if (!session.aims) return
        aimedAt(at)
        host.show(at, emptyList(), animate = true)
    }

    /** The keyboard came or went, or the name took or lost it. */
    private fun typed() {
        val now = keyboard && nameField.hasFocus()
        if (now == typing) return
        typing = now
        if (isOpen) render()
    }

    private fun folded() {
        if (fold.folded) hideKeyboard()
        if (sideways) render()
    }

    private fun onPoint() = host.metersPerDp() * ON_POINT_DP

    /** The dot is taken to [at], by hand at every step of the camera: drawn anew only when what's
     *  picked changes, the rest following the dot. */
    fun aimedAt(at: Place) {
        if (!isOpen || saving) return
        val before = session
        val next = before.aimedAt(at, onPoint())
        if (next.focused != before.focused || next.current != before.current || next.carries != before.carries) return change(next)
        session = next
        renderReadout()
    }

    /** Back: drops a move not applied first, then closes. A new drawing stays as a draft; changes to
     *  a saved plan are asked about. */
    fun back() {
        if (saving) return
        if (session.carries) return show(session.focus(session.focused))
        cancel()
    }

    private fun cancel() {
        if (saving) return
        val was = saved
        if (was == null) {
            if (session.points.isNotEmpty()) say(R.string.draw_kept)
            return close()
        }
        val untouched = session.drawing == DrawSaving.drawing(was) && form == DrawForm(was.name, was.trackType)
        if (untouched) return close()
        MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_HoldMyTrack_Dialog_Destructive)
            .setTitle(R.string.edit_discard_title)
            .setMessage(R.string.edit_discard_message)
            .setPositiveButton(R.string.edit_discard) { _, _ -> close() }
            .setNegativeButton(R.string.edit_keep_editing, null)
            .show()
    }

    /** The map's view goes, this with it: nothing more is asked, kept or drawn from here. */
    fun release() {
        paths.clear()
        card.isVisible = false
    }

    fun close() {
        if (!isOpen) return
        hideKeyboard()
        paths.clear()
        card.isVisible = false
        host.onClosed()
    }

    private fun say(text: Int) = android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()

    private fun slideTo(value: Float) = show(session.slid(value), animate = false)

    private fun join(kind: PathKind?) {
        change(session.copy(joining = Joining(kind)))
        keep()
    }

    private fun pickType() {
        if (saving) return
        picker = TrackTypePicker.show(context, form.trackType, known) { picked -> edited { copy(trackType = picked) } }
    }

    private fun pickDate() {
        if (saving) return
        host.pickDate(form.date.ifEmpty { today() })
    }

    fun datePicked(day: String) {
        if (!saving) edited { copy(date = day) }
    }

    private fun today() = DateFilter.today(Session.timezone)

    /** ‹ and ›: a tap moves one point, a hold goes on. */
    private fun stepOnHold(button: Button, by: Int) {
        fun step(animate: Boolean) = show(session.focus(session.focused + by), animate)
        button.setOnClickListener { step(animate = true) }
        button.setOnLongClickListener {
            val again = object : Runnable {
                override fun run() {
                    if (!button.isPressed || !button.isEnabled) return
                    step(animate = false)
                    button.postDelayed(this, HOLD_STEP_MS)
                }
            }
            again.run()
            true
        }
    }

    /** What the camera's moves change: how far the next point is, and what Apply would do. */
    fun renderReadout() {
        val d = session.drawing
        val spot = session.spot
        val aim = session.aim
        apply.isEnabled = !saving && session.canApply
        fun point(text: Int, meters: Double) = res.getString(text, session.focused + 1, d.points.size, PanelFormat.distance(res, meters))
        readout.text = when {
            session.mode == DrawMode.VIEW ->
                res.getQuantityString(R.plurals.draw_viewing, d.points.size, d.points.size, PanelFormat.distance(res, d.meters))
            session.mode == DrawMode.ADD -> {
                val at = host.aimed()
                val last = d.points.lastOrNull()
                if (last == null || at == null) res.getString(R.string.draw_readout_start)
                else res.getString(R.string.draw_readout_next, PanelFormat.distance(res, d.meters), PanelFormat.distance(res, Drawing.meters(last, at)))
            }
            session.tool == EditTool.INSERT ->
                if (spot == null) res.getString(R.string.draw_insert_hint) else res.getString(R.string.draw_inserting, spot.leg + 1, spot.leg + 2)
            session.tool == EditTool.DELETE -> point(R.string.draw_readout_point, d.metersTo(session.focused))
            aim == null -> point(R.string.draw_move_hint, d.metersTo(session.focused))
            else -> point(R.string.draw_moving, Drawing.meters(d.points[session.focused], aim))
        }
    }

    private fun render() {
        rendering = true
        val points = session.points
        val adds = showsTools && session.mode == DrawMode.ADD
        top.isVisible = showsTools
        readout.isVisible = showsTools
        cancel.isEnabled = !saving
        save.isEnabled = !saving
        save.setText(if (saving) R.string.edit_saving else R.string.edit_save)
        undo.isEnabled = session.canUndo && !saving
        redo.isEnabled = session.canRedo && !saving
        reverse.isEnabled = session.canReverse && !saving
        clear.isEnabled = session.canClear && !saving
        // They change the route, which View only shows.
        steps.isVisible = session.mode != DrawMode.VIEW
        modes.check(MODES.getValue(session.mode))
        viewing.isEnabled = session.canView
        whole.isVisible = showsTools && session.mode == DrawMode.VIEW
        editing.isEnabled = session.canEdit
        joinGroup.isVisible = adds
        joinGroup.check(JOINS.getValue(session.joining.kind))
        add.isVisible = adds
        add.setText(if (points.isEmpty()) R.string.draw_start_here else R.string.draw_add_point)
        add.isEnabled = !saving
        editRows.isVisible = showsTools && session.mode == DrawMode.EDIT
        tools.check(TOOLS.getValue(session.tool))
        insert.isEnabled = session.canInsert
        // A new point sits between two, and so does the knob.
        val inserts = session.tool == EditTool.INSERT
        slider.valueFrom = 1f
        slider.valueTo = maxOf(2, points.size).toFloat()
        slider.isEnabled = points.size > 1
        slider.value = (session.focused + if (inserts && session.spot != null) 1.5f else 1f).coerceIn(1f, slider.valueTo)
        stepBack.isEnabled = session.focused > 0
        stepForward.isEnabled = session.focused < if (inserts) session.drawing.legs.lastIndex else points.lastIndex
        renderReadout()
        renderNote()
        nameLayout.isEnabled = !saving
        typeLayout.isEnabled = !saving
        dateLayout.isEnabled = !saving
        typeField.setText(TrackTypes.label(form.trackType))
        dateField.setText(if (form.date.isEmpty()) "" else DatesSheet.short(form.date, today()))
        rendering = false
        host.draw(session)
    }

    /** A path being looked for, or why some parts are straight. */
    private fun renderNote() {
        val miss = session.drawing.miss
        val finding = session.drawing.asks.isNotEmpty()
        noteRow.isVisible = (finding || miss != null) && showsTools
        retry.isVisible = !finding && miss?.transient == true
        retry.isEnabled = !saving
        note.text = when {
            finding -> res.getString(R.string.draw_finding)
            miss == null -> ""
            else -> res.getString(
                when (miss) {
                    Miss.NO_PATH -> R.string.draw_miss_no_path
                    Miss.TOO_LONG -> R.string.draw_miss_too_long
                    Miss.UNAVAILABLE -> R.string.draw_miss_unavailable
                    Miss.LIMITED -> R.string.draw_miss_limited
                },
            )
        }
    }

    private fun showError(text: String?) {
        error.text = text
        error.isVisible = text != null
    }

    /** [over] replaces a plan saved elsewhere since it was opened. */
    private fun save(over: Boolean) {
        if (saving) return
        if (session.carries) return showError(res.getString(R.string.draw_needs_apply))
        val block = DrawSaving.block(kind, session.drawing, form, today())
        if (block != null) {
            if (block.inFields) {
                fold.set(false)
                scroll.scrollTo(0, 0)
            }
            return showError(res.getString(message(block)))
        }
        val was = saved
        if (was != null) {
            val change = DrawSaving.change(was, session.drawing, form, over) ?: return close()
            busy(true)
            HoldMyTrackApi.updatePlan(was.id, change) { result -> host.deliver { updated(was, result) } }
            return
        }
        if (kind == DrawKind.PLAN) return createPlan()
        busy(true)
        val track = DrawSaving.track(session.drawing, form)
        val by = account()
        HoldMyTrackApi.createDrawnTrack(track) { result ->
            if (result.isSuccess && by == account()) {
                savedNew(DrawKind.TRACK)
                FileImports.followDrawn(context, track.externalId)
            }
            host.deliver {
                result.onSuccess {
                    savedNew(DrawKind.TRACK)
                    Notifications.say(res.getString(R.string.draw_track_sent))
                    done()
                }.onFailure { failed(it, R.string.edit_save_failed) }
            }
        }
    }

    /** The draft goes as the answer lands, since the screen may be gone for good, and again on the
     *  editor that takes the answer: one restored meanwhile has kept it anew. */
    private fun savedNew(kind: DrawKind) = DraftStore.write(context, account(), kind, null)

    // What an answer runs may be on another window than the one that asked (Host.deliver).

    private fun updated(was: PlanWithDrawingJson, result: Result<Plan>) {
        when ((result.exceptionOrNull() as? ApiException)?.code) {
            412 -> HoldMyTrackApi.planDrawing(was.id) { read -> host.deliver { turnedAway(read.getOrNull()) } }
            // Deleted meanwhile: made anew, so what was drawn isn't lost.
            404 -> {
                host.onPlanGone(was.id)
                createPlan()
            }
            else -> planAnswered(result)
        }
    }

    /** Saved after the version this was made from: by a try of this very save whose answer was lost, or elsewhere. */
    private fun turnedAway(now: PlanWithDrawingJson?) {
        if (now != null && DrawSaving.landed(now, session.drawing, form)) return planAnswered(Result.success(now.toPlan()))
        busy(false)
        askOver()
    }

    private fun createPlan() {
        busy(true)
        val new = saved == null
        val by = account()
        HoldMyTrackApi.createPlan(DrawSaving.plan(session.drawing, form)) { result ->
            if (new && result.isSuccess && by == account()) savedNew(DrawKind.PLAN)
            host.deliver { planAnswered(result) }
        }
    }

    private fun planAnswered(result: Result<Plan>) {
        result.onSuccess { plan ->
            if (saved == null) savedNew(DrawKind.PLAN)
            done()
            host.onPlanSaved(plan)
        }.onFailure { failed(it, R.string.plan_save_failed) }
    }

    private fun done() {
        saving = false
        close()
    }

    private fun failed(failure: Throwable, fallback: Int) {
        busy(false)
        showError(FailureText.of(failure, res.getString(fallback), res.getString(R.string.network_error)))
    }

    private fun busy(on: Boolean) {
        saving = on
        if (on) hideKeyboard()
        render()
    }

    private fun askOver() {
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.draw_changed_title)
            .setMessage(R.string.draw_changed)
            .setPositiveButton(R.string.draw_save_as_new) { _, _ -> createPlan() }
            .setNeutralButton(R.string.edit_cancel, null)
            .setNegativeButton(R.string.draw_save_over) { _, _ -> save(over = true) }
            .show()
    }

    private fun message(block: SaveBlock): Int = when (block) {
        SaveBlock.NEEDS_LINE -> R.string.draw_needs_line
        SaveBlock.NEEDS_NAME -> R.string.draw_needs_name
        SaveBlock.NEEDS_DATE -> R.string.draw_needs_date
        SaveBlock.DATE_RANGE -> R.string.draw_date_range
        SaveBlock.FINDING_PATHS -> R.string.draw_save_finding
    }

    private fun hideKeyboard() {
        nameField.clearFocus()
        context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(card.windowToken, 0)
    }

    private companion object {
        /** How far from a path a point still means it, on screen: the web's SNAP_PX. */
        const val SNAP_DP = 24
        const val HOLD_STEP_MS = 90L
        /** How near a point the dot still counts as on it. */
        const val ON_POINT_DP = 3
        val JOINS = mapOf(
            PathKind.TRAILS to R.id.draw_join_trails, PathKind.BIKE to R.id.draw_join_bike,
            PathKind.ROADS to R.id.draw_join_roads, null to R.id.draw_join_straight,
        )
        val MODES = mapOf(DrawMode.VIEW to R.id.draw_mode_view, DrawMode.ADD to R.id.draw_mode_add, DrawMode.EDIT to R.id.draw_mode_edit)
        val TOOLS = mapOf(EditTool.INSERT to R.id.draw_insert, EditTool.MOVE to R.id.draw_move, EditTool.DELETE to R.id.draw_delete)
    }
}
