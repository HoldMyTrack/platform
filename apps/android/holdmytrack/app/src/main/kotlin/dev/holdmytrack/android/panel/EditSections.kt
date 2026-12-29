package dev.holdmytrack.android.panel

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

/** The height an editor's sheet needs with Route open. Heights are in dp. */
enum class RouteRoom(
    /** Route open at its tallest under all the headers, and room over it for the map's dot. */
    private val routeDp: Int,
    /** The other headers, which make room for it on a low screen. */
    private val othersDp: Int,
) {
    EDIT_WINDOW(routeDp = 584, othersDp = 96),
    DRAWING(routeDp = 468, othersDp = 48);

    /** Whether a map [height] tall has no room for Route under all the headers. */
    fun crowded(height: Float, fontScale: Float): Boolean = height - scaled(routeDp, fontScale) < DOT_DP

    /** What the dot has to clear in a map [height] tall ([dev.holdmytrack.android.draw.AimCamera.dotY]). */
    fun sheetDp(height: Float, fontScale: Float): Int =
        scaled(routeDp, fontScale) - if (crowded(height, fontScale)) othersDp else 0

    /** Whether Route fits a map [height] tall at all: where it doesn't, the hint on the tool makes room for Apply. */
    fun fits(height: Float, fontScale: Float): Boolean = sheetDp(height, fontScale) < height

    private fun scaled(dp: Int, fontScale: Float): Int = (dp * (1 + (fontScale - 1).coerceAtLeast(0f) * TEXT_PART)).roundToInt()

    private companion object {
        /** Where the dot has enough of the map around it. */
        const val DOT_DP = 200

        /** How much of Route's height is text, which grows with the phone's text size. */
        const val TEXT_PART = 0.4f
    }
}
