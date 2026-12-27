package dev.holdmytrack.android.draw

import androidx.lifecycle.ViewModel
import dev.holdmytrack.android.net.PlanWithDrawingJson

/** What the open editor holds, whole: a [Draft] keeps only a new drawing, without its undo. */
internal data class DrawState(
    val kind: DrawKind,
    val saved: PlanWithDrawingJson?,
    val session: DrawSession,
    val form: DrawForm,
    val onRoute: Boolean,
    /** The place under the dot. */
    val under: Place?,
)

/** Carries the open editor over a rotation or a theme or language change, which rebuild the map. */
internal class DrawKept : ViewModel() {
    var state: DrawState? = null
}
