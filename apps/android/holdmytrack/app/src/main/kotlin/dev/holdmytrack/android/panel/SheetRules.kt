package dev.holdmytrack.android.panel

/** Where the Tracks sheet rests after what the user does in it. */
object SheetRules {
    enum class Detent { COLLAPSED, HALF, EXPANDED }

    /** A row's tap: an open sheet comes down to half the map, so the focused track shows above
     *  it and the next row is still a tap away; a half or collapsed sheet stays where it is. */
    fun afterRowTap(detent: Detent): Detent = if (detent == Detent.EXPANDED) Detent.HALF else detent

    /** The half-open sheet's share of a parent [parentHeight] tall: [base], or more where that
     *  can't show [wanted] (the head, the filters, a row and the footer, as on a landscape
     *  phone), but always short of the open sheet, whose top is [expandedOffset] down. */
    fun halfRatio(parentHeight: Int, wanted: Int, expandedOffset: Int, base: Float = 0.5f): Float {
        if (parentHeight <= 0) return base
        val cap = (parentHeight - expandedOffset - 1).toFloat() / parentHeight
        if (cap <= base) return base
        return maxOf(base, wanted.toFloat() / parentHeight).coerceAtMost(cap)
    }
}
