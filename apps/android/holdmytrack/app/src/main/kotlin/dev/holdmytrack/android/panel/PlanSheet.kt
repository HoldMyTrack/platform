package dev.holdmytrack.android.panel

import android.annotation.SuppressLint
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dev.holdmytrack.android.R
import dev.holdmytrack.android.net.FailureText
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.Plan
import dev.holdmytrack.android.plans.PlanRules
import dev.holdmytrack.android.recording.TrackTypePicker
import dev.holdmytrack.android.recording.TypeCount

/** Edit plan, as a [FormSheet] over `sheet_plan`: its name and its type. Its route changes on the
 *  web alone. Save writes only what changed ([PlanRules.edit]), and a refusal stays on screen with
 *  the fields as they are. */
object PlanSheet {
    @SuppressLint("InflateParams") // FormSheet adds the content to its own body.
    fun edit(context: Context, plan: Plan, onSaved: (Plan) -> Unit): FormSheet {
        val content = LayoutInflater.from(context).inflate(R.layout.sheet_plan, null)
        val name: TextInputEditText = content.findViewById(R.id.plan_sheet_name)
        val typeLayout: TextInputLayout = content.findViewById(R.id.plan_sheet_type_layout)
        val type: TextInputEditText = content.findViewById(R.id.plan_sheet_type)
        val error: TextView = content.findViewById(R.id.plan_sheet_error)
        var picked = plan.trackType
        var known = emptyList<TypeCount>()
        var picker: TrackTypePicker.Handle? = null
        var saving = false
        name.setText(plan.name)
        type.setText(TrackTypes.label(picked))
        lateinit var sheet: FormSheet
        fun edited() = PlanRules.edit(plan.name, plan.trackType, name.text?.toString().orEmpty(), picked)
        fun render() {
            sheet.setAction(context.getString(if (saving) R.string.edit_saving else R.string.edit_save), !saving && edited() != null)
            sheet.setBusy(saving)
            name.isEnabled = !saving
            typeLayout.isEnabled = !saving
        }
        fun save() {
            val edit = edited()
            if (saving || edit == null) return
            if (edit.isEmpty) return sheet.dismiss()
            saving = true
            error.visibility = View.GONE
            render()
            HoldMyTrackApi.updatePlan(plan.id, edit.name, edit.trackType) { result ->
                saving = false
                result.onSuccess {
                    sheet.dismiss()
                    onSaved(it)
                }.onFailure { failure ->
                    render()
                    error.text = FailureText.of(failure, context.getString(R.string.plan_save_failed), context.getString(R.string.network_error))
                    error.visibility = View.VISIBLE
                }
            }
        }
        fun pickType() {
            if (saving) return
            picker = TrackTypePicker.show(context, picked, known) {
                picked = it
                type.setText(TrackTypes.label(it))
                render()
            }
        }
        sheet = FormSheet(context, context.getString(R.string.plan_edit), content, ::save)
        HoldMyTrackApi.accountTypeCounts { result ->
            result.onSuccess { counts ->
                known = counts.map { (type, count) -> TypeCount(type, count) }
                picker?.update(known)
            }
        }
        type.setOnClickListener { pickType() }
        typeLayout.setEndIconOnClickListener { pickType() }
        name.doAfterTextChanged { render() }
        name.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            save()
            true
        }
        render()
        sheet.show()
        return sheet
    }
}
