package dev.holdmytrack.android.panel

import android.os.Bundle

/** [PanelState.Saved] in a fragment's saved state; what it keeps is [PanelState.Saved.capped]'s
 *  and [PanelState.Saved.of]'s. */
object PanelStateBundle {
    private const val CHECKED = "panel_checked"
    private const val FOCUSED = "panel_focused"
    private const val HIDDEN = "panel_hidden"
    private const val EXCLUDED_TYPES = "panel_excluded_types"
    private const val DISTANCE_MIN = "panel_distance_min"
    private const val DISTANCE_MAX = "panel_distance_max"

    fun save(out: Bundle, state: PanelState.Saved) {
        val saved = state.capped()
        out.putStringArrayList(CHECKED, ArrayList(saved.checked))
        out.putString(FOCUSED, saved.focused)
        out.putStringArrayList(HIDDEN, ArrayList(saved.hidden))
        out.putStringArrayList(EXCLUDED_TYPES, ArrayList(saved.excludedTypes))
        saved.distanceFilter?.let {
            out.putDouble(DISTANCE_MIN, it.min)
            out.putDouble(DISTANCE_MAX, it.max)
        }
    }

    fun restore(saved: Bundle): PanelState.Saved? = PanelState.Saved.of(
        checked = saved.getStringArrayList(CHECKED),
        focused = saved.getString(FOCUSED),
        hidden = saved.getStringArrayList(HIDDEN),
        excludedTypes = saved.getStringArrayList(EXCLUDED_TYPES),
        distanceMin = saved.takeIf { it.containsKey(DISTANCE_MIN) }?.getDouble(DISTANCE_MIN),
        distanceMax = saved.takeIf { it.containsKey(DISTANCE_MAX) }?.getDouble(DISTANCE_MAX),
    )
}