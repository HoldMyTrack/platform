package dev.holdmytrack.android.draw

import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.PopupMenu
import android.widget.TextView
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
import dev.holdmytrack.android.net.ApiException
import dev.holdmytrack.android.net.FailureText
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.Plan
import dev.holdmytrack.android.net.PlanWithDrawingJson
import dev.holdmytrack.android.net.Session
import dev.holdmytrack.android.panel.PanelFormat
import dev.holdmytrack.android.panel.TrackTypes
import dev.holdmytrack.android.recording.TrackTypePicker
import dev.holdmytrack.android.recording.TypeCount

/**
 * The drawing editor's sheet: a plan or a drawn track, new, or a saved plan (root `docs/SPEC.md`
 * FR-3.9, FR-18.2). It holds the [DrawSession] and the Details form and sends them; [Host] has the
 * map under it. A new drawing is kept as a [Draft] at every change, so Cancel asks nothing.
 */
internal class DrawWindow(private val card: View, private val host: Host) {

    /** The map under the sheet. */
    interface Host {
        /** The place under the dot, or null before the map is ready. */
        fun aimed(): Place?

        /** Brings [place] under the dot, near enough to tell it from its [neighbours]. */
        fun show(place: Place, neighbours: List<Place>, animate: Boolean)

        /** The session changed: the route and the dot are drawn again. */
        fun draw(session: DrawSession)
        fun metersPerDp(): Double
        fun pickDate(current: String, onPick: (String) -> Unit)
        fun onClosed()
        fun onPlanSaved(plan: Plan)
        fun onTrackSent(externalId: String)
    }

    private enum class Tab { ROUTE, DETAILS }

    private val context = card.context
    private val res = context.resources
    private fun <T : View> find(id: Int): T = card.findViewById(id)

    private val title: TextView = find(R.id.draw_title)
    private val cancel: Button = find(R.id.draw_cancel)
    private val save: Button = find(R.id.draw_save)
    private val tabs: View = find(R.id.draw_tabs)
    private val tabRoute: TextView = find(R.id.draw_tab_route)
    private val tabDetails: TextView = find(R.id.draw_tab_details)
    private val routePanel: View = find(R.id.draw_route_panel)
    private val placingPanel: View = find(R.id.draw_placing_panel)
    private val detailsPanel: View = find(R.id.draw_details_panel)
    private val modes: MaterialButtonToggleGroup = find(R.id.draw_mode)
    private val modePoint: Button = find(R.id.draw_mode_point)
    private val undo: Button = find(R.id.draw_undo)
    private val redo: Button = find(R.id.draw_redo)
    private val readout: TextView = find(R.id.draw_readout)
    private val noteRow: View = find(R.id.draw_note_row)
    private val note: TextView = find(R.id.draw_note)
    private val retry: Button = find(R.id.draw_retry)
    private val addRow: View = find(R.id.draw_add_row)
    private val joining: Button = find(R.id.draw_joining)
    private val add: Button = find(R.id.draw_add)
    private val pointPanel: View = find(R.id.draw_point_panel)
    private val slider: Slider = find(R.id.draw_slider)
    private val stepBack: Button = find(R.id.draw_step_back)
    private val stepForward: Button = find(R.id.draw_step_forward)
    private val placingText: TextView = find(R.id.draw_placing_text)
    private val nameField: TextInputEditText = find(R.id.draw_name)
    private val nameLayout: TextInputLayout = find(R.id.draw_name_layout)
    private val typeField: TextInputEditText = find(R.id.draw_type)
    private val typeLayout: TextInputLayout = find(R.id.draw_type_layout)
    private val dateField: TextInputEditText = find(R.id.draw_date)
    private val dateLayout: TextInputLayout = find(R.id.draw_date_layout)
    private val about: TextView = find(R.id.draw_about)
    private val error: TextView = find(R.id.draw_error)

    private var kind = DrawKind.PLAN

    /** The saved plan this changes, or null for a new drawing. */
    private var saved: PlanWithDrawingJson? = null
    private var form = DrawForm()
    private var tab = Tab.ROUTE
    private var saving = false
    private var known: List<TypeCount> = emptyList()
    private var picker: TrackTypePicker.Handle? = null

