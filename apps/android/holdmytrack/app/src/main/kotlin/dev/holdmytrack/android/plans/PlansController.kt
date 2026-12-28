package dev.holdmytrack.android.plans

import android.content.Context
import android.graphics.RectF
import android.os.Bundle
import dev.holdmytrack.android.net.FailureText
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.Plan
import dev.holdmytrack.android.net.Session
import dev.holdmytrack.android.R
import dev.holdmytrack.android.panel.PanelTab
import dev.holdmytrack.android.panel.TrackTypes
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

/**
 * The account's plans, which is Focused and which pinned, and what the map draws of them on the tab
 * showing ([PlanRules.shown]). They come from [PlanStore] at first, so they show without signal, and
 * then from the server, whose answer is kept in turn. `panel/PlansTab` lists them.
 */
class PlansController(
    private val context: () -> Context?,
    /** The style, whether or not the session has let the account's tiles on it: plans need none. */
    private val style: () -> Style?,
    private val tab: () -> PanelTab,
    /** Something the tab shows changed. */
    private val onChanged: () -> Unit,
) {
    /** Null until they were read from the phone or the server. */
    var plans: List<Plan>? = null
        private set
    var focusedId: String? = null
        private set
    var pinnedId: String? = null
        private set

    /** The plan open in the editor, which draws its line itself. */
    var editingId: String? = null
        set(value) {
            field = value
            draw()
        }

    /** Why there's nothing to list; a failed read over kept plans leaves them as they are. */
    var error: String? = null
        private set

    /** The newest read: an older one, or one a save or delete overtook, is dropped. */
    private var asked = 0
    private val account = Session.email

    fun plan(id: String): Plan? = plans?.firstOrNull { it.id == id }

    /** Reads what's kept, with the focus a recreation carried. */
    fun restore(saved: Bundle?) {
        focusedId = saved?.getString(STATE_FOCUSED)
        PlanStore.read(context() ?: return, account) { kept ->
            // The server's answer, if it was quicker, is newer.
            if (kept == null || plans != null) return@read
            plans = kept.plans
            pinnedId = kept.pinned
            describeTypes()
            changed()
            // One pinned is on the map before Plans opens: it may have changed or gone since.
            if (pinnedId != null) refresh()
        }
    }

    fun save(out: Bundle) = out.putString(STATE_FOCUSED, focusedId)

    fun refresh() {
        val ask = ++asked
        HoldMyTrackApi.plans { result ->
            if (ask != asked || !current()) return@plans
            val res = context()?.resources ?: return@plans
            result.onSuccess { read ->
                // A pin on the phone the server beat to it is still to be read.
                if (plans == null) return@plans keepPinThenApply(read)
                apply(read)
            }.onFailure {
                error = FailureText.of(it, res.getString(R.string.something_went_wrong), res.getString(R.string.network_error)).takeIf { plans.isNullOrEmpty() }
                onChanged()
            }
        }
    }

    private fun keepPinThenApply(read: List<Plan>) {
        PlanStore.read(context() ?: return, account) { kept ->
            if (!current()) return@read
            if (pinnedId == null) pinnedId = kept?.pinned
            apply(read)
        }
    }

    private fun apply(read: List<Plan>) {
        plans = read
        error = null
        val marks = PlanRules.afterRead(read.map { it.id }, PlanRules.Marks(focusedId, pinnedId))
        focusedId = marks.focused
        pinnedId = marks.pinned
        describeTypes()
        keep()
        changed()
    }

    /** Whether the account these are of is still the one signed in. */
    private fun current() = Session.isSignedIn && Session.email == account

    fun focus(id: String?) {
        if (focusedId == id) return
        focusedId = id
        changed()
    }

    /** Pins [id] in place of any other, or unpins it. */
    fun togglePin(id: String) {
        pinnedId = id.takeIf { it != pinnedId }
        keep()
        changed()
    }

    fun saved(plan: Plan) {
        // Never read: the account may have others, which a list of this one would hide.
        if (plans == null) return refresh()
        asked++
        plans = PlanRules.withSaved(plans.orEmpty(), plan)
        describeTypes()
        keep()
        changed()
    }

    fun deleted(id: String) {
        // Never read, as in [saved].
        if (plans == null) return refresh()
        asked++
        apply(plans.orEmpty().filter { it.id != id })
    }

    /** A plan's type may be one no track list has described: its label, icon and travel mode are the server's. */
    private fun describeTypes() = TrackTypes.refresh(plans.orEmpty().map { it.trackType })

    private fun keep() {
        if (current()) context()?.let { PlanStore.write(it, account, PlanStore.Kept(plans.orEmpty(), pinnedId)) }
    }

    private fun changed() {
        draw()
        onChanged()
    }

    /** What the tab showing draws, onto a new style too. */
    fun draw() {
        val loaded = style() ?: return
        val all = plans.orEmpty()
        val shown = PlanRules.shown(tab(), all.map { it.id }, pinnedId).toSet()
        PlansOverlay.set(loaded, all.filter { it.id in shown && it.id != editingId }, focusedId.takeIf { tab() == PanelTab.PLANS })
    }

    /** The plan a tap with [track] under it focuses, if any ([PlanRules.tapped]). */
    fun tapped(instance: MapLibreMap, box: RectF, track: String?): String? =
        PlanRules.tapped(tab(), track, PlansOverlay.idIn(instance, box))

    private companion object {
        const val STATE_FOCUSED = "plans_focused"
    }
}
