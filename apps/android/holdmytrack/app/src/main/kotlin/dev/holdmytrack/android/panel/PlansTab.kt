package dev.holdmytrack.android.panel

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.holdmytrack.android.R
import dev.holdmytrack.android.net.FailureText
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.Plan
import dev.holdmytrack.android.net.Session
import dev.holdmytrack.android.plans.PlanShare
import dev.holdmytrack.android.plans.PlansController
import dev.holdmytrack.android.ui.LargeText

/**
 * The Plans tab (`apps/docs/SPEC.md` FR-2.15), opened from You: every plan of the account, a row
 * each, with its actions on it: Pin or Unpin, Open in…, Edit and Delete.
 * [PlansController] has the plans and draws them; this lists them and turns taps into its changes.
 */
class PlansTab(
    sheet: View,
    private val plans: PlansController,
    private val share: PlanShare,
    /** A row was tapped: the map frames the plan. */
    private val onFocus: (Plan) -> Unit,
    /** New plan, and a row's Edit: the drawing editor. */
    onNew: () -> Unit,
    private val onEdit: (Plan) -> Unit,
) {
    private val context = sheet.context
    private val res = context.resources
    private val summary: TextView = sheet.findViewById(R.id.plans_summary)
    private val newPlan: View = sheet.findViewById(R.id.plans_new)
    private val note: TextView = sheet.findViewById(R.id.plans_note)
    private val list: RecyclerView = sheet.findViewById(R.id.plans_list)
    private val adapter = Rows()
    private var showing = false

    /** Closes the sheet or dialog open over the tab, if any. */
    private var dismissOpen: () -> Unit = {}

    /** Held here: [TrackTypes] keeps its listeners weakly. */
    private val onTypes: () -> Unit = { list.post { render() } }

    init {
        TrackTypes.addListener(onTypes)
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = adapter
        list.itemAnimator = null
        newPlan.setOnClickListener { onNew() }
    }

    /** The tab came to the front: the plans are read again, since the web may have changed them. */
    fun start() {
        showing = true
        plans.refresh()
        render()
        plans.focusedId?.let(::scrollTo)
    }

    fun stop() {
        showing = false
        dismissDialogs()
        render()
    }

    fun dismissDialogs() {
        dismissOpen()
        dismissOpen = {}
    }

    fun render() {
        val all = plans.plans
        val any = !all.isNullOrEmpty()
        summary.text = if (any) {
            res.getString(R.string.plans_summary, res.getQuantityString(R.plurals.plans_count, all!!.size, all.size), PanelFormat.totalDistance(res, all.sumOf { it.distanceMeters }))
        } else {
            res.getString(R.string.plans_title)
        }
        newPlan.isVisible = !Session.isDemo
        note.isVisible = !any
        note.text = plans.error ?: res.getString(if (all == null) R.string.panel_loading else R.string.plans_empty)
        note.setTextColor(context.getColor(if (plans.error != null) R.color.hmt_danger else R.color.panel_ink_50))
        adapter.submitList(all.orEmpty().map { Row(it.id, it.name, TrackTypes.kind(it.trackType), TrackTypes.label(it.trackType), it.distanceMeters, focused = it.id == plans.focusedId, pinned = it.id == plans.pinnedId) })
    }

    /** [id]'s row in view: a plan focused by its line may be out of it. */
    fun scrollTo(id: String) {
        val at = plans.plans.orEmpty().indexOfFirst { it.id == id }
        if (at >= 0) list.post { list.scrollToPosition(at) }
    }

    private fun confirmDelete(plan: Plan) {
        val dialog = MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_HoldMyTrack_Dialog_Destructive)
            .setTitle(R.string.plan_delete_title)
            .setMessage(res.getString(R.string.plan_delete_confirm, plan.name))
            .setPositiveButton(R.string.panel_delete_confirm, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            // Set here, so a tap keeps the dialog up while the delete runs.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { deletePlan(dialog, plan) }
        }
        dismissOpen = dialog::dismiss
        dialog.show()
    }

    private fun deletePlan(dialog: AlertDialog, plan: Plan) {
        val buttons = listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE).map(dialog::getButton)
        fun busy(on: Boolean) {
            dialog.setCancelable(!on)
            buttons.forEach { it.isEnabled = !on }
            buttons[0].setText(if (on) R.string.panel_deleting else R.string.panel_delete_confirm)
        }
        busy(true)
        HoldMyTrackApi.deletePlan(plan.id) { result ->
            result.onSuccess {
                dialog.dismiss()
                plans.deleted(plan.id)
            }.onFailure {
                busy(false)
                dialog.setMessage(res.getString(R.string.plan_delete_failed, FailureText.of(it, res.getString(R.string.something_went_wrong), res.getString(R.string.network_error))))
            }
        }
    }

    /** One row as drawn, so a diff rebinds only what changed. */
    private data class Row(val id: String, val name: String, val kind: TrackKind, val type: String, val meters: Double, val focused: Boolean, val pinned: Boolean)

    private class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.plan_type_icon)
        val name: TextView = view.findViewById(R.id.plan_name)
        val meta: TextView = view.findViewById(R.id.plan_meta)
        val pinned: TextView = view.findViewById<TextView>(R.id.plan_pinned).also { LargeText.scaleFully(it, R.dimen.hmt_text_2xs) }
        val pin: ImageButton = view.findViewById(R.id.plan_pin)
        val open: ImageButton = view.findViewById(R.id.plan_open)
        val edit: ImageButton = view.findViewById(R.id.plan_edit)
        val delete: ImageButton = view.findViewById(R.id.plan_delete)
    }

    private inner class Rows : ListAdapter<Row, Holder>(
        object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(old: Row, new: Row) = old.id == new.id
            override fun areContentsTheSame(old: Row, new: Row) = old == new
        },
    ) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_plan_row, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = getItem(position)
            holder.itemView.isSelected = row.focused
            holder.icon.setImageResource(kindIcon(row.kind))
            holder.name.text = row.name
            holder.meta.text = res.getString(R.string.plan_meta, row.type, PanelFormat.distance(res, row.meters))
            holder.pinned.isVisible = row.pinned
            holder.itemView.setOnClickListener { plans.plan(row.id)?.let(onFocus) }
            holder.pin.setImageResource(if (row.pinned) R.drawable.ic_pin_off else R.drawable.ic_pin)
            action(holder.pin, if (row.pinned) R.string.plan_unpin_target else R.string.plan_pin_target, row) { plans.togglePin(it.id) }
            action(holder.open, R.string.plan_open_target, row) { plan -> OpenPlanSheet.show(context, plan, share).let { dismissOpen = it::dismiss } }
            action(holder.edit, R.string.plan_edit_target, row) { onEdit(it) }
            action(holder.delete, R.string.plan_delete_target, row, ::confirmDelete)
            // The demo account sees both, disabled, saying why, as on a Trip's folder.
            if (Session.isDemo) {
                off(holder.edit, R.string.plan_demo_edit, row)
                off(holder.delete, R.string.plan_demo_delete, row)
            }
        }

        private fun off(button: ImageButton, reason: Int, row: Row) {
            button.isEnabled = false
            val text = res.getString(reason)
            button.contentDescription = "$text: ${row.name}"
            TooltipCompat.setTooltipText(button, text)
        }

        private fun action(button: ImageButton, label: Int, row: Row, run: (Plan) -> Unit) {
            // The row's setSelected reaches every child; TalkBack would call the actions "selected".
            button.isSelected = false
            button.isEnabled = true
            button.contentDescription = res.getString(label, row.name)
            TooltipCompat.setTooltipText(button, button.contentDescription)
            button.setOnClickListener { plans.plan(row.id)?.let(run) }
        }
    }
}
