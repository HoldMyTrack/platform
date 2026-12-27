package dev.holdmytrack.android.panel

import android.annotation.SuppressLint
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import dev.holdmytrack.android.R
import dev.holdmytrack.android.net.Plan
import dev.holdmytrack.android.plans.PlanShare

/** A plan's Open in… (`sheet_open_plan`): the way to its start, what can follow its route, and what finds its own. */
object OpenPlanSheet {
    @SuppressLint("InflateParams") // A dialog's content has no parent to inflate against.
    fun show(context: Context, plan: Plan, share: PlanShare): BottomSheetDialog {
        val dialog = BottomSheetDialog(context)
        val content = LayoutInflater.from(context).inflate(R.layout.sheet_open_plan, null)
        content.findViewById<TextView>(R.id.open_plan_title).text = context.getString(R.string.plan_open_title, plan.name)
        fun row(id: Int, action: () -> Unit) = content.findViewById<View>(id).setOnClickListener {
            dialog.dismiss()
            action()
        }
        row(R.id.open_plan_start_google) { share.googleMapsToStart(plan) }
        row(R.id.open_plan_gpx) { share.gpx(plan) }
        row(R.id.open_plan_google) { share.googleMaps(plan) }
        row(R.id.open_plan_cancel) { }
        dialog.setContentView(content)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
        return dialog
    }
}
