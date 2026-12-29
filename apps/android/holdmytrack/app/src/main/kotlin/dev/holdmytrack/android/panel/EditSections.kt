package dev.holdmytrack.android.panel

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.roundToInt

/** A part of an editor's sheet: at most one is open, under its own header. A drawing has no Photos. */
enum class EditSection { TRACK, PHOTOS, ROUTE }

/** Which of the headers of an editor's sheet show. */
object EditSections {
    /** What a tap on [tapped]'s header leaves open: it, or nothing when it was. */
    fun toggled(open: EditSection?, tapped: EditSection): EditSection? = tapped.takeIf { it != open }

    /** The headers that show: all of them, or the [open] section's alone where Route or the
     *  keyboard ([typing]) leaves the others no room. Closing the section brings them back. */
    fun headers(open: EditSection?, crowded: Boolean, typing: Boolean): Set<EditSection> =
        if (open != null && crowded && (open == EditSection.ROUTE || typing)) setOf(open) else EditSection.entries.toSet()
}

/** The map an editor's sheet lies over: its [height] and that of the navigation [bar] under the sheet,
 *  taller with three buttons than with gestures, in dp, and the phone's text size. */
data class SheetSpace(val height: Float, val fontScale: Float, val bar: Float) {
    companion object {
        fun of(view: View, height: Float = view.rootView.height / view.resources.displayMetrics.density): SheetSpace {
            val bar = ViewCompat.getRootWindowInsets(view)?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
            return SheetSpace(height, view.resources.configuration.fontScale, bar / view.resources.displayMetrics.density)
        }
    }
}

/** The height an editor's sheet needs with Route open, in dp. */
enum class RouteRoom(
    /** Route open at its tallest under all the headers, without the navigation bar, and room over it for the map's dot. */
    private val routeDp: Int,
    /** The other headers, which make room for it on a low screen. */
    private val othersDp: Int,
) {
    EDIT_WINDOW(routeDp = 560, othersDp = 96),
    DRAWING(routeDp = 444, othersDp = 48);

    /** Whether the map has no room for Route under all the headers. */
    fun crowded(space: SheetSpace): Boolean = space.height - full(space) < DOT_DP

    /** What the dot has to clear ([dev.holdmytrack.android.draw.AimCamera.dotY]). */
    fun sheetDp(space: SheetSpace): Int = full(space) - if (crowded(space)) othersDp else 0

    /** Whether Route fits the map at all: where it doesn't, the hint on the tool makes room for Apply. */
    fun fits(space: SheetSpace): Boolean = sheetDp(space) < space.height

    private fun full(space: SheetSpace): Int = (routeDp * (1 + (space.fontScale - 1).coerceAtLeast(0f) * TEXT_PART) + space.bar).roundToInt()

    private companion object {
        /** Where the dot has enough of the map around it. */
        const val DOT_DP = 200

        /** How much of Route's height is text, which grows with the phone's text size. */
        const val TEXT_PART = 0.4f
    }
}
