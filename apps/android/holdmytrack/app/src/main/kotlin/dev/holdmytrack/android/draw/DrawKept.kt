package dev.holdmytrack.android.draw

import androidx.lifecycle.ViewModel
import dev.holdmytrack.android.net.PlanWithDrawingJson
import dev.holdmytrack.android.panel.EditSection

/** What the open editor holds, whole: a [Draft] keeps only a new drawing, without its undo. */
internal data class DrawState(
    val kind: DrawKind,
    val saved: PlanWithDrawingJson?,
    val session: DrawSession,
    val form: DrawForm,
    /** The section open. */
    val section: EditSection?,
    /** The place under the dot. */
    val under: Place?,
    /** How far off a path its points may be ([LegPaths.snaps]). */
    val snaps: Map<Place, Double>,
    /** A save's answer is on its way. */
    val saving: Boolean,
) {
    /** With [day] picked, unless it's already being saved with another. */
    fun dated(day: String) = if (saving) this else copy(form = form.copy(date = day))
}

/** Carries the open editor over a rotation or a theme or language change, which rebuild the map, and
 *  hands it a save's answer that lands meanwhile. */
internal class DrawKept : ViewModel() {
    var state: DrawState? = null
    private var window: DrawWindow? = null
    private val late = mutableListOf<DrawWindow.() -> Unit>()

    /** [next] is on screen, with [state] open again: it takes what came before it. */
    fun attach(next: DrawWindow) {
        window = next
        val waiting = late.toList()
        late.clear()
        waiting.forEach { next.it() }
    }

    fun detach(old: DrawWindow) {
        if (window === old) window = null
    }

    fun deliver(answer: DrawWindow.() -> Unit) {
        window?.answer() ?: late.add(answer)
    }
}
