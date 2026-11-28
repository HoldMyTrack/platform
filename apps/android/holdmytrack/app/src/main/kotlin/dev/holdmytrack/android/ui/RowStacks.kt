package dev.holdmytrack.android.ui

/** How a row's parts share its width: each its own ([NATURAL], a label beside a control), or
 *  the same share each ([EQUAL], tiles or numbers across by weight). */
enum class RowShares { NATURAL, EQUAL }

/**
 * Whether a row laid out side by side stacks instead because its parts don't fit, one line
 * each, at the phone's text size and language: a longer translation squeezes a label to a letter
 * a line well below [LargeText]'s size. No Android in it; the cases are
 * `testdata/client-rules/row-stacks.json`.
 */
object RowStacks {
    /** [widths]: each part's one-line width; [gap]: between two parts; [available]: the row's. */
    fun stacks(widths: List<Float>, gap: Float, available: Float, shares: RowShares): Boolean {
        if (widths.size < 2) return false
        val gaps = gap * (widths.size - 1)
        val needed = when (shares) {
            RowShares.NATURAL -> widths.sum()
            RowShares.EQUAL -> widths.max() * widths.size
        }
        return needed + gaps > available
    }
}