    /** Fields and slider being filled from the state, whose listeners stay quiet. */
    private var rendering = false

    var session = DrawSession()
        private set

    private val paths = LegPaths(snapMeters = { host.metersPerDp() * SNAP_DP }) { change(session) }

    val isOpen: Boolean get() = card.isVisible

    /** Whether the Route tab has the map: the dot shows and taps work. */
    val showingRoute: Boolean get() = isOpen && tab == Tab.ROUTE

    init {
        cancel.setOnClickListener { back() }
        save.setOnClickListener { save(over = false) }
        tabRoute.setOnClickListener { showTab(Tab.ROUTE) }
        tabDetails.setOnClickListener { showTab(Tab.DETAILS) }
        modes.addOnButtonCheckedListener { _, id, checked ->
            if (!checked || rendering) return@addOnButtonCheckedListener
            change(session.withMode(if (id == R.id.draw_mode_point) DrawMode.POINT else DrawMode.ADD))
            showFocused()
        }
        undo.setOnClickListener { change(session.undo()); showFocused() }
        redo.setOnClickListener { change(session.redo()); showFocused() }
        joining.setOnClickListener { pickJoining() }
        add.setOnClickListener {
            val at = host.aimed() ?: return@setOnClickListener
            paths.placed(at)
            tick(it)
            change(session.add(at))
        }
        retry.setOnClickListener {
            paths.retry()
            change(session.retry())
        }
        slider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || rendering) return@addOnChangeListener
            change(session.focus(value.toInt() - 1))
            showFocused(animate = false)
        }
        slider.setLabelFormatter { it.toInt().toString() }
        stepOnHold(stepBack, -1)
        stepOnHold(stepForward, 1)
        find<View>(R.id.draw_move).setOnClickListener {
            change(session.place(Placing.MOVE))
            showFocused()
        }
        find<View>(R.id.draw_insert).setOnClickListener {
            val between = session.drawing.halfway(session.focused)
            change(session.place(Placing.INSERT))
            if (between != null) host.show(between, listOfNotNull(focusedPlace()), animate = true)
        }
        find<View>(R.id.draw_delete).setOnClickListener {
            tick(it)
            change(session.delete())
            showFocused()
        }
        find<View>(R.id.draw_placing_cancel).setOnClickListener { stopPlacing() }
        find<View>(R.id.draw_place_here).setOnClickListener {
            val at = host.aimed() ?: return@setOnClickListener
            paths.placed(at)
            tick(it)
            change(session.placeAt(at))
        }
        nameField.doAfterTextChanged { edited { copy(name = it?.toString().orEmpty()) } }
        nameField.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) hideKeyboard()
            action == EditorInfo.IME_ACTION_DONE
        }
        typeField.setOnClickListener { pickType() }
        typeLayout.setEndIconOnClickListener { pickType() }
        dateField.setOnClickListener { pickDate() }
        dateLayout.setEndIconOnClickListener { pickDate() }
    }

    private fun tick(view: View) = view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)

    /** A new drawing of [kind], or [draft] carried on with, on Route. */
    fun openNew(kind: DrawKind, draft: Draft?) {
        this.kind = kind
        saved = null
        begin(
            DrawSession(draft?.drawing?.retried() ?: Drawing(), joining = draft?.joining ?: Joining()),
            draft?.form ?: DrawForm(date = if (kind == DrawKind.TRACK) today() else ""),
            Tab.ROUTE,
        )
    }

    /** [plan] with its drawing, on Details: its name is changed more often than its route. */
    fun openPlan(plan: PlanWithDrawingJson) {
        kind = DrawKind.PLAN
        saved = plan
        begin(DrawSession(DrawSaving.drawing(plan), mode = DrawMode.POINT), DrawForm(plan.name, plan.trackType), Tab.DETAILS)
    }

    /** What [restore] opens again; null while closed, or while a save's answer is on its way. */
    fun state(under: Place?): DrawState? =
        if (isOpen && !saving) DrawState(kind, saved, session, form, tab == Tab.ROUTE, under) else null

    fun restore(state: DrawState) {
        kind = state.kind
        saved = state.saved
        begin(state.session, state.form, if (state.onRoute) Tab.ROUTE else Tab.DETAILS)
        if (state.session.aims) state.under?.let { host.show(it, emptyList(), animate = true) } else showFocused()
    }

    private fun begin(session: DrawSession, form: DrawForm, tab: Tab) {
        paths.clear()
        this.form = form
        this.tab = tab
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
        // Points an answer moved onto a path keep how far off they may be.
        paths.want(session.drawing.asks)
        if (session.drawing != before.drawing) {
            showError(null)
            keep()
        }
        render()
    }

    private fun edited(change: DrawForm.() -> DrawForm) {
        if (rendering) return
        form = form.change()
        showError(null)
        keep()
        render()
    }

    private fun account() = Session.email

    private fun keep() {
        if (saved != null) return
        DraftStore.write(context, account(), kind, if (session.points.isEmpty()) null else Draft(session.drawing, form, session.joining))
    }

    private fun showTab(next: Tab) {
        if (saving || next == tab) return
        tab = next
        hideKeyboard()
        render()
        showFocused()
    }

    private fun focusedPlace() = session.points.getOrNull(session.focused)

    /** In Point the focused point goes under the dot; in Add the dot stays where the person left it. */
    private fun showFocused(animate: Boolean = true) {
        if (tab != Tab.ROUTE || session.mode != DrawMode.POINT) return
        val at = focusedPlace() ?: return
        host.show(at, listOfNotNull(session.points.getOrNull(session.focused - 1), session.points.getOrNull(session.focused + 1)), animate)
    }

    /** A tap on the map: in Point it focuses the point nearest it, otherwise it brings the place
     *  under the dot. */
    fun tapped(at: Place) {
        if (!showingRoute || saving) return
        if (session.aims) return host.show(at, emptyList(), animate = true)
        session.drawing.nearest(at)?.let { change(session.focus(it)) }
        showFocused()
    }

    private fun stopPlacing() {
        change(session.cancelPlacing())
        showFocused()
    }

    /** Back and Cancel: out of placing first, then closed. A new drawing stays as a draft; changes to
     *  a saved plan are asked about. */
    fun back() {
        if (saving) return
        if (session.placing != null) return stopPlacing()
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

    fun close() {
        if (!isOpen) return
        hideKeyboard()
        paths.clear()
        card.isVisible = false
        host.onClosed()
    }

    private fun say(text: Int) = android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()

    private fun pickJoining() {
        val menu = PopupMenu(context, joining)
        for ((i, choice) in CHOICES.withIndex()) {
            menu.menu.add(0, i, i, label(choice)).isChecked = choice == session.joining
        }
        menu.menu.setGroupCheckable(0, true, true)
        menu.setOnMenuItemClickListener { item ->
            change(session.copy(joining = CHOICES[item.itemId]))
            keep()
            true
        }
        menu.show()
    }

    private fun label(joining: Joining): Int = when (joining.kind) {
        PathKind.TRAILS -> R.string.draw_joining_trails
        PathKind.BIKE -> R.string.draw_joining_bike
        PathKind.ROADS -> R.string.draw_joining_roads
        null -> R.string.draw_joining_straight
    }

    private fun pickType() {
        if (saving) return
        picker = TrackTypePicker.show(context, form.trackType, known) { picked -> edited { copy(trackType = picked) } }
    }

    private fun pickDate() {
        if (saving) return
        host.pickDate(form.date.ifEmpty { today() }) { day -> edited { copy(date = day) } }
    }

    private fun today() = DateFilter.today(Session.timezone)

    /** ‹ and ›: a tap moves one point, a hold goes on. */
    private fun stepOnHold(button: Button, by: Int) {
        fun step(animate: Boolean) {
            change(session.focus(session.focused + by))
            showFocused(animate)
        }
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

    /** What the camera's moves change: how far the next point is. */
    fun renderReadout() {
        val d = session.drawing
        val at = host.aimed()
        val last = d.points.lastOrNull()
        readout.text = when {
            session.mode == DrawMode.POINT ->
                res.getString(R.string.draw_readout_point, session.focused + 1, d.points.size, PanelFormat.distance(res, d.metersTo(session.focused)))
            last == null || at == null -> res.getString(R.string.draw_readout_start)
            else -> res.getString(R.string.draw_readout_next, PanelFormat.distance(res, d.meters), PanelFormat.distance(res, Drawing.meters(last, at)))
        }
    }

    private fun render() {
        rendering = true
        val placing = session.placing
        val points = session.points
        cancel.isEnabled = !saving
        save.isEnabled = !saving && placing == null
        save.setText(if (saving) R.string.edit_saving else R.string.edit_save)
        tabs.isVisible = placing == null
        for ((view, which) in listOf(tabRoute to Tab.ROUTE, tabDetails to Tab.DETAILS)) {
            view.isSelected = tab == which
            if (tab == which) view.setBackgroundResource(R.drawable.bg_panel_tab_selected) else view.background = null
            view.alpha = if (tab == which) 1f else UNSELECTED_ALPHA
        }
        routePanel.isVisible = tab == Tab.ROUTE && placing == null
        placingPanel.isVisible = tab == Tab.ROUTE && placing != null
        detailsPanel.isVisible = tab == Tab.DETAILS

        modes.check(if (session.mode == DrawMode.ADD) R.id.draw_mode_add else R.id.draw_mode_point)
        modePoint.isEnabled = points.isNotEmpty()
        undo.isEnabled = session.canUndo && !saving
        redo.isEnabled = session.canRedo && !saving
        addRow.isVisible = session.mode == DrawMode.ADD
        pointPanel.isVisible = session.mode == DrawMode.POINT
        joining.setText(label(session.joining))
        joining.contentDescription = res.getString(R.string.draw_joining, joining.text)
        add.setText(if (points.isEmpty()) R.string.draw_start_here else R.string.draw_add_point)
        add.isEnabled = !saving
        slider.isEnabled = points.size > 1
        slider.valueFrom = 1f
        slider.valueTo = maxOf(2, points.size).toFloat()
        slider.value = (session.focused + 1).toFloat().coerceIn(1f, slider.valueTo)
        stepBack.isEnabled = session.focused > 0
        stepForward.isEnabled = session.focused < points.lastIndex
        renderReadout()
        renderNote()
        placingText.text = when (placing) {
            Placing.MOVE -> res.getString(R.string.draw_moving, session.focused + 1)
            Placing.INSERT -> res.getString(R.string.draw_inserting, session.focused + 1)
            null -> ""
        }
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
        noteRow.isVisible = finding || miss != null
        retry.isVisible = !finding && miss?.transient == true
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
        val block = DrawSaving.block(kind, session.drawing, form, today())
        if (block != null) {
            showTab(if (block.inDetails) Tab.DETAILS else Tab.ROUTE)
            return showError(res.getString(message(block)))
        }
        val was = saved
        if (was != null) {
            val change = DrawSaving.change(was, session.drawing, form, over) ?: return close()
            busy(true)
            HoldMyTrackApi.updatePlan(was.id, change) { result ->
                when ((result.exceptionOrNull() as? ApiException)?.code) {
                    412 -> {
                        busy(false)
                        askOver()
                    }
                    // Deleted meanwhile: made anew, so what was drawn isn't lost.
                    404 -> createPlan()
                    else -> planAnswered(result)
                }
            }
            return
        }
        if (kind == DrawKind.PLAN) return createPlan()
        busy(true)
        val track = DrawSaving.track(session.drawing, form)
        HoldMyTrackApi.createDrawnTrack(track) { result ->
            result.onSuccess {
                DraftStore.write(context, account(), kind, null)
                say(R.string.draw_track_sent)
                done()
                host.onTrackSent(track.externalId)
            }.onFailure { failed(it, R.string.edit_save_failed) }
        }
    }

    private fun createPlan() {
        busy(true)
        HoldMyTrackApi.createPlan(DrawSaving.plan(session.drawing, form), ::planAnswered)
    }

    private fun planAnswered(result: Result<Plan>) {
        result.onSuccess { plan ->
            if (saved == null) DraftStore.write(context, account(), kind, null)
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
        const val UNSELECTED_ALPHA = 0.55f
        val CHOICES = PathKind.entries.map { Joining(it) } + Joining(null)
    }
}
