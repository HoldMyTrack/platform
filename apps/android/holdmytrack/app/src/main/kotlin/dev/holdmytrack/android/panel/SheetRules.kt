package dev.holdmytrack.android.panel

/** Where the Tracks sheet rests after what the user does in it. */
object SheetRules {
    enum class Detent { COLLAPSED, HALF, EXPANDED }

    /** A row's tap: an open sheet comes down to half the map, so the focused track shows above
     *  it and the next row is still a tap away; a half or collapsed sheet stays where it is. */
    fun afterRowTap(detent: Detent): Detent = if (detent == Detent.EXPANDED) Detent.HALF else detent

    /** Where the half-open sheet's top sits in a parent [parentHeight] tall, in whole pixels:
     *  at [base] of the parent, or higher where that can't show [wanted] (the head, the filters,
     *  a row and the footer, as on a landscape phone), but always at least a pixel below the open
     *  sheet's top, [expandedOffset], so the two stops never meet. Where the open sheet is no
     *  taller than [base], [base] stands. */
    fun halfTop(parentHeight: Int, wanted: Int, expandedOffset: Int, base: Float = 0.5f): Int {
        val baseTop = (parentHeight * (1 - base)).toInt()
        if (baseTop <= expandedOffset + 1) return baseTop
        return minOf(baseTop, parentHeight - wanted).coerceAtLeast(expandedOffset + 1)
    }

    /** Material's half-expanded ratio that puts the sheet's top at [halfTop]: half a pixel inside
     *  it, so Material's own `(parentHeight * (1 - ratio)).toInt()` lands on [halfTop] whatever
     *  the float rounding. */
    fun halfRatio(parentHeight: Int, halfTop: Int): Float = (parentHeight - halfTop - 0.5f) / parentHeight
}
