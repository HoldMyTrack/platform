package dev.holdmytrack.android.map

import android.content.Context
import androidx.core.content.edit

/**
 * Show my tracks, a switch the Layers menu has while a route is drawn: the account's tracks as thin
 * faded lines under it ([MapOverlays.setDrawing]), the web's `hmt_draw_show_tracks`. A per-device
 * choice, on until turned off, kept in SharedPreferences like [MapRoads].
 */
object MapDrawTracks {
    private const val PREFS = "map_draw_tracks"
    private const val KEY = "show"

    fun isOn(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun set(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY, on) }
    }
}
